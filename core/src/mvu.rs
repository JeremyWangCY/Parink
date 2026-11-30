use std::collections::{BTreeMap, HashMap, VecDeque};
use std::hash::{Hash, Hasher};
use std::sync::{Mutex, OnceLock};

use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Number, Value};

use crate::model::PromptMessage;
use crate::{CoreError, Result};

pub const STAT: &str = "stat_data";
pub const PLACEHOLDER: &str = "<StatusPlaceHolderImpl/>";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Op {
    pub op: String,
    pub path: String,
    pub value: Option<Value>,
    pub from: Option<String>,
}

#[derive(Debug, Clone)]
pub struct Applied {
    pub stat: Value,
    pub failures: Vec<String>,
}

pub fn enabled(book: Option<&crate::model::CharacterBook>, openings: &[String]) -> bool {
    book.map(|book| {
        book.entries
            .iter()
            .any(|entry| crate::worldbook::is_mvu_update(entry) || is_initvar_entry(&entry.comment))
    })
    .unwrap_or(false)
        || openings
            .iter()
            .any(|opening| initvar_pattern().is_match(opening))
}

fn is_initvar_entry(comment: &str) -> bool {
    comment.trim_start().to_lowercase().starts_with("[initvar]")
}

pub fn rules(book: Option<&crate::model::CharacterBook>) -> Vec<String> {
    crate::worldbook::mvu_rules(book)
}

pub fn initial(book: Option<&crate::model::CharacterBook>, opening: &str) -> Option<Value> {
    if let Some(caps) = initvar_pattern().captures(opening) {
        if let Some(object) = parse_object(caps.get(1)?.as_str()) {
            return Some(object);
        }
    }
    let book = book?;
    let mut merged = Map::new();
    for entry in &book.entries {
        if !is_initvar_entry(&entry.comment) {
            continue;
        }
        if let Some(Value::Object(obj)) = parse_object(&crate::worldbook::content(entry)) {
            merge_objects(&mut merged, obj);
        }
    }
    (!merged.is_empty()).then_some(Value::Object(merged))
}

fn merge_objects(target: &mut Map<String, Value>, incoming: Map<String, Value>) {
    for (key, value) in incoming {
        match (target.get_mut(&key), value) {
            (Some(Value::Object(existing)), Value::Object(next)) => merge_objects(existing, next),
            (_, next) => {
                target.insert(key, next);
            }
        }
    }
}

fn parse_object(text: &str) -> Option<Value> {
    let trimmed = text.trim();
    if trimmed.is_empty() {
        return None;
    }
    if let Ok(value) = serde_json::from_str::<Value>(trimmed) {
        if value.is_object() {
            return Some(value);
        }
    }
    let cleaned = strip_json5_syntax(trimmed);
    if let Ok(value) = serde_json::from_str::<Value>(&cleaned) {
        if value.is_object() {
            return Some(value);
        }
    }
    parse_yaml_object(trimmed)
}

/// 去掉 JSON5 常见的 `//`、`/* */` 注释与尾逗号（不破坏引号内部内容）。
fn strip_json5_syntax(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = String::with_capacity(input.len());
    let mut i = 0;
    let mut in_string = false;
    let mut escaped = false;
    while i < bytes.len() {
        let ch = input[i..].chars().next().unwrap();
        let ch_len = ch.len_utf8();
        if in_string {
            out.push(ch);
            if escaped {
                escaped = false;
            } else if ch == '\\' {
                escaped = true;
            } else if ch == '"' {
                in_string = false;
            }
            i += ch_len;
            continue;
        }
        if ch == '"' {
            in_string = true;
            out.push(ch);
            i += ch_len;
            continue;
        }
        if ch == '/' && i + 1 < bytes.len() && bytes[i + 1] == b'/' {
            i += 2;
            while i < bytes.len() && bytes[i] != b'\n' {
                i += 1;
            }
            continue;
        }
        if ch == '/' && i + 1 < bytes.len() && bytes[i + 1] == b'*' {
            i += 2;
            while i + 1 < bytes.len() && !(bytes[i] == b'*' && bytes[i + 1] == b'/') {
                i += 1;
            }
            i = (i + 2).min(bytes.len());
            continue;
        }
        out.push(ch);
        i += ch_len;
    }
    // 去掉紧邻 `}` 或 `]` 前的尾逗号
    let mut result = String::with_capacity(out.len());
    let chars: Vec<char> = out.chars().collect();
    let mut idx = 0;
    let mut str_mode = false;
    let mut esc = false;
    while idx < chars.len() {
        let c = chars[idx];
        if str_mode {
            result.push(c);
            if esc {
                esc = false;
            } else if c == '\\' {
                esc = true;
            } else if c == '"' {
                str_mode = false;
            }
            idx += 1;
            continue;
        }
        if c == '"' {
            str_mode = true;
            result.push(c);
            idx += 1;
            continue;
        }
        if c == ',' {
            let mut look = idx + 1;
            while look < chars.len() && chars[look].is_whitespace() {
                look += 1;
            }
            if look < chars.len() && (chars[look] == '}' || chars[look] == ']') {
                idx += 1;
                continue;
            }
        }
        result.push(c);
        idx += 1;
    }
    result
}

