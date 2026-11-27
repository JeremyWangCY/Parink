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

const PRESET_SETTING_MACROS: [&str; 5] = [
    "gorp_person",
    "gorp_words",
    "gorp_hijack",
    "gorp_paraphrase",
    "gorp_style",
];

fn normalize_preset_setting_macros(content: &str) -> String {
    let mut result = String::with_capacity(content.len());
    let mut rest = content;
    while let Some(index) = rest.find('{') {
        let (prefix, tail) = rest.split_at(index);
        result.push_str(prefix);
        let braces = tail.bytes().take_while(|&b| b == b'{').count();
        let candidate = &tail[braces..];
        if braces == 1 {
            if let Some(name) = PRESET_SETTING_MACROS.iter().find(|name| {
                candidate
                    .strip_prefix(**name)
                    .is_some_and(|end| end.starts_with('}') && !end.starts_with("}}"))
            }) {
                result.push_str("{{");
                result.push_str(name);
                result.push_str("}}");
                rest = &candidate[name.len() + 1..];
                continue;
            }
        }
        result.push_str(&tail[..braces]);
        rest = candidate;
    }
    result.push_str(rest);
    result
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
pub fn apply_preset_profile(store: &Store, name: &str, raw: Value) -> Value {
    match load_preset_profile(store, name) {
        Ok(profile) => overlay_preset_profile(raw, &profile),
        Err(_) => raw,
    }
}

fn overlay_preset_profile(mut raw: Value, profile: &PresetProfile) -> Value {
    if !profile.enabled {
        return raw;
    }
    let mut order_toggles: Vec<(String, bool)> = Vec::new();
    if let (Some(edits), Some(prompts)) = (
        profile.prompt_edits.as_array().filter(|a| !a.is_empty()),
        raw.get_mut("prompts").and_then(Value::as_array_mut),
    ) {
        for edit in edits {
            let id = edit
                .get("identifier")
                .and_then(Value::as_str)
                .unwrap_or_default();
            let action = edit.get("action").and_then(Value::as_str).unwrap_or("keep");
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
                        order_toggles.push((id.to_owned(), false));
                    } else if action == "edit" {
                        if let Some(content) = edit.get("content").and_then(Value::as_str) {
                            obj.insert(
                                "content".into(),
                                Value::String(normalize_preset_setting_macros(content)),
                            );
                        }
                        if let Some(en) = edit.get("enabled").and_then(Value::as_bool) {
                            obj.insert("enabled".into(), Value::Bool(en));
                            order_toggles.push((id.to_owned(), en));
                        }
                    }
                }
            }
        }
    }
    // 同步更新 SillyTavern prompt_order 中的 enabled（Preset::parse 以 prompt_order 优先，否则 disable 会失效）
    if !order_toggles.is_empty() {
        if let Some(groups) = raw.get_mut("prompt_order").and_then(Value::as_array_mut) {
            for group in groups {
                if let Some(order) = group.get_mut("order").and_then(Value::as_array_mut) {
                    for entry in order {
                        let eid = entry
                            .get("identifier")
                            .and_then(Value::as_str)
                            .unwrap_or_default();
                        if let Some((_, en)) = order_toggles.iter().rfind(|(id, _)| id == eid) {
                            if let Some(obj) = entry.as_object_mut() {
                                obj.insert("enabled".into(), Value::Bool(*en));
                            }
                        }
                    }
                }
            }
        }
    }
    if profile
        .regex_edits
        .as_array()
        .is_some_and(|a| !a.is_empty())
    {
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
    let joined = gorp_core::preset::Preset::parse("workbench review", raw.clone())
        .map(|preset| {
            preset
                .enabled()
                .into_iter()
                .filter(|item| !item.marker)
                .map(|item| item.content.as_str())
                .collect::<Vec<_>>()
                .join("\n")
        })
        .unwrap_or_default();
    (prompts.len(), regexes, leftover_old_tags(&joined))
}

fn evaluate_preset_profile(raw_after: &Value, profile: &PresetProfile) -> Vec<ReviewItem> {
    let (_, _, remaining_old) = inspect_preset_raw(raw_after);
    let parses = gorp_core::preset::Preset::parse(&profile.name, raw_after.clone()).is_ok();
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
            pass: parses && remaining_old.is_empty(),
            note: if !parses {
                "生效预设无法解析".into()
            } else if remaining_old.is_empty() {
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
    let enriched = enrich_request_with_web(
        &state.store,
        &name,
        request.as_deref(),
        web_search.unwrap_or(false),
    )
    .await;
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
        let body = truncate_chars_with_note(&strip_base64_data_uris(content), 1200);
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
        "请对预设「{name}」做无损独立工作台改造，使其适配 Parink 多阶段生成与统一标签规范。动手前请先调用 read_skill 查阅 lossless-refactor 与 tags-regex。\n\
        核心硬约束：\n\
        - 仅将原预设实际存在的旧核心标签改写为 Parink 对应标签（<contents>/<thinkings>/<summarys>/<status>/<options>），**严禁凭空新增原预设本不存在的标签**（例如原设无 <plans> 或 <status> 时绝不可新增）。\n\
        - 保持原预设各条目的开关解耦：严禁把单一职责的可开关条目（如正文标签条目）扩写成全局格式总纲；与 Parink 冲突的工具调用防截断条目优先输出 action=\"disable\"，严禁重写成覆盖其他开关的全局指令。\n\
        - 通用可配置项（人称控制、字数/篇幅要求、AI 抢话、转述输入、通用文风与 NSFW 开关）保留原条目位置与口吻，将其中的硬编码值替换为 Parink 宏（{setting_macros}），直接映射到 Parink 设置实时生效。必须逐字保留每个宏的两层花括号，不能仅追加宏而留下与其冲突的硬编码值。\n\
        - 修改或删除任意标签/子标签（如 <option>）前，必须同步核对并适配全部关联正则；同族正则（如全部思考链正则）统一开闭容错子模式，reason 必须严格与最终 findRegex 字面量一致。\n\
        - 保留小众自定义标签、HTML <details><summary> 负向后顾保护与原设文风；无需改动的条目不要输出。\n\n\
        【预设提示词条目】\n{prompt_summary}\n\
        【预设正则脚本】\n{regex_summary}{extra}\n\n\
        只输出单个合法 JSON：{{\"analysis\":\"200-500字结构与冲突分析（含未改正则的核查说明）\",\"promptEdits\":[{{\"identifier\":\"id\",\"action\":\"edit\",\"content\":\"改写后完整内容\",\"reason\":\"改前问题与改后变化\"}},{{\"identifier\":\"id\",\"action\":\"disable\",\"reason\":\"原因\"}}],\"regexEdits\":[{{\"index\":0,\"action\":\"edit\",\"findRegex\":\"/.../g\",\"reason\":\"改前问题与改后变化\"}}]}}",
        setting_macros = PRESET_SETTING_MACROS.map(|name| format!("{{{{{name}}}}}")).join(" / "),
    );

    let mut config = resolve_model_config(store, profile_id, 32768)?;
    if config.kind == "openai"
        && matches!(
            config.model.as_str(),
            "deepseek-flash" | "deepseek-pro" | "deepseek-v4-flash" | "deepseek-v4-pro"
        )
        && reqwest::Url::parse(&config.endpoint)
            .is_ok_and(|url| url.scheme() == "https" && url.host_str() == Some("api.deepseek.com"))
    {
        config.max_tokens = config.max_tokens.max(32_768);
    }
    let previous = load_preset_profile(store, name)?;
    let mut feedback = String::new();
    for attempt in 0..3 {
        let req_prompt = if attempt == 0 {
            prompt.clone()
        } else {
            format!("{prompt}\n\n【上次验收未通过】\n{feedback}\n修正问题并返回完整补丁；分析和 reason 从简，content 必须完整。")
        };
        let (reply, _, _, finish_reason) =
            call_workbench_agent_with_config(store, &config, BENCH, &req_prompt, false).await?;
        if finish_reason == "length" {
            feedback = format!("输出触及 {} token 上限", config.max_tokens);
            continue;
        }
        let parsed = parse_json_reply(&reply);
        let (Some(analysis), Some(prompt_edits), Some(regex_edits)) = (
            parsed
                .get("analysis")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty()),
            parsed.get("promptEdits").filter(|v| v.is_array()),
            parsed.get("regexEdits").filter(|v| v.is_array()),
        ) else {
            feedback = "缺少完整 JSON、结构分析、promptEdits 或 regexEdits".into();
            continue;
        };
        if let Err(error) = gorp_core::regex_scripts::apply_regex_decisions(regex_edits, &regexes) {
            feedback = format!("正则补丁无法应用：{error}");
            continue;
        }
        let mut candidate = previous.clone();
        candidate.enabled = true;
        candidate.model = profile_id.to_owned();
        candidate.analysis = analysis.to_owned();
        candidate.prompt_edits = prompt_edits.clone();
        candidate.regex_edits = regex_edits.clone();
        let effective = overlay_preset_profile(raw.clone(), &candidate);
        candidate.review = evaluate_preset_profile(&effective, &candidate);
        let issues: Vec<_> = candidate
            .review
            .iter()
            .filter(|item| !item.pass)
            .map(|item| format!("{}：{}", item.item, item.note))
            .collect();
        if !issues.is_empty() {
            feedback = issues.join("\n");
            continue;
        }
        let (prompts_count, regex_count, old_tags) = inspect_preset_raw(&effective);
        let profile = save_preset_profile(store, candidate)?;
        return Ok(PresetWorkbenchState {
            profile,
            prompts_count,
            regex_count,
            old_tags,
        });
    }
    Err(format!("预设改造未通过验收，已保留旧方案：{feedback}"))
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
    overlay_worldbook_profile(&profile, entries)
}

fn overlay_worldbook_profile(
    profile: &WorldbookProfile,
    entries: Vec<WorldEntry>,
) -> Vec<WorldEntry> {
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
        name: profile.name.clone(),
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

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SheetWorkbenchDraft {
    pub name: String,
    pub analysis: String,
    pub sheets: Vec<gorp_core::sheets::Sheet>,
}

/// 独立「表格工作台」：支持基于现有模板或新建，并可选引用角色卡与独立世界书做定制表格设计。
#[tauri::command]
pub async fn workbench_sheet_run(
    name: Option<String>,
    profile_id: String,
    ref_card_id: Option<String>,
    ref_book_name: Option<String>,
    request: Option<String>,
    state: State<'_, AppState>,
) -> Result<SheetWorkbenchDraft, String> {
    run_sheet_workbench_inner(
        &state.store,
        name,
        &profile_id,
        ref_card_id,
        ref_book_name,
        request,
    )
    .await
}

async fn run_sheet_workbench_inner(
    store: &Store,
    name: Option<String>,
    profile_id: &str,
    ref_card_id: Option<String>,
    ref_book_name: Option<String>,
    request: Option<String>,
) -> Result<SheetWorkbenchDraft, String> {
    let base_name = name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && *s != "__new__");
    let base_sheets: Vec<gorp_core::sheets::Sheet> = if let Some(tpl_name) = base_name {
        store
            .doc_get(crate::features::SHEET_KIND, tpl_name)
            .map_err(|e| e.to_string())?
            .and_then(|raw| serde_json::from_str(&raw).ok())
            .unwrap_or_default()
    } else {
        crate::features::active_sheets(store).unwrap_or_default()
    };

    let mut context = String::new();
    if !base_sheets.is_empty() {
        context.push_str("【基础表格模板（供修改或精简参考）】\n");
        for sheet in &base_sheets {
            context.push_str(&format!(
                "- {} (periodic={}, keyed={})\n  DDL: {}\n  规则: {}\n",
                sheet.name,
                sheet.periodic,
                sheet.keyed,
                truncate_chars_with_note(&sheet.ddl, 400),
                truncate_chars_with_note(&sheet.note, 260),
            ));
        }
    }
    if let Some(cid) = ref_card_id
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        if let Ok(card) = store.read_card(cid) {
            context.push_str(&format!("\n【参考角色卡：{}】\n", card.name));
            if !card.description.trim().is_empty() {
                context.push_str(&format!(
                    "描述：{}\n",
                    truncate_chars_with_note(card.description.trim(), 1200)
                ));
            }
            if !card.scenario.trim().is_empty() {
                context.push_str(&format!(
                    "场景：{}\n",
                    truncate_chars_with_note(card.scenario.trim(), 600)
                ));
            }
            if let Some(book) = card.book.as_ref() {
                let titles: Vec<String> = book
                    .entries
                    .iter()
                    .take(30)
                    .map(|e| format!("{}({})", e.comment, e.keys.join("/")))
                    .collect();
                if !titles.is_empty() {
                    context.push_str(&format!("卡内世界书目录：{}\n", titles.join("、")));
                }
            }
        }
    }
    if let Some(bname) = ref_book_name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        if let Ok(Some(raw)) = store.worldbook_read(bname) {
            let entries = parse_world_entries(&raw);
            context.push_str(&format!(
                "\n【参考独立世界书：{}（共 {} 条）】\n",
                bname,
                entries.len()
            ));
            for entry in entries.iter().take(25) {
                context.push_str(&format!(
                    "- {} [{}]: {}\n",
                    entry.comment,
                    entry.keys.join(","),
                    truncate_chars_with_note(entry.content.trim(), 220)
                ));
            }
        }
    }
    let extra = request
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| format!("\n\n【用户定制要求】\n{s}"))
        .unwrap_or_default();

    let suggested_name = base_name
        .map(ToOwned::to_owned)
        .unwrap_or_else(|| "定制表格".to_owned());

    let prompt = format!(
        "你是 Parink 的独立表格工作台助手。请根据下方基础表格模板与参考角色卡/世界书，设计或改造一套可直接用于 SQLite 填表的记录表模板。\n\
        要求：\n\
        1. 输出 3–8 张表；每张表 ddl 必须是合法 SQLite CREATE TABLE 语句，表名和列名用英文 snake_case，第一列固定 `row_id INTEGER PRIMARY KEY`，每列行尾用 `-- 中文列名` 写清楚中文展示名；\n\
        2. 除非用户明确不要，请保留「主角信息(protagonist_info)」「重要角色表(important_npc)」「纪要表(chronicle, periodic=true)」「检定建议表(check_suggestions)」等核心表，或按参考卡/世界书机制定制专属字段；\n\
        3. `note` 写明清晰的填表规则，`examples` 给 1 条完整 SQL 示例；\n\
        4. 只输出单个合法 JSON 对象：\n\
        {{\"name\":\"{suggested_name}\",\"analysis\":\"150-400字设计说明\",\"sheets\":[{{\"name\":\"表中文名\",\"ddl\":\"CREATE TABLE ...\",\"note\":\"规则\",\"examples\":\"INSERT ...;\",\"periodic\":false,\"keyed\":false,\"index\":[]}}]}}\n\n\
        {context}{extra}"
    );

    let mut feedback = String::new();
    for attempt in 0..3 {
        let req = if attempt == 0 {
            prompt.clone()
        } else {
            format!("{prompt}\n\n【上次验收未通过】\n{feedback}\n请修复后重新输出整套模板。")
        };
        let (reply, _, _) =
            call_workbench_agent(store, profile_id, BENCH, &req, false, 16384).await?;
        let parsed = parse_json_reply(&reply);
        let Some(raw_sheets) = parsed.get("sheets").cloned() else {
            feedback = "缺少 sheets 数组".into();
            continue;
        };
        let sheets: Vec<gorp_core::sheets::Sheet> = match serde_json::from_value(raw_sheets) {
            Ok(sheets) => sheets,
            Err(error) => {
                feedback = format!("记录表解析失败：{error}");
                continue;
            }
        };
        if let Err(error) = validate_sheet_workbench_draft(&sheets) {
            feedback = error;
            continue;
        }
        let name = parsed
            .get("name")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(&suggested_name)
            .to_owned();
        let analysis = parsed
            .get("analysis")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned();
        return Ok(SheetWorkbenchDraft {
            name,
            analysis,
            sheets,
        });
    }
    Err(format!("表格工作台未通过验收：{feedback}"))
}

fn validate_sheet_workbench_draft(sheets: &[gorp_core::sheets::Sheet]) -> Result<(), String> {
    use gorp_core::sheets::{apply_sql, Schema, TableData};
    if !(3..=8).contains(&sheets.len()) {
        return Err(format!("要求 3–8 张表，实际 {} 张", sheets.len()));
    }
    let mut names = std::collections::HashSet::new();
    let mut tables = std::collections::HashSet::new();
    let mut issues = Vec::new();
    for sheet in sheets {
        let label = sheet.name.trim();
        if label.is_empty() || !names.insert(label) || sheet.note.trim().is_empty() {
            issues.push(format!("表「{label}」名称为空或重复，或缺少填表规则"));
        }
        let schema = match Schema::parse(&sheet.ddl) {
            Ok(schema) => schema,
            Err(error) => {
                issues.push(format!("表「{label}」DDL：{error}"));
                continue;
            }
        };
        if !tables.insert(schema.table.to_ascii_lowercase()) {
            issues.push(format!("表「{label}」的 SQL 表名重复"));
        }
        let clean = gorp_core::sheets::Sheet {
            schema: Some(schema.clone()),
            ..sheet.clone()
        };
        let applied = apply_sql(&[clean], &TableData::new(), &sheet.examples);
        if !applied.failures.is_empty() || applied.changed == 0 {
            issues.push(format!(
                "表「{label}」示例没有写入有效行：{}",
                applied.failures.join("；")
            ));
        }
    }
    if issues.is_empty() {
        Ok(())
    } else {
        Err(issues.join("\n"))
    }
}

/// 将表格工作台生成的模板保存到表格库（并可选设为当前启用模板）。
#[tauri::command]
pub fn workbench_sheet_apply(
    name: String,
    sheets: Vec<gorp_core::sheets::Sheet>,
    activate: Option<bool>,
    state: State<'_, AppState>,
) -> Result<String, String> {
    apply_sheet_workbench_inner(&state.store, &name, sheets, activate.unwrap_or(true))
}

fn apply_sheet_workbench_inner(
    store: &Store,
    name: &str,
    sheets: Vec<gorp_core::sheets::Sheet>,
    activate: bool,
) -> Result<String, String> {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return Err("模板名称不能为空".into());
    }
    if sheets.is_empty() {
        return Err("表格列表不能为空".into());
    }
    let encoded = serde_json::to_string(&sheets).map_err(|e| e.to_string())?;
    store
        .doc_put(crate::features::SHEET_KIND, trimmed, trimmed, &encoded)
        .map_err(|e| e.to_string())?;
    if activate {
        store
            .set_setting("active_sheet", Some(trimmed))
            .map_err(|e| e.to_string())?;
    }
    Ok(trimmed.to_owned())
}

