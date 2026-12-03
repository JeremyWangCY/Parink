//! AcuDice 引擎与宿主接口（对齐 Kotlin `Dice.kt` / `DiceStats.kt` / `DiceTables.kt` /
//! `DiceBook.kt` / `DiceCommands.kt` / `DiceLog.kt` / `DiceService.kt` / `DiceWire.kt` / `DiceCalls.kt`）。
//!
//! 保留现有 `core::dice` 模块不动，让旧的 `<check>` 内联标签与单测继续工作；
//! 新模块承载完整的公式求值、记录表优先 + MVU 变量补充的属性书、检定建议、
//! 行动选项、会话级 Pending 注记以及 `AcuDice.*` 线协议调度。

use std::collections::{BTreeMap, HashSet, VecDeque};
use std::sync::{Mutex, OnceLock};

use indexmap::{IndexMap, IndexSet};
use rand::Rng;
use serde_json::{json, Map, Value};

use crate::sheets::{Row, Schema, Sheet, TableData, ROW_ID};
use crate::{CoreError, Result};

pub const VERSION: &str = "1.3.0";
pub const MAX_DICE: usize = 200;
pub const MAX_SIDES: i32 = 1000;
pub const DEFAULT_LIMIT: usize = 20;

const MAX_TEXT: usize = 120;
const LIMIT: i64 = 1_000_000_000;
const FUDGE: i32 = -1;
const LOG_PER_CHAT_LIMIT: usize = 100;
const LOG_MAX_TOTAL: usize = 400;
const MAX_PROMPT_NOTES: usize = 6;

pub const MVU_GROUP: &str = "角色";
pub const HERO_WORDS: &[&str] = &["主角", "玩家", "角色信息", "user", "<user>"];
pub const NPC_WORDS: &[&str] = &[
    "重要角色表",
    "重要人物表",
    "npc",
    "人物",
    "角色",
    "伙伴",
    "队友",
];
pub const ATTRIBUTE_WORDS: &[&str] = &["属性"];
pub const NAME_WORDS: &[&str] = &["姓名", "名称"];
pub const CHECK_TABLE: &str = "检定建议";
pub const OPTION_TABLE: &str = "选项";
pub const INTERACTION_WORDS: &[&str] = &["交互"];
pub const OPTION_LIMIT: usize = 80;

// ---------------------------------------------------------------------------
// 1. Dice: 核心掷骰 / 检定 / 对抗
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Roll {
    pub total: i32,
    pub formula: String,
    pub breakdown: String,
    pub dice: Vec<i32>,
    pub kept: Vec<i32>,
    pub sides: Vec<i32>,
    pub tags: Vec<String>,
}

impl Roll {
    /// 只掷了一个 d20 时是它的点数，否则 None。
    pub fn natural(&self) -> Option<i32> {
        if self.dice.len() == 1 && self.sides.len() == 1 && self.sides[0] == 20 {
            Some(self.dice[0])
        } else {
            None
        }
    }

    /// 只掷了一个 d100 时是它的点数；COC 的大成功 / 大失败看这个。
    pub fn natural100(&self) -> Option<i32> {
        if self.dice.len() == 1 && self.sides.len() == 1 && self.sides[0] == 100 {
            Some(self.dice[0])
        } else {
            None
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Check {
    pub success: bool,
    pub die: i32,
    pub total: i32,
    pub target: i32,
    pub margin: i32,
    pub critical_success: bool,
    pub critical_failure: bool,
    pub rating: String,
    pub outcome_id: String,
    pub rule: String,
    pub dice_type: String,
    pub attribute: Option<String>,
    pub message: String,
    pub roll: Roll,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Side {
    pub name: Option<String>,
    pub attribute: Option<String>,
    pub target: i32,
    pub check: Check,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Contest {
    pub left: Side,
    pub right: Side,
    pub winner: Option<String>,
    pub winner_side: String,
    pub tie_rule: String,
    pub message: String,
}

pub fn roll(formula: &str) -> Result<Roll> {
    let mut rng = rand::thread_rng();
    roll_with(formula, &mut rng)
}

pub fn roll_with<R: Rng + ?Sized>(formula: &str, rng: &mut R) -> Result<Roll> {
    let text = formula.trim();
    if text.is_empty() {
        return Err(CoreError::Invalid("骰子表达式是空的".into()));
    }
    if text.chars().count() > MAX_TEXT {
        return Err(CoreError::Invalid(format!(
            "表达式太长（最多 {MAX_TEXT} 个字符）"
        )));
    }
    let mut parser = Parser::new(text, rng);
    let eval = parser.parse()?;
    Ok(Roll {
        total: eval.value as i32,
        formula: text.to_owned(),
        breakdown: format!("{text} = {}", eval.value),
        dice: parser.dice,
        kept: parser.kept,
        sides: parser.sides,
        tags: Vec::new(),
    })
}

#[derive(Debug, Clone, Default)]
pub struct CheckParams<'a> {
    pub dice_type: &'a str,
    pub target: i32,
    pub modifier: i32,
    pub criteria: Option<&'a str>,
    pub rule: Option<&'a str>,
    pub attribute: Option<&'a str>,
}

pub fn check(params: CheckParams<'_>) -> Result<Check> {
    let mut rng = rand::thread_rng();
    check_with(params, &mut rng)
}

pub fn check_with<R: Rng + ?Sized>(params: CheckParams<'_>, rng: &mut R) -> Result<Check> {
    let dice_type = if params.dice_type.trim().is_empty() {
        "1d100"
    } else {
        params.dice_type.trim()
    };
    if !(-100_000..=100_000).contains(&params.target) {
        return Err(CoreError::Invalid(format!(
            "目标值不合理：{}",
            params.target
        )));
    }
    if !(-10_000..=10_000).contains(&params.modifier) {
        return Err(CoreError::Invalid(format!(
            "修正值不合理：{}",
            params.modifier
        )));
    }
    let compare = match params.criteria.map(str::trim).filter(|s| !s.is_empty()) {
        Some(raw) => criteria_of(raw)?,
        None => {
            let kind = params
                .rule
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(rule_of)
                .transpose()?;
            match kind {
                Some("dnd") => "gte",
                Some("coc") => "lte",
                None if dice_type.eq_ignore_ascii_case("1d20") => "gte",
                _ => "lte",
            }
        }
    };
    let kind = match params.rule.map(str::trim).filter(|s| !s.is_empty()) {
        Some(raw) => rule_of(raw)?,
        None => {
            if compare == "gte" {
                "dnd"
            } else {
                "coc"
            }
        }
    };
    let result = roll_with(dice_type, rng)?;
    let die = result.total;
    let total = die + params.modifier;
    let critical_success = if kind == "dnd" {
        result.natural() == Some(20)
    } else {
        result.natural100().is_some_and(|n| (1..=5).contains(&n))
    };
    let critical_failure = if kind == "dnd" {
        result.natural() == Some(1)
    } else {
        result.natural100().is_some_and(|n| n >= 96)
    };
    let success = if critical_success {
        true
    } else if critical_failure {
        false
    } else if compare == "gte" {
        total >= params.target
    } else {
        total <= params.target
    };
    let (outcome_id, rating) = if kind == "dnd" {
        if critical_success {
            ("critical", "大成功")
        } else if critical_failure {
            ("fumble", "大失败")
        } else if success {
            ("success", "成功")
        } else {
            ("failure", "失败")
        }
    } else if critical_success {
        ("critical", "大成功")
    } else if critical_failure {
        ("fumble", "大失败")
    } else if !success {
        ("failure", "失败")
    } else if total <= params.target / 5 {
        ("extreme", "极难成功")
    } else if total <= params.target / 2 {
        ("hard", "困难成功")
    } else {
        ("regular", "成功")
    };
    let margin = if compare == "gte" {
        total - params.target
    } else {
        params.target - total
    };
    let clean_attr = params
        .attribute
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_owned);
    let label = clean_attr
        .as_deref()
        .map(|attr| format!("{attr}："))
        .unwrap_or_default();
    let mod_text = if params.modifier == 0 {
        String::new()
    } else if params.modifier > 0 {
        format!("+{}", params.modifier)
    } else {
        format!("{}", params.modifier)
    };
    let sign = if compare == "gte" { "≥" } else { "≤" };
    let target_text = if kind == "dnd" && compare == "gte" {
        format!("DC {}", params.target)
    } else {
        format!("{}", params.target)
    };
    let message = format!("{label}{dice_type}={die}{mod_text} {sign} {target_text}，{rating}");
    Ok(Check {
        success,
        die,
        total,
        target: params.target,
        margin,
        critical_success,
        critical_failure,
        rating: rating.to_owned(),
        outcome_id: outcome_id.to_owned(),
        rule: kind.to_owned(),
        dice_type: dice_type.to_owned(),
        attribute: clean_attr,
        message,
        roll: result,
    })
}

pub fn contest(
    left: Check,
    right: Check,
    left_name: Option<&str>,
    right_name: Option<&str>,
    tie_rule: &str,
) -> Result<Contest> {
    let rule = tie_of(tie_rule)?;
    let left_clean = left_name
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_owned);
    let right_clean = right_name
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_owned);
    let left_label = left_clean.as_deref().unwrap_or("左方");
    let right_label = right_clean.as_deref().unwrap_or("右方");
    let ord = better(&left, &right);
    let winner_side = match ord.cmp(&0) {
        std::cmp::Ordering::Greater => "left",
        std::cmp::Ordering::Less => "right",
        std::cmp::Ordering::Equal => match rule {
            "initiator_lose" => "right",
            "tie" => "tie",
            _ => "left",
        },
    };
    let winner = match winner_side {
        "left" => Some(left_label.to_owned()),
        "right" => Some(right_label.to_owned()),
        _ => None,
    };
    let outcome = match winner.as_deref() {
        Some(who) => format!("{who} 胜出"),
        None => "平局".to_owned(),
    };
    let message = format!(
        "对抗检定：{left_label} {}={}（{}） vs {right_label} {}={}（{}）→ {outcome}",
        left.dice_type, left.die, left.rating, right.dice_type, right.die, right.rating
    );
    Ok(Contest {
        left: Side {
            name: left_clean,
            attribute: left.attribute.clone(),
            target: left.target,
            check: left,
        },
        right: Side {
            name: right_clean,
            attribute: right.attribute.clone(),
            target: right.target,
            check: right,
        },
        winner,
        winner_side: winner_side.to_owned(),
        tie_rule: rule.to_owned(),
        message,
    })
}

pub fn rank(check: &Check) -> i32 {
    match check.outcome_id.as_str() {
        "critical" => 4,
        "extreme" => 3,
        "hard" => 2,
        "regular" | "success" => 1,
        "failure" => 0,
        "fumble" => -1,
        _ => 0,
    }
}

fn better(a: &Check, b: &Check) -> i32 {
    if a.success != b.success {
        return if a.success { 1 } else { -1 };
    }
    let r = rank(a).cmp(&rank(b));
    if r != std::cmp::Ordering::Equal {
        return if r == std::cmp::Ordering::Greater {
            1
        } else {
            -1
        };
    }
    match a.margin.cmp(&b.margin) {
        std::cmp::Ordering::Greater => 1,
        std::cmp::Ordering::Less => -1,
        std::cmp::Ordering::Equal => 0,
    }
}

fn tie_of(rule: &str) -> Result<&'static str> {
    match rule.trim().to_lowercase().as_str() {
        "initiator_win" | "win" | "发起方胜" => Ok("initiator_win"),
        "initiator_lose" | "lose" | "发起方负" => Ok("initiator_lose"),
        "tie" | "draw" | "平局" => Ok("tie"),
        _ => Err(CoreError::Invalid(
            "平局规则只能是 initiator_win、initiator_lose 或 tie".into(),
        )),
    }
}

