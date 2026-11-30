use serde_json::{json, Map, Value};
use tauri::AppHandle;

use parink_core::model::{CharacterCard, Message};
use parink_core::preset::{BuildOptions, BuiltPrompt};

use crate::{sandbox, AppState};

/// 全局变量（`setGlobalVar` 等）在 SQLite `settings` 里的键：所有卡、所有对话共享，
/// 不随楼层回退（对齐 Kotlin `template/GlobalVariables.kt` 的 `variables/global.json`）。
pub const GLOBAL_VAR_KEY: &str = "global_variables";

fn as_object(value: Option<&Value>) -> Map<String, Value> {
    value
        .and_then(Value::as_object)
        .cloned()
        .unwrap_or_default()
}

fn settings_json(store: &parink_core::Store, key: &str) -> Map<String, Value> {
    store
        .setting(key)
        .ok()
        .flatten()
        .and_then(|text| serde_json::from_str::<Value>(&text).ok())
        .map(|value| as_object(Some(&value)))
        .unwrap_or_default()
}

/// 楼层变量快照：最近一条带变量的楼层的 `local` / `message`（对齐 Kotlin `FloorVariables`）。
pub fn floor_variables(history: &[Message]) -> (Map<String, Value>, Map<String, Value>) {
    let root = history
        .iter()
        .rev()
        .find_map(|message| {
            message
                .variables
                .as_deref()
                .and_then(|text| serde_json::from_str::<Value>(text).ok())
        })
        .unwrap_or(Value::Null);
    (as_object(root.get("local")), as_object(root.get("message")))
}

/// 把渲染返回的变量写回：`global` 落 `settings`，`local`/`message` 交给调用方随楼层落盘。
fn persist_global(store: &parink_core::Store, rendered: &Map<String, Value>) {
    let mut global = settings_json(store, GLOBAL_VAR_KEY);
    for (key, value) in rendered {
        global.insert(key.clone(), value.clone());
    }
    if let Ok(text) = serde_json::to_string(&Value::Object(global)) {
        let _ = store.set_setting(GLOBAL_VAR_KEY, Some(&text));
    }
}