/// 轻量缩进 YAML 解析器：覆盖社区 MVU `[initvar]` 条目常见的嵌套键值、列表、标量与行内 JSON。
fn parse_yaml_object(input: &str) -> Option<Value> {
    let lines: Vec<(usize, &str)> = input
        .lines()
        .filter_map(|raw| {
            let trimmed_end = raw.trim_end();
            let stripped = strip_yaml_comment(trimmed_end).trim_end();
            let trimmed = stripped.trim_start();
            if trimmed.is_empty() || trimmed == "---" || trimmed == "..." {
                return None;
            }
            let indent = stripped.len() - trimmed.len();
            Some((indent, trimmed))
        })
        .collect();
    if lines.is_empty() {
        return None;
    }
    let mut pos = 0;
    let min_indent = lines[0].0;
    let parsed = parse_yaml_block(&lines, &mut pos, min_indent)?;
    match parsed {
        Value::Object(ref map) if !map.is_empty() => Some(parsed),
        _ => None,
    }
}

fn strip_yaml_comment(line: &str) -> &str {
    let mut quote: Option<char> = None;
    let mut prev_space = true;
    for (idx, ch) in line.char_indices() {
        if let Some(q) = quote {
            if ch == q {
                quote = None;
            }
        } else {
            if ch == '\'' || ch == '"' {
                quote = Some(ch);
            } else if ch == '#' && prev_space {
                return &line[..idx];
            }
        }
        prev_space = ch.is_whitespace();
    }
    line
}

fn parse_yaml_block(lines: &[(usize, &str)], pos: &mut usize, min_indent: usize) -> Option<Value> {
    if *pos >= lines.len() || lines[*pos].0 < min_indent {
        return None;
    }
    let indent = lines[*pos].0;
    if lines[*pos].1.starts_with("- ") || lines[*pos].1 == "-" {
        let mut items = Vec::new();
        while *pos < lines.len() && lines[*pos].0 == indent {
            let text = lines[*pos].1;
            let Some(rest) = text.strip_prefix('-').map(str::trim_start) else {
                break;
            };
            *pos += 1;
            if rest.is_empty() {
                if *pos < lines.len() && lines[*pos].0 > indent {
                    if let Some(child) = parse_yaml_block(lines, pos, indent + 1) {
                        items.push(child);
                    }
                } else {
                    items.push(Value::Null);
                }
            } else if let Some((k, v)) = split_yaml_kv(rest) {
                let mut obj = Map::new();
                if v.is_empty() && *pos < lines.len() && lines[*pos].0 > indent {
                    if let Some(child) = parse_yaml_block(lines, pos, indent + 1) {
                        obj.insert(k, child);
                    }
                } else {
                    obj.insert(k, parse_yaml_scalar(v));
                }
                while *pos < lines.len() && lines[*pos].0 > indent {
                    let sub_indent = lines[*pos].0;
                    if let Some((sk, sv)) = split_yaml_kv(lines[*pos].1) {
                        *pos += 1;
                        if sv.is_empty() && *pos < lines.len() && lines[*pos].0 > sub_indent {
                            if let Some(child) = parse_yaml_block(lines, pos, sub_indent + 1) {
                                obj.insert(sk, child);
                            }
                        } else {
                            obj.insert(sk, parse_yaml_scalar(sv));
                        }
                    } else {
                        break;
                    }
                }
                items.push(Value::Object(obj));
            } else {
                items.push(parse_yaml_scalar(rest));
            }
        }
        return Some(Value::Array(items));
    }

    let mut map = Map::new();
    while *pos < lines.len() && lines[*pos].0 == indent {
        let Some((key, val)) = split_yaml_kv(lines[*pos].1) else {
            break;
        };
        *pos += 1;
        if val.is_empty() {
            if *pos < lines.len() && lines[*pos].0 > indent {
                let child = parse_yaml_block(lines, pos, indent + 1).unwrap_or(Value::Null);
                map.insert(key, child);
            } else {
                map.insert(key, Value::Null);
            }
        } else {
            map.insert(key, parse_yaml_scalar(val));
        }
    }
    Some(Value::Object(map))
}

fn split_yaml_kv(line: &str) -> Option<(String, &str)> {
    let mut quote: Option<char> = None;
    for (idx, ch) in line.char_indices() {
        if let Some(q) = quote {
            if ch == q {
                quote = None;
            }
        } else if ch == '\'' || ch == '"' {
            quote = Some(ch);
        } else if ch == ':' {
            let after = &line[idx + 1..];
            if after.is_empty() || after.starts_with(char::is_whitespace) {
                let key = unquote_yaml(line[..idx].trim());
                if key.is_empty() {
                    return None;
                }
                return Some((key, after.trim()));
            }
        }
    }
    None
}

fn unquote_yaml(s: &str) -> String {
    if s.len() >= 2
        && ((s.starts_with('\'') && s.ends_with('\'')) || (s.starts_with('"') && s.ends_with('"')))
    {
        s[1..s.len() - 1].to_owned()
    } else {
        s.to_owned()
    }
}

