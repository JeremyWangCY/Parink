//! Parink 便携核心的 EJS 受控子集渲染器（对齐 Kotlin `dev.gorp.app.chat.EjsAuxiliary`）。
//!
//! # 行为基线（以 Kotlin 为准，不自创语义）
//!
//! - 一次任务自带上下文（变量快照、人物卡字段、世界书条目、正文），输入文本进、渲染文本出；
//! - 渲染失败（子集外脚本、表达式错误、输出里仍残留 `<%`）按 [`plain`] 静态降级，
//!   绝不把 `<% ... %>` 源码交给模型；
//! - 模板里的 `setvar` 只改本次任务内存里的变量副本：结果随 [`TemplateResult.variables`]
//!   带回，但调用方**不得写回持久状态**。对齐 Kotlin `EjsAuxiliary` 注释：辅助阶段/查书工具
//!   是只读的，沙箱里的 setvar 只改这次任务自己的副本，不写楼层变量、不写全局变量；
//! - `activewi` 拉进来的条目 uid 只进 [`TemplateResult.activated`] 作为**只读参考**，
//!   不改正文的激活状态（对齐 Kotlin：`activated` 只用来把被拉进来的条目给辅助阶段看）。
//!
//! # 选型说明
//!
//! 完整 ST-Prompt-Template 运行时（`lodash.min.js` + `ejs.js` + `runtime.js`，原样留在
//! `core/assets/template/` 作基线参照）依赖 `ejs.compile` 动态 `new Function`、Promise 链与
//! 完整 JS 语义。core 同时面向 Windows 与 Android 便携构建，本次未引入 boa_engine / quickjs 等
//! 纯 Rust JS 引擎：编译体积、ICU 依赖、Android NDK 工具链风险，以及动态函数构造在各引擎里的
//! 保真度都没有在本环境验证过。本模块实现 Kotlin 点名要求的受控子集：
//! `<% if %>` / `<% else if %>` / `<% else %>`、`<%= %>` / `<%- %>` 输出、`<%# %>` 注释、
//! `setvar` / `getvar` / `incvar` / `decvar`、`activewi`、`getwi`、`define`；子集之外的脚本
//! （`const`、`_.get`、`_.random`、`JSON.stringify`、多行语句块等）按失败降级为静态文字，
//! 与 Kotlin 沙箱报错后的 `plain` 兜底一致。正文生成路径仍走桌面隐藏 webview 里的完整 JS 沙箱
//! （`desktop/src-tauri/src/sandbox.rs`），本渲染器只覆盖辅助阶段、查书工具与书页注入三段。

use std::collections::{HashMap, HashSet};

use regex::Regex;

use crate::model::WorldEntry;

/// 查书工具读到一条降级后什么也不剩的条目时给模型的占位（照抄 Kotlin `EjsAuxiliary.OMITTED`）。
pub const OMITTED: &str = "（模板渲染失败，这段内容暂时无法读取）";

/// 辅助阶段跑模板时告诉模板的 runType（对齐 Kotlin `EjsAuxiliary.RUN_TYPE`）。
pub const RUN_TYPE: &str = "preparation";

// ---------- 公开上下文与结果 ----------

/// 世界书条目（模板 `activewi` / `getwi` 可见的形状，对齐 Kotlin `TemplateEntry`）。
#[derive(Debug, Clone, Default)]
pub struct EjsEntry {
    pub uid: i64,
    pub comment: String,
    pub content: String,
}

impl From<&WorldEntry> for EjsEntry {
    fn from(entry: &WorldEntry) -> Self {
        Self {
            uid: entry.id.unwrap_or_default(),
            comment: entry.comment.clone(),
            content: crate::worldbook::content(entry),
        }
    }
}

/// 一条正文（模板能看到的最近楼层，对齐 Kotlin `TemplateMessage`）。
#[derive(Debug, Clone, Default)]
pub struct EjsMessage {
    pub role: String,
    pub text: String,
}

/// 一次模板任务的只读上下文。变量是调用方给的快照；本模块不持有、也不写任何持久存储。
#[derive(Debug, Clone, Default)]
pub struct EjsContext {
    pub user_name: String,
    pub char_name: String,
    /// 合并后的变量快照（global + local + message），字符串值。
    pub variables: HashMap<String, String>,
    /// 人物卡字段（name / description / personality / scenario / ...），供模板直接取值。
    pub card: HashMap<String, String>,
    pub entries: Vec<EjsEntry>,
    pub history: Vec<EjsMessage>,
}

impl EjsContext {
    pub fn new(user_name: &str, char_name: &str) -> Self {
        Self {
            user_name: user_name.to_owned(),
            char_name: char_name.to_owned(),
            ..Self::default()
        }
    }
}

/// 批量渲染结果（对齐 Kotlin `EjsAuxiliary.Rendered` / `TemplateResult`）。
#[derive(Debug, Clone, Default)]
pub struct TemplateResult {
    /// 编号 -> 渲染文本；失败条目为降级后的静态文字。
    pub texts: HashMap<String, String>,
    pub errors: Vec<String>,
    /// 渲染失败、按 [`plain`] 降级的编号。
    pub failed: HashSet<String>,
    /// `activewi` 只读拉进来的条目 uid（去重、保持顺序）。
    pub activated: Vec<i64>,
    /// 本次任务内存里被 `setvar` 改过的变量快照；调用方**不得**落盘。
    pub variables: HashMap<String, String>,
}

