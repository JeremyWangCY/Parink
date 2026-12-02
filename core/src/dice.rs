//! 通用掷骰与单次检定：`1d100` 之类的表达式、属性值 + 难度换成功等级，供候选行动与 `<check>` 内联用。
//! 对齐 Android 原版 Kotlin 的完整骰子规则（表、日志、命令解析）在 `acu_dice.rs`。

use rand::Rng;
use serde::{Deserialize, Serialize};

use crate::{CoreError, Result};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiceRoll {
    pub expression: String,
    pub total: i64,
    pub rolls: Vec<i64>,
    pub kept: Vec<i64>,
    pub modifier: i64,
}

/// Supports `NdM`, optional `khN` / `klN` / `dhN` / `dlN`, and a single `+K` or `-K` modifier.
pub fn roll(expression: &str) -> Result<DiceRoll> {
    let cleaned: String = expression
        .chars()
        .filter(|character| !character.is_whitespace())
        .collect::<String>()
        .to_lowercase();
    let (dice, modifier) = split_modifier(&cleaned);
    let (count, rest) = split_count(dice)?;
    let (sides, keep) = split_sides(rest)?;
    if count == 0 || count > 100 {
        return Err(CoreError::Invalid("骰子数量必须在 1–100 之间".into()));
    }
    if !(2..=1000).contains(&sides) {
        return Err(CoreError::Invalid("骰面必须在 2–1000 之间".into()));
    }
    let mut rng = rand::thread_rng();
    let rolls: Vec<i64> = (0..count).map(|_| rng.gen_range(1..=sides)).collect();
    let kept = match keep {
        None => rolls.clone(),
        Some((KeepMode::High, amount)) => {
            let mut sorted = rolls.clone();
            sorted.sort_unstable_by(|left, right| right.cmp(left));
            sorted.into_iter().take(amount).collect()
        }
        Some((KeepMode::Low, amount)) => {
            let mut sorted = rolls.clone();
            sorted.sort_unstable();
            sorted.into_iter().take(amount).collect()
        }
        Some((KeepMode::DropHigh, amount)) => {
            let mut sorted = rolls.clone();
            sorted.sort_unstable_by(|left, right| right.cmp(left));
            sorted.into_iter().skip(amount).collect()
        }
        Some((KeepMode::DropLow, amount)) => {
            let mut sorted = rolls.clone();
            sorted.sort_unstable();
            sorted.into_iter().skip(amount).collect()
        }
    };
    let total = kept.iter().sum::<i64>() + modifier;
    Ok(DiceRoll {
        expression: cleaned,
        total,
        rolls,
        kept,
        modifier,
    })
}

fn split_modifier(value: &str) -> (&str, i64) {
    let bytes = value.as_bytes();
    for index in (1..bytes.len()).rev() {
        if bytes[index] == b'+' || bytes[index] == b'-' {
            if let Ok(modifier) = value[index + 1..].parse::<i64>() {
                let sign = if bytes[index] == b'-' { -1 } else { 1 };
                return (&value[..index], sign * modifier);
            }
        }
    }
    (value, 0)
}

fn split_count(value: &str) -> Result<(usize, &str)> {
    match value.split_once('d') {
        Some((count, rest)) => {
            let count = if count.is_empty() {
                1
            } else {
                count
                    .parse::<usize>()
                    .map_err(|_| CoreError::Invalid("骰子表达式格式应为 NdM".into()))?
            };
            Ok((count, rest))
        }
        None => Err(CoreError::Invalid("骰子表达式需要 d".into())),
    }
}

#[derive(Clone, Copy)]
enum KeepMode {
    High,
    Low,
    DropHigh,
    DropLow,
}

