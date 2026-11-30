//! Agent 工具分类、调用预算与工具调用去重策略（纯领域逻辑，供宿主与测试复用）。

use serde_json::Value;

pub use crate::toolbudget::{
    ToolBudget, ToolFlags, BOOK_CALLS, LOCAL_CALLS, LOCAL_SPENT, MAX_CALLS, SAFETY_CALLS,
    STAGE_LOCAL_CALLS,
};

/// 工具种类：内置联网 / 本地骰子 / 外部插件 / 原生查书 / 原生本地资料。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ToolKind {
    WebSearch,
    FetchUrl,
    RollDice,
    Plugin {
        plugin_id: String,
        tool_name: String,
    },
    ListBook,
    ReadEntries,
    SearchBook,
    ReadVariables,
    ReadTable,
    RecallHistory,
    ThreadOpen,
    ThreadClose,
    ReadSkill,
}

impl ToolKind {
    /// 带有副作用或随机性的工具不得走同参数去重缓存。
    pub fn bypasses_dedup_cache(&self) -> bool {
        matches!(self, Self::ThreadOpen | Self::ThreadClose | Self::RollDice)
    }
}

/// 判定该工具调用是否跳过“同参去重”缓存。
pub fn bypasses_dedup_cache(kind: Option<&ToolKind>) -> bool {
    kind.is_some_and(ToolKind::bypasses_dedup_cache)
}

/// 生成工具去重缓存键。
pub fn dedup_cache_key(name: &str, arguments: &Value) -> String {
    format!("{name}|{arguments}")
}
