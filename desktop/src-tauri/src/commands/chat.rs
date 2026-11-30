use std::fs;

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use parink_core::model::{CardSummary, CharacterCard, ChatSummary, Message};
use parink_core::mvu;
use parink_core::preset::{build_prompt, BuildOptions};
use parink_core::writing;
use serde_json::Value;
use tauri::{AppHandle, State};

use super::generate::{
    disable_prose_option_entries, load_generation_features, write_stage_skills_prompt,
};
use super::stringify;
use crate::features;
use crate::AppState;

#[tauri::command]
pub fn list_cards(state: State<'_, AppState>) -> Result<Vec<CardSummary>, String> {
    state.store.list_cards().map_err(stringify)
}

#[tauri::command]
pub fn import_card(raw: Value, state: State<'_, AppState>) -> Result<CardSummary, String> {
    state.store.import_card(raw).map_err(stringify)
}

#[tauri::command]
pub fn import_card_file(path: String, state: State<'_, AppState>) -> Result<CardSummary, String> {
    let bytes = fs::read(path).map_err(stringify)?;
    state.store.import_card_bytes(&bytes).map_err(stringify)
}

#[tauri::command]
pub fn card_cover(id: String, state: State<'_, AppState>) -> Result<Option<String>, String> {
    Ok(state
        .store
        .card_cover(&id)
        .map_err(stringify)?
        .map(|bytes| format!("data:image/png;base64,{}", BASE64.encode(bytes))))
}

#[tauri::command]
pub fn read_card(id: String, state: State<'_, AppState>) -> Result<CharacterCard, String> {
    state.store.read_card(&id).map_err(stringify)
}

#[tauri::command]
pub fn delete_card(id: String, state: State<'_, AppState>) -> Result<(), String> {
    state.store.delete_card(&id).map_err(stringify)
}

#[tauri::command]
pub fn list_chats(card_id: String, state: State<'_, AppState>) -> Result<Vec<ChatSummary>, String> {
    state.store.list_chats(&card_id).map_err(stringify)
}

#[tauri::command]
pub fn recent_chats(state: State<'_, AppState>) -> Result<Vec<ChatSummary>, String> {
    state.store.recent_chats().map_err(stringify)
}

#[tauri::command]
pub fn create_chat(
    card_id: String,
    opening_id: Option<String>,
    state: State<'_, AppState>,
) -> Result<ChatSummary, String> {
    let chat = state
        .store
        .create_chat(&card_id, opening_id.as_deref())
        .map_err(stringify)?;
    let profile = crate::workbench::load_profile(&state.store, &card_id)?;
    let key = opening_id.unwrap_or_else(|| chat.opening_id.clone());
    if let Some(text) = profile.openings.get(&key) {
        let opening = state
            .store
            .messages_page(&chat.id, None, 4)
            .map_err(stringify)?
            .into_iter()
            .find(|message| message.seq == 0);
        if let Some(message) = opening {
            state
                .store
                .update_message(message.id, Some(text), None)
                .map_err(stringify)?;
        }
    }
    Ok(chat)
}

#[tauri::command]
pub fn rename_chat(id: String, title: String, state: State<'_, AppState>) -> Result<(), String> {
    state.store.rename_chat(&id, &title).map_err(stringify)
}

#[tauri::command]
pub fn delete_chat(id: String, state: State<'_, AppState>) -> Result<(), String> {
    state.store.delete_chat(&id).map_err(stringify)
}

#[tauri::command]
pub fn list_messages(
    chat_id: String,
    before: Option<i32>,
    limit: Option<u32>,
    from: Option<i32>,
    state: State<'_, AppState>,
) -> Result<Vec<Message>, String> {
    let limit = limit.unwrap_or(80).clamp(1, 200);
    match (before, from) {
        (Some(_), Some(_)) => Err("不能同时指定前向和后向分页".into()),
        (None, Some(from)) => state
            .store
            .messages_from(&chat_id, from, limit)
            .map_err(stringify),
        (before, None) => state
            .store
            .messages_page(&chat_id, before, limit)
            .map_err(stringify),
    }
}

#[tauri::command]
pub fn save_user_message(
    chat_id: String,
    text: String,
    state: State<'_, AppState>,
) -> Result<Message, String> {
    if text.trim().is_empty() {
        return Err("发言不能为空".into());
    }
    state.store.append_user(&chat_id, &text).map_err(stringify)
}

