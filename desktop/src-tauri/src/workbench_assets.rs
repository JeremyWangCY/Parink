use std::time::{SystemTime, UNIX_EPOCH};

use gorp_core::card::parse_world_entries;
use gorp_core::model::{CharacterBook, WorldEntry};
use gorp_core::worldbooks::entry_to_raw;
use gorp_core::Store;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::State;

use crate::workbench::{
    call_model, leftover_old_tags, parse_json_reply, parse_profile_book_edits,
    resolve_model_config, strip_base64_data_uris, truncate_chars_with_note, ReviewItem, BENCH,
};
use crate::AppState;

const PRESET_KIND: &str = "preset";
const PRESET_PROFILE_KIND: &str = "preset_profile";
const WORLDBOOK_PROFILE_KIND: &str = "worldbook_profile";

fn now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or_default()
}

fn default_true() -> bool {
    true
}

// ---- 预设工作台 ----

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PresetProfile {
    pub name: String,
    #[serde(default = "default_true")]
    pub enabled: bool,
    #[serde(default)]
    pub model: String,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub analysis: String,
    #[serde(default = "empty_array")]
    pub prompt_edits: Value,
    #[serde(default = "empty_array")]
    pub regex_edits: Value,
    #[serde(default)]
    pub review: Vec<ReviewItem>,
}

fn empty_array() -> Value {
    Value::Array(Vec::new())
}

impl PresetProfile {
    pub fn empty(name: &str) -> Self {
        Self {
            name: name.to_owned(),
            enabled: true,
            model: String::new(),
            updated_at: 0,
            analysis: String::new(),
            prompt_edits: Value::Array(Vec::new()),
            regex_edits: Value::Array(Vec::new()),
            review: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PresetWorkbenchState {
    pub profile: PresetProfile,
    pub prompts_count: usize,
    pub regex_count: usize,
    pub old_tags: Vec<String>,
}

pub fn load_preset_profile(store: &Store, name: &str) -> Result<PresetProfile, String> {
    let raw = store
        .doc_get(PRESET_PROFILE_KIND, name)
        .map_err(|e| e.to_string())?;
    let Some(text) = raw else {
        return Ok(PresetProfile::empty(name));
    };
    let mut profile: PresetProfile =
        serde_json::from_str(&text).unwrap_or_else(|_| PresetProfile::empty(name));
    profile.name = name.to_owned();
    Ok(profile)
}

fn save_preset_profile(store: &Store, mut profile: PresetProfile) -> Result<PresetProfile, String> {
    profile.updated_at = now();
    let json = serde_json::to_string(&profile).map_err(|e| e.to_string())?;
    store
        .doc_put(PRESET_PROFILE_KIND, &profile.name, &profile.name, &json)
        .map_err(|e| e.to_string())?;
    Ok(profile)
}

/// 将已启用的预设工作台改造叠加到原预设 JSON 上（非破坏性，原预设文件不动）。
pub fn apply_preset_profile(store: &Store, name: &str, mut raw: Value) -> Value {
    let Ok(profile) = load_preset_profile(store, name) else {
        return raw;
    };
    if !profile.enabled {
        return raw;
    }
    if let (Some(edits), Some(prompts)) = (
        profile.prompt_edits.as_array().filter(|a| !a.is_empty()),
        raw.get_mut("prompts").and_then(Value::as_array_mut),
    ) {
        for edit in edits {
            let id = edit
                .get("identifier")
                .and_then(Value::as_str)
                .unwrap_or_default();
            let action = edit
                .get("action")
                .and_then(Value::as_str)
                .unwrap_or("keep");
            if id.is_empty() || action == "keep" {
                continue;
            }
            if let Some(target) = prompts.iter_mut().find(|item| {
                item.get("identifier")
                    .and_then(Value::as_str)
                    .is_some_and(|v| v == id)
            }) {
                if let Some(obj) = target.as_object_mut() {
                    if action == "disable" {
                        obj.insert("enabled".into(), Value::Bool(false));
                    } else if action == "edit" {
                        if let Some(content) = edit.get("content").and_then(Value::as_str) {
                            obj.insert("content".into(), Value::String(content.to_owned()));
                        }
                        if let Some(en) = edit.get("enabled").and_then(Value::as_bool) {
                            obj.insert("enabled".into(), Value::Bool(en));
                        }
                    }
                }
            }
        }
    }
    if profile.regex_edits.as_array().is_some_and(|a| !a.is_empty()) {
        let current = raw
            .get("extensions")
            .and_then(|e| e.get("regex_scripts"))
            .and_then(Value::as_array)
            .map(Vec::as_slice)
            .unwrap_or(&[]);
        if let Ok(next_scripts) =
            gorp_core::regex_scripts::apply_regex_decisions(&profile.regex_edits, current)
        {
            if !raw.get("extensions").is_some_and(Value::is_object) {
                raw["extensions"] = json!({});
            }
            if let Some(ext) = raw.get_mut("extensions").and_then(Value::as_object_mut) {
                ext.insert("regex_scripts".into(), Value::Array(next_scripts));
            }
        }
    }
    raw
}

fn inspect_preset_raw(raw: &Value) -> (usize, usize, Vec<String>) {
    let prompts = raw
        .get("prompts")
        .and_then(Value::as_array)
        .map(Vec::as_slice)
        .unwrap_or(&[]);
    let regexes = raw
        .get("extensions")
        .and_then(|e| e.get("regex_scripts"))
        .and_then(Value::as_array)
        .map(Vec::len)
        .unwrap_or(0);
    let mut joined = String::new();
    for item in prompts {
        if item.get("enabled").and_then(Value::as_bool) == Some(false) {
            continue;
        }
        if let Some(c) = item.get("content").and_then(Value::as_str) {
            joined.push_str(c);
            joined.push('\n');
        }
    }
    (prompts.len(), regexes, leftover_old_tags(&joined))
}

fn evaluate_preset_profile(raw_after: &Value, profile: &PresetProfile) -> Vec<ReviewItem> {
    let (_, _, remaining_old) = inspect_preset_raw(raw_after);
    vec![
        ReviewItem {
            id: "p_analysis".into(),
            item: "预设结构分析已完成".into(),
            pass: !profile.analysis.trim().is_empty(),
            note: String::new(),
            source: "fixed".into(),
        },
        ReviewItem {
            id: "p_unified_tags".into(),
            item: "启用条目无旧核心标签残留".into(),
            pass: remaining_old.is_empty(),
            note: if remaining_old.is_empty() {
                String::new()
            } else {
                format!("仍有旧标签：{}", remaining_old.join(" "))
            },
            source: "fixed".into(),
        },
    ]
}

#[tauri::command]
pub fn workbench_preset_profile(
    name: String,
    state: State<'_, AppState>,
) -> Result<PresetWorkbenchState, String> {
    let text = state
        .store
        .doc_get(PRESET_KIND, &name)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| "预设不存在".to_owned())?;
    let raw: Value = serde_json::from_str(&text).map_err(|e| e.to_string())?;
    let effective = apply_preset_profile(&state.store, &name, raw);
    let (prompts_count, regex_count, old_tags) = inspect_preset_raw(&effective);
    let profile = load_preset_profile(&state.store, &name)?;
    Ok(PresetWorkbenchState {
        profile,
        prompts_count,
        regex_count,
        old_tags,
    })
}

#[tauri::command]
pub async fn workbench_preset_run(
    name: String,
    profile_id: String,
    request: Option<String>,
    web_search: Option<bool>,
    state: State<'_, AppState>,
) -> Result<PresetWorkbenchState, String> {
    let enriched = enrich_request_with_web(&state.store, &name, request.as_deref(), web_search.unwrap_or(false)).await;
    run_preset_workbench_inner(&state.store, &name, &profile_id, enriched.as_deref()).await
}

pub async fn run_preset_workbench_inner(
    store: &Store,
    name: &str,
    profile_id: &str,
    request: Option<&str>,
) -> Result<PresetWorkbenchState, String> {
    let text = store
        .doc_get(PRESET_KIND, name)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| "预设不存在".to_owned())?;
    let raw: Value = serde_json::from_str(&text).map_err(|e| e.to_string())?;
    let prompts = raw
        .get("prompts")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let regexes = raw
        .get("extensions")
        .and_then(|e| e.get("regex_scripts"))
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();

    let mut prompt_summary = String::new();
    for item in &prompts {
        let id = item
            .get("identifier")
            .and_then(Value::as_str)
            .unwrap_or_default();
        let title = item.get("name").and_then(Value::as_str).unwrap_or(id);
        let enabled = item.get("enabled").and_then(Value::as_bool).unwrap_or(true);
        let content = item
            .get("content")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim();
        if content.is_empty() {
            continue;
        }
        let old = leftover_old_tags(content);
        let flag = if old.is_empty() {
            String::new()
        } else {
            format!(" [旧标签:{}]", old.join(","))
        };
        let body = truncate_chars_with_note(&strip_base64_data_uris(content), 900);
        prompt_summary.push_str(&format!(
            "\n--- identifier={id} | name={title} | enabled={enabled}{flag} ---\n{body}\n"
        ));
    }

    let mut regex_summary = String::new();
    for (idx, item) in regexes.iter().enumerate() {
        let rname = item
            .get("scriptName")
            .and_then(Value::as_str)
            .unwrap_or_default();
        let find = item
            .get("findRegex")
            .and_then(Value::as_str)
            .unwrap_or_default();
        let repl = truncate_chars_with_note(
            &strip_base64_data_uris(
                item.get("replaceString")
                    .and_then(Value::as_str)
                    .unwrap_or_default(),
            ),
            200,
        );
        regex_summary.push_str(&format!("#{idx} [{rname}] find={find} | replace={repl}\n"));
    }

    let extra = request
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| format!("\n\n【用户补充要求】\n{s}"))
        .unwrap_or_default();

