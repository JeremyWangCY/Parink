use std::collections::BTreeMap;

use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};

use crate::card::parse_world_entries;
use crate::model::{CharacterBook, WorldEntry};

/// 工作台允许改动的世界书条目字段白名单（对齐 Kotlin `BookEdits.FIELDS`）。
pub const FIELDS: [&str; 9] = [
    "comment",
    "content",
    "keys",
    "secondary_keys",
    "constant",
    "enabled",
    "selective",
    "insertion_order",
    "position",
];

#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq)]
#[serde(rename_all = "camelCase", default)]
pub struct BookEdit {
    /// `edit` / `drop` / `add`
    pub action: String,
    pub index: Option<usize>,
    pub comment: String,
    pub hash: i32,
    /// `edit` 只含要改的字段，`add` 是整条；字段名均来自 `character_book` 条目。
    pub fields: Map<String, Value>,
    pub reason: String,
}

/// 对齐 JVM / Kotlin `String.hashCode()`（按 UTF-16 code unit 计算），用于校验原条目未被改动。
#[must_use]
pub fn java_string_hash(text: &str) -> i32 {
    let mut hash: i32 = 0;
    for unit in text.encode_utf16() {
        hash = hash.wrapping_mul(31).wrapping_add(i32::from(unit));
    }
    hash
}

fn special_prefix(comment: &str) -> Option<String> {
    let re =
        Regex::new(r"(?i)^\s*(?:\d+[a-z]?[_\s.-]*)?\[(mvu_update|initvar)\]").expect("valid regex");
    re.captures(comment)
        .and_then(|caps| caps.get(1))
        .map(|m| m.as_str().to_ascii_lowercase())
}

fn field_errors(fields: &Map<String, Value>) -> Vec<String> {
    let mut errors = Vec::new();
    for (key, value) in fields {
        match key.as_str() {
            "keys" | "secondary_keys" => {
                if !value
                    .as_array()
                    .is_some_and(|items| items.iter().all(Value::is_string))
                {
                    errors.push(format!("{key} 应是字符串数组"));
                }
            }
            "constant" | "enabled" | "selective" => {
                if !value.is_boolean() {
                    errors.push(format!("{key} 应是 true/false"));
                }
            }
            "insertion_order" => {
                if value.as_i64().is_none() {
                    errors.push(format!("{key} 应是整数"));
                }
            }
            _ => {
                if !value.is_string() {
                    errors.push(format!("{key} 应是字符串"));
                }
            }
        }
    }
    errors
}

fn needs_keys(fields: &Map<String, Value>, entry: Option<&WorldEntry>) -> bool {
    let constant = fields
        .get("constant")
        .and_then(Value::as_bool)
        .unwrap_or_else(|| entry.is_some_and(|item| item.constant));
    let enabled = fields
        .get("enabled")
        .and_then(Value::as_bool)
        .unwrap_or_else(|| entry.is_none_or(|item| item.enabled));
    let keys = fields
        .get("keys")
        .and_then(Value::as_array)
        .map(|items| !items.is_empty())
        .unwrap_or_else(|| entry.is_some_and(|item| !item.keys.is_empty()));
    enabled && !constant && !keys
}

