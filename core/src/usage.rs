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

/// 模型单价（每百万 tokens 美元），对齐 Kotlin `Pricing.kt`。
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ModelPrice {
    pub input: f64,
    pub cached: f64,
    pub output: f64,
}

const PRICING_TABLE: &[(&str, ModelPrice)] = &[
    (
        "deepseek-reasoner",
        ModelPrice {
            input: 0.55,
            cached: 0.14,
            output: 2.19,
        },
    ),
    (
        "deepseek",
        ModelPrice {
            input: 0.27,
            cached: 0.07,
            output: 1.10,
        },
    ),
    (
        "claude-opus",
        ModelPrice {
            input: 15.0,
            cached: 1.5,
            output: 75.0,
        },
    ),
    (
        "claude-sonnet",
        ModelPrice {
            input: 3.0,
            cached: 0.3,
            output: 15.0,
        },
    ),
    (
        "claude-haiku",
        ModelPrice {
            input: 1.0,
            cached: 0.1,
            output: 5.0,
        },
    ),
    (
        "gpt-4o-mini",
        ModelPrice {
            input: 0.15,
            cached: 0.075,
            output: 0.6,
        },
    ),
    (
        "gpt-4o",
        ModelPrice {
            input: 2.5,
            cached: 1.25,
            output: 10.0,
        },
    ),
    (
        "gpt-4.1-mini",
        ModelPrice {
            input: 0.4,
            cached: 0.1,
            output: 1.6,
        },
    ),
    (
        "gpt-4.1",
        ModelPrice {
            input: 2.0,
            cached: 0.5,
            output: 8.0,
        },
    ),
    (
        "gemini-2.5-flash",
        ModelPrice {
            input: 0.3,
            cached: 0.075,
            output: 2.5,
        },
    ),
    (
        "gemini-2.5-pro",
        ModelPrice {
            input: 1.25,
            cached: 0.31,
            output: 10.0,
        },
    ),
    (
        "glm",
        ModelPrice {
            input: 0.6,
            cached: 0.11,
            output: 2.2,
        },
    ),
    (
        "kimi",
        ModelPrice {
            input: 0.6,
            cached: 0.15,
            output: 2.5,
        },
    ),
    (
        "qwen",
        ModelPrice {
            input: 0.4,
            cached: 0.1,
            output: 1.2,
        },
    ),
];

/// 根据模型名前缀查找参考单价；自动去掉 `vendor/` 前缀，优先最长前缀匹配。
pub fn price_for_model(model: &str) -> Option<ModelPrice> {
    let bare = model
        .trim()
        .rsplit('/')
        .next()
        .unwrap_or("")
        .to_ascii_lowercase();
    if bare.is_empty() {
        return None;
    }
    PRICING_TABLE
        .iter()
        .filter(|(prefix, _)| bare.starts_with(prefix))
        .max_by_key(|(prefix, _)| prefix.len())
        .map(|(_, price)| *price)
}

/// 按 Kotlin `Pricing.kt` 估算单次调用费用（美元）：未命中模型返回 `None`。
pub fn estimate_cost_usd(model: &str, input: u64, cached: u64, output: u64) -> Option<f64> {
    let price = price_for_model(model)?;
    let fresh_input = input.saturating_sub(cached) as f64;
    let usd = (fresh_input * price.input
        + (cached as f64) * price.cached
        + (output as f64) * price.output)
        / 1_000_000.0;
    Some(usd)
}

/// 一个阶段的调用记录（正文/构思/评审/填表/插图…）。
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[cfg_attr(any(test, feature = "ts-bindings"), derive(ts_rs::TS))]
#[cfg_attr(any(test, feature = "ts-bindings"), ts(export))]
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
    #[serde(default)]
    pub cost_usd: Option<f64>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[cfg_attr(any(test, feature = "ts-bindings"), derive(ts_rs::TS))]
#[cfg_attr(any(test, feature = "ts-bindings"), ts(export))]
#[serde(rename_all = "camelCase", default)]
pub struct UsageTotals {
    pub input_tokens: u64,
    pub cached_tokens: u64,
    pub output_tokens: u64,
    pub calls: u64,
    pub millis: u64,
    pub tool_calls: u64,
    #[serde(default)]
    pub first_token_millis: u64,
    #[serde(default)]
    pub cache_hit_pct: u64,
    #[serde(default)]
    pub estimated_cost_usd: f64,
}

impl UsageTotals {
    pub fn add(&mut self, record: &UsageRecord) {
        self.input_tokens += record.input_tokens;
        self.cached_tokens += record.cached_tokens;
        self.output_tokens += record.output_tokens;
        self.calls += 1;
        self.millis += record.millis;
        self.tool_calls += record.tool_calls;
        if let Some(cost) = record.cost_usd.or_else(|| {
            estimate_cost_usd(
                &record.model,
                record.input_tokens,
                record.cached_tokens,
                record.output_tokens,
            )
        }) {
            self.estimated_cost_usd += cost;
        }
        self.cache_hit_pct = self
            .cached_tokens
            .saturating_mul(100)
            .checked_div(self.input_tokens)
            .unwrap_or(0)
            .min(100);
    }
}

