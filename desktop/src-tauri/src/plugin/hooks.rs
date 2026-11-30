use std::collections::HashSet;

use parink_core::model::ToolSpec;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::{AppHandle, State};

use super::{
    enabled_plugins, notify_effects, notify_error, parse, plugin_doc, policy_with_context,
    storage_key, Manifest, PluginCommandSpec, PluginContributes, Z_ILLUSTRATION_PLUGIN_ID,
};
use crate::AppState;

const NOTES_LIMIT: usize = 4000;

/// 已启用插件声明的工具（进入正文工具循环）；名字重名时先出现的优先。
pub struct PluginToolEntry {
    pub plugin_id: String,
    pub spec: ToolSpec,
}

pub fn enabled_plugin_tools(state: &AppState) -> Vec<PluginToolEntry> {
    let mut out = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    for (doc_id, source, enabled) in enabled_plugins(&state.store) {
        if !enabled {
            continue;
        }
        let Ok(manifest) = parse(&source) else {
            continue;
        };
        if !manifest.allows("tools") {
            continue;
        }
        for spec in manifest.tools {
            if seen.insert(spec.name.clone()) {
                out.push(PluginToolEntry {
                    plugin_id: doc_id.clone(),
                    spec,
                });
            }
        }
    }
    out
}

/// 避免把分镜/出图指令耦合进正文写作提示词（其他 prompt 插件如 `web-search` 照常运行）。
pub(crate) fn write_prompt_plugins(store: &parink_core::Store) -> Vec<(String, String, Manifest)> {
    enabled_plugins(store)
        .into_iter()
        .filter(|(_, _, enabled)| *enabled)
        .filter_map(|(id, source, _)| {
            let manifest = parse(&source).ok()?;
            if !manifest.hooks.contains("prompt")
                || id == Z_ILLUSTRATION_PLUGIN_ID
                || manifest.id == Z_ILLUSTRATION_PLUGIN_ID
            {
                return None;
            }
            Some((id, source, manifest))
        })
        .collect()
}

/// 生成正文前：所有启用的外部插件（不含 `z-illustration`），prompt 钩子返回的备注。
pub async fn prompt_notes(
    app: &AppHandle,
    state: &AppState,
    chat_id: &str,
    history: &[parink_core::Message],
    profile_id: &str,
) -> Option<String> {
    let mut notes = Vec::new();
    for (id, source, manifest) in write_prompt_plugins(&state.store) {
        // chat 权限门控：未声明 chat 就不把最近楼层塞进载荷。
        let messages: Vec<Value> = if manifest.allows("chat") {
            history
                .iter()
                .rev()
                .take(6)
                .rev()
                .map(|message| {
                    json!({
                        "role": if message.role == "assistant" { "assistant" } else { "user" },
                        "content": message.content,
                    })
                })
                .collect::<Vec<_>>()
        } else {
            Vec::new()
        };
        let payload = json!({ "chatId": chat_id, "messages": messages });
        let storage = state
            .store
            .setting(&storage_key(&manifest.id))
            .ok()
            .flatten()
            .unwrap_or_else(|| "{}".into());
        let result = match crate::sandbox::run_plugin(
            app,
            state,
            &source,
            "prompt",
            &payload,
            &storage,
            &policy_with_context(&manifest, &state.store, Some(chat_id)),
            profile_id,
            &manifest.id,
        )
        .await
        {
            Ok(value) => value,
            Err(error) => {
                eprintln!("plugin {id} prompt failed: {error}");
                notify_error(app, &manifest.name, Some(chat_id), &error);
                continue;
            }
        };
        notify_effects(
            app,
            &manifest.name,
            Some(chat_id),
            manifest.allows("send"),
            &result,
        );
        let text = result
            .get("result")
            .and_then(|value| {
                value.as_str().map(str::to_owned).or_else(|| {
                    value
                        .get("notes")
                        .and_then(Value::as_str)
                        .map(str::to_owned)
                })
            })
            .unwrap_or_default();
        let text = text.trim();
        if !text.is_empty() {
            notes.push(format!(
                "【插件 · {}】\n{}",
                manifest.name,
                text.chars().take(NOTES_LIMIT).collect::<String>()
            ));
        }
        if manifest.allows("storage") {
            if let Some(next) = result.get("storage").map(Value::to_string) {
                if next != storage {
                    let _ = state
                        .store
                        .set_setting(&storage_key(&manifest.id), Some(&next));
                }
            }
        }
    }
    if notes.is_empty() {
        None
    } else {
        Some(notes.join("\n\n"))
    }
}

