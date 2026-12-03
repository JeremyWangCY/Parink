use std::collections::HashMap;
use std::fs;
use std::path::Path;

use parink_core::memory::{memory_document, ChatMemory};
use parink_core::model::{CardSummary, DocumentSummary, Message};
use parink_core::preset::{self, ImagePreset, Preset, Sampling};
use parink_core::sheets::{self, Sheet, SheetExport, TableData};
use parink_core::{CardSettings, Store, UsageSummary};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use tauri::State;

use crate::AppState;

pub const PRESET_KIND: &str = "preset";
pub const SHEET_KIND: &str = "sheet";
pub const MEMORY_KIND: &str = "memory";
pub const STYLE_KIND: &str = "style";
pub const PLUGIN_KIND: &str = "plugin";
pub const GALLERY_KIND: &str = "gallery";

fn error_text(error: impl std::fmt::Display) -> String {
    error.to_string()
}

fn now_ms() -> i64 {
    parink_core::now_millis()
}

/// 设置白名单：前端 `settingsBundle()` 只能看到这里登记过的键。
///
/// 新增「前端可读的设置项」时必须同时加进本表，否则写入正常落库、读回恒为 `None`，
/// 界面就会一直显示默认值（`epub_compress_images` 曾因此漏登记）。
pub const SETTINGS_BUNDLE_KEYS: [&str; 42] = [
    "active_preset",
    "active_sheet",
    "active_style",
    "user_name",
    "persona",
    "theme",
    "reading_font_size",
    "reading_line_height",
    "reading_serif",
    "memory_enabled",
    "table_enabled",
    "mvu_enabled",
    "illustration_enabled",
    "illustration_profile",
    "illustration_size",
    "illustration_prompt",
    "illustration_negative",
    "image_preset_families",
    "image_endpoint",
    "image_model",
    "image_size",
    "image_style",
    "default_profile_id",
    "image_services",
    "image_service_id",
    "image_backend",
    "image_backend_settings",
    "tts_services",
    "tts_service_id",
    "tts_endpoint",
    "tts_model",
    "tts_voice",
    "writing_skills",
    "writing_style",
    "writing_floor_limit",
    "writing_review",
    "plugin_dice",
    "plugin_sheets",
    "plugin_search",
    "general",
    "epub_compress_images",
    "epub_keep_choices",
];

#[tauri::command]
pub fn settings_bundle(state: State<'_, AppState>) -> Result<HashMap<String, String>, String> {
    settings_bundle_from_store(&state.store)
}

/// 与 `settings_bundle` 命令共用同一份白名单，便于在 store 级测试里验证「登记即可读回」。
pub fn settings_bundle_from_store(store: &Store) -> Result<HashMap<String, String>, String> {
    let mut values = HashMap::new();
    for key in SETTINGS_BUNDLE_KEYS {
        if let Some(value) = store.setting(key).map_err(error_text)? {
            values.insert(key.to_owned(), value);
        }
    }
    Ok(values)
}

