use std::collections::{HashMap, HashSet};
use std::time::{SystemTime, UNIX_EPOCH};

use gorp_core::llm::{stream_model, stream_with_tools};
use gorp_core::model::{CharacterCard, ModelConfig, PromptMessage, ToolCall, ToolSpec};
use gorp_core::preset::Preset;
use gorp_core::sheets::Sheet;
use gorp_core::CoreError;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::State;
use tokio_util::sync::CancellationToken;

use crate::commands::read_secret;
use crate::features;
use crate::AppState;

pub const PROFILE_KIND: &str = "card_profile";

/// 单步最大尝试次数（首次 + 重试 1 次，共 2 次）。
pub const STEP_MAX_ATTEMPTS: u8 = 2;
/// 模型可在程序固定清单之外追加的验收项上限。
pub const MAX_APPENDED_ACCEPT: usize = 8;

// ---- 工作台步骤 id（顺序对齐用户验收：盘点 → 读卡分析 → 记录表+阶段 → 世界书 → 正则+预设+开场白 → 验收修正 → 保存）----
pub const STEP_INVENTORY: &str = "inventory";
pub const STEP_READ_ANALYZE: &str = "read_analyze";
pub const STEP_SHEETS_GUIDE: &str = "sheets_guide";
pub const STEP_BOOK: &str = "book";
pub const STEP_REGEX_OPENING: &str = "regex_opening";
pub const STEP_REVIEW_FIX: &str = "review_fix";
pub const STEP_SAVE: &str = "save";

/// 初始化流水线里由模型驱动的步骤（盘点由程序统计、保存由前端按钮触发，都不在此列）。
pub const PIPELINE: [&str; 5] = [
    STEP_READ_ANALYZE,
    STEP_SHEETS_GUIDE,
    STEP_BOOK,
    STEP_REGEX_OPENING,
    STEP_REVIEW_FIX,
];

/// 初始化流水线的步骤顺序（保存步由前端落盘按钮触发，这里只登记顺序）。
pub fn step_order() -> Vec<(&'static str, &'static str)> {
    vec![
        (STEP_INVENTORY, "盘点"),
        (STEP_READ_ANALYZE, "读卡分析"),
        (STEP_SHEETS_GUIDE, "记录表+阶段"),
        (STEP_BOOK, "世界书"),
        (STEP_REGEX_OPENING, "正则+预设+开场白"),
        (STEP_REVIEW_FIX, "验收修正"),
        (STEP_SAVE, "保存"),
    ]
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct Guidance {
    pub plan: String,
    pub write: String,
    pub update: String,
    pub summary: String,
}

/// 程序内置的固定验收项：代码给出，不依赖模型发挥。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct AcceptItem {
    pub id: String,
    pub title: String,
    pub check: String,
    pub required: bool,
}

/// 被拒绝的模型追加项：条目原文 + 拒绝原因。
#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct RejectedItem {
    pub item: String,
    pub reason: String,
}

/// 一条验收结论。source：fixed=程序固定项 / added=模型追加项 / rejected=被拒项。
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReviewItem {
    pub item: String,
    pub pass: bool,
    #[serde(default)]
    pub note: String,
    #[serde(default = "default_source")]
    pub source: String,
    #[serde(default)]
    pub id: String,
}

fn default_source() -> String {
    "fixed".to_owned()
}

/// 单步状态：running / success / degraded / failed。
#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct StepStatus {
    pub id: String,
    pub label: String,
    #[serde(default)]
    pub state: String,
    #[serde(default)]
    pub reason: Option<String>,
    #[serde(default)]
    pub attempts: u8,
}

/// 全卡通读覆盖证明：记录总条目数、全景目录覆盖数、Agent 精读条目号列表、工具轮次以及是否覆盖完整。
#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ReadCoverage {
    pub total_entries: usize,
    #[serde(default)]
    pub cataloged_entries: usize,
    pub read_entries: usize,
    #[serde(default)]
    pub deep_read_indices: Vec<usize>,
    pub total_chars: usize,
    pub chunks: usize,
    pub full: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CardProfile {
    pub analysis: String,
    pub contract: Value,
    pub guidance: Guidance,
    pub sheets: Option<Vec<Sheet>>,
    pub regex: Value,
    pub book: Value,
    pub openings: HashMap<String, String>,
    pub review: Vec<ReviewItem>,
    pub model: String,
    pub updated_at: i64,
    pub customs: Vec<String>,
    #[serde(default)]
    pub accept_added: Vec<String>,
    #[serde(default)]
    pub accept_rejected: Vec<RejectedItem>,
    #[serde(default)]
    pub step_statuses: Vec<StepStatus>,
    #[serde(default)]
    pub read_coverage: Option<ReadCoverage>,
}