#[tauri::command]
pub async fn workbench_book_run(
    name: String,
    profile_id: String,
    request: Option<String>,
    web_search: Option<bool>,
    state: State<'_, AppState>,
) -> Result<WorldbookWorkbenchState, String> {
    let enriched = enrich_request_with_web(
        &state.store,
        &name,
        request.as_deref(),
        web_search.unwrap_or(false),
    )
    .await;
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
        "请对独立世界书「{name}」做独立工作台改造，使其适配 Parink 统一标签规范与多阶段生成：\n\
        - 核心统一标签：正文 <contents>…</contents>、思维链 <thinkings>…</thinkings>、构思 <plans>…</plans>、总结 <summarys>…</summarys>、状态栏 <status>…</status>、选项 <options>…</options>；小众自定义标签保持原样。\n\
        - 只修改包含旧格式标签、过宽单字触发词或明显格式冲突的条目，保留全部世界观、人物与剧情设定事实；未改动的条目不要输出。\n\n\
        【世界书条目】\n{summary}{extra}\n\n\
        只输出 JSON：{{\"analysis\":\"150-400字结构分析\",\"bookEdits\":[{{\"index\":0,\"action\":\"edit\",\"keys\":[],\"comment\":\"\",\"content\":\"完整改写内容\",\"reason\":\"原因\"}}]}}"
    );

    let mut feedback = String::new();
    for attempt in 0..3 {
        let req_prompt = if attempt == 0 {
            prompt.clone()
        } else {
            format!("{prompt}\n\n【上次验收未通过】\n{feedback}\n只输出完整修正后的 JSON 对象。")
        };
        let (reply, _, _) =
            call_workbench_agent(store, profile_id, BENCH, &req_prompt, false, 32768).await?;
        let parsed = parse_json_reply(&reply);
        let (Some(analysis), Some(edits)) = (
            parsed
                .get("analysis")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty()),
            parsed.get("bookEdits").and_then(Value::as_array),
        ) else {
            feedback = "缺少完整 JSON、结构分析或 bookEdits".into();
            continue;
        };
        let mut profile = load_worldbook_profile(store, name)?;
        profile.enabled = true;
        profile.model = profile_id.to_owned();
        profile.analysis = analysis.to_owned();
        profile.book_edits = Value::Array(edits.clone());
        if parse_profile_book_edits(&profile.book_edits, &entries).len() != edits.len() {
            feedback = "世界书补丁包含无效或重复的决定".into();
            continue;
        }
        let effective = overlay_worldbook_profile(&profile, entries.clone());
        let (entries_count, constant_count, old_tags) = inspect_worldbook_entries(&effective);
        if !old_tags.is_empty() {
            let entries: Vec<_> = effective
                .iter()
                .filter(|entry| entry.enabled)
                .filter_map(|entry| {
                    let tags = leftover_old_tags(&entry.content);
                    (!tags.is_empty()).then(|| format!("{}：{}", entry.comment, tags.join(" ")))
                })
                .collect();
            feedback = format!("生效条目仍使用旧标签：\n{}", entries.join("\n"));
            continue;
        }
        profile.review = [
            ("wb_analysis", "世界书结构分析已完成"),
            ("wb_unified_tags", "启用条目无旧核心标签残留"),
        ]
        .into_iter()
        .map(|(id, item)| ReviewItem {
            id: id.into(),
            item: item.into(),
            pass: true,
            note: String::new(),
            source: "fixed".into(),
        })
        .collect();
        let profile = save_worldbook_profile(store, profile)?;
        return Ok(WorldbookWorkbenchState {
            profile,
            entries_count,
            constant_count,
            old_tags,
        });
    }
    Err(format!("世界书改造未通过验收，已保留旧方案：{feedback}"))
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
                && !line.starts_with("按 Parink 标准")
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
    let base = request
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_owned);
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
        summary: "分层世界书规范：按信息密度拆条、零元文本、精准触发防自爆与禁写瞬时状态",
        body: "【Skill: worldbook-design】\n\
1. 绝对红线（零 OOC / 零瞬时状态 / 零编造）：\n\
   - 世界书正文直接注入扮演上下文，严禁出现任何元注释、留白说明或设计备注（备注只许写在 analysis）；素材未写明的细节直接不写，严禁编造未提及的专有名词或引发设定矛盾。\n\
   - 世界书只写跨回合恒成立的背景、规矩与机制，严禁写入开局瞬时状态、一次性进度或倒计时数值。\n\
2. 信息密度驱动拆条与去复读：\n\
   - 常驻层（constant=true）保持 1 条精炼总纲（≤ 350 字，只写舞台基调与核心运转底盘）；若有系统/检定/变量规则，另设 1 条常驻机制条。\n\
   - 按需触发层按独立信息单元拆条，严禁为凑条数拆分同一主题；同一设定只在 1 条中展开，其余条目至多一句指代，且总览与分条口径必须自洽。\n\
3. 触发词精准分级（防误触且防漏触）：\n\
   - 系统/机制规则条必须设 constant=true，不用元词触发。\n\
   - 严禁把全局主舞台名或每轮固定出现在状态栏中的标签词设为按需条目主词，否则按需条目会每轮自爆误触、退化为常驻。\n\
   - 专有名词与高区分度复合词必须设 selective=false，覆盖 3-6 个玩家自然口语词，禁止无效子串堆砌。\n\
   - 仅当主词全为极易误触的高频普通名词时才允许设 selective=true，且 secondaryKeys 必须是玩家自然口语的高频短词；严禁单字泛化词。\n\
4. 写法与落位：\n\
   - 用客观具体的现场规程、行事手腕与触碰后果写成可直接入戏的正文，禁用策划大纲腔与抒情总结句。\n\
   - 静态背景/地理/组织放 before_char（100-140）；动态规则/禁忌/局势放 after_char（150-200）。",
    },
    WorkbenchSkillDoc {
        name: "card-design",
        summary: "角色卡四段职责互斥表（SSOT）、原设红线保护与内置世界书边界",
        body: "【Skill: card-design】\n\
1. 先立边界：analysis 分 3 行写清「目标」「红线」「验收」，锁死原设身份、外貌、口癖与铁律；禁止擅自增设豁免条款或超规设定去消解核心戏剧冲突，确保物理空间与规章逻辑自洽。\n\
2. 信息归属互斥（单一数据源，严禁跨区复读与元注释泄漏）：\n\
   - description：静态外貌、体貌特征、能力边界、随身物件与基础属性（若含数值，仅放此处，世界书绝不复读）；正文中严禁夹带“不做数值化处理”等设计说明。\n\
   - personality：表层态度与内在底线、说话节奏与口癖、面对试探/冲突/求助的具体行为反应（角色底线仅放此处，与 description 保持自洽）。\n\
   - scenario：当前开局的宏观时空锚点、环境压力、瞬时局势与开放式入场锚点；严禁写具体瞬时动作，必须与 first_mes 保持同一时间与空间锚点。\n\
   - first_mes：沉浸式开场白（详见 opening-craft）。\n\
3. 内置世界书边界：主卡已写的随身物/外貌/底线不拆成独立条目；entries 只放跨回合恒成立的外围势力、地点、器物规程或常驻机制条（3-5 条为宜，宁精勿滥）。",
    },
    WorkbenchSkillDoc {
        name: "opening-craft",
        summary: "首轮可玩开场白：感官落点、多分支抓手、身份开放、叙事状态自洽与零抢话",
        body: "【Skill: opening-craft】\n\
1. 篇幅与质感：260-460 字，直接落入具体感官画面与当下张力；禁止旁白式设定介绍、禁止末尾切换成机械场景说明书报道具清单、禁止段末抒情总结句与高频 AI 套话。\n\
2. 零抢话与身份开放：严禁替 {{user}} 写任何动作、心理、表情、穿着、台词或隐含服从；当 scenario 未锁定玩家身份时，台词不得默认特定职级或身份。\n\
3. 抓手与自洽：结尾紧扣核心冲突，自然敞开 2 个以上可切入的应对方向；开场白已揭示的事实、时间倒计时与物件状态必须与 scenario 及首轮状态栏完全自洽。",
    },
    WorkbenchSkillDoc {
        name: "tags-regex",
        summary: "Parink 核心统一标签语义归类（零凭空新增）与正则闭环兼容原则",
        body: "【Skill: tags-regex】\n\
1. 按语义功能归类 Parink 六类核心标签（由语义判断，不拘泥于原标签字面长相）：\n\
   - 叙事正文 → <contents>\n\
   - 思考链/推理过程 → <thinkings>\n\
   - 剧情构思/规划 → <plans>\n\
   - 回合总结/纪要 → <summarys>\n\
   - 状态栏/面板 → <status>\n\
   - 玩家选项 → <options>\n\
   - 不属于以上六类核心语义的自定义扩展标签原样保留。\n\
2. 零凭空新增：只统一原设中实际存在的语义角色，严禁凭空新增原设没有的标签类型。\n\
3. 正则闭环兼容：凡统一了任意核心标签，必须同步在 regexEdits 中将对应正则扩展为新旧兼容写法，不引入无意义的冗余转义，保留捕获组编号与 HTML 标签保护逻辑，且每条 reason 与最终 findRegex 字面量严格一致。",
    },
    WorkbenchSkillDoc {
        name: "mvu-variables",
        summary: "变量与状态栏闭环规范：常驻声明、边界后果、防触发碰撞与首轮对齐",
        body: "【Skill: mvu-variables】\n\
1. 机制闭环：凡需追踪的变量或资源，必须在 1 条 constant=true 的常驻机制条中定义完整变量表（名称、初值、上下限、确凿增减条件、归零/阈值后果与 <status> 输出模板），并在 first_mes 末尾附带与开场叙事事实一致的初始 <status>。\n\
2. 零幽灵变量与零触发碰撞：机制正文中提到的任何资源消耗、时间推进粒度或惩罚条件都必须在变量表落地；<status> 固定输出的标签词不得与按需世界书的触发词重合，避免每轮自爆触发。\n\
3. 无损兼容：改造已有变量卡时，完整保留原有变量路径、初始化与更新协议块。",
    },
    WorkbenchSkillDoc {
        name: "sheets-mechanics",
        summary: "Parink 六维 5-95 阶梯与 1d100 检定接口规范（严禁自编公式）",
        body: "【Skill: sheets-mechanics】\n\
1. 六维基础属性（力量/敏捷/体质/智力/感知/魅力）严格落在 5-95 阶梯：5-14 缺失、15-41 弱项、42-59 平均、60-77 精英、78-86 极限、87-95 破格；强弱项须转化为具体玩法约束，避免全员高数值。\n\
2. Parink 1d100 检定规则与接口（必须放 constant=true 常驻机制条，严禁自编折算倍率）：\n\
   - 掷 1d100：常规 ≤ 目标值、困难 ≤ 目标值/2、极难 ≤ 目标值/5。\n\
   - 触发接口：需判定时单独输出 `<check 属性=<名> DC=<原始目标值> 难度=<常规|困难|极难>>`（DC 统一填未折算的原始目标值），并立即停笔等待程序掷骰回填，模型不自报骰点。\n\
   - 主体清晰：明确区分 NPC 与玩家检定时的属性来源与执行主体；只对有风险或对抗的行动检定，叙事描述不得与真实成功率矛盾。",
    },
    WorkbenchSkillDoc {
        name: "status-ui",
        summary: "状态栏与轻量 HTML/CSS 视觉规范：主题自适应、移动端零溢出与去冗余",
        body: "【Skill: status-ui】\n\
1. 主题自适应：优先采用宿主/中性语义变量，禁止硬编码刺眼荧光色、重度玻璃拟态或卡片套卡片。\n\
2. 移动端零溢出：根容器 max-width: 100%、box-sizing: border-box，禁止固定超宽像素宽度；长文本允许换行或省略截断，保证一屏紧凑。\n\
3. 信息克制：只展示玩家需要一眼扫到的关键状态与标签，去掉无意义的装饰口号与冗余副标题。",
    },
    WorkbenchSkillDoc {
        name: "memory-cot",
        summary: "长期记忆、纪要因果伏笔与构思（thinkings/plans）知识边界",
        body: "【Skill: memory-cot】\n\
1. 阶段隔离：<thinkings> 与 <plans> 仅做局势推演、在场角色动机与伏笔核对，不泄露到正文，不写空洞元评论。\n\
2. 角色知识边界：严格区分「客观事实」「玩家已知」与「各 NPC 各自已知」；未在场或未听闻情报的角色，严禁读心或凭空知晓隐秘信息。\n\
3. 纪要与伏笔：按时间顺序记清起因/经过/结果及未回收的承诺/线索，不评价、不替后续剧透。",
    },
    WorkbenchSkillDoc {
        name: "lossless-refactor",
        summary: "已有角色卡/预设/世界书的无损局部改造、开关解耦与原协议保护原则",
        body: "【Skill: lossless-refactor】\n\
1. 最小改动与开关解耦：只输出确实存在旧核心语义标签冲突或格式错误的条目；未改动条目不输出。与本次改动无关的自定义标签关联正则一律不顺手“美化”。严禁把单一职责的可开关条目扩写成全局格式总纲；与新体系根本冲突的旧防截断条目优先输出 action=\"disable\"。若原预设存在通用的可配置选项条目（人称控制、字数/篇幅要求、抢话与转述、含 NSFW 在内的文风与风格开关），保留该条目位置与口吻，将其中的硬编码值替换为 Parink 宏（`{{gorp_person}}`、`{{gorp_words}}`、`{{gorp_hijack}}`、`{{gorp_style}}`，其中 `{{gorp_style}}` 承接多选文风及 NSFW 文风开关），直接映射到 Parink 设置实时生效。\n\
2. 机制保护：EJS 模板、HTML 状态栏、脚本钩子、变量协议与原文口癖必须原样保留。\n\
3. 透明可审计：在 analysis 中逐条列出全部未改正则的编号、用途与无需改动原因；每条改动 reason 写清改前问题与改后变化，并与实际 findRegex 字面量严格一致。",
    },
    WorkbenchSkillDoc {
        name: "qa-acceptance",
        summary: "发布前自检门控：防 OOC 泄漏、防触发失效或自爆、防复读与逻辑自洽",
        body: "【Skill: qa-acceptance】\n\
输出最终 JSON 前必须逐项自检，任何一项不通过立即自修后再输出：\n\
1. 零 OOC 泄漏：角色卡各字段与世界书正文均不含元注释、留白说明或设计备注。\n\
2. 触发精准性：核对每条按需条目——专有名词已设 selective=false、系统机制条已设 constant=true、主词不含全局舞台名或状态栏固定词、无生硬次词与无效子串堆砌。\n\
3. 零复读与自洽：世界书不含开局瞬时状态；主卡四段与世界书不复读同一信息；scenario、first_mes 与初始 <status> 的事实、时间与物理状态完全一致。\n\
4. 机制闭环与零抢话：analysis 承诺的标签/变量/检定接口在正文中全部落地；first_mes 零抢话、不锁死玩家身份。",
    },
];

pub(crate) fn workbench_skill_names() -> Vec<&'static str> {
    WORKBENCH_SKILLS.iter().map(|s| s.name).collect()
}

pub(crate) fn workbench_skill_catalog_prompt() -> String {
    let mut out = String::from(
        "【工作台按需 Skill】你可调用 read_skill(name) 按需读取以下专项规范，无需猜测；只在本次任务需要时调用 1-3 个：\n",
    );
    for s in WORKBENCH_SKILLS {
        out.push_str(&format!("- {}: {}\n", s.name, s.summary));
    }
    out
}

pub(crate) fn lookup_workbench_skill(name: &str) -> Option<&'static str> {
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
    let (reply, skills, used_web, _) =
        call_workbench_agent_with_config(store, &config, system, user, web_search).await?;
    Ok((reply, skills, used_web))
}