    let prompt = format!(
        "请对预设「{name}」做独立工作台改造，使其适配 GoRP 多阶段生成与统一标签规范：\n\
        - 核心统一标签：正文 <contents>…</contents>、思维链 <thinkings>…</thinkings>、构思 <plans>…</plans>、总结 <summarys>…</summarys>、状态栏 <status>…</status>、选项 <options>…</options>；小众自定义标签保持原样。\n\
        - 只修改包含旧标签或与 GoRP 构思/填表冲突的条目，保留预设的文风、人设与破限/防重复能力；无需改动的条目不要输出。\n\
        - 若预设自带正则匹配旧标签（如 <game>/<game_content>/<thinking>），在 regexEdits 里用 edit 扩展为同时兼容新旧标签，不要整条 drop。\n\n\
        【预设提示词条目】\n{prompt_summary}\n\
        【预设正则脚本】\n{regex_summary}{extra}\n\n\
        只输出 JSON：{{\"analysis\":\"200-500字结构与冲突分析\",\"promptEdits\":[{{\"identifier\":\"id\",\"action\":\"edit\",\"content\":\"改写后完整内容\",\"reason\":\"原因\"}},{{\"identifier\":\"id\",\"action\":\"disable\",\"reason\":\"原因\"}}],\"regexEdits\":[{{\"index\":0,\"action\":\"edit\",\"findRegex\":\"/.../g\",\"reason\":\"原因\"}}]}}"
    );

    let mut val = Value::Null;
    for attempt in 0..2 {
        let req_prompt = if attempt == 0 {
            prompt.clone()
        } else {
            format!("{prompt}\n\n【注意】上一次输出 JSON 被截断或无法解析，请精简 reason，只输出完整合法的单个 JSON 对象。")
        };
        let (reply, _, _) =
            call_workbench_agent(store, profile_id, BENCH, &req_prompt, false, 6144).await?;
        let parsed = parse_json_reply(&reply);
        if parsed.get("text").is_none() && parsed.is_object() {
            val = parsed;
            break;
        }
    }
    if !val.is_object() {
        return Err("预设工作台返回 JSON 无法解析，已保留旧方案".into());
    }
    let mut profile = load_preset_profile(store, name)?;
    profile.enabled = true;
    profile.model = profile_id.to_owned();
    if let Some(a) = val.get("analysis").and_then(Value::as_str) {
        if !a.trim().is_empty() {
            profile.analysis = a.trim().to_owned();
        }
    }
    if let Some(pe) = val.get("promptEdits").filter(|v| v.is_array()) {
        profile.prompt_edits = pe.clone();
    }
    if let Some(re) = val.get("regexEdits").filter(|v| v.is_array()) {
        profile.regex_edits = re.clone();
    }
    let saved = save_preset_profile(store, profile)?;
    let effective = apply_preset_profile(store, name, raw);
    let mut verified = saved;
    verified.review = evaluate_preset_profile(&effective, &verified);
    let final_saved = save_preset_profile(store, verified)?;
    let (prompts_count, regex_count, old_tags) = inspect_preset_raw(&effective);
    Ok(PresetWorkbenchState {
        profile: final_saved,
        prompts_count,
        regex_count,
        old_tags,
    })
}

#[tauri::command]
pub fn workbench_preset_save(
    name: String,
    mut profile: PresetProfile,
    state: State<'_, AppState>,
) -> Result<PresetWorkbenchState, String> {
    profile.name = name.clone();
    let saved = save_preset_profile(&state.store, profile)?;
    let text = state
        .store
        .doc_get(PRESET_KIND, &name)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| "预设不存在".to_owned())?;
    let raw: Value = serde_json::from_str(&text).map_err(|e| e.to_string())?;
    let effective = apply_preset_profile(&state.store, &name, raw);
    let (prompts_count, regex_count, old_tags) = inspect_preset_raw(&effective);
    Ok(PresetWorkbenchState {
        profile: saved,
        prompts_count,
        regex_count,
        old_tags,
    })
}

// ---- 独立世界书工作台 ----

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorldbookProfile {
    pub name: String,
    #[serde(default = "default_true")]
    pub enabled: bool,
    #[serde(default)]
    pub model: String,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub analysis: String,
    #[serde(default = "empty_array")]
    pub book_edits: Value,
    #[serde(default)]
    pub review: Vec<ReviewItem>,
}

impl WorldbookProfile {
    pub fn empty(name: &str) -> Self {
        Self {
            name: name.to_owned(),
            enabled: true,
            model: String::new(),
            updated_at: 0,
            analysis: String::new(),
            book_edits: Value::Array(Vec::new()),
            review: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorldbookWorkbenchState {
    pub profile: WorldbookProfile,
    pub entries_count: usize,
    pub constant_count: usize,
    pub old_tags: Vec<String>,
}

pub fn load_worldbook_profile(store: &Store, name: &str) -> Result<WorldbookProfile, String> {
    let raw = store
        .doc_get(WORLDBOOK_PROFILE_KIND, name)
        .map_err(|e| e.to_string())?;
    let Some(text) = raw else {
        return Ok(WorldbookProfile::empty(name));
    };
    let mut profile: WorldbookProfile =
        serde_json::from_str(&text).unwrap_or_else(|_| WorldbookProfile::empty(name));
    profile.name = name.to_owned();
    Ok(profile)
}

fn save_worldbook_profile(
    store: &Store,
    mut profile: WorldbookProfile,
) -> Result<WorldbookProfile, String> {
    profile.updated_at = now();
    let json = serde_json::to_string(&profile).map_err(|e| e.to_string())?;
    store
        .doc_put(WORLDBOOK_PROFILE_KIND, &profile.name, &profile.name, &json)
        .map_err(|e| e.to_string())?;
    Ok(profile)
}

/// 将已启用的独立世界书改造叠加到条目列表上（非破坏性，原世界书文件不动）。
pub fn apply_worldbook_profile(
    store: &Store,
    name: &str,
    entries: Vec<WorldEntry>,
) -> Vec<WorldEntry> {
    let Ok(profile) = load_worldbook_profile(store, name) else {
        return entries;
    };
    if !profile.enabled {
        return entries;
    }
    if !profile
        .book_edits
        .as_array()
        .is_some_and(|arr| !arr.is_empty())
    {
        return entries;
    }
    let edits = parse_profile_book_edits(&profile.book_edits, &entries);
    if edits.is_empty() {
        return entries;
    }
    let base = CharacterBook {
        name: name.to_owned(),
        entries,
        scan_depth: 4,
        token_budget: 2048,
        recursive: false,
    };
    gorp_core::book_edits::apply_book_edits(Some(&base), &edits)
        .map(|b| b.entries)
        .unwrap_or(base.entries)
}

pub fn apply_worldbook_profile_raw(
    store: &Store,
    name: &str,
    raw_entries: Vec<Value>,
) -> Vec<Value> {
    let Ok(profile) = load_worldbook_profile(store, name) else {
        return raw_entries;
    };
    if !profile.enabled
        || !profile
            .book_edits
            .as_array()
            .is_some_and(|arr| !arr.is_empty())
    {
        return raw_entries;
    }
    let parsed = parse_world_entries(&raw_entries);
    let applied = apply_worldbook_profile(store, name, parsed);
    applied.iter().map(entry_to_raw).collect()
}

fn inspect_worldbook_entries(entries: &[WorldEntry]) -> (usize, usize, Vec<String>) {
    let constant_count = entries.iter().filter(|e| e.constant && e.enabled).count();
    let mut joined = String::new();
    for entry in entries {
        if !entry.enabled {
            continue;
        }
        joined.push_str(&entry.content);
        joined.push('\n');
    }
    (entries.len(), constant_count, leftover_old_tags(&joined))
}

#[tauri::command]
pub fn workbench_book_profile(
    name: String,
    state: State<'_, AppState>,
) -> Result<WorldbookWorkbenchState, String> {
    let raw = state
        .store
        .worldbook_read(&name)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| "世界书不存在".to_owned())?;
    let parsed = parse_world_entries(&raw);
    let effective = apply_worldbook_profile(&state.store, &name, parsed);
    let (entries_count, constant_count, old_tags) = inspect_worldbook_entries(&effective);
    let profile = load_worldbook_profile(&state.store, &name)?;
    Ok(WorldbookWorkbenchState {
        profile,
        entries_count,
        constant_count,
        old_tags,
    })
}

#[tauri::command]
pub async fn workbench_book_run(
    name: String,
    profile_id: String,
    request: Option<String>,
    web_search: Option<bool>,
    state: State<'_, AppState>,
) -> Result<WorldbookWorkbenchState, String> {
    let enriched = enrich_request_with_web(&state.store, &name, request.as_deref(), web_search.unwrap_or(false)).await;
    run_book_workbench_inner(&state.store, &name, &profile_id, enriched.as_deref()).await
}

pub async fn run_book_workbench_inner(
    store: &Store,
    name: &str,
    profile_id: &str,
    request: Option<&str>,
) -> Result<WorldbookWorkbenchState, String> {
    let raw = store
        .worldbook_read(name)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| "世界书不存在".to_owned())?;
    let entries = parse_world_entries(&raw);

    let mut summary = String::new();
    for (idx, entry) in entries.iter().enumerate() {
        let old = leftover_old_tags(&entry.content);
        let flag = if old.is_empty() {
            String::new()
        } else {
            format!(" [旧标签:{}]", old.join(","))
        };
        let keys = entry.keys.join(", ");
        let body = truncate_chars_with_note(&strip_base64_data_uris(entry.content.trim()), 700);
        summary.push_str(&format!(
            "\n#{idx} [{}] constant={} enabled={} keys=[{}]{flag}\n{body}\n",
            entry.comment, entry.constant, entry.enabled, keys
        ));
    }

    let extra = request
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| format!("\n\n【用户补充要求】\n{s}"))
        .unwrap_or_default();

