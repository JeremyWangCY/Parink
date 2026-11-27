use regex::{Captures, Regex};
use serde_json::Value;

#[derive(Debug, Clone)]
pub struct RegexScript {
    pub find: String,
    pub replace: String,
    pub placement: Vec<i64>,
    pub disabled: bool,
    pub markdown_only: bool,
    pub prompt_only: bool,
    pub min_depth: i64,
    pub max_depth: i64,
    pub trim_strings: Vec<String>,
}

pub fn from_extensions(extensions: Option<&Value>) -> Vec<RegexScript> {
    let Some(array) = extensions
        .and_then(|value| value.get("regex_scripts"))
        .and_then(Value::as_array)
    else {
        return Vec::new();
    };
    array
        .iter()
        .filter_map(Value::as_object)
        .filter(|script| {
            !script
                .get("disabled")
                .and_then(Value::as_bool)
                .unwrap_or(false)
        })
        .filter_map(|script| {
            let find = text(script, "findRegex")
                .or_else(|| text(script, "find_regex"))
                .filter(|value| !value.trim().is_empty())?;
            Some(RegexScript {
                find,
                replace: text(script, "replaceString")
                    .or_else(|| text(script, "replace_string"))
                    .unwrap_or_default(),
                placement: script
                    .get("placement")
                    .and_then(Value::as_array)
                    .map(|items| items.iter().filter_map(Value::as_i64).collect())
                    .unwrap_or_else(|| vec![1, 2]),
                disabled: false,
                markdown_only: boolean(script, "markdownOnly", "markdown_only"),
                prompt_only: boolean(script, "promptOnly", "prompt_only"),
                min_depth: integer(script, "minDepth", "min_depth"),
                max_depth: integer(script, "maxDepth", "max_depth"),
                trim_strings: script
                    .get("trimStrings")
                    .or_else(|| script.get("trim_strings"))
                    .and_then(Value::as_array)
                    .map(|items| {
                        items
                            .iter()
                            .filter_map(Value::as_str)
                            .filter(|value| !value.is_empty())
                            .map(str::to_owned)
                            .collect()
                    })
                    .unwrap_or_default(),
            })
        })
        .collect()
}

pub fn apply(
    text: &str,
    scripts: &[RegexScript],
    placement: i64,
    depth: i64,
    prompt: bool,
) -> String {
    let mut out = text.to_owned();
    for script in scripts {
        if script.disabled || !script.placement.contains(&placement) {
            continue;
        }
        if prompt && script.markdown_only || !prompt && script.prompt_only {
            continue;
        }
        if depth < script.min_depth || (script.max_depth > 0 && depth > script.max_depth) {
            continue;
        }
        let mut candidate = out.clone();
        for trim in &script.trim_strings {
            candidate = candidate.replace(trim, "");
        }
        let Ok(regex) = compile(&script.find) else {
            continue;
        };
        let replacement = &script.replace;
        out = regex
            .replace_all(&candidate, |caps: &Captures<'_>| {
                render_replacement(replacement, caps, &candidate)
            })
            .into_owned();
        for trim in &script.trim_strings {
            out = out.replace(trim, "");
        }
    }
    out
}

pub fn compile(source: &str) -> Result<Regex, regex::Error> {
    let trimmed = source.trim();
    if let Some(rest) = trimmed.strip_prefix('/') {
        if let Some((pattern, flags)) = rest.rsplit_once('/') {
            if flags.chars().all(|flag| "dgimsuvy".contains(flag)) {
                let mut builder = regex::RegexBuilder::new(&normalize(pattern));
                if flags.contains('i') {
                    builder.case_insensitive(true);
                }
                if flags.contains('m') {
                    builder.multi_line(true);
                }
                if flags.contains('s') {
                    builder.dot_matches_new_line(true);
                }
                if flags.contains('x') {
                    builder.ignore_whitespace(true);
                }
                return builder.build();
            }
        }
    }
    Regex::new(&normalize(trimmed))
}