#[tauri::command]
pub fn search_messages(
    chat_id: String,
    query: String,
    state: State<'_, AppState>,
) -> Result<Vec<Message>, String> {
    state
        .store
        .search_messages(&chat_id, &query, 100)
        .map_err(stringify)
}

#[tauri::command]
pub fn stop_generation(chat_id: String, state: State<'_, AppState>) -> Result<bool, String> {
    let token = state
        .cancellations
        .lock()
        .map_err(|_| "生成状态不可用")?
        .get(&chat_id)
        .cloned();
    if let Some(token) = token {
        token.cancel();
        Ok(true)
    } else {
        Ok(false)
    }
}

#[tauri::command]
pub fn select_swipe(
    message_id: i64,
    index: usize,
    state: State<'_, AppState>,
) -> Result<Message, String> {
    state
        .store
        .select_swipe(message_id, index)
        .map_err(stringify)
}

#[tauri::command]
pub fn update_variables(
    message_id: i64,
    variables: Option<String>,
    state: State<'_, AppState>,
) -> Result<(), String> {
    state
        .store
        .update_variables(message_id, variables.as_deref())
        .map_err(stringify)
}

pub const THREADS_KIND: &str = "threads";

pub(crate) fn load_threads(
    store: &parink_core::Store,
    chat_id: &str,
) -> Result<parink_core::threads::ThreadBook, String> {
    let items: Vec<parink_core::threads::PlotThread> = store
        .doc_get(THREADS_KIND, chat_id)
        .map_err(stringify)?
        .as_deref()
        .and_then(|raw| serde_json::from_str(raw).ok())
        .unwrap_or_default();
    Ok(parink_core::threads::ThreadBook { items })
}

pub(crate) fn save_threads(
    store: &parink_core::Store,
    chat_id: &str,
    book: &parink_core::threads::ThreadBook,
) -> Result<(), String> {
    let encoded = serde_json::to_string(&book.items).map_err(stringify)?;
    store
        .doc_put(THREADS_KIND, chat_id, chat_id, &encoded)
        .map_err(stringify)
}

pub(crate) fn rewind_threads(
    store: &parink_core::Store,
    chat_id: &str,
    floor: i32,
) -> Result<(), String> {
    let mut book = load_threads(store, chat_id)?;
    if book.items.is_empty() {
        return Ok(());
    }
    book.rewind(floor);
    save_threads(store, chat_id, &book)
}

#[tauri::command]
pub fn list_plot_threads(
    chat_id: String,
    state: State<'_, AppState>,
) -> Result<Vec<parink_core::threads::PlotThread>, String> {
    load_threads(&state.store, &chat_id).map(|book| book.items)
}

#[tauri::command]
pub fn save_plot_threads(
    chat_id: String,
    items: Vec<parink_core::threads::PlotThread>,
    state: State<'_, AppState>,
) -> Result<Vec<parink_core::threads::PlotThread>, String> {
    let book = parink_core::threads::ThreadBook { items };
    save_threads(&state.store, &chat_id, &book)?;
    Ok(book.items)
}

fn collect_chat_state(
    store: &parink_core::Store,
    chat_id: &str,
) -> Result<parink_core::state_bundle::ParinkState, String> {
    let floor_ids = store
        .all_messages(chat_id)
        .map_err(stringify)?
        .into_iter()
        .map(|message| message.id)
        .collect();
    let memory = features::load_memory(store, chat_id)?;
    let story = store
        .doc_get(crate::extras::STORY_KIND, chat_id)
        .map_err(stringify)?
        .as_deref()
        .and_then(|text| serde_json::from_str::<parink_core::story::StoryState>(text).ok())
        .unwrap_or_default();
    let threads = load_threads(store, chat_id)?.items;
    let prefix = format!("{chat_id}:");
    let mut reviews = std::collections::BTreeMap::new();
    for summary in store
        .doc_list(crate::extras::REVIEW_KIND)
        .map_err(stringify)?
    {
        let Some(suffix) = summary.id.strip_prefix(&prefix) else {
            continue;
        };
        let Ok(message_id) = suffix.parse::<i64>() else {
            continue;
        };
        if let Some(raw) = store
            .doc_get(crate::extras::REVIEW_KIND, &summary.id)
            .map_err(stringify)?
        {
            if let Ok(value) = serde_json::from_str::<Value>(&raw) {
                reviews.insert(message_id, value);
            }
        }
    }
    Ok(parink_core::state_bundle::ParinkState {
        floor_ids,
        memory,
        story,
        threads,
        reviews,
        branches: Vec::new(),
    })
}