impl Default for CardProfile {
    fn default() -> Self {
        Self {
            analysis: String::new(),
            contract: json!({ "goal": "", "keep": [], "accept": [] }),
            guidance: Guidance::default(),
            sheets: None,
            regex: Value::Null,
            book: Value::Null,
            openings: HashMap::new(),
            review: Vec::new(),
            model: String::new(),
            updated_at: 0,
            customs: Vec::new(),
            accept_added: Vec::new(),
            accept_rejected: Vec::new(),
            step_statuses: Vec::new(),
            read_coverage: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorkbenchResult {
    pub profile: CardProfile,
    pub step: String,
    pub output: String,
    /// 本轮降级（重试用尽仍失败、沿用旧值）的步骤 id，前端据此提示。
    #[serde(default)]
    pub degraded: Vec<String>,
    /// 本轮实际跑过的步骤 id（续跑时已完成的步骤不在其中）。
    #[serde(default)]
    pub ran: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Inventory {
    pub kind: String,
    pub facts: Vec<String>,
    pub markers: Vec<String>,
    pub entries: usize,
    pub openings: usize,
    pub regex: usize,
}

fn now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|value| value.as_millis() as i64)
        .unwrap_or_default()
}

pub fn load_profile(store: &gorp_core::Store, card_id: &str) -> Result<CardProfile, String> {
    let text = store
        .doc_get(PROFILE_KIND, card_id)
        .map_err(|error| error.to_string())?;
    Ok(text
        .as_deref()
        .and_then(|text| serde_json::from_str::<CardProfile>(text).ok())
        .unwrap_or_default())
}

/// 落盘前统一锁定验收清单：固定项由程序补齐，追加项重新过校验。
/// 这是模型无法删改固定清单的最后一道闸，所有写 profile 的路径都经过它。
fn save_profile_locked(
    store: &gorp_core::Store,
    card_id: &str,
    profile: &CardProfile,
) -> Result<(), String> {
    let mut locked = profile.clone();
    lock_accept_checklist(&mut locked);
    store
        .doc_put(
            PROFILE_KIND,
            card_id,
            card_id,
            &serde_json::to_string(&locked).map_err(|error| error.to_string())?,
        )
        .map_err(|error| error.to_string())
}

pub(crate) fn save_profile(
    store: &gorp_core::Store,
    card_id: &str,
    profile: &CardProfile,
) -> Result<(), String> {
    save_profile_locked(store, card_id, profile)
}

pub(crate) fn parse_profile_book_edits(
    value: &Value,
    entries: &[gorp_core::model::WorldEntry],
) -> Vec<gorp_core::book_edits::BookEdit> {
    let Some(items) = value.as_array() else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for item in items {
        if item.get("fields").is_some_and(Value::is_object) {
            if let Ok(mut edit) =
                serde_json::from_value::<gorp_core::book_edits::BookEdit>(item.clone())
            {
                if edit.hash == 0 {
                    if let Some(entry) = edit.index.and_then(|i| entries.get(i)) {
                        if edit.comment.is_empty() {
                            edit.comment = entry.comment.clone();
                        }
                        edit.hash = gorp_core::book_edits::java_string_hash(&entry.content);
                    }
                }
                out.push(edit);
                continue;
            }
        }
        let Some(obj) = item.as_object() else {
            continue;
        };
        let action = obj
            .get("action")
            .and_then(Value::as_str)
            .unwrap_or_default();
        if action == "keep" || action.is_empty() {
            continue;
        }
        let reason = obj
            .get("reason")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned();
        let mut fields = serde_json::Map::new();
        for key in gorp_core::book_edits::FIELDS {
            if let Some(val) = obj.get(key) {
                let skip_empty = match val {
                    Value::String(s) => s.trim().is_empty(),
                    Value::Array(arr) => arr.is_empty() && action == "edit",
                    _ => false,
                };
                if !skip_empty {
                    fields.insert(key.to_owned(), val.clone());
                }
            }
        }
        if action == "add" {
            out.push(gorp_core::book_edits::BookEdit {
                action: "add".into(),
                index: None,
                comment: String::new(),
                hash: 0,
                fields,
                reason,
            });
        } else if matches!(action, "edit" | "drop") {
            let Some(idx) = obj
                .get("index")
                .and_then(Value::as_i64)
                .and_then(|v| usize::try_from(v).ok())
            else {
                continue;
            };
            let Some(entry) = entries.get(idx) else {
                continue;
            };
            out.push(gorp_core::book_edits::BookEdit {
                action: action.to_owned(),
                index: Some(idx),
                comment: entry.comment.clone(),
                hash: gorp_core::book_edits::java_string_hash(&entry.content),
                fields: if action == "drop" {
                    serde_json::Map::new()
                } else {
                    fields
                },
                reason,
            });
        }
    }
    out
}

/// 将工作台/调试器改造结果（世界书补丁与正则修改）在运行期覆盖到角色卡副本上，原卡文件保持不动。
/// 当卡级设置 `profile == Some(false)` 时直接返回原卡。
pub(crate) fn apply_profile_to_card(
    store: &gorp_core::Store,
    card_id: &str,
    mut card: CharacterCard,
) -> CharacterCard {
    if !store
        .card_settings(card_id)
        .unwrap_or_default()
        .use_profile()
    {
        return card;
    }
    let Ok(profile) = load_profile(store, card_id) else {
        return card;
    };
    if profile.book.as_array().is_some_and(|arr| !arr.is_empty()) {
        let entries = card
            .book
            .as_ref()
            .map(|book| book.entries.as_slice())
            .unwrap_or(&[]);
        let edits = parse_profile_book_edits(&profile.book, entries);
        if !edits.is_empty() {
            card.book = gorp_core::book_edits::apply_book_edits(card.book.as_ref(), &edits);
        }
    }
    if let Some(regex_items) = profile.regex.as_array().filter(|arr| !arr.is_empty()) {
        let has_actions = regex_items
            .iter()
            .any(|item| item.get("action").and_then(Value::as_str).is_some());
        let resolved = if has_actions {
            let current = card
                .extensions
                .get("regex_scripts")
                .and_then(Value::as_array)
                .map(Vec::as_slice)
                .unwrap_or(&[]);
            gorp_core::regex_scripts::apply_regex_decisions(&profile.regex, current)
                .map(Value::Array)
                .ok()
        } else {
            Some(Value::Array(regex_items.clone()))
        };
        if let Some(next_scripts) = resolved {
            if !card.extensions.is_object() {
                card.extensions = json!({});
            }
            if let Some(ext) = card.extensions.as_object_mut() {
                ext.insert("regex_scripts".into(), next_scripts);
            }
        }
    }
    if let Ok(binding) = store.worldbook_binding(card_id) {
        let mut extra_entries: Vec<gorp_core::model::WorldEntry> = Vec::new();
        for book_name in &binding.additional {
            if let Ok(Some(raw_entries)) = store.worldbook_read(book_name) {
                let parsed = gorp_core::card::parse_world_entries(&raw_entries);
                let applied =
                    crate::workbench_assets::apply_worldbook_profile(store, book_name, parsed);
                extra_entries.extend(applied);
            }
        }
        if !extra_entries.is_empty() {
            let mut book = card
                .book
                .take()
                .unwrap_or_else(|| gorp_core::model::CharacterBook {
                    name: String::new(),
                    entries: Vec::new(),
                    scan_depth: 4,
                    token_budget: 2048,
                    recursive: false,
                });
            book.entries.extend(extra_entries);
            card.book = Some(book);
        }
    }
    card
}

#[tauri::command]
pub fn workbench_profile(
    card_id: String,
    state: State<'_, AppState>,
) -> Result<CardProfile, String> {
    load_profile(&state.store, &card_id)
}

#[tauri::command]
pub fn workbench_save(
    card_id: String,
    profile: CardProfile,
    state: State<'_, AppState>,
) -> Result<CardProfile, String> {
    let mut profile = profile;
    // 前端可以把整个 profile 传回来，这里按程序清单重建验收项，防止固定项被删改。
    lock_accept_checklist(&mut profile);
    profile.updated_at = now();
    set_status(&mut profile, STEP_SAVE, "保存", "success", None, 1);
    save_profile(&state.store, &card_id, &profile)?;
    Ok(profile)
}

fn inventory(card: &CharacterCard) -> Inventory {
    let mut facts = Vec::new();
    facts.push(format!("角色：{}", card.name));
    if !card.creator.trim().is_empty() {
        facts.push(format!("作者：{}", card.creator));
    }
    for (label, value) in [
        ("描述", &card.description),
        ("性格", &card.personality),
        ("场景", &card.scenario),
        ("示例对话", &card.mes_example),
    ] {
        if !value.trim().is_empty() {
            facts.push(format!("{label}：{} 字", value.chars().count()));
        }
    }
    let mut markers = Vec::new();
    for token in [
        "UpdateVariable",
        "initvar",
        "StatusPlaceHolderImpl",
        "<status",
        "<options",
        "<think",
        "<plan",
        "<recap",
        "<imgthink",
        "image###",
        "<tableEdit",
    ] {
        if card.raw.to_string().contains(token) {
            markers.push(token.trim_start_matches('<').to_string());
        }
    }
    let kind = if card
        .tags
        .iter()
        .any(|tag| tag.to_lowercase().contains("character"))
    {
        "角色卡"
    } else if card
        .book
        .as_ref()
        .map(|book| !book.entries.is_empty())
        .unwrap_or(false)
    {
        "世界书角色卡"
    } else {
        "普通角色卡"
    };
    Inventory {
        kind: kind.into(),
        facts,
        markers,
        entries: card
            .book
            .as_ref()
            .map(|book| book.entries.len())
            .unwrap_or(0),
        openings: card.alternate_greetings.len() + usize::from(!card.first_mes.trim().is_empty()),
        regex: card
            .extensions
            .get("regex_scripts")
            .and_then(Value::as_array)
            .map(Vec::len)
            .unwrap_or(0),
    }
}

#[tauri::command]
pub fn workbench_inventory(
    card_id: String,
    state: State<'_, AppState>,
) -> Result<Inventory, String> {
    let card = state
        .store
        .read_card(&card_id)
        .map_err(|error| error.to_string())?;
    Ok(inventory(&card))
}

/// 去除卡片或世界书中嵌入的超大 `data:...;base64,...` 媒体串，避免撑爆大模型上下文窗口。
pub(crate) fn strip_base64_data_uris(text: &str) -> String {
    if !text.contains(";base64,") {
        return text.to_owned();
    }
    let bytes = text.as_bytes();
    let mut out = String::with_capacity(text.len().min(65536));
    let mut i = 0;
    while i < bytes.len() {
        if text[i..].starts_with("data:") {
            if let Some(rel) = text[i..].find(";base64,") {
                if rel < 64 {
                    let payload_start = i + rel + ";base64,".len();
                    let mut end = payload_start;
                    while end < bytes.len() {
                        let b = bytes[end];
                        if b.is_ascii_alphanumeric()
                            || matches!(b, b'+' | b'/' | b'=' | b'-' | b'_' | b'\r' | b'\n')
                        {
                            end += 1;
                        } else {
                            break;
                        }
                    }
                    if end > payload_start + 64 {
                        out.push_str("[base64媒体已省略]");
                        i = end;
                        continue;
                    }
                }
            }
        }
        let ch = text[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

pub(crate) fn truncate_chars_with_note(text: &str, max_chars: usize) -> String {
    let total = text.chars().count();
    if total <= max_chars {
        return text.to_owned();
    }
    let head: String = text.chars().take(max_chars).collect();
    format!("{head}\n…（已按预算截断，原文共 {total} 字）")
}

const MAX_WORKBENCH_CONTEXT_CHARS: usize = 52_000;

fn card_context(card: &CharacterCard, sheets: &[Sheet]) -> String {
    let mut out = String::new();
    out.push_str(&format!("【角色卡：{}】\n", card.name));
    for (label, value) in [
        ("描述", &card.description),
        ("性格", &card.personality),
        ("场景", &card.scenario),
        ("示例对话", &card.mes_example),
        ("系统提示", &card.system_prompt),
        ("历史后指令", &card.post_history_instructions),
        ("作者备注", &card.creator_notes),
    ] {
        if !value.trim().is_empty() {
            let cleaned = strip_base64_data_uris(value.trim());
            let capped = truncate_chars_with_note(&cleaned, 6_000);
            out.push_str(&format!("\n## {label}\n{capped}\n"));
        }
    }
    if !card.first_mes.trim().is_empty() {
        let cleaned = strip_base64_data_uris(card.first_mes.trim());
        let capped = truncate_chars_with_note(&cleaned, 3_500);
        out.push_str(&format!("\n## 开场白\n{capped}\n"));
    }
    if !card.alternate_greetings.is_empty() {
        let mut alt_budget = 4_800usize;
        for (index, greeting) in card.alternate_greetings.iter().enumerate() {
            if greeting.trim().is_empty() {
                continue;
            }
            if alt_budget == 0 {
                out.push_str(&format!(
                    "\n（其余 {} 条备选开场白将在开场白步骤单独处理）\n",
                    card.alternate_greetings.len().saturating_sub(index)
                ));
                break;
            }
            let cleaned = strip_base64_data_uris(greeting.trim());
            let take = alt_budget.min(600);
            let capped = truncate_chars_with_note(&cleaned, take);
            alt_budget = alt_budget.saturating_sub(capped.chars().count());
            out.push_str(&format!("\n## 备选开场 {}\n{capped}\n", index + 1));
        }
    }
    if let Some(book) = card.book.as_ref().filter(|book| !book.entries.is_empty()) {
        let mut sheets_buf = String::new();
        if !sheets.is_empty() {
            sheets_buf.push_str("\n【当前记录表模板】\n");
            for sheet in sheets {
                sheets_buf.push_str(&format!(
                    "\n### {}\n{}\n规则：{}\n",
                    sheet.name, sheet.ddl, sheet.note
                ));
            }
        }
        let used = out.chars().count() + sheets_buf.chars().count();
        let wb_budget = MAX_WORKBENCH_CONTEXT_CHARS.saturating_sub(used).max(8_000);
        let cleaned_entries: Vec<(usize, String, String, String, bool)> = book
            .entries
            .iter()
            .enumerate()
            .map(|(index, entry)| {
                let title = if entry.comment.trim().is_empty() {
                    entry.content.chars().take(20).collect::<String>()
                } else {
                    entry.comment.clone()
                };
                let keys = entry.keys.join("、");
                let body = strip_base64_data_uris(entry.content.trim());
                let lower = title.to_lowercase();
                let is_core = entry.constant
                    || lower.contains("initvar")
                    || lower.contains("rule")
                    || lower.contains("格式")
                    || lower.contains("规则")
                    || lower.contains("状态");
                (index, title, keys, body, is_core)
            })
            .collect();
        let total_wb_chars: usize = cleaned_entries
            .iter()
            .map(|(_, t, k, b, _)| t.chars().count() + k.chars().count() + b.chars().count() + 24)
            .sum();

        out.push_str(&format!("\n【世界书（共 {} 条）】\n", book.entries.len()));
        if total_wb_chars <= wb_budget {
            for (index, title, keys, body, _) in &cleaned_entries {
                out.push_str(&format!("\n### {index}「{title}」关键词：{keys}\n{body}\n"));
            }
        } else {
            out.push_str(
                "（世界书体量较大，已优先保留核心/常驻/规则条目全文，其余条目以摘要索引呈现）\n",
            );
            let mut rem = wb_budget;
            let mut listed = 0usize;
            // 第一轮：核心/常驻/规则条目优先给最多 1000 字
            for (index, title, keys, body, is_core) in &cleaned_entries {
                if !is_core || rem < 200 {
                    continue;
                }
                let capped = truncate_chars_with_note(body, 1_000.min(rem));
                let chunk = format!("\n### {index}「{title}」[核心] 关键词：{keys}\n{capped}\n");
                rem = rem.saturating_sub(chunk.chars().count());
                out.push_str(&chunk);
                listed += 1;
            }
            // 第二轮：其余条目给精简索引（标题 + 关键词 + 80 字摘要）
            let mut omitted = 0usize;
            for (index, title, keys, body, is_core) in &cleaned_entries {
                if *is_core {
                    continue;
                }
                if rem < 80 {
                    omitted += 1;
                    continue;
                }
                let preview = truncate_chars_with_note(body, 80);
                let line = format!("- #{index}「{title}」关键词：{keys} | {preview}\n");
                let len = line.chars().count();
                if len <= rem {
                    out.push_str(&line);
                    rem = rem.saturating_sub(len);
                    listed += 1;
                } else {
                    omitted += 1;
                }
            }
            if omitted > 0 {
                out.push_str(&format!(
                    "\n（已展示 {listed} 条，另有 {omitted} 条长尾世界书条目因上下文预算省略）\n"
                ));
            }
        }
        out.push_str(&sheets_buf);
    } else if !sheets.is_empty() {
        out.push_str("\n【当前记录表模板】\n");
        for sheet in sheets {
            out.push_str(&format!(
                "\n### {}\n{}\n规则：{}\n",
                sheet.name, sheet.ddl, sheet.note
            ));
        }
    }
    out
}

#[cfg(test)]
#[derive(Debug, Clone)]
struct CardReadChunk {
    #[allow(dead_code)]
    part: usize,
    #[allow(dead_code)]
    total_parts: usize,
    entry_indices: Vec<usize>,
    #[allow(dead_code)]
    text: String,
}

/// 按字符上限切分超长单条文本（优先在换行处切分），保证零字符丢失。
#[cfg(test)]
fn split_long_block(text: &str, limit: usize) -> Vec<String> {
    let limit = limit.max(256);
    if text.chars().count() <= limit {
        return vec![text.to_owned()];
    }
    let mut parts = Vec::new();
    let mut cur = String::new();
    let mut cur_chars = 0usize;
    for line in text.split_inclusive('\n') {
        let line_chars = line.chars().count();
        if line_chars > limit {
            if !cur.is_empty() {
                parts.push(std::mem::take(&mut cur));
                cur_chars = 0;
            }
            let mut slice = String::new();
            let mut slice_chars = 0usize;
            for ch in line.chars() {
                slice.push(ch);
                slice_chars += 1;
                if slice_chars >= limit {
                    parts.push(std::mem::take(&mut slice));
                    slice_chars = 0;
                }
            }
            if !slice.is_empty() {
                cur = slice;
                cur_chars = slice_chars;
            }
            continue;
        }
        if cur_chars + line_chars > limit && !cur.is_empty() {
            parts.push(std::mem::take(&mut cur));
            cur_chars = 0;
        }
        cur.push_str(line);
        cur_chars += line_chars;
    }
    if !cur.is_empty() {
        parts.push(cur);
    }
    parts
}

/// 将整张角色卡（全部元数据 + 全部开场白 + 全部世界书条目，仅剥离二进制 Base64 媒体串）
/// 切分为互不重叠、零遗漏的通读分片，返回 `(chunks, total_entries, total_chars)`。
#[cfg(test)]
fn build_full_card_chunks(
    card: &CharacterCard,
    sheets: &[Sheet],
    max_chunk_chars: usize,
) -> (Vec<CardReadChunk>, usize, usize) {
    let limit = max_chunk_chars.max(1024);
    // 每个原子块：(可选世界书条目号, 文本)
    let mut blocks: Vec<(Option<usize>, String)> = Vec::new();

    let mut meta = format!("【角色卡：{}】\n", card.name);
    for (label, value) in [
        ("描述", &card.description),
        ("性格", &card.personality),
        ("场景", &card.scenario),
        ("示例对话", &card.mes_example),
        ("系统提示", &card.system_prompt),
        ("历史后指令", &card.post_history_instructions),
        ("作者备注", &card.creator_notes),
    ] {
        if !value.trim().is_empty() {
            let cleaned = strip_base64_data_uris(value.trim());
            meta.push_str(&format!("\n## {label}\n{cleaned}\n"));
        }
    }
    if !card.first_mes.trim().is_empty() {
        let cleaned = strip_base64_data_uris(card.first_mes.trim());
        meta.push_str(&format!("\n## 开场白\n{cleaned}\n"));
    }
    for (index, greeting) in card.alternate_greetings.iter().enumerate() {
        if !greeting.trim().is_empty() {
            let cleaned = strip_base64_data_uris(greeting.trim());
            meta.push_str(&format!("\n## 备选开场 {}\n{cleaned}\n", index + 1));
        }
    }
    if !sheets.is_empty() {
        meta.push_str("\n【当前记录表模板】\n");
        for sheet in sheets {
            meta.push_str(&format!(
                "\n### {}\n{}\n规则：{}\n",
                sheet.name, sheet.ddl, sheet.note
            ));
        }
    }
    for piece in split_long_block(&meta, limit) {
        blocks.push((None, piece));
    }

    let total_entries = card.book.as_ref().map(|b| b.entries.len()).unwrap_or(0);
    if let Some(book) = card.book.as_ref().filter(|b| !b.entries.is_empty()) {
        for (index, entry) in book.entries.iter().enumerate() {
            let title = if entry.comment.trim().is_empty() {
                entry.content.chars().take(20).collect::<String>()
            } else {
                entry.comment.clone()
            };
            let keys = entry.keys.join("、");
            let body = strip_base64_data_uris(entry.content.trim());
            let flag = if entry.constant { "[常驻]" } else { "" };
            let entry_text = format!("\n### #{index}「{title}」{flag} 关键词：{keys}\n{body}\n");
            for piece in split_long_block(&entry_text, limit) {
                blocks.push((Some(index), piece));
            }
        }
    }

    let total_chars: usize = blocks.iter().map(|(_, s)| s.chars().count()).sum();
    let mut chunks: Vec<CardReadChunk> = Vec::new();
    let mut cur_text = String::new();
    let mut cur_chars = 0usize;
    let mut cur_entries: Vec<usize> = Vec::new();

    for (entry_idx, text) in blocks {
        let len = text.chars().count();
        if !cur_text.is_empty() && cur_chars + len > limit {
            chunks.push(CardReadChunk {
                part: chunks.len() + 1,
                total_parts: 0,
                entry_indices: std::mem::take(&mut cur_entries),
                text: std::mem::take(&mut cur_text),
            });
            cur_chars = 0;
        }
        cur_text.push_str(&text);
        cur_chars += len;
        if let Some(idx) = entry_idx {
            if cur_entries.last().copied() != Some(idx) {
                cur_entries.push(idx);
            }
        }
    }
    if !cur_text.is_empty() {
        chunks.push(CardReadChunk {
            part: chunks.len() + 1,
            total_parts: 0,
            entry_indices: cur_entries,
            text: cur_text,
        });
    }
    let total_parts = chunks.len();
    for chunk in &mut chunks {
        chunk.total_parts = total_parts;
    }
    (chunks, total_entries, total_chars)
}

pub(crate) fn resolve_model_config(
    store: &gorp_core::Store,
    profile_id: &str,
    max_tokens: i64,
) -> Result<ModelConfig, String> {
    let profile = store
        .profile(profile_id)
        .map_err(|error| error.to_string())?
        .ok_or_else(|| "请选择工作台模型".to_owned())?;
    #[cfg(test)]
    let api_key = std::env::var("GORP_LIVE_TEST_KEY")
        .ok()
        .filter(|value| !value.trim().is_empty())
        .map(Ok)
        .unwrap_or_else(|| read_secret(&profile.id))?;
    #[cfg(not(test))]
    let api_key = read_secret(&profile.id)?;
    // 推理模型（如 DeepSeek R1/Flash/V4、Claude/Gemini 思考模式）会先消耗 reasoning_content，
    // 工作台经常需要输出完整世界书/预设/开场白 JSON，底线统一给到 32768，避免思考耗尽额度导致截断。
    let effective_max_tokens = max_tokens.max(profile.max_tokens).max(32768);
    Ok(ModelConfig {
        kind: profile.kind,
        endpoint: profile.endpoint,
        model: profile.model,
        api_key,
        temperature: 0.35,
        max_tokens: effective_max_tokens,
        reasoning: profile.reasoning.or_else(|| Some("low".into())),
        context_size: profile.context_size,
    })
}

async fn call_model_with_config(
    config: &ModelConfig,
    system: &str,
    user: &str,
) -> Result<String, String> {
    let messages = vec![
        PromptMessage::system(system.to_owned()),
        PromptMessage::user(user.to_owned()),
    ];
    stream_model(config, &messages, CancellationToken::new(), |_| {})
        .await
        .map_err(|error| match error {
            CoreError::Cancelled => "工作台已取消".to_owned(),
            other => other.to_string(),
        })
}

pub(crate) async fn call_model(
    store: &gorp_core::Store,
    profile_id: &str,
    system: &str,
    user: &str,
    max_tokens: i64,
) -> Result<String, String> {
    let config = resolve_model_config(store, profile_id, max_tokens)?;
    call_model_with_config(&config, system, user).await
}

/// 客观提取世界书条目的技术特征标签（仅作线索提示，不替 Agent 拍板分类）。
fn entry_objective_signals(title: &str, body: &str) -> Vec<&'static str> {
    let lower_title = title.to_lowercase();
    let lower_body = body.to_lowercase();
    let mut sig = Vec::new();
    if body.contains("<%") {
        sig.push("EJS");
    }
    if lower_body.contains("<style")
        || lower_body.contains("<script")
        || lower_body.contains("<div")
        || lower_body.contains("```html")
    {
        sig.push("HTML");
    }
    if lower_title.contains("initvar")
        || lower_body.contains("updatevariable")
        || lower_body.contains("jsonpatch")
        || lower_body.contains("_.add")
        || lower_body.contains("_.set")
        || lower_body.contains("stat_data")
    {
        sig.push("MVU");
    }
    if lower_title.contains("taverndb")
        || lower_body.contains("taverndb")
        || lower_body.contains("tableedit")
        || lower_title.contains("acu")
    {
        sig.push("DB");
    }
    if lower_body.contains("<thinking")
        || lower_body.contains("<analysis")
        || lower_title.contains("格式")
        || lower_title.contains("状态栏")
        || lower_title.contains("规则")
        || lower_title.contains("协议")
        || lower_title.contains("阶段")
    {
        sig.push("RULE");
    }
    sig
}

fn single_line_preview(text: &str, max_chars: usize) -> String {
    let compact: String = text
        .chars()
        .map(|c| {
            if c == '\n' || c == '\r' || c == '\t' {
                ' '
            } else {
                c
            }
        })
        .take(max_chars)
        .collect();
    compact.trim().to_owned()
}

/// 为工作台 Agent 生成 100% 零遗漏的「角色卡 + 绑定预设」客观全景目录。
///
/// 不论大卡还是小卡，都统一走这套全景目录 + 工具按需精读机制：
/// - 每一条世界书（含关闭的 `[InitVar]` 等条目）都会进入目录，绝不静默丢弃；
/// - 绑定预设的真实启用条目与正则脚本也会进入目录，便于 Agent 识别卡与预设的冲突点；
/// - 返回 `(catalog_text, total_entries, total_chars)`。
fn build_workbench_catalog(
    card: &CharacterCard,
    preset: Option<&Preset>,
    sheets: &[Sheet],
) -> (String, usize, usize) {
    let mut out = String::new();
    let mut total_chars = 0usize;

    out.push_str(&format!("【角色卡全景目录：{}】\n", card.name));
    for (field, label, value) in [
        ("description", "描述", &card.description),
        ("personality", "性格", &card.personality),
        ("scenario", "场景", &card.scenario),
        ("mes_example", "示例对话", &card.mes_example),
        ("system_prompt", "系统提示", &card.system_prompt),
        (
            "post_history_instructions",
            "历史后指令",
            &card.post_history_instructions,
        ),
        ("creator_notes", "作者备注", &card.creator_notes),
    ] {
        let trimmed = value.trim();
        if trimmed.is_empty() {
            continue;
        }
        let cleaned = strip_base64_data_uris(trimmed);
        let len = cleaned.chars().count();
        total_chars += len;
        if len <= 1200 {
            out.push_str(&format!("\n## {label} ({field}, {len}字)\n{cleaned}\n"));
        } else {
            let head: String = cleaned.chars().take(600).collect();
            out.push_str(&format!(
                "\n## {label} ({field}, {len}字，可用 read_card_field(\"{field}\") 读全文)\n{head}…\n"
            ));
        }
    }

    // 开场白目录
    let mut opening_lines = Vec::new();
    if !card.first_mes.trim().is_empty() {
        let cleaned = strip_base64_data_uris(card.first_mes.trim());
        let len = cleaned.chars().count();
        total_chars += len;
        opening_lines.push(format!(
            "- primary ({len}字): {}",
            single_line_preview(&cleaned, 90)
        ));
    }
    for (idx, greeting) in card.alternate_greetings.iter().enumerate() {
        if greeting.trim().is_empty() {
            continue;
        }
        let cleaned = strip_base64_data_uris(greeting.trim());
        let len = cleaned.chars().count();
        total_chars += len;
        opening_lines.push(format!(
            "- alternate:{idx} ({len}字): {}",
            single_line_preview(&cleaned, 90)
        ));
    }
    if !opening_lines.is_empty() {
        out.push_str(&format!(
            "\n【开场白目录（共 {} 条，可用 read_opening 读全文）】\n{}\n",
            opening_lines.len(),
            opening_lines.join("\n")
        ));
    }

    // 100% 世界书客观目录（零遗漏）
    let total_entries = card.book.as_ref().map(|b| b.entries.len()).unwrap_or(0);
    if let Some(book) = card.book.as_ref().filter(|b| !b.entries.is_empty()) {
        let preview_len = if total_entries <= 60 {
            60
        } else if total_entries <= 200 {
            36
        } else {
            20
        };
        out.push_str(&format!(
            "\n【世界书全景目录（共 {total_entries} 条，100% 列出，可用 read_entries 批量精读原文）】\n"
        ));
        for (idx, entry) in book.entries.iter().enumerate() {
            let body = strip_base64_data_uris(entry.content.trim());
            let len = body.chars().count();
            total_chars += len;
            let title = if entry.comment.trim().is_empty() {
                single_line_preview(&body, 20)
            } else {
                entry.comment.trim().to_owned()
            };
            let kind = if entry.constant { "C" } else { "K" };
            let state = if entry.enabled { "on" } else { "off" };
            let sigs = entry_objective_signals(&title, &body);
            let sig_str = if sigs.is_empty() {
                String::new()
            } else {
                format!(" [{}]", sigs.join(","))
            };
            let keys_str = if entry.keys.is_empty() {
                String::new()
            } else {
                let joined = entry.keys.join("、");
                format!(" 键:{}", single_line_preview(&joined, 30))
            };
            let preview = single_line_preview(&body, preview_len);
            out.push_str(&format!(
                "#{idx} [{kind}/{state} {len}字]{sig_str} 「{title}」{keys_str} | {preview}\n"
            ));
        }
    }

    // 卡内正则脚本目录
    if let Some(scripts) = card
        .extensions
        .get("regex_scripts")
        .and_then(Value::as_array)
        .filter(|arr| !arr.is_empty())
    {
        out.push_str(&format!(
            "\n【卡内正则脚本目录（共 {} 条，可用 read_regex(index, \"card\") 查详情）】\n",
            scripts.len()
        ));
        for (idx, item) in scripts.iter().enumerate() {
            let name = item
                .get("scriptName")
                .and_then(Value::as_str)
                .unwrap_or_default();
            let find = item
                .get("findRegex")
                .and_then(Value::as_str)
                .unwrap_or_default();
            let disabled = item
                .get("disabled")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            let state = if disabled { "off" } else { "on" };
            out.push_str(&format!(
                "- card#{idx} [{state}] {name} | find={}\n",
                single_line_preview(find, 80)
            ));
        }
    }

    // 绑定预设目录（只读对照，识别与角色卡的规则/标签冲突）
    if let Some(preset) = preset {
        let enabled_prompts = preset.enabled();
        out.push_str(&format!(
            "\n【当前绑定预设目录：「{}」（只读不改预设文件，仅用于识别思维链/格式标签/正则冲突；可用 read_preset_entry 查详情）】\n",
            preset.name
        ));
        let mut shown = 0usize;
        for item in enabled_prompts {
            if item.marker || item.content.trim().is_empty() {
                continue;
            }
            let len = item.content.chars().count();
            let preview = single_line_preview(&item.content, 36);
            out.push_str(&format!(
                "- id={} [{} {}字] 「{}」 | {}\n",
                item.identifier, item.role, len, item.name, preview
            ));
            shown += 1;
        }
        if shown == 0 {
            out.push_str("（预设无非空启用正文条目）\n");
        }
        if let Some(rx) = preset
            .raw
            .get("extensions")
            .and_then(|e| e.get("regex_scripts"))
            .and_then(Value::as_array)
            .filter(|arr| !arr.is_empty())
        {
            out.push_str(&format!(
                "预设自带正则脚本共 {} 条（可用 read_regex(index, \"preset\") 查详情）：\n",
                rx.len()
            ));
            for (idx, item) in rx.iter().enumerate() {
                let name = item
                    .get("scriptName")
                    .and_then(Value::as_str)
                    .unwrap_or_default();
                let find = item
                    .get("findRegex")
                    .and_then(Value::as_str)
                    .unwrap_or_default();
                let disabled = item
                    .get("disabled")
                    .and_then(Value::as_bool)
                    .unwrap_or(false);
                let state = if disabled { "off" } else { "on" };
                out.push_str(&format!(
                    "- preset#{idx} [{state}] {name} | find={}\n",
                    single_line_preview(find, 80)
                ));
            }
        }
    }

    if !sheets.is_empty() {
        out.push_str("\n【当前记录表模板】\n");
        for sheet in sheets {
            out.push_str(&format!(
                "\n### {}\n{}\n规则：{}\n",
                sheet.name, sheet.ddl, sheet.note
            ));
        }
    }

    (out, total_entries, total_chars)
}

fn workbench_tool_specs() -> Vec<ToolSpec> {
    vec![
        ToolSpec {
            name: "read_entries".into(),
            description: "批量读取指定世界书条目的完整原文（支持传入多个 #index 编号）。精读机制/格式/状态栏/HTML/变量/正则相关条目时优先批量调用。".into(),
            parameters: json!({
                "type": "object",
                "properties": {
                    "indices": {
                        "type": "array",
                        "items": { "type": "integer", "minimum": 0 },
                        "description": "要读取的世界书条目编号列表（对应目录中的 #0, #1, ...），建议每批 3-12 条"
                    },
                    "offset": {
                        "type": "integer",
                        "minimum": 0,
                        "description": "字符偏移（仅单条超长分页续读时使用，默认 0）"
                    },
                    "limit": {
                        "type": "integer",
                        "minimum": 500,
                        "maximum": 24000,
                        "description": "本次返回的最大字符数，默认 14000"
                    }
                },
                "required": ["indices"]
            }),
        },
        ToolSpec {
            name: "search_book".into(),
            description: "在整张卡的所有世界书标题、关键词和正文中按关键词检索（大小写不敏感），返回命中的 #index 与上下文片段。".into(),
            parameters: json!({
                "type": "object",
                "properties": {
                    "query": {
                        "type": "string",
                        "description": "要检索的关键词或标签名（如 状态栏、UpdateVariable、InitVar、regex、HTML 标签等）"
                    },
                    "max_results": {
                        "type": "integer",
                        "minimum": 1,
                        "maximum": 30,
                        "description": "最多返回条数，默认 15"
                    }
                },
                "required": ["query"]
            }),
        },
        ToolSpec {
            name: "read_opening".into(),
            description: "读取指定开场白的完整原文（如 primary、alternate:0）。".into(),
            parameters: json!({
                "type": "object",
                "properties": {
                    "key": {
                        "type": "string",
                        "description": "开场白标识：primary 或 alternate:0、alternate:1 等"
                    }
                },
                "required": ["key"]
            }),
        },
        ToolSpec {
            name: "read_regex".into(),
            description: "读取卡内或绑定预设中指定编号正则脚本的完整定义（findRegex、replaceString、placement 等）。".into(),
            parameters: json!({
                "type": "object",
                "properties": {
                    "index": { "type": "integer", "minimum": 0 },
                    "source": {
                        "type": "string",
                        "enum": ["card", "preset"],
                        "description": "card 表示角色卡正则，preset 表示绑定预设正则，默认 card"
                    }
                },
                "required": ["index"]
            }),
        },
        ToolSpec {
            name: "read_preset_entry".into(),
            description: "读取当前绑定预设中指定条目的完整内容（按 identifier 或标题关键字匹配），用于核对卡与预设的冲突。".into(),
            parameters: json!({
                "type": "object",
                "properties": {
                    "identifier": {
                        "type": "string",
                        "description": "预设条目的 identifier 或名称关键词"
                    }
                },
                "required": ["identifier"]
            }),
        },
        ToolSpec {
            name: "read_card_field".into(),
            description: "读取角色卡基础字段的完整内容（如 description、personality、scenario、mes_example、system_prompt、post_history_instructions、creator_notes）。".into(),
            parameters: json!({
                "type": "object",
                "properties": {
                    "field": { "type": "string" }
                },
                "required": ["field"]
            }),
        },
        ToolSpec {
            name: "read_skill".into(),
            description: "按名称读取工作台内置专项 Skill 规范，按当前任务自主选择 1-3 个查阅。".into(),
            parameters: json!({
                "type": "object",
                "properties": {
                    "name": {
                        "type": "string",
                        "enum": crate::workbench_assets::workbench_skill_names(),
                        "description": "要查阅的 Skill 名称"
                    }
                },
                "required": ["name"]
            }),
        },
    ]
}

fn execute_workbench_tool(
    call: &ToolCall,
    card: &CharacterCard,
    preset: Option<&Preset>,
    read_indices: &mut HashSet<usize>,
) -> String {
    let args = &call.arguments;
    match call.name.as_str() {
        "read_entries" => {
            let Some(book) = card.book.as_ref() else {
                return "该角色卡没有世界书条目。".to_owned();
            };
            let indices: Vec<usize> = args
                .get("indices")
                .and_then(Value::as_array)
                .map(|arr| {
                    arr.iter()
                        .filter_map(Value::as_u64)
                        .map(|n| n as usize)
                        .collect()
                })
                .unwrap_or_default();
            if indices.is_empty() {
                return "请提供非空的 indices 编号数组。".to_owned();
            }
            let offset = args.get("offset").and_then(Value::as_u64).unwrap_or(0) as usize;
            let limit = args
                .get("limit")
                .and_then(Value::as_u64)
                .unwrap_or(14_000)
                .clamp(500, 24_000) as usize;

            let mut buf = String::new();
            let mut used = 0usize;
            for idx in indices {
                let Some(entry) = book.entries.get(idx) else {
                    buf.push_str(&format!(
                        "\n### #{idx} （不存在，世界书共 {} 条）\n",
                        book.entries.len()
                    ));
                    continue;
                };
                read_indices.insert(idx);
                let title = if entry.comment.trim().is_empty() {
                    "(无标题)"
                } else {
                    entry.comment.trim()
                };
                let body = strip_base64_data_uris(entry.content.trim());
                let total_len = body.chars().count();
                let header = format!(
                    "\n### #{idx}「{title}」[{} / {} | 键：{} | 共{}字]\n",
                    if entry.constant {
                        "常驻"
                    } else {
                        "关键词"
                    },
                    if entry.enabled { "启用" } else { "关闭" },
                    entry.keys.join("、"),
                    total_len
                );
                let remaining = limit.saturating_sub(used);
                if remaining < 120 {
                    buf.push_str(&format!(
                        "\n（本次返回已达 {limit} 字上限，剩余条目请下一轮继续调用 read_entries）\n"
                    ));
                    break;
                }
                let body_slice: String = body
                    .chars()
                    .skip(offset)
                    .take(remaining.saturating_sub(header.chars().count()))
                    .collect();
                let slice_len = body_slice.chars().count();
                buf.push_str(&header);
                buf.push_str(&body_slice);
                buf.push('\n');
                if offset + slice_len < total_len {
                    buf.push_str(&format!(
                        "（本条已读至 {}/{total_len} 字，如需续读请传 offset={}）\n",
                        offset + slice_len,
                        offset + slice_len
                    ));
                }
                used += header.chars().count() + slice_len;
            }
            buf
        }
        "search_book" => {
            let Some(book) = card.book.as_ref() else {
                return "该角色卡没有世界书条目。".to_owned();
            };
            let query = args
                .get("query")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .trim();
            if query.is_empty() {
                return "query 不能为空。".to_owned();
            }
            let max_results = args
                .get("max_results")
                .and_then(Value::as_u64)
                .unwrap_or(15)
                .clamp(1, 30) as usize;
            let q_lower = query.to_lowercase();
            let mut hits = Vec::new();
            for (idx, entry) in book.entries.iter().enumerate() {
                let title = entry.comment.trim();
                let keys = entry.keys.join("、");
                let body = strip_base64_data_uris(entry.content.trim());
                let hit_title = title.to_lowercase().contains(&q_lower);
                let hit_keys = keys.to_lowercase().contains(&q_lower);
                let hit_body_pos = body.to_lowercase().find(&q_lower);
                if hit_title || hit_keys || hit_body_pos.is_some() {
                    let snippet = if let Some(byte_pos) = hit_body_pos {
                        let start_char = body[..byte_pos.min(body.len())]
                            .chars()
                            .count()
                            .saturating_sub(40);
                        let frag: String = body.chars().skip(start_char).take(120).collect();
                        single_line_preview(&frag, 120)
                    } else {
                        single_line_preview(&body, 80)
                    };
                    hits.push(format!(
                        "- #{idx}「{title}」[{}字] 键:{keys} | {snippet}",
                        body.chars().count()
                    ));
                    if hits.len() >= max_results {
                        break;
                    }
                }
            }
            if hits.is_empty() {
                format!("世界书中未检索到包含「{query}」的条目。")
            } else {
                format!(
                    "检索「{query}」命中 {} 条：\n{}",
                    hits.len(),
                    hits.join("\n")
                )
            }
        }
        "read_opening" => {
            let key = args
                .get("key")
                .and_then(Value::as_str)
                .unwrap_or("primary")
                .trim();
            let text = if key == "primary" {
                Some(card.first_mes.as_str())
            } else if let Some(rest) = key.strip_prefix("alternate:") {
                rest.parse::<usize>()
                    .ok()
                    .and_then(|i| card.alternate_greetings.get(i))
                    .map(String::as_str)
            } else {
                None
            };
            match text {
                Some(raw) if !raw.trim().is_empty() => {
                    truncate_chars_with_note(&strip_base64_data_uris(raw.trim()), 8_000)
                }
                _ => format!("未找到开场白「{key}」。"),
            }
        }
        "read_regex" => {
            let idx = args.get("index").and_then(Value::as_u64).unwrap_or(0) as usize;
            let source = args.get("source").and_then(Value::as_str).unwrap_or("card");
            let scripts = if source == "preset" {
                preset
                    .and_then(|p| p.raw.get("extensions"))
                    .and_then(|e| e.get("regex_scripts"))
                    .and_then(Value::as_array)
            } else {
                card.extensions
                    .get("regex_scripts")
                    .and_then(Value::as_array)
            };
            match scripts.and_then(|arr| arr.get(idx)) {
                Some(item) => {
                    let pretty = serde_json::to_string_pretty(item).unwrap_or_default();
                    truncate_chars_with_note(&strip_base64_data_uris(&pretty), 4_000)
                }
                None => format!("未找到 {source} 正则脚本 #{idx}。"),
            }
        }
        "read_preset_entry" => {
            let Some(preset) = preset else {
                return "当前未绑定预设。".to_owned();
            };
            let id = args
                .get("identifier")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .trim();
            let lower = id.to_lowercase();
            let found = preset
                .prompts
                .iter()
                .find(|p| p.identifier == id || p.name.to_lowercase().contains(&lower));
            match found {
                Some(item) => format!(
                    "预设「{}」条目 {}（{} / role={} / enabled={}）：\n{}",
                    preset.name,
                    item.identifier,
                    item.name,
                    item.role,
                    item.enabled,
                    truncate_chars_with_note(&item.content, 6_000)
                ),
                None => format!("预设「{}」中未找到条目「{id}」。", preset.name),
            }
        }
        "read_card_field" => {
            let field = args
                .get("field")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .trim();
            let raw = match field {
                "description" => &card.description,
                "personality" => &card.personality,
                "scenario" => &card.scenario,
                "mes_example" => &card.mes_example,
                "system_prompt" => &card.system_prompt,
                "post_history_instructions" => &card.post_history_instructions,
                "creator_notes" => &card.creator_notes,
                _ => return format!("未知基础字段「{field}」。"),
            };
            truncate_chars_with_note(&strip_base64_data_uris(raw.trim()), 8_000)
        }
        "read_skill" => {
            let name = args
                .get("name")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .trim();
            crate::workbench_assets::lookup_workbench_skill(name)
                .map(str::to_owned)
                .unwrap_or_else(|| {
                    format!(
                        "未找到 Skill「{name}」，可用 Skill：{}",
                        crate::workbench_assets::workbench_skill_names().join(", ")
                    )
                })
        }
        other => format!("未知工作台工具：{other}"),
    }
}

/// 统一工作台 Agent 工具调用循环（小卡与大卡走同一路径）。
/// 返回 `(final_reply, tool_rounds_used)`。
async fn run_workbench_agent(
    config: &ModelConfig,
    system: &str,
    user: &str,
    card: &CharacterCard,
    preset: Option<&Preset>,
    max_tool_rounds: usize,
    read_indices: &mut HashSet<usize>,
) -> Result<(String, usize), String> {
    let tools = workbench_tool_specs();
    let full_system = format!(
        "{system}\n\n{}",
        crate::workbench_assets::workbench_skill_catalog_prompt()
    );
    let mut messages = vec![
        PromptMessage::system(full_system),
        PromptMessage::user(user.to_owned()),
    ];
    let mut rounds_used = 0usize;

    for round in 0..=max_tool_rounds {
        let active_tools: &[ToolSpec] = if round < max_tool_rounds { &tools } else { &[] };
        let outcome = stream_with_tools(
            config,
            &messages,
            active_tools,
            CancellationToken::new(),
            |_| {},
        )
        .await
        .map_err(|error| match error {
            CoreError::Cancelled => "工作台已取消".to_owned(),
            other => other.to_string(),
        })?;

        if !outcome.calls.is_empty() && round < max_tool_rounds {
            rounds_used += 1;
            messages.push(PromptMessage::assistant_calls(
                outcome.text.clone(),
                outcome.calls.clone(),
            ));
            for tc in &outcome.calls {
                let result = execute_workbench_tool(tc, card, preset, read_indices);
                messages.push(PromptMessage::tool_result(
                    tc.id.clone(),
                    tc.name.clone(),
                    result,
                ));
            }
            if round + 1 == max_tool_rounds {
                messages.push(PromptMessage::user(
                    "工具调用轮次已达上限，请立即基于上面已读取的全部材料输出最终要求的 JSON，不要再调用工具。".to_owned(),
                ));
            }
            continue;
        }

        if outcome.text.trim().is_empty() {
            return Err("模型没有返回正文".to_owned());
        }
        return Ok((outcome.text, rounds_used));
    }

    Err("工作台 Agent 未在限定轮次内产出结果".to_owned())
}

/// 容错清理大模型输出的 JSON：去掉 `}`/`]` 前尾逗号，并把字符串字面量内未转义的换行转为 `\n`。
fn repair_llm_json(raw: &str) -> String {
    let chars: Vec<char> = raw.chars().collect();
    let mut out = String::with_capacity(raw.len() + 32);
    let mut i = 0;
    let mut in_string = false;
    let mut escaped = false;
    while i < chars.len() {
        let c = chars[i];
        if in_string {
            if escaped {
                out.push(c);
                escaped = false;
            } else if c == '\\' {
                out.push(c);
                escaped = true;
            } else if c == '"' {
                out.push(c);
                in_string = false;
            } else if c == '\n' {
                out.push_str("\\n");
            } else if c == '\r' {
                // 跳过 CR，交由 LF 统一输出 \n
            } else if c == '\t' {
                out.push_str("\\t");
            } else {
                out.push(c);
            }
            i += 1;
            continue;
        }
        if c == '"' {
            in_string = true;
            out.push(c);
            i += 1;
            continue;
        }
        if c == ',' {
            let mut look = i + 1;
            while look < chars.len() && chars[look].is_whitespace() {
                look += 1;
            }
            if look < chars.len() && (chars[look] == '}' || chars[look] == ']') {
                i += 1;
                continue;
            }
        }
        out.push(c);
        i += 1;
    }
    out
}

/// 优先提取 Markdown 围栏中的候选片段，其次返回原文。
fn json_candidates(reply: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let mut rest = reply;
    while let Some(open) = rest.find("```") {
        let after_open = &rest[open + 3..];
        let body_start = after_open.find('\n').map(|n| n + 1).unwrap_or(0);
        let after_header = &after_open[body_start..];
        if let Some(close) = after_header.find("```") {
            out.push(after_header[..close].trim());
            rest = &after_header[close + 3..];
        } else {
            break;
        }
    }
    out.push(reply);
    out
}

fn try_parse_json_delimited(text: &str, open: char, close: char) -> Option<Value> {
    let start = text.find(open)?;
    let end = text.rfind(close)?;
    if end <= start {
        return None;
    }
    let slice = &text[start..=end];
    if let Ok(v) = serde_json::from_str::<Value>(slice) {
        return Some(v);
    }
    let repaired = repair_llm_json(slice);
    serde_json::from_str::<Value>(&repaired).ok()
}

pub(crate) fn parse_json_reply(reply: &str) -> Value {
    for candidate in json_candidates(reply) {
        if let Some(value) = try_parse_json_delimited(candidate, '{', '}') {
            if value.is_object() {
                return value;
            }
        }
    }
    json!({ "text": reply.trim() })
}

fn parse_json_array(reply: &str) -> Result<Vec<Value>, String> {
    for candidate in json_candidates(reply) {
        if let Some(Value::Array(items)) = try_parse_json_delimited(candidate, '[', ']') {
            return Ok(items);
        }
    }
    Err("没有找到合法的 JSON 数组".to_owned())
}

fn guidance_from_value(value: &Value, existing: &Guidance) -> Guidance {
    Guidance {
        plan: value
            .get("plan")
            .and_then(Value::as_str)
            .map(str::trim)
            .map(str::to_owned)
            .unwrap_or_else(|| existing.plan.clone()),
        write: value
            .get("write")
            .and_then(Value::as_str)
            .map(str::trim)
            .map(str::to_owned)
            .unwrap_or_else(|| existing.write.clone()),
        update: value
            .get("update")
            .and_then(Value::as_str)
            .map(str::trim)
            .map(str::to_owned)
            .unwrap_or_else(|| existing.update.clone()),
        summary: value
            .get("summary")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|text| !text.is_empty())
            .map(str::to_owned)
            .unwrap_or_else(|| existing.summary.clone()),
    }
}

pub(crate) const BENCH: &str = "你是 Parink 的桌面工作台助手，负责把角色卡改造成适合多阶段生成的结构。只依据给定的卡材料，不编造没写的设定。输出要能直接拿来当提示词，不要谈你自己的过程。GoRP 核心统一标签规范：正文用 <contents>…</contents>、思维链用 <thinkings>…</thinkings>、构思用 <plans>…</plans>、总结/提要用 <summarys>…</summarys>、状态栏用 <status>…</status>、选项用 <options>…</options>；小众自定义标签（如吐槽）保持原样，不强行统一。";

// ---- 固定验收清单（程序内置，模型不可增删）----

/// 统一标签之外的旧写法别名（长名在前）。
const OLD_TAG_NAMES: &[&str] = &[
    "game_content",
    "main_text",
    "maintext",
    "content",
    "think_nya~",
    "think",
    "thinking",
    "summaries",
    "choices",
    "act_options",
    "status_bar",
    "current_event",
    "game",
    "choice",
    "actions",
    "statusbar",
    "summarization",
];

fn has_old_tag(text: &str, name: &str) -> bool {
    let lower = text.to_lowercase();
    lower.split('<').skip(1).any(|rest| {
        rest.strip_prefix('/')
            .unwrap_or(rest)
            .strip_prefix(name)
            .and_then(|rest| rest.as_bytes().first().copied())
            .is_some_and(|b| b == b'>' || b == b'/' || b.is_ascii_whitespace())
    })
}

fn has_contents_pair(text: &str) -> bool {
    text.split_once("<contents>")
        .is_some_and(|(_, rest)| rest.contains("</contents>"))
}

pub(crate) fn leftover_old_tags(text: &str) -> Vec<String> {
    OLD_TAG_NAMES
        .iter()
        .copied()
        .filter(|name| has_old_tag(text, name))
        .map(str::to_owned)
        .collect()
}

/// 程序内置固定验收清单：结构化数据，由代码给出，模型不能删除或替换。
pub fn fixed_accept_items() -> Vec<AcceptItem> {
    vec![
        AcceptItem {
            id: "f_stage_complete".into(),
            title: "阶段要求齐全".into(),
            check: "构思、正文、填表三段阶段要求都非空".into(),
            required: true,
        },
        AcceptItem {
            id: "f_sheet_rules".into(),
            title: "每张表有填表规则".into(),
            check: "每张记录表的 note（填表规则）非空".into(),
            required: true,
        },
        AcceptItem {
            id: "f_sheet_index".into(),
            title: "索引列都在表里".into(),
            check: "记录表 index 里的列名都能在本表列中找到".into(),
            required: true,
        },
        AcceptItem {
            id: "f_content_tag".into(),
            title: "正文要求写明 <contents>".into(),
            check: "正文阶段要求里写明正文包在 <contents>…</contents> 里".into(),
            required: true,
        },
        AcceptItem {
            id: "f_unified_tags".into(),
            title: "阶段要求和世界书用统一标签".into(),
            check: "阶段要求与世界书改动里没有 <game>/<choice> 等旧标签残留".into(),
            required: true,
        },
        AcceptItem {
            id: "f_opening_tags".into(),
            title: "开场白没有旧标签".into(),
            check: "改写后的开场白里没有旧标签残留".into(),
            required: false,
        },
    ]
}

/// 程序检查：对照固定清单逐项判定，输出带 source=fixed 的验收结论。
pub fn evaluate_fixed(profile: &CardProfile) -> Vec<ReviewItem> {
    let mut out = Vec::new();
    let g = &profile.guidance;

    let blank: Vec<&str> = [
        ("构思", g.plan.as_str()),
        ("正文", g.write.as_str()),
        ("填表", g.update.as_str()),
    ]
    .iter()
    .filter(|(_, value)| value.trim().is_empty())
    .map(|(label, _)| *label)
    .collect();
    out.push(ReviewItem {
        id: "f_stage_complete".into(),
        item: "阶段要求齐全".into(),
        pass: blank.is_empty(),
        note: if blank.is_empty() {
            String::new()
        } else {
            format!("缺：{}", blank.join("、"))
        },
        source: "fixed".into(),
    });

    match &profile.sheets {
        Some(sheets) if !sheets.is_empty() => {
            let no_note: Vec<&str> = sheets
                .iter()
                .filter(|sheet| sheet.note.trim().is_empty())
                .map(|sheet| sheet.name.as_str())
                .collect();
            out.push(ReviewItem {
                id: "f_sheet_rules".into(),
                item: "每张表有填表规则".into(),
                pass: no_note.is_empty(),
                note: if no_note.is_empty() {
                    String::new()
                } else {
                    format!("缺：{}", no_note.join("、"))
                },
                source: "fixed".into(),
            });

            let mut bad_index: Vec<String> = Vec::new();
            for sheet in sheets {
                if let Some(schema) = &sheet.schema {
                    let labels: std::collections::HashSet<&str> = schema
                        .columns
                        .iter()
                        .map(|column| column.label.as_str())
                        .collect();
                    for index in &sheet.index {
                        if !labels.contains(index.as_str()) {
                            bad_index.push(format!("{}.{}", sheet.name, index));
                        }
                    }
                }
            }
            out.push(ReviewItem {
                id: "f_sheet_index".into(),
                item: "索引列都在表里".into(),
                pass: bad_index.is_empty(),
                note: bad_index.join("、"),
                source: "fixed".into(),
            });
        }
        _ => out.push(ReviewItem {
            id: "f_sheet_rules".into(),
            item: "每张表有填表规则".into(),
            pass: true,
            note: "沿用模板，未生成新表".into(),
            source: "fixed".into(),
        }),
    }

    let has_content_tag = has_contents_pair(&g.write);
    out.push(ReviewItem {
        id: "f_content_tag".into(),
        item: "正文要求写明 <contents>".into(),
        pass: has_content_tag,
        note: if has_content_tag {
            String::new()
        } else {
            "缺：<contents>".into()
        },
        source: "fixed".into(),
    });

    let mut texts: Vec<&str> = vec![&g.plan, &g.write, &g.update, &g.summary];
    if let Some(entries) = profile.book.as_array() {
        for entry in entries {
            if let Some(content) = entry.get("content").and_then(Value::as_str) {
                texts.push(content);
            }
        }
    }
    let left = leftover_old_tags(&texts.join("\n"));
    out.push(ReviewItem {
        id: "f_unified_tags".into(),
        item: "阶段要求和世界书用统一标签".into(),
        pass: left.is_empty(),
        note: if left.is_empty() {
            String::new()
        } else {
            format!("还有旧标签：{}", left.join(" "))
        },
        source: "fixed".into(),
    });

    let opening_text = profile
        .openings
        .values()
        .cloned()
        .collect::<Vec<_>>()
        .join("\n");
    let left_open = leftover_old_tags(&opening_text);
    out.push(ReviewItem {
        id: "f_opening_tags".into(),
        item: "开场白没有旧标签".into(),
        pass: left_open.is_empty(),
        note: if left_open.is_empty() {
            String::new()
        } else {
            format!("还有旧标签：{}", left_open.join(" "))
        },
        source: "fixed".into(),
    });

    out
}

// ---- 模型追加验收项的校验与拒绝 ----

const OUT_OF_SCOPE_PRESET: &str = "聊天预设";
const OUT_OF_SCOPE_OPENING_STORY: [&str; 4] = ["初遇剧情", "新增剧情", "改写剧情", "开场白剧情"];
const OUT_OF_SCOPE_VARIABLE: [&str; 3] = ["变量结构", "新增变量", "MVU 结构"];
const OUT_OF_SCOPE_IMAGE: [&str; 4] = ["出图", "立绘", "画风", "插图"];

/// 验收项允许落地的产出对象关键词；不含任一关键词的条目视为不可执行的模糊项。
const CONCRETE_TARGETS: [&str; 20] = [
    "阶段要求",
    "构思",
    "正文",
    "填表",
    "总结",
    "记录表",
    "表",
    "世界书",
    "条目",
    "关键词",
    "正则",
    "标签",
    "content",
    "options",
    "status",
    "开场白",
    "选项",
    "状态栏",
    "变量",
    "列",
];

fn out_of_scope_reason(item: &str) -> Option<String> {
    if item.contains(OUT_OF_SCOPE_PRESET) {
        return Some("聊天预设文件（条目与预设正则）不在工作台产出范围".into());
    }
    if OUT_OF_SCOPE_OPENING_STORY
        .iter()
        .any(|keyword| item.contains(keyword))
    {
        return Some("开场白剧情文字与原卡内容不归本步改".into());
    }
    if OUT_OF_SCOPE_VARIABLE
        .iter()
        .any(|keyword| item.contains(keyword))
    {
        return Some("变量结构不在改造范围".into());
    }
    if OUT_OF_SCOPE_IMAGE
        .iter()
        .any(|keyword| item.contains(keyword))
    {
        return Some("出图不在工作台产出范围".into());
    }
    None
}

fn has_concrete_target(item: &str) -> bool {
    CONCRETE_TARGETS
        .iter()
        .any(|keyword| item.contains(keyword))
}

pub struct AcceptVerdict {
    pub accepted: Vec<String>,
    pub rejected: Vec<RejectedItem>,
}

/// 程序固定验收项的标题列表（顺序即展示顺序）。
pub fn fixed_accept_titles() -> Vec<String> {
    fixed_accept_items()
        .iter()
        .map(|item| item.title.clone())
        .collect()
}

/// 校验模型提议的追加验收项：固定清单之外最多 8 条；模糊、超范围、重复项拒绝并记录原因。
pub fn classify_accept_items(proposed: &[String]) -> AcceptVerdict {
    let fixed_titles = fixed_accept_titles();
    let mut accepted = Vec::new();
    let mut rejected = Vec::new();

    for raw in proposed {
        let item = raw.trim().to_owned();
        if item.is_empty() {
            rejected.push(RejectedItem {
                item: raw.trim().to_owned(),
                reason: "验收项为空".into(),
            });
            continue;
        }
        if accepted.len() >= MAX_APPENDED_ACCEPT {
            rejected.push(RejectedItem {
                item: item.clone(),
                reason: format!("追加数量超过上限 {} 条", MAX_APPENDED_ACCEPT),
            });
            continue;
        }
        if fixed_titles.iter().any(|title| title == &item) {
            rejected.push(RejectedItem {
                item: item.clone(),
                reason: "与程序固定项重复".into(),
            });
            continue;
        }
        if accepted.iter().any(|existing| existing == &item) {
            rejected.push(RejectedItem {
                item: item.clone(),
                reason: "与已接受的追加项重复".into(),
            });
            continue;
        }
        if item.chars().count() < 8 {
            rejected.push(RejectedItem {
                item: item.clone(),
                reason: "过于简短模糊，无法对照产出判断".into(),
            });
            continue;
        }
        if let Some(reason) = out_of_scope_reason(&item) {
            rejected.push(RejectedItem {
                item: item.clone(),
                reason,
            });
            continue;
        }
        if !has_concrete_target(&item) {
            rejected.push(RejectedItem {
                item: item.clone(),
                reason: "缺少可落地的检查对象（阶段要求/记录表/世界书/正则/标签/开场白/选项/状态栏/变量列）".into(),
            });
            continue;
        }
        accepted.push(item);
    }

    AcceptVerdict { accepted, rejected }
}

/// 锁定验收清单：`contract.accept` 恒等于「程序固定项 + 通过校验的追加项」。
///
/// 模型或前端改动过 `contract.accept`、`accept_added` 时，这里一律按程序清单重建：
/// 固定项补齐且顺序固定，追加项重新过 [classify_accept_items]（最多 [MAX_APPENDED_ACCEPT] 条），
/// 不合格的条目落到 `accept_rejected` 并带原因，不会静默消失。
pub fn lock_accept_checklist(profile: &mut CardProfile) -> AcceptVerdict {
    let fixed = fixed_accept_titles();
    let mut proposed: Vec<String> = profile.accept_added.clone();
    // contract 里固定项之外的条目也当作追加项重新校验（前端可改 contract）。
    if let Some(items) = profile.contract.get("accept").and_then(Value::as_array) {
        for item in items {
            let Some(text) = item.as_str() else { continue };
            let text = text.trim();
            if text.is_empty()
                || fixed.iter().any(|title| title == text)
                || proposed.iter().any(|existing| existing == text)
            {
                continue;
            }
            proposed.push(text.to_owned());
        }
    }
    let mut verdict = classify_accept_items(&proposed);
    // 之前记下的被拒项继续保留，不因为重新锁定而丢失拒绝原因。
    for rejected in &profile.accept_rejected {
        if verdict
            .rejected
            .iter()
            .any(|item| item.item == rejected.item)
        {
            continue;
        }
        verdict.rejected.push(rejected.clone());
    }

    let mut accept = fixed;
    accept.extend(verdict.accepted.iter().cloned());
    match profile.contract.as_object_mut() {
        Some(object) => {
            object.insert("accept".into(), json!(accept));
        }
        None => profile.contract = json!({ "goal": "", "keep": [], "accept": accept }),
    }
    profile.accept_added = verdict.accepted.clone();
    profile.accept_rejected = verdict.rejected.clone();
    verdict
}

fn set_status(
    profile: &mut CardProfile,
    id: &str,
    label: &str,
    state: &str,
    reason: Option<String>,
    attempts: u8,
) {
    if let Some(existing) = profile
        .step_statuses
        .iter_mut()
        .find(|status| status.id == id)
    {
        existing.state = state.into();
        existing.label = label.into();
        existing.reason = reason;
        existing.attempts = attempts;
    } else {
        profile.step_statuses.push(StepStatus {
            id: id.into(),
            label: label.into(),
            state: state.into(),
            reason,
            attempts,
        });
    }
}

// ---- 各步骤模型调用 ----

const BENCH_AGENT: &str = "你是 Parink 的桌面工作台改造 Agent，负责把角色卡改造成适合多阶段生成的结构。你拥有读取角色卡世界书、正则、开场白和绑定预设的只读工具。工作原则：1) 先看全景目录对卡和预设内容做语义分型：思维链/导演/HTML/状态栏/正则/MVU/TavernDB/EJS/格式协议属于必须精读的机制层；固定格式的剧情/人物/世界观百科属于纯内容层，通常只需抽检确认格式，不要做大型改写；2) 用 read_entries 批量精读（每次传多个编号）所有机制类条目及疑似含规则的条目（注意关闭状态的 InitVar 或纯文本状态栏也可能是关键机制）；3) 绑定预设只读不改，但要识别与角色卡的规则/标签冲突；4) 只依据真实读到的内容，不编造没写的设定；5) 收集够信息后直接输出要求的最终 JSON。";

async fn step_read_analyze(
    store: &gorp_core::Store,
    profile_id: &str,
    card: &CharacterCard,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    let preset: Option<gorp_core::preset::Preset> = None;
    // 角色卡工作台不再把记录表模板塞进上下文，表格定制统一归口独立「表格工作台」。
    let (catalog, total_entries, total_chars) = build_workbench_catalog(card, preset.as_ref(), &[]);
    let config = resolve_model_config(store, profile_id, 32768)?;

    let prompt = format!(
        "{catalog}{extra}\n\n请按 Agent 工作流完成全卡分型与结构分析（预设与独立世界书在各自独立工作台改造，此处只聚焦本角色卡）：\n1. 先浏览上面的 100% 全景目录（含卡内世界书与卡正则），区分「重点精读的机制/协议层」与「无需大改的纯剧情/人物层」；\n2. 调用 `read_entries`（建议每批传 5-12 个编号）精读所有机制/协议/状态栏/格式/变量/HTML 相关条目，必要时调用 `read_regex`、`read_opening` 或 `search_book` 核实；纯剧情/人物条目只需抽检 1-2 条确认格式即可；\n3. 读完后直接输出最终 JSON（不要再调工具）：\n{{\"analysis\":\"2000 字以内结构分析：1.卡内条目分型（哪些是核心机制层已精读，哪些是固定格式剧情/人物层不需大改）；2.卡的类型与玩法；3.世界观与人物要点；4.输出格式约定（旧通用标签到 Parink 统一标签 <contents>/<thinkings>/<plans>/<summarys>/<status>/<options> 的就地替换表，原卡没有的类别不硬加）；5.变量/表格系统要点；6.正则与显示要点；7.适合跟踪的状态与改造建议\",\"goal\":\"一句话说明这次改造要达成什么、明确不做什么\",\"keep\":[\"红线 3-8 条：核心设定、人设锚点、变量路径、原卡专属内部路由标记（如幕标题/开场触发标记）、原开场文字与显示效果，写出具体名字；严禁把旧通用输出标签（<content>/<think>/<plan>/<recap>）列为原文保留或并列输出红线\"],\"accept\":[\"仅补充阶段要求、世界书、正则的可核对验收项，最多 6 条。开场白由固定项检查，原开场文字和触发链保留，不设追加验收项；禁止设置‘旧格式条目正文保持原样/并列输出新旧标签’类验收项。聊天预设、记录表、变量结构、出图不在范围\"]}}\n验收项由程序固定清单兜底，accept 留空也可以。"
    );

    let mut read_indices = HashSet::new();
    let (reply, rounds_used) = run_workbench_agent(
        &config,
        BENCH_AGENT,
        &prompt,
        card,
        preset.as_ref(),
        6,
        &mut read_indices,
    )
    .await?;

    let value = parse_json_reply(&reply);
    if value.get("text").is_some() {
        return Err("模型未返回 JSON 结构".into());
    }
    let mut draft = profile.clone();
    if let Some(analysis) = value.get("analysis").and_then(Value::as_str) {
        draft.analysis = analysis.trim().to_owned();
    }
    let goal = value
        .get("goal")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .trim()
        .to_owned();
    let keep = value
        .get("keep")
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(|item| {
                    item.as_str()
                        .map(str::trim)
                        .filter(|text| !text.is_empty())
                        .map(str::to_owned)
                })
                .collect::<Vec<String>>()
        })
        .unwrap_or_default();
    let proposed = value
        .get("accept")
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(|item| {
                    item.as_str()
                        .map(str::trim)
                        .filter(|text| !text.is_empty())
                        .map(str::to_owned)
                })
                .collect::<Vec<String>>()
        })
        .unwrap_or_default();
    let mut deep_read_indices: Vec<usize> = read_indices.into_iter().collect();
    deep_read_indices.sort_unstable();
    let read_entries = deep_read_indices.len();
    // 模型只提供候选追加项；固定清单与条数上限由程序锁定，模型改不了。
    draft.accept_added = proposed;
    draft.accept_rejected = Vec::new();
    draft.contract = json!({ "goal": goal, "keep": keep });
    draft.read_coverage = Some(ReadCoverage {
        total_entries,
        cataloged_entries: total_entries,
        read_entries,
        deep_read_indices,
        total_chars,
        chunks: rounds_used,
        full: total_entries == 0 || read_entries > 0,
    });
    lock_accept_checklist(&mut draft);
    *profile = draft;
    Ok(reply)
}

