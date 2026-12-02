//! 世界书**文件读写与目录管理**：导入导出、条目编辑、按卡/全局存放；不含触发匹配规则。
//! 匹配规则在 `worldbook.rs`。

use std::fs;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::model::{ChatSummary, WorldEntry};
use crate::{CoreError, Result, Store};

/// 与 Kotlin `data/card/Worldbooks.kt` 的 Binding 一致：主世界书 + 附加世界书。
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Binding {
    #[serde(default)]
    pub primary: Option<String>,
    #[serde(default)]
    pub additional: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorldbookSummary {
    pub name: String,
    pub entries: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorldbookUsageCard {
    pub card_id: String,
    pub card_name: String,
    pub primary_name: String,
    pub primary: bool,
    pub additional: bool,
    pub chats: Vec<ChatSummary>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorldbookUsage {
    pub name: String,
    pub cards: Vec<WorldbookUsageCard>,
}

/// Standalone writable worldbooks, mirroring the Kotlin store:
/// `<root>/worldbooks/books/<url-encoded name>.json` and
/// `<root>/worldbooks/bindings/<card id>.json`.
pub struct Worldbooks {
    root: PathBuf,
}

impl Worldbooks {
    pub fn new(root: impl Into<PathBuf>) -> Self {
        Self { root: root.into() }
    }

    pub fn names(&self) -> Result<Vec<String>> {
        let directory = self.books();
        let mut names = match fs::read_dir(directory) {
            Ok(entries) => entries
                .filter_map(|entry| entry.ok())
                .filter(|entry| {
                    entry
                        .file_type()
                        .map(|kind| kind.is_file())
                        .unwrap_or(false)
                })
                .filter_map(|entry| entry.file_name().into_string().ok())
                .filter_map(|name| name.strip_suffix(".json").map(str::to_owned))
                .filter_map(|name| decode_name(&name))
                .collect::<Vec<_>>(),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Vec::new(),
            Err(error) => return Err(error.into()),
        };
        names.sort();
        Ok(names)
    }

    pub fn exists(&self, name: &str) -> bool {
        self.file(name).is_file()
    }

    /// 返回条目数组（角色卡 character_book 格式）；没有这本时为 None。
    pub fn read(&self, name: &str) -> Result<Option<Vec<Value>>> {
        let file = self.file(name);
        let text = match fs::read_to_string(&file) {
            Ok(text) => text,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            Err(error) => return Err(error.into()),
        };
        let value: Value = serde_json::from_str(&text)?;
        let entries = value
            .get("entries")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        Ok(Some(entries))
    }

    pub fn write(&self, name: &str, entries: &[Value]) -> Result<()> {
        let name = name.trim();
        if name.is_empty() {
            return Err(CoreError::Invalid("世界书名字不能为空".into()));
        }
        let file = self.file(name);
        if let Some(parent) = file.parent() {
            fs::create_dir_all(parent)?;
        }
        let value = serde_json::json!({
            "name": name,
            "entries": entries,
        });
        let temp = file.with_file_name(format!(
            "{}.tmp",
            file.file_name()
                .and_then(|value| value.to_str())
                .unwrap_or("worldbook.json")
        ));
        write_atomic(&temp, &file, &serde_json::to_vec(&value)?)?;
        Ok(())
    }

    pub fn delete(&self, name: &str) -> Result<bool> {
        let file = self.file(name);
        match fs::remove_file(file) {
            Ok(()) => Ok(true),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(false),
            Err(error) => Err(error.into()),
        }
    }

    pub fn binding(&self, card_id: &str) -> Result<Binding> {
        let file = self.binding_file(card_id)?;
        let text = match fs::read_to_string(file) {
            Ok(text) => text,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                return Ok(Binding::default())
            }
            Err(error) => return Err(error.into()),
        };
        match serde_json::from_str(&text) {
            Ok(binding) => Ok(binding),
            Err(_) => Ok(Binding::default()),
        }
    }

    pub fn bind(&self, card_id: &str, binding: &Binding) -> Result<()> {
        let file = self.binding_file(card_id)?;
        if let Some(parent) = file.parent() {
            fs::create_dir_all(parent)?;
        }
        let temp = file.with_file_name(format!(
            "{}.tmp",
            file.file_name()
                .and_then(|value| value.to_str())
                .unwrap_or("binding.json")
        ));
        write_atomic(&temp, &file, &serde_json::to_vec(binding)?)?;
        Ok(())
    }

    fn books(&self) -> PathBuf {
        self.root.join("books")
    }

    fn file(&self, name: &str) -> PathBuf {
        self.books().join(format!("{}.json", encode_name(name)))
    }

    fn binding_file(&self, card_id: &str) -> Result<PathBuf> {
        if card_id.trim().is_empty()
            || card_id.contains('/')
            || card_id.contains('\\')
            || card_id == "."
            || card_id == ".."
        {
            return Err(CoreError::Invalid("角色卡标识无效".into()));
        }
        Ok(self.root.join("bindings").join(format!("{card_id}.json")))
    }
}

/// 把界面上的 WorldEntry 写回角色卡 `character_book` 条目：以原始对象为底，
/// 只覆盖界面明确编辑的字段，未映射的酒馆字段原样保留。
pub fn entry_to_raw(entry: &WorldEntry) -> Value {
    let mut object = match &entry.raw {
        Value::Object(map) => map.clone(),
        _ => Map::new(),
    };
    if let Some(id) = entry.id {
        object.insert("id".into(), Value::from(id));
    } else {
        object.remove("id");
    }
    object.insert("comment".into(), Value::String(entry.comment.clone()));
    object.insert(
        "keys".into(),
        Value::Array(entry.keys.iter().cloned().map(Value::String).collect()),
    );
    object.insert(
        "secondary_keys".into(),
        Value::Array(
            entry
                .secondary_keys
                .iter()
                .cloned()
                .map(Value::String)
                .collect(),
        ),
    );
    object.insert("content".into(), Value::String(entry.content.clone()));
    object.insert("enabled".into(), Value::Bool(entry.enabled));
    object.insert("constant".into(), Value::Bool(entry.constant));
    object.insert("selective".into(), Value::Bool(entry.selective));
    object.insert("insertion_order".into(), Value::from(entry.insertion_order));
    object.insert("position".into(), Value::String(entry.position.clone()));
    if !object.contains_key("extensions") {
        object.insert("extensions".into(), Value::Object(Map::new()));
    }
    Value::Object(object)
}

/// 卡片的主世界书默认名字：`binding.primary`，否则卡内置书名，否则卡名。
pub fn primary_name(binding: &Binding, card: &crate::model::CharacterCard) -> String {
    binding
        .primary
        .as_deref()
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .map(str::to_owned)
        .or_else(|| {
            card.book
                .as_ref()
                .map(|book| book.name.trim())
                .filter(|value| !value.is_empty())
                .map(str::to_owned)
        })
        .unwrap_or_else(|| card.name.clone())
}

impl Store {
    pub fn worldbooks(&self) -> Worldbooks {
        Worldbooks::new(self.root().join("worldbooks"))
    }

    pub fn worldbook_summaries(&self) -> Result<Vec<WorldbookSummary>> {
        let books = self.worldbooks();
        books
            .names()?
            .into_iter()
            .map(|name| {
                let entries = books.read(&name)?.map(|items| items.len()).unwrap_or(0) as i64;
                Ok(WorldbookSummary { name, entries })
            })
            .collect()
    }

    pub fn worldbook_read(&self, name: &str) -> Result<Option<Vec<Value>>> {
        self.worldbooks().read(name)
    }

    pub fn worldbook_write(&self, name: &str, entries: &[Value]) -> Result<()> {
        self.worldbooks().write(name, entries)
    }

    pub fn worldbook_delete(&self, name: &str) -> Result<bool> {
        self.worldbooks().delete(name)
    }

    pub fn worldbook_binding(&self, card_id: &str) -> Result<Binding> {
        self.worldbooks().binding(card_id)
    }

    pub fn worldbook_set_binding(&self, card_id: &str, binding: &Binding) -> Result<()> {
        self.worldbooks().bind(card_id, binding)
    }

    pub fn worldbook_usage(&self, name: &str) -> Result<WorldbookUsage> {
        let books = self.worldbooks();
        let mut cards: Vec<WorldbookUsageCard> = Vec::new();
        for summary in self.list_cards()? {
            let card = self.read_card(&summary.id)?;
            let binding = books.binding(&summary.id)?;
            let primary_name = primary_name(&binding, &card);
            let primary = primary_name == name;
            let additional = binding.additional.iter().any(|item| item == name);
            let chats = if primary || additional {
                self.list_chats(&summary.id)?
            } else {
                Vec::new()
            };
            cards.push(WorldbookUsageCard {
                card_id: summary.id,
                card_name: card.name,
                primary_name,
                primary,
                additional,
                chats,
            });
        }
        Ok(WorldbookUsage {
            name: name.to_owned(),
            cards,
        })
    }
}

fn write_atomic(temp: &Path, target: &Path, bytes: &[u8]) -> Result<()> {
    fs::write(temp, bytes)?;
    if fs::rename(temp, target).is_err() {
        let _ = fs::remove_file(target);
        fs::rename(temp, target)?;
    }
    Ok(())
}

/// Java `URLEncoder.encode(value, "UTF-8")` 的目录名格式：空格为 `+`，
/// 保留 `A-Z a-z 0-9 . - * _`，其余 UTF-8 字节写成大写 `%XX`。
fn encode_name(name: &str) -> String {
    let mut encoded = String::new();
    for byte in name.as_bytes() {
        let character = *byte as char;
        if character.is_ascii_alphanumeric() || matches!(character, '.' | '-' | '*' | '_') {
            encoded.push(character);
        } else if *byte == b' ' {
            encoded.push('+');
        } else {
            encoded.push_str(&format!("%{byte:02X}"));
        }
    }
    encoded
}

fn decode_name(name: &str) -> Option<String> {
    let bytes = name.as_bytes();
    let mut decoded = Vec::with_capacity(bytes.len());
    let mut index = 0;
    while index < bytes.len() {
        match bytes[index] {
            b'+' => {
                decoded.push(b' ');
                index += 1;
            }
            b'%' if index + 2 < bytes.len() => {
                let hex = std::str::from_utf8(&bytes[index + 1..index + 3]).ok()?;
                decoded.push(u8::from_str_radix(hex, 16).ok()?);
                index += 3;
            }
            byte => {
                decoded.push(byte);
                index += 1;
            }
        }
    }
    String::from_utf8(decoded).ok()
}

/// 供测试和调用方确认磁盘文件名与 Kotlin 完全一致。
pub fn encoded_file_name(name: &str) -> String {
    format!("{}.json", encode_name(name))
}

/// 角色卡格式条目与 TavernHelper `WorldbookEntry` 互转（对照 Kotlin `HelperEntries`）。
/// 写回时以同 uid 的旧条目为底，未映射的酒馆字段原样保留。
pub mod helper_entries {
    use std::collections::{BTreeMap, BTreeSet};

    use serde_json::{json, Map, Value};

    const POSITIONS: [&str; 7] = [
        "before_character_definition",
        "after_character_definition",
        "before_author_note",
        "after_author_note",
        "at_depth",
        "before_example_messages",
        "after_example_messages",
    ];
    const LOGICS: [&str; 4] = ["and_any", "not_all", "not_any", "and_all"];
    const ROLES: [&str; 3] = ["system", "user", "assistant"];

    fn str_field<'a>(obj: &'a Map<String, Value>, key: &str) -> Option<&'a str> {
        obj.get(key).and_then(Value::as_str)
    }

    fn int_field(obj: &Map<String, Value>, key: &str) -> Option<i64> {
        obj.get(key).and_then(|v| {
            v.as_i64()
                .or_else(|| v.as_f64().map(|f| f as i64))
                .or_else(|| v.as_str().and_then(|s| s.parse::<i64>().ok()))
        })
    }

    fn bool_field(obj: &Map<String, Value>, key: &str) -> Option<bool> {
        obj.get(key).and_then(Value::as_bool)
    }

    pub fn to_helper(entries: &[Value]) -> Vec<Value> {
        entries
            .iter()
            .enumerate()
            .filter_map(|(index, item)| item.as_object().map(|obj| to_helper_obj(obj, index)))
            .collect()
    }

    pub fn to_helper_entry(entry: &Value, index: usize) -> Option<Value> {
        entry.as_object().map(|obj| to_helper_obj(obj, index))
    }

    fn to_helper_obj(entry: &Map<String, Value>, index: usize) -> Value {
        let empty = Map::new();
        let ext = entry
            .get("extensions")
            .and_then(Value::as_object)
            .unwrap_or(&empty);
        let position = int_field(ext, "position").unwrap_or_else(|| {
            if str_field(entry, "position") == Some("after_char") {
                1
            } else {
                0
            }
        });
        let pos_idx = usize::try_from(position)
            .ok()
            .filter(|&i| i < POSITIONS.len())
            .unwrap_or(0);
        let logic_idx = int_field(ext, "selectiveLogic")
            .and_then(|v| usize::try_from(v).ok())
            .filter(|&i| i < LOGICS.len())
            .unwrap_or(0);
        let role_idx = int_field(ext, "role")
            .and_then(|v| usize::try_from(v).ok())
            .filter(|&i| i < ROLES.len())
            .unwrap_or(0);
        let strategy_type = if bool_field(entry, "constant") == Some(true) {
            "constant"
        } else if bool_field(ext, "vectorized") == Some(true) {
            "vectorized"
        } else {
            "selective"
        };
        let keys = entry
            .get("keys")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let secondary_keys = entry
            .get("secondary_keys")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let scan_depth = int_field(ext, "scan_depth")
            .map(Value::from)
            .unwrap_or_else(|| Value::String("same_as_global".into()));
        let probability = if bool_field(ext, "useProbability") == Some(false) {
            100
        } else {
            int_field(ext, "probability").unwrap_or(100)
        };
        let delay_until = match ext.get("delay_until_recursion") {
            Some(v) if v.as_i64().is_some() => json!(v.as_i64().unwrap()),
            Some(v) if v.as_bool() == Some(true) => json!(1),
            _ => Value::Null,
        };
        let eff = |k: &str| -> Value {
            int_field(ext, k)
                .filter(|&v| v > 0)
                .map(Value::from)
                .unwrap_or(Value::Null)
        };
        json!({
            "uid": int_field(entry, "id").unwrap_or(index as i64),
            "name": str_field(entry, "comment").or_else(|| str_field(entry, "name")).unwrap_or_default(),
            "enabled": bool_field(entry, "enabled").unwrap_or(true),
            "strategy": {
                "type": strategy_type,
                "keys": keys,
                "keys_secondary": {
                    "logic": LOGICS[logic_idx],
                    "keys": secondary_keys,
                },
                "scan_depth": scan_depth,
            },
            "position": {
                "type": POSITIONS[pos_idx],
                "role": ROLES[role_idx],
                "depth": int_field(ext, "depth").unwrap_or(4),
                "order": int_field(entry, "insertion_order").unwrap_or(100),
            },
            "content": str_field(entry, "content").unwrap_or_default(),
            "probability": probability,
            "recursion": {
                "prevent_incoming": bool_field(ext, "exclude_recursion").unwrap_or(false),
                "prevent_outgoing": bool_field(ext, "prevent_recursion").unwrap_or(false),
                "delay_until": delay_until,
            },
            "effect": {
                "sticky": eff("sticky"),
                "cooldown": eff("cooldown"),
                "delay": eff("delay"),
            },
            "extra": entry.get("extra").and_then(Value::as_object).cloned().map(Value::Object).unwrap_or_else(|| json!({})),
        })
    }

    pub fn from_helper(entries: &[Value], previous: &[Value]) -> Vec<Value> {
        let mut old: BTreeMap<i64, &Map<String, Value>> = BTreeMap::new();
        for (index, item) in previous.iter().enumerate() {
            if let Some(obj) = item.as_object() {
                let uid = int_field(obj, "id").unwrap_or(index as i64);
                old.insert(uid, obj);
            }
        }
        let mut next = old
            .keys()
            .next_back()
            .copied()
            .map(|m| m + 1)
            .unwrap_or(0)
            .max(0);
        let mut used: BTreeSet<i64> = BTreeSet::new();
        entries
            .iter()
            .filter_map(|item| {
                let obj = item.as_object()?;
                let candidate = int_field(obj, "uid").filter(|&u| u >= 0 && !used.contains(&u));
                let uid = match candidate {
                    Some(u) => u,
                    None => {
                        let mut probe = next;
                        while used.contains(&probe) || old.contains_key(&probe) {
                            probe += 1;
                        }
                        probe
                    }
                };
                used.insert(uid);
                next = next.max(uid + 1);
                Some(from_helper_obj(obj, uid, old.get(&uid).copied()))
            })
            .collect()
    }

    fn string_keys(value: Option<&Value>) -> Option<Vec<Value>> {
        value.and_then(Value::as_array).map(|arr| {
            arr.iter()
                .filter_map(|v| v.as_str().map(|s| Value::String(s.to_owned())))
                .collect()
        })
    }

    fn from_helper_obj(
        entry: &Map<String, Value>,
        uid: i64,
        previous: Option<&Map<String, Value>>,
    ) -> Value {
        let empty = Map::new();
        let base = previous.unwrap_or(&empty);
        let base_ext = base
            .get("extensions")
            .and_then(Value::as_object)
            .unwrap_or(&empty);
        let strategy = entry
            .get("strategy")
            .and_then(Value::as_object)
            .unwrap_or(&empty);
        let secondary = strategy
            .get("keys_secondary")
            .and_then(Value::as_object)
            .unwrap_or(&empty);
        let position = entry
            .get("position")
            .and_then(Value::as_object)
            .unwrap_or(&empty);
        let recursion = entry
            .get("recursion")
            .and_then(Value::as_object)
            .unwrap_or(&empty);
        let effect = entry
            .get("effect")
            .and_then(Value::as_object)
            .unwrap_or(&empty);

        let kind = str_field(strategy, "type").unwrap_or_else(|| {
            if bool_field(base, "constant") == Some(true) {
                "constant"
            } else if bool_field(base_ext, "vectorized") == Some(true) {
                "vectorized"
            } else {
                "selective"
            }
        });
        let position_index = str_field(position, "type")
            .and_then(|name| POSITIONS.iter().position(|&p| p == name))
            .map(|i| i as i64)
            .or_else(|| int_field(base_ext, "position"))
            .unwrap_or(0);
        let role_index = str_field(position, "role")
            .and_then(|name| ROLES.iter().position(|&r| r == name))
            .map(|i| i as i64)
            .or_else(|| int_field(base_ext, "role"))
            .unwrap_or(0);
        let logic_index = str_field(secondary, "logic")
            .and_then(|name| LOGICS.iter().position(|&l| l == name))
            .map(|i| i as i64)
            .or_else(|| int_field(base_ext, "selectiveLogic"))
            .unwrap_or(0);
        let probability = entry
            .get("probability")
            .and_then(|v| v.as_i64().or_else(|| v.as_f64().map(|f| f as i64)))
            .or_else(|| int_field(base_ext, "probability"))
            .unwrap_or(100);

        let mut ext = base_ext.clone();
        ext.insert("position".into(), json!(position_index));
        ext.insert(
            "depth".into(),
            json!(int_field(position, "depth")
                .or_else(|| int_field(base_ext, "depth"))
                .unwrap_or(4)),
        );
        ext.insert("role".into(), json!(role_index));
        ext.insert("selectiveLogic".into(), json!(logic_index));
        ext.insert("vectorized".into(), json!(kind == "vectorized"));
        ext.insert("probability".into(), json!(probability));
        ext.insert("useProbability".into(), json!(probability < 100));
        ext.insert(
            "exclude_recursion".into(),
            json!(bool_field(recursion, "prevent_incoming")
                .or_else(|| bool_field(base_ext, "exclude_recursion"))
                .unwrap_or(false)),
        );
        ext.insert(
            "prevent_recursion".into(),
            json!(bool_field(recursion, "prevent_outgoing")
                .or_else(|| bool_field(base_ext, "prevent_recursion"))
                .unwrap_or(false)),
        );
        if recursion.contains_key("delay_until") {
            ext.insert(
                "delay_until_recursion".into(),
                json!(int_field(recursion, "delay_until").unwrap_or(0)),
            );
        }
        if let Some(depth) = strategy.get("scan_depth") {
            let mapped = depth.as_i64().map(Value::from).unwrap_or(Value::Null);
            ext.insert("scan_depth".into(), mapped);
        }
        for key in ["sticky", "cooldown", "delay"] {
            if effect.contains_key(key) {
                ext.insert(key.into(), json!(int_field(effect, key).unwrap_or(0)));
            }
        }

        let mut out = base.clone();
        out.insert("id".into(), json!(uid));
        out.insert(
            "comment".into(),
            json!(str_field(entry, "name")
                .or_else(|| str_field(base, "comment"))
                .unwrap_or_default()),
        );
        out.insert(
            "content".into(),
            json!(str_field(entry, "content")
                .or_else(|| str_field(base, "content"))
                .unwrap_or_default()),
        );
        out.insert(
            "enabled".into(),
            json!(bool_field(entry, "enabled")
                .or_else(|| bool_field(base, "enabled"))
                .unwrap_or(true)),
        );
        out.insert("constant".into(), json!(kind == "constant"));
        out.insert("selective".into(), json!(true));
        let keys = string_keys(strategy.get("keys"))
            .map(Value::Array)
            .or_else(|| base.get("keys").cloned())
            .unwrap_or_else(|| json!([]));
        let secondary_keys = string_keys(secondary.get("keys"))
            .map(Value::Array)
            .or_else(|| base.get("secondary_keys").cloned())
            .unwrap_or_else(|| json!([]));
        out.insert("keys".into(), keys);
        out.insert("secondary_keys".into(), secondary_keys);
        out.insert(
            "insertion_order".into(),
            json!(int_field(position, "order")
                .or_else(|| int_field(base, "insertion_order"))
                .unwrap_or(100)),
        );
        out.insert(
            "position".into(),
            Value::String(if position_index == 1 {
                "after_char".into()
            } else {
                "before_char".into()
            }),
        );
        out.insert("extensions".into(), Value::Object(ext));
        if let Some(extra) = entry.get("extra").and_then(Value::as_object) {
            out.insert("extra".into(), Value::Object(extra.clone()));
        }
        Value::Object(out)
    }
}

