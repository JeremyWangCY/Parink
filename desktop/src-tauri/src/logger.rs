//! 桌面端运行日志引擎：内存配置缓存、脱敏落盘、实时事件推送与 Tauri IPC 命令。

use std::sync::{Arc, RwLock};
use std::time::Instant;

use parink_core::model::PromptMessage;
use parink_core::runtime_log::{
    analyze_error_ex, extract_http_status, redact_and_truncate, NewRuntimeLog, RuntimeLogConfig,
    RuntimeLogEntry, RuntimeLogPage, RuntimeLogQuery,
};
use parink_core::Store;
use tauri::{AppHandle, Emitter, State};
use uuid::Uuid;

use crate::AppState;

pub const RUNTIME_LOG_EVENT: &str = "parink:log";

pub struct RuntimeLogger {
    store: Arc<Store>,
    config: RwLock<RuntimeLogConfig>,
    app: RwLock<Option<AppHandle>>,
}

impl RuntimeLogger {
    pub fn new(store: Arc<Store>) -> Self {
        let config = store.runtime_log_config();
        Self {
            store,
            config: RwLock::new(config),
            app: RwLock::new(None),
        }
    }

    pub fn attach_app(&self, handle: AppHandle) {
        if let Ok(mut guard) = self.app.write() {
            *guard = Some(handle);
        }
    }

    pub fn config(&self) -> RuntimeLogConfig {
        self.config.read().map(|c| c.clone()).unwrap_or_default()
    }

    pub fn save_config(&self, next: RuntimeLogConfig) -> Result<RuntimeLogConfig, String> {
        let saved = self
            .store
            .save_runtime_log_config(&next)
            .map_err(|e| e.to_string())?;
        if let Ok(mut guard) = self.config.write() {
            *guard = saved.clone();
        }
        Ok(saved)
    }

    pub fn new_trace_id(prefix: &str) -> String {
        let short = Uuid::new_v4().simple().to_string();
        format!("{prefix}-{}", &short[..12])
    }

    pub fn record(&self, mut entry: NewRuntimeLog) -> Option<RuntimeLogEntry> {
        let cfg = self.config();
        if !cfg.should_record(&entry.category, &entry.level) {
            return None;
        }
        if entry.trace_id.trim().is_empty() {
            entry.trace_id = Self::new_trace_id(&entry.category);
        }
        if !cfg.capture_payloads {
            entry.input_text = None;
            entry.output_text = None;
        } else {
            entry.input_text = entry
                .input_text
                .map(|text| redact_and_truncate(&text, cfg.max_body_bytes));
            entry.output_text = entry
                .output_text
                .map(|text| redact_and_truncate(&text, cfg.max_body_bytes));
        }
        entry.error_message = entry
            .error_message
            .map(|text| redact_and_truncate(&text, 4096));
        entry.summary = redact_and_truncate(&entry.summary, 512);

        if entry.level == "error" || entry.status == "error" {
            if entry.http_status.is_none() {
                if let Some(msg) = entry.error_message.as_deref() {
                    entry.http_status = extract_http_status(msg);
                }
            }
            if entry.error_analysis.is_none() {
                let msg = entry.error_message.as_deref().unwrap_or(&entry.summary);
                let analysis = analyze_error_ex(
                    &entry.category,
                    &entry.action,
                    entry.http_status,
                    Some(entry.duration_ms),
                    msg,
                    entry.input_text.as_deref(),
                    entry.output_text.as_deref(),
                );
                if entry.error_code.is_none() {
                    entry.error_code = Some(analysis.code.clone());
                }
                entry.error_analysis = Some(analysis);
            }
        }

        let stored = match self.store.insert_runtime_log(&entry, cfg.max_entries) {
            Ok(row) => row,
            Err(error) => {
                eprintln!("runtime log insert failed: {error}");
                return None;
            }
        };

        if let Ok(guard) = self.app.read() {
            if let Some(handle) = guard.as_ref() {
                let _ = handle.emit(RUNTIME_LOG_EVENT, stored.to_summary());
            }
        }
        Some(stored)
    }