async fn step_sheets_guide(
    store: &gorp_core::Store,
    profile_id: &str,
    context: &str,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    // 角色卡工作台只生成四阶段要求（guidance），绝不生成/覆盖定制表（表格定制归口独立「表格工作台」）。
    let prompt = format!(
        "{context}{extra}\n\n已有分析：\n{}\n\n本轮不生成定制记录表（sheets 固定输出 []，表格定制统一由「表格工作台」管理），只编写适配多阶段生成的四阶段要求。\n四阶段要求：plan 构思关注什么（输出包在 <plans>…</plans>）；write 正文要求（必须写明正文包在 <contents>…</contents> 里，思维链包在 <thinkings>…</thinkings> 里，前情总结包在 <summarys>…</summarys> 里，候选行动写进选项表，正文不再输出选项块，变量和表格由后台处理）；update 填表注意点；summary 纪要保留重点。每段 80-300 字。\n只输出 JSON：{{\"sheets\":[],\"guidance\":{{\"plan\":\"…\",\"write\":\"…\",\"update\":\"…\",\"summary\":\"…\"}}}}",
        profile.analysis
    );
    let reply = call_model(store, profile_id, BENCH, &prompt, 32768).await?;
    let value = parse_json_reply(&reply);
    if value.get("text").is_some() {
        return Err("模型未返回 JSON 结构".into());
    }
    let mut draft = profile.clone();
    draft.sheets = None;
    if let Some(guidance) = value.get("guidance") {
        draft.guidance = guidance_from_value(guidance, &draft.guidance);
    }
    *profile = draft;
    Ok(reply)
}

