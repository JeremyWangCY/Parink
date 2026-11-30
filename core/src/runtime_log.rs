//! 全局运行日志模型、脱敏/截断管道、确定性报错分析引擎与 SQLite 存储。

use std::collections::BTreeMap;
use std::sync::OnceLock;

use regex::Regex;
use rusqlite::{params, types::Value as SqlValue, OptionalExtension, Row};
use serde::{Deserialize, Serialize};

use crate::{now, Result, Store};

pub const RUNTIME_LOG_CONFIG_KEY: &str = "runtime_log_config";

pub const LOG_CATEGORIES: &[&str] = &[
    "llm", "stage", "tool", "table", "media", "script", "dice", "ipc",
];

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RuntimeLogConfig {
    pub enabled: bool,
    pub categories: BTreeMap<String, bool>,
    pub max_entries: usize,
    pub max_body_bytes: usize,
    pub capture_payloads: bool,
}

impl Default for RuntimeLogConfig {
    fn default() -> Self {
        let mut categories = BTreeMap::new();
        for &cat in LOG_CATEGORIES {
            // ipc 默认仅记录失败，开启 ipc 开关后记录全量 IPC 调用
            categories.insert(cat.to_owned(), cat != "ipc");
        }
        Self {
            enabled: true,
            categories,
            max_entries: 2000,
            max_body_bytes: 65_536,
            capture_payloads: true,
        }
    }
}

impl RuntimeLogConfig {
    pub fn normalized(mut self) -> Self {
        for &cat in LOG_CATEGORIES {
            self.categories
                .entry(cat.to_owned())
                .or_insert(cat != "ipc");
        }
        self.max_entries = self.max_entries.clamp(100, 20_000);
        self.max_body_bytes = self.max_body_bytes.clamp(4_096, 524_288);
        self
    }