fn parse_yaml_scalar(raw: &str) -> Value {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed == "null" || trimmed == "~" {
        return Value::Null;
    }
    if trimmed == "true" {
        return Value::Bool(true);
    }
    if trimmed == "false" {
        return Value::Bool(false);
    }
    if (trimmed.starts_with('{') && trimmed.ends_with('}'))
        || (trimmed.starts_with('[') && trimmed.ends_with(']'))
        || (trimmed.starts_with('"') && trimmed.ends_with('"'))
    {
        if let Ok(v) = serde_json::from_str::<Value>(trimmed) {
            return v;
        }
        let cleaned = strip_json5_syntax(trimmed);
        if let Ok(v) = serde_json::from_str::<Value>(&cleaned) {
            return v;
        }
    }
    if trimmed.len() >= 2 && trimmed.starts_with('\'') && trimmed.ends_with('\'') {
        return Value::String(trimmed[1..trimmed.len() - 1].replace("''", "'"));
    }
    if let Ok(i) = trimmed.parse::<i64>() {
        return Value::Number(Number::from(i));
    }
    if let Ok(f) = trimmed.parse::<f64>() {
        if let Some(n) = Number::from_f64(f) {
            return Value::Number(n);
        }
    }
    Value::String(trimmed.to_owned())
}

pub fn strip(text: &str) -> String {
    if !text.contains('<') {
        return text.to_owned();
    }
    let mut out = text.to_owned();
    out = initvar_pattern().replace_all(&out, "").into_owned();
    out = update_pattern().replace_all(&out, "").into_owned();
    out = out.replace(PLACEHOLDER, "");
    if out == text {
        return out;
    }
    static BLANK_RE: OnceLock<Regex> = OnceLock::new();
    let blank = BLANK_RE.get_or_init(|| Regex::new(r"(?m)(?:[ \t]*\r?\n){3,}").unwrap());
    blank.replace_all(&out, "\n\n").trim().to_owned()
}

pub fn with_placeholder(text: &str) -> String {
    if text.contains(PLACEHOLDER) {
        text.to_owned()
    } else {
        format!("{text}\n\n{PLACEHOLDER}")
    }
}

pub fn for_prompt(text: &str) -> String {
    strip(&text.replace(PLACEHOLDER, "")).trim_end().to_owned()
}

/// 每楼正文 → 提示词文本 的缓存（对齐 Kotlin `TurnCache`）。
///
/// 一楼几万字时 [`for_prompt`] 要跑整段正则；长对话每次装配提示词、每次查书扫历史都会把
/// 整段历史重新转一遍，叠加起来就是平方级开销。这里按**消息 id + 内容哈希**缓存结果：
/// 正文没改就直接命中，改过才重算，并用 `capacity` 封顶不会无限增长。
pub struct PromptTextCache {
    capacity: usize,
    inner: Mutex<CacheInner>,
}

#[derive(Default)]
struct CacheInner {
    entries: HashMap<i64, (u64, String)>,
    order: VecDeque<i64>,
}

impl Default for PromptTextCache {
    fn default() -> Self {
        Self::new(4096)
    }
}

impl PromptTextCache {
    pub fn new(capacity: usize) -> Self {
        Self {
            capacity: capacity.max(1),
            inner: Mutex::new(CacheInner::default()),
        }
    }

    /// 命中就直接拿缓存，未命中（或正文改过）重算并写回。
    ///
    /// `message_id <= 0` 表示"还不是已落盘的消息"，不缓存，只算。
    pub fn for_prompt(&self, message_id: i64, text: &str) -> String {
        let tag = hash_text(text);
        if message_id <= 0 {
            return for_prompt(text);
        }
        let Ok(inner) = self.inner.lock() else {
            return for_prompt(text);
        };
        if let Some((cached_tag, cached)) = inner.entries.get(&message_id) {
            if *cached_tag == tag {
                return cached.clone();
            }
        }
        drop(inner);
        let computed = for_prompt(text);
        if let Ok(mut inner) = self.inner.lock() {
            inner.entries.insert(message_id, (tag, computed.clone()));
            inner.order.retain(|id| *id != message_id);
            inner.order.push_back(message_id);
            while inner.order.len() > self.capacity {
                if let Some(evicted) = inner.order.pop_front() {
                    inner.entries.remove(&evicted);
                }
            }
        }
        computed
    }

    pub fn clear(&self) {
        if let Ok(mut inner) = self.inner.lock() {
            inner.entries.clear();
            inner.order.clear();
        }
    }

    pub fn len(&self) -> usize {
        self.inner
            .lock()
            .map(|inner| inner.entries.len())
            .unwrap_or(0)
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }
}

fn hash_text(text: &str) -> u64 {
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    text.hash(&mut hasher);
    hasher.finish()
}

/// 进程内共享实例：提示词装配、查书扫历史都用它，跨请求复用避免重复解析。
pub fn shared_prompt_cache() -> &'static PromptTextCache {
    static CACHE: OnceLock<PromptTextCache> = OnceLock::new();
    CACHE.get_or_init(PromptTextCache::default)
}

