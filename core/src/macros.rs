use std::collections::HashMap;

use rand::Rng;
use regex::Regex;

/// SillyTavern common macro subset shared by desktop and Android generation.
///
/// Supports `{{user}}`, `{{char}}`, comments, local/global variables,
/// `{{if}}...{{else}}...{{/if}}`, `{{random::a::b}}`, `{{roll 1d20}}`,
/// `{{newline}}`, `{{trim}}`, time/date and custom card fields.
#[derive(Debug, Clone)]
pub struct Macros {
    user_name: String,
    char_name: String,
    pub local: HashMap<String, String>,
    pub global: HashMap<String, String>,
    values: HashMap<String, String>,
}

impl Macros {
    pub fn new(
        user_name: &str,
        char_name: &str,
        local: HashMap<String, String>,
        global: HashMap<String, String>,
        values: HashMap<String, String>,
    ) -> Self {
        Self {
            user_name: if user_name.trim().is_empty() {
                "你".into()
            } else {
                user_name.trim().to_owned()
            },
            char_name: char_name.to_owned(),
            local,
            global,
            values: values
                .into_iter()
                .map(|(key, value)| (key.to_lowercase(), value))
                .collect(),
        }
    }

    pub fn render(&mut self, text: &str) -> String {
        if !text.contains("{{") && !text.contains('<') {
            return text.to_owned();
        }
        let legacy = Regex::new(r"(?i)<(user|bot|char)>").unwrap();
        let mut out = if text.contains('<') {
            let user = self.user_name.clone();
            let char_name = self.char_name.clone();
            legacy
                .replace_all(text, move |caps: &regex::Captures<'_>| {
                    if caps[1].eq_ignore_ascii_case("user") {
                        user.clone()
                    } else {
                        char_name.clone()
                    }
                })
                .into_owned()
        } else {
            text.to_owned()
        };
        for _ in 0..3 {
            let next = self.pass(&out);
            if next == out {
                return self.finish(&out);
            }
            out = next;
        }
        self.finish(&out)
    }

    fn finish(&self, text: &str) -> String {
        let trim = Regex::new(r"\s*\u{0}trim\u{0}\s*").unwrap();
        trim.replace_all(text, "").into_owned()
    }

    fn pass(&mut self, text: &str) -> String {
        let mut out = String::new();
        let mut i = 0;
        while i < text.len() {
            let Some(start) = text[i..].find("{{").map(|value| i + value) else {
                out.push_str(&text[i..]);
                break;
            };
            out.push_str(&text[i..start]);
            let Some(end) = close_of(text, start) else {
                out.push_str(&text[start..]);
                break;
            };
            let body = &text[start + 2..end];
            let head = body.trim();
            if is_if_open(head) && !head.contains("::") {
                let Some(block) = if_block(text, end + 2) else {
                    out.push_str(&text[start..end + 2]);
                    i = end + 2;
                    continue;
                };
                let (then_branch, else_branch) = split_else(&block.inner);
                let branch = if self.truthy(head[2..].trim()) {
                    then_branch
                } else {
                    else_branch.unwrap_or_default()
                };
                let rendered = self.pass(&branch);
                out.push_str(rendered.trim_matches(['\n', '\r']));
                i = block.after;
            } else {
                let evaluated = self.evaluate(body);
                out.push_str(evaluated.as_deref().unwrap_or(&text[start..end + 2]));
                i = end + 2;
            }
        }
        out
    }

    fn evaluate(&mut self, raw: &str) -> Option<String> {
        let body = if raw.contains("{{") {
            self.pass(raw)
        } else {
            raw.to_owned()
        };
        let trimmed = body.trim();
        if trimmed.starts_with("//") {
            return Some(String::new());
        }
        if trimmed == "trim" {
            return Some("\u{0}trim\u{0}".into());
        }
        let parts: Vec<&str> = if trimmed.contains("::") {
            trimmed.split("::").collect()
        } else {
            trimmed.splitn(2, char::is_whitespace).collect()
        };
        let name = parts.first().unwrap_or(&"").trim().to_lowercase();
        let args: Vec<String> = parts
            .iter()
            .skip(1)
            .map(|value| value.trim().to_owned())
            .collect();
        let arg = |index: usize| args.get(index).cloned().unwrap_or_default();
        match name.as_str() {
            "user" => Some(self.user_name.clone()),
            "char" => Some(self.char_name.clone()),
            "newline" => Some("\n".into()),
            "noop" | "else" | "/if" => Some(String::new()),
            "time" => Some(chrono::Local::now().format("%H:%M").to_string()),
            "date" => Some(chrono::Local::now().format("%Y-%m-%d").to_string()),
            "random" => {
                let choices: Vec<&str> = if args.len() == 1 {
                    args[0].split(',').collect()
                } else {
                    args.iter().map(String::as_str).collect()
                };
                if choices.is_empty() {
                    return Some(String::new());
                }
                let index = rand::thread_rng().gen_range(0..choices.len());
                Some(choices[index].trim().to_owned())
            }
            "if" => Some(if self.truthy(&arg(0)) { arg(1) } else { arg(2) }),
            "roll" => self.roll(&arg(0)),
            _ if self.values.contains_key(&name) => self.values.get(&name).cloned(),
            _ => self.variable(&name, &arg(0), args.get(1).map(|value| value.as_str())),
        }
    }

    fn roll(&self, spec: &str) -> Option<String> {
        let cleaned = spec.trim().replace(' ', "");
        let re = Regex::new(r"(?i)(?:(\d*)d)?(\d+)([+-]\d+)?").ok()?;
        let caps = re.captures(&cleaned)?;
        let count = caps
            .get(1)
            .and_then(|value| value.as_str().parse::<u32>().ok())
            .unwrap_or(1)
            .clamp(1, 100);
        let sides = caps.get(2)?.as_str().parse::<i64>().ok()?.max(1);
        let bonus = caps
            .get(3)
            .and_then(|value| value.as_str().parse::<i64>().ok())
            .unwrap_or(0);
        let mut rng = rand::thread_rng();
        let sum: i64 = (0..count).map(|_| rng.gen_range(1..=sides)).sum::<i64>() + bonus;
        Some(sum.to_string())
    }

    fn variable(&mut self, name: &str, key: &str, value: Option<&str>) -> Option<String> {
        let global = name.ends_with("globalvar");
        if !global && !name.ends_with("var") {
            return None;
        }
        let operation = name
            .strip_suffix("globalvar")
            .or_else(|| name.strip_suffix("var"))?;
        let store = if global {
            &mut self.global
        } else {
            &mut self.local
        };
        match operation {
            "get" => Some(store.get(key).cloned().unwrap_or_default()),
            "set" => {
                store.insert(key.to_owned(), value.unwrap_or_default().to_owned());
                Some(String::new())
            }
            "add" => {
                let current = store.get(key).cloned().unwrap_or_default();
                let left = current.parse::<f64>();
                let right = value.unwrap_or_default().parse::<f64>();
                let next = match (left, right) {
                    (Ok(left), Ok(right)) => number(left + right),
                    _ => current + value.unwrap_or_default(),
                };
                store.insert(key.to_owned(), next);
                Some(String::new())
            }
            "inc" => {
                let next = store
                    .get(key)
                    .and_then(|value| value.parse::<f64>().ok())
                    .unwrap_or(0.0)
                    + 1.0;
                let text = number(next);
                store.insert(key.to_owned(), text.clone());
                Some(text)
            }
            "dec" => {
                let next = store
                    .get(key)
                    .and_then(|value| value.parse::<f64>().ok())
                    .unwrap_or(0.0)
                    - 1.0;
                let text = number(next);
                store.insert(key.to_owned(), text.clone());
                Some(text)
            }
            "has" => Some(store.contains_key(key).to_string()),
            "delete" => {
                store.remove(key);
                Some(String::new())
            }
            _ => None,
        }
    }

    fn truthy(&mut self, raw: &str) -> bool {
        let mut condition = raw.trim();
        let inverted = condition.starts_with('!');
        if inverted {
            condition = condition[1..].trim();
        }
        let value = if let Some(name) = condition.strip_prefix('.') {
            self.local.get(name).cloned().unwrap_or_default()
        } else if let Some(name) = condition.strip_prefix('$') {
            self.global.get(name).cloned().unwrap_or_default()
        } else if condition.eq_ignore_ascii_case("user") || condition.eq_ignore_ascii_case("char") {
            self.evaluate(condition).unwrap_or_default()
        } else {
            self.pass(condition)
        };
        let value = value.trim().to_lowercase();
        let falsy = value.is_empty() || matches!(value.as_str(), "off" | "false" | "0");
        falsy == inverted
    }
}