    pub fn span(
        self: &Arc<Self>,
        trace_id: impl Into<String>,
        category: impl Into<String>,
        action: impl Into<String>,
    ) -> LogSpan {
        LogSpan {
            logger: Arc::clone(self),
            started: Instant::now(),
            entry: NewRuntimeLog {
                trace_id: trace_id.into(),
                category: category.into(),
                level: "info".into(),
                action: action.into(),
                status: "ok".into(),
                ..Default::default()
            },
        }
    }
}

pub struct LogSpan {
    logger: Arc<RuntimeLogger>,
    started: Instant,
    entry: NewRuntimeLog,
}

impl LogSpan {
    pub fn chat(mut self, chat_id: impl Into<String>) -> Self {
        let id = chat_id.into();
        if !id.is_empty() {
            self.entry.chat_id = Some(id);
        }
        self
    }

    pub fn card(mut self, card_id: impl Into<String>) -> Self {
        let id = card_id.into();
        if !id.is_empty() {
            self.entry.card_id = Some(id);
        }
        self
    }

    pub fn message(mut self, message_id: Option<i64>) -> Self {
        self.entry.message_id = message_id;
        self
    }

    pub fn model(mut self, model: impl Into<String>) -> Self {
        let m = model.into();
        if !m.is_empty() {
            self.entry.model = Some(m);
        }
        self
    }

    pub fn input(mut self, input: impl Into<String>) -> Self {
        let text = input.into();
        if !text.is_empty() {
            self.entry.input_text = Some(text);
        }
        self
    }

    pub fn meta(mut self, meta: serde_json::Value) -> Self {
        if let Ok(s) = serde_json::to_string(&meta) {
            self.entry.meta_json = Some(s);
        }
        self
    }

    pub fn metrics(
        mut self,
        ttft_ms: Option<i64>,
        tokens_in: Option<i64>,
        tokens_out: Option<i64>,
    ) -> Self {
        self.entry.ttft_ms = ttft_ms.filter(|&v| v > 0);
        self.entry.tokens_in = tokens_in.filter(|&v| v > 0);
        self.entry.tokens_out = tokens_out.filter(|&v| v > 0);
        self
    }

    pub fn finish_ok(
        mut self,
        summary: impl Into<String>,
        output: Option<String>,
    ) -> Option<RuntimeLogEntry> {
        self.entry.duration_ms = self.started.elapsed().as_millis() as i64;
        self.entry.level = "info".into();
        self.entry.status = "ok".into();
        self.entry.summary = summary.into();
        self.entry.output_text = output.filter(|s| !s.is_empty());
        self.logger.record(self.entry)
    }

    pub fn finish_warn(
        mut self,
        summary: impl Into<String>,
        output: Option<String>,
    ) -> Option<RuntimeLogEntry> {
        self.entry.duration_ms = self.started.elapsed().as_millis() as i64;
        self.entry.level = "warn".into();
        self.entry.status = "cancelled".into();
        self.entry.summary = summary.into();
        self.entry.output_text = output.filter(|s| !s.is_empty());
        self.logger.record(self.entry)
    }

    pub fn finish_err(
        mut self,
        summary: impl Into<String>,
        error: impl Into<String>,
        output: Option<String>,
    ) -> Option<RuntimeLogEntry> {
        let err = error.into();
        let lower = err.to_ascii_lowercase();
        let is_cancel = lower.contains("取消") || lower.contains("cancel");
        self.entry.duration_ms = self.started.elapsed().as_millis() as i64;
        self.entry.level = if is_cancel { "warn" } else { "error" }.into();
        self.entry.status = if is_cancel { "cancelled" } else { "error" }.into();
        self.entry.summary = summary.into();
        self.entry.error_message = Some(err);
        self.entry.output_text = output.filter(|s| !s.is_empty());
        self.logger.record(self.entry)
    }
}

/// 将 PromptMessage 列表格式化为易读的日志输入文本（带角色与估算长度）。
pub fn format_prompt_messages(messages: &[PromptMessage]) -> String {
    let mut out = String::new();
    for (idx, msg) in messages.iter().enumerate() {
        out.push_str(&format!(
            "[#{} {} | {} chars]\n{}\n\n",
            idx + 1,
            msg.role,
            msg.content.chars().count(),
            msg.content
        ));
    }
    out
}

#[tauri::command]
pub fn get_log_config(state: State<'_, AppState>) -> Result<RuntimeLogConfig, String> {
    Ok(state.logger.config())
}

