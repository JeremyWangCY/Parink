use std::collections::HashSet;

use regex::{Regex, RegexBuilder};
use serde_json::Value;

use crate::model::{CharacterBook, WorldEntry};

#[derive(Debug, Clone, Default)]
pub struct Activation {
    pub constant: Vec<WorldEntry>,
    pub triggered: Vec<WorldEntry>,
    pub overflow: Vec<WorldEntry>,
}

impl Activation {
    pub fn all(&self) -> Vec<WorldEntry> {
        let mut all = self.constant.clone();
        for entry in &self.triggered {
            if !all.iter().any(|item| uid_eq(item, entry)) {
                all.push(entry.clone());
            }
        }
        prompt_order(all)
    }
    pub fn into_entries(self) -> Vec<WorldEntry> {
        self.constant.into_iter().chain(self.triggered).collect()
    }
}

pub fn uid(book: &CharacterBook, entry: &WorldEntry) -> i64 {
    entry.id.unwrap_or_else(|| {
        book.entries
            .iter()
            .position(|item| std::ptr::eq(item, entry))
            .unwrap_or_default() as i64
    })
}

fn uid_eq(left: &WorldEntry, right: &WorldEntry) -> bool {
    match (left.id, right.id) {
        (Some(a), Some(b)) => a == b,
        _ => left.comment == right.comment && left.content == right.content,
    }
}

/// Activate entries for the newest user turn, scanning backward through the last `scan_depth` floors.
pub fn activate(
    book: Option<&CharacterBook>,
    recent: &[String],
    forced: &HashSet<i64>,
) -> Activation {
    let Some(book) = book else {
        return Activation::default();
    };
    let eligible: Vec<&WorldEntry> = book
        .entries
        .iter()
        .filter(|entry| !content(entry).trim().is_empty())
        .filter(|entry| !is_mvu_update(entry) && !is_special(entry))
        .collect();
    let mut usable: Vec<&WorldEntry> = eligible
        .iter()
        .copied()
        .filter(|entry| entry.enabled)
        .collect();
    usable.sort_by_key(|entry| std::cmp::Reverse(entry.insertion_order));

    let constant: Vec<WorldEntry> = usable
        .iter()
        .filter(|entry| entry.constant || decorators(entry).iter().any(|item| item == "@@activate"))
        .map(|entry| (*entry).clone())
        .collect();
    let mut budget = if book.token_budget <= 0 {
        usize::MAX
    } else {
        (book.token_budget as usize).saturating_sub(
            constant
                .iter()
                .filter(|entry| !ignore_budget(entry))
                .map(|entry| estimate_tokens(entry.content.as_str()))
                .sum::<usize>(),
        )
    };
    let mut candidates: Vec<&WorldEntry> = usable
        .iter()
        .copied()
        .filter(|entry| {
            !constant.iter().any(|item| uid_eq(item, entry))
                && !decorators(entry)
                    .iter()
                    .any(|item| item == "@@dont_activate")
        })
        .collect();
    let mut selected: Vec<WorldEntry> = Vec::new();
    let mut overflow = Vec::new();
    let mut recursion_text: Vec<String> = Vec::new();
    loop {
        let hits: Vec<&WorldEntry> = candidates
            .iter()
            .copied()
            .filter(|entry| {
                let depth = entry
                    .ext_int("scan_depth")
                    .or_else(|| entry.raw.get("scan_depth").and_then(Value::as_i64))
                    .unwrap_or(book.scan_depth)
                    .max(0) as usize;
                if depth == 0 {
                    return false;
                }
                let mut sources: Vec<String> = recent.iter().take(depth).cloned().collect();
                sources.extend(recursion_text.iter().cloned());
                matches_entry(entry, &sources)
            })
            .collect();
        if hits.is_empty() {
            break;
        }
        let mut admitted = Vec::new();
        for entry in hits {
            candidates.retain(|item| item.id != entry.id || item.content != entry.content);
            let cost = if ignore_budget(entry) {
                0
            } else {
                estimate_tokens(entry.content.as_str())
            };
            if cost > budget {
                overflow.push(entry.clone());
                continue;
            }
            budget = budget.saturating_sub(cost);
            admitted.push(entry.clone());
        }
        selected.extend(admitted.iter().cloned());
        if !book.recursive {
            break;
        }
        recursion_text = admitted
            .iter()
            .filter(|entry| !entry.ext_bool("prevent_recursion").unwrap_or(false))
            .map(content)
            .collect();
        if recursion_text.is_empty() {
            break;
        }
    }
    for entry in &eligible {
        let id = uid(book, entry);
        if forced.contains(&id)
            && !constant.iter().any(|item| uid_eq(item, entry))
            && !selected.iter().any(|item| uid_eq(item, entry))
        {
            selected.push((*entry).clone());
        }
    }
    let selected_ids: Vec<&WorldEntry> = selected.iter().collect();
    overflow.retain(|entry| !selected_ids.iter().any(|item| uid_eq(item, entry)));
    Activation {
        constant: prompt_order(constant),
        triggered: prompt_order(selected),
        overflow,
    }
}