impl TemplateResult {
    /// 查书工具用（对齐 Kotlin `Rendered.forTool`）：失败且降级后为空白的编号给 [`OMITTED`]
    /// 占位；模板本来就渲染成空的保持空；未失败的文本原样保留。
    pub fn for_tool(&self) -> HashMap<String, String> {
        self.texts
            .iter()
            .map(|(id, text)| {
                let replacement = if self.failed.contains(id) && text.trim().is_empty() {
                    OMITTED.to_owned()
                } else {
                    text.clone()
                };
                (id.clone(), replacement)
            })
            .collect()
    }
}

/// 文本里是否还带 EJS 标签（对齐 Kotlin `EjsAuxiliary.hasEjs`）。
pub fn has_ejs(text: &str) -> bool {
    text.contains("<%")
}

const TAG: &str = r"<%[\s\S]*?%>";
/// 控制流：花括号或 JS 流程关键字（照抄 Kotlin `EjsAuxiliary.FLOW`）。
const FLOW: &str =
    r"[\{\}]|\b(if|else|for|while|do|switch|case|try|catch|finally|function|return)\b|=>";
/// 输出标签（= / -）与注释（#）只是一个值，去掉不影响前后文；其余是脚本。
const OUTPUT: [char; 3] = ['=', '-', '#'];

/// 渲染不了时的静态降级（照抄 Kotlin `EjsAuxiliary.plain`）：
/// - 只有输出标签 / 注释时，去掉标签、保留静态文字；
/// - 带控制流（标签里有花括号、if/for 等）或有未闭合标签时，各分支静态文字拼在一起会自相矛盾，
///   整条返回空串（不注入）。
pub fn plain(text: &str) -> String {
    if !has_ejs(text) {
        return text.to_owned();
    }
    let tag_re = Regex::new(TAG).expect("EJS 标签正则固定可编译");
    let stripped = tag_re.replace_all(text, "");
    if has_ejs(&stripped) {
        return String::new();
    }
    let flow_re = Regex::new(FLOW).expect("EJS 控制流正则固定可编译");
    let any_flow = tag_re.find_iter(text).any(|hit| {
        let mut body = hit.as_str();
        body = &body[2..body.len() - 2];
        if let Some(rest) = body.strip_prefix('_') {
            body = rest;
        }
        let first = body.chars().next();
        !first.map(|ch| OUTPUT.contains(&ch)).unwrap_or(false) && flow_re.is_match(body)
    });
    if any_flow {
        return String::new();
    }
    stripped.trim().to_owned()
}

/// 批量渲染一组文本（对齐 Kotlin `EjsAuxiliary.render`）：
/// 不含 EJS 的原样返回；含 EJS 的逐个渲染，失败记错误并进 [`TemplateResult.failed`]，降级为静态文字。
pub fn render(texts: &[(String, String)], ctx: &mut EjsContext) -> TemplateResult {
    let mut result = TemplateResult::default();
    if texts.is_empty() {
        return result;
    }
    let pending = texts.iter().any(|(_, text)| has_ejs(text));
    if !pending {
        for (id, text) in texts {
            result.texts.insert(id.clone(), text.clone());
        }
        return result;
    }

    let mut eval = Eval::new(ctx);
    for (id, text) in texts {
        if !has_ejs(text) {
            result.texts.insert(id.clone(), text.clone());
            continue;
        }
        match eval.render_one(text) {
            Ok(out) => {
                if has_ejs(&out) {
                    result
                        .errors
                        .push(format!("{id}：渲染失败，按静态文字降级"));
                    result.failed.insert(id.clone());
                    result.texts.insert(id.clone(), plain(text));
                } else {
                    result.texts.insert(id.clone(), out);
                }
            }
            Err(error) => {
                result.errors.push(format!("{id}：{error}"));
                result.failed.insert(id.clone());
                result.texts.insert(id.clone(), plain(text));
            }
        }
    }
    result.activated = eval.activated;
    // setvar 产物只回内存副本；持久化由调用方决定，本模块不碰 Store。
    result.variables = eval.cache;
    result
}

/// 查书工具路径的便捷入口：渲染后直接给 [`TemplateResult::for_tool`] 的占位结果。
pub fn render_for_tool(
    texts: &[(String, String)],
    ctx: &mut EjsContext,
) -> HashMap<String, String> {
    render(texts, ctx).for_tool()
}

// ---------- 内部取值 ----------

#[derive(Debug, Clone, PartialEq)]
enum Value {
    Null,
    Bool(bool),
    Num(f64),
    Str(String),
}

impl Value {
    fn display(&self) -> String {
        match self {
            Value::Null => String::new(),
            Value::Bool(true) => "true".to_owned(),
            Value::Bool(false) => "false".to_owned(),
            Value::Num(number) => number_display(*number),
            Value::Str(text) => text.clone(),
        }
    }

    fn truthy(&self) -> bool {
        match self {
            Value::Null => false,
            Value::Bool(bool) => *bool,
            Value::Num(number) => *number != 0.0,
            Value::Str(text) => !text.is_empty(),
        }
    }

    fn as_num(&self) -> Option<f64> {
        match self {
            Value::Num(number) => Some(*number),
            Value::Str(text) => text.trim().parse::<f64>().ok(),
            _ => None,
        }
    }

    fn loose_eq(&self, other: &Value) -> bool {
        self.display() == other.display()
    }

