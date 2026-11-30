use std::collections::{BTreeMap, HashSet};
use std::sync::OnceLock;
use std::time::Duration;

use futures_util::StreamExt;
use reqwest::RequestBuilder;
use serde_json::{json, Value};
use tokio::time::timeout;
use tokio_util::sync::CancellationToken;

use crate::model::{ModelConfig, PromptMessage, StreamOutcome, ToolCall, ToolSpec};
use crate::usage::Usage;
use crate::{CoreError, Result};

/// TCP 连接建立超时：连不上网关 15 秒内报错，避免在握手阶段无限挂起。
const CONNECT_TIMEOUT: Duration = Duration::from_secs(15);
/// 流式空闲超时：连续 90 秒没有收到任何 chunk 判为超时（不是整个响应的总超时，长回复不受影响）。
const IDLE_TIMEOUT: Duration = Duration::from_secs(90);
/// 临时错误最多重试次数（不含首次请求），退避上限 60 秒（对齐 Kotlin `Retry`）。
const MAX_RETRIES: usize = 3;
const MAX_RETRY_WAIT_MS: u64 = 60_000;

#[derive(Debug, Clone, Copy)]
struct ReasoningSpec {
    effort: &'static str,
    claude_share: f64,
    gemini_budget: i64,
}

fn parse_reasoning(raw: Option<&str>) -> Option<ReasoningSpec> {
    let level = raw?.trim().to_ascii_lowercase();
    match level.as_str() {
        "minimal" | "min" | "最低" => Some(ReasoningSpec {
            effort: "minimal",
            claude_share: 0.0,
            gemini_budget: 128,
        }),
        "low" | "低" => Some(ReasoningSpec {
            effort: "low",
            claude_share: 0.1,
            gemini_budget: 1024,
        }),
        "medium" | "中" => Some(ReasoningSpec {
            effort: "medium",
            claude_share: 0.25,
            gemini_budget: 8192,
        }),
        "high" | "高" => Some(ReasoningSpec {
            effort: "high",
            claude_share: 0.5,
            gemini_budget: 16384,
        }),
        "max" | "最高" => Some(ReasoningSpec {
            effort: "high",
            claude_share: 0.95,
            gemini_budget: 24576,
        }),
        _ => None,
    }
}

fn claude_thinking_budget(spec: ReasoningSpec, max_tokens: i64) -> Option<i64> {
    if spec.claude_share <= 0.0 {
        return None;
    }
    let budget = ((max_tokens as f64) * spec.claude_share).floor() as i64;
    let budget = budget.max(1024);
    (budget < max_tokens).then_some(budget)
}

/// 按模型名猜测常见上下文窗口大小（仅作参考，未命中返回 0；对齐 Kotlin `ContextWindow.guess`）。
pub fn guess_context_size(model: &str) -> i64 {
    let lower = model.to_ascii_lowercase();
    const GUESSES: &[(&[&str], i64)] = &[
        (&["gemini"], 1_000_000),
        (&["claude"], 200_000),
        (&["gpt-5", "gpt-4.1"], 200_000),
        (
            &[
                "gpt-4o", "deepseek", "qwen", "glm", "kimi", "moonshot", "grok", "mistral",
                "llama-3", "llama3", "mimo", "doubao",
            ],
            128_000,
        ),
    ];
    for (keys, size) in GUESSES {
        if keys.iter().any(|key| lower.contains(key)) {
            return *size;
        }
    }
    0
}

/// 上下文窗口裁剪：对齐 Kotlin `ContextWindow.fit`（`Thinking.kt`）。
/// 保留系统消息、末尾两条和最后一条用户消息。
pub fn fit_context_window(
    messages: &[PromptMessage],
    context_size: i64,
    max_tokens: i64,
) -> Vec<PromptMessage> {
    if context_size <= 0 {
        return messages.to_vec();
    }
    let budget = (context_size - max_tokens.max(0)).max(0) as usize;
    let mut list = messages.to_vec();
    let mut total: usize = list
        .iter()
        .map(|message| crate::worldbook::estimate_tokens(&message.content))
        .sum();
    while total > budget {
        let protected_tail_start = list.len().saturating_sub(2);
        let latest_user = list.iter().rposition(|message| message.role == "user");
        let Some(remove_at) = (0..protected_tail_start)
            .find(|&idx| list[idx].role != "system" && Some(idx) != latest_user)
        else {
            break;
        };
        let removed = list.remove(remove_at);
        total = total.saturating_sub(crate::worldbook::estimate_tokens(&removed.content));
    }
    list
}

/// 统一复用 HTTP 客户端连接池；三协议入口与模型列表都走这里。
fn client() -> Result<reqwest::Client> {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    if let Some(existing) = CLIENT.get() {
        return Ok(existing.clone());
    }
    crate::ensure_rustls_provider();
    let built = reqwest::Client::builder()
        .connect_timeout(CONNECT_TIMEOUT)
        .build()
        .map_err(|error| CoreError::Invalid(format!("HTTP 客户端初始化失败：{error}")))?;
    let _ = CLIENT.set(built.clone());
    Ok(built)
}

enum StreamError {
    Fatal(CoreError),
    Retryable {
        error: CoreError,
        retry_after_ms: Option<u64>,
    },
}

impl StreamError {
    fn into_core(self) -> CoreError {
        match self {
            Self::Fatal(error) => error,
            Self::Retryable { error, .. } => error,
        }
    }
}

impl From<CoreError> for StreamError {
    fn from(error: CoreError) -> Self {
        Self::Fatal(error)
    }
}

impl From<serde_json::Error> for StreamError {
    fn from(error: serde_json::Error) -> Self {
        Self::Fatal(CoreError::from(error))
    }
}

impl From<reqwest::Error> for StreamError {
    fn from(error: reqwest::Error) -> Self {
        let msg = error.to_string().to_ascii_lowercase();
        let retryable = error.is_timeout()
            || error.is_connect()
            || msg.contains("reset")
            || msg.contains("unexpected end of stream")
            || msg.contains("eof")
            || msg.contains("broken pipe")
            || msg.contains("connection closed");
        let core = CoreError::from(error);
        if retryable {
            StreamError::Retryable {
                error: core,
                retry_after_ms: None,
            }
        } else {
            StreamError::Fatal(core)
        }
    }
}

/// 带工具的多协议流式请求（OpenAI Chat / OpenAI Responses / Claude / Gemini）；
/// 自动裁剪上下文窗口、注入思考强度，并在未吐出正文前对 408/429/5xx/连接超时做退避重试。
pub async fn stream_with_tools<F>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    tools: &[ToolSpec],
    cancel: CancellationToken,
    mut on_delta: F,
) -> Result<StreamOutcome>
where
    F: FnMut(&str),
{
    let fitted = fit_context_window(messages, config.context_size, config.max_tokens);
    let mut attempt = 0usize;
    loop {
        if cancel.is_cancelled() {
            return Err(CoreError::Cancelled);
        }
        let mut emitted = false;
        let mut tracked_delta = |delta: &str| {
            if !delta.is_empty() {
                emitted = true;
            }
            on_delta(delta);
        };
        let result = match config.kind.as_str() {
            "claude" => {
                stream_claude_full(config, &fitted, tools, cancel.clone(), &mut tracked_delta).await
            }
            "gemini" => {
                stream_gemini_full(config, &fitted, tools, cancel.clone(), &mut tracked_delta).await
            }
            "responses" => {
                stream_responses_full(config, &fitted, tools, cancel.clone(), &mut tracked_delta)
                    .await
            }
            _ => {
                stream_openai_full(config, &fitted, tools, cancel.clone(), &mut tracked_delta).await
            }
        };
        match result {
            Ok(outcome) => return Ok(outcome),
            Err(StreamError::Fatal(error)) => return Err(error),
            Err(StreamError::Retryable {
                error,
                retry_after_ms,
            }) => {
                if attempt >= MAX_RETRIES || emitted || cancel.is_cancelled() {
                    return Err(error);
                }
                let wait_ms = retry_after_ms
                    .map(|ms| ms.min(MAX_RETRY_WAIT_MS))
                    .unwrap_or_else(|| 1000u64 << attempt);
                attempt += 1;
                tokio::select! {
                    biased;
                    _ = cancel.cancelled() => return Err(CoreError::Cancelled),
                    _ = tokio::time::sleep(Duration::from_millis(wait_ms)) => {}
                }
            }
        }
    }
}