/// 解析模型产出的世界书修改数组（只列要改的条目，`keep` 忽略）。
pub fn parse_book_edits(
    element: &Value,
    entries: &[WorldEntry],
) -> std::result::Result<Vec<BookEdit>, String> {
    let Some(items) = element.as_array() else {
        return Err("应是 JSON 数组".into());
    };
    let mut errors = Vec::new();
    let mut edits = Vec::new();

    for item in items {
        let Some(obj) = item.as_object() else {
            errors.push("每项应是对象".into());
            continue;
        };
        let action = obj
            .get("action")
            .and_then(Value::as_str)
            .unwrap_or_default();
        let reason = obj
            .get("reason")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned();
        let mut fields = Map::new();
        for (key, value) in obj {
            if FIELDS.contains(&key.as_str()) {
                fields.insert(key.clone(), value.clone());
            }
        }
        errors.extend(field_errors(&fields));

        match action {
            "keep" => {}
            "add" => {
                let content = fields
                    .get("content")
                    .and_then(Value::as_str)
                    .unwrap_or_default();
                let comment = fields
                    .get("comment")
                    .and_then(Value::as_str)
                    .unwrap_or_default();
                if content.trim().is_empty() {
                    errors.push("新增条目缺 content".into());
                }
                if comment.trim().is_empty() {
                    errors.push("新增条目缺 comment".into());
                }
                if needs_keys(&fields, None) {
                    errors.push(format!("新增条目「{comment}」不是常驻，要给 keys"));
                }
                edits.push(BookEdit {
                    action: "add".into(),
                    index: None,
                    comment: String::new(),
                    hash: 0,
                    fields,
                    reason,
                });
            }
            "edit" | "drop" => {
                let raw_index = obj.get("index").and_then(Value::as_i64);
                let valid_entry = raw_index
                    .and_then(|idx| usize::try_from(idx).ok())
                    .and_then(|idx| entries.get(idx).map(|entry| (idx, entry)));
                let Some((index, entry)) = valid_entry else {
                    let max = entries.len().saturating_sub(1);
                    let display = raw_index
                        .map(|v| v.to_string())
                        .unwrap_or_else(|| "null".into());
                    errors.push(format!("条目序号 {display} 不存在（0-{max}）"));
                    continue;
                };
                let name = format!("条目 {index}「{}」", entry.comment);
                let orig_prefix = special_prefix(&entry.comment);
                if action == "drop" && orig_prefix.is_some() {
                    errors.push(format!("{name} 是变量规则，不能关"));
                }
                if action == "edit" {
                    if fields.is_empty() {
                        errors.push(format!("{name} 没给要改的字段"));
                    }
                    if orig_prefix.is_some()
                        && fields.get("enabled").and_then(Value::as_bool) == Some(false)
                    {
                        errors.push(format!("{name} 是变量规则，不能关"));
                    }
                    if let (Some(orig), Some(renamed)) = (
                        orig_prefix.as_deref(),
                        fields.get("comment").and_then(Value::as_str),
                    ) {
                        if special_prefix(renamed).as_deref() != Some(orig) {
                            errors.push(format!("{name} 名字里的 {orig} 前缀不能去掉"));
                        }
                    }
                    if needs_keys(&fields, Some(entry)) {
                        errors.push(format!("{name} 改完不是常驻却没有 keys"));
                    }
                }
                edits.push(BookEdit {
                    action: action.to_owned(),
                    index: Some(index),
                    comment: entry.comment.clone(),
                    hash: java_string_hash(&entry.content),
                    fields: if action == "drop" { Map::new() } else { fields },
                    reason,
                });
            }
            _ => errors.push(format!("action 只能是 keep/edit/drop/add：{action}")),
        }
    }

    let mut counts: BTreeMap<usize, usize> = BTreeMap::new();
    for edit in &edits {
        if let Some(idx) = edit.index {
            *counts.entry(idx).or_insert(0) += 1;
        }
    }
    for (idx, count) in counts {
        if count > 1 {
            errors.push(format!("条目 {idx} 出现了两次"));
        }
    }

    if !errors.is_empty() {
        let mut unique = Vec::new();
        for err in errors {
            if !unique.contains(&err) {
                unique.push(err);
            }
        }
        return Err(unique.join("；"));
    }
    Ok(edits)
}

fn entry_from_raw(raw: &Map<String, Value>) -> Option<WorldEntry> {
    parse_world_entries(&[Value::Object(raw.clone())])
        .into_iter()
        .next()
}