/// Run the same EJS runtime Android uses on prompt text that still contains `<%`.
/// Android renders each preset segment before assembly; the desktop prompt builder
/// already assembled those segments, so we render the assembled message list as one
/// job. `setvar` 的结果按 Kotlin `PromptBuilder.compose` → `Built.variables` 的语义
/// 返回给调用方：全局变量在这里落库，楼层变量由调用方并进 `message.variables`。
pub async fn render_prompt(
    app: &AppHandle,
    state: &AppState,
    card: &CharacterCard,
    history: &[Message],
    options: &BuildOptions,
    prompt: &mut BuiltPrompt,
    persist: bool,
) -> Result<Option<Value>, String> {
    let pending = prompt
        .messages
        .iter()
        .enumerate()
        .filter(|(_, message)| message.content.contains("<%"))
        .map(|(index, message)| {
            json!({
                "id": format!("prompt:{index}"),
                "text": message.content,
            })
        })
        .collect::<Vec<_>>();
    if pending.is_empty() {
        return Ok(None);
    }

    let entries = prompt
        .activated
        .iter()
        .enumerate()
        .map(|(index, entry)| {
            let uid = entry.id.unwrap_or(index as i64);
            json!({
                "uid": uid,
                "comment": entry.comment,
                "content": entry.content,
                "key": entry.keys,
                "keysecondary": entry.secondary_keys,
                "constant": entry.constant,
                "disable": !entry.enabled,
            })
        })
        .collect::<Vec<_>>();
    let messages = history
        .iter()
        .map(|message| {
            json!({
                "role": message.role,
                "text": message.content,
                "name": if message.role == "assistant" { card.name.clone() } else { options.user_name.clone() },
            })
        })
        .collect::<Vec<_>>();

    let template_messages = pending
        .iter()
        .map(|template| template["text"].as_str().unwrap_or_default().to_owned())
        .collect::<Vec<_>>();
    let (mut local, mut message_vars) = floor_variables(history);
    if local.is_empty() {
        local = options
            .local_vars
            .iter()
            .map(|(key, value)| (key.clone(), json!(value)))
            .collect();
    }
    if message_vars.is_empty() {
        message_vars = Map::new();
    }
    let mut global = settings_json(&state.store, GLOBAL_VAR_KEY);
    if global.is_empty() {
        global = options
            .global_vars
            .iter()
            .map(|(key, value)| (key.clone(), json!(value)))
            .collect();
    }
    let job = json!({
        "userName": options.user_name,
        "charName": card.name,
        "card": card.raw,
        "entries": entries,
        "messages": messages,
        "variables": {
            "global": global,
            "local": local,
            "message": message_vars,
        },
        "templates": pending,
        "world": prompt.activated.first().map(|entry| entry.content.clone()).unwrap_or_default(),
        "chatId": "",
        "model": "",
        "runType": "generate",
        "messageId": Value::Null,
    });

    let result = sandbox::render(app, state, job).await?;
    let outputs = result
        .get("outputs")
        .and_then(Value::as_object)
        .ok_or_else(|| "模板没有返回 outputs".to_owned())?;
    let mut failed = false;
    for (index, message) in prompt.messages.iter_mut().enumerate() {
        let key = format!("prompt:{index}");
        if !template_messages
            .iter()
            .any(|text| text.contains("<%") && text == &message.content)
        {
            continue;
        }
        match outputs.get(&key).and_then(Value::as_str) {
            Some(text) => message.content = text.to_owned(),
            None => failed = true,
        }
    }
    if failed {
        return Err("EJS 模板没有返回完整结果".to_owned());
    }

    // setvar 回写：全局变量立刻落库，楼层变量返回给调用方并进这一楼。
    let Some(variables) = result.get("variables").and_then(Value::as_object) else {
        return Ok(None);
    };
    if let Some(global) = variables.get("global").and_then(Value::as_object) {
        if persist {
            persist_global(&state.store, global);
        }
    }
    let local = as_object(variables.get("local"));
    let message_vars = as_object(variables.get("message"));
    if local.is_empty() && message_vars.is_empty() {
        return Ok(None);
    }
    Ok(Some(json!({
        "local": local,
        "message": message_vars,
    })))
}

/// 楼层显示渲染，对齐 Kotlin `MessageRenderer`：`runType = "render"`、只看最近
/// [`DISPLAY_DEPTH`] 楼、变量是只读快照（`setvar` 不落盘），`[RENDER:BEFORE]` /
/// `[RENDER:AFTER]` 世界书钩子由运行时处理。
pub const DISPLAY_DEPTH: usize = 20;

pub fn display_needed(card: &CharacterCard, content: &str) -> bool {
    content.contains("<%") || parink_core::worldbook::has_render_hooks(card.book.as_ref())
}