fn split_sides(value: &str) -> Result<(i64, Option<(KeepMode, usize)>)> {
    let mut chars = value.char_indices();
    let mut end = value.len();
    for (index, character) in chars.by_ref() {
        if !character.is_ascii_digit() {
            end = index;
            break;
        }
    }
    let sides = value[..end]
        .parse::<i64>()
        .map_err(|_| CoreError::Invalid("骰面不是数字".into()))?;
    let rest = &value[end..];
    if rest.is_empty() {
        return Ok((sides, None));
    }
    let (mode, amount) = if let Some(amount) = rest.strip_prefix("kh") {
        (KeepMode::High, amount)
    } else if let Some(amount) = rest.strip_prefix("kl") {
        (KeepMode::Low, amount)
    } else if let Some(amount) = rest.strip_prefix("dh") {
        (KeepMode::DropHigh, amount)
    } else if let Some(amount) = rest.strip_prefix("dl") {
        (KeepMode::DropLow, amount)
    } else {
        return Err(CoreError::Invalid("只支持 kh/kl/dh/dl 修正".into()));
    };
    let amount = amount
        .parse::<usize>()
        .map_err(|_| CoreError::Invalid("保留/弃置数量无效".into()))?;
    Ok((sides, Some((mode, amount))))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CheckResult {
    pub expression: String,
    pub total: i64,
    pub rolls: Vec<i64>,
    pub kept: Vec<i64>,
    pub modifier: i64,
    pub dc: i64,
    pub success: bool,
    pub margin: i64,
    pub mode: String,
    pub candidates: Vec<DiceRoll>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OpposedResult {
    pub left: CheckResult,
    pub right: CheckResult,
    pub winner: String,
    pub margin: i64,
}

/// Roll a d20-style check. `advantage` / `disadvantage` rolls twice and keeps
/// the higher/subjectively lower total; any other mode rolls once.
pub fn check(expression: &str, dc: i64, mode: &str) -> Result<CheckResult> {
    let mode = mode.to_ascii_lowercase();
    let count = if mode == "advantage" || mode == "disadvantage" {
        2
    } else {
        1
    };
    let candidates = (0..count)
        .map(|_| roll(expression))
        .collect::<Result<Vec<_>>>()?;
    let chosen = if mode == "advantage" {
        candidates.iter().max_by_key(|item| item.total).unwrap()
    } else if mode == "disadvantage" {
        candidates.iter().min_by_key(|item| item.total).unwrap()
    } else {
        &candidates[0]
    };
    Ok(CheckResult {
        expression: chosen.expression.clone(),
        total: chosen.total,
        rolls: chosen.rolls.clone(),
        kept: chosen.kept.clone(),
        modifier: chosen.modifier,
        dc,
        success: chosen.total >= dc,
        margin: chosen.total - dc,
        mode: if count == 2 { mode } else { "normal".into() },
        candidates,
    })
}

pub fn opposed(left: &str, right: &str, dc: i64, mode: &str) -> Result<OpposedResult> {
    let left = check(left, dc, mode)?;
    let right = check(right, dc, mode)?;
    let margin = left.total - right.total;
    Ok(OpposedResult {
        winner: if margin > 0 {
            "left".into()
        } else if margin < 0 {
            "right".into()
        } else {
            "tie".into()
        },
        left,
        right,
        margin,
    })
}

// ---------------------------------------------------------------------------
// COC 检定：1d100，小点大成功 / 大点大失败；难度是门槛，不是骰点修正。
// 口径对齐 Kotlin `CheckRoller.kt` / `DiceCommands.kt`。
// ---------------------------------------------------------------------------

/// 检定成败档位。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum Tier {
    CriticalSuccess,
    Success,
    Failure,
    CriticalFailure,
}

impl Tier {
    pub fn label(&self) -> &'static str {
        match self {
            Tier::CriticalSuccess => "大成功",
            Tier::Success => "成功",
            Tier::Failure => "失败",
            Tier::CriticalFailure => "大失败",
        }
    }
}

/// 成功等级（按原始目标值分档，与本次难度要求无关）。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum Grade {
    Extreme,
    Hard,
    Regular,
}