fn raw_map_of(entry: &WorldEntry) -> Map<String, Value> {
    if let Some(obj) = entry.raw.as_object() {
        return obj.clone();
    }
    let mut map = Map::new();
    if let Some(id) = entry.id {
        map.insert("id".into(), json!(id));
    }
    map.insert("comment".into(), json!(entry.comment));
    map.insert("keys".into(), json!(entry.keys));
    map.insert("secondary_keys".into(), json!(entry.secondary_keys));
    map.insert("content".into(), json!(entry.content));
    map.insert("enabled".into(), json!(entry.enabled));
    map.insert("constant".into(), json!(entry.constant));
    map.insert("selective".into(), json!(entry.selective));
    map.insert("insertion_order".into(), json!(entry.insertion_order));
    map.insert("position".into(), json!(entry.position));
    map
}

fn added_raw(entries: &[WorldEntry], fields: &Map<String, Value>) -> Map<String, Value> {
    let next_id = entries
        .iter()
        .filter_map(|entry| entry.id)
        .max()
        .map(|id| id + 1)
        .unwrap_or_else(|| entries.len() as i64 + 1);
    let mut map = Map::new();
    map.insert("id".into(), json!(next_id));
    map.insert("keys".into(), json!([]));
    map.insert("enabled".into(), json!(true));
    map.insert("constant".into(), json!(false));
    map.insert("insertion_order".into(), json!(100));
    map.insert("position".into(), json!("before_char"));
    for (key, value) in fields {
        map.insert(key.clone(), value.clone());
    }
    map
}

/// 将改造改动非破坏性地套用到世界书副本；按序号 + 名字 + 内容哈希核对，
/// 对不上原书的条目自动跳过；`drop` 只关停保留序号，`add` 追加在末尾。
#[must_use]
pub fn apply_book_edits(book: Option<&CharacterBook>, edits: &[BookEdit]) -> Option<CharacterBook> {
    if edits.is_empty() {
        return book.cloned();
    }
    let mut entries = book.map(|b| b.entries.clone()).unwrap_or_default();

    for edit in edits {
        match edit.action.as_str() {
            "add" => {
                let raw = added_raw(&entries, &edit.fields);
                if let Some(entry) = entry_from_raw(&raw) {
                    entries.push(entry);
                }
            }
            "drop" | "edit" => {
                let Some(index) = edit.index else {
                    continue;
                };
                let Some(entry) = entries.get(index) else {
                    continue;
                };
                if entry.comment != edit.comment || java_string_hash(&entry.content) != edit.hash {
                    continue;
                }
                let mut raw = raw_map_of(entry);
                if edit.action == "drop" {
                    raw.insert("enabled".into(), Value::Bool(false));
                } else {
                    for (key, value) in &edit.fields {
                        raw.insert(key.clone(), value.clone());
                    }
                }
                if let Some(updated) = entry_from_raw(&raw) {
                    entries[index] = updated;
                }
            }
            _ => {}
        }
    }

    let mut out = book.cloned().unwrap_or(CharacterBook {
        name: String::new(),
        entries: Vec::new(),
        scan_depth: 0,
        token_budget: 0,
        recursive: false,
    });
    out.entries = entries;
    Some(out)
}

fn edit_to_object(edit: &BookEdit) -> Map<String, Value> {
    let mut obj = edit.fields.clone();
    obj.insert("action".into(), Value::String(edit.action.clone()));
    if let Some(index) = edit.index {
        obj.insert("index".into(), json!(index));
    }
    obj.insert("reason".into(), Value::String(edit.reason.clone()));
    obj
}

