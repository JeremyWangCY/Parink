use std::sync::OnceLock;

use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};

pub const FRAME_ORIGIN: &str = "https://parink.local";
const FONT_AWESOME_CSS: &str =
    "https://cdnjs.cloudflare.com/ajax/libs/font-awesome/6.5.1/css/all.min.css";
const MVU_LOADER_MAX_LEN: usize = 400;

/// 卡片 HTML / TavernHelper 页面的一楼快照（对齐 Kotlin `CardFrames.FrameMessage`）。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct FrameMessage {
    pub role: String,
    pub name: String,
    pub text: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub variables: Option<Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub swipes: Option<Vec<String>>,
    #[serde(default)]
    pub swipe_id: i32,
}

/// 一个可执行的酒馆助手脚本（对齐 Kotlin `ScriptLayer.Script`）。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ScriptLayerScript {
    pub name: String,
    pub code: String,
    #[serde(default)]
    pub buttons: Vec<String>,
}

/// 构造给卡片页面的 `window.__parink` 共享数据（对齐 Kotlin `CardFrames.data`）。
#[allow(clippy::too_many_arguments)]
pub fn build_frame_data(
    messages: &[FrameMessage],
    chat: Value,
    global: Value,
    user_name: &str,
    char_name: &str,
    chat_id: &str,
    worldbooks: Value,
    truncated_before: usize,
) -> Value {
    let list: Vec<Value> = messages
        .iter()
        .map(|message| {
            let mut obj = Map::new();
            obj.insert("role".into(), Value::String(message.role.clone()));
            obj.insert("name".into(), Value::String(message.name.clone()));
            obj.insert("message".into(), Value::String(message.text.clone()));
            if let Some(vars) = message.variables.as_ref().filter(|v| !v.is_null()) {
                obj.insert("data".into(), vars.clone());
            }
            if let Some(swipes) = message.swipes.as_ref() {
                obj.insert(
                    "swipes".into(),
                    Value::Array(swipes.iter().cloned().map(Value::String).collect()),
                );
                obj.insert("swipe_id".into(), json!(message.swipe_id));
            }
            Value::Object(obj)
        })
        .collect();
    let mut root = Map::new();
    root.insert("messages".into(), Value::Array(list));
    root.insert("chat".into(), chat);
    root.insert("global".into(), global);
    root.insert("userName".into(), Value::String(user_name.to_owned()));
    root.insert("charName".into(), Value::String(char_name.to_owned()));
    root.insert("chatId".into(), Value::String(chat_id.to_owned()));
    root.insert("worldbooks".into(), worldbooks);
    if truncated_before > 0 {
        root.insert("truncatedBefore".into(), json!(truncated_before));
    }
    Value::Object(root)
}

/// 为指定楼层生成带 `messageId` 的页面数据（对齐 Kotlin `CardFrames.forMessage`）。
pub fn for_message(data: &Value, message_id: i64) -> Value {
    let mut obj = data.as_object().cloned().unwrap_or_default();
    obj.insert("messageId".into(), json!(message_id));
    Value::Object(obj)
}

/// 内联脚本安全转义：`</script` → `<\/script`（大小写不敏感）。
pub fn script_safe(code: &str) -> String {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| Regex::new(r"(?i)</script").expect("valid closing script regex"));
    re.replace_all(code, "<\\/script").into_owned()
}

/// 脚本或转化后代码是否使用全局 `zod` (`z.object(...)` / `registerMvuSchema`)。
pub fn uses_zod(code: &str) -> bool {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| {
        Regex::new(
            r"\bz\.(?:object|string|number|boolean|array|enum|union|literal|record|coerce|preprocess)\b|registerMvuSchema",
        )
        .expect("valid zod regex")
    });
    re.is_match(code)
}

fn import_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"^import\s+([\s\S]*?)\s+from\s+(['"][^'"]+['"])\s*;?\s*$"#)
            .expect("valid import regex")
    })
}

fn side_effect_import_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"^import\s*(['"][^'"]+['"])\s*;?\s*$"#).unwrap())
}

fn export_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^export\s+(?:default\s+)?").unwrap())
}

fn mvu_bundle_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"MagVarUpdate@[^/'"]*/artifact/bundle\.js"#).unwrap())
}

fn import_line(line: &str) -> String {
    let Some(caps) = import_regex().captures(line) else {
        return line.to_owned();
    };
    let clause = caps.get(1).map(|m| m.as_str().trim()).unwrap_or_default();
    let target = caps.get(2).map(|m| m.as_str()).unwrap_or_default();
    if clause.is_empty() {
        format!("await import({target});")
    } else if clause.starts_with('{') {
        let rewritten = clause.replace(" as ", ": ");
        format!("var {rewritten} = (await import({target}));")
    } else if let Some(ns) = clause.strip_prefix("* as ") {
        format!("var {} = (await import({target}));", ns.trim())
    } else {
        format!("var {clause} = (await import({target})).default;")
    }
}