    fn strict_eq(&self, other: &Value) -> bool {
        match (self, other) {
            (Value::Null, Value::Null) => true,
            (Value::Bool(a), Value::Bool(b)) => a == b,
            (Value::Num(a), Value::Num(b)) => a == b,
            (Value::Str(a), Value::Str(b)) => a == b,
            _ => false,
        }
    }
}

fn number_display(number: f64) -> String {
    if number == number.floor() && number.is_finite() {
        format!("{}", number as i64)
    } else {
        number.to_string()
    }
}

fn escape_html(text: &str) -> String {
    let mut out = String::new();
    for ch in text.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            _ => out.push(ch),
        }
    }
    out
}

// ---------- 标签切分 ----------

#[derive(Debug, Clone)]
enum Token {
    Text(String),
    Out { expr: String, raw: bool },
    Comment,
    If { cond: String },
    ElseIf { cond: String },
    Else,
    End,
    Stmt(String),
}

fn trim_trailing_ws(text: &mut String) {
    while text.ends_with(char::is_whitespace) {
        text.pop();
    }
}

fn trim_leading_ws(text: &mut String) {
    let count = text.chars().take_while(|ch| ch.is_whitespace()).count();
    text.drain(..count);
}

fn tokenize(text: &str) -> Vec<Token> {
    let mut tokens = Vec::new();
    let mut rest = text;
    let mut pending_right_trim = false;
    while let Some(start) = rest.find("<%") {
        let before = &rest[..start];
        if !before.is_empty() {
            let mut before = before.to_owned();
            if pending_right_trim {
                trim_leading_ws(&mut before);
            }
            tokens.push(Token::Text(before));
        }
        let Some(rel_end) = rest[start..].find("%>") else {
            // 未闭合标签：整段当静态文字，交给 plain() 按未闭合降级。
            tokens.push(Token::Text(rest.to_owned()));
            return tokens;
        };
        let end = start + rel_end;
        let body = &rest[start + 2..end];
        rest = &rest[end + 2..];

        let (left_trim, body) = body
            .strip_prefix('_')
            .map(|inner| (true, inner))
            .unwrap_or((false, body));
        let (right_trim, body) = body
            .strip_suffix('_')
            .map(|inner| (true, inner))
            .unwrap_or((false, body));
        if left_trim {
            if let Some(Token::Text(last)) = tokens.last_mut() {
                trim_trailing_ws(last);
            }
        }
        pending_right_trim = right_trim;
        tokens.push(classify(body));
    }
    if !rest.is_empty() {
        let mut rest = rest.to_owned();
        if pending_right_trim {
            trim_leading_ws(&mut rest);
        }
        tokens.push(Token::Text(rest));
    }
    tokens
}

fn strip_if_cond(trimmed: &str, prefix: &str) -> Option<String> {
    let after = trimmed.strip_prefix(prefix)?.trim_start();
    let cond = if let Some(open) = after.find('(') {
        let close = after.rfind(')')?;
        if close <= open {
            return None;
        }
        after[open + 1..close].trim().to_owned()
    } else {
        after.trim_end_matches('{').trim().to_owned()
    };
    Some(cond)
}

fn classify(body: &str) -> Token {
    let trimmed = body.trim();
    let mut chars = trimmed.chars();
    match chars.next() {
        Some('=') => Token::Out {
            expr: trimmed[1..].trim().to_owned(),
            raw: false,
        },
        Some('-') => Token::Out {
            expr: trimmed[1..].trim().to_owned(),
            raw: true,
        },
        Some('#') => Token::Comment,
        _ => {
            // 复合写法 `} else {` / `} else if (x) {`：先剥开头的 `}` 再识别 else 分支。
            let inner = trimmed.trim_start_matches('}').trim_start();
            if let Some(cond) = strip_if_cond(inner, "else if") {
                Token::ElseIf { cond }
            } else if inner == "else" || inner.starts_with("else {") {
                Token::Else
            } else if trimmed.starts_with('}') {
                Token::End
            } else if let Some(cond) = strip_if_cond(trimmed, "if") {
                Token::If { cond }
            } else if trimmed == "else" || trimmed.starts_with("else {") {
                Token::Else
            } else {
                Token::Stmt(trimmed.to_owned())
            }
        }
    }
}

// ---------- 求值器 ----------

struct Eval<'a> {
    ctx: &'a mut EjsContext,
    /// 本次任务内存里的工作副本变量（setvar 只写这里）。
    cache: HashMap<String, String>,
    defines: HashMap<String, String>,
    activated: Vec<i64>,
}

impl<'a> Eval<'a> {
    fn new(ctx: &'a mut EjsContext) -> Self {
        let cache = ctx.variables.clone();
        Self {
            ctx,
            cache,
            defines: HashMap::new(),
            activated: Vec::new(),
        }
    }

    fn render_one(&mut self, text: &str) -> Result<String, String> {
        let tokens = tokenize(text);
        let mut pos = 0usize;
        let mut out = String::new();
        self.eval_block(&tokens, &mut pos, &mut out)?;
        Ok(out)
    }

    fn eval_block(
        &mut self,
        tokens: &[Token],
        pos: &mut usize,
        out: &mut String,
    ) -> Result<(), String> {
        while *pos < tokens.len() {
            match &tokens[*pos] {
                Token::Text(text) => {
                    out.push_str(text);
                    *pos += 1;
                }
                Token::Comment => {
                    *pos += 1;
                }
                Token::Out { expr, raw } => {
                    let value = self.eval_expr(expr)?;
                    let text = value.display();
                    out.push_str(&if *raw { text } else { escape_html(&text) });
                    *pos += 1;
                }
                Token::If { .. } => self.eval_if_chain(tokens, pos, out)?,
                Token::ElseIf { .. } | Token::Else | Token::End => return Ok(()),
                Token::Stmt(body) => {
                    self.exec_stmt(body)?;
                    *pos += 1;
                }
            }
        }
        Ok(())
    }