#[tauri::command]
pub fn save_log_config(
    config: RuntimeLogConfig,
    state: State<'_, AppState>,
) -> Result<RuntimeLogConfig, String> {
    state.logger.save_config(config)
}

#[tauri::command]
pub fn query_runtime_logs(
    query: Option<RuntimeLogQuery>,
    state: State<'_, AppState>,
) -> Result<RuntimeLogPage, String> {
    state
        .store
        .query_runtime_logs(&query.unwrap_or_default())
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub fn get_runtime_log_detail(
    id: i64,
    state: State<'_, AppState>,
) -> Result<Option<RuntimeLogEntry>, String> {
    state
        .store
        .get_runtime_log_detail(id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub fn get_trace_logs(
    trace_id: String,
    state: State<'_, AppState>,
) -> Result<Vec<RuntimeLogEntry>, String> {
    state
        .store
        .get_trace_logs(&trace_id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub fn clear_runtime_logs(
    category: Option<String>,
    state: State<'_, AppState>,
) -> Result<usize, String> {
    state
        .store
        .clear_runtime_logs(category.as_deref())
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub fn export_runtime_logs(
    path: String,
    query: Option<RuntimeLogQuery>,
    state: State<'_, AppState>,
) -> Result<usize, String> {
    let content = state
        .store
        .export_runtime_logs_jsonl(&query.unwrap_or_default())
        .map_err(|e| e.to_string())?;
    let bytes = content.len();
    std::fs::write(&path, content).map_err(|e| format!("写入日志文件失败：{e}"))?;
    Ok(bytes)
}

#[derive(Debug, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FrontendLogPayload {
    pub category: Option<String>,
    pub level: Option<String>,
    pub action: String,
    pub summary: String,
    pub duration_ms: Option<i64>,
    pub input_text: Option<String>,
    pub output_text: Option<String>,
    pub error_message: Option<String>,
    pub trace_id: Option<String>,
    pub chat_id: Option<String>,
}

#[tauri::command]
pub fn report_frontend_log(
    payload: FrontendLogPayload,
    state: State<'_, AppState>,
) -> Result<(), String> {
    let level = payload.level.unwrap_or_else(|| "info".into());
    let category = payload.category.unwrap_or_else(|| "ipc".into());
    let status = if level == "error" { "error" } else { "ok" };
    state.logger.record(NewRuntimeLog {
        trace_id: payload
            .trace_id
            .unwrap_or_else(|| RuntimeLogger::new_trace_id(&category)),
        category,
        level,
        action: payload.action,
        status: status.into(),
        summary: payload.summary,
        chat_id: payload.chat_id,
        duration_ms: payload.duration_ms.unwrap_or(0),
        input_text: payload.input_text,
        output_text: payload.output_text,
        error_message: payload.error_message,
        ..Default::default()
    });
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn runtime_logger_respects_category_switches_and_redacts() {
        let dir = tempfile::tempdir().unwrap();
        let store = Arc::new(Store::open(dir.path()).unwrap());
        let logger = Arc::new(RuntimeLogger::new(store.clone()));

        // 默认 dice 开启
        let ok = logger
            .span("t-1", "dice", "dice.check")
            .input("1d100<=50")
            .finish_ok("侦查 42/50 成功", Some("成功".into()));
        assert!(ok.is_some());

        // 关闭 dice 后不再记录
        let mut cfg = logger.config();
        cfg.categories.insert("dice".into(), false);
        logger.save_config(cfg).unwrap();
        let skipped = logger
            .span("t-2", "dice", "dice.check")
            .finish_ok("不应落盘", None);
        assert!(skipped.is_none());

        // ipc 虽默认关闭正常调用，但报错必须记录
        let ipc_err = logger
            .span("t-3", "ipc", "ipc.test_profile")
            .input("Authorization: Bearer sk-supersecret1234567890")
            .finish_err("测试连通失败", "HTTP 401 Unauthorized", None);
        let entry = ipc_err.expect("ipc error should always be logged");
        assert_eq!(entry.error_code.as_deref(), Some("AUTH_ERROR"));
        assert!(!entry
            .input_text
            .as_deref()
            .unwrap_or("")
            .contains("supersecret"));
    }
}
