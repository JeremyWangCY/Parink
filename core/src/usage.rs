//! 用量统计（对齐 Kotlin `Meter.kt` 的 input/cached/output/millis/firstToken/tools/cost）。
//!
//! 结构定义放在这里作为跨层契约：core 产出 `Usage`，tauri 侧记录成 `UsageRecord`
//! 并落 `usage_log` 表，前端用量面板消费 `UsageSummary`。

use serde::{Deserialize, Serialize};

/// 单次模型响应里 usage 字段解出的原始计数（协议无关）。
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Usage {
    #[serde(default)]
    pub input: u64,
    #[serde(default)]
    pub cached: u64,
    #[serde(default)]
    pub output: u64,
}

impl Usage {
    pub fn is_zero(&self) -> bool {
        self.input == 0 && self.cached == 0 && self.output == 0
    }

    /// 估算成本（百万 token 计价），供用量面板参考。
    pub fn cost(&self, input_per_mtok: f64, output_per_mtok: f64) -> f64 {
        let billable_input = self.input.saturating_sub(self.cached) as f64;
        (billable_input / 1_000_000.0) * input_per_mtok
            + (self.output as f64 / 1_000_000.0) * output_per_mtok
    }
}

/// 一个阶段的调用记录（正文/构思/评审/填表/插图…）。
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct UsageRecord {
    pub at: i64,
    pub chat_id: String,
    pub stage: String,
    pub model: String,
    pub input_tokens: u64,
    pub cached_tokens: u64,
    pub output_tokens: u64,
    pub millis: u64,
    pub first_token_millis: u64,
    pub tool_calls: u64,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct UsageTotals {
    pub input_tokens: u64,
    pub cached_tokens: u64,
    pub output_tokens: u64,
    pub calls: u64,
    pub millis: u64,
    pub tool_calls: u64,
}

impl UsageTotals {
    pub fn add(&mut self, record: &UsageRecord) {
        self.input_tokens += record.input_tokens;
        self.cached_tokens += record.cached_tokens;
        self.output_tokens += record.output_tokens;
        self.calls += 1;
        self.millis += record.millis;
        self.tool_calls += record.tool_calls;
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct UsageSummary {
    pub rounds: Vec<UsageRecord>,
    pub totals: UsageTotals,
}

impl UsageSummary {
    pub fn from_rounds(rounds: Vec<UsageRecord>) -> Self {
        let mut totals = UsageTotals::default();
        for record in &rounds {
            totals.add(record);
        }
        Self { rounds, totals }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn totals_accumulate_rounds() {
        let rounds = vec![
            UsageRecord {
                stage: "write".into(),
                input_tokens: 1200,
                cached_tokens: 300,
                output_tokens: 400,
                millis: 5200,
                first_token_millis: 800,
                tool_calls: 2,
                ..Default::default()
            },
            UsageRecord {
                stage: "review".into(),
                input_tokens: 900,
                output_tokens: 120,
                millis: 1500,
                ..Default::default()
            },
        ];
        let summary = UsageSummary::from_rounds(rounds);
        assert_eq!(summary.totals.input_tokens, 2100);
        assert_eq!(summary.totals.output_tokens, 520);
        assert_eq!(summary.totals.calls, 2);
        assert_eq!(summary.totals.millis, 6700);
        assert_eq!(summary.totals.tool_calls, 2);
    }

    #[test]
    fn cost_ignores_cached_input() {
        let usage = Usage {
            input: 1_000_000,
            cached: 400_000,
            output: 100_000,
        };
        let cost = usage.cost(3.0, 15.0);
        assert!(
            (cost - (0.6 * 3.0 + 0.1 * 15.0)).abs() < 1e-9,
            "cost={cost}"
        );
        assert!(Usage::default().is_zero());
    }
}