#[cfg(test)]
mod tests {
    use super::{encoded_file_name, entry_to_raw, Binding, Worldbooks};
    use crate::model::WorldEntry;
    use crate::Store;
    use serde_json::json;
    use tempfile::tempdir;

    fn card_book() -> serde_json::Value {
        json!([
            {
                "id": 3,
                "comment": "深渊",
                "keys": ["深渊"],
                "secondary_keys": [],
                "content": "泰拉深渊",
                "enabled": true,
                "constant": false,
                "insertion_order": 50,
                "position": "after_char",
                "custom": "留着",
                "extensions": {
                    "position": 1,
                    "depth": 2,
                    "role": 0,
                    "selectiveLogic": 3,
                    "probability": 100,
                    "useProbability": false,
                    "match_whole_words": true
                }
            }
        ])
    }

    #[test]
    fn stores_books_and_bindings_with_url_encoded_name() {
        let directory = tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        let name = "角色/世界";
        assert!(store.worldbook_read(name).unwrap().is_none());
        assert!(!store.worldbooks().exists(name));

        let entries = card_book();
        let entries = entries.as_array().unwrap().clone();
        store.worldbook_write(name, &entries).unwrap();
        assert!(store.worldbooks().exists(name));
        assert_eq!(store.worldbook_summaries().unwrap()[0].name, name);
        assert_eq!(store.worldbook_summaries().unwrap()[0].entries, 1);
        assert_eq!(store.worldbook_read(name).unwrap().unwrap(), entries);
        assert!(directory
            .path()
            .join("worldbooks/books")
            .join(encoded_file_name(name))
            .is_file());
        assert_eq!(
            encoded_file_name(name),
            "%E8%A7%92%E8%89%B2%2F%E4%B8%96%E7%95%8C.json"
        );

        store
            .worldbook_set_binding(
                "card1",
                &Binding {
                    primary: Some(name.to_owned()),
                    additional: vec!["附加".into()],
                },
            )
            .unwrap();
        assert_eq!(
            store.worldbook_binding("card1").unwrap().additional,
            ["附加"]
        );

        assert!(store.worldbook_delete(name).unwrap());
        assert!(!store.worldbooks().exists(name));
    }