pub fn inline_operations(text: &str) -> Option<Vec<Op>> {
    let blocks: Vec<String> = update_pattern()
        .find_iter(text)
        .map(|value| value.as_str().to_owned())
        .collect();
    if blocks.is_empty() {
        return None;
    }
    let ops: Vec<Op> = blocks
        .iter()
        .flat_map(|block| patch(block).or_else(|| commands(block)).unwrap_or_default())
        .collect();
    if ops.is_empty() {
        None
    } else {
        Some(ops)
    }
}

pub fn request(
    rules: &[String],
    stat: &Value,
    story: &str,
    feedback: Option<&str>,
) -> Vec<PromptMessage> {
    let mut context = Vec::new();
    if !rules.is_empty() {
        context.push(format!("【人物卡变量更新规则】\n{}", rules.join("\n\n")));
    }
    context.push(format!(
        "【当前变量快照】\n{}",
        serde_json::to_string_pretty(&without_meta(stat)).unwrap_or_default()
    ));
    context.push(format!("【正文】\n{story}"));
    if let Some(feedback) = feedback {
        context.push(format!(
            "【上一次提交未通过】\n{feedback}\n请修正后重新输出完整的 JSONPatch。"
        ));
    }
    vec![PromptMessage::user(context.join("\n\n"))]
}

pub fn parse_reply(text: &str) -> Result<Vec<Op>> {
    if let Some(ops) = patch(text) {
        return Ok(ops);
    }
    if let (Some(start), Some(end)) = (text.find('['), text.rfind(']')) {
        if start < end {
            if let Some(ops) = operations(&text[start..=end]) {
                return Ok(ops);
            }
        }
    }
    Err(CoreError::Invalid("没有找到 JSONPatch".into()))
}

pub fn apply(stat: &Value, ops: &[Op]) -> Applied {
    let strict = stat
        .get("$meta")
        .and_then(|value| value.get("strictSet"))
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let mut root = stat.clone();
    let mut failures = Vec::new();
    for op in ops {
        let result = (|| -> Result<Value> {
            match op.op.as_str() {
                "replace" => {
                    let path = segments(&op.path)?;
                    let value = op
                        .value
                        .clone()
                        .ok_or_else(|| CoreError::Invalid("replace 缺 value".into()))?;
                    edit(root.clone(), &path, |current| {
                        typed(current, value.clone(), strict)
                    })
                }
                "add" | "insert" => {
                    let path = segments(&op.path)?;
                    let value = op
                        .value
                        .clone()
                        .ok_or_else(|| CoreError::Invalid("insert 缺 value".into()))?;
                    insert(root.clone(), &path, value)
                }
                "delta" => {
                    let path = segments(&op.path)?;
                    let value = op
                        .value
                        .clone()
                        .ok_or_else(|| CoreError::Invalid("delta 缺 value".into()))?;
                    edit(root.clone(), &path, |current| delta(current, &value))
                }
                "remove" => Ok(remove(root.clone(), &segments(&op.path)?).0),
                "move" => {
                    let from = segments(
                        op.from
                            .as_deref()
                            .ok_or_else(|| CoreError::Invalid("move 缺 from".into()))?,
                    )?;
                    let (rest, moved) = remove(root.clone(), &from);
                    insert(rest, &segments(&op.path)?, moved)
                }
                _ => Err(CoreError::Invalid("不支持的 op".into())),
            }
        })();
        match result {
            Ok(next) => root = next,
            Err(error) => failures.push(format!("{} {}：{error}", op.op, op.path)),
        }
    }
    Applied {
        stat: root,
        failures,
    }
}

pub fn changes(before: Option<&Value>, after: Option<&Value>) -> Option<String> {
    let before = before?;
    let after = after?;
    let mut lines = Vec::new();
    walk_changes(Some(before), after, "", &mut lines);
    if lines.is_empty() {
        return None;
    }
    let mut size = 0usize;
    let mut kept = Vec::new();
    for line in lines {
        size += line.len();
        if size > 6000 {
            break;
        }
        kept.push(line);
    }
    Some(format!(
        "【上一轮变量变化】上一轮结算后发生变化的变量及最新值（路径相对于 stat_data），其余变量未变。写本轮正文时以此为准。\n{}",
        kept.join("\n")
    ))
}

fn walk_changes(old: Option<&Value>, new: &Value, path: &str, lines: &mut Vec<String>) {
    let old_object = old.and_then(Value::as_object);
    let new_object = new.as_object();
    if let Some(new_object) = new_object {
        let mut keys: Vec<String> = new_object.keys().cloned().collect();
        if let Some(old_object) = old_object {
            for key in old_object.keys() {
                if !keys.contains(key) {
                    keys.push(key.clone());
                }
            }
        }
        for key in keys {
            if key.starts_with('$') || key.starts_with("__") {
                continue;
            }
            let next = new_object.get(&key);
            let previous = old_object.and_then(|object| object.get(&key));
            let pointer = format!("{path}/{}", key.replace('~', "~0").replace('/', "~1"));
            if let (Some(next @ Value::Object(_)), Some(previous @ Value::Object(_))) =
                (next, previous)
            {
                walk_changes(Some(previous), next, &pointer, lines);
            } else if next != previous {
                let value = next
                    .map(|value| {
                        let text = value.to_string();
                        if text.chars().count() > 100 {
                            format!("{}…（已截断）", text.chars().take(100).collect::<String>())
                        } else {
                            text
                        }
                    })
                    .unwrap_or_else(|| "（已删除）".into());
                lines.push(format!("{pointer} = {value}"));
            }
        }
    }
}