async fn step_book(
    store: &gorp_core::Store,
    profile_id: &str,
    card: &CharacterCard,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    let preset: Option<gorp_core::preset::Preset> = None;
    let (catalog, _, _) = build_workbench_catalog(card, preset.as_ref(), &[]);
    let config = resolve_model_config(store, profile_id, 32768)?;
    let prompt = format!(
        "{catalog}{extra}\n\n已有全卡结构分析：\n{}\n\n请只针对机制/协议类条目及确实有问题的条目（如旧输出标签、过宽单字关键词、混入动态状态或范例错误）给出世界书改动；固定格式的纯剧情/人物条目不要做大型改写。\n修改某条前，请先用 `read_entries` 读取该条原文再精准改写，不要凭印象重写。不要输出未改动的条目，通常只改 0-6 条；没有要改的直接输出 []。\n只输出 JSON 数组：[{{\"index\":3,\"action\":\"edit\",\"keys\":[],\"comment\":\"\",\"content\":\"\",\"reason\":\"\"}},{{\"index\":5,\"action\":\"drop\",\"reason\":\"\"}},{{\"action\":\"add\",\"comment\":\"\",\"content\":\"\",\"keys\":[],\"reason\":\"\"}}]",
        profile.analysis
    );
    let prompt = format!(
        "{prompt}\n新输出的统一标签是硬性要求，优先于原条目里的旧标签限制。生效条目的正文输出指令与示例必须**直接就地替换为** <contents>…</contents>（以及原卡已有类别对应的统一标签，原卡没有的类别不硬加）；严禁保留原条目的旧标签（如 <content>）再在末尾追加“并列输出/兼容说明”，也严禁在新增条目中写出旧通用标签名。保持专属内部路由标签（如幕标题/开场触发）、原剧情、条目启用状态和变量；旧标签仅由兼容正则读取，不得作为新输出要求。"
    );
    let mut read_indices = HashSet::new();
    let (reply, _) = run_workbench_agent(
        &config,
        BENCH_AGENT,
        &prompt,
        card,
        preset.as_ref(),
        4,
        &mut read_indices,
    )
    .await?;
    let items = parse_json_array(&reply)?;
    let mut draft = profile.clone();
    draft.book = Value::Array(items);
    if let Some(cov) = draft.read_coverage.as_mut() {
        let mut merged: HashSet<usize> = cov.deep_read_indices.iter().copied().collect();
        merged.extend(read_indices);
        let mut sorted: Vec<usize> = merged.into_iter().collect();
        sorted.sort_unstable();
        cov.read_entries = sorted.len();
        cov.deep_read_indices = sorted;
    }
    *profile = draft;
    Ok(reply)
}

fn summarize_card_regex_scripts(card: &CharacterCard) -> String {
    let Some(items) = card
        .extensions
        .get("regex_scripts")
        .and_then(Value::as_array)
    else {
        return "（原卡无正则脚本）".to_owned();
    };
    if items.is_empty() {
        return "（原卡无正则脚本）".to_owned();
    }
    items
        .iter()
        .enumerate()
        .map(|(idx, item)| {
            let name = item
                .get("scriptName")
                .and_then(Value::as_str)
                .unwrap_or_default();
            let find = item
                .get("findRegex")
                .and_then(Value::as_str)
                .unwrap_or_default();
            let repl = item
                .get("replaceString")
                .and_then(Value::as_str)
                .unwrap_or_default();
            let repl_preview = truncate_chars_with_note(&strip_base64_data_uris(repl), 240);
            format!("#{idx} [{name}] find={find} | replace={repl_preview}")
        })
        .collect::<Vec<_>>()
        .join("\n")
}

async fn step_regex_opening(
    store: &gorp_core::Store,
    profile_id: &str,
    card: &CharacterCard,
    _context: &str,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    let mut draft = profile.clone();

    // 1) 正则判断：只传结构分析 + 原卡正则摘要，避免被超大世界书/多开场白挤爆输出预算。
    let regex_summary = summarize_card_regex_scripts(card);
    let regex_prompt = format!(
        "已有结构分析：\n{}\n\n【原卡正则脚本】\n{regex_summary}{extra}\n\n请逐条判断正则 keep/edit/drop/add：findRegex 用 /…/flags；替换串里 {{{{变量名}}}} 直接取变量值；认旧标签的正则要新旧两种都认，不能整条 drop，兼容分支使用非捕获组，不改变原捕获组编号。新输出统一为 <contents> 等标准标签，不能因旧渲染规则要求模型继续生成 <content>。聊天预设不归工作台改。无改动可输出 []。\n只输出 JSON 数组：[{{\"index\":0,\"action\":\"keep\",\"reason\":\"\"}},{{\"action\":\"add\",\"scriptName\":\"\",\"findRegex\":\"\",\"replaceString\":\"\",\"reason\":\"\"}}]",
        profile.analysis
    );
    let regex_reply = call_model(store, profile_id, BENCH, &regex_prompt, 32768).await?;
    let regex_items = parse_json_array(&regex_reply)?;
    draft.regex = Value::Array(regex_items);

    // 2) 开场白处理：纯组件封面或已规范的开场白原样保留；其余按字符预算分批（每批 ≤ 3500 字、≤ 2 条）送模型包标签，避免多开场卡（10+ 条）撑爆单次输出。
    let mut all_openings: Vec<(String, String)> = Vec::new();
    if !card.first_mes.trim().is_empty() {
        all_openings.push(("primary".to_owned(), card.first_mes.trim().to_owned()));
    }
    for (index, greeting) in card.alternate_greetings.iter().enumerate() {
        if !greeting.trim().is_empty() {
            all_openings.push((format!("alternate:{index}"), greeting.trim().to_owned()));
        }
    }

    let mut need_llm: Vec<(String, String)> = Vec::new();
    for (key, text) in all_openings {
        if !opening_needs_content_tag(&text)
            || (has_contents_pair(&text) && leftover_old_tags(&text).is_empty())
        {
            draft.openings.insert(key, text);
        } else {
            need_llm.push((key, text));
        }
    }

    // 分批调用模型改写标签（不带世界书冗余上下文）
    let mut batches: Vec<Vec<(String, String)>> = Vec::new();
    let mut current: Vec<(String, String)> = Vec::new();
    let mut current_chars = 0usize;
    for (key, text) in need_llm {
        let len = text.chars().count();
        if !current.is_empty() && (current.len() >= 2 || current_chars + len > 3_500) {
            batches.push(std::mem::take(&mut current));
            current_chars = 0;
        }
        current_chars += len;
        current.push((key, text));
    }
    if !current.is_empty() {
        batches.push(current);
    }

    for batch in batches {
        let mut hint = String::new();
        for (key, text) in &batch {
            hint.push_str(&format!("\n【{key}】\n{text}\n"));
        }
        let keys_example = batch
            .iter()
            .map(|(k, _)| format!("\"{k}\":\"全文\""))
            .collect::<Vec<_>>()
            .join(",");
        let open_prompt = format!(
            "请为以下开场白加统一标签：剧情事实一字不改、不增删、不换顺序，只把正文包进 <contents>…</contents>，选项包进 <options>…</options>；变量块、状态栏、BGM、HTML 和出图块放在 <contents> 外面原样保留。{extra}\n只输出 JSON：{{\"openings\":{{{keys_example}}}}}\n{hint}"
        );
        match call_model(store, profile_id, BENCH, &open_prompt, 32768).await {
            Ok(reply) => {
                let value = parse_json_reply(&reply);
                let map = value
                    .get("openings")
                    .and_then(Value::as_object)
                    .or_else(|| value.as_object());
                for (key, orig) in &batch {
                    let rewritten = map
                        .and_then(|m| m.get(key))
                        .and_then(Value::as_str)
                        .map(str::trim)
                        .filter(|s| !s.is_empty());
                    match rewritten {
                        Some(text)
                            if has_contents_pair(text) && leftover_old_tags(text).is_empty() =>
                        {
                            draft.openings.insert(key.clone(), text.to_owned());
                        }
                        _ => {
                            // Keep the original opening text when the model omits it.
                            draft
                                .openings
                                .insert(key.clone(), opening_contents_fallback(orig));
                        }
                    }
                }
            }
            Err(_) => {
                // 单批模型失败时兜底包裹，确保其余已成功批次与整体步骤不因超大单条开场白崩掉
                for (key, orig) in &batch {
                    draft
                        .openings
                        .insert(key.clone(), opening_contents_fallback(orig));
                }
            }
        }
    }

    *profile = draft;
    Ok(regex_reply)
}

fn opening_contents_fallback(original: &str) -> String {
    let normalized = original
        .replace("<content>", "<contents>")
        .replace("</content>", "</contents>");
    if has_contents_pair(&normalized) {
        normalized
    } else {
        format!("<contents>\n{normalized}\n</contents>")
    }
}