/// 分阶段用量聚合（对齐 Kotlin `RoundStats.kt` 阶段耗时条与分阶段明细）。
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[cfg_attr(any(test, feature = "ts-bindings"), derive(ts_rs::TS))]
#[cfg_attr(any(test, feature = "ts-bindings"), ts(export))]
#[serde(rename_all = "camelCase", default)]
pub struct StageTotals {
    pub stage: String,
    pub calls: u64,
    pub input_tokens: u64,
    pub cached_tokens: u64,
    pub output_tokens: u64,
    pub millis: u64,
    pub first_token_millis: u64,
    pub tool_calls: u64,
    pub cost_usd: f64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[cfg_attr(any(test, feature = "ts-bindings"), derive(ts_rs::TS))]
#[cfg_attr(any(test, feature = "ts-bindings"), ts(export))]
#[serde(rename_all = "camelCase", default)]
pub struct UsageSummary {
    pub rounds: Vec<UsageRecord>,
    pub totals: UsageTotals,
    #[serde(default)]
    pub by_stage: Vec<StageTotals>,
}

impl UsageSummary {
    pub fn from_rounds(mut rounds: Vec<UsageRecord>) -> Self {
        let mut totals = UsageTotals::default();
        let mut first_token_sum = 0u64;
        let mut first_token_count = 0u64;
        let mut stages: Vec<StageTotals> = Vec::new();
        for record in &mut rounds {
            if record.cost_usd.is_none() {
                record.cost_usd = estimate_cost_usd(
                    &record.model,
                    record.input_tokens,
                    record.cached_tokens,
                    record.output_tokens,
                );
            }
            totals.add(record);
            if record.first_token_millis > 0 {
                first_token_sum += record.first_token_millis;
                first_token_count += 1;
            }
            let stage_name = if record.stage.trim().is_empty() {
                "other".to_owned()
            } else {
                record.stage.clone()
            };
            let entry =
                if let Some(existing) = stages.iter_mut().find(|item| item.stage == stage_name) {
                    existing
                } else {
                    stages.push(StageTotals {
                        stage: stage_name,
                        ..Default::default()
                    });
                    stages.last_mut().expect("pushed")
                };
            entry.calls += 1;
            entry.input_tokens += record.input_tokens;
            entry.cached_tokens += record.cached_tokens;
            entry.output_tokens += record.output_tokens;
            entry.millis += record.millis;
            if entry.first_token_millis == 0 && record.first_token_millis > 0 {
                entry.first_token_millis = record.first_token_millis;
            }
            entry.tool_calls += record.tool_calls;
            if let Some(cost) = record.cost_usd {
                entry.cost_usd += cost;
            }
        }
        totals.first_token_millis = first_token_sum.checked_div(first_token_count).unwrap_or(0);
        Self {
            rounds,
            totals,
            by_stage: stages,
        }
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

    #[test]
    fn pricing_matches_longest_prefix_and_strips_vendor() {
        let mini = price_for_model("openai/gpt-4o-mini-2024").expect("gpt-4o-mini price");
        assert!((mini.input - 0.15).abs() < 1e-9);
        assert!((mini.output - 0.6).abs() < 1e-9);

        let full = price_for_model("gpt-4o-latest").expect("gpt-4o price");
        assert!((full.input - 2.5).abs() < 1e-9);

        let r1 = price_for_model("deepseek/deepseek-reasoner").expect("reasoner price");
        assert!((r1.output - 2.19).abs() < 1e-9);

        let sonnet = price_for_model("claude-sonnet-4-5").expect("sonnet price");
        assert!((sonnet.cached - 0.3).abs() < 1e-9);

        assert!(price_for_model("local-unknown-llm").is_none());
    }

    #[test]
    fn summary_computes_cache_pct_first_token_cost_and_stages() {
        let summary = UsageSummary::from_rounds(vec![
            UsageRecord {
                stage: "write".into(),
                model: "deepseek-chat".into(),
                input_tokens: 1_000_000,
                cached_tokens: 500_000,
                output_tokens: 100_000,
                millis: 2400,
                first_token_millis: 600,
                tool_calls: 1,
                ..Default::default()
            },
            UsageRecord {
                stage: "review".into(),
                model: "gpt-4o-mini".into(),
                input_tokens: 1_000_000,
                cached_tokens: 0,
                output_tokens: 500_000,
                millis: 1200,
                first_token_millis: 300,
                ..Default::default()
            },
        ]);
        // 1_000_000*0.27/1M? No: (500k*0.27 + 500k*0.07 + 100k*1.10)/1M = 0.135 + 0.035 + 0.11 = 0.28
        // gpt-4o-mini: (1M*0.15 + 500k*0.6)/1M = 0.45
        assert!((summary.totals.estimated_cost_usd - 0.73).abs() < 1e-9);
        assert_eq!(summary.totals.cache_hit_pct, 25);
        assert_eq!(summary.totals.first_token_millis, 450);
        assert_eq!(summary.by_stage.len(), 2);
        assert_eq!(summary.by_stage[0].stage, "write");
        assert!((summary.by_stage[0].cost_usd - 0.28).abs() < 1e-9);
        assert_eq!(summary.by_stage[1].stage, "review");
        assert!((summary.by_stage[1].cost_usd - 0.45).abs() < 1e-9);
    }
}