/// 将酒馆助手 ES module 脚本转换为可直接在沙箱文档顶层执行的 async 函数体（对齐 Kotlin `ScriptLayer.transform`）。
pub fn transform_script_module(source: &str) -> String {
    let mut body = String::new();
    for line in source.split('\n') {
        let trimmed = line.trim_start();
        if import_regex().is_match(trimmed) {
            body.push_str(&import_line(trimmed.trim_end()));
            body.push('\n');
        } else if let Some(caps) = side_effect_import_regex().captures(trimmed) {
            let target = caps.get(1).map(|m| m.as_str()).unwrap_or_default();
            body.push_str(&format!("await import({target});\n"));
        } else if export_regex().is_match(trimmed) {
            let stripped = export_regex().replace(trimmed, "");
            body.push_str(stripped.trim_start());
            body.push('\n');
        } else {
            body.push_str(line);
            body.push('\n');
        }
    }
    format!("(async function(){{'use strict';\nawait window.__parinkDeps;\n{body}\n}})();")
}

fn extract_buttons(obj: &Map<String, Value>) -> Vec<String> {
    let Some(button) = obj.get("button").and_then(Value::as_object) else {
        return Vec::new();
    };
    if button.get("enabled").and_then(Value::as_bool) == Some(false) {
        return Vec::new();
    }
    let Some(entries) = button.get("buttons").and_then(Value::as_array) else {
        return Vec::new();
    };
    entries
        .iter()
        .filter_map(|item| {
            let entry = item.as_object()?;
            if entry.get("visible").and_then(Value::as_bool) == Some(false) {
                return None;
            }
            let name = entry.get("name")?.as_str()?.trim();
            (!name.is_empty()).then(|| name.to_owned())
        })
        .collect()
}

/// 解析角色卡 `extensions.tavern_helper.scripts`（对齐 Kotlin `ScriptLayer.parse`）。
pub fn parse_script_layer(extensions: &Value, include_disabled: bool) -> Vec<ScriptLayerScript> {
    let Some(scripts) = extensions
        .get("tavern_helper")
        .and_then(|helper| helper.get("scripts"))
        .and_then(Value::as_array)
    else {
        return Vec::new();
    };
    scripts
        .iter()
        .filter_map(|item| {
            let obj = item.as_object()?;
            let name = obj.get("name")?.as_str()?.to_owned();
            let enabled = obj.get("enabled").and_then(Value::as_bool) != Some(false);
            if !include_disabled && !enabled {
                return None;
            }
            let content = obj.get("content")?.as_str()?;
            if mvu_bundle_regex().is_match(content) && content.chars().count() < MVU_LOADER_MAX_LEN
            {
                return None;
            }
            Some(ScriptLayerScript {
                name,
                code: transform_script_module(content),
                buttons: extract_buttons(obj),
            })
        })
        .collect()
}

