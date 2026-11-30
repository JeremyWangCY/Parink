use std::collections::HashSet;
use std::time::Duration;

use parink_core::model::{DocumentSummary, PromptMessage};
use parink_core::ModelConfig;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::{AppHandle, State};
use tokio_util::sync::CancellationToken;

use super::{
    enabled_plugins, notify_effects, parse, parse_panel_nodes, plugin_doc, policy_with_context,
    result_text, storage_key, Manifest, PanelNode, PluginConfigField, MAX_SOURCE,
};
use crate::AppState;

const MAX_BODY: usize = 1 << 20;
pub(super) const MAX_FETCHES: usize = 20;
pub(super) const MAX_ASKS: usize = 5;
const ASK_LIMIT: usize = 20_000;

pub(super) fn host_ok(hosts: &[String], url: &str) -> bool {
    let Ok(parsed) = url::Url::parse(url) else {
        return false;
    };
    let scheme = parsed.scheme();
    let host = parsed.host_str().unwrap_or_default().to_lowercase();
    let loopback = host == "localhost" || host == "127.0.0.1";
    if scheme != "https" && !(scheme == "http" && loopback) {
        return false;
    }
    hosts.iter().any(|pattern| {
        if pattern == "*" {
            true
        } else if let Some(suffix) = pattern.strip_prefix("*.") {
            host.ends_with(&format!(".{suffix}"))
        } else {
            host == *pattern
        }
    })
}

async fn read_body(response: reqwest::Response) -> Result<Value, String> {
    let status = response.status().as_u16();
    let headers = response
        .headers()
        .iter()
        .map(|(key, value)| {
            (
                key.to_string(),
                Value::String(value.to_str().unwrap_or_default().to_owned()),
            )
        })
        .collect::<serde_json::Map<_, _>>();
    let bytes = response.bytes().await.map_err(|error| error.to_string())?;
    let text = String::from_utf8_lossy(&bytes[..bytes.len().min(MAX_BODY)]).into_owned();
    Ok(json!({ "status": status, "headers": headers, "body": text }))
}

async fn fetch_request(request: &Value, hosts: &[String]) -> Result<Value, String> {
    let url = request
        .get("url")
        .and_then(Value::as_str)
        .unwrap_or_default();
    if !host_ok(hosts, url) {
        return Err(format!("没有权限访问 {url}"));
    }
    let method = request
        .get("method")
        .and_then(Value::as_str)
        .unwrap_or("GET");
    let body = request
        .get("body")
        .and_then(Value::as_str)
        .map(str::to_owned);
    let headers = request
        .get("headers")
        .and_then(Value::as_object)
        .cloned()
        .unwrap_or_default();
    let client = crate::http::no_redirect()?;
    let mut builder = client
        .request(
            method
                .parse::<reqwest::Method>()
                .map_err(|_| format!("不认识的请求方法 {method}"))?,
            url,
        )
        .timeout(Duration::from_secs(20));
    for (key, value) in headers {
        if let Some(text) = value.as_str() {
            builder = builder.header(key, text);
        }
    }
    if let Some(body) = body.filter(|_| method != "GET" && method != "HEAD") {
        builder = builder.body(body);
    }
    read_body(builder.send().await.map_err(|error| error.to_string())?).await
}