fn number(value: f64) -> String {
    if value == value.floor() && value.is_finite() {
        format!("{}", value as i64)
    } else {
        value.to_string()
    }
}

fn is_if_open(head: &str) -> bool {
    let bytes = head.as_bytes();
    bytes.len() > 2
        && bytes[..2].eq_ignore_ascii_case(b"if")
        && (bytes[2].is_ascii_whitespace() || bytes[2] == b':')
}

#[derive(Debug)]
struct Block {
    inner: String,
    after: usize,
}

fn close_of(text: &str, start: usize) -> Option<usize> {
    let bytes = text.as_bytes();
    let mut depth = 0usize;
    let mut i = start + 2;
    while i + 1 < bytes.len() {
        if bytes[i] == b'{' && bytes[i + 1] == b'{' {
            depth += 1;
            i += 2;
            continue;
        }
        if bytes[i] == b'}' && bytes[i + 1] == b'}' {
            if depth == 0 {
                return Some(i);
            }
            depth -= 1;
            i += 2;
            continue;
        }
        i += 1;
    }
    None
}

fn for_each_macro<F>(text: &str, from: usize, mut visit: F)
where
    F: FnMut(usize, usize, String),
{
    let mut i = from;
    loop {
        let Some(start) = text[i..].find("{{").map(|value| i + value) else {
            return;
        };
        let Some(end) = close_of(text, start) else {
            return;
        };
        visit(start, end, text[start + 2..end].trim().to_lowercase());
        i = end + 2;
    }
}

