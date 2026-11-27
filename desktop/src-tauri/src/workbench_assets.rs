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
#[path = "workbench_assets_tests.rs"]
mod tests;