fn criteria_of(text: &str) -> Result<&'static str> {
    match text.trim().to_lowercase().as_str() {
        "lte" | "<=" | "≤" | "小于等于" => Ok("lte"),
        "gte" | ">=" | "≥" | "大于等于" => Ok("gte"),
        _ => Err(CoreError::Invalid(
            "successCriteria 只能是 lte 或 gte".into(),
        )),
    }
}

fn rule_of(text: &str) -> Result<&'static str> {
    match text.trim().to_lowercase().as_str() {
        "coc" => Ok("coc"),
        "dnd" => Ok("dnd"),
        _ => Err(CoreError::Invalid("rule 只能是 coc 或 dnd".into())),
    }
}

#[derive(Debug, Clone)]
struct Eval {
    value: i64,
    text: String,
}

struct Parser<'a, R: Rng + ?Sized> {
    chars: Vec<char>,
    at: usize,
    rng: &'a mut R,
    dice: Vec<i32>,
    kept: Vec<i32>,
    sides: Vec<i32>,
}

impl<'a, R: Rng + ?Sized> Parser<'a, R> {
    fn new(src: &str, rng: &'a mut R) -> Self {
        Self {
            chars: src.chars().collect(),
            at: 0,
            rng,
            dice: Vec::new(),
            kept: Vec::new(),
            sides: Vec::new(),
        }
    }

    fn parse(&mut self) -> Result<Eval> {
        let eval = self.expr()?;
        self.skip();
        if self.at < self.chars.len() {
            let tail: String = self.chars[self.at..].iter().take(8).collect();
            return Err(CoreError::Invalid(format!(
                "「{tail}」看不懂：表达式只能有数字、d、+ - * ( ) 和 kh/kl/dh/dl"
            )));
        }
        Ok(eval)
    }

    fn expr(&mut self) -> Result<Eval> {
        self.skip();
        let mut sign = 1i64;
        if let Some(lead @ ('-' | '+')) = self.peek() {
            self.at += 1;
            if lead == '-' {
                sign = -1;
            }
        }
        let mut items = vec![(sign, self.term()?)];
        loop {
            self.skip();
            let Some(c @ ('+' | '-')) = self.peek() else {
                break;
            };
            self.at += 1;
            let item_sign = if c == '-' { -1 } else { 1 };
            items.push((item_sign, self.term()?));
        }
        let mut total = 0i64;
        for (item_sign, item) in &items {
            total = total
                .checked_add(item_sign.saturating_mul(item.value))
                .ok_or_else(|| CoreError::Invalid("结果太大，掷不出来".into()))?;
        }
        Self::guard(total)?;
        let text = items
            .iter()
            .enumerate()
            .map(|(index, (item_sign, item))| {
                if index == 0 && *item_sign < 0 {
                    format!("-{}", item.text)
                } else if index == 0 {
                    item.text.clone()
                } else if *item_sign < 0 {
                    format!("- {}", item.text)
                } else {
                    format!("+ {}", item.text)
                }
            })
            .collect::<Vec<_>>()
            .join(" ");
        Ok(Eval { value: total, text })
    }

    fn term(&mut self) -> Result<Eval> {
        let mut items = vec![self.factor()?];
        loop {
            self.skip();
            if self.peek() != Some('*') {
                break;
            }
            self.at += 1;
            items.push(self.factor()?);
        }
        if items.len() == 1 {
            return Ok(items.into_iter().next().unwrap());
        }
        let mut total = 1i64;
        for item in &items {
            total = total
                .checked_mul(item.value)
                .ok_or_else(|| CoreError::Invalid("结果太大，掷不出来".into()))?;
            Self::guard(total)?;
        }
        let text = items
            .iter()
            .map(|item| {
                if item.value < 0 {
                    format!("({})", item.text)
                } else {
                    item.text.clone()
                }
            })
            .collect::<Vec<_>>()
            .join(" × ");
        Ok(Eval { value: total, text })
    }

    fn factor(&mut self) -> Result<Eval> {
        self.skip();
        let Some(c) = self.peek() else {
            return Err(CoreError::Invalid("表达式没写完".into()));
        };
        if c == '(' {
            self.at += 1;
            let inner = self.expr()?;
            self.skip();
            if self.peek() != Some(')') {
                return Err(CoreError::Invalid("括号没关上".into()));
            }
            self.at += 1;
            return Ok(Eval {
                value: inner.value,
                text: format!("({})", inner.text),
            });
        }
        if c.is_ascii_digit() || c == 'd' || c == 'D' {
            return self.dice_or_number();
        }
        Err(CoreError::Invalid(format!("「{c}」不能出现在这里")))
    }

    fn dice_or_number(&mut self) -> Result<Eval> {
        let start = self.at;
        let count_text = self.digits();
        let Some(mark) = self.peek() else {
            let Some(digits) = count_text else {
                return Err(CoreError::Invalid("表达式没写完".into()));
            };
            let value = digits
                .parse::<i64>()
                .map_err(|_| CoreError::Invalid("数字太大".into()))?;
            Self::guard(value)?;
            return Ok(Eval {
                value,
                text: digits,
            });
        };
        if mark != 'd' && mark != 'D' {
            let Some(digits) = count_text else {
                return Err(CoreError::Invalid(format!("「{mark}」不能出现在这里")));
            };
            let value = digits
                .parse::<i64>()
                .map_err(|_| CoreError::Invalid("数字太大".into()))?;
            Self::guard(value)?;
            return Ok(Eval {
                value,
                text: digits,
            });
        }
        self.at += 1; // consume 'd'
        let face = match self.peek() {
            Some('%') => {
                self.at += 1;
                100i32
            }
            Some('F') | Some('f') => {
                self.at += 1;
                FUDGE
            }
            None => {
                return Err(CoreError::Invalid(
                    "「d」后面要写骰子面数，例如 d6、d%".into(),
                ));
            }
            Some(_) => {
                let text = self.digits().ok_or_else(|| {
                    CoreError::Invalid("「d」后面要写骰子面数，例如 d6、d%".into())
                })?;
                text.parse::<i32>()
                    .map_err(|_| CoreError::Invalid("骰子面数太大".into()))?
            }
        };
        let token: String = self.chars[start..self.at].iter().collect();
        let count = match count_text {
            Some(ref s) => s
                .parse::<usize>()
                .map_err(|_| CoreError::Invalid("骰子个数太大".into()))?,
            None => 1usize,
        };
        if count < 1 {
            return Err(CoreError::Invalid("骰子个数至少 1 个".into()));
        }
        if count > MAX_DICE {
            return Err(CoreError::Invalid(format!("一次最多掷 {MAX_DICE} 个骰子")));
        }
        if face != FUDGE && !(1..=MAX_SIDES).contains(&face) {
            return Err(CoreError::Invalid(format!(
                "骰子面数要在 1 到 {MAX_SIDES} 之间"
            )));
        }
        let keep = self.keep_mode()?;
        if let Some((_, amount)) = keep {
            if amount < 1 || amount > count {
                return Err(CoreError::Invalid(format!(
                    "{token} 只有 {count} 个骰子，不能保留或丢弃 {amount} 个"
                )));
            }
        }
        let mut faces = Vec::with_capacity(count);
        for _ in 0..count {
            let val = if face == FUDGE {
                self.rng.gen_range(-1..=1)
            } else {
                self.rng.gen_range(1..=face)
            };
            faces.push(val);
        }
        self.dice.extend_from_slice(&faces);
        self.sides.extend(std::iter::repeat_n(
            if face == FUDGE { FUDGE } else { face },
            count,
        ));
        let used = match keep {
            None => faces.clone(),
            Some(("kh", amount)) => {
                let mut sorted = faces.clone();
                sorted.sort_by(|a, b| b.cmp(a));
                sorted.truncate(amount);
                sorted
            }
            Some(("kl", amount)) => {
                let mut sorted = faces.clone();
                sorted.sort();
                sorted.truncate(amount);
                sorted
            }
            Some(("dh", amount)) => {
                let mut sorted = faces.clone();
                sorted.sort();
                sorted.truncate(count - amount);
                sorted
            }
            Some(("dl", amount)) => {
                let mut sorted = faces.clone();
                sorted.sort_by(|a, b| b.cmp(a));
                sorted.truncate(count - amount);
                sorted
            }
            _ => faces.clone(),
        };
        self.kept.extend_from_slice(&used);
        let sum: i64 = used.iter().map(|&v| i64::from(v)).sum();
        Self::guard(sum)?;
        let join_ints = |xs: &[i32]| {
            xs.iter()
                .map(|v| v.to_string())
                .collect::<Vec<_>>()
                .join(", ")
        };
        let text = if used.len() == faces.len() {
            format!("{token}[{}]", join_ints(&faces))
        } else {
            format!("{token}[{}] 留[{}]", join_ints(&faces), join_ints(&used))
        };
        Ok(Eval { value: sum, text })
    }

    fn keep_mode(&mut self) -> Result<Option<(&'static str, usize)>> {
        if self.at + 1 >= self.chars.len() {
            return Ok(None);
        }
        let pair: String = self.chars[self.at..self.at + 2]
            .iter()
            .collect::<String>()
            .to_lowercase();
        let kind = match pair.as_str() {
            "kh" => "kh",
            "kl" => "kl",
            "dh" => "dh",
            "dl" => "dl",
            _ => return Ok(None),
        };
        self.at += 2;
        let Some(text) = self.digits() else {
            return Ok(Some((kind, 1)));
        };
        let amount = text
            .parse::<usize>()
            .map_err(|_| CoreError::Invalid("保留/丢弃个数太大".into()))?;
        Ok(Some((kind, amount)))
    }

    fn digits(&mut self) -> Option<String> {
        self.skip();
        let start = self.at;
        while self.at < self.chars.len() && self.chars[self.at].is_ascii_digit() {
            self.at += 1;
        }
        if self.at == start {
            None
        } else {
            Some(self.chars[start..self.at].iter().collect())
        }
    }

    fn skip(&mut self) {
        while self.at < self.chars.len() && self.chars[self.at].is_whitespace() {
            self.at += 1;
        }
    }

    fn peek(&self) -> Option<char> {
        self.chars.get(self.at).copied()
    }

    fn guard(value: i64) -> Result<()> {
        if !(-LIMIT..=LIMIT).contains(&value) {
            return Err(CoreError::Invalid("结果太大，掷不出来".into()));
        }
        Ok(())
    }
}

// ---------------------------------------------------------------------------
// 2. DiceStats: MVU stat_data 属性书
// ---------------------------------------------------------------------------

/// MVU 的 `[值, "说明"]` 取 值；数字、数字字符串转整数；其余不算属性值。
pub fn mvu_number(value: Option<&Value>) -> Option<i32> {
    let raw = value?;
    let item = match raw.as_array() {
        Some(arr) if arr.len() == 2 && arr[1].is_string() => &arr[0],
        _ => raw,
    };
    match item {
        Value::Number(num) => {
            if let Some(i) = num.as_i64() {
                i32::try_from(i).ok()
            } else if let Some(f) = num.as_f64() {
                if f.is_finite()
                    && f == f.floor()
                    && f >= f64::from(i32::MIN)
                    && f <= f64::from(i32::MAX)
                {
                    Some(f as i32)
                } else {
                    None
                }
            } else {
                None
            }
        }
        Value::String(s) => s.trim().parse::<i32>().ok(),
        _ => None,
    }
}

#[derive(Debug, Clone, Default)]
pub struct StatsBook {
    pub stats: Map<String, Value>,
}

impl StatsBook {
    pub fn from_stat(stat: Option<&Value>) -> Self {
        Self {
            stats: stat.and_then(Value::as_object).cloned().unwrap_or_default(),
        }
    }

    fn group(&self) -> Option<&Map<String, Value>> {
        self.stats.get(MVU_GROUP).and_then(Value::as_object)
    }