fn merge_model_review(profile: &CardProfile, model_items: &[Value]) -> Vec<ReviewItem> {
    let fixed_titles: Vec<String> = fixed_accept_titles();
    // 锁定清单：固定项 + 已通过的追加项。模型在评审步临时加进来的条目一律拒收。
    let locked: Vec<String> = profile
        .contract
        .get("accept")
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(|item| item.as_str().map(str::trim).map(str::to_owned))
                .collect()
        })
        .unwrap_or_else(|| fixed_titles.clone());
    let mut out = evaluate_fixed(profile);
    let mut injected: Vec<RejectedItem> = Vec::new();
    for item in model_items {
        let text = item
            .get("item")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim()
            .to_owned();
        if text.is_empty() {
            continue;
        }
        let pass = item.get("pass").and_then(Value::as_bool).unwrap_or(false);
        let note = item
            .get("note")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim()
            .to_owned();
        let source = if fixed_titles.iter().any(|title| title == &text) {
            "fixed"
        } else {
            "added"
        };
        if source == "fixed" {
            // 固定项以程序检查为准，模型备注并入 note。
            if let Some(existing) = out.iter_mut().find(|review| review.item == text) {
                if !note.is_empty() {
                    existing.note = if existing.note.is_empty() {
                        note
                    } else {
                        format!("{}；模型：{note}", existing.note)
                    };
                }
                continue;
            }
        }
        if !locked.iter().any(|entry| entry == &text) {
            // 不在锁定清单里：拒收并说明原因，不能凭模型输出扩充验收范围。
            if !injected.iter().any(|entry| entry.item == text) {
                injected.push(RejectedItem {
                    reason: "不在锁定验收清单内（程序固定项 + 最多 8 条追加项），不予采纳".into(),
                    item: text,
                });
            }
            continue;
        }
        out.push(ReviewItem {
            item: text,
            pass,
            note,
            source: source.into(),
            id: String::new(),
        });
    }
    for item in locked {
        if !out.iter().any(|review| review.item == item) {
            out.push(ReviewItem {
                item,
                pass: false,
                note: "模型未返回此项的审核结论".into(),
                source: "added".into(),
                id: String::new(),
            });
        }
    }
    // 被拒项固定列在最后，带拒绝原因。
    for rejected in profile.accept_rejected.iter().chain(injected.iter()) {
        out.push(ReviewItem {
            item: rejected.item.clone(),
            pass: false,
            note: rejected.reason.clone(),
            source: "rejected".into(),
            id: String::new(),
        });
    }
    out
}

fn review_effective_book(card: &CharacterCard, profile: &CardProfile, review: &mut [ReviewItem]) {
    let Some(book) = card.book.as_ref() else {
        return;
    };
    let edits = parse_profile_book_edits(&profile.book, &book.entries);
    let patched = gorp_core::book_edits::apply_book_edits(Some(book), &edits);
    let book = patched.as_ref().unwrap_or(book);
    let issues = book
        .entries
        .iter()
        .enumerate()
        .filter(|(_, entry)| entry.enabled)
        .filter_map(|(index, entry)| {
            let tags = leftover_old_tags(&entry.content);
            (!tags.is_empty()).then(|| format!("#{index} {}：{}", entry.comment, tags.join(" ")))
        })
        .collect::<Vec<_>>();
    if !issues.is_empty() {
        if let Some(item) = review.iter_mut().find(|item| item.id == "f_unified_tags") {
            item.pass = false;
            if !item.note.is_empty() {
                item.note.push('；');
            }
            item.note
                .push_str(&format!("生效世界书仍含旧标签：{}", issues.join("；")));
        }
    }
}

fn regressed_fixed_checks(before: &[ReviewItem], after: &[ReviewItem]) -> bool {
    before
        .iter()
        .filter(|item| item.source == "fixed" && item.pass)
        .any(|item| !after.iter().any(|check| check.id == item.id && check.pass))
}

async fn step_review_fix(
    store: &gorp_core::Store,
    profile_id: &str,
    card: &CharacterCard,
    context: &str,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    let mut draft = profile.clone();
    // 验收前再锁一次清单：确保对照的是程序固定项 + 已通过的追加项。
    lock_accept_checklist(&mut draft);
    let contract_accept: Vec<String> = draft
        .contract
        .get("accept")
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(|item| item.as_str().map(str::to_owned))
                .collect()
        })
        .unwrap_or_else(fixed_accept_titles);
    let contract_keep: Vec<String> = draft
        .contract
        .get("keep")
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(|item| item.as_str().map(str::to_owned))
                .collect()
        })
        .unwrap_or_default();

    let review_prompt = |draft: &CardProfile| {
        format!(
        "【原卡背景参考】\n{context}{extra}\n\n你是独立的验收人，请根据改造产出逐条判断下面 {} 条【验收项】是否通过，并以 {} 条【红线】作为判定依据。没把握就判不通过，note 写一句话依据或问题。聊天预设、开场白剧情、变量结构、出图不在范围。\n重要：JSON 数组**只**输出下面【验收项】的 {} 条，每条 item 必须原样复制【验收项】原文，不要把【红线】另起条目放进数组。\n只输出 JSON 数组：[{{\"item\":\"验收项原文\",\"pass\":true,\"note\":\"…\"}}]\n\n【验收项】\n{}\n\n【红线（仅作判定依据，不要放进输出数组）】\n{}\n\n【已生成的阶段要求】\n构思：{}\n正文：{}\n填表：{}\n总结：{}\n\n【已生成的记录表】\n{}\n\n【世界书改动】\n{}\n\n【正则改动】\n{}\n\n【已生成的开场白】\n{}",
        contract_accept.len(),
        contract_keep.len(),
        contract_accept.len(),
        contract_accept.join("\n"),
        contract_keep.join("\n"),
            draft.guidance.plan,
        draft.guidance.write,
        draft.guidance.update,
        draft.guidance.summary,
        draft.sheets.as_ref().map(|sheets| sheets.iter().map(|sheet| format!("{}：{}", sheet.name, sheet.note)).collect::<Vec<_>>().join("\n")).unwrap_or_else(|| "沿用模板".into()),
        draft.book,
        draft.regex,
        draft
            .openings
            .iter()
            .map(|(k, v)| {
                let len = v.chars().count();
                let has_tag = has_contents_pair(v);
                if len <= 260 {
                    format!("{k}（共{len}字，含<contents>={has_tag}）：{v}")
                } else {
                    let head: String = v.chars().take(120).collect();
                    let tail: String = v.chars().skip(len.saturating_sub(120)).collect();
                    format!("{k}（共{len}字，含<contents>={has_tag}，仅首尾预览）：{head} … {tail}")
                }
            })
            .collect::<Vec<_>>()
            .join("\n")
    )
    };
    let model_items: Vec<Value> =
        match call_model(store, profile_id, BENCH, &review_prompt(&draft), 1600).await {
            Ok(reply) => parse_json_array(&reply).unwrap_or_default(),
            Err(_) => Vec::new(),
        };
    draft.review = merge_model_review(&draft, &model_items);
    let mut review = std::mem::take(&mut draft.review);
    review_effective_book(card, &draft, &mut review);
    draft.review = review;

    // 一轮内部回修：未过项交给模型改文本类产出（阶段要求、开场白），改完重新程序检查；
    // 绝不允许破坏已通过的程序固定项（例如正文要求中的 <contents>）。
    let failed: Vec<ReviewItem> = draft
        .review
        .iter()
        .filter(|review| !review.pass && review.source != "rejected")
        .cloned()
        .collect();
    if !failed.is_empty() {
        let snapshot = draft.clone();
        let fix_prompt = format!(
            "改造结果验收没过。根据当前产出和原卡工具，针对未过项做最小改动。保留已经通过的规则、剧情事实、变量结构与红线。可修阶段要求、开场白标签、世界书和正则补丁；不要直接改原卡。修改世界书或正则之前，先用 read_entries/read_regex 查原文。只输出一个 JSON 对象，没改的字段省略；book 和 regex 如果给出，必须是保留既有有效决定的完整补丁数组，沿用原有 index/action 结构。\n格式：{{\"guidance\":{{\"plan\":\"…\",\"write\":\"…\",\"update\":\"…\",\"summary\":\"…\"}},\"openings\":{{\"primary\":\"全文\"}},\"book\":[],\"regex\":[]}}\n\n【红线】\n{}\n\n【未过项】\n{}\n\n【当前产出】\n{}",
            contract_keep.join("\n"),
            failed.iter().map(|item| format!("- {}：{}", item.item, item.note)).collect::<Vec<_>>().join("\n"),
            json!({"guidance":snapshot.guidance,"openings":snapshot.openings,"book":snapshot.book,"regex":snapshot.regex})
        );
        let fix_prompt = format!(
            "{fix_prompt}\n新输出的统一标签优先于红线或原分析中对旧通用标签字面量的要求。迁移格式条目时重写冲突指令及示例，不得停用或删除条目来通过验收；依赖的正则要兼容历史标签且保留捕获组编号。原剧情、变量、自定义路由标签均须保留。正文阶段要求必须明确写出 <contents>…</contents> 两端；仅世界书需要修正时不要重写阶段要求。"
        );
        let config = resolve_model_config(store, profile_id, 32768)?;
        if let Ok((reply, _)) = run_workbench_agent(
            &config,
            BENCH_AGENT,
            &fix_prompt,
            card,
            None,
            4,
            &mut HashSet::new(),
        )
        .await
        {
            let patch = parse_json_reply(&reply);
            if let Some(guidance) = patch.get("guidance") {
                draft.guidance = guidance_from_value(guidance, &draft.guidance);
            }
            if let Some(openings) = patch.get("openings").and_then(Value::as_object) {
                for (key, item) in openings {
                    if let Some(text) = item.as_str() {
                        if draft.openings.contains_key(key) && !text.trim().is_empty() {
                            draft.openings.insert(key.clone(), text.trim().to_owned());
                        }
                    }
                }
            }
            if let Some(book) = patch.get("book").filter(|value| value.is_array()) {
                let entries = card
                    .book
                    .as_ref()
                    .map(|book| book.entries.as_slice())
                    .unwrap_or(&[]);
                if parse_profile_book_edits(book, entries).len() == book.as_array().unwrap().len() {
                    draft.book = book.clone();
                }
            }
            if let Some(regex) = patch.get("regex").filter(|value| value.is_array()) {
                let current = card
                    .extensions
                    .get("regex_scripts")
                    .and_then(Value::as_array)
                    .map(Vec::as_slice)
                    .unwrap_or(&[]);
                if gorp_core::regex_scripts::apply_regex_decisions(regex, current).is_ok() {
                    draft.regex = regex.clone();
                }
            }
            let mut after_fixed = evaluate_fixed(&draft);
            review_effective_book(card, &draft, &mut after_fixed);
            let regressed = regressed_fixed_checks(&snapshot.review, &after_fixed)
                || validate_step(STEP_REGEX_OPENING, &draft).is_err() && !draft.openings.is_empty();
            if !regressed {
                let fresh_items = match call_model(
                    store,
                    profile_id,
                    BENCH,
                    &review_prompt(&draft),
                    1600,
                )
                .await
                {
                    Ok(reply) => parse_json_array(&reply).unwrap_or_default(),
                    Err(_) => Vec::new(),
                };
                let mut review = merge_model_review(&draft, &fresh_items);
                review_effective_book(card, &draft, &mut review);
                draft.review = review;
            } else {
                draft = snapshot;
            }
        }
    }

    *profile = draft;
    Ok("验收修正完成".into())
}

async fn step_custom(
    store: &gorp_core::Store,
    profile_id: &str,
    card: &CharacterCard,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    let preset: Option<gorp_core::preset::Preset> = None;
    let (catalog, _, _) = build_workbench_catalog(card, preset.as_ref(), &[]);
    let config = resolve_model_config(store, profile_id, 32768)?;
    let prompt = format!(
        "{catalog}\n\n当前改造结果：\n{}\n\n用户的改造要求：\n{}\n\n如需核对原卡或绑定预设中的具体条目/正则，请先调用工具查阅，再只输出 JSON，包含需要替换的字段：{{\"analysis\":\"…\",\"plan\":\"…\",\"write\":\"…\",\"update\":\"…\",\"summary\":\"…\",\"change\":\"改了什么\"}}。不需要改的字段可以省略。",
        serde_json::to_string_pretty(&profile).unwrap_or_default(),
        extra.trim_start_matches("\n\n【用户要求】\n")
    );
    let mut read_indices = HashSet::new();
    let (reply, _) = run_workbench_agent(
        &config,
        BENCH_AGENT,
        &prompt,
        card,
        preset.as_ref(),
        4,
        &mut read_indices,
    )
    .await?;
    let value = parse_json_reply(&reply);
    if let Some(analysis) = value.get("analysis").and_then(Value::as_str) {
        profile.analysis = analysis.trim().to_owned();
    }
    if let Some(plan) = value.get("plan").and_then(Value::as_str) {
        profile.guidance.plan = plan.trim().to_owned();
    }
    if let Some(write) = value.get("write").and_then(Value::as_str) {
        profile.guidance.write = write.trim().to_owned();
    }
    if let Some(update) = value.get("update").and_then(Value::as_str) {
        profile.guidance.update = update.trim().to_owned();
    }
    if let Some(summary) = value.get("summary").and_then(Value::as_str) {
        profile.guidance.summary = summary.trim().to_owned();
    }
    profile.customs.push(format!(
        "{} · {}",
        chrono::Local::now().format("%Y-%m-%d %H:%M"),
        value
            .get("change")
            .and_then(Value::as_str)
            .unwrap_or("改造")
    ));
    Ok(reply)
}

async fn exec_step(
    store: &gorp_core::Store,
    profile: &mut CardProfile,
    profile_id: &str,
    card: &CharacterCard,
    context: &str,
    extra: &str,
    step: &str,
) -> Result<String, String> {
    match step {
        STEP_READ_ANALYZE => step_read_analyze(store, profile_id, card, extra, profile).await,
        STEP_SHEETS_GUIDE => step_sheets_guide(store, profile_id, context, extra, profile).await,
        STEP_BOOK => step_book(store, profile_id, card, extra, profile).await,
        STEP_REGEX_OPENING => {
            step_regex_opening(store, profile_id, card, context, extra, profile).await
        }
        STEP_REVIEW_FIX => step_review_fix(store, profile_id, card, context, extra, profile).await,
        "custom" => step_custom(store, profile_id, card, extra, profile).await,
        _ => Err(format!("未知工作台步骤：{step}")),
    }
}

/// 单步执行：先跑模型，再用本步校验器验产出。
///
/// 每次尝试 = 一次模型调用 + 一次校验；校验不过也当失败重试（最多 [STEP_MAX_ATTEMPTS] 次）。
/// 重试用尽仍失败时降级：保留旧值、把最后一次失败原因写进 `step_statuses`，不抛崩整轮。
// 理由：8 个参数是流水线单步所需的状态/档案/档案ID/人物卡/上下文/附加文本/步骤名/展示标签，
// 各自独立且由调用方按步骤传入；拆上下文结构体会牵动整条流水线编排，保留扁平签名。
#[allow(clippy::too_many_arguments)]
async fn run_pipeline_step(
    store: &gorp_core::Store,
    profile: &mut CardProfile,
    profile_id: &str,
    card: &CharacterCard,
    context: &str,
    extra: &str,
    step: &str,
    label: &str,
) -> (String, bool) {
    set_status(profile, step, label, "running", None, 0);
    let mut last_error = "未运行".to_owned();
    let mut output = String::new();
    let mut ok = false;
    let mut used_attempts = 0u8;
    for attempt in 1..=STEP_MAX_ATTEMPTS {
        used_attempts = attempt;
        match exec_step(store, profile, profile_id, card, context, extra, step).await {
            Ok(text) => match validate_step(step, profile) {
                Ok(()) => {
                    output = text;
                    ok = true;
                    break;
                }
                Err(reason) => {
                    last_error = reason;
                    set_status(
                        profile,
                        step,
                        label,
                        "running",
                        Some(last_error.clone()),
                        attempt,
                    );
                }
            },
            Err(error) => {
                last_error = error;
                set_status(
                    profile,
                    step,
                    label,
                    "running",
                    Some(last_error.clone()),
                    attempt,
                );
            }
        }
    }
    if ok {
        set_status(profile, step, label, "success", None, used_attempts);
    } else {
        set_status(
            profile,
            step,
            label,
            "degraded",
            Some(last_error.clone()),
            used_attempts,
        );
    }
    (output, ok)
}

/// 判断开场白是否包含需要包进 `<content>` 的叙事正文。
/// 纯封面组件/纯 HTML 标记（例如 `<KaidanCoverImpl/>` 或仅含 `<style>`/`<script>`/标签）没有正文，不强制要求 `<content>`。
fn opening_needs_content_tag(text: &str) -> bool {
    let mut s = text.to_owned();
    for tag in ["script", "style"] {
        loop {
            let lower = s.to_lowercase();
            let open_pat = format!("<{tag}");
            let close_pat = format!("</{tag}>");
            let Some(start) = lower.find(&open_pat) else {
                break;
            };
            let end = lower[start..]
                .find(&close_pat)
                .map(|rel| start + rel + close_pat.len())
                .unwrap_or(s.len());
            s.replace_range(start..end, "");
        }
    }
    let mut plain = String::with_capacity(s.len());
    let mut in_tag = false;
    for ch in s.chars() {
        match ch {
            '<' => in_tag = true,
            '>' => in_tag = false,
            _ if !in_tag => plain.push(ch),
            _ => {}
        }
    }
    !plain.trim().is_empty()
}

/// 每步的校验器：模型产出落到 `profile` 后，用程序规则判断这一步是否真的成立。
///
/// 校验不过就当作本步失败进入重试；重试用尽仍不过则降级并保留旧值。
/// 校验只看程序能判的事实（结构、必填字段、DDL 可解析、标签位置），不判断文笔好坏。
fn validate_step(step: &str, profile: &CardProfile) -> Result<(), String> {
    match step {
        STEP_READ_ANALYZE => {
            if profile.analysis.trim().is_empty() {
                return Err("结构分析为空".into());
            }
            let accept = profile
                .contract
                .get("accept")
                .and_then(Value::as_array)
                .map(Vec::len)
                .unwrap_or(0);
            if accept == 0 {
                return Err("契约没有验收项".into());
            }
            if let Some(cov) = &profile.read_coverage {
                if !cov.full || cov.cataloged_entries < cov.total_entries {
                    return Err(format!(
                        "未完成全卡盘点与精读：目录 {}/{} 条，精读 {} 条",
                        cov.cataloged_entries, cov.total_entries, cov.read_entries
                    ));
                }
            }
            Ok(())
        }
        STEP_SHEETS_GUIDE => {
            let blank: Vec<&str> = [
                ("构思", profile.guidance.plan.as_str()),
                ("正文", profile.guidance.write.as_str()),
                ("填表", profile.guidance.update.as_str()),
            ]
            .iter()
            .filter(|(_, value)| value.trim().is_empty())
            .map(|(label, _)| *label)
            .collect();
            if !blank.is_empty() {
                return Err(format!("阶段要求缺：{}", blank.join("、")));
            }
            if !has_contents_pair(&profile.guidance.write) {
                return Err("正文要求没写明 <contents> 标签".into());
            }
            for sheet in profile.sheets.as_deref().unwrap_or_default() {
                if sheet.name.trim().is_empty() {
                    return Err("记录表缺表名".into());
                }
                if sheet.note.trim().is_empty() {
                    return Err(format!("记录表「{}」缺填表规则", sheet.name));
                }
                sheet.schema().map_err(|error| {
                    format!("记录表「{}」建表语句无法解析：{error}", sheet.name)
                })?;
            }
            Ok(())
        }
        STEP_BOOK => {
            let items = profile
                .book
                .as_array()
                .ok_or_else(|| "世界书改动不是数组".to_owned())?;
            for item in items {
                let action = item
                    .get("action")
                    .and_then(Value::as_str)
                    .unwrap_or_default();
                if !matches!(action, "keep" | "edit" | "drop" | "add") {
                    return Err(format!("世界书条目动作非法：{action}"));
                }
                if matches!(action, "edit" | "add")
                    && item
                        .get("content")
                        .and_then(Value::as_str)
                        .map(str::trim)
                        .unwrap_or_default()
                        .is_empty()
                {
                    return Err(format!("世界书 {action} 条目缺正文"));
                }
            }
            Ok(())
        }
        STEP_REGEX_OPENING => {
            let regex_ok = profile.regex.is_null() || profile.regex.is_array();
            if !regex_ok {
                return Err("正则改动不是数组".into());
            }
            if profile.openings.is_empty() {
                return Err("开场白没有产出".into());
            }
            for (key, text) in &profile.openings {
                if opening_needs_content_tag(text) && !has_contents_pair(text) {
                    return Err(format!("开场白 {key} 没把正文包进 <contents>"));
                }
            }
            Ok(())
        }
        STEP_REVIEW_FIX => {
            if profile.review.is_empty() {
                return Err("验收没有产出结论".into());
            }
            let failed = profile
                .review
                .iter()
                .filter(|item| !item.pass && item.source != "rejected")
                .map(|item| item.item.as_str())
                .collect::<Vec<_>>();
            if !failed.is_empty() {
                return Err(format!("以下验收项未通过：{}", failed.join("；")));
            }
            Ok(())
        }
        _ => Ok(()),
    }
}

