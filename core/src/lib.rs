pub mod acu_dice;
pub mod agent_budget;
pub mod backup;
pub mod book_edits;
pub mod booktools;
pub mod card;
pub mod card_file;
pub mod card_frames;
pub mod cardsetup;
pub mod dice;
pub mod ejs;
pub mod imagegen;
pub mod keyvault;
pub mod llm;
pub mod macros;
pub mod memory;
pub mod model;
pub mod mvu;
pub mod novel;
pub mod plugin_manifest;
pub mod preset;
pub mod prompt;
pub mod regex_scripts;
pub mod retrieval;
pub mod review;
pub mod runtime_log;
pub mod sheets;
pub mod state_bundle;
pub mod store;
pub mod story;
pub mod threads;
pub mod toolbudget;
pub mod usage;
pub mod worldbook;
pub mod worldbooks;
pub mod writing;

pub use cardsetup::{CardSettings, StageModels, StageSkills};
pub use model::*;
pub use store::Store;
pub use usage::{
    estimate_cost_usd, price_for_model, ModelPrice, StageTotals, Usage, UsageRecord, UsageSummary,
    UsageTotals,
};

#[derive(Debug, thiserror::Error)]
pub enum CoreError {
    #[error("数据库错误：{0}")]
    Database(#[from] rusqlite::Error),
    #[error("JSON 错误：{0}")]
    Json(#[from] serde_json::Error),
    #[error("网络错误：{0}")]
    Http(#[from] reqwest::Error),
    #[error("IO 错误：{0}")]
    Io(#[from] std::io::Error),
    #[error("压缩包错误：{0}")]
    Zip(#[from] zip::result::ZipError),
    #[error("生成已取消")]
    Cancelled,
    #[error("{0}")]
    Invalid(String),
}

impl serde::Serialize for CoreError {
    fn serialize<S>(&self, serializer: S) -> std::result::Result<S::Ok, S::Error>
    where
        S: serde::Serializer,
    {
        serializer.serialize_str(&self.to_string())
    }
}

pub type Result<T> = std::result::Result<T, CoreError>;

/// 当前 UTC 毫秒时间戳，供核心层与宿主层统一复用。
pub fn now_millis() -> i64 {
    chrono::Utc::now().timestamp_millis()
}

pub(crate) fn now() -> i64 {
    now_millis()
}

/// 基于 `ring::digest::SHA256` 计算小写十六进制摘要。
pub fn sha256_hex(bytes: &[u8]) -> String {
    use std::fmt::Write as _;
    let digest = ring::digest::digest(&ring::digest::SHA256, bytes);
    let mut out = String::with_capacity(digest.as_ref().len() * 2);
    for byte in digest.as_ref() {
        let _ = write!(out, "{byte:02x}");
    }
    out
}

/// 确保 `rustls` 已安装 `ring` 加密后端（配合 `reqwest` 的 `rustls-no-provider` 使用）。
pub fn ensure_rustls_provider() {
    static ONCE: std::sync::Once = std::sync::Once::new();
    ONCE.call_once(|| {
        let _ = rustls::crypto::ring::default_provider().install_default();
    });
}
