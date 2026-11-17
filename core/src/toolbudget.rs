//! 工具调用预算（对齐 Kotlin `chat/Agent.kt` 的三层计数与开放判定）。
//!
//! 三层计数各自独立：
//! - 一般工具（非查书）受 [`ToolBudget::max_calls`] 管；
//! - 查书工具单独受 [`ToolBudget::book_calls`] 管，不占一般额度；
//! - 本地查资料工具（记录表、变量、历史）合计受 [`ToolBudget::local_calls`] 管；
//!   联网搜索、抓取网页、骰子、插件工具不计本地额度。
//!
//! 构思与正文各新建一个 [`ToolBudget`] 实例，计数器互不影响；额度用尽不算失败，
//! 只是不再向模型开放对应工具，超额调用回灌 [`LOCAL_SPENT`] 文案。

/// 一般工具累计上限（对齐 Kotlin `Agent.MAX_CALLS = 24`）。
pub const MAX_CALLS: u64 = 24;
/// 查书工具安全阀（对齐 Kotlin `Agent.BOOK_CALLS = 64`）。
pub const BOOK_CALLS: u64 = 64;
/// 联网/插件这类不计本地额度工具的安全阀（对齐 Kotlin `Agent.SAFETY_CALLS = 64`）。
pub const SAFETY_CALLS: u64 = 64;
/// 构思/正文本地查资料合计上限（对齐 Kotlin `Agent.LOCAL_CALLS = 20`）。
pub const LOCAL_CALLS: u64 = 20;
/// 评审/填表/总结等辅助阶段本地查资料上限（对齐 Kotlin `STAGE_LOCAL_CALLS = 8`）。
pub const STAGE_LOCAL_CALLS: u64 = 8;
/// 本地查询次数用完时回灌给模型的文案（对齐 Kotlin `Agent.LOCAL_SPENT`，中文照抄）。
pub const LOCAL_SPENT: &str = "本地查询次数已用完，直接用已有资料继续。";

/// 工具类别标记（对齐 Kotlin `Tool.book` / `Tool.local`）。
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct ToolFlags {
    /// 查世界书/记录表工具：走 [`BOOK_CALLS`] 单独计数，不占一般额度与本地额度。
    pub book: bool,
    /// 本地查资料工具（变量、历史等）：合计受本地额度管；联网、骰子、插件为 false。
    pub local: bool,
}

impl ToolFlags {
    /// 查书工具（`list_book` / `read_entries` / `search_book`）。
    pub const fn book() -> Self {
        Self {
            book: true,
            local: false,
        }
    }

    /// 本地资料工具（`read_variables` / `recall_history`）。
    pub const fn local() -> Self {
        Self {
            book: false,
            local: true,
        }
    }

    /// 联网 / 骰子 / 插件等不计本地额度的工具。
    pub const fn other() -> Self {
        Self {
            book: false,
            local: false,
        }
    }
}

/// 一次 agent 运行的工具预算与计数；构思、正文、评审各持一份独立实例，互不共用。
#[derive(Debug, Clone)]
pub struct ToolBudget {
    /// 一般工具（非查书）累计上限。
    pub max_calls: u64,
    /// 查书工具累计上限。
    pub book_calls: u64,
    /// 本地工具合计上限；`None` 表示不单独限（对齐 Kotlin `localCalls: Int? = null`）。
    pub local_calls: Option<u64>,
    /// 一般工具已调用次数（Kotlin `calls`）。
    pub calls: u64,
    /// 查书已调用次数（Kotlin `reads`）。
    pub reads: u64,
    /// 本地工具已调用次数（Kotlin `locals`）。
    pub locals: u64,
}

impl ToolBudget {
    pub fn new(max_calls: u64, book_calls: u64, local_calls: Option<u64>) -> Self {
        Self {
            max_calls,
            book_calls,
            local_calls,
            calls: 0,
            reads: 0,
            locals: 0,
        }
    }

    /// 正文阶段预算：一般安全阀 [`SAFETY_CALLS`]，本地 [`LOCAL_CALLS`]
    /// （对齐 Kotlin `WRITE_CALLS` / `WRITE_LOCAL_CALLS`）。
    pub fn write() -> Self {
        Self::new(SAFETY_CALLS, BOOK_CALLS, Some(LOCAL_CALLS))
    }