    fn has_numbers(value: &Value, depth: usize) -> bool {
        let Some(obj) = value.as_object() else {
            return false;
        };
        if depth > 3 {
            return false;
        }
        obj.iter().any(|(k, v)| {
            !k.starts_with('$')
                && (mvu_number(Some(v)).is_some() || Self::has_numbers(v, depth + 1))
        })
    }

    pub fn characters(&self) -> Vec<String> {
        if self.stats.is_empty() {
            return Vec::new();
        }
        if let Some(group) = self.group() {
            let named: Vec<String> = group
                .iter()
                .filter(|(k, v)| !k.starts_with('$') && mvu_number(Some(*v)).is_none())
                .map(|(k, _)| k.clone())
                .collect();
            if !named.is_empty() {
                return named;
            }
        }
        let top: Vec<String> = self
            .stats
            .iter()
            .filter(|(k, v)| {
                !k.starts_with('$') && k.as_str() != MVU_GROUP && Self::has_numbers(v, 0)
            })
            .map(|(k, _)| k.clone())
            .collect();
        if !top.is_empty() {
            top
        } else {
            vec![MVU_GROUP.to_owned()]
        }
    }

    pub fn attributes(&self, name: &str) -> IndexMap<String, i32> {
        fn walk(path: &str, value: &Value, out: &mut IndexMap<String, i32>) {
            if let Some(obj) = value.as_object() {
                for (key, child) in obj {
                    if key.starts_with('$') {
                        continue;
                    }
                    let next = if path.is_empty() {
                        key.clone()
                    } else {
                        format!("{path}.{key}")
                    };
                    walk(&next, child, out);
                }
            } else if let Some(num) = mvu_number(Some(value)) {
                out.insert(path.to_owned(), num);
            }
        }

        let clean = name.trim();
        let mut table = IndexMap::new();
        if clean.is_empty() || clean == MVU_GROUP {
            if let Some(group) = self.group() {
                for (k, v) in group {
                    if !k.starts_with('$') {
                        walk(k, v, &mut table);
                    }
                }
            }
            for (k, v) in &self.stats {
                if k != MVU_GROUP && !k.starts_with('$') && !v.is_object() {
                    walk(k, v, &mut table);
                }
            }
            return table;
        }
        let branch = self
            .group()
            .and_then(|g| g.get(clean))
            .and_then(Value::as_object)
            .or_else(|| self.stats.get(clean).and_then(Value::as_object));
        if let Some(branch) = branch {
            for (k, v) in branch {
                if !k.starts_with('$') {
                    walk(k, v, &mut table);
                }
            }
        }
        table
    }

    pub fn value(&self, name: &str, attribute: &str) -> Result<Option<i32>> {
        let attr = attribute
            .trim()
            .strip_prefix(&format!("{MVU_GROUP}."))
            .unwrap_or(attribute.trim())
            .trim();
        if attr.is_empty() {
            return Ok(None);
        }
        let clean = name.trim();
        let table = self.attributes(clean);
        let suffix = format!(".{attr}");
        if !clean.is_empty() && clean != MVU_GROUP {
            let full = format!("{clean}.{attr}");
            if let Some(&v) = table.get(&full) {
                return Ok(Some(v));
            }
            if let Some(&v) = table.get(attr) {
                return Ok(Some(v));
            }
            return Ok(table
                .iter()
                .find(|(k, _)| k.ends_with(&suffix))
                .map(|(_, &v)| v));
        }
        if let Some(&v) = table.get(attr) {
            return Ok(Some(v));
        }
        let candidates: Vec<(&str, i32)> = table
            .iter()
            .filter(|(k, _)| k.ends_with(&suffix))
            .map(|(k, &v)| (k.as_str(), v))
            .collect();
        if candidates.len() > 1 {
            let who = candidates
                .iter()
                .map(|(k, _)| k.strip_suffix(&suffix).unwrap_or(k))
                .collect::<Vec<_>>()
                .join("、");
            return Err(CoreError::Invalid(format!(
                "「{attr}」在多个角色上都有（{who}），请指定角色名"
            )));
        }
        Ok(candidates.first().map(|(_, v)| *v))
    }

    pub fn roster(&self) -> Vec<String> {
        let chars = self.characters();
        let with_attrs: Vec<String> = chars
            .iter()
            .filter(|c| !self.attributes(c).is_empty())
            .cloned()
            .collect();
        if with_attrs.is_empty() {
            chars
        } else {
            with_attrs
        }
    }
}

// ---------------------------------------------------------------------------
// 3. DiceTables: 记录表识别、属性读取、检定建议与行动选项
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CheckSuggestion {
    pub display: String,
    pub command: String,
}

impl CheckSuggestion {
    pub fn label(&self) -> String {
        let trimmed = self.display.trim();
        if trimmed.is_empty() {
            self.command.trim().to_owned()
        } else {
            trimmed.to_owned()
        }
    }