pub fn without_meta(stat: &Value) -> Value {
    match stat {
        Value::Object(object) => Value::Object(
            object
                .iter()
                .filter(|(key, _)| !key.starts_with('$'))
                .map(|(key, value)| (key.clone(), strip_meta(value)))
                .collect(),
        ),
        _ => stat.clone(),
    }
}

fn strip_meta(value: &Value) -> Value {
    match value {
        Value::Object(object) => without_meta(&Value::Object(object.clone())),
        Value::Array(items) => Value::Array(items.iter().map(strip_meta).collect()),
        _ => value.clone(),
    }
}

pub fn macro_values(stat: Option<&Value>) -> BTreeMap<String, String> {
    let mut out = BTreeMap::new();
    let Some(stat) = stat else {
        return out;
    };
    fn walk(path: &str, value: &Value, out: &mut BTreeMap<String, String>) {
        match value {
            Value::Object(object) => {
                for (key, child) in object {
                    if key.starts_with('$') {
                        continue;
                    }
                    let next = if path.is_empty() {
                        key.clone()
                    } else {
                        format!("{path}.{key}")
                    };
                    walk(&next, child, out);
                }
            }
            Value::Array(items) if described(items) => {
                out.insert(
                    path.to_owned(),
                    items[0].as_str().unwrap_or_default().to_owned().or_string(),
                );
            }
            Value::Array(_) => {
                out.insert(path.to_owned(), value.to_string());
            }
            Value::String(text) => {
                out.insert(path.to_owned(), text.clone());
            }
            Value::Number(number) => {
                out.insert(path.to_owned(), number.to_string());
            }
            Value::Bool(value) => {
                out.insert(path.to_owned(), value.to_string());
            }
            _ => {}
        }
    }
    if let Value::Object(object) = stat {
        for (key, value) in object {
            if !key.starts_with('$') {
                walk(key, value, &mut out);
            }
        }
    }
    out
}

trait StringOr {
    fn or_string(self) -> String;
}
impl StringOr for String {
    fn or_string(self) -> String {
        self
    }
}

fn described(items: &[Value]) -> bool {
    items.len() == 2 && items[1].is_string()
}

pub fn stat_from_variables(variables: Option<&str>) -> Option<Value> {
    let value: Value = serde_json::from_str(variables?).ok()?;
    value.get(STAT).cloned()
}

fn patch(text: &str) -> Option<Vec<Op>> {
    static PATCH_RE: OnceLock<Regex> = OnceLock::new();
    static FENCE_RE: OnceLock<Regex> = OnceLock::new();
    let patch_re = PATCH_RE.get_or_init(|| {
        Regex::new(r"(?is)<(?:JSONPatch|json_patch)>([\s\S]*?)</(?:JSONPatch|json_patch)>").unwrap()
    });
    let fence_re =
        FENCE_RE.get_or_init(|| Regex::new(r"(?is)```(?:json)?\s*\n([\s\S]*?)```").unwrap());
    let body = patch_re
        .captures(text)
        .or_else(|| fence_re.captures(text))?
        .get(1)?
        .as_str()
        .trim()
        .to_owned();
    operations(&body)
}

fn operations(text: &str) -> Option<Vec<Op>> {
    let value: Value = serde_json::from_str(text).ok()?;
    let array = value.as_array()?;
    let ops: Vec<Op> = array
        .iter()
        .filter_map(Value::as_object)
        .filter_map(|item| {
            let op = item.get("op")?.as_str()?.trim().to_lowercase();
            let path = item.get("path")?.as_str()?.to_owned();
            let value = item.get("value").cloned().or_else(|| {
                item.get("valueJson").and_then(Value::as_str).map(|raw| {
                    serde_json::from_str(raw).unwrap_or_else(|_| Value::String(raw.to_owned()))
                })
            });
            Some(Op {
                op,
                path,
                value,
                from: item.get("from").and_then(Value::as_str).map(str::to_owned),
            })
        })
        .collect();
    Some(ops)
}

