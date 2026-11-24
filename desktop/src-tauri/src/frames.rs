use std::collections::{HashMap, HashSet};

use gorp_core::card_frames::{self, FrameMessage, ScriptLayerScript};
use gorp_core::llm::stream_model;
use gorp_core::macros::Macros;
use gorp_core::model::{CharacterCard, Message, PromptMessage};
use gorp_core::preset::{build_prompt, BuildOptions};
use gorp_core::worldbook;
use gorp_core::worldbooks::{helper_entries, primary_name, Binding};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use tauri::{AppHandle, State};
use tokio_util::sync::CancellationToken;

use crate::commands::{
    apply_sampling, config_for_profile, load_generation_features, resolve_stage_profile, setting_on,
};
use crate::ejs::GLOBAL_VAR_KEY;
use crate::{workbench, AppState};

const LODASH_JS: &str = include_str!("../../public/template/lodash.min.js");
const JQUERY_JS: &str = include_str!("../../public/frame/jquery.min.js");
const HELPER_JS: &str = include_str!("../../public/frame/helper.js");
const ACU_DICE_JS: &str = include_str!("../../public/frame/acu-dice.js");
const SCRIPTS_JS: &str = include_str!("../../public/frame/scripts.js");

const MAX_FRAME_MESSAGES: usize = 200;
const DICE_DISABLED_MSG: &str = "骰子插件未启用，请先在设置 → 插件里打开";
const DEFAULT_RAW_ORDER: [&str; 9] = [
    "world_info_before",
    "persona_description",
    "char_description",
    "char_personality",
    "scenario",
    "world_info_after",
    "dialogue_examples",
    "chat_history",
    "user_input",
];

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FrameRuntime {
    pub scripts: Vec<String>,
    pub layer: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FrameContext {
    pub data: Value,
    pub scripts: Vec<ScriptLayerScript>,
    #[serde(default)]
    pub display_regex_scripts: Vec<Value>,
}

fn text(error: impl std::fmt::Display) -> String {
    error.to_string()
}

fn decode_vars_object(raw: Option<&str>) -> Map<String, Value> {
    raw.and_then(|s| serde_json::from_str::<Value>(s).ok())
        .and_then(|v| v.as_object().cloned())
        .unwrap_or_default()
}

fn message_swipes(message: &Message, card: &CharacterCard) -> Option<Vec<String>> {
    if let Some(raw) = message.swipes.as_deref() {
        if let Ok(items) = serde_json::from_str::<Vec<Value>>(raw) {
            let texts: Vec<String> = items
                .into_iter()
                .filter_map(|item| {
                    item.as_str().map(str::to_owned).or_else(|| {
                        item.get("content")
                            .and_then(Value::as_str)
                            .map(str::to_owned)
                    })
                })
                .collect();
            if !texts.is_empty() {
                return Some(texts);
            }
        }
    }
    if message.seq == 0 && message.role == "opening" {
        let openings: Vec<String> = card
            .openings()
            .into_iter()
            .map(|item| item.text)
            .filter(|t| !t.trim().is_empty())
            .collect();
        if !openings.is_empty() {
            return Some(openings);
        }
    }
    None
}

fn load_global_vars(store: &gorp_core::Store) -> Value {
    store
        .setting(GLOBAL_VAR_KEY)
        .ok()
        .flatten()
        .and_then(|raw| serde_json::from_str::<Value>(&raw).ok())
        .filter(|v| v.is_object())
        .unwrap_or_else(|| json!({}))
}

pub(crate) fn build_frame_context(
    store: &gorp_core::Store,
    chat_id: &str,
) -> Result<FrameContext, String> {
    let chat = store
        .get_chat(chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let raw_card = store.read_card(&chat.card_id).map_err(text)?;
    let card = workbench::apply_profile_to_card(store, &chat.card_id, raw_card.clone());
    let all_messages = store.all_messages(chat_id).map_err(text)?;
    let truncated_before = all_messages.len().saturating_sub(MAX_FRAME_MESSAGES);
    let tail = &all_messages[truncated_before..];

    let user_name = store
        .setting("user_name")
        .map_err(text)?
        .filter(|value| !value.trim().is_empty())
        .unwrap_or_else(|| "你".into());
    let global = load_global_vars(store);

    let mut latest_local = Map::new();
    let frame_messages: Vec<FrameMessage> = tail
        .iter()
        .map(|message| {
            let vars_root = decode_vars_object(message.variables.as_deref());
            if let Some(local) = vars_root.get("local").and_then(Value::as_object) {
                if !local.is_empty() {
                    latest_local = local.clone();
                }
            }
            let message_vars = vars_root
                .get("message")
                .and_then(Value::as_object)
                .filter(|obj| !obj.is_empty())
                .cloned()
                .map(Value::Object);
            let role = if message.role == "user" {
                "user"
            } else {
                "assistant"
            };
            let name = if role == "user" {
                user_name.clone()
            } else {
                card.name.clone()
            };
            let swipes = message_swipes(message, &card);
            FrameMessage {
                role: role.to_owned(),
                name,
                text: message.content.clone(),
                variables: message_vars,
                swipes,
                swipe_id: message.swipe_id,
            }
        })
        .collect();

    if latest_local.is_empty() {
        for message in &all_messages {
            let vars_root = decode_vars_object(message.variables.as_deref());
            if let Some(local) = vars_root.get("local").and_then(Value::as_object) {
                if !local.is_empty() {
                    latest_local = local.clone();
                }
            }
        }
    }

    let books = store.worldbooks();
    let mut book_names = books.names().unwrap_or_default();
    let binding = books.binding(&chat.card_id).unwrap_or_default();
    let primary = primary_name(&binding, &raw_card);
    if !primary.is_empty() && !book_names.contains(&primary) {
        book_names.push(primary.clone());
        book_names.sort();
    }
    let worldbooks_json = json!({
        "names": book_names,
        "char": {
            "primary": if primary.is_empty() { Value::Null } else { Value::String(primary) },
            "additional": binding.additional,
        }
    });

    let data = card_frames::build_frame_data(
        &frame_messages,
        Value::Object(latest_local),
        global,
        &user_name,
        &card.name,
        chat_id,
        worldbooks_json,
        truncated_before,
    );
    let scripts = card_frames::parse_script_layer(&card.extensions, false);
    let mut display_regex_scripts: Vec<Value> = card
        .extensions
        .get("regex_scripts")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    if let Ok(Some(preset)) = crate::features::active_preset(store) {
        if let Some(preset_rx) = preset
            .raw
            .get("extensions")
            .and_then(|e| e.get("regex_scripts"))
            .and_then(Value::as_array)
        {
            display_regex_scripts.extend(preset_rx.iter().cloned());
        }
    }
    Ok(FrameContext {
        data,
        scripts,
        display_regex_scripts,
    })
}

fn raw_card_book_entries(raw_card: &CharacterCard) -> Option<Vec<Value>> {
    raw_card
        .raw
        .get("data")
        .and_then(|d| d.get("character_book"))
        .or_else(|| raw_card.raw.get("character_book"))
        .and_then(|book| book.get("entries"))
        .and_then(Value::as_array)
        .cloned()
}

fn read_book_entries(
    store: &gorp_core::Store,
    card_id: &str,
    raw_card: &CharacterCard,
    name: &str,
) -> Result<Option<Vec<Value>>, String> {
    if let Some(entries) = store.worldbook_read(name).map_err(text)? {
        return Ok(Some(
            crate::workbench_assets::apply_worldbook_profile_raw(store, name, entries),
        ));
    }
    let binding = store.worldbook_binding(card_id).unwrap_or_default();
    let primary = primary_name(&binding, raw_card);
    if name == primary {
        if let Some(entries) = raw_card_book_entries(raw_card) {
            return Ok(Some(entries));
        }
    }
    Ok(None)
}

fn arg_name(args: &Value) -> Result<String, String> {
    args.get("name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|name| !name.is_empty())
        .map(str::to_owned)
        .ok_or_else(|| "缺少世界书名字".to_owned())
}

fn replace_variables(
    store: &gorp_core::Store,
    chat_id: &str,
    args: &Value,
) -> Result<Value, String> {
    let var_type = args.get("type").and_then(Value::as_str).unwrap_or("chat");
    let value = args
        .get("value")
        .and_then(Value::as_object)
        .cloned()
        .unwrap_or_default();
    if var_type == "global" {
        let encoded = serde_json::to_string(&Value::Object(value)).map_err(text)?;
        store
            .set_setting(GLOBAL_VAR_KEY, Some(&encoded))
            .map_err(text)?;
        return Ok(Value::Null);
    }
    let messages = store.all_messages(chat_id).map_err(text)?;
    if messages.is_empty() {
        return Ok(Value::Null);
    }
    let target_index = if var_type == "message" {
        let raw_id = args.get("message_id").and_then(Value::as_i64);
        match raw_id {
            None => messages.len() - 1,
            Some(idx) if idx < 0 => {
                let abs = (-idx) as usize;
                messages.len().saturating_sub(abs)
            }
            Some(idx) => (idx as usize).min(messages.len() - 1),
        }
    } else {
        messages.len() - 1
    };
    let target = &messages[target_index];
    let mut root = decode_vars_object(target.variables.as_deref());
    if root.is_empty() {
        for prev in messages[..=target_index].iter().rev() {
            let candidate = decode_vars_object(prev.variables.as_deref());
            if !candidate.is_empty() {
                root = candidate;
                break;
            }
        }
    }
    let slot = if var_type == "message" {
        "message"
    } else {
        "local"
    };
    root.insert(slot.into(), Value::Object(value));
    let encoded = serde_json::to_string(&Value::Object(root)).map_err(text)?;
    store
        .update_variables(target.id, Some(&encoded))
        .map_err(text)?;
    Ok(Value::Null)
}

fn helper_regex(raw: &Value, index: usize) -> Option<Value> {
    let obj = raw.as_object()?;
    let str_of = |key: &str| obj.get(key).and_then(Value::as_str).map(str::to_owned);
    let bool_of = |key: &str| {
        obj.get(key).and_then(|v| {
            v.as_bool()
                .or_else(|| v.as_str().map(|s| s.eq_ignore_ascii_case("true")))
        })
    };
    let placements: Vec<i64> = obj
        .get("placement")
        .and_then(Value::as_array)
        .map(|arr| arr.iter().filter_map(Value::as_i64).collect())
        .unwrap_or_default();
    let has = |target: i64| placements.contains(&target);
    let markdown = bool_of("markdownOnly").unwrap_or(false);
    let prompt = bool_of("promptOnly").unwrap_or(false);
    Some(json!({
        "id": str_of("id").unwrap_or_else(|| format!("regex-{index}")),
        "script_name": str_of("scriptName").unwrap_or_default(),
        "enabled": !bool_of("disabled").unwrap_or(false),
        "run_on_edit": bool_of("runOnEdit").unwrap_or(false),
        "scope": "character",
        "find_regex": str_of("findRegex").unwrap_or_default(),
        "replace_string": str_of("replaceString").unwrap_or_default(),
        "source": {
            "user_input": has(1),
            "ai_output": has(2),
            "slash_command": has(3),
            "world_info": has(5),
        },
        "destination": {
            "display": markdown || !prompt,
            "prompt": prompt || !markdown,
        },
        "min_depth": obj.get("minDepth").and_then(Value::as_i64),
        "max_depth": obj.get("maxDepth").and_then(Value::as_i64),
    }))
}

pub(crate) fn frame_call_sync(
    store: &gorp_core::Store,
    dice: &gorp_core::acu_dice::DiceService,
    chat_id: &str,
    method: &str,
    args: Value,
) -> Result<Value, String> {
    let chat = store
        .get_chat(chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let trimmed = method.trim();
    if trimmed.to_ascii_lowercase().starts_with("acudice.") {
        if !setting_on(store, "plugin_dice") {
            return Ok(json!({ "error": DICE_DISABLED_MSG }));
        }
        return crate::extras::acu_dice_call_inner(store, dice, chat_id, trimmed, Some(args));
    }
    let card_id = chat.card_id.clone();
    let raw_card = store.read_card(&card_id).map_err(text)?;
    let card = workbench::apply_profile_to_card(store, &card_id, raw_card.clone());
    match trimmed {
        "replaceVariables" => replace_variables(store, chat_id, &args),
        "getWorldbook" => {
            let name = arg_name(&args)?;
            let entries = read_book_entries(store, &card_id, &raw_card, &name)?
                .ok_or_else(|| format!("世界书「{name}」不存在"))?;
            Ok(Value::Array(helper_entries::to_helper(&entries)))
        }
        "replaceWorldbook" => {
            let name = arg_name(&args)?;
            let previous = read_book_entries(store, &card_id, &raw_card, &name)?
                .ok_or_else(|| format!("世界书「{name}」不存在"))?;
            let entries = args
                .get("entries")
                .and_then(Value::as_array)
                .map(Vec::as_slice)
                .unwrap_or(&[]);
            let next = helper_entries::from_helper(entries, &previous);
            store.worldbook_write(&name, &next).map_err(text)?;
            Ok(Value::Array(helper_entries::to_helper(&next)))
        }
        "createWorldbook" => {
            let name = arg_name(&args)?;
            if read_book_entries(store, &card_id, &raw_card, &name)?.is_some() {
                return Ok(Value::Bool(false));
            }
            let entries = args
                .get("entries")
                .and_then(Value::as_array)
                .map(Vec::as_slice)
                .unwrap_or(&[]);
            let next = helper_entries::from_helper(entries, &[]);
            store.worldbook_write(&name, &next).map_err(text)?;
            Ok(Value::Bool(true))
        }
        "deleteWorldbook" => {
            let name = arg_name(&args)?;
            Ok(Value::Bool(store.worldbook_delete(&name).map_err(text)?))
        }
        "rebindCharWorldbooks" => {
            let primary = args
                .get("primary")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|v| !v.is_empty())
                .map(str::to_owned);
            let mut additional = Vec::new();
            if let Some(items) = args.get("additional").and_then(Value::as_array) {
                for item in items {
                    if let Some(name) = item
                        .as_str()
                        .map(str::trim)
                        .filter(|v| !v.is_empty())
                        .map(str::to_owned)
                    {
                        if !additional.contains(&name) {
                            additional.push(name);
                        }
                    }
                }
            }
            store
                .worldbook_set_binding(
                    &card_id,
                    &Binding {
                        primary,
                        additional,
                    },
                )
                .map_err(text)?;
            Ok(Value::Null)
        }
        "getCharacter" => Ok(raw_card.raw),
        "getTavernRegexes" => {
            let list = card
                .extensions
                .get("regex_scripts")
                .and_then(Value::as_array)
                .map(|arr| {
                    arr.iter()
                        .enumerate()
                        .filter_map(|(idx, item)| helper_regex(item, idx))
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default();
            Ok(Value::Array(list))
        }
        "getScriptTrees" => Ok(raw_card
            .extensions
            .get("tavern_helper")
            .and_then(|helper| helper.get("scripts"))
            .and_then(Value::as_array)
            .cloned()
            .map(Value::Array)
            .unwrap_or_else(|| Value::Array(Vec::new()))),
        "loadWorldInfo" => {
            let name = arg_name(&args)?;
            let Some(entries) = read_book_entries(store, &card_id, &raw_card, &name)? else {
                return Ok(Value::Null);
            };
            let mut map = Map::new();
            for (index, entry) in entries.into_iter().enumerate() {
                let key = entry
                    .get("uid")
                    .or_else(|| entry.get("id"))
                    .and_then(|v| {
                        v.as_str()
                            .map(str::to_owned)
                            .or_else(|| v.as_i64().map(|n| n.to_string()))
                    })
                    .unwrap_or_else(|| index.to_string());
                map.insert(key, entry);
            }
            Ok(json!({ "entries": Value::Object(map) }))
        }
        _ => Err(format!("不支持的接口：{trimmed}")),
    }
}

fn prompt_msg(role: &str, content: String) -> PromptMessage {
    PromptMessage {
        role: role.to_owned(),
        content,
        ..Default::default()
    }
}

fn build_raw_frame_messages(
    card: &CharacterCard,
    user_name: &str,
    persona: &str,
    turns: &[Message],
    input: Option<&str>,
    config: &Value,
) -> Vec<PromptMessage> {
    let mut macros = Macros::new(
        user_name,
        &card.name,
        HashMap::new(),
        HashMap::new(),
        HashMap::new(),
    );
    let overrides = config
        .get("overrides")
        .and_then(Value::as_object)
        .cloned()
        .unwrap_or_default();

    let mut scan_texts: Vec<String> = Vec::new();
    if let Some(input_text) = input.filter(|s| !s.trim().is_empty()) {
        scan_texts.push(input_text.to_owned());
    }
    for msg in turns.iter().rev() {
        if msg.role != "opening" {
            scan_texts.push(msg.content.clone());
        }
    }
    let forced = HashSet::new();
    let activation = worldbook::activate(card.book.as_ref(), &scan_texts, &forced);
    let mut ordered_book = activation.constant;
    ordered_book.extend(activation.triggered);
    ordered_book.sort_by_key(|entry| entry.insertion_order);
    let (after, before): (Vec<_>, Vec<_>) = ordered_book
        .into_iter()
        .partition(|entry| entry.position == "after_char");

    let order_items: Vec<Value> = config
        .get("ordered_prompts")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_else(|| {
            DEFAULT_RAW_ORDER
                .iter()
                .map(|s| Value::String((*s).to_owned()))
                .collect()
        });

    let override_str = |key: &str| overrides.get(key).and_then(Value::as_str);

    let mut collected: Vec<PromptMessage> = Vec::new();
    for item in order_items {
        if let Some(custom) = item.as_object() {
            let role = custom
                .get("role")
                .and_then(Value::as_str)
                .unwrap_or("system");
            let raw_content = custom
                .get("content")
                .and_then(Value::as_str)
                .unwrap_or_default();
            collected.push(prompt_msg(role, macros.render(raw_content)));
            continue;
        }
        let Some(key) = item.as_str() else {
            continue;
        };
        let builtin_text = match key {
            "world_info_before" => override_str(key).map(str::to_owned).unwrap_or_else(|| {
                before
                    .iter()
                    .map(worldbook::content)
                    .collect::<Vec<_>>()
                    .join("\n")
            }),
            "world_info_after" => override_str(key).map(str::to_owned).unwrap_or_else(|| {
                after
                    .iter()
                    .map(worldbook::content)
                    .collect::<Vec<_>>()
                    .join("\n")
            }),
            "persona_description" => override_str(key).unwrap_or(persona).to_owned(),
            "char_description" => override_str(key).unwrap_or(&card.description).to_owned(),
            "char_personality" => override_str(key).unwrap_or(&card.personality).to_owned(),
            "scenario" => override_str(key).unwrap_or(&card.scenario).to_owned(),
            "dialogue_examples" => override_str(key).unwrap_or(&card.mes_example).to_owned(),
            "chat_history" => {
                if !overrides.contains_key("chat_history") {
                    for msg in turns {
                        let role = if msg.role == "user" {
                            "user"
                        } else {
                            "assistant"
                        };
                        collected.push(prompt_msg(role, msg.content.clone()));
                    }
                }
                continue;
            }
            "user_input" => {
                if let Some(text_in) = input.filter(|s| !s.trim().is_empty()) {
                    collected.push(PromptMessage::user(macros.render(text_in)));
                }
                continue;
            }
            _ => continue,
        };
        if !builtin_text.trim().is_empty() {
            collected.push(PromptMessage::system(macros.render(&builtin_text)));
        }
    }

    let lead_count = collected
        .iter()
        .take_while(|msg| msg.role == "system")
        .count();
    let system_text = collected[..lead_count]
        .iter()
        .map(|msg| msg.content.as_str())
        .collect::<Vec<_>>()
        .join("\n\n");
    let mut out = Vec::new();
    if !system_text.trim().is_empty() {
        out.push(PromptMessage::system(system_text.clone()));
    }
    for msg in collected.into_iter().skip(lead_count) {
        let role = if msg.role == "system" {
            "user"
        } else {
            msg.role.as_str()
        };
        out.push(prompt_msg(role, msg.content));
    }
    if out.iter().all(|msg| msg.role == "system") {
        let fallback = if system_text.trim().is_empty() {
            "开始。".to_owned()
        } else {
            system_text
        };
        return vec![PromptMessage::user(fallback)];
    }
    out
}

fn apply_injects(mut messages: Vec<PromptMessage>, injects: Option<&Value>) -> Vec<PromptMessage> {
    let Some(list) = injects.and_then(Value::as_array) else {
        return messages;
    };
    for item in list {
        let Some(obj) = item.as_object() else {
            continue;
        };
        let pos = obj
            .get("position")
            .and_then(Value::as_str)
            .unwrap_or("in_chat");
        if pos != "in_chat" {
            continue;
        }
        let depth = obj.get("depth").and_then(Value::as_i64).unwrap_or(0).max(0) as usize;
        let depth = depth.min(messages.len());
        let role = match obj.get("role").and_then(Value::as_str) {
            Some("assistant") => "assistant",
            _ => "user",
        };
        let content = obj
            .get("content")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned();
        let insert_at = messages.len() - depth;
        messages.insert(insert_at, prompt_msg(role, content));
    }
    messages
}

async fn run_frame_generate(
    app: &AppHandle,
    state: &AppState,
    chat_id: &str,
    profile_id: &str,
    config_json: &Value,
    raw: bool,
) -> Result<String, String> {
    let store = &state.store;
    let chat = store
        .get_chat(chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let settings = store.card_settings(&chat.card_id).unwrap_or_default();
    let fallback_id = if profile_id.trim().is_empty() {
        store
            .profiles()
            .map_err(text)?
            .into_iter()
            .next()
            .map(|p| p.id)
            .unwrap_or_default()
    } else {
        profile_id.to_owned()
    };
    let write_profile = resolve_stage_profile(store, &fallback_id, "write", &settings)?;
    let mut model_cfg = config_for_profile(&write_profile);
    if model_cfg.model.trim().is_empty() || model_cfg.endpoint.trim().is_empty() {
        return Err("先在设置里填好模型和 API Key".into());
    }

    let raw_card = store.read_card(&chat.card_id).map_err(text)?;
    let card = workbench::apply_profile_to_card(store, &chat.card_id, raw_card);
    let mut history = store.all_messages(chat_id).map_err(text)?;
    if let Some(limit) = config_json.get("max_chat_history").and_then(Value::as_i64) {
        let keep = limit.max(0) as usize;
        if history.len() > keep {
            history = history[history.len() - keep..].to_vec();
        }
    }
    let user_input = config_json
        .get("user_input")
        .and_then(Value::as_str)
        .map(str::to_owned);

    let messages = if raw {
        let user_name = store
            .setting("user_name")
            .ok()
            .flatten()
            .filter(|value| !value.trim().is_empty())
            .unwrap_or_else(|| "你".into());
        let persona = store.setting("persona").ok().flatten().unwrap_or_default();
        build_raw_frame_messages(
            &card,
            &user_name,
            &persona,
            &history,
            user_input.as_deref(),
            config_json,
        )
    } else {
        if let Some(input_text) = user_input.as_deref().filter(|s| !s.trim().is_empty()) {
            let next_seq = history.last().map(|m| m.seq + 1).unwrap_or(0);
            history.push(Message {
                id: -1,
                chat_id: chat.id.clone(),
                seq: next_seq,
                role: "user".into(),
                content: input_text.to_owned(),
                created_at: 0,
                variables: None,
                swipes: None,
                swipe_id: 0,
            });
        }
        let feature =
            load_generation_features(store, &card, &chat.card_id, chat_id, &history, None)?;
        let options = BuildOptions {
            user_name: feature.user_name.clone(),
            persona: feature.persona.clone(),
            person: None,
            note: None,
            memory: if feature.table_context.is_some() {
                None
            } else {
                Some(feature.memory.summary_context(12_000)).filter(|v| !v.is_empty())
            },
            table_context: feature.table_context.clone(),
            table_rules: feature.table_rules.clone(),
            mvu_rules: feature.mvu_rules.clone(),
            local_vars: Default::default(),
            global_vars: Default::default(),
            extra_macros: gorp_core::mvu::macro_values(feature.stat.as_ref())
                .into_iter()
                .collect(),
        };
        let mut prompt = build_prompt(&card, &history, &options, feature.preset.as_ref());
        crate::ejs::render_prompt(app, state, &card, &history, &options, &mut prompt, false)
            .await?;
        apply_sampling(&mut model_cfg, &prompt.sampling);
        prompt.messages
    };

    let messages = apply_injects(messages, config_json.get("injects"));
    stream_model(&model_cfg, &messages, CancellationToken::new(), |_| {})
        .await
        .map_err(text)
}

pub(crate) fn set_frame_message(
    store: &gorp_core::Store,
    chat_id: &str,
    index: i64,
    content_text: Option<&str>,
    swipe: Option<usize>,
) -> Result<Option<Message>, String> {
    let chat = store
        .get_chat(chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let messages = store.all_messages(chat_id).map_err(text)?;
    if messages.is_empty() || index < 0 {
        return Ok(None);
    }
    let idx = index as usize;
    let Some(target) = messages.get(idx) else {
        return Ok(None);
    };
    if let Some(swipe_index) = swipe {
        if target.swipes.is_some() {
            let updated = store.select_swipe(target.id, swipe_index).map_err(text)?;
            return Ok(Some(updated));
        }
        if target.seq == 0 && target.role == "opening" {
            let card = store.read_card(&chat.card_id).map_err(text)?;
            let openings = card.openings();
            if let Some(chosen) = openings.get(swipe_index) {
                let updated = store
                    .update_message(target.id, Some(&chosen.text), None)
                    .map_err(text)?;
                return Ok(Some(updated));
            }
        }
    }
    if let Some(next_text) = content_text {
        let updated = store
            .update_message(target.id, Some(next_text), None)
            .map_err(text)?;
        return Ok(Some(updated));
    }
    Ok(Some(target.clone()))
}

#[tauri::command]
pub fn frame_runtime() -> FrameRuntime {
    FrameRuntime {
        scripts: vec![
            LODASH_JS.to_owned(),
            JQUERY_JS.to_owned(),
            HELPER_JS.to_owned(),
            ACU_DICE_JS.to_owned(),
        ],
        layer: SCRIPTS_JS.to_owned(),
    }
}

#[tauri::command]
pub fn frame_context(chat_id: String, state: State<'_, AppState>) -> Result<FrameContext, String> {
    build_frame_context(&state.store, &chat_id)
}

#[tauri::command]
pub async fn frame_call(
    chat_id: String,
    profile_id: String,
    method: String,
    args: Option<Value>,
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<Value, String> {
    let args = args.unwrap_or_else(|| json!({}));
    match method.trim() {
        "generate" => {
            let cfg = args.get("config").cloned().unwrap_or_else(|| json!({}));
            let out = run_frame_generate(&app, &state, &chat_id, &profile_id, &cfg, false).await?;
            Ok(Value::String(out))
        }
        "generateRaw" => {
            let cfg = args.get("config").cloned().unwrap_or_else(|| json!({}));
            let out = run_frame_generate(&app, &state, &chat_id, &profile_id, &cfg, true).await?;
            Ok(Value::String(out))
        }
        other => frame_call_sync(&state.store, &state.dice, &chat_id, other, args),
    }
}

#[tauri::command]
pub fn frame_set_message(
    chat_id: String,
    index: i64,
    content: Option<String>,
    swipe: Option<usize>,
    state: State<'_, AppState>,
) -> Result<Option<Message>, String> {
    set_frame_message(&state.store, &chat_id, index, content.as_deref(), swipe)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn seed_card_and_chat() -> (tempfile::TempDir, gorp_core::Store, String, String) {
        let dir = tempfile::tempdir().unwrap();
        let store = gorp_core::Store::open(dir.path()).unwrap();
        let card = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {
                    "name": "艾琳",
                    "first_mes": "开场白一",
                    "alternate_greetings": ["开场白二"],
                    "character_book": {
                        "name": "艾琳之书",
                        "entries": [
                            {
                                "id": 1,
                                "comment": "酒馆",
                                "keys": ["酒馆"],
                                "content": "老码头边的灯火",
                                "enabled": true
                            }
                        ]
                    },
                    "extensions": {
                        "regex_scripts": [
                            {
                                "id": "r1",
                                "scriptName": "去思考",
                                "findRegex": "/<think>[\\s\\S]*?<\\/think>/g",
                                "replaceString": "",
                                "placement": [2],
                                "markdownOnly": true
                            }
                        ],
                        "tavern_helper": {
                            "scripts": [
                                {
                                    "name": "HUD面板",
                                    "enabled": true,
                                    "button": {
                                        "enabled": true,
                                        "buttons": [{ "name": "查看面板", "visible": true }]
                                    },
                                    "content": "console.log('hud');"
                                }
                            ]
                        }
                    }
                }
            }))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "你好").unwrap();
        store
            .commit_assistant_with_variables(
                &chat.id,
                "第一段回应",
                Some(r#"{"local":{"scene":"港口"},"message":{"stat_data":{"力量":60}}}"#),
                None,
            )
            .unwrap();
        (dir, store, card.id, chat.id)
    }

    #[test]
    fn frame_runtime_embeds_all_scripts_and_layer() {
        let rt = frame_runtime();
        assert_eq!(rt.scripts.len(), 4);
        assert!(rt.scripts[2].contains("window.TavernHelper"));
        assert!(rt.scripts[3].contains("window.AcuDice"));
        assert!(rt.layer.contains("gorp-tavern-root"));
    }

    #[test]
    fn frame_context_builds_tail_swipes_variables_worldbooks_and_scripts() {
        let (_dir, store, _card_id, chat_id) = seed_card_and_chat();
        let ctx = build_frame_context(&store, &chat_id).unwrap();
        assert_eq!(ctx.data["charName"], "艾琳");
        assert_eq!(ctx.data["chat"]["scene"], "港口");
        assert_eq!(ctx.data["messages"].as_array().unwrap().len(), 3);
        assert_eq!(
            ctx.data["messages"][0]["swipes"],
            json!(["开场白一", "开场白二"])
        );
        assert_eq!(ctx.data["worldbooks"]["char"]["primary"], "艾琳之书");
        assert_eq!(ctx.scripts.len(), 1);
        assert_eq!(ctx.scripts[0].name, "HUD面板");
        assert_eq!(ctx.scripts[0].buttons, vec!["查看面板".to_string()]);
    }

    #[test]
    fn frame_call_handles_dice_gate_variables_worldbooks_and_read_apis() {
        let (_dir, store, _card_id, chat_id) = seed_card_and_chat();
        let dice = gorp_core::acu_dice::DiceService::new();

        // 1. 骰子插件关着时返回明确错误对象而不抛错/不写记录
        let denied = frame_call_sync(
            &store,
            &dice,
            &chat_id,
            "AcuDice.roll",
            json!({"formula": "1d20"}),
        )
        .unwrap();
        assert_eq!(denied["error"], DICE_DISABLED_MSG);

        // 打开后正常掷骰
        store.set_setting("plugin_dice", Some("true")).unwrap();
        let rolled = frame_call_sync(
            &store,
            &dice,
            &chat_id,
            "AcuDice.roll",
            json!({"formula": "2d6+1"}),
        )
        .unwrap();
        assert!(rolled.get("error").is_none());
        assert!(rolled["total"].as_i64().is_some());

        // 2. replaceVariables (global / chat / message)
        frame_call_sync(
            &store,
            &dice,
            &chat_id,
            "replaceVariables",
            json!({"type": "global", "value": {"difficulty": "hard"}}),
        )
        .unwrap();
        frame_call_sync(
            &store,
            &dice,
            &chat_id,
            "replaceVariables",
            json!({"type": "chat", "value": {"scene": "灯塔"}}),
        )
        .unwrap();
        frame_call_sync(
            &store,
            &dice,
            &chat_id,
            "replaceVariables",
            json!({"type": "message", "message_id": 2, "value": {"mood": "警惕"}}),
        )
        .unwrap();
        let after = build_frame_context(&store, &chat_id).unwrap();
        assert_eq!(after.data["global"]["difficulty"], "hard");
        assert_eq!(after.data["chat"]["scene"], "灯塔");
        assert_eq!(after.data["messages"][2]["data"]["mood"], "警惕");

        // 3. Worldbook CRUD + loadWorldInfo + rebindCharWorldbooks
        let created = frame_call_sync(
            &store,
            &dice,
            &chat_id,
            "createWorldbook",
            json!({
                "name": "外挂设定",
                "entries": [{
                    "name": "守则",
                    "content": "夜里不准点灯",
                    "strategy": { "type": "constant", "keys": [] },
                    "position": { "type": "before_character_definition", "role": "system", "depth": 4, "order": 10 }
                }]
            }),
        )
        .unwrap();
        assert_eq!(created, json!(true));
        let wb = frame_call_sync(
            &store,
            &dice,
            &chat_id,
            "getWorldbook",
            json!({"name": "外挂设定"}),
        )
        .unwrap();
        assert_eq!(wb.as_array().unwrap().len(), 1);
        assert_eq!(wb[0]["name"], "守则");

        let info = frame_call_sync(
            &store,
            &dice,
            &chat_id,
            "loadWorldInfo",
            json!({"name": "外挂设定"}),
        )
        .unwrap();
        assert!(info["entries"]["0"].is_object());

        frame_call_sync(
            &store,
            &dice,
            &chat_id,
            "rebindCharWorldbooks",
            json!({"primary": "外挂设定", "additional": ["艾琳之书", "艾琳之书"]}),
        )
        .unwrap();
        let ctx_rebound = build_frame_context(&store, &chat_id).unwrap();
        assert_eq!(
            ctx_rebound.data["worldbooks"]["char"]["primary"],
            "外挂设定"
        );
        assert_eq!(
            ctx_rebound.data["worldbooks"]["char"]["additional"],
            json!(["艾琳之书"])
        );

        let deleted = frame_call_sync(
            &store,
            &dice,
            &chat_id,
            "deleteWorldbook",
            json!({"name": "外挂设定"}),
        )
        .unwrap();
        assert_eq!(deleted, json!(true));

        // 4. Read-only character / regex / script trees
        let ch = frame_call_sync(&store, &dice, &chat_id, "getCharacter", json!({})).unwrap();
        assert_eq!(ch["data"]["name"], "艾琳");
        let rx = frame_call_sync(&store, &dice, &chat_id, "getTavernRegexes", json!({})).unwrap();
        assert_eq!(rx[0]["script_name"], "去思考");
        assert_eq!(rx[0]["source"]["ai_output"], true);
        let st = frame_call_sync(&store, &dice, &chat_id, "getScriptTrees", json!({})).unwrap();
        assert_eq!(st[0]["name"], "HUD面板");

        // 5. set_frame_message (text & opening swipe)
        let updated_opening = set_frame_message(&store, &chat_id, 0, None, Some(1))
            .unwrap()
            .unwrap();
        assert_eq!(updated_opening.content, "开场白二");
        let updated_reply = set_frame_message(&store, &chat_id, 2, Some("改写回复"), None)
            .unwrap()
            .unwrap();
        assert_eq!(updated_reply.content, "改写回复");
    }
}
