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
    strip_base64_data_uris, truncate_chars_with_note, ReviewItem, BENCH,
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
    state: State<'_, AppState>,
) -> Result<PresetWorkbenchState, String> {
    let text = state
        .store
        .doc_get(PRESET_KIND, &name)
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
        .as_deref()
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

    let reply = call_model(&state.store, &profile_id, BENCH, &prompt, 3200).await?;
    let val = parse_json_reply(&reply);
    let mut profile = load_preset_profile(&state.store, &name)?;
    profile.enabled = true;
    profile.model = profile_id;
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
    let saved = save_preset_profile(&state.store, profile)?;
    let effective = apply_preset_profile(&state.store, &name, raw);
    let mut verified = saved;
    verified.review = evaluate_preset_profile(&effective, &verified);
    let final_saved = save_preset_profile(&state.store, verified)?;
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
    state: State<'_, AppState>,
) -> Result<WorldbookWorkbenchState, String> {
    let raw = state
        .store
        .worldbook_read(&name)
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
        .as_deref()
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

    let reply = call_model(&state.store, &profile_id, BENCH, &prompt, 3200).await?;
    let val = parse_json_reply(&reply);
    let mut profile = load_worldbook_profile(&state.store, &name)?;
    profile.enabled = true;
    profile.model = profile_id;
    if let Some(a) = val.get("analysis").and_then(Value::as_str) {
        if !a.trim().is_empty() {
            profile.analysis = a.trim().to_owned();
        }
    }
    if let Some(be) = val.get("bookEdits").filter(|v| v.is_array()) {
        profile.book_edits = be.clone();
    }
    let saved = save_worldbook_profile(&state.store, profile)?;
    let effective = apply_worldbook_profile(&state.store, &name, entries);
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
    let final_saved = save_worldbook_profile(&state.store, verified)?;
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
}