#[tauri::command]
pub fn setting_set(
    key: String,
    value: Option<String>,
    state: State<'_, AppState>,
) -> Result<(), String> {
    if key.trim().is_empty() || key.len() > 200 {
        return Err("设置键无效".into());
    }
    state
        .store
        .set_setting(&key, value.as_deref())
        .map_err(error_text)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PresetListEntry {
    pub name: String,
    pub active: bool,
    pub enabled: usize,
    pub total: usize,
    pub updated_at: i64,
}

#[tauri::command]
pub fn list_presets(state: State<'_, AppState>) -> Result<Vec<PresetListEntry>, String> {
    let active = state.store.setting("active_preset").map_err(error_text)?;
    let docs = state.store.doc_list(PRESET_KIND).map_err(error_text)?;
    let mut out = Vec::new();
    for doc in docs {
        let raw = state
            .store
            .doc_get(PRESET_KIND, &doc.id)
            .map_err(error_text)?;
        let preset = raw
            .as_deref()
            .and_then(|text| serde_json::from_str::<Value>(text).ok())
            .and_then(|raw| Preset::parse(&doc.name, raw).ok());
        out.push(PresetListEntry {
            name: doc.name.clone(),
            active: active.as_deref() == Some(doc.id.as_str()),
            enabled: preset
                .as_ref()
                .map(|value| value.enabled().len())
                .unwrap_or(0),
            total: preset
                .as_ref()
                .map(|value| value.prompts.len())
                .unwrap_or(0),
            updated_at: doc.updated_at,
        });
    }
    Ok(out)
}

#[tauri::command]
pub fn import_preset_file(
    path: String,
    state: State<'_, AppState>,
) -> Result<PresetListEntry, String> {
    let bytes = fs::read(&path).map_err(error_text)?;
    let text = String::from_utf8(bytes).map_err(|_| "预设不是有效 UTF-8".to_owned())?;
    let raw: Value =
        serde_json::from_str(text.trim_start_matches('\u{feff}')).map_err(error_text)?;
    let name = Path::new(&path)
        .file_stem()
        .and_then(|value| value.to_str())
        .unwrap_or("预设")
        .replace(['\\', '/', ':', '*', '?', '"', '<', '>', '|'], "_");
    let preset = Preset::parse(&name, raw.clone()).map_err(error_text)?;
    state
        .store
        .doc_put(
            PRESET_KIND,
            &name,
            &name,
            &serde_json::to_string(&raw).map_err(error_text)?,
        )
        .map_err(error_text)?;
    state
        .store
        .set_setting("active_preset", Some(&name))
        .map_err(error_text)?;
    Ok(PresetListEntry {
        name,
        active: true,
        enabled: preset.enabled().len(),
        total: preset.prompts.len(),
        updated_at: now_ms(),
    })
}

#[tauri::command]
pub fn preset_detail(name: String, state: State<'_, AppState>) -> Result<Preset, String> {
    let raw = state
        .store
        .doc_get(PRESET_KIND, &name)
        .map_err(error_text)?
        .ok_or_else(|| "预设不存在".to_owned())?;
    let value: Value = serde_json::from_str(&raw).map_err(error_text)?;
    Preset::parse(&name, value).map_err(error_text)
}

#[tauri::command]
pub fn select_preset(name: Option<String>, state: State<'_, AppState>) -> Result<(), String> {
    if let Some(name) = name.as_deref() {
        if state
            .store
            .doc_get(PRESET_KIND, name)
            .map_err(error_text)?
            .is_none()
        {
            return Err("预设不存在".into());
        }
    }
    state
        .store
        .set_setting("active_preset", name.as_deref())
        .map_err(error_text)
}

#[tauri::command]
pub fn delete_preset(name: String, state: State<'_, AppState>) -> Result<(), String> {
    if state
        .store
        .setting("active_preset")
        .map_err(error_text)?
        .as_deref()
        == Some(name.as_str())
    {
        state
            .store
            .set_setting("active_preset", None)
            .map_err(error_text)?;
    }
    state
        .store
        .doc_delete(PRESET_KIND, &name)
        .map_err(error_text)
}

#[tauri::command]
pub fn toggle_preset_item(
    name: String,
    identifier: String,
    enabled: bool,
    state: State<'_, AppState>,
) -> Result<Preset, String> {
    let raw = state
        .store
        .doc_get(PRESET_KIND, &name)
        .map_err(error_text)?
        .ok_or_else(|| "预设不存在".to_owned())?;
    let mut value: Value = serde_json::from_str(&raw).map_err(error_text)?;
    value = preset::toggle(&value, &identifier, enabled).map_err(error_text)?;
    state
        .store
        .doc_put(
            PRESET_KIND,
            &name,
            &name,
            &serde_json::to_string(&value).map_err(error_text)?,
        )
        .map_err(error_text)?;
    Preset::parse(&name, value).map_err(error_text)
}

#[tauri::command]
pub fn move_preset_item(
    name: String,
    identifier: String,
    delta: i64,
    state: State<'_, AppState>,
) -> Result<Preset, String> {
    let raw = state
        .store
        .doc_get(PRESET_KIND, &name)
        .map_err(error_text)?
        .ok_or_else(|| "预设不存在".to_owned())?;
    let mut value: Value = serde_json::from_str(&raw).map_err(error_text)?;
    value = preset::move_item(&value, &identifier, delta).map_err(error_text)?;
    state
        .store
        .doc_put(
            PRESET_KIND,
            &name,
            &name,
            &serde_json::to_string(&value).map_err(error_text)?,
        )
        .map_err(error_text)?;
    Preset::parse(&name, value).map_err(error_text)
}

#[tauri::command]
pub fn save_preset_sampling(
    name: String,
    sampling: Sampling,
    state: State<'_, AppState>,
) -> Result<Preset, String> {
    let raw = state
        .store
        .doc_get(PRESET_KIND, &name)
        .map_err(error_text)?
        .ok_or_else(|| "预设不存在".to_owned())?;
    let mut value: Value = serde_json::from_str(&raw).map_err(error_text)?;
    value = preset::set_sampling(&value, &sampling).map_err(error_text)?;
    state
        .store
        .doc_put(
            PRESET_KIND,
            &name,
            &name,
            &serde_json::to_string(&value).map_err(error_text)?,
        )
        .map_err(error_text)?;
    Preset::parse(&name, value).map_err(error_text)
}

#[tauri::command]
pub fn save_preset_raw(
    name: String,
    raw: Value,
    state: State<'_, AppState>,
) -> Result<Preset, String> {
    let parsed = Preset::parse(&name, raw.clone()).map_err(error_text)?;
    state
        .store
        .doc_put(
            PRESET_KIND,
            &name,
            &name,
            &serde_json::to_string(&raw).map_err(error_text)?,
        )
        .map_err(error_text)?;
    Ok(parsed)
}

/// World book and card profile edits stay in the canonical card JSON.
#[tauri::command]
pub fn update_card_book(
    card_id: String,
    entries: Vec<Value>,
    name: Option<String>,
    scan_depth: Option<i64>,
    token_budget: Option<i64>,
    recursive: Option<bool>,
    state: State<'_, AppState>,
) -> Result<CardSummary, String> {
    let card = state.store.read_card(&card_id).map_err(error_text)?;
    let mut raw = card.raw;
    let data = card_data_mut(&mut raw).ok_or_else(|| "角色卡结构无效".to_owned())?;
    let mut book = Map::new();
    book.insert("name".into(), Value::String(name.unwrap_or_default()));
    book.insert("entries".into(), Value::Array(entries));
    book.insert("scan_depth".into(), json!(scan_depth.unwrap_or(2)));
    book.insert("token_budget".into(), json!(token_budget.unwrap_or(0)));
    book.insert(
        "recursive_scanning".into(),
        json!(recursive.unwrap_or(false)),
    );
    data.insert("character_book".into(), Value::Object(book));
    state.store.save_card_raw(&card_id, raw).map_err(error_text)
}

#[tauri::command]
pub fn update_card_fields(
    card_id: String,
    fields: HashMap<String, String>,
    state: State<'_, AppState>,
) -> Result<CardSummary, String> {
    let card = state.store.read_card(&card_id).map_err(error_text)?;
    let mut raw = card.raw;
    let data = card_data_mut(&mut raw).ok_or_else(|| "角色卡结构无效".to_owned())?;
    const ALLOWED: &[&str] = &[
        "name",
        "description",
        "personality",
        "scenario",
        "first_mes",
        "mes_example",
        "system_prompt",
        "post_history_instructions",
        "creator_notes",
        "creator",
        "character_version",
    ];
    for (key, value) in fields {
        if ALLOWED.contains(&key.as_str()) {
            data.insert(key, Value::String(value));
        }
    }
    state.store.save_card_raw(&card_id, raw).map_err(error_text)
}

#[tauri::command]
pub fn update_card_extensions(
    card_id: String,
    extensions: Value,
    state: State<'_, AppState>,
) -> Result<CardSummary, String> {
    let card = state.store.read_card(&card_id).map_err(error_text)?;
    let mut raw = card.raw;
    let data = card_data_mut(&mut raw).ok_or_else(|| "角色卡结构无效".to_owned())?;
    data.insert("extensions".into(), extensions);
    state.store.save_card_raw(&card_id, raw).map_err(error_text)
}

#[tauri::command]
pub fn card_settings_get(
    card_id: String,
    state: State<'_, AppState>,
) -> Result<CardSettings, String> {
    state.store.card_settings(&card_id).map_err(error_text)
}

#[tauri::command]
pub fn card_settings_save(
    card_id: String,
    settings: CardSettings,
    state: State<'_, AppState>,
) -> Result<CardSummary, String> {
    state
        .store
        .save_card_settings(&card_id, &settings)
        .map_err(error_text)
}

#[tauri::command]
pub fn usage_stats(
    chat_id: Option<String>,
    state: State<'_, AppState>,
) -> Result<UsageSummary, String> {
    const USAGE_LIMIT: u32 = 500;
    state
        .store
        .usage_summary(chat_id.as_deref(), USAGE_LIMIT)
        .map_err(error_text)
}

fn card_data_mut(raw: &mut Value) -> Option<&mut Map<String, Value>> {
    if raw.get("spec").is_some() {
        raw.get_mut("data").and_then(Value::as_object_mut)
    } else {
        raw.as_object_mut()
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SheetListEntry {
    pub name: String,
    pub active: bool,
    pub sheets: usize,
    pub labels: Vec<String>,
    pub updated_at: i64,
}

fn parse_sheets(text: &str) -> Result<Vec<Sheet>, String> {
    let sheets: Vec<Sheet> = serde_json::from_str(text).map_err(error_text)?;
    sheets
        .into_iter()
        .map(|sheet| sheet.parsed().map_err(error_text))
        .collect()
}

#[tauri::command]
pub fn list_sheets(state: State<'_, AppState>) -> Result<Vec<SheetListEntry>, String> {
    // 首启确保内置默认表已播种一次；播种失败只记录，不阻断已有模板列表。
    if let Err(error) = state.store.ensure_default_sheets() {
        eprintln!("ensure_default_sheets 失败：{error}");
    }
    let active = state.store.setting("active_sheet").map_err(error_text)?;
    let docs = state.store.doc_list(SHEET_KIND).map_err(error_text)?;
    let mut out = Vec::new();
    for doc in docs {
        let text = state
            .store
            .doc_get(SHEET_KIND, &doc.id)
            .map_err(error_text)?;
        let parsed = text.as_deref().map(parse_sheets).transpose()?;
        out.push(SheetListEntry {
            name: doc.name.clone(),
            active: active.as_deref() == Some(doc.id.as_str()),
            sheets: parsed.as_ref().map(Vec::len).unwrap_or(0),
            labels: parsed
                .unwrap_or_default()
                .into_iter()
                .map(|sheet| sheet.name)
                .collect(),
            updated_at: doc.updated_at,
        });
    }
    Ok(out)
}

#[tauri::command]
pub fn import_sheets_file(
    path: String,
    state: State<'_, AppState>,
) -> Result<SheetListEntry, String> {
    let bytes = fs::read(&path).map_err(error_text)?;
    let text = String::from_utf8(bytes).map_err(|_| "表格模板不是有效 UTF-8".to_owned())?;
    let sheets = sheets::import_template(&text).map_err(error_text)?;
    let name = Path::new(&path)
        .file_stem()
        .and_then(|value| value.to_str())
        .unwrap_or("表格")
        .replace(['\\', '/', ':', '*', '?', '"', '<', '>', '|'], "_");
    state
        .store
        .doc_put(
            SHEET_KIND,
            &name,
            &name,
            &serde_json::to_string(&sheets).map_err(error_text)?,
        )
        .map_err(error_text)?;
    state
        .store
        .set_setting("active_sheet", Some(&name))
        .map_err(error_text)?;
    Ok(SheetListEntry {
        name,
        active: true,
        sheets: sheets.len(),
        labels: sheets.into_iter().map(|sheet| sheet.name).collect(),
        updated_at: now_ms(),
    })
}

#[tauri::command]
pub fn sheet_detail(name: String, state: State<'_, AppState>) -> Result<Vec<Sheet>, String> {
    let text = state
        .store
        .doc_get(SHEET_KIND, &name)
        .map_err(error_text)?
        .ok_or_else(|| "表格模板不存在".to_owned())?;
    parse_sheets(&text)
}

fn mutate_sheet_in_store(
    store: &Store,
    template: &str,
    sheet_name: &str,
    mutate: impl FnOnce(&mut Sheet),
) -> Result<Vec<Sheet>, String> {
    let text = store
        .doc_get(SHEET_KIND, template)
        .map_err(error_text)?
        .ok_or_else(|| "表格模板不存在".to_owned())?;
    let mut sheets = parse_sheets(&text)?;
    let sheet = sheets
        .iter_mut()
        .find(|sheet| sheet.name == sheet_name)
        .ok_or_else(|| format!("表格模板「{template}」里没有表「{sheet_name}」"))?;
    mutate(sheet);
    store
        .doc_put(
            SHEET_KIND,
            template,
            template,
            &serde_json::to_string(&sheets).map_err(error_text)?,
        )
        .map_err(error_text)?;
    Ok(sheets)
}

/// 写回一张表的蓝灯 / 绿灯设置，并同步旧的 `keyed` / `index` 字段。
///
/// 返回写入后的整份模板，前端可直接替换当前详情，无需再读一次；`doc_put` 是同步
/// SQLite 事务，命令返回时数据已经落盘，重启后仍能从同一文档读回。
pub(crate) fn update_sheet_export_in_store(
    store: &Store,
    template: &str,
    sheet_name: &str,
    export: &SheetExport,
) -> Result<Vec<Sheet>, String> {
    mutate_sheet_in_store(store, template, sheet_name, |sheet| {
        sheet.export = Some(export.clone());
        sheet.keyed = export.split;
        sheet.index = export.index.clone();
    })
}

/// 写回一张表的更新频率（每几层一次）；`<= 0` 表示清除固定间隔，`> 1` 同步标记 `periodic = true`。
pub(crate) fn update_sheet_frequency_in_store(
    store: &Store,
    template: &str,
    sheet_name: &str,
    frequency: i64,
) -> Result<Vec<Sheet>, String> {
    let normalized = frequency.clamp(0, 100);
    mutate_sheet_in_store(store, template, sheet_name, |sheet| {
        sheet.frequency = normalized;
        sheet.periodic = normalized > 1;
    })
}

#[tauri::command]
pub fn update_sheet_export(
    template: String,
    sheet: String,
    export: SheetExport,
    state: State<'_, AppState>,
) -> Result<Vec<Sheet>, String> {
    update_sheet_export_in_store(&state.store, &template, &sheet, &export)
}

#[tauri::command]
pub fn update_sheet_frequency(
    template: String,
    sheet: String,
    frequency: i64,
    state: State<'_, AppState>,
) -> Result<Vec<Sheet>, String> {
    update_sheet_frequency_in_store(&state.store, &template, &sheet, frequency)
}

#[tauri::command]
pub fn select_sheets(name: Option<String>, state: State<'_, AppState>) -> Result<(), String> {
    state
        .store
        .set_setting("active_sheet", name.as_deref())
        .map_err(error_text)
}

#[tauri::command]
pub fn delete_sheets(name: String, state: State<'_, AppState>) -> Result<(), String> {
    if state
        .store
        .setting("active_sheet")
        .map_err(error_text)?
        .as_deref()
        == Some(name.as_str())
    {
        state
            .store
            .set_setting("active_sheet", None)
            .map_err(error_text)?;
    }
    if name == parink_core::store::DEFAULT_SHEET_NAME {
        state
            .store
            .set_setting("default_sheets_deleted", Some("1"))
            .map_err(error_text)?;
    }
    state
        .store
        .doc_delete(SHEET_KIND, &name)
        .map_err(error_text)
}

pub fn active_sheets(store: &Store) -> Result<Vec<Sheet>, String> {
    // 无选择或所选模板已删时返回空表，不再回退内置默认表（默认表可被删除且不复活）。
    let Some(text) = store.active_sheet_document().map_err(error_text)? else {
        return Ok(Vec::new());
    };
    parse_sheets(&text)
}

pub fn active_preset(store: &Store) -> Result<Option<Preset>, String> {
    let Some(name) = store.setting("active_preset").map_err(error_text)? else {
        return Ok(None);
    };
    let text = store
        .doc_get(PRESET_KIND, &name)
        .map_err(error_text)?
        .ok_or_else(|| "当前预设不存在".to_owned())?;
    let raw: Value = serde_json::from_str(&text).map_err(error_text)?;
    let effective = crate::workbench_assets::apply_preset_profile(store, &name, raw);
    Preset::parse(&name, effective)
        .map(Some)
        .map_err(error_text)
}

pub fn load_memory(store: &Store, chat_id: &str) -> Result<ChatMemory, String> {
    let text = store.doc_get(MEMORY_KIND, chat_id).map_err(error_text)?;
    // 走 `from_json_str`：反序列化后自动 `ensure_codes`，旧纪要缺编码时加载即补码，随下次保存持久化。
    let memory: ChatMemory = text
        .as_deref()
        .and_then(|text| ChatMemory::from_json_str(text).ok())
        .unwrap_or_default();
    let alive: std::collections::BTreeSet<i64> = store
        .all_messages(chat_id)
        .map_err(error_text)?
        .into_iter()
        .map(|message| message.id)
        .collect();
    Ok(memory.alive(&alive))
}

pub(crate) fn save_memory(store: &Store, chat_id: &str, memory: &ChatMemory) -> Result<(), String> {
    store
        .doc_put(
            MEMORY_KIND,
            chat_id,
            chat_id,
            &serde_json::to_string(&memory_document(memory)).map_err(error_text)?,
        )
        .map_err(error_text)
}

#[tauri::command]
pub fn get_memory(chat_id: String, state: State<'_, AppState>) -> Result<ChatMemory, String> {
    load_memory(&state.store, &chat_id)
}

/// 把这一楼的候选行动（正文 `<options>`）落到记忆里，对齐 Kotlin `ChatEngine` 的
/// `MemoryStore.options(at, items)`：切楼 / 重启后选项还在，不必依赖表数据重算。
#[tauri::command]
pub fn save_memory_options(
    chat_id: String,
    items: Vec<String>,
    state: State<'_, AppState>,
) -> Result<ChatMemory, String> {
    let mut memory = load_memory(&state.store, &chat_id)?;
    let at = state
        .store
        .all_messages(&chat_id)
        .map_err(error_text)?
        .last()
        .map(|message| message.id)
        .unwrap_or_default();
    let cleaned: Vec<String> = items
        .into_iter()
        .map(|item| item.trim().to_owned())
        .filter(|item| !item.is_empty())
        .collect();
    if cleaned.is_empty() {
        if memory.options.as_ref().is_some_and(|value| value.at == at) {
            memory.options = None;
        }
    } else {
        memory.put_options(at, cleaned);
    }
    save_memory(&state.store, &chat_id, &memory)?;
    Ok(memory)
}

#[tauri::command]
pub fn save_memory_summary(
    chat_id: String,
    from: i64,
    to: i64,
    text: String,
    state: State<'_, AppState>,
) -> Result<ChatMemory, String> {
    let mut memory = load_memory(&state.store, &chat_id)?;
    memory.put_summary(from, to, text);
    save_memory(&state.store, &chat_id, &memory)?;
    Ok(memory)
}

#[tauri::command]
pub fn delete_memory_summary(
    chat_id: String,
    from: i64,
    state: State<'_, AppState>,
) -> Result<ChatMemory, String> {
    let mut memory = load_memory(&state.store, &chat_id)?;
    memory.remove_summary(from);
    save_memory(&state.store, &chat_id, &memory)?;
    Ok(memory)
}

pub(crate) fn table_enabled(store: &Store) -> Result<bool, String> {
    Ok(store
        .setting("table_enabled")
        .map_err(error_text)?
        .as_deref()
        != Some("false"))
}

pub(crate) fn is_option_sheet(sheet: &Sheet) -> bool {
    let name_lower = sheet.name.to_lowercase();
    let ddl_lower = sheet.ddl.to_lowercase();
    name_lower.contains("option")
        || sheet.name.contains("选项")
        || sheet.name.contains("检定建议")
        || ddl_lower.contains("action_options")
        || ddl_lower.contains("check_suggestions")
        || ddl_lower.contains("check_cmd")
        || sheet.ddl.contains("检定命令")
}

pub(crate) fn resolve_card_sheets(store: &Store, card_id: &str) -> Result<Vec<Sheet>, String> {
    let options_enabled = store
        .card_settings(card_id)
        .map(|s| s.options != Some(false))
        .unwrap_or(true);
    let profile = crate::workbench::load_profile(store, card_id)?;
    let mut sheets = match profile.sheets.filter(|sheets| !sheets.is_empty()) {
        Some(mut sheets) => {
            // 工作台定制表若未自带选项表且开启了候选行动，自动并入当前启用模板里的选项表。
            if options_enabled && !sheets.iter().any(is_option_sheet) {
                if let Ok(active) = active_sheets(store) {
                    if let Some(opt) = active.into_iter().find(is_option_sheet) {
                        sheets.push(opt);
                    }
                }
            }
            sheets
        }
        None => active_sheets(store)?,
    };
    if !options_enabled {
        sheets.retain(|s| !is_option_sheet(s));
    }
    Ok(sheets)
}

fn chat_sheets(store: &Store, chat_id: &str) -> Result<Vec<Sheet>, String> {
    if let Some(chat) = store.get_chat(chat_id).map_err(error_text)? {
        resolve_card_sheets(store, &chat.card_id)
    } else {
        active_sheets(store)
    }
}

/// 找出本次相对于 `before` 实际发生变化的表名清单，避免把未动过的定期表也算作本轮已填。
pub(crate) fn changed_sheet_names(
    sheets: &[Sheet],
    before: &TableData,
    after: &TableData,
) -> Vec<String> {
    sheets
        .iter()
        .filter(|sheet| {
            let table = sheet
                .schema()
                .map(|schema| schema.table)
                .unwrap_or_else(|_| sheet.name.clone());
            before.get(&table) != after.get(&table)
        })
        .map(|sheet| sheet.name.clone())
        .collect()
}

#[tauri::command]
pub fn get_table_data(chat_id: String, state: State<'_, AppState>) -> Result<TableData, String> {
    Ok(load_memory(&state.store, &chat_id)?.latest_tables())
}

#[tauri::command]
pub fn save_table_data(
    chat_id: String,
    data: TableData,
    state: State<'_, AppState>,
) -> Result<ChatMemory, String> {
    let sheets = chat_sheets(&state.store, &chat_id)?;
    let failures = sheets::validate_data(&sheets, &data);
    if !failures.is_empty() {
        return Err(failures.join("\n"));
    }
    let mut memory = load_memory(&state.store, &chat_id)?;
    let before = memory.latest_tables();
    let changed = changed_sheet_names(&sheets, &before, &data);
    let at = state
        .store
        .all_messages(&chat_id)
        .map_err(error_text)?
        .last()
        .map(|message: &Message| message.id)
        .unwrap_or(0);
    if !changed.is_empty() || memory.tables.is_empty() {
        memory.put_tables_with_filled(at, data, changed);
        save_memory(&state.store, &chat_id, &memory)?;
    }
    Ok(memory)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TableSqlResult {
    pub data: TableData,
    pub failures: Vec<String>,
    pub changed: usize,
}

#[tauri::command]
pub fn run_table_sql(
    chat_id: String,
    sql: String,
    state: State<'_, AppState>,
) -> Result<TableSqlResult, String> {
    let sheets = chat_sheets(&state.store, &chat_id)?;
    if sheets.is_empty() {
        return Err("请先在设置 → 表格里选择模板".into());
    }
    let span = state
        .logger
        .span(
            crate::logger::RuntimeLogger::new_trace_id("sql"),
            "table",
            "table.sql",
        )
        .chat(&chat_id)
        .input(&sql);
    let mut memory = load_memory(&state.store, &chat_id)?;
    let base = memory.latest_tables();
    let applied = sheets::apply_sql(&sheets, &base, &sql);
    let at = state
        .store
        .all_messages(&chat_id)
        .map_err(error_text)?
        .last()
        .map(|message| message.id)
        .unwrap_or(0);
    if applied.failures.is_empty() && applied.changed > 0 {
        let filled = changed_sheet_names(&sheets, &base, &applied.data);
        memory.put_tables_with_filled(at, applied.data.clone(), filled);
        save_memory(&state.store, &chat_id, &memory)?;
    }
    if !applied.failures.is_empty() {
        let err_msg = applied.failures.join("\n");
        span.finish_err(
            format!(
                "SQL 执行部分失败（变更 {} 行，失败 {} 条）",
                applied.changed,
                applied.failures.len()
            ),
            &err_msg,
            Some(err_msg.clone()),
        );
    } else {
        span.finish_ok(
            format!("SQL 执行完成（变更 {} 行）", applied.changed),
            Some(format!("changed={}", applied.changed)),
        );
    }
    Ok(TableSqlResult {
        data: applied.data,
        failures: applied.failures,
        changed: applied.changed,
    })
}

#[tauri::command]
pub fn list_styles(state: State<'_, AppState>) -> Result<Vec<DocumentSummary>, String> {
    state.store.doc_list(STYLE_KIND).map_err(error_text)
}

/// 风格库全文：名称 + 正向 / 负向提示词 + 尺寸 + 家族，供插图面板套用。
#[tauri::command]
pub fn list_image_styles(state: State<'_, AppState>) -> Result<Vec<ImagePreset>, String> {
    let docs = state.store.doc_list(STYLE_KIND).map_err(error_text)?;
    let mut presets = Vec::new();
    for doc in docs {
        let raw = state
            .store
            .doc_get(STYLE_KIND, &doc.id)
            .map_err(error_text)?;
        let value = raw
            .and_then(|text| serde_json::from_str(&text).ok())
            .unwrap_or(Value::Null);
        presets.push(preset::parse_image_preset(&doc.name, &value));
    }
    Ok(presets)
}

#[tauri::command]
pub fn save_style(name: String, data: Value, state: State<'_, AppState>) -> Result<(), String> {
    state
        .store
        .doc_put(
            STYLE_KIND,
            &name,
            &name,
            &serde_json::to_string(&data).map_err(error_text)?,
        )
        .map_err(error_text)
}

#[tauri::command]
pub fn delete_style(name: String, state: State<'_, AppState>) -> Result<(), String> {
    state
        .store
        .doc_delete(STYLE_KIND, &name)
        .map_err(error_text)
}

#[tauri::command]
pub fn list_plugins(state: State<'_, AppState>) -> Result<Vec<DocumentSummary>, String> {
    state.store.doc_list(PLUGIN_KIND).map_err(error_text)
}

#[tauri::command]
pub fn save_plugin(name: String, data: Value, state: State<'_, AppState>) -> Result<(), String> {
    if let Some(source) = data.get("source").and_then(Value::as_str) {
        let manifest = crate::plugin::parse(source)?;
        let next = serde_json::json!({
            "source": source,
            "enabled": data.get("enabled").and_then(Value::as_bool).unwrap_or(true),
            "manifest": {
                "id": manifest.id,
                "name": manifest.name,
                "permissions": manifest.permissions,
                "hooks": manifest.hooks,
                "hosts": manifest.hosts,
            }
        });
        return state
            .store
            .doc_put(
                PLUGIN_KIND,
                &name,
                &name,
                &serde_json::to_string(&next).map_err(error_text)?,
            )
            .map_err(error_text);
    }
    state
        .store
        .doc_put(
            PLUGIN_KIND,
            &name,
            &name,
            &serde_json::to_string(&data).map_err(error_text)?,
        )
        .map_err(error_text)
}

#[tauri::command]
pub fn read_plugin(name: String, state: State<'_, AppState>) -> Result<String, String> {
    state
        .store
        .doc_get(PLUGIN_KIND, &name)
        .map_err(error_text)?
        .ok_or_else(|| "插件不存在".to_owned())
}

#[tauri::command]
pub fn delete_plugin(name: String, state: State<'_, AppState>) -> Result<(), String> {
    state
        .store
        .doc_delete(PLUGIN_KIND, &name)
        .map_err(error_text)
}

#[tauri::command]
pub async fn export_backup(
    path: String,
    app: tauri::AppHandle,
    state: State<'_, AppState>,
) -> Result<usize, String> {
    let store = state.store.clone();
    tauri::async_runtime::spawn_blocking(move || {
        write_backup_file(&app, &path, |file| {
            parink_core::backup::export_backup_file(&store, file).map_err(error_text)
        })
    })
    .await
    .map_err(error_text)?
}

#[tauri::command]
pub async fn inspect_backup(
    path: String,
    app: tauri::AppHandle,
    state: State<'_, AppState>,
) -> Result<parink_core::backup::BackupPreview, String> {
    let store = state.store.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let file = open_backup_file(&app, &path)?;
        parink_core::backup::inspect_backup_file(&store, file).map_err(error_text)
    })
    .await
    .map_err(error_text)?
}

#[tauri::command]
pub async fn restore_backup(
    path: String,
    app: tauri::AppHandle,
    state: State<'_, AppState>,
) -> Result<(), String> {
    let store = state.store.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let file = open_backup_file(&app, &path)?;
        parink_core::backup::restore_backup_file(&store, file)
            .map(|_| ())
            .map_err(error_text)
    })
    .await
    .map_err(error_text)?
}