    /// 求值 `if / else if / else` 链；进入时 `pos` 指向 `If`，结束后越过匹配的 `End`。
    fn eval_if_chain(
        &mut self,
        tokens: &[Token],
        pos: &mut usize,
        out: &mut String,
    ) -> Result<(), String> {
        let mut matched = false;
        loop {
            let cond = match &tokens[*pos] {
                Token::If { cond } | Token::ElseIf { cond } => cond.clone(),
                Token::Else => {
                    *pos += 1;
                    if !matched {
                        let mut branch = String::new();
                        self.eval_branch(tokens, pos, &mut branch)?;
                        out.push_str(&branch);
                    } else {
                        self.skip_body(tokens, pos)?;
                    }
                    self.consume_end(tokens, pos);
                    return Ok(());
                }
                Token::End => {
                    *pos += 1;
                    return Ok(());
                }
                _ => return Ok(()),
            };
            let truthy = self.eval_expr(&cond)?.truthy();
            *pos += 1;
            if truthy {
                matched = true;
                let mut branch = String::new();
                self.eval_branch(tokens, pos, &mut branch)?;
                out.push_str(&branch);
            } else {
                self.skip_branch(tokens, pos)?;
            }
            match &tokens[*pos] {
                Token::ElseIf { .. } => continue,
                Token::Else => continue,
                Token::End => {
                    *pos += 1;
                    return Ok(());
                }
                _ => return Ok(()),
            }
        }
    }

    /// 求值当前分支正文，直到链上的 `else if` / `else` / `}`（当前深度）。
    fn eval_branch(
        &mut self,
        tokens: &[Token],
        pos: &mut usize,
        out: &mut String,
    ) -> Result<(), String> {
        let mut depth = 0usize;
        while *pos < tokens.len() {
            match &tokens[*pos] {
                Token::If { .. } => {
                    depth += 1;
                    self.eval_if_chain(tokens, pos, out)?;
                }
                Token::ElseIf { .. } | Token::Else => {
                    if depth == 0 {
                        return Ok(());
                    }
                    *pos += 1;
                }
                Token::End => {
                    if depth == 0 {
                        return Ok(());
                    }
                    depth -= 1;
                    *pos += 1;
                }
                Token::Text(text) => {
                    out.push_str(text);
                    *pos += 1;
                }
                Token::Comment => {
                    *pos += 1;
                }
                Token::Out { expr, raw } => {
                    let value = self.eval_expr(expr)?;
                    let text = value.display();
                    out.push_str(&if *raw { text } else { escape_html(&text) });
                    *pos += 1;
                }
                Token::Stmt(body) => {
                    self.exec_stmt(body)?;
                    *pos += 1;
                }
            }
        }
        Ok(())
    }

    /// 跳过已命中链上 else 分支的正文，直到匹配的 `End`（当前深度）。
    fn skip_body(&mut self, tokens: &[Token], pos: &mut usize) -> Result<(), String> {
        let mut depth = 0usize;
        while *pos < tokens.len() {
            match &tokens[*pos] {
                Token::If { .. } => depth += 1,
                Token::End => {
                    if depth == 0 {
                        return Ok(());
                    }
                    depth -= 1;
                }
                _ => {}
            }
            *pos += 1;
        }
        Ok(())
    }

    /// 跳过未命中分支的正文，直到链上的控制标签（当前深度）。
    fn skip_branch(&mut self, tokens: &[Token], pos: &mut usize) -> Result<(), String> {
        let mut depth = 0usize;
        while *pos < tokens.len() {
            match &tokens[*pos] {
                Token::If { .. } => depth += 1,
                Token::ElseIf { .. } | Token::Else => {
                    if depth == 0 {
                        return Ok(());
                    }
                }
                Token::End => {
                    if depth == 0 {
                        return Ok(());
                    }
                    depth -= 1;
                }
                _ => {}
            }
            *pos += 1;
        }
        Ok(())
    }

    fn consume_end(&mut self, tokens: &[Token], pos: &mut usize) {
        if matches!(tokens.get(*pos), Some(Token::End)) {
            *pos += 1;
        }
    }

    // ---------- 语句 ----------