/// 一轮落楼之后：reply 钩子。失败只记日志，不影响游玩。
pub async fn after_reply(
    app: &AppHandle,
    state: &AppState,
    chat_id: &str,
    message: &parink_core::Message,
    profile_id: &str,
) {
    let payload = json!({ "chatId": chat_id, "message": {
        "id": message.id, "role": "assistant", "content": message.content,
    }});
    for (id, source, enabled) in enabled_plugins(&state.store) {
        if !enabled {
            continue;
        }
        let Ok(manifest) = parse(&source) else {
            continue;
        };
        if !manifest.hooks.contains("reply") {
            continue;
        }
        let storage = state
            .store
            .setting(&storage_key(&manifest.id))
            .ok()
            .flatten()
            .unwrap_or_else(|| "{}".into());
        match crate::sandbox::run_plugin(
            app,
            state,
            &source,
            "reply",
            &payload,
            &storage,
            &policy_with_context(&manifest, &state.store, Some(chat_id)),
            profile_id,
            &manifest.id,
        )
        .await
        {
            Ok(result) => {
                notify_effects(
                    app,
                    &manifest.name,
                    Some(chat_id),
                    manifest.allows("send"),
                    &result,
                );
                if manifest.allows("storage") {
                    if let Some(next) = result.get("storage").map(Value::to_string) {
                        if next != storage {
                            let _ = state
                                .store
                                .set_setting(&storage_key(&manifest.id), Some(&next));
                        }
                    }
                }
            }
            Err(error) => {
                eprintln!("plugin {id} reply failed: {error}");
                notify_error(app, &manifest.name, Some(chat_id), &error);
            }
        }
    }
}

// =========================================================================
// SDK v2：插件配置、斜杠命令、beforeSend / afterGenerate / 生命周期钩子
// =========================================================================

pub fn list_plugin_commands_inner(store: &parink_core::Store) -> Vec<PluginCommandSpec> {
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for (_id, source, enabled) in enabled_plugins(store) {
        if !enabled {
            continue;
        }
        let Ok(manifest) = parse(&source) else {
            continue;
        };
        if !manifest.allows("commands") {
            continue;
        }
        for cmd in manifest.commands {
            if seen.insert(cmd.name.clone()) {
                out.push(cmd);
            }
        }
    }
    out
}

