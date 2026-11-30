//! 外部 JS 插件宿主：按 Kotlin `PluginHost` 的语义解析 `/*@parink` 清单，
//! 在隐藏模板沙箱里运行，处理 fetch / ask 请求和 storage、effects。

pub mod builtin;
pub mod hooks;
pub mod host;

pub use builtin::*;
pub use hooks::*;
pub use host::*;
#[allow(unused_imports)]
pub use parink_core::plugin_manifest::{
    parse_manifest as parse, parse_panel_nodes, Manifest, PanelKeyValueItem, PanelListItem,
    PanelNode, PanelStepItem, PluginCommandSpec, PluginConfigField, PluginContributes,
    PluginPanelSpec, PluginSlotAction, PluginStaticEffect, PluginStripSpec, PluginTurnNoteSpec,
    MAX_SOURCE, PANEL_MAX_DEPTH, PANEL_MAX_NODES, PANEL_TEXT_LIMIT,
};

use serde_json::{json, Value};
use tauri::{AppHandle, Emitter};

pub(super) fn policy_with_context(
    manifest: &Manifest,
    store: &parink_core::Store,
    chat_id: Option<&str>,
) -> Value {
    let mut p = manifest.policy();
    if let Some(obj) = p.as_object_mut() {
        if let Some(cid) = chat_id.filter(|s| !s.trim().is_empty()) {
            obj.insert("chatId".into(), Value::String(cid.to_owned()));
        }
        obj.insert("config".into(), read_plugin_config_values(store, manifest));
    }
    p
}

/// 把文档里的 data 解析成 (源码, 是否启用)。兼容桌面现有的纯 JSON 配置和 Android 的 `{source}`。
fn plugin_doc(store: &parink_core::Store, name: &str) -> Result<Option<(String, bool)>, String> {
    let raw = store
        .doc_get(crate::features::PLUGIN_KIND, name)
        .map_err(|error| error.to_string())?;
    let Some(raw) = raw else { return Ok(None) };
    let value: Value = serde_json::from_str(&raw).unwrap_or(json!({ "source": raw }));
    let source = value
        .get("source")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_owned();
    let enabled = value
        .get("enabled")
        .and_then(Value::as_bool)
        .unwrap_or(true);
    Ok(Some((source, enabled)))
}

fn enabled_plugins(store: &parink_core::Store) -> Vec<(String, String, bool)> {
    store
        .doc_list(crate::features::PLUGIN_KIND)
        .unwrap_or_default()
        .into_iter()
        .filter_map(|doc| {
            let (source, enabled) = plugin_doc(store, &doc.id).ok()??;
            Some((doc.id, source, enabled))
        })
        .collect()
}

fn storage_key(id: &str) -> String {
    format!("plugin_storage:{id}")
}

/// 沙箱返回值转成交给模型的文本：字符串直接用，对象序列化成 JSON，空值给占位。
fn result_text(result: &Value) -> String {
    match result {
        Value::String(text) => text.clone(),
        Value::Null => "（没有结果）".to_owned(),
        other => other.to_string(),
    }
}

/// Kotlin 的 PluginHost.notices：插件 effects 要交给对话界面，不能只留在返回值里。
fn notify_effects(
    app: &AppHandle,
    plugin: &str,
    chat_id: Option<&str>,
    allow_send: bool,
    result: &Value,
) {
    let Some(effects) = result.get("effects").and_then(Value::as_array) else {
        return;
    };
    for effect in effects {
        let Some(kind) = effect.get("type").and_then(Value::as_str) else {
            continue;
        };
        let Some(text) = effect.get("text").and_then(Value::as_str) else {
            continue;
        };
        if kind != "toast" && kind != "input" && kind != "send" {
            continue;
        }
        if (kind == "input" || kind == "send") && !allow_send {
            continue;
        }
        let _ = app.emit(
            "plugin-notice",
            json!({
                "plugin": plugin,
                "chatId": chat_id,
                "effect": { "type": kind, "text": text.chars().take(4000).collect::<String>() },
            }),
        );
    }
}

