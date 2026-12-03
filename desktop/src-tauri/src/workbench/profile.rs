use std::collections::HashMap;

use parink_core::model::CharacterCard;
use parink_core::sheets::Sheet;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::State;

use super::runner::{has_contents_pair, leftover_old_tags, set_status};
use crate::AppState;

pub const PROFILE_KIND: &str = "card_profile";

/// 单步最大尝试次数（首次 + 重试 1 次，共 2 次）。
pub const STEP_MAX_ATTEMPTS: u8 = 2;
/// 模型可在程序固定清单之外追加的验收项上限。
pub const MAX_APPENDED_ACCEPT: usize = 8;

// ---- 工作台步骤 id（顺序对齐用户验收：盘点 → 读卡分析 → 阶段要求 → 世界书 → 正则+开场白 → 验收修正 → 保存）----
// 记录表（sheets）不在角色卡工作台职责内：卡轨只出四阶段要求，表格定制归口「表格」标签的「一键定制表格」。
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
        (STEP_SHEETS_GUIDE, "阶段要求"),
        (STEP_BOOK, "世界书"),
        (STEP_REGEX_OPENING, "正则+开场白"),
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

pub fn load_profile(store: &parink_core::Store, card_id: &str) -> Result<CardProfile, String> {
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
    store: &parink_core::Store,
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
    store: &parink_core::Store,
    card_id: &str,
    profile: &CardProfile,
) -> Result<(), String> {
    save_profile_locked(store, card_id, profile)
}

pub(crate) fn parse_profile_book_edits(
    value: &Value,
    entries: &[parink_core::model::WorldEntry],
) -> Vec<parink_core::book_edits::BookEdit> {
    let Some(items) = value.as_array() else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for item in items {
        if item.get("fields").is_some_and(Value::is_object) {
            if let Ok(mut edit) =
                serde_json::from_value::<parink_core::book_edits::BookEdit>(item.clone())
            {
                if edit.hash == 0 {
                    if let Some(entry) = edit.index.and_then(|i| entries.get(i)) {
                        if edit.comment.is_empty() {
                            edit.comment = entry.comment.clone();
                        }
                        edit.hash = parink_core::book_edits::java_string_hash(&entry.content);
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
        for key in parink_core::book_edits::FIELDS {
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
            out.push(parink_core::book_edits::BookEdit {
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
            out.push(parink_core::book_edits::BookEdit {
                action: action.to_owned(),
                index: Some(idx),
                comment: entry.comment.clone(),
                hash: parink_core::book_edits::java_string_hash(&entry.content),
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
    store: &parink_core::Store,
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
            card.book = parink_core::book_edits::apply_book_edits(card.book.as_ref(), &edits);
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
            parink_core::regex_scripts::apply_regex_decisions(&profile.regex, current)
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
        let mut extra_entries: Vec<parink_core::model::WorldEntry> = Vec::new();
        for book_name in &binding.additional {
            if let Ok(Some(raw_entries)) = store.worldbook_read(book_name) {
                let parsed = parink_core::card::parse_world_entries(&raw_entries);
                let applied =
                    crate::workbench_assets::apply_worldbook_profile(store, book_name, parsed);
                extra_entries.extend(applied);
            }
        }
        if !extra_entries.is_empty() {
            let mut book = card
                .book
                .take()
                .unwrap_or_else(|| parink_core::model::CharacterBook {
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
    profile.updated_at = parink_core::now_millis();
    set_status(&mut profile, STEP_SAVE, "保存", "success", None, 1);
    save_profile(&state.store, &card_id, &profile)?;
    Ok(profile)
}

pub(super) fn inventory(card: &CharacterCard) -> Inventory {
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

pub fn fixed_accept_items() -> Vec<AcceptItem> {
    vec![
        AcceptItem {
            id: "f_stage_complete".into(),
            title: "阶段要求齐全".into(),
            check: "构思、正文、填表三段阶段要求都非空".into(),
            required: true,
        },
        // 记录表相关验收（f_sheet_rules / f_sheet_index）已移出角色卡清单：
        // 表格定制归口「表格」标签的「一键定制表格」，卡轨不生成也不验收记录表。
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
            id: "f_opening_preserved".into(),
            title: "开场白原样保留".into(),
            check: "开场白保持原卡原文与标签不改写，旧标签兼容归正则兜底".into(),
            required: true,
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

    // 记录表不在角色卡验收范围：表格由「表格」标签的定制流程单独验收。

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

    // 开场白策略为原样保留（含原卡自有的无标签或旧 <content>），不在 evaluate_fixed 中因旧标签判败；
    // 与原卡逐条一致性的核对在 review_effective_book 结合 CharacterCard 完成。
    out.push(ReviewItem {
        id: "f_opening_preserved".into(),
        item: "开场白原样保留".into(),
        pass: true,
        note: String::new(),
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

/// 追加项是否要求正文标签「content 与 contents 双兼容」。
/// 标签协议唯一为 `<contents>`，旧标签兼容只允许作为正则兜底规则存在；
/// 只提到旧标签（如“未见 `<content>` 旧标签”）或单协议迁移/替换要求
/// （如“将旧标签 `<content>` 替换为 `<contents>`”）属于正常核查，不算双兼容要求。
pub(crate) fn requires_dual_content_tags(text: &str) -> bool {
    let legacy = text.contains("<content>") || text.contains("</content>");
    let modern = text.contains("<contents>") || text.contains("</contents>");
    if !(legacy && modern) {
        return false;
    }
    let lower = text.to_lowercase();
    let explicit_dual = ["双兼容", "双标签", "同时支持", "同时兼容", "共存", "并行"]
        .iter()
        .any(|cue| lower.contains(cue));
    if explicit_dual {
        return true;
    }
    let migration_or_ban = [
        "替换",
        "改为",
        "改成",
        "改用",
        "迁移",
        "切换",
        "转换",
        "升级为",
        "统一为",
        "取代",
        "弃用",
        "废弃",
        "移除",
        "删除",
        "去掉",
        "清除",
        "禁止",
        "不得",
        "不要",
        "不可",
        "不能",
        "只用",
        "仅用",
        "仅保留",
        "唯一",
        "replace",
    ]
    .iter()
    .any(|cue| lower.contains(cue));
    !migration_or_ban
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
        if requires_dual_content_tags(&item) {
            rejected.push(RejectedItem {
                item: item.clone(),
                reason: "标签协议唯一 <contents>：不接受 content／contents 双兼容的验收要求，旧标签兼容只允许放在正则兜底层".into(),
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

#[cfg(test)]
mod dual_tag_tests {
    use super::requires_dual_content_tags;

    #[test]
    fn allows_single_protocol_migration_wording_while_rejecting_dual_compat() {
        assert!(!requires_dual_content_tags(
            "将旧标签 <content> 替换为 <contents>"
        ));
        assert!(!requires_dual_content_tags(
            "阶段要求不得残留 <content>，正文统一改为 <contents>"
        ));
        assert!(!requires_dual_content_tags(
            "移除旧 </content> 并仅用 </contents> 闭合正文"
        ));
        assert!(requires_dual_content_tags(
            "阶段要求与正则都要兼容 <content> 与 <contents> 双标签"
        ));
        assert!(requires_dual_content_tags(
            "同时支持 <content> 和 <contents> 两种正文标签"
        ));
        assert!(requires_dual_content_tags(
            "正则需兼容 <content> 与 <contents>"
        ));
    }
}