    let prompt = format!(
        "请对独立世界书「{name}」做独立工作台改造，使其适配 GoRP 统一标签规范与多阶段生成：\n\
        - 核心统一标签：正文 <contents>…</contents>、思维链 <thinkings>…</thinkings>、构思 <plans>…</plans>、总结 <summarys>…</summarys>、状态栏 <status>…</status>、选项 <options>…</options>；小众自定义标签保持原样。\n\
        - 只修改包含旧格式标签、过宽单字触发词或明显格式冲突的条目，保留全部世界观、人物与剧情设定事实；未改动的条目不要输出。\n\n\
        【世界书条目】\n{summary}{extra}\n\n\
        只输出 JSON：{{\"analysis\":\"150-400字结构分析\",\"bookEdits\":[{{\"index\":0,\"action\":\"edit\",\"keys\":[],\"comment\":\"\",\"content\":\"完整改写内容\",\"reason\":\"原因\"}}]}}"
    );

    let mut val = Value::Null;
    for attempt in 0..2 {
        let req_prompt = if attempt == 0 {
            prompt.clone()
        } else {
            format!("{prompt}\n\n【注意】上一次输出 JSON 被截断或无法解析，请精简 reason，只输出完整合法的单个 JSON 对象。")
        };
        let (reply, _, _) =
            call_workbench_agent(store, profile_id, BENCH, &req_prompt, false, 6144).await?;
        let parsed = parse_json_reply(&reply);
        if parsed.get("text").is_none() && parsed.is_object() {
            val = parsed;
            break;
        }
    }
    if !val.is_object() {
        return Err("预设工作台返回 JSON 无法解析，已保留旧方案".into());
    }
    let mut profile = load_worldbook_profile(store, name)?;
    profile.enabled = true;
    profile.model = profile_id.to_owned();
    if let Some(a) = val.get("analysis").and_then(Value::as_str) {
        if !a.trim().is_empty() {
            profile.analysis = a.trim().to_owned();
        }
    }
    if let Some(be) = val.get("bookEdits").filter(|v| v.is_array()) {
        profile.book_edits = be.clone();
    }
    let saved = save_worldbook_profile(store, profile)?;
    let effective = apply_worldbook_profile(store, name, entries);
    let (entries_count, constant_count, old_tags) = inspect_worldbook_entries(&effective);
    let mut verified = saved;
    verified.review = vec![
        ReviewItem {
            id: "wb_analysis".into(),
            item: "世界书结构分析已完成".into(),
            pass: !verified.analysis.trim().is_empty(),
            note: String::new(),
            source: "fixed".into(),
        },
        ReviewItem {
            id: "wb_unified_tags".into(),
            item: "启用条目无旧核心标签残留".into(),
            pass: old_tags.is_empty(),
            note: if old_tags.is_empty() {
                String::new()
            } else {
                format!("仍有旧标签：{}", old_tags.join(" "))
            },
            source: "fixed".into(),
        },
    ];
    let final_saved = save_worldbook_profile(store, verified)?;
    Ok(WorldbookWorkbenchState {
        profile: final_saved,
        entries_count,
        constant_count,
        old_tags,
    })
}

#[tauri::command]
pub fn workbench_book_save(
    name: String,
    mut profile: WorldbookProfile,
    state: State<'_, AppState>,
) -> Result<WorldbookWorkbenchState, String> {
    profile.name = name.clone();
    let saved = save_worldbook_profile(&state.store, profile)?;
    let raw = state
        .store
        .worldbook_read(&name)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| "世界书不存在".to_owned())?;
    let parsed = parse_world_entries(&raw);
    let effective = apply_worldbook_profile(&state.store, &name, parsed);
    let (entries_count, constant_count, old_tags) = inspect_worldbook_entries(&effective);
    Ok(WorldbookWorkbenchState {
        profile: saved,
        entries_count,
        constant_count,
        old_tags,
    })
}

// ---- 工作台联网检索与外部素材新建 ----

pub fn extract_search_query(name: &str, hint: &str) -> String {
    let cleaned_hint = hint
        .lines()
        .map(str::trim)
        .filter(|line| {
            !line.is_empty()
                && !line.starts_with("【允许联网检索】")
                && !line.starts_with("按 GoRP 标准")
                && !line.starts_with("将外部素材")
        })
        .collect::<Vec<_>>()
        .join(" ");
    let base = if !name.trim().is_empty() && !cleaned_hint.is_empty() {
        format!("{} {}", name.trim(), cleaned_hint)
    } else if !name.trim().is_empty() {
        name.trim().to_owned()
    } else {
        cleaned_hint
    };
    base.chars().take(80).collect::<String>().trim().to_owned()
}

pub async fn gather_web_context(store: &Store, name: &str, hint: &str) -> Option<String> {
    let query = extract_search_query(name, hint);
    if query.is_empty() {
        return None;
    }
    let runtime = crate::webtools::WebSearchRuntime::load(store);
    let hits = crate::webtools::web_search(&query, &runtime).await.ok()?;
    if hits.is_empty() {
        return None;
    }
    let mut out = format!("【联网检索参考资料（关键词：{query}）】\n");
    for (idx, hit) in hits.iter().take(6).enumerate() {
        out.push_str(&format!(
            "{}. {}\n   摘要：{}\n   来源：{}\n",
            idx + 1,
            hit.title.trim(),
            hit.snippet.trim(),
            hit.url.trim()
        ));
    }
    Some(out)
}