/// 校验前端 JavaScript 正则语法：优先用 Rust `regex` 校验；
/// 若仅因 Rust 引擎不支持 JS 原生环视（`(?=...)`/`(?!...)`/`(?<=...)`/`(?<!...)`）或反向引用（`\1`）而报错，
/// 则做括号/字符类配对检查后放行，避免工作台改造龙族等含环视渲染正则的大卡时被误拒。
fn validate_js_find_regex(source: &str) -> Result<(), String> {
    let trimmed = source.trim();
    if trimmed.is_empty() {
        return Err("正则表达式不能为空".into());
    }
    match compile(trimmed) {
        Ok(_) => Ok(()),
        Err(err) => {
            let msg = err.to_string();
            let js_only = msg.contains("look-around") || msg.contains("backreference");
            if !js_only {
                return Err(msg);
            }
            let body = if let Some(rest) = trimmed.strip_prefix('/') {
                if let Some((pat, flags)) = rest.rsplit_once('/') {
                    if !flags.chars().all(|flag| "dgimsuvy".contains(flag)) {
                        return Err(format!("非法正则标志：{flags}"));
                    }
                    pat
                } else {
                    trimmed
                }
            } else {
                trimmed
            };
            let mut paren = 0i32;
            let mut in_class = false;
            let mut escaped = false;
            for ch in body.chars() {
                if escaped {
                    escaped = false;
                    continue;
                }
                if ch == '\\' {
                    escaped = true;
                    continue;
                }
                if in_class {
                    if ch == ']' {
                        in_class = false;
                    }
                    continue;
                }
                match ch {
                    '[' => in_class = true,
                    '(' => paren += 1,
                    ')' => {
                        paren -= 1;
                        if paren < 0 {
                            return Err("正则括号不匹配（多余的 ')'）".into());
                        }
                    }
                    _ => {}
                }
            }
            if in_class {
                return Err("正则字符类未闭合（缺少 ']'）".into());
            }
            if paren != 0 {
                return Err("正则分组未闭合（缺少 ')'）".into());
            }
            Ok(())
        }
    }
}

/// JS regex allows lone `{` and empty character classes that ICU/the Rust engine reject.
fn normalize(pattern: &str) -> String {
    let mut out = String::with_capacity(pattern.len());
    let chars: Vec<char> = pattern.chars().collect();
    let mut index = 0;
    while index < chars.len() {
        let current = chars[index];
        if current == '\\' {
            out.push(current);
            if let Some(next) = chars.get(index + 1) {
                out.push(*next);
                index += 2;
                continue;
            }
        }
        if current == '{' {
            let mut end = index + 1;
            let mut digits = 0;
            while end < chars.len() && chars[end].is_ascii_digit() {
                digits += 1;
                end += 1;
            }
            let valid = digits > 0
                && chars
                    .get(end)
                    .is_some_and(|value| *value == '}' || *value == ',' || value.is_whitespace());
            if valid {
                out.push(current);
            } else {
                out.push_str(r"\{");
            }
        } else if current == '[' && chars.get(index + 1).is_some_and(|value| *value == ']') {
            out.push_str(r"[]");
            index += 2;
            continue;
        } else {
            out.push(current);
        }
        index += 1;
    }
    out
}

fn render_replacement(template: &str, caps: &Captures<'_>, source: &str) -> String {
    let mut out = String::with_capacity(template.len());
    let chars: Vec<char> = template.chars().collect();
    let mut index = 0;
    while index < chars.len() {
        let current = chars[index];
        if current == '{' && index + 1 < chars.len() && chars[index + 1] == '{' {
            if let Some(end) = template[index..].find("}}").map(|value| index + value) {
                let name = template[index + 2..end].trim();
                if name.eq_ignore_ascii_case("match") {
                    out.push_str(caps.get(0).map(|value| value.as_str()).unwrap_or_default());
                    index = end + 2;
                    continue;
                }
            }
        }
        if current == '$' && index + 1 < chars.len() {
            if chars[index + 1] == '<' {
                if let Some(end) = template[index + 2..]
                    .find('>')
                    .map(|value| index + 2 + value)
                {
                    let name = &template[index + 2..end];
                    out.push_str(
                        caps.name(name)
                            .map(|value| value.as_str())
                            .unwrap_or_default(),
                    );
                    index = end + 1;
                    continue;
                }
            }
            if chars[index + 1].is_ascii_digit() {
                let mut end = index + 1;
                while end < chars.len() && chars[end].is_ascii_digit() {
                    end += 1;
                }
                let number: usize = template[index + 1..end].parse().unwrap_or(0);
                out.push_str(
                    caps.get(number)
                        .map(|value| value.as_str())
                        .unwrap_or_default(),
                );
                index = end;
                continue;
            }
            if chars[index + 1] == '&' {
                out.push_str(caps.get(0).map(|value| value.as_str()).unwrap_or_default());
                index += 2;
                continue;
            }
        }
        if current == '\\' && index + 1 < chars.len() {
            out.push(chars[index + 1]);
            index += 2;
            continue;
        }
        out.push(current);
        index += 1;
    }
    if out.is_empty() && !source.is_empty() {
        String::new()
    } else {
        out
    }
}