    #[test]
    fn entries_and_bindings_survive_reopening_the_store() {
        let directory = tempdir().unwrap();
        let name = "持久世界";
        {
            let store = Store::open(directory.path()).unwrap();
            let entries = card_book();
            store
                .worldbook_write(name, entries.as_array().unwrap())
                .unwrap();
            store
                .worldbook_set_binding(
                    "card-persist",
                    &Binding {
                        primary: Some(name.into()),
                        additional: vec!["另一本".into()],
                    },
                )
                .unwrap();
        }
        let store = Store::open(directory.path()).unwrap();
        let entries = store.worldbook_read(name).unwrap().unwrap();
        assert_eq!(entries[0]["comment"], "深渊");
        assert_eq!(entries[0]["custom"], "留着");
        let binding = store.worldbook_binding("card-persist").unwrap();
        assert_eq!(binding.primary.as_deref(), Some(name));
        assert_eq!(binding.additional, ["另一本"]);
        assert_eq!(
            store.worldbook_summaries().unwrap()[0].name,
            name.to_owned()
        );
    }

    #[test]
    fn edited_added_and_deleted_entries_persist_across_reopen() {
        let directory = tempdir().unwrap();
        let name = "CRUD 世界";
        {
            let store = Store::open(directory.path()).unwrap();
            let mut entries = card_book().as_array().unwrap().clone();
            entries[0]["comment"] = json!("改过的深渊");
            entries[0]["content"] = json!("改过的内容");
            entries.push(json!({
                "id": 9,
                "comment": "新增条目",
                "keys": ["港口"],
                "secondary_keys": [],
                "content": "新港",
                "enabled": true,
                "constant": false,
                "selective": false,
                "insertion_order": 100,
                "position": "before_char",
                "extensions": {}
            }));
            store.worldbook_write(name, &entries).unwrap();
            store
                .worldbook_set_binding(
                    "card-crud",
                    &Binding {
                        primary: Some(name.into()),
                        additional: Vec::new(),
                    },
                )
                .unwrap();
        }

        let store = Store::open(directory.path()).unwrap();
        let entries = store.worldbook_read(name).unwrap().unwrap();
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0]["comment"], "改过的深渊");
        assert_eq!(entries[1]["id"], 9);
        assert_eq!(entries[1]["comment"], "新增条目");
        assert_eq!(store.worldbook_summaries().unwrap()[0].entries, 2);

        let mut entries = entries;
        entries.remove(0);
        store.worldbook_write(name, &entries).unwrap();
        drop(store);

        let store = Store::open(directory.path()).unwrap();
        let entries = store.worldbook_read(name).unwrap().unwrap();
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0]["comment"], "新增条目");
        assert!(store.worldbook_delete(name).unwrap());
        drop(store);

        let store = Store::open(directory.path()).unwrap();
        assert!(store.worldbook_read(name).unwrap().is_none());
        assert!(store.worldbook_summaries().unwrap().is_empty());
        assert_eq!(
            store
                .worldbook_binding("card-crud")
                .unwrap()
                .primary
                .as_deref(),
            Some(name)
        );
    }

    #[test]
    fn usage_lists_primary_additional_cards_and_their_chats() {
        let directory = tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        let primary = store
            .import_card(json!({
                "spec": "chara_card_v3",
                "data": {
                    "name": "白塔",
                    "first_mes": "开场",
                    "character_book": {"name": "白塔之书", "entries": []}
                }
            }))
            .unwrap();
        let second = store
            .import_card(json!({
                "spec": "chara_card_v3",
                "data": {"name": "黑港", "first_mes": "开场"}
            }))
            .unwrap();
        let chat = store.create_chat(&second.id, None).unwrap();
        store.worldbook_write("白塔之书", &[]).unwrap();
        store.worldbook_write("黑港附书", &[]).unwrap();
        store
            .worldbook_set_binding(
                &second.id,
                &Binding {
                    primary: None,
                    additional: vec!["白塔之书".into(), "黑港附书".into()],
                },
            )
            .unwrap();

        let usage = store.worldbook_usage("白塔之书").unwrap();
        let primary_card = usage
            .cards
            .iter()
            .find(|card| card.card_id == primary.id)
            .unwrap();
        assert!(primary_card.primary);
        assert_eq!(primary_card.primary_name, "白塔之书");
        let second_card = usage
            .cards
            .iter()
            .find(|card| card.card_id == second.id)
            .unwrap();
        assert!(!second_card.primary);
        assert!(second_card.additional);
        assert_eq!(second_card.primary_name, "黑港");
        assert_eq!(second_card.chats[0].id, chat.id);
    }

    #[test]
    fn entry_round_trip_keeps_unmapped_tavern_fields() {
        let raw = json!({
            "id": 7,
            "comment": "旧备注",
            "keys": ["旧"],
            "content": "旧内容",
            "custom": {"keep": true},
            "extensions": {"position": 1, "depth": 6, "role": 2, "unknown": "保留"}
        });
        let mut entry: WorldEntry = serde_json::from_value(json!({
            "id": 7,
            "comment": "新备注",
            "keys": ["新"],
            "secondaryKeys": [],
            "content": "新内容",
            "enabled": true,
            "constant": false,
            "selective": true,
            "insertionOrder": 120,
            "position": "after_char",
            "raw": raw
        }))
        .unwrap();
        entry.comment = "改过".into();
        entry.keys = vec!["关键词".into()];
        let converted = entry_to_raw(&entry);
        assert_eq!(converted["comment"], "改过");
        assert_eq!(converted["keys"], json!(["关键词"]));
        assert_eq!(converted["custom"], json!({"keep": true}));
        assert_eq!(converted["extensions"]["position"], 1);
        assert_eq!(converted["extensions"]["unknown"], "保留");
    }

    #[test]
    fn store_wrapper_keeps_missing_state_defaults() {
        let directory = tempdir().unwrap();
        let books = Worldbooks::new(directory.path().join("worldbooks"));
        assert!(books.names().unwrap().is_empty());
        assert!(books.read("不存在").unwrap().is_none());
        assert_eq!(books.binding("missing").unwrap(), Binding::default());
        assert!(!books.delete("不存在").unwrap());
    }

    #[test]
    fn helper_entries_round_trip_preserves_unmapped_fields_and_uids() {
        let previous = vec![json!({
            "id": 4,
            "comment": "旧条目",
            "keys": ["王城"],
            "secondary_keys": ["守卫"],
            "content": "旧内容",
            "enabled": true,
            "constant": false,
            "insertion_order": 80,
            "position": "after_char",
            "custom_keep": "preserved",
            "extensions": {
                "position": 1,
                "depth": 3,
                "role": 2,
                "selectiveLogic": 3,
                "probability": 60,
                "useProbability": true,
                "custom_ext": 42
            }
        })];
        let helper = super::helper_entries::to_helper(&previous);
        assert_eq!(helper.len(), 1);
        assert_eq!(helper[0]["uid"], 4);
        assert_eq!(helper[0]["name"], "旧条目");
        assert_eq!(helper[0]["position"]["type"], "after_character_definition");
        assert_eq!(helper[0]["position"]["role"], "assistant");
        assert_eq!(helper[0]["strategy"]["keys_secondary"]["logic"], "and_all");

        let mut modified = helper[0].clone();
        modified["name"] = json!("新条目");
        modified["content"] = json!("新内容");
        let extra_new = json!({
            "name": "追加条目",
            "content": "新加的内容",
            "strategy": { "type": "constant", "keys": ["新钥匙"] },
            "position": { "type": "at_depth", "role": "user", "depth": 2, "order": 150 }
        });
        let rebuilt = super::helper_entries::from_helper(&[modified, extra_new], &previous);
        assert_eq!(rebuilt.len(), 2);
        assert_eq!(rebuilt[0]["id"], 4);
        assert_eq!(rebuilt[0]["comment"], "新条目");
        assert_eq!(rebuilt[0]["custom_keep"], "preserved");
        assert_eq!(rebuilt[0]["extensions"]["custom_ext"], 42);
        assert_eq!(rebuilt[0]["position"], "after_char");
        assert_eq!(rebuilt[1]["id"], 5);
        assert_eq!(rebuilt[1]["constant"], true);
        assert_eq!(rebuilt[1]["extensions"]["position"], 4);
        assert_eq!(rebuilt[1]["extensions"]["role"], 1);
        assert_eq!(rebuilt[1]["extensions"]["depth"], 2);
    }
}