pub async fn enrich_request_with_web(
    store: &Store,
    name: &str,
    request: Option<&str>,
    web_search: bool,
) -> Option<String> {
    let base = request.map(str::trim).filter(|s| !s.is_empty()).map(str::to_owned);
    if !web_search {
        return base;
    }
    let hint = base.as_deref().unwrap_or_default();
    let Some(web_ctx) = gather_web_context(store, name, hint).await else {
        return base;
    };
    Some(match base {
        Some(prev) => format!("{prev}\n\n{web_ctx}"),
        None => web_ctx,
    })
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorkbenchExternalDraft {
    pub kind: String,
    pub name: String,
    pub analysis: String,
    pub web_used: bool,
    #[serde(default)]
    pub used_skills: Vec<String>,
    pub entries: Vec<WorldEntry>,
    pub card_raw: Option<Value>,
}

// ---- 工作台内置按需 Skill（由工作台 Agent 像 web_search 一样自主调用 read_skill） ----

struct WorkbenchSkillDoc {
    name: &'static str,
    summary: &'static str,
    body: &'static str,
}

const WORKBENCH_SKILLS: &[WorkbenchSkillDoc] = &[
    WorkbenchSkillDoc {
        name: "worldbook-design",
        summary: "分层世界书规范：常驻预算、单一实体边界、精准主词与次关键词（selective）防误触、落位策略",
        body: "【Skill: worldbook-design】\n\
1. 知识边界：单条只聚焦单一实体或机制（人物/势力/地点/规则/事件），严禁跨条重复堆砌，严禁篡改素材已有事实。\n\
2. 分层预算：常驻层（constant=true）保持 1-2 条精炼总览（只放每轮必读的舞台总纲与核心机制）；其余拆为按需触发层（constant=false，共 4-10 条）。\n\
3. 精准触发：keys 用实体全称、常用简称与专有术语，严禁单字或高频日常词误触发；宽泛概念或子设定必须设 selective=true 并搭配 secondaryKeys 精确命中。\n\
4. 落位：静态背景/势力放 before_char，动态规则/危机局势放 after_char，按重要度分配 insertionOrder。",
    },
    WorkbenchSkillDoc {
        name: "card-design",
        summary: "角色卡四段结构分工、原设红线保护与内置世界书边界",
        body: "【Skill: card-design】\n\
1. 先立边界：在 analysis 中用 3 行写清「目标」「红线」「验收」，忠实保留素材身份、性格底线与口癖，绝不擅自加戏或编造未提及的身世/超能力。\n\
2. 职责分离：description 只写静态外貌/背景/能力；personality 只写性格特征、行为准则与语言风格；scenario 只写开局时空与关系起点；外围势力/地点/规则拆入 entries 内置世界书，不与主卡重复堆砌。\n\
3. 内置世界书：2-6 条（第 1 条常驻精炼总览 + 其余关键词触发，易误触条目启用 selective + secondaryKeys）。",
    },
    WorkbenchSkillDoc {
        name: "opening-craft",
        summary: "开场白与首轮可玩性：感官落点、口癖张力、互动抓手与严禁替玩家抢话",
        body: "【Skill: opening-craft】\n\
1. 篇幅 250-500 字，直接落入具体感官画面与当下张力，不写旁白式设定介绍。\n\
2. 严禁替玩家（{{user}}）做决定、写动作、写心理或抢写台词。\n\
3. 结尾落在未完成的动作、未回答的问句或具体物件上，给玩家留出自然可回应的互动抓手。",
    },
    WorkbenchSkillDoc {
        name: "tags-regex",
        summary: "GoRP 统一核心标签规范与新旧兼容正则无损改造原则",
        body: "【Skill: tags-regex】\n\
1. GoRP 统一核心标签：<contents> 正文、<thinkings> 思考、<plans> 构思、<summarys> 总结、<status> 状态栏、<options> 选项；小众自定义标签保持原样。\n\
2. 改造已有卡/预设/世界书时只改有旧标签冲突或过宽触发词的条目，未改动条目原样保留。\n\
3. 正则适配采用新旧并存写法（如同时匹配旧标签与 <contents>），避免破坏原卡历史楼层显示。",
    },
    WorkbenchSkillDoc {
        name: "mvu-variables",
        summary: "变量与状态追踪规范：初始值定义、只记确凿变化与防脏写边界",
        body: "【Skill: mvu-variables】\n\
1. 变量职责与记录表互补：高频数值/开关/阶段标记走变量，结构化人物与事件台账走记录表，避免同一状态双处冲突。\n\
2. 初始化条目清晰给出字段类型、合理默认值与上下限范围；更新规则限定为仅在正文明确发生对应事件时改动，禁止凭空推测或跨轮漂移。\n\
3. 改造带 MVU 的卡时，严格保留原有变量键名与 JSONPatch/UpdateVariable 协议块，不随意重命名破坏脚本兼容。",
    },
    WorkbenchSkillDoc {
        name: "sheets-mechanics",
        summary: "记录表、六维基础属性、百分骰检定与 5-95 破格数值阶梯",
        body: "【Skill: sheets-mechanics】\n\
1. 基础属性统一采用六维结构（力量/敏捷/体质/智力/感知/魅力），取值 5-95：5-14 缺失、15-41 弱项、42-59 平均、60-77 精英、78-86 极限、87-95 破格，禁止泛滥高数值。\n\
2. 候选行动需区分无需检定的日常动作与需要检定的高风险动作，明确标出属性与难度（常规/困难/极难），由程序掷骰判定。\n\
3. 记录表填表坚持只记确凿事实、按需更新、已存在行只改不重插。",
    },
    WorkbenchSkillDoc {
        name: "status-ui",
        summary: "状态栏与轻量 HTML/CSS 视觉规范：主题自适应、移动端零溢出与去冗余",
        body: "【Skill: status-ui】\n\
1. 样式优先使用语义化中性色与宿主变量，避免硬编码刺眼纯色或发光特效，兼容浅色/深色主题。\n\
2. 移动端适配：容器 max-width: 100%、box-sizing: border-box，禁止固定超宽像素导致横向溢出，保持一屏紧凑。\n\
3. 保留核心状态字段与必要标签，去除无意义的装饰文案与多层卡片嵌套。",
    },
    WorkbenchSkillDoc {
        name: "memory-cot",
        summary: "长期记忆、纪要因果伏笔与构思（thinkings/plans）隔离边界",
        body: "【Skill: memory-cot】\n\
1. <thinkings> 与 <plans> 仅承载逻辑推演、在场角色动机与伏笔核对，不泄露到可见正文，不替代叙事描写。\n\
2. 纪要与长期记忆按时间顺序保留起因/经过/结果及未回收伏笔，不写空洞评价或未经证实的心理臆测。\n\
3. 严格维护角色知识边界：未在场或未获知情报的角色，不得在正文或构思中“读心”或凭空知晓隐秘信息。",
    },
    WorkbenchSkillDoc {
        name: "lossless-refactor",
        summary: "已有角色卡/预设/世界书的无损局部改造与原协议保护原则",
        body: "【Skill: lossless-refactor】\n\
1. 最小改动：仅输出确实存在标签冲突、触发词过宽或格式错误的条目，未改动条目一律不输出、不静默覆写。\n\
2. 保留小众扩展：EJS 模板、自定义前端面板、原有脚本钩子与角色口癖原样保留，不得为“规范化”粗暴删除。\n\
3. 每次改动在 reason 中写清改前问题与改后收益，便于人工逐条审核采纳。",
    },
    WorkbenchSkillDoc {
        name: "qa-acceptance",
        summary: "发布前自检清单：设定冲突、单字误触、抢话与标签闭合门控",
        body: "【Skill: qa-acceptance】\n\
1. 事实自洽：核对主卡、开场白与世界书之间是否存在时间线、称谓、立场或数值矛盾。\n\
2. 触发安全：检查所有非常驻条目是否存在空 keys 或 1 字泛化关键词，宽泛词是否已配 secondaryKeys。\n\
3. 首轮可玩：核对开场白是否具备具体画面与互动抓手、是否 0 抢话、核心尖括号标签是否完整闭合。",
    },
];

pub fn workbench_skill_catalog_prompt() -> String {
    let mut out = String::from(
        "【工作台按需 Skill】你可调用 read_skill(name) 按需读取以下专项规范，无需猜测；只在本次任务需要时调用：\n",
    );
    for s in WORKBENCH_SKILLS {
        out.push_str(&format!("- {}: {}\n", s.name, s.summary));
    }
    out
}

pub fn lookup_workbench_skill(name: &str) -> Option<&'static str> {
    let key = name.trim().to_lowercase();
    WORKBENCH_SKILLS
        .iter()
        .find(|s| s.name == key)
        .map(|s| s.body)
}

struct WorkbenchAgentDispatcher {
    web_runtime: crate::webtools::WebSearchRuntime,
    used_skills: std::sync::Mutex<Vec<String>>,
}

impl crate::agent::ToolDispatcher for WorkbenchAgentDispatcher {
    fn plugin_tool<'a>(
        &'a self,
        _plugin_id: &str,
        _tool_name: &str,
        _args: &Value,
        _chat_id: &str,
    ) -> std::pin::Pin<Box<dyn std::future::Future<Output = String> + Send + 'a>> {
        Box::pin(async { "工作台不支持插件工具".into() })
    }
    fn roll_dice(&self, _expression: &str) -> String {
        "工作台不支持掷骰".into()
    }
    fn list_book(&self, _args: &Value) -> String {
        "工作台不支持查书".into()
    }
    fn read_entries(&self, _args: &Value) -> String {
        "工作台不支持查书".into()
    }
    fn search_book(&self, _args: &Value) -> String {
        "工作台不支持查书".into()
    }
    fn read_variables(&self, _args: &Value) -> String {
        "工作台不支持查变量".into()
    }
    fn recall_history(&self, _args: &Value) -> String {
        "工作台不支持查历史".into()
    }
    fn web_search_runtime(&self) -> crate::webtools::WebSearchRuntime {
        self.web_runtime.clone()
    }
    fn read_skill(&self, args: &Value) -> String {
        let name = args
            .get("name")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim();
        if let Some(body) = lookup_workbench_skill(name) {
            if let Ok(mut list) = self.used_skills.lock() {
                if !list.iter().any(|s| s == name) {
                    list.push(name.to_owned());
                }
            }
            body.to_owned()
        } else {
            let names: Vec<&str> = WORKBENCH_SKILLS.iter().map(|s| s.name).collect();
            format!("未找到 Skill「{name}」，可用 Skill：{}", names.join(", "))
        }
    }
}

