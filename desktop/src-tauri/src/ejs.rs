use serde_json::{json, Map, Value};
use tauri::AppHandle;

use gorp_core::model::{CharacterCard, Message};
use gorp_core::preset::{BuildOptions, BuiltPrompt};

use crate::{sandbox, AppState};

/// Run the same EJS runtime Android uses on prompt text that still contains `<%`.
/// Android renders each preset segment before assembly; the desktop prompt builder
/// already assembled those segments, so we render the assembled message list as one
/// job. Variable changes are returned but not persisted here yet.
pub async fn render_prompt(
    app: &AppHandle,
    state: &AppState,
    card: &CharacterCard,
    history: &[Message],
    options: &BuildOptions,
    prompt: &mut BuiltPrompt,
) -> Result<(), String> {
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
        return Ok(());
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
    let job = json!({
        "userName": options.user_name,
        "charName": card.name,
        "card": card.raw,
        "entries": entries,
        "messages": messages,
        "variables": {
            "global": options.global_vars,
            "local": options.local_vars,
            "message": Map::<String, Value>::new(),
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
    Ok(())
}