/// 拼装卡片 HTML / TavernHelper 脚本层文档（对齐 Kotlin `CardFrames.document`）。
pub fn build_document(
    html: &str,
    data_json: &str,
    scripts: &[&str],
    helpers: &[ScriptLayerScript],
    layer: Option<&str>,
) -> String {
    let mut head = String::new();
    head.push_str(
        "<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">",
    );
    head.push_str(&format!(
        "<link rel=\"stylesheet\" href=\"{FONT_AWESOME_CSS}\" media=\"print\" onload=\"this.media='all'\">"
    ));
    head.push_str("<style>html,body{margin:0;background:transparent}</style>");
    head.push_str("<script>window.__parink=");
    head.push_str(&script_safe(data_json));
    head.push_str(";</script>");
    for script in scripts {
        head.push_str("<script>");
        head.push_str(&script_safe(script));
        head.push_str("</script>");
    }

    if let Some(layer_script) = layer.filter(|s| !s.is_empty()) {
        let mut body = String::new();
        body.push_str("<script>");
        body.push_str(&script_safe(layer_script));
        body.push_str("</script>");
        if helpers.iter().any(|h| uses_zod(&h.code)) {
            body.push_str("<script>__parinkZod()</script>");
        }
        for script in helpers {
            let buttons_json =
                Value::Array(script.buttons.iter().cloned().map(Value::String).collect())
                    .to_string();
            let name_json = Value::String(script.name.clone()).to_string();
            body.push_str("<script>window.__parinkScriptBegin&&__parinkScriptBegin(");
            body.push_str(&script_safe(&name_json));
            body.push(',');
            body.push_str(&script_safe(&buttons_json));
            body.push_str(");</script>");
            body.push_str("<script>");
            body.push_str(&script_safe(&script.code));
            body.push_str("</script>");
        }
        return format!("<!doctype html><html><head>{head}</head><body>{body}</body></html>");
    }

    static HEAD_RE: OnceLock<Regex> = OnceLock::new();
    let head_re = HEAD_RE.get_or_init(|| Regex::new(r"(?i)<head(?:\s[^>]*)?>").unwrap());
    if let Some(matched) = head_re.find(html) {
        let pos = matched.end();
        return format!("{}{head}{}", &html[..pos], &html[pos..]);
    }
    static HTML_RE: OnceLock<Regex> = OnceLock::new();
    let html_re = HTML_RE.get_or_init(|| Regex::new(r"(?i)<html(?:\s[^>]*)?>").unwrap());
    if let Some(matched) = html_re.find(html) {
        let pos = matched.end();
        return format!("{}<head>{head}</head>{}", &html[..pos], &html[pos..]);
    }
    format!("<!doctype html><html><head>{head}</head><body>{html}</body></html>")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_script_layer_filters_disabled_and_mvu_loader_and_transforms_esm() {
        let extensions = json!({
            "tavern_helper": {
                "scripts": [
                    {
                        "name": "MVU Loader",
                        "enabled": true,
                        "content": "import 'https://testingcf.jsdelivr.net/npm/MagVarUpdate@latest/artifact/bundle.js';"
                    },
                    {
                        "name": "Disabled",
                        "enabled": false,
                        "content": "console.log('skip');"
                    },
                    {
                        "name": "HUD",
                        "enabled": true,
                        "button": {
                            "enabled": true,
                            "buttons": [
                                { "name": "打开面板", "visible": true },
                                { "name": "隐藏按钮", "visible": false }
                            ]
                        },
                        "content": "import Foo from './foo.js';\nimport { a as b } from './bar.js';\nimport * as NS from './ns.js';\nimport './side.js';\nexport default function run() { return z.object({}); }"
                    }
                ]
            }
        });
        let parsed = parse_script_layer(&extensions, false);
        assert_eq!(parsed.len(), 1);
        assert_eq!(parsed[0].name, "HUD");
        assert_eq!(parsed[0].buttons, vec!["打开面板".to_string()]);
        assert!(parsed[0]
            .code
            .contains("var Foo = (await import('./foo.js')).default;"));
        assert!(parsed[0]
            .code
            .contains("var { a: b } = (await import('./bar.js'));"));
        assert!(parsed[0]
            .code
            .contains("var NS = (await import('./ns.js'));"));
        assert!(parsed[0].code.contains("await import('./side.js');"));
        assert!(parsed[0].code.contains("function run()"));
        assert!(uses_zod(&parsed[0].code));
    }

    #[test]
    fn builds_frame_data_and_safe_documents_for_html_and_script_layer() {
        let data = build_frame_data(
            &[FrameMessage {
                role: "assistant".into(),
                name: "艾琳".into(),
                text: "正文</script>".into(),
                variables: Some(json!({"stat_data": {"hp": 10}})),
                swipes: Some(vec!["开场1".into(), "开场2".into()]),
                swipe_id: 1,
            }],
            json!({"turn": 1}),
            json!({"theme": "night"}),
            "旅人",
            "艾琳",
            "chat-1",
            json!({"names": ["主书"], "char": {"primary": "主书", "additional": []}}),
            3,
        );
        let for_floor = for_message(&data, 0);
        assert_eq!(for_floor["messageId"], 0);
        assert_eq!(for_floor["truncatedBefore"], 3);
        assert_eq!(for_floor["messages"][0]["swipe_id"], 1);

        let html_doc = build_document(
            "<html><head><title>x</title></head><body>Hi</body></html>",
            &for_floor.to_string(),
            &["window.__ok=1;</script>"],
            &[],
            None,
        );
        assert!(html_doc.contains("window.__parink="));
        assert!(html_doc.contains("<title>x</title>"));
        assert!(!html_doc.contains("正文</script>"));
        assert!(html_doc.contains("正文<\\/script>"));

        let helper = ScriptLayerScript {
            name: "HudScript".into(),
            code: "z.object({});".into(),
            buttons: vec!["按钮A".into()],
        };
        let layer_doc = build_document(
            "",
            &for_floor.to_string(),
            &["/*runtime*/"],
            &[helper],
            Some("/*layer*/"),
        );
        assert!(layer_doc.contains("/*layer*/"));
        assert!(layer_doc.contains("__parinkZod()"));
        assert!(layer_doc.contains("__parinkScriptBegin(\"HudScript\",[\"按钮A\"])"));
    }
}