    fn exec_stmt(&mut self, body: &str) -> Result<(), String> {
        let body = body.trim().trim_end_matches(';').trim();
        let Some(call) = parse_call(body) else {
            return Err(format!("不支持的模板语句：{}", truncate(body)));
        };
        match call.name.as_str() {
            "setvar" | "setLocalVar" | "setGlobalVar" | "setMessageVar" => {
                let (key, value) = call_key_value(&call)?;
                self.cache.insert(key, value.display());
            }
            "getvar" | "getLocalVar" | "getGlobalVar" | "getMessageVar" => {
                // 只读取值，语句位置丢弃结果；不写缓存。
            }
            "incvar" | "incLocalVar" | "incGlobalVar" | "incMessageVar" => {
                let (key, delta) = call_key_number(&call, 1.0)?;
                let current = self
                    .cache
                    .get(&key)
                    .and_then(|v| v.parse::<f64>().ok())
                    .unwrap_or(0.0);
                self.cache.insert(key, number_display(current + delta));
            }
            "decvar" | "decLocalVar" | "decGlobalVar" | "decMessageVar" => {
                let (key, delta) = call_key_number(&call, 1.0)?;
                let current = self
                    .cache
                    .get(&key)
                    .and_then(|v| v.parse::<f64>().ok())
                    .unwrap_or(0.0);
                self.cache.insert(key, number_display(current - delta));
            }
            "activewi" | "activateWorldInfo" => {
                self.activewi(&call.args)?;
            }
            "getwi" | "getWorldInfo" => {
                // 只读查条目，语句位置丢弃结果。
            }
            "define" => {
                let (key, value) = call_key_value(&call)?;
                self.defines.insert(key, value.display());
            }
            "getchr" | "getchar" | "getChara" | "getprp" | "getPresetPrompt" | "getqr" => {}
            other => return Err(format!("不支持的模板函数：{other}")),
        }
        Ok(())
    }

    fn activewi(&mut self, args: &[Value]) -> Result<Value, String> {
        // activewi(world?, uid|title)：子集里 world 参数忽略，按 uid 数字或评论名匹配。
        let target = match args.len() {
            1 => &args[0],
            2 => &args[1],
            _ => return Err("activewi 参数不足".to_owned()),
        };
        let found = match target {
            Value::Num(uid) => self
                .ctx
                .entries
                .iter()
                .find(|entry| entry.uid == *uid as i64),
            Value::Str(title) => self
                .ctx
                .entries
                .iter()
                .find(|entry| entry.comment == *title)
                .or_else(|| {
                    self.ctx
                        .entries
                        .iter()
                        .find(|entry| entry.uid.to_string() == *title)
                }),
            _ => None,
        };
        let Some(entry) = found else {
            return Ok(Value::Null);
        };
        let uid = entry.uid;
        if !self.activated.contains(&uid) {
            self.activated.push(uid);
        }
        Ok(Value::Str(entry.content.clone()))
    }

    // ---------- 表达式 ----------

    fn lookup(&self, name: &str) -> Value {
        match name {
            "userName" | "user" | "name1" => return Value::Str(self.ctx.user_name.clone()),
            "charName" | "char" | "bot" | "name2" | "assistantName" => {
                return Value::Str(self.ctx.char_name.clone());
            }
            _ => {}
        }
        if let Some(value) = self.cache.get(name) {
            return Value::Str(value.clone());
        }
        if let Some(value) = self.ctx.card.get(name) {
            return Value::Str(value.clone());
        }
        if let Some(value) = self.defines.get(name) {
            return Value::Str(value.clone());
        }
        if name.contains('.') {
            let last = name.rsplit('.').next().unwrap_or(name);
            if let Some(value) = self.cache.get(last) {
                return Value::Str(value.clone());
            }
            if let Some(value) = self.ctx.card.get(last) {
                return Value::Str(value.clone());
            }
        }
        Value::Null
    }

    fn eval_expr(&mut self, src: &str) -> Result<Value, String> {
        let mut parser = ExprParser {
            chars: src.chars().collect(),
            pos: 0,
            eval: self,
        };
        let value = parser.parse_or()?;
        parser.skip_ws();
        if parser.pos != parser.chars.len() {
            return Err(format!("表达式无法解析：{src}"));
        }
        Ok(value)
    }
}

fn truncate(text: &str) -> String {
    let chars: Vec<char> = text.chars().collect();
    if chars.len() <= 24 {
        text.to_owned()
    } else {
        let mut head: String = chars.into_iter().take(24).collect();
        head.push('…');
        head
    }
}

struct Call {
    name: String,
    args: Vec<Value>,
}

/// 解析 `name(arg, arg)` 形式的语句调用；参数按常量/标识符求值。
fn parse_call(body: &str) -> Option<Call> {
    let open = body.find('(')?;
    let close = body.rfind(')')?;
    if close <= open {
        return None;
    }
    let name = body[..open].trim().to_owned();
    if name.is_empty() {
        return None;
    }
    let args = split_args(&body[open + 1..close]);
    Some(Call { name, args })
}

fn split_args(input: &str) -> Vec<Value> {
    let mut args = Vec::new();
    let mut depth = 0i32;
    let mut current = String::new();
    let mut in_string: Option<char> = None;
    for ch in input.chars() {
        match in_string {
            Some(quote) => {
                current.push(ch);
                if ch == '\\' {
                    continue;
                }
                if ch == quote {
                    in_string = None;
                }
            }
            None => match ch {
                '(' | '[' | '{' => {
                    depth += 1;
                    current.push(ch);
                }
                ')' | ']' | '}' => {
                    depth -= 1;
                    current.push(ch);
                }
                ',' if depth == 0 => {
                    args.push(constant_value(current.trim()));
                    current.clear();
                }
                '\'' | '"' => {
                    in_string = Some(ch);
                    current.push(ch);
                }
                _ => current.push(ch),
            },
        }
    }
    if !current.trim().is_empty() {
        args.push(constant_value(current.trim()));
    }
    args
}

/// 参数常量：字符串、数字、布尔、null；标识符/复杂表达式留给求值器之外的语句用 Null。
fn constant_value(raw: &str) -> Value {
    let trimmed = raw.trim();
    match trimmed {
        "true" => Value::Bool(true),
        "false" => Value::Bool(false),
        "null" | "undefined" | "" => Value::Null,
        _ => {
            if let Some(text) = parse_string(trimmed) {
                Value::Str(text)
            } else if let Ok(number) = trimmed.parse::<f64>() {
                Value::Num(number)
            } else {
                Value::Null
            }
        }
    }
}