/// 旧入口保持不变：内部转调 [`stream_with_tools`]，tools 传空，只回正文。
pub async fn stream_model<F>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    cancel: CancellationToken,
    on_delta: F,
) -> Result<String>
where
    F: FnMut(&str),
{
    let outcome = stream_with_tools(config, messages, &[], cancel, on_delta).await?;
    nonempty(outcome.text)
}

pub async fn stream_openai<F>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    cancel: CancellationToken,
    on_delta: F,
) -> Result<String>
where
    F: FnMut(&str),
{
    let fitted = fit_context_window(messages, config.context_size, config.max_tokens);
    let outcome = stream_openai_full(config, &fitted, &[], cancel, on_delta)
        .await
        .map_err(StreamError::into_core)?;
    nonempty(outcome.text)
}

fn openai_body(config: &ModelConfig, messages: &[PromptMessage], tools: &[ToolSpec]) -> Value {
    let mut body = json!({
        "model": config.model,
        "messages": openai_messages(messages),
        "temperature": config.temperature,
        "max_tokens": config.max_tokens,
        "stream": true,
        "stream_options": { "include_usage": true }
    });
    if let Some(spec) = parse_reasoning(config.reasoning.as_deref()) {
        body["reasoning_effort"] = json!(spec.effort);
    }
    if !tools.is_empty() {
        body["tools"] = Value::Array(
            tools
                .iter()
                .map(|tool| {
                    json!({
                        "type": "function",
                        "function": {
                            "name": tool.name,
                            "description": tool.description,
                            "parameters": tool.parameters,
                        }
                    })
                })
                .collect(),
        );
    }
    body
}

async fn stream_openai_full<F>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    tools: &[ToolSpec],
    cancel: CancellationToken,
    mut on_delta: F,
) -> std::result::Result<StreamOutcome, StreamError>
where
    F: FnMut(&str),
{
    validate(config)?;
    let endpoint = if config
        .endpoint
        .trim_end_matches('/')
        .ends_with("/chat/completions")
    {
        config.endpoint.trim().to_owned()
    } else {
        format!(
            "{}/chat/completions",
            config.endpoint.trim().trim_end_matches('/')
        )
    };
    let body = openai_body(config, messages, tools);
    let mut request = client()?.post(endpoint).json(&body);
    if !config.api_key.is_empty() {
        request = request.bearer_auth(&config.api_key);
    }
    let mut text = String::new();
    let mut chunks: Vec<Value> = Vec::new();
    let mut finish = String::new();
    stream_request(request, cancel, |data| {
        if data.trim() == "[DONE]" {
            return Ok(());
        }
        let value: Value = serde_json::from_str(data)?;
        protocol_error(&value)?;
        if let Some(delta) = openai_text(&value) {
            text.push_str(delta);
            on_delta(delta);
        }
        if let Some(reason) = value
            .pointer("/choices/0/finish_reason")
            .and_then(Value::as_str)
        {
            finish = reason.to_owned();
        }
        chunks.push(value);
        Ok(())
    })
    .await?;
    let calls = parse_openai_tool_calls(&chunks);
    let usage = parse_openai_usage(&chunks);
    Ok(StreamOutcome {
        text,
        calls,
        usage,
        finish_reason: finish,
    })
}

fn responses_input(messages: &[PromptMessage]) -> Vec<Value> {
    let mut input = Vec::new();
    for message in messages.iter().filter(|item| item.role != "system") {
        match message.role.as_str() {
            "tool" => input.push(json!({
                "type": "function_call_output",
                "call_id": message.tool_call_id.clone().unwrap_or_default(),
                "output": message.content,
            })),
            "assistant" => {
                if !message.content.is_empty() || message.tool_calls.is_none() {
                    input.push(json!({
                        "role": "assistant",
                        "content": message.content,
                    }));
                }
                if let Some(calls) = message.tool_calls.as_ref() {
                    for call in calls {
                        input.push(json!({
                            "type": "function_call",
                            "call_id": call.id,
                            "name": call.name,
                            "arguments": arguments_string(&call.arguments, &call.raw),
                        }));
                    }
                }
            }
            _ => input.push(json!({
                "role": "user",
                "content": message.content,
            })),
        }
    }
    input
}

fn responses_body(config: &ModelConfig, messages: &[PromptMessage], tools: &[ToolSpec]) -> Value {
    let instructions = messages
        .iter()
        .filter(|message| message.role == "system")
        .map(|message| message.content.as_str())
        .filter(|text| !text.trim().is_empty())
        .collect::<Vec<_>>()
        .join("\n\n");
    let reasoning = parse_reasoning(config.reasoning.as_deref());
    let mut body = json!({
        "model": config.model,
        "input": responses_input(messages),
        "max_output_tokens": config.max_tokens,
        "stream": true,
        "store": false,
    });
    if !instructions.is_empty() {
        body["instructions"] = json!(instructions);
    }
    if let Some(spec) = reasoning {
        body["reasoning"] = json!({ "effort": spec.effort });
    } else {
        body["temperature"] = json!(config.temperature);
    }
    if !tools.is_empty() {
        body["tools"] = Value::Array(
            tools
                .iter()
                .map(|tool| {
                    json!({
                        "type": "function",
                        "name": tool.name,
                        "description": tool.description,
                        "parameters": tool.parameters,
                    })
                })
                .collect(),
        );
    }
    body
}

async fn stream_responses_full<F>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    tools: &[ToolSpec],
    cancel: CancellationToken,
    mut on_delta: F,
) -> std::result::Result<StreamOutcome, StreamError>
where
    F: FnMut(&str),
{
    validate(config)?;
    let endpoint = if config
        .endpoint
        .trim_end_matches('/')
        .ends_with("/responses")
    {
        config.endpoint.trim().to_owned()
    } else {
        format!("{}/responses", config.endpoint.trim().trim_end_matches('/'))
    };
    let body = responses_body(config, messages, tools);
    let mut request = client()?.post(endpoint).json(&body);
    if !config.api_key.is_empty() {
        request = request.bearer_auth(&config.api_key);
    }
    let mut text = String::new();
    let mut chunks: Vec<Value> = Vec::new();
    let mut finish = String::new();
    stream_request(request, cancel, |data| {
        if data.trim() == "[DONE]" {
            return Ok(());
        }
        let value: Value = serde_json::from_str(data)?;
        protocol_error(&value)?;
        responses_protocol_error(&value)?;
        if let Some(delta) = responses_text(&value) {
            text.push_str(delta);
            on_delta(delta);
        }
        if let Some(reason) = responses_finish_reason(&value) {
            finish = reason;
        }
        chunks.push(value);
        Ok(())
    })
    .await?;
    let calls = parse_responses_tool_calls(&chunks);
    let usage = parse_responses_usage(&chunks);
    Ok(StreamOutcome {
        text,
        calls,
        usage,
        finish_reason: finish,
    })
}

pub async fn stream_claude<F>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    cancel: CancellationToken,
    on_delta: F,
) -> Result<String>
where
    F: FnMut(&str),
{
    let fitted = fit_context_window(messages, config.context_size, config.max_tokens);
    let outcome = stream_claude_full(config, &fitted, &[], cancel, on_delta)
        .await
        .map_err(StreamError::into_core)?;
    nonempty(outcome.text)
}