impl Grade {
    pub fn label(&self) -> &'static str {
        match self {
            Grade::Extreme => "极难成功",
            Grade::Hard => "困难成功",
            Grade::Regular => "普通成功",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum DifficultyKind {
    Normal,
    Hard,
    Extreme,
}

fn difficulty_kind(raw: &str) -> DifficultyKind {
    match raw.trim().to_lowercase().as_str() {
        "困难" | "hard" => DifficultyKind::Hard,
        "极难" | "极限" | "extreme" | "very hard" => DifficultyKind::Extreme,
        _ => DifficultyKind::Normal,
    }
}

impl DifficultyKind {
    fn label(&self) -> &'static str {
        match self {
            DifficultyKind::Normal => "普通",
            DifficultyKind::Hard => "困难",
            DifficultyKind::Extreme => "极难",
        }
    }

    fn divisor(&self) -> i64 {
        match self {
            DifficultyKind::Normal => 1,
            DifficultyKind::Hard => 2,
            DifficultyKind::Extreme => 5,
        }
    }
}

/// 这次动作要求掷到多少以内：普通 ≤ target，困难 ≤ target/2，极难 ≤ target/5；下限 1。
pub fn difficulty_threshold(target: i64, difficulty: &str) -> i64 {
    (target / difficulty_kind(difficulty).divisor()).max(1)
}

/// 成功等级：total ≤ target/5 极难，≤ target/2 困难，≤ target 普通；失败返回 None。
pub fn grade_of(total: i64, target: i64) -> Option<Grade> {
    if total <= target / 5 {
        Some(Grade::Extreme)
    } else if total <= target / 2 {
        Some(Grade::Hard)
    } else if total <= target {
        Some(Grade::Regular)
    } else {
        None
    }
}

/// 档位判定：自然 1–5 大成功，96–100 大失败；否则 `roll + modifier ≤ 门槛` 为成功。
pub fn tier_of(roll: i64, modifier: i64, target: i64, difficulty: &str) -> Tier {
    let total = roll + modifier;
    if roll <= 5 {
        Tier::CriticalSuccess
    } else if roll >= 96 {
        Tier::CriticalFailure
    } else if total <= difficulty_threshold(target, difficulty) {
        Tier::Success
    } else {
        Tier::Failure
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CheckOutcome {
    pub roll: i64,
    pub modifier: i64,
    pub target: i64,
    pub threshold: i64,
    pub tier: Tier,
    pub grade: Option<Grade>,
    pub text: String,
}

/// 清掉属性名里的括号 / 换行，避免顶掉识别边界（对齐 CheckRoller.safe）。
fn safe_label(raw: &str) -> String {
    raw.chars()
        .map(|character| match character {
            '（' | '(' | '）' | ')' | '\r' | '\n' => ' ',
            other => other,
        })
        .collect::<String>()
        .trim()
        .to_owned()
}

/// 一次性产出 COC 检定结果与 Kotlin 同款中文文本。
pub fn check_outcome(
    attribute: &str,
    roll: i64,
    modifier: i64,
    target: i64,
    difficulty: &str,
) -> Result<CheckOutcome> {
    let kind = difficulty_kind(difficulty);
    let threshold = (target / kind.divisor()).max(1);
    let tier = tier_of(roll, modifier, target, difficulty);
    let total = roll + modifier;
    let grade = if tier == Tier::Success {
        grade_of(total, target)
    } else {
        None
    };
    let modifier_text = match modifier {
        modifier if modifier > 0 => format!("+{modifier}"),
        modifier if modifier < 0 => format!("{modifier}"),
        _ => String::new(),
    };
    let outcome = match grade {
        Some(grade) => grade.label().to_owned(),
        None => tier.label().to_owned(),
    };
    let attribute_label = safe_label(attribute);
    let body = if attribute_label.is_empty() {
        format!("d100={roll}{modifier_text}")
    } else {
        format!("{attribute_label} d100={roll}{modifier_text}")
    };
    let text = format!(
        "（检定：{body} / {} ≤{threshold} → {outcome}）",
        kind.label(),
    );
    Ok(CheckOutcome {
        roll,
        modifier,
        target,
        threshold,
        tier,
        grade,
        text,
    })
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiceStat {
    pub expression: String,
    pub count: usize,
    pub average: f64,
    pub high: i64,
    pub low: i64,
}

pub fn stats(values: &[(String, i64)]) -> Vec<DiceStat> {
    let mut groups: std::collections::BTreeMap<String, Vec<i64>> =
        std::collections::BTreeMap::new();
    for (expression, total) in values {
        groups.entry(expression.clone()).or_default().push(*total);
    }
    groups
        .into_iter()
        .map(|(expression, values)| {
            let count = values.len();
            let sum = values.iter().sum::<i64>();
            DiceStat {
                expression,
                count,
                average: if count == 0 {
                    0.0
                } else {
                    sum as f64 / count as f64
                },
                high: values.iter().copied().max().unwrap_or_default(),
                low: values.iter().copied().min().unwrap_or_default(),
            }
        })
        .collect()
}
#[cfg(test)]
mod tests {
    use super::{check, check_outcome, difficulty_threshold, grade_of, roll, tier_of, Grade, Tier};

    #[test]
    fn rolls_and_drops_lowest() {
        let result = roll("4d6dl1+2").unwrap();
        assert_eq!(result.rolls.len(), 4);
        assert_eq!(result.kept.len(), 3);
        assert_eq!(result.total, result.kept.iter().sum::<i64>() + 2);
    }

    #[test]
    fn checks_with_advantage_and_reports_margin() {
        let result = check("1d20", 10, "advantage").unwrap();
        assert_eq!(result.candidates.len(), 2);
        assert_eq!(result.margin, result.total - 10);
        assert_eq!(result.success, result.total >= 10);
    }

    #[test]
    fn critical_success_on_natural_1_to_5() {
        assert_eq!(tier_of(1, 0, 75, "normal"), Tier::CriticalSuccess);
        assert_eq!(tier_of(5, 0, 75, "normal"), Tier::CriticalSuccess);
        let outcome = check_outcome("侦查", 1, 0, 75, "normal").unwrap();
        assert_eq!(outcome.tier, Tier::CriticalSuccess);
        assert!(outcome.grade.is_none());
        assert!(outcome.text.ends_with("大成功）"));
    }

    #[test]
    fn critical_failure_on_natural_96_to_100() {
        assert_eq!(tier_of(96, 0, 75, "normal"), Tier::CriticalFailure);
        assert_eq!(tier_of(100, 0, 75, "normal"), Tier::CriticalFailure);
        let outcome = check_outcome("侦查", 100, 0, 75, "normal").unwrap();
        assert_eq!(outcome.tier, Tier::CriticalFailure);
        assert!(outcome.text.ends_with("大失败）"));
    }

    #[test]
    fn grades_by_original_target() {
        let target = 75;
        assert_eq!(grade_of(15, target), Some(Grade::Extreme));
        assert_eq!(grade_of(37, target), Some(Grade::Hard));
        assert_eq!(grade_of(75, target), Some(Grade::Regular));
        assert_eq!(grade_of(76, target), None);

        let extreme = check_outcome("侦查", 15, 0, target, "normal").unwrap();
        assert_eq!(extreme.grade, Some(Grade::Extreme));
        assert!(extreme.text.contains("极难成功"));
        let hard = check_outcome("侦查", 37, 0, target, "normal").unwrap();
        assert_eq!(hard.grade, Some(Grade::Hard));
        assert!(hard.text.contains("困难成功"));
        let regular = check_outcome("侦查", 75, 0, target, "normal").unwrap();
        assert_eq!(regular.grade, Some(Grade::Regular));
        assert!(regular.text.contains("普通成功"));
        let failure = check_outcome("侦查", 76, 0, target, "normal").unwrap();
        assert_eq!(failure.tier, Tier::Failure);
        assert!(failure.grade.is_none());
        assert!(failure.text.ends_with("失败）"));
    }

    #[test]
    fn difficulty_thresholds_floor_divide_target() {
        assert_eq!(difficulty_threshold(75, "normal"), 75);
        assert_eq!(difficulty_threshold(75, "普通"), 75);
        assert_eq!(difficulty_threshold(75, "hard"), 37);
        assert_eq!(difficulty_threshold(75, "困难"), 37);
        assert_eq!(difficulty_threshold(75, "extreme"), 15);
        assert_eq!(difficulty_threshold(75, "极难"), 15);
        // 极难门槛下限 1。
        assert_eq!(difficulty_threshold(3, "extreme"), 1);
    }

    #[test]
    fn outcome_text_cleans_label_and_formats_modifier() {
        let outcome = check_outcome("幸运（d10\n运气）", 40, -2, 70, "hard").unwrap();
        assert!(outcome.text.contains("d100=40-2"));
        assert!(outcome.text.contains("困难 ≤35"));
        assert!(outcome.text.contains("幸运 d10 运气"));
        assert!(!outcome.text.contains("（d10"));
    }

    #[test]
    fn modifier_moves_total_against_threshold() {
        // 困难门槛 70/2=35；30+5=35 刚好困难成功，40-2=38 失败。
        let ok = check_outcome("敏捷", 30, 5, 70, "hard").unwrap();
        assert_eq!(ok.tier, Tier::Success);
        assert_eq!(ok.grade, Some(Grade::Hard));
        assert!(ok.text.contains("d100=30+5"));
        let bad = check_outcome("敏捷", 40, -2, 70, "hard").unwrap();
        assert_eq!(bad.tier, Tier::Failure);
        assert!(bad.grade.is_none());
        assert!(bad.text.contains("d100=40-2"));
    }

    #[test]
    fn empty_attribute_text_has_no_stray_space() {
        let outcome = check_outcome("", 47, 0, 50, "hard").unwrap();
        assert!(outcome.text.starts_with("（检定：d100="));
        assert!(!outcome.text.contains("： d100"));
        assert_eq!(outcome.text, "（检定：d100=47 / 困难 ≤25 → 失败）");
    }
}