    pub fn fixed(&self) -> Option<&'static str> {
        fixed_outcome(&self.command)
    }

    pub fn caption(&self) -> String {
        self.command.trim().to_owned()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TableKind {
    Hero,
    Npc,
    Check,
    Option,
    Other,
}

impl TableKind {
    pub fn label(&self) -> &'static str {
        match self {
            TableKind::Hero => "主角表",
            TableKind::Npc => "NPC 表",
            TableKind::Check => "检定建议表",
            TableKind::Option => "选项表",
            TableKind::Other => "",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TableRead {
    pub name: String,
    pub label: String,
    pub kind: TableKind,
    pub name_column: Option<String>,
    pub attribute_columns: Vec<String>,
    pub rows: usize,
    pub reason: Option<String>,
}

#[derive(Debug, Clone, Default)]
pub struct SheetBook {
    pub roles: IndexMap<String, IndexMap<String, i32>>,
    pub reads: Vec<TableRead>,
    pub table_names: Vec<String>,
}

impl SheetBook {
    pub fn is_empty(&self) -> bool {
        self.roles.is_empty()
    }

    pub fn roster(&self) -> Vec<String> {
        self.roles.keys().cloned().collect()
    }

    pub fn attributes(&self, name: &str) -> IndexMap<String, i32> {
        self.roles.get(name.trim()).cloned().unwrap_or_default()
    }

    pub fn value(&self, name: &str, attribute: &str) -> Option<i32> {
        let attr = attribute
            .trim()
            .strip_prefix(&format!("{MVU_GROUP}."))
            .unwrap_or(attribute.trim())
            .trim();
        if attr.is_empty() {
            return None;
        }
        let clean = name.trim();
        let table = self.roles.get(clean)?;
        if !clean.is_empty() && clean != MVU_GROUP {
            if let Some(&v) = table.get(&format!("{clean}.{attr}")) {
                return Some(v);
            }
        }
        if let Some(&v) = table.get(attr) {
            return Some(v);
        }
        let suffix = format!(".{attr}");
        table
            .iter()
            .find(|(k, _)| k.ends_with(&suffix))
            .map(|(_, &v)| v)
    }

    pub fn describe(&self) -> String {
        let used: Vec<&TableRead> = self
            .reads
            .iter()
            .filter(|r| r.reason.is_none() && !r.attribute_columns.is_empty())
            .collect();
        if !used.is_empty() {
            return used
                .iter()
                .map(|r| {
                    format!(
                        "{}（{}，名称列 {}，属性列 {}，{} 行）",
                        r.name,
                        r.kind.label(),
                        r.name_column.as_deref().unwrap_or(""),
                        r.attribute_columns.join("、"),
                        r.rows
                    )
                })
                .collect::<Vec<_>>()
                .join("；");
        }
        let failed: Vec<&TableRead> = self.reads.iter().filter(|r| r.reason.is_some()).collect();
        if !failed.is_empty() {
            return format!(
                "没有读成：{}",
                failed
                    .iter()
                    .map(|r| format!(
                        "{}（{}，{}）",
                        r.name,
                        r.kind.label(),
                        r.reason.as_deref().unwrap_or("")
                    ))
                    .collect::<Vec<_>>()
                    .join("；")
            );
        }
        "没有认出主角表或 NPC 表".to_owned()
    }
}

pub fn sheet_names(sheet: &Sheet) -> Vec<String> {
    let mut out = Vec::new();
    if !sheet.name.trim().is_empty() {
        out.push(sheet.name.clone());
    }
    if let Ok(schema) = sheet.schema() {
        if !schema.label.trim().is_empty() && !out.contains(&schema.label) {
            out.push(schema.label);
        }
    }
    out
}

pub fn kind_of_names(names: &[String]) -> TableKind {
    let has = |word: &str| {
        let lw = word.to_lowercase();
        names.iter().any(|n| n.to_lowercase().contains(&lw))
    };
    if has(CHECK_TABLE) {
        TableKind::Check
    } else if has(OPTION_TABLE) {
        TableKind::Option
    } else if HERO_WORDS.iter().any(|w| has(w)) {
        TableKind::Hero
    } else if NPC_WORDS.iter().any(|w| has(w)) {
        TableKind::Npc
    } else {
        TableKind::Other
    }
}

pub fn kind_of_sheet(sheet: &Sheet) -> TableKind {
    kind_of_names(&sheet_names(sheet))
}

pub fn parse_attributes(text: &str) -> IndexMap<String, i32> {
    let mut out = IndexMap::new();
    if text.trim().is_empty() {
        return out;
    }
    let trim_chars: &[char] = &['"', '\'', '「', '」', '*', '-', '·', ' '];
    for part in text.split([';', '；', ',', '，', '、', '\n', '\r']) {
        let item = part.trim();
        if item.is_empty() {
            continue;
        }
        let Some(cut) = item.find([':', '：']) else {
            continue;
        };
        if cut == 0 {
            continue;
        }
        let name = item[..cut].trim().trim_matches(trim_chars).trim();
        if name.is_empty() {
            continue;
        }
        let Ok(value) = item[cut + item[cut..].chars().next().unwrap().len_utf8()..]
            .trim()
            .parse::<i32>()
        else {
            continue;
        };
        out.entry(name.to_owned()).or_insert(value);
    }
    out
}

fn sheet_rows<'a>(schema: &Schema, sheet: &Sheet, data: &'a TableData) -> &'a [Row] {
    static EMPTY: Vec<Row> = Vec::new();
    data.get(&schema.table)
        .or_else(|| data.get(&sheet.name))
        .map(Vec::as_slice)
        .unwrap_or(&EMPTY)
}

pub fn sheet_book(sheets: &[Sheet], data: &TableData) -> SheetBook {
    if sheets.is_empty() {
        return SheetBook::default();
    }
    let mut reads = Vec::new();
    let mut roles: IndexMap<String, IndexMap<String, i32>> = IndexMap::new();
    let mut ordered: Vec<(usize, &Sheet, TableKind)> = sheets
        .iter()
        .enumerate()
        .map(|(i, s)| (i, s, kind_of_sheet(s)))
        .collect();
    ordered.sort_by_key(|(i, _, kind)| (if *kind == TableKind::Hero { 0usize } else { 1 }, *i));

    for (_, sheet, kind) in ordered {
        if kind != TableKind::Hero && kind != TableKind::Npc {
            continue;
        }
        let Ok(schema) = sheet.schema() else {
            reads.push(TableRead {
                name: sheet.name.clone(),
                label: sheet.name.clone(),
                kind,
                name_column: None,
                attribute_columns: Vec::new(),
                rows: 0,
                reason: Some("建表语句看不懂".into()),
            });
            continue;
        };
        let rows = sheet_rows(&schema, sheet, data);
        let name_column = schema
            .columns
            .iter()
            .find(|c| c.name != ROW_ID && c.name.eq_ignore_ascii_case("name"))
            .or_else(|| {
                schema
                    .columns
                    .iter()
                    .find(|c| c.name != ROW_ID && NAME_WORDS.iter().any(|w| c.label.contains(w)))
            });
        let Some(name_col) = name_column else {
            reads.push(TableRead {
                name: sheet.name.clone(),
                label: schema.label.clone(),
                kind,
                name_column: None,
                attribute_columns: Vec::new(),
                rows: rows.len(),
                reason: Some("没有列名含 姓名/名称 的列".into()),
            });
            continue;
        };
        let mut attr_cols: Vec<(usize, &crate::sheets::SheetColumn)> = schema
            .columns
            .iter()
            .enumerate()
            .filter(|(_, c)| {
                c.name != ROW_ID
                    && (ATTRIBUTE_WORDS.iter().any(|w| c.label.contains(w))
                        || c.name.to_lowercase().contains("attr"))
            })
            .collect();
        attr_cols.sort_by_key(|(idx, c)| {
            (
                if c.label.contains("基础") {
                    0usize
                } else {
                    1
                },
                *idx,
            )
        });
        if attr_cols.is_empty() {
            reads.push(TableRead {
                name: sheet.name.clone(),
                label: schema.label.clone(),
                kind,
                name_column: Some(name_col.label.clone()),
                attribute_columns: Vec::new(),
                rows: rows.len(),
                reason: Some("没有列名含「属性」的列".into()),
            });
            continue;
        }
        reads.push(TableRead {
            name: sheet.name.clone(),
            label: schema.label.clone(),
            kind,
            name_column: Some(name_col.label.clone()),
            attribute_columns: attr_cols.iter().map(|(_, c)| c.label.clone()).collect(),
            rows: rows.len(),
            reason: None,
        });
        for row in rows {
            let name = row.get(&name_col.name).map(|s| s.trim()).unwrap_or("");
            if name.is_empty() {
                continue;
            }
            let entry = roles.entry(name.to_owned()).or_default();
            for (_, col) in &attr_cols {
                if let Some(raw) = row.get(&col.name) {
                    for (k, v) in parse_attributes(raw) {
                        entry.entry(k).or_insert(v);
                    }
                }
            }
        }
    }
    roles.retain(|_, v| !v.is_empty());
    SheetBook {
        roles,
        reads,
        table_names: sheets.iter().map(|s| s.name.clone()).collect(),
    }
}

pub fn suggestions(sheets: &[Sheet], data: &TableData, limit: usize) -> Vec<CheckSuggestion> {
    let mut out = Vec::new();
    for sheet in sheets {
        if out.len() >= limit {
            break;
        }
        if kind_of_sheet(sheet) != TableKind::Check {
            continue;
        }
        let Ok(schema) = sheet.schema() else {
            continue;
        };
        let rows = sheet_rows(&schema, sheet, data);
        let display = schema
            .columns
            .iter()
            .find(|c| c.name != ROW_ID && c.label.contains("展示文本"))
            .or_else(|| schema.columns.get(1));
        let command = schema
            .columns
            .iter()
            .find(|c| {
                c.name != ROW_ID
                    && display.is_none_or(|d| c.name != d.name)
                    && (c.label.contains("骰子命令") || c.label.contains("命令"))
            })
            .or_else(|| {
                schema
                    .columns
                    .get(2)
                    .filter(|c| display.is_none_or(|d| c.name != d.name))
            });
        for row in rows {
            if out.len() >= limit {
                break;
            }
            let text = display
                .and_then(|c| row.get(&c.name))
                .map(|s| s.trim())
                .unwrap_or("");
            let cmd = command
                .and_then(|c| row.get(&c.name))
                .map(|s| s.trim())
                .unwrap_or("");
            if text.is_empty() && cmd.is_empty() {
                continue;
            }
            out.push(CheckSuggestion {
                display: text.to_owned(),
                command: cmd.to_owned(),
            });
        }
    }
    out
}

pub fn options(sheets: &[Sheet], data: &TableData, limit: usize) -> Vec<String> {
    let mut out = IndexSet::new();
    let trim_chars: &[char] = &['"', '\'', '「', '」', '*', '-', '·', ' '];
    let mut add = |text: &str| {
        if out.len() >= limit {
            return;
        }
        let clean = text.trim().trim_matches(trim_chars).trim();
        if clean.is_empty() || clean.chars().count() > OPTION_LIMIT {
            return;
        }
        out.insert(clean.to_owned());
    };
    for sheet in sheets {
        if kind_of_sheet(sheet) != TableKind::Option {
            continue;
        }
        let Ok(schema) = sheet.schema() else {
            continue;
        };
        let rows = sheet_rows(&schema, sheet, data);
        let cols: Vec<&crate::sheets::SheetColumn> =
            schema.columns.iter().filter(|c| c.name != ROW_ID).collect();
        for row in rows {
            for col in &cols {
                if let Some(cell) = row.get(&col.name) {
                    add(cell);
                }
            }
        }
    }
    for sheet in sheets {
        let Ok(schema) = sheet.schema() else {
            continue;
        };
        let cols: Vec<&crate::sheets::SheetColumn> = schema
            .columns
            .iter()
            .filter(|c| c.name != ROW_ID && INTERACTION_WORDS.iter().any(|w| c.label.contains(w)))
            .collect();
        if cols.is_empty() {
            continue;
        }
        let rows = sheet_rows(&schema, sheet, data);
        for row in rows {
            for col in &cols {
                if let Some(cell) = row.get(&col.name) {
                    for part in cell.split([',', '，', ';', '；', '、', '|', '\n', '\r']) {
                        add(part);
                    }
                }
            }
        }
    }
    out.into_iter().collect()
}

pub fn merge_options(body: &[String], from_tables: &[String], limit: usize) -> Vec<String> {
    let mut out = IndexSet::new();
    for item in body.iter().chain(from_tables.iter()) {
        let trimmed = item.trim();
        if !trimmed.is_empty() {
            out.insert(trimmed.to_owned());
            if out.len() >= limit {
                break;
            }
        }
    }
    out.into_iter().collect()
}

/// 候选行动的展示标签：复用 [`parse_command`] 解析骰子命令，把「判什么属性 + 难度」
/// （或对抗属性）并进同一行，让玩家和导出的书都能一眼看出这条要判什么。
/// 空 `display` 返回空串，避免拼出孤立的「（检定 属性·普通）」。
pub fn option_label(display: &str, dice_command: &str) -> String {
    let text = display.trim();
    if text.is_empty() {
        return String::new();
    }
    match parse_command(dice_command) {
        Ok(DiceCommand::Check {
            attribute,
            difficulty,
            ..
        }) if !attribute.trim().is_empty() => {
            let level = difficulty
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("普通");
            format!("{text}（检定 {}·{level}）", attribute.trim())
        }
        Ok(DiceCommand::Contest {
            left_attribute,
            right_attribute,
            ..
        }) if !left_attribute.trim().is_empty() && !right_attribute.trim().is_empty() => {
            format!(
                "{text}（对抗 {} vs {}）",
                left_attribute.trim(),
                right_attribute.trim()
            )
        }
        _ => text.to_owned(),
    }
}

pub fn table_chips(sheets: &[Sheet], data: &TableData, limit: usize) -> Vec<String> {
    let mut items: Vec<String> = suggestions(sheets, data, 12)
        .into_iter()
        .filter_map(|item| {
            let trimmed = item.display.trim();
            (!trimmed.is_empty()).then(|| trimmed.to_owned())
        })
        .collect();
    items.extend(options(sheets, data, 16));
    merge_options(&[], &items, limit)
}

/// 导出用候选行动：复用 [`suggestions`] 识别检定建议表（含自定义表名/列名）并附加
/// 「检定 属性·难度」标注，没有时退回通用 [`table_chips`]。
pub fn choice_labels(sheets: &[Sheet], data: &TableData, limit: usize) -> Vec<String> {
    let items: Vec<String> = suggestions(sheets, data, limit.saturating_mul(2).max(12))
        .into_iter()
        .filter_map(|item| {
            let label = option_label(&item.display, &item.command);
            (!label.trim().is_empty()).then_some(label)
        })
        .collect();
    let out = merge_options(&[], &items, limit);
    if out.is_empty() {
        table_chips(sheets, data, limit)
    } else {
        out
    }
}

// ---------------------------------------------------------------------------
// 4. DiceBook & DiceWorld: 记录表优先，MVU 变量补充
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Default)]
pub struct DiceBook {
    pub sheet: SheetBook,
    pub mvu: StatsBook,
    pub mvu_names: Vec<String>,
}

impl DiceBook {
    pub fn empty() -> Self {
        Self::default()
    }

    pub fn of_stat(stat: Option<&Value>) -> Self {
        Self::of(&[], &BTreeMap::new(), stat)
    }

    pub fn of(sheets: &[Sheet], data: &TableData, stat: Option<&Value>) -> Self {
        let mvu = StatsBook::from_stat(stat);
        let mvu_names = mvu.roster();
        Self {
            sheet: sheet_book(sheets, data),
            mvu,
            mvu_names,
        }
    }

    pub fn has_sheet(&self) -> bool {
        !self.sheet.is_empty()
    }

    pub fn has_mvu(&self) -> bool {
        !self.mvu_names.is_empty()
    }

    pub fn table_names(&self) -> &[String] {
        &self.sheet.table_names
    }

    pub fn roster(&self) -> Vec<String> {
        let mut out = IndexSet::new();
        for name in self
            .sheet
            .roster()
            .into_iter()
            .chain(self.mvu_names.iter().cloned())
        {
            out.insert(name);
        }
        out.into_iter().collect()
    }

    pub fn attributes(&self, name: &str) -> IndexMap<String, i32> {
        let mut out = self.mvu.attributes(name);
        for (k, v) in self.sheet.attributes(name) {
            out.insert(k, v);
        }
        out
    }

    pub fn sheet_value(&self, name: &str, attribute: &str) -> Option<i32> {
        self.sheet.value(name, attribute)
    }

    pub fn value(&self, name: &str, attribute: &str) -> Result<Option<i32>> {
        if let Some(v) = self.sheet.value(name, attribute) {
            return Ok(Some(v));
        }
        let fallback_name = if name.trim().is_empty() {
            MVU_GROUP
        } else {
            name
        };
        self.mvu.value(fallback_name, attribute)
    }

    pub fn source(&self, name: &str, attribute: &str) -> &'static str {
        if self.sheet.value(name, attribute).is_some() {
            return "记录表";
        }
        let fallback_name = if name.trim().is_empty() {
            MVU_GROUP
        } else {
            name
        };
        if self
            .mvu
            .value(fallback_name, attribute)
            .ok()
            .flatten()
            .is_some()
        {
            return "MVU 变量";
        }
        "无"
    }

    pub fn describe(&self) -> String {
        self.sheet.describe()
    }

    pub fn missing(&self, name: &str, attribute: &str) -> String {
        let who = if name.trim().is_empty() {
            MVU_GROUP
        } else {
            name
        };
        let head = if self.table_names().is_empty() {
            "这一局没有记录表".to_owned()
        } else {
            format!("记录表里没有「{who}」的「{attribute}」")
        };
        let mut out = String::from(&head);
        if !self.table_names().is_empty() {
            out.push_str("。找的是：表名含 ");
            out.push_str(&HERO_WORDS.join("/"));
            out.push_str("（主角表）或 ");
            out.push_str(&NPC_WORDS.join("/"));
            out.push_str("（NPC 表）的表，名称列含 姓名/名称，还要有一列列名含「属性」");
            out.push_str("；这局导入的表：");
            out.push_str(&self.table_names().join("、"));
            let roles = self.sheet.roster();
            if !roles.is_empty() {
                out.push_str("；记录表里的角色：");
                out.push_str(&roles.join("、"));
            }
            if !self.sheet.reads.is_empty() && roles.is_empty() {
                out.push('；');
                out.push_str(&self.sheet.describe());
            }
        }
        if self.has_mvu() {
            out.push_str(&format!("。MVU 变量里也没有「{who}」的「{attribute}」"));
        } else if self.table_names().is_empty() {
            out.push_str(&format!("，MVU 变量里也没有「{who}」的「{attribute}」"));
        }
        out
    }
}