fn restore_chat_state(
    store: &parink_core::Store,
    target_chat_id: &str,
    state: &parink_core::state_bundle::ParinkState,
    id_map: &std::collections::BTreeMap<i64, i64>,
) -> Result<(), String> {
    let remapped_memory = parink_core::state_bundle::remap_memory(&state.memory, id_map);
    features::save_memory(store, target_chat_id, &remapped_memory)?;
    if !state.story.threads.is_empty()
        || !state.story.clues.is_empty()
        || !state.story.options.is_empty()
    {
        let encoded_story = serde_json::to_string(&state.story).map_err(stringify)?;
        store
            .doc_put(
                crate::extras::STORY_KIND,
                target_chat_id,
                target_chat_id,
                &encoded_story,
            )
            .map_err(stringify)?;
    }
    if !state.threads.is_empty() {
        let book = parink_core::threads::ThreadBook {
            items: state.threads.clone(),
        };
        save_threads(store, target_chat_id, &book)?;
    }
    let remapped_reviews =
        parink_core::state_bundle::remap_reviews(&state.reviews, id_map, target_chat_id);
    if !remapped_reviews.is_empty() {
        let seq_by_id: std::collections::BTreeMap<i64, i32> = store
            .all_messages(target_chat_id)
            .map_err(stringify)?
            .into_iter()
            .map(|message| (message.id, message.seq))
            .collect();
        for (new_id, review) in remapped_reviews {
            let doc_id = format!("{target_chat_id}:{new_id}");
            let name = seq_by_id
                .get(&new_id)
                .map(|seq| format!("#{seq}"))
                .unwrap_or_else(|| format!("#{new_id}"));
            let encoded = serde_json::to_string(&review).map_err(stringify)?;
            store
                .doc_put(crate::extras::REVIEW_KIND, &doc_id, &name, &encoded)
                .map_err(stringify)?;
        }
    }
    Ok(())
}

pub(crate) fn fork_chat_with_state(
    store: &parink_core::Store,
    chat_id: &str,
    through_seq: Option<i32>,
) -> Result<ChatSummary, String> {
    let mut source_state = collect_chat_state(store, chat_id)?;
    let (forked, pairs) = store
        .fork_chat_with_map(chat_id, through_seq)
        .map_err(stringify)?;
    let fork_floor = store
        .all_messages(&forked.id)
        .map_err(stringify)?
        .last()
        .map(|message| message.seq)
        .unwrap_or(0);
    if !source_state.threads.is_empty() {
        let mut book = parink_core::threads::ThreadBook {
            items: source_state.threads,
        };
        book.rewind(fork_floor);
        source_state.threads = book.items;
    }
    let id_map: std::collections::BTreeMap<i64, i64> = pairs.into_iter().collect();
    restore_chat_state(store, &forked.id, &source_state, &id_map)?;
    crate::illustrations::copy_for_fork(store.root(), chat_id, &forked.id, &id_map)?;
    Ok(forked)
}

pub(crate) fn export_chat_jsonl(
    store: &parink_core::Store,
    chat_id: &str,
) -> Result<String, String> {
    let state = collect_chat_state(store, chat_id)?;
    store
        .export_jsonl_with_state(chat_id, Some(&state))
        .map_err(stringify)
}

pub(crate) fn import_chat_jsonl(
    store: &parink_core::Store,
    card_id: &str,
    default_title: &str,
    raw: &str,
) -> Result<ChatSummary, String> {
    let (chat, new_ids) = store
        .import_jsonl(card_id, default_title, raw)
        .map_err(stringify)?;
    if let Some(state) = parink_core::state_bundle::read_state_from_jsonl(raw) {
        let id_map = parink_core::state_bundle::build_id_map(&state.floor_ids, &new_ids);
        restore_chat_state(store, &chat.id, &state, &id_map)?;
    }
    Ok(chat)
}

