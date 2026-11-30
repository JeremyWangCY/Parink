//! Agent 工具循环总控（对齐 Kotlin `chat/Agent.kt` 35-135）。
//!
//! 模型一轮回复里带工具调用就逐个执行、把结果以 tool 消息回灌，再请求下一轮；
//! 最多 [`MAX_TOOL_ROUNDS`] 轮。同一 (工具名, 参数) 重复调用不重复执行；
//! 单个工具执行失败把错误文本回灌给模型，不中断循环。聚合正文、usage、工具调用次数与轮次。
//!
//! 三层计数由 [`ToolBudget`] 持有：一般工具上限、查书单独上限、本地查资料合计上限；
//! 构思与正文各传自己的预算实例，额度用尽后对应工具不再开放给模型。

use std::collections::{HashMap, HashSet};
use std::future::Future;
use std::pin::Pin;
use std::time::Instant;

use parink_core::agent_budget::{bypasses_dedup_cache, dedup_cache_key, LOCAL_SPENT};
pub use parink_core::agent_budget::{ToolBudget, ToolFlags, ToolKind};
use parink_core::llm::stream_with_tools;
use parink_core::model::{ModelConfig, PromptMessage, ToolCall, ToolSpec};
use parink_core::usage::Usage;
use parink_core::CoreError;
use serde::Serialize;
use serde_json::Value;
use tokio_util::sync::CancellationToken;

use crate::webtools;

/// 构思/正文工具往返上限（契约 §4：最多 6 轮）。
pub const MAX_TOOL_ROUNDS: usize = 6;
/// 达到一般调用上限后回灌给模型的提示（对齐 Kotlin 上限提示文案）。
const CALL_LIMITED: &str = "工具次数用完了，根据已有的资料直接给出最终结果。";
/// 单条工具结果回灌给模型的字符上限（对齐 Kotlin RESULT_LIMIT 8000）。
const RESULT_LIMIT: usize = 8_000;

pub struct AgentTool {
    pub spec: ToolSpec,
    pub kind: ToolKind,
    /// 预算分类标记：查书 / 本地资料 / 其他（联网、骰子、插件）。
    pub flags: ToolFlags,
}

/// 工具派发钩子：插件工具回跑沙箱、骰子落骰志，由命令面注入。
pub trait ToolDispatcher: Send + Sync {
    /// 插件工具：以 `tool:<name>` 事件回跑插件沙箱，返回交给模型的文本。
    fn plugin_tool<'a>(
        &'a self,
        plugin_id: &str,
        tool_name: &str,
        args: &Value,
        chat_id: &str,
    ) -> Pin<Box<dyn Future<Output = String> + Send + 'a>>;

    /// 本地骰子工具：掷骰并落骰志，返回 JSON 文本。
    fn roll_dice(&self, expression: &str) -> String;

    /// 原生查书：列世界书目录（`list_book`）。
    fn list_book(&self, args: &Value) -> String;

    /// 原生查书：按编号读条目正文（`read_entries`，正文走 EJS 工具路径渲染降级）。
    fn read_entries(&self, args: &Value) -> String;

    /// 原生查书：按关键词检索条目（`search_book`，命中摘要取渲染后正文）。
    fn search_book(&self, args: &Value) -> String;

    /// 原生本地：读当前变量快照（`read_variables`）。
    fn read_variables(&self, args: &Value) -> String;

    /// 原生本地：按编码 / 关键词召回纪要与楼层（`recall_history`）。
    fn recall_history(&self, args: &Value) -> String;

    /// 原生本地：按过滤关键词查记录表整行（`read_table`）。
    fn read_table(&self, _args: &Value) -> String {
        "当前上下文不支持查表".into()
    }

    /// 剧情伏笔：记录新埋下的伏笔（`thread_open`，无去重缓存）。
    fn thread_open(&self, _args: &Value) -> String {
        "当前上下文不支持记录伏笔".into()
    }

    /// 剧情伏笔：按编号收掉已埋伏笔（`thread_close`，无去重缓存）。
    fn thread_close(&self, _args: &Value) -> String {
        "当前上下文不支持关闭伏笔".into()
    }

    /// 工作台按需查阅内置 Skill（`read_skill`）。
    fn read_skill(&self, _args: &Value) -> String {
        "当前上下文没有可用的工作台 Skill".into()
    }

    /// 联网插件运行时配置：检索地址/Key/条数/区域/超时，由命令面从 Store + 凭据库注入。
    fn web_search_runtime(&self) -> webtools::WebSearchRuntime;
}