fn claude_body(config: &ModelConfig, messages: &[PromptMessage], tools: &[ToolSpec]) -> Value {
    let system = messages
        .iter()
        .filter(|message| message.role == "system")
        .map(|message| message.content.as_str())
        .collect::<Vec<_>>()
        .join("\n\n");
    let conversation = claude_messages(messages);
    let mut body = json!({
        "model": config.model,
        "system": system,
        "messages": conversation,
        "max_tokens": config.max_tokens,
        "stream": true
    });
    let thinking_budget = parse_reasoning(config.reasoning.as_deref())
        .and_then(|spec| claude_thinking_budget(spec, config.max_tokens));
    if let Some(budget) = thinking_budget {
        body["thinking"] = json!({ "type": "enabled", "budget_tokens": budget });
    } else {
        body["temperature"] = json!(config.temperature);
    }
    if !tools.is_empty() {
        body["tools"] = Value::Array(
            tools
                .iter()
                .map(|tool| {
                    json!({
                        "name": tool.name,
                        "description": tool.description,
                        "input_schema": tool.parameters,
                    })
                })
                .collect(),
        );
    }
    body
}

async fn stream_claude_full<F>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    tools: &[ToolSpec],
    cancel: CancellationToken,
    mut on_delta: F,
) -> std::result::Result<StreamOutcome, StreamError>
where
    F: FnMut(&str),
{
    validate(config)?;
    let endpoint = if config.endpoint.trim_end_matches('/').ends_with("/messages") {
        config.endpoint.trim().to_owned()
    } else {
        format!("{}/messages", config.endpoint.trim().trim_end_matches('/'))
    };
    let body = claude_body(config, messages, tools);
    let request = client()?
        .post(endpoint)
        .header("x-api-key", &config.api_key)
        .header("anthropic-version", "2023-06-01")
        .json(&body);
    let mut text = String::new();
    let mut chunks: Vec<Value> = Vec::new();
    let mut finish = String::new();
    stream_request(request, cancel, |data| {
        let value: Value = serde_json::from_str(data)?;
        protocol_error(&value)?;
        if let Some(delta) = claude_text(&value) {
            text.push_str(delta);
            on_delta(delta);
        }
        if let Some(reason) = value.pointer("/delta/stop_reason").and_then(Value::as_str) {
            finish = reason.to_owned();
        }
        chunks.push(value);
        Ok(())
    })
    .await?;
    let calls = parse_claude_tool_calls(&chunks);
    let usage = parse_claude_usage(&chunks);
    Ok(StreamOutcome {
        text,
        calls,
        usage,
        finish_reason: finish,
    })
}

pub async fn stream_gemini<F>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    cancel: CancellationToken,
    on_delta: F,
) -> Result<String>
where
    F: FnMut(&str),
{
    let fitted = fit_context_window(messages, config.context_size, config.max_tokens);
    let outcome = stream_gemini_full(config, &fitted, &[], cancel, on_delta)
        .await
        .map_err(StreamError::into_core)?;
    nonempty(outcome.text)
}

fn gemini_body(config: &ModelConfig, messages: &[PromptMessage], tools: &[ToolSpec]) -> Value {
    let system = messages
        .iter()
        .filter(|message| message.role == "system")
        .map(|message| message.content.as_str())
        .collect::<Vec<_>>()
        .join("\n\n");
    let contents = gemini_contents(messages);
    let mut generation_config = json!({
        "temperature": config.temperature,
        "maxOutputTokens": config.max_tokens
    });
    if let Some(spec) = parse_reasoning(config.reasoning.as_deref()) {
        generation_config["thinkingConfig"] = json!({ "thinkingBudget": spec.gemini_budget });
    }
    let mut body = json!({
        "systemInstruction": { "parts": [{ "text": system }] },
        "contents": contents,
        "generationConfig": generation_config
    });
    if !tools.is_empty() {
        body["tools"] = Value::Array(vec![json!({
            "functionDeclarations": tools
                .iter()
                .map(|tool| {
                    json!({
                        "name": tool.name,
                        "description": tool.description,
                        "parameters": tool.parameters,
                    })
                })
                .collect::<Vec<_>>()
        })]);
    }
    body
}

async fn stream_gemini_full<F>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    tools: &[ToolSpec],
    cancel: CancellationToken,
    mut on_delta: F,
) -> std::result::Result<StreamOutcome, StreamError>
where
    F: FnMut(&str),
{
    validate(config)?;
    let separator = if config.endpoint.contains('?') {
        '&'
    } else {
        '?'
    };
    let endpoint = if config.endpoint.contains(":streamGenerateContent") {
        format!("{}{}alt=sse", config.endpoint.trim(), separator)
    } else {
        format!(
            "{}/models/{}:streamGenerateContent?alt=sse",
            config.endpoint.trim().trim_end_matches('/'),
            config.model
        )
    };
    let body = gemini_body(config, messages, tools);
    let request = client()?
        .post(endpoint)
        .header("x-goog-api-key", &config.api_key)
        .json(&body);
    let mut text = String::new();
    let mut chunks: Vec<Value> = Vec::new();
    let mut finish = String::new();
    stream_request(request, cancel, |data| {
        let value: Value = serde_json::from_str(data)?;
        protocol_error(&value)?;
        if let Some(delta) = gemini_text(&value) {
            text.push_str(&delta);
            on_delta(&delta);
        }
        if let Some(reason) = value
            .pointer("/candidates/0/finishReason")
            .and_then(Value::as_str)
        {
            finish = reason.to_owned();
        }
        chunks.push(value);
        Ok(())
    })
    .await?;
    let calls = parse_gemini_tool_calls(&chunks);
    let usage = parse_gemini_usage(&chunks);
    Ok(StreamOutcome {
        text,
        calls,
        usage,
        finish_reason: finish,
    })
}

// ---------------------------------------------------------------------------
// 出站消息映射：把内部 PromptMessage 转成各协议自己的消息形状。
// ---------------------------------------------------------------------------

fn arguments_string(arguments: &Value, raw: &str) -> String {
    if arguments.is_null() {
        raw.to_owned()
    } else {
        arguments.to_string()
    }
}

/// arguments 退化为 Null 时，尝试从原文还原一个 JSON 对象；仍失败则给空对象。
fn args_object(arguments: &Value, raw: &str) -> Value {
    if !arguments.is_null() {
        arguments.clone()
    } else {
        serde_json::from_str::<Value>(raw).unwrap_or_else(|_| json!({}))
    }
}

fn openai_messages(messages: &[PromptMessage]) -> Vec<Value> {
    messages
        .iter()
        .map(|message| match message.role.as_str() {
            "tool" => {
                let mut object = json!({
                    "role": "tool",
                    "tool_call_id": message.tool_call_id.clone().unwrap_or_default(),
                    "content": message.content,
                });
                if let Some(name) = message.name.as_ref().filter(|name| !name.is_empty()) {
                    object["name"] = Value::String(name.clone());
                }
                object
            }
            "assistant" => {
                let mut object = json!({
                    "role": "assistant",
                    "content": message.content,
                });
                if let Some(calls) = message.tool_calls.as_ref() {
                    object["tool_calls"] = Value::Array(
                        calls
                            .iter()
                            .map(|call| {
                                json!({
                                    "id": call.id,
                                    "type": "function",
                                    "function": {
                                        "name": call.name,
                                        "arguments": arguments_string(&call.arguments, &call.raw),
                                    }
                                })
                            })
                            .collect(),
                    );
                }
                object
            }
            _ => json!({ "role": message.role, "content": message.content }),
        })
        .collect()
}