const REGEX_EDIT_KEYS: [&str; 12] = [
    "findRegex",
    "replaceString",
    "scriptName",
    "disabled",
    "placement",
    "markdownOnly",
    "promptOnly",
    "runOnEdit",
    "minDepth",
    "maxDepth",
    "trimStrings",
    "substituteRegex",
];

/// 对样文执行单条正则替换，返回（命中次数，替换后文本）；供调试器 `test_regex` 复用。
pub fn test_regex_pattern(
    find_regex: &str,
    replace_string: &str,
    sample: &str,
) -> std::result::Result<(usize, String), String> {
    if find_regex.trim().is_empty() {
        return Err("findRegex 不能为空".into());
    }
    let re = compile(find_regex).map_err(|error| format!("正则语法错误：{error}"))?;
    let hits = re.find_iter(sample).count();
    let output = re
        .replace_all(sample, |caps: &Captures<'_>| {
            render_replacement(replace_string, caps, sample)
        })
        .into_owned();
    Ok((hits, output))
}

/// 将工作台 / 调试器的正则决策数组 (`keep` / `edit` / `drop` / `add`) 套用到当前正则脚本数组上，
/// 不改原数组；校验动作、索引边界、重复操作和正则编译合法性。
pub fn apply_regex_decisions(
    decisions: &Value,
    current: &[Value],
) -> std::result::Result<Vec<Value>, String> {
    let Some(items) = decisions.as_array() else {
        return Err("正则修改应是 JSON 数组".into());
    };
    let mut out = current.to_vec();
    let mut touched = std::collections::BTreeSet::new();

    for item in items {
        let Some(obj) = item.as_object() else {
            return Err("正则修改每项应是对象".into());
        };
        let action = obj
            .get("action")
            .and_then(Value::as_str)
            .unwrap_or_default();
        match action {
            "keep" => {}
            "drop" => {
                let index = obj
                    .get("index")
                    .and_then(Value::as_i64)
                    .and_then(|v| usize::try_from(v).ok())
                    .filter(|&v| v < current.len())
                    .ok_or_else(|| format!("正则序号无效（共 {} 条）", current.len()))?;
                if !touched.insert(index) {
                    return Err(format!("正则序号 {index} 出现了两次"));
                }
                let mut script = out[index].as_object().cloned().unwrap_or_default();
                script.insert("disabled".into(), Value::Bool(true));
                out[index] = Value::Object(script);
            }
            "edit" => {
                let index = obj
                    .get("index")
                    .and_then(Value::as_i64)
                    .and_then(|v| usize::try_from(v).ok())
                    .filter(|&v| v < current.len())
                    .ok_or_else(|| format!("正则序号无效（共 {} 条）", current.len()))?;
                if !touched.insert(index) {
                    return Err(format!("正则序号 {index} 出现了两次"));
                }
                let mut script = out[index].as_object().cloned().unwrap_or_default();
                let mut changed = false;
                for key in REGEX_EDIT_KEYS {
                    if let Some(value) = obj.get(key) {
                        script.insert(key.to_owned(), value.clone());
                        changed = true;
                    }
                }
                if !changed {
                    return Err(format!("正则 #{index} 没给要改的字段"));
                }
                let find = script
                    .get("findRegex")
                    .and_then(Value::as_str)
                    .unwrap_or_default();
                if find.trim().is_empty() {
                    return Err(format!("正则 #{index} 的 findRegex 不能为空"));
                }
                validate_js_find_regex(find)
                    .map_err(|error| format!("正则 #{index} 语法错误：{error}"))?;
                out[index] = Value::Object(script);
            }
            "add" => {
                let find = obj
                    .get("findRegex")
                    .and_then(Value::as_str)
                    .unwrap_or_default();
                if find.trim().is_empty() {
                    return Err("新增正则缺 findRegex".into());
                }
                validate_js_find_regex(find)
                    .map_err(|error| format!("新增正则语法错误：{error}"))?;
                let mut script = serde_json::Map::new();
                script.insert(
                    "id".into(),
                    Value::String(format!("custom-{}", out.len() + 1)),
                );
                script.insert(
                    "scriptName".into(),
                    Value::String(
                        obj.get("scriptName")
                            .and_then(Value::as_str)
                            .unwrap_or("新增正则")
                            .to_owned(),
                    ),
                );
                script.insert("findRegex".into(), Value::String(find.to_owned()));
                script.insert(
                    "replaceString".into(),
                    Value::String(
                        obj.get("replaceString")
                            .and_then(Value::as_str)
                            .unwrap_or_default()
                            .to_owned(),
                    ),
                );
                script.insert("disabled".into(), Value::Bool(false));
                script.insert("placement".into(), serde_json::json!([2]));
                for key in REGEX_EDIT_KEYS {
                    if let Some(value) = obj.get(key) {
                        script.insert(key.to_owned(), value.clone());
                    }
                }
                out.push(Value::Object(script));
            }
            other => return Err(format!("正则 action 只能是 keep/edit/drop/add：{other}")),
        }
    }

    Ok(out)
}