async fn call_workbench_agent_with_config(
    store: &Store,
    config: &gorp_core::ModelConfig,
    system: &str,
    user: &str,
    web_search: bool,
) -> Result<(String, Vec<String>, bool, String), String> {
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
            description: "按名称读取工作台内置专项 Skill 规范，按当前任务需要自主选择 1-3 个查阅。"
                .into(),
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
    let mut last_agent_ok = None;
    for _retry in 0..2 {
        let budget = gorp_core::toolbudget::ToolBudget::new(8, 0, None);
        let cancel = tokio_util::sync::CancellationToken::new();
        if let Ok(outcome) = crate::agent::run(
            config,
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
            if !outcome.text.trim().is_empty() || outcome.finish_reason == "length" {
                last_agent_ok = Some(outcome);
                break;
            }
        }
    }
    if let Some(outcome) = last_agent_ok {
        let skills = dispatcher
            .used_skills
            .lock()
            .map(|v| v.clone())
            .unwrap_or_default();
        let web_used = web_search && outcome.tool_calls > skills.len() as u64;
        Ok((outcome.text, skills, web_used, outcome.finish_reason))
    } else {
        // 不支持工具调用或上游偶发失败时优雅回退，并自动内联最核心 Skill 防止裸奔
        let mut fallback_system = system.to_owned();
        let mut inlined = Vec::new();
        for name in [
            "worldbook-design",
            "card-design",
            "opening-craft",
            "sheets-mechanics",
            "mvu-variables",
            "lossless-refactor",
            "tags-regex",
        ] {
            if user.contains(name) {
                if let Some(body) = lookup_workbench_skill(name) {
                    fallback_system.push_str("\n\n");
                    fallback_system.push_str(body);
                    inlined.push(name.to_owned());
                }
            }
        }
        let messages = [
            gorp_core::model::PromptMessage::system(fallback_system),
            gorp_core::model::PromptMessage::user(user.to_owned()),
        ];
        let fallback = gorp_core::llm::stream_with_tools(
            config,
            &messages,
            &[],
            tokio_util::sync::CancellationToken::new(),
            |_| {},
        )
        .await
        .map_err(|error| error.to_string())?;
        if fallback.text.trim().is_empty() && fallback.finish_reason != "length" {
            return Err("模型没有返回正文".into());
        }
        Ok((fallback.text, inlined, false, fallback.finish_reason))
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
            let constant = item
                .get("constant")
                .and_then(Value::as_bool)
                .unwrap_or(idx == 0);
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
            let clean_keys = if constant { Vec::new() } else { keys };
            let clean_sec = if constant { Vec::new() } else { secondary_keys };
            // 严禁无次关键词却开启 selective=true（会导致解析器漏触或失效）
            let clean_selective = selective && !constant && !clean_sec.is_empty();
            Some(WorldEntry {
                id: Some(idx as i64 + 1),
                keys: clean_keys,
                secondary_keys: clean_sec,
                comment: if comment.is_empty() {
                    format!("条目 {}", idx + 1)
                } else {
                    comment
                },
                content,
                constant,
                selective: clean_selective,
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
    let book_entries = entries.iter().map(entry_to_raw).collect::<Vec<_>>();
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
            "creator": "Parink 工作台",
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
            "请依据以下素材构建一张 Parink 角色卡「{trimmed_name}」。\n\
            动手前请先按需调用 read_skill 查阅 card-design 与 opening-craft 规范（如需联网查证原作或背景也可自主调用 web_search）。\n\n\
            【输入素材】\n{source_block}{extra_block}\n\n\
            最终只输出单个合法 JSON：\n\
            {{\"analysis\":\"目标：...\\n红线：...\\n验收：...\",\"name\":\"{trimmed_name}\",\"description\":\"角色设定与外貌背景\",\"personality\":\"性格、行为准则与说话风格\",\"scenario\":\"开局舞台与当前冲突\",\"first_mes\":\"可立即开玩的沉浸式开场白\",\"mes_example\":\"\",\"system_prompt\":\"\",\"tags\":[\"标签1\",\"标签2\"],\"entries\":[{{\"comment\":\"世界观总览\",\"constant\":true,\"selective\":false,\"keys\":[],\"secondaryKeys\":[],\"content\":\"条目正文\",\"position\":\"before_char\",\"insertionOrder\":100}}]}}"
        )
    } else {
        format!(
            "请依据以下素材构建一套 Parink 分层世界书「{trimmed_name}」。\n\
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
            call_workbench_agent(store, profile_id, BENCH, &req_prompt, web_search, 32768).await?;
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
        kind: if is_card {
            "card".into()
        } else {
            "worldbook".into()
        },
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

    let hijack_markers = [
        "你说",
        "你回答",
        "你点头",
        "你摇头",
        "你转身",
        "你接过",
        "你笑了笑",
        "你开口",
        "等你把",
        "你连忙",
        "你顺从",
        "你照做",
    ];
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
        let pick = |k: &str| {
            data.get(k)
                .and_then(Value::as_str)
                .unwrap_or_default()
                .trim()
                .to_owned()
        };
        (
            pick("name"),
            pick("description"),
            pick("personality"),
            pick("scenario"),
            pick("first_mes"),
        )
    } else if let Some(cid) = card_id.filter(|s| !s.trim().is_empty()) {
        let raw_card = store.read_card(cid).map_err(|e| e.to_string())?;
        let card = crate::workbench::apply_profile_to_card(store, cid, raw_card);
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
        "你正在扮演角色「{name}」进行 1 轮开局试跑验收。严格遵守：\n\
        1. 保持角色设定、口癖与性格底线，绝不替玩家（{{{{user}}}}）写动作、心理、台词或隐含服从；\n\
        2. 严守物理状态与时间逻辑连续性：开场白中已完成的动作不得重复执行，物件位置不得瞬移，倒计时与规程数字须前后自洽；\n\
        3. 避免高频套话，直接给出现场感强的自然承接。\n\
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
    let reply = call_model(store, profile_id, &system, &user_prompt, 16384).await?;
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
    fn preset_workbench_repairs_single_braced_setting_macros_only() {
        let original =
            "人称 {gorp_person}，长度 {{gorp_words}}；未知 {name}；嵌套 {{{gorp_style}}}。";
        let expected =
            "人称 {{gorp_person}}，长度 {{gorp_words}}；未知 {name}；嵌套 {{{gorp_style}}}。";
        assert_eq!(normalize_preset_setting_macros(original), expected);
        assert_eq!(normalize_preset_setting_macros(expected), expected);
    }

    #[test]
    fn preset_review_uses_runtime_prompt_order_for_tag_checks() {
        let raw = json!({
            "prompts": [{"identifier":"legacy","enabled":false,"content":"<content>正文</content>"}],
            "prompt_order": [{"character_id":100001,"order":[{"identifier":"legacy","enabled":true}]}]
        });
        assert_eq!(inspect_preset_raw(&raw).2, vec!["content"]);
    }

    #[test]
    fn sheet_workbench_rejects_a_partial_or_broken_template() {
        let sheets: Vec<_> = ["clues", "cast", "chronicle"]
            .into_iter()
            .map(|table| gorp_core::sheets::Sheet {
                name: table.into(),
                ddl: format!("CREATE TABLE {table} (\nrow_id INTEGER PRIMARY KEY,\nnote TEXT\n);"),
                note: "Record known facts".into(),
                examples: format!("INSERT INTO {table} (row_id, note) VALUES (1, 'known');"),
                ..serde_json::from_value(json!({"name":"","ddl":""})).unwrap()
            })
            .collect();
        assert!(validate_sheet_workbench_draft(&sheets).is_ok());
        assert!(validate_sheet_workbench_draft(&sheets[..2]).is_err());
        let mut broken = sheets;
        broken[1].examples = "INSERT INTO cast (row_id, nonexistent) VALUES (1, 'bad');".into();
        assert!(validate_sheet_workbench_draft(&broken)
            .unwrap_err()
            .contains("cast"));
    }

    fn dragon_raja_test_store() -> (Store, std::path::PathBuf) {
        let path = std::path::PathBuf::from(
            std::env::var_os("GORP_DRAGON_TEST_DIR").expect("set isolated test directory"),
        );
        assert!(path.starts_with(std::env::temp_dir()));
        std::fs::create_dir_all(&path).unwrap();
        (Store::open(&path).unwrap(), path)
    }

    #[tokio::test]
    #[ignore = "uses the paid DeepSeek model and local Dragon Raja / Reborn fixtures"]
    async fn live_dragon_raja_workbenches() {
        let (store, path) = dragon_raja_test_store();
        let fixtures =
            std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../测试内容（卡，预设等）");
        let model = "dragon-raja-acceptance";
        store
            .save_profile(&gorp_core::ModelProfile {
                id: model.into(),
                name: "Dragon Raja acceptance".into(),
                kind: "openai".into(),
                endpoint: std::env::var("GORP_LIVE_TEST_URL").unwrap(),
                model: std::env::var("GORP_LIVE_TEST_MODEL").unwrap(),
                max_tokens: 65536,
                context_size: 131072,
                reasoning: Some("low".into()),
                ..Default::default()
            })
            .unwrap();
        assert!(std::env::var("GORP_LIVE_TEST_KEY").is_ok_and(|k| !k.trim().is_empty()));
        store.ensure_default_sheets().unwrap();
        store.set_setting("active_sheet", Some("默认表格")).unwrap();

        let card_id_file = path.join("card-id.txt");
        let card_id = if card_id_file.exists() {
            std::fs::read_to_string(card_id_file).unwrap()
        } else {
            let bytes = std::fs::read(fixtures.join("微信图片_20261102113226_169_7.png")).unwrap();
            let card = gorp_core::card_file::decode_card_bytes(&bytes).unwrap();
            let imported = store.import_card(card).unwrap();
            println!(
                "DRAGON fixture bytes={} name={}",
                bytes.len(),
                imported.name
            );
            std::fs::write(card_id_file, &imported.id).unwrap();
            imported.id
        };
        let card = store.read_card(&card_id).unwrap();
        let entry_count = card.book.as_ref().map_or(0, |book| book.entries.len());
        println!(
            "DRAGON card={} entries={entry_count} openings={}",
            card.name,
            card.openings().len()
        );

        let preset = "Reborn2.3.json";
        let raw_preset = std::fs::read_to_string(fixtures.join(preset)).unwrap();
        store
            .doc_put(PRESET_KIND, preset, preset, &raw_preset)
            .unwrap();
        let (card_ok, preset_ok) = tokio::join!(
            async {
                let start = std::time::Instant::now();
                let result =
                    crate::workbench::workbench_init_inner(&store, &card_id, model, None, false)
                        .await
                        .unwrap();
                let failed: Vec<_> = result
                    .profile
                    .review
                    .iter()
                    .filter(|r| !r.pass && r.source != "rejected")
                    .map(|r| (&r.item, &r.note))
                    .collect();
                println!("DRAGON elapsed={:.1?} stages={:?} degraded={:?} failed={failed:?} coverage={:?} openings={}",
                    start.elapsed(), result.ran, result.degraded, result.profile.read_coverage, result.profile.openings.len());
                result.degraded.is_empty()
                    && failed.is_empty()
                    && result
                        .profile
                        .read_coverage
                        .as_ref()
                        .is_some_and(|coverage| {
                            coverage.cataloged_entries == entry_count && coverage.read_entries > 0
                        })
            },
            async {
                let start = std::time::Instant::now();
                let result = match run_preset_workbench_inner(&store, preset, model, None).await {
                    Ok(result) => result,
                    Err(error) => {
                        println!("REBORN failed: {error}");
                        return false;
                    }
                };
                let failed: Vec<_> = result
                    .profile
                    .review
                    .iter()
                    .filter(|r| !r.pass)
                    .map(|r| &r.id)
                    .collect();
                let raw = apply_preset_profile(
                    &store,
                    preset,
                    serde_json::from_str(&raw_preset).unwrap(),
                );
                let effective = gorp_core::preset::Preset::parse(preset, raw).unwrap();
                let macros: Vec<_> = [
                    "gorp_person",
                    "gorp_words",
                    "gorp_hijack",
                    "gorp_paraphrase",
                    "gorp_style",
                ]
                .into_iter()
                .map(|name| (name, effective.uses_macro(name)))
                .collect();
                println!(
                    "REBORN elapsed={:.1?} failed={failed:?} old_tags={:?} macros={macros:?}",
                    start.elapsed(),
                    result.old_tags
                );
                assert_eq!(
                    store.doc_get(PRESET_KIND, preset).unwrap().as_deref(),
                    Some(raw_preset.as_str())
                );
                failed.is_empty() && result.old_tags.is_empty()
            },
        );
        assert!(
            card_ok && preset_ok,
            "workbench acceptance: card={card_ok}, preset={preset_ok}"
        );
    }

    #[tokio::test]
    #[ignore = "plays ten paid DeepSeek turns using previously generated Dragon Raja workbench artifacts"]
    async fn live_dragon_raja_ten_floors() {
        use gorp_core::cardsetup::CardSettings;
        use gorp_core::novel::{self, ExportOptions};
        use gorp_core::preset::{build_prompt, BuildOptions};
        use tokio_util::sync::CancellationToken;

        let (store, path) = dragon_raja_test_store();
        let card_id = std::fs::read_to_string(path.join("card-id.txt")).unwrap();
        let model = "dragon-raja-acceptance";
        let preset_name = "Reborn2.3.json";
        let mut profile = crate::workbench::load_profile(&store, &card_id).unwrap();
        assert!(!profile.analysis.is_empty() && !profile.guidance.write.is_empty());
        let audit_only = std::env::var("GORP_DRAGON_AUDIT_ONLY").as_deref() == Ok("1");
        if !audit_only {
            assert!(profile
                .step_statuses
                .iter()
                .any(|status| status.id == crate::workbench::STEP_REVIEW_FIX
                    && status.state == "success"));
            assert!(profile
                .review
                .iter()
                .all(|item| item.pass || item.source == "rejected"));
        }
        assert!(store
            .doc_get(PRESET_PROFILE_KIND, preset_name)
            .unwrap()
            .is_some());
        assert!(
            profile.sheets.is_none(),
            "playthrough must use the bundled tables"
        );
        store
            .set_setting("active_preset", Some(preset_name))
            .unwrap();
        let preset = crate::features::active_preset(&store).unwrap().unwrap();
        let raw_card = store.read_card(&card_id).unwrap();
        let card = crate::workbench::apply_profile_to_card(&store, &card_id, raw_card);
        let mut write_config = resolve_model_config(&store, model, 16384).unwrap();
        write_config.temperature = 0.75;
        write_config.max_tokens = 32768;
        let mut fill_config = write_config.clone();
        fill_config.temperature = 0.1;
        if audit_only {
            let chat = store
                .list_chats(&card_id)
                .unwrap()
                .into_iter()
                .next()
                .unwrap();
            let history = store.all_messages(&chat.id).unwrap();
            for (index, message) in history.iter().enumerate().filter(|(_, m)| m.role == "user") {
                let prompt = build_prompt(
                    &card,
                    &history[..=index],
                    &BuildOptions {
                        note: Some("【本卡正文要求】".to_owned()),
                        ..Default::default()
                    },
                    Some(&preset),
                );
                let fitted = gorp_core::llm::fit_context_window(
                    &prompt.messages,
                    write_config.context_size,
                    write_config.max_tokens,
                );
                assert!(
                    fitted
                        .iter()
                        .any(|p| p.role == "user" && p.content.contains(&message.content)),
                    "Dragon Raja input lost at seq {}",
                    message.seq
                );
            }
            println!("DRAGON prompt budget verified all persisted player inputs");
            return;
        }

        let player = "沈听澜";
        let persona = "沈听澜，刚收到芝加哥卡塞尔学院烫金录取信的中国新生，血统初评 B 级，序列号不明的青铜与火系言灵仅在极度失温或龙文共鸣时偶发微弱反应。随身带着一只老旧机械怀表和半截炼金银弹壳，性格沉静务实，对学院光鲜表象下的血统分级与秘密保持警惕。";
        let mut settings = CardSettings {
            window: Some(24),
            words_min: Some(650),
            words_max: Some(1050),
            person: Some("first".into()),
            hijack: Some("forbid".into()),
            paraphrase: Some("allow".into()),
            options: Some(true),
            prose_options: Some(false),
            checks: Some(true),
            summary_every: Some(5),
            profile: Some(true),
            max_tokens: Some(32768),
            ..Default::default()
        };
        let chat = match store.list_chats(&card_id).unwrap().into_iter().next() {
            Some(chat) => chat,
            None => {
                let chat = store.create_chat(&card_id, Some("alternate:0")).unwrap();
                if let Some(text) = profile.openings.remove(&chat.opening_id) {
                    let opening = store
                        .all_messages(&chat.id)
                        .unwrap()
                        .into_iter()
                        .find(|message| message.role == "opening")
                        .unwrap();
                    store.update_message(opening.id, Some(&text), None).unwrap();
                }
                chat
            }
        };

        let turns = [
            "开始。我刚乘 CC1000 次特快抵达芝加哥卡塞尔学院，拎着行李站在英灵殿外的雨夜石阶前。让我先遇上原作里的接引人或老生，顺便听到诺玛关于今晚 3E 考试或新生血统复核的广播。",
            "我亮出录取信和血统初评 B 级的档案袋，直接问清楚今晚 3E 考试到底考什么、为什么刚才经过英灵殿时我兜里的炼金银弹壳一直在发烫。",
            "我跟着走进礼堂考场，环视四周的新生与监考教授，找个靠后的位置坐下。当考卷发下来、扩音器里响起那段古怪的龙文咏唱录音时，我记下身体和黄金瞳最直观的反应。",
            "【检定结果：意志，成功】录音里的龙文共鸣像重锤砸在耳膜上，我强压下胸口的躁动，趁着黄金瞳短暂点亮的一瞬间，看清了试卷水印或穹顶浮雕上隐藏的真正纹路。",
            "交卷离开考场后，我没有直接回宿舍，而是被刚才在考场里注意到异常的原作人物叫住——他似乎认出了我兜里那半截炼金银弹壳的制式，我想从他口中套出装备部或执行部的线索。",
            "我们绕开巡逻的戒律部成员，沿着学院后山的石阶往图书馆与装备部边缘走。我故意把话题引到「自由一日」和学院地下冰窖的传闻上，观察对方的反应。",
            "【检定结果：敏捷，失败】地下通道入口的炼金警报突然触发，诺玛的红光扫过走廊。我试图借着石柱掩护避开探测，却慢了一拍，被迫正面撞上赶来的执行部或学生会成员。",
            "面对对方亮出的炼金冷兵器或言灵威压，我没有硬拼，而是把那半截银弹壳抛到灯光下，同时报出刚才在 3E 考卷上看到的龙文编号，赌他们不敢在诺玛监控下直接动手。",
            "对方果然停住了手，把我们带进一间屏蔽了诺玛监听的档案室。我把今晚从 CC1000 次列车到 3E 考试、银弹壳共鸣的所有线索摊开，追问这到底和青铜城还是冰窖里的哪件炼金造物有关。",
            "天快亮时雨停了，钟楼敲响晨钟。我收好那半截不再发烫的银弹壳，接受了这次血统复核后的新评级与去向，看着雾气散去的卡塞尔校园收束这一夜，留一道指向「自由一日」或下次任务的余波。",
        ];
        let previous = store.all_messages(&chat.id).unwrap();
        let completed = previous.iter().filter(|m| m.role == "assistant").count();
        let mut failures = Vec::new();
        for (index, input) in turns.into_iter().enumerate() {
            let floor = index + 1;
            if floor == 6 {
                settings.person = Some("third".into());
                settings.words_min = Some(800);
                settings.words_max = Some(1250);
                settings.paraphrase = Some("forbid".into());
            }
            if index < completed {
                let reply = &previous
                    .iter()
                    .filter(|m| m.role == "assistant")
                    .nth(index)
                    .unwrap()
                    .content;
                let chars = novel::story_text(reply)
                    .chars()
                    .filter(|c| !c.is_whitespace())
                    .count();
                let (min, max) = settings.words();
                if !reply.contains("<contents>")
                    || !reply.contains("</contents>")
                    || !(min as usize..=max as usize).contains(&chars)
                {
                    failures.push(format!("F{floor:02} prose contract: {chars} chars"));
                }
                continue;
            }
            store.save_card_settings(&card_id, &settings).unwrap();
            let sheets = crate::features::resolve_card_sheets(&store, &card_id).unwrap();
            assert!(!sheets.is_empty());
            if store
                .all_messages(&chat.id)
                .unwrap()
                .last()
                .is_none_or(|m| m.role != "user" || m.content != input)
            {
                store.append_user(&chat.id, input).unwrap();
            }
            let history = store.all_messages(&chat.id).unwrap();
            let tables = crate::features::load_memory(&store, &chat.id)
                .unwrap()
                .latest_tables();
            let recent = history
                .iter()
                .rev()
                .take(4)
                .map(|m| m.content.as_str())
                .collect::<Vec<_>>()
                .join("\n");
            let (min, max) = settings.words();
            let words = format!("{min}–{max} 字");
            let person = if floor < 6 {
                "第一人称"
            } else {
                "第三人称"
            };
            let style = if floor < 6 {
                "江南《龙族》式都市奇幻与学院青春质感：冷峻与戏谑交织，突出古奥的青铜、黄金瞳、炼金矩阵、诺玛与龙文威压，兼顾芝加哥雨夜与卡塞尔校园的鲜活细节。"
            } else {
                "贴近沈听澜的第三人称，保留《龙族》式的宏大悲剧底色与冷冽动作描写，突出言灵释放、血统共鸣与学院暗流，不替人物说教。"
            };
            let mut note = format!("【本卡正文要求】\n{}\n\n附带检定结果时按既定成败推进。正文不输出选项、SQL 或工具调用。", profile.guidance.write);
            for (name, fallback) in [
                ("gorp_person", settings.person_note().unwrap_or_default()),
                (
                    "gorp_words",
                    format!("【正文篇幅】<contents> 正文控制在 {words}。"),
                ),
                ("gorp_hijack", settings.hijack_note()),
                ("gorp_paraphrase", settings.paraphrase_note()),
                ("gorp_style", format!("【文风】{style}")),
            ] {
                if !preset.uses_macro(name) {
                    note.push_str("\n\n");
                    note.push_str(&fallback);
                }
            }
            let extra_macros = [
                ("gorp_person", person.to_owned()),
                ("gorp_words", words),
                ("gorp_hijack", settings.hijack_macro().into()),
                ("gorp_paraphrase", settings.paraphrase_macro().into()),
                ("gorp_style", style.into()),
            ]
            .into_iter()
            .map(|(key, value)| (key.into(), value))
            .collect();
            let prompt = build_prompt(
                &card,
                &history,
                &BuildOptions {
                    user_name: player.into(),
                    persona: persona.into(),
                    person: settings.person.clone(),
                    override_words: true,
                    override_hijack: true,
                    note: Some(note),
                    table_context: gorp_core::sheets::for_story(&sheets, &tables, &recent),
                    extra_macros,
                    ..Default::default()
                },
                Some(&preset),
            );
            let joined = prompt
                .messages
                .iter()
                .map(|m| m.content.as_str())
                .collect::<Vec<_>>()
                .join("\n");
            let input_exact = joined.contains(input);
            let input_prefix = joined.contains(&input.chars().take(12).collect::<String>());
            let style_present = joined.contains(style);
            let unresolved = joined.contains("{{gorp_");
            if !input_exact || !style_present || unresolved {
                let issue = format!("F{floor:02} prompt: exact_input={input_exact} input_prefix={input_prefix} style={style_present} unresolved_macros={unresolved}");
                println!("{issue}");
                failures.push(issue);
            }
            println!(
                "F{floor:02} prompt={} activated={} {person}",
                joined.chars().count(),
                prompt.activated.len()
            );
            let outcome = gorp_core::llm::stream_with_tools(
                &write_config,
                &prompt.messages,
                &[],
                CancellationToken::new(),
                |_| {},
            )
            .await
            .unwrap();
            assert_ne!(outcome.finish_reason, "length", "truncated floor {floor}");
            let reply = outcome.text;
            let text = novel::story_text(&reply);
            assert!(!text.trim().is_empty(), "blank prose at floor {floor}");
            let chars = text.chars().filter(|c| !c.is_whitespace()).count();
            if !reply.contains("<contents>")
                || !reply.contains("</contents>")
                || !(min as usize..=max as usize).contains(&chars)
            {
                failures.push(format!("F{floor:02} prose contract: {chars} chars"));
            }
            let message = store.commit_assistant(&chat.id, &reply, None).unwrap();
            let fill = crate::commands::run_due_fill_with_config(
                &store,
                &chat,
                &message,
                &settings,
                &fill_config,
            )
            .await;
            let tables = crate::features::load_memory(&store, &chat.id)
                .unwrap()
                .latest_tables();
            let counts: Vec<_> = tables
                .iter()
                .map(|(name, rows)| (name, rows.len()))
                .collect();
            let changed = match fill {
                Ok(Some((payload, _))) => payload["changed"].as_u64(),
                Ok(None) => None,
                Err(error) => {
                    failures.push(format!("F{floor:02} fill: {error}"));
                    None
                }
            };
            println!("F{floor:02} prose={chars} changed={changed:?} tables={counts:?}");
        }

        let messages = store.all_messages(&chat.id).unwrap();
        assert_eq!(
            messages.iter().filter(|m| m.role == "assistant").count(),
            10
        );
        let options = ExportOptions::default();
        let chapters = novel::chapters_with_options(&messages, &options);
        let floors: Vec<_> = chapters.iter().flat_map(|c| c.floors.iter()).collect();
        assert!(floors.iter().all(|f| !f.user));
        assert!(floors.len() >= 10);
        let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../exports");
        std::fs::create_dir_all(&dir).unwrap();
        let title = "龙族：卡塞尔之夜";
        let stem = format!("龙族_卡塞尔之夜_十楼实测_{}", now());
        let txt = dir.join(format!("{stem}.txt"));
        let epub = dir.join(format!("{stem}.epub"));
        let count =
            novel::write_txt_with_options(&txt, title, player, &messages, &options).unwrap();
        assert_eq!(
            novel::write_epub_with_options(&epub, title, player, &messages, &options).unwrap(),
            count
        );
        let txt_body = std::fs::read_to_string(&txt).unwrap();
        let mut archive = zip::ZipArchive::new(std::fs::File::open(&epub).unwrap()).unwrap();
        let mut mime = String::new();
        use std::io::Read;
        archive
            .by_name("mimetype")
            .unwrap()
            .read_to_string(&mut mime)
            .unwrap();
        assert_eq!(mime, "application/epub+zip");
        let mut xhtml = String::new();
        for index in 1..=count {
            archive
                .by_name(&format!("OEBPS/text/ch{index}.xhtml"))
                .unwrap()
                .read_to_string(&mut xhtml)
                .unwrap();
        }
        for marker in [
            "<think",
            "<UpdateVariable",
            "<JSONPatch",
            "<now_plot",
            "<story",
            "<next",
            "<time",
            "INSERT INTO",
            "{{gorp_",
        ] {
            assert!(!txt_body.contains(marker), "novel includes {marker}");
            assert!(
                !xhtml.contains(&marker.replace('<', "&lt;")),
                "EPUB includes {marker}"
            );
        }
        println!(
            "NOVEL {stem} chapters={count} floors={} findings={failures:?}",
            floors.len()
        );
        assert!(
            failures.is_empty(),
            "playthrough did not meet all acceptance checks: {failures:?}"
        );
    }

    #[tokio::test]
    #[ignore = "uses the configured paid model, in an isolated temporary store"]
    async fn live_workbench_artifact_acceptance() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(dir.path()).unwrap();
        let profile = gorp_core::ModelProfile {
            id: "workbench-acceptance".into(),
            name: "Acceptance".into(),
            kind: "openai".into(),
            endpoint: std::env::var("GORP_LIVE_TEST_URL").expect("set test endpoint"),
            model: std::env::var("GORP_LIVE_TEST_MODEL").expect("set test model"),
            max_tokens: 8192,
            context_size: 131072,
            ..Default::default()
        };
        assert!(std::env::var("GORP_LIVE_TEST_KEY").is_ok_and(|k| !k.trim().is_empty()));
        store.save_profile(&profile).unwrap();
        let model = profile.id.as_str();
        let config = resolve_model_config(&store, model, 2048).unwrap();
        let card = store
            .import_card(json!({
                "spec":"chara_card_v2",
                "data":{"name":"灯塔管理员","description":"林澄负责维护港口灯塔，从不在暴风雨中外出。",
                "first_mes":"<contents>林澄守着停转的灯塔齿轮，问来客是否看见港口的信号灯。</contents>"}
            }))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        let sheet: gorp_core::sheets::Sheet = serde_json::from_value(json!({
            "name":"线索表","ddl":"CREATE TABLE clues (\nrow_id INTEGER PRIMARY KEY,\nclue TEXT\n);",
            "note":"记录已经确认的重要线索。","examples":"INSERT INTO clues (row_id, clue) VALUES (1, '灯塔齿轮停转');",
            "frequency":1
        })).unwrap();
        apply_sheet_workbench_inner(&store, "Fill fixture", vec![sheet], true).unwrap();
        store
            .append_user(&chat.id, "我查看已经停转的齿轮。")
            .unwrap();
        let message = store
            .commit_assistant(
                &chat.id,
                "林澄指着卡在齿轮之间的铜钥匙：这就是灯塔停转的原因。",
                None,
            )
            .unwrap();
        let fill = crate::commands::run_due_fill_with_config(
            &store,
            &chat,
            &message,
            &Default::default(),
            &config,
        )
        .await;
        let fill_ok = match fill {
            Ok(Some((payload, _))) => {
                let changed = payload["changed"].as_u64().unwrap_or(0);
                let memory = crate::features::load_memory(&store, &chat.id).unwrap();
                let has_key = serde_json::to_string(&memory.latest_tables())
                    .unwrap()
                    .contains("铜钥匙");
                println!("AUTO_FILL changed={changed} stored_key={has_key}");
                changed > 0 && has_key
            }
            other => {
                println!("AUTO_FILL failed: {other:?}");
                false
            }
        };
        let preset = "Reborn2.3.json";
        let fixtures =
            std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../测试内容（卡，预设等）");
        let raw_preset = std::fs::read_to_string(fixtures.join(preset)).unwrap();
        let original: Value = serde_json::from_str(&raw_preset).unwrap();
        store
            .doc_put(PRESET_KIND, preset, preset, &raw_preset)
            .unwrap();
        let book = "灯塔档案";
        let book_entries = [
            json!({"id":1,"comment":"旧格式规则","constant":true,"enabled":true,"content":"灯塔由林澄维护，正文使用 <game> 包裹。"}),
            json!({"id":2,"comment":"备用灯","keys":["备用灯"],"enabled":true,"content":"备用灯装在值班室的铁柜里。"}),
        ];
        store.worldbook_write(book, &book_entries).unwrap();
        let source = "林澄负责维护港口灯塔。暴风雨让齿轮停转，林澄不能外出，值班室铁柜存有备用灯。来客可以决定如何调查。";
        let (preset_result, book_result, card_draft, book_draft, sheets) = tokio::join!(
            run_preset_workbench_inner(&store, preset, model, None),
            run_book_workbench_inner(&store, book, model, None),
            create_from_source_inner(&store, "card", "灯塔管理员林澄", source, model, None, false),
            create_from_source_inner(&store, "worldbook", "港口灯塔", source, model, None, false),
            run_sheet_workbench_inner(
                &store,
                None,
                model,
                Some(card.id.clone()),
                Some(book.into()),
                None
            ),
        );
        let mut failures = Vec::new();
        if !fill_ok {
            failures.push("automatic fill");
        }
        match preset_result {
            Ok(result) => {
                let applied = apply_preset_profile(&store, preset, original.clone());
                let parse = gorp_core::preset::Preset::parse(preset, applied).is_ok();
                let source_unchanged = store.doc_get(PRESET_KIND, preset).unwrap().as_deref()
                    == Some(raw_preset.as_str());
                let failed: Vec<_> = result
                    .profile
                    .review
                    .iter()
                    .filter(|r| !r.pass)
                    .map(|r| &r.id)
                    .collect();
                println!("PRESET parses={parse} source_unchanged={source_unchanged} old_tags={:?} failed_checks={failed:?}", result.old_tags);
                if !parse || !source_unchanged || !failed.is_empty() {
                    failures.push("preset");
                }
            }
            Err(e) => {
                println!("PRESET failed: {e}");
                failures.push("preset");
            }
        }
        match book_result {
            Ok(result) => {
                let source = store.worldbook_read(book).unwrap().unwrap();
                let effective = apply_worldbook_profile(&store, book, parse_world_entries(&source));
                let untouched = effective
                    .iter()
                    .any(|e| e.content == "备用灯装在值班室的铁柜里。");
                println!(
                    "BOOK entries={} old_tags={:?} untouched={untouched}",
                    effective.len(),
                    result.old_tags
                );
                if !result.old_tags.is_empty() || !untouched {
                    failures.push("worldbook edit");
                }
            }
            Err(e) => {
                println!("BOOK failed: {e}");
                failures.push("worldbook edit");
            }
        }
        match book_draft {
            Ok(draft) => {
                let entries = draft
                    .entries
                    .iter()
                    .map(|entry| serde_json::to_value(entry).unwrap())
                    .collect::<Vec<_>>();
                store.worldbook_write(&draft.name, &entries).unwrap();
                let read =
                    parse_world_entries(&store.worldbook_read(&draft.name).unwrap().unwrap());
                let constants = read.iter().filter(|e| e.constant).count();
                println!("NEW_BOOK entries={} constant={constants}", read.len());
                if read.len() != entries.len() || constants == 0 {
                    failures.push("new worldbook");
                }
            }
            Err(e) => {
                println!("NEW_BOOK failed: {e}");
                failures.push("new worldbook");
            }
        }
        match sheets {
            Ok(draft) => {
                apply_sheet_workbench_inner(&store, &draft.name, draft.sheets, true).unwrap();
                let saved = crate::features::active_sheets(&store).unwrap();
                let examples_ok = saved
                    .iter()
                    .filter(|s| {
                        let result =
                            gorp_core::sheets::apply_sql(&saved, &Default::default(), &s.examples);
                        result.failures.is_empty() && result.changed > 0
                    })
                    .count();
                let periodic = saved.iter().any(|s| {
                    s.periodic && s.schema().is_ok_and(|schema| schema.table == "chronicle")
                });
                println!(
                    "SHEETS count={} example_sql_ok={examples_ok} periodic_chronicle={periodic}",
                    saved.len()
                );
                if !(3..=8).contains(&saved.len()) || saved.len() != examples_ok || !periodic {
                    failures.push("sheets");
                }
            }
            Err(e) => {
                println!("SHEETS failed: {e}");
                failures.push("sheets");
            }
        }
        match card_draft {
            Ok(draft) => {
                let id = store.import_card(draft.card_raw.unwrap()).unwrap().id;
                let read = store.read_card(&id).unwrap();
                let ready = !read.description.is_empty()
                    && !read.personality.is_empty()
                    && !read.scenario.is_empty()
                    && !read.first_mes.is_empty();
                println!(
                    "NEW_CARD ready={ready} opening_chars={} entries={}",
                    read.first_mes.chars().count(),
                    read.book.as_ref().map_or(0, |b| b.entries.len())
                );
                if !ready {
                    failures.push("new card");
                }
                match trial_run_inner(&store, model, Some(&id), None, Some("备用灯在哪？")).await
                {
                    Ok(trial) => {
                        let length = trial.reply.chars().count();
                        let failed: Vec<_> = trial
                            .checks
                            .iter()
                            .filter(|c| !c.pass)
                            .map(|c| &c.id)
                            .collect();
                        println!("TRIAL chars={length} failed_checks={failed:?}");
                        if !(180..=360).contains(&length) || !failed.is_empty() {
                            failures.push("trial");
                        }
                    }
                    Err(e) => {
                        println!("TRIAL failed: {e}");
                        failures.push("trial");
                    }
                }
            }
            Err(e) => {
                println!("NEW_CARD failed: {e}");
                failures.push("new card");
            }
        }
        match crate::workbench::workbench_init_inner(&store, &card.id, model, None, true).await {
            Ok(result) => {
                let resumed =
                    crate::workbench::workbench_init_inner(&store, &card.id, model, None, false)
                        .await
                        .unwrap();
                println!(
                    "CARD_INIT ran={:?} degraded={:?} resume_ran={:?}",
                    result.ran, result.degraded, resumed.ran
                );
                if !result.degraded.is_empty() || !resumed.ran.is_empty() {
                    failures.push("card initialization");
                }
            }
            Err(e) => {
                println!("CARD_INIT failed: {e}");
                failures.push("card initialization");
            }
        }
        assert!(
            failures.is_empty(),
            "artifact acceptance failures: {failures:?}"
        );
    }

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
        let prof = profiles
            .first()
            .expect("no configured model profile in dev.gorp.desktop");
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

        println!(
            "\n--- [LIVE WORLDBOOK] web_used={} used_skills={:?} entries={} ---",
            wb.web_used,
            wb.used_skills,
            wb.entries.len()
        );
        println!("ANALYSIS:\n{}", wb.analysis);
        let constant_count = wb.entries.iter().filter(|e| e.constant).count();
        let selective_count = wb
            .entries
            .iter()
            .filter(|e| e.selective && !e.secondary_keys.is_empty())
            .count();
        let single_char_keys: Vec<String> = wb
            .entries
            .iter()
            .filter(|e| !e.constant)
            .flat_map(|e| e.keys.iter().filter(|k| k.chars().count() == 1).cloned())
            .collect();
        for (i, e) in wb.entries.iter().enumerate() {
            println!(
                "  #{i} [{}] const={} sel={} keys={:?} sec={:?} pos={} len={}",
                e.comment,
                e.constant,
                e.selective,
                e.keys,
                e.secondary_keys,
                e.position,
                e.content.chars().count()
            );
        }
        println!("AUDIT: constant={constant_count}, selective={selective_count}, single_char_keys={single_char_keys:?}");
        assert!(wb.entries.len() >= 3, "expected >=3 entries");
        assert!(constant_count >= 1, "expected >=1 constant entry");
        assert!(
            single_char_keys.is_empty(),
            "single-char keys found: {single_char_keys:?}"
        );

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

        println!(
            "\n--- [LIVE CARD] used_skills={:?} entries={} ---",
            card_draft.used_skills,
            card_draft.entries.len()
        );
        println!("ANALYSIS:\n{}", card_draft.analysis);
        let raw = card_draft.card_raw.expect("card_raw missing");
        let first_mes = raw["data"]["first_mes"].as_str().unwrap_or_default();
        println!(
            "FIRST_MES ({} chars):\n{}",
            first_mes.chars().count(),
            first_mes
        );
        assert!(!raw["data"]["description"]
            .as_str()
            .unwrap_or_default()
            .is_empty());
        assert!(!raw["data"]["personality"]
            .as_str()
            .unwrap_or_default()
            .is_empty());
        assert!(!raw["data"]["scenario"]
            .as_str()
            .unwrap_or_default()
            .is_empty());
        assert!(first_mes.chars().count() >= 80, "first_mes too short");

        // Verify the generated Chara Card V2 imports cleanly into a fresh temp Store
        let tmp = tempfile::tempdir().unwrap();
        let tmp_store = Store::open(tmp.path()).unwrap();
        let imported = tmp_store
            .import_card(raw.clone())
            .expect("import generated card v2 failed");
        println!(
            "IMPORTED CARD OK: id={} name={}",
            imported.id, imported.name
        );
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
        println!(
            "\n--- [LIVE TRIAL RUN] elapsed={}ms checks={:?} ---",
            trial.elapsed_ms, trial.checks
        );
        println!("TRIAL REPLY:\n{}", trial.reply);
        assert!(
            trial.checks.iter().all(|c| c.pass),
            "trial checks failed: {:?}",
            trial.checks
        );
    }

    #[tokio::test]
    #[ignore = "live API 4-scenario prompt benchmark exporting artifacts for blind subagent review"]
    async fn live_api_prompt_benchmark() {
        let appdata = std::env::var("APPDATA").expect("APPDATA missing");
        let live_dir = std::path::PathBuf::from(appdata).join("dev.gorp.desktop");
        let live_store = Store::open(live_dir).expect("open live store");
        let profiles = live_store.profiles().expect("list profiles");
        let prof = profiles
            .first()
            .expect("no configured model profile in dev.gorp.desktop");

        let out_dir = std::env::var("GORP_BENCH_OUT_DIR")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|_| std::env::temp_dir().join("gorp-prompt-bench"));
        std::fs::create_dir_all(&out_dir).expect("create bench out dir");
        println!(
            "=== Benchmark profile: {} ({}) | out_dir={} ===",
            prof.name,
            prof.model,
            out_dir.display()
        );

        // 场景 A：复杂多势力分层世界书新建
        let path_a = out_dir.join("scene_a_worldbook.md");
        if !path_a.exists() {
            let src_a = "架空高原铁道城邦「霜轨站」：建在海拔四千米的永冻山口，靠地热锅炉与高压蒸汽铁轨维系生命线。\
            三大势力：垄断燃料配额与铁道通行的「寒炉铁路局」、在雪线外护送商队并私藏旧地图的「踏雪驿盟」、\
            以及主张拆毁旧地热井的底层技工组织「停汽派」。\
            核心禁忌：每逢暴风雪警报拉响，所有列车必须在三十分钟内驶入避雪洞，否则车厢气压阀会冻裂引发全车失温。";
            let res_a = create_from_source_inner(
                &live_store,
                "worldbook",
                "霜轨站世界书",
                src_a,
                &prof.id,
                None,
                false,
            )
            .await
            .expect("Scene A failed");
            let mut md_a = format!(
            "# 场景 A：复杂分层世界书新建（霜轨站世界书）\n\n## 原始输入素材\n{src_a}\n\n## 模型自主调用 Skill\n{:?}\n\n## 构建分析\n{}\n\n## 生成条目（共 {} 条）\n",
            res_a.used_skills, res_a.analysis, res_a.entries.len()
        );
            for (i, e) in res_a.entries.iter().enumerate() {
                md_a.push_str(&format!(
                "\n### #{i} {}\n- constant: `{}` | selective: `{}` | position: `{}` | order: `{}`\n- keys: `{:?}` | secondaryKeys: `{:?}`\n\n{}\n",
                e.comment, e.constant, e.selective, e.position, e.insertion_order, e.keys, e.secondary_keys, e.content
            ));
            }
            std::fs::write(&path_a, &md_a).unwrap();
            println!(
                "Scene A OK: skills={:?} entries={}",
                res_a.used_skills,
                res_a.entries.len()
            );
        } else {
            println!("Scene A skipped (already exists)");
        }

        // 场景 B：强个性角色卡新建 + 试跑 1 轮
        let path_b = out_dir.join("scene_b_card_trial.md");
        if !path_b.exists() {
            let src_b = "角色：顾青衡，霜轨站三号调度塔的值班总调度员，右手缺了半截小指，总习惯把怀表链绕在手腕上听咔哒声。\
            性格表面死板较真、开口就挑流程毛病，实则把每趟车上活人的命看得比铁路局规章重，绝不为了省煤抛弃滞留车厢。\
            开局场景：暴风雪警报还有十二分钟就截止封洞，调度台红灯狂闪，一列本该停运的货客混编车正顶着黑雪强行进站，无线电里只传来断断续续的求救杂音。";
            let res_b = create_from_source_inner(
                &live_store,
                "card",
                "顾青衡",
                src_b,
                &prof.id,
                None,
                false,
            )
            .await
            .expect("Scene B create failed");
            let raw_b = res_b.card_raw.clone().expect("Scene B card_raw missing");
            let trial_b = trial_run_inner(
            &live_store,
            &prof.id,
            None,
            Some(&raw_b),
            Some("我推开调度塔铁门，浑身带雪地拍在控制台边上，盯着那盏狂闪的红灯问他要不要放三号岔道。"),
        )
        .await
        .expect("Scene B trial failed");
            let data_b = &raw_b["data"];
            let mut md_b = format!(
            "# 场景 B：强个性角色卡新建 + 试跑 1 轮（顾青衡）\n\n## 原始输入素材\n{src_b}\n\n## 模型自主调用 Skill\n{:?}\n\n## 构建分析\n{}\n\n## 主卡四段\n- **description**:\n{}\n\n- **personality**:\n{}\n\n- **scenario**:\n{}\n\n- **first_mes** ({} 字):\n{}\n\n## 内置世界书（{} 条）\n",
            res_b.used_skills,
            res_b.analysis,
            data_b["description"].as_str().unwrap_or_default(),
            data_b["personality"].as_str().unwrap_or_default(),
            data_b["scenario"].as_str().unwrap_or_default(),
            data_b["first_mes"].as_str().unwrap_or_default().chars().count(),
            data_b["first_mes"].as_str().unwrap_or_default(),
            res_b.entries.len()
        );
            for (i, e) in res_b.entries.iter().enumerate() {
                md_b.push_str(&format!(
                "\n### #{i} {}\n- constant: `{}` | selective: `{}` | keys: `{:?}` | sec: `{:?}`\n\n{}\n",
                e.comment, e.constant, e.selective, e.keys, e.secondary_keys, e.content
            ));
            }
            md_b.push_str(&format!(
                "\n## 试跑 1 轮结果（{}ms）\n- 程序体检: `{:?}`\n\n{}\n",
                trial_b.elapsed_ms, trial_b.checks, trial_b.reply
            ));
            std::fs::write(&path_b, &md_b).unwrap();
            println!(
                "Scene B OK: skills={:?} entries={} trial_checks={:?}",
                res_b.used_skills,
                res_b.entries.len(),
                trial_b.checks
            );
        } else {
            println!("Scene B skipped (already exists)");
        }

        // 场景 C：真实老预设无损改造（从测试目录读 Reborn2.3.json 到临时 Store，绝不碰生产库）
        let fixture_preset = std::path::PathBuf::from(
            r"C:\Users\Laptop\Desktop\AI\GORP\测试内容（卡，预设等）\Reborn2.3.json",
        );
        if fixture_preset.exists() {
            let tmp = tempfile::tempdir().unwrap();
            let tmp_store = Store::open(tmp.path()).unwrap();
            // 把模型 profile 元数据写入临时 store（key 从系统凭据库按 profile.id 读取）
            tmp_store.save_profile(prof).unwrap();
            let preset_raw = std::fs::read_to_string(&fixture_preset).unwrap();
            tmp_store
                .doc_put(PRESET_KIND, "Reborn2.3", "Reborn2.3", &preset_raw)
                .unwrap();
            let res_c = run_preset_workbench_inner(
                &tmp_store,
                "Reborn2.3",
                &prof.id,
                Some("请先按需调用 read_skill 查阅 lossless-refactor 与 tags-regex，做无损标签统一与冲突清理，保留小众自定义标签与原设文风。"),
            )
            .await
            .expect("Scene C preset refactor failed");
            let md_c = format!(
                "# 场景 C：真实老预设无损改造（Reborn2.3）\n\n## 原始统计\n- 提示词条目数: {}\n- 正则条目数: {}\n- 改造后残留旧核心标签: {:?}\n\n## 结构分析\n{}\n\n## 提示词改动清单（{} 项）\n```json\n{}\n```\n\n## 正则改动清单（{} 项）\n```json\n{}\n```\n",
                res_c.prompts_count,
                res_c.regex_count,
                res_c.old_tags,
                res_c.profile.analysis,
                res_c.profile.prompt_edits.as_array().map(|a| a.len()).unwrap_or(0),
                serde_json::to_string_pretty(&res_c.profile.prompt_edits).unwrap_or_default(),
                res_c.profile.regex_edits.as_array().map(|a| a.len()).unwrap_or(0),
                serde_json::to_string_pretty(&res_c.profile.regex_edits).unwrap_or_default(),
            );
            std::fs::write(out_dir.join("scene_c_preset_refactor.md"), &md_c).unwrap();
            println!("Scene C OK: old_tags={:?}", res_c.old_tags);
        }

        // 场景 D：带数值/检定/悬疑机制的复杂角色卡新建
        let src_d = "角色：白鸦，雾港黑市法医兼解剖学讲师，擅长从尸检细节倒推案发时间与凶器特征（推理与感知极强，但体格偏弱、不擅长正面搏斗）。\
            核心玩法：带有六维属性与风险检定（调查取证、尸检推理、黑市交涉），需要追踪线索进度与势力信任度。\
            开局场景：凌晨两点的解剖室停电，备用油灯下躺着一具口袋里塞着半张铁路局通行证的无名尸体，窗外传来重靴踩碎积水的脚步声。";
        let res_d = create_from_source_inner(
            &live_store,
            "card",
            "白鸦",
            src_d,
            &prof.id,
            Some("请重点体现六维属性克制、检定玩法与悬疑张力，可按需查阅 sheets-mechanics / mvu-variables / card-design / opening-craft。"),
            false,
        )
        .await
        .expect("Scene D failed");
        let raw_d = res_d.card_raw.clone().expect("Scene D card_raw missing");
        let data_d = &raw_d["data"];
        let mut md_d = format!(
            "# 场景 D：带数值/检定机制的复杂角色卡新建（白鸦）\n\n## 原始输入素材\n{src_d}\n\n## 模型自主调用 Skill\n{:?}\n\n## 构建分析\n{}\n\n## 主卡四段\n- **description**:\n{}\n\n- **personality**:\n{}\n\n- **scenario**:\n{}\n\n- **first_mes** ({} 字):\n{}\n\n## 内置世界书（{} 条）\n",
            res_d.used_skills,
            res_d.analysis,
            data_d["description"].as_str().unwrap_or_default(),
            data_d["personality"].as_str().unwrap_or_default(),
            data_d["scenario"].as_str().unwrap_or_default(),
            data_d["first_mes"].as_str().unwrap_or_default().chars().count(),
            data_d["first_mes"].as_str().unwrap_or_default(),
            res_d.entries.len()
        );
        for (i, e) in res_d.entries.iter().enumerate() {
            md_d.push_str(&format!(
                "\n### #{i} {}\n- constant: `{}` | selective: `{}` | keys: `{:?}` | sec: `{:?}`\n\n{}\n",
                e.comment, e.constant, e.selective, e.keys, e.secondary_keys, e.content
            ));
        }
        std::fs::write(out_dir.join("scene_d_mechanics_card.md"), &md_d).unwrap();
        println!(
            "Scene D OK: skills={:?} entries={}",
            res_d.used_skills,
            res_d.entries.len()
        );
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
        assert_eq!(
            v2["data"]["character_book"]["entries"]
                .as_array()
                .unwrap()
                .len(),
            2
        );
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
        let temp_root = std::env::temp_dir().join(format!("gorp-3way-wb-{}", uuid::Uuid::new_v4()));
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
            book_wb
                .profile
                .book_edits
                .as_array()
                .map(Vec::len)
                .unwrap_or(0),
            book_wb.profile.review.iter().filter(|r| r.pass).count(),
            book_wb.profile.review.len(),
        );

        // 3) 导入真实卡【怪谈社】并单独过【角色卡工作台】（与预设解耦）
        let card_bytes = std::fs::read(fixture_dir.join("微信图片_20261104084728_180_7.png"))
            .expect("read 怪谈社");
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
            let stripped = gorp_core::sheets::strip_table_edits(&gorp_core::mvu::strip(&raw_reply));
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

    #[tokio::test]
    #[ignore = "live assembled playtest: refactored card (怪谈社) + refactored preset (Reborn2.3) using local profile"]
    async fn live_assembled_card_preset_playtest() {
        use std::collections::HashMap;
        use std::time::Instant;

        let appdata = std::env::var("APPDATA").expect("APPDATA missing");
        let live_dir = std::path::PathBuf::from(appdata).join("dev.gorp.desktop");
        let live_store = Store::open(live_dir).expect("open live store");
        let profiles = live_store.profiles().expect("list profiles");
        let prof = profiles
            .first()
            .expect("no configured model profile in dev.gorp.desktop");

        let out_path = std::env::var("GORP_ASSEMBLY_OUT")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|_| std::env::temp_dir().join("gorp-assembly-playtest.md"));
        if let Some(parent) = out_path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }

        let fixture_dir =
            std::path::PathBuf::from(r"C:\Users\Laptop\Desktop\AI\GORP\测试内容（卡，预设等）");
        let temp_root =
            std::env::temp_dir().join(format!("gorp-assembled-playtest-{}", uuid::Uuid::new_v4()));
        let store = Store::open(temp_root.clone()).expect("open temp store");
        store
            .save_profile(prof)
            .expect("save profile metadata to temp store");

        let mut md = format!(
            "# 改造后角色卡 + 改造后预设 真实组装试跑报告\n\n- 模型配置: `{} ({})`\n- 预设: `Reborn2.3.json`\n- 角色卡: `怪谈社 (微信图片_20261104084728_180_7.png)`\n\n",
            prof.name, prof.model
        );

        // 1) 预设工作台改造 Reborn2.3.json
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
        let preset_wb = run_preset_workbench_inner(&store, preset_name, &prof.id, None)
            .await
            .expect("preset workbench failed");
        let preset_sec = t0.elapsed().as_secs_f64();
        println!(
            "[1/3 PRESET] {:.1}s | old_tags: {:?} -> {:?} | prompt_edits={} | regex_edits={}",
            preset_sec,
            old_preset_tags,
            preset_wb.old_tags,
            preset_wb
                .profile
                .prompt_edits
                .as_array()
                .map(Vec::len)
                .unwrap_or(0),
            preset_wb
                .profile
                .regex_edits
                .as_array()
                .map(Vec::len)
                .unwrap_or(0),
        );
        md.push_str(&format!(
            "## 1. 预设工作台改造（Reborn2.3，{:.1}s）\n- 旧核心标签: `{:?}` → `{:?}`\n- 提示词改动: {} 项 | 正则改动: {} 项\n\n### 结构分析\n{}\n\n",
            preset_sec,
            old_preset_tags,
            preset_wb.old_tags,
            preset_wb.profile.prompt_edits.as_array().map(Vec::len).unwrap_or(0),
            preset_wb.profile.regex_edits.as_array().map(Vec::len).unwrap_or(0),
            preset_wb.profile.analysis,
        ));

        // 2) 角色卡工作台 5 步改造 怪谈社
        let card_bytes = std::fs::read(fixture_dir.join("微信图片_20261104084728_180_7.png"))
            .expect("read 怪谈社");
        let raw_card = gorp_core::card_file::decode_card_bytes(&card_bytes).expect("decode card");
        let imported = store.import_card(raw_card).expect("import card");
        let t1 = Instant::now();
        let card_wb =
            crate::workbench::workbench_init_inner(&store, &imported.id, &prof.id, None, true)
                .await
                .expect("card workbench failed");
        let card_sec = t1.elapsed().as_secs_f64();
        println!(
            "[2/3 CARD (怪谈社)] {:.1}s | degraded={:?} | book_edits={} | regex_edits={} | openings={} | sheets={}",
            card_sec,
            card_wb.degraded,
            card_wb.profile.book.as_array().map(Vec::len).unwrap_or(0),
            card_wb.profile.regex.as_array().map(Vec::len).unwrap_or(0),
            card_wb.profile.openings.len(),
            card_wb.profile.sheets.as_ref().map(Vec::len).unwrap_or(0),
        );
        md.push_str(&format!(
            "## 2. 角色卡工作台改造（{}，{:.1}s）\n- 降级步骤: `{:?}`\n- 世界书改动: {} 项 | 正则改动: {} 项 | 开场白改写: {} 条 | 表格: {} 张\n- 正文阶段指导摘录: {}\n\n",
            imported.name,
            card_sec,
            card_wb.degraded,
            card_wb.profile.book.as_array().map(Vec::len).unwrap_or(0),
            card_wb.profile.regex.as_array().map(Vec::len).unwrap_or(0),
            card_wb.profile.openings.len(),
            card_wb.profile.sheets.as_ref().map(Vec::len).unwrap_or(0),
            truncate_chars_with_note(&card_wb.profile.guidance.write, 300),
        ));

        // 3) 真实组装（改造后角色卡 + 改造后预设 + 合并正则）并实跑 2 轮对话
        let eff_preset = crate::features::active_preset(&store)
            .expect("active_preset")
            .expect("preset present");
        let raw_loaded = store.read_card(&imported.id).expect("read_card");
        let eff_card = crate::workbench::apply_profile_to_card(&store, &imported.id, raw_loaded);
        let chat = store.create_chat(&imported.id, None).expect("create_chat");
        let chat_cfg = resolve_model_config(&store, &prof.id, 4096).expect("resolve chat_cfg");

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

        md.push_str(&format!(
            "## 3. 组装后实机对话（合并正则共 {} 条）\n",
            combined_rx.len()
        ));

        let turns = [
            "我推开旧校舍三楼怪谈社活动室的门，向白川绮罗香打招呼，问她今晚的社团活动准备讲什么怪谈。",
            "我在旧沙发上坐下，表示愿意听她讲第一个怪谈，同时留意桌上的老旧笔记本。",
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
            let total_prompt_chars: usize = built
                .messages
                .iter()
                .map(|m| m.content.chars().count())
                .sum();
            let t_turn = Instant::now();
            let raw_reply = gorp_core::llm::stream_model(
                &chat_cfg,
                &built.messages,
                tokio_util::sync::CancellationToken::new(),
                |_| {},
            )
            .await
            .expect("live turn failed");
            let turn_sec = t_turn.elapsed().as_secs_f64();

            let stripped = gorp_core::sheets::strip_table_edits(&gorp_core::mvu::strip(&raw_reply));
            // placement=2 (AI 输出显示渲染)
            let rendered_display =
                gorp_core::regex_scripts::apply(&stripped, &combined_rx, 2, 0, false);
            // placement=2 prompt_only=true (回传 AI 历史清理)
            let rendered_prompt =
                gorp_core::regex_scripts::apply(&stripped, &combined_rx, 2, 0, true);

            let leftover = leftover_old_tags(&raw_reply);
            let has_contents =
                raw_reply.contains("<contents>") && raw_reply.contains("</contents>");
            let has_thinkings =
                raw_reply.contains("<thinkings>") && raw_reply.contains("</thinkings>");
            let has_summarys =
                raw_reply.contains("<summarys>") && raw_reply.contains("</summarys>");
            let has_options = raw_reply.contains("<options>") && raw_reply.contains("</options>");
            let has_plans = raw_reply.contains("<plans>");
            let raw_think_leaked_in_display = rendered_display.contains("<thinkings>")
                || rendered_display.contains("<think_nya~>");
            let think_stripped_for_prompt = !rendered_prompt.contains("<thinkings>")
                && !rendered_prompt.contains("<think_nya~>");

            println!(
                "[TURN {}] {:.1}s | prompt={}字({}条) | raw={}字 | <contents>={} <thinkings>={} <summarys>={} <options>={} <plans>={} | old={:?} | display_think_leak={} | prompt_think_clean={}",
                i + 1,
                turn_sec,
                total_prompt_chars,
                built.messages.len(),
                raw_reply.chars().count(),
                has_contents,
                has_thinkings,
                has_summarys,
                has_options,
                has_plans,
                leftover,
                raw_think_leaked_in_display,
                think_stripped_for_prompt,
            );

            md.push_str(&format!(
                "\n### Turn {}（{:.1}s，组装 Prompt {} 条 / {} 字）\n\
                - 玩家输入：{user_msg}\n\
                - 标签闭合：`<contents>`={} | `<thinkings>`={} | `<summarys>`={} | `<options>`={} | 凭空`<plans>`={}\n\
                - 残留旧标签：`{:?}`\n\
                - 正则链路检查：前端显示裸露思考标签={} | 回传历史已清理思考标签={}\n\n\
                #### 原始模型输出（{} 字）\n```text\n{}\n```\n\n\
                #### 合并正则前端显示渲染后（{} 字）\n```html\n{}\n```\n",
                i + 1,
                turn_sec,
                built.messages.len(),
                total_prompt_chars,
                has_contents,
                has_thinkings,
                has_summarys,
                has_options,
                has_plans,
                leftover,
                raw_think_leaked_in_display,
                think_stripped_for_prompt,
                raw_reply.chars().count(),
                raw_reply,
                rendered_display.chars().count(),
                rendered_display,
            ));

            store
                .commit_assistant(&chat.id, &stripped, None)
                .expect("commit_assistant");
        }

        std::fs::write(&out_path, &md).expect("write playtest report");
        println!("PLAYTEST REPORT WRITTEN TO: {}", out_path.display());

        drop(store);
        let _ = std::fs::remove_dir_all(temp_root);
    }

    #[tokio::test]
    #[ignore = "live 10-floor realistic user playtest: RP, POV switching, word-length control, dice/checks, MVU, regex rendering"]
    async fn live_10_turn_real_user_playtest() {
        use std::sync::Mutex;
        use std::time::Instant;

        struct PlaytestDispatcher {
            dice_calls: Mutex<Vec<String>>,
        }
        impl crate::agent::ToolDispatcher for PlaytestDispatcher {
            fn plugin_tool<'a>(
                &'a self,
                _plugin_id: &str,
                _tool_name: &str,
                _args: &Value,
                _chat_id: &str,
            ) -> std::pin::Pin<Box<dyn std::future::Future<Output = String> + Send + 'a>>
            {
                Box::pin(async { "不可用".into() })
            }
            fn roll_dice(&self, expression: &str) -> String {
                let expr = if expression.trim().is_empty() {
                    "1d100"
                } else {
                    expression.trim()
                };
                let out = match gorp_core::dice::roll(expr) {
                    Ok(r) => format!("{expr} = {}", r.total),
                    Err(e) => format!("掷骰失败：{e}"),
                };
                if let Ok(mut list) = self.dice_calls.lock() {
                    list.push(out.clone());
                }
                out
            }
            fn list_book(&self, _args: &Value) -> String {
                "不可用".into()
            }
            fn read_entries(&self, _args: &Value) -> String {
                "不可用".into()
            }
            fn search_book(&self, _args: &Value) -> String {
                "不可用".into()
            }
            fn read_variables(&self, _args: &Value) -> String {
                "不可用".into()
            }
            fn recall_history(&self, _args: &Value) -> String {
                "不可用".into()
            }
            fn web_search_runtime(&self) -> crate::webtools::WebSearchRuntime {
                crate::webtools::WebSearchRuntime::default()
            }
            fn read_skill(&self, _args: &Value) -> String {
                "不可用".into()
            }
        }

        fn extract_contents(raw: &str) -> String {
            if let Some(s) = raw.find("<contents>") {
                let rest = &raw[s + "<contents>".len()..];
                if let Some(e) = rest.find("</contents>") {
                    return rest[..e].trim().to_owned();
                }
            }
            raw.trim().to_owned()
        }

        fn count_substr(haystack: &str, needle: &str) -> usize {
            haystack.matches(needle).count()
        }

        let appdata = std::env::var("APPDATA").expect("APPDATA missing");
        let live_dir = std::path::PathBuf::from(appdata).join("dev.gorp.desktop");
        let live_store = Store::open(live_dir).expect("open live store");
        let profiles = live_store.profiles().expect("list profiles");
        let prof = profiles
            .first()
            .expect("no configured model profile in dev.gorp.desktop");

        let out_path = std::env::var("GORP_PLAYTEST_OUT")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|_| std::env::temp_dir().join("gorp-10-floor-playtest.md"));
        let cache_dir = std::env::var("GORP_PLAYTEST_CACHE")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|_| std::env::temp_dir().join("gorp-10-floor-cache"));
        let _ = std::fs::create_dir_all(&cache_dir);
        if let Some(parent) = out_path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }

        let fixture_dir =
            std::path::PathBuf::from(r"C:\Users\Laptop\Desktop\AI\GORP\测试内容（卡，预设等）");
        let temp_root = std::env::temp_dir().join(format!("gorp-10floor-{}", uuid::Uuid::new_v4()));
        let store = Store::open(temp_root.clone()).expect("open temp store");
        store.save_profile(prof).expect("save profile metadata");

        // 1) 加载或生成缓存的改造预设 Reborn2.3
        let preset_name = "Reborn2.3.json";
        let preset_raw_text =
            std::fs::read_to_string(fixture_dir.join(preset_name)).expect("read preset");
        store
            .doc_put(PRESET_KIND, preset_name, preset_name, &preset_raw_text)
            .expect("store preset");
        store
            .set_setting("active_preset", Some(preset_name))
            .expect("set active_preset");

        let preset_cache = cache_dir.join("reborn23_preset_profile.json");
        if preset_cache.exists() {
            let cached = std::fs::read_to_string(&preset_cache).unwrap();
            store
                .doc_put(PRESET_PROFILE_KIND, preset_name, preset_name, &cached)
                .unwrap();
            println!("[CACHE] Loaded refactored Reborn2.3 preset profile");
        } else {
            let t0 = Instant::now();
            let pwb = run_preset_workbench_inner(&store, preset_name, &prof.id, None)
                .await
                .expect("preset workbench failed");
            std::fs::write(
                &preset_cache,
                serde_json::to_string_pretty(&pwb.profile).unwrap(),
            )
            .unwrap();
            println!(
                "[PRESET] Refactored Reborn2.3 in {:.1}s",
                t0.elapsed().as_secs_f64()
            );
        }

        // 2) 加载或生成缓存的改造角色卡 怪谈社
        let card_bytes = std::fs::read(fixture_dir.join("微信图片_20261104084728_180_7.png"))
            .expect("read 怪谈社");
        let raw_card = gorp_core::card_file::decode_card_bytes(&card_bytes).expect("decode card");
        let imported = store.import_card(raw_card).expect("import card");

        let card_cache = cache_dir.join("guaitanshe_card_profile.json");
        let card_profile: crate::workbench::CardProfile = if card_cache.exists() {
            let cached = std::fs::read_to_string(&card_cache).unwrap();
            let cp: crate::workbench::CardProfile = serde_json::from_str(&cached).unwrap();
            store
                .doc_put(
                    "workbench_profile",
                    &imported.id,
                    &imported.id,
                    &serde_json::to_string(&cp).unwrap(),
                )
                .unwrap();
            println!("[CACHE] Loaded refactored 怪谈社 card profile");
            cp
        } else {
            let t1 = Instant::now();
            let cwb =
                crate::workbench::workbench_init_inner(&store, &imported.id, &prof.id, None, true)
                    .await
                    .expect("card workbench failed");
            std::fs::write(
                &card_cache,
                serde_json::to_string_pretty(&cwb.profile).unwrap(),
            )
            .unwrap();
            println!(
                "[CARD] Refactored 怪谈社 in {:.1}s",
                t1.elapsed().as_secs_f64()
            );
            cwb.profile
        };

        let eff_preset = crate::features::active_preset(&store)
            .expect("active_preset")
            .expect("preset present");
        let raw_loaded = store.read_card(&imported.id).expect("read_card");
        let eff_card = crate::workbench::apply_profile_to_card(&store, &imported.id, raw_loaded);
        let chat = store.create_chat(&imported.id, None).expect("create_chat");
        let chat_cfg = resolve_model_config(&store, &prof.id, 4096).expect("resolve chat_cfg");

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

        // 初始化 MVU stat_data（若卡内有 InitVar）
        let mut stat_data: Value =
            gorp_core::mvu::initial(eff_card.book.as_ref(), &eff_card.first_mes)
                .unwrap_or_else(|| json!({}));

        let mvu_rules_vec = gorp_core::mvu::rules(eff_card.book.as_ref());
        let mvu_rules = (!mvu_rules_vec.is_empty()).then(|| mvu_rules_vec.join("\n"));

        struct FloorSpec {
            floor: usize,
            label: &'static str,
            person: &'static str,
            words_min: u32,
            words_max: u32,
            checks_on: bool,
            player_dice: Option<&'static str>,
            user_input: &'static str,
        }

        let plan = [
            FloorSpec {
                floor: 1,
                label: "基线：第二人称 + 默认篇幅 800-1400",
                person: "second",
                words_min: 800,
                words_max: 1400,
                checks_on: true,
                player_dice: None,
                user_input: "我推开旧校舍三楼怪谈社活动室的门，向白川绮罗香打招呼，问她今晚社团活动准备讲什么怪谈。",
            },
            FloorSpec {
                floor: 2,
                label: "改短篇幅：300-500 字 + 第二人称",
                person: "second",
                words_min: 300,
                words_max: 500,
                checks_on: true,
                player_dice: None,
                user_input: "我在旧沙发旁坐下，顺手多看了两眼窗台那只磕了口子的猫咪马克杯，问她社团以前是不是人很多。",
            },
            FloorSpec {
                floor: 3,
                label: "改长篇幅：1800-2500 字 + 第二人称",
                person: "second",
                words_min: 1800,
                words_max: 2500,
                checks_on: true,
                player_dice: None,
                user_input: "我对她提到的改写怪谈很感兴趣，请她详细讲一个最近正在旧校舍四楼发酵的真实怪谈，并带我去四楼走廊看看现场。",
            },
            FloorSpec {
                floor: 4,
                label: "切换人称：第一人称「我」 + 700-1100 字",
                person: "first",
                words_min: 700,
                words_max: 1100,
                checks_on: true,
                player_dice: None,
                user_input: "跟着她走上四楼阴冷的走廊，我停在尽头女厕所门外，试探着伸手去推那扇半掩的门。",
            },
            FloorSpec {
                floor: 5,
                label: "切换人称：第三人称「新社员/他」 + 700-1100 字",
                person: "third",
                words_min: 700,
                words_max: 1100,
                checks_on: true,
                player_dice: None,
                user_input: "走廊顶灯忽然闪了两下，洗手池那边漫出潮湿的水汽，我看向镜面想确认里面是不是多了一个人影。",
            },
            FloorSpec {
                floor: 6,
                label: "掷骰实效（困难成功）：感知 1d100=18 ≤ 70",
                person: "second",
                words_min: 700,
                words_max: 1100,
                checks_on: true,
                player_dice: Some("【本轮检定结果】感知检定 1d100 = 18 / 70（困难成功，余量 +52）。请让这次困难成功在剧情中产生明确收益：玩家清晰看清了镜中黑影手里攥着的物品细节与异常破绽。"),
                user_input: "我屏住呼吸凑近洗手池，趁水汽还没糊满镜面，死死盯住镜子里那道人影的双手，想看清它到底攥着什么东西！",
            },
            FloorSpec {
                floor: 7,
                label: "掷骰实效（大失败）：力量 1d100=98 > 50",
                person: "second",
                words_min: 700,
                words_max: 1100,
                checks_on: true,
                player_dice: Some("【本轮检定结果】力量检定 1d100 = 98 / 50（大失败！）。严禁把大失败强行圆成成功，必须落实严重受挫与狼狈后果（如门闩彻底卡死、手腕挫伤或滑倒，局面恶化）。"),
                user_input: "见最里侧隔间门猛地合上并把绮罗香的旧笔记本夹在了门缝里，我立刻冲上去使出全力去硬掰那道锈死的门闩！",
            },
            FloorSpec {
                floor: 8,
                label: "AI 自主检定：高风险对抗（允许 roll_dice 工具与 <check>）",
                person: "second",
                words_min: 700,
                words_max: 1100,
                checks_on: true,
                player_dice: None,
                user_input: "隔间门缝里的黑影猛地探出湿冷的手抓向绮罗香的脚踝！我顾不上疼痛，立刻大喊改写词『不是鬼手，只是漏水发胀的旧拖把！』同时伸手去拽绮罗香往后撤，看能不能硬生生打断怪谈具现！",
            },
            FloorSpec {
                floor: 9,
                label: "长上下文记忆召回 + MVU 连续性测试",
                person: "second",
                words_min: 700,
                words_max: 1100,
                checks_on: true,
                player_dice: None,
                user_input: "稳住呼吸后，我看着惊魂未定的绮罗香，轻声问她：刚才2楼时我在三楼活动室窗台看到的那个磕了口子的猫咪马克杯，和今天这个四楼镜子怪谈是不是有关联？还有你那本贴着简笔画猫咪的笔记本还好吗？",
            },
            FloorSpec {
                floor: 10,
                label: "再次改短篇幅：350-550 字 + 收尾回活动室",
                person: "second",
                words_min: 350,
                words_max: 550,
                checks_on: true,
                player_dice: None,
                user_input: "我们一起退回三楼怪谈社活动室，我帮她把门反锁好，烧上那壶电水壶热水，问她今晚的记录还要不要补写完。",
            },
        ];

        let mut md = format!(
            "# 10 楼真人模拟游玩深度实测报告（改造后 怪谈社 + Reborn2.3）\n\n\
            - 模型: `{} ({})`\n\
            - 合并正则数: `{}` 条\n\n\
            ## 汇总指标表\n\n\
            | 楼层 | 测试目标 | 设定人称 | 设定篇幅 | 正文实际字数 | 篇幅达标 | 代词统计 (我/你/新社员) | 掷骰/检定 | 旧标签 | 显示/回传思考干净 |\n\
            |---:|---|---|---|---:|:---:|---|---|---|:---:|\n",
            prof.name, prof.model, combined_rx.len()
        );
        let mut details_md = String::new();

        let tools = vec![crate::agent::AgentTool {
            spec: gorp_core::model::ToolSpec {
                name: "roll_dice".into(),
                description: "按标准掷骰表达式真实掷骰，如 1d100、1d20、2d6+3。高风险或对抗检定时可直接调用。".into(),
                parameters: json!({
                    "type": "object",
                    "properties": {
                        "expression": { "type": "string", "description": "骰子表达式，如 1d100" }
                    },
                    "required": ["expression"]
                }),
            },
            kind: crate::agent::ToolKind::RollDice,
            flags: gorp_core::toolbudget::ToolFlags::other(),
        }];

        for spec in &plan {
            let mut settings = gorp_core::cardsetup::CardSettings::default();
            settings.person = Some(spec.person.to_owned());
            settings.words_min = Some(spec.words_min);
            settings.words_max = Some(spec.words_max);
            settings.checks = Some(spec.checks_on);

            store
                .append_user(&chat.id, spec.user_input)
                .expect("append_user");
            let history = store.all_messages(&chat.id).expect("history");

            let mut note = String::new();
            if let Some(person) = settings.person_note() {
                note.push_str(person.trim());
            }
            let (wmin, wmax) = settings.words();
            note.push_str(&format!(
                "\n\n【正文篇幅硬约束（最高优先级，覆盖预设默认字数）】本轮 <contents> 正文字数严格控制在 {wmin}–{wmax} 字之间（不含标签、总结与选项）；若与前文长度或预设默认字数冲突，一律以本区间为准。"
            ));
            if !card_profile.guidance.write.trim().is_empty() {
                note.push_str("\n\n【本卡正文要求】\n");
                note.push_str(card_profile.guidance.write.trim());
            }
            if let Some(pd) = spec.player_dice {
                note.push_str("\n\n");
                note.push_str(pd);
            }
            if spec.checks_on {
                note.push_str("\n\n【检定】本轮检定已开启（COC 1d100：普通 ≤目标值，困难 ≤目标值/2，极难 ≤目标值/5；属性：力量、敏捷、体质、智力、感知、魅力）。\n- 只有结果有悬念、有风险或与人对抗时才检定；稳稳能做到的日常举动不要检定。\n- 若当前工具列表包含 `roll_dice`，写到需要判定成败的关键动作前**优先调用 `roll_dice(expression=\"1d100\")` 获取真实骰点**，再严格按真实成败结果书写本轮后续剧情（大失败必须落实严重受挫，绝不强行圆成成功）。\n- 若无掷骰工具，则在对应位置单独写一行 `<check 属性=力量 DC=60 难度=普通>`，由程序落楼前真实掷骰并替换进正文，不要自报骰点。");
            }

            let options = gorp_core::preset::BuildOptions {
                user_name: "新社员".into(),
                note: Some(note),
                mvu_rules: mvu_rules.clone(),
                extra_macros: gorp_core::mvu::macro_values(Some(&stat_data))
                    .into_iter()
                    .collect(),
                ..Default::default()
            };
            let built =
                gorp_core::preset::build_prompt(&eff_card, &history, &options, Some(&eff_preset));

            let dispatcher = PlaytestDispatcher {
                dice_calls: Mutex::new(Vec::new()),
            };
            let t_turn = Instant::now();
            let mut outcome_opt = None;
            let mut last_err = String::new();
            for attempt in 0..3 {
                let budget = gorp_core::toolbudget::ToolBudget::new(8, 0, None);
                match crate::agent::run(
                    &chat_cfg,
                    &built.messages,
                    &tools,
                    budget,
                    tokio_util::sync::CancellationToken::new(),
                    &dispatcher,
                    &chat.id,
                    |_| {},
                )
                .await
                {
                    Ok(o) => {
                        outcome_opt = Some(o);
                        break;
                    }
                    Err(e) => {
                        last_err = format!("{e:?}");
                        println!(
                            "  [FLOOR {:02} RETRY {}] {last_err}",
                            spec.floor,
                            attempt + 1
                        );
                        tokio::time::sleep(std::time::Duration::from_secs(2)).await;
                    }
                }
            }
            let outcome = outcome_opt
                .unwrap_or_else(|| panic!("agent turn failed after 3 attempts: {last_err}"));
            let turn_sec = t_turn.elapsed().as_secs_f64();
            let raw_reply = outcome.text;

            // 解析 <check> 标签并真实掷骰替换
            let check_tags = crate::extras::parse_check_tags(&raw_reply);
            let mut rolled_checks = Vec::new();
            let mut processed = raw_reply.clone();
            for tag in &check_tags {
                if tag.error.is_none() {
                    if let Ok(r) = gorp_core::dice::roll("1d100") {
                        if let Ok(co) = gorp_core::dice::check_outcome(
                            &tag.attribute,
                            r.total,
                            r.modifier,
                            tag.target.unwrap_or(50),
                            &tag.difficulty,
                        ) {
                            rolled_checks.push(co.text.clone());
                            processed = processed.replacen(&tag.raw, &co.text, 1);
                        }
                    }
                }
            }

            // 应用 MVU 变量更新
            let mut mvu_changed = false;
            if let Some(ops) = gorp_core::mvu::inline_operations(&processed) {
                let applied = gorp_core::mvu::apply(&stat_data, &ops);
                if applied.stat != stat_data {
                    stat_data = applied.stat;
                    mvu_changed = true;
                }
            }

            let stripped = gorp_core::sheets::strip_table_edits(&gorp_core::mvu::strip(&processed));
            let rendered_display =
                gorp_core::regex_scripts::apply(&stripped, &combined_rx, 2, 0, false);
            let rendered_prompt =
                gorp_core::regex_scripts::apply(&stripped, &combined_rx, 2, 0, true);

            let contents = extract_contents(&processed);
            let content_chars = contents.chars().count();
            // 允许 ±25% 合理浮动评估篇幅达标
            let lo = (wmin as f64 * 0.75) as usize;
            let hi = (wmax as f64 * 1.25) as usize;
            let len_ok = content_chars >= lo && content_chars <= hi;

            let c_wo = count_substr(&contents, "我");
            let c_ni = count_substr(&contents, "你");
            let c_third = count_substr(&contents, "新社员");

            let tool_dices = dispatcher.dice_calls.lock().unwrap().clone();
            let dice_summary = if spec.player_dice.is_some() {
                "玩家注入".to_owned()
            } else if !tool_dices.is_empty() || !rolled_checks.is_empty() {
                format!("tool:{} check:{}", tool_dices.len(), rolled_checks.len())
            } else {
                "-".to_owned()
            };

            let leftover = leftover_old_tags(&raw_reply);
            let think_clean = !rendered_display.contains("<thinkings>")
                && !rendered_display.contains("<think_nya~>")
                && !rendered_prompt.contains("<thinkings>")
                && !rendered_prompt.contains("<think_nya~>");
            let has_options_html = rendered_display.contains("oracle-panel")
                || rendered_display.contains("<!DOCTYPE html>");
            let has_cat_note = rendered_display.contains("<details><summary>");

            println!(
                "[FLOOR {:02}] {:.1}s | person={} (我:{}/你:{}/新社员:{}) | words={}-{} -> {}字 (ok={}) | dice={} (tool={:?}, check={:?}) | mvu={} | old={:?} | think_clean={} | opt_html={}",
                spec.floor,
                turn_sec,
                spec.person,
                c_wo, c_ni, c_third,
                wmin, wmax, content_chars, len_ok,
                dice_summary, tool_dices, rolled_checks,
                mvu_changed,
                leftover,
                think_clean,
                has_options_html,
            );

            md.push_str(&format!(
                "| {} | {} | `{}` | {}–{} | **{}** | {} | {}/{}/{} | {} | `{:?}` | {} |\n",
                spec.floor,
                spec.label,
                spec.person,
                wmin,
                wmax,
                content_chars,
                if len_ok { "✅" } else { "⚠️" },
                c_wo,
                c_ni,
                c_third,
                dice_summary,
                leftover,
                if think_clean { "✅" } else { "❌" },
            ));

            details_md.push_str(&format!(
                "\n---\n\n## {}楼：{}（{:.1}s）\n\
                - 设定：人称=`{}` | 篇幅=`{}–{}` 字 | 检定=`{}`\n\
                - 实测：正文 **{} 字**（原始全输出 {} 字）| 代词 `我={}` `你={}` `新社员={}`\n\
                - 掷骰：`roll_dice`工具=`{:?}` | `<check>`标签=`{:?}` | MVU更新=`{}`\n\
                - 渲染检查：残留旧标签=`{:?}` | 思考清理=`{}` | 选项HTML卡片=`{}` | 留言`<details>`保留=`{}`\n\n\
                ### 玩家输入\n{}\n\n\
                ### 正文 `<contents>`（{} 字）\n{}\n\n\
                ### 原始尾部标签（`<contents>` 之后）\n```text\n{}\n```\n",
                spec.floor,
                spec.label,
                turn_sec,
                spec.person,
                wmin,
                wmax,
                spec.checks_on,
                content_chars,
                raw_reply.chars().count(),
                c_wo,
                c_ni,
                c_third,
                tool_dices,
                rolled_checks,
                mvu_changed,
                leftover,
                think_clean,
                has_options_html,
                has_cat_note,
                spec.user_input,
                content_chars,
                contents,
                raw_reply
                    .find("</contents>")
                    .map(|idx| raw_reply[idx + "</contents>".len()..].trim())
                    .unwrap_or(""),
            ));

            store
                .commit_assistant(&chat.id, &stripped, None)
                .expect("commit_assistant");
        }

        md.push_str(&format!(
            "\n## 10 楼结束时 MVU 最终状态\n```json\n{}\n```\n",
            serde_json::to_string_pretty(&stat_data).unwrap_or_default()
        ));
        md.push_str(&details_md);

        std::fs::write(&out_path, &md).expect("write 10-floor report");
        println!("10-FLOOR PLAYTEST REPORT: {}", out_path.display());

        drop(store);
        let _ = std::fs::remove_dir_all(temp_root);
    }

    #[tokio::test]
    #[ignore = "live 10-floor playtest with full production sheet filling (主角/重要角色/纪要表) + clean POV switching + Floor 10 context audit"]
    async fn live_10_floor_sheets_and_pov_test() {
        use std::time::Instant;

        let appdata = std::env::var("APPDATA").expect("APPDATA missing");
        let live_dir = std::path::PathBuf::from(appdata).join("dev.gorp.desktop");
        let live_store = Store::open(live_dir).expect("open live store");
        let profiles = live_store.profiles().expect("list profiles");
        let prof = profiles
            .first()
            .expect("no configured model profile in dev.gorp.desktop");

        let out_path = std::env::var("GORP_SHEETS_OUT")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|_| std::env::temp_dir().join("gorp-10-floor-sheets.md"));
        let cache_dir = std::env::var("GORP_PLAYTEST_CACHE")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|_| std::env::temp_dir().join("gorp-10-floor-cache"));
        let _ = std::fs::create_dir_all(&cache_dir);
        if let Some(parent) = out_path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }

        let fixture_dir =
            std::path::PathBuf::from(r"C:\Users\Laptop\Desktop\AI\GORP\测试内容（卡，预设等）");
        let temp_root =
            std::env::temp_dir().join(format!("gorp-10sheets-{}", uuid::Uuid::new_v4()));
        let store = Store::open(temp_root.clone()).expect("open temp store");
        store.save_profile(prof).expect("save profile metadata");

        // 开启默认表格与填表插件
        store.ensure_default_sheets().expect("seed default sheets");
        store.set_setting("active_sheet", Some("默认表格")).unwrap();
        store.set_setting("plugin_sheets", Some("true")).unwrap();
        store.set_setting("user_name", Some("林默")).unwrap();

        // 加载缓存的改造预设 Reborn2.3 与改造卡 怪谈社
        let preset_name = "Reborn2.3.json";
        let preset_raw_text =
            std::fs::read_to_string(fixture_dir.join(preset_name)).expect("read preset");
        store
            .doc_put(PRESET_KIND, preset_name, preset_name, &preset_raw_text)
            .unwrap();
        store
            .set_setting("active_preset", Some(preset_name))
            .unwrap();
        let preset_cache = cache_dir.join("reborn23_preset_profile.json");
        if preset_cache.exists() {
            let cached = std::fs::read_to_string(&preset_cache).unwrap();
            store
                .doc_put(PRESET_PROFILE_KIND, preset_name, preset_name, &cached)
                .unwrap();
        } else {
            let pwb = run_preset_workbench_inner(&store, preset_name, &prof.id, None)
                .await
                .unwrap();
            std::fs::write(
                &preset_cache,
                serde_json::to_string_pretty(&pwb.profile).unwrap(),
            )
            .unwrap();
        }

        let card_bytes = std::fs::read(fixture_dir.join("微信图片_20261104084728_180_7.png"))
            .expect("read 怪谈社");
        let raw_card = gorp_core::card_file::decode_card_bytes(&card_bytes).expect("decode card");
        let imported = store.import_card(raw_card).expect("import card");
        let card_cache = cache_dir.join("guaitanshe_card_profile.json");
        if card_cache.exists() {
            let cached = std::fs::read_to_string(&card_cache).unwrap();
            let cp: crate::workbench::CardProfile = serde_json::from_str(&cached).unwrap();
            store
                .doc_put(
                    "workbench_profile",
                    &imported.id,
                    &imported.id,
                    &serde_json::to_string(&cp).unwrap(),
                )
                .unwrap();
        } else {
            let cwb =
                crate::workbench::workbench_init_inner(&store, &imported.id, &prof.id, None, true)
                    .await
                    .unwrap();
            std::fs::write(
                &card_cache,
                serde_json::to_string_pretty(&cwb.profile).unwrap(),
            )
            .unwrap();
        }

        let raw_loaded = store.read_card(&imported.id).expect("read_card");
        let eff_card = crate::workbench::apply_profile_to_card(&store, &imported.id, raw_loaded);
        let chat = store.create_chat(&imported.id, None).expect("create_chat");
        let write_cfg = resolve_model_config(&store, &prof.id, 3072).expect("write_cfg");
        let fill_cfg = resolve_model_config(&store, &prof.id, 3072).expect("fill_cfg");

        let floors: [(&str, &str); 10] = [
            ("third", "林默推开旧校舍三楼怪谈社活动室的门，向白川绮罗香打招呼，说明自己是刚转学来的一年级新生，想加入怪谈社。"),
            ("third", "林默在深色丝绒沙发旁坐下，注意到了窗台那只磕破瓷边的猫咪马克杯，请白川绮罗香介绍社团怎么改写怪谈。"),
            ("third", "林默接过传单，问白川绮罗香最近旧校舍四楼是不是有正在成形的怪谈，愿意陪她上去看一眼。"),
            ("first", "我跟着绮罗香走上阴冷的四楼走廊，在尽头女厕所门口停下，伸手推开那扇半掩的木门。"),
            ("third", "走廊顶灯忽然闪了两下，洗手池那边漫出潮湿水汽，林默凑近镜子观察镜面里的倒影变化。"),
            ("third", "林默抬手抹开镜面水汽，发现镜中门是关着的，他立刻拉住绮罗香的手腕提醒她注意异常。"),
            ("third", "最里侧隔间门忽然合上，林默试图检查隔间门缝里的异常水渍，同时让绮罗香拿出旧笔记本核对记录。"),
            ("third", "隔间门缝探出湿冷黑影，林默当场高声喊出改写词：『不是鬼手，只是漏水发胀的旧拖把！』并护着绮罗香后退。"),
            ("third", "黑影被改写打散后，林默陪着惊魂未定的绮罗香退回三楼怪谈社活动室，帮她插上门闩并烧上电水壶。"),
            ("third", "林默端起热水递给白川绮罗香，问她今晚从一楼见面、上四楼女厕所探查到刚才改写成功的经过，要不要一起补写进社团记录本。"),
        ];

        let mut md = format!(
            "# 10 楼全量填表（主角/重要角色/纪要表）+ 洁净人称切换实测报告\n\n\
            - 模型: `{} ({})`\n\
            - 玩家名: `林默` | 表格模板: `默认表格`（含主角信息、重要角色、物品、任务、势力、纪要表[每5层]）\n\n\
            ## 逐楼实测总表\n\n\
            | 楼层 | 设定人称 | Prompt含旧第一人称冲突 | Prompt含【记录表】 | Prompt含重复【长期记忆】 | 代词(我/林默) | 填表耗时 | 填表后有数据的表 |\n\
            |---:|:---:|:---:|:---:|:---:|---|---:|---|\n",
            prof.name, prof.model
        );

        let mut floor10_table_ctx = String::new();

        for (idx, (person, user_input)) in floors.iter().enumerate() {
            let floor_no = idx + 1;
            let mut settings = gorp_core::cardsetup::CardSettings::default();
            settings.person = Some((*person).to_owned());
            settings.words_min = Some(500);
            settings.words_max = Some(900);
            settings.checks = Some(false);

            store
                .append_user(&chat.id, user_input)
                .expect("append_user");
            let history = store.all_messages(&chat.id).expect("history");
            let feature = crate::commands::load_generation_features(
                &store,
                &eff_card,
                &imported.id,
                &chat.id,
                &history,
                None,
            )
            .expect("load_generation_features");

            let mut note = settings.person_note().unwrap_or_default();
            note.push_str("\n\n【正文篇幅硬约束】本轮 <contents> 正文字数控制在 500–900 字之间。");

            let options = gorp_core::preset::BuildOptions {
                user_name: feature.user_name.clone(),
                persona: feature.persona.clone(),
                person: Some((*person).to_owned()),
                note: Some(note),
                memory: if feature.table_context.is_some() {
                    None
                } else {
                    Some(feature.memory.summary_context(12_000)).filter(|v| !v.is_empty())
                },
                table_context: feature.table_context.clone(),
                table_rules: feature.table_rules.clone(),
                mvu_rules: feature.mvu_rules.clone(),
                ..Default::default()
            };
            let built = gorp_core::preset::build_prompt(
                &eff_card,
                &history,
                &options,
                feature.preset.as_ref(),
            );

            let joined_prompt: String = built
                .messages
                .iter()
                .map(|m| m.content.as_str())
                .collect::<Vec<_>>()
                .join("\n");
            let has_pov_conflict =
                *person == "third" && joined_prompt.contains("人称方面：第一人称");
            let has_table_ctx = joined_prompt.contains("【记录表】");
            let has_dup_memory = joined_prompt.contains("【长期记忆】");
            if floor_no == 10 {
                floor10_table_ctx = feature.table_context.clone().unwrap_or_default();
            }

            // 生成本楼回复（带 3 次瞬时重试）
            let mut reply = String::new();
            for attempt in 0..3 {
                match gorp_core::llm::stream_model(
                    &write_cfg,
                    &built.messages,
                    tokio_util::sync::CancellationToken::new(),
                    |_| {},
                )
                .await
                {
                    Ok(r) => {
                        reply = r;
                        break;
                    }
                    Err(e) => {
                        println!("  [F{floor_no} WRITE RETRY {}] {e:?}", attempt + 1);
                        tokio::time::sleep(std::time::Duration::from_secs(2)).await;
                    }
                }
            }
            assert!(!reply.is_empty(), "Floor {floor_no} reply empty");

            let stripped = gorp_core::sheets::strip_table_edits(&gorp_core::mvu::strip(&reply));
            let msg = store
                .commit_assistant(&chat.id, &stripped, None)
                .expect("commit_assistant");

            // 运行生产级填表（含到期纪要表！）
            let t_fill = Instant::now();
            let mut fill_ok = false;
            for attempt in 0..2 {
                match crate::commands::run_due_fill_with_config(
                    &store, &chat, &msg, &settings, &fill_cfg,
                )
                .await
                {
                    Ok(_) => {
                        fill_ok = true;
                        break;
                    }
                    Err(e) => {
                        println!("  [F{floor_no} FILL RETRY {}] {e}", attempt + 1);
                        tokio::time::sleep(std::time::Duration::from_secs(2)).await;
                    }
                }
            }
            let fill_sec = t_fill.elapsed().as_secs_f64();

            // 统计当前已填充的表格行数
            let tbl_json = store
                .doc_get("table_data", &chat.id)
                .ok()
                .flatten()
                .unwrap_or_default();
            let tbl_data: gorp_core::sheets::TableData =
                serde_json::from_str(&tbl_json).unwrap_or_default();
            let mut non_empty_tables: Vec<String> = tbl_data
                .iter()
                .filter(|(_, rows)| !rows.is_empty())
                .map(|(k, rows)| format!("{k}({}行)", rows.len()))
                .collect();
            non_empty_tables.sort();

            let contents = if let Some(s) = reply.find("<contents>") {
                let rest = &reply[s + "<contents>".len()..];
                rest.find("</contents>").map(|e| &rest[..e]).unwrap_or(rest)
            } else {
                reply.as_str()
            };
            let c_wo = contents.matches('我').count();
            let c_name = contents.matches("林默").count();

            println!(
                "[F{:02}] person={} | pov_conflict={} | table_ctx={} | dup_mem={} | 我:{}/林默:{} | fill={}({:.1}s) | tables={:?}",
                floor_no, person, has_pov_conflict, has_table_ctx, has_dup_memory, c_wo, c_name, fill_ok, fill_sec, non_empty_tables
            );

            md.push_str(&format!(
                "| {} | `{}` | {} | {} | {} | {}/{} | {:.1}s | {} |\n",
                floor_no,
                person,
                if has_pov_conflict { "❌" } else { "✅ 无" },
                if has_table_ctx { "✅" } else { "—" },
                if has_dup_memory {
                    "❌ 重复"
                } else {
                    "✅ 无"
                },
                c_wo,
                c_name,
                fill_sec,
                non_empty_tables.join("、"),
            ));
        }

        // 输出第 10 楼结束后全量表格数据与第 10 楼实际注入的【记录表】上下文
        let final_tbl_json = store
            .doc_get("table_data", &chat.id)
            .ok()
            .flatten()
            .unwrap_or_default();
        md.push_str(&format!(
            "\n## 第 10 楼发给 AI 的实际 `【记录表】` 上下文（{} 字）\n```text\n{}\n```\n\n## 第 10 楼结束后数据库全量表格内容\n```json\n{}\n```\n",
            floor10_table_ctx.chars().count(),
            floor10_table_ctx,
            serde_json::from_str::<Value>(&final_tbl_json)
                .ok()
                .and_then(|v| serde_json::to_string_pretty(&v).ok())
                .unwrap_or(final_tbl_json),
        ));

        std::fs::write(&out_path, &md).expect("write sheets playtest report");
        println!("10-FLOOR SHEETS & POV REPORT: {}", out_path.display());

        drop(store);
        let _ = std::fs::remove_dir_all(temp_root);
    }

    #[tokio::test]
    #[ignore = "live DeepSeek verification of built-in preset refactor + GoRP macro mapping"]
    async fn live_deepseek_preset_macro_refactor_verify() {
        use std::collections::HashMap;
        use std::time::Instant;

        let out_path = std::env::var("GORP_VERIFY_OUT")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|_| std::env::temp_dir().join("deepseek-preset-macro-verify.md"));

        let temp_root =
            std::env::temp_dir().join(format!("gorp-ds-macro-{}", uuid::Uuid::new_v4()));
        let store = Store::open(temp_root.clone()).expect("open temp store");
        let (profile, model) = if let (Ok(url), Ok(m), Ok(_key)) = (
            std::env::var("GORP_LIVE_TEST_URL"),
            std::env::var("GORP_LIVE_TEST_MODEL"),
            std::env::var("GORP_LIVE_TEST_KEY"),
        ) {
            let p = gorp_core::ModelProfile {
                id: "ds-live-verify".into(),
                name: "DeepSeek Verify".into(),
                kind: "openai".into(),
                endpoint: url,
                model: m.clone(),
                temperature: 0.3,
                max_tokens: 6144,
                updated_at: now(),
                service_id: "ds-svc".into(),
                service_name: "DeepSeek".into(),
                size: String::new(),
                style: String::new(),
                voice: String::new(),
                reasoning: None,
                context_size: 131072,
            };
            (p, m)
        } else {
            let appdata = std::env::var("APPDATA").expect("APPDATA missing");
            let live_store =
                Store::open(std::path::PathBuf::from(appdata).join("dev.gorp.desktop"))
                    .expect("open live store");
            let profiles = live_store.profiles().expect("list profiles");
            let p = profiles
                .first()
                .expect("no profile in dev.gorp.desktop")
                .clone();
            let m = p.model.clone();
            (p, m)
        };
        store.save_profile(&profile).expect("save profile");

        let fixture = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../测试内容（卡，预设等）/Reborn2.3.json");
        let raw_text = std::fs::read_to_string(&fixture).expect("read Reborn2.3.json");
        let raw_val: Value = serde_json::from_str(&raw_text).expect("parse Reborn2.3.json");
        store
            .doc_put(PRESET_KIND, "Reborn2.3.json", "Reborn2.3.json", &raw_text)
            .expect("store preset");

        let t0 = Instant::now();
        let res = run_preset_workbench_inner(&store, "Reborn2.3.json", &profile.id, None)
            .await
            .expect("preset workbench failed");
        let elapsed = t0.elapsed().as_secs_f64();

        let eff_raw = apply_preset_profile(&store, "Reborn2.3.json", raw_val);
        let eff_preset = gorp_core::preset::Preset::parse("Reborn2.3.json", eff_raw)
            .expect("parse effective preset");
        let uses_person = eff_preset.uses_macro("gorp_person");
        let uses_words = eff_preset.uses_macro("gorp_words");
        let uses_hijack = eff_preset.uses_macro("gorp_hijack");
        let uses_style = eff_preset.uses_macro("gorp_style");

        let card = gorp_core::card::parse_card(json!({
            "name": "测试角色",
            "description": "测试设定",
            "first_mes": "你好。"
        }))
        .unwrap();

        let mut macros_a = HashMap::new();
        macros_a.insert("gorp_person".into(), "第三人称".into());
        macros_a.insert("gorp_words".into(), "300–500 字".into());
        macros_a.insert(
            "gorp_hijack".into(),
            "严禁替玩家抢话、代写额外动作或心理，不机械复述玩家输入，直接从玩家行动之后推进".into(),
        );
        macros_a.insert("gorp_style".into(), "冷峻写实，细腻克制".into());
        let built_a = gorp_core::preset::build_prompt(
            &card,
            &[],
            &gorp_core::preset::BuildOptions {
                user_name: "林默".into(),
                person: Some("third".into()),
                override_words: true,
                override_hijack: true,
                extra_macros: macros_a,
                ..Default::default()
            },
            Some(&eff_preset),
        );
        let joined_a: String = built_a
            .messages
            .iter()
            .map(|m| m.content.as_str())
            .collect::<Vec<_>>()
            .join("\n");

        let mut macros_b = HashMap::new();
        macros_b.insert("gorp_person".into(), "第一人称".into());
        macros_b.insert("gorp_words".into(), "1200–1800 字".into());
        macros_b.insert(
            "gorp_hijack".into(),
            "允许自然衔接并适度补全玩家行动细节与简短应答，但不得违背玩家意图".into(),
        );
        macros_b.insert("gorp_style".into(), "日系轻小说 + NSFW 细腻张力".into());
        let built_b = gorp_core::preset::build_prompt(
            &card,
            &[],
            &gorp_core::preset::BuildOptions {
                user_name: "林默".into(),
                person: Some("first".into()),
                override_words: true,
                override_hijack: true,
                extra_macros: macros_b,
                ..Default::default()
            },
            Some(&eff_preset),
        );
        let joined_b: String = built_b
            .messages
            .iter()
            .map(|m| m.content.as_str())
            .collect::<Vec<_>>()
            .join("\n");

        println!(
            "[DEEPSEEK REFACTOR VERIFY] {:.1}s | old_tags={:?} | promptEdits={} | regexEdits={} | macros: person={} words={} hijack={} style={}",
            elapsed,
            res.old_tags,
            res.profile.prompt_edits.as_array().map(Vec::len).unwrap_or(0),
            res.profile.regex_edits.as_array().map(Vec::len).unwrap_or(0),
            uses_person,
            uses_words,
            uses_hijack,
            uses_style,
        );
        println!(
            "  [COMBO A third/300-500/forbid] has_third={} has_300_500={} has_forbid={} has_style_a={}",
            joined_a.contains("第三人称"),
            joined_a.contains("300–500 字"),
            joined_a.contains("严禁替玩家抢话"),
            joined_a.contains("冷峻写实"),
        );
        println!(
            "  [COMBO B first/1200-1800/allow] has_first={} has_1200_1800={} has_allow={} has_style_b={}",
            joined_b.contains("第一人称"),
            joined_b.contains("1200–1800 字"),
            joined_b.contains("允许自然衔接"),
            joined_b.contains("NSFW 细腻张力"),
        );

        let report = format!(
            "# DeepSeek ({model}) 内置预设改造与宏映射实机验证\n\n\
            - 耗时: `{elapsed:.1}s`\n\
            - 残留旧核心标签: `{:?}`\n\
            - 宏映射命中: `gorp_person={uses_person}` | `gorp_words={uses_words}` | `gorp_hijack={uses_hijack}` | `gorp_style={uses_style}`\n\
            - 组合 A（第三人称 / 300–500 字 / 严禁抢话 / 冷峻写实）展开命中: `{}/{}/{}/{}`\n\
            - 组合 B（第一人称 / 1200–1800 字 / 允许衔接 / NSFW 细腻张力）展开命中: `{}/{}/{}/{}`\n\n\
            ## 结构分析\n{}\n\n\
            ## promptEdits\n```json\n{}\n```\n\n\
            ## regexEdits\n```json\n{}\n```\n",
            res.old_tags,
            joined_a.contains("第三人称"),
            joined_a.contains("300–500 字"),
            joined_a.contains("严禁替玩家抢话"),
            joined_a.contains("冷峻写实"),
            joined_b.contains("第一人称"),
            joined_b.contains("1200–1800 字"),
            joined_b.contains("允许自然衔接"),
            joined_b.contains("NSFW 细腻张力"),
            res.profile.analysis,
            serde_json::to_string_pretty(&res.profile.prompt_edits).unwrap_or_default(),
            serde_json::to_string_pretty(&res.profile.regex_edits).unwrap_or_default(),
        );
        std::fs::write(&out_path, report).expect("write verify report");
        drop(store);
        let _ = std::fs::remove_dir_all(temp_root);
    }

    #[tokio::test]
    #[ignore]
    async fn live_e2e_guaitanshe_reborn23_10floors_and_rollback() {
        use gorp_core::cardsetup::CardSettings;
        use gorp_core::llm::stream_model;
        use gorp_core::model::ModelConfig;
        use gorp_core::preset::{build_prompt, BuildOptions, Preset};
        use std::collections::HashMap;
        use std::path::PathBuf;
        use std::time::Instant;
        use tokio_util::sync::CancellationToken;

        let url = std::env::var("GORP_DEEPSEEK_URL")
            .unwrap_or_else(|_| "https://api.deepseek.com/v1".into());
        let key = std::env::var("GORP_DEEPSEEK_KEY").expect("GORP_DEEPSEEK_KEY missing");
        let model =
            std::env::var("GORP_DEEPSEEK_MODEL").unwrap_or_else(|_| "deepseek-flash".into());

        let base_scratch = PathBuf::from(
            r"C:\Users\Laptop\.gemini\antigravity\brain\6c248eb3-1c49-4b93-826e-33193363a810\scratch",
        );
        let sandbox_dir = base_scratch.join("e2e_10floor_sandbox");
        let report_dir = base_scratch.join("e2e_10floor_report");
        let snap10_dir = base_scratch.join("e2e_floor10_snapshot");
        let snap5_dir = base_scratch.join("e2e_floor5_snapshot");
        let reuse_refactor = std::env::var("GORP_E2E_REUSE_REFACTOR").as_deref() == Ok("1")
            && sandbox_dir.join("gorp.db").exists();
        for d in [&report_dir, &snap10_dir, &snap5_dir] {
            let _ = std::fs::remove_dir_all(d);
            std::fs::create_dir_all(d).expect("mkdir");
        }
        if !reuse_refactor {
            let _ = std::fs::remove_dir_all(&sandbox_dir);
            std::fs::create_dir_all(&sandbox_dir).expect("mkdir sandbox");
        }

        crate::secrets::init_data_root(sandbox_dir.clone());
        let store = Store::open(sandbox_dir.clone()).expect("open sandbox store");

        // 1. Save DeepSeek profile & API key
        let profile = gorp_core::ModelProfile {
            id: "ds-e2e".into(),
            name: format!("DeepSeek · {model}"),
            kind: "openai".into(),
            endpoint: url.clone(),
            model: model.clone(),
            temperature: 0.75,
            max_tokens: 4096,
            updated_at: now(),
            service_id: "ds-official".into(),
            service_name: "DeepSeek".into(),
            size: String::new(),
            style: String::new(),
            voice: String::new(),
            reasoning: None,
            context_size: 131072,
        };
        store.save_profile(&profile).expect("save profile");
        crate::secrets::Entry::new("dev.gorp.GoRP", &format!("service:{}", profile.service_id))
            .expect("secret entry")
            .set_password(&key)
            .expect("write service secret");
        crate::secrets::Entry::new("dev.gorp.GoRP", &format!("profile:{}", profile.id))
            .expect("secret entry")
            .set_password(&key)
            .expect("write profile secret");
        store
            .set_setting("default_profile_id", Some(&profile.id))
            .expect("set default profile");
        store
            .set_setting("theme", Some("light"))
            .expect("set light theme");
        store
            .set_setting("user_name", Some("林砚"))
            .expect("set user_name");
        store
            .set_setting("writing_styles", Some(r#"["冷峻写实","悬疑张力"]"#))
            .expect("set style");

        let reborn_text = std::fs::read_to_string(
            r"C:\Users\Laptop\Desktop\AI\GORP\测试内容（卡，预设等）\Reborn2.3.json",
        )
        .expect("read Reborn2.3.json");
        let reborn_val: Value = serde_json::from_str(&reborn_text).expect("parse Reborn2.3.json");

        let (
            card_summary,
            preset_secs,
            card_secs,
            preset_old_tags,
            preset_prompt_edits,
            preset_regex_edits,
            card_analysis_preview,
        ) = if reuse_refactor {
            let cards = store.list_cards().expect("list cards");
            let cs = cards.into_iter().next().expect("existing card");
            // Delete any leftover chats from interrupted run
            for old_chat in store.list_chats(&cs.id).unwrap_or_default() {
                let _ = store.delete_chat(&old_chat.id);
            }
            let pp =
                load_preset_profile(&store, "Reborn2.3.json").expect("load saved preset profile");
            let cp =
                crate::workbench::load_profile(&store, &cs.id).expect("load saved card profile");
            (
                cs,
                0.0,
                0.0,
                Vec::<String>::new(),
                pp.prompt_edits.as_array().map(|a| a.len()).unwrap_or(0),
                pp.regex_edits.as_array().map(|a| a.len()).unwrap_or(0),
                cp.analysis.chars().take(300).collect::<String>(),
            )
        } else {
            let appdata = PathBuf::from(std::env::var("APPDATA").expect("APPDATA"));
            let user_root = appdata.join("dev.gorp.desktop");
            let user_card_dir = user_root
                .join("cards")
                .join("3052ed79-cf7d-470c-9807-f9e77ed669f1");
            let card_raw: Value = serde_json::from_str(
                &std::fs::read_to_string(user_card_dir.join("card.json")).expect("read real card"),
            )
            .expect("parse real card");
            let cs = store.import_card(card_raw).expect("import real 怪谈社");
            let real_cover = user_card_dir.join("cover.png");
            if real_cover.exists() {
                let dst_card_dir = sandbox_dir.join("cards").join(&cs.id);
                let _ = std::fs::copy(&real_cover, dst_card_dir.join("cover.png"));
                let _ = std::fs::copy(&real_cover, dst_card_dir.join("cover"));
            }
            let user_store = Store::open(user_root.clone()).expect("open user store read-only");
            let real_sheets_json = user_store
                .doc_get(crate::features::SHEET_KIND, "默认表格")
                .expect("get user default sheets")
                .expect("user default sheets missing");
            drop(user_store);
            store
                .doc_put(
                    crate::features::SHEET_KIND,
                    "默认表格",
                    "默认表格",
                    &real_sheets_json,
                )
                .expect("put default sheets");
            store
                .set_setting("active_sheet", Some("默认表格"))
                .expect("set active_sheet");
            store
                .doc_put(
                    PRESET_KIND,
                    "Reborn2.3.json",
                    "Reborn2.3.json",
                    &reborn_text,
                )
                .expect("put Reborn2.3");
            store
                .set_setting("active_preset", Some("Reborn2.3.json"))
                .expect("set active_preset");

            let t_preset = Instant::now();
            let preset_res =
                run_preset_workbench_inner(&store, "Reborn2.3.json", &profile.id, None)
                    .await
                    .expect("preset workbench refactor failed");
            let p_secs = t_preset.elapsed().as_secs_f64();

            let t_card = Instant::now();
            let card_res =
                crate::workbench::workbench_init_inner(&store, &cs.id, &profile.id, None, true)
                    .await
                    .expect("card workbench refactor failed");
            let c_secs = t_card.elapsed().as_secs_f64();
            (
                cs,
                p_secs,
                c_secs,
                preset_res.old_tags,
                preset_res
                    .profile
                    .prompt_edits
                    .as_array()
                    .map(|a| a.len())
                    .unwrap_or(0),
                preset_res
                    .profile
                    .regex_edits
                    .as_array()
                    .map(|a| a.len())
                    .unwrap_or(0),
                card_res
                    .profile
                    .analysis
                    .chars()
                    .take(300)
                    .collect::<String>(),
            )
        };

        let eff_preset_raw = apply_preset_profile(&store, "Reborn2.3.json", reborn_val);
        let eff_preset = Preset::parse("Reborn2.3.json", eff_preset_raw).expect("parse eff preset");
        let raw_card = store.read_card(&card_summary.id).expect("read card");
        let eff_card = crate::workbench::apply_profile_to_card(&store, &card_summary.id, raw_card);
        let card_profile =
            crate::workbench::load_profile(&store, &card_summary.id).expect("load card profile");

        // 4. Custom high-signal CardSettings (第一人称 / 600-950字 / 允许抢话 / 允许转述 / 检定开 / 纪要5层)
        let settings = CardSettings {
            window: Some(20),
            words_min: Some(600),
            words_max: Some(950),
            person: Some("first".into()),
            hijack: Some("allow".into()),
            paraphrase: Some("allow".into()),
            checks: Some(true),
            summary_every: Some(5),
            profile: Some(true),
            ..CardSettings::default()
        };
        store
            .save_card_settings(&card_summary.id, &settings)
            .expect("save settings");

        // 5. Create chat and play 10 real floors
        let chat = store
            .create_chat(&card_summary.id, None)
            .expect("create chat");
        let write_cfg = ModelConfig {
            kind: "openai".into(),
            endpoint: url.clone(),
            model: model.clone(),
            api_key: key.clone(),
            temperature: 0.75,
            max_tokens: 4096,
            reasoning: None,
            context_size: 131072,
        };
        let fill_cfg = ModelConfig {
            kind: "openai".into(),
            endpoint: url.clone(),
            model: model.clone(),
            api_key: key.clone(),
            temperature: 0.1,
            max_tokens: 8192,
            reasoning: None,
            context_size: 131072,
        };

        let player_turns = [
            "我推开活动室木门，把书包放在旧课桌上，先向在场的人报上名字「林砚」，打量屋里的怪谈档案柜和桌上的旧笔记。",
            "我凑近那本缺页的手抄怪谈簿，翻到目录页指着「旧馆四楼404室」问她，这页被撕掉的内容和上一任记录员失踪有关吗？",
            "我伸手接过她递来的标号404黄铜钥匙和旧式索尼录音笔，检查录音笔电量后放进校服内袋，提议趁天还没完全黑先去旧馆楼梯口看看。",
            "【检定结果：感知 1d100 = 24 / 68 → 成功】我们走到旧馆三楼转角时，我停下脚步屏住呼吸，仔细分辨楼上传来的规律滴水声和拖沓脚步声到底来自哪间教室。",
            "我握紧404钥匙，带头踏上四楼走廊，走到门牌歪斜的404室门口，试着把钥匙插进锈迹斑斑的锁孔拧开。",
            "推门进入404室后，我按亮手机手电筒扫过满地散落的旧考卷和北墙的铁皮档案柜，蹲下身捡起地上那张写着「第13页」字样的泛黄折纸。",
            "【检定结果：敏捷 1d100 = 89 / 62 → 失败】走廊外突然传来重物砸地的巨响，我猛地回头想去拉住门把手稳住身形，结果脚下一滑撞翻了身旁的木凳。",
            "我忍着膝盖的擦痛爬起来，立刻按下录音笔的播放键，想听听刚才指示灯闪烁时录下的那段杂音里究竟藏着什么声音。",
            "听完录音里的低语后，我意识到四楼的异常和活动室档案柜里封存的旧名单有关，立刻拉起同伴的手沿着安全通道撤回三楼活动室。",
            "回到活动室锁上门，我喘着气把404室捡到的泛黄第13页平摊在桌上，与手抄怪谈簿对齐，问她接下来我们该怎么破局。",
        ];

        let mut floor_reports = Vec::new();
        let mut floor5_seq: i32 = 0;
        let mut floor5_tables = gorp_core::sheets::TableData::new();
        let mut floor10_tables = gorp_core::sheets::TableData::new();

        for (idx, player_input) in player_turns.iter().enumerate() {
            let floor_no = idx + 1;
            let user_msg = store
                .append_user(&chat.id, player_input)
                .expect("append user");
            let history = store.all_messages(&chat.id).expect("all messages");
            let memory = crate::features::load_memory(&store, &chat.id).expect("load memory");
            let sheets = crate::features::active_sheets(&store).expect("active sheets");
            let table_data = memory.latest_tables();
            let recent_for_tables: String = history
                .iter()
                .rev()
                .take(4)
                .map(|m| m.content.as_str())
                .collect::<Vec<_>>()
                .join("\n");
            let tables_prompt = if sheets.is_empty() {
                None
            } else {
                gorp_core::sheets::for_story(&sheets, &table_data, &recent_for_tables)
            };

            let mut extra = HashMap::new();
            extra.insert("gorp_person".into(), "第一人称（用「我」叙述）".into());
            extra.insert("gorp_words".into(), "600–950 字".into());
            extra.insert("gorp_hijack".into(), settings.hijack_macro().into());
            extra.insert("gorp_paraphrase".into(), settings.paraphrase_macro().into());
            extra.insert("gorp_style".into(), "冷峻写实、悬疑张力".into());

            let mut note = String::new();
            if !eff_preset.uses_macro("gorp_person") {
                if let Some(p) = settings.person_note() {
                    note.push_str(&p);
                    note.push_str("\n\n");
                }
            }
            if !eff_preset.uses_macro("gorp_words") {
                note.push_str("【正文篇幅】本轮 <contents> 正文字数控制在 600–950 字之间。\n\n");
            }
            if !eff_preset.uses_macro("gorp_hijack") {
                note.push_str(&settings.hijack_note());
                note.push_str("\n\n");
            }
            if !eff_preset.uses_macro("gorp_paraphrase") {
                note.push_str(&settings.paraphrase_note());
                note.push_str("\n\n");
            }
            if !card_profile.guidance.write.trim().is_empty() {
                note.push_str("【本卡正文要求】\n");
                note.push_str(card_profile.guidance.write.trim());
                note.push_str("\n\n");
            }
            note.push_str("【检定规则】已开启检定；若玩家本轮附带检定结果，严格按成败推进剧情，并在回复末尾给 3 条候选行动（可含 1 条检定项）。");

            let built = build_prompt(
                &eff_card,
                &history,
                &BuildOptions {
                    user_name: "林砚".into(),
                    person: settings.person.clone(),
                    override_words: true,
                    override_hijack: true,
                    note: Some(note),
                    table_context: tables_prompt.clone(),
                    extra_macros: extra,
                    ..Default::default()
                },
                Some(&eff_preset),
            );

            // Audit write prompt on key floors
            let joined_prompt = built
                .messages
                .iter()
                .map(|m| format!("[{}]\n{}", m.role, m.content))
                .collect::<Vec<_>>()
                .join("\n\n---\n\n");
            if matches!(floor_no, 1 | 5 | 6 | 10) {
                let _ = std::fs::write(
                    report_dir.join(format!("prompt_floor_{floor_no:02}.txt")),
                    &joined_prompt,
                );
            }
            let has_raw_macro = joined_prompt.contains("{{gorp_");
            let has_chronicle_in_prompt = (joined_prompt.contains("纪要表")
                || joined_prompt.contains("session_chronicle"))
                && table_data
                    .get("session_chronicle")
                    .or_else(|| table_data.get("chronicle"))
                    .or_else(|| table_data.get("chronicle_table"))
                    .or_else(|| table_data.get("纪要表"))
                    .is_some_and(|rows| !rows.is_empty());
            let write_has_prev = history.len() >= 2
                && joined_prompt.contains(
                    &history[history.len() - 2]
                        .content
                        .chars()
                        .take(24)
                        .collect::<String>(),
                );
            let write_has_curr =
                joined_prompt.contains(&user_msg.content.chars().take(20).collect::<String>());

            let reply = stream_model(
                &write_cfg,
                &built.messages,
                CancellationToken::new(),
                |_| {},
            )
            .await
            .expect("write generation failed");
            let assistant_msg = store
                .commit_assistant(&chat.id, &reply, None)
                .expect("commit assistant");

            // Run production due table fill (including periodic 纪要表 on Floor 5 & 10!)
            let fill_res = crate::commands::run_due_fill_with_config(
                &store,
                &chat,
                &assistant_msg,
                &settings,
                &fill_cfg,
            )
            .await;
            let fill_ok = fill_res.is_ok();
            let fill_err = fill_res.as_ref().err().cloned();

            let after_mem = crate::features::load_memory(&store, &chat.id).expect("reload memory");
            let after_tables = after_mem.latest_tables();
            let table_counts: HashMap<String, usize> = after_tables
                .iter()
                .map(|(k, v)| (k.clone(), v.len()))
                .collect();

            // Check prose stats (first person count, char count)
            let clean_prose = reply
                .replace("<contents>", "")
                .replace("</contents>", "")
                .trim()
                .to_owned();
            let char_count = clean_prose.chars().count();
            let first_person_hits = clean_prose.matches('我').count();

            floor_reports.push(json!({
                "floor": floor_no,
                "assistant_seq": assistant_msg.seq,
                "assistant_id": assistant_msg.id,
                "char_count": char_count,
                "first_person_hits": first_person_hits,
                "write_has_prev_floor": write_has_prev,
                "write_has_curr_input": write_has_curr,
                "has_raw_gorp_macro": has_raw_macro,
                "has_chronicle_in_prompt": has_chronicle_in_prompt,
                "prompt_chars": joined_prompt.chars().count(),
                "fill_ok": fill_ok,
                "fill_err": fill_err,
                "table_counts": table_counts,
                "player_input": player_input,
                "reply_preview": clean_prose.chars().take(260).collect::<String>(),
            }));

            println!(
                "[E2E F{:02}] seq={} chars={} '我'={} fill_ok={} tables_nonempty={} chronicle_injected={}",
                floor_no,
                assistant_msg.seq,
                char_count,
                first_person_hits,
                fill_ok,
                table_counts.values().filter(|&&c| c > 0).count(),
                has_chronicle_in_prompt,
            );

            if floor_no == 5 {
                floor5_seq = assistant_msg.seq;
                floor5_tables = after_tables.clone();
                let _ = std::fs::write(
                    report_dir.join("floor5_tables.json"),
                    serde_json::to_string_pretty(&floor5_tables).unwrap(),
                );
                let _ = std::fs::copy(sandbox_dir.join("gorp.db"), snap5_dir.join("gorp.db"));
            }
            if floor_no == 10 {
                floor10_tables = after_tables.clone();
                let _ = std::fs::write(
                    report_dir.join("floor10_tables.json"),
                    serde_json::to_string_pretty(&floor10_tables).unwrap(),
                );
                let _ = std::fs::copy(sandbox_dir.join("gorp.db"), snap10_dir.join("gorp.db"));
            }
        }

        // 6. Phase 6: Floor Rollback (delete_after to Floor 5) + Fork + Last-Floor Edit Recompute
        let deleted_count = store
            .delete_messages_after(&chat.id, floor5_seq)
            .expect("delete_after failed");
        let _ = crate::commands::rewind_threads(&store, &chat.id, floor5_seq);
        let alive_after_rewind: Vec<i64> = store
            .all_messages(&chat.id)
            .expect("msgs after rewind")
            .iter()
            .map(|m| m.id)
            .collect();
        let rewound_mem = crate::features::load_memory(&store, &chat.id).expect("load mem");
        crate::features::save_memory(&store, &chat.id, &rewound_mem).expect("save pruned mem");
        let rewound_tables = rewound_mem.latest_tables();
        let rollback_exact_match = rewound_tables == floor5_tables;
        let _ = std::fs::write(
            report_dir.join("rolled_back_tables.json"),
            serde_json::to_string_pretty(&rewound_tables).unwrap(),
        );

        // Save rolled-back DB snapshot for side-by-side UI screenshot
        let rolled_dir = base_scratch.join("e2e_rolled_back_snapshot");
        let _ = std::fs::remove_dir_all(&rolled_dir);
        std::fs::create_dir_all(&rolled_dir).expect("mkdir rolled");
        let _ = std::fs::copy(sandbox_dir.join("gorp.db"), rolled_dir.join("gorp.db"));

        // Fork from Floor 5 & generate 1 divergent Floor 6, then test edit_message_and_recompute
        let forked = store
            .fork_chat(&chat.id, Some(floor5_seq))
            .expect("fork_chat failed");
        crate::features::save_memory(&store, &forked.id, &rewound_mem).expect("copy mem to fork");
        let _ = store.append_user(
            &forked.id,
            "我没有进404室，而是转身跑下楼去找值班室保安求助。",
        );
        let f_hist = store.all_messages(&forked.id).expect("fork hist");
        let f_prompt = build_prompt(
            &eff_card,
            &f_hist,
            &BuildOptions {
                user_name: "林砚".into(),
                person: settings.person.clone(),
                ..Default::default()
            },
            Some(&eff_preset),
        );
        let f_reply = stream_model(
            &write_cfg,
            &f_prompt.messages,
            CancellationToken::new(),
            |_| {},
        )
        .await
        .expect("fork reply");
        let f_msg = store
            .commit_assistant(&forked.id, &f_reply, None)
            .expect("commit fork");
        let _ = crate::commands::run_due_fill_with_config(
            &store, &forked, &f_msg, &settings, &fill_cfg,
        )
        .await;
        let fork_tables_before_edit = crate::features::load_memory(&store, &forked.id)
            .expect("fork mem")
            .latest_tables();

        let recompute_res = crate::extras::edit_message_and_recompute_with_configs(
            &store,
            &forked.id,
            f_msg.id,
            "我刚跑下三楼楼梯，手里的404黄铜钥匙不慎掉进墙缝再也拿不出来，值班室里空无一人，我只好退回校门口。",
            None,
            Some(&fill_cfg),
        )
        .await;
        let recompute_ok = recompute_res.is_ok();
        let fork_tables_after_edit = crate::features::load_memory(&store, &forked.id)
            .expect("fork mem after edit")
            .latest_tables();

        let summary = json!({
            "card_id": card_summary.id,
            "chat_id": chat.id,
            "forked_chat_id": forked.id,
            "preset_refactor": {
                "secs": preset_secs,
                "old_tags": preset_old_tags,
                "prompt_edits": preset_prompt_edits,
                "regex_edits": preset_regex_edits,
                "macros": {
                    "gorp_person": eff_preset.uses_macro("gorp_person"),
                    "gorp_words": eff_preset.uses_macro("gorp_words"),
                    "gorp_hijack": eff_preset.uses_macro("gorp_hijack"),
                    "gorp_paraphrase": eff_preset.uses_macro("gorp_paraphrase"),
                    "gorp_style": eff_preset.uses_macro("gorp_style"),
                },
            },
            "card_refactor": {
                "secs": card_secs,
                "analysis_preview": card_analysis_preview,
                "write_guidance_len": card_profile.guidance.write.chars().count(),
                "update_guidance_len": card_profile.guidance.update.chars().count(),
            },
            "floors": floor_reports,
            "rollback": {
                "floor5_seq": floor5_seq,
                "deleted_messages": deleted_count,
                "alive_messages_after": alive_after_rewind.len(),
                "tables_exact_match_floor5": rollback_exact_match,
                "floor10_changed_vs_floor5": floor10_tables != floor5_tables,
                "fork_diverged_from_floor5": fork_tables_before_edit != floor5_tables,
                "recompute_ok": recompute_ok,
                "recompute_changed_tables": fork_tables_after_edit != fork_tables_before_edit,
            }
        });
        std::fs::write(
            report_dir.join("summary.json"),
            serde_json::to_string_pretty(&summary).unwrap(),
        )
        .expect("write summary.json");
        println!("E2E_10FLOOR_DONE rollback_exact_match={rollback_exact_match} recompute_ok={recompute_ok}");
    }

    #[tokio::test]
    #[ignore]
    async fn live_e2e_floors_11_to_15_default_sheets_and_rollback_restore() {
        let base_scratch = std::path::PathBuf::from(
            r"C:\Users\Laptop\.gemini\antigravity\brain\6c248eb3-1c49-4b93-826e-33193363a810\scratch",
        );
        let src_sandbox = base_scratch.join("e2e_10floor_sandbox");
        let src_db = base_scratch.join("e2e_floor10_snapshot").join("gorp.db");
        let sandbox_dir = base_scratch.join("e2e_15floor_sandbox");
        let report_dir = base_scratch.join("e2e_15floor_report");
        let snap15_dir = base_scratch.join("e2e_15floor_snapshot");
        let rolled_dir = base_scratch.join("e2e_15floor_rolled_back");
        for d in [&sandbox_dir, &report_dir, &snap15_dir, &rolled_dir] {
            let _ = std::fs::remove_dir_all(d);
            std::fs::create_dir_all(d).expect("mkdir");
        }
        fn copy_dir_all(src: &std::path::Path, dst: &std::path::Path) {
            let _ = std::fs::create_dir_all(dst);
            if let Ok(entries) = std::fs::read_dir(src) {
                for entry in entries.flatten() {
                    let p = entry.path();
                    let target = dst.join(entry.file_name());
                    if p.is_dir() {
                        copy_dir_all(&p, &target);
                    } else {
                        let _ = std::fs::copy(&p, &target);
                    }
                }
            }
        }
        copy_dir_all(&src_sandbox, &sandbox_dir);
        std::fs::copy(&src_db, sandbox_dir.join("gorp.db")).expect("copy floor10 db");

        crate::secrets::init_data_root(sandbox_dir.clone());
        let store = gorp_core::Store::open(&sandbox_dir).expect("open sandbox db");
        let ds_prof = store
            .profile("ds-e2e")
            .expect("read ds-e2e")
            .expect("ds-e2e profile missing in sandbox");
        let api_key = crate::commands::read_secret(&ds_prof.id).expect("read ds-e2e api key");
        let cards = store.list_cards().expect("list cards");
        let card_sum = cards
            .iter()
            .find(|c| c.name.contains("怪谈社"))
            .expect("怪谈社 card")
            .clone();
        let raw_card = store.read_card(&card_sum.id).expect("read card");

        // 1. Cancel custom sheets on CardProfile -> fall back to Default 10-table template!
        let mut card_profile =
            crate::workbench::load_profile(&store, &card_sum.id).expect("load profile");
        card_profile.sheets = None;
        crate::workbench::save_profile(&store, &card_sum.id, &card_profile)
            .expect("save profile without custom sheets");

        let default_sheets = crate::features::resolve_card_sheets(&store, &card_sum.id)
            .expect("resolve default sheets");
        assert!(
            default_sheets.len() >= 8,
            "expected default sheet template (got {} sheets)",
            default_sheets.len()
        );
        let sheet_names: Vec<String> = default_sheets.iter().map(|s| s.name.clone()).collect();
        println!(
            "[15F] Using default sheets ({}): {:?}",
            default_sheets.len(),
            sheet_names
        );

        let chats = store.list_chats(&card_sum.id).expect("list chats");
        let chat = chats
            .iter()
            .find(|c| !c.title.contains("分支"))
            .or_else(|| chats.first())
            .expect("chat")
            .clone();
        let before_10_msgs = store.all_messages(&chat.id).expect("msgs f10");
        let floor10_seq = before_10_msgs.last().map(|m| m.seq).unwrap_or(20);
        println!(
            "[15F] Starting from Floor 10: {} messages, last seq={}",
            before_10_msgs.len(),
            floor10_seq
        );

        let effective_card =
            crate::workbench::apply_profile_to_card(&store, &card_sum.id, raw_card);
        let active_preset = crate::features::active_preset(&store)
            .expect("active preset")
            .expect("preset missing");
        let settings = store.card_settings(&card_sum.id).expect("card settings");

        let write_cfg = gorp_core::model::ModelConfig {
            kind: ds_prof.kind.clone(),
            endpoint: ds_prof.endpoint.clone(),
            model: ds_prof.model.clone(),
            api_key: api_key.clone(),
            temperature: 0.7,
            max_tokens: 8192,
            reasoning: None,
            context_size: 128_000,
        };
        let fill_cfg = gorp_core::model::ModelConfig {
            kind: ds_prof.kind.clone(),
            endpoint: ds_prof.endpoint.clone(),
            model: ds_prof.model.clone(),
            api_key: api_key.clone(),
            temperature: 0.1,
            max_tokens: 8192,
            reasoning: None,
            context_size: 128_000,
        };

        // 2. Continue from Floor 5 -> Floor 15 (10 new floors -> true 15-floor conversation!) WITHOUT refilling old floors during the run
        let extra_turns: [(&str, Option<&str>); 10] = [
            (
                "推门进入404室后，我按亮手机手电筒扫过满地散落的旧考卷和北墙的铁皮档案柜，蹲下身捡起地上那张写着「第13页」字样的泛黄折纸。",
                None,
            ),
            (
                "走廊外突然传来重物砸地的巨响，我猛地回头想去拉住门把手稳住身形，结果脚下一滑撞翻了身旁的木凳。",
                Some("敏捷 1d100 = 89 / 62 → 失败"),
            ),
            (
                "我忍着膝盖的擦痛爬起来，立刻按下录音笔的播放键，想听听刚才指示灯闪烁时录下的那段杂音里究竟藏着什么声音。",
                None,
            ),
            (
                "听完录音里的低语后，我意识到四楼的异常和活动室档案柜里封存的旧名单有关，立刻拉起绮罗香的手沿着安全通道撤回二楼活动室。",
                None,
            ),
            (
                "回到活动室锁上门，我喘着气把404室捡到的泛黄「第13页」平摊在桌上，与手抄怪谈簿的撕口对齐，问她接下来我们该怎么破局。",
                None,
            ),
            (
                "我把台灯灯罩压低到离纸面十厘米，让光线斜斜扫过「第13页」背面的压痕，和绮罗香一起辨认上面被划掉的敲门次数规则。",
                None,
            ),
            (
                "我起身打开活动室最底层的铁皮档案柜，翻出去年冬天的社团借阅与值日登记簿，把上一任记录员留下的签名和「第13页」的钢笔字迹逐笔比对。",
                Some("智力 1d100 = 31 / 74 → 成功"),
            ),
            (
                "就在我们对上名字的那一刻，活动室门外的走廊尽头响起三长两短的敲门声，走廊灯光骤暗，我立刻示意绮罗香点亮怀里的青行灯。",
                None,
            ),
            (
                "青行灯的幽蓝火苗映出门缝下渗进来的水痕，我屏息捕捉她讲述怪谈时的关键词，高喊「不是『半夜索命的敲门声』，而是『放学后值日生拍打黑板擦的回音』」强行改写！",
                Some("感知 1d100 = 19 / 68 → 成功"),
            ),
            (
                "刺骨的寒意瞬间散成带着粉笔灰味的暖风，异象在荒诞的余韵中彻底消散。我长舒一口气，把泛黄的「第13页」夹回怪谈簿，和绮罗香一起在灯下记下这次白物语的结末。",
                None,
            ),
        ];

        let mut floor_reports = Vec::new();
        let mut floor10_seq_actual = floor10_seq;
        for (idx, (player_text, dice_opt)) in extra_turns.iter().enumerate() {
            let floor_no = 6 + idx;
            let user_input = if let Some(d) = dice_opt {
                format!("【检定结果：{d}】{player_text}")
            } else {
                (*player_text).to_owned()
            };
            let _ = store
                .append_user(&chat.id, &user_input)
                .expect("append user");
            let history = store.all_messages(&chat.id).expect("history");
            let prev_assistant_text = history
                .iter()
                .rev()
                .find(|m| m.role == "assistant")
                .map(|m| m.content.clone())
                .unwrap_or_default();

            let mut extra = std::collections::HashMap::new();
            extra.insert("gorp_person".into(), "第一人称（我）".into());
            extra.insert("gorp_words".into(), "600–950 字".into());
            extra.insert("gorp_hijack".into(), settings.hijack_macro().into());
            extra.insert("gorp_paraphrase".into(), settings.paraphrase_macro().into());
            extra.insert("gorp_style".into(), "冷峻写实、悬疑张力".into());

            let mut note = String::new();
            if !active_preset.uses_macro("gorp_person") {
                if let Some(p) = settings.person_note() {
                    note.push_str(&p);
                    note.push_str("\n\n");
                }
            }
            if !active_preset.uses_macro("gorp_words") {
                note.push_str("【正文篇幅】本轮 <contents> 正文字数控制在 600–950 字之间。\n\n");
            }
            if !active_preset.uses_macro("gorp_hijack") {
                note.push_str(&settings.hijack_note());
                note.push_str("\n\n");
            }
            if !active_preset.uses_macro("gorp_paraphrase") {
                note.push_str(&settings.paraphrase_note());
                note.push_str("\n\n");
            }
            if !card_profile.guidance.write.trim().is_empty() {
                note.push_str("【本卡正文要求】\n");
                note.push_str(card_profile.guidance.write.trim());
                note.push_str("\n\n");
            }
            note.push_str("【检定规则】已开启检定；若玩家本轮附带检定结果，严格按成败推进剧情。");

            let built = gorp_core::preset::build_prompt(
                &effective_card,
                &history,
                &gorp_core::preset::BuildOptions {
                    user_name: "林砚".into(),
                    person: settings.person.clone(),
                    override_words: true,
                    override_hijack: true,
                    note: Some(note),
                    extra_macros: extra,
                    ..Default::default()
                },
                Some(&active_preset),
            );
            let prompt_dump = built
                .messages
                .iter()
                .map(|m| format!("[{}]\n{}", m.role, m.content))
                .collect::<Vec<_>>()
                .join("\n\n---\n\n");
            let _ = std::fs::write(
                report_dir.join(format!("prompt_floor_{floor_no:02}.txt")),
                &prompt_dump,
            );

            let prev_snippet: String = prev_assistant_text.chars().take(24).collect();
            let curr_snippet: String = user_input.chars().take(24).collect();
            let has_prev = prev_snippet.is_empty() || prompt_dump.contains(&prev_snippet);
            let has_curr = prompt_dump.contains(&curr_snippet);
            let has_raw_macro = prompt_dump.contains("{{gorp_");

            let reply = gorp_core::llm::stream_model(
                &write_cfg,
                &built.messages,
                tokio_util::sync::CancellationToken::new(),
                |_| {},
            )
            .await
            .unwrap_or_else(|e| panic!("Floor {floor_no} write failed: {e}"));
            let assistant_msg = store
                .commit_assistant(&chat.id, &reply, None)
                .expect("commit assistant");
            if floor_no == 10 {
                floor10_seq_actual = assistant_msg.seq;
            }

            let char_count = reply.chars().count();
            let first_person_hits = reply.matches('我').count();
            println!(
                "[15F F{:02}] seq={} chars={} '我'={} prev={} curr={} raw_macro={}",
                floor_no,
                assistant_msg.seq,
                char_count,
                first_person_hits,
                has_prev,
                has_curr,
                has_raw_macro
            );
            floor_reports.push(serde_json::json!({
                "floor": floor_no,
                "seq": assistant_msg.seq,
                "prompt_chars": prompt_dump.chars().count(),
                "has_prev_floor": has_prev,
                "has_curr_input": has_curr,
                "has_raw_gorp_macro": has_raw_macro,
                "char_count": char_count,
                "first_person_hits": first_person_hits,
                "reply_preview": reply.chars().take(220).collect::<String>(),
            }));
        }

        // 3. Now refill ALL 15 floors from scratch using the Default 10-table template!
        let all_15_msgs = store.all_messages(&chat.id).expect("all 15 msgs");
        let last_msg = all_15_msgs.last().expect("last msg").clone();
        let mut fresh_tables = gorp_core::sheets::TableData::new();

        // Build full 15-floor transcript span for full-history refill
        let full_15_span = all_15_msgs
            .iter()
            .map(|m| {
                let who = match m.role.as_str() {
                    "opening" => "【开场白】",
                    "user" => "【玩家】",
                    _ => "【正文】",
                };
                let snippet: String = m.content.trim().chars().take(650).collect();
                format!("第 {} 层 {who}\n{snippet}", m.seq)
            })
            .collect::<Vec<_>>()
            .join("\n\n");

        let is_opt = |s: &gorp_core::sheets::Sheet| {
            let nl = s.name.to_lowercase();
            let dl = s.ddl.to_lowercase();
            nl.contains("option")
                || s.name.contains("选项")
                || s.name.contains("检定建议")
                || dl.contains("action_options")
                || dl.contains("check_cmd")
        };
        let core_sheets: Vec<_> = default_sheets
            .iter()
            .filter(|s| !s.periodic && !is_opt(s))
            .cloned()
            .collect();
        let opt_and_periodic: Vec<_> = default_sheets
            .iter()
            .filter(|s| s.periodic || is_opt(s))
            .cloned()
            .collect();

        let pass1_guidance = format!(
            "【全量重填 1-15 楼】请综合以下完整 1-15 楼剧情，一次性完整填写主角信息、重要角色（含基础属性 5-95，如力量/敏捷/体质/智力/感知/魅力）、世界状态、物品、关系与事件表。\n\n{full_15_span}"
        );
        let pass1_res = crate::extras::fill_sheet_sql_with_config(
            &store,
            &card_sum.id,
            &fill_cfg,
            &core_sheets,
            &fresh_tables,
            &last_msg,
            &all_15_msgs,
            &settings,
            Some(&pass1_guidance),
        )
        .await;
        let pass1_ok = match pass1_res {
            Ok((sql, applied, _)) => {
                fresh_tables = applied.data;
                let _ = std::fs::write(report_dir.join("refill_pass1_sql.txt"), &sql);
                true
            }
            Err(e) => {
                let _ = std::fs::write(report_dir.join("refill_pass1_err.txt"), &e);
                println!("[15F] Pass 1 ERR: {e}");
                false
            }
        };

        let pass2_guidance = format!(
            "【全量重填 1-15 楼 · 选项表与纪要表】1) 为当前第 15 楼结末生成 4 条风格各异的候选行动写入选项表，并按角色属性清单给出至少 2 条带 COC 检定命令与难度（如「检定 感知 困难」「检定 智力 普通」）的行动；2) 综合完整 1-15 楼剧情为纪要表写入 3 条按阶段划分的完整纪要（S0001/S0002/S0003）。\n\n{full_15_span}"
        );
        let pass2_res = crate::extras::fill_sheet_sql_with_config(
            &store,
            &card_sum.id,
            &fill_cfg,
            &opt_and_periodic,
            &fresh_tables,
            &last_msg,
            &all_15_msgs,
            &settings,
            Some(&pass2_guidance),
        )
        .await;
        let pass2_ok = match pass2_res {
            Ok((sql, applied, _)) => {
                fresh_tables = applied.data;
                let _ = std::fs::write(report_dir.join("refill_pass2_sql.txt"), &sql);
                true
            }
            Err(e) => {
                let _ = std::fs::write(report_dir.join("refill_pass2_err.txt"), &e);
                println!("[15F] Pass 2 ERR: {e}");
                false
            }
        };

        // Persist fresh 15-floor default-table memory
        let mut mem15 = crate::features::load_memory(&store, &chat.id).expect("load mem15");
        mem15.tables.clear();
        mem15.tables.push(gorp_core::memory::TableSnapshot {
            at: last_msg.id,
            data: fresh_tables.clone(),
            filled: default_sheets.iter().map(|s| s.name.clone()).collect(),
        });
        crate::features::save_memory(&store, &chat.id, &mem15).expect("save mem15");

        let _ = std::fs::write(
            report_dir.join("floor15_default_tables.json"),
            serde_json::to_string_pretty(&fresh_tables).unwrap(),
        );

        // Verify AcuDice state (parsed COC check suggestions from action_options!)
        let dice_svc = gorp_core::acu_dice::DiceService::default();
        let dice_state = crate::extras::acu_dice_state_value(&store, &dice_svc, &chat.id)
            .expect("acu_dice_state_value");
        let _ = std::fs::write(
            report_dir.join("floor15_dice_state.json"),
            serde_json::to_string_pretty(&dice_state).unwrap(),
        );
        let suggestions_count = dice_state["suggestions"]
            .as_array()
            .map(|a| a.len())
            .unwrap_or(0);
        let check_suggestions_count = dice_state["suggestions"]
            .as_array()
            .map(|arr| {
                arr.iter()
                    .filter(|item| {
                        let cmd = item["command"].as_str().unwrap_or("");
                        !cmd.is_empty() && cmd != "无" && item["error"].is_null()
                    })
                    .count()
            })
            .unwrap_or(0);

        // Save Floor-15 snapshot DB (including WAL if present) for UI screenshot
        for ext in ["gorp.db", "gorp.db-wal", "gorp.db-shm"] {
            let src = sandbox_dir.join(ext);
            if src.exists() {
                let _ = std::fs::copy(&src, snap15_dir.join(ext));
            }
        }

        // 4. Test 3-slot Rollback Snapshot + Restore!
        let deleted = crate::extras::delete_after_inner(&store, &chat.id, floor10_seq_actual)
            .expect("delete_after_inner to floor 10");
        let snaps_after_rb = crate::extras::list_rollback_snapshots_inner(&store, &chat.id)
            .expect("list rollback snapshots");
        assert_eq!(snaps_after_rb.len(), 1, "expected 1 rollback snapshot");
        for ext in ["gorp.db", "gorp.db-wal", "gorp.db-shm"] {
            let src = sandbox_dir.join(ext);
            if src.exists() {
                let _ = std::fs::copy(&src, rolled_dir.join(ext));
            }
        }

        // Restore the snapshot -> must return to 31 messages + exact floor15_default_tables!
        let restored_count =
            crate::extras::restore_rollback_snapshot_inner(&store, &chat.id, &snaps_after_rb[0].id)
                .expect("restore_rollback_snapshot_inner");
        let msgs_after_restore = store.all_messages(&chat.id).expect("msgs after restore");
        let mem_after_restore =
            crate::features::load_memory(&store, &chat.id).expect("mem after restore");
        let restore_tables_exact = mem_after_restore.latest_tables() == fresh_tables;
        let restore_msgs_exact = msgs_after_restore.len() == all_15_msgs.len();

        // Test max-3 cap: perform 4 rollbacks on a scratch chat
        let cap_chat = store.create_chat(&card_sum.id, None).expect("cap chat");
        for i in 1..=5 {
            let _ = store.append_user(&cap_chat.id, &format!("u{i}")).unwrap();
            let _ = store
                .commit_assistant(&cap_chat.id, &format!("a{i}"), None)
                .unwrap();
        }
        for seq in [8, 6, 4, 2] {
            let _ = crate::extras::delete_after_inner(&store, &cap_chat.id, seq).unwrap();
        }
        let cap_snaps = crate::extras::list_rollback_snapshots_inner(&store, &cap_chat.id).unwrap();
        let max3_enforced = cap_snaps.len() == 3;
        assert!(
            max3_enforced,
            "expected max 3 rollback snapshots, got {}",
            cap_snaps.len()
        );

        let summary = serde_json::json!({
            "default_sheets_count": default_sheets.len(),
            "default_sheet_names": sheet_names,
            "floors_11_to_15": floor_reports,
            "refill_15floors": {
                "pass1_ok": pass1_ok,
                "pass2_ok": pass2_ok,
                "nonempty_tables": fresh_tables.iter().filter(|(_, rows)| !rows.is_empty()).map(|(k, r)| (k.clone(), r.len())).collect::<std::collections::BTreeMap<_, _>>(),
                "suggestions_count": suggestions_count,
                "check_suggestions_count": check_suggestions_count,
            },
            "rollback_restore": {
                "deleted_from_15_to_10": deleted,
                "snapshots_saved": snaps_after_rb.len(),
                "restored_msg_count": restored_count,
                "restore_msgs_exact": restore_msgs_exact,
                "restore_tables_exact": restore_tables_exact,
                "max3_enforced": max3_enforced,
            }
        });
        std::fs::write(
            report_dir.join("summary.json"),
            serde_json::to_string_pretty(&summary).unwrap(),
        )
        .expect("write summary.json");
        println!(
            "E2E_15FLOOR_DONE pass1={pass1_ok} pass2={pass2_ok} suggestions={suggestions_count} checks={check_suggestions_count} restore_msgs={restore_msgs_exact} restore_tables={restore_tables_exact} max3={max3_enforced}"
        );
    }

    #[tokio::test]
    #[ignore]
    async fn live_e2e_refill_15floors_and_rollback_verify() {
        let base_scratch = std::path::PathBuf::from(
            r"C:\Users\Laptop\.gemini\antigravity\brain\6c248eb3-1c49-4b93-826e-33193363a810\scratch",
        );
        let sandbox_dir = base_scratch.join("e2e_15floor_sandbox");
        let report_dir = base_scratch.join("e2e_15floor_report");
        let snap15_dir = base_scratch.join("e2e_15floor_snapshot");
        let rolled_dir = base_scratch.join("e2e_15floor_rolled_back");
        for d in [&snap15_dir, &rolled_dir] {
            let _ = std::fs::remove_dir_all(d);
            std::fs::create_dir_all(d).expect("mkdir");
        }
        crate::secrets::init_data_root(sandbox_dir.clone());
        let store = gorp_core::Store::open(&sandbox_dir).expect("open sandbox db");
        let ds_prof = store.profile("ds-e2e").unwrap().expect("ds-e2e");
        let api_key = crate::commands::read_secret(&ds_prof.id).expect("read ds-e2e api key");
        let fill_cfg = gorp_core::model::ModelConfig {
            kind: ds_prof.kind.clone(),
            endpoint: ds_prof.endpoint.clone(),
            model: ds_prof.model.clone(),
            api_key,
            temperature: 0.1,
            max_tokens: 16384,
            reasoning: None,
            context_size: 128_000,
        };
        let card_sum = store
            .list_cards()
            .unwrap()
            .into_iter()
            .find(|c| c.name.contains("怪谈社"))
            .expect("怪谈社");
        let mut card_profile = crate::workbench::load_profile(&store, &card_sum.id).unwrap();
        card_profile.sheets = None;
        card_profile.guidance.update = String::new();
        crate::workbench::save_profile(&store, &card_sum.id, &card_profile).unwrap();

        // Refresh 默认表格 from updated embedded default.json so check_suggestions uses the clean note
        let parsed_default = gorp_core::sheets::import_template(include_str!(
            "../../../core/assets/sheets/default.json"
        ))
        .unwrap();
        let _ = store.doc_put(
            "sheet",
            "默认表格",
            "默认表格",
            &serde_json::to_string(&parsed_default).unwrap(),
        );
        let _ = store.set_setting("active_sheet", Some("默认表格"));
        let default_sheets = crate::features::resolve_card_sheets(&store, &card_sum.id).unwrap();
        let chat = store
            .list_chats(&card_sum.id)
            .unwrap()
            .into_iter()
            .max_by_key(|c| store.all_messages(&c.id).map(|m| m.len()).unwrap_or(0))
            .expect("main chat");
        let all_15_msgs = store.all_messages(&chat.id).unwrap();
        assert_eq!(
            all_15_msgs.len(),
            31,
            "expected 31 messages (opening + 15 floors)"
        );
        let last_msg = all_15_msgs.last().unwrap().clone();
        let settings = store.card_settings(&card_sum.id).unwrap();

        let full_15_span = all_15_msgs
            .iter()
            .map(|m| {
                let who = match m.role.as_str() {
                    "opening" => "【开场白】",
                    "user" => "【玩家】",
                    _ => "【正文】",
                };
                let snippet: String = m.content.trim().chars().take(550).collect();
                format!("第 {} 层 {who}\n{snippet}", m.seq)
            })
            .collect::<Vec<_>>()
            .join("\n\n");

        let is_opt = |s: &gorp_core::sheets::Sheet| {
            let nl = s.name.to_lowercase();
            let dl = s.ddl.to_lowercase();
            nl.contains("option")
                || s.name.contains("选项")
                || s.name.contains("检定建议")
                || dl.contains("action_options")
                || dl.contains("check_cmd")
        };
        let core_sheets: Vec<_> = default_sheets
            .iter()
            .filter(|s| !s.periodic && !is_opt(s))
            .cloned()
            .collect();

        let is_char_or_global = |s: &gorp_core::sheets::Sheet| {
            s.name.contains("主角") || s.name.contains("角色") || s.name.contains("全局")
        };
        let char_sheets: Vec<_> = core_sheets
            .iter()
            .filter(|s| is_char_or_global(s))
            .cloned()
            .collect();
        let world_sheets: Vec<_> = core_sheets
            .iter()
            .filter(|s| !is_char_or_global(s))
            .cloned()
            .collect();

        let mut fresh_tables = gorp_core::sheets::TableData::new();
        let pass1a_guidance = format!(
            "【全量重填 1-15 楼 · 角色与全局状态】请综合以下完整 1-15 楼剧情，一次性完整填写：\n1) 主角信息（林砚，含 6 项基础属性 5-95，格式为「力量:45 敏捷:62 体质:54 智力:74 感知:68 魅力:49」及身份/穿着/当前状态）；\n2) 重要角色表（白川绮罗香、绪川沙绘，含在场状态与基础属性）；\n3) 全局数据表（当前时间、当前地点、阶段与氛围）。\n\n{full_15_span}"
        );
        let (sql1a, applied1a, _) = crate::extras::fill_sheet_sql_with_config(
            &store,
            &card_sum.id,
            &fill_cfg,
            &char_sheets,
            &fresh_tables,
            &last_msg,
            &all_15_msgs,
            &settings,
            Some(&pass1a_guidance),
        )
        .await
        .expect("pass1a failed");
        fresh_tables = applied1a.data;
        let _ = std::fs::write(report_dir.join("refill_pass1a_sql.txt"), &sql1a);

        let pass1b_guidance = format!(
            "【全量重填 1-15 楼 · 物品、任务与地图势力】请综合以下完整 1-15 楼剧情，补齐物品装备表（404黄铜钥匙、索尼录音笔、泛黄第13页、值日的黑板擦等）、任务表、世界地图点、地图元素表、势力表。\n\n{full_15_span}"
        );
        let (sql1b, applied1b, _) = crate::extras::fill_sheet_sql_with_config(
            &store,
            &card_sum.id,
            &fill_cfg,
            &world_sheets,
            &fresh_tables,
            &last_msg,
            &all_15_msgs,
            &settings,
            Some(&pass1b_guidance),
        )
        .await
        .expect("pass1b failed");
        fresh_tables = applied1b.data;
        let _ = std::fs::write(report_dir.join("refill_pass1b_sql.txt"), &sql1b);

        let opt_sheets: Vec<_> = default_sheets
            .iter()
            .filter(|s| is_opt(s))
            .cloned()
            .collect();
        let periodic_sheets: Vec<_> = default_sheets
            .iter()
            .filter(|s| s.periodic && !is_opt(s))
            .cloned()
            .collect();

        let pass2_guidance = "请结合当前第 15 楼结末与上方【角色属性清单】，为检定建议表生成 4 条风格各异的候选行动（row_id 1-4），其中至少 2 条必须带 COC 检定命令与难度（例如 `检定 感知 难度=困难`、`检定 智力`、`检定 敏捷 难度=困难`），其余可写 `无`。";
        let (sql2, applied2, _) = crate::extras::fill_sheet_sql_with_config(
            &store,
            &card_sum.id,
            &fill_cfg,
            &opt_sheets,
            &fresh_tables,
            &last_msg,
            &all_15_msgs,
            &settings,
            Some(pass2_guidance),
        )
        .await
        .expect("pass2 opt failed");
        fresh_tables = applied2.data;
        let _ = std::fs::write(report_dir.join("refill_pass2_sql.txt"), &sql2);

        let pass3_guidance = format!(
            "请综合以下完整 1-15 楼剧情，为纪要表写入 3 条按阶段划分的完整纪要（row_id 1-3，编码索引 S0001 / S0002 / S0003，分别概括 1-5 楼入社与旧馆探查、6-10 楼四〇四室与第13页、11-15 楼活动室比对与白物语改写结末）。\n\n{full_15_span}"
        );
        let (sql3, applied3, _) = crate::extras::fill_sheet_sql_with_config(
            &store,
            &card_sum.id,
            &fill_cfg,
            &periodic_sheets,
            &fresh_tables,
            &last_msg,
            &all_15_msgs,
            &settings,
            Some(&pass3_guidance),
        )
        .await
        .expect("pass3 summary failed");
        fresh_tables = applied3.data;
        let _ = std::fs::write(report_dir.join("refill_pass3_sql.txt"), &sql3);

        let mut mem15 = crate::features::load_memory(&store, &chat.id).unwrap();
        mem15.tables.clear();
        mem15.tables.push(gorp_core::memory::TableSnapshot {
            at: last_msg.id,
            data: fresh_tables.clone(),
            filled: default_sheets.iter().map(|s| s.name.clone()).collect(),
        });
        crate::features::save_memory(&store, &chat.id, &mem15).unwrap();

        let _ = std::fs::write(
            report_dir.join("floor15_default_tables.json"),
            serde_json::to_string_pretty(&fresh_tables).unwrap(),
        );

        let dice_svc = gorp_core::acu_dice::DiceService::default();
        let dice_state = crate::extras::acu_dice_state_value(&store, &dice_svc, &chat.id).unwrap();
        let _ = std::fs::write(
            report_dir.join("floor15_dice_state.json"),
            serde_json::to_string_pretty(&dice_state).unwrap(),
        );
        let suggestions_count = dice_state["suggestions"]
            .as_array()
            .map(|a| a.len())
            .unwrap_or(0);
        let check_suggestions_count = dice_state["suggestions"]
            .as_array()
            .map(|arr| {
                arr.iter()
                    .filter(|item| {
                        let cmd = item["command"].as_str().unwrap_or("");
                        !cmd.is_empty() && cmd != "无" && item["error"].is_null()
                    })
                    .count()
            })
            .unwrap_or(0);

        // Save Floor-15 snapshot DB (including WAL)
        for ext in ["gorp.db", "gorp.db-wal", "gorp.db-shm"] {
            let src = sandbox_dir.join(ext);
            if src.exists() {
                let _ = std::fs::copy(&src, snap15_dir.join(ext));
            }
        }

        // Rollback Floor 15 -> Floor 10 (seq 20), save rolled_back DB for Settings UI screenshot, then RESTORE!
        let _ = crate::extras::delete_after_inner(&store, &chat.id, 20).expect("rollback to f10");
        let snaps = crate::extras::list_rollback_snapshots_inner(&store, &chat.id).unwrap();
        assert!(!snaps.is_empty(), "expected rollback snapshot");
        for ext in ["gorp.db", "gorp.db-wal", "gorp.db-shm"] {
            let src = sandbox_dir.join(ext);
            if src.exists() {
                let _ = std::fs::copy(&src, rolled_dir.join(ext));
            }
        }
        let restored_count =
            crate::extras::restore_rollback_snapshot_inner(&store, &chat.id, &snaps[0].id)
                .expect("restore rollback snapshot");
        let msgs_after = store.all_messages(&chat.id).unwrap();
        let mem_after = crate::features::load_memory(&store, &chat.id).unwrap();
        let restore_msgs_exact = msgs_after.len() == 31;
        let restore_tables_exact = mem_after.latest_tables() == fresh_tables;
        assert!(restore_msgs_exact, "expected 31 messages restored");
        assert!(
            restore_tables_exact,
            "expected exact table snapshot restored"
        );

        let nonempty: std::collections::BTreeMap<String, usize> = fresh_tables
            .iter()
            .filter(|(_, r)| !r.is_empty())
            .map(|(k, r)| (k.clone(), r.len()))
            .collect();
        println!(
            "REFILL_15F_VERIFIED nonempty={:?} suggestions={} checks={} restored={} restore_tables_exact={}",
            nonempty, suggestions_count, check_suggestions_count, restored_count, restore_tables_exact
        );
    }

    #[test]
    #[ignore]
    fn export_15floor_novel_v2() {
        let base_scratch = std::path::PathBuf::from(
            r"C:\Users\Laptop\.gemini\antigravity\brain\6c248eb3-1c49-4b93-826e-33193363a810\scratch",
        );
        let sandbox = base_scratch.join("e2e_15floor_sandbox");
        let store = gorp_core::Store::open(&sandbox).expect("open sandbox");
        let card = store
            .list_cards()
            .unwrap()
            .into_iter()
            .find(|c| c.name.contains("怪谈社"))
            .expect("怪谈社");
        let chat = store
            .list_chats(&card.id)
            .unwrap()
            .into_iter()
            .max_by_key(|c| store.all_messages(&c.id).map(|m| m.len()).unwrap_or(0))
            .expect("main chat");
        let messages = store.all_messages(&chat.id).unwrap();
        let cover_png = store.card_cover(&card.id).ok().flatten();
        let mem = crate::features::load_memory(&store, &chat.id).unwrap();
        let tables = mem.latest_tables();
        let chronicle_titles: Vec<String> = tables
            .get("chronicle")
            .map(|rows| {
                rows.iter()
                    .filter_map(|r| r.get("summary").cloned())
                    .filter(|s| !s.trim().is_empty())
                    .collect()
            })
            .unwrap_or_default();
        let out_dir = std::path::PathBuf::from(r"C:\Users\Laptop\Desktop\AI\GORP\exports");
        let _ = std::fs::create_dir_all(&out_dir);
        let epub_path = out_dir.join("怪谈社_十五楼实测旅程.epub");
        let txt_path = out_dir.join("怪谈社_十五楼实测旅程.txt");
        let opts = gorp_core::novel::ExportOptions {
            mode: gorp_core::novel::NovelMode::PureNovel,
            target_chapter_chars: 4500,
            chronicle_titles: chronicle_titles.clone(),
            cover_png: cover_png.as_deref(),
            author: Some("林砚 × DeepSeek（GoRP）"),
            ..Default::default()
        };
        let epub_ch = gorp_core::novel::write_epub_with_options(
            &epub_path,
            "怪谈社 · 四〇四室与值日的黑板擦",
            "林砚",
            &messages,
            &opts,
        )
        .expect("write epub");
        let txt_ch = gorp_core::novel::write_txt_with_options(
            &txt_path,
            "怪谈社 · 四〇四室与值日的黑板擦",
            "林砚",
            &messages,
            &opts,
        )
        .expect("write txt");
        println!(
            "EXPORT_V2_OK chapters={epub_ch}/{txt_ch} titles={:?} cover_bytes={} epub_bytes={} txt_bytes={}",
            chronicle_titles,
            cover_png.as_ref().map(|b| b.len()).unwrap_or(0),
            std::fs::metadata(&epub_path).unwrap().len(),
            std::fs::metadata(&txt_path).unwrap().len(),
        );
    }
}