fn claude_messages(messages: &[PromptMessage]) -> Vec<Value> {
    messages
        .iter()
        .filter(|message| message.role != "system")
        .map(|message| match message.role.as_str() {
            "tool" => json!({
                "role": "user",
                "content": [json!({
                    "type": "tool_result",
                    "tool_use_id": message.tool_call_id.clone().unwrap_or_default(),
                    "content": message.content,
                })]
            }),
            "assistant" if message.tool_calls.is_some() => {
                let mut blocks: Vec<Value> = Vec::new();
                if !message.content.is_empty() {
                    blocks.push(json!({ "type": "text", "text": message.content }));
                }
                if let Some(calls) = message.tool_calls.as_ref() {
                    for call in calls {
                        blocks.push(json!({
                            "type": "tool_use",
                            "id": call.id,
                            "name": call.name,
                            "input": args_object(&call.arguments, &call.raw),
                        }));
                    }
                }
                json!({ "role": "assistant", "content": blocks })
            }
            _ => json!({
                "role": if message.role == "user" { "user" } else { "assistant" },
                "content": message.content,
            }),
        })
        .collect()
}

fn gemini_contents(messages: &[PromptMessage]) -> Vec<Value> {
    messages
        .iter()
        .filter(|message| message.role != "system")
        .map(|message| match message.role.as_str() {
            "tool" => json!({
                "role": "user",
                "parts": [json!({
                    "functionResponse": {
                        "name": message.name.clone().unwrap_or_default(),
                        "response": { "content": message.content },
                    }
                })]
            }),
            "assistant" if message.tool_calls.is_some() => {
                let mut parts: Vec<Value> = Vec::new();
                if !message.content.is_empty() {
                    parts.push(json!({ "text": message.content }));
                }
                if let Some(calls) = message.tool_calls.as_ref() {
                    for call in calls {
                        parts.push(json!({
                            "functionCall": {
                                "name": call.name,
                                "args": args_object(&call.arguments, &call.raw),
                            }
                        }));
                    }
                }
                json!({ "role": "model", "parts": parts })
            }
            _ => json!({
                "role": if message.role == "user" { "user" } else { "model" },
                "parts": [{ "text": message.content }],
            }),
        })
        .collect()
}

// ---------------------------------------------------------------------------
// 纯解析器：入参是已经 serde 解析好的 SSE `data` JSON 序列，不发任何网络请求。
// ---------------------------------------------------------------------------

#[derive(Default)]
struct OpenAiCallAcc {
    calls: BTreeMap<usize, OpenAiCall>,
}

#[derive(Default)]
struct OpenAiCall {
    id: String,
    name: String,
    args: String,
}

impl OpenAiCallAcc {
    fn feed(&mut self, value: &Value) {
        let Some(items) = value
            .pointer("/choices/0/delta/tool_calls")
            .and_then(Value::as_array)
        else {
            return;
        };
        for (position, item) in items.iter().enumerate() {
            let index = item
                .get("index")
                .and_then(Value::as_u64)
                .unwrap_or(position as u64) as usize;
            let call = self.calls.entry(index).or_default();
            if let Some(id) = item
                .get("id")
                .and_then(Value::as_str)
                .filter(|id| !id.is_empty())
            {
                call.id = id.to_owned();
            }
            if let Some(function) = item.get("function") {
                if let Some(name) = function
                    .get("name")
                    .and_then(Value::as_str)
                    .filter(|name| !name.is_empty())
                {
                    call.name = name.to_owned();
                }
                if let Some(args) = function.get("arguments").and_then(Value::as_str) {
                    call.args.push_str(args);
                }
            }
        }
    }

    fn finish(self) -> Vec<ToolCall> {
        self.calls
            .into_iter()
            .filter(|(_, call)| !call.name.is_empty())
            .map(|(_, call)| ToolCall::parse_arguments(call.id, call.name, call.args))
            .collect()
    }
}

/// 解析 OpenAI 流式分片里的 `tool_calls`；arguments 按 index 分片拼接。
pub fn parse_openai_tool_calls(chunks: &[Value]) -> Vec<ToolCall> {
    let mut acc = OpenAiCallAcc::default();
    for chunk in chunks {
        acc.feed(chunk);
    }
    acc.finish()
}

/// 解析 OpenAI 尾包 `usage`（`stream_options.include_usage`）。
pub fn parse_openai_usage(chunks: &[Value]) -> Usage {
    let mut usage = Usage::default();
    for chunk in chunks {
        let Some(u) = chunk.get("usage").and_then(Value::as_object) else {
            continue;
        };
        usage.input += u.get("prompt_tokens").and_then(Value::as_u64).unwrap_or(0);
        usage.cached += u
            .get("prompt_tokens_details")
            .and_then(|details| details.get("cached_tokens"))
            .and_then(Value::as_u64)
            .unwrap_or(0);
        usage.output += u
            .get("completion_tokens")
            .and_then(Value::as_u64)
            .unwrap_or(0);
    }
    usage
}

#[derive(Default)]
struct ClaudeCallAcc {
    blocks: BTreeMap<usize, ClaudeBlock>,
}

#[derive(Default)]
struct ClaudeBlock {
    id: String,
    name: String,
    input: String,
    is_tool: bool,
}

impl ClaudeCallAcc {
    fn feed(&mut self, value: &Value) {
        let event = value.get("type").and_then(Value::as_str);
        match event {
            Some("content_block_start") => {
                let index = value
                    .get("index")
                    .and_then(Value::as_u64)
                    .unwrap_or(self.blocks.len() as u64) as usize;
                let Some(block) = value.get("content_block") else {
                    return;
                };
                let is_tool = block.get("type").and_then(Value::as_str) == Some("tool_use");
                let entry = self.blocks.entry(index).or_default();
                entry.is_tool = is_tool;
                if let Some(id) = block.get("id").and_then(Value::as_str) {
                    entry.id = id.to_owned();
                }
                if let Some(name) = block.get("name").and_then(Value::as_str) {
                    entry.name = name.to_owned();
                }
            }
            Some("content_block_delta") => {
                let Some(index) = value.get("index").and_then(Value::as_u64) else {
                    return;
                };
                let index = index as usize;
                let Some(delta) = value.get("delta") else {
                    return;
                };
                if delta.get("type").and_then(Value::as_str) == Some("input_json_delta") {
                    if let Some(partial) = delta.get("partial_json").and_then(Value::as_str) {
                        self.blocks
                            .entry(index)
                            .or_default()
                            .input
                            .push_str(partial);
                    }
                }
            }
            _ => {}
        }
    }

    fn finish(self) -> Vec<ToolCall> {
        self.blocks
            .into_iter()
            .filter(|(_, block)| block.is_tool && !block.name.is_empty())
            .map(|(_, block)| ToolCall::parse_arguments(block.id, block.name, block.input))
            .collect()
    }
}

/// 解析 Claude 流式 `tool_use` 块：`content_block_start` 定工具，`input_json_delta` 拼参数。
pub fn parse_claude_tool_calls(chunks: &[Value]) -> Vec<ToolCall> {
    let mut acc = ClaudeCallAcc::default();
    for chunk in chunks {
        acc.feed(chunk);
    }
    acc.finish()
}

/// 解析 Claude usage：`message_start.message.usage` + `message_delta.usage`。
pub fn parse_claude_usage(chunks: &[Value]) -> Usage {
    let mut usage = Usage::default();
    for chunk in chunks {
        match chunk.get("type").and_then(Value::as_str) {
            Some("message_start") => {
                if let Some(u) = chunk.pointer("/message/usage") {
                    usage.input = u
                        .get("input_tokens")
                        .and_then(Value::as_u64)
                        .unwrap_or(usage.input);
                    usage.cached = u
                        .get("cache_read_input_tokens")
                        .and_then(Value::as_u64)
                        .unwrap_or(usage.cached);
                    usage.output = u
                        .get("output_tokens")
                        .and_then(Value::as_u64)
                        .unwrap_or(usage.output);
                }
            }
            Some("message_delta") => {
                if let Some(u) = chunk.pointer("/delta/usage") {
                    usage.output = u
                        .get("output_tokens")
                        .and_then(Value::as_u64)
                        .unwrap_or(usage.output);
                }
            }
            _ => {}
        }
    }
    usage
}

