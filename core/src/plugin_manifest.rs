//! 外部 JS 插件清单（`/*@parink` / `/*@gorp`）与声明式面板节点树解析（纯领域逻辑，无 Tauri 依赖）。

use std::collections::HashSet;

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::model::ToolSpec;

pub const MAX_SOURCE: usize = 1 << 20;

/// 插件UI节点上限/深度上限/文本截断（对齐 Kotlin `Plugins.panel`）。
pub const PANEL_MAX_NODES: usize = 200;
pub const PANEL_MAX_DEPTH: usize = 6;
pub const PANEL_TEXT_LIMIT: usize = 4000;

/// 内置工具名，插件清单不得占用（对齐 Kotlin `Plugin.kt` RESERVED_TOOLS）。
const RESERVED_TOOLS: &[&str] = &[
    "web_search",
    "fetch_url",
    "roll_dice",
    "list_book",
    "read_entries",
    "search_book",
    "read_variables",
    "recall_history",
];

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PluginCommandSpec {
    pub name: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub usage: String,
    #[serde(default)]
    pub plugin_id: String,
    #[serde(default)]
    pub plugin_name: String,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PluginConfigField {
    pub key: String,
    pub label: String,
    #[serde(rename = "type", default = "default_config_type")]
    pub kind: String,
    #[serde(default)]
    pub default: Value,
    #[serde(default)]
    pub options: Vec<String>,
    #[serde(default)]
    pub description: String,
}

fn default_config_type() -> String {
    "text".into()
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PluginStaticEffect {
    #[serde(rename = "type")]
    pub kind: String,
    #[serde(default)]
    pub text: String,
    #[serde(default)]
    pub target: String,
    #[serde(default)]
    pub command: String,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PluginSlotAction {
    pub id: String,
    pub label: String,
    #[serde(default)]
    pub icon: String,
    #[serde(default)]
    pub panel: Option<String>,
    #[serde(default)]
    pub effect: Option<PluginStaticEffect>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PluginStripSpec {
    pub id: String,
    #[serde(default)]
    pub text: String,
    #[serde(default)]
    pub icon: String,
    #[serde(default)]
    pub panel: Option<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PluginPanelSpec {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub icon: String,
    #[serde(default)]
    pub placement: Vec<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PluginTurnNoteSpec {
    pub id: String,
    #[serde(default)]
    pub label: String,
}

/// dsh-go 风格的 7 大原生界面贡献点（每项带严格数量上限，避免刷屏）。
#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase", default)]
pub struct PluginContributes {
    pub composer_actions: Vec<PluginSlotAction>,
    pub composer_strip: Vec<PluginStripSpec>,
    pub composer_tools: Vec<PluginSlotAction>,
    pub message_actions: Vec<PluginSlotAction>,
    pub session_actions: Vec<PluginSlotAction>,
    pub turn_note: Vec<PluginTurnNoteSpec>,
    pub panels: Vec<PluginPanelSpec>,
}

#[derive(Clone, Debug)]
pub struct Manifest {
    pub id: String,
    pub name: String,
    pub version: String,
    pub description: String,
    pub permissions: HashSet<String>,
    pub hooks: HashSet<String>,
    pub hosts: Vec<String>,
    pub tools: Vec<ToolSpec>,
    pub commands: Vec<PluginCommandSpec>,
    pub config: Vec<PluginConfigField>,
    pub contributes: PluginContributes,
}

impl Manifest {
    pub fn allows(&self, permission: &str) -> bool {
        self.permissions.contains(permission)
    }

    pub fn policy(&self) -> Value {
        json!({
            "id": self.id,
            "name": self.name,
            "version": self.version,
            "description": self.description,
            "permissions": self.permissions,
            "hosts": self.hosts,
            "tools": self.tools,
            "commands": self.commands,
        })
    }
}

/// 优先新品牌标记 `/*@parink`，回退旧标记 `/*@gorp`（历史卡片与旧插件文件里是旧标记）。
fn header(source: &str) -> Option<&str> {
    let (start, marker_len) = if let Some(pos) = source.find("/*@parink") {
        (pos, "/*@parink".len())
    } else {
        let pos = source.find("/*@gorp")?;
        (pos, "/*@gorp".len())
    };
    let rest = &source[start + marker_len..];
    let end = rest.find("*/")?;
    Some(rest[..end].trim())
}

pub fn parse_manifest(source: &str) -> Result<Manifest, String> {
    if source.len() > MAX_SOURCE {
        return Err("插件太大（上限 1MB）".into());
    }
    let raw = header(source)
        .ok_or_else(|| "文件开头没有 /*@parink { ... } */ 清单，不是 Parink 插件".to_owned())?;
    let value: Value = serde_json::from_str(raw).map_err(|_| "插件清单不是合法 JSON".to_owned())?;
    let strings = |key: &str| -> Vec<String> {
        value
            .get(key)
            .and_then(Value::as_array)
            .map(|items| {
                items
                    .iter()
                    .filter_map(Value::as_str)
                    .map(|item| item.trim().to_owned())
                    .filter(|item| !item.is_empty())
                    .collect()
            })
            .unwrap_or_default()
    };
    let id = value
        .get("id")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .trim()
        .to_owned();
    let id_ok = !id.is_empty()
        && id.len() <= 32
        && id
            .chars()
            .next()
            .map(|c| c.is_ascii_lowercase() || c.is_ascii_digit())
            .unwrap_or(false)
        && id
            .chars()
            .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-' || c == '_');
    if !id_ok {
        return Err("插件 id 只能用小写字母、数字、- 和 _，最长 32 个字符".into());
    }
    let name = value
        .get("name")
        .and_then(Value::as_str)
        .map(|item| item.trim().chars().take(40).collect::<String>())
        .filter(|item| !item.is_empty())
        .ok_or_else(|| "插件清单缺 name".to_owned())?;
    let permissions = strings("permissions").into_iter().collect::<HashSet<_>>();
    let hooks = strings("hooks").into_iter().collect::<HashSet<_>>();
    const ALLOWED_HOOKS: &[&str] = &[
        "prompt",
        "reply",
        "panel",
        "beforeSend",
        "afterGenerate",
        "onChatOpen",
        "onFloorRollback",
        "command",
        "action",
        "strip",
        "turnNote",
    ];
    if hooks
        .iter()
        .any(|hook| !ALLOWED_HOOKS.contains(&hook.as_str()))
    {
        return Err(
            "不支持的钩子名（支持 prompt、reply、panel、beforeSend、afterGenerate、onChatOpen、onFloorRollback、command、action、strip、turnNote）"
                .into(),
        );
    }
    if hooks.contains("prompt") && !permissions.contains("prompt") {
        return Err("prompt 钩子要声明 prompt 权限".into());
    }
    if hooks.contains("panel") && !permissions.contains("ui") {
        return Err("panel 钩子要声明 ui 权限".into());
    }
    let hosts = strings("hosts")
        .into_iter()
        .map(|item| item.to_lowercase())
        .collect::<Vec<_>>();
    if hosts.iter().any(|host| {
        if host == "*" {
            return false;
        }
        let bare = host.trim_start_matches("*.");
        bare.is_empty()
            || !bare
                .chars()
                .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-' || c == '.')
            || (!bare.contains('.') && bare != "localhost")
    }) {
        return Err("hosts 里有一项不是合法域名".into());
    }
    if !hosts.is_empty() && !permissions.contains("net") {
        return Err("列了 hosts 要声明 net 权限".into());
    }
    if permissions.contains("net") && hosts.is_empty() {
        return Err("net 权限要在 hosts 里列出能访问的域名（或写 \"*\"）".into());
    }
    let version = value
        .get("version")
        .and_then(Value::as_str)
        .unwrap_or("0")
        .trim()
        .chars()
        .take(20)
        .collect();
    let description = value
        .get("description")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .chars()
        .take(300)
        .collect();
    let tools = parse_tools(&value)?;
    if !tools.is_empty() && !permissions.contains("tools") {
        return Err("提供工具要声明 tools 权限".into());
    }
    let commands = parse_commands(&value, &id, &name)?;
    if !commands.is_empty() && !permissions.contains("commands") {
        return Err("注册斜杠命令要声明 commands 权限".into());
    }
    let config = parse_config_schema(&value);
    let contributes = parse_contributes(&value)?;
    Ok(Manifest {
        id,
        name,
        version,
        description,
        permissions,
        hooks,
        hosts,
        tools,
        commands,
        config,
        contributes,
    })
}

fn parse_contributes(value: &Value) -> Result<PluginContributes, String> {
    let Some(obj) = value.get("contributes").and_then(Value::as_object) else {
        return Ok(PluginContributes::default());
    };
    let parse_actions =
        |key: &str, max_items: usize, max_label: usize| -> Result<Vec<PluginSlotAction>, String> {
            let Some(arr) = obj.get(key).and_then(Value::as_array) else {
                return Ok(Vec::new());
            };
            let mut out = Vec::new();
            for item in arr.iter().take(max_items) {
                let mut act: PluginSlotAction = serde_json::from_value(item.clone())
                    .map_err(|e| format!("contributes.{key} 格式无效：{e}"))?;
                act.id = act.id.trim().chars().take(40).collect();
                act.label = act.label.trim().chars().take(max_label).collect();
                if act.id.is_empty() || act.label.is_empty() {
                    return Err(format!("contributes.{key} 每项必须包含非空 id 和 label"));
                }
                if let Some(eff) = act.effect.as_ref() {
                    if !matches!(
                        eff.kind.as_str(),
                        "insert" | "command" | "open" | "copy" | "toast"
                    ) {
                        return Err(format!("静态 effect 不支持类型：{}", eff.kind));
                    }
                }
                out.push(act);
            }
            Ok(out)
        };
    let composer_actions = parse_actions("composerActions", 2, 12)?;
    let composer_tools = parse_actions("composerTools", 2, 12)?;
    let message_actions = parse_actions("messageActions", 2, 14)?;
    let session_actions = parse_actions("sessionActions", 2, 14)?;

    let composer_strip: Vec<PluginStripSpec> = obj
        .get("composerStrip")
        .and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .take(1)
                .filter_map(|v| serde_json::from_value::<PluginStripSpec>(v.clone()).ok())
                .filter(|s| !s.id.trim().is_empty())
                .map(|mut s| {
                    s.text = s.text.chars().take(36).collect();
                    s
                })
                .collect()
        })
        .unwrap_or_default();

    let turn_note: Vec<PluginTurnNoteSpec> = obj
        .get("turnNote")
        .and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .take(1)
                .filter_map(|v| serde_json::from_value::<PluginTurnNoteSpec>(v.clone()).ok())
                .filter(|s| !s.id.trim().is_empty())
                .collect()
        })
        .unwrap_or_default();

    let panels: Vec<PluginPanelSpec> = obj
        .get("panels")
        .and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .take(4)
                .filter_map(|v| serde_json::from_value::<PluginPanelSpec>(v.clone()).ok())
                .filter(|p| !p.id.trim().is_empty() && !p.title.trim().is_empty())
                .map(|mut p| {
                    p.title = p.title.chars().take(20).collect();
                    if p.placement.is_empty() {
                        p.placement = vec!["chat".into(), "stage".into()];
                    }
                    p
                })
                .collect()
        })
        .unwrap_or_default();

    Ok(PluginContributes {
        composer_actions,
        composer_strip,
        composer_tools,
        message_actions,
        session_actions,
        turn_note,
        panels,
    })
}