/// 回修时在已有改动上继续合并：下标 `>= entries.len()` 的项指向此前追加的新条目；
/// 合并完统一再过一次 [`parse_book_edits`] 校验。
pub fn merge_book_edits(
    previous: &[BookEdit],
    fix: &Value,
    entries: &[WorldEntry],
) -> std::result::Result<Vec<BookEdit>, String> {
    let Some(items) = fix.as_array() else {
        return Err("book 应是 JSON 数组".into());
    };
    let mut by_index: BTreeMap<usize, Map<String, Value>> = previous
        .iter()
        .filter_map(|edit| edit.index.map(|idx| (idx, edit_to_object(edit))))
        .collect();
    let mut adds: Vec<Option<Map<String, Value>>> = previous
        .iter()
        .filter(|edit| edit.action == "add")
        .map(|edit| Some(edit_to_object(edit)))
        .collect();
    let mut errors = Vec::new();

    for item in items {
        let Some(obj) = item.as_object() else {
            errors.push("每项应是对象".into());
            continue;
        };
        let action = obj
            .get("action")
            .and_then(Value::as_str)
            .unwrap_or_default();
        if action == "add" {
            adds.push(Some(obj.clone()));
            continue;
        }
        if action != "edit" && action != "drop" {
            continue;
        }
        let raw_idx = obj.get("index").and_then(Value::as_i64);
        let max = entries.len() + adds.len();
        let Some(index) = raw_idx
            .and_then(|v| usize::try_from(v).ok())
            .filter(|&v| v < max)
        else {
            let disp = raw_idx
                .map(|v| v.to_string())
                .unwrap_or_else(|| "null".into());
            errors.push(format!(
                "条目序号 {disp} 不存在（0-{}）",
                max.saturating_sub(1)
            ));
            continue;
        };
        if index >= entries.len() {
            let slot = index - entries.len();
            let Some(existing) = adds[slot].take() else {
                errors.push(format!("条目 {index} 已经去掉了"));
                continue;
            };
            if action != "drop" {
                let mut merged = existing;
                for (key, value) in obj {
                    if FIELDS.contains(&key.as_str()) || key == "reason" {
                        merged.insert(key.clone(), value.clone());
                    }
                }
                adds[slot] = Some(merged);
            }
        } else if action == "edit"
            && by_index
                .get(&index)
                .and_then(|prev| prev.get("action"))
                .and_then(Value::as_str)
                == Some("edit")
        {
            let mut merged = by_index.remove(&index).unwrap_or_default();
            for (key, value) in obj {
                merged.insert(key.clone(), value.clone());
            }
            by_index.insert(index, merged);
        } else {
            by_index.insert(index, obj.clone());
        }
    }

    if !errors.is_empty() {
        return Err(errors.join("；"));
    }

    let mut combined: Vec<Value> = by_index.into_values().map(Value::Object).collect();
    for item in adds.into_iter().flatten() {
        combined.push(Value::Object(item));
    }
    parse_book_edits(&Value::Array(combined), entries)
}