/// 解析 Gemini 流式 `functionCall`；同一 (name, args) 重复出现去重。
pub fn parse_gemini_tool_calls(chunks: &[Value]) -> Vec<ToolCall> {
    let mut parts: Vec<Value> = Vec::new();
    for chunk in chunks {
        if let Some(arr) = chunk
            .pointer("/candidates/0/content/parts")
            .and_then(Value::as_array)
        {
            parts.extend(arr.iter().cloned());
        }
    }
    let mut calls = Vec::new();
    let mut seen = HashSet::new();
    for part in parts {
        let Some(call) = part.get("functionCall") else {
            continue;
        };
        let name = call
            .get("name")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned();
        if name.is_empty() {
            continue;
        }
        let args = call.get("args").cloned().unwrap_or(Value::Null);
        let key = format!("{name}:{}", args);
        if !seen.insert(key) {
            continue;
        }
        calls.push(ToolCall {
            id: format!("call_{}", calls.len()),
            name,
            arguments: args,
            raw: String::new(),
        });
    }
    calls
}

/// 解析 Gemini `usageMetadata`。
pub fn parse_gemini_usage(chunks: &[Value]) -> Usage {
    let mut usage = Usage::default();
    for chunk in chunks {
        let Some(u) = chunk.get("usageMetadata") else {
            continue;
        };
        usage.input = u
            .get("promptTokenCount")
            .and_then(Value::as_u64)
            .unwrap_or(usage.input);
        usage.cached = u
            .get("cachedContentTokenCount")
            .and_then(Value::as_u64)
            .unwrap_or(usage.cached);
        usage.output = u
            .get("candidatesTokenCount")
            .and_then(Value::as_u64)
            .or_else(|| u.get("outputTokenCount").and_then(Value::as_u64))
            .unwrap_or(usage.output);
    }
    usage
}

#[derive(Default)]
struct ResponsesCallAcc {
    order: Vec<String>,
    calls: BTreeMap<String, OpenAiCall>,
}

impl ResponsesCallAcc {
    fn key_for(value: &Value, item: Option<&Value>) -> Option<String> {
        item.and_then(|obj| obj.get("id").and_then(Value::as_str))
            .or_else(|| value.get("item_id").and_then(Value::as_str))
            .or_else(|| item.and_then(|obj| obj.get("call_id").and_then(Value::as_str)))
            .or_else(|| {
                value
                    .get("output_index")
                    .and_then(Value::as_u64)
                    .map(|idx| Box::leak(format!("idx:{idx}").into_boxed_str()) as &str)
            })
            .map(str::to_owned)
    }

    fn ensure_entry(&mut self, key: String) -> &mut OpenAiCall {
        if !self.calls.contains_key(&key) {
            self.order.push(key.clone());
        }
        self.calls.entry(key).or_default()
    }

    fn feed(&mut self, value: &Value) {
        let Some(kind) = value.get("type").and_then(Value::as_str) else {
            return;
        };
        match kind {
            "response.output_item.added" => {
                let Some(item) = value.get("item") else {
                    return;
                };
                if item.get("type").and_then(Value::as_str) != Some("function_call") {
                    return;
                }
                let Some(key) = Self::key_for(value, Some(item)) else {
                    return;
                };
                let entry = self.ensure_entry(key);
                if let Some(call_id) = item.get("call_id").and_then(Value::as_str) {
                    entry.id = call_id.to_owned();
                }
                if let Some(name) = item.get("name").and_then(Value::as_str) {
                    entry.name = name.to_owned();
                }
                if let Some(args) = item.get("arguments").and_then(Value::as_str) {
                    if entry.args.is_empty() && !args.is_empty() {
                        entry.args = args.to_owned();
                    }
                }
            }
            "response.function_call_arguments.delta" => {
                let Some(key) = Self::key_for(value, None) else {
                    return;
                };
                if let Some(delta) = value.get("delta").and_then(Value::as_str) {
                    self.ensure_entry(key).args.push_str(delta);
                }
            }
            "response.function_call_arguments.done" => {
                let Some(key) = Self::key_for(value, None) else {
                    return;
                };
                if let Some(args) = value.get("arguments").and_then(Value::as_str) {
                    self.ensure_entry(key).args = args.to_owned();
                }
            }
            "response.output_item.done" => {
                let Some(item) = value.get("item") else {
                    return;
                };
                if item.get("type").and_then(Value::as_str) != Some("function_call") {
                    return;
                }
                let Some(key) = Self::key_for(value, Some(item)) else {
                    return;
                };
                let entry = self.ensure_entry(key);
                if let Some(call_id) = item.get("call_id").and_then(Value::as_str) {
                    entry.id = call_id.to_owned();
                }
                if let Some(name) = item.get("name").and_then(Value::as_str) {
                    entry.name = name.to_owned();
                }
                if let Some(args) = item.get("arguments").and_then(Value::as_str) {
                    entry.args = args.to_owned();
                }
            }
            _ => {}
        }
    }

    fn finish(mut self) -> Vec<ToolCall> {
        self.order
            .into_iter()
            .filter_map(|key| self.calls.remove(&key))
            .filter(|call| !call.name.is_empty())
            .map(|call| ToolCall::parse_arguments(call.id, call.name, call.args))
            .collect()
    }
}

/// 解析 OpenAI Responses 流式事件里的 `function_call`。
pub fn parse_responses_tool_calls(chunks: &[Value]) -> Vec<ToolCall> {
    let mut acc = ResponsesCallAcc::default();
    for chunk in chunks {
        acc.feed(chunk);
    }
    acc.finish()
}

/// 解析 OpenAI Responses 结束事件里的 `usage`。
pub fn parse_responses_usage(chunks: &[Value]) -> Usage {
    let mut usage = Usage::default();
    for chunk in chunks {
        let Some(u) = chunk
            .pointer("/response/usage")
            .or_else(|| chunk.get("usage"))
            .and_then(Value::as_object)
        else {
            continue;
        };
        usage.input = u
            .get("input_tokens")
            .and_then(Value::as_u64)
            .unwrap_or(usage.input);
        usage.cached = u
            .get("input_tokens_details")
            .and_then(|details| details.get("cached_tokens"))
            .and_then(Value::as_u64)
            .unwrap_or(usage.cached);
        usage.output = u
            .get("output_tokens")
            .and_then(Value::as_u64)
            .unwrap_or(usage.output);
    }
    usage
}

fn responses_protocol_error(value: &Value) -> Result<()> {
    match value.get("type").and_then(Value::as_str) {
        Some("error") => {
            let msg = value
                .get("message")
                .and_then(Value::as_str)
                .map(str::to_owned)
                .unwrap_or_else(|| value.to_string().chars().take(300).collect());
            Err(CoreError::Invalid(msg))
        }
        Some("response.failed") => {
            let err = value.pointer("/response/error");
            let msg = err
                .and_then(|item| item.get("message").and_then(Value::as_str))
                .map(str::to_owned)
                .or_else(|| err.map(|item| item.to_string().chars().take(300).collect()))
                .unwrap_or_else(|| "请求失败".to_owned());
            Err(CoreError::Invalid(msg))
        }
        _ => Ok(()),
    }
}

fn responses_text(value: &Value) -> Option<&str> {
    if value.get("type").and_then(Value::as_str) == Some("response.output_text.delta") {
        value
            .get("delta")
            .and_then(Value::as_str)
            .filter(|text| !text.is_empty())
    } else {
        None
    }
}

fn responses_finish_reason(value: &Value) -> Option<String> {
    let response = value
        .get("response")
        .or_else(|| value.get("status").is_some().then_some(value))?;
    match response.get("status").and_then(Value::as_str) {
        Some("completed") => Some("stop".to_owned()),
        Some("incomplete") => Some(
            response
                .pointer("/incomplete_details/reason")
                .and_then(Value::as_str)
                .unwrap_or("incomplete")
                .to_owned(),
        ),
        _ => None,
    }
}