fn commands(text: &str) -> Option<Vec<Op>> {
    static CMD_RE: OnceLock<Regex> = OnceLock::new();
    let re = CMD_RE.get_or_init(|| {
        Regex::new(r"(?is)_\.(set|add|insert|assign|remove|unset|delete)\s*\(([\s\S]*?)\)\s*;")
            .unwrap()
    });
    let ops: Vec<Op> = re
        .captures_iter(text)
        .filter_map(|caps| {
            let command = caps.get(1)?.as_str();
            let args = arguments(caps.get(2)?.as_str());
            let path = args.first()?.as_str()?.to_owned();
            let pointer = dotted(&path);
            match command {
                "set" if args.len() >= 2 => Some(Op {
                    op: "replace".into(),
                    path: pointer,
                    value: args.last().cloned(),
                    from: None,
                }),
                "add" => args.get(1).map(|value| {
                    if value.is_number() {
                        Op {
                            op: "delta".into(),
                            path: pointer,
                            value: Some(value.clone()),
                            from: None,
                        }
                    } else {
                        Op {
                            op: "insert".into(),
                            path: format!("{pointer}/-"),
                            value: Some(value.clone()),
                            from: None,
                        }
                    }
                }),
                "insert" | "assign" => match args.len() {
                    2 => Some(Op {
                        op: "insert".into(),
                        path: format!("{pointer}/-"),
                        value: args.get(1).cloned(),
                        from: None,
                    }),
                    3 => Some(Op {
                        op: "insert".into(),
                        path: format!("{pointer}/{}", args[1].as_str().unwrap_or_default()),
                        value: args.get(2).cloned(),
                        from: None,
                    }),
                    _ => None,
                },
                "remove" | "unset" | "delete" => Some(Op {
                    op: "remove".into(),
                    path: pointer,
                    value: None,
                    from: None,
                }),
                _ => None,
            }
        })
        .collect();
    if ops.is_empty() {
        None
    } else {
        Some(ops)
    }
}

fn arguments(text: &str) -> Vec<Value> {
    let mut parts = Vec::new();
    let mut depth = 0i32;
    let mut quote: Option<char> = None;
    let mut current = String::new();
    let chars: Vec<char> = text.chars().collect();
    let mut index = 0;
    while index < chars.len() {
        let c = chars[index];
        if let Some(q) = quote {
            current.push(c);
            if c == '\\' && index + 1 < chars.len() {
                index += 1;
                current.push(chars[index]);
            } else if c == q {
                quote = None;
            }
        } else if c == '\'' || c == '"' || c == '`' {
            quote = Some(c);
            current.push(c);
        } else if c == '[' || c == '{' || c == '(' {
            depth += 1;
            current.push(c);
        } else if c == ']' || c == '}' || c == ')' {
            depth -= 1;
            current.push(c);
        } else if c == ',' && depth == 0 {
            parts.push(current.clone());
            current.clear();
        } else {
            current.push(c);
        }
        index += 1;
    }
    if !current.trim().is_empty() {
        parts.push(current);
    }
    parts
        .into_iter()
        .map(|raw| {
            let arg = raw.trim();
            if arg.len() >= 2
                && (arg.starts_with('\'') || arg.starts_with('`'))
                && arg.ends_with(arg.chars().next().unwrap())
            {
                Value::String(arg[1..arg.len() - 1].replace(
                    &format!("\\{}", arg.chars().next().unwrap()),
                    &arg.chars().next().unwrap().to_string(),
                ))
            } else {
                serde_json::from_str(&arg.replace('\'', "\""))
                    .unwrap_or_else(|_| Value::String(arg.to_owned()))
            }
        })
        .collect()
}