async fn ask_model(
    config: &ModelConfig,
    messages: &Value,
    system: Option<&str>,
) -> Result<String, String> {
    let turns = messages
        .as_array()
        .map(|items| {
            items
                .iter()
                .filter_map(|item| {
                    let role = item.get("role").and_then(Value::as_str).unwrap_or("user");
                    let content = item.get("content").and_then(Value::as_str)?;
                    let content = content.chars().take(ASK_LIMIT).collect::<String>();
                    Some(if role == "assistant" {
                        PromptMessage::assistant(content)
                    } else {
                        PromptMessage::user(content)
                    })
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();
    if turns.is_empty() {
        return Err("ask 没有内容".into());
    }
    let mut all = Vec::new();
    if let Some(system) = system.filter(|value| !value.trim().is_empty()) {
        all.push(PromptMessage::system(
            system.chars().take(ASK_LIMIT).collect::<String>(),
        ));
    }
    all.extend(turns);
    let mut text = String::new();
    parink_core::llm::stream_model(config, &all, CancellationToken::new(), |delta| {
        text.push_str(delta)
    })
    .await
    .map(|_| text)
    .map_err(|error| error.to_string())
}

#[tauri::command]
pub async fn plugin_run(
    plugin_id: String,
    event: String,
    payload: Option<Value>,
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
    let payload = payload.unwrap_or_else(|| json!({}));
    let storage = state
        .store
        .setting(&storage_key(&manifest.id))
        .ok()
        .flatten()
        .unwrap_or_else(|| "{}".into());
    let pid = profile_id.unwrap_or_default();
    let chat_id = payload.get("chatId").and_then(Value::as_str);
    let result = crate::sandbox::run_plugin(
        &app,
        &state,
        &source,
        &event,
        &payload,
        &storage,
        &policy_with_context(&manifest, &state.store, chat_id),
        &pid,
        &manifest.id,
    )
    .await?;
    let done = result;
    if manifest.allows("storage") {
        if let Some(next) = done.get("storage").map(Value::to_string) {
            if next != storage {
                let _ = state
                    .store
                    .set_setting(&storage_key(&manifest.id), Some(&next));
            }
        }
    }
    let chat_id = payload.get("chatId").and_then(Value::as_str);
    notify_effects(
        &app,
        &manifest.name,
        chat_id,
        manifest.allows("send"),
        &done,
    );
    Ok(done)
}

/// 切换插件启用状态：读写文档内 `enabled` 字段，不恒为 true。
/// 文档 `name` 沿用列表现值（内置插件是「联网搜索」这类展示名），不能被 id 覆盖。
pub fn set_plugin_enabled(
    store: &parink_core::Store,
    name: &str,
    enabled: bool,
) -> Result<DocumentSummary, String> {
    let raw = store
        .doc_get(crate::features::PLUGIN_KIND, name)
        .map_err(|error| error.to_string())?
        .ok_or_else(|| "插件不存在".to_owned())?;
    let mut value: Value = serde_json::from_str(&raw).unwrap_or_else(|_| json!({ "source": raw }));
    value["enabled"] = Value::Bool(enabled);
    let listed = store
        .doc_list(crate::features::PLUGIN_KIND)
        .map_err(|error| error.to_string())?
        .into_iter()
        .find(|item| item.id == name)
        .ok_or_else(|| "插件保存后读取失败".to_owned())?;
    store
        .doc_put(
            crate::features::PLUGIN_KIND,
            name,
            &listed.name,
            &serde_json::to_string(&value).map_err(|error| error.to_string())?,
        )
        .map_err(|error| error.to_string())?;
    Ok(listed)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginSourcePreview {
    pub source: String,
    pub id: String,
    pub name: String,
    pub version: String,
    pub description: String,
    pub permissions: Vec<String>,
    pub hooks: Vec<String>,
    pub hosts: Vec<String>,
    pub tools: Vec<String>,
    #[serde(default)]
    pub commands: Vec<String>,
}

pub fn list_ui_plugins_inner(store: &parink_core::Store) -> Vec<DocumentSummary> {
    let docs = store
        .doc_list(crate::features::PLUGIN_KIND)
        .unwrap_or_default();
    let enabled_set: HashSet<String> = enabled_plugins(store)
        .into_iter()
        .filter(|(_, source, enabled)| *enabled && parse(source).is_ok_and(|m| m.allows("ui")))
        .map(|(id, _, _)| id)
        .collect();
    docs.into_iter()
        .filter(|doc| enabled_set.contains(&doc.id))
        .collect()
}

#[tauri::command]
pub fn list_ui_plugins(state: State<'_, AppState>) -> Result<Vec<DocumentSummary>, String> {
    Ok(list_ui_plugins_inner(&state.store))
}

/// 打开或交互插件面板：`action` 为空代表首屏，否则是点击了对应按钮。
#[tauri::command]
pub async fn run_plugin_panel(
    id: String,
    chat_id: Option<String>,
    action: Option<String>,
    values: Option<Value>,
    profile_id: Option<String>,
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<Vec<PanelNode>, String> {
    let (source, enabled) =
        plugin_doc(&state.store, &id)?.ok_or_else(|| "插件不存在".to_owned())?;
    if !enabled {
        return Err("插件未启用".into());
    }
    let manifest = parse(&source)?;
    if !manifest.allows("ui") {
        return Err("这个插件没有声明 ui 权限".into());
    }
    let mut payload = serde_json::Map::new();
    payload.insert(
        "action".into(),
        action.map(Value::String).unwrap_or(Value::Null),
    );
    payload.insert(
        "values".into(),
        values.filter(Value::is_object).unwrap_or_else(|| json!({})),
    );
    if manifest.allows("chat") {
        if let Some(cid) = chat_id.as_deref().filter(|s| !s.trim().is_empty()) {
            payload.insert("chatId".into(), Value::String(cid.to_owned()));
            if let Ok(history) = state.store.all_messages(cid) {
                let messages: Vec<Value> = history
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
                    .collect();
                payload.insert("messages".into(), Value::Array(messages));
                if let Some(variables) = history.iter().rev().find_map(|m| {
                    m.variables
                        .as_deref()
                        .and_then(|raw| serde_json::from_str::<Value>(raw).ok())
                }) {
                    payload.insert("variables".into(), variables);
                }
            }
        }
    }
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
        "panel",
        &Value::Object(payload),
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
        let error = done
            .get("error")
            .and_then(Value::as_str)
            .unwrap_or("插件面板运行出错");
        return Err(error.to_owned());
    }
    Ok(parse_panel_nodes(
        done.get("result").unwrap_or(&Value::Null),
    ))
}

pub fn validate_plugin_url(url: &str) -> Result<reqwest::Url, String> {
    let parsed = reqwest::Url::parse(url.trim()).map_err(|_| "网址格式不对".to_owned())?;
    let host = parsed
        .host_str()
        .map(str::to_ascii_lowercase)
        .unwrap_or_default();
    let loopback = host == "localhost" || host == "127.0.0.1";
    if parsed.scheme() != "https" && !(parsed.scheme() == "http" && loopback) {
        return Err("只支持 https 网址（本机调试允许 http://localhost 或 127.0.0.1）".into());
    }
    Ok(parsed)
}

pub fn preview_from_source(source: String) -> Result<PluginSourcePreview, String> {
    let manifest = parse(&source)?;
    let mut permissions: Vec<String> = manifest.permissions.into_iter().collect();
    permissions.sort();
    let mut hooks: Vec<String> = manifest.hooks.into_iter().collect();
    hooks.sort();
    let tools = manifest.tools.into_iter().map(|t| t.name).collect();
    let commands = manifest.commands.into_iter().map(|c| c.name).collect();
    Ok(PluginSourcePreview {
        source,
        id: manifest.id,
        name: manifest.name,
        version: manifest.version,
        description: manifest.description,
        permissions,
        hooks,
        hosts: manifest.hosts,
        tools,
        commands,
    })
}

#[tauri::command]
pub fn inspect_plugin_file(path: String) -> Result<PluginSourcePreview, String> {
    let bytes = std::fs::read(&path).map_err(|error| format!("读取插件文件失败：{error}"))?;
    if bytes.len() > MAX_SOURCE {
        return Err("插件太大（上限 1MB）".into());
    }
    let source = String::from_utf8(bytes).map_err(|_| "插件文件不是 UTF-8 文本".to_owned())?;
    preview_from_source(source)
}

#[tauri::command]
pub async fn inspect_plugin_url(url: String) -> Result<PluginSourcePreview, String> {
    let parsed = validate_plugin_url(&url)?;
    let client = crate::http::shared()?;
    let response = client
        .get(parsed)
        .timeout(Duration::from_secs(20))
        .send()
        .await
        .map_err(|error| format!("下载插件失败：{error}"))?;
    let status = response.status();
    if !status.is_success() {
        return Err(format!("HTTP {}", status.as_u16()));
    }
    let bytes = response
        .bytes()
        .await
        .map_err(|error| format!("读取插件响应失败：{error}"))?;
    if bytes.len() > MAX_SOURCE {
        return Err("插件太大（上限 1MB）".into());
    }
    let source =
        String::from_utf8(bytes.to_vec()).map_err(|_| "下载的插件不是 UTF-8 文本".to_owned())?;
    preview_from_source(source)
}

#[tauri::command]
pub fn plugin_set_enabled(
    name: String,
    enabled: bool,
    state: State<'_, AppState>,
) -> Result<DocumentSummary, String> {
    set_plugin_enabled(&state.store, &name, enabled)
}

/// 工具循环里回跑某个插件的工具：以 `tool:<name>` 事件进沙箱，复用现有 fetch/ask 预算通道，
/// 返回插件给模型的 JSON 文本。失败返回错误文本由调用方回灌给模型。
#[allow(clippy::too_many_arguments)]
pub async fn run_tool(
    app: &AppHandle,
    state: &AppState,
    plugin_id: &str,
    tool_name: &str,
    args: &Value,
    chat_id: &str,
    profile_id: &str,
) -> Result<String, String> {
    let (source, enabled) =
        plugin_doc(&state.store, plugin_id)?.ok_or_else(|| "插件不存在".to_owned())?;
    if !enabled {
        return Err("插件未启用".into());
    }
    let manifest = parse(&source)?;
    if !manifest.allows("tools") {
        return Err("插件没有 tools 权限".into());
    }
    if !manifest.tools.iter().any(|spec| spec.name == tool_name) {
        return Err(format!("插件没有工具 {tool_name}"));
    }
    // chat 权限门控：未声明 chat 就不把最近楼层塞进载荷。
    let messages: Vec<Value> =
        if manifest.allows("chat") {
            state
                .store
                .all_messages(chat_id)
                .map(|history| {
                    history
                    .iter()
                    .rev()
                    .take(6)
                    .rev()
                    .map(|message| json!({
                        "role": if message.role == "assistant" { "assistant" } else { "user" },
                        "content": message.content,
                    }))
                    .collect::<Vec<_>>()
                })
                .unwrap_or_default()
        } else {
            Vec::new()
        };
    let payload = json!({
        "args": args,
        "ctx": { "chatId": chat_id, "messages": messages },
    });
    let storage = state
        .store
        .setting(&storage_key(&manifest.id))
        .ok()
        .flatten()
        .unwrap_or_else(|| "{}".into());
    let result = crate::sandbox::run_plugin(
        app,
        state,
        &source,
        &format!("tool:{tool_name}"),
        &payload,
        &storage,
        &policy_with_context(&manifest, &state.store, Some(chat_id)),
        profile_id,
        &manifest.id,
    )
    .await?;
    if manifest.allows("storage") {
        if let Some(next) = result.get("storage").map(Value::to_string) {
            if next != storage {
                let _ = state
                    .store
                    .set_setting(&storage_key(&manifest.id), Some(&next));
            }
        }
    }
    notify_effects(
        app,
        &manifest.name,
        Some(chat_id),
        manifest.allows("send"),
        &result,
    );
    Ok(result_text(&result))
}

#[derive(Clone, Copy)]
pub(super) enum PluginBudgetSlot {
    Fetch,
    Ask,
}

pub(super) fn try_consume_plugin_budget(
    state: &AppState,
    run_id: &str,
    slot: PluginBudgetSlot,
) -> Result<(), String> {
    let mut budgets = state
        .plugin_budget
        .lock()
        .map_err(|_| "插件预算锁失效".to_owned())?;
    let entry = budgets.entry(run_id.to_owned()).or_insert((0, 0));
    match slot {
        PluginBudgetSlot::Fetch => {
            if entry.0 >= MAX_FETCHES {
                return Err("没有联网权限或联网次数太多".to_owned());
            }
            entry.0 += 1;
        }
        PluginBudgetSlot::Ask => {
            if entry.1 >= MAX_ASKS {
                return Err("没有调用模型权限或调用次数太多".to_owned());
            }
            entry.1 += 1;
        }
    }
    Ok(())
}

#[tauri::command]
pub async fn plugin_requests(
    id: String,
    requests: Option<Vec<Value>>,
    policy: Value,
    profile_id: Option<String>,
    state: State<'_, AppState>,
) -> Result<Vec<Value>, String> {
    let hosts: Vec<String> = policy
        .get("hosts")
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(Value::as_str)
                .map(str::to_owned)
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();
    let permissions: HashSet<String> = policy
        .get("permissions")
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(Value::as_str)
                .map(str::to_owned)
                .collect::<Vec<_>>()
        })
        .unwrap_or_default()
        .into_iter()
        .collect();
    let config = profile_id
        .filter(|value| !value.trim().is_empty())
        .and_then(|profile| state.store.profile(&profile).ok().flatten())
        .map(|profile| ModelConfig {
            kind: profile.kind,
            endpoint: profile.endpoint,
            model: profile.model,
            api_key: crate::commands::read_secret(&profile.id).unwrap_or_default(),
            temperature: profile.temperature,
            max_tokens: profile.max_tokens,
            reasoning: profile.reasoning.or_else(|| Some("low".into())),
            context_size: profile.context_size,
        });
    let plugin_id = policy
        .get("id")
        .and_then(Value::as_str)
        .unwrap_or(&id)
        .to_owned();
    let default_chat_id = policy
        .get("chatId")
        .and_then(Value::as_str)
        .map(str::to_owned);
    let mut out = Vec::new();
    for request in requests.unwrap_or_default() {
        let request_id = request.get("id").cloned().unwrap_or(Value::Null);
        let kind = request
            .get("kind")
            .and_then(Value::as_str)
            .unwrap_or_default();
        let value = match kind {
            "fetch" => {
                if !permissions.contains("net") {
                    Err("没有联网权限或联网次数太多".to_owned())
                } else if let Err(error) =
                    try_consume_plugin_budget(&state, &id, PluginBudgetSlot::Fetch)
                {
                    Err(error)
                } else {
                    fetch_request(&request, &hosts).await
                }
            }
            "ask" => {
                if !permissions.contains("model") {
                    Err("没有调用模型权限或调用次数太多".to_owned())
                } else {
                    let custom_cfg = request
                        .get("profileId")
                        .and_then(Value::as_str)
                        .filter(|s| !s.trim().is_empty())
                        .and_then(|pid| state.store.profile(pid).ok().flatten())
                        .map(|profile| ModelConfig {
                            kind: profile.kind,
                            endpoint: profile.endpoint,
                            model: profile.model,
                            api_key: crate::commands::read_secret(&profile.id).unwrap_or_default(),
                            temperature: profile.temperature,
                            max_tokens: profile.max_tokens,
                            reasoning: profile.reasoning.or_else(|| Some("low".into())),
                            context_size: profile.context_size,
                        });
                    let mut chosen = custom_cfg.or_else(|| config.clone());
                    if let Some(cfg) = chosen.as_mut() {
                        if let Some(temp) = request.get("temperature").and_then(Value::as_f64) {
                            cfg.temperature = temp.clamp(0.0, 2.0);
                        }
                        if let Some(mt) = request.get("maxTokens").and_then(Value::as_i64) {
                            cfg.max_tokens = mt.clamp(64, 65536);
                        }
                        if let Err(error) =
                            try_consume_plugin_budget(&state, &id, PluginBudgetSlot::Ask)
                        {
                            Err(error)
                        } else {
                            ask_model(
                                cfg,
                                &request.get("messages").cloned().unwrap_or(Value::Null),
                                request.get("system").and_then(Value::as_str),
                            )
                            .await
                            .map(Value::String)
                        }
                    } else {
                        Err("还没有配置模型".to_owned())
                    }
                }
            }
            other => {
                if let Some(res) = crate::plugin_api::handle_request(
                    other,
                    &request,
                    &plugin_id,
                    default_chat_id.as_deref(),
                    &permissions,
                    &state,
                ) {
                    res
                } else {
                    Err(format!("不认识的请求：{other}"))
                }
            }
        };
        out.push(match value {
            Ok(value) => json!({ "id": request_id, "value": value }),
            Err(error) => json!({ "id": request_id, "error": error }),
        });
    }
    Ok(out)
}

fn config_key(id: &str) -> String {
    format!("plugin_config:{id}")
}

/// 读取插件的合并配置（清单默认值 + 用户保存覆盖值）。
pub fn read_plugin_config_values(store: &parink_core::Store, manifest: &Manifest) -> Value {
    let mut map = serde_json::Map::new();
    for field in &manifest.config {
        map.insert(field.key.clone(), field.default.clone());
    }
    if let Ok(Some(raw)) = store.setting(&config_key(&manifest.id)) {
        if let Ok(Value::Object(saved)) = serde_json::from_str::<Value>(&raw) {
            for (k, v) in saved {
                map.insert(k, v);
            }
        }
    }
    Value::Object(map)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PluginConfigBundle {
    pub id: String,
    pub schema: Vec<PluginConfigField>,
    pub values: Value,
}

#[tauri::command]
pub fn read_plugin_config(
    id: String,
    state: State<'_, AppState>,
) -> Result<PluginConfigBundle, String> {
    let (source, _enabled) =
        plugin_doc(&state.store, &id)?.ok_or_else(|| "插件不存在".to_owned())?;
    let manifest = parse(&source)?;
    let values = read_plugin_config_values(&state.store, &manifest);
    Ok(PluginConfigBundle {
        id: manifest.id,
        schema: manifest.config,
        values,
    })
}

#[tauri::command]
pub fn save_plugin_config(
    id: String,
    values: Value,
    state: State<'_, AppState>,
) -> Result<PluginConfigBundle, String> {
    let (source, _enabled) =
        plugin_doc(&state.store, &id)?.ok_or_else(|| "插件不存在".to_owned())?;
    let manifest = parse(&source)?;
    if !values.is_object() {
        return Err("插件配置必须是 JSON 对象".into());
    }
    let encoded = serde_json::to_string(&values).map_err(|e| e.to_string())?;
    state
        .store
        .set_setting(&config_key(&manifest.id), Some(&encoded))
        .map_err(|e| e.to_string())?;
    let merged = read_plugin_config_values(&state.store, &manifest);
    Ok(PluginConfigBundle {
        id: manifest.id,
        schema: manifest.config,
        values: merged,
    })
}
