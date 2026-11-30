use std::collections::HashMap;

use indexmap::IndexMap;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};

use crate::macros::Macros;
use crate::model::{CharacterCard, Message, PromptMessage, WorldEntry};
use crate::regex_scripts;
use crate::worldbook::{self, Activation};
use crate::{CoreError, Result};

pub const GLOBAL_ORDER: i64 = 100001;

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct Sampling {
    pub temperature: Option<f64>,
    pub top_p: Option<f64>,
    pub top_k: Option<i64>,
    pub frequency_penalty: Option<f64>,
    pub presence_penalty: Option<f64>,
    pub max_tokens: Option<i64>,
}

/// 插图预设归属的后端家族（与 `imagegen::ImageFamily` 对齐，序列化为 `novelai` / `sd` / `natural`）。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ImagePresetFamily {
    NovelAi,
    Sd,
    Natural,
}

impl ImagePresetFamily {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::NovelAi => "novelai",
            Self::Sd => "sd",
            Self::Natural => "natural",
        }
    }

    pub fn from_name(value: &str) -> Option<Self> {
        match value.trim().to_ascii_lowercase().as_str() {
            "novelai" => Some(Self::NovelAi),
            "sd" | "sdwebui" | "sd-webui" | "comfy" | "comfyui" => Some(Self::Sd),
            "natural" | "openai" | "gemini" => Some(Self::Natural),
            _ => None,
        }
    }
}

/// 插图风格预设：正向 / 负向 / 尺寸 / 归属家族。`family` 为 `None` 表示旧预设缺少归属，
/// 过滤时按不可用处理并给出原因，不允许静默套用错配语法。
#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct ImagePreset {
    pub name: String,
    pub positive: String,
    pub negative: String,
    pub size: String,
    pub family: Option<ImagePresetFamily>,
}

/// 过滤结果：`available` 为 false 时 `reason` 说明为什么不能用于当前后端。
#[derive(Debug, Clone)]
pub struct ImagePresetMatch {
    pub preset: ImagePreset,
    pub available: bool,
    pub reason: Option<String>,
}

/// 从预设 JSON 解析插图预设；`family` 缺省或拼写不认识时记为 `None`。
pub fn parse_image_preset(name: &str, raw: &Value) -> ImagePreset {
    let object = raw.as_object();
    let text = |key: &str| {
        object
            .and_then(|object| object.get(key))
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned()
    };
    let family = object
        .and_then(|object| object.get("family"))
        .and_then(Value::as_str)
        .and_then(ImagePresetFamily::from_name);
    let positive = {
        let value = text("prompt");
        if value.is_empty() {
            text("positive")
        } else {
            value
        }
    };
    ImagePreset {
        name: name.to_owned(),
        positive,
        negative: text("negative"),
        size: text("size"),
        family,
    }
}