#[derive(Debug, Clone, Default)]
pub struct DiceWorld {
    pub book: DiceBook,
    pub suggestions: Vec<CheckSuggestion>,
    pub options: Vec<String>,
    pub table_names: Vec<String>,
    pub table_chips: Vec<String>,
}

impl DiceWorld {
    pub fn of(sheets: &[Sheet], data: &TableData, stat: Option<&Value>) -> Self {
        Self {
            book: DiceBook::of(sheets, data, stat),
            suggestions: suggestions(sheets, data, 12),
            options: options(sheets, data, 16),
            table_names: sheets.iter().map(|s| s.name.clone()).collect(),
            table_chips: table_chips(sheets, data, 10),
        }
    }

    pub fn has_tables(&self) -> bool {
        !self.table_names.is_empty()
    }
}

// ---------------------------------------------------------------------------
// 5. DiceCommands: 解析「骰子命令」列
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DiceCommand {
    Check {
        name: String,
        attribute: String,
        difficulty: Option<String>,
    },
    Contest {
        left_name: String,
        left_attribute: String,
        right_name: String,
        right_attribute: String,
    },
    Fixed {
        outcome: String,
        text: String,
    },
}

pub fn fixed_outcome(raw: &str) -> Option<&'static str> {
    match raw.trim() {
        "必成" | "必定成功" | "成功" => Some("success"),
        "必败" | "必定失败" | "失败" => Some("failure"),
        "无" | "不需要" | "跳过" => Some("none"),
        _ => None,
    }
}

pub fn parse_command(raw: &str) -> Result<DiceCommand> {
    let text = raw.trim();
    if text.is_empty() {
        return Err(CoreError::Invalid("骰子命令是空的".into()));
    }
    if let Some(outcome) = fixed_outcome(text) {
        return Ok(DiceCommand::Fixed {
            outcome: outcome.to_owned(),
            text: text.to_owned(),
        });
    }
    static SEP_RE: OnceLock<regex::Regex> = OnceLock::new();
    let sep = SEP_RE.get_or_init(|| regex::Regex::new(r"[\s:：]+").unwrap());
    let mut split = sep.splitn(text, 2);
    let verb = split.next().unwrap_or("");
    let rest = split.next().unwrap_or("").trim();
    match verb {
        "检定" | "check" | "检查" => parse_check_cmd(rest),
        "对抗" | "contest" => parse_contest_cmd(rest),
        _ => {
            let preview: String = text.chars().take(30).collect();
            Err(CoreError::Invalid(format!(
                "看不懂的骰子命令「{preview}」：只认 检定 / 对抗 / 无 / 必成 / 必败"
            )))
        }
    }
}

fn parse_check_cmd(rest: &str) -> Result<DiceCommand> {
    if rest.is_empty() {
        return Err(CoreError::Invalid(
            "检定命令少了角色和属性：写成 检定 角色 属性 [难度=难度]".into(),
        ));
    }
    static DIFF_RE: OnceLock<regex::Regex> = OnceLock::new();
    let diff_re =
        DIFF_RE.get_or_init(|| regex::Regex::new(r"(?:难度|dc|DC)\s*[=＝:：]\s*(\S+)").unwrap());
    let mut difficulty = None;
    let body = if let Some(m) = diff_re.find(rest) {
        let caps = diff_re.captures(rest).unwrap();
        let val = caps[1].trim();
        if !val.is_empty() {
            difficulty = Some(val.to_owned());
        }
        let mut s = String::with_capacity(rest.len());
        s.push_str(&rest[..m.start()]);
        s.push_str(&rest[m.end()..]);
        s.trim().to_owned()
    } else {
        rest.to_owned()
    };
    let parts: Vec<&str> = body.split_whitespace().collect();
    if parts.is_empty() {
        return Err(CoreError::Invalid(format!(
            "检定命令少了属性：写成 检定 属性 或 检定 角色 属性，现在是「{rest}」"
        )));
    }
    let (name, attribute) = if parts.len() == 1 {
        (String::new(), parts[0].to_owned())
    } else {
        (
            parts[..parts.len() - 1].join(" "),
            (*parts.last().unwrap()).to_owned(),
        )
    };
    Ok(DiceCommand::Check {
        name,
        attribute,
        difficulty,
    })
}

fn parse_contest_cmd(rest: &str) -> Result<DiceCommand> {
    if rest.is_empty() {
        return Err(CoreError::Invalid(
            "对抗命令少了双方：写成 对抗 角色A 属性A vs 角色B 属性B".into(),
        ));
    }
    static VERSUS_RE: OnceLock<regex::Regex> = OnceLock::new();
    let versus =
        VERSUS_RE.get_or_init(|| regex::Regex::new(r"\s*(?:vs\.?|VS|Vs|对|对抗)\s*").unwrap());
    let sides: Vec<&str> = versus
        .split(rest)
        .filter(|s| !s.trim().is_empty())
        .collect();
    if sides.len() != 2 {
        return Err(CoreError::Invalid(format!(
            "对抗命令要有 vs 两边：写成 对抗 角色A 属性A vs 角色B 属性B，现在是「{rest}」"
        )));
    }
    let (left_name, left_attribute) = parse_side(sides[0], "左边")?;
    let (right_name, right_attribute) = parse_side(sides[1], "右边")?;
    Ok(DiceCommand::Contest {
        left_name,
        left_attribute,
        right_name,
        right_attribute,
    })
}

fn parse_side(text: &str, which: &str) -> Result<(String, String)> {
    let trimmed = text.trim();
    let parts: Vec<&str> = trimmed.split_whitespace().collect();
    if parts.len() < 2 {
        return Err(CoreError::Invalid(format!(
            "{which}少了属性：写成 角色 属性，现在是「{trimmed}」"
        )));
    }
    Ok((
        parts[..parts.len() - 1].join(" "),
        (*parts.last().unwrap()).to_owned(),
    ))
}

pub fn command_modifier_of(difficulty: Option<&str>) -> i32 {
    match difficulty.map(|s| s.trim().to_lowercase()).as_deref() {
        None | Some("") => 0,
        Some("简单" | "容易" | "easy" | "普通" | "常规" | "normal") => 0,
        Some("困难" | "hard") => -20,
        Some("极难" | "极限" | "extreme" | "very hard") => -40,
        _ => 0,
    }
}

pub fn knows_difficulty(difficulty: Option<&str>) -> bool {
    matches!(
        difficulty.map(|s| s.trim().to_lowercase()).as_deref(),
        None | Some(
            "" | "简单"
                | "容易"
                | "easy"
                | "普通"
                | "常规"
                | "normal"
                | "困难"
                | "hard"
                | "极难"
                | "极限"
                | "extreme"
                | "very hard"
        )
    )
}

// ---------------------------------------------------------------------------
// 6. DiceLog & DiceService: 会话流水与待注入注记
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
pub enum DiceLogPayload {
    Rolled(Roll),
    Checked(Box<Check>),
    Contested(Box<Contest>),
    Fixed { text: String, outcome: String },
}

#[derive(Debug, Clone)]
pub struct DiceLogEntry {
    pub id: u64,
    pub chat_id: String,
    pub at: i64,
    pub payload: DiceLogPayload,
}

impl DiceLogEntry {
    pub fn kind(&self) -> &'static str {
        match &self.payload {
            DiceLogPayload::Rolled(_) => "roll",
            DiceLogPayload::Checked(_) => "check",
            DiceLogPayload::Contested(_) => "contest",
            DiceLogPayload::Fixed { .. } => "fixed",
        }
    }

    pub fn line(&self) -> String {
        match &self.payload {
            DiceLogPayload::Rolled(r) => format!("{} = {}", r.formula, r.total),
            DiceLogPayload::Checked(c) => c.message.clone(),
            DiceLogPayload::Contested(c) => c.message.clone(),
            DiceLogPayload::Fixed { text, outcome } => {
                let tail = match outcome.as_str() {
                    "success" => "必定成功，不用掷骰。",
                    "failure" => "必定失败，不用掷骰。",
                    _ => "这一条不掷骰。",
                };
                format!("「{text}」：{tail}")
            }
        }
    }
}

#[derive(Debug)]
pub struct DiceLog {
    limit: usize,
    entries: VecDeque<DiceLogEntry>,
    noted: HashSet<u64>,
    next_id: u64,
}

impl Default for DiceLog {
    fn default() -> Self {
        Self::new(LOG_PER_CHAT_LIMIT)
    }
}

impl DiceLog {
    pub fn new(limit: usize) -> Self {
        Self {
            limit: limit.max(1),
            entries: VecDeque::new(),
            noted: HashSet::new(),
            next_id: 1,
        }
    }

    pub fn record(&mut self, chat_id: &str, payload: DiceLogPayload, now_ms: i64) -> DiceLogEntry {
        let entry = DiceLogEntry {
            id: self.next_id,
            chat_id: chat_id.to_owned(),
            at: now_ms,
            payload,
        };
        self.next_id += 1;
        self.entries.push_back(entry.clone());

        let mut mine = self.entries.iter().filter(|e| e.chat_id == chat_id).count();
        while mine > self.limit {
            if let Some(pos) = self.entries.iter().position(|e| e.chat_id == chat_id) {
                if let Some(removed) = self.entries.remove(pos) {
                    self.noted.remove(&removed.id);
                }
                mine -= 1;
            } else {
                break;
            }
        }
        while self.entries.len() > LOG_MAX_TOTAL {
            if let Some(removed) = self.entries.pop_front() {
                self.noted.remove(&removed.id);
            }
        }
        entry
    }

    pub fn recent(&self, chat_id: &str, limit: usize, kind: Option<&str>) -> Vec<DiceLogEntry> {
        let cap = limit.clamp(1, self.limit);
        self.entries
            .iter()
            .rev()
            .filter(|e| e.chat_id == chat_id)
            .filter(|e| kind.is_none_or(|k| e.kind() == k))
            .take(cap)
            .cloned()
            .collect()
    }

    pub fn latest_check(&self, chat_id: &str) -> Option<Check> {
        self.entries.iter().rev().find_map(|e| {
            if e.chat_id == chat_id {
                if let DiceLogPayload::Checked(ref check) = e.payload {
                    return Some((**check).clone());
                }
            }
            None
        })
    }

    pub fn latest_contest(&self, chat_id: &str) -> Option<Contest> {
        self.entries.iter().rev().find_map(|e| {
            if e.chat_id == chat_id {
                if let DiceLogPayload::Contested(ref contest) = e.payload {
                    return Some((**contest).clone());
                }
            }
            None
        })
    }

    pub fn pending(&self, chat_id: &str) -> Vec<DiceLogEntry> {
        self.entries
            .iter()
            .filter(|e| e.chat_id == chat_id && !self.noted.contains(&e.id))
            .cloned()
            .collect()
    }

    pub fn consume(&mut self, chat_id: &str) {
        for entry in &self.entries {
            if entry.chat_id == chat_id {
                self.noted.insert(entry.id);
            }
        }
    }

    pub fn clear(&mut self, chat_id: Option<&str>) {
        match chat_id {
            None => {
                self.entries.clear();
                self.noted.clear();
            }
            Some(target) => {
                let mut gone = HashSet::new();
                self.entries.retain(|e| {
                    if e.chat_id == target {
                        gone.insert(e.id);
                        false
                    } else {
                        true
                    }
                });
                self.noted.retain(|id| !gone.contains(id));
            }
        }
    }
}

#[derive(Debug)]
pub struct CommandResult {
    pub text: String,
    pub check: Option<Check>,
    pub contest: Option<Contest>,
}