fn dotted(path: &str) -> String {
    static BRACKET_QUOTED_RE: OnceLock<Regex> = OnceLock::new();
    static BRACKET_INDEX_RE: OnceLock<Regex> = OnceLock::new();
    let bracket_quoted =
        BRACKET_QUOTED_RE.get_or_init(|| Regex::new(r#"\[\s*['"]([^'"]*)['"]\s*]"#).unwrap());
    let bracket_index = BRACKET_INDEX_RE.get_or_init(|| Regex::new(r"\[(\d+)]").unwrap());
    let normalized = bracket_index
        .replace_all(&bracket_quoted.replace_all(path.trim(), ".$1"), ".$1")
        .into_owned();
    normalized
        .split('.')
        .filter(|part| !part.is_empty())
        .map(|part| part.replace('~', "~0").replace('/', "~1"))
        .fold(String::from("/"), |mut acc, part| {
            if !acc.ends_with('/') {
                acc.push('/');
            }
            acc.push_str(&part);
            acc
        })
}

fn segments(pointer: &str) -> Result<Vec<String>> {
    let trimmed = pointer.trim();
    if !trimmed.starts_with('/') {
        return Err(CoreError::Invalid("路径无效".into()));
    }
    let parts: Vec<String> = trimmed[1..]
        .split('/')
        .map(|part| part.replace("~1", "/").replace("~0", "~"))
        .collect();
    if parts.iter().any(String::is_empty) {
        return Err(CoreError::Invalid("路径无效".into()));
    }
    let rest = if parts.first().map(String::as_str) == Some(STAT) {
        parts[1..].to_vec()
    } else {
        parts
    };
    if rest.is_empty()
        || rest
            .iter()
            .any(|part| part == "$meta" || part == "__proto__")
    {
        return Err(CoreError::Invalid("不能修改元数据".into()));
    }
    Ok(rest)
}

fn edit(current: Value, path: &[String], change: impl Fn(Value) -> Value) -> Result<Value> {
    let key = &path[0];
    match current {
        Value::Object(mut object) => {
            let child = object
                .get(key)
                .cloned()
                .ok_or_else(|| CoreError::Invalid("不存在".into()))?;
            let next = if path.len() == 1 {
                change(child)
            } else {
                edit(child, &path[1..], change)?
            };
            object.insert(key.clone(), next);
            Ok(Value::Object(object))
        }
        Value::Array(mut items) => {
            let index = key
                .parse::<usize>()
                .ok()
                .filter(|index| *index < items.len())
                .ok_or_else(|| CoreError::Invalid("下标越界".into()))?;
            let child = items[index].clone();
            items[index] = if path.len() == 1 {
                change(child)
            } else {
                edit(child, &path[1..], change)?
            };
            Ok(Value::Array(items))
        }
        _ => Err(CoreError::Invalid("不存在".into())),
    }
}

fn insert(current: Value, path: &[String], value: Value) -> Result<Value> {
    let key = &path[0];
    if path.len() > 1 {
        return match current {
            Value::Object(mut object) => {
                let child = object
                    .get(key)
                    .cloned()
                    .unwrap_or_else(|| Value::Object(Map::new()));
                let next = insert(child, &path[1..], value)?;
                object.insert(key.clone(), next);
                Ok(Value::Object(object))
            }
            Value::Array(mut items) => {
                let index = key
                    .parse::<usize>()
                    .ok()
                    .filter(|index| *index < items.len())
                    .ok_or_else(|| CoreError::Invalid("下标越界".into()))?;
                let child = items[index].clone();
                items[index] = insert(child, &path[1..], value)?;
                Ok(Value::Array(items))
            }
            _ => Err(CoreError::Invalid("父级不是对象或数组".into())),
        };
    }
    match current {
        Value::Object(mut object) => {
            object.insert(key.clone(), value);
            Ok(Value::Object(object))
        }
        Value::Array(mut items) => {
            let index = if key == "-" {
                items.len()
            } else {
                key.parse::<usize>()
                    .ok()
                    .filter(|index| *index <= items.len())
                    .ok_or_else(|| CoreError::Invalid("下标越界".into()))?
            };
            items.insert(index, value);
            Ok(Value::Array(items))
        }
        _ => Err(CoreError::Invalid("父级不是对象或数组".into())),
    }
}

fn remove(current: Value, path: &[String]) -> (Value, Value) {
    let key = &path[0];
    match current {
        Value::Object(mut object) => {
            let child = object.remove(key).unwrap_or(Value::Null);
            if path.len() == 1 {
                (Value::Object(object), child)
            } else {
                let (rest, removed) = remove(child, &path[1..]);
                object.insert(key.clone(), rest);
                (Value::Object(object), removed)
            }
        }
        Value::Array(mut items) => {
            let index = key
                .parse::<usize>()
                .ok()
                .filter(|index| *index < items.len())
                .unwrap_or(0);
            let child = items.remove(index);
            if path.len() == 1 {
                (Value::Array(items), child)
            } else {
                let (rest, removed) = remove(child, &path[1..]);
                items.insert(index, rest);
                (Value::Array(items), removed)
            }
        }
        other => (other, Value::Null),
    }
}

fn typed(current: Value, value: Value, _strict: bool) -> Value {
    let old = if described_value(&current) {
        current
            .as_array()
            .map(|items| items[0].clone())
            .unwrap_or(current.clone())
    } else {
        current.clone()
    };
    if old.is_object() && !value.is_object() {
        return value;
    }
    if let (Some(old), Some(new)) = (old.as_str(), value.as_str()) {
        let _ = (old, new);
    }
    if old.is_number() && value.is_string() {
        if let Some(number) = value
            .as_str()
            .and_then(|text| text.trim().parse::<i64>().ok())
        {
            return Value::Number(Number::from(number));
        }
        if let Some(number) = value
            .as_str()
            .and_then(|text| text.trim().parse::<f64>().ok())
        {
            if let Some(number) = Number::from_f64(number) {
                return Value::Number(number);
            }
        }
    }
    if old.is_boolean() && value.is_string() {
        if let Some(flag) = value
            .as_str()
            .and_then(|text| text.trim().parse::<bool>().ok())
        {
            return Value::Bool(flag);
        }
    }
    value
}

fn described_value(value: &Value) -> bool {
    value
        .as_array()
        .is_some_and(|items| items.len() == 2 && items[1].is_string())
}

fn delta(current: Value, amount: &Value) -> Value {
    let step = amount
        .as_f64()
        .or_else(|| amount.as_str().and_then(|text| text.parse::<f64>().ok()));
    let Some(step) = step else {
        return current;
    };
    if described_value(&current) {
        if let Some(items) = current.as_array() {
            let next = delta(items[0].clone(), amount);
            return Value::Array(vec![next, items[1].clone()]);
        }
    }
    let base = current
        .as_f64()
        .or_else(|| current.as_str().and_then(|text| text.parse::<f64>().ok()));
    match base {
        Some(base) => {
            let sum = base + step;
            if sum.fract() == 0.0 && sum.abs() < 1e15 {
                Value::Number(Number::from(sum as i64))
            } else {
                Number::from_f64(sum)
                    .map(Value::Number)
                    .unwrap_or(Value::Null)
            }
        }
        None => current,
    }
}

fn initvar_pattern() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?is)<initvar>([\s\S]*?)</initvar>").unwrap())
}
fn update_pattern() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?is)<(?:UpdateVariable(?:variable)?|update|variableupdate)\b[^>]*>[\s\S]*?</(?:UpdateVariable(?:variable)?|update|variableupdate)\s*>").unwrap()
    })
}