#[derive(Debug, Default, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AgentOutcome {
    pub text: String,
    #[serde(skip)]
    pub finish_reason: String,
    pub tool_calls: u64,
    pub rounds: u32,
    pub usage: Usage,
    pub first_token_millis: u64,
    /// 是否因一般工具（含查书安全阀）累计达到上限而停止下发工具。
    pub call_limit_reached: bool,
}

/// 跑一轮带工具的对话循环。
///
/// - `messages`：初始历史（system + 各楼层），循环内追加 assistant/tool 消息。
/// - `tools`：本轮开放给模型的工具表；空表时行为退化为单轮流式请求。
/// - `budget`：本阶段独立的三层调用预算；构思、正文各传自己的实例，计数器互不影响。
/// - `on_delta`：收到流式增量时回调（Kotlin 语义：回调参数为当前轮累计文本）。
// 理由：8 个参数对应一轮工具循环所需的配置/历史/工具表/预算/取消令牌/派发器/会话/流式回调，
// 均为独立关注点；拆上下文结构体要改动所有调用点，保留扁平签名对齐 Kotlin 调用约定。
#[allow(clippy::too_many_arguments)]
pub async fn run<D>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    tools: &[AgentTool],
    budget: ToolBudget,
    cancel: CancellationToken,
    dispatcher: &D,
    chat_id: &str,
    on_delta: impl FnMut(&str),
) -> Result<AgentOutcome, CoreError>
where
    D: ToolDispatcher,
{
    run_traced(
        config, messages, tools, budget, cancel, dispatcher, chat_id, None, on_delta,
    )
    .await
}

#[allow(clippy::too_many_arguments)]
pub async fn run_traced<D>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    tools: &[AgentTool],
    mut budget: ToolBudget,
    cancel: CancellationToken,
    dispatcher: &D,
    chat_id: &str,
    trace: Option<(&std::sync::Arc<crate::logger::RuntimeLogger>, &str)>,
    mut on_delta: impl FnMut(&str),
) -> Result<AgentOutcome, CoreError>
where
    D: ToolDispatcher,
{
    let mut messages: Vec<PromptMessage> = messages.to_vec();
    let mut by_name: HashMap<String, (ToolFlags, &ToolKind)> = HashMap::new();
    for tool in tools {
        by_name.insert(tool.spec.name.clone(), (tool.flags, &tool.kind));
    }

    let mut seen: HashSet<String> = HashSet::new();
    let web_config = dispatcher.web_search_runtime();
    let mut usage = Usage::default();
    let mut total_calls: u64 = 0;
    let mut call_limit_reached = false;
    let mut rounds: u32 = 0;
    let mut first_token_millis: u64 = 0;
    let final_text: String;
    let finish_reason: String;

    loop {
        // 轮次用完后不再给工具；其余按预算过滤：查书/一般/本地各自到上限的工具剔除，联网、插件等仍保留。
        let open: Vec<&AgentTool> = if rounds as usize >= MAX_TOOL_ROUNDS {
            Vec::new()
        } else {
            budget.open_tools(tools, |tool| tool.flags)
        };
        let offer: Vec<ToolSpec> = open.iter().map(|tool| tool.spec.clone()).collect();
        let round_started = Instant::now();
        let mut first_token_at: Option<Instant> = None;
        let mut round_text = String::new();

        let outcome = stream_with_tools(config, &messages, &offer, cancel.clone(), |delta| {
            if first_token_at.is_none() {
                first_token_at = Some(Instant::now());
            }
            round_text.push_str(delta);
            on_delta(&round_text);
        })
        .await?;

        if first_token_millis == 0 {
            first_token_millis = first_token_at
                .map(|at| at.duration_since(round_started).as_millis() as u64)
                .unwrap_or(0);
        }
        usage.input += outcome.usage.input;
        usage.cached += outcome.usage.cached;
        usage.output += outcome.usage.output;

        if outcome.calls.is_empty() || offer.is_empty() {
            if round_text != outcome.text {
                on_delta(&outcome.text);
            }
            final_text = outcome.text;
            finish_reason = outcome.finish_reason;
            break;
        }

        // 前导工具轮已推给流式回调的碎片文本需要清零，避免与后续正文拼接失真。
        if !round_text.is_empty() {
            on_delta("");
        }

        rounds += 1;
        messages.push(PromptMessage::assistant_calls(
            outcome.text.clone(),
            outcome.calls.clone(),
        ));

        let mut replies: Vec<PromptMessage> = Vec::with_capacity(outcome.calls.len());
        for call in &outcome.calls {
            total_calls += 1;
            let entry = by_name.get(&call.name).copied();
            let flags = entry.map(|(flags, _)| flags).unwrap_or(ToolFlags::other());
            let kind = entry.map(|(_, kind)| kind);
            // 本地额度用尽：超额本地调用不执行、不记账，回灌 LOCAL_SPENT，不算失败（对齐 Kotlin 101 行）。
            let local_blocked = budget.local_blocked(flags);
            // 一般额度（含查书安全阀）用尽：回灌上限提示，不再执行。
            let at_cap = !budget.general_open(flags);

            let tool_span = trace.map(|(logger, trace_id)| {
                logger
                    .span(trace_id, "tool", format!("tool.{}", call.name))
                    .chat(chat_id)
                    .input(call.arguments.to_string())
            });
            let result = if local_blocked {
                LOCAL_SPENT.to_owned()
            } else if at_cap {
                call_limit_reached = true;
                CALL_LIMITED.to_owned()
            } else {
                budget.record(flags);
                let bypass_cache = bypasses_dedup_cache(kind);
                let key = dedup_cache_key(&call.name, &call.arguments);
                if !bypass_cache && seen.contains(&key) {
                    "（同样的参数前面已经查过，结果见上文，不再重复）".to_owned()
                } else {
                    if !bypass_cache {
                        seen.insert(key);
                    }
                    execute(kind, dispatcher, call, chat_id, &web_config).await
                }
            };
            let result: String = result.chars().take(RESULT_LIMIT).collect();
            if let Some(span) = tool_span {
                span.finish_ok(
                    format!("工具 {} 返回 {} 字", call.name, result.chars().count()),
                    Some(result.clone()),
                );
            }
            replies.push(PromptMessage::tool_result(&call.id, &call.name, result));
        }
        messages.extend(replies);
    }

    Ok(AgentOutcome {
        text: final_text,
        finish_reason,
        tool_calls: total_calls,
        rounds,
        usage,
        first_token_millis,
        call_limit_reached,
    })
}