pub fn decorators(entry: &WorldEntry) -> Vec<String> {
    split_decorators(&entry.content).0
}

pub fn content(entry: &WorldEntry) -> String {
    split_decorators(&entry.content).1
}

fn split_decorators(text: &str) -> (Vec<String>, String) {
    if !text.starts_with("@@") {
        return (Vec::new(), text.to_owned());
    }
    let mut names = Vec::new();
    let mut start = 0usize;
    while text[start..].starts_with("@@") && !text[start..].starts_with("@@@") {
        let end = text[start..]
            .find('\n')
            .map(|value| start + value)
            .unwrap_or(text.len());
        names.push(
            text[start..end]
                .split_whitespace()
                .next()
                .unwrap_or_default()
                .to_owned(),
        );
        start = if end < text.len() {
            end + 1
        } else {
            text.len()
        };
        if start >= text.len() {
            break;
        }
    }
    (names, text[start.min(text.len())..].to_owned())
}

pub fn is_special(entry: &WorldEntry) -> bool {
    let names = decorators(entry);
    let comment = &entry.comment;
    names.iter().any(|name| {
        matches!(
            name.as_str(),
            "@@initial_variables"
                | "@@only_preload"
                | "@@generate_before"
                | "@@generate_after"
                | "@@render_before"
                | "@@render_after"
        )
    }) || comment.contains("[InitialVariables]")
        || comment.contains("@INJECT")
        || comment.contains("[GENERATE:")
        || comment.contains("[RENDER:")
}

pub fn is_mvu_update(entry: &WorldEntry) -> bool {
    let re = Regex::new(r"(?i)^\s*(?:\d+[a-z]?[_\s.-]*)?\[mvu_update]").unwrap();
    re.is_match(&entry.comment)
}

pub fn has_render_hooks(book: Option<&CharacterBook>) -> bool {
    book.map(|book| {
        book.entries.iter().any(|entry| {
            let names = decorators(entry);
            (names
                .iter()
                .any(|name| name == "@@render_before" || name == "@@render_after")
                || entry.comment.starts_with("[RENDER:"))
                && (!entry.enabled || names.iter().any(|name| name == "@@always_enabled"))
        })
    })
    .unwrap_or(false)
}

pub fn mvu_rules(card_book: Option<&CharacterBook>) -> Vec<String> {
    card_book
        .map(|book| {
            book.entries
                .iter()
                .filter(|entry| entry.enabled && is_mvu_update(entry))
                .map(|entry| content(entry).trim().to_owned())
                .filter(|text| !text.is_empty())
                .collect()
        })
        .unwrap_or_default()
}

pub fn matches_entry(entry: &WorldEntry, sources: &[String]) -> bool {
    let text = sources.join("\n");
    if text.trim().is_empty() {
        return false;
    }
    let primary: Vec<&str> = entry
        .keys
        .iter()
        .map(|key| key.trim())
        .filter(|key| !key.is_empty())
        .collect();
    if !primary.iter().any(|key| key_match(&text, key, entry)) {
        return false;
    }
    let secondary: Vec<&str> = entry
        .secondary_keys
        .iter()
        .map(|key| key.trim())
        .filter(|key| !key.is_empty())
        .collect();
    if !entry.selective || secondary.is_empty() {
        return true;
    }
    let hits = secondary
        .iter()
        .filter(|key| key_match(&text, key, entry))
        .count();
    match entry.ext_int("selectiveLogic").unwrap_or(0) {
        1 => hits != secondary.len(),
        2 => hits == 0,
        3 => hits == secondary.len(),
        _ => hits > 0,
    }
}