fn parse_commands(
    value: &Value,
    plugin_id: &str,
    plugin_name: &str,
) -> Result<Vec<PluginCommandSpec>, String> {
    let Some(items) = value.get("commands").and_then(Value::as_array) else {
        return Ok(Vec::new());
    };
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for item in items {
        let Some(obj) = item.as_object() else {
            return Err("commands 里每项要是对象".into());
        };
        let raw_name = obj
            .get("name")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim()
            .trim_start_matches('/')
            .to_lowercase();
        let ok = !raw_name.is_empty()
            && raw_name.len() <= 32
            && raw_name
                .chars()
                .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-' || c == '_');
        if !ok {
            return Err(format!("命令名「{raw_name}」只能用小写字母、数字、- 和 _"));
        }
        if !seen.insert(raw_name.clone()) {
            return Err(format!("命令名「/{raw_name}」重复"));
        }
        let description = obj
            .get("description")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim()
            .chars()
            .take(200)
            .collect();
        let usage = obj
            .get("usage")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim()
            .chars()
            .take(120)
            .collect();
        out.push(PluginCommandSpec {
            name: raw_name,
            description,
            usage,
            plugin_id: plugin_id.to_owned(),
            plugin_name: plugin_name.to_owned(),
        });
    }
    Ok(out)
}