    /// 构思阶段预算：与正文同上限，但独立实例，计数互不影响
    /// （对齐 Kotlin `PLAN_CALLS` / `PLAN_LOCAL_CALLS`）。
    pub fn plan() -> Self {
        Self::new(SAFETY_CALLS, BOOK_CALLS, Some(LOCAL_CALLS))
    }

    /// 评审/结算阶段预算：一般额度 0（只放查书/本地只读工具），本地 [`STAGE_LOCAL_CALLS`]。
    pub fn stage() -> Self {
        Self::new(0, BOOK_CALLS, Some(STAGE_LOCAL_CALLS))
    }

    /// 一般额度是否还有余地：查书看 [`reads`](Self::reads)，其余看 [`calls`](Self::calls)。
    pub fn general_open(&self, flags: ToolFlags) -> bool {
        if flags.book {
            self.reads < self.book_calls
        } else {
            self.calls < self.max_calls
        }
    }

    /// 本地额度是否还有余地；`local_calls` 为 `None` 时不单独限，恒为 true。
    pub fn local_open(&self, flags: ToolFlags) -> bool {
        !flags.local
            || match self.local_calls {
                Some(limit) => self.locals < limit,
                None => true,
            }
    }

    /// 对齐 Kotlin `Agent.open(tool)`：该工具本轮是否还开放给模型。
    ///
    /// `(if book { reads < book_calls } else { calls < max_calls }) && (!local || localCalls == null || locals < localCalls)`
    pub fn open(&self, flags: ToolFlags) -> bool {
        self.general_open(flags) && self.local_open(flags)
    }

    /// 同一批内超额的本地工具不执行：本地额度用尽时为 true，调用方回灌 [`LOCAL_SPENT`]，
    /// 不计失败、不记账（对齐 Kotlin `Agent.kt` 101 行的提前返回）。
    pub fn local_blocked(&self, flags: ToolFlags) -> bool {
        flags.local
            && match self.local_calls {
                Some(limit) => self.locals >= limit,
                None => false,
            }
    }

    /// 记账：查书记 `reads`，其余记 `calls`；本地工具另记 `locals`（对齐 Kotlin 102-103 行）。
    pub fn record(&mut self, flags: ToolFlags) {
        if flags.book {
            self.reads += 1;
        } else {
            self.calls += 1;
        }
        if flags.local {
            self.locals += 1;
        }
    }