#[cfg(test)]
mod tests {
    use super::{apply, changes, parse_reply, Op};
    use serde_json::json;

    #[test]
    fn prompt_cache_matches_uncached_and_reacts_to_content_change() {
        use super::{for_prompt, PromptTextCache};
        let cache = PromptTextCache::new(8);
        let raw = "<StatusPlaceHolderImpl/>正文<UpdateVariable>{\"op\":\"add\",\"path\":\"/a\",\"value\":1}</UpdateVariable>";
        let first = cache.for_prompt(7, raw);
        assert_eq!(first, for_prompt(raw));
        assert_eq!(cache.for_prompt(7, raw), first, "内容不变应命中同一结果");
        let changed = cache.for_prompt(7, "改过的正文");
        assert_eq!(changed, for_prompt("改过的正文"), "内容变了必须重算");
        assert_ne!(changed, first);
    }

    #[test]
    fn prompt_cache_is_bounded_and_skips_unpersisted_messages() {
        use super::{for_prompt, PromptTextCache};
        let cache = PromptTextCache::new(2);
        for id in 1..=5 {
            cache.for_prompt(id, &format!("正文 {id}"));
        }
        assert_eq!(cache.len(), 2, "容量上限内只保留最近两楼");
        // id <= 0 表示还没落盘的消息，只算不缓存
        assert_eq!(cache.for_prompt(0, "临时正文"), for_prompt("临时正文"));
        assert_eq!(cache.len(), 2);
        cache.clear();
        assert!(cache.is_empty());
    }

    #[test]
    fn applies_patch_and_reports_failures() {
        let stat = json!({"hp":10,"status":{"alive":true},"items":["a"]});
        let ops = vec![
            Op {
                op: "delta".into(),
                path: "/hp".into(),
                value: Some(json!(-3)),
                from: None,
            },
            Op {
                op: "insert".into(),
                path: "/items/-".into(),
                value: Some(json!("b")),
                from: None,
            },
            Op {
                op: "replace".into(),
                path: "/missing".into(),
                value: Some(json!(1)),
                from: None,
            },
        ];
        let applied = apply(&stat, &ops);
        assert_eq!(applied.stat["hp"], 7);
        assert_eq!(applied.stat["items"][1], "b");
        assert_eq!(applied.failures.len(), 1);
    }

    #[test]
    fn parses_json_patch_reply() {
        let text = "```json\n[{\"op\":\"replace\",\"path\":\"/hp\",\"value\":12}]\n```";
        let ops = parse_reply(text).unwrap();
        assert_eq!(ops[0].op, "replace");
    }

    #[test]
    fn reports_nested_changes() {
        let before = json!({"a":{"b":1}});
        let after = json!({"a":{"b":2},"c":true});
        let text = changes(Some(&before), Some(&after)).unwrap();
        assert!(text.contains("/a/b = 2"));
    }

    #[test]
    fn parses_yaml_and_json5_initvar_and_merges_multiple_entries() {
        let book = crate::model::CharacterBook {
            name: "mvu".into(),
            scan_depth: 2,
            token_budget: 0,
            recursive: false,
            entries: vec![
                crate::model::WorldEntry {
                    id: Some(1),
                    comment: "[initvar]变量初始化".into(),
                    keys: vec![],
                    secondary_keys: vec![],
                    content: "游戏状态:\n  当前阶段: 日常\n  新手引导已完成: false\n  待处理事件: {}\n角色列表:\n  - 艾拉\n  - 林雾\n".into(),
                    enabled: true,
                    constant: false,
                    selective: false,
                    insertion_order: 100,
                    position: "before_char".into(),
                    raw: serde_json::Value::Null,
                },
                crate::model::WorldEntry {
                    id: Some(2),
                    comment: "[InitVar]关系".into(),
                    keys: vec![],
                    secondary_keys: vec![],
                    content: "{\n  // 好感注释\n  \"好感度\": [42, \"初始\"],\n}\n".into(),
                    enabled: true,
                    constant: false,
                    selective: false,
                    insertion_order: 99,
                    position: "before_char".into(),
                    raw: serde_json::Value::Null,
                },
            ],
        };
        let stat = super::initial(Some(&book), "").expect("should parse yaml + json5 initvar");
        assert_eq!(stat["游戏状态"]["当前阶段"], "日常");
        assert_eq!(stat["游戏状态"]["新手引导已完成"], false);
        assert_eq!(stat["角色列表"][0], "艾拉");
        assert_eq!(stat["好感度"][0], 42);
    }
}