fn retry_after_ms(headers: &reqwest::header::HeaderMap) -> Option<u64> {
    headers
        .get(reqwest::header::RETRY_AFTER)
        .and_then(|value| value.to_str().ok())
        .and_then(|text| text.trim().parse::<u64>().ok())
        .map(|secs| secs.saturating_mul(1000).min(MAX_RETRY_WAIT_MS))
}

async fn stream_request<F>(
    request: RequestBuilder,
    cancel: CancellationToken,
    mut on_event: F,
) -> std::result::Result<(), StreamError>
where
    F: FnMut(&str) -> Result<()>,
{
    let response = request.send().await?;
    if !response.status().is_success() {
        let status = response.status();
        let code = status.as_u16();
        let retry_after = retry_after_ms(response.headers());
        let body = response.text().await.unwrap_or_default();
        let err = CoreError::Invalid(format!(
            "模型服务返回 {status}：{}",
            body.chars().take(500).collect::<String>()
        ));
        return if code == 408 || code == 429 || code >= 500 {
            Err(StreamError::Retryable {
                error: err,
                retry_after_ms: retry_after,
            })
        } else {
            Err(StreamError::Fatal(err))
        };
    }
    let mut stream = response.bytes_stream();
    let mut decoder = SseDecoder::default();
    loop {
        let chunk = tokio::select! {
            biased;
            _ = cancel.cancelled() => return Err(StreamError::Fatal(CoreError::Cancelled)),
            result = timeout(IDLE_TIMEOUT, stream.next()) => match result {
                Ok(item) => item,
                Err(_) => {
                    return Err(StreamError::Retryable {
                        error: CoreError::Invalid("模型响应超时：90 秒未收到数据".into()),
                        retry_after_ms: None,
                    });
                }
            },
        };
        let Some(chunk) = chunk else {
            break;
        };
        decoder.push(&chunk?, |data| on_event(data))?;
    }
    decoder.finish(|data| on_event(data))?;
    Ok(())
}

pub async fn list_models(config: &ModelConfig) -> Result<Vec<String>> {
    if config.endpoint.trim().is_empty() {
        return Err(CoreError::Invalid("接口地址不能为空".into()));
    }
    let base = config
        .endpoint
        .trim()
        .trim_end_matches('/')
        .trim_end_matches("/chat/completions")
        .trim_end_matches("/responses")
        .trim_end_matches("/messages");
    let request = match config.kind.as_str() {
        "claude" => client()?
            .get(format!("{base}/models"))
            .header("x-api-key", &config.api_key)
            .header("anthropic-version", "2023-06-01"),
        "gemini" => client()?.get(format!("{base}/models?key={}", config.api_key)),
        _ => {
            let mut request = client()?.get(format!("{base}/models"));
            if !config.api_key.is_empty() {
                request = request.bearer_auth(&config.api_key);
            }
            request
        }
    };
    let response = request
        .send()
        .await
        .map_err(|error| CoreError::Invalid(format!("获取模型列表失败：{error}")))?;
    let status = response.status();
    let value: Value = response
        .json()
        .await
        .map_err(|error| CoreError::Invalid(format!("模型列表不是 JSON：{error}")))?;
    if !status.is_success() {
        return Err(CoreError::Invalid(format!(
            "HTTP {}：{value}",
            status.as_u16()
        )));
    }
    parse_model_list(&value)
}

fn parse_model_list(value: &Value) -> Result<Vec<String>> {
    let array = value
        .get("data")
        .and_then(Value::as_array)
        .or_else(|| value.get("models").and_then(Value::as_array))
        .ok_or_else(|| CoreError::Invalid("返回里没有模型列表".into()))?;
    let mut names = array
        .iter()
        .filter_map(|item| {
            item.get("id")
                .and_then(Value::as_str)
                .or_else(|| item.get("name").and_then(Value::as_str))
        })
        .map(|name| name.strip_prefix("models/").unwrap_or(name).to_owned())
        .filter(|name| !name.is_empty())
        .collect::<Vec<_>>();
    names.sort();
    names.dedup();
    if names.is_empty() {
        return Err(CoreError::Invalid("模型列表为空".into()));
    }
    Ok(names)
}

fn validate(config: &ModelConfig) -> Result<()> {
    if config.model.trim().is_empty() {
        return Err(CoreError::Invalid("模型名称不能为空".into()));
    }
    if config.endpoint.trim().is_empty() {
        return Err(CoreError::Invalid("接口地址不能为空".into()));
    }
    Ok(())
}

fn nonempty(text: String) -> Result<String> {
    if text.is_empty() {
        Err(CoreError::Invalid("模型没有返回正文".into()))
    } else {
        Ok(text)
    }
}

fn protocol_error(value: &Value) -> Result<()> {
    if let Some(error) = value.get("error") {
        Err(CoreError::Invalid(error.to_string()))
    } else {
        Ok(())
    }
}

fn openai_text(value: &Value) -> Option<&str> {
    value
        .pointer("/choices/0/delta/content")
        .and_then(Value::as_str)
        .filter(|text| !text.is_empty())
}

fn claude_text(value: &Value) -> Option<&str> {
    if let Some(kind) = value.pointer("/delta/type").and_then(Value::as_str) {
        if kind != "text_delta" {
            return None;
        }
    }
    value
        .pointer("/delta/text")
        .and_then(Value::as_str)
        .filter(|text| !text.is_empty())
}

fn gemini_text(value: &Value) -> Option<String> {
    let parts = value.pointer("/candidates/0/content/parts")?.as_array()?;
    let text = parts
        .iter()
        .filter(|part| part.get("thought").and_then(Value::as_bool) != Some(true))
        .filter_map(|part| part.get("text").and_then(Value::as_str))
        .collect::<String>();
    if text.is_empty() {
        None
    } else {
        Some(text)
    }
}

#[derive(Default)]
pub struct SseDecoder {
    buffer: Vec<u8>,
}

impl SseDecoder {
    pub fn push<F>(&mut self, bytes: &[u8], mut on_data: F) -> Result<()>
    where
        F: FnMut(&str) -> Result<()>,
    {
        self.buffer.extend_from_slice(bytes);
        while let Some(position) = self.buffer.iter().position(|byte| *byte == b'\n') {
            let line: Vec<u8> = self.buffer.drain(..=position).collect();
            self.parse_line(&line, &mut on_data)?;
        }
        Ok(())
    }

    pub fn finish<F>(&mut self, mut on_data: F) -> Result<()>
    where
        F: FnMut(&str) -> Result<()>,
    {
        let line = std::mem::take(&mut self.buffer);
        self.parse_line(&line, &mut on_data)
    }