fn text(object: &serde_json::Map<String, Value>, key: &str) -> Option<String> {
    object.get(key).and_then(Value::as_str).map(str::to_owned)
}
fn boolean(object: &serde_json::Map<String, Value>, camel: &str, snake: &str) -> bool {
    object
        .get(camel)
        .or_else(|| object.get(snake))
        .and_then(Value::as_bool)
        .unwrap_or(false)
}
fn integer(object: &serde_json::Map<String, Value>, camel: &str, snake: &str) -> i64 {
    object
        .get(camel)
        .or_else(|| object.get(snake))
        .and_then(Value::as_i64)
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::{apply, from_extensions};
    use serde_json::json;

    #[test]
    fn replaces_named_groups_and_prompt_only_rules() {
        let scripts = from_extensions(Some(&json!({"regex_scripts":[
            {"findRegex":"/<think>(foo)/gi","replaceString":"[$1]","placement":[2],"promptOnly":true}
        ]})));
        assert_eq!(
            apply("<THINK>foo</THINK>", &scripts, 2, 0, true),
            "[foo]</THINK>"
        );
        assert_eq!(
            apply("<THINK>foo</THINK>", &scripts, 2, 0, false),
            "<THINK>foo</THINK>"
        );
    }

    #[test]
    fn applies_regex_decisions_and_tests_pattern() {
        let current = vec![json!({
            "scriptName": "状态栏",
            "findRegex": "/<status>([\\s\\S]*?)</status>/g",
            "replaceString": "<div>$1</div>",
            "placement": [2],
            "disabled": false
        })];
        let next = super::apply_regex_decisions(
            &json!([
                { "index": 0, "action": "edit", "replaceString": "<section>$1</section>" },
                { "action": "add", "scriptName": "去思考", "findRegex": "/<think>[\\s\\S]*?</think>/g", "replaceString": "" }
            ]),
            &current,
        )
        .unwrap();
        assert_eq!(next.len(), 2);
        assert_eq!(next[0]["replaceString"], "<section>$1</section>");
        assert_eq!(next[1]["scriptName"], "去思考");

        let dropped =
            super::apply_regex_decisions(&json!([{ "index": 0, "action": "drop" }]), &next)
                .unwrap();
        assert_eq!(dropped[0]["disabled"], true);

        let (hits, output) =
            super::test_regex_pattern("/(hello)/gi", "[$1]", "Hello world HELLO").unwrap();
        assert_eq!(hits, 2);
        assert_eq!(output, "[Hello] world [HELLO]");

        assert!(
            super::apply_regex_decisions(&json!([{ "index": 9, "action": "drop" }]), &current)
                .is_err()
        );
        assert!(super::apply_regex_decisions(
            &json!([{ "action": "add", "findRegex": "[unclosed", "replaceString": "" }]),
            &current
        )
        .is_err());

        // 龙族等大卡的渲染正则含 JS 负向环视 (?!...)，工作台编辑后应正常通过并落到有效卡上
        let dragon_raja = super::apply_regex_decisions(
            &json!([{
                "index": 0,
                "action": "edit",
                "findRegex": "/<(?:contents|content)>\\s*(<story>(?:(?!<(?:contents|content)>)[\\s\\S])*?)<\\/(?:contents|content)>(?![\\s\\S]*<(?:contents|content)>\\s*<story>)/is"
            }]),
            &current,
        )
        .expect("JS lookahead regex must be preserved by apply_regex_decisions");
        assert!(dragon_raja[0]["findRegex"]
            .as_str()
            .unwrap()
            .contains("(?:contents|content)"));
    }
}