fn parse_string(raw: &str) -> Option<String> {
    let mut chars = raw.chars();
    let quote = chars.next()?;
    if quote != '\'' && quote != '"' {
        return None;
    }
    let body = raw[1..raw.len() - 1].to_owned();
    Some(
        body.replace("\\n", "\n")
            .replace("\\t", "\t")
            .replace("\\'", "'")
            .replace("\\\"", "\""),
    )
}

fn call_key_value(call: &Call) -> Result<(String, Value), String> {
    let key = match call.args.first() {
        Some(Value::Str(key)) => key.clone(),
        Some(Value::Null) => return Err("setvar 缺少变量名".to_owned()),
        Some(other) => other.display(),
        None => return Err("setvar 参数不足".to_owned()),
    };
    let value = call.args.get(1).cloned().unwrap_or(Value::Null);
    Ok((key, value))
}

fn call_key_number(call: &Call, default: f64) -> Result<(String, f64), String> {
    let (key, _value) = call_key_value(call)?;
    let number = match call.args.get(1) {
        Some(Value::Num(number)) => *number,
        Some(Value::Str(text)) => text.trim().parse::<f64>().unwrap_or(default),
        _ => default,
    };
    Ok((key, number))
}

// ---------- 表达式解析器 ----------

struct ExprParser<'a, 'b> {
    chars: Vec<char>,
    pos: usize,
    eval: &'a mut Eval<'b>,
}

impl<'a, 'b> ExprParser<'a, 'b> {
    fn skip_ws(&mut self) {
        while self.pos < self.chars.len() && self.chars[self.pos].is_whitespace() {
            self.pos += 1;
        }
    }

    fn peek(&self) -> Option<char> {
        self.chars.get(self.pos).copied()
    }

    fn parse_or(&mut self) -> Result<Value, String> {
        let mut left = self.parse_and()?;
        loop {
            self.skip_ws();
            if self.match_op("||") {
                let right = self.parse_and()?;
                left = Value::Bool(left.truthy() || right.truthy());
            } else {
                return Ok(left);
            }
        }
    }

    fn parse_and(&mut self) -> Result<Value, String> {
        let mut left = self.parse_eq()?;
        loop {
            self.skip_ws();
            if self.match_op("&&") {
                let right = self.parse_eq()?;
                left = Value::Bool(left.truthy() && right.truthy());
            } else {
                return Ok(left);
            }
        }
    }

    fn parse_eq(&mut self) -> Result<Value, String> {
        let left = self.parse_cmp()?;
        self.skip_ws();
        let op = if self.match_op("===") {
            Some(true)
        } else if self.match_op("!==") {
            Some(false)
        } else if self.match_op("==") {
            Some(true)
        } else if self.match_op("!=") {
            Some(false)
        } else {
            None
        };
        let Some(strict_equal) = op else {
            return Ok(left);
        };
        let right = self.parse_cmp()?;
        let equal = if strict_equal {
            left.strict_eq(&right)
        } else {
            left.loose_eq(&right)
        };
        Ok(Value::Bool(equal))
    }

    fn parse_cmp(&mut self) -> Result<Value, String> {
        let left = self.parse_add()?;
        self.skip_ws();
        let op = if self.match_op("<=") {
            Some("<=")
        } else if self.match_op(">=") {
            Some(">=")
        } else if self.match_op("<") {
            Some("<")
        } else if self.match_op(">") {
            Some(">")
        } else {
            None
        };
        let Some(op) = op else { return Ok(left) };
        let right = self.parse_add()?;
        let result = match (left.as_num(), right.as_num()) {
            (Some(a), Some(b)) => match op {
                "<=" => a <= b,
                ">=" => a >= b,
                "<" => a < b,
                _ => a > b,
            },
            _ => match op {
                "<=" => left.display() <= right.display(),
                ">=" => left.display() >= right.display(),
                "<" => left.display() < right.display(),
                _ => left.display() > right.display(),
            },
        };
        Ok(Value::Bool(result))
    }

    fn parse_add(&mut self) -> Result<Value, String> {
        let mut left = self.parse_unary()?;
        loop {
            self.skip_ws();
            match self.peek() {
                Some('+') => {
                    self.pos += 1;
                    let right = self.parse_unary()?;
                    left = match (left, right) {
                        (Value::Str(a), right) => Value::Str(format!("{a}{}", right.display())),
                        (left, Value::Str(b)) => Value::Str(format!("{}{b}", left.display())),
                        (Value::Num(a), Value::Num(b)) => Value::Num(a + b),
                        (left, right) => {
                            Value::Str(format!("{}{}", left.display(), right.display()))
                        }
                    };
                }
                Some('-') => {
                    self.pos += 1;
                    let right = self.parse_unary()?;
                    let number = match (left.as_num(), right.as_num()) {
                        (Some(a), Some(b)) => Some(a - b),
                        _ => None,
                    };
                    left = match number {
                        Some(number) => Value::Num(number),
                        None => Value::Str(format!("{}-{}", left.display(), right.display())),
                    };
                }
                _ => return Ok(left),
            }
        }
    }