async fn call_workbench_agent(
    store: &Store,
    profile_id: &str,
    system: &str,
    user: &str,
    web_search: bool,
    max_tokens: i64,
) -> Result<(String, Vec<String>, bool), String> {
    let config = resolve_model_config(store, profile_id, max_tokens)?;
    let full_system = format!(
        "{system}\n\n{}{}",
        workbench_skill_catalog_prompt(),
        if web_search {
            "\n【联网工具已开放】如需核对原作、历史或百科细节，可直接调用 web_search / fetch_url 查证，不要凭空编造。"
        } else {
            ""
        }
    );
    let skill_names: Vec<&str> = WORKBENCH_SKILLS.iter().map(|s| s.name).collect();
    let mut tools = vec![crate::agent::AgentTool {
        spec: gorp_core::model::ToolSpec {
            name: "read_skill".into(),
            description: "按名称读取工作台内置专项 Skill 规范，按当前任务需要自主选择 1-3 个查阅。".into(),
            parameters: json!({
                "type": "object",
                "properties": {
                    "name": {
                        "type": "string",
                        "enum": skill_names,
                        "description": "要查阅的 Skill 名称"
                    }
                },
                "required": ["name"]
            }),
        },
        kind: crate::agent::ToolKind::ReadSkill,
        flags: gorp_core::toolbudget::ToolFlags::other(),
    }];
    if web_search {
        tools.push(crate::agent::AgentTool {
            spec: gorp_core::model::ToolSpec {
                name: "web_search".into(),
                description: "联网搜索原作设定、历史背景或百科资料。".into(),
                parameters: json!({
                    "type": "object",
                    "properties": { "query": { "type": "string", "description": "搜索关键词" } },
                    "required": ["query"]
                }),
            },
            kind: crate::agent::ToolKind::WebSearch,
            flags: gorp_core::toolbudget::ToolFlags::other(),
        });
        tools.push(crate::agent::AgentTool {
            spec: gorp_core::model::ToolSpec {
                name: "fetch_url".into(),
                description: "读取指定公开网页正文内容。".into(),
                parameters: json!({
                    "type": "object",
                    "properties": { "url": { "type": "string", "description": "网页 URL" } },
                    "required": ["url"]
                }),
            },
            kind: crate::agent::ToolKind::FetchUrl,
            flags: gorp_core::toolbudget::ToolFlags::other(),
        });
    }
    let dispatcher = WorkbenchAgentDispatcher {
        web_runtime: crate::webtools::WebSearchRuntime::load(store),
        used_skills: std::sync::Mutex::new(Vec::new()),
    };
    let messages = vec![
        gorp_core::model::PromptMessage::system(full_system),
        gorp_core::model::PromptMessage::user(user.to_owned()),
    ];
    let budget = gorp_core::toolbudget::ToolBudget::new(8, 0, None);
    let cancel = tokio_util::sync::CancellationToken::new();
    match crate::agent::run(
        &config,
        &messages,
        &tools,
        budget,
        cancel,
        &dispatcher,
        "workbench",
        |_| {},
    )
    .await
    {
        Ok(outcome) if !outcome.text.trim().is_empty() => {
            let skills = dispatcher
                .used_skills
                .lock()
                .map(|v| v.clone())
                .unwrap_or_default();
            let web_used = web_search && outcome.tool_calls > skills.len() as u64;
            Ok((outcome.text, skills, web_used))
        }
        _ => {
            // 不支持工具调用的模型优雅回退到单轮调用
            let fallback = call_model(store, profile_id, system, user, max_tokens).await?;
            Ok((fallback, Vec::new(), false))
        }
    }
}

