use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[cfg_attr(any(test, feature = "ts-bindings"), derive(ts_rs::TS))]
#[cfg_attr(any(test, feature = "ts-bindings"), ts(export))]
#[serde(rename_all = "camelCase")]
pub struct CardSummary {
    pub id: String,
    pub name: String,
    pub creator: String,
    pub tags: Vec<String>,
    pub has_cover: bool,
    pub source_sha256: String,
    pub card_sha256: String,
    pub imported_at: i64,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Opening {
    pub id: String,
    pub text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorldEntry {
    pub id: Option<i64>,
    pub comment: String,
    pub keys: Vec<String>,
    pub secondary_keys: Vec<String>,
    pub content: String,
    pub enabled: bool,
    pub constant: bool,
    pub selective: bool,
    pub insertion_order: i64,
    pub position: String,
    /// The untouched ST entry object, used by advanced activation/editor fields (depth, role, extensions).
    #[serde(default)]
    pub raw: Value,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CharacterBook {
    pub name: String,
    pub entries: Vec<WorldEntry>,
    pub scan_depth: i64,
    pub token_budget: i64,
    pub recursive: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CharacterCard {
    pub raw: Value,
    pub spec: String,
    pub name: String,
    pub description: String,
    pub personality: String,
    pub scenario: String,
    pub first_mes: String,
    pub mes_example: String,
    pub system_prompt: String,
    pub post_history_instructions: String,
    pub creator_notes: String,
    pub creator: String,
    pub character_version: String,
    pub tags: Vec<String>,
    pub alternate_greetings: Vec<String>,
    pub book: Option<CharacterBook>,
    #[serde(default)]
    pub extensions: Value,
}

impl CharacterCard {
    pub fn openings(&self) -> Vec<Opening> {
        let mut result = Vec::new();
        if !self.first_mes.trim().is_empty() {
            result.push(Opening {
                id: "primary".into(),
                text: self.first_mes.clone(),
            });
        }
        result.extend(
            self.alternate_greetings
                .iter()
                .enumerate()
                .filter(|(_, text)| !text.trim().is_empty())
                .map(|(index, text)| Opening {
                    id: format!("alternate:{index}"),
                    text: text.clone(),
                }),
        );
        result
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[cfg_attr(any(test, feature = "ts-bindings"), derive(ts_rs::TS))]
#[cfg_attr(any(test, feature = "ts-bindings"), ts(export))]
#[serde(rename_all = "camelCase")]
pub struct ChatSummary {
    pub id: String,
    pub card_id: String,
    pub title: String,
    pub opening_id: String,
    pub created_at: i64,
    pub updated_at: i64,
    pub preview: Option<String>,
    pub floors: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[cfg_attr(any(test, feature = "ts-bindings"), derive(ts_rs::TS))]
#[cfg_attr(any(test, feature = "ts-bindings"), ts(export))]
#[serde(rename_all = "camelCase")]
pub struct Message {
    pub id: i64,
    pub chat_id: String,
    pub seq: i32,
    pub role: String,
    pub content: String,
    pub created_at: i64,
    pub variables: Option<String>,
    pub swipes: Option<String>,
    pub swipe_id: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct SwipeVersion {
    pub content: String,
    pub variables: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[cfg_attr(any(test, feature = "ts-bindings"), derive(ts_rs::TS))]
#[cfg_attr(any(test, feature = "ts-bindings"), ts(export))]
#[serde(rename_all = "camelCase")]
pub struct ModelProfile {
    pub id: String,
    pub name: String,
    pub kind: String,
    pub endpoint: String,
    pub model: String,
    pub temperature: f64,
    pub max_tokens: i64,
    pub updated_at: i64,
    /// 同一个服务下的模型共用这个 id；Key 存在 `service:<serviceId>`。
    #[serde(default)]
    pub service_id: String,
    #[serde(default)]
    pub service_name: String,
    #[serde(default = "default_image_size")]
    pub size: String,
    #[serde(default)]
    pub style: String,
    #[serde(default)]
    pub voice: String,
    #[serde(default)]
    pub reasoning: Option<String>,
    #[serde(default)]
    pub context_size: i64,
}

fn default_image_size() -> String {
    "1024x1024".to_owned()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DocumentSummary {
    pub kind: String,
    pub id: String,
    pub name: String,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[cfg_attr(any(test, feature = "ts-bindings"), derive(ts_rs::TS))]
#[cfg_attr(any(test, feature = "ts-bindings"), ts(export))]
pub struct PromptMessage {
    pub role: String,
    pub content: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tool_calls: Option<Vec<ToolCall>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tool_call_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
}

impl PromptMessage {
    pub fn user(content: impl Into<String>) -> Self {
        Self {
            role: "user".into(),
            content: content.into(),
            ..Default::default()
        }
    }

    pub fn system(content: impl Into<String>) -> Self {
        Self {
            role: "system".into(),
            content: content.into(),
            ..Default::default()
        }
    }

    pub fn assistant(content: impl Into<String>) -> Self {
        Self {
            role: "assistant".into(),
            content: content.into(),
            ..Default::default()
        }
    }

    pub fn assistant_calls(content: impl Into<String>, calls: Vec<ToolCall>) -> Self {
        Self {
            role: "assistant".into(),
            content: content.into(),
            tool_calls: Some(calls),
            ..Default::default()
        }
    }

    pub fn tool_result(
        call_id: impl Into<String>,
        name: impl Into<String>,
        content: impl Into<String>,
    ) -> Self {
        Self {
            role: "tool".into(),
            content: content.into(),
            tool_call_id: Some(call_id.into()),
            name: Some(name.into()),
            ..Default::default()
        }
    }
}

/// 给模型的一个工具；`parameters` 是 JSON Schema 对象，协议层按各自形状转换。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ToolSpec {
    pub name: String,
    pub description: String,
    pub parameters: Value,
}

/// 模型一次工具调用。`arguments` 为已解析的 JSON；非法串保留原文到 `raw`，`arguments` 退化为 `Null`。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[cfg_attr(any(test, feature = "ts-bindings"), derive(ts_rs::TS))]
#[cfg_attr(any(test, feature = "ts-bindings"), ts(export))]
pub struct ToolCall {
    pub id: String,
    pub name: String,
    #[cfg_attr(any(test, feature = "ts-bindings"), ts(type = "unknown"))]
    pub arguments: Value,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub raw: String,
}

impl ToolCall {
    /// 解析 arguments 字符串：成功则保留 JSON 值；失败则原文进 `raw`，值退化为 `Null`，绝不 panic。
    pub fn parse_arguments(id: String, name: String, raw: String) -> Self {
        let trimmed = raw.trim();
        let (arguments, raw) = if trimmed.is_empty() {
            (Value::Null, String::new())
        } else {
            match serde_json::from_str::<Value>(trimmed) {
                Ok(value) => (value, String::new()),
                Err(_) => (Value::Null, raw),
            }
        };
        Self {
            id,
            name,
            arguments,
            raw,
        }
    }
}

/// 一轮流式模型响应的汇总结果（正文、工具调用、用量、结束原因）。
#[derive(Debug, Clone)]
pub struct StreamOutcome {
    pub text: String,
    pub calls: Vec<ToolCall>,
    pub usage: crate::usage::Usage,
    pub finish_reason: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct GenerationEvent {
    pub chat_id: String,
    pub generation_id: String,
    pub phase: String,
    pub text: String,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Default)]
pub struct ModelConfig {
    pub kind: String,
    pub endpoint: String,
    pub model: String,
    pub api_key: String,
    pub temperature: f64,
    pub max_tokens: i64,
    pub reasoning: Option<String>,
    pub context_size: i64,
}