    pub fn should_record(&self, category: &str, level: &str) -> bool {
        if !self.enabled {
            return false;
        }
        // ipc 分类默认关闭正常调用以防刷屏，但报错始终记录
        if category == "ipc" && level == "error" {
            return true;
        }
        self.categories.get(category).copied().unwrap_or(true)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ErrorAnalysis {
    pub code: String,
    pub title: String,
    pub root_cause: String,
    pub location_hint: Option<String>,
    pub suggestion: String,
    pub retryable: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NewRuntimeLog {
    pub trace_id: String,
    pub parent_id: Option<i64>,
    pub category: String,
    pub level: String,
    pub action: String,
    pub status: String,
    pub summary: String,
    pub chat_id: Option<String>,
    pub card_id: Option<String>,
    pub message_id: Option<i64>,
    pub model: Option<String>,
    pub duration_ms: i64,
    pub ttft_ms: Option<i64>,
    pub tokens_in: Option<i64>,
    pub tokens_out: Option<i64>,
    pub http_status: Option<i64>,
    pub input_text: Option<String>,
    pub output_text: Option<String>,
    pub error_code: Option<String>,
    pub error_message: Option<String>,
    pub error_analysis: Option<ErrorAnalysis>,
    pub meta_json: Option<String>,
    pub created_at: Option<i64>,
}

/// 列表轻量摘要（不含大体积 input/output 正文，保证数千条日志翻页丝滑）。
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RuntimeLogSummary {
    pub id: i64,
    pub trace_id: String,
    pub parent_id: Option<i64>,
    pub category: String,
    pub level: String,
    pub action: String,
    pub status: String,
    pub summary: String,
    pub chat_id: Option<String>,
    pub card_id: Option<String>,
    pub message_id: Option<i64>,
    pub model: Option<String>,
    pub duration_ms: i64,
    pub ttft_ms: Option<i64>,
    pub tokens_in: Option<i64>,
    pub tokens_out: Option<i64>,
    pub http_status: Option<i64>,
    pub error_code: Option<String>,
    pub error_message: Option<String>,
    pub has_input: bool,
    pub has_output: bool,
    pub created_at: i64,
}

/// 单条完整日志（包含脱敏输入输出、报错分析与元数据）。
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RuntimeLogEntry {
    pub id: i64,
    pub trace_id: String,
    pub parent_id: Option<i64>,
    pub category: String,
    pub level: String,
    pub action: String,
    pub status: String,
    pub summary: String,
    pub chat_id: Option<String>,
    pub card_id: Option<String>,
    pub message_id: Option<i64>,
    pub model: Option<String>,
    pub duration_ms: i64,
    pub ttft_ms: Option<i64>,
    pub tokens_in: Option<i64>,
    pub tokens_out: Option<i64>,
    pub http_status: Option<i64>,
    pub input_text: Option<String>,
    pub output_text: Option<String>,
    pub error_code: Option<String>,
    pub error_message: Option<String>,
    pub error_analysis: Option<ErrorAnalysis>,
    pub meta_json: Option<String>,
    pub created_at: i64,
}

impl RuntimeLogEntry {
    pub fn to_summary(&self) -> RuntimeLogSummary {
        RuntimeLogSummary {
            id: self.id,
            trace_id: self.trace_id.clone(),
            parent_id: self.parent_id,
            category: self.category.clone(),
            level: self.level.clone(),
            action: self.action.clone(),
            status: self.status.clone(),
            summary: self.summary.clone(),
            chat_id: self.chat_id.clone(),
            card_id: self.card_id.clone(),
            message_id: self.message_id,
            model: self.model.clone(),
            duration_ms: self.duration_ms,
            ttft_ms: self.ttft_ms,
            tokens_in: self.tokens_in,
            tokens_out: self.tokens_out,
            http_status: self.http_status,
            error_code: self.error_code.clone(),
            error_message: self.error_message.clone(),
            has_input: self.input_text.as_deref().is_some_and(|s| !s.is_empty()),
            has_output: self.output_text.as_deref().is_some_and(|s| !s.is_empty()),
            created_at: self.created_at,
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RuntimeLogQuery {
    pub categories: Option<Vec<String>>,
    pub level: Option<String>,
    pub error_code: Option<String>,
    pub search: Option<String>,
    pub trace_id: Option<String>,
    pub chat_id: Option<String>,
    pub min_duration_ms: Option<i64>,
    pub sort_by: Option<String>, // "time" | "duration"
    pub limit: Option<usize>,
    pub offset: Option<usize>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RuntimeLogErrorBucket {
    pub code: String,
    pub title: String,
    pub count: usize,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RuntimeLogStats {
    pub total: usize,
    pub error_count: usize,
    pub warn_count: usize,
    pub avg_duration_ms: i64,
    pub p95_duration_ms: i64,
    pub max_duration_ms: i64,
    pub error_buckets: Vec<RuntimeLogErrorBucket>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RuntimeLogPage {
    pub items: Vec<RuntimeLogSummary>,
    pub total: usize,
    pub stats: RuntimeLogStats,
}

/// 强制脱敏（API Key / Bearer / Base64 图片）+ UTF-8 安全头尾截断。
pub fn redact_and_truncate(raw: &str, max_bytes: usize) -> String {
    static RE_BEARER: OnceLock<Regex> = OnceLock::new();
    static RE_SK: OnceLock<Regex> = OnceLock::new();
    static RE_JSON_KEY: OnceLock<Regex> = OnceLock::new();
    static RE_HEADER_KEY: OnceLock<Regex> = OnceLock::new();
    static RE_QUERY_KEY: OnceLock<Regex> = OnceLock::new();
    static RE_DATA_URI: OnceLock<Regex> = OnceLock::new();

    let re_bearer = RE_BEARER.get_or_init(|| {
        Regex::new(r"(?i)(Bearer\s+)[A-Za-z0-9._\-]{8,}").expect("valid bearer regex")
    });
    let re_sk = RE_SK.get_or_init(|| {
        Regex::new(r"\b(sk|rk|pk|gsk|xai|AIza)[A-Za-z0-9_\-]{12,}\b").expect("valid sk regex")
    });
    let re_json_key = RE_JSON_KEY.get_or_init(|| {
        Regex::new(
            r#"(?i)("(?:api_?key|authorization|secret|token|password)"\s*:\s*")([^"]{6,})(")"#,
        )
        .expect("valid json key regex")
    });
    let re_header_key = RE_HEADER_KEY.get_or_init(|| {
        Regex::new(r"(?i)(x-api-key\s*:\s*)(\S{6,})").expect("valid header key regex")
    });
    let re_query_key = RE_QUERY_KEY.get_or_init(|| {
        Regex::new(r"(?i)([?&](?:key|api_key|token)=)([^&\s]{6,})").expect("valid query key regex")
    });
    let re_data_uri = RE_DATA_URI.get_or_init(|| {
        Regex::new(r"data:(image|audio)/([a-zA-Z0-9+.\-]+);base64,([A-Za-z0-9+/=\r\n]{120,})")
            .expect("valid data uri regex")
    });

    let step1 = re_data_uri.replace_all(raw, |caps: &regex::Captures<'_>| {
        let kind = &caps[1];
        let ext = &caps[2];
        let kb = (caps[3].len() * 3 / 4) / 1024;
        format!("<data:{kind}/{ext};base64, ~{kb}KB>")
    });
    let step2 = re_bearer.replace_all(&step1, "${1}***REDACTED***");
    let step3 = re_sk.replace_all(&step2, "${1}-***REDACTED***");
    let step4 = re_json_key.replace_all(&step3, "${1}***REDACTED***${3}");
    let step5 = re_header_key.replace_all(&step4, "${1}***REDACTED***");
    let clean = re_query_key.replace_all(&step5, "${1}***REDACTED***");

    if max_bytes == 0 || clean.len() <= max_bytes {
        return clean.into_owned();
    }
    let total_bytes = clean.len();
    let notice = format!("\n\n... [已截断，原始共 {total_bytes} 字节] ...\n\n");
    let budget = max_bytes.saturating_sub(notice.len());
    if budget < 128 {
        let end = floor_char_boundary(&clean, max_bytes);
        return format!("{}...[已截断，共 {total_bytes} 字节]", &clean[..end]);
    }
    let head_budget = (budget * 3) / 4;
    let tail_budget = budget - head_budget;
    let head_end = floor_char_boundary(&clean, head_budget);
    let tail_start = ceil_char_boundary(&clean, total_bytes.saturating_sub(tail_budget));
    format!("{}{notice}{}", &clean[..head_end], &clean[tail_start..])
}

fn floor_char_boundary(s: &str, max: usize) -> usize {
    if max >= s.len() {
        return s.len();
    }
    let mut i = max;
    while i > 0 && !s.is_char_boundary(i) {
        i -= 1;
    }
    i
}

fn ceil_char_boundary(s: &str, min: usize) -> usize {
    if min >= s.len() {
        return s.len();
    }
    let mut i = min;
    while i < s.len() && !s.is_char_boundary(i) {
        i += 1;
    }
    i
}

/// 从错误文本提取 HTTP 状态码（如 `HTTP 429`、`status 401`、`返回 502`）。
pub fn extract_http_status(error_message: &str) -> Option<i64> {
    static RE_HTTP: OnceLock<Regex> = OnceLock::new();
    let re = RE_HTTP.get_or_init(|| {
        Regex::new(r"(?i)(?:http\s*|status\s*[:=]?\s*|返回\s*|code\s*[:=]?\s*)(4\d\d|5\d\d)\b")
            .expect("valid http status regex")
    });
    re.captures(error_message)
        .and_then(|c| c.get(1))
        .and_then(|m| m.as_str().parse::<i64>().ok())
}

fn snippet(text: Option<&str>, limit: usize) -> Option<String> {
    let raw = text?.trim();
    if raw.is_empty() {
        return None;
    }
    let end = floor_char_boundary(raw, limit);
    let slice = &raw[..end];
    if end < raw.len() {
        Some(format!("{slice}..."))
    } else {
        Some(slice.to_owned())
    }
}

/// 确定性报错根因分析引擎（0 Token、零延迟）。
pub fn analyze_error(
    category: &str,
    action: &str,
    http_status: Option<i64>,
    error_message: &str,
    input_preview: Option<&str>,
    output_preview: Option<&str>,
) -> ErrorAnalysis {
    analyze_error_ex(
        category,
        action,
        http_status,
        None,
        error_message,
        input_preview,
        output_preview,
    )
}

/// 带耗时上下文的确定性报错根因分析（支持 400+短耗时、404 模型不存在、截断等组合判读）。
pub fn analyze_error_ex(
    category: &str,
    action: &str,
    http_status: Option<i64>,
    duration_ms: Option<i64>,
    error_message: &str,
    input_preview: Option<&str>,
    output_preview: Option<&str>,
) -> ErrorAnalysis {
    let lower = error_message.to_ascii_lowercase();
    let status = http_status.or_else(|| extract_http_status(error_message));

    if status == Some(400) && duration_ms.is_none_or(|ms| ms < 5_000) {
        return ErrorAnalysis {
            code: "BAD_REQUEST".into(),
            title: "请求参数/格式被拒（400）".into(),
            root_cause: format!(
                "接口在 {}内直接返回 HTTP 400，说明请求未进入模型推理即在网关/参数校验层被拒。",
                duration_ms
                    .map(|ms| format!("{ms} ms "))
                    .unwrap_or_default()
            ),
            location_hint: snippet(Some(error_message), 260),
            suggestion: "检查「设置 → 模型」中的接口协议（OpenAI / Claude / Gemini）、模型名及特殊采样参数是否被该渠道支持。".into(),
            retryable: false,
        };
    }

    if status == Some(404)
        || lower.contains("model_not_found")
        || lower.contains("model not found")
        || lower.contains("does not exist")
    {
        return ErrorAnalysis {
            code: "MODEL_NOT_FOUND".into(),
            title: "模型或接口路径不存在（404）".into(),
            root_cause: "目标渠道未找到所配置的模型 ID，或 Endpoint 路径缺少/多余 `/v1`。".into(),
            location_hint: snippet(Some(error_message), 240),
            suggestion: "在「设置 → 模型」点击拉取模型列表重新选择，并核对 Endpoint 地址。".into(),
            retryable: false,
        };
    }

    if lower.contains("finish_reason=length")
        || lower.contains("max_tokens")
        || lower.contains("output truncated")
        || lower.contains("输出被截断")
    {
        return ErrorAnalysis {
            code: "TRUNCATED".into(),
            title: "输出触及上限被截断".into(),
            root_cause: "模型回复达到 max_tokens 上限提前结束，可能导致标签未闭合或 JSON 残缺。"
                .into(),
            location_hint: output_preview.and_then(|s| snippet(Some(s), 240)),
            suggestion: "在「设置 → 模型」或预设采样参数中调大最大输出 Token（建议 ≥ 8192）。"
                .into(),
            retryable: true,
        };
    }

    if lower.contains("取消") || lower.contains("cancel") || lower.contains("aborted") {
        return ErrorAnalysis {
            code: "CANCELLED".into(),
            title: "已主动取消".into(),
            root_cause: format!("操作 `{action}` 在完成前被用户或上层任务取消。"),
            location_hint: None,
            suggestion: "属于预期中断，无需修复。".into(),
            retryable: true,
        };
    }

    if matches!(status, Some(401 | 403))
        || lower.contains("unauthorized")
        || lower.contains("invalid_api_key")
        || lower.contains("invalid api key")
        || lower.contains("authentication")
        || lower.contains("未配置 api key")
        || lower.contains("未填写 api key")
        || lower.contains("缺少密钥")
    {
        return ErrorAnalysis {
            code: "AUTH_ERROR".into(),
            title: "鉴权失败 / 缺少密钥".into(),
            root_cause: format!(
                "接口返回鉴权拒绝{}，或当前模型/服务未配置有效 API Key。",
                status.map(|s| format!("（HTTP {s}）")).unwrap_or_default()
            ),
            location_hint: snippet(Some(error_message), 240),
            suggestion: "打开「设置 → 模型」检查对应服务的 API Key、Endpoint 与模型名称是否匹配，并点一次「测试连通」。".into(),
            retryable: false,
        };
    }

    if status == Some(429)
        || lower.contains("rate limit")
        || lower.contains("rate_limit")
        || lower.contains("too many requests")
        || lower.contains("insufficient_quota")
        || lower.contains("insufficient balance")
        || lower.contains("余额不足")
        || lower.contains("限流")
    {
        return ErrorAnalysis {
            code: "RATE_LIMIT".into(),
            title: "触发限流 / 余额不足".into(),
            root_cause: "上游服务触发 RPM/TPM 频率限制，或账户额度不足。".into(),
            location_hint: snippet(Some(error_message), 240),
            suggestion: "稍等数秒重试，或检查服务商余额与并发限制；高频填表可调大表更新频率间隔。"
                .into(),
            retryable: true,
        };
    }

    if lower.contains("context_length")
        || lower.contains("maximum context")
        || lower.contains("too many tokens")
        || lower.contains("prompt is too long")
        || lower.contains("token limit")
        || lower.contains("上下文超")
    {
        return ErrorAnalysis {
            code: "CONTEXT_OVERFLOW".into(),
            title: "上下文长度超限".into(),
            root_cause: "本次发送的消息与世界书总 Token 超过了该模型允许的上下文窗口。".into(),
            location_hint: input_preview.map(|s| format!("输入约 {} 字节：{}", s.len(), snippet(Some(s), 160).unwrap_or_default())),
            suggestion: "在「设置 → 模型」中配置正确的上下文上限，或在卡设置中收紧历史窗口/减少常驻蓝灯条目。".into(),
            retryable: false,
        };
    }

    let is_parse_eof =
        lower.contains("json") || lower.contains("parsing") || lower.contains("serde");
    if matches!(status, Some(500..=599))
        || lower.contains("timed out")
        || lower.contains("timeout")
        || lower.contains("超时")
        || lower.contains("connection")
        || lower.contains("dns")
        || lower.contains("tls")
        || (!is_parse_eof && lower.contains("eof"))
        || lower.contains("broken pipe")
        || lower.contains("stream")
        || lower.contains("网络错误")
    {
        let cause = if matches!(status, Some(500..=599)) {
            format!("上游服务端异常（HTTP {}）。", status.unwrap_or(500))
        } else if lower.contains("idle") || lower.contains("eof") || lower.contains("stream") {
            "流式响应中途断流或长时间无新字节返回。".into()
        } else {
            "网络连接失败、代理不可达或建连超时。".into()
        };
        return ErrorAnalysis {
            code: "NETWORK_TIMEOUT".into(),
            title: "网络超时 / 上游异常".into(),
            root_cause: cause,
            location_hint: output_preview
                .map(|o| {
                    format!(
                        "断流前已收到 {} 字节：{}",
                        o.len(),
                        snippet(Some(o), 160).unwrap_or_default()
                    )
                })
                .or_else(|| snippet(Some(error_message), 240)),
            suggestion: "检查网络与代理设置，确认 Endpoint 可访问后重试；若为上游 5xx 可稍后再试。"
                .into(),
            retryable: true,
        };
    }

    if category == "table"
        || lower.contains("sqlite")
        || lower.contains("no such table")
        || lower.contains("no such column")
        || lower.contains("syntax error")
        || lower.contains("constraint failed")
        || lower.contains("sql")
    {
        return ErrorAnalysis {
            code: "SQL_ERROR".into(),
            title: "SQL / 记录表执行错误".into(),
            root_cause: "记录表 SQL 语法错误、列名与当前表结构不一致，或违反主键/唯一约束。".into(),
            location_hint: input_preview
                .and_then(|s| snippet(Some(s), 280))
                .or_else(|| snippet(Some(error_message), 240)),
            suggestion: "查看「输入」页中的 SQL 语句与实际表列名是否一致，或在工作台「表格」页核对 DDL 定义。".into(),
            retryable: true,
        };
    }

    if category == "script"
        || lower.contains("sandbox")
        || lower.contains("沙箱")
        || lower.contains("ejs")
        || lower.contains("referenceerror")
        || lower.contains("typeerror")
    {
        return ErrorAnalysis {
            code: "SCRIPT_ERROR".into(),
            title: "模板 / 脚本沙箱异常".into(),
            root_cause: "EJS 模板语法错误、变量未定义或沙箱窗口执行超时。".into(),
            location_hint: snippet(Some(error_message), 260),
            suggestion: "检查出错条目中的 EJS/脚本语法；若提示沙箱超时可重启应用恢复沙箱窗口。"
                .into(),
            retryable: true,
        };
    }

    if lower.contains("json")
        || lower.contains("serde")
        || lower.contains("parse")
        || lower.contains("解析")
        || lower.contains("标签")
        || lower.contains("missing field")
        || lower.contains("expected")
    {
        return ErrorAnalysis {
            code: "PARSE_ERROR".into(),
            title: "输出解析 / 格式不符".into(),
            root_cause:
                "模型返回的结构化内容（JSON / XML 标签 / 变量补丁）格式不完整或缺少必填字段。"
                    .into(),
            location_hint: output_preview
                .and_then(|s| snippet(Some(s), 280))
                .or_else(|| snippet(Some(error_message), 240)),
            suggestion:
                "切换到「输出」页检查模型原始返回是否被截断（可适当调大 max_tokens）或格式偏离。"
                    .into(),
            retryable: true,
        };
    }

    ErrorAnalysis {
        code: "UNKNOWN".into(),
        title: "运行异常".into(),
        root_cause: format!("执行 `{action}` 时发生未归类错误。"),
        location_hint: snippet(Some(error_message), 260),
        suggestion:
            "结合「输入」「输出」与「同链路」查看出错前的上下游步骤，必要时导出诊断包进一步排查。"
                .into(),
        retryable: false,
    }
}

pub fn error_code_title(code: &str) -> &'static str {
    match code {
        "AUTH_ERROR" => "鉴权失败",
        "BAD_REQUEST" => "请求参数错(400)",
        "MODEL_NOT_FOUND" => "模型/路径404",
        "TRUNCATED" => "输出截断",
        "RATE_LIMIT" => "限流 / 余额",
        "NETWORK_TIMEOUT" => "网络 / 超时",
        "CONTEXT_OVERFLOW" => "上下文超限",
        "SQL_ERROR" => "SQL / 表格",
        "SCRIPT_ERROR" => "模板 / 脚本",
        "PARSE_ERROR" => "解析 / 格式",
        "CANCELLED" => "已取消",
        _ => "运行异常",
    }
}

fn row_to_entry(row: &Row<'_>) -> rusqlite::Result<RuntimeLogEntry> {
    let analysis_raw: Option<String> = row.get(21)?;
    let error_analysis = analysis_raw
        .as_deref()
        .and_then(|s| serde_json::from_str::<ErrorAnalysis>(s).ok());
    Ok(RuntimeLogEntry {
        id: row.get(0)?,
        trace_id: row.get(1)?,
        parent_id: row.get(2)?,
        category: row.get(3)?,
        level: row.get(4)?,
        action: row.get(5)?,
        status: row.get(6)?,
        summary: row.get(7)?,
        chat_id: row.get(8)?,
        card_id: row.get(9)?,
        message_id: row.get(10)?,
        model: row.get(11)?,
        duration_ms: row.get(12)?,
        ttft_ms: row.get(13)?,
        tokens_in: row.get(14)?,
        tokens_out: row.get(15)?,
        http_status: row.get(16)?,
        input_text: row.get(17)?,
        output_text: row.get(18)?,
        error_code: row.get(19)?,
        error_message: row.get(20)?,
        error_analysis,
        meta_json: row.get(22)?,
        created_at: row.get(23)?,
    })
}

fn build_where_clause(query: &RuntimeLogQuery) -> (String, Vec<SqlValue>) {
    let mut clauses: Vec<String> = Vec::new();
    let mut values: Vec<SqlValue> = Vec::new();

    if let Some(cats) = &query.categories {
        let filtered: Vec<&String> = cats.iter().filter(|c| !c.trim().is_empty()).collect();
        if !filtered.is_empty() {
            let placeholders = (0..filtered.len())
                .map(|_| "?")
                .collect::<Vec<_>>()
                .join(",");
            clauses.push(format!("category IN ({placeholders})"));
            for cat in filtered {
                values.push(SqlValue::Text(cat.clone()));
            }
        }
    }
    if let Some(level) = query
        .level
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && *s != "all")
    {
        clauses.push("level = ?".into());
        values.push(SqlValue::Text(level.to_owned()));
    }
    if let Some(code) = query
        .error_code
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        clauses.push("errorCode = ?".into());
        values.push(SqlValue::Text(code.to_owned()));
    }
    if let Some(trace_id) = query
        .trace_id
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        clauses.push("traceId = ?".into());
        values.push(SqlValue::Text(trace_id.to_owned()));
    }
    if let Some(chat_id) = query
        .chat_id
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        clauses.push("chatId = ?".into());
        values.push(SqlValue::Text(chat_id.to_owned()));
    }
    if let Some(min_ms) = query.min_duration_ms.filter(|&v| v > 0) {
        clauses.push("durationMs >= ?".into());
        values.push(SqlValue::Integer(min_ms));
    }
    if let Some(search) = query
        .search
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        let pat = format!("%{search}%");
        clauses.push(
            "(action LIKE ? OR summary LIKE ? OR COALESCE(model,'') LIKE ? OR COALESCE(errorMessage,'') LIKE ? OR COALESCE(errorCode,'') LIKE ? OR traceId LIKE ?)"
                .into(),
        );
        for _ in 0..6 {
            values.push(SqlValue::Text(pat.clone()));
        }
    }

    let where_sql = if clauses.is_empty() {
        String::new()
    } else {
        format!("WHERE {}", clauses.join(" AND "))
    };
    (where_sql, values)
}

impl Store {
    pub fn runtime_log_config(&self) -> RuntimeLogConfig {
        self.setting(RUNTIME_LOG_CONFIG_KEY)
            .ok()
            .flatten()
            .and_then(|raw| serde_json::from_str::<RuntimeLogConfig>(&raw).ok())
            .map(RuntimeLogConfig::normalized)
            .unwrap_or_default()
    }

    pub fn save_runtime_log_config(&self, config: &RuntimeLogConfig) -> Result<RuntimeLogConfig> {
        let normalized = config.clone().normalized();
        let raw = serde_json::to_string(&normalized)?;
        self.set_setting(RUNTIME_LOG_CONFIG_KEY, Some(&raw))?;
        Ok(normalized)
    }

    pub fn insert_runtime_log(
        &self,
        entry: &NewRuntimeLog,
        max_rows: usize,
    ) -> Result<RuntimeLogEntry> {
        let created_at = entry.created_at.unwrap_or_else(now);
        let analysis_json = entry
            .error_analysis
            .as_ref()
            .map(serde_json::to_string)
            .transpose()?;
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO runtime_logs (
                traceId, parentId, category, level, action, status, summary,
                chatId, cardId, messageId, model, durationMs, ttftMs,
                tokensIn, tokensOut, httpStatus, inputText, outputText,
                errorCode, errorMessage, errorAnalysis, metaJson, createdAt
            ) VALUES (
                ?1, ?2, ?3, ?4, ?5, ?6, ?7,
                ?8, ?9, ?10, ?11, ?12, ?13,
                ?14, ?15, ?16, ?17, ?18,
                ?19, ?20, ?21, ?22, ?23
            )",
            params![
                entry.trace_id,
                entry.parent_id,
                entry.category,
                entry.level,
                entry.action,
                entry.status,
                entry.summary,
                entry.chat_id,
                entry.card_id,
                entry.message_id,
                entry.model,
                entry.duration_ms,
                entry.ttft_ms,
                entry.tokens_in,
                entry.tokens_out,
                entry.http_status,
                entry.input_text,
                entry.output_text,
                entry.error_code,
                entry.error_message,
                analysis_json,
                entry.meta_json,
                created_at,
            ],
        )?;
        let id = conn.last_insert_rowid();
        if max_rows > 0 && self.next_runtime_log_should_prune() {
            let _ = conn.execute(
                "DELETE FROM runtime_logs WHERE id NOT IN (SELECT id FROM runtime_logs ORDER BY id DESC LIMIT ?1)",
                params![max_rows as i64],
            );
        }
        Ok(RuntimeLogEntry {
            id,
            trace_id: entry.trace_id.clone(),
            parent_id: entry.parent_id,
            category: entry.category.clone(),
            level: entry.level.clone(),
            action: entry.action.clone(),
            status: entry.status.clone(),
            summary: entry.summary.clone(),
            chat_id: entry.chat_id.clone(),
            card_id: entry.card_id.clone(),
            message_id: entry.message_id,
            model: entry.model.clone(),
            duration_ms: entry.duration_ms,
            ttft_ms: entry.ttft_ms,
            tokens_in: entry.tokens_in,
            tokens_out: entry.tokens_out,
            http_status: entry.http_status,
            input_text: entry.input_text.clone(),
            output_text: entry.output_text.clone(),
            error_code: entry.error_code.clone(),
            error_message: entry.error_message.clone(),
            error_analysis: entry.error_analysis.clone(),
            meta_json: entry.meta_json.clone(),
            created_at,
        })
    }

    pub fn query_runtime_logs(&self, query: &RuntimeLogQuery) -> Result<RuntimeLogPage> {
        let (where_sql, values) = build_where_clause(query);
        let limit = query.limit.unwrap_or(200).clamp(1, 1000) as i64;
        let offset = query.offset.unwrap_or(0) as i64;
        let order_sql = match query.sort_by.as_deref() {
            Some("duration") => "ORDER BY durationMs DESC, id DESC",
            _ => "ORDER BY createdAt DESC, id DESC",
        };

        let conn = self.lock_conn()?;

        // 1. 列表轻量查询
        let list_sql = format!(
            "SELECT id, traceId, parentId, category, level, action, status, summary,
                    chatId, cardId, messageId, model, durationMs, ttftMs,
                    tokensIn, tokensOut, httpStatus, errorCode, errorMessage,
                    (CASE WHEN inputText IS NOT NULL AND length(inputText) > 0 THEN 1 ELSE 0 END),
                    (CASE WHEN outputText IS NOT NULL AND length(outputText) > 0 THEN 1 ELSE 0 END),
                    createdAt
             FROM runtime_logs {where_sql} {order_sql} LIMIT ? OFFSET ?"
        );
        let mut list_params = values.clone();
        list_params.push(SqlValue::Integer(limit));
        list_params.push(SqlValue::Integer(offset));
        let mut stmt = conn.prepare(&list_sql)?;
        let rows = stmt.query_map(rusqlite::params_from_iter(list_params.iter()), |row| {
            Ok(RuntimeLogSummary {
                id: row.get(0)?,
                trace_id: row.get(1)?,
                parent_id: row.get(2)?,
                category: row.get(3)?,
                level: row.get(4)?,
                action: row.get(5)?,
                status: row.get(6)?,
                summary: row.get(7)?,
                chat_id: row.get(8)?,
                card_id: row.get(9)?,
                message_id: row.get(10)?,
                model: row.get(11)?,
                duration_ms: row.get(12)?,
                ttft_ms: row.get(13)?,
                tokens_in: row.get(14)?,
                tokens_out: row.get(15)?,
                http_status: row.get(16)?,
                error_code: row.get(17)?,
                error_message: row.get(18)?,
                has_input: row.get::<_, i64>(19)? != 0,
                has_output: row.get::<_, i64>(20)? != 0,
                created_at: row.get(21)?,
            })
        })?;
        let mut items = Vec::new();
        for item in rows {
            items.push(item?);
        }

        // 2. 汇总统计（在相同过滤条件下）
        let agg_sql = format!(
            "SELECT COUNT(*),
                    SUM(CASE WHEN level = 'error' THEN 1 ELSE 0 END),
                    SUM(CASE WHEN level = 'warn' THEN 1 ELSE 0 END),
                    COALESCE(AVG(durationMs), 0),
                    COALESCE(MAX(durationMs), 0)
             FROM runtime_logs {where_sql}"
        );
        let (total, error_count, warn_count, avg_duration_ms, max_duration_ms): (
            i64,
            i64,
            i64,
            f64,
            i64,
        ) = conn.query_row(&agg_sql, rusqlite::params_from_iter(values.iter()), |row| {
            Ok((
                row.get(0)?,
                row.get::<_, Option<i64>>(1)?.unwrap_or(0),
                row.get::<_, Option<i64>>(2)?.unwrap_or(0),
                row.get(3)?,
                row.get(4)?,
            ))
        })?;

        // P95 耗时
        let p95_duration_ms = if total > 0 {
            let p95_offset = (((total as f64) * 0.95).ceil() as i64 - 1).max(0);
            let p95_sql = format!(
                "SELECT durationMs FROM runtime_logs {where_sql} ORDER BY durationMs ASC LIMIT 1 OFFSET ?"
            );
            let mut p95_params = values.clone();
            p95_params.push(SqlValue::Integer(p95_offset));
            conn.query_row(
                &p95_sql,
                rusqlite::params_from_iter(p95_params.iter()),
                |row| row.get::<_, i64>(0),
            )
            .unwrap_or(0)
        } else {
            0
        };

        // 报错归因分布
        let bucket_sql = format!(
            "SELECT COALESCE(errorCode, 'UNKNOWN'), COUNT(*) FROM runtime_logs {where_sql} {} GROUP BY COALESCE(errorCode, 'UNKNOWN') ORDER BY COUNT(*) DESC",
            if where_sql.is_empty() {
                "WHERE level = 'error'"
            } else {
                "AND level = 'error'"
            }
        );
        let mut bucket_stmt = conn.prepare(&bucket_sql)?;
        let bucket_rows =
            bucket_stmt.query_map(rusqlite::params_from_iter(values.iter()), |row| {
                let code: String = row.get(0)?;
                let count: i64 = row.get(1)?;
                Ok(RuntimeLogErrorBucket {
                    title: error_code_title(&code).to_owned(),
                    code,
                    count: count.max(0) as usize,
                })
            })?;
        let mut error_buckets = Vec::new();
        for bucket in bucket_rows {
            error_buckets.push(bucket?);
        }

        Ok(RuntimeLogPage {
            items,
            total: total.max(0) as usize,
            stats: RuntimeLogStats {
                total: total.max(0) as usize,
                error_count: error_count.max(0) as usize,
                warn_count: warn_count.max(0) as usize,
                avg_duration_ms: avg_duration_ms.round() as i64,
                p95_duration_ms,
                max_duration_ms,
                error_buckets,
            },
        })
    }

    pub fn get_runtime_log_detail(&self, id: i64) -> Result<Option<RuntimeLogEntry>> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT id, traceId, parentId, category, level, action, status, summary,
                    chatId, cardId, messageId, model, durationMs, ttftMs,
                    tokensIn, tokensOut, httpStatus, inputText, outputText,
                    errorCode, errorMessage, errorAnalysis, metaJson, createdAt
             FROM runtime_logs WHERE id = ?1",
            params![id],
            row_to_entry,
        )
        .optional()
        .map_err(Into::into)
    }

    pub fn get_trace_logs(&self, trace_id: &str) -> Result<Vec<RuntimeLogEntry>> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, traceId, parentId, category, level, action, status, summary,
                    chatId, cardId, messageId, model, durationMs, ttftMs,
                    tokensIn, tokensOut, httpStatus, inputText, outputText,
                    errorCode, errorMessage, errorAnalysis, metaJson, createdAt
             FROM runtime_logs WHERE traceId = ?1 ORDER BY createdAt ASC, id ASC",
        )?;
        let rows = stmt.query_map(params![trace_id], row_to_entry)?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn clear_runtime_logs(&self, category: Option<&str>) -> Result<usize> {
        let conn = self.lock_conn()?;
        let deleted = match category.map(str::trim).filter(|s| !s.is_empty()) {
            Some(cat) => {
                conn.execute("DELETE FROM runtime_logs WHERE category = ?1", params![cat])?
            }
            None => conn.execute("DELETE FROM runtime_logs", [])?,
        };
        Ok(deleted)
    }

    pub fn export_runtime_logs_jsonl(&self, query: &RuntimeLogQuery) -> Result<String> {
        let (where_sql, values) = build_where_clause(query);
        let sql = format!(
            "SELECT id, traceId, parentId, category, level, action, status, summary,
                    chatId, cardId, messageId, model, durationMs, ttftMs,
                    tokensIn, tokensOut, httpStatus, inputText, outputText,
                    errorCode, errorMessage, errorAnalysis, metaJson, createdAt
             FROM runtime_logs {where_sql} ORDER BY createdAt DESC, id DESC LIMIT 2000"
        );
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(&sql)?;
        let rows = stmt.query_map(rusqlite::params_from_iter(values.iter()), row_to_entry)?;
        let mut lines = Vec::new();
        for row in rows {
            lines.push(serde_json::to_string(&row?)?);
        }
        Ok(lines.join("\n"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn redacts_secrets_and_base64_and_truncates_utf8_safely() {
        let raw = format!(
            "Authorization: Bearer sk-abc1234567890xyz\n{{\"api_key\":\"secret987654321\"}}\nimg=data:image/png;base64,{}中文结尾",
            "A".repeat(400)
        );
        let redacted = redact_and_truncate(&raw, 4096);
        assert!(!redacted.contains("abc1234567890xyz"));
        assert!(!redacted.contains("secret987654321"));
        assert!(redacted.contains("***REDACTED***"));
        assert!(redacted.contains("<data:image/png;base64,"));
        assert!(redacted.contains("中文结尾"));

        let long_cn = "这是一段很长的中文日志内容。".repeat(300);
        let truncated = redact_and_truncate(&long_cn, 512);
        assert!(truncated.len() <= 560);
        assert!(truncated.contains("[已截断"));
    }

    #[test]
    fn error_analyzer_classifies_common_failures() {
        let auth = analyze_error(
            "llm",
            "generate.write",
            Some(401),
            "HTTP 401 Unauthorized",
            None,
            None,
        );
        assert_eq!(auth.code, "AUTH_ERROR");
        assert!(!auth.retryable);

        let rate = analyze_error(
            "llm",
            "generate.write",
            Some(429),
            "Too Many Requests",
            None,
            None,
        );
        assert_eq!(rate.code, "RATE_LIMIT");
        assert!(rate.retryable);

        let sql = analyze_error(
            "table",
            "table.sql",
            None,
            "SQLite error: no such column: mood",
            Some("UPDATE 主角 SET mood = '紧张' WHERE id = 1"),
            None,
        );
        assert_eq!(sql.code, "SQL_ERROR");
        assert!(sql
            .location_hint
            .as_deref()
            .unwrap_or("")
            .contains("UPDATE 主角"));

        let parse = analyze_error(
            "stage",
            "workbench.run",
            None,
            "JSON parse failed: EOF while parsing",
            None,
            Some("{\"analysis\": \"半截输出"),
        );
        assert_eq!(parse.code, "PARSE_ERROR");
        assert!(parse
            .location_hint
            .as_deref()
            .unwrap_or("")
            .contains("半截输出"));
    }

    #[test]
    fn store_inserts_queries_prunes_and_fetches_trace() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(dir.path()).unwrap();
        store.set_runtime_log_prune_every_for_test(1);

        for i in 0..5 {
            let is_err = i == 3;
            let entry = NewRuntimeLog {
                trace_id: if i < 4 {
                    "trace-a".into()
                } else {
                    "trace-b".into()
                },
                category: if is_err { "table".into() } else { "llm".into() },
                level: if is_err {
                    "error".into()
                } else {
                    "info".into()
                },
                action: format!("step.{i}"),
                status: if is_err { "error".into() } else { "ok".into() },
                summary: format!("第 {i} 步"),
                duration_ms: (i + 1) * 500,
                input_text: Some(format!("input-{i}")),
                output_text: Some(format!("output-{i}")),
                error_code: is_err.then(|| "SQL_ERROR".into()),
                error_message: is_err.then(|| "no such column: x".into()),
                error_analysis: is_err.then(|| {
                    analyze_error(
                        "table",
                        "step.3",
                        None,
                        "no such column: x",
                        Some("SELECT x"),
                        None,
                    )
                }),
                ..Default::default()
            };
            store.insert_runtime_log(&entry, 4).unwrap();
        }

        // max_rows = 4 应裁剪掉最早的 1 条
        let page = store
            .query_runtime_logs(&RuntimeLogQuery::default())
            .unwrap();
        assert_eq!(page.total, 4);
        assert_eq!(page.stats.error_count, 1);
        assert_eq!(page.stats.error_buckets.len(), 1);
        assert_eq!(page.stats.error_buckets[0].code, "SQL_ERROR");

        // 同链路查询
        let trace_a = store.get_trace_logs("trace-a").unwrap();
        assert_eq!(trace_a.len(), 3);

        // 单条详情含完整输入输出与报错分析
        let err_row = page.items.iter().find(|it| it.level == "error").unwrap();
        let detail = store.get_runtime_log_detail(err_row.id).unwrap().unwrap();
        assert_eq!(detail.input_text.as_deref(), Some("input-3"));
        assert_eq!(detail.error_analysis.unwrap().code, "SQL_ERROR");
    }

    #[test]
    fn insert_runtime_log_prunes_in_batches_of_fifty() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(dir.path()).unwrap();

        for i in 0..49 {
            let entry = NewRuntimeLog {
                trace_id: format!("trace-{i}"),
                category: "llm".into(),
                level: "info".into(),
                action: "batch.step".into(),
                status: "ok".into(),
                summary: format!("step {i}"),
                ..Default::default()
            };
            store.insert_runtime_log(&entry, 4).unwrap();
        }
        // 前 49 次不触发 DELETE 修剪
        let before = store
            .query_runtime_logs(&RuntimeLogQuery::default())
            .unwrap();
        assert_eq!(before.total, 49);

        // 第 50 次触发批量修剪，仅保留最近 4 条
        store
            .insert_runtime_log(
                &NewRuntimeLog {
                    trace_id: "trace-49".into(),
                    category: "llm".into(),
                    level: "info".into(),
                    action: "batch.step".into(),
                    status: "ok".into(),
                    summary: "step 49".into(),
                    ..Default::default()
                },
                4,
            )
            .unwrap();
        let after = store
            .query_runtime_logs(&RuntimeLogQuery::default())
            .unwrap();
        assert_eq!(after.total, 4);
        assert_eq!(after.items[0].trace_id, "trace-49");
    }

    #[test]
    fn query_filters_clear_and_status_extraction_boundaries() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(dir.path()).unwrap();
        store.set_runtime_log_prune_every_for_test(1);

        for (cat, lvl, sum, chat) in [
            ("llm", "info", "alpha ok", Some("c1")),
            ("tool", "warn", "beta warn", Some("c1")),
            ("media", "error", "gamma fail", Some("c2")),
        ] {
            store
                .insert_runtime_log(
                    &NewRuntimeLog {
                        trace_id: format!("t-{cat}"),
                        category: cat.into(),
                        level: lvl.into(),
                        action: format!("act.{cat}"),
                        status: if lvl == "error" { "error" } else { "ok" }.into(),
                        summary: sum.into(),
                        chat_id: chat.map(str::to_owned),
                        ..Default::default()
                    },
                    100,
                )
                .unwrap();
        }

        let by_cat = store
            .query_runtime_logs(&RuntimeLogQuery {
                categories: Some(vec!["tool".into()]),
                ..Default::default()
            })
            .unwrap();
        assert_eq!(by_cat.total, 1);
        assert_eq!(by_cat.items[0].summary, "beta warn");

        let by_kw = store
            .query_runtime_logs(&RuntimeLogQuery {
                search: Some("gamma".into()),
                ..Default::default()
            })
            .unwrap();
        assert_eq!(by_kw.total, 1);
        assert_eq!(by_kw.items[0].chat_id.as_deref(), Some("c2"));

        assert_eq!(extract_http_status("上游返回 502 Bad Gateway"), Some(502));
        assert_eq!(extract_http_status("status=429 too many"), Some(429));
        assert_eq!(extract_http_status("normal text 200"), None);

        store.clear_runtime_logs(None).unwrap();
        assert_eq!(
            store
                .query_runtime_logs(&RuntimeLogQuery::default())
                .unwrap()
                .total,
            0
        );
    }
}