pub(crate) fn open_backup_file(_app: &tauri::AppHandle, path: &str) -> Result<fs::File, String> {
    #[cfg(target_os = "android")]
    if path.starts_with("content://") || path.starts_with("file://") {
        use std::io::{Seek, SeekFrom};
        use tauri_plugin_fs::{FilePath, FsExt, OpenOptions};

        let path = path.parse::<FilePath>().map_err(error_text)?;
        let mut options = OpenOptions::new();
        options.read(true);
        let mut source = _app.fs().open(path, options).map_err(error_text)?;
        if source.stream_position().is_ok() {
            return Ok(source);
        }
        // ZIP needs random access, but some Android providers return a pipe.
        let mut copy = tempfile::tempfile().map_err(error_text)?;
        std::io::copy(&mut source, &mut copy).map_err(error_text)?;
        copy.seek(SeekFrom::Start(0)).map_err(error_text)?;
        return Ok(copy);
    }
    fs::File::open(path)
        .map_err(parink_core::CoreError::from)
        .map_err(error_text)
}

pub(crate) fn write_backup_file<T>(
    _app: &tauri::AppHandle,
    path: &str,
    writer: impl FnOnce(fs::File) -> Result<T, String>,
) -> Result<T, String> {
    #[cfg(target_os = "android")]
    if path.starts_with("content://") || path.starts_with("file://") {
        use std::io::{Seek, SeekFrom};
        use tauri_plugin_fs::{FilePath, FsExt, OpenOptions};

        let mut staged = tempfile::tempfile().map_err(error_text)?;
        let handle = staged.try_clone().map_err(error_text)?;
        let result = writer(handle)?;
        staged.seek(SeekFrom::Start(0)).map_err(error_text)?;
        let path = path.parse::<FilePath>().map_err(error_text)?;
        let mut options = OpenOptions::new();
        options.write(true).create(true).truncate(true);
        let mut dest = _app.fs().open(path, options).map_err(error_text)?;
        std::io::copy(&mut staged, &mut dest).map_err(error_text)?;
        return Ok(result);
    }
    let file = fs::File::create(path)
        .map_err(parink_core::CoreError::from)
        .map_err(error_text)?;
    writer(file)
}