async fn execute<D: ToolDispatcher>(
    kind: Option<&ToolKind>,
    dispatcher: &D,
    call: &ToolCall,
    chat_id: &str,
    web_config: &webtools::WebSearchRuntime,
) -> String {
    let Some(kind) = kind else {
        return format!("错误：没有工具 {}", call.name);
    };
    match kind {
        ToolKind::WebSearch => match webtools::web_search_tool(&call.arguments, web_config).await {
            Ok(text) => text,
            Err(error) => format!("错误：{error}"),
        },
        ToolKind::FetchUrl => match webtools::fetch_url_tool(&call.arguments, web_config).await {
            Ok(text) => text,
            Err(error) => format!("错误：{error}"),
        },
        ToolKind::RollDice => {
            let expression = call
                .arguments
                .get("expression")
                .and_then(Value::as_str)
                .unwrap_or_default();
            dispatcher.roll_dice(expression)
        }
        ToolKind::Plugin {
            plugin_id,
            tool_name,
        } => {
            dispatcher
                .plugin_tool(plugin_id, tool_name, &call.arguments, chat_id)
                .await
        }
        ToolKind::ListBook => dispatcher.list_book(&call.arguments),
        ToolKind::ReadEntries => dispatcher.read_entries(&call.arguments),
        ToolKind::SearchBook => dispatcher.search_book(&call.arguments),
        ToolKind::ReadVariables => dispatcher.read_variables(&call.arguments),
        ToolKind::ReadTable => dispatcher.read_table(&call.arguments),
        ToolKind::RecallHistory => dispatcher.recall_history(&call.arguments),
        ToolKind::ThreadOpen => dispatcher.thread_open(&call.arguments),
        ToolKind::ThreadClose => dispatcher.thread_close(&call.arguments),
        ToolKind::ReadSkill => dispatcher.read_skill(&call.arguments),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::{Arc, Mutex};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    async fn read_http_body(socket: &mut tokio::net::TcpStream) {
        let mut buf = Vec::new();
        let mut chunk = [0u8; 4096];
        loop {
            if let Some(end) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
                let head = String::from_utf8_lossy(&buf[..end]).into_owned();
                let len = head
                    .lines()
                    .find_map(|l| {
                        let (k, v) = l.split_once(':')?;
                        k.eq_ignore_ascii_case("content-length")
                            .then(|| v.trim().parse::<usize>().ok())
                            .flatten()
                    })
                    .unwrap_or(0);
                while buf.len() < end + 4 + len {
                    if socket.read(&mut chunk).await.unwrap_or(0) == 0 {
                        break;
                    }
                    buf.extend_from_slice(&chunk);
                }
                break;
            }
            let n = socket.read(&mut chunk).await.unwrap_or(0);
            if n == 0 {
                break;
            }
            buf.extend_from_slice(&chunk[..n]);
        }
    }

    fn spawn_sse_server(replies: Vec<String>) -> String {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        listener.set_nonblocking(true).unwrap();
        let addr = listener.local_addr().unwrap();
        let idx = Arc::new(AtomicUsize::new(0));
        tokio::spawn(async move {
            let listener = tokio::net::TcpListener::from_std(listener).unwrap();
            loop {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                read_http_body(&mut socket).await;
                let i = idx.fetch_add(1, Ordering::SeqCst);
                let body = replies.get(i).cloned().unwrap_or_default();
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                );
                let _ = socket.write_all(resp.as_bytes()).await;
            }
        });
        format!("http://{addr}/v1")
    }

    struct MockDispatcher {
        dice_hits: AtomicUsize,
    }

    impl ToolDispatcher for MockDispatcher {
        fn plugin_tool<'a>(
            &'a self,
            _plugin_id: &str,
            _tool_name: &str,
            _args: &Value,
            _chat_id: &str,
        ) -> Pin<Box<dyn Future<Output = String> + Send + 'a>> {
            Box::pin(async { String::new() })
        }
        fn roll_dice(&self, expression: &str) -> String {
            let n = self.dice_hits.fetch_add(1, Ordering::SeqCst) + 1;
            format!("{expression}=>{n}")
        }
        fn list_book(&self, _args: &Value) -> String {
            String::new()
        }
        fn read_entries(&self, _args: &Value) -> String {
            String::new()
        }
        fn search_book(&self, _args: &Value) -> String {
            String::new()
        }
        fn read_variables(&self, _args: &Value) -> String {
            String::new()
        }
        fn recall_history(&self, _args: &Value) -> String {
            String::new()
        }
        fn web_search_runtime(&self) -> webtools::WebSearchRuntime {
            webtools::WebSearchRuntime::default()
        }
    }

    #[tokio::test]
    async fn roll_dice_bypasses_dedup_cache_and_resets_preamble_stream() {
        let round0 = concat!(
            "data: {\"choices\":[{\"delta\":{\"content\":\"让我先掷骰\"}}]}\n\n",
            "data: {\"choices\":[{\"delta\":{\"tool_calls\":[",
            "{\"index\":0,\"id\":\"c1\",\"function\":{\"name\":\"roll_dice\",\"arguments\":\"{\\\"expression\\\":\\\"1d20\\\"}\"}},",
            "{\"index\":1,\"id\":\"c2\",\"function\":{\"name\":\"roll_dice\",\"arguments\":\"{\\\"expression\\\":\\\"1d20\\\"}\"}}",
            "]}}]}\n\n",
            "data: [DONE]\n\n"
        )
        .to_owned();
        let round1 = concat!(
            "data: {\"choices\":[{\"delta\":{\"content\":\"最终\"}}]}\n\n",
            "data: {\"choices\":[{\"delta\":{\"content\":\"正文\"}}]}\n\n",
            "data: [DONE]\n\n"
        )
        .to_owned();
        let endpoint = spawn_sse_server(vec![round0, round1]);
        let config = ModelConfig {
            kind: "openai".into(),
            endpoint,
            model: "fake".into(),
            temperature: 0.5,
            max_tokens: 256,
            ..Default::default()
        };
        let tools = vec![AgentTool {
            spec: ToolSpec {
                name: "roll_dice".into(),
                description: "roll".into(),
                parameters: json!({"type":"object"}),
            },
            kind: ToolKind::RollDice,
            flags: ToolFlags::other(),
        }];
        let dispatcher = MockDispatcher {
            dice_hits: AtomicUsize::new(0),
        };
        let streamed: Arc<Mutex<Vec<String>>> = Arc::new(Mutex::new(Vec::new()));
        let streamed_clone = streamed.clone();
        let outcome = run(
            &config,
            &[PromptMessage::user("攻击")],
            &tools,
            ToolBudget::write(),
            CancellationToken::new(),
            &dispatcher,
            "chat-1",
            move |current| {
                streamed_clone.lock().unwrap().push(current.to_owned());
            },
        )
        .await
        .expect("agent run succeeds");

        // 同参数 roll_dice 不走去重缓存，两次都真实执行。
        assert_eq!(dispatcher.dice_hits.load(Ordering::SeqCst), 2);
        assert_eq!(outcome.text, "最终正文");

        let events = streamed.lock().unwrap();
        assert_eq!(events.as_slice(), &["让我先掷骰", "", "最终", "最终正文"]);
        assert_eq!(events.last().map(String::as_str), Some("最终正文"));
    }
}