#[derive(Debug, Default)]
pub struct DiceService {
    log: Mutex<DiceLog>,
}

impl DiceService {
    pub fn new() -> Self {
        Self {
            log: Mutex::new(DiceLog::default()),
        }
    }

    fn lock_log(&self) -> std::sync::MutexGuard<'_, DiceLog> {
        self.log.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn roll(&self, chat_id: &str, formula: &str) -> Result<Roll> {
        let mut rng = rand::thread_rng();
        self.roll_with(chat_id, formula, &mut rng)
    }

    pub fn roll_with<R: Rng + ?Sized>(
        &self,
        chat_id: &str,
        formula: &str,
        rng: &mut R,
    ) -> Result<Roll> {
        let result = roll_with(formula, rng)?;
        self.lock_log().record(
            chat_id,
            DiceLogPayload::Rolled(result.clone()),
            crate::now(),
        );
        Ok(result)
    }

    pub fn check(
        &self,
        chat_id: &str,
        book: &DiceBook,
        options: &Map<String, Value>,
    ) -> Result<Check> {
        let mut rng = rand::thread_rng();
        self.check_with(chat_id, book, options, &mut rng)
    }

    pub fn check_with<R: Rng + ?Sized>(
        &self,
        chat_id: &str,
        book: &DiceBook,
        options: &Map<String, Value>,
        rng: &mut R,
    ) -> Result<Check> {
        let result = Self::resolve(book, options, rng)?;
        self.lock_log().record(
            chat_id,
            DiceLogPayload::Checked(Box::new(result.clone())),
            crate::now(),
        );
        Ok(result)
    }

    fn resolve<R: Rng + ?Sized>(
        book: &DiceBook,
        options: &Map<String, Value>,
        rng: &mut R,
    ) -> Result<Check> {
        let wanted = json_text(options, "attribute")
            .filter(|s| !s.is_empty())
            .or_else(|| json_text(options, "skill").filter(|s| !s.is_empty()));
        let name = json_text(options, "name")
            .filter(|s| !s.is_empty())
            .or_else(|| json_text(options, "character").filter(|s| !s.is_empty()));
        let explicit = json_int(options, "targetValue")
            .or_else(|| json_int(options, "target"))
            .or_else(|| json_int(options, "dc"));
        let target = match explicit {
            Some(v) => v,
            None => match wanted.as_deref() {
                Some(attr) => book
                    .value(name.as_deref().unwrap_or(""), attr)?
                    .ok_or_else(|| {
                        CoreError::Invalid(book.missing(name.as_deref().unwrap_or(""), attr))
                    })?,
                None => {
                    return Err(CoreError::Invalid(
                        "检定要给 targetValue，或者给 attribute 让系统从记录表 / 变量里查".into(),
                    ))
                }
            },
        };
        let rule = json_text(options, "rule");
        let criteria = json_text(options, "successCriteria");
        let dice_type = json_text(options, "diceType")
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| {
                if rule
                    .as_deref()
                    .is_some_and(|r| r.trim().eq_ignore_ascii_case("dnd"))
                {
                    "1d20".to_owned()
                } else {
                    "1d100".to_owned()
                }
            });
        check_with(
            CheckParams {
                dice_type: &dice_type,
                target,
                modifier: json_int(options, "modifier").unwrap_or(0),
                criteria: criteria.as_deref(),
                rule: rule.as_deref(),
                attribute: wanted.as_deref(),
            },
            rng,
        )
    }

    pub fn contest(
        &self,
        chat_id: &str,
        book: &DiceBook,
        options: &Map<String, Value>,
    ) -> Result<Contest> {
        let mut rng = rand::thread_rng();
        self.contest_with(chat_id, book, options, &mut rng)
    }

    pub fn contest_with<R: Rng + ?Sized>(
        &self,
        chat_id: &str,
        book: &DiceBook,
        options: &Map<String, Value>,
        rng: &mut R,
    ) -> Result<Contest> {
        let left_obj = options
            .get("left")
            .or_else(|| options.get("attacker"))
            .and_then(Value::as_object)
            .ok_or_else(|| CoreError::Invalid("对抗检定要有 left".into()))?;
        let right_obj = options
            .get("right")
            .or_else(|| options.get("defender"))
            .and_then(Value::as_object)
            .ok_or_else(|| CoreError::Invalid("对抗检定要有 right".into()))?;
        let tie = json_text(options, "rule")
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| "initiator_win".to_owned());
        let left_check = Self::resolve(book, left_obj, rng)?;
        let right_check = Self::resolve(book, right_obj, rng)?;
        let result = contest(
            left_check,
            right_check,
            json_text(left_obj, "name").as_deref(),
            json_text(right_obj, "name").as_deref(),
            &tie,
        )?;
        self.lock_log().record(
            chat_id,
            DiceLogPayload::Contested(Box::new(result.clone())),
            crate::now(),
        );
        Ok(result)
    }

    pub fn command(&self, chat_id: &str, book: &DiceBook, raw: &str) -> Result<CommandResult> {
        let mut rng = rand::thread_rng();
        self.command_with(chat_id, book, raw, &mut rng)
    }

    pub fn command_with<R: Rng + ?Sized>(
        &self,
        chat_id: &str,
        book: &DiceBook,
        raw: &str,
        rng: &mut R,
    ) -> Result<CommandResult> {
        match parse_command(raw)? {
            DiceCommand::Check {
                name,
                attribute,
                difficulty,
            } => {
                let name = if name.trim().is_empty() {
                    book.roster().into_iter().next().unwrap_or_default()
                } else {
                    name
                };
                let target = book
                    .value(&name, &attribute)?
                    .ok_or_else(|| CoreError::Invalid(book.missing(&name, &attribute)))?;
                let mut opts = Map::new();
                opts.insert("attribute".into(), json!(attribute));
                opts.insert("name".into(), json!(name));
                opts.insert("targetValue".into(), json!(target));
                opts.insert(
                    "modifier".into(),
                    json!(command_modifier_of(difficulty.as_deref())),
                );
                let chk = self.check_with(chat_id, book, &opts, rng)?;
                let text = format!(
                    "{}\n目标值 {target}（{}）",
                    chk.message,
                    book.source(&name, &attribute)
                );
                Ok(CommandResult {
                    text,
                    check: Some(chk),
                    contest: None,
                })
            }
            DiceCommand::Contest {
                left_name,
                left_attribute,
                right_name,
                right_attribute,
            } => {
                let left_target = book
                    .value(&left_name, &left_attribute)?
                    .ok_or_else(|| CoreError::Invalid(book.missing(&left_name, &left_attribute)))?;
                let right_target = book.value(&right_name, &right_attribute)?.ok_or_else(|| {
                    CoreError::Invalid(book.missing(&right_name, &right_attribute))
                })?;
                let mut opts = Map::new();
                opts.insert(
                    "left".into(),
                    json!({ "name": left_name, "attribute": left_attribute, "targetValue": left_target }),
                );
                opts.insert(
                    "right".into(),
                    json!({ "name": right_name, "attribute": right_attribute, "targetValue": right_target }),
                );
                opts.insert("rule".into(), json!("initiator_win"));
                let cst = self.contest_with(chat_id, book, &opts, rng)?;
                Ok(CommandResult {
                    text: cst.message.clone(),
                    check: None,
                    contest: Some(cst),
                })
            }
            DiceCommand::Fixed { outcome, text } => {
                let entry = self.lock_log().record(
                    chat_id,
                    DiceLogPayload::Fixed { text, outcome },
                    crate::now(),
                );
                Ok(CommandResult {
                    text: entry.line(),
                    check: None,
                    contest: None,
                })
            }
        }
    }

    pub fn value(
        &self,
        book: &DiceBook,
        name: Option<&str>,
        attribute: &str,
    ) -> Result<Option<i32>> {
        book.value(name.unwrap_or(""), attribute)
    }

    pub fn characters(&self, book: &DiceBook) -> Vec<String> {
        book.roster()
    }

    pub fn attributes(&self, book: &DiceBook, name: Option<&str>) -> IndexMap<String, i32> {
        book.attributes(name.unwrap_or(""))
    }

    pub fn history(&self, chat_id: &str, limit: usize, kind: Option<&str>) -> Vec<DiceLogEntry> {
        self.lock_log().recent(chat_id, limit, kind)
    }

    pub fn latest_check(&self, chat_id: &str) -> Option<Check> {
        self.lock_log().latest_check(chat_id)
    }

    pub fn latest_contest(&self, chat_id: &str) -> Option<Contest> {
        self.lock_log().latest_contest(chat_id)
    }

    pub fn pending(&self, chat_id: &str) -> Vec<DiceLogEntry> {
        self.lock_log().pending(chat_id)
    }

    pub fn consume(&self, chat_id: &str) {
        self.lock_log().consume(chat_id);
    }

    pub fn clear(&self, chat_id: &str) {
        self.lock_log().clear(Some(chat_id));
    }

    /// 组装注入正文前导的掷骰结果注记；本轮没有新掷骰则返回 `None`。
    pub fn prompt_note(&self, chat_id: &str) -> Option<String> {
        let pending = self.pending(chat_id);
        if pending.is_empty() {
            return None;
        }
        let mut out = String::from(
            "【本轮掷骰】玩家刚掷出的结果，已经生效，写正文时照它来，不要改写数字：\n",
        );
        let shown = pending.iter().take(MAX_PROMPT_NOTES).count();
        for entry in pending.iter().take(MAX_PROMPT_NOTES) {
            out.push_str("- ");
            out.push_str(&entry.line());
            out.push('\n');
        }
        if pending.len() > shown {
            out.push_str(&format!("- 另有 {} 条较早的结果\n", pending.len() - shown));
        }
        Some(out.trim_end().to_owned())
    }
}

fn json_int(obj: &Map<String, Value>, key: &str) -> Option<i32> {
    let val = obj.get(key)?;
    if let Some(arr) = val.as_array() {
        if arr.len() == 2 {
            return mvu_number(Some(val));
        }
    }
    match val {
        Value::Number(num) => num.as_i64().and_then(|i| i32::try_from(i).ok()),
        Value::String(s) => s.trim().parse::<i32>().ok(),
        _ => None,
    }
}

fn json_text(obj: &Map<String, Value>, key: &str) -> Option<String> {
    obj.get(key).and_then(Value::as_str).map(str::to_owned)
}

// ---------------------------------------------------------------------------
// 7. DiceWire & DiceCalls: AcuDice.* 线协议格式与方法调度
// ---------------------------------------------------------------------------

pub fn wire_roll(result: &Roll) -> Value {
    json!({
        "total": result.total,
        "formula": result.formula,
        "breakdown": result.breakdown,
        "rawDice": result.dice,
        "keptDice": result.kept,
        "tags": result.tags,
    })
}

pub fn wire_check(result: &Check, at: i64) -> Value {
    json!({
        "success": result.success,
        "roll": result.total,
        "total": result.total,
        "die": result.die,
        "target": result.target,
        "margin": result.margin,
        "criticalSuccess": result.critical_success,
        "criticalFailure": result.critical_failure,
        "message": result.message,
        "outcomeText": result.rating,
        "outcomeName": result.rating,
        "outcomeId": result.outcome_id,
        "rating": result.rating,
        "diceType": result.dice_type,
        "rule": result.rule,
        "attribute": result.attribute.as_deref().unwrap_or(""),
        "attrName": result.attribute.as_deref().unwrap_or(""),
        "timestamp": at,
        "dice": wire_roll(&result.roll),
    })
}

fn wire_side(side: &Side, at: i64) -> Value {
    let mut obj = wire_check(&side.check, at)
        .as_object()
        .cloned()
        .unwrap_or_default();
    obj.insert("name".into(), json!(side.name.as_deref().unwrap_or("")));
    obj.insert(
        "attribute".into(),
        json!(side.attribute.as_deref().unwrap_or("")),
    );
    Value::Object(obj)
}