/// 渲染一楼的显示文本；返回 `None` 表示这一楼不需要 EJS（调用方沿用原正文）。
pub async fn render_display(
    app: &AppHandle,
    state: &AppState,
    card: &CharacterCard,
    history: &[Message],
    index: usize,
) -> Result<Option<String>, String> {
    let Some(message) = history.get(index) else {
        return Ok(None);
    };
    let depth = history.len().saturating_sub(1 + index);
    if depth >= DISPLAY_DEPTH || !display_needed(card, &message.content) {
        return Ok(None);
    }
    let entries = card
        .book
        .as_ref()
        .map(|book| {
            book.entries
                .iter()
                .filter(|entry| entry.enabled)
                .filter(|entry| !parink_core::worldbook::is_mvu_update(entry))
                .filter(|entry| !parink_core::worldbook::content(entry).trim().is_empty())
                .enumerate()
                .map(|(position, entry)| {
                    json!({
                        "uid": entry.id.unwrap_or(position as i64),
                        "comment": entry.comment,
                        "content": parink_core::worldbook::content(entry),
                        "key": entry.keys,
                        "keysecondary": entry.secondary_keys,
                        "constant": entry.constant,
                        "disable": false,
                    })
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();
    let messages = history
        .iter()
        .map(|message| {
            json!({
                "role": message.role,
                "text": message.content,
                "name": if message.role == "assistant" { card.name.clone() } else { String::new() },
            })
        })
        .collect::<Vec<_>>();
    let (local, message_vars) = floor_variables(&history[..=index]);
    let user_name = state
        .store
        .setting("user_name")
        .ok()
        .flatten()
        .filter(|value| !value.trim().is_empty())
        .unwrap_or_else(|| "你".into());
    let job = json!({
        "userName": user_name,
        "charName": card.name,
        "card": card.raw,
        "entries": entries,
        "messages": messages,
        "variables": {
            "global": settings_json(&state.store, GLOBAL_VAR_KEY),
            "local": local,
            "message": message_vars,
        },
        "templates": [{"id": "message", "text": message.content}],
        "world": card.book.as_ref().map(|book| book.name.clone()).unwrap_or_default(),
        "chatId": "",
        "model": "",
        "runType": "render",
        "messageId": index,
    });
    let result = sandbox::render(app, state, job).await?;
    Ok(result
        .get("outputs")
        .and_then(Value::as_object)
        .and_then(|outputs| outputs.get("message"))
        .and_then(Value::as_str)
        .map(str::to_owned))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn message(seq: i32, variables: Option<&str>) -> Message {
        Message {
            id: seq as i64,
            chat_id: "chat".into(),
            seq,
            role: "assistant".into(),
            content: String::new(),
            created_at: 0,
            variables: variables.map(str::to_owned),
            swipes: None,
            swipe_id: 0,
        }
    }

    /// 楼层变量按 Kotlin `FloorVariables` 读最近一条带变量的楼层，local / message 分开。
    #[test]
    fn floor_variables_reads_latest_floor_snapshot() {
        let history = vec![
            message(0, Some(r#"{"local":{"hp":10},"message":{"mood":"静"}}"#)),
            message(1, None),
            message(2, Some(r#"{"local":{"hp":7},"message":{"mood":"急"}}"#)),
        ];
        let (local, message_vars) = floor_variables(&history);
        assert_eq!(local.get("hp"), Some(&json!(7)));
        assert_eq!(message_vars.get("mood"), Some(&json!("急")));
    }

    /// 没有 `<%` 也没有渲染钩子的楼层不跑沙箱，避免每楼都开任务。
    #[test]
    fn display_needed_only_for_templates_or_render_hooks() {
        let mut card: CharacterCard = serde_json::from_value(json!({
            "raw": {},
            "spec": "chara_card_v2",
            "name": "艾琳",
            "description": "",
            "personality": "",
            "scenario": "",
            "firstMes": "",
            "mesExample": "",
            "systemPrompt": "",
            "postHistoryInstructions": "",
            "creatorNotes": "",
            "creator": "",
            "characterVersion": "",
            "tags": [],
            "alternateGreetings": [],
            "book": null
        }))
        .unwrap();
        assert!(!display_needed(&card, "普通正文"));
        assert!(display_needed(&card, "HP=<%= 1 + 1 %>"));
        card.book = Some(
            serde_json::from_value(json!({
                "name": "书",
                "entries": [{
                    "id": 1,
                    "comment": "[RENDER:BEFORE]",
                    "keys": [],
                    "secondaryKeys": [],
                    "content": "前置",
                    "enabled": false,
                    "constant": true,
                    "selective": false,
                    "insertionOrder": 1,
                    "position": "before_char"
                }],
                "scanDepth": 2,
                "tokenBudget": 0,
                "recursive": false
            }))
            .unwrap(),
        );
        assert!(display_needed(&card, "普通正文"));
    }
}
