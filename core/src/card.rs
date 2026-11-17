use serde_json::Value;

use crate::model::{CharacterBook, CharacterCard, WorldEntry};
use crate::{CoreError, Result};

pub fn parse_card(raw: Value) -> Result<CharacterCard> {
    let object = raw
        .as_object()
        .ok_or_else(|| CoreError::Invalid("角色卡必须是 JSON 对象".into()))?;
    let data = object
        .get("data")
        .and_then(Value::as_object)
        .filter(|_| object.contains_key("spec"))
        .unwrap_or(object);
    let strings = |key: &str| -> Vec<String> {
        data.get(key)
            .and_then(Value::as_array)
            .map(|items| {
                items
                    .iter()
                    .filter_map(|item| item.as_str().map(str::to_owned))
                    .collect()
            })
            .unwrap_or_default()
    };
    let text = |key: &str| -> String {
        match data.get(key) {
            Some(Value::String(value)) => value.clone(),
            Some(Value::Null) | None => String::new(),
            Some(value) => value.to_string(),
        }
    };
    let book = data
        .get("character_book")
        .and_then(Value::as_object)
        .or_else(|| object.get("character_book").and_then(Value::as_object))
        .map(parse_book);
    let card = CharacterCard {
        spec: object
            .get("spec")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned(),
        name: text("name").trim().to_owned(),
        description: text("description"),
        personality: text("personality"),
        scenario: text("scenario"),
        first_mes: text("first_mes"),
        mes_example: text("mes_example"),
        system_prompt: text("system_prompt"),
        post_history_instructions: text("post_history_instructions"),
        creator_notes: text("creator_notes"),
        creator: text("creator"),
        character_version: text("character_version"),
        tags: strings("tags"),
        alternate_greetings: strings("alternate_greetings"),
        book,
        extensions: data
            .get("extensions")
            .cloned()
            .unwrap_or_else(|| Value::Object(Default::default())),
        raw,
    };
    Ok(CharacterCard {
        name: if card.name.is_empty() {
            "未命名角色".into()
        } else {
            card.name
        },
        ..card
    })
}

fn parse_book(book: &serde_json::Map<String, Value>) -> CharacterBook {
    let entries = book
        .get("entries")
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(Value::as_object)
                .map(|entry| WorldEntry {
                    id: entry.get("id").and_then(Value::as_i64),
                    comment: entry
                        .get("comment")
                        .or_else(|| entry.get("name"))
                        .and_then(Value::as_str)
                        .unwrap_or_default()
                        .to_owned(),
                    keys: string_list(entry.get("keys")),
                    secondary_keys: string_list(entry.get("secondary_keys")),
                    content: entry
                        .get("content")
                        .and_then(Value::as_str)
                        .unwrap_or_default()
                        .to_owned(),
                    enabled: entry
                        .get("enabled")
                        .and_then(Value::as_bool)
                        .unwrap_or(true),
                    constant: entry
                        .get("constant")
                        .and_then(Value::as_bool)
                        .unwrap_or(false),
                    selective: entry
                        .get("selective")
                        .and_then(Value::as_bool)
                        .unwrap_or(false),
                    insertion_order: entry
                        .get("insertion_order")
                        .and_then(Value::as_i64)
                        .unwrap_or(100),
                    position: entry
                        .get("position")
                        .and_then(Value::as_str)
                        .unwrap_or_default()
                        .to_owned(),
                    raw: Value::Object(entry.clone()),
                })
                .collect()
        })
        .unwrap_or_default();
    CharacterBook {
        name: book
            .get("name")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned(),
        entries,
        scan_depth: book
            .get("scan_depth")
            .and_then(Value::as_i64)
            .unwrap_or(2)
            .clamp(0, 1000),
        token_budget: book
            .get("token_budget")
            .and_then(Value::as_i64)
            .filter(|value| *value > 0)
            .unwrap_or(0),
        recursive: book
            .get("recursive_scanning")
            .and_then(Value::as_bool)
            .unwrap_or(false),
    }
}

fn string_list(value: Option<&Value>) -> Vec<String> {
    value
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(|item| item.as_str().map(str::to_owned))
                .collect()
        })
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::parse_card;
    use serde_json::json;

    #[test]
    fn parses_v1_and_v2_and_keeps_raw_json() {
        let v1 = parse_card(json!({"name":"One","first_mes":"Hello","tags":["a"]})).unwrap();
        assert_eq!(v1.name, "One");
        assert_eq!(v1.openings()[0].id, "primary");
        let raw =
            json!({"spec":"chara_card_v2","data":{"name":"Two","alternate_greetings":["Alt"]}});
        let v2 = parse_card(raw.clone()).unwrap();
        assert_eq!(v2.name, "Two");
        assert_eq!(v2.openings().len(), 1);
        assert_eq!(v2.raw, raw);
    }

    #[test]
    fn parses_embedded_worldbook() {
        let card = parse_card(json!({"data":{"name":"Book","character_book":{"scan_depth":4,"entries":[{"keys":["city"],"content":"rain"}]}},"spec":"chara_card_v3"})).unwrap();
        assert_eq!(card.book.unwrap().entries[0].keys, ["city"]);
    }
}