pub fn wire_contest(result: &Contest, at: i64) -> Value {
    json!({
        "left": wire_side(&result.left, at),
        "right": wire_side(&result.right, at),
        "winner": result.winner.as_deref().unwrap_or(""),
        "winnerSide": result.winner_side,
        "tieRule": result.tie_rule,
        "tie": result.winner_side == "tie",
        "message": result.message,
        "timestamp": at,
    })
}

pub fn wire_entry(entry: &DiceLogEntry) -> Value {
    match &entry.payload {
        DiceLogPayload::Rolled(r) => json!({
            "historyType": "roll",
            "timestamp": entry.at,
            "summary": entry.line(),
            "dice": wire_roll(r),
        }),
        DiceLogPayload::Checked(c) => {
            let mut obj = wire_check(c, entry.at)
                .as_object()
                .cloned()
                .unwrap_or_default();
            obj.insert("historyType".into(), json!("check"));
            obj.insert("summary".into(), json!(entry.line()));
            Value::Object(obj)
        }
        DiceLogPayload::Contested(c) => {
            let mut obj = wire_contest(c, entry.at)
                .as_object()
                .cloned()
                .unwrap_or_default();
            obj.insert("historyType".into(), json!("contest"));
            obj.insert("summary".into(), json!(entry.line()));
            Value::Object(obj)
        }
        DiceLogPayload::Fixed { text, outcome } => json!({
            "historyType": "fixed",
            "timestamp": entry.at,
            "summary": entry.line(),
            "text": text,
            "outcome": outcome,
        }),
    }
}

pub fn wire_entries(list: &[DiceLogEntry]) -> Value {
    Value::Array(list.iter().map(wire_entry).collect())
}

pub fn wire_attributes(table: &IndexMap<String, i32>) -> Value {
    Value::Array(
        table
            .iter()
            .map(|(name, value)| json!({ "name": name, "value": value }))
            .collect(),
    )
}

pub const SUPPORTED_METHODS: &[&str] = &[
    "info",
    "roll",
    "check",
    "contest",
    "getLatestCheck",
    "getLatestContest",
    "getHistory",
    "listCharacters",
    "getCharacterAttributes",
    "getAttributeValue",
    "getCheckSuggestions",
    "getSheetOptions",
    "runCommand",
    "clear",
];

pub fn method_of(raw: &str) -> &str {
    raw.strip_prefix("AcuDice.")
        .or_else(|| raw.strip_prefix("acudice."))
        .unwrap_or(raw)
}