fn if_block(text: &str, from: usize) -> Option<Block> {
    let mut depth = 0usize;
    let mut found = None;
    for_each_macro(text, from, |start, end, head| {
        if found.is_some() {
            return;
        }
        if is_if_open(&head) && !head.contains("::") {
            depth += 1;
        } else if head == "/if" {
            if depth == 0 {
                found = Some(Block {
                    inner: text[from..start].to_owned(),
                    after: end + 2,
                });
            } else {
                depth -= 1;
            }
        }
    });
    found
}

fn split_else(inner: &str) -> (String, Option<String>) {
    let mut depth = 0usize;
    let mut found = None;
    for_each_macro(inner, 0, |start, end, head| {
        if found.is_some() {
            return;
        }
        if is_if_open(&head) && !head.contains("::") {
            depth += 1;
        } else if head == "/if" {
            depth = depth.saturating_sub(1);
        } else if head == "else" && depth == 0 {
            found = Some((start, end));
        }
    });
    if let Some((start, end)) = found {
        (inner[..start].to_owned(), Some(inner[end + 2..].to_owned()))
    } else {
        (inner.to_owned(), None)
    }
}

#[cfg(test)]
mod tests {
    use super::Macros;
    use std::collections::HashMap;

    #[test]
    fn expands_nested_conditions_and_variables() {
        let mut macros = Macros::new(
            "玩家",
            "角色",
            HashMap::new(),
            HashMap::new(),
            HashMap::new(),
        );
        let text = "{{setvar::hp::10}}HP={{getvar::hp}} {{if .hp}}alive{{else}}dead{{/if}}";
        assert_eq!(macros.render(text), "HP=10 alive");
    }

    #[test]
    fn keeps_unknown_macros() {
        let mut macros = Macros::new("U", "C", HashMap::new(), HashMap::new(), HashMap::new());
        assert_eq!(macros.render("{{unknown}}"), "{{unknown}}");
        // 非 ASCII 宏名不能在 is_if_open 里触发 UTF-8 字节边界 panic。
        assert_eq!(macros.render("{{勇敢者}}"), "{{勇敢者}}");
    }
}