    fn parse_unary(&mut self) -> Result<Value, String> {
        self.skip_ws();
        if self.peek() == Some('!') {
            self.pos += 1;
            let value = self.parse_unary()?;
            return Ok(Value::Bool(!value.truthy()));
        }
        if self.peek() == Some('-') {
            self.pos += 1;
            let value = self.parse_unary()?;
            return Ok(match value.as_num() {
                Some(number) => Value::Num(-number),
                None => Value::Null,
            });
        }
        self.parse_primary()
    }

    fn parse_primary(&mut self) -> Result<Value, String> {
        self.skip_ws();
        let Some(ch) = self.peek() else {
            return Err("表达式为空".to_owned());
        };
        if ch == '(' {
            self.pos += 1;
            let value = self.parse_or()?;
            self.skip_ws();
            if self.peek() == Some(')') {
                self.pos += 1;
            }
            return Ok(value);
        }
        if ch == '\'' || ch == '"' {
            return self.parse_literal_string();
        }
        if ch.is_ascii_digit() {
            return self.parse_number();
        }
        // 标识符 / 调用 / 成员链 / 三元
        let ident = self.read_identifier();
        let mut name = ident;
        self.skip_ws();
        if self.peek() == Some('(') {
            let args = self.parse_args_list()?;
            let value = self.eval_call(&name, &args)?;
            // 成员链接在调用结果上：子集只取字符串字段名，不再二次解析。
            return Ok(value);
        }
        // 成员链：name.field.sub
        while self.peek() == Some('.') {
            self.pos += 1;
            let field = self.read_identifier();
            name = format!("{name}.{field}");
        }
        let value = self.eval.lookup(&name);
        self.skip_ws();
        if self.peek() == Some('?') {
            self.pos += 1;
            let then = self.parse_or()?;
            self.skip_ws();
            if self.peek() == Some(':') {
                self.pos += 1;
                let otherwise = self.parse_or()?;
                return Ok(if value.truthy() { then } else { otherwise });
            }
            return Err("三元表达式缺少 : 分支".to_owned());
        }
        Ok(value)
    }

    fn parse_literal_string(&mut self) -> Result<Value, String> {
        let quote = self.peek().unwrap();
        self.pos += 1;
        let mut text = String::new();
        while let Some(ch) = self.peek() {
            if ch == '\\' {
                self.pos += 1;
                let Some(escape) = self.peek() else { break };
                text.push(match escape {
                    'n' => '\n',
                    't' => '\t',
                    '\\' => '\\',
                    _ => escape,
                });
                self.pos += 1;
                continue;
            }
            if ch == quote {
                self.pos += 1;
                return Ok(Value::Str(text));
            }
            text.push(ch);
            self.pos += 1;
        }
        Err("字符串未闭合".to_owned())
    }

    fn parse_number(&mut self) -> Result<Value, String> {
        let start = self.pos;
        while self.pos < self.chars.len()
            && (self.chars[self.pos].is_ascii_digit() || self.chars[self.pos] == '.')
        {
            self.pos += 1;
        }
        let raw: String = self.chars[start..self.pos].iter().collect();
        raw.parse::<f64>()
            .map(Value::Num)
            .map_err(|_| format!("数字无法解析：{raw}"))
    }

    fn read_identifier(&mut self) -> String {
        let start = self.pos;
        while self.pos < self.chars.len() {
            let ch = self.chars[self.pos];
            if ch.is_alphanumeric() || ch == '_' || ch == '$' {
                self.pos += 1;
            } else {
                break;
            }
        }
        self.chars[start..self.pos].iter().collect()
    }

    fn parse_args_list(&mut self) -> Result<Vec<Value>, String> {
        self.skip_ws();
        if self.peek() != Some('(') {
            return Ok(Vec::new());
        }
        self.pos += 1;
        let mut args = Vec::new();
        loop {
            self.skip_ws();
            if self.peek() == Some(')') {
                self.pos += 1;
                return Ok(args);
            }
            let arg = self.parse_or()?;
            args.push(arg);
            self.skip_ws();
            match self.peek() {
                Some(',') => {
                    self.pos += 1;
                }
                Some(')') => {
                    self.pos += 1;
                    return Ok(args);
                }
                _ => return Err("参数列表缺少逗号或右括号".to_owned()),
            }
        }
    }

    fn match_op(&mut self, op: &str) -> bool {
        self.skip_ws();
        let chars: Vec<char> = op.chars().collect();
        if self.pos + chars.len() > self.chars.len() {
            return false;
        }
        if self.chars[self.pos..self.pos + chars.len()] == chars[..] {
            self.pos += chars.len();
            true
        } else {
            false
        }
    }