pub fn call_method(
    dice: &DiceService,
    chat_id: &str,
    raw_method: &str,
    args: &Map<String, Value>,
    world: &DiceWorld,
) -> Result<Value> {
    let book = &world.book;
    let now = crate::now();
    match method_of(raw_method) {
        "info" => Ok(json!({
            "version": VERSION,
            "characters": dice.characters(book),
            "mvu": book.has_mvu(),
            "tables": book.table_names(),
            "suggestions": world.suggestions.len(),
            "options": world.options.len(),
        })),
        "roll" => {
            let formula = json_text(args, "formula").unwrap_or_default();
            let result = dice.roll(chat_id, formula.trim())?;
            Ok(wire_roll(&result))
        }
        "check" => {
            let result = dice.check(chat_id, book, args)?;
            Ok(wire_check(&result, now))
        }
        "contest" => {
            let result = dice.contest(chat_id, book, args)?;
            Ok(wire_contest(&result, now))
        }
        "getLatestCheck" => Ok(dice
            .latest_check(chat_id)
            .map(|c| wire_check(&c, now))
            .unwrap_or(Value::Null)),
        "getLatestContest" => Ok(dice
            .latest_contest(chat_id)
            .map(|c| wire_contest(&c, now))
            .unwrap_or(Value::Null)),
        "getHistory" => {
            let limit = json_int(args, "limit")
                .map(|n| n.max(1) as usize)
                .unwrap_or(DEFAULT_LIMIT);
            let kind = json_text(args, "type");
            let entries = dice.history(chat_id, limit, kind.as_deref());
            Ok(wire_entries(&entries))
        }
        "listCharacters" => Ok(json!(dice.characters(book))),
        "getCharacterAttributes" => {
            let name = json_text(args, "name");
            Ok(wire_attributes(&dice.attributes(book, name.as_deref())))
        }
        "getAttributeValue" => {
            let name = json_text(args, "name");
            let attribute = json_text(args, "attribute").unwrap_or_default();
            // 上游 API 口径：查不到或同名歧义均收敛为 null。
            let found = dice.value(book, name.as_deref(), &attribute).ok().flatten();
            Ok(found.map(Value::from).unwrap_or(Value::Null))
        }
        "getCheckSuggestions" => Ok(Value::Array(
            world
                .suggestions
                .iter()
                .map(|item| json!({ "text": item.label(), "command": item.command }))
                .collect(),
        )),
        "getSheetOptions" => Ok(json!(world.options)),
        "runCommand" => {
            let cmd = json_text(args, "command").unwrap_or_default();
            let res = dice.command(chat_id, book, &cmd)?;
            Ok(Value::String(res.text))
        }
        "clear" => {
            dice.clear(chat_id);
            Ok(Value::Bool(true))
        }
        other => Err(CoreError::Invalid(format!("不支持的骰子接口：{other}"))),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use rand::rngs::StdRng;
    use rand::SeedableRng;

    fn sample_sheets() -> (Vec<Sheet>, TableData) {
        let hero_sheet = Sheet {
            name: "主角信息表".into(),
            ddl: "CREATE TABLE hero (row_id INTEGER PRIMARY KEY, name TEXT, base_attr TEXT, special_attr TEXT) -- 主角信息表\n-- base_attr: 基础属性\n-- special_attr: 特有属性".into(),
            note: String::new(),
            examples: String::new(),
            periodic: false,
            frequency: 0,
            keyed: false,
            index: Vec::new(),
            export: None,
            schema: Some(Schema {
                table: "hero".into(),
                label: "主角信息表".into(),
                columns: vec![
                    crate::sheets::SheetColumn { name: "row_id".into(), label: "row_id".into(), not_null: false, unique: false, integer: true },
                    crate::sheets::SheetColumn { name: "name".into(), label: "姓名".into(), not_null: false, unique: false, integer: false },
                    crate::sheets::SheetColumn { name: "base_attr".into(), label: "基础属性".into(), not_null: false, unique: false, integer: false },
                    crate::sheets::SheetColumn { name: "special_attr".into(), label: "特有属性".into(), not_null: false, unique: false, integer: false },
                ],
                max_rows: None,
            }),
        };
        let npc_sheet = Sheet {
            name: "重要角色表".into(),
            ddl: String::new(),
            note: String::new(),
            examples: String::new(),
            periodic: false,
            frequency: 0,
            keyed: false,
            index: Vec::new(),
            export: None,
            schema: Some(Schema {
                table: "npc".into(),
                label: "重要角色表".into(),
                columns: vec![
                    crate::sheets::SheetColumn {
                        name: "row_id".into(),
                        label: "row_id".into(),
                        not_null: false,
                        unique: false,
                        integer: true,
                    },
                    crate::sheets::SheetColumn {
                        name: "name".into(),
                        label: "名称".into(),
                        not_null: false,
                        unique: false,
                        integer: false,
                    },
                    crate::sheets::SheetColumn {
                        name: "attrs".into(),
                        label: "属性".into(),
                        not_null: false,
                        unique: false,
                        integer: false,
                    },
                ],
                max_rows: None,
            }),
        };
        let check_sheet = Sheet {
            name: "检定建议表".into(),
            ddl: String::new(),
            note: String::new(),
            examples: String::new(),
            periodic: false,
            frequency: 0,
            keyed: false,
            index: Vec::new(),
            export: None,
            schema: Some(Schema {
                table: "checks".into(),
                label: "检定建议表".into(),
                columns: vec![
                    crate::sheets::SheetColumn {
                        name: "row_id".into(),
                        label: "row_id".into(),
                        not_null: false,
                        unique: false,
                        integer: true,
                    },
                    crate::sheets::SheetColumn {
                        name: "display".into(),
                        label: "展示文本".into(),
                        not_null: false,
                        unique: false,
                        integer: false,
                    },
                    crate::sheets::SheetColumn {
                        name: "command".into(),
                        label: "骰子命令".into(),
                        not_null: false,
                        unique: false,
                        integer: false,
                    },
                ],
                max_rows: None,
            }),
        };
        let option_sheet = Sheet {
            name: "选项表".into(),
            ddl: String::new(),
            note: String::new(),
            examples: String::new(),
            periodic: false,
            frequency: 0,
            keyed: false,
            index: Vec::new(),
            export: None,
            schema: Some(Schema {
                table: "opts".into(),
                label: "选项表".into(),
                columns: vec![
                    crate::sheets::SheetColumn {
                        name: "row_id".into(),
                        label: "row_id".into(),
                        not_null: false,
                        unique: false,
                        integer: true,
                    },
                    crate::sheets::SheetColumn {
                        name: "item".into(),
                        label: "选项".into(),
                        not_null: false,
                        unique: false,
                        integer: false,
                    },
                ],
                max_rows: None,
            }),
        };

        let mut data = TableData::new();
        data.insert(
            "hero".into(),
            vec![BTreeMap::from([
                ("row_id".into(), "1".into()),
                ("name".into(), "艾拉".into()),
                ("base_attr".into(), "侦查:75; 力量:50".into()),
                ("special_attr".into(), "力量:10; 灵感:80".into()), // 力量被基础属性先写赢
            ])],
        );
        data.insert(
            "npc".into(),
            vec![
                BTreeMap::from([
                    ("row_id".into(), "1".into()),
                    ("name".into(), "艾拉".into()), // 主角表优先压过 NPC 表
                    ("attrs".into(), "侦查:20".into()),
                ]),
                BTreeMap::from([
                    ("row_id".into(), "2".into()),
                    ("name".into(), "守卫".into()),
                    ("attrs".into(), "力量:65; 侦查:45".into()),
                ]),
            ],
        );
        data.insert(
            "checks".into(),
            vec![
                BTreeMap::from([
                    ("row_id".into(), "1".into()),
                    ("display".into(), "观察门锁".into()),
                    ("command".into(), "检定 艾拉 侦查 难度=困难".into()),
                ]),
                BTreeMap::from([
                    ("row_id".into(), "2".into()),
                    ("display".into(), "硬闯".into()),
                    ("command".into(), "必成".into()),
                ]),
            ],
        );
        data.insert(
            "opts".into(),
            vec![BTreeMap::from([
                ("row_id".into(), "1".into()),
                ("item".into(), "推开木门".into()),
            ])],
        );

        (vec![npc_sheet, hero_sheet, check_sheet, option_sheet], data)
    }

    #[test]
    fn option_label_appends_check_attribute_and_difficulty() {
        // 导出书里的选项要能看出「判什么属性、什么难度」。
        assert_eq!(option_label("推开木门", "无"), "推开木门");
        assert_eq!(option_label("推开木门", ""), "推开木门");
        assert_eq!(
            option_label("侧耳细听", "检定 感知"),
            "侧耳细听（检定 感知·普通）"
        );
        assert_eq!(
            option_label("攀上屋顶", "检定 敏捷 难度=困难"),
            "攀上屋顶（检定 敏捷·困难）"
        );
        assert_eq!(
            option_label("搜查角落", "检定 艾拉 侦查 难度=困难"),
            "搜查角落（检定 侦查·困难）"
        );
        assert_eq!(
            option_label("压制守卫", "对抗 艾拉 力量 vs 守卫 力量"),
            "压制守卫（对抗 力量 vs 力量）"
        );
        assert_eq!(option_label("", "检定 侦查 难度=困难"), "");
        assert_eq!(option_label("   ", "检定 感知"), "");
        assert_eq!(option_label("  打量四周  ", "无"), "打量四周");
    }

    #[test]
    fn choice_labels_reuses_suggestions_for_custom_check_sheet_and_falls_back() {
        // 自定义表名/列名的检定建议表（非硬编码 check_suggestions / display_text / dice_command）
        let (sheets, mut data) = sample_sheets();
        // sample_sheets 的检定建议表名为 `checks`，列名为 `display` / `command`
        let labels = choice_labels(&sheets, &data, 4);
        assert_eq!(
            labels,
            vec!["观察门锁（检定 侦查·困难）".to_owned(), "硬闯".to_owned()]
        );

        // 带角色名的检定命令不会把角色名当属性；空展示文本行会被跳过而不拼出孤立括号。
        data.insert(
            "checks".into(),
            vec![
                BTreeMap::from([
                    ("row_id".into(), "1".into()),
                    ("display".into(), "   ".into()),
                    ("command".into(), "检定 艾拉 侦查".into()),
                ]),
                BTreeMap::from([
                    ("row_id".into(), "2".into()),
                    ("display".into(), "细看门锁".into()),
                    ("command".into(), "检定 艾拉 侦查 难度=困难".into()),
                ]),
            ],
        );
        assert_eq!(
            choice_labels(&sheets, &data, 4),
            vec!["细看门锁（检定 侦查·困难）".to_owned()]
        );

        // 检定建议表为空时退回通用 table_chips（选项表）
        data.remove("checks");
        assert_eq!(
            choice_labels(&sheets, &data, 4),
            vec!["推开木门".to_owned()]
        );
    }

    #[test]
    fn rolls_complex_expressions_fudge_percent_and_keep_drop() {
        let mut rng_a = StdRng::seed_from_u64(42);
        let r1 = roll_with("(1d6+2)*2 - 1d%", &mut rng_a).unwrap();
        let mut rng_b = StdRng::seed_from_u64(42);
        let r2 = roll_with("(1d6+2)*2 - 1d%", &mut rng_b).unwrap();
        assert_eq!(r1, r2);
        assert_eq!(r1.sides, vec![6, 100]);

        let mut rng = StdRng::seed_from_u64(7);
        let kh = roll_with("4d6kh3", &mut rng).unwrap();
        assert_eq!(kh.dice.len(), 4);
        assert_eq!(kh.kept.len(), 3);
        let mut sorted = kh.dice.clone();
        sorted.sort_by(|a, b| b.cmp(a));
        assert_eq!(kh.kept, sorted[..3]);

        // dh1 drops highest 1 -> keeps 3 lowest
        let dh = roll_with("4d6dh1", &mut rng).unwrap();
        let mut sorted_asc = dh.dice.clone();
        sorted_asc.sort();
        assert_eq!(dh.kept, sorted_asc[..3]);

        let fudge = roll_with("4dF+1", &mut rng).unwrap();
        assert_eq!(fudge.sides, vec![-1, -1, -1, -1]);
        assert!(fudge.dice.iter().all(|v| (-1..=1).contains(v)));
    }

    #[test]
    fn stats_and_sheet_book_resolve_with_sheet_priority_and_ambiguity_guard() {
        let stat = json!({
            "角色": {
                "艾拉": { "侦查": [30, "MVU 旧值"], "敏捷": 60 },
                "守卫": { "敏捷": 40 }
            }
        });
        let (sheets, data) = sample_sheets();
        let world = DiceWorld::of(&sheets, &data, Some(&stat));

        // Sheet 优先于 MVU，基础属性优先于特有属性，主角表优先于 NPC 表
        assert_eq!(world.book.value("艾拉", "侦查").unwrap(), Some(75));
        assert_eq!(world.book.source("艾拉", "侦查"), "记录表");
        assert_eq!(world.book.value("艾拉", "力量").unwrap(), Some(50));
        assert_eq!(world.book.value("艾拉", "灵感").unwrap(), Some(80));
        // Sheet 里没有敏捷 -> 回落 MVU 变量
        assert_eq!(world.book.value("艾拉", "敏捷").unwrap(), Some(60));
        assert_eq!(world.book.source("艾拉", "敏捷"), "MVU 变量");

        // 不指定角色且多角色有同属性 -> MVU 层明确报歧义
        let mvu_only = DiceBook::of_stat(Some(&stat));
        let err = mvu_only.value("", "敏捷").unwrap_err().to_string();
        assert!(err.contains("多个角色"));

        // 检定建议、行动选项与 chips
        assert_eq!(world.suggestions.len(), 2);
        assert_eq!(world.suggestions[0].label(), "观察门锁");
        assert_eq!(world.table_chips, vec!["观察门锁", "硬闯", "推开木门"]);
    }

    #[test]
    fn command_service_and_wire_calls_cover_all_14_methods_and_prompt_consumption() {
        let (sheets, data) = sample_sheets();
        let stat = json!({ "角色": { "艾拉": { "敏捷": 60 } } });
        let world = DiceWorld::of(&sheets, &data, Some(&stat));
        let service = DiceService::new();

        // 运行建议命令（Check + Fixed）
        let check_res = service
            .command("chat-1", &world.book, "检定 艾拉 侦查 难度=困难")
            .unwrap();
        assert!(check_res.text.contains("目标值 75（记录表）"));
        let fixed_res = service.command("chat-1", &world.book, "必成").unwrap();
        assert!(fixed_res.text.contains("必定成功"));

        // 未消费前 prompt_note 非空且不重；consume 后清空；别的 chat 不受影响
        let roll_other = service.roll("chat-2", "1d6").unwrap();
        assert!(roll_other.total >= 1);
        let note = service.prompt_note("chat-1").unwrap();
        assert!(note.contains("【本轮掷骰】"));
        assert!(note.contains("侦查：1d100="));
        assert!(note.contains("必定成功"));
        service.consume("chat-1");
        assert!(service.prompt_note("chat-1").is_none());
        assert!(service.prompt_note("chat-2").is_some());

        // 通过 AcuDice.* 线协议调用覆盖接口
        let info = call_method(&service, "chat-1", "AcuDice.info", &Map::new(), &world).unwrap();
        assert_eq!(info["version"], VERSION);
        assert_eq!(info["mvu"], true);

        let val = call_method(
            &service,
            "chat-1",
            "AcuDice.getAttributeValue",
            json!({ "name": "艾拉", "attribute": "侦查" })
                .as_object()
                .unwrap(),
            &world,
        )
        .unwrap();
        assert_eq!(val, json!(75));

        let missing = call_method(
            &service,
            "chat-1",
            "AcuDice.getAttributeValue",
            json!({ "name": "艾拉", "attribute": "不存在" })
                .as_object()
                .unwrap(),
            &world,
        )
        .unwrap();
        assert_eq!(missing, Value::Null);

        let contest_res = call_method(
            &service,
            "chat-1",
            "AcuDice.contest",
            json!({
                "left": { "name": "艾拉", "attribute": "侦查" },
                "right": { "name": "守卫", "attribute": "力量" },
                "rule": "initiator_win"
            })
            .as_object()
            .unwrap(),
            &world,
        )
        .unwrap();
        assert!(contest_res["message"]
            .as_str()
            .unwrap()
            .contains("对抗检定"));

        assert!(call_method(
            &service,
            "chat-1",
            "AcuDice.getLatestCheck",
            &Map::new(),
            &world
        )
        .unwrap()
        .is_object());
        assert!(call_method(
            &service,
            "chat-1",
            "AcuDice.getLatestContest",
            &Map::new(),
            &world
        )
        .unwrap()
        .is_object());
        assert_eq!(
            call_method(&service, "chat-1", "AcuDice.clear", &Map::new(), &world).unwrap(),
            Value::Bool(true)
        );
        assert_eq!(
            call_method(
                &service,
                "chat-1",
                "AcuDice.getHistory",
                &Map::new(),
                &world
            )
            .unwrap(),
            json!([])
        );
    }

    #[test]
    fn roll_formula_boundaries_fudge_and_errors() {
        assert!(roll("").is_err());
        assert!(roll("0d6").is_err());
        assert!(roll("201d6").is_err());
        assert!(roll("1d1001").is_err());
        assert!(roll("10/0").is_err());
        assert!(roll("2d6+").is_err());

        let fudge = roll("4df").unwrap();
        assert_eq!(fudge.dice.len(), 4);
        assert!(fudge.dice.iter().all(|&d| (-1..=1).contains(&d)));
        assert_eq!(fudge.total, fudge.dice.iter().sum::<i32>());

        let drop_low = roll("4d6dl1").unwrap();
        assert_eq!(drop_low.dice.len(), 4);
        assert_eq!(drop_low.kept.len(), 3);

        let pct = roll("d%").unwrap();
        assert_eq!(pct.sides, vec![100]);
        assert!((1..=100).contains(&pct.total));
    }

    #[test]
    fn command_parsing_and_coc_difficulty_boundaries() {
        let empty = parse_command("   ");
        assert!(empty.is_err());
        let bad_verb = parse_command("攻击 哥布林");
        assert!(bad_verb.is_err());
        let missing_attr = parse_command("检定   ");
        assert!(missing_attr.is_err());
        let bad_contest = parse_command("对抗 艾拉 侦查");
        assert!(bad_contest.is_err());

        let parsed = parse_command("检定 艾拉 侦查 难度=极难").unwrap();
        assert_eq!(
            parsed,
            DiceCommand::Check {
                name: "艾拉".into(),
                attribute: "侦查".into(),
                difficulty: Some("极难".into()),
            }
        );

        let contest = parse_command("对抗 艾拉 侦查 vs 守卫 潜行").unwrap();
        assert!(matches!(contest, DiceCommand::Contest { .. }));

        // 检查非法 target/modifier/criteria/rule 与 COC/DND 边界
        assert!(check(CheckParams {
            target: 200_000,
            ..Default::default()
        })
        .is_err());
        assert!(check(CheckParams {
            modifier: 20_000,
            ..Default::default()
        })
        .is_err());
        assert!(check(CheckParams {
            criteria: Some("invalid"),
            ..Default::default()
        })
        .is_err());
        assert!(check(CheckParams {
            rule: Some("unknown"),
            ..Default::default()
        })
        .is_err());

        let mut rng = StdRng::seed_from_u64(42);
        let coc_chk = check_with(
            CheckParams {
                dice_type: "1d100",
                target: 60,
                modifier: 0,
                criteria: None,
                rule: Some("coc"),
                attribute: Some("侦查"),
            },
            &mut rng,
        )
        .unwrap();
        assert_eq!(coc_chk.rule, "coc");
        assert!(!coc_chk.outcome_id.is_empty());

        let dnd_chk = check_with(
            CheckParams {
                dice_type: "1d20",
                target: 15,
                modifier: 3,
                criteria: None,
                rule: Some("dnd"),
                attribute: Some("察觉"),
            },
            &mut rng,
        )
        .unwrap();
        assert_eq!(dnd_chk.rule, "dnd");
        assert_eq!(command_modifier_of(Some("困难")), -20);
        assert!(knows_difficulty(Some("极难")));
    }

    #[test]
    fn empty_book_and_service_missing_chat_handling() {
        let empty = DiceWorld::default();
        assert!(!empty.has_tables());
        assert!(empty.book.roster().is_empty());
        assert_eq!(empty.book.value("艾拉", "侦查").unwrap(), None);

        let service = DiceService::new();
        assert!(service.prompt_note("missing").is_none());
        let clear_res =
            call_method(&service, "missing", "AcuDice.clear", &Map::new(), &empty).unwrap();
        assert_eq!(clear_res, Value::Bool(true));
    }
}