#[tauri::command]
pub fn fork_chat(
    chat_id: String,
    through_seq: Option<i32>,
    state: State<'_, AppState>,
) -> Result<ChatSummary, String> {
    fork_chat_with_state(&state.store, &chat_id, through_seq)
}

#[tauri::command]
pub fn export_chat(
    chat_id: String,
    path: String,
    state: State<'_, AppState>,
) -> Result<(), String> {
    let content = export_chat_jsonl(&state.store, &chat_id)?;
    fs::write(path, content).map_err(stringify)
}

#[tauri::command]
pub fn import_chat(
    card_id: String,
    path: String,
    state: State<'_, AppState>,
) -> Result<ChatSummary, String> {
    let raw = fs::read_to_string(&path).map_err(stringify)?;
    let default_title = std::path::Path::new(&path)
        .file_stem()
        .and_then(|stem| stem.to_str())
        .unwrap_or("导入对话");
    import_chat_jsonl(&state.store, &card_id, default_title, &raw)
}

/// 楼层显示渲染：对可见楼层跑 `runType = "render"` 的同一套 EJS（Kotlin `MessageRenderer`
/// 语义，最近 20 楼、变量只读、`[RENDER:BEFORE/AFTER]` 钩子）。没有 `<%` 也没有渲染钩子的
/// 楼层不出现在返回里，前端沿用正则后的正文。
#[tauri::command]
pub async fn render_floors(
    chat_id: String,
    message_ids: Vec<i64>,
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<std::collections::HashMap<i64, String>, String> {
    let chat = state
        .store
        .get_chat(&chat_id)
        .map_err(stringify)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let card = crate::workbench::apply_profile_to_card(
        &state.store,
        &chat.card_id,
        state.store.read_card(&chat.card_id).map_err(stringify)?,
    );
    let history = state.store.all_messages(&chat_id).map_err(stringify)?;
    let mut rendered = std::collections::HashMap::new();
    for id in message_ids {
        let Some(index) = history.iter().position(|message| message.id == id) else {
            continue;
        };
        match crate::ejs::render_display(&app, &state, &card, &history, index).await {
            Ok(Some(text)) => {
                rendered.insert(id, text);
            }
            Ok(None) => {}
            Err(error) => eprintln!("floor render skipped: {error}"),
        }
    }
    Ok(rendered)
}

#[derive(Debug, Clone, serde::Serialize)]
#[cfg_attr(test, derive(ts_rs::TS))]
#[cfg_attr(test, ts(export))]
#[serde(rename_all = "camelCase")]
pub struct WorldBookPreviewEntry {
    pub index: usize,
    pub uid: Option<i64>,
    pub comment: String,
    pub keys: Vec<String>,
    pub enabled: bool,
    pub constant: bool,
    pub activated: bool,
}

#[derive(Debug, serde::Serialize)]
#[cfg_attr(test, derive(ts_rs::TS))]
#[cfg_attr(test, ts(export))]
#[serde(rename_all = "camelCase")]
pub struct PromptPreview {
    pub messages: Vec<parink_core::model::PromptMessage>,
    pub tokens: usize,
    pub activated_world_book: Vec<String>,
    #[serde(default)]
    pub user_chars: usize,
    #[serde(default)]
    pub assistant_chars: usize,
    #[serde(default)]
    pub world_book_entries: Vec<WorldBookPreviewEntry>,
}

/// 统计玩家与助手非空白字数，并比对世界书全量条目的激活/未激活/未启用状态。
pub(crate) fn summarize_prompt_worldbook(
    card: &CharacterCard,
    history: &[Message],
    activated: &[parink_core::model::WorldEntry],
) -> (usize, usize, Vec<WorldBookPreviewEntry>) {
    let mut user_chars = 0usize;
    let mut assistant_chars = 0usize;
    for msg in history {
        let count = msg.content.chars().filter(|c| !c.is_whitespace()).count();
        if msg.role == "user" {
            user_chars += count;
        } else {
            assistant_chars += count;
        }
    }
    let entries = card
        .book
        .as_ref()
        .map(|book| {
            book.entries
                .iter()
                .enumerate()
                .map(|(index, entry)| {
                    let is_activated = entry.enabled
                        && activated.iter().any(|hit| {
                            (entry.id.is_some() && hit.id == entry.id)
                                || (hit.comment == entry.comment && hit.content == entry.content)
                        });
                    WorldBookPreviewEntry {
                        index,
                        uid: entry.id,
                        comment: if entry.comment.trim().is_empty() {
                            entry.content.chars().take(24).collect()
                        } else {
                            entry.comment.clone()
                        },
                        keys: entry.keys.clone(),
                        enabled: entry.enabled,
                        constant: entry.constant,
                        activated: is_activated,
                    }
                })
                .collect()
        })
        .unwrap_or_default();
    (user_chars, assistant_chars, entries)
}

pub(crate) async fn build_preview_prompt(
    app: &AppHandle,
    state: &AppState,
    chat_id: &str,
) -> Result<PromptPreview, String> {
    let chat = state
        .store
        .get_chat(chat_id)
        .map_err(stringify)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let card = crate::workbench::apply_profile_to_card(
        &state.store,
        &chat.card_id,
        state.store.read_card(&chat.card_id).map_err(stringify)?,
    );
    let history = state.store.all_messages(chat_id).map_err(stringify)?;
    let feature =
        load_generation_features(&state.store, &card, &chat.card_id, chat_id, &history, None)?;
    let settings = state.store.card_settings(&chat.card_id).unwrap_or_default();
    let (pw_min, pw_max) = settings.words();
    let mut preview_macros: std::collections::HashMap<String, String> =
        mvu::macro_values(feature.stat.as_ref())
            .into_iter()
            .collect();
    preview_macros.insert(
        "gorp_person".into(),
        match settings.person.as_deref().unwrap_or("third") {
            "first" => "第一人称",
            _ => "第三人称",
        }
        .into(),
    );
    let preview_style = if settings.stage_skills("write").is_some() {
        let write_skills = crate::extras::skills_for_card_stage(&state.store, &settings, "write");
        writing::prompt(&write_skills, false).unwrap_or_default()
    } else {
        write_stage_skills_prompt(&feature.skills).unwrap_or_default()
    };
    preview_macros.insert("gorp_words".into(), format!("{pw_min}–{pw_max} 字"));
    preview_macros.insert("gorp_hijack".into(), settings.hijack_macro().into());
    preview_macros.insert("gorp_paraphrase".into(), settings.paraphrase_macro().into());
    preview_macros.insert("gorp_style".into(), preview_style);
    let options = BuildOptions {
        user_name: feature.user_name,
        persona: feature.persona,
        person: Some(settings.person.clone().unwrap_or_else(|| "third".into())),
        override_words: true,
        override_hijack: true,
        note: None,
        // 长期记忆已并入记录表的纪要表。
        memory: None,
        table_context: feature.table_context,
        table_rules: feature.table_rules,
        mvu_rules: feature.mvu_rules,
        local_vars: Default::default(),
        global_vars: Default::default(),
        extra_macros: preview_macros,
    };
    let mut effective_card = card.clone();
    let mut effective_preset = feature.preset.clone();
    if settings.prose_options != Some(true) {
        disable_prose_option_entries(&mut effective_card, &mut effective_preset);
    }
    let mut prompt = build_prompt(
        &effective_card,
        &history,
        &options,
        effective_preset.as_ref(),
    );
    // 预览只渲染不落盘：setvar 的产物在这里丢弃。
    crate::ejs::render_prompt(app, state, &card, &history, &options, &mut prompt, false).await?;
    let tokens = prompt
        .messages
        .iter()
        .map(|message| {
            let ascii = message
                .content
                .chars()
                .filter(|c| (*c as u32) < 128)
                .count();
            let other = message.content.chars().count().saturating_sub(ascii);
            (ascii as f64 / 4.0 + other as f64 * 0.6) as usize
        })
        .sum();
    let (user_chars, assistant_chars, world_book_entries) =
        summarize_prompt_worldbook(&card, &history, &prompt.activated);
    Ok(PromptPreview {
        messages: prompt.messages,
        tokens,
        activated_world_book: prompt
            .activated
            .iter()
            .map(|entry| {
                if entry.comment.trim().is_empty() {
                    entry.content.chars().take(24).collect()
                } else {
                    entry.comment.clone()
                }
            })
            .collect(),
        user_chars,
        assistant_chars,
        world_book_entries,
    })
}

#[tauri::command]
pub async fn preview_prompt(
    chat_id: String,
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<PromptPreview, String> {
    build_preview_prompt(&app, &state, &chat_id).await
}
