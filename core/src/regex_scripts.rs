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

fn compile(source: &str) -> Result<Regex, regex::Error> {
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
}