fn notify_error(app: &AppHandle, plugin: &str, chat_id: Option<&str>, text: &str) {
    let _ = app.emit(
        "plugin-notice",
        json!({
            "plugin": plugin,
            "chatId": chat_id,
            "effect": { "type": "toast", "text": format!("出错：{text}").chars().take(4000).collect::<String>() },
        }),
    );
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::AppState;

    #[test]
    fn parses_a_kotlin_plugin_manifest() {
        let source = r#"/*@parink {"id":"smoke-test","name":"冒烟","permissions":["storage","prompt"],"hooks":["prompt"],"hosts":[]} */
parink.on('prompt', () => 'ok')
"#;
        let manifest = parse(source).unwrap();
        assert_eq!(manifest.id, "smoke-test");
        assert_eq!(manifest.name, "冒烟");
        assert!(manifest.allows("prompt"));
        assert!(manifest.hooks.contains("prompt"));
    }

    /// 旧插件文件头是 `/*@gorp`：升级后必须还能解析（历史插件/卡片脚本不动）。
    #[test]
    fn parses_legacy_gorp_manifest_marker() {
        let source = r#"/*@gorp {"id":"legacy","name":"旧插件","permissions":["prompt"],"hooks":["prompt"]} */
gorp.on('prompt', () => 'ok')
"#;
        let manifest = parse(source).unwrap();
        assert_eq!(manifest.id, "legacy");
        assert!(manifest.allows("prompt"));
    }

    #[test]
    fn rejects_prompt_hook_without_permission() {
        let source =
            r#"/*@parink {"id":"bad","name":"坏插件","permissions":[],"hooks":["prompt"]} */"#;
        assert!(parse(source).is_err());
    }

    #[test]
    fn parses_tools_and_rejects_reserved_names() {
        let source = r#"/*@parink {"id":"tool-demo","name":"工具","permissions":["tools"],"tools":[{"name":"my_tool","description":"做一件事","parameters":{"type":"object","properties":{"q":{"type":"string"}}}}]} */"#;
        let manifest = parse(source).unwrap();
        assert_eq!(manifest.tools.len(), 1);
        assert_eq!(manifest.tools[0].name, "my_tool");

        let reserved = r#"/*@parink {"id":"tool-bad","name":"坏","permissions":["tools"],"tools":[{"name":"web_search","description":"x"}]} */"#;
        assert!(parse(reserved).is_err());

        let duplicate = r#"/*@parink {"id":"tool-dup","name":"重","permissions":["tools"],"tools":[{"name":"a","description":"x"},{"name":"a","description":"y"}]} */"#;
        assert!(parse(duplicate).is_err());
    }

    #[test]
    fn host_allow_list_matches_wildcard_and_loopback() {
        assert!(host_ok(
            &["*.example.com".into()],
            "https://api.example.com/x"
        ));
        assert!(!host_ok(
            &["example.com".into()],
            "https://api.example.com/x"
        ));
        assert!(host_ok(&["localhost".into()], "http://localhost:8080/x"));
        assert!(!host_ok(&["example.com".into()], "http://example.com/x"));
    }

    fn temp_store(tag: &str) -> parink_core::Store {
        let dir =
            std::env::temp_dir().join(format!("parink-plugin-{tag}-{}", uuid::Uuid::new_v4()));
        parink_core::Store::open(dir).expect("临时 Store 打开失败")
    }

    #[test]
    fn director_prompt_parses_asset_with_key_fragments() {
        let director = director_prompt().expect("导演词解析失败");
        assert!(!director.trim().is_empty());
        assert!(director.contains("每轮必出图"));
        assert!(director.contains("image###"));
        assert!(director.contains("NAI V5"));
    }

    #[test]
    fn builtin_source_passes_manifest_parse() {
        let source = builtin_plugin_source().expect("插件源码生成失败");
        let manifest = parse(&source).expect("插件清单解析失败");
        assert_eq!(manifest.id, Z_ILLUSTRATION_PLUGIN_ID);
        assert_eq!(manifest.name, "z插图 · NAI V5 插画导演");
        assert!(manifest.hooks.contains("prompt"));
        assert!(manifest.allows("prompt"));
        // 钩子返回体里带得到导演规则。
        assert!(source.contains("parink.on('prompt'"));
        assert!(source.contains("每轮必出图"));
    }

    #[test]
    fn seed_is_idempotent_and_keeps_existing_doc() {
        let store = temp_store("seed");
        seed_builtin_plugin(&store).expect("首次播种失败");
        let first = store
            .doc_get(crate::features::PLUGIN_KIND, Z_ILLUSTRATION_PLUGIN_ID)
            .expect("读取失败")
            .expect("播种后文档应存在");
        assert!(builtin_plugin_enabled(&store));

        // 模拟用户改动文档内容；二次 seed 不得覆盖。
        let tampered = first.replace("每轮必出图", "用户改过的规则");
        store
            .doc_put(
                crate::features::PLUGIN_KIND,
                Z_ILLUSTRATION_PLUGIN_ID,
                Z_ILLUSTRATION_PLUGIN_ID,
                &tampered,
            )
            .expect("写入失败");
        seed_builtin_plugin(&store).expect("二次播种失败");
        let second = store
            .doc_get(crate::features::PLUGIN_KIND, Z_ILLUSTRATION_PLUGIN_ID)
            .expect("读取失败")
            .expect("文档仍应存在");
        assert_eq!(second, tampered, "二次 seed 不得覆盖已有文档");
        assert!(second.contains("用户改过的规则"));
        assert!(!second.contains("每轮必出图"));

        // 用户删掉文档后，标记已落库，重启 seed 不复活。
        store
            .doc_delete(crate::features::PLUGIN_KIND, Z_ILLUSTRATION_PLUGIN_ID)
            .expect("删除失败");
        seed_builtin_plugin(&store).expect("删除后播种失败");
        assert!(store
            .doc_get(crate::features::PLUGIN_KIND, Z_ILLUSTRATION_PLUGIN_ID)
            .expect("读取失败")
            .is_none());
    }

    #[test]
    fn seed_does_not_overwrite_preexisting_doc() {
        let store = temp_store("preexist");
        // 用户在播种前已经导入了同名插件文档。
        let preexisting = json!({ "source": "用户自带插件", "enabled": false });
        store
            .doc_put(
                crate::features::PLUGIN_KIND,
                Z_ILLUSTRATION_PLUGIN_ID,
                Z_ILLUSTRATION_PLUGIN_ID,
                &serde_json::to_string(&preexisting).expect("序列化失败"),
            )
            .expect("写入失败");
        seed_builtin_plugin(&store).expect("播种失败");
        let raw = store
            .doc_get(crate::features::PLUGIN_KIND, Z_ILLUSTRATION_PLUGIN_ID)
            .expect("读取失败")
            .expect("文档应保留");
        assert!(raw.contains("用户自带插件"));
        assert!(!builtin_plugin_enabled(&store));
    }

    #[test]
    fn builtin_enabled_follows_doc_state() {
        let store = temp_store("enable");
        assert!(!builtin_plugin_enabled(&store));
        seed_builtin_plugin(&store).expect("播种失败");
        assert!(builtin_plugin_enabled(&store));

        // 禁用后不再视为启用。
        let raw = store
            .doc_get(crate::features::PLUGIN_KIND, Z_ILLUSTRATION_PLUGIN_ID)
            .expect("读取失败")
            .expect("文档应存在");
        let mut value: Value = serde_json::from_str(&raw).expect("文档应是合法 JSON");
        value["enabled"] = Value::Bool(false);
        store
            .doc_put(
                crate::features::PLUGIN_KIND,
                Z_ILLUSTRATION_PLUGIN_ID,
                Z_ILLUSTRATION_PLUGIN_ID,
                &serde_json::to_string(&value).expect("序列化失败"),
            )
            .expect("写入失败");
        assert!(!builtin_plugin_enabled(&store));
    }

    #[test]
    fn web_search_source_passes_manifest_parse() {
        let source = web_search_plugin_source().expect("联网插件源码生成失败");
        let manifest = parse(&source).expect("联网插件清单解析失败");
        assert_eq!(manifest.id, WEB_SEARCH_PLUGIN_ID);
        assert_eq!(manifest.name, "联网搜索");
        assert!(manifest.hooks.contains("prompt"));
        assert!(manifest.allows("prompt"));
        assert!(manifest.allows("net"));
        assert!(!manifest.hosts.is_empty());
        assert!(source.contains("parink.on('prompt'"));
    }

    #[test]
    fn web_search_seed_defaults_disabled_and_is_idempotent() {
        let store = temp_store("webseed");
        seed_builtin_plugin(&store).expect("首次播种失败");
        // 默认禁用：文档存在但 enabled=false。
        let raw = store
            .doc_get(crate::features::PLUGIN_KIND, WEB_SEARCH_PLUGIN_ID)
            .expect("读取失败")
            .expect("播种后文档应存在");
        let value: Value = serde_json::from_str(&raw).expect("文档应是合法 JSON");
        assert_eq!(value["enabled"], Value::Bool(false));
        assert!(!web_search_plugin_enabled(&store));

        // 二次 seed 不覆盖用户改动。
        let tampered = raw.replace("联网检索", "用户改过的备注");
        store
            .doc_put(
                crate::features::PLUGIN_KIND,
                WEB_SEARCH_PLUGIN_ID,
                WEB_SEARCH_PLUGIN_ID,
                &tampered,
            )
            .expect("写入失败");
        seed_builtin_plugin(&store).expect("二次播种失败");
        let second = store
            .doc_get(crate::features::PLUGIN_KIND, WEB_SEARCH_PLUGIN_ID)
            .expect("读取失败")
            .expect("文档仍应存在");
        assert_eq!(second, tampered);
    }

    #[test]
    fn web_search_seed_does_not_resurrect_after_delete() {
        let store = temp_store("webdead");
        seed_builtin_plugin(&store).expect("首次播种失败");
        store
            .doc_delete(crate::features::PLUGIN_KIND, WEB_SEARCH_PLUGIN_ID)
            .expect("删除失败");
        seed_builtin_plugin(&store).expect("删除后播种失败");
        assert!(store
            .doc_get(crate::features::PLUGIN_KIND, WEB_SEARCH_PLUGIN_ID)
            .expect("读取失败")
            .is_none());
    }

    #[test]
    fn toggling_web_search_keeps_display_name() {
        let store = temp_store("webtoggle");
        seed_builtin_plugin(&store).expect("播种失败");
        let summary = set_plugin_enabled(&store, WEB_SEARCH_PLUGIN_ID, true).expect("启用失败");
        assert_eq!(summary.name, "联网搜索", "插件列表必须保留展示名");
        assert!(web_search_plugin_enabled(&store));
        let disabled = set_plugin_enabled(&store, WEB_SEARCH_PLUGIN_ID, false).expect("禁用失败");
        assert_eq!(disabled.name, "联网搜索");
        assert!(!web_search_plugin_enabled(&store));
    }

    #[test]
    fn web_search_enabled_persists_across_store_reopen() {
        let dir =
            std::env::temp_dir().join(format!("parink-plugin-webpersist-{}", uuid::Uuid::new_v4()));
        {
            let store = parink_core::Store::open(dir.clone()).expect("临时 Store 打开失败");
            seed_builtin_plugin(&store).expect("播种失败");
            let raw = store
                .doc_get(crate::features::PLUGIN_KIND, WEB_SEARCH_PLUGIN_ID)
                .expect("读取失败")
                .expect("播种后文档应存在");
            let mut value: Value = serde_json::from_str(&raw).expect("文档应是合法 JSON");
            value["enabled"] = Value::Bool(true);
            store
                .doc_put(
                    crate::features::PLUGIN_KIND,
                    WEB_SEARCH_PLUGIN_ID,
                    WEB_SEARCH_PLUGIN_ID,
                    &serde_json::to_string(&value).expect("序列化失败"),
                )
                .expect("写入失败");
            assert!(web_search_plugin_enabled(&store));
        }

        // 重新打开同一数据目录：启用状态必须来自持久化文档，而不是进程内内存。
        let reopened = parink_core::Store::open(dir.clone()).expect("重开 Store 失败");
        assert!(web_search_plugin_enabled(&reopened));
        // 重启后的首启播种也不得把用户已启用的状态改回默认关。
        seed_builtin_plugin(&reopened).expect("重开后再播种失败");
        assert!(web_search_plugin_enabled(&reopened));
        drop(reopened);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn web_search_config_round_trips_non_secret_fields() {
        let store = temp_store("webcfg");
        seed_builtin_plugin(&store).expect("播种失败");
        let request = WebSearchConfigRequest {
            endpoint: Some("https://example.com/search".into()),
            max_results: Some(12),
            region: Some("en-US".into()),
            timeout_secs: Some(30),
            api_key: None,
        };
        let saved = save_web_search_config(&store, request).expect("保存配置失败");
        assert_eq!(saved.endpoint, "https://example.com/search");
        assert_eq!(saved.max_results, 10, "条数上限应被夹到 1..=10");
        assert_eq!(saved.region, "en-US");
        assert_eq!(saved.timeout_secs, 30);
        // 未写入凭据库时只回传是否存在，不回传明文。
        assert!(!saved.key_present);

        let loaded = read_web_search_config(&store).expect("读取配置失败");
        assert_eq!(loaded.endpoint, saved.endpoint);
        assert_eq!(loaded.max_results, saved.max_results);
        assert_eq!(loaded.region, saved.region);
        assert_eq!(loaded.timeout_secs, saved.timeout_secs);
        assert!(!loaded.enabled);
    }

    #[test]
    fn write_prompt_plugins_excludes_z_illustration_while_keeping_other_prompt_plugins() {
        let store = temp_store("writeprompt");
        seed_builtin_plugin(&store).expect("播种失败");
        assert!(builtin_plugin_enabled(&store));
        // z-illustration 默认启用且带 prompt 钩子，但不得进入正文生成阶段。
        let initial = write_prompt_plugins(&store);
        assert!(!initial
            .iter()
            .any(|(id, _, manifest)| id == Z_ILLUSTRATION_PLUGIN_ID
                || manifest.id == Z_ILLUSTRATION_PLUGIN_ID));

        // 启用联网搜索（同样是 prompt 钩子），正文阶段仍能拿到它。
        set_plugin_enabled(&store, WEB_SEARCH_PLUGIN_ID, true).expect("启用联网搜索失败");
        let after_web = write_prompt_plugins(&store);
        assert!(after_web
            .iter()
            .any(|(id, _, _)| id == WEB_SEARCH_PLUGIN_ID));
        assert!(!after_web
            .iter()
            .any(|(id, _, manifest)| id == Z_ILLUSTRATION_PLUGIN_ID
                || manifest.id == Z_ILLUSTRATION_PLUGIN_ID));
    }

    #[test]
    fn ui_permission_and_panel_node_parser_match_kotlin_limits() {
        let src = r#"/*@parink {"id":"ui-panel","name":"状态卡片","permissions":["ui","chat"],"hooks":["panel"]} */
parink.on('panel', function () { return [] })"#;
        let manifest = parse(src).expect("带 ui 权限和 panel 钩子的清单应合法");
        assert!(manifest.allows("ui"));
        assert!(manifest.hooks.contains("panel"));

        let missing_ui = r#"/*@parink {"id":"bad-panel","name":"无权面板","permissions":[],"hooks":["panel"]} */"#;
        assert!(parse(missing_ui).is_err());

        let nodes = parse_panel_nodes(&json!([
            { "type": "text", "text": "a".repeat(5000), "style": "title" },
            { "type": "row", "children": [
                { "type": "input", "id": "q", "label": "关键词", "value": "初音", "lines": 20 },
                { "type": "toggle", "id": "flag", "label": "开关", "value": true },
                { "type": "select", "id": "mode", "label": "模式", "options": ["A", "B"] },
                { "type": "button", "id": "go", "label": "执行" }
            ]},
            { "type": "divider" },
            { "type": "unknown-ignored" }
        ]));
        assert_eq!(nodes.len(), 3);
        match &nodes[0] {
            PanelNode::Text { text, style } => {
                assert_eq!(text.chars().count(), PANEL_TEXT_LIMIT);
                assert_eq!(style, "title");
            }
            _ => panic!("expected text node"),
        }
        match &nodes[1] {
            PanelNode::Row { children } => {
                assert_eq!(children.len(), 4);
                match &children[0] {
                    PanelNode::Input { lines, .. } => assert_eq!(*lines, 8),
                    _ => panic!("expected input"),
                }
                match &children[2] {
                    PanelNode::Select { value, .. } => assert_eq!(value, "A"),
                    _ => panic!("expected select"),
                }
            }
            _ => panic!("expected row node"),
        }
        assert_eq!(nodes[2], PanelNode::Divider);

        // 深度上限 6 层：超过应被截断。
        let mut deep = json!({ "type": "text", "text": "leaf" });
        for _ in 0..8 {
            deep = json!({ "type": "column", "children": [deep] });
        }
        let parsed_deep = parse_panel_nodes(&deep);
        assert_eq!(parsed_deep.len(), 1);

        assert!(validate_plugin_url("https://example.com/plugin.js").is_ok());
        assert!(validate_plugin_url("http://127.0.0.1:8080/plugin.js").is_ok());
        assert!(validate_plugin_url("http://example.com/plugin.js").is_err());

        let store = temp_store("uipanel-list");
        store
            .doc_put(
                crate::features::PLUGIN_KIND,
                "ui-panel",
                "状态卡片",
                &json!({ "source": src, "enabled": true }).to_string(),
            )
            .unwrap();
        let listed = list_ui_plugins_inner(&store);
        assert_eq!(listed.len(), 1);
        assert_eq!(listed[0].id, "ui-panel");
    }

    #[test]
    fn plugin_budget_enforces_caps_atomically_across_concurrent_calls() {
        let dir = std::env::temp_dir().join(format!("parink-pbudget-{}", uuid::Uuid::new_v4()));
        let store = std::sync::Arc::new(parink_core::Store::open(&dir).unwrap());
        let logger = std::sync::Arc::new(crate::logger::RuntimeLogger::new(store.clone()));
        let state = std::sync::Arc::new(AppState {
            store,
            cancellations: std::sync::Arc::new(std::sync::Mutex::new(
                std::collections::HashMap::new(),
            )),
            sandbox: crate::sandbox::SandboxState::default(),
            plugin_budget: std::sync::Arc::new(std::sync::Mutex::new(
                std::collections::HashMap::new(),
            )),
            dice: std::sync::Arc::new(parink_core::acu_dice::DiceService::new()),
            logger,
        });

        let fetch_ok = std::sync::Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let ask_ok = std::sync::Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let mut handles = Vec::new();
        for _ in 0..8 {
            let st = state.clone();
            let fo = fetch_ok.clone();
            let ao = ask_ok.clone();
            handles.push(std::thread::spawn(move || {
                for _ in 0..5 {
                    if try_consume_plugin_budget(&st, "run-atomic", PluginBudgetSlot::Fetch).is_ok()
                    {
                        fo.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                    }
                    if try_consume_plugin_budget(&st, "run-atomic", PluginBudgetSlot::Ask).is_ok() {
                        ao.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                    }
                }
            }));
        }
        for h in handles {
            h.join().unwrap();
        }
        assert_eq!(
            fetch_ok.load(std::sync::atomic::Ordering::SeqCst),
            MAX_FETCHES
        );
        assert_eq!(ask_ok.load(std::sync::atomic::Ordering::SeqCst), MAX_ASKS);
        assert_eq!(
            state.plugin_budget.lock().unwrap().get("run-atomic"),
            Some(&(MAX_FETCHES, MAX_ASKS))
        );
        let _ = std::fs::remove_dir_all(&dir);
    }
}