pub fn parse_external_worldbook_entries(val: &Value) -> Vec<WorldEntry> {
    let Some(arr) = val.get("entries").and_then(Value::as_array) else {
        return Vec::new();
    };
    arr.iter()
        .enumerate()
        .filter_map(|(idx, item)| {
            let content = item
                .get("content")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .trim()
                .to_owned();
            if content.is_empty() {
                return None;
            }
            let comment = item
                .get("comment")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .trim()
                .to_owned();
            let constant = item.get("constant").and_then(Value::as_bool).unwrap_or(idx == 0);
            let keys = item
                .get("keys")
                .and_then(Value::as_array)
                .map(|list| {
                    list.iter()
                        .filter_map(Value::as_str)
                        .map(|s| s.trim().to_owned())
                        .filter(|s| !s.is_empty())
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default();
            let secondary_keys = item
                .get("secondaryKeys")
                .or_else(|| item.get("secondary_keys"))
                .and_then(Value::as_array)
                .map(|list| {
                    list.iter()
                        .filter_map(Value::as_str)
                        .map(|s| s.trim().to_owned())
                        .filter(|s| !s.is_empty())
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default();
            let position = item
                .get("position")
                .and_then(Value::as_str)
                .filter(|p| matches!(*p, "before_char" | "after_char" | "depth"))
                .unwrap_or("before_char")
                .to_owned();
            let insertion_order = item
                .get("insertionOrder")
                .or_else(|| item.get("insertion_order"))
                .and_then(Value::as_i64)
                .unwrap_or(100 + idx as i64 * 10);
            let selective = item
                .get("selective")
                .and_then(Value::as_bool)
                .unwrap_or(!secondary_keys.is_empty());
            Some(WorldEntry {
                id: Some(idx as i64 + 1),
                keys,
                secondary_keys,
                comment: if comment.is_empty() {
                    format!("条目 {}", idx + 1)
                } else {
                    comment
                },
                content,
                constant,
                selective: selective && !constant,
                enabled: true,
                position,
                insertion_order,
                raw: json!({}),
            })
        })
        .collect()
}

pub fn build_external_card_v2(fallback_name: &str, val: &Value, entries: &[WorldEntry]) -> Value {
    let pick_str = |key: &str| {
        val.get(key)
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim()
            .to_owned()
    };
    let card_name = {
        let n = pick_str("name");
        if n.is_empty() {
            fallback_name.trim().to_owned()
        } else {
            n
        }
    };
    let tags = val
        .get("tags")
        .and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .filter_map(Value::as_str)
                .map(|s| s.trim().to_owned())
                .filter(|s| !s.is_empty())
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();
    let book_entries = entries
        .iter()
        .map(entry_to_raw)
        .collect::<Vec<_>>();
    let character_book = if book_entries.is_empty() {
        Value::Null
    } else {
        json!({
            "name": format!("{card_name} 世界书"),
            "entries": book_entries,
        })
    };
    json!({
        "spec": "chara_card_v2",
        "spec_version": "2.0",
        "data": {
            "name": card_name,
            "description": pick_str("description"),
            "personality": pick_str("personality"),
            "scenario": pick_str("scenario"),
            "first_mes": pick_str("first_mes"),
            "mes_example": pick_str("mes_example"),
            "creator_notes": pick_str("analysis"),
            "system_prompt": pick_str("system_prompt"),
            "post_history_instructions": "",
            "alternate_greetings": [],
            "tags": tags,
            "creator": "GoRP 工作台",
            "character_version": "1.0",
            "character_book": character_book,
            "extensions": {}
        }
    })
}

#[tauri::command]
pub async fn workbench_create_from_source(
    kind: String,
    name: String,
    source_text: String,
    profile_id: String,
    request: Option<String>,
    web_search: Option<bool>,
    state: State<'_, AppState>,
) -> Result<WorkbenchExternalDraft, String> {
    create_from_source_inner(
        &state.store,
        &kind,
        &name,
        &source_text,
        &profile_id,
        request.as_deref(),
        web_search.unwrap_or(false),
    )
    .await
}

pub async fn create_from_source_inner(
    store: &Store,
    kind: &str,
    name: &str,
    source_text: &str,
    profile_id: &str,
    request: Option<&str>,
    web_search: bool,
) -> Result<WorkbenchExternalDraft, String> {
    let trimmed_name = name.trim();
    if trimmed_name.is_empty() {
        return Err("请填写要创建的名称".into());
    }
    let trimmed_source = source_text.trim();
    if trimmed_source.is_empty() && request.unwrap_or_default().trim().is_empty() {
        return Err("请粘贴外部素材、导入文件，或在额外要求中说明主题".into());
    }
    let extra_block = request
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| format!("\n\n【补充要求】\n{s}"))
        .unwrap_or_default();
    let source_block = truncate_chars_with_note(&strip_base64_data_uris(trimmed_source), 14000);

    let is_card = kind == "card";
    let prompt = if is_card {
        format!(
            "请依据以下素材构建一张 GoRP 角色卡「{trimmed_name}」。\n\
            动手前请先按需调用 read_skill 查阅 card-design 与 opening-craft 规范（如需联网查证原作或背景也可自主调用 web_search）。\n\n\
            【输入素材】\n{source_block}{extra_block}\n\n\
            最终只输出单个合法 JSON：\n\
            {{\"analysis\":\"目标：...\\n红线：...\\n验收：...\",\"name\":\"{trimmed_name}\",\"description\":\"角色设定与外貌背景\",\"personality\":\"性格、行为准则与说话风格\",\"scenario\":\"开局舞台与当前冲突\",\"first_mes\":\"可立即开玩的沉浸式开场白\",\"mes_example\":\"\",\"system_prompt\":\"\",\"tags\":[\"标签1\",\"标签2\"],\"entries\":[{{\"comment\":\"世界观总览\",\"constant\":true,\"selective\":false,\"keys\":[],\"secondaryKeys\":[],\"content\":\"条目正文\",\"position\":\"before_char\",\"insertionOrder\":100}}]}}"
        )
    } else {
        format!(
            "请依据以下素材构建一套 GoRP 分层世界书「{trimmed_name}」。\n\
            动手前请先按需调用 read_skill 查阅 worldbook-design 规范（如需联网查证原作或背景也可自主调用 web_search）。\n\n\
            【输入素材】\n{source_block}{extra_block}\n\n\
            最终只输出单个合法 JSON：\n\
            {{\"analysis\":\"目标：...\\n红线：...\\n验收：...\",\"entries\":[{{\"comment\":\"总览\",\"constant\":true,\"selective\":false,\"keys\":[],\"secondaryKeys\":[],\"content\":\"完整条目内容\",\"position\":\"before_char\",\"insertionOrder\":100}},{{\"comment\":\"关键实体\",\"constant\":false,\"selective\":true,\"keys\":[\"主词1\"],\"secondaryKeys\":[\"次词1\"],\"content\":\"完整条目内容\",\"position\":\"before_char\",\"insertionOrder\":110}}]}}"
        )
    };

    let mut val = Value::Null;
    let mut used_skills: Vec<String> = Vec::new();
    let mut web_used = false;
    for attempt in 0..2 {
        let req_prompt = if attempt == 0 {
            prompt.clone()
        } else {
            format!("{prompt}\n\n【注意】上一次输出 JSON 无法解析，请只输出一个完整的合法 JSON 对象，不要包含多余解释。")
        };
        let (reply, skills, used_web_now) =
            call_workbench_agent(store, profile_id, BENCH, &req_prompt, web_search, 6144).await?;
        for s in skills {
            if !used_skills.contains(&s) {
                used_skills.push(s);
            }
        }
        web_used |= used_web_now;
        let parsed = parse_json_reply(&reply);
        if parsed.get("text").is_none() && parsed.is_object() {
            val = parsed;
            break;
        }
    }
    if !val.is_object() {
        return Err("工作台生成的 JSON 无法解析，请重试或精简输入素材".into());
    }
    let analysis = val
        .get("analysis")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .trim()
        .to_owned();
    let entries = parse_external_worldbook_entries(&val);
    if !is_card && entries.is_empty() {
        return Err("未能从模型回复中解析出有效世界书条目，请重试".into());
    }
    let card_raw = if is_card {
        Some(build_external_card_v2(trimmed_name, &val, &entries))
    } else {
        None
    };
    Ok(WorkbenchExternalDraft {
        kind: if is_card { "card".into() } else { "worldbook".into() },
        name: trimmed_name.to_owned(),
        analysis,
        web_used,
        used_skills,
        entries,
        card_raw,
    })
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorkbenchTrialCheck {
    pub id: String,
    pub label: String,
    pub pass: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorkbenchTrialResult {
    pub reply: String,
    pub checks: Vec<WorkbenchTrialCheck>,
    pub elapsed_ms: u64,
}

pub fn evaluate_trial_reply(reply: &str) -> Vec<WorkbenchTrialCheck> {
    let trimmed = reply.trim();
    let char_count = trimmed.chars().count();
    let non_empty = char_count >= 40;

    let hijack_markers = ["你说", "你回答", "你点头", "你摇头", "你转身", "你接过", "你笑了笑", "你开口"];
    let no_hijack = !hijack_markers.iter().any(|m| trimmed.contains(m));

    let tag_pairs = [
        ("<contents>", "</contents>"),
        ("<thinkings>", "</thinkings>"),
        ("<status>", "</status>"),
        ("<options>", "</options>"),
    ];
    let tags_balanced = tag_pairs
        .iter()
        .all(|(open, close)| trimmed.contains(open) == trimmed.contains(close));

    let old_tags = leftover_old_tags(trimmed);

    vec![
        WorkbenchTrialCheck {
            id: "reply_length".into(),
            label: if non_empty {
                format!("正文有效（{char_count} 字）")
            } else {
                format!("正文过短（{char_count} 字）")
            },
            pass: non_empty,
        },
        WorkbenchTrialCheck {
            id: "no_hijack".into(),
            label: if no_hijack {
                "未替玩家抢话".into()
            } else {
                "疑似替玩家抢话".into()
            },
            pass: no_hijack,
        },
        WorkbenchTrialCheck {
            id: "tags_balanced".into(),
            label: if tags_balanced && old_tags.is_empty() {
                "标签闭合且无旧标签残留".into()
            } else if !tags_balanced {
                "存在未闭合标签".into()
            } else {
                format!("残留旧标签：{}", old_tags.join("/"))
            },
            pass: tags_balanced && old_tags.is_empty(),
        },
    ]
}

#[tauri::command]
pub async fn workbench_trial_run(
    profile_id: String,
    card_id: Option<String>,
    card_raw: Option<Value>,
    user_input: Option<String>,
    state: State<'_, AppState>,
) -> Result<WorkbenchTrialResult, String> {
    trial_run_inner(
        &state.store,
        &profile_id,
        card_id.as_deref(),
        card_raw.as_ref(),
        user_input.as_deref(),
    )
    .await
}

pub async fn trial_run_inner(
    store: &Store,
    profile_id: &str,
    card_id: Option<&str>,
    card_raw: Option<&Value>,
    user_input: Option<&str>,
) -> Result<WorkbenchTrialResult, String> {
    let (name, desc, personality, scenario, first_mes) = if let Some(raw) = card_raw {
        let data = raw.get("data").unwrap_or(raw);
        let pick = |k: &str| data.get(k).and_then(Value::as_str).unwrap_or_default().trim().to_owned();
        (pick("name"), pick("description"), pick("personality"), pick("scenario"), pick("first_mes"))
    } else if let Some(cid) = card_id.filter(|s| !s.trim().is_empty()) {
        let card = store.read_card(cid).map_err(|e| e.to_string())?;
        (
            card.name.clone(),
            card.description.clone(),
            card.personality.clone(),
            card.scenario.clone(),
            card.first_mes.clone(),
        )
    } else {
        return Err("请先选择角色卡或先生成角色卡预览".into());
    };

    let turn_input = user_input
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("（沉默片刻，打量着眼前的人与周围环境，开口试探性地回应。）");

    let system = format!(
        "你正在扮演角色「{name}」进行 1 轮开局试跑验收。严格保持角色设定与口癖，绝不替玩家（{{{{user}}}}）写动作、心理或台词。\n\
        【角色设定】\n{}\n【性格与语言风格】\n{}\n【当前舞台】\n{}",
        truncate_chars_with_note(&desc, 1600),
        truncate_chars_with_note(&personality, 800),
        truncate_chars_with_note(&scenario, 800),
    );
    let user_prompt = format!(
        "【开场白】\n{}\n\n【玩家首轮回应】\n{turn_input}\n\n请直接输出角色的自然承接回复（180-360字），保持沉浸感并留出后续互动空间。",
        truncate_chars_with_note(&first_mes, 1200)
    );
    let started = std::time::Instant::now();
    let reply = call_model(store, profile_id, &system, &user_prompt, 1200).await?;
    let elapsed_ms = started.elapsed().as_millis() as u64;
    let checks = evaluate_trial_reply(&reply);
    Ok(WorkbenchTrialResult {
        reply: reply.trim().to_owned(),
        checks,
        elapsed_ms,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preset_profile_overlays_non_destructively_and_respects_enabled_toggle() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(dir.path()).unwrap();
        let raw_preset = json!({
            "prompts": [
                { "identifier": "main", "name": "主规则", "enabled": true, "content": "正文包在 <game> 里" },
                { "identifier": "dup_cot", "name": "冗余思考", "enabled": true, "content": "输出 <thinking>" }
            ],
            "extensions": {
                "regex_scripts": [
                    { "scriptName": "正文美化", "findRegex": "/<game>([\\s\\S]*?)<\\/game>/g", "replaceString": "$1", "placement": [2] }
                ]
            }
        });
        let mut prof = PresetProfile::empty("Reborn");
        prof.prompt_edits = json!([
            { "identifier": "main", "action": "edit", "content": "正文包在 <contents> 里" },
            { "identifier": "dup_cot", "action": "disable" }
        ]);
        prof.regex_edits = json!([
            { "index": 0, "action": "edit", "findRegex": "/<(?:contents|game)>([\\s\\S]*?)<\\/(?:contents|game)>/g" }
        ]);
        save_preset_profile(&store, prof.clone()).unwrap();

        let applied = apply_preset_profile(&store, "Reborn", raw_preset.clone());
        assert_eq!(applied["prompts"][0]["content"], "正文包在 <contents> 里");
        assert_eq!(applied["prompts"][1]["enabled"], false);
        assert!(applied["extensions"]["regex_scripts"][0]["findRegex"]
            .as_str()
            .unwrap()
            .contains("contents|game"));

        prof.enabled = false;
        save_preset_profile(&store, prof).unwrap();
        let disabled = apply_preset_profile(&store, "Reborn", raw_preset.clone());
        assert_eq!(disabled["prompts"][0]["content"], "正文包在 <game> 里");
        assert_eq!(disabled["prompts"][1]["enabled"], true);
    }

    #[tokio::test]
    #[ignore = "live API e2e test for create_from_source worldbook + card"]
    async fn live_api_workbench_create_worldbook_and_card() {
        let appdata = std::env::var("APPDATA").expect("APPDATA missing");
        let live_dir = std::path::PathBuf::from(appdata).join("dev.gorp.desktop");
        let live_store = Store::open(live_dir).expect("open live store");
        let profiles = live_store.profiles().expect("list profiles");
        let prof = profiles.first().expect("no configured model profile in dev.gorp.desktop");
        println!("=== Using live profile: {} ({}) ===", prof.name, prof.model);

        // 1. Live Worldbook creation + real web_search=true
        let wb_source = "架空蒸汽港城「潮汐港」：城市建在巨型潮汐闸门之上，每六小时涨落一次。\
            两大势力：掌控水闸与钟表能源的「镀铜商会」，以及在退潮泥滩打捞旧纪元遗物的「拾潮人行会」。\
            城中流传着关于「零号钟楼」停摆后会引发黑潮的禁忌。";
        let wb = create_from_source_inner(
            &live_store,
            "worldbook",
            "潮汐港世界书",
            wb_source,
            &prof.id,
            None,
            true,
        )
        .await
        .expect("live worldbook creation failed");

        println!("\n--- [LIVE WORLDBOOK] web_used={} used_skills={:?} entries={} ---", wb.web_used, wb.used_skills, wb.entries.len());
        println!("ANALYSIS:\n{}", wb.analysis);
        let constant_count = wb.entries.iter().filter(|e| e.constant).count();
        let selective_count = wb.entries.iter().filter(|e| e.selective && !e.secondary_keys.is_empty()).count();
        let single_char_keys: Vec<String> = wb.entries.iter()
            .filter(|e| !e.constant)
            .flat_map(|e| e.keys.iter().filter(|k| k.chars().count() == 1).cloned())
            .collect();
        for (i, e) in wb.entries.iter().enumerate() {
            println!(
                "  #{i} [{}] const={} sel={} keys={:?} sec={:?} pos={} len={}",
                e.comment, e.constant, e.selective, e.keys, e.secondary_keys, e.position, e.content.chars().count()
            );
        }
        println!("AUDIT: constant={constant_count}, selective={selective_count}, single_char_keys={single_char_keys:?}");
        assert!(wb.entries.len() >= 3, "expected >=3 entries");
        assert!(constant_count >= 1, "expected >=1 constant entry");
        assert!(single_char_keys.is_empty(), "single-char keys found: {single_char_keys:?}");

        // 2. Live Card creation + verify importable into an isolated temp Store
        let card_source = "角色：沈砚，潮汐港的旧钟表修复师，左眼戴着带刻度的黄铜单镜，习惯在思考时用指节轻敲表壳三下。\
            性格表面冷淡毒舌、实则重诺护短，绝不替镀铜商会修造武器。\
            开局场景：黑潮前夜的大雨里，他在漏水的修表铺门后听见有人急促敲门，怀里抱着一只正在倒走的古铜怀表。";
        let card_draft = create_from_source_inner(
            &live_store,
            "card",
            "沈砚",
            card_source,
            &prof.id,
            None,
            false,
        )
        .await
        .expect("live card creation failed");

        println!("\n--- [LIVE CARD] used_skills={:?} entries={} ---", card_draft.used_skills, card_draft.entries.len());
        println!("ANALYSIS:\n{}", card_draft.analysis);
        let raw = card_draft.card_raw.expect("card_raw missing");
        let first_mes = raw["data"]["first_mes"].as_str().unwrap_or_default();
        println!("FIRST_MES ({} chars):\n{}", first_mes.chars().count(), first_mes);
        assert!(!raw["data"]["description"].as_str().unwrap_or_default().is_empty());
        assert!(!raw["data"]["personality"].as_str().unwrap_or_default().is_empty());
        assert!(!raw["data"]["scenario"].as_str().unwrap_or_default().is_empty());
        assert!(first_mes.chars().count() >= 80, "first_mes too short");

        // Verify the generated Chara Card V2 imports cleanly into a fresh temp Store
        let tmp = tempfile::tempdir().unwrap();
        let tmp_store = Store::open(tmp.path()).unwrap();
        let imported = tmp_store.import_card(raw.clone()).expect("import generated card v2 failed");
        println!("IMPORTED CARD OK: id={} name={}", imported.id, imported.name);
        assert_eq!(imported.name, "沈砚");

        // 3. Live 1-turn trial run on the generated card draft
        let trial = trial_run_inner(
            &live_store,
            &prof.id,
            None,
            Some(&raw),
            Some("我把怀表放在柜台上，问他这只表为什么会倒着走。"),
        )
        .await
        .expect("live trial run failed");
        println!("\n--- [LIVE TRIAL RUN] elapsed={}ms checks={:?} ---", trial.elapsed_ms, trial.checks);
        println!("TRIAL REPLY:\n{}", trial.reply);
        assert!(trial.checks.iter().all(|c| c.pass), "trial checks failed: {:?}", trial.checks);
    }

    #[test]
    fn workbench_skill_router_has_ten_unique_skills() {
        assert_eq!(WORKBENCH_SKILLS.len(), 10);
        let mut names = std::collections::HashSet::new();
        let catalog = workbench_skill_catalog_prompt();
        for skill in WORKBENCH_SKILLS {
            assert!(names.insert(skill.name), "duplicate skill: {}", skill.name);
            assert!(catalog.contains(skill.name));
            assert!(lookup_workbench_skill(skill.name).is_some());
        }
        assert!(lookup_workbench_skill("nonexistent").is_none());
    }

    #[test]
    fn evaluate_trial_reply_checks_length_hijack_and_tags() {
        let good = evaluate_trial_reply(
            "<contents>雨声拍打着铜制招牌，他将怀表推到灯光下，抬眼看着门外，指节在桌面轻敲三下，静静等待着来人的回答。</contents>",
        );
        assert!(good.iter().all(|c| c.pass));

        let bad = evaluate_trial_reply("你点头答应并接过怀表。");
        assert!(!bad.iter().find(|c| c.id == "reply_length").unwrap().pass);
        assert!(!bad.iter().find(|c| c.id == "no_hijack").unwrap().pass);
    }

    #[test]
    fn external_source_helpers_extract_query_and_build_worldbook_and_card() {
        let q = extract_search_query(
            "三国世界观",
            "将外部素材整理为世界书\n【允许联网检索】...\n东汉末年赤壁之战群雄割据",
        );
        assert!(q.contains("三国世界观"));
        assert!(q.contains("赤壁之战"));
        assert!(!q.contains("允许联网检索"));

        let parsed = json!({
            "analysis": "已拆出总览与人物条目",
            "name": "陆沉",
            "description": "雨夜旧城侦探",
            "personality": "冷静克制",
            "scenario": "雾都茶馆",
            "first_mes": "雨点敲打着铜制招牌。",
            "tags": ["OC", "悬疑"],
            "entries": [
                { "comment": "世界观总览", "constant": true, "keys": [], "content": "旧城常年多雨" },
                { "comment": "赤壁人物", "constant": false, "keys": ["周瑜", "赤壁"], "content": "东吴水师都督" }
            ]
        });
        let entries = parse_external_worldbook_entries(&parsed);
        assert_eq!(entries.len(), 2);
        assert!(entries[0].constant);
        assert!(!entries[1].constant);
        assert_eq!(entries[1].keys, vec!["周瑜", "赤壁"]);

        let v2 = build_external_card_v2("备用名", &parsed, &entries);
        assert_eq!(v2["spec"], "chara_card_v2");
        assert_eq!(v2["data"]["name"], "陆沉");
        assert_eq!(v2["data"]["character_book"]["entries"].as_array().unwrap().len(), 2);
    }

    #[test]
    fn worldbook_profile_overlays_non_destructively_and_respects_enabled_toggle() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(dir.path()).unwrap();
        let entries = vec![WorldEntry {
            id: Some(1),
            keys: vec!["学院".into()],
            secondary_keys: vec![],
            comment: "格式规则".into(),
            content: "输出使用 <game> 包裹正文".into(),
            constant: true,
            selective: false,
            enabled: true,
            position: "before_char".into(),
            insertion_order: 100,
            raw: json!({}),
        }];
        let mut prof = WorldbookProfile::empty("通用规则书");
        prof.book_edits = json!([
            { "index": 0, "action": "edit", "content": "输出使用 <contents> 包裹正文" }
        ]);
        save_worldbook_profile(&store, prof.clone()).unwrap();

        let applied = apply_worldbook_profile(&store, "通用规则书", entries.clone());
        assert_eq!(applied[0].content, "输出使用 <contents> 包裹正文");

        prof.enabled = false;
        save_worldbook_profile(&store, prof).unwrap();
        let disabled = apply_worldbook_profile(&store, "通用规则书", entries);
        assert_eq!(disabled[0].content, "输出使用 <game> 包裹正文");
    }

    #[tokio::test]
    #[ignore = "live DeepSeek end-to-end 3-way workbench (Preset + Worldbook + Card) assembly test"]
    async fn live_three_way_workbench_assembly_with_deepseek() {
        use std::collections::HashMap;
        use std::time::Instant;

        let Ok(url) = std::env::var("GORP_LIVE_TEST_URL") else {
            println!("SKIP: GORP_LIVE_TEST_URL not set");
            return;
        };
        let Ok(model) = std::env::var("GORP_LIVE_TEST_MODEL") else {
            println!("SKIP: GORP_LIVE_TEST_MODEL not set");
            return;
        };
        let api_key = std::env::var("GORP_LIVE_TEST_KEY").unwrap_or_default();
        if api_key.trim().is_empty() {
            println!("SKIP: GORP_LIVE_TEST_KEY not set");
            return;
        }

        let fixture_dir =
            std::path::PathBuf::from(r"C:\Users\Laptop\Desktop\AI\GORP\测试内容（卡，预设等）");
        let temp_root =
            std::env::temp_dir().join(format!("gorp-3way-wb-{}", uuid::Uuid::new_v4()));
        let store = Store::open(temp_root.clone()).expect("open temp store");

        let model_profile = gorp_core::ModelProfile {
            id: "live-ds".into(),
            name: "DeepSeek".into(),
            kind: "openai".into(),
            endpoint: url.clone(),
            model: model.clone(),
            temperature: 0.7,
            max_tokens: 8192,
            updated_at: now(),
            service_id: "live-svc".into(),
            service_name: "DeepSeek".into(),
            size: String::new(),
            style: String::new(),
            voice: String::new(),
            reasoning: None,
            context_size: 131072,
        };
        store.save_profile(&model_profile).expect("save profile");

        // 1) 导入真实预设 Reborn2.3.json 并单独过【预设工作台】
        let preset_name = "Reborn2.3.json";
        let preset_raw_text =
            std::fs::read_to_string(fixture_dir.join(preset_name)).expect("read preset");
        let preset_raw_val: Value =
            serde_json::from_str(&preset_raw_text).expect("parse preset json");
        let (_, _, old_preset_tags) = inspect_preset_raw(&preset_raw_val);
        store
            .doc_put(PRESET_KIND, preset_name, preset_name, &preset_raw_text)
            .expect("store preset");
        store
            .set_setting("active_preset", Some(preset_name))
            .expect("set active_preset");

        let t0 = Instant::now();
        let preset_wb = run_preset_workbench_inner(&store, preset_name, &model_profile.id, None)
            .await
            .expect("preset workbench");
        println!(
            "[1/3 PRESET WORKBENCH] {:.1}s | old_tags: {:?} -> {:?} | prompt_edits={} | regex_edits={} | review={}/{}",
            t0.elapsed().as_secs_f64(),
            old_preset_tags,
            preset_wb.old_tags,
            preset_wb.profile.prompt_edits.as_array().map(Vec::len).unwrap_or(0),
            preset_wb.profile.regex_edits.as_array().map(Vec::len).unwrap_or(0),
            preset_wb.profile.review.iter().filter(|r| r.pass).count(),
            preset_wb.profile.review.len(),
        );

        // 2) 创建独立世界书（含旧标签规则）并单独过【世界书工作台】
        let book_name = "校园怪谈扩展设定";
        let raw_entries = vec![
            json!({
                "id": 1,
                "keys": ["旧校舍", "怪谈社"],
                "comment": "旧校舍传闻与输出格式",
                "content": "宁琦二中旧校舍三楼黄昏后会响起老旧座钟的滴答声。输出正文时必须包在 <game> 标签中，思考写在 <thinking> 里。",
                "constant": true,
                "enabled": true,
                "position": "before_char",
                "insertion_order": 100
            }),
            json!({
                "id": 2,
                "keys": ["青行灯", "白物语"],
                "comment": "青行灯器物设定",
                "content": "活动室角落那盏铜制青行灯在点亮时会散发微弱的冷青色光晕，灯油带着淡淡的松烟味。",
                "constant": false,
                "enabled": true,
                "position": "after_char",
                "insertion_order": 110
            }),
        ];
        store
            .worldbook_write(book_name, &raw_entries)
            .expect("write worldbook");
        let t1 = Instant::now();
        let book_wb = run_book_workbench_inner(&store, book_name, &model_profile.id, None)
            .await
            .expect("book workbench");
        println!(
            "[2/3 WORLDBOOK WORKBENCH] {:.1}s | old_tags_after={:?} | book_edits={} | review={}/{}",
            t1.elapsed().as_secs_f64(),
            book_wb.old_tags,
            book_wb.profile.book_edits.as_array().map(Vec::len).unwrap_or(0),
            book_wb.profile.review.iter().filter(|r| r.pass).count(),
            book_wb.profile.review.len(),
        );

        // 3) 导入真实卡【怪谈社】并单独过【角色卡工作台】（与预设解耦）
        let card_bytes =
            std::fs::read(fixture_dir.join("微信图片_20261104084728_180_7.png")).expect("read 怪谈社");
        let raw_card = gorp_core::card_file::decode_card_bytes(&card_bytes).expect("decode card");
        let imported = store.import_card(raw_card).expect("import card");
        let t2 = Instant::now();
        let card_wb = crate::workbench::workbench_init_inner(
            &store,
            &imported.id,
            &model_profile.id,
            None,
            true,
        )
        .await
        .expect("card workbench");
        println!(
            "[3/3 CARD WORKBENCH (怪谈社)] {:.1}s | degraded={:?} | write_has_<contents>={} | sheets={} | book_edits={} | regex_edits={} | openings={}",
            t2.elapsed().as_secs_f64(),
            card_wb.degraded,
            card_wb.profile.guidance.write.contains("<contents>"),
            card_wb.profile.sheets.as_ref().map(Vec::len).unwrap_or(0),
            card_wb.profile.book.as_array().map(Vec::len).unwrap_or(0),
            card_wb.profile.regex.as_array().map(Vec::len).unwrap_or(0),
            card_wb.profile.openings.len(),
        );

        // 4) 组装三者（绑定独立世界书 + 启用预设 + 改造后角色卡）并用 DeepSeek 实测 2 轮对话
        store
            .worldbook_set_binding(
                &imported.id,
                &gorp_core::worldbooks::Binding {
                    primary: None,
                    additional: vec![book_name.to_owned()],
                },
            )
            .expect("bind worldbook");

        let eff_preset = crate::features::active_preset(&store)
            .expect("active_preset")
            .expect("preset present");
        let raw_loaded = store.read_card(&imported.id).expect("read_card");
        let eff_card = crate::workbench::apply_profile_to_card(&store, &imported.id, raw_loaded);
        let merged_wb_has_lore = eff_card
            .book
            .as_ref()
            .map(|b| b.entries.iter().any(|e| e.comment.contains("青行灯")))
            .unwrap_or(false);
        println!(
            "[ASSEMBLY] card_wb_entries={} (merged_standalone_lore={}) | preset={}",
            eff_card.book.as_ref().map(|b| b.entries.len()).unwrap_or(0),
            merged_wb_has_lore,
            eff_preset.name,
        );

        let chat = store.create_chat(&imported.id, None).expect("create_chat");
        let chat_cfg = gorp_core::ModelConfig {
            kind: "openai".into(),
            endpoint: url,
            model,
            api_key,
            temperature: 0.7,
            max_tokens: 4096,
            reasoning: None,
            context_size: 131072,
        };
        let mut combined_rx = gorp_core::regex_scripts::from_extensions(Some(&eff_card.extensions));
        if let Some(preset_rx) = eff_preset
            .raw
            .get("extensions")
            .and_then(|e| e.get("regex_scripts"))
            .and_then(Value::as_array)
        {
            combined_rx.extend(gorp_core::regex_scripts::from_extensions(Some(&json!({
                "regex_scripts": preset_rx
            }))));
        }

        let turns = [
            "我推开旧校舍三楼怪谈社活动室的门，向白川绮罗香打招呼，问她角落那盏铜制青行灯今天要点亮吗。",
            "我在旧沙发上坐下，答应参加今天的白物语仪式，让她先讲第一个怪谈。",
        ];
        for (i, user_msg) in turns.iter().enumerate() {
            store.append_user(&chat.id, user_msg).expect("append_user");
            let history = store.all_messages(&chat.id).expect("history");
            let mut built = gorp_core::preset::build_prompt(
                &eff_card,
                &history,
                &gorp_core::preset::BuildOptions {
                    user_name: "新社员".into(),
                    extra_macros: HashMap::new(),
                    ..Default::default()
                },
                Some(&eff_preset),
            );
            if !card_wb.profile.guidance.write.trim().is_empty() {
                built
                    .messages
                    .push(gorp_core::PromptMessage::system(format!(
                        "【正文阶段要求】\n{}",
                        card_wb.profile.guidance.write
                    )));
            }
            let t_turn = Instant::now();
            let raw_reply = gorp_core::llm::stream_model(
                &chat_cfg,
                &built.messages,
                tokio_util::sync::CancellationToken::new(),
                |_| {},
            )
            .await
            .expect("deepseek turn");
            let stripped =
                gorp_core::sheets::strip_table_edits(&gorp_core::mvu::strip(&raw_reply));
            let rendered = gorp_core::regex_scripts::apply(&stripped, &combined_rx, 2, 0, false);
            let has_contents = stripped.contains("<contents>");
            let has_thinkings = raw_reply.contains("<thinkings>");
            let has_old_game = stripped.contains("<game>") || stripped.contains("<game_content>");
            let has_html = rendered.contains("<div") || rendered.contains("<style");
            let preview: String = stripped
                .chars()
                .map(|c| if c == '\n' || c == '\r' { ' ' } else { c })
                .take(160)
                .collect();
            println!(
                "  [TURN {}] ({:.1}s) raw={}字 | <contents>={} | <thinkings>={} | old_<game>={} | combined_rx={}字(html={})",
                i + 1,
                t_turn.elapsed().as_secs_f64(),
                raw_reply.chars().count(),
                has_contents,
                has_thinkings,
                has_old_game,
                rendered.chars().count(),
                has_html,
            );
            println!("    PREVIEW: {preview}");
            store
                .commit_assistant(&chat.id, &stripped, None)
                .expect("commit_assistant");
        }

        drop(store);
        let _ = std::fs::remove_dir_all(temp_root);
    }
}
