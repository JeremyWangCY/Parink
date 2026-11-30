use std::time::Instant;

use parink_core::model::{CharacterCard, Message, ModelConfig, PromptMessage};
use parink_core::review;
use parink_core::toolbudget::ToolBudget;
use parink_core::usage::Usage;
use parink_core::writing;
use tokio_util::sync::CancellationToken;

use super::stringify;

pub(crate) fn select_review_plan<'a>(
    plan_clean: Option<&'a str>,
    request_plan: Option<&'a str>,
) -> Option<&'a str> {
    plan_clean
        .filter(|value| !value.trim().is_empty())
        .or_else(|| request_plan.filter(|value| !value.trim().is_empty()))
}

pub(crate) struct ReviewRun {
    pub(crate) outcome: review::Outcome,
    pub(crate) usage: Usage,
    pub(crate) first_token_millis: u64,
}

pub(crate) async fn auto_review(
    card: &CharacterCard,
    raw: &str,
    history: &[Message],
    plan: Option<&str>,
    rules: &str,
    skills: &[writing::Skill],
    config: &ModelConfig,
) -> Result<ReviewRun, String> {
    // 评审阶段预算实例（对齐 Kotlin STAGE_LOCAL_CALLS）；评审仍是单轮流式，未接工具循环。
    let _stage_budget = ToolBudget::stage();
    let previous = history
        .iter()
        .rev()
        .take(6)
        .map(|message| {
            let role = match message.role.as_str() {
                "user" => "玩家",
                "opening" => "开场白",
                _ => "角色",
            };
            format!("【{role}】\n{}", message.content)
        })
        .collect::<Vec<_>>()
        .into_iter()
        .rev()
        .collect::<Vec<_>>()
        .join("\n\n");
    let prompt = review::task(
        &crate::extras::card_context(card),
        &previous,
        plan,
        Some(rules),
        raw,
        skills,
    );
    let messages = vec![
        PromptMessage::system(review::SYSTEM.to_owned()),
        PromptMessage::user(prompt),
    ];
    let started = Instant::now();
    let mut first_token_at: Option<Instant> = None;
    let stream_outcome = parink_core::llm::stream_with_tools(
        config,
        &messages,
        &[],
        CancellationToken::new(),
        |delta| {
            if first_token_at.is_none() && !delta.is_empty() {
                first_token_at = Some(Instant::now());
            }
        },
    )
    .await
    .map_err(stringify)?;
    if stream_outcome.text.is_empty() {
        return Err("模型没有返回正文".into());
    }
    let first_token_millis = first_token_at
        .map(|at| at.duration_since(started).as_millis() as u64)
        .unwrap_or(0);
    let verdict = review::parse(&stream_outcome.text).map_err(stringify)?;
    let (text, applied) = review::apply(raw, &verdict.fixes);
    Ok(ReviewRun {
        outcome: review::Outcome {
            text,
            original: raw.to_owned(),
            verdict: Some(verdict),
            applied,
        },
        usage: stream_outcome.usage,
        first_token_millis,
    })
}