/// 按当前后端家族过滤预设：同族可用；错配与缺少归属的条目保留在结果里但标记不可用并给出原因。
pub fn filter_image_presets(
    presets: &[ImagePreset],
    family: ImagePresetFamily,
) -> Vec<ImagePresetMatch> {
    presets
        .iter()
        .map(|preset| match preset.family {
            Some(owner) if owner == family => ImagePresetMatch {
                preset: preset.clone(),
                available: true,
                reason: None,
            },
            Some(owner) => ImagePresetMatch {
                preset: preset.clone(),
                available: false,
                reason: Some(format!(
                    "预设「{}」归属 {}，与当前后端 {} 不匹配",
                    preset.name,
                    owner.as_str(),
                    family.as_str()
                )),
            },
            None => ImagePresetMatch {
                preset: preset.clone(),
                available: false,
                reason: Some(format!(
                    "预设「{}」缺少 family 归属，不能确认适配当前后端 {}",
                    preset.name,
                    family.as_str()
                )),
            },
        })
        .collect()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PromptItem {
    pub identifier: String,
    pub name: String,
    pub role: String,
    pub content: String,
    pub marker: bool,
    pub enabled: bool,
    pub position: i64,
    pub depth: i64,
    pub order: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Preset {
    pub name: String,
    pub prompts: Vec<PromptItem>,
    pub sampling: Sampling,
    pub wi_format: String,
    pub scenario_format: String,
    pub personality_format: String,
    pub new_chat_prompt: String,
    pub new_example_chat_prompt: String,
    pub squash: bool,
    pub raw: Value,
}

impl Preset {
    pub fn parse(name: &str, raw: Value) -> Result<Self> {
        let object = raw
            .as_object()
            .ok_or_else(|| CoreError::Invalid("预设必须是 JSON 对象".into()))?;
        let library = object
            .get("prompts")
            .and_then(Value::as_array)
            .ok_or_else(|| CoreError::Invalid("不是对话补全预设（缺少 prompts）".into()))?
            .iter()
            .filter_map(Value::as_object)
            .filter_map(|item| {
                item.get("identifier")
                    .and_then(Value::as_str)
                    .map(|id| (id.to_owned(), item.clone()))
            })
            .collect::<HashMap<_, _>>();
        let orders = object
            .get("prompt_order")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let order = orders
            .iter()
            .filter_map(Value::as_object)
            .find(|order| order.get("character_id").and_then(Value::as_i64) == Some(GLOBAL_ORDER))
            .or_else(|| {
                orders
                    .iter()
                    .filter_map(Value::as_object)
                    .max_by_key(|order| {
                        order
                            .get("order")
                            .and_then(Value::as_array)
                            .map(Vec::len)
                            .unwrap_or(0)
                    })
            });
        let listed: Vec<(Map<String, Value>, bool)> = if let Some(order) = order {
            order
                .get("order")
                .and_then(Value::as_array)
                .map(|entries| {
                    entries
                        .iter()
                        .filter_map(Value::as_object)
                        .filter_map(|entry| {
                            let id = entry.get("identifier").and_then(Value::as_str)?;
                            library.get(id).map(|prompt| {
                                (
                                    prompt.clone(),
                                    entry
                                        .get("enabled")
                                        .and_then(Value::as_bool)
                                        .unwrap_or(true),
                                )
                            })
                        })
                        .collect()
                })
                .unwrap_or_default()
        } else {
            library
                .values()
                .map(|prompt| {
                    (
                        prompt.clone(),
                        prompt
                            .get("enabled")
                            .and_then(Value::as_bool)
                            .unwrap_or(true),
                    )
                })
                .collect()
        };
        let prompts = listed
            .into_iter()
            .map(|(prompt, enabled)| PromptItem {
                identifier: text(&prompt, "identifier"),
                name: {
                    let name = text(&prompt, "name");
                    if name.is_empty() {
                        text(&prompt, "identifier")
                    } else {
                        name
                    }
                },
                role: match text(&prompt, "role").as_str() {
                    "user" | "assistant" | "system" => text(&prompt, "role"),
                    _ => "system".into(),
                },
                content: text(&prompt, "content"),
                marker: prompt
                    .get("marker")
                    .and_then(Value::as_bool)
                    .unwrap_or(false),
                enabled,
                position: integer(&prompt, "injection_position").unwrap_or(0),
                depth: integer(&prompt, "injection_depth").unwrap_or(4),
                order: integer(&prompt, "injection_order").unwrap_or(100),
            })
            .collect();
        let sampling = Sampling {
            temperature: number(object, "temperature"),
            top_p: number(object, "top_p").filter(|value| *value < 1.0),
            top_k: integer(object, "top_k").filter(|value| *value > 0),
            frequency_penalty: number(object, "frequency_penalty").filter(|value| *value != 0.0),
            presence_penalty: number(object, "presence_penalty").filter(|value| *value != 0.0),
            max_tokens: integer(object, "openai_max_tokens").filter(|value| *value > 0),
        };
        Ok(Self {
            name: name.to_owned(),
            prompts,
            sampling,
            wi_format: fallback(text(object, "wi_format"), "{0}"),
            scenario_format: fallback(text(object, "scenario_format"), "{{scenario}}"),
            personality_format: fallback(text(object, "personality_format"), "{{personality}}"),
            new_chat_prompt: text(object, "new_chat_prompt"),
            new_example_chat_prompt: text(object, "new_example_chat_prompt"),
            squash: object
                .get("squash_system_messages")
                .and_then(Value::as_bool)
                .unwrap_or(false),
            raw,
        })
    }

    pub fn enabled(&self) -> Vec<&PromptItem> {
        self.prompts.iter().filter(|item| item.enabled).collect()
    }

    pub fn uses_macro(&self, macro_name: &str) -> bool {
        let needle = format!("{{{{{}}}}}", macro_name.to_ascii_lowercase());
        self.enabled()
            .into_iter()
            .any(|item| !item.marker && item.content.to_ascii_lowercase().contains(&needle))
    }
}

fn text(object: &Map<String, Value>, key: &str) -> String {
    object
        .get(key)
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_owned()
}

fn integer(object: &Map<String, Value>, key: &str) -> Option<i64> {
    object.get(key).and_then(Value::as_i64)
}
fn number(object: &Map<String, Value>, key: &str) -> Option<f64> {
    object.get(key).and_then(Value::as_f64)
}
fn fallback(value: String, default: &str) -> String {
    if value.is_empty() {
        default.to_owned()
    } else {
        value
    }
}

#[derive(Debug, Clone)]
pub struct Turn {
    pub role: String,
    pub text: String,
    pub opening: bool,
}

impl From<&Message> for Turn {
    fn from(message: &Message) -> Self {
        Self {
            role: message.role.clone(),
            text: message.content.clone(),
            opening: message.role == "opening",
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct BuildOptions {
    pub user_name: String,
    pub persona: String,
    pub person: Option<String>,
    pub override_words: bool,
    pub override_hijack: bool,
    pub note: Option<String>,
    pub memory: Option<String>,
    pub table_context: Option<String>,
    pub table_rules: Option<String>,
    pub mvu_rules: Option<String>,
    pub local_vars: HashMap<String, String>,
    pub global_vars: HashMap<String, String>,
    pub extra_macros: HashMap<String, String>,
}

#[derive(Debug, Clone)]
pub struct BuiltPrompt {
    pub messages: Vec<PromptMessage>,
    pub sampling: Sampling,
    pub activated: Vec<WorldEntry>,
    /// 组装时按字符预算裁掉的字符数，供日志/预览使用。
    pub trimmed_chars: usize,
}

pub fn build_prompt(
    card: &CharacterCard,
    history: &[Message],
    options: &BuildOptions,
    preset: Option<&Preset>,
) -> BuiltPrompt {
    let turns: Vec<Turn> = {
        let mut scripts = preset
            .and_then(|preset| preset.raw.get("extensions"))
            .map(|extensions| regex_scripts::from_extensions(Some(extensions)))
            .unwrap_or_default();
        scripts.extend(regex_scripts::from_extensions(Some(&card.extensions)));
        history
            .iter()
            .enumerate()
            .map(|(index, message)| {
                let depth = history.len().saturating_sub(index + 1) as i64;
                let placement = if message.role == "user" { 1 } else { 2 };
                Turn {
                    role: message.role.clone(),
                    text: regex_scripts::apply(
                        // 长对话里每楼都要跑一遍 MVU 正则，走缓存避免平方级重复解析。
                        &crate::mvu::shared_prompt_cache().for_prompt(message.id, &message.content),
                        &scripts,
                        placement,
                        depth,
                        true,
                    ),
                    opening: message.role == "opening",
                }
            })
            .collect()
    };
    let latest_user = turns.iter().rposition(|turn| turn.role == "user");
    let activation = worldbook::activate(
        card.book.as_ref(),
        &scan_sources(&turns, latest_user),
        &Default::default(),
    );
    let mut macros = macros(card, options, &turns);
    let texts = segments(card, &turns, &activation, options, preset, &mut macros);
    let mut built = preset
        .map(|preset| preset_assemble(card, &activation, &turns, &texts, options, preset))
        .unwrap_or_else(|| {
            default_assemble(card, &activation, &turns, latest_user, &texts, options)
        });
    if preset.is_some() {
        let mut context = Vec::new();
        if let Some(memory) = options
            .memory
            .as_ref()
            .filter(|value| !value.trim().is_empty())
        {
            context.push(format!("【长期记忆】\n{}", memory.trim()));
        }
        if let Some(tables) = options
            .table_context
            .as_ref()
            .filter(|value| !value.trim().is_empty())
        {
            context.push(format!("【记录表】\n{}", tables.trim()));
        }
        if let Some(rules) = options
            .table_rules
            .as_ref()
            .filter(|value| !value.trim().is_empty())
        {
            context.push(format!(
                "【记录表填写规则】\n{}\n每轮正文后可用 <tableEdit>SQL</tableEdit> 提交填表。",
                rules.trim()
            ));
        }
        if let Some(rules) = options
            .mvu_rules
            .as_ref()
            .filter(|value| !value.trim().is_empty())
        {
            context.push(format!("【变量更新规则】\n{}", rules.trim()));
        }
        if !context.is_empty() {
            let position = built
                .iter()
                .position(|message| message.role == "user")
                .unwrap_or(0);
            built.insert(position, PromptMessage::system(context.join("\n\n")));
        }
    }
    let assembled = if preset.is_some_and(|preset| preset.squash) {
        squash(built)
    } else {
        built
    };
    let (messages, trimmed_chars) = fit_budget(assembled, crate::prompt::DEFAULT_CHAR_BUDGET);
    BuiltPrompt {
        messages,
        sampling: preset
            .map(|preset| preset.sampling.clone())
            .unwrap_or_default(),
        activated: activation.all(),
        trimmed_chars,
    }
}

/// 按字符预算整段裁剪消息：保护 system、末尾两条以及最后一条 user 消息。
/// 非保护消息按 user/assistant 成对整组裁。返回 `(裁剪后消息, 被裁掉的字符数)`。
pub fn fit_budget(messages: Vec<PromptMessage>, char_budget: usize) -> (Vec<PromptMessage>, usize) {
    let total: usize = messages
        .iter()
        .map(|message| message.content.chars().count())
        .sum();
    if total <= char_budget || messages.len() <= 2 {
        return (messages, 0);
    }
    let count = messages.len();
    let latest_user = messages.iter().rposition(|message| message.role == "user");
    let protected: Vec<bool> = messages
        .iter()
        .enumerate()
        .map(|(index, message)| {
            message.role == "system" || index >= count - 2 || Some(index) == latest_user
        })
        .collect();

    // 非保护消息按成对分组：user 开新组，其余并入；满两组后再开新组。
    let mut groups: Vec<Vec<usize>> = Vec::new();
    for (index, message) in messages.iter().enumerate() {
        if protected[index] {
            continue;
        }
        let start_new = message.role == "user"
            || groups
                .last()
                .map(|group: &Vec<usize>| group.len() >= 2)
                .unwrap_or(true);
        if start_new {
            groups.push(Vec::new());
        }
        groups.last_mut().unwrap().push(index);
    }

    let mut remaining = total;
    let mut dropped = vec![false; count];
    let mut dropped_chars = 0usize;
    for group in groups {
        if remaining <= char_budget {
            break;
        }
        if group.iter().any(|&index| protected[index]) {
            continue;
        }
        let group_chars: usize = group
            .iter()
            .map(|&index| messages[index].content.chars().count())
            .sum();
        remaining -= group_chars;
        dropped_chars += group_chars;
        for index in group {
            dropped[index] = true;
        }
    }

    let kept = messages
        .into_iter()
        .zip(dropped.iter())
        .filter(|(_, drop)| !**drop)
        .map(|(message, _)| message)
        .collect();
    (kept, dropped_chars)
}

fn scan_sources(turns: &[Turn], latest_user: Option<usize>) -> Vec<String> {
    let mut result = Vec::new();
    if let Some(latest) = latest_user {
        result.push(turns[latest].text.clone());
    }
    for (index, turn) in turns.iter().enumerate().rev() {
        if !turn.opening && Some(index) != latest_user {
            result.push(turn.text.clone());
        }
    }
    result
}

fn macros(card: &CharacterCard, options: &BuildOptions, history: &[Turn]) -> Macros {
    let mut values: HashMap<String, String> = HashMap::new();
    values.insert("description".into(), card.description.clone());
    values.insert("personality".into(), card.personality.clone());
    values.insert("scenario".into(), card.scenario.clone());
    values.insert("mesExamples".into(), card.mes_example.clone());
    values.insert("mesExamplesRaw".into(), card.mes_example.clone());
    values.insert("charPrompt".into(), card.system_prompt.clone());
    values.insert(
        "charInstruction".into(),
        card.post_history_instructions.clone(),
    );
    values.insert(
        "charJailbreak".into(),
        card.post_history_instructions.clone(),
    );
    values.insert("persona".into(), options.persona.clone());
    values.insert(
        "lastUserMessage".into(),
        history
            .iter()
            .rev()
            .find(|turn| turn.role == "user")
            .map(|turn| turn.text.clone())
            .unwrap_or_default(),
    );
    values.insert(
        "lastCharMessage".into(),
        history
            .iter()
            .rev()
            .find(|turn| turn.role != "user")
            .map(|turn| turn.text.clone())
            .unwrap_or_default(),
    );
    values.insert(
        "lastChatMessage".into(),
        history
            .last()
            .map(|turn| turn.text.clone())
            .unwrap_or_default(),
    );
    values.extend(options.extra_macros.clone());
    Macros::new(
        &options.user_name,
        &card.name,
        options.local_vars.clone(),
        options.global_vars.clone(),
        values,
    )
}

fn segments(
    card: &CharacterCard,
    history: &[Turn],
    activation: &Activation,
    options: &BuildOptions,
    preset: Option<&Preset>,
    macros: &mut Macros,
) -> IndexMap<String, String> {
    if let Some(preset) = preset {
        return preset_segments(card, history, activation, options, preset, macros);
    }
    let mut texts = IndexMap::new();
    texts.insert("description".into(), macros.render(&card.description));
    if !card.personality.is_empty() {
        texts.insert("personality".into(), macros.render(&card.personality));
    }
    if !card.scenario.is_empty() {
        texts.insert("scenario".into(), macros.render(&card.scenario));
    }
    if !options.persona.is_empty() {
        texts.insert("persona".into(), macros.render(&options.persona));
    }
    if !card.mes_example.is_empty() {
        texts.insert("mes_example".into(), macros.render(&card.mes_example));
    }
    if !card.system_prompt.is_empty() {
        texts.insert("system_prompt".into(), macros.render(&card.system_prompt));
    }
    for entry in activation
        .constant
        .iter()
        .chain(activation.triggered.iter())
    {
        texts.insert(
            format!("wi:{}", entry.id.unwrap_or_default()),
            macros.render(&worldbook::content(entry)),
        );
    }
    if !card.post_history_instructions.is_empty() {
        texts.insert(
            "post_history".into(),
            macros.render(&card.post_history_instructions),
        );
    }
    for (index, turn) in history.iter().enumerate() {
        texts.insert(format!("msg:{index}"), macros.render(&turn.text));
    }
    texts
}

fn preset_segments(
    card: &CharacterCard,
    history: &[Turn],
    activation: &Activation,
    options: &BuildOptions,
    preset: &Preset,
    macros: &mut Macros,
) -> IndexMap<String, String> {
    let mut texts = IndexMap::new();
    let entries = activation.all();
    let wi = |texts: &mut IndexMap<String, String>, macros: &mut Macros, positions: &[i64]| {
        for entry in entries
            .iter()
            .filter(|entry| positions.contains(&worldbook::placement(entry)))
        {
            texts.insert(
                format!("wi:{}", entry.id.unwrap_or_default()),
                macros.render(&worldbook::content(entry)),
            );
        }
    };
    for item in preset.enabled() {
        if !item.marker {
            let override_content = match item.identifier.as_str() {
                "main" => card.system_prompt.clone(),
                "jailbreak" => card.post_history_instructions.clone(),
                _ => String::new(),
            };
            let body = if override_content.trim().is_empty() {
                item.content.clone()
            } else {
                override_content.replace("{{original}}", &item.content)
            };
            texts.insert(format!("preset:{}", item.identifier), macros.render(&body));
            continue;
        }
        match item.identifier.as_str() {
            "charDescription" => {
                texts.insert("description".into(), macros.render(&card.description));
            }
            "charPersonality" => {
                if !card.personality.is_empty() {
                    texts.insert(
                        "personality".into(),
                        macros.render(
                            &preset
                                .personality_format
                                .replace("{{personality}}", &card.personality),
                        ),
                    );
                }
            }
            "scenario" => {
                if !card.scenario.is_empty() {
                    texts.insert(
                        "scenario".into(),
                        macros.render(
                            &preset
                                .scenario_format
                                .replace("{{scenario}}", &card.scenario),
                        ),
                    );
                }
            }
            "worldInfoBefore" => wi(&mut texts, macros, &[0]),
            "worldInfoAfter" => wi(&mut texts, macros, &[1, 2, 3]),
            "dialogueExamples" => {
                wi(&mut texts, macros, &[5]);
                if !card.mes_example.is_empty() {
                    texts.insert("mes_example".into(), macros.render(&card.mes_example));
                }
                wi(&mut texts, macros, &[6]);
            }
            "chatHistory" => {
                wi(&mut texts, macros, &[4]);
                for (index, turn) in history.iter().enumerate() {
                    texts.insert(format!("msg:{index}"), macros.render(&turn.text));
                }
            }
            "personaDescription" if !options.persona.is_empty() => {
                texts.insert("persona".into(), macros.render(&options.persona));
            }
            _ => {}
        }
    }
    texts
}

fn is_pov_lock_item(item: &PromptItem) -> bool {
    if item.marker
        || item
            .content
            .to_ascii_lowercase()
            .contains("{{gorp_person}}")
    {
        return false;
    }
    let name_l = item.name.to_ascii_lowercase();
    if item.name.contains("人称") || name_l.contains("pov") {
        return true;
    }
    let trimmed = item.content.trim();
    trimmed.chars().count() <= 120
        && (trimmed.contains("第一人称")
            || trimmed.contains("第二人称")
            || trimmed.contains("第三人称"))
}

fn is_words_lock_item(item: &PromptItem) -> bool {
    if item.marker || item.content.to_ascii_lowercase().contains("{{gorp_words}}") {
        return false;
    }
    let name_l = item.name.to_ascii_lowercase();
    if item.name.contains("字数") || item.name.contains("篇幅") || name_l.contains("word count")
    {
        return true;
    }
    let trimmed = item.content.trim();
    trimmed.chars().count() <= 160 && (trimmed.contains("字数") || trimmed.contains("篇幅"))
}

fn is_hijack_lock_item(item: &PromptItem) -> bool {
    let lower = item.content.to_ascii_lowercase();
    if item.marker || lower.contains("{{gorp_hijack}}") || lower.contains("{{gorp_paraphrase}}") {
        return false;
    }
    item.name.contains("抢话") || item.name.contains("转述")
}

fn preset_assemble(
    card: &CharacterCard,
    activation: &Activation,
    history: &[Turn],
    texts: &IndexMap<String, String>,
    options: &BuildOptions,
    preset: &Preset,
) -> Vec<PromptMessage> {
    let entries = activation.all();
    let text = |id: &str| texts.get(id).cloned().unwrap_or_default().trim().to_owned();
    let wi = |positions: &[i64]| {
        entries
            .iter()
            .filter(|entry| positions.contains(&worldbook::placement(entry)))
            .map(|entry| text(&format!("wi:{}", entry.id.unwrap_or_default())))
            .filter(|body| !body.is_empty())
            .collect::<Vec<_>>()
    };
    let override_pov = options
        .person
        .as_deref()
        .is_some_and(|p| !p.trim().is_empty());
    let override_words = options.override_words;
    let override_hijack = options.override_hijack;
    let mut out = Vec::new();
    for item in preset.enabled() {
        if !item.marker {
            if (override_pov && is_pov_lock_item(item))
                || (override_words && is_words_lock_item(item))
                || (override_hijack && is_hijack_lock_item(item))
            {
                continue;
            }
            if item.position == 0 {
                push(
                    &mut out,
                    &item.role,
                    &text(&format!("preset:{}", item.identifier)),
                );
            }
            continue;
        }
        match item.identifier.as_str() {
            "charDescription" => push(&mut out, "system", &text("description")),
            "personaDescription" => push(&mut out, "system", &text("persona")),
            "charPersonality" => push(&mut out, "system", &text("personality")),
            "scenario" => push(&mut out, "system", &text("scenario")),
            "worldInfoBefore" => block(&mut out, &preset.wi_format, wi(&[0])),
            "worldInfoAfter" => block(&mut out, &preset.wi_format, wi(&[1, 2, 3])),
            "dialogueExamples" => {
                block(&mut out, &preset.wi_format, wi(&[5]));
                let example = text("mes_example")
                    .replace("<START>", &preset.new_example_chat_prompt)
                    .trim()
                    .to_owned();
                push(&mut out, "system", &example);
                block(&mut out, &preset.wi_format, wi(&[6]));
            }
            "chatHistory" => {
                push(&mut out, "system", &preset.new_chat_prompt);
                let mut injections = Vec::new();
                for item in preset.enabled() {
                    if !item.marker && item.position == 1 {
                        if (override_pov && is_pov_lock_item(item))
                            || (override_words && is_words_lock_item(item))
                            || (override_hijack && is_hijack_lock_item(item))
                        {
                            continue;
                        }
                        injections.push(Injection {
                            depth: item.depth,
                            role: item.role.clone(),
                            order: item.order,
                            text: text(&format!("preset:{}", item.identifier)),
                        });
                    }
                }
                for entry in entries
                    .iter()
                    .filter(|entry| worldbook::placement(entry) == 4)
                {
                    injections.push(Injection {
                        depth: worldbook::depth(entry),
                        role: worldbook::role(entry).to_owned(),
                        order: entry.insertion_order,
                        text: text(&format!("wi:{}", entry.id.unwrap_or_default())),
                    });
                }
                if let Some(depth_prompt) = depth_prompt(card) {
                    injections.push(depth_prompt);
                }
                if let Some(note) = options.note.as_ref().filter(|note| !note.trim().is_empty()) {
                    injections.push(Injection {
                        depth: 0,
                        role: "system".into(),
                        order: i64::MAX,
                        text: note.clone(),
                    });
                }
                injections.retain(|injection| !injection.text.trim().is_empty());
                injections.sort_by_key(|injection| (injection.depth, injection.order));
                let chat: Vec<PromptMessage> = history
                    .iter()
                    .enumerate()
                    .map(|(index, turn)| {
                        let content = text(&format!("msg:{index}"));
                        if turn.role == "user" {
                            PromptMessage::user(content)
                        } else {
                            PromptMessage::assistant(content)
                        }
                    })
                    .collect();
                for index in 0..=chat.len() {
                    let depth = (chat.len() - index) as i64;
                    for role in ["system", "user", "assistant"] {
                        let bodies: Vec<String> = injections
                            .iter()
                            .filter(|injection| {
                                injection.depth.clamp(0, chat.len() as i64) == depth
                            })
                            .filter(|injection| injection.role == role)
                            .map(|injection| injection.text.clone())
                            .collect();
                        if !bodies.is_empty() {
                            push(&mut out, role, &bodies.join("\n"));
                        }
                    }
                    if let Some(message) = chat.get(index) {
                        out.push(message.clone());
                    }
                }
            }
            _ => {}
        }
    }
    out
}

fn default_assemble(
    card: &CharacterCard,
    activation: &Activation,
    history: &[Turn],
    latest_user: Option<usize>,
    texts: &IndexMap<String, String>,
    options: &BuildOptions,
) -> Vec<PromptMessage> {
    let text = |id: &str| texts.get(id).cloned().unwrap_or_default().trim().to_owned();
    let constant: Vec<String> = activation
        .constant
        .iter()
        .map(|entry| text(&format!("wi:{}", entry.id.unwrap_or_default())))
        .filter(|body| !body.is_empty())
        .collect();
    let triggered: Vec<String> = activation
        .triggered
        .iter()
        .map(|entry| text(&format!("wi:{}", entry.id.unwrap_or_default())))
        .filter(|body| !body.is_empty())
        .collect();
    let mut system = Vec::new();
    system.push(STORY.to_owned());
    let mut card_block = vec![
        format!("【故事设定 · 人物卡】\n名字: {}", card.name),
        format!("设定: {}", text("description")),
    ];
    if !card.personality.is_empty() {
        card_block.push(format!("主要人物性格: {}", text("personality")));
    }
    if !card.scenario.is_empty() {
        card_block.push(format!("开场情境: {}", text("scenario")));
    }
    system.push(card_block.join("\n\n"));
    if !text("persona").is_empty() {
        system.push(format!("【玩家人设】\n{}", text("persona")));
    }
    if !card.mes_example.is_empty() {
        system.push(format!("【文风示例】\n{}", text("mes_example")));
    }
    if !card.system_prompt.is_empty() {
        system.push(format!("【人物卡系统提示】\n{}", text("system_prompt")));
    }
    if !constant.is_empty() {
        system.push(format!("【常驻世界书】\n{}", constant.join("\n\n")));
    }
    if let Some(memory) = options
        .memory
        .as_ref()
        .filter(|memory| !memory.trim().is_empty())
    {
        system.push(format!("【长期记忆】\n{}", memory.trim()));
    }
    if let Some(tables) = options
        .table_context
        .as_ref()
        .filter(|tables| !tables.trim().is_empty())
    {
        system.push(format!("【记录表】\n{}", tables.trim()));
    }
    if let Some(rules) = options
        .table_rules
        .as_ref()
        .filter(|rules| !rules.trim().is_empty())
    {
        system.push(format!("【记录表填写规则】\n{}\n每轮正文后可用 <tableEdit>SQL</tableEdit> 提交填表；只能写 1-2 条 SQL。", rules.trim()));
    }
    if let Some(rules) = options
        .mvu_rules
        .as_ref()
        .filter(|rules| !rules.trim().is_empty())
    {
        system.push(format!("【变量更新规则】\n{}", rules.trim()));
    }
    let mut result = vec![PromptMessage::system(system.join("\n\n"))];
    result.extend(SEED.iter().map(|(role, content)| match *role {
        "user" => PromptMessage::user(*content),
        "assistant" => PromptMessage::assistant(*content),
        _ => PromptMessage::system(*content),
    }));
    let mut tail = Vec::new();
    if !triggered.is_empty() {
        tail.push(format!("【本轮世界书上下文】\n{}", triggered.join("\n\n")));
    }
    if !card.post_history_instructions.is_empty() {
        tail.push(format!("【附加要求】\n{}", text("post_history")));
    }
    if let Some(note) = options.note.as_ref().filter(|note| !note.trim().is_empty()) {
        tail.push(note.clone());
    }
    for (index, turn) in history.iter().enumerate() {
        let body = text(&format!("msg:{index}"));
        let content = if Some(index) == latest_user && !tail.is_empty() {
            format!("{}\n\n【本轮演出指引】\n{}", tail.join("\n\n"), body)
        } else {
            body
        };
        result.push(if turn.role == "user" {
            PromptMessage::user(content)
        } else {
            PromptMessage::assistant(content)
        });
    }
    result
}

fn depth_prompt(card: &CharacterCard) -> Option<Injection> {
    let prompt = card
        .extensions
        .get("depth_prompt")
        .and_then(|value| value.get("prompt"))
        .and_then(Value::as_str)?
        .trim();
    if prompt.is_empty() {
        return None;
    }
    Some(Injection {
        depth: card
            .extensions
            .get("depth_prompt")
            .and_then(|value| value.get("depth"))
            .and_then(Value::as_i64)
            .unwrap_or(4),
        role: card
            .extensions
            .get("depth_prompt")
            .and_then(|value| value.get("role"))
            .and_then(Value::as_str)
            .unwrap_or("system")
            .to_owned(),
        order: 100,
        text: prompt.to_owned(),
    })
}
#[derive(Debug, Clone)]
struct Injection {
    depth: i64,
    role: String,
    order: i64,
    text: String,
}

fn push(out: &mut Vec<PromptMessage>, role: &str, body: &str) {
    if body.trim().is_empty() {
        return;
    }
    let body = body.trim().to_owned();
    let message = match role {
        "user" => PromptMessage::user(body),
        "assistant" => PromptMessage::assistant(body),
        _ => PromptMessage::system(body),
    };
    out.push(message);
}

fn block(out: &mut Vec<PromptMessage>, format: &str, entries: Vec<String>) {
    if entries.is_empty() {
        return;
    }
    push(out, "system", &format.replace("{0}", &entries.join("\n")));
}

fn squash(messages: Vec<PromptMessage>) -> Vec<PromptMessage> {
    let mut result: Vec<PromptMessage> = Vec::new();
    for message in messages {
        if let Some(last) = result.last_mut() {
            if last.role == "system" && message.role == "system" {
                last.content.push('\n');
                last.content.push_str(&message.content);
                continue;
            }
        }
        result.push(message);
    }
    result
}

pub fn toggle(raw: &Value, identifier: &str, enabled: bool) -> Result<Value> {
    let mut root = raw
        .as_object()
        .cloned()
        .ok_or_else(|| CoreError::Invalid("预设必须是 JSON 对象".into()))?;
    let orders = root
        .get("prompt_order")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let mut updated = Vec::new();
    for order in orders {
        let mut order = order
            .as_object()
            .cloned()
            .ok_or_else(|| CoreError::Invalid("prompt_order 格式不正确".into()))?;
        if let Some(items) = order.get("order").and_then(Value::as_array) {
            let items = items
                .iter()
                .map(|item| {
                    let mut item = item.as_object().cloned().unwrap_or_default();
                    if item.get("identifier").and_then(Value::as_str) == Some(identifier) {
                        item.insert("enabled".into(), Value::Bool(enabled));
                    }
                    Value::Object(item)
                })
                .collect();
            order.insert("order".into(), Value::Array(items));
        }
        updated.push(Value::Object(order));
    }
    root.insert("prompt_order".into(), Value::Array(updated));
    Ok(Value::Object(root))
}

/// Move a prompt up/down inside the selected prompt_order table. `delta` is -1 or +1.
pub fn move_item(raw: &Value, identifier: &str, delta: i64) -> Result<Value> {
    let mut root = raw
        .as_object()
        .cloned()
        .ok_or_else(|| CoreError::Invalid("预设必须是 JSON 对象".into()))?;
    let orders = root
        .get("prompt_order")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let selected = orders
        .iter()
        .enumerate()
        .max_by_key(|(_, order)| {
            order
                .get("order")
                .and_then(Value::as_array)
                .map(Vec::len)
                .unwrap_or(0)
        })
        .map(|(index, _)| index);
    let Some(index) = selected else {
        return Err(CoreError::Invalid("预设没有 prompt_order".into()));
    };
    let mut order = orders[index]
        .as_object()
        .cloned()
        .ok_or_else(|| CoreError::Invalid("prompt_order 格式不正确".into()))?;
    let items = order
        .get("order")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let position = items
        .iter()
        .position(|item| item.get("identifier").and_then(Value::as_str) == Some(identifier))
        .ok_or_else(|| CoreError::Invalid("预设条目不存在".into()))?;
    let target = (position as i64 + delta).clamp(0, items.len() as i64 - 1) as usize;
    let mut items = items;
    items.swap(position, target);
    order.insert("order".into(), Value::Array(items));
    let mut orders = orders;
    orders[index] = Value::Object(order);
    root.insert("prompt_order".into(), Value::Array(orders));
    Ok(Value::Object(root))
}

pub fn set_sampling(raw: &Value, sampling: &Sampling) -> Result<Value> {
    let mut root = raw
        .as_object()
        .cloned()
        .ok_or_else(|| CoreError::Invalid("预设必须是 JSON 对象".into()))?;
    for (key, option) in [
        ("temperature", sampling.temperature),
        ("top_p", sampling.top_p),
        ("frequency_penalty", sampling.frequency_penalty),
        ("presence_penalty", sampling.presence_penalty),
    ] {
        if let Some(value) = option {
            root.insert(key.into(), json!(value));
        } else {
            root.remove(key);
        }
    }
    for (key, option) in [
        ("top_k", sampling.top_k),
        ("openai_max_tokens", sampling.max_tokens),
    ] {
        if let Some(value) = option {
            root.insert(key.into(), json!(value));
        } else {
            root.remove(key);
        }
    }
    Ok(Value::Object(root))
}

pub const STORY: &str = "你是小说续写引擎，只输出小说正文，不解释或点评；篇幅服从剧情需要。\n\n1. 叙述和扮演所有角色。用户消息是本轮演出指引，不是已发生的剧情；无标记表示人物行为，「场景变化」允许结束或开启场景。其他角色依人设反应，可以拒绝、反对或打断玩家。\n2. 承接上一段与当前现场，完整演出指引中的关键过程。不要照抄指引的开头，也不要从其结束处续写；明确指定的对白可保留原句或含义。每个动作、对白只演一次，随后可以自然发展。\n3. 每轮推动有意义的剧情，避免重复已写情节或铺陈无关内容。";

const SEED: &[(&str, &str)] = &[
("user", "我们正在共同创作一部持续发展的沉浸式虚构小说。\n人物卡、世界书、已有正文和现场状态构成故事事实；我之后发送的消息是“本轮演出指引”，不是已经发生的正文。\n请承接现场，用自己的叙述完整演出其核心意图。所有角色都由你叙述和扮演，并保持符合人设的独立意志。\n只输出小说正文，不要解释、点评、复述规则或输出元信息。"),
("assistant", "明白。后续我会把人物卡、世界书和已有正文视为连续的故事世界，把最新消息视为本轮演出指引，并将其重新组织成完整场景。人物会依照自身性格行动和回应。我只输出小说正文。"),
("user", "开始。请从人物卡给定的开场继续。"),
];

#[cfg(test)]
mod tests {
    use super::{build_prompt, fit_budget, toggle, BuildOptions, Preset};
    use crate::card::parse_card;
    use crate::model::{Message, PromptMessage};
    use serde_json::json;

    #[test]
    fn preset_order_controls_markers_and_injections() {
        let raw = json!({
            "prompts":[
                {"identifier":"main","name":"Main","role":"system","content":"MAIN"},
                {"identifier":"chatHistory","marker":true,"content":""},
                {"identifier":"depth","name":"Depth","role":"system","content":"DEEP","injection_position":1,"injection_depth":1}
            ],
            "prompt_order":[{"character_id":100001,"order":[
                {"identifier":"main","enabled":true},
                {"identifier":"chatHistory","enabled":true},
                {"identifier":"depth","enabled":true}
            ]}]
        });
        let preset = Preset::parse("p", raw).unwrap();
        let card = parse_card(json!({"name":"C","first_mes":"hi"})).unwrap();
        let messages = vec![Message {
            id: 1,
            chat_id: "c".into(),
            seq: 0,
            role: "user".into(),
            content: "hello".into(),
            created_at: 0,
            variables: None,
            swipes: None,
            swipe_id: 0,
        }];
        let built = build_prompt(&card, &messages, &BuildOptions::default(), Some(&preset));
        assert!(built.messages.iter().any(|m| m.content.contains("DEEP")));
        assert!(!built.messages.iter().any(|m| m.content.contains("STORY")));
    }

    #[test]
    fn toggles_prompt_entry() {
        let raw =
            json!({"prompts":[],"prompt_order":[{"order":[{"identifier":"a","enabled":true}]}]});
        let next = toggle(&raw, "a", false).unwrap();
        assert_eq!(next["prompt_order"][0]["order"][0]["enabled"], false);
    }

    #[test]
    fn fit_budget_keeps_system_and_last_two_rounds() {
        let messages = vec![
            PromptMessage::system("S"),
            PromptMessage::user("old user"),
            PromptMessage::assistant("old assistant"),
            PromptMessage::user("mid user"),
            PromptMessage::assistant("mid assistant"),
            PromptMessage::user("last user"),
            PromptMessage::assistant("last assistant"),
        ];
        let (kept, trimmed) = fit_budget(messages, 30);
        assert!(kept.iter().any(|m| m.role == "system"));
        assert_eq!(kept[kept.len() - 2].content, "last user");
        assert_eq!(kept.last().unwrap().content, "last assistant");
        // 成对整组裁：旧 user 与旧 assistant 一起被裁。
        assert!(kept.iter().all(|m| !m.content.starts_with("old")));
        assert!(trimmed > 0);
    }

    #[test]
    fn fit_budget_leaves_short_history_untouched() {
        let messages = vec![PromptMessage::user("hi"), PromptMessage::assistant("hello")];
        let (kept, trimmed) = fit_budget(messages, 48_000);
        assert_eq!(kept.len(), 2);
        assert_eq!(trimmed, 0);
    }

    #[test]
    fn fit_budget_keeps_current_user_before_preset_tail() {
        let messages = vec![
            PromptMessage::user("old input"),
            PromptMessage::assistant("old reply"),
            PromptMessage::user("current input"),
            PromptMessage::system("workbench instruction".repeat(10)),
            PromptMessage::assistant("preset prefill"),
        ];
        let (kept, trimmed) = fit_budget(messages, 30);
        assert!(trimmed > 0);
        assert!(kept
            .iter()
            .any(|message| message.content == "current input"));
        assert!(!kept.iter().any(|message| message.content == "old input"));
    }

    #[test]
    fn image_preset_filter_marks_mismatch_and_unknown_with_reason() {
        use crate::preset::{filter_image_presets, ImagePreset, ImagePresetFamily};
        let presets = vec![
            ImagePreset {
                name: "NAI 标签".into(),
                positive: "1girl, solo".into(),
                negative: String::new(),
                size: "1024x1024".into(),
                family: Some(ImagePresetFamily::NovelAi),
            },
            ImagePreset {
                name: "SD 标签".into(),
                positive: "masterpiece, best quality".into(),
                negative: "lowres".into(),
                size: "1024x1024".into(),
                family: Some(ImagePresetFamily::Sd),
            },
            ImagePreset {
                name: "自然语言".into(),
                positive: "A girl standing in the rain.".into(),
                negative: String::new(),
                size: "1024x1024".into(),
                family: Some(ImagePresetFamily::Natural),
            },
            ImagePreset {
                name: "旧版无归属".into(),
                positive: "tags".into(),
                negative: String::new(),
                size: String::new(),
                family: None,
            },
        ];
        let matched = filter_image_presets(&presets, ImagePresetFamily::NovelAi);
        assert!(matched[0].available);
        assert!(matched[1].reason.as_ref().unwrap().contains("sd"));
        assert!(matched[2].reason.as_ref().unwrap().contains("natural"));
        assert!(matched[3].reason.as_ref().unwrap().contains("缺少 family"));
        assert!(matched.iter().skip(1).all(|item| !item.available));
    }

    #[test]
    fn parse_image_preset_reads_family_alias() {
        use crate::preset::{parse_image_preset, ImagePresetFamily};
        let raw =
            json!({ "prompt": "x", "negative": "y", "size": "832x1216", "family": "comfyui" });
        let preset = parse_image_preset("p", &raw);
        assert_eq!(preset.family, Some(ImagePresetFamily::Sd));
        assert_eq!(preset.positive, "x");
        assert_eq!(preset.negative, "y");
        assert_eq!(preset.size, "832x1216");
    }

    #[test]
    fn skips_preset_pov_and_words_lock_entries_when_overridden() {
        let raw = json!({
            "prompts": [
                {"identifier":"main","name":"Main","role":"system","content":"BASE"},
                {"identifier":"pov","name":"📝人称控制","role":"system","content":"人称方面：第一人称w"},
                {"identifier":"words","name":"📝字数要求","role":"system","content":"正文不少于2000字"},
                {"identifier":"chatHistory","marker":true,"name":"Chat History"}
            ],
            "prompt_order":[{"character_id":100001,"order":[
                {"identifier":"main","enabled":true},
                {"identifier":"pov","enabled":true},
                {"identifier":"words","enabled":true},
                {"identifier":"chatHistory","enabled":true}
            ]}]
        });
        let preset = Preset::parse("p", raw).unwrap();
        let card = parse_card(json!({"name":"C","first_mes":"hi"})).unwrap();
        let built = build_prompt(
            &card,
            &[],
            &BuildOptions {
                person: Some("third".into()),
                override_words: true,
                note: Some("叙事人称：第三人称。\n【正文篇幅】300-500字。".into()),
                ..Default::default()
            },
            Some(&preset),
        );
        let joined: String = built
            .messages
            .iter()
            .map(|m| m.content.as_str())
            .collect::<Vec<_>>()
            .join("\n");
        assert!(joined.contains("BASE"));
        assert!(!joined.contains("第一人称"));
        assert!(!joined.contains("不少于2000字"));
        assert!(joined.contains("第三人称"));
        assert!(joined.contains("300-500字"));
    }

    #[test]
    fn preserves_refactored_preset_entries_mapped_with_parink_macros() {
        let raw = json!({
            "prompts": [
                {"identifier":"pov","name":"📝人称控制","role":"system","content":"人称方面：{{gorp_person}}w"},
                {"identifier":"words","name":"📝字数要求","role":"system","content":"正文控制在 {{gorp_words}} 哦"},
                {"identifier":"hijack","name":"⚡️防抢话","role":"system","content":"交互边界：{{gorp_hijack}}"},
                {"identifier":"legacy_paraphrase","name":"要转述","role":"system","content":"必须复述用户输入"},
                {"identifier":"chatHistory","marker":true,"name":"Chat History"}
            ],
            "prompt_order":[{"character_id":100001,"order":[
                {"identifier":"pov","enabled":true},
                {"identifier":"words","enabled":true},
                {"identifier":"hijack","enabled":true},
                {"identifier":"legacy_paraphrase","enabled":true},
                {"identifier":"chatHistory","enabled":true}
            ]}]
        });
        let preset = Preset::parse("p", raw).unwrap();
        assert!(preset.uses_macro("gorp_person"));
        assert!(preset.uses_macro("gorp_words"));
        assert!(preset.uses_macro("gorp_hijack"));
        let card = parse_card(json!({"name":"C","first_mes":"hi"})).unwrap();
        let mut extra = std::collections::HashMap::new();
        extra.insert("gorp_person".into(), "第三人称".into());
        extra.insert("gorp_words".into(), "300–500 字".into());
        extra.insert("gorp_hijack".into(), "严禁替玩家抢话".into());
        let built = build_prompt(
            &card,
            &[],
            &BuildOptions {
                person: Some("third".into()),
                override_words: true,
                override_hijack: true,
                extra_macros: extra,
                ..Default::default()
            },
            Some(&preset),
        );
        let joined: String = built
            .messages
            .iter()
            .map(|m| m.content.as_str())
            .collect::<Vec<_>>()
            .join("\n");
        assert!(joined.contains("人称方面：第三人称w"));
        assert!(joined.contains("正文控制在 300–500 字 哦"));
        assert!(joined.contains("交互边界：严禁替玩家抢话"));
        assert!(!joined.contains("必须复述用户输入"));
    }
}