    fn eval_call(&mut self, name: &str, args: &[Value]) -> Result<Value, String> {
        match name {
            "getvar" | "getLocalVar" | "getGlobalVar" | "getMessageVar" => {
                let key = match args.first() {
                    Some(Value::Str(key)) => key.clone(),
                    Some(other) => other.display(),
                    None => return Err("getvar 缺少变量名".to_owned()),
                };
                Ok(self.eval.lookup(&key))
            }
            "setvar" | "setLocalVar" | "setGlobalVar" | "setMessageVar" => {
                let (key, value) = call_key_value(&Call {
                    name: name.to_owned(),
                    args: args.to_vec(),
                })?;
                self.eval.cache.insert(key, value.display());
                Ok(value)
            }
            "incvar" | "incLocalVar" | "incGlobalVar" | "incMessageVar" => {
                let (key, delta) = call_key_number(
                    &Call {
                        name: name.to_owned(),
                        args: args.to_vec(),
                    },
                    1.0,
                )?;
                let current = self
                    .eval
                    .cache
                    .get(&key)
                    .and_then(|v| v.parse::<f64>().ok())
                    .unwrap_or(0.0);
                let next = current + delta;
                self.eval.cache.insert(key, number_display(next));
                Ok(Value::Num(next))
            }
            "activewi" | "activateWorldInfo" => self.eval.activewi(args),
            "getwi" | "getWorldInfo" => {
                let title = match args.first() {
                    Some(Value::Str(title)) => title.clone(),
                    Some(other) => other.display(),
                    None => return Ok(Value::Null),
                };
                let found = self
                    .eval
                    .ctx
                    .entries
                    .iter()
                    .find(|entry| entry.comment == title)
                    .or_else(|| {
                        self.eval
                            .ctx
                            .entries
                            .iter()
                            .find(|entry| entry.uid.to_string() == title)
                    });
                Ok(match found {
                    Some(entry) => Value::Str(entry.content.clone()),
                    None => Value::Null,
                })
            }
            "define" => {
                let (key, value) = call_key_value(&Call {
                    name: name.to_owned(),
                    args: args.to_vec(),
                })?;
                self.eval.defines.insert(key, value.display());
                Ok(value)
            }
            "JSON" => {
                // 子集不支持 JSON.stringify 链式调用；落到 Null，整条按失败降级。
                Err("子集不支持 JSON 工具函数".to_owned())
            }
            other => Err(format!("不支持的模板函数：{other}")),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ctx(variables: &[(&str, &str)]) -> EjsContext {
        EjsContext {
            user_name: "玩家".into(),
            char_name: "艾琳".into(),
            variables: variables
                .iter()
                .map(|(k, v)| ((*k).to_owned(), (*v).to_owned()))
                .collect(),
            card: HashMap::new(),
            entries: Vec::new(),
            history: Vec::new(),
        }
    }

    #[test]
    fn substitutes_variable_in_output() {
        let mut context = ctx(&[("name", "艾琳")]);
        let result = render(
            &[("wi:0".into(), "你好，<%= name %>！".into())],
            &mut context,
        );
        assert_eq!(result.texts["wi:0"], "你好，艾琳！");
        assert!(result.failed.is_empty());
    }

    #[test]
    fn if_else_picks_branch() {
        let mut context = ctx(&[("mood", "happy")]);
        let happy = render(
            &[(
                "t".into(),
                "<% if (mood === 'happy') { %>开心<% } else { %>难过<% } %>".into(),
            )],
            &mut context,
        );
        assert_eq!(happy.texts["t"], "开心");

        let mut context = ctx(&[("mood", "sad")]);
        let sad = render(
            &[(
                "t".into(),
                "<% if (mood === 'happy') { %>开心<% } else { %>难过<% } %>".into(),
            )],
            &mut context,
        );
        assert_eq!(sad.texts["t"], "难过");
    }

    #[test]
    fn setvar_applies_in_memory_but_not_persisted() {
        let mut context = ctx(&[]);
        let snapshot_before = context.variables.clone();
        let result = render(
            &[(
                "wi:0".into(),
                "<% setvar('hp', 10) %>HP=<%= getvar('hp') %>".into(),
            )],
            &mut context,
        );
        assert_eq!(result.texts["wi:0"], "HP=10");
        // 内存副本里有本次 setvar 的产物……
        assert_eq!(result.variables.get("hp").map(String::as_str), Some("10"));
        // ……但传入的快照（持久状态的投影）没有被写回。
        assert_eq!(context.variables, snapshot_before);
        assert!(!context.variables.contains_key("hp"));
    }

    #[test]
    fn activewi_lists_entry_read_only() {
        let mut context = EjsContext::new("玩家", "艾琳");
        context.entries = vec![EjsEntry {
            uid: 7,
            comment: "码头".into(),
            content: "红砖站台".into(),
        }];
        let result = render(
            &[("wi:0".into(), "<% activewi('码头') %>".into())],
            &mut context,
        );
        assert_eq!(result.activated, vec![7]);
        // 只读参考：条目正文没有被改写。
        assert_eq!(context.entries[0].content, "红砖站台");
    }

    #[test]
    fn failed_template_degrades_and_for_tool_marks_omitted() {
        let mut context = ctx(&[]);
        let result = render(
            &[(
                "wi:0".into(),
                "<% const x = 1 %><% if (x) { %>隐藏设定<% } %>".into(),
            )],
            &mut context,
        );
        assert!(result.failed.contains("wi:0"));
        assert!(result.errors.iter().any(|error| error.contains("wi:0")));
        // 降级后为空白：for_tool 给 OMITTED 占位。
        let tool = result.for_tool();
        assert_eq!(tool["wi:0"], OMITTED);
    }

    #[test]
    fn render_for_tool_replaces_template_on_success() {
        // 工具路径（对齐 Kotlin `StoryTools.renderAll` + `forTool`）：渲染成功时占位文本被替换。
        let mut context = ctx(&[("loc", "码头")]);
        let tool = render_for_tool(&[("wi:0".into(), "地点：<%= loc %>".into())], &mut context);
        assert_eq!(tool["wi:0"], "地点：码头");
    }

    #[test]
    fn plain_strips_output_only_tags() {
        assert_eq!(plain("前缀 <%= name %> 后缀"), "前缀  后缀");
        // 带控制流的整条降级为空串。
        assert_eq!(plain("<% if (x) { %>A<% } %>"), "");
    }
}