pub fn key_match(text: &str, key: &str, entry: &WorldEntry) -> bool {
    if let Some(re) = regex_key(key) {
        return re.is_match(text);
    }
    let sensitive = entry
        .ext_bool("case_sensitive")
        .or_else(|| entry.raw.get("case_sensitive").and_then(Value::as_bool))
        .unwrap_or(false);
    let source = if sensitive {
        text.to_owned()
    } else {
        text.to_lowercase()
    };
    let needle = if sensitive {
        key.to_owned()
    } else {
        key.to_lowercase()
    };
    let single_han = needle.chars().count() == 1
        && needle
            .chars()
            .next()
            .is_some_and(|character| ('\u{4e00}'..='\u{9fff}').contains(&character));
    if single_han {
        let pattern = format!(
            r"(?:^|[^\p{{L}}\p{{N}}\p{{M}}_]){}(?=$|[^\p{{L}}\p{{N}}\p{{M}}_])",
            regex::escape(&needle)
        );
        return Regex::new(&pattern)
            .map(|re| re.is_match(&source))
            .unwrap_or(false);
    }
    if !entry.ext_bool("match_whole_words").unwrap_or(false)
        || needle.chars().any(char::is_whitespace)
    {
        return source.contains(&needle);
    }
    Regex::new(&format!(r"(?:^|\W){}(?:$|\W)", regex::escape(&needle)))
        .map(|re| re.is_match(&source))
        .unwrap_or(false)
}

pub fn placement(entry: &WorldEntry) -> i64 {
    match entry.position.as_str() {
        "before_char" => 0,
        "after_char" => 1,
        _ => entry.ext_int("position").unwrap_or(0),
    }
}

pub fn depth(entry: &WorldEntry) -> i64 {
    entry
        .ext_int("depth")
        .or_else(|| entry.raw.get("depth").and_then(Value::as_i64))
        .unwrap_or(4)
}

pub fn role(entry: &WorldEntry) -> &'static str {
    match entry
        .ext_int("role")
        .or_else(|| entry.raw.get("role").and_then(Value::as_i64))
        .unwrap_or(0)
    {
        1 => "user",
        2 => "assistant",
        _ => "system",
    }
}

pub fn prompt_order(mut entries: Vec<WorldEntry>) -> Vec<WorldEntry> {
    entries.sort_by_key(|entry| {
        (
            placement(entry),
            entry.insertion_order,
            uid_placeholder(entry),
        )
    });
    entries
}

fn uid_placeholder(entry: &WorldEntry) -> i64 {
    entry.id.unwrap_or(i64::MAX)
}

pub fn estimate_tokens(text: &str) -> usize {
    let ascii = text
        .chars()
        .filter(|character| (*character as u32) < 128)
        .count();
    let other = text.chars().count().saturating_sub(ascii);
    (ascii as f64 / 4.0 + other as f64 * 0.6).ceil() as usize
}

fn ignore_budget(entry: &WorldEntry) -> bool {
    entry.ext_bool("ignore_budget").unwrap_or(false)
}

fn regex_key(key: &str) -> Option<Regex> {
    let re = Regex::new(r"(?s)^/(.*)/([dgimsuvy]*)$").unwrap();
    let captures = re.captures(key.trim())?;
    let pattern = captures.get(1)?.as_str();
    let flags = captures
        .get(2)
        .map(|value| value.as_str())
        .unwrap_or_default();
    let mut builder = RegexBuilder::new(pattern);
    if flags.contains('i') {
        builder.case_insensitive(true);
    }
    if flags.contains('m') {
        builder.multi_line(true);
    }
    if flags.contains('s') {
        builder.dot_matches_new_line(true);
    }
    builder.build().ok()
}

impl WorldEntry {
    fn ext(&self, key: &str) -> Option<&Value> {
        self.raw
            .get("extensions")
            .and_then(Value::as_object)
            .and_then(|extensions| extensions.get(key))
    }
    fn ext_int(&self, key: &str) -> Option<i64> {
        self.ext(key).and_then(Value::as_i64)
    }
    fn ext_bool(&self, key: &str) -> Option<bool> {
        self.ext(key).and_then(Value::as_bool)
    }
}

#[cfg(test)]
mod tests {
    use super::activate;
    use crate::card::parse_card;
    use serde_json::json;

    #[test]
    fn activates_primary_secondary_and_constant_entries() {
        let card = parse_card(json!({
            "data": {"name":"A","character_book":{"scan_depth":2,"entries":[
                {"keys":["door"],"secondary_keys":["red"],"selective":true,"content":"red door"},
                {"keys":[],"constant":true,"content":"world fact"}
            ]}},
            "spec":"chara_card_v3"
        }))
        .unwrap();
        let activation = activate(
            card.book.as_ref(),
            &["the red door".into()],
            &Default::default(),
        );
        assert!(activation
            .constant
            .iter()
            .any(|entry| entry.content == "world fact"));
        assert!(activation
            .triggered
            .iter()
            .any(|entry| entry.content == "red door"));
    }
}