#[tauri::command]
pub async fn workbench_run(
    card_id: String,
    profile_id: String,
    step: String,
    request: Option<String>,
    web_search: Option<bool>,
    state: State<'_, AppState>,
) -> Result<WorkbenchResult, String> {
    let card = state
        .store
        .read_card(&card_id)
        .map_err(|error| error.to_string())?;
    let mut profile = load_profile(&state.store, &card_id)?;
    let sheets = features::active_sheets(&state.store)?;
    let context = card_context(&card, &sheets);
    let enriched = crate::workbench_assets::enrich_request_with_web(
        &state.store,
        &card.name,
        request.as_deref(),
        web_search.unwrap_or(false),
    )
    .await;
    let extra = enriched
        .as_deref()
        .filter(|value| !value.trim().is_empty())
        .map(|value| format!("\n\n【用户要求】\n{}", value.trim()))
        .unwrap_or_default();

    let label = step_order()
        .into_iter()
        .find(|(id, _)| *id == step)
        .map(|(_, label)| label)
        .unwrap_or(step.as_str());
    let (output, ok) = run_pipeline_step(
        &state.store,
        &mut profile,
        &profile_id,
        &card,
        &context,
        &extra,
        &step,
        label,
    )
    .await;

    profile.model = state
        .store
        .profile(&profile_id)
        .map_err(|error| error.to_string())?
        .map(|profile| profile.name)
        .unwrap_or_default();
    profile.updated_at = now();
    save_profile(&state.store, &card_id, &profile)?;
    if ok {
        Ok(WorkbenchResult {
            profile,
            ran: vec![step.clone()],
            step,
            output,
            degraded: Vec::new(),
        })
    } else {
        let reason = profile
            .step_statuses
            .iter()
            .find(|status| status.id == step)
            .and_then(|status| status.reason.clone())
            .unwrap_or_else(|| "步骤失败，已降级沿用旧值".into());
        Err(reason)
    }
}

pub(crate) async fn workbench_init_inner(
    store: &gorp_core::Store,
    card_id: &str,
    profile_id: &str,
    request: Option<&str>,
    force: bool,
) -> Result<WorkbenchResult, String> {
    let card = store
        .read_card(card_id)
        .map_err(|error| error.to_string())?;
    let mut profile = load_profile(store, card_id)?;
    let sheets = features::active_sheets(store)?;
    let context = card_context(&card, &sheets);
    let extra = request
        .filter(|value| !value.trim().is_empty())
        .map(|value| format!("\n\n【用户要求】\n{}", value.trim()))
        .unwrap_or_default();

    // 续跑：上次已成功的步骤直接跳过，只接着跑没成功的；force=true 则从头重跑。
    let done: Vec<String> = if force {
        Vec::new()
    } else {
        profile
            .step_statuses
            .iter()
            .filter(|status| status.state == "success")
            .map(|status| status.id.clone())
            .collect()
    };

    let mut ran: Vec<String> = Vec::new();
    let mut degraded: Vec<String> = Vec::new();

    // 1. 盘点：程序统计，不走模型。
    if !done.iter().any(|id| id == STEP_INVENTORY) {
        set_status(&mut profile, STEP_INVENTORY, "盘点", "success", None, 0);
        save_profile(store, card_id, &profile)?;
        ran.push(STEP_INVENTORY.into());
    }

    let mut last_output = String::new();
    for step in PIPELINE {
        if done.iter().any(|id| id == step) {
            continue;
        }
        let label = step_order()
            .into_iter()
            .find(|(id, _)| *id == step)
            .map(|(_, label)| label)
            .unwrap_or(step);
        let (output, ok) = run_pipeline_step(
            store,
            &mut profile,
            profile_id,
            &card,
            &context,
            &extra,
            step,
            label,
        )
        .await;
        if ok {
            last_output = output;
        } else {
            degraded.push(step.to_owned());
        }
        ran.push(step.to_owned());
        // 每步后落盘：中途被打断也能从这一步之后续跑。
        profile.updated_at = now();
        save_profile(store, card_id, &profile)?;
    }

    profile.model = store
        .profile(profile_id)
        .map_err(|error| error.to_string())?
        .map(|profile| profile.name)
        .unwrap_or_default();
    profile.updated_at = now();
    save_profile(store, card_id, &profile)?;
    Ok(WorkbenchResult {
        profile,
        step: STEP_REVIEW_FIX.into(),
        output: last_output,
        degraded,
        ran,
    })
}

#[tauri::command]
pub async fn workbench_init(
    card_id: String,
    profile_id: String,
    request: Option<String>,
    force: Option<bool>,
    web_search: Option<bool>,
    state: State<'_, AppState>,
) -> Result<WorkbenchResult, String> {
    let card_name = state
        .store
        .read_card(&card_id)
        .map(|c| c.name)
        .unwrap_or_default();
    let enriched = crate::workbench_assets::enrich_request_with_web(
        &state.store,
        &card_name,
        request.as_deref(),
        web_search.unwrap_or(false),
    )
    .await;
    workbench_init_inner(
        &state.store,
        &card_id,
        &profile_id,
        enriched.as_deref(),
        force.unwrap_or(false),
    )
    .await
}

#[cfg(test)]
#[allow(clippy::field_reassign_with_default)]
mod tests {
    use super::*;

    #[test]
    fn fixed_checklist_present_and_immutable() {
        let fixed = fixed_accept_items();
        assert!(!fixed.is_empty());
        assert!(fixed.iter().all(|item| !item.title.trim().is_empty()));
        assert!(fixed.iter().all(|item| !item.id.is_empty()));
        // 模型追加项不会混入固定清单：固定项身份由代码给出，与输入无关。
        let verdict = classify_accept_items(&["随便写点什么".to_string()]);
        assert!(!verdict
            .accepted
            .iter()
            .any(|accepted| fixed.iter().any(|item| item.title == *accepted)));
    }

    #[test]
    fn ninth_appended_item_is_rejected() {
        let proposed = (1..=9)
            .map(|index| format!("记录表「人物」要记下第 {index} 位主要角色的好感度"))
            .collect::<Vec<_>>();
        let verdict = classify_accept_items(&proposed);
        assert_eq!(verdict.accepted.len(), MAX_APPENDED_ACCEPT);
        assert_eq!(verdict.rejected.len(), 1);
        assert!(verdict.rejected[0].reason.contains("上限"));
    }

    #[test]
    fn zero_appended_items_is_a_valid_boundary() {
        // 追加 0 条：程序固定清单兑底，不报错、不产生被拒项。
        let verdict = classify_accept_items(&[]);
        assert!(verdict.accepted.is_empty());
        assert!(verdict.rejected.is_empty());
        let mut profile = CardProfile::default();
        profile.analysis = "结构分析".into();
        lock_accept_checklist(&mut profile);
        assert!(profile.accept_added.is_empty());
        assert!(profile.accept_rejected.is_empty());
        let accept = profile
            .contract
            .get("accept")
            .and_then(Value::as_array)
            .unwrap();
        assert_eq!(accept.len(), fixed_accept_titles().len());
        assert!(validate_step(STEP_READ_ANALYZE, &profile).is_ok());
    }

    #[test]
    fn eight_appended_items_are_all_accepted() {
        let proposed = (1..=MAX_APPENDED_ACCEPT)
            .map(|index| format!("记录表「人物」要记下第 {index} 位主要角色的好感度"))
            .collect::<Vec<_>>();
        let verdict = classify_accept_items(&proposed);
        assert_eq!(verdict.accepted.len(), MAX_APPENDED_ACCEPT);
        assert!(verdict.rejected.is_empty());
    }

    #[test]
    fn lock_restores_fixed_items_removed_from_contract() {
        // 模拟模型/前端把固定项从 contract.accept 里删掉、只剩一条自定义项。
        let mut profile = CardProfile::default();
        profile.contract = json!({ "goal": "改造", "keep": [], "accept": ["只留这一条"] });
        lock_accept_checklist(&mut profile);
        let accept: Vec<String> = profile
            .contract
            .get("accept")
            .and_then(Value::as_array)
            .unwrap()
            .iter()
            .filter_map(|item| item.as_str().map(str::to_owned))
            .collect();
        // 固定项全部回归且排在最前，顺序与程序清单一致。
        let fixed = fixed_accept_titles();
        assert_eq!(&accept[..fixed.len()], fixed.as_slice());
        // 模型塞的模糊条目进不了清单，被拒并带原因。
        assert!(!accept.iter().any(|item| item == "只留这一条"));
        assert_eq!(profile.accept_rejected.len(), 1);
        assert!(!profile.accept_rejected[0].reason.is_empty());
    }

    #[test]
    fn lock_rejects_model_forged_fixed_titles_and_caps_added() {
        let mut profile = CardProfile::default();
        // 模型把固定项标题当追加项提上来：不会变成两条，只当重复拒收。
        profile.accept_added = vec![fixed_accept_titles()[0].clone()];
        lock_accept_checklist(&mut profile);
        let accept = profile
            .contract
            .get("accept")
            .and_then(Value::as_array)
            .unwrap();
        assert_eq!(accept.len(), fixed_accept_titles().len());
        assert!(profile.accept_added.is_empty());
        assert!(profile
            .accept_rejected
            .iter()
            .any(|item| item.reason.contains("重复")));

        // 追加超过 8 条：锁定后只留 8 条，其余进被拒项。
        let mut profile = CardProfile::default();
        profile.accept_added = (1..=10)
            .map(|index| format!("记录表「人物」要记下第 {index} 位主要角色的好感度"))
            .collect();
        lock_accept_checklist(&mut profile);
        assert_eq!(profile.accept_added.len(), MAX_APPENDED_ACCEPT);
        assert_eq!(profile.accept_rejected.len(), 2);
        let accept = profile
            .contract
            .get("accept")
            .and_then(Value::as_array)
            .unwrap();
        assert_eq!(
            accept.len(),
            fixed_accept_titles().len() + MAX_APPENDED_ACCEPT
        );
    }

    #[test]
    fn lock_is_idempotent_and_dedupes_repeated_items() {
        let mut profile = CardProfile::default();
        profile.accept_added = vec![
            "人物表能记下主要角色的好感度，一行一个角色".to_owned(),
            "人物表能记下主要角色的好感度，一行一个角色".to_owned(),
        ];
        lock_accept_checklist(&mut profile);
        let first = profile.contract.clone();
        assert_eq!(profile.accept_added.len(), 1);
        assert!(profile
            .accept_rejected
            .iter()
            .any(|item| item.reason.contains("重复")));
        // 再锁一次结果不变，被拒原因也不会重复累积。
        lock_accept_checklist(&mut profile);
        assert_eq!(profile.contract, first);
        assert_eq!(profile.accept_added.len(), 1);
        assert_eq!(profile.accept_rejected.len(), 1);
    }

    #[test]
    fn save_profile_locks_checklist_on_disk() {
        // 端到端：模型/前端把固定项删光后落盘，重新读回的清单仍然完整。
        let dir = tempfile::tempdir().unwrap();
        let store = gorp_core::Store::open(dir.path()).unwrap();
        let mut profile = CardProfile::default();
        profile.contract = json!({ "goal": "改造", "keep": [], "accept": ["模型自己写的一条"] });
        profile.accept_added = vec!["记录表「人物」要记下主要角色的好感度".to_owned()];
        save_profile(&store, "card-1", &profile).unwrap();

        let loaded = load_profile(&store, "card-1").unwrap();
        let accept: Vec<String> = loaded
            .contract
            .get("accept")
            .and_then(Value::as_array)
            .unwrap()
            .iter()
            .filter_map(|item| item.as_str().map(str::to_owned))
            .collect();
        let fixed = fixed_accept_titles();
        assert_eq!(&accept[..fixed.len()], fixed.as_slice());
        assert_eq!(accept.len(), fixed.len() + 1);
        assert!(accept
            .iter()
            .any(|item| item == "记录表「人物」要记下主要角色的好感度"));
        assert!(!accept.iter().any(|item| item == "模型自己写的一条"));
    }

    #[test]
    fn save_profile_preserves_existing_summary_on_disk() {
        let dir = tempfile::tempdir().unwrap();
        let store = gorp_core::Store::open(dir.path()).unwrap();
        let mut profile = CardProfile::default();
        filled_guidance(&mut profile);
        profile.guidance.summary = "保留会忘的前情".into();
        save_profile(&store, "card-summary", &profile).unwrap();

        let loaded = load_profile(&store, "card-summary").unwrap();
        assert_eq!(loaded.guidance.summary, "保留会忘的前情");
        assert!(validate_step(STEP_SHEETS_GUIDE, &loaded).is_ok());
        let stage = evaluate_fixed(&loaded)
            .into_iter()
            .find(|item| item.id == "f_stage_complete")
            .unwrap();
        assert!(stage.pass);
    }

    #[test]
    fn vague_and_out_of_scope_items_rejected_with_reason() {
        let verdict = classify_accept_items(&[
            "写得更好一点".to_owned(),
            "给开场白补一段初遇剧情".to_owned(),
            "改一下聊天预设的条目".to_owned(),
            "优化一下整体文风".to_owned(),
        ]);
        assert!(verdict.accepted.is_empty());
        assert_eq!(verdict.rejected.len(), 4);
        assert!(verdict
            .rejected
            .iter()
            .any(|item| item.reason.contains("模糊") || item.reason.contains("简短")));
        assert!(verdict
            .rejected
            .iter()
            .any(|item| item.reason.contains("开场白剧情")));
        assert!(verdict
            .rejected
            .iter()
            .any(|item| item.reason.contains("预设")));
    }

    #[test]
    fn repair_cannot_trade_a_passing_fixed_check_for_another() {
        let mut original = CardProfile::default();
        filled_guidance(&mut original);
        original.guidance.write = "正文用 <contents>…</contents>".into();
        original.book = json!([{"action":"edit","index":0,"content":"正文用 <content>"}]);
        let mut repaired = original.clone();
        repaired.book =
            json!([{"action":"edit","index":0,"content":"正文用 <contents>…</contents>"}]);
        assert!(!regressed_fixed_checks(
            &evaluate_fixed(&original),
            &evaluate_fixed(&repaired)
        ));
        repaired.guidance.write = "正文用 <contents>".into();
        let before = evaluate_fixed(&original);
        let after = evaluate_fixed(&repaired);
        assert_eq!(
            before.iter().filter(|check| !check.pass).count(),
            after.iter().filter(|check| !check.pass).count()
        );
        assert!(regressed_fixed_checks(&before, &after));
    }

    #[test]
    fn valid_appended_item_is_accepted() {
        let verdict =
            classify_accept_items(&["人物表能记下主要角色的好感度，一行一个角色".to_owned()]);
        assert_eq!(verdict.accepted.len(), 1);
        assert!(verdict.rejected.is_empty());
    }

    #[test]
    fn merge_model_review_rejects_items_outside_locked_checklist() {
        let mut profile = CardProfile::default();
        filled_guidance(&mut profile);
        profile.accept_added = vec!["人物表能记下主要角色的好感度，一行一个角色".to_owned()];
        lock_accept_checklist(&mut profile);
        let review = merge_model_review(
            &profile,
            &[
                json!({ "item": "阶段要求齐全", "pass": false, "note": "模型说不过" }),
                json!({ "item": "人物表能记下主要角色的好感度，一行一个角色", "pass": true }),
                // 模型自己临时加一条，想撑大验收范围。
                json!({ "item": "额外要求：文风要像原作", "pass": true }),
            ],
        );
        // 固定项以程序检查为准：阶段要求已填，所以是 pass。
        let stage = review
            .iter()
            .find(|item| item.item == "阶段要求齐全")
            .unwrap();
        assert!(stage.pass);
        assert_eq!(stage.source, "fixed");
        // 锁定清单内的追加项保留。
        assert!(review.iter().any(|item| item.item
            == "人物表能记下主要角色的好感度，一行一个角色"
            && item.source == "added"));
        // 清单外的条目被拒收并带原因，不会变成 added。
        assert!(!review
            .iter()
            .any(|item| item.item == "额外要求：文风要像原作" && item.source == "added"));
        let rejected = review
            .iter()
            .find(|item| item.item == "额外要求：文风要像原作")
            .unwrap();
        assert_eq!(rejected.source, "rejected");
        assert!(rejected.note.contains("不在锁定验收清单内"));
    }

    #[test]
    fn evaluate_fixed_flags_missing_guidance_and_tag() {
        let profile = CardProfile::default();
        let review = evaluate_fixed(&profile);
        let stage = review
            .iter()
            .find(|item| item.id == "f_stage_complete")
            .unwrap();
        assert!(!stage.pass);
        assert_eq!(stage.note, "缺：构思、正文、填表");
        let content = review
            .iter()
            .find(|item| item.id == "f_content_tag")
            .unwrap();
        assert!(!content.pass);
        assert!(review.iter().all(|item| item.source == "fixed"));
    }

    #[test]
    fn evaluate_fixed_passes_filled_guidance() {
        let mut profile = CardProfile::default();
        profile.guidance.plan = "关注主线伏笔".into();
        profile.guidance.write = "正文包在 <contents>…</contents> 里，视角第三人称".into();
        profile.guidance.update = "记录好感度变化".into();
        let review = evaluate_fixed(&profile);
        let stage = review
            .iter()
            .find(|item| item.id == "f_stage_complete")
            .unwrap();
        assert!(stage.pass);
        let content = review
            .iter()
            .find(|item| item.id == "f_content_tag")
            .unwrap();
        assert!(content.pass);
    }

    // ---- 每步校验器 ----

    fn filled_guidance(profile: &mut CardProfile) {
        profile.guidance.plan = "关注主线伏笔".into();
        profile.guidance.write = "正文包在 <contents>…</contents> 里".into();
        profile.guidance.update = "记录好感度变化".into();
    }

    #[test]
    fn guidance_from_value_preserves_existing_summary_when_omitted_or_empty() {
        let existing = Guidance {
            plan: "旧构思".into(),
            write: "旧正文".into(),
            update: "旧填表".into(),
            summary: "保留会忘的前情".into(),
        };
        let omitted = guidance_from_value(
            &json!({ "plan": "新构思", "write": "新正文", "update": "新填表" }),
            &existing,
        );
        assert_eq!(omitted.summary, "保留会忘的前情");
        assert_eq!(omitted.plan, "新构思");

        let emptied = guidance_from_value(
            &json!({ "plan": "新构思", "write": "新正文", "update": "新填表", "summary": "   " }),
            &existing,
        );
        assert_eq!(emptied.summary, "保留会忘的前情");

        let fresh = guidance_from_value(
            &json!({ "plan": "新构思", "write": "新正文", "update": "新填表" }),
            &Guidance::default(),
        );
        assert_eq!(fresh.summary, "");
    }

    #[test]
    fn read_analyze_validator_requires_analysis_and_accept_items() {
        let mut profile = CardProfile::default();
        assert!(validate_step(STEP_READ_ANALYZE, &profile).is_err());
        profile.analysis = "结构分析".into();
        // 契约里没有验收项也算不成立。
        assert!(validate_step(STEP_READ_ANALYZE, &profile).is_err());
        profile.contract = json!({ "accept": ["阶段要求齐全"] });
        assert!(validate_step(STEP_READ_ANALYZE, &profile).is_ok());
    }

    #[test]
    fn sheets_guide_validator_catches_missing_stage_and_bad_ddl() {
        let mut profile = CardProfile::default();
        let err = validate_step(STEP_SHEETS_GUIDE, &profile).unwrap_err();
        assert_eq!(err, "阶段要求缺：构思、正文、填表");
        filled_guidance(&mut profile);
        assert!(validate_step(STEP_SHEETS_GUIDE, &profile).is_ok());
        // 建表语句解析不了就当失败，进入重试/降级。
        profile.sheets = Some(vec![Sheet {
            name: "人物".into(),
            ddl: "NOT A CREATE TABLE".into(),
            note: "一行一个角色".into(),
            examples: String::new(),
            periodic: false,
            frequency: 0,
            keyed: false,
            index: Vec::new(),
            export: None,
            schema: None,
        }]);
        assert!(validate_step(STEP_SHEETS_GUIDE, &profile).is_err());
        // 缺填表规则同样不成立。
        profile.sheets = Some(vec![Sheet {
            name: "人物".into(),
            ddl: "CREATE TABLE people (row_id INTEGER PRIMARY KEY, name TEXT -- 姓名)".into(),
            note: "  ".into(),
            examples: String::new(),
            periodic: false,
            frequency: 0,
            keyed: false,
            index: Vec::new(),
            export: None,
            schema: None,
        }]);
        assert!(validate_step(STEP_SHEETS_GUIDE, &profile).is_err());
    }

    #[test]
    fn book_validator_rejects_unknown_action_and_empty_content() {
        let mut profile = CardProfile::default();
        profile.book = json!([{ "index": 1, "action": "edit", "content": "新正文" }]);
        assert!(validate_step(STEP_BOOK, &profile).is_ok());
        profile.book = json!([{ "index": 1, "action": "rewrite", "content": "新正文" }]);
        assert!(validate_step(STEP_BOOK, &profile).is_err());
        profile.book = json!([{ "index": 1, "action": "edit", "content": "   " }]);
        assert!(validate_step(STEP_BOOK, &profile).is_err());
        // 没有要改的条目时空数组也是合格产出。
        profile.book = json!([]);
        assert!(validate_step(STEP_BOOK, &profile).is_ok());
    }