#[tauri::command]
pub fn list_plugin_commands(state: State<'_, AppState>) -> Result<Vec<PluginCommandSpec>, String> {
    Ok(list_plugin_commands_inner(&state.store))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginCommandResult {
    pub handled: bool,
    pub plugin_name: String,
    pub output: Option<String>,
}

/// 执行插件注册的 `/斜杠命令`。
#[tauri::command]
pub async fn run_plugin_command(
    command: String,
    args: String,
    chat_id: Option<String>,
    profile_id: Option<String>,
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<PluginCommandResult, String> {
    let cmd_name = command.trim().trim_start_matches('/').to_lowercase();
    for (_id, source, enabled) in enabled_plugins(&state.store) {
        if !enabled {
            continue;
        }
        let Ok(manifest) = parse(&source) else {
            continue;
        };
        if !manifest.allows("commands") || !manifest.commands.iter().any(|c| c.name == cmd_name) {
            continue;
        }
        let payload = json!({
            "command": cmd_name,
            "args": args,
            "chatId": chat_id,
        });
        let storage = state
            .store
            .setting(&storage_key(&manifest.id))
            .ok()
            .flatten()
            .unwrap_or_else(|| "{}".into());
        let pid = profile_id.unwrap_or_default();
        let done = crate::sandbox::run_plugin(
            &app,
            &state,
            &source,
            &format!("command:{cmd_name}"),
            &payload,
            &storage,
            &policy_with_context(&manifest, &state.store, chat_id.as_deref()),
            &pid,
            &manifest.id,
        )
        .await?;
        if manifest.allows("storage") {
            if let Some(next) = done.get("storage").map(Value::to_string) {
                if next != storage {
                    let _ = state
                        .store
                        .set_setting(&storage_key(&manifest.id), Some(&next));
                }
            }
        }
        notify_effects(
            &app,
            &manifest.name,
            chat_id.as_deref(),
            manifest.allows("send"),
            &done,
        );
        if done.get("ok").and_then(Value::as_bool) == Some(false) {
            let err = done
                .get("error")
                .and_then(Value::as_str)
                .unwrap_or("命令执行出错");
            return Err(err.to_owned());
        }
        let output = done.get("result").and_then(|v| match v {
            Value::Null => None,
            Value::String(s) if !s.trim().is_empty() => Some(s.clone()),
            other => Some(other.to_string()),
        });
        return Ok(PluginCommandResult {
            handled: true,
            plugin_name: manifest.name,
            output,
        });
    }
    Ok(PluginCommandResult {
        handled: false,
        plugin_name: String::new(),
        output: None,
    })
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BeforeSendOutcome {
    pub text: String,
    pub cancelled: bool,
    pub reply: Option<String>,
}

/// 玩家发消息前：`beforeSend` 钩子链，可改写文本、拦截发送或直接返回本地回复。
#[tauri::command]
pub async fn plugin_before_send(
    chat_id: String,
    text: String,
    profile_id: Option<String>,
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<BeforeSendOutcome, String> {
    let mut current = text;
    let pid = profile_id.unwrap_or_default();
    for (id, source, enabled) in enabled_plugins(&state.store) {
        if !enabled {
            continue;
        }
        let Ok(manifest) = parse(&source) else {
            continue;
        };
        if !manifest.hooks.contains("beforeSend") {
            continue;
        }
        let payload = json!({ "chatId": chat_id, "text": current });
        let storage = state
            .store
            .setting(&storage_key(&manifest.id))
            .ok()
            .flatten()
            .unwrap_or_else(|| "{}".into());
        match crate::sandbox::run_plugin(
            &app,
            &state,
            &source,
            "beforeSend",
            &payload,
            &storage,
            &policy_with_context(&manifest, &state.store, Some(&chat_id)),
            &pid,
            &manifest.id,
        )
        .await
        {
            Ok(done) => {
                notify_effects(
                    &app,
                    &manifest.name,
                    Some(&chat_id),
                    manifest.allows("send"),
                    &done,
                );
                if manifest.allows("storage") {
                    if let Some(next) = done.get("storage").map(Value::to_string) {
                        if next != storage {
                            let _ = state
                                .store
                                .set_setting(&storage_key(&manifest.id), Some(&next));
                        }
                    }
                }
                if let Some(res) = done.get("result") {
                    if let Some(s) = res.as_str() {
                        current = s.to_owned();
                    } else if let Some(obj) = res.as_object() {
                        if let Some(t) = obj.get("text").and_then(Value::as_str) {
                            current = t.to_owned();
                        }
                        if obj.get("cancel").and_then(Value::as_bool) == Some(true) {
                            let reply = obj.get("reply").and_then(Value::as_str).map(str::to_owned);
                            return Ok(BeforeSendOutcome {
                                text: current,
                                cancelled: true,
                                reply,
                            });
                        }
                    }
                }
            }
            Err(error) => {
                eprintln!("plugin {id} beforeSend failed: {error}");
                notify_error(&app, &manifest.name, Some(&chat_id), &error);
            }
        }
    }
    Ok(BeforeSendOutcome {
        text: current,
        cancelled: false,
        reply: None,
    })
}

/// 正文生成完毕、落楼前：`afterGenerate` 钩子链，可清洗/重写/美化输出文本。
pub async fn after_generate(
    app: &AppHandle,
    state: &AppState,
    chat_id: &str,
    text: String,
    profile_id: &str,
) -> String {
    let mut current = text;
    for (id, source, enabled) in enabled_plugins(&state.store) {
        if !enabled {
            continue;
        }
        let Ok(manifest) = parse(&source) else {
            continue;
        };
        if !manifest.hooks.contains("afterGenerate") {
            continue;
        }
        let payload = json!({ "chatId": chat_id, "text": current });
        let storage = state
            .store
            .setting(&storage_key(&manifest.id))
            .ok()
            .flatten()
            .unwrap_or_else(|| "{}".into());
        match crate::sandbox::run_plugin(
            app,
            state,
            &source,
            "afterGenerate",
            &payload,
            &storage,
            &policy_with_context(&manifest, &state.store, Some(chat_id)),
            profile_id,
            &manifest.id,
        )
        .await
        {
            Ok(done) => {
                notify_effects(
                    app,
                    &manifest.name,
                    Some(chat_id),
                    manifest.allows("send"),
                    &done,
                );
                if manifest.allows("storage") {
                    if let Some(next) = done.get("storage").map(Value::to_string) {
                        if next != storage {
                            let _ = state
                                .store
                                .set_setting(&storage_key(&manifest.id), Some(&next));
                        }
                    }
                }
                if let Some(res) = done.get("result") {
                    if let Some(s) = res.as_str() {
                        current = s.to_owned();
                    } else if let Some(t) = res.get("text").and_then(Value::as_str) {
                        current = t.to_owned();
                    }
                }
            }
            Err(error) => {
                eprintln!("plugin {id} afterGenerate failed: {error}");
                notify_error(app, &manifest.name, Some(chat_id), &error);
            }
        }
    }
    current
}

/// 通知已启用插件：对话已打开或楼层已回滚（异步旁路，不阻塞交互）。
pub async fn notify_lifecycle(
    app: &AppHandle,
    state: &AppState,
    hook: &str,
    chat_id: &str,
    extra: Value,
    profile_id: &str,
) {
    let mut payload = match extra {
        Value::Object(m) => m,
        _ => serde_json::Map::new(),
    };
    payload.insert("chatId".into(), Value::String(chat_id.to_owned()));
    let payload_val = Value::Object(payload);
    for (id, source, enabled) in enabled_plugins(&state.store) {
        if !enabled {
            continue;
        }
        let Ok(manifest) = parse(&source) else {
            continue;
        };
        if !manifest.hooks.contains(hook) {
            continue;
        }
        let storage = state
            .store
            .setting(&storage_key(&manifest.id))
            .ok()
            .flatten()
            .unwrap_or_else(|| "{}".into());
        match crate::sandbox::run_plugin(
            app,
            state,
            &source,
            hook,
            &payload_val,
            &storage,
            &policy_with_context(&manifest, &state.store, Some(chat_id)),
            profile_id,
            &manifest.id,
        )
        .await
        {
            Ok(done) => {
                notify_effects(
                    app,
                    &manifest.name,
                    Some(chat_id),
                    manifest.allows("send"),
                    &done,
                );
                if manifest.allows("storage") {
                    if let Some(next) = done.get("storage").map(Value::to_string) {
                        if next != storage {
                            let _ = state
                                .store
                                .set_setting(&storage_key(&manifest.id), Some(&next));
                        }
                    }
                }
            }
            Err(error) => {
                eprintln!("plugin {id} {hook} failed: {error}");
            }
        }
    }
}

#[tauri::command]
pub async fn plugin_notify_chat_open(
    chat_id: String,
    profile_id: Option<String>,
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<(), String> {
    notify_lifecycle(
        &app,
        &state,
        "onChatOpen",
        &chat_id,
        json!({}),
        profile_id.as_deref().unwrap_or_default(),
    )
    .await;
    Ok(())
}

// =========================================================================
// 原生 UI 贡献点（Contributes）与单插槽独立开关
// =========================================================================

fn slot_disabled_key(id: &str) -> String {
    format!("plugin_slot_disabled:{id}")
}

fn read_disabled_slots(store: &parink_core::Store, id: &str) -> Vec<String> {
    store
        .setting(&slot_disabled_key(id))
        .ok()
        .flatten()
        .and_then(|raw| serde_json::from_str::<Vec<String>>(&raw).ok())
        .unwrap_or_default()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginContributionBundle {
    pub plugin_id: String,
    pub plugin_name: String,
    pub contributes: PluginContributes,
    pub disabled_slots: Vec<String>,
}

#[tauri::command]
pub fn list_plugin_contributions(
    state: State<'_, AppState>,
) -> Result<Vec<PluginContributionBundle>, String> {
    let mut out = Vec::new();
    for (_id, source, enabled) in enabled_plugins(&state.store) {
        if !enabled {
            continue;
        }
        let Ok(manifest) = parse(&source) else {
            continue;
        };
        let c = &manifest.contributes;
        let has_any = !c.composer_actions.is_empty()
            || !c.composer_strip.is_empty()
            || !c.composer_tools.is_empty()
            || !c.message_actions.is_empty()
            || !c.session_actions.is_empty()
            || !c.turn_note.is_empty()
            || !c.panels.is_empty();
        if !has_any {
            continue;
        }
        let disabled_slots = read_disabled_slots(&state.store, &manifest.id);
        out.push(PluginContributionBundle {
            plugin_id: manifest.id,
            plugin_name: manifest.name,
            contributes: manifest.contributes,
            disabled_slots,
        });
    }
    Ok(out)
}

#[tauri::command]
pub fn set_plugin_slot_enabled(
    plugin_id: String,
    slot: String,
    enabled: bool,
    state: State<'_, AppState>,
) -> Result<Vec<String>, String> {
    let mut disabled = read_disabled_slots(&state.store, &plugin_id);
    if enabled {
        disabled.retain(|s| s != &slot);
    } else if !disabled.contains(&slot) {
        disabled.push(slot);
    }
    let encoded = serde_json::to_string(&disabled).map_err(|e| e.to_string())?;
    state
        .store
        .set_setting(&slot_disabled_key(&plugin_id), Some(&encoded))
        .map_err(|e| e.to_string())?;
    Ok(disabled)
}

#[tauri::command]
#[allow(clippy::too_many_arguments)]
pub async fn run_plugin_action(
    plugin_id: String,
    action_id: String,
    surface: String,
    chat_id: Option<String>,
    message: Option<Value>,
    draft: Option<String>,
    profile_id: Option<String>,
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<Value, String> {
    let (source, enabled) =
        plugin_doc(&state.store, &plugin_id)?.ok_or_else(|| "插件不存在".to_owned())?;
    if !enabled {
        return Err("插件未启用".into());
    }
    let manifest = parse(&source)?;
    let event = match surface.as_str() {
        "strip" => format!("strip:{action_id}"),
        "turnNote" => format!("turnNote:{action_id}"),
        _ => format!("action:{action_id}"),
    };
    let payload = json!({
        "actionId": action_id,
        "surface": surface,
        "chatId": chat_id,
        "message": message,
        "draft": draft,
    });
    let storage = state
        .store
        .setting(&storage_key(&manifest.id))
        .ok()
        .flatten()
        .unwrap_or_else(|| "{}".into());
    let pid = profile_id.unwrap_or_default();
    let done = crate::sandbox::run_plugin(
        &app,
        &state,
        &source,
        &event,
        &payload,
        &storage,
        &policy_with_context(&manifest, &state.store, chat_id.as_deref()),
        &pid,
        &manifest.id,
    )
    .await?;
    if manifest.allows("storage") {
        if let Some(next) = done.get("storage").map(Value::to_string) {
            if next != storage {
                let _ = state
                    .store
                    .set_setting(&storage_key(&manifest.id), Some(&next));
            }
        }
    }
    notify_effects(
        &app,
        &manifest.name,
        chat_id.as_deref(),
        manifest.allows("send"),
        &done,
    );
    if done.get("ok").and_then(Value::as_bool) == Some(false) {
        let err = done
            .get("error")
            .and_then(Value::as_str)
            .unwrap_or("插件动作执行失败");
        return Err(err.to_owned());
    }
    Ok(done.get("result").cloned().unwrap_or(Value::Null))
}