    fn parse_line<F>(&self, line: &[u8], on_data: &mut F) -> Result<()>
    where
        F: FnMut(&str) -> Result<()>,
    {
        let line = std::str::from_utf8(line)
            .map_err(|_| CoreError::Invalid("SSE 包含无效 UTF-8".into()))?
            .trim_end_matches(['\r', '\n']);
        if line.is_empty() || line.starts_with(':') {
            return Ok(());
        }
        if let Some(data) = line.strip_prefix("data:") {
            on_data(data.trim_start())?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::{
        claude_text, gemini_text, openai_text, parse_claude_tool_calls, parse_claude_usage,
        parse_gemini_tool_calls, parse_gemini_usage, parse_model_list, parse_openai_tool_calls,
        parse_openai_usage, SseDecoder,
    };
    use serde_json::json;
    use serde_json::Value;

    #[test]
    fn parses_openai_and_gemini_model_lists() {
        let openai = json!({"data":[{"id":"gpt-4o"},{"id":"gpt-4o"},{"id":"o3"}]});
        assert_eq!(parse_model_list(&openai).unwrap(), vec!["gpt-4o", "o3"]);
        let gemini = json!({"models":[{"name":"models/gemini-2.0"},{"name":"models/gemini-1.5"}]});
        assert_eq!(
            parse_model_list(&gemini).unwrap(),
            vec!["gemini-1.5", "gemini-2.0"]
        );
        assert!(parse_model_list(&json!({"data":[]})).is_err());
    }

    #[test]
    fn handles_fragmented_utf8_and_sse_lines() {
        let payload = "event: message\ndata: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\ndata: [DONE]\n";
        let bytes = payload.as_bytes();
        let mut decoder = SseDecoder::default();
        let mut events = Vec::new();
        for chunk in bytes.chunks(3) {
            decoder
                .push(chunk, |data| {
                    events.push(data.to_owned());
                    Ok(())
                })
                .unwrap();
        }
        assert_eq!(events.len(), 2);
        assert!(events[0].contains("你好"));
    }

    #[test]
    fn parses_all_supported_protocol_deltas() {
        assert_eq!(
            openai_text(&json!({"choices":[{"delta":{"content":"A"}}]})),
            Some("A")
        );
        assert_eq!(
            claude_text(&json!({"type":"content_block_delta","delta":{"text":"B"}})),
            Some("B")
        );
        assert_eq!(
            gemini_text(&json!({"candidates":[{"content":{"parts":[{"text":"C"},{"text":"D"}]}}]})),
            Some("CD".into())
        );
    }

    #[test]
    fn openai_tool_calls_concatenate_split_arguments() {
        fn fragment(index: usize, id: Option<&str>, name: Option<&str>, args: &str) -> Value {
            let mut function = json!({});
            if let Some(name) = name {
                function["name"] = json!(name);
            }
            function["arguments"] = json!(args);
            let mut call = json!({ "index": index });
            if let Some(id) = id {
                call["id"] = json!(id);
            }
            call["function"] = function;
            json!({ "choices": [{ "delta": { "tool_calls": [call] } }] })
        }
        let chunks = vec![
            fragment(0, Some("call_1"), Some("web_search"), "{\"q\":\"龙"),
            fragment(0, None, None, "族\"}"),
        ];
        let calls = parse_openai_tool_calls(&chunks);
        assert_eq!(calls.len(), 1);
        assert_eq!(calls[0].id, "call_1");
        assert_eq!(calls[0].name, "web_search");
        assert_eq!(calls[0].arguments, json!({"q": "龙族"}));
        assert!(calls[0].raw.is_empty());
    }

    #[test]
    fn openai_tool_call_keeps_raw_on_illegal_arguments() {
        let chunks: Vec<Value> = vec![serde_json::from_str(
            r#"{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_2","function":{"name":"roll_dice","arguments":"{not-json}"}}]}}]}"#,
        )
        .unwrap()];
        let calls = parse_openai_tool_calls(&chunks);
        assert_eq!(calls.len(), 1);
        assert_eq!(calls[0].name, "roll_dice");
        assert!(calls[0].arguments.is_null());
        assert_eq!(calls[0].raw, "{not-json}");
    }

    #[test]
    fn claude_tool_use_accumulates_input_json_delta() {
        let start = json!({
            "type": "content_block_start",
            "index": 0,
            "content_block": { "type": "tool_use", "id": "tu_1", "name": "fetch_url" }
        });
        let delta = |partial: &str| {
            json!({
                "type": "content_block_delta",
                "index": 0,
                "delta": { "type": "input_json_delta", "partial_json": partial }
            })
        };
        let chunks = vec![start, delta("{\"url\":\"https://"), delta("example.com\"}")];
        let calls = parse_claude_tool_calls(&chunks);
        assert_eq!(calls.len(), 1);
        assert_eq!(calls[0].id, "tu_1");
        assert_eq!(calls[0].name, "fetch_url");
        assert_eq!(calls[0].arguments, json!({"url": "https://example.com"}));
    }

    #[test]
    fn claude_tool_call_keeps_raw_on_illegal_input() {
        let chunks: Vec<Value> = [
            r#"{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"tu_2","name":"web_search"}}"#,
            r#"{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"[broken"}}"#,
        ]
        .iter()
        .map(|s| serde_json::from_str(s).unwrap())
        .collect();
        let calls = parse_claude_tool_calls(&chunks);
        assert_eq!(calls.len(), 1);
        assert!(calls[0].arguments.is_null());
        assert_eq!(calls[0].raw, "[broken");
    }

    #[test]
    fn gemini_function_call_is_parsed_and_deduped() {
        let chunks: Vec<Value> = [
            r#"{"candidates":[{"content":{"parts":[{"functionCall":{"name":"roll_dice","args":{"expression":"1d20"}}}]}}]}"#,
            r#"{"candidates":[{"content":{"parts":[{"functionCall":{"name":"roll_dice","args":{"expression":"1d20"}}}]}}]}"#,
        ]
        .iter()
        .map(|s| serde_json::from_str(s).unwrap())
        .collect();
        let calls = parse_gemini_tool_calls(&chunks);
        assert_eq!(calls.len(), 1);
        assert_eq!(calls[0].name, "roll_dice");
        assert_eq!(calls[0].arguments, json!({"expression": "1d20"}));
    }

    #[test]
    fn usage_is_parsed_from_all_three_protocols() {
        let openai: Vec<Value> = vec![serde_json::from_str(
            r#"{"usage":{"prompt_tokens":120,"completion_tokens":30,"prompt_tokens_details":{"cached_tokens":40}}}"#,
        )
        .unwrap()];
        let openai = parse_openai_usage(&openai);
        assert_eq!(openai.input, 120);
        assert_eq!(openai.cached, 40);
        assert_eq!(openai.output, 30);

        let claude: Vec<Value> = [
            r#"{"type":"message_start","message":{"usage":{"input_tokens":80,"cache_read_input_tokens":20,"output_tokens":10}}}"#,
            r#"{"type":"message_delta","delta":{"usage":{"output_tokens":25}}}"#,
        ]
        .iter()
        .map(|s| serde_json::from_str(s).unwrap())
        .collect();
        let claude = parse_claude_usage(&claude);
        assert_eq!(claude.input, 80);
        assert_eq!(claude.cached, 20);
        assert_eq!(claude.output, 25);

        let gemini: Vec<Value> = vec![serde_json::from_str(
            r#"{"usageMetadata":{"promptTokenCount":60,"cachedContentTokenCount":10,"candidatesTokenCount":15}}"#,
        )
        .unwrap()];
        let gemini = parse_gemini_usage(&gemini);
        assert_eq!(gemini.input, 60);
        assert_eq!(gemini.cached, 10);
        assert_eq!(gemini.output, 15);
    }

    #[tokio::test]
    async fn streams_from_an_openai_compatible_endpoint() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut request = vec![0; 1024];
            let _ = socket.read(&mut request).await.unwrap();
            let body = "data: {\"choices\":[{\"delta\":{\"content\":\"你\"}}]}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"好\"}}]}\n\ndata: [DONE]\n\n";
            let response = format!("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}", body.len(), body);
            socket.write_all(response.as_bytes()).await.unwrap();
        });
        let config = crate::ModelConfig {
            kind: "openai".into(),
            endpoint: format!("http://{address}/v1"),
            model: "test".into(),
            api_key: String::new(),
            temperature: 0.8,
            max_tokens: 100,
            ..Default::default()
        };
        let mut deltas = Vec::new();
        let text = super::stream_openai(
            &config,
            &[],
            tokio_util::sync::CancellationToken::new(),
            |delta| deltas.push(delta.to_owned()),
        )
        .await
        .unwrap();
        assert_eq!(text, "你好");
        assert_eq!(deltas.concat(), "你好");
    }

    #[test]
    fn fit_context_window_preserves_system_and_last_two_messages() {
        use crate::PromptMessage;
        let messages = vec![
            PromptMessage::system("系统设定"),
            PromptMessage::user("甲".repeat(300)),
            PromptMessage::assistant("乙".repeat(300)),
            PromptMessage::user("丙".repeat(300)),
            PromptMessage::assistant("丁".repeat(100)),
            PromptMessage::user("最后两句之一"),
        ];
        // budget = 1000 - 400 = 600 tokens; early messages exceed budget and are dropped in order
        let fitted = super::fit_context_window(&messages, 1000, 400);
        assert_eq!(fitted[0].role, "system");
        assert_eq!(fitted.last().unwrap().content, "最后两句之一");
        assert_eq!(fitted[fitted.len() - 2].content, "丁".repeat(100));
        assert!(fitted.len() < messages.len());
    }

    #[test]
    fn fit_context_window_keeps_user_before_tail_injections() {
        use crate::model::PromptMessage;

        let messages = [
            PromptMessage::user("old input"),
            PromptMessage::assistant("old reply"),
            PromptMessage::user("current input"),
            PromptMessage::system("system tail ".repeat(100)),
            PromptMessage::assistant("preset prefill"),
        ];
        let fitted = super::fit_context_window(&messages, 100, 50);
        assert!(fitted
            .iter()
            .any(|message| message.content == "current input"));
        assert!(!fitted.iter().any(|message| message.content == "old input"));
    }

    #[test]
    fn reasoning_applies_to_all_four_protocols() {
        use crate::{ModelConfig, PromptMessage};
        let msgs = vec![PromptMessage::system("sys"), PromptMessage::user("hi")];
        let base = ModelConfig {
            model: "test-model".into(),
            endpoint: "https://example.invalid/v1".into(),
            temperature: 0.7,
            max_tokens: 8192,
            reasoning: Some("medium".into()),
            ..Default::default()
        };

        let openai = super::openai_body(&base, &msgs, &[]);
        assert_eq!(openai["reasoning_effort"], "medium");
        assert_eq!(openai["temperature"], 0.7);

        let responses = super::responses_body(&base, &msgs, &[]);
        assert_eq!(responses["reasoning"]["effort"], "medium");
        assert_eq!(responses["store"], false);
        assert!(responses.get("temperature").is_none());

        let claude = super::claude_body(&base, &msgs, &[]);
        assert_eq!(claude["thinking"]["type"], "enabled");
        assert_eq!(claude["thinking"]["budget_tokens"], 2048);
        assert!(claude.get("temperature").is_none());

        let gemini = super::gemini_body(&base, &msgs, &[]);
        assert_eq!(
            gemini["generationConfig"]["thinkingConfig"]["thinkingBudget"],
            8192
        );
    }

    #[tokio::test]
    async fn responses_protocol_streams_text_and_tool_calls() {
        use crate::{ModelConfig, PromptMessage, ToolSpec};
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut request = vec![0; 4096];
            let _ = socket.read(&mut request).await.unwrap();
            let sse = concat!(
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"星\"}\n\n",
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"光\"}\n\n",
                "data: {\"type\":\"response.output_item.added\",\"output_index\":1,\"item\":{\"id\":\"fc_1\",\"type\":\"function_call\",\"call_id\":\"call_abc\",\"name\":\"roll_dice\",\"arguments\":\"\"}}\n\n",
                "data: {\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"fc_1\",\"delta\":\"{\\\"expression\\\":\\\"1d100\\\"}\"}\n\n",
                "data: {\"type\":\"response.output_item.done\",\"output_index\":1,\"item\":{\"id\":\"fc_1\",\"type\":\"function_call\",\"call_id\":\"call_abc\",\"name\":\"roll_dice\",\"arguments\":\"{\\\"expression\\\":\\\"1d100\\\"}\"}}\n\n",
                "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"usage\":{\"input_tokens\":50,\"output_tokens\":12,\"input_tokens_details\":{\"cached_tokens\":10}}}}\n\n",
            );
            let response = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                sse.len(),
                sse
            );
            socket.write_all(response.as_bytes()).await.unwrap();
        });
        let config = ModelConfig {
            kind: "responses".into(),
            endpoint: format!("http://{address}/v1"),
            model: "gpt-5".into(),
            max_tokens: 512,
            reasoning: Some("low".into()),
            ..Default::default()
        };
        let tool = ToolSpec {
            name: "roll_dice".into(),
            description: "roll".into(),
            parameters: json!({"type":"object"}),
        };
        let mut deltas = Vec::new();
        let outcome = super::stream_with_tools(
            &config,
            &[PromptMessage::user("hi")],
            &[tool],
            tokio_util::sync::CancellationToken::new(),
            |delta| deltas.push(delta.to_owned()),
        )
        .await
        .unwrap();
        assert_eq!(outcome.text, "星光");
        assert_eq!(deltas.concat(), "星光");
        assert_eq!(outcome.finish_reason, "stop");
        assert_eq!(outcome.calls.len(), 1);
        assert_eq!(outcome.calls[0].id, "call_abc");
        assert_eq!(outcome.calls[0].name, "roll_dice");
        assert_eq!(outcome.calls[0].arguments, json!({"expression": "1d100"}));
        assert_eq!(outcome.usage.input, 50);
        assert_eq!(outcome.usage.cached, 10);
        assert_eq!(outcome.usage.output, 12);
    }

    #[tokio::test]
    async fn retries_429_before_output_and_does_not_retry_after_delta() {
        use crate::{ModelConfig, PromptMessage};
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        tokio::spawn(async move {
            // 1st attempt: 429 with Retry-After: 0
            let (mut s1, _) = listener.accept().await.unwrap();
            let mut buf = vec![0; 2048];
            let _ = s1.read(&mut buf).await.unwrap();
            s1.write_all(
                b"HTTP/1.1 429 Too Many Requests\r\nRetry-After: 0\r\nContent-Length: 4\r\nConnection: close\r\n\r\nbusy",
            )
            .await
            .unwrap();
            drop(s1);

            // 2nd attempt: 200 SSE
            let (mut s2, _) = listener.accept().await.unwrap();
            let _ = s2.read(&mut buf).await.unwrap();
            let sse =
                "data: {\"choices\":[{\"delta\":{\"content\":\"恢复\"}}]}\n\ndata: [DONE]\n\n";
            let resp = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                sse.len(),
                sse
            );
            s2.write_all(resp.as_bytes()).await.unwrap();
        });

        let config = ModelConfig {
            kind: "openai".into(),
            endpoint: format!("http://{address}/v1"),
            model: "test".into(),
            max_tokens: 100,
            ..Default::default()
        };
        let outcome = super::stream_with_tools(
            &config,
            &[PromptMessage::user("hi")],
            &[],
            tokio_util::sync::CancellationToken::new(),
            |_| {},
        )
        .await
        .unwrap();
        assert_eq!(outcome.text, "恢复");

        // Second test: if a delta was already emitted and stream errors mid-way, do NOT retry.
        let listener2 = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address2 = listener2.local_addr().unwrap();
        let hits = std::sync::Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let hits_clone = hits.clone();
        tokio::spawn(async move {
            if let Ok((mut s, _)) = listener2.accept().await {
                hits_clone.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                let mut buf = vec![0; 2048];
                let _ = s.read(&mut buf).await.unwrap();
                let sse = "data: {\"choices\":[{\"delta\":{\"content\":\"一半\"}}]}\n\ndata: {\"error\":{\"message\":\"mid-stream fail\"}}\n\n";
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    sse.len(),
                    sse
                );
                let _ = s.write_all(resp.as_bytes()).await;
            }
        });
        let config2 = ModelConfig {
            kind: "openai".into(),
            endpoint: format!("http://{address2}/v1"),
            model: "test".into(),
            max_tokens: 100,
            ..Default::default()
        };
        let err = super::stream_with_tools(
            &config2,
            &[PromptMessage::user("hi")],
            &[],
            tokio_util::sync::CancellationToken::new(),
            |_| {},
        )
        .await;
        assert!(err.is_err());
        assert_eq!(hits.load(std::sync::atomic::Ordering::SeqCst), 1);
    }
}