    #[test]
    fn regex_opening_validator_requires_content_tag_in_openings() {
        let mut profile = CardProfile::default();
        assert!(validate_step(STEP_REGEX_OPENING, &profile).is_err());
        profile
            .openings
            .insert("primary".into(), "<contents>正文</contents>".into());
        assert!(validate_step(STEP_REGEX_OPENING, &profile).is_ok());
        profile
            .openings
            .insert("alternate:0".into(), "旧标签正文".into());
        assert!(validate_step(STEP_REGEX_OPENING, &profile).is_err());
    }

    #[test]
    fn review_fix_validator_requires_passing_checks() {
        let mut profile = CardProfile::default();
        assert!(validate_step(STEP_REVIEW_FIX, &profile).is_err());
        profile.review = evaluate_fixed(&profile);
        assert!(validate_step(STEP_REVIEW_FIX, &profile).is_err());
        for item in &mut profile.review {
            item.pass = true;
        }
        assert!(validate_step(STEP_REVIEW_FIX, &profile).is_ok());
    }

    #[test]
    fn pipeline_covers_every_model_step_and_excludes_inventory_and_save() {
        let ids = PIPELINE.to_vec();
        assert_eq!(
            ids,
            vec![
                STEP_READ_ANALYZE,
                STEP_SHEETS_GUIDE,
                STEP_BOOK,
                STEP_REGEX_OPENING,
                STEP_REVIEW_FIX
            ]
        );
        assert!(!ids.contains(&STEP_INVENTORY));
        assert!(!ids.contains(&STEP_SAVE));
        // 开场白所在的步骤必须在验收修正之前。
        let opening = ids.iter().position(|id| *id == STEP_REGEX_OPENING).unwrap();
        let review = ids.iter().position(|id| *id == STEP_REVIEW_FIX).unwrap();
        assert!(opening < review);
    }

    #[test]
    fn resume_skips_successful_steps_but_keeps_degraded_ones() {
        let mut profile = CardProfile::default();
        set_status(&mut profile, STEP_INVENTORY, "盘点", "success", None, 0);
        set_status(
            &mut profile,
            STEP_READ_ANALYZE,
            "读卡分析",
            "success",
            None,
            2,
        );
        set_status(
            &mut profile,
            STEP_SHEETS_GUIDE,
            "记录表+阶段",
            "degraded",
            Some("阶段要求缺：填表".into()),
            2,
        );
        let done: Vec<String> = profile
            .step_statuses
            .iter()
            .filter(|status| status.state == "success")
            .map(|status| status.id.clone())
            .collect();
        assert_eq!(done, vec![STEP_INVENTORY, STEP_READ_ANALYZE]);
        let pending: Vec<&str> = std::iter::once(STEP_INVENTORY)
            .chain(PIPELINE)
            .filter(|id| !done.iter().any(|done| done == id))
            .collect();
        assert_eq!(
            pending,
            vec![
                STEP_SHEETS_GUIDE,
                STEP_BOOK,
                STEP_REGEX_OPENING,
                STEP_REVIEW_FIX
            ]
        );
    }