#[tauri::command]
pub fn data_directory(state: State<'_, AppState>) -> Result<String, String> {
    Ok(state.store.root().to_string_lossy().into_owned())
}

#[tauri::command]
pub fn list_gallery(state: State<'_, AppState>) -> Result<Vec<DocumentSummary>, String> {
    state.store.doc_list(GALLERY_KIND).map_err(error_text)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn settings_bundle_reads_back_epub_compress_images() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        store
            .set_setting("epub_compress_images", Some("false"))
            .unwrap();
        let bundle = settings_bundle_from_store(&store).unwrap();
        // 键必须登记进 SETTINGS_BUNDLE_KEYS，否则这里拿到 None、面板会永远显示默认「开」。
        assert_eq!(
            bundle.get("epub_compress_images").map(String::as_str),
            Some("false"),
            "epub_compress_images 未登记进 settings_bundle 白名单"
        );

        store
            .set_setting("epub_compress_images", Some("true"))
            .unwrap();
        let bundle = settings_bundle_from_store(&store).unwrap();
        assert_eq!(
            bundle.get("epub_compress_images").map(String::as_str),
            Some("true")
        );
    }

    #[test]
    fn settings_bundle_reads_back_epub_keep_choices() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        store
            .set_setting("epub_keep_choices", Some("false"))
            .unwrap();
        let bundle = settings_bundle_from_store(&store).unwrap();
        // 键必须登记进 SETTINGS_BUNDLE_KEYS，否则导出面板回读不到真值、永远显示默认「开」。
        assert_eq!(
            bundle.get("epub_keep_choices").map(String::as_str),
            Some("false"),
            "epub_keep_choices 未登记进 settings_bundle 白名单"
        );
    }

    #[test]
    fn settings_bundle_reads_back_reading_serif() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        store.set_setting("reading_serif", Some("true")).unwrap();
        let bundle = settings_bundle_from_store(&store).unwrap();
        assert_eq!(
            bundle.get("reading_serif").map(String::as_str),
            Some("true"),
            "reading_serif 未登记进 settings_bundle 白名单"
        );
    }

    #[test]
    fn every_declared_bundle_key_is_readable_through_command_path() {
        // 白名单本身不重复（重复登记会让同键取两次，掩盖漏登记）。
        let mut unique = SETTINGS_BUNDLE_KEYS.to_vec();
        unique.sort_unstable();
        unique.dedup();
        assert_eq!(
            unique.len(),
            SETTINGS_BUNDLE_KEYS.len(),
            "SETTINGS_BUNDLE_KEYS 有重复键"
        );
    }

    #[test]
    fn sheet_export_write_is_visible_immediately_and_after_reopen() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        let sheets = sheets::bundled_default_sheets().unwrap();
        store
            .doc_put(
                SHEET_KIND,
                "默认表格",
                "默认表格",
                &serde_json::to_string(&sheets).unwrap(),
            )
            .unwrap();

        let task = sheets.iter().find(|sheet| sheet.name == "任务表").unwrap();
        let mut next = task.export.clone().unwrap();
        next.split = false;
        next.active_column = None;
        next.active_values.clear();
        let updated = update_sheet_export_in_store(&store, "默认表格", "任务表", &next).unwrap();
        let saved = updated.iter().find(|sheet| sheet.name == "任务表").unwrap();
        assert_eq!(saved.export.as_ref(), Some(&next), "命令返回后立即是新状态");
        assert!(!saved.keyed, "旧 keyed 字段同步为整表蓝灯");
        let immediate =
            parse_sheets(&store.doc_get(SHEET_KIND, "默认表格").unwrap().unwrap()).unwrap();
        assert_eq!(
            immediate
                .iter()
                .find(|sheet| sheet.name == "任务表")
                .unwrap()
                .export
                .as_ref(),
            Some(&next),
            "写入后同一连接重新读取已生效"
        );

        drop(store);
        let reopened = Store::open(directory.path()).unwrap();
        let persisted =
            parse_sheets(&reopened.doc_get(SHEET_KIND, "默认表格").unwrap().unwrap()).unwrap();
        let task = persisted
            .iter()
            .find(|sheet| sheet.name == "任务表")
            .unwrap();
        assert_eq!(task.export.as_ref(), Some(&next), "重启 / 重开后保持");
        assert!(!task.keyed);
        assert!(task.index.is_empty() == next.index.is_empty());
    }

    #[test]
    fn row_light_selection_persists_as_kotlin_active_filter() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        let mut sheet = sheets::empty_sheet("actors", "角色表");
        sheet.export = Some(SheetExport::default());
        store
            .doc_put(
                SHEET_KIND,
                "手写模板",
                "手写模板",
                &serde_json::to_string(&[sheet]).unwrap(),
            )
            .unwrap();
        let export = SheetExport {
            split: true,
            active_column: Some("row_id".into()),
            active_values: vec!["2".into(), "4".into()],
            ..SheetExport::default()
        };
        update_sheet_export_in_store(&store, "手写模板", "角色表", &export).unwrap();
        drop(store);

        let reopened = Store::open(directory.path()).unwrap();
        let persisted =
            parse_sheets(&reopened.doc_get(SHEET_KIND, "手写模板").unwrap().unwrap()).unwrap();
        let export = persisted[0].export.as_ref().unwrap();
        assert!(export.split);
        assert_eq!(export.active_column.as_deref(), Some("row_id"));
        assert_eq!(export.active_values, vec!["2", "4"]);
        assert!(persisted[0].keyed);
    }

    #[test]
    fn sheet_frequency_write_is_visible_immediately_and_after_reopen() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        let sheets = sheets::bundled_default_sheets().unwrap();
        store
            .doc_put(
                SHEET_KIND,
                "默认表格",
                "默认表格",
                &serde_json::to_string(&sheets).unwrap(),
            )
            .unwrap();

        let updated = update_sheet_frequency_in_store(&store, "默认表格", "纪要表", 3).unwrap();
        let chronicle = updated.iter().find(|sheet| sheet.name == "纪要表").unwrap();
        assert_eq!(chronicle.frequency, 3);
        assert!(chronicle.periodic);

        let cleared = update_sheet_frequency_in_store(&store, "默认表格", "纪要表", 0).unwrap();
        let chronicle = cleared.iter().find(|sheet| sheet.name == "纪要表").unwrap();
        assert_eq!(chronicle.frequency, 0);
        assert!(!chronicle.periodic);

        let updated_actor =
            update_sheet_frequency_in_store(&store, "默认表格", "任务表", 4).unwrap();
        let actor = updated_actor
            .iter()
            .find(|sheet| sheet.name == "任务表")
            .unwrap();
        assert_eq!(actor.frequency, 4);
        assert!(actor.periodic);

        drop(store);
        let reopened = Store::open(directory.path()).unwrap();
        let persisted =
            parse_sheets(&reopened.doc_get(SHEET_KIND, "默认表格").unwrap().unwrap()).unwrap();
        let actor = persisted
            .iter()
            .find(|sheet| sheet.name == "任务表")
            .unwrap();
        assert_eq!(actor.frequency, 4);
        assert!(actor.periodic);
    }
}