fn parse_config_schema(value: &Value) -> Vec<PluginConfigField> {
    let Some(items) = value.get("config").and_then(Value::as_array) else {
        return Vec::new();
    };
    items
        .iter()
        .filter_map(|item| serde_json::from_value::<PluginConfigField>(item.clone()).ok())
        .filter(|f| !f.key.trim().is_empty())
        .collect()
}

fn parse_tools(value: &Value) -> Result<Vec<ToolSpec>, String> {
    let Some(items) = value.get("tools").and_then(Value::as_array) else {
        return Ok(Vec::new());
    };
    let mut tools = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    for item in items {
        let Some(object) = item.as_object() else {
            return Err("tools 里每项要是对象".into());
        };
        let name = object
            .get("name")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim()
            .to_owned();
        let name_ok = !name.is_empty()
            && name.len() <= 40
            && name
                .chars()
                .next()
                .map(|c| c.is_ascii_alphabetic())
                .unwrap_or(false)
            && name.chars().all(|c| c.is_ascii_alphanumeric() || c == '_');
        if !name_ok {
            return Err(format!("工具名「{name}」只能用字母、数字和 _，字母开头"));
        }
        if RESERVED_TOOLS.contains(&name.as_str()) {
            return Err(format!("工具名「{name}」和内置工具重名"));
        }
        if !seen.insert(name.clone()) {
            return Err("工具名重复".into());
        }
        let description = object
            .get("description")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim()
            .chars()
            .take(1000)
            .collect::<String>();
        if description.is_empty() {
            return Err(format!("工具「{name}」缺 description"));
        }
        let parameters = object
            .get("parameters")
            .cloned()
            .unwrap_or_else(|| json!({ "type": "object", "properties": {} }));
        tools.push(ToolSpec {
            name,
            description,
            parameters,
        });
    }
    Ok(tools)
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PanelListItem {
    pub title: String,
    #[serde(default)]
    pub subtitle: String,
    #[serde(default)]
    pub badge: String,
    #[serde(default)]
    pub action_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PanelKeyValueItem {
    pub label: String,
    pub value: String,
    #[serde(default)]
    pub tone: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PanelStepItem {
    pub label: String,
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub detail: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum PanelNode {
    Text {
        text: String,
        style: String,
    },
    Button {
        id: String,
        label: String,
    },
    Input {
        id: String,
        label: String,
        value: String,
        lines: i32,
    },
    Toggle {
        id: String,
        label: String,
        value: bool,
    },
    Select {
        id: String,
        label: String,
        options: Vec<String>,
        value: String,
    },
    Badge {
        text: String,
        tone: String,
    },
    Progress {
        label: String,
        value: f64,
        max: f64,
    },
    Slider {
        id: String,
        label: String,
        value: f64,
        min: f64,
        max: f64,
        step: f64,
    },
    Number {
        id: String,
        label: String,
        value: f64,
        min: Option<f64>,
        max: Option<f64>,
        step: Option<f64>,
    },
    Image {
        src: String,
        alt: String,
        caption: String,
    },
    Metric {
        label: String,
        value: String,
        tone: String,
        caption: String,
    },
    KeyValue {
        items: Vec<PanelKeyValueItem>,
    },
    Callout {
        text: String,
        tone: String,
    },
    Table {
        columns: Vec<String>,
        rows: Vec<Vec<String>>,
    },
    Steps {
        items: Vec<PanelStepItem>,
    },
    Confirm {
        id: String,
        label: String,
        confirm_label: String,
        cancel_label: String,
    },
    Card {
        title: String,
        subtitle: String,
        children: Vec<PanelNode>,
    },
    List {
        items: Vec<PanelListItem>,
    },
    Row {
        children: Vec<PanelNode>,
    },
    Column {
        children: Vec<PanelNode>,
    },
    Divider,
}

/// 将插件 `panel` 钩子返回的 JSON 解析为原生声明式节点树。
pub fn parse_panel_nodes(element: &Value) -> Vec<PanelNode> {
    fn parse_one(element: &Value, depth: usize, budget: &mut usize) -> Option<PanelNode> {
        if *budget == 0 || depth > PANEL_MAX_DEPTH {
            return None;
        }
        *budget -= 1;
        if let Some(text) = element.as_str() {
            return Some(PanelNode::Text {
                text: text.chars().take(PANEL_TEXT_LIMIT).collect(),
                style: "body".into(),
            });
        }
        let obj = element.as_object()?;
        let s = |key: &str| obj.get(key).and_then(Value::as_str).map(str::to_owned);
        let parse_children = |budget: &mut usize| -> Vec<PanelNode> {
            obj.get("children")
                .and_then(Value::as_array)
                .map(|items| {
                    items
                        .iter()
                        .filter_map(|child| parse_one(child, depth + 1, budget))
                        .collect()
                })
                .unwrap_or_default()
        };
        match s("type").as_deref() {
            Some("text") => Some(PanelNode::Text {
                text: s("text")
                    .unwrap_or_default()
                    .chars()
                    .take(PANEL_TEXT_LIMIT)
                    .collect(),
                style: s("style").unwrap_or_else(|| "body".into()),
            }),
            Some("button") => {
                let id = s("id")?;
                let label = s("label").unwrap_or_else(|| id.clone());
                Some(PanelNode::Button { id, label })
            }
            Some("input") => {
                let id = s("id")?;
                let lines = obj
                    .get("lines")
                    .and_then(Value::as_i64)
                    .unwrap_or(1)
                    .clamp(1, 8) as i32;
                Some(PanelNode::Input {
                    id,
                    label: s("label").unwrap_or_default(),
                    value: s("value").unwrap_or_default(),
                    lines,
                })
            }
            Some("toggle") => {
                let id = s("id")?;
                let value = obj.get("value").and_then(Value::as_bool).unwrap_or(false);
                Some(PanelNode::Toggle {
                    id,
                    label: s("label").unwrap_or_default(),
                    value,
                })
            }
            Some("select") => {
                let id = s("id")?;
                let options: Vec<String> = obj
                    .get("options")
                    .and_then(Value::as_array)
                    .map(|items| {
                        items
                            .iter()
                            .filter_map(Value::as_str)
                            .map(str::to_owned)
                            .collect()
                    })
                    .unwrap_or_default();
                let value = s("value")
                    .or_else(|| options.first().cloned())
                    .unwrap_or_default();
                Some(PanelNode::Select {
                    id,
                    label: s("label").unwrap_or_default(),
                    options,
                    value,
                })
            }
            Some("badge") => Some(PanelNode::Badge {
                text: s("text").unwrap_or_default().chars().take(120).collect(),
                tone: s("tone").unwrap_or_else(|| "default".into()),
            }),
            Some("progress") => {
                let value = obj.get("value").and_then(Value::as_f64).unwrap_or(0.0);
                let max = obj
                    .get("max")
                    .and_then(Value::as_f64)
                    .filter(|m| *m > 0.0)
                    .unwrap_or(100.0);
                Some(PanelNode::Progress {
                    label: s("label").unwrap_or_default(),
                    value,
                    max,
                })
            }
            Some("slider") => {
                let id = s("id")?;
                let min = obj.get("min").and_then(Value::as_f64).unwrap_or(0.0);
                let max = obj.get("max").and_then(Value::as_f64).unwrap_or(100.0);
                let step = obj
                    .get("step")
                    .and_then(Value::as_f64)
                    .filter(|v| *v > 0.0)
                    .unwrap_or(1.0);
                let value = obj.get("value").and_then(Value::as_f64).unwrap_or(min);
                Some(PanelNode::Slider {
                    id,
                    label: s("label").unwrap_or_default(),
                    value,
                    min,
                    max,
                    step,
                })
            }
            Some("number") => {
                let id = s("id")?;
                let value = obj.get("value").and_then(Value::as_f64).unwrap_or(0.0);
                Some(PanelNode::Number {
                    id,
                    label: s("label").unwrap_or_default(),
                    value,
                    min: obj.get("min").and_then(Value::as_f64),
                    max: obj.get("max").and_then(Value::as_f64),
                    step: obj.get("step").and_then(Value::as_f64),
                })
            }
            Some("image") => {
                let src = s("src")?;
                if !(src.starts_with("https://")
                    || src.starts_with("data:image/")
                    || src.starts_with("http://localhost")
                    || src.starts_with("http://127.0.0.1"))
                {
                    return None;
                }
                Some(PanelNode::Image {
                    src,
                    alt: s("alt").unwrap_or_default(),
                    caption: s("caption").unwrap_or_default(),
                })
            }
            Some("metric") => Some(PanelNode::Metric {
                label: s("label").unwrap_or_default().chars().take(60).collect(),
                value: s("value")
                    .or_else(|| obj.get("value").map(Value::to_string))
                    .unwrap_or_else(|| "—".into())
                    .chars()
                    .take(60)
                    .collect(),
                tone: s("tone").unwrap_or_else(|| "default".into()),
                caption: s("caption").unwrap_or_default().chars().take(120).collect(),
            }),
            Some("keyValue") => {
                let items = obj
                    .get("items")
                    .and_then(Value::as_array)
                    .map(|arr| {
                        arr.iter()
                            .take(24)
                            .filter_map(|item| {
                                let o = item.as_object()?;
                                Some(PanelKeyValueItem {
                                    label: o
                                        .get("label")
                                        .and_then(Value::as_str)
                                        .unwrap_or_default()
                                        .chars()
                                        .take(80)
                                        .collect(),
                                    value: o
                                        .get("value")
                                        .and_then(Value::as_str)
                                        .unwrap_or_default()
                                        .chars()
                                        .take(200)
                                        .collect(),
                                    tone: o
                                        .get("tone")
                                        .and_then(Value::as_str)
                                        .unwrap_or("default")
                                        .to_owned(),
                                })
                            })
                            .collect()
                    })
                    .unwrap_or_default();
                Some(PanelNode::KeyValue { items })
            }
            Some("callout") => Some(PanelNode::Callout {
                text: s("text")
                    .unwrap_or_default()
                    .chars()
                    .take(PANEL_TEXT_LIMIT)
                    .collect(),
                tone: s("tone").unwrap_or_else(|| "info".into()),
            }),
            Some("table") => {
                let columns = obj
                    .get("columns")
                    .and_then(Value::as_array)
                    .map(|arr| {
                        arr.iter()
                            .take(8)
                            .filter_map(Value::as_str)
                            .map(|c| c.chars().take(40).collect())
                            .collect()
                    })
                    .unwrap_or_default();
                let rows = obj
                    .get("rows")
                    .and_then(Value::as_array)
                    .map(|arr| {
                        arr.iter()
                            .take(50)
                            .filter_map(Value::as_array)
                            .map(|r| {
                                r.iter()
                                    .take(8)
                                    .map(|cell| {
                                        cell.as_str()
                                            .map(str::to_owned)
                                            .unwrap_or_else(|| cell.to_string())
                                            .chars()
                                            .take(120)
                                            .collect()
                                    })
                                    .collect()
                            })
                            .collect()
                    })
                    .unwrap_or_default();
                Some(PanelNode::Table { columns, rows })
            }
            Some("steps") => {
                let items = obj
                    .get("items")
                    .and_then(Value::as_array)
                    .map(|arr| {
                        arr.iter()
                            .take(20)
                            .filter_map(|item| {
                                let o = item.as_object()?;
                                Some(PanelStepItem {
                                    label: o
                                        .get("label")
                                        .and_then(Value::as_str)
                                        .unwrap_or_default()
                                        .chars()
                                        .take(120)
                                        .collect(),
                                    status: o
                                        .get("status")
                                        .and_then(Value::as_str)
                                        .unwrap_or("todo")
                                        .to_owned(),
                                    detail: o
                                        .get("detail")
                                        .and_then(Value::as_str)
                                        .unwrap_or_default()
                                        .chars()
                                        .take(200)
                                        .collect(),
                                })
                            })
                            .collect()
                    })
                    .unwrap_or_default();
                Some(PanelNode::Steps { items })
            }
            Some("confirm") => {
                let id = s("id")?;
                Some(PanelNode::Confirm {
                    id,
                    label: s("label").unwrap_or_default().chars().take(200).collect(),
                    confirm_label: s("confirmLabel").unwrap_or_else(|| "确认".into()),
                    cancel_label: s("cancelLabel").unwrap_or_else(|| "取消".into()),
                })
            }
            Some("card") => Some(PanelNode::Card {
                title: s("title").unwrap_or_default(),
                subtitle: s("subtitle").unwrap_or_default(),
                children: parse_children(budget),
            }),
            Some("list") => {
                let items = obj
                    .get("items")
                    .and_then(Value::as_array)
                    .map(|arr| {
                        arr.iter()
                            .take(60)
                            .filter_map(|item| {
                                let o = item.as_object()?;
                                Some(PanelListItem {
                                    title: o
                                        .get("title")
                                        .and_then(Value::as_str)
                                        .unwrap_or_default()
                                        .chars()
                                        .take(200)
                                        .collect(),
                                    subtitle: o
                                        .get("subtitle")
                                        .and_then(Value::as_str)
                                        .unwrap_or_default()
                                        .chars()
                                        .take(300)
                                        .collect(),
                                    badge: o
                                        .get("badge")
                                        .and_then(Value::as_str)
                                        .unwrap_or_default()
                                        .chars()
                                        .take(60)
                                        .collect(),
                                    action_id: o
                                        .get("actionId")
                                        .and_then(Value::as_str)
                                        .map(str::to_owned),
                                })
                            })
                            .collect()
                    })
                    .unwrap_or_default();
                Some(PanelNode::List { items })
            }
            Some("row") => Some(PanelNode::Row {
                children: parse_children(budget),
            }),
            Some("column") => Some(PanelNode::Column {
                children: parse_children(budget),
            }),
            Some("divider") => Some(PanelNode::Divider),
            _ => None,
        }
    }

    let mut budget = PANEL_MAX_NODES;
    match element {
        Value::Null => Vec::new(),
        Value::Array(items) => items
            .iter()
            .filter_map(|item| parse_one(item, 0, &mut budget))
            .collect(),
        other => parse_one(other, 0, &mut budget).into_iter().collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 新品牌标记 `/*@parink` 是当前写入口；旧 `/*@gorp` 必须继续可读（历史插件文件）。
    #[test]
    fn parses_both_brand_markers() {
        let current = r#"/*@parink {"id":"new","name":"新","permissions":["prompt"],"hooks":["prompt"]} */
0;"#;
        let legacy = r#"/*@gorp {"id":"old","name":"旧","permissions":["prompt"],"hooks":["prompt"]} */
0;"#;
        assert_eq!(parse_manifest(current).unwrap().id, "new");
        assert_eq!(parse_manifest(legacy).unwrap().id, "old");
    }

    #[test]
    fn rejects_source_without_manifest_marker() {
        assert!(parse_manifest("console.log(1)").is_err());
    }
}
