use std::collections::HashMap;
use std::time::{SystemTime, UNIX_EPOCH};

use gorp_core::llm::stream_model;
use gorp_core::model::{CharacterCard, ModelConfig, PromptMessage};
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

fn parse_profile_book_edits(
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
            out.push_str(&format!("\n## {label}\n{}\n", value.trim()));
        }
    }
    if !card.first_mes.trim().is_empty() {
        out.push_str("\n## 开场白\n");
        out.push_str(&card.first_mes);
        out.push('\n');
    }
    for (index, greeting) in card.alternate_greetings.iter().enumerate() {
        if !greeting.trim().is_empty() {
            out.push_str(&format!("\n## 备选开场 {}\n{}\n", index + 1, greeting));
        }
    }
    if let Some(book) = card.book.as_ref().filter(|book| !book.entries.is_empty()) {
        out.push_str("\n【世界书】\n");
        for (index, entry) in book.entries.iter().enumerate() {
            out.push_str(&format!(
                "\n### {}「{}」关键词：{}\n{}\n",
                index,
                if entry.comment.trim().is_empty() {
                    entry.content.chars().take(20).collect::<String>()
                } else {
                    entry.comment.clone()
                },
                entry.keys.join("、"),
                entry.content.trim()
            ));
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
    out
}

async fn call_model(
    state: &State<'_, AppState>,
    profile_id: &str,
    system: &str,
    user: &str,
    max_tokens: i64,
) -> Result<String, String> {
    let profile = state
        .store
        .profile(profile_id)
        .map_err(|error| error.to_string())?
        .ok_or_else(|| "请选择工作台模型".to_owned())?;
    let config = ModelConfig {
        kind: profile.kind,
        endpoint: profile.endpoint,
        model: profile.model,
        api_key: read_secret(&profile.id)?,
        temperature: 0.35,
        max_tokens,
        reasoning: None,
        context_size: profile.context_size,
    };
    let messages = vec![
        PromptMessage::system(system.to_owned()),
        PromptMessage::user(user.to_owned()),
    ];
    stream_model(&config, &messages, CancellationToken::new(), |_| {})
        .await
        .map_err(|error| match error {
            CoreError::Cancelled => "工作台已取消".to_owned(),
            other => other.to_string(),
        })
}

fn parse_json_reply(reply: &str) -> Value {
    let start = reply.find('{');
    let end = reply.rfind('}');
    if let (Some(start), Some(end)) = (start, end) {
        if end > start {
            if let Ok(value) = serde_json::from_str::<Value>(&reply[start..=end]) {
                return value;
            }
        }
    }
    json!({ "text": reply.trim() })
}

fn parse_json_array(reply: &str) -> Result<Vec<Value>, String> {
    let start = reply.find('[');
    let end = reply.rfind(']');
    let slice = start
        .zip(end)
        .filter(|(start, end)| end > start)
        .map(|(start, end)| &reply[start..=end]);
    match slice {
        Some(slice) => serde_json::from_str::<Vec<Value>>(slice)
            .map_err(|error| format!("JSON 数组解析失败：{error}")),
        None => Err("没有找到 JSON 数组".to_owned()),
    }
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

const BENCH: &str = "你是 GoRP 的桌面工作台助手，负责把角色卡改造成适合多阶段生成的结构。只依据给定的卡材料，不编造没写的设定。输出要能直接拿来当提示词，不要谈你自己的过程。";

// ---- 固定验收清单（程序内置，模型不可增删）----

/// 统一标签之外的旧写法别名（对齐 Kotlin Tags.kt 别名表，长名在前）。
const OLD_TAG_NAMES: [&str; 12] = [
    "main_text",
    "maintext",
    "choices",
    "act_options",
    "status_bar",
    "current_event",
    "game",
    "story",
    "choice",
    "actions",
    "statusbar",
    "summarization",
];

fn has_old_tag(text: &str, name: &str) -> bool {
    let lower = text.to_lowercase();
    let mut needle = String::from('<');
    needle.push_str(name);
    let mut from = 0;
    while let Some(pos) = lower[from..].find(&needle) {
        let idx = from + pos + needle.len();
        match lower.as_bytes().get(idx).copied() {
            Some(b) if b == b' ' || b == b'/' || b == b'>' || b == b'\n' => return true,
            _ => {}
        }
        from = idx;
    }
    false
}

fn leftover_old_tags(text: &str) -> Vec<String> {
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
            title: "正文要求写明 <content>".into(),
            check: "正文阶段要求里写明正文包在 <content>…</content> 里".into(),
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

    out.push(ReviewItem {
        id: "f_content_tag".into(),
        item: "正文要求写明 <content>".into(),
        pass: g.write.contains("<content>"),
        note: if g.write.contains("<content>") {
            String::new()
        } else {
            "缺：<content>".into()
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

async fn step_read_analyze(
    state: &State<'_, AppState>,
    profile_id: &str,
    context: &str,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    let prompt = format!(
        "{context}{extra}\n\n请通读上面材料，先写结构分析，再定本卡契约。只输出 JSON：\n{{\"analysis\":\"2000 字以内结构分析：1.卡的类型与玩法；2.世界观与人物要点；3.输出格式约定（旧标签到统一标签的改写表）；4.变量系统要点；5.正则与显示；6.适合跟踪的状态；7.改造建议\",\"goal\":\"一句话说明这次改造要达成什么、明确不做什么\",\"keep\":[\"红线 3-8 条：核心设定、人设锚点、关键格式标记和显示效果，写出具体名字\"],\"accept\":[\"建议补充的验收项，每条必须能对着阶段要求/记录表/世界书/正则/开场白标签等具体产出判断；最多 8 条；聊天预设、开场白剧情、变量结构、出图不在范围\"]}}\n验收项由程序固定清单兜底，accept 留空也可以。"
    );
    let reply = call_model(state, profile_id, BENCH, &prompt, 2000).await?;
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
    // 模型只提供候选追加项；固定清单与条数上限由程序锁定，模型改不了。
    draft.accept_added = proposed;
    draft.accept_rejected = Vec::new();
    draft.contract = json!({ "goal": goal, "keep": keep });
    lock_accept_checklist(&mut draft);
    *profile = draft;
    Ok(reply)
}

async fn step_sheets_guide(
    state: &State<'_, AppState>,
    profile_id: &str,
    context: &str,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    let prompt = format!(
        "{context}{extra}\n\n已有分析：\n{}\n\n一次完成记录表设计和四阶段要求。\n记录表：3-6 张；ddl 为 SQLite 建表语句，表名/列名英文 snake_case，第一列 row_id INTEGER PRIMARY KEY，列尾 -- 写中文列名；note 写填表规则；examples 写 1-3 条 SQL 示例；periodic=true 随总结写（纪要），keyed=true 按行触发（人物/地点），index 写常驻索引的中文列名；表之间不重复。\n四阶段要求：plan 构思关注什么；write 正文要求（必须写明正文包在 <content>…</content> 里，候选行动写进选项表，正文不再输出选项块，变量和表格由后台处理）；update 填表注意点，具体到列；summary 纪要保留重点。每段 80-300 字。\n只输出 JSON：{{\"sheets\":[{{\"name\":\"表名\",\"ddl\":\"CREATE TABLE ...\",\"note\":\"规则\",\"examples\":\"示例行\",\"periodic\":false,\"keyed\":false,\"index\":[]}}],\"guidance\":{{\"plan\":\"…\",\"write\":\"…\",\"update\":\"…\",\"summary\":\"…\"}}}}\n没有合适的记录表时 sheets 输出 []。",
        profile.analysis
    );
    let reply = call_model(state, profile_id, BENCH, &prompt, 2600).await?;
    let value = parse_json_reply(&reply);
    if value.get("text").is_some() {
        return Err("模型未返回 JSON 结构".into());
    }
    let mut draft = profile.clone();
    if let Some(items) = value.get("sheets").and_then(Value::as_array) {
        let sheets: Vec<Sheet> = serde_json::from_value(Value::Array(items.clone()))
            .map_err(|error| format!("记录表解析失败：{error}"))?;
        draft.sheets = Some(sheets);
    }
    if let Some(guidance) = value.get("guidance") {
        draft.guidance = guidance_from_value(guidance, &draft.guidance);
    }
    *profile = draft;
    Ok(reply)
}

async fn step_book(
    state: &State<'_, AppState>,
    profile_id: &str,
    context: &str,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    let prompt = format!(
        "{context}{extra}\n\n根据结构分析检查这张卡的世界书是否合用，只改必须改的。世界书只管不变的知识：常驻条目每轮都发，关键词条目最近几轮提到才发；会变的状态交给变量或记录表，条目只留不变设定；关键词太宽（单字/常用词）或太窄都要调；条目里规定输出格式用了旧标签的改写成统一标签。没有要改的就输出 []。\n只输出 JSON 数组：[{{\"index\":3,\"action\":\"edit\",\"keys\":[],\"comment\":\"\",\"content\":\"\",\"reason\":\"\"}},{{\"index\":5,\"action\":\"drop\",\"reason\":\"\"}},{{\"action\":\"add\",\"comment\":\"\",\"content\":\"\",\"keys\":[],\"reason\":\"\"}}]"
    );
    let reply = call_model(state, profile_id, BENCH, &prompt, 2600).await?;
    let items = parse_json_array(&reply)?;
    let mut draft = profile.clone();
    draft.book = Value::Array(items);
    *profile = draft;
    Ok(reply)
}

async fn step_regex_opening(
    state: &State<'_, AppState>,
    profile_id: &str,
    card: &CharacterCard,
    context: &str,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    let mut openings_hint = String::new();
    if !card.first_mes.trim().is_empty() {
        openings_hint.push_str(&format!("\n【primary】\n{}\n", card.first_mes));
    }
    for (index, greeting) in card.alternate_greetings.iter().enumerate() {
        if !greeting.trim().is_empty() {
            openings_hint.push_str(&format!("\n【alternate:{index}】\n{}\n", greeting));
        }
    }
    let prompt = format!(
        "{context}{extra}\n\n两部分一起产出：\n1) 正则：逐条判断 keep/edit/drop/add，findRegex 用 /…/flags；替换串里 {{变量名}} 直接取变量值；认旧标签的正则要新旧两种都认，不能整条 drop。聊天预设不归工作台改。\n2) 开场白：剧情事实一字不改、不增删、不换顺序，只把正文包进 <content>…</content>，选项包进 <options>…</options>；变量块、状态栏、HTML 和出图块放在 <content> 外面原样保留。\n只输出 JSON：{{\"regex\":[{{\"index\":0,\"action\":\"keep\",\"reason\":\"\"}},{{\"action\":\"add\",\"scriptName\":\"\",\"findRegex\":\"\",\"replaceString\":\"\",\"reason\":\"\"}}],\"openings\":{{\"primary\":\"全文\",\"alternate:0\":\"全文\"}}}}\n{openings_hint}"
    );
    let reply = call_model(state, profile_id, BENCH, &prompt, 2600).await?;
    let value = parse_json_reply(&reply);
    if value.get("text").is_some() {
        return Err("模型未返回 JSON 结构".into());
    }
    let mut draft = profile.clone();
    if let Some(regex) = value.get("regex") {
        draft.regex = regex.clone();
    }
    if let Some(object) = value.get("openings").and_then(Value::as_object) {
        for (key, item) in object {
            if let Some(text) = item.as_str() {
                if !text.trim().is_empty() {
                    draft.openings.insert(key.clone(), text.trim().to_owned());
                }
            }
        }
    }
    *profile = draft;
    Ok(reply)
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

async fn step_review_fix(
    state: &State<'_, AppState>,
    profile_id: &str,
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

    let review_prompt = format!(
        "{context}{extra}\n\n你是独立的验收人，对这张卡的改造结果挑错。逐条对照下面的 {} 条验收项和 {} 条红线判断，没把握就判不通过，note 写依据或问题（一句话）。产出只有阶段要求、记录表、世界书改动、卡的正则和开场白标签；聊天预设、开场白剧情、变量结构、出图不在范围。\n只输出 JSON 数组：[{{\"item\":\"验收项原文\",\"pass\":true,\"note\":\"…\"}}]\n\n【验收项】\n{}\n\n【红线】\n{}\n\n【阶段要求】\n构思：{}\n正文：{}\n填表：{}\n总结：{}\n\n【记录表】\n{}\n\n【开场白】\n{}",
        contract_accept.len(),
        contract_keep.len(),
        contract_accept.join("\n"),
        contract_keep.join("\n"),
        draft.guidance.plan,
        draft.guidance.write,
        draft.guidance.update,
        draft.guidance.summary,
        draft.sheets.as_ref().map(|sheets| sheets.iter().map(|sheet| format!("{}：{}", sheet.name, sheet.note)).collect::<Vec<_>>().join("\n")).unwrap_or_else(|| "沿用模板".into()),
        draft.openings.keys().map(String::as_str).collect::<Vec<_>>().join("、")
    );
    let model_items: Vec<Value> =
        match call_model(state, profile_id, BENCH, &review_prompt, 1600).await {
            Ok(reply) => parse_json_array(&reply).unwrap_or_default(),
            Err(_) => Vec::new(),
        };
    draft.review = merge_model_review(&draft, &model_items);

    // 一轮内部回修：未过项交给模型改文本类产出（阶段要求、开场白），改完重新程序检查；未减少未过项就回滚。
    let failed: Vec<ReviewItem> = draft
        .review
        .iter()
        .filter(|review| !review.pass && review.source != "rejected")
        .cloned()
        .collect();
    if !failed.is_empty() {
        let snapshot = draft.clone();
        let fix_prompt = format!(
            "改造结果验收没过。针对下面的未过项回修，只改和它们有关的地方，已经通过的不要动，红线不能碰。能改的只有阶段要求和开场白标签；开场白剧情、变量结构、原卡内容改不了。\n只输出 JSON，没改的部分不写：{{\"guidance\":{{\"plan\":\"…\",\"write\":\"…\",\"update\":\"…\",\"summary\":\"…\"}},\"openings\":{{\"primary\":\"全文\"}}}}\n\n【未过项】\n{}",
            failed.iter().map(|item| format!("- {}：{}", item.item, item.note)).collect::<Vec<_>>().join("\n")
        );
        if let Ok(reply) = call_model(state, profile_id, BENCH, &fix_prompt, 2000).await {
            let patch = parse_json_reply(&reply);
            if let Some(guidance) = patch.get("guidance") {
                draft.guidance = guidance_from_value(guidance, &draft.guidance);
            }
            if let Some(openings) = patch.get("openings").and_then(Value::as_object) {
                for (key, item) in openings {
                    if let Some(text) = item.as_str() {
                        if !text.trim().is_empty() {
                            draft.openings.insert(key.clone(), text.trim().to_owned());
                        }
                    }
                }
            }
            let after = evaluate_fixed(&draft);
            let before_fails = failed.len();
            let after_fails = after.iter().filter(|review| !review.pass).count();
            if after_fails < before_fails {
                draft.review = merge_model_review(&draft, &model_items);
            } else {
                draft = snapshot;
            }
        }
    }

    *profile = draft;
    Ok("验收修正完成".into())
}

async fn step_custom(
    state: &State<'_, AppState>,
    profile_id: &str,
    context: &str,
    extra: &str,
    profile: &mut CardProfile,
) -> Result<String, String> {
    let prompt = format!(
        "角色卡材料：\n{context}\n\n当前改造结果：\n{}\n\n用户的改造要求：\n{}\n\n请只输出 JSON，包含需要替换的字段：{{\"analysis\":\"…\",\"plan\":\"…\",\"write\":\"…\",\"update\":\"…\",\"summary\":\"…\",\"change\":\"改了什么\"}}。不需要改的字段可以省略。",
        serde_json::to_string_pretty(&profile).unwrap_or_default(),
        extra.trim_start_matches("\n\n【用户要求】\n")
    );
    let reply = call_model(state, profile_id, BENCH, &prompt, 1600).await?;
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
    state: &State<'_, AppState>,
    profile: &mut CardProfile,
    profile_id: &str,
    card: &CharacterCard,
    context: &str,
    extra: &str,
    step: &str,
) -> Result<String, String> {
    match step {
        STEP_READ_ANALYZE => step_read_analyze(state, profile_id, context, extra, profile).await,
        STEP_SHEETS_GUIDE => step_sheets_guide(state, profile_id, context, extra, profile).await,
        STEP_BOOK => step_book(state, profile_id, context, extra, profile).await,
        STEP_REGEX_OPENING => {
            step_regex_opening(state, profile_id, card, context, extra, profile).await
        }
        STEP_REVIEW_FIX => step_review_fix(state, profile_id, context, extra, profile).await,
        "custom" => step_custom(state, profile_id, context, extra, profile).await,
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
    state: &State<'_, AppState>,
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
    for attempt in 1..=STEP_MAX_ATTEMPTS {
        match exec_step(state, profile, profile_id, card, context, extra, step).await {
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
        set_status(profile, step, label, "success", None, STEP_MAX_ATTEMPTS);
    } else {
        set_status(
            profile,
            step,
            label,
            "degraded",
            Some(last_error.clone()),
            STEP_MAX_ATTEMPTS,
        );
    }
    (output, ok)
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
            if !profile.guidance.write.contains("<content>") {
                return Err("正文要求没写明 <content> 标签".into());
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
                if !text.contains("<content>") {
                    return Err(format!("开场白 {key} 没把正文包进 <content>"));
                }
            }
            Ok(())
        }
        STEP_REVIEW_FIX => {
            if profile.review.is_empty() {
                return Err("验收没有产出结论".into());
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
    state: State<'_, AppState>,
) -> Result<WorkbenchResult, String> {
    let card = state
        .store
        .read_card(&card_id)
        .map_err(|error| error.to_string())?;
    let mut profile = load_profile(&state.store, &card_id)?;
    let sheets = features::active_sheets(&state.store)?;
    let context = card_context(&card, &sheets);
    let extra = request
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
        &state,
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

#[tauri::command]
pub async fn workbench_init(
    card_id: String,
    profile_id: String,
    request: Option<String>,
    force: Option<bool>,
    state: State<'_, AppState>,
) -> Result<WorkbenchResult, String> {
    let card = state
        .store
        .read_card(&card_id)
        .map_err(|error| error.to_string())?;
    let mut profile = load_profile(&state.store, &card_id)?;
    let sheets = features::active_sheets(&state.store)?;
    let context = card_context(&card, &sheets);
    let extra = request
        .as_deref()
        .filter(|value| !value.trim().is_empty())
        .map(|value| format!("\n\n【用户要求】\n{}", value.trim()))
        .unwrap_or_default();

    // 续跑：上次已成功的步骤直接跳过，只接着跑没成功的；force=true 则从头重跑。
    let done: Vec<String> = if force.unwrap_or(false) {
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
        save_profile(&state.store, &card_id, &profile)?;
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
            &state,
            &mut profile,
            &profile_id,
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
        save_profile(&state.store, &card_id, &profile)?;
    }

    profile.model = state
        .store
        .profile(&profile_id)
        .map_err(|error| error.to_string())?
        .map(|profile| profile.name)
        .unwrap_or_default();
    profile.updated_at = now();
    save_profile(&state.store, &card_id, &profile)?;
    Ok(WorkbenchResult {
        profile,
        step: STEP_REVIEW_FIX.into(),
        output: last_output,
        degraded,
        ran,
    })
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
        profile.guidance.write = "正文包在 <content>…</content> 里，视角第三人称".into();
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
        profile.guidance.write = "正文包在 <content>…</content> 里".into();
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
            .insert("primary".into(), "<content>正文</content>".into());
        assert!(validate_step(STEP_REGEX_OPENING, &profile).is_ok());
        profile
            .openings
            .insert("alternate:0".into(), "旧标签正文".into());
        assert!(validate_step(STEP_REGEX_OPENING, &profile).is_err());
    }

    #[test]
    fn review_fix_validator_requires_a_verdict() {
        let mut profile = CardProfile::default();
        assert!(validate_step(STEP_REVIEW_FIX, &profile).is_err());
        profile.review = evaluate_fixed(&profile);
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
}