#[must_use]
pub fn describe_book_edits(edits: &[BookEdit]) -> String {
    edits
        .iter()
        .map(|edit| {
            let changed: Vec<&str> = edit.fields.keys().map(String::as_str).collect();
            let headline = match edit.action.as_str() {
                "add" => format!(
                    "+ 新增「{}」",
                    edit.fields
                        .get("comment")
                        .and_then(Value::as_str)
                        .unwrap_or_default()
                ),
                "drop" => format!(
                    "- 关闭 {}「{}」",
                    edit.index.map(|i| i.to_string()).unwrap_or_default(),
                    edit.comment
                ),
                _ => format!(
                    "~ 改 {}「{}」：{}",
                    edit.index.map(|i| i.to_string()).unwrap_or_default(),
                    edit.comment,
                    changed.join("、")
                ),
            };
            if edit.reason.trim().is_empty() {
                headline
            } else {
                format!("{headline}\n   {}", edit.reason)
            }
        })
        .collect::<Vec<_>>()
        .join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::card::parse_world_entries;

    fn sample_entries() -> Vec<WorldEntry> {
        parse_world_entries(&[
            json!({
                "id": 1,
                "comment": "世界观背景",
                "keys": ["背景"],
                "content": "古老的港城。",
                "enabled": true,
                "constant": false
            }),
            json!({
                "id": 2,
                "comment": "[mvu_update] 属性规则",
                "keys": [],
                "content": "更新生命值",
                "enabled": true,
                "constant": true
            }),
            json!({
                "id": 3,
                "comment": "旧格式说明",
                "keys": [],
                "content": "使用 <game> 标签",
                "enabled": true,
                "constant": true
            }),
        ])
    }

    #[test]
    fn parse_validates_fields_special_entries_keys_and_duplicates() {
        let entries = sample_entries();
        let parsed = parse_book_edits(
            &json!([
                { "index": 0, "action": "keep", "reason": "没问题" },
                { "index": 2, "action": "edit", "content": "改用 <content> 标签", "keys": ["规则"], "constant": false, "reason": "统一标签" },
                { "action": "add", "comment": "港口规则", "content": "夜里戒严。", "keys": ["港口", "宵禁"], "reason": "补设定" }
            ]),
            &entries,
        )
        .unwrap();
        assert_eq!(parsed.len(), 2);
        assert_eq!(parsed[0].action, "edit");
        assert_eq!(parsed[0].hash, java_string_hash("使用 <game> 标签"));
        assert_eq!(parsed[1].action, "add");

        // 不能关 [mvu_update] 条目，不能重复序号，非常驻禁用必须有 keys
        assert!(parse_book_edits(&json!([{ "index": 1, "action": "drop" }]), &entries).is_err());
        assert!(parse_book_edits(
            &json!([{ "index": 1, "action": "edit", "comment": "换个名字" }]),
            &entries
        )
        .is_err());
        assert!(parse_book_edits(
            &json!([
                { "index": 0, "action": "drop" },
                { "index": 0, "action": "edit", "content": "x" }
            ]),
            &entries
        )
        .is_err());
        assert!(parse_book_edits(
            &json!([{ "action": "add", "comment": "新条", "content": "正文" }]),
            &entries
        )
        .is_err());
    }

    #[test]
    fn apply_preserves_index_skips_stale_hash_and_appends_add() {
        let entries = sample_entries();
        let book = CharacterBook {
            name: "测试书".into(),
            entries: entries.clone(),
            scan_depth: 4,
            token_budget: 2048,
            recursive: false,
        };
        let edits = parse_book_edits(
            &json!([
                { "index": 0, "action": "edit", "content": "新的港城设定", "reason": "精简" },
                { "index": 2, "action": "drop", "reason": "过时" },
                { "action": "add", "comment": "酒馆", "content": "水手常来。", "keys": ["酒馆"] }
            ]),
            &entries,
        )
        .unwrap();

        let applied = apply_book_edits(Some(&book), &edits).unwrap();
        assert_eq!(applied.entries.len(), 4);
        assert_eq!(applied.entries[0].content, "新的港城设定");
        assert!(!applied.entries[2].enabled);
        assert_eq!(applied.entries[2].comment, "旧格式说明");
        assert_eq!(applied.entries[3].comment, "酒馆");
        assert_eq!(applied.entries[3].id, Some(4));

        // 若原书第 0 条内容改过导致 hash 对不上，则跳过该 edit
        let mut stale_book = book.clone();
        stale_book.entries[0].content = "被别人改过的正文".into();
        let partial = apply_book_edits(Some(&stale_book), &edits).unwrap();
        assert_eq!(partial.entries[0].content, "被别人改过的正文");
        assert!(!partial.entries[2].enabled);
    }

    #[test]
    fn merge_combines_edits_and_allows_dropping_prior_add() {
        let entries = sample_entries();
        let first = parse_book_edits(
            &json!([
                { "index": 0, "action": "edit", "content": "第一次修改", "reason": "r1" },
                { "action": "add", "comment": "临时加的", "content": "待删", "keys": ["临时"] }
            ]),
            &entries,
        )
        .unwrap();

        let merged = merge_book_edits(
            &first,
            &json!([
                { "index": 0, "action": "edit", "keys": ["港城", "码头"], "reason": "补关键词" },
                { "index": 3, "action": "drop" }
            ]),
            &entries,
        )
        .unwrap();
        assert_eq!(merged.len(), 1);
        assert_eq!(merged[0].fields["content"], "第一次修改");
        assert_eq!(merged[0].fields["keys"], json!(["港城", "码头"]));
        let summary = describe_book_edits(&merged);
        assert!(summary.contains("世界观背景"));
        assert!(summary.contains("补关键词"));
    }
}