    #[test]
    fn apply_profile_to_card_overlays_book_and_regex_without_mutating_card() {
        let dir = tempfile::tempdir().unwrap();
        let store = gorp_core::Store::open(dir.path()).unwrap();
        let imported = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {
                    "name": "艾拉",
                    "first_mes": "开场",
                    "character_book": {
                        "name": "主书",
                        "entries": [
                            { "id": 1, "comment": "背景", "keys": ["港城"], "content": "旧背景", "enabled": true }
                        ]
                    },
                    "extensions": {
                        "regex_scripts": [
                            { "scriptName": "状态栏", "findRegex": "/old/g", "replaceString": "new", "disabled": false }
                        ]
                    }
                }
            }))
            .unwrap();

        let mut profile = CardProfile::default();
        profile.book = json!([
            { "index": 0, "action": "edit", "content": "改造后背景", "reason": "精简" },
            { "action": "add", "comment": "酒馆", "content": "夜里很热闹", "keys": ["酒馆"] }
        ]);
        profile.regex = json!([
            { "index": 0, "action": "edit", "replaceString": "patched" },
            { "action": "add", "scriptName": "去噪声", "findRegex": "/noise/g", "replaceString": "" }
        ]);
        save_profile(&store, &imported.id, &profile).unwrap();

        let raw_card = store.read_card(&imported.id).unwrap();
        let effective = super::apply_profile_to_card(&store, &imported.id, raw_card.clone());
        let book = effective.book.as_ref().unwrap();
        assert_eq!(book.entries.len(), 2);
        assert_eq!(book.entries[0].content, "改造后背景");
        assert_eq!(book.entries[1].comment, "酒馆");
        let scripts = effective.extensions["regex_scripts"].as_array().unwrap();
        assert_eq!(scripts.len(), 2);
        assert_eq!(scripts[0]["replaceString"], "patched");
        assert_eq!(scripts[1]["scriptName"], "去噪声");

        // 原卡未被改动；关掉 Setup.profile 后恢复原卡效果。
        let persisted_raw = store.read_card(&imported.id).unwrap();
        assert_eq!(persisted_raw.book.as_ref().unwrap().entries.len(), 1);
        assert_eq!(
            persisted_raw.book.as_ref().unwrap().entries[0].content,
            "旧背景"
        );

        let mut settings = store.card_settings(&imported.id).unwrap();
        settings.profile = Some(false);
        store.save_card_settings(&imported.id, &settings).unwrap();
        let disabled = super::apply_profile_to_card(&store, &imported.id, raw_card);
        assert_eq!(disabled.book.as_ref().unwrap().entries.len(), 1);
        assert_eq!(
            disabled.extensions["regex_scripts"].as_array().unwrap()[0]["replaceString"],
            "new"
        );
    }

    #[test]
    #[ignore = "uses local user fixture directory 测试内容（卡，预设等） in an isolated temp store"]
    fn audit_real_test_fixtures() {
        use std::time::Instant;
        let dir =
            std::path::PathBuf::from(r"C:\Users\Laptop\Desktop\AI\GORP\测试内容（卡，预设等）");
        if !dir.is_dir() {
            println!("SKIP: fixture dir not found");
            return;
        }
        let temp_root =
            std::env::temp_dir().join(format!("gorp-real-fixture-audit-{}", uuid::Uuid::new_v4()));
        let store = gorp_core::Store::open(temp_root.clone()).expect("open temp store");

        let mut presets: Vec<gorp_core::preset::Preset> = Vec::new();
        let mut cards: Vec<(String, String, gorp_core::CharacterCard)> = Vec::new();

        let mut entries: Vec<_> = std::fs::read_dir(&dir)
            .unwrap()
            .filter_map(|e| e.ok())
            .collect();
        entries.sort_by_key(|e| e.file_name());

        for entry in entries {
            let path = entry.path();
            let name = entry.file_name().to_string_lossy().to_string();
            let ext = path
                .extension()
                .and_then(|s| s.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            if ext == "xlsx" {
                println!("SKIP (sensitive): {name}");
                continue;
            }
            let bytes = std::fs::read(&path).expect("read fixture");
            let t0 = Instant::now();
            if ext == "png" {
                match gorp_core::card_file::decode_card_bytes(&bytes) {
                    Ok(raw) => match gorp_core::card::parse_card(raw.clone()) {
                        Ok(card) => {
                            let summary = store.import_card(raw).expect("import card");
                            let inv = super::inventory(&card);
                            let scripts =
                                gorp_core::regex_scripts::from_extensions(Some(&card.extensions));
                            let layer =
                                gorp_core::card_frames::parse_script_layer(&card.extensions, false);
                            let mvu_init =
                                gorp_core::mvu::initial(card.book.as_ref(), &card.first_mes);
                            let mvu_rules = gorp_core::mvu::rules(card.book.as_ref());
                            let rendered_open = gorp_core::regex_scripts::apply(
                                &card.first_mes,
                                &scripts,
                                2,
                                0,
                                false,
                            );
                            let initvar_entries: Vec<String> = card
                                .book
                                .as_ref()
                                .map(|b| {
                                    b.entries
                                        .iter()
                                        .filter(|e| e.comment.to_lowercase().contains("initvar"))
                                        .map(|e| {
                                            let err =
                                                serde_json::from_str::<Value>(e.content.trim())
                                                    .err()
                                                    .map(|er| er.to_string())
                                                    .unwrap_or_else(|| "JSON OK".into());
                                            format!("comment='{}' err='{}'", e.comment, err)
                                        })
                                        .collect()
                                })
                                .unwrap_or_default();
                            println!(
                                "PNG CARD OK [{name}] ({:.1} MB, {}ms) -> name='{}', spec={}, entries={}, openings={}, regex={}, script_layer={}, mvu_init={}, mvu_rules={}, markers={:?}, opening_rendered_len={}, initvar_entries={:?}",
                                bytes.len() as f64 / 1_048_576.0,
                                t0.elapsed().as_millis(),
                                card.name,
                                card.spec,
                                inv.entries,
                                inv.openings,
                                scripts.len(),
                                layer.len(),
                                mvu_init.is_some(),
                                mvu_rules.len(),
                                inv.markers,
                                rendered_open.chars().count(),
                                initvar_entries,
                            );
                            cards.push((name, summary.id, card));
                        }
                        Err(e) => println!("PNG CARD PARSE ERR [{name}]: {e}"),
                    },
                    Err(e) => println!("PNG DECODE ERR [{name}]: {e}"),
                }
            } else if ext == "json" {
                let text = String::from_utf8_lossy(&bytes).into_owned();
                let parsed: Value = match serde_json::from_str(&text) {
                    Ok(v) => v,
                    Err(e) => {
                        println!("JSON SYNTAX ERR [{name}]: {e}");
                        continue;
                    }
                };
                if parsed.get("prompts").and_then(Value::as_array).is_some() {
                    match gorp_core::preset::Preset::parse(&name, parsed.clone()) {
                        Ok(p) => {
                            println!(
                                "PRESET OK [{name}] ({}ms) -> enabled_items={}, total_items={}, temp={:?}, max_tokens={:?}, regex_in_preset={}",
                                t0.elapsed().as_millis(),
                                p.enabled().len(),
                                p.prompts.len(),
                                p.sampling.temperature,
                                p.sampling.max_tokens,
                                parsed
                                    .get("extensions")
                                    .and_then(|e| e.get("regex_scripts"))
                                    .and_then(Value::as_array)
                                    .map(Vec::len)
                                    .unwrap_or(0),
                            );
                            presets.push(p);
                        }
                        Err(e) => println!("PRESET PARSE ERR [{name}]: {e}"),
                    }
                } else if parsed.get("spec").is_some()
                    || parsed.get("first_mes").is_some()
                    || parsed.get("data").is_some()
                {
                    match gorp_core::card::parse_card(parsed.clone()) {
                        Ok(card) => {
                            let summary = store.import_card(parsed).expect("import json card");
                            let inv = super::inventory(&card);
                            println!(
                                "JSON CARD OK [{name}] ({}ms) -> name='{}', entries={}, openings={}, regex={}, markers={:?}",
                                t0.elapsed().as_millis(),
                                card.name,
                                inv.entries,
                                inv.openings,
                                inv.regex,
                                inv.markers,
                            );
                            cards.push((name, summary.id, card));
                        }
                        Err(e) => println!("JSON CARD PARSE ERR [{name}]: {e}"),
                    }
                } else if let Ok(sheets) = gorp_core::sheets::import_template(&text) {
                    println!(
                        "SHEETS TEMPLATE OK [{name}] ({}ms) -> sheets={}",
                        t0.elapsed().as_millis(),
                        sheets.len()
                    );
                } else {
                    let keys: Vec<_> = parsed
                        .as_object()
                        .map(|o| o.keys().take(12).cloned().collect())
                        .unwrap_or_default();
                    println!("JSON OTHER [{name}] -> top keys={keys:?}");
                }
            }
        }

        // Cross-test every card x every preset + prompt build + workbench fixed eval
        for (cname, cid, card) in &cards {
            let chat = store.create_chat(cid, None).expect("create chat");
            let history = store.all_messages(&chat.id).expect("messages");
            let prof = load_profile(&store, cid).expect("load_profile");
            let fixed = evaluate_fixed(&prof);
            println!(
                "WORKBENCH [{cname}] ('{}') -> fixed_items={}, pass={}, fail={}",
                card.name,
                fixed.len(),
                fixed.iter().filter(|r| r.pass).count(),
                fixed.iter().filter(|r| !r.pass).count()
            );
            for preset in &presets {
                let options = gorp_core::preset::BuildOptions {
                    user_name: "测试玩家".into(),
                    ..Default::default()
                };
                let t0 = Instant::now();
                let built = gorp_core::preset::build_prompt(card, &history, &options, Some(preset));
                let total_chars: usize = built
                    .messages
                    .iter()
                    .map(|m| m.content.chars().count())
                    .sum();
                let has_ejs = built.messages.iter().any(|m| m.content.contains("<%"));
                let unresolved_macros = built
                    .messages
                    .iter()
                    .filter(|m| m.content.contains("{{char}}") || m.content.contains("{{user}}"))
                    .count();
                println!(
                    "  PROMPT [{} x {}] ({}ms) -> msgs={}, chars={}, activated_wb={}, trimmed={}, has_ejs={}, unresolved_basic_macros={}",
                    card.name,
                    preset.name,
                    t0.elapsed().as_millis(),
                    built.messages.len(),
                    total_chars,
                    built.activated.len(),
                    built.trimmed_chars,
                    has_ejs,
                    unresolved_macros,
                );
            }
        }

        drop(store);
        let _ = std::fs::remove_dir_all(temp_root);
    }

    #[tokio::test]
    #[ignore = "live LLM test using local api key.xlsx env vars in an isolated temp store"]
    async fn live_workbench_init_with_deepseek() {
        use std::time::Instant;
        let Ok(url) = std::env::var("GORP_LIVE_TEST_URL") else {
            println!("SKIP: GORP_LIVE_TEST_URL not set");
            return;
        };
        let Ok(model) = std::env::var("GORP_LIVE_TEST_MODEL") else {
            println!("SKIP: GORP_LIVE_TEST_MODEL not set");
            return;
        };
        if std::env::var("GORP_LIVE_TEST_KEY")
            .unwrap_or_default()
            .trim()
            .is_empty()
        {
            println!("SKIP: GORP_LIVE_TEST_KEY not set");
            return;
        }
        let card_path = std::path::PathBuf::from(
            r"C:\Users\Laptop\Desktop\AI\GORP\测试内容（卡，预设等）\微信图片_20261104084728_180_7.png",
        );
        let bytes = std::fs::read(&card_path).expect("read 怪谈社 png");
        let raw = gorp_core::card_file::decode_card_bytes(&bytes).expect("decode png");

        let temp_root = std::env::temp_dir().join(format!("gorp-live-wb-{}", uuid::Uuid::new_v4()));
        let store = gorp_core::Store::open(temp_root.clone()).expect("open temp store");
        let imported = store.import_card(raw).expect("import card");
        let profile = gorp_core::ModelProfile {
            id: "live-deepseek".into(),
            name: "基元律动 DeepSeek".into(),
            kind: "openai".into(),
            endpoint: url,
            model: model.clone(),
            temperature: 0.35,
            max_tokens: 8192,
            updated_at: now(),
            service_id: "live-svc".into(),
            service_name: "基元律动".into(),
            size: String::new(),
            style: String::new(),
            voice: String::new(),
            reasoning: None,
            context_size: 65536,
        };
        store.save_profile(&profile).expect("save profile");

        println!(
            "=== LIVE WORKBENCH INIT START: card='{}' model='{}' ===",
            imported.name, model
        );
        let t0 = Instant::now();
        let res = super::workbench_init_inner(&store, &imported.id, &profile.id, None, true)
            .await
            .expect("workbench_init_inner");
        println!(
            "=== FINISHED in {:.1}s | ran={:?} | degraded={:?} ===",
            t0.elapsed().as_secs_f64(),
            res.ran,
            res.degraded
        );
        for st in &res.profile.step_statuses {
            println!(
                "  STEP {:<14} ({:<6}) -> state={:<8} attempts={} reason={:?}",
                st.id, st.label, st.state, st.attempts, st.reason
            );
        }
        println!(
            "  GUIDANCE: plan={}字, write={}字(has <content>={}), update={}字, summary={}字",
            res.profile.guidance.plan.chars().count(),
            res.profile.guidance.write.chars().count(),
            res.profile.guidance.write.contains("<content>"),
            res.profile.guidance.update.chars().count(),
            res.profile.guidance.summary.chars().count(),
        );
        println!(
            "  OUTPUTS: analysis={}字, sheets={}, book_edits={}, regex_edits={}, openings={}",
            res.profile.analysis.chars().count(),
            res.profile.sheets.as_ref().map(Vec::len).unwrap_or(0),
            res.profile.book.as_array().map(Vec::len).unwrap_or(0),
            res.profile.regex.as_array().map(Vec::len).unwrap_or(0),
            res.profile.openings.len(),
        );
        println!(
            "  ACCEPTANCE: total={}, pass={}, fail={}, rejected={}",
            res.profile.review.len(),
            res.profile.review.iter().filter(|r| r.pass).count(),
            res.profile.review.iter().filter(|r| !r.pass).count(),
            res.profile.accept_rejected.len(),
        );
        for item in &res.profile.review {
            println!(
                "    [{}][{}] {} -> {}",
                if item.pass { "PASS" } else { "FAIL" },
                item.source,
                item.item,
                item.note
            );
        }
        // 验证 Profile 叠加到原卡不崩且保留原卡不动
        let effective = super::apply_profile_to_card(
            &store,
            &imported.id,
            store.read_card(&imported.id).unwrap(),
        );
        println!(
            "  EFFECTIVE CARD: entries={}, regex={}",
            effective
                .book
                .as_ref()
                .map(|b| b.entries.len())
                .unwrap_or(0),
            effective
                .extensions
                .get("regex_scripts")
                .and_then(Value::as_array)
                .map(Vec::len)
                .unwrap_or(0),
        );

        drop(store);
        let _ = std::fs::remove_dir_all(temp_root);
    }

    #[tokio::test]
    #[ignore = "live LLM batch workbench init across remaining fixture cards in isolated temp store"]
    async fn live_workbench_init_all_cards() {
        use std::time::Instant;
        let Ok(url) = std::env::var("GORP_LIVE_TEST_URL") else {
            println!("SKIP: GORP_LIVE_TEST_URL not set");
            return;
        };
        let Ok(model) = std::env::var("GORP_LIVE_TEST_MODEL") else {
            println!("SKIP: GORP_LIVE_TEST_MODEL not set");
            return;
        };
        if std::env::var("GORP_LIVE_TEST_KEY")
            .unwrap_or_default()
            .trim()
            .is_empty()
        {
            println!("SKIP: GORP_LIVE_TEST_KEY not set");
            return;
        }
        let fixture_dir =
            std::path::PathBuf::from(r"C:\Users\Laptop\Desktop\AI\GORP\测试内容（卡，预设等）");
        let default_cards = [
            "微信图片_20261104084113_179_7.png", // 芙芙
            "微信图片_20261103144420_176_7.png", // 学园偶像大师
            "微信图片_20261102113226_169_7.png", // 龙族remake
        ];
        let cards: Vec<String> = match std::env::var("GORP_LIVE_TEST_CARDS") {
            Ok(list) if !list.trim().is_empty() => list
                .split(',')
                .map(|s| s.trim().to_owned())
                .filter(|s| !s.is_empty())
                .collect(),
            _ => default_cards.iter().map(|s| (*s).to_owned()).collect(),
        };

        let temp_root =
            std::env::temp_dir().join(format!("gorp-live-wb-all-{}", uuid::Uuid::new_v4()));
        let store = gorp_core::Store::open(temp_root.clone()).expect("open temp store");
        let profile = gorp_core::ModelProfile {
            id: "live-deepseek".into(),
            name: "基元律动 DeepSeek".into(),
            kind: "openai".into(),
            endpoint: url,
            model: model.clone(),
            temperature: 0.35,
            max_tokens: 8192,
            updated_at: now(),
            service_id: "live-svc".into(),
            service_name: "基元律动".into(),
            size: String::new(),
            style: String::new(),
            voice: String::new(),
            reasoning: None,
            context_size: 131072,
        };
        store.save_profile(&profile).expect("save profile");

        for filename in &cards {
            let card_path = fixture_dir.join(filename);
            let bytes =
                std::fs::read(&card_path).unwrap_or_else(|e| panic!("read {filename}: {e}"));
            let raw = gorp_core::card_file::decode_card_bytes(&bytes)
                .unwrap_or_else(|e| panic!("decode {filename}: {e}"));
            let imported = store
                .import_card(raw)
                .unwrap_or_else(|e| panic!("import {filename}: {e}"));
            let card = store
                .read_card(&imported.id)
                .unwrap_or_else(|e| panic!("read_card {filename}: {e}"));
            let sheets = crate::features::active_sheets(&store).unwrap_or_default();
            let ctx = super::card_context(&card, &sheets);
            println!(
                "\n================ CARD '{}' ({}) | context={}字, entries={}, openings={} ================",
                card.name,
                filename,
                ctx.chars().count(),
                card.book.as_ref().map(|b| b.entries.len()).unwrap_or(0),
                card.alternate_greetings.len() + usize::from(!card.first_mes.trim().is_empty()),
            );
            let t0 = Instant::now();
            match super::workbench_init_inner(&store, &imported.id, &profile.id, None, true).await {
                Ok(res) => {
                    println!(
                        "FINISHED '{}' in {:.1}s | degraded={:?}",
                        imported.name,
                        t0.elapsed().as_secs_f64(),
                        res.degraded
                    );
                    for st in &res.profile.step_statuses {
                        println!(
                            "  STEP {:<14} ({:<6}) -> state={:<8} attempts={} reason={:?}",
                            st.id, st.label, st.state, st.attempts, st.reason
                        );
                    }
                    let fixed_pass = res
                        .profile
                        .review
                        .iter()
                        .filter(|r| r.source == "fixed" && r.pass)
                        .count();
                    let fixed_total = res
                        .profile
                        .review
                        .iter()
                        .filter(|r| r.source == "fixed")
                        .count();
                    println!(
                        "  GUIDANCE: plan={}字, write={}字(has <content>={}), update={}字, summary={}字",
                        res.profile.guidance.plan.chars().count(),
                        res.profile.guidance.write.chars().count(),
                        res.profile.guidance.write.contains("<content>"),
                        res.profile.guidance.update.chars().count(),
                        res.profile.guidance.summary.chars().count(),
                    );
                    println!(
                        "  OUTPUTS: analysis={}字, sheets={}, book_edits={}, regex_edits={}, openings={} | FIXED_ACCEPT={}/{} | READ_COVERAGE={:?}",
                        res.profile.analysis.chars().count(),
                        res.profile.sheets.as_ref().map(Vec::len).unwrap_or(0),
                        res.profile.book.as_array().map(Vec::len).unwrap_or(0),
                        res.profile.regex.as_array().map(Vec::len).unwrap_or(0),
                        res.profile.openings.len(),
                        fixed_pass,
                        fixed_total,
                        res.profile.read_coverage,
                    );
                    for item in &res.profile.review {
                        if !item.pass {
                            println!("    [FAIL][{}] {} -> {}", item.source, item.item, item.note);
                        }
                    }
                    let effective = super::apply_profile_to_card(
                        &store,
                        &imported.id,
                        store.read_card(&imported.id).unwrap(),
                    );
                    println!(
                        "  EFFECTIVE CARD: entries={}, regex={}",
                        effective
                            .book
                            .as_ref()
                            .map(|b| b.entries.len())
                            .unwrap_or(0),
                        effective
                            .extensions
                            .get("regex_scripts")
                            .and_then(Value::as_array)
                            .map(Vec::len)
                            .unwrap_or(0),
                    );
                }
                Err(err) => {
                    println!(
                        "ERROR '{}' in {:.1}s: {}",
                        imported.name,
                        t0.elapsed().as_secs_f64(),
                        err
                    );
                }
            }
        }

        drop(store);
        let _ = std::fs::remove_dir_all(temp_root);
    }

    #[tokio::test]
    #[ignore = "live LLM 4 cards x 3 presets chat turn matrix in isolated temp store"]
    async fn live_card_preset_matrix() {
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
        let card_files = [
            "微信图片_20261104084113_179_7.png", // 芙芙
            "微信图片_20261104084728_180_7.png", // 怪谈社
            "微信图片_20261103144420_176_7.png", // 学园偶像大师
            "微信图片_20261102113226_169_7.png", // 龙族remake
        ];
        let preset_files = [
            "【DIE】Cosmo 3.7 0821.json",
            "Reborn2.3.json",
            "Izumi_0914.json",
        ];

        let temp_root =
            std::env::temp_dir().join(format!("gorp-live-matrix-{}", uuid::Uuid::new_v4()));
        let store = gorp_core::Store::open(temp_root.clone()).expect("open temp store");
        let mut cards = Vec::new();
        for f in card_files {
            let bytes = std::fs::read(fixture_dir.join(f)).expect("read card");
            let raw = gorp_core::card_file::decode_card_bytes(&bytes).expect("decode card");
            let summary = store.import_card(raw).expect("import card");
            let card = store.read_card(&summary.id).expect("read card");
            cards.push((summary.id, card));
        }
        let mut presets = Vec::new();
        for f in preset_files {
            let raw = std::fs::read_to_string(fixture_dir.join(f)).expect("read preset");
            let parsed: Value = serde_json::from_str(&raw).expect("parse preset json");
            let preset_rx = gorp_core::regex_scripts::from_extensions(parsed.get("extensions"));
            let preset = gorp_core::preset::Preset::parse(f, parsed).expect("parse preset");
            presets.push((preset, preset_rx));
        }

        let config = gorp_core::ModelConfig {
            kind: "openai".into(),
            endpoint: url,
            model,
            api_key,
            temperature: 0.7,
            max_tokens: 8192,
            reasoning: None,
            context_size: 131072,
        };

        let mut ok_count = 0usize;
        let mut fail_count = 0usize;
        for (cid, card) in &cards {
            let chat = store.create_chat(cid, None).expect("create chat");
            store
                .append_user(&chat.id, "你好，请简短推进开场剧情（200字以内）。")
                .expect("append user msg");
            let history = store.all_messages(&chat.id).expect("all_messages");
            for (preset, preset_rx) in &presets {
                let options = gorp_core::preset::BuildOptions {
                    user_name: "测试玩家".into(),
                    ..Default::default()
                };
                let built = gorp_core::preset::build_prompt(card, &history, &options, Some(preset));
                let total_chars: usize = built
                    .messages
                    .iter()
                    .map(|m| m.content.chars().count())
                    .sum();
                let t0 = Instant::now();
                let res = gorp_core::llm::stream_model(
                    &config,
                    &built.messages,
                    tokio_util::sync::CancellationToken::new(),
                    |_| {},
                )
                .await;
                match res {
                    Ok(reply) => {
                        let card_rx =
                            gorp_core::regex_scripts::from_extensions(Some(&card.extensions));
                        let mut all_rx = preset_rx.clone();
                        all_rx.extend(card_rx);
                        let displayed =
                            gorp_core::regex_scripts::apply(&reply, &all_rx, 2, 0, false);
                        ok_count += 1;
                        println!(
                            "  [OK]   [{:<16} x {:<26}] ({:>4.1}s) prompt={}字/{}条 -> reply={}字, rendered={}字",
                            card.name,
                            preset.name,
                            t0.elapsed().as_secs_f64(),
                            total_chars,
                            built.messages.len(),
                            reply.chars().count(),
                            displayed.chars().count(),
                        );
                    }
                    Err(err) => {
                        fail_count += 1;
                        println!(
                            "  [FAIL] [{:<16} x {:<26}] ({:>4.1}s) prompt={}字/{}条 -> err={}",
                            card.name,
                            preset.name,
                            t0.elapsed().as_secs_f64(),
                            total_chars,
                            built.messages.len(),
                            err,
                        );
                    }
                }
            }
        }
        println!("=== MATRIX SUMMARY: ok={ok_count}/12, fail={fail_count}/12 ===");

        drop(store);
        let _ = std::fs::remove_dir_all(temp_root);
    }

    #[test]
    fn parse_json_reply_handles_fences_trailing_commas_and_raw_newlines() {
        let fenced = "说明含 {{char}} 花括号\n```json\n{\n  \"analysis\": \"第一行\n第二行\",\n  \"keep\": [\"规则一\",],\n}\n```\n附注 {}";
        let v = super::parse_json_reply(fenced);
        assert_eq!(v["analysis"], "第一行\n第二行");
        assert_eq!(v["keep"][0], "规则一");

        let arr = super::parse_json_array("结果：\n```json\n[\n  {\"index\": 0, \"action\": \"drop\", \"reason\": \"旧协议\",},\n]\n```").unwrap();
        assert_eq!(arr.len(), 1);
        assert_eq!(arr[0]["action"], "drop");
    }

    #[test]
    fn opening_needs_content_tag_skips_pure_component_covers() {
        assert!(!super::opening_needs_content_tag("<KaidanCoverImpl/>"));
        assert!(!super::opening_needs_content_tag(
            "<style>.a{color:red}</style><div class=\"cover\"></div>"
        ));
        assert!(super::opening_needs_content_tag("清晨的社团活动室很安静。"));
        assert!(super::opening_needs_content_tag(
            "<content>清晨的社团活动室很安静。</content>"
        ));
    }

    #[test]
    fn strip_base64_data_uris_replaces_large_payloads_and_keeps_text() {
        let payload = "A".repeat(120);
        let raw = format!("<img src=\"data:image/png;base64,{payload}\"> 正文保留");
        let cleaned = super::strip_base64_data_uris(&raw);
        assert!(cleaned.contains("[base64媒体已省略]"));
        assert!(cleaned.contains("正文保留"));
        assert!(!cleaned.contains(&payload));
    }

    #[test]
    fn build_full_card_chunks_covers_every_entry_and_splits_oversized_entries() {
        let mut entries = Vec::new();
        for i in 0..10 {
            let content = if i == 4 {
                "超长设定行。\n".repeat(400) // ~2400 chars > 1024 limit
            } else {
                format!("条目 {i} 的设定内容，共若干字。")
            };
            entries.push(json!({
                "id": i,
                "keys": [format!("k{i}")],
                "content": content,
                "comment": format!("条目{i}"),
                "constant": i == 0,
                "enabled": true,
            }));
        }
        let card = gorp_core::card::parse_card(json!({
            "spec": "chara_card_v2",
            "data": {
                "name": "测试大卡",
                "description": "核心背景",
                "character_book": {
                    "name": "测试书",
                    "entries": entries,
                }
            }
        }))
        .expect("parse_card");
        let (chunks, total_entries, total_chars) = super::build_full_card_chunks(&card, &[], 1024);
        assert_eq!(total_entries, 10);
        assert!(total_chars > 2400);
        assert!(chunks.len() >= 3);
        let covered: std::collections::HashSet<usize> = chunks
            .iter()
            .flat_map(|c| c.entry_indices.iter().copied())
            .collect();
        assert_eq!(covered.len(), 10);
        for i in 0..10 {
            assert!(covered.contains(&i), "missing entry #{i}");
        }
    }

    #[test]
    fn workbench_catalog_and_agent_tools_cover_entries_and_preset() {
        let card = gorp_core::card::parse_card(json!({
            "spec": "chara_card_v2",
            "data": {
                "name": "分型测试卡",
                "description": "核心描述",
                "first_mes": "<KaidanCoverImpl/>",
                "character_book": {
                    "name": "书",
                    "entries": [
                        { "id": 0, "keys": ["格式"], "content": "输出使用 <content> 和 <UpdateVariable>", "comment": "输出格式", "constant": true, "enabled": true },
                        { "id": 1, "keys": [], "content": "{\"hp\": 100}", "comment": "[InitVar]初始变量", "constant": false, "enabled": false },
                        { "id": 2, "keys": ["第一幕"], "content": "冰海王座第一幕纯剧情正文。", "comment": "冰海王座·第一幕", "constant": false, "enabled": true }
                    ]
                }
            }
        }))
        .expect("parse_card");
        let preset = gorp_core::preset::Preset::parse(
            "Reborn.json",
            json!({
                "prompts": [
                    { "identifier": "game_tag", "name": "📏<game>标签", "role": "system", "content": "请用 <game> 包裹正文", "enabled": true }
                ],
                "prompt_order": [{ "character_id": 100001, "order": [{ "identifier": "game_tag", "enabled": true }] }]
            }),
        )
        .expect("parse preset");

        let (catalog, total_entries, _) = super::build_workbench_catalog(&card, Some(&preset), &[]);
        assert_eq!(total_entries, 3);
        assert!(catalog.contains("#0 [C/on"));
        assert!(catalog.contains("#1 [K/off"));
        assert!(catalog.contains("[InitVar]初始变量"));
        assert!(catalog.contains("#2 [K/on"));
        assert!(catalog.contains("当前绑定预设目录：「Reborn.json」"));
        assert!(catalog.contains("game_tag"));

        let mut read_indices = std::collections::HashSet::new();
        let read_call = gorp_core::model::ToolCall {
            id: "c1".into(),
            name: "read_entries".into(),
            arguments: json!({ "indices": [0, 1] }),
            raw: String::new(),
        };
        let out =
            super::execute_workbench_tool(&read_call, &card, Some(&preset), &mut read_indices);
        assert!(out.contains("<UpdateVariable>"));
        assert!(out.contains("{\"hp\": 100}"));
        assert!(read_indices.contains(&0));
        assert!(read_indices.contains(&1));

        let preset_call = gorp_core::model::ToolCall {
            id: "c2".into(),
            name: "read_preset_entry".into(),
            arguments: json!({ "identifier": "game_tag" }),
            raw: String::new(),
        };
        let pout =
            super::execute_workbench_tool(&preset_call, &card, Some(&preset), &mut read_indices);
        assert!(pout.contains("<game>"));
    }

    #[tokio::test]
    #[ignore = "live end-to-end playtest of refactored cards (workbench -> chat -> MVU -> regex -> rendering)"]
    async fn live_playtest_refactored_cards() {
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
        let preset_raw =
            std::fs::read_to_string(fixture_dir.join("Reborn2.3.json")).expect("read preset");
        let preset_val: Value = serde_json::from_str(&preset_raw).expect("parse preset json");
        let preset_rx = gorp_core::regex_scripts::from_extensions(preset_val.get("extensions"));
        let preset =
            gorp_core::preset::Preset::parse("Reborn2.3.json", preset_val).expect("parse preset");

        let scenarios: [(&str, &str, [&str; 2]); 2] = [
            (
                "微信图片_20261104084728_180_7.png",
                "怪谈社",
                [
                    "我推开旧校舍三楼怪谈社活动室的门，向白川绮罗香打招呼，问她今天准备讲什么怪谈。",
                    "我坐下来答应参加今天的白物语仪式，请她点亮青行灯开始吧。",
                ],
            ),
            (
                "微信图片_20261103144420_176_7.png",
                "学园偶像大师",
                [
                    "你好琴音，我是今天刚报到的制作人科新生，听说你正在准备初星学园的选拔，能聊聊你的目标吗？",
                    "那我们今天就从声乐和体力基础开始排练吧，我先看看你现在的练习笔记。",
                ],
            ),
        ];

        let temp_root =
            std::env::temp_dir().join(format!("gorp-live-playtest-{}", uuid::Uuid::new_v4()));
        let store = gorp_core::Store::open(temp_root.clone()).expect("open temp store");
        let model_profile = gorp_core::ModelProfile {
            id: "live-deepseek".into(),
            name: "基元律动 DeepSeek".into(),
            kind: "openai".into(),
            endpoint: url.clone(),
            model: model.clone(),
            temperature: 0.7,
            max_tokens: 8192,
            updated_at: now(),
            service_id: "live-svc".into(),
            service_name: "基元律动".into(),
            size: String::new(),
            style: String::new(),
            voice: String::new(),
            reasoning: None,
            context_size: 131072,
        };
        store.save_profile(&model_profile).expect("save profile");
        let chat_cfg = gorp_core::ModelConfig {
            kind: "openai".into(),
            endpoint: url,
            model,
            api_key,
            temperature: 0.7,
            max_tokens: 8192,
            reasoning: None,
            context_size: 131072,
        };

        for (filename, label, turns) in scenarios {
            println!("\n================ PLAYTEST: {label} ({filename}) ================");
            let bytes = std::fs::read(fixture_dir.join(filename)).expect("read card");
            let raw = gorp_core::card_file::decode_card_bytes(&bytes).expect("decode card");
            let imported = store.import_card(raw).expect("import card");

            // 1) 运行工作台改造
            let t_wb = Instant::now();
            let wb =
                super::workbench_init_inner(&store, &imported.id, &model_profile.id, None, true)
                    .await
                    .expect("workbench_init");
            println!(
                "  [WORKBENCH] {:.1}s | degraded={:?} | sheets={} | book_edits={} | regex_edits={} | openings={}",
                t_wb.elapsed().as_secs_f64(),
                wb.degraded,
                wb.profile.sheets.as_ref().map(Vec::len).unwrap_or(0),
                wb.profile.book.as_array().map(Vec::len).unwrap_or(0),
                wb.profile.regex.as_array().map(Vec::len).unwrap_or(0),
                wb.profile.openings.len(),
            );

            // 2) 应用改造后的卡片 & 模拟开局
            let raw_card = store.read_card(&imported.id).expect("read_card");
            let eff_card = super::apply_profile_to_card(&store, &imported.id, raw_card);
            let card_rx = gorp_core::regex_scripts::from_extensions(Some(&eff_card.extensions));
            let mut combined_rx = card_rx.clone();
            combined_rx.extend(preset_rx.clone());

            let chat = store.create_chat(&imported.id, None).expect("create_chat");
            let opening_rendered_card_only =
                gorp_core::regex_scripts::apply(&eff_card.first_mes, &card_rx, 2, 0, false);
            let opening_rendered_both =
                gorp_core::regex_scripts::apply(&eff_card.first_mes, &combined_rx, 2, 0, false);
            println!(
                "  [OPENING] raw={}字 | card_rx={}字(has_html={}) | card+preset_rx={}字",
                eff_card.first_mes.chars().count(),
                opening_rendered_card_only.chars().count(),
                opening_rendered_card_only.contains("<html")
                    || opening_rendered_card_only.contains("<div")
                    || opening_rendered_card_only.contains("<style"),
                opening_rendered_both.chars().count(),
            );

            let mut stat = gorp_core::mvu::initial(eff_card.book.as_ref(), &eff_card.first_mes);
            println!("  [MVU INIT] present={}", stat.is_some());

            // 3) 连续玩 2 轮真实对话
            for (turn_idx, user_msg) in turns.iter().enumerate() {
                store.append_user(&chat.id, user_msg).expect("append_user");
                let history = store.all_messages(&chat.id).expect("all_messages");
                let extra_macros: HashMap<String, String> =
                    gorp_core::mvu::macro_values(stat.as_ref())
                        .into_iter()
                        .collect();
                let options = gorp_core::preset::BuildOptions {
                    user_name: "测试玩家".into(),
                    extra_macros,
                    ..Default::default()
                };
                let mut built =
                    gorp_core::preset::build_prompt(&eff_card, &history, &options, Some(&preset));
                // 注入改造后的正文阶段要求（模拟真实正文阶段）
                if !wb.profile.guidance.write.trim().is_empty() {
                    built
                        .messages
                        .push(gorp_core::PromptMessage::system(format!(
                            "【正文阶段要求】\n{}",
                            wb.profile.guidance.write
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
                .expect("stream_model turn");

                // MVU 内联更新检查
                let mvu_ops = gorp_core::mvu::inline_operations(&raw_reply);
                let mut mvu_changes = 0usize;
                let mut mvu_failures = 0usize;
                if let (Some(ops), Some(cur)) = (mvu_ops.as_ref(), stat.as_ref()) {
                    let applied = gorp_core::mvu::apply(cur, ops);
                    mvu_changes = gorp_core::mvu::changes(Some(cur), Some(&applied.stat))
                        .map(|s| s.lines().count())
                        .unwrap_or(0);
                    mvu_failures = applied.failures.len();
                    stat = Some(applied.stat);
                }

                // 模拟 GoRP 落盘剥离 + 正则显示渲染
                let stripped =
                    gorp_core::sheets::strip_table_edits(&gorp_core::mvu::strip(&raw_reply));
                let disp_card_only =
                    gorp_core::regex_scripts::apply(&stripped, &card_rx, 2, 0, false);
                let disp_both =
                    gorp_core::regex_scripts::apply(&stripped, &combined_rx, 2, 0, false);

                // 检查是否泄漏后台标签或未闭合标签
                let leaked_update_var = disp_both.contains("<UpdateVariable")
                    || disp_both.contains("<JSONPatch")
                    || disp_both.contains("<Analysis>");
                let has_content_tag = stripped.contains("<content>");
                let has_html_panel = disp_both.contains("<style")
                    || disp_both.contains("<div")
                    || disp_both.contains("<html");
                let head_preview: String = stripped
                    .chars()
                    .map(|c| if c == '\n' || c == '\r' { ' ' } else { c })
                    .take(160)
                    .collect();
                println!(
                    "  [TURN {}] ({:.1}s) raw={}字 | stripped={}字 | has_<content>={} | mvu_ops={}(chg={},fail={}) | card_rx={}字 | both_rx={}字 | html_panel={} | leaked_backend={}",
                    turn_idx + 1,
                    t_turn.elapsed().as_secs_f64(),
                    raw_reply.chars().count(),
                    stripped.chars().count(),
                    has_content_tag,
                    mvu_ops.as_ref().map(Vec::len).unwrap_or(0),
                    mvu_changes,
                    mvu_failures,
                    disp_card_only.chars().count(),
                    disp_both.chars().count(),
                    has_html_panel,
                    leaked_update_var,
                );
                println!("    PREVIEW: {head_preview}");

                store
                    .commit_assistant(&chat.id, &stripped, None)
                    .expect("commit_assistant");
            }
        }

        drop(store);
        let _ = std::fs::remove_dir_all(temp_root);
    }
}