    /// 过滤出本轮开放给模型的工具（纯函数，对齐 Kotlin `tools.filter(::open)`）。
    pub fn open_tools<'a, T>(
        &self,
        tools: &'a [T],
        flags_of: impl Fn(&T) -> ToolFlags,
    ) -> Vec<&'a T> {
        tools
            .iter()
            .filter(|tool| self.open(flags_of(tool)))
            .collect()
    }

    /// 本地额度是否已用尽（供循环决定附带哪条上限提示）。
    pub fn local_exhausted(&self) -> bool {
        match self.local_calls {
            Some(limit) => self.locals >= limit,
            None => false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn local_tool_rejected_on_twenty_first_call_returns_spent_text() {
        // 正文路径（ToolBudget::write）：第 21 次本地调用回灌 LOCAL_SPENT。
        let mut budget = ToolBudget::write();
        for _ in 0..LOCAL_CALLS {
            assert!(budget.open(ToolFlags::local()));
            budget.record(ToolFlags::local());
        }
        // 第 21 次：本地额度用尽，不执行、回灌 LOCAL_SPENT，不算失败。
        assert_eq!(budget.locals, LOCAL_CALLS);
        assert!(!budget.open(ToolFlags::local()));
        assert!(budget.local_blocked(ToolFlags::local()));
        assert_eq!(LOCAL_SPENT, "本地查询次数已用完，直接用已有资料继续。");
    }

    #[test]
    fn plan_path_caps_local_at_twenty_and_returns_spent_text() {
        // 构思路径独立实例：同样 20 次上限，第 21 次不执行、回灌 LOCAL_SPENT。
        let mut plan = ToolBudget::plan();
        for _ in 0..LOCAL_CALLS {
            assert!(plan.open(ToolFlags::local()));
            assert!(!plan.local_blocked(ToolFlags::local()));
            plan.record(ToolFlags::local());
        }
        assert_eq!(plan.locals, LOCAL_CALLS);
        assert!(!plan.open(ToolFlags::local()));
        assert!(plan.local_blocked(ToolFlags::local()));
        assert_eq!(LOCAL_SPENT, "本地查询次数已用完，直接用已有资料继续。");
        // 联网等 other 工具不占本地额度，仍开放。
        assert!(plan.open(ToolFlags::other()));
    }

    #[test]
    fn web_dice_plugin_calls_do_not_count_toward_local_quota() {
        let mut budget = ToolBudget::write();
        for _ in 0..30 {
            assert!(budget.open(ToolFlags::other()));
            budget.record(ToolFlags::other());
        }
        assert_eq!(budget.locals, 0);
        // 本地工具仍按本地额度判断，不受一般工具调用次数影响。
        assert!(budget.open(ToolFlags::local()));
    }

    #[test]
    fn plan_and_write_budgets_are_independent_instances() {
        let mut write = ToolBudget::write();
        let mut plan = ToolBudget::plan();
        for _ in 0..LOCAL_CALLS {
            write.record(ToolFlags::local());
        }
        assert!(write.local_exhausted());
        assert!(!write.open(ToolFlags::local()));
        // 构思计数器独立：正文用尽不影响构思的本地额度。
        assert!(!plan.local_exhausted());
        assert!(plan.open(ToolFlags::local()));
        plan.record(ToolFlags::local());
        assert_eq!(plan.locals, 1);
        assert_eq!(write.locals, LOCAL_CALLS);
    }

    #[test]
    fn book_tool_uses_book_quota_not_local_or_general_quota() {
        let mut budget = ToolBudget::write();
        for _ in 0..(BOOK_CALLS - 1) {
            assert!(budget.open(ToolFlags::book()));
            budget.record(ToolFlags::book());
        }
        assert_eq!(budget.reads, BOOK_CALLS - 1);
        assert_eq!(budget.calls, 0);
        assert_eq!(budget.locals, 0);
        // 一般额度与本地额度都没被查书占用。
        assert!(budget.open(ToolFlags::other()));
        assert!(budget.open(ToolFlags::local()));
    }

    #[test]
    fn exhausted_local_tools_filtered_out_of_offer_while_web_plugin_remain() {
        struct T {
            name: &'static str,
            flags: ToolFlags,
        }
        let tools = vec![
            T {
                name: "read_variables",
                flags: ToolFlags::local(),
            },
            T {
                name: "recall_history",
                flags: ToolFlags::local(),
            },
            T {
                name: "web_search",
                flags: ToolFlags::other(),
            },
            T {
                name: "fetch_url",
                flags: ToolFlags::other(),
            },
            T {
                name: "plugin_x",
                flags: ToolFlags::other(),
            },
            T {
                name: "list_book",
                flags: ToolFlags::book(),
            },
        ];
        let mut budget = ToolBudget::write();
        for _ in 0..LOCAL_CALLS {
            budget.record(ToolFlags::local());
        }
        let offered: Vec<&str> = budget
            .open_tools(&tools, |tool| tool.flags)
            .iter()
            .map(|tool| tool.name)
            .collect();
        assert!(!offered.contains(&"read_variables"));
        assert!(!offered.contains(&"recall_history"));
        assert!(offered.contains(&"web_search"));
        assert!(offered.contains(&"fetch_url"));
        assert!(offered.contains(&"plugin_x"));
        assert!(offered.contains(&"list_book"));
    }

    #[test]
    fn local_quota_none_means_no_local_limit() {
        // 一般额度给足，避免撞上一般安全阀；只验证本地额度为 None 时不单独限。
        let mut budget = ToolBudget::new(100, BOOK_CALLS, None);
        for _ in 0..30 {
            assert!(budget.open(ToolFlags::local()));
            budget.record(ToolFlags::local());
        }
        assert_eq!(budget.locals, 30);
        assert!(!budget.local_blocked(ToolFlags::local()));
        assert!(!budget.local_exhausted());
    }
}
