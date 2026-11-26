use std::fs;
use std::path::Path;

use gorp_core::llm::stream_model;
use gorp_core::memory::ChatMemory;
use gorp_core::model::{CharacterCard, Message, ModelConfig, ModelProfile, PromptMessage};
use gorp_core::review::{self, Fix};
use gorp_core::sheets::{Sheet, TableData};
use gorp_core::story::StoryState;
use gorp_core::toolbudget::ToolBudget;
use gorp_core::usage::Usage;
use gorp_core::CardSettings;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::{AppHandle, State};
use tokio_util::sync::CancellationToken;

use crate::agent::{AgentOutcome, AgentTool, ToolDispatcher};
use crate::commands::{
    agent_dispatch_context, build_agent_tools, load_threads, read_secret, AgentDispatcher,
};
use crate::features;
use crate::workbench;
use crate::AppState;

pub const REVIEW_KIND: &str = "review";
pub const STORY_KIND: &str = "story";

/// 定期表剧情跨度最多回看的层数（对齐 Kotlin `ChatEngine.RECAP_FLOORS`，ChatEngine.kt:1890）。
const RECAP_FLOORS: usize = 60;

fn text(error: impl std::fmt::Display) -> String {
    error.to_string()
}

fn model_config(
    store: &gorp_core::Store,
    profile_id: &str,
    temperature: f64,
    max_tokens: i64,
) -> Result<ModelConfig, String> {
    let profile = store
        .profile(profile_id)
        .map_err(text)?
        .ok_or_else(|| "请选择模型配置".to_owned())?;
    Ok(ModelConfig {
        kind: profile.kind,
        endpoint: profile.endpoint,
        model: profile.model,
        api_key: read_secret(&profile.id)?,
        temperature,
        max_tokens: max_tokens.max(profile.max_tokens).max(16384),
        reasoning: profile.reasoning.or_else(|| Some("low".into())),
        context_size: profile.context_size,
    })
}

/// 阶段模型解析：卡级 `stageModel` 命中已存在的 profile 就换 profile，否则回退。
fn resolve_profile(
    store: &gorp_core::Store,
    fallback_id: &str,
    stage: &str,
    settings: &CardSettings,
) -> Result<ModelProfile, String> {
    let id = settings
        .stage_model(stage)
        .unwrap_or_else(|| fallback_id.to_owned());
    store
        .profile(&id)
        .map_err(text)?
        .ok_or_else(|| "请选择模型配置".to_owned())
}

fn story_state(store: &gorp_core::Store, chat_id: &str) -> StoryState {
    store
        .doc_get(STORY_KIND, chat_id)
        .ok()
        .flatten()
        .and_then(|raw| serde_json::from_str::<StoryState>(&raw).ok())
        .unwrap_or_default()
}

pub(crate) fn card_context(card: &CharacterCard) -> String {
    // 辅助阶段（preparation，对齐 Kotlin `EjsAuxiliary.stage`）：人物卡字段与世界书条目进
    // 构思/评审上下文前先跑模板渲染，渲染失败按静态文字降级，不中断生成。
    // 两条只读语义（对齐 Kotlin，不许顺手持久化）：
    // 1. 模板里的 `setvar` 只改本次任务内存副本，结果不写回楼层/全局持久状态；
    // 2. `activewi` 拉进来的条目只作只读参考编号，不改正文的激活状态。
    let enabled: Vec<&gorp_core::model::WorldEntry> = card
        .book
        .as_ref()
        .map(|book| book.entries.iter().filter(|entry| entry.enabled).collect())
        .unwrap_or_default();

    let fields: [(&str, &str); 4] = [
        ("描述", card.description.as_str()),
        ("性格", card.personality.as_str()),
        ("场景", card.scenario.as_str()),
        ("示例", card.mes_example.as_str()),
    ];

    let mut context = gorp_core::ejs::EjsContext::new("", &card.name);
    context.card = [
        ("name", card.name.as_str()),
        ("description", card.description.as_str()),
        ("personality", card.personality.as_str()),
        ("scenario", card.scenario.as_str()),
        ("mes_example", card.mes_example.as_str()),
    ]
    .into_iter()
    .map(|(key, value)| ((*key).to_owned(), (*value).to_owned()))
    .collect();
    context.entries = enabled
        .iter()
        .map(|entry| gorp_core::ejs::EjsEntry {
            uid: entry.id.unwrap_or_default(),
            comment: entry.comment.clone(),
            content: entry.content.clone(),
        })
        .collect();

    let mut texts: Vec<(String, String)> = Vec::new();
    for (index, (_, value)) in fields.iter().enumerate() {
        texts.push((format!("card:{index}"), (*value).to_owned()));
    }
    for (index, entry) in enabled.iter().enumerate() {
        texts.push((format!("wi:{index}"), entry.content.clone()));
    }
    let result = gorp_core::ejs::render(&texts, &mut context);

    let mut out = format!("【人物卡：{}】\n", card.name);
    for (index, (label, value)) in fields.iter().enumerate() {
        let id = format!("card:{index}");
        let rendered = result
            .texts
            .get(&id)
            .cloned()
            .unwrap_or_else(|| (*value).to_owned());
        if !rendered.trim().is_empty() {
            out.push_str(&format!("\n## {label}\n{}\n", rendered.trim()));
        }
    }
    if !enabled.is_empty() {
        out.push_str("\n【世界书】\n");
        for (index, entry) in enabled.iter().enumerate() {
            let id = format!("wi:{index}");
            let content = result
                .texts
                .get(&id)
                .cloned()
                .unwrap_or_else(|| entry.content.clone());
            if !content.trim().is_empty() {
                out.push_str(&format!(
                    "- {}：{}\n",
                    entry.comment,
                    content.chars().take(600).collect::<String>()
                ));
            }
        }
    }
    out
}

fn transcript(messages: &[Message], limit: usize) -> String {
    let start = messages.len().saturating_sub(limit);
    messages[start..]
        .iter()
        .map(|message| {
            format!(
                "【{}】\n{}",
                match message.role.as_str() {
                    "user" => "玩家",
                    "opening" => "开场白",
                    _ => "角色",
                },
                message.content
            )
        })
        .collect::<Vec<_>>()
        .join("\n\n")
}

/// 组装填表阶段保底前文：至少包含上一层正文（或开场白）与本轮玩家输入，避免填表只看末楼漏掉玩家动作或上文指代。
fn prev_turn_context(messages: &[Message], target_index: usize) -> Option<String> {
    if target_index == 0 {
        return None;
    }
    let before = &messages[..target_index];
    let last_user_idx = before.iter().rposition(|m| m.role == "user");
    let prev_story_idx = match last_user_idx {
        Some(u) => before[..u]
            .iter()
            .rposition(|m| m.role == "assistant" || m.role == "opening"),
        None => before
            .iter()
            .rposition(|m| m.role == "assistant" || m.role == "opening"),
    };
    let mut parts = Vec::new();
    if let Some(i) = prev_story_idx {
        let m = &before[i];
        let label = if m.role == "opening" {
            "上层开场白"
        } else {
            "上层正文"
        };
        parts.push(format!("【{label}】\n{}", m.content.trim()));
    }
    if let Some(u) = last_user_idx {
        let m = &before[u];
        parts.push(format!("【本轮玩家输入】\n{}", m.content.trim()));
    }
    if parts.is_empty() {
        None
    } else {
        Some(parts.join("\n\n"))
    }
}

/// 填表阶段里频率大于 1 的定期表（对齐 Kotlin `recap`，ChatEngine.kt:1059）；
/// 其余每层都填的表不进这个清单。
fn recap_sheets<'a>(
    sheets: &'a [Sheet],
    settings: &CardSettings,
    periodic_default: u32,
    floor: u32,
) -> Vec<&'a Sheet> {
    sheets
        .iter()
        .filter(|sheet| {
            let override_frequency = settings.frequency_override(&sheet.name);
            gorp_core::sheets::resolved_frequency(
                sheet,
                override_frequency,
                periodic_default,
                floor,
            ) > 1
        })
        .collect()
}

/// 定期表依据的剧情跨度（对齐 ChatEngine.kt:1202-1205）：从 `index+1-window*2` 起、
/// 最多回看 [`RECAP_FLOORS`] 层，到本楼为止转写；窗口内无正文时返回 `None`。
fn recap_span(messages: &[Message], index: usize, window: u32) -> Option<String> {
    if index >= messages.len() {
        return None;
    }
    let window = window.max(1) as usize;
    let lower = index.saturating_add(1).saturating_sub(RECAP_FLOORS);
    let ideal = index.saturating_add(1).saturating_sub(window * 2);
    let from = ideal.clamp(lower, index);
    let text = transcript(&messages[from..=index], RECAP_FLOORS);
    if text.trim().is_empty() {
        None
    } else {
        Some(text)
    }
}

/// 组装填表提示词（对齐 Kotlin `Stages.update`，Stages.kt:117-140）：
/// `recap` 非空时追加【定期更新的表】段；`span` 非空时在新正文后追加剧情跨度。
fn build_option_check_block(sheets: &[Sheet], data: &TableData, dice_enabled: bool) -> String {
    let has_opt_sheet = sheets.iter().any(|s| {
        let nl = s.name.to_lowercase();
        let dl = s.ddl.to_lowercase();
        nl.contains("option")
            || s.name.contains("选项")
            || s.name.contains("检定建议")
            || dl.contains("check_suggestions")
            || dl.contains("action_options")
    });
    if !has_opt_sheet {
        return String::new();
    }
    if !dice_enabled {
        return "\n\n【候选行动】本轮已关闭检定；检定建议表/选项表 4 条行动的 dice_command 均填「无」。".to_owned();
    }
    let mut roster_lines = Vec::new();
    if let Some(rows) = data.get("protagonist_info") {
        for row in rows {
            let name = row.get("name").map(String::as_str).unwrap_or("主角");
            let base = row.get("base_attributes").map(String::as_str).unwrap_or("");
            let spec = row
                .get("special_attributes")
                .map(String::as_str)
                .unwrap_or("");
            if !base.is_empty() || !spec.is_empty() {
                roster_lines.push(format!(
                    "- {name}（主角）：{base}{}",
                    if spec.is_empty() {
                        String::new()
                    } else {
                        format!(" | 特有：{spec}")
                    }
                ));
            }
        }
    }
    if let Some(rows) = data.get("important_npc") {
        for row in rows {
            let name = row.get("name").map(String::as_str).unwrap_or("");
            let status = row.get("presence_status").map(String::as_str).unwrap_or("");
            let base = row.get("base_attributes").map(String::as_str).unwrap_or("");
            let spec = row
                .get("special_attributes")
                .map(String::as_str)
                .unwrap_or("");
            if !name.is_empty() && (!base.is_empty() || !spec.is_empty()) {
                roster_lines.push(format!(
                    "- {name}（{status}）：{base}{}",
                    if spec.is_empty() {
                        String::new()
                    } else {
                        format!(" | 特有：{spec}")
                    }
                ));
            }
        }
    }
    if roster_lines.is_empty() {
        return "\n\n【候选行动】本轮已开启检定，但【角色属性清单】尚为空；本轮 4 条行动的 dice_command 暂填「无」。".to_owned();
    }
    format!(
        "\n\n【候选行动】本轮已开启 COC 检定！检定建议表/选项表的 4 条行动中，至少 2 条必须给出带属性与难度的检定命令（格式：`检定 属性` 表示普通难度，`检定 属性 难度=困难`、`检定 属性 难度=极难`；判非主角时写 `检定 角色名 属性 难度=困难`），属性名必须严格取自下方【角色属性清单】；其余无需检定的行动填「无」。\n【角色属性清单】\n{}",
        roster_lines.join("\n")
    )
}

#[allow(clippy::too_many_arguments)]
fn fill_prompt(
    guidance: &str,
    sheets: &[Sheet],
    data: &TableData,
    prev_context: Option<&str>,
    story: &str,
    recap: &[&Sheet],
    span: Option<&str>,
    refill_guidance: Option<&str>,
    dice_enabled: bool,
) -> String {
    let recap_note = if recap.is_empty() {
        String::new()
    } else {
        let names = recap
            .iter()
            .map(|sheet| sheet.name.as_str())
            .collect::<Vec<_>>()
            .join("、");
        format!(
            "\n\n【定期更新的表】{names}：这一轮攒够了层数，要按它们各自的规则把【这一段剧情】写进去（纪要类的表追加一行，概括起因经过结果、关系和状态变化、未决的伏笔）；其余表照常只依据新正文。"
        )
    };
    let span_block = if recap.is_empty() {
        String::new()
    } else {
        match span {
            Some(text) if !text.trim().is_empty() => {
                format!(
                    "\n\n【这一段剧情（定期更新的表依据它写）】\n{}",
                    text.trim()
                )
            }
            _ => String::new(),
        }
    };
    let refill_scope = if sheets.len() == 1 {
        "只重写这一张表；其他表保持原样，不要生成修改它们的 SQL。"
    } else {
        "请逐一核对并完整填写本请求列出的全部表格，不要漏掉空表。"
    };
    let refill_note = match refill_guidance {
        Some(text) if !text.trim().is_empty() => {
            format!("\n\n【本次重填要求】\n{}\n{refill_scope}", text.trim())
        }
        Some(_) => format!("\n\n【本次重填】{refill_scope}"),
        None => String::new(),
    };
    let guidance_block = if guidance.trim().is_empty() {
        String::new()
    } else {
        format!("\n\n【本卡的填表要求】\n{}", guidance.trim())
    };
    let prev_block = match prev_context {
        Some(text) if !text.trim().is_empty() => {
            format!("\n\n【上文衔接（供核对本轮变化）】\n{}", text.trim())
        }
        _ => String::new(),
    };
    let option_check_block = build_option_check_block(sheets, data, dice_enabled);
    format!(
        "{}{}\n\n【表格规则】\n{}{}{}\n\n【当前表格】\n{}{}\n\n【新正文】\n{}{}{}\n\n只输出 SQL（INSERT / UPDATE / DELETE / INSERT OR REPLACE），每条以分号结尾，放在 <tableEdit></tableEdit> 里；没有需要改的就输出空的 <tableEdit></tableEdit>。",
        gorp_core::writing::UPDATE,
        guidance_block,
        gorp_core::sheets::rules(sheets),
        option_check_block,
        recap_note,
        gorp_core::sheets::for_update(sheets, data),
        prev_block,
        story,
        span_block,
        refill_note
    )
}

pub(crate) fn writing_catalog(store: &gorp_core::Store) -> Vec<gorp_core::writing::Skill> {
    let raw = store
        .setting("writing_skills")
        .ok()
        .flatten()
        .unwrap_or_default();
    let custom = serde_json::from_str::<Vec<gorp_core::writing::Skill>>(&raw).unwrap_or_default();
    gorp_core::writing::catalog(&custom)
}

pub(crate) fn skills_from_settings(store: &gorp_core::Store) -> Vec<gorp_core::writing::Skill> {
    let enabled = store
        .setting("writing_skills_enabled")
        .ok()
        .flatten()
        .and_then(|value| serde_json::from_str::<Vec<String>>(&value).ok())
        .unwrap_or_else(|| vec!["文风·克制".into(), "收尾留钩".into()]);
    writing_catalog(store)
        .into_iter()
        .filter(|skill| enabled.iter().any(|name| name == &skill.name))
        .collect()
}

pub(crate) fn skills_for_stage(
    store: &gorp_core::Store,
    stage: &str,
) -> Vec<gorp_core::writing::Skill> {
    gorp_core::writing::for_stage(&skills_from_settings(store), stage)
}

/// 按卡级 `stage_skills` 覆盖取指定阶段启用的写作 Skill；未覆盖时回退全局同阶段启用列表。
pub(crate) fn skills_for_card_stage(
    store: &gorp_core::Store,
    settings: &CardSettings,
    stage: &str,
) -> Vec<gorp_core::writing::Skill> {
    if let Some(selected) = settings.stage_skills(stage) {
        return writing_catalog(store)
            .into_iter()
            .filter(|skill| selected.iter().any(|name| name == &skill.name))
            .collect();
    }
    skills_for_stage(store, stage)
}

#[tauri::command]
pub fn list_writing_skills(state: State<'_, AppState>) -> Result<Value, String> {
    let raw = state
        .store
        .setting("writing_skills")
        .ok()
        .flatten()
        .unwrap_or_default();
    let custom = serde_json::from_str::<Vec<gorp_core::writing::Skill>>(&raw).unwrap_or_default();
    let enabled = state
        .store
        .setting("writing_skills_enabled")
        .ok()
        .flatten()
        .and_then(|value| serde_json::from_str::<Vec<String>>(&value).ok())
        .unwrap_or_else(|| vec!["文风·克制".into(), "收尾留钩".into()]);
    let catalog = gorp_core::writing::catalog(&custom);
    Ok(json!({
        "catalog": catalog,
        "enabled": enabled,
    }))
}

#[tauri::command]
pub fn save_writing_skills(
    custom: Vec<gorp_core::writing::Skill>,
    enabled: Vec<String>,
    state: State<'_, AppState>,
) -> Result<(), String> {
    state
        .store
        .set_setting(
            "writing_skills",
            Some(&serde_json::to_string(&custom).map_err(text)?),
        )
        .map_err(text)?;
    state
        .store
        .set_setting(
            "writing_skills_enabled",
            Some(&serde_json::to_string(&enabled).map_err(text)?),
        )
        .map_err(text)
}

pub(crate) async fn distill_writing_skill_with_config(
    config: &ModelConfig,
    sample: &str,
    request: Option<&str>,
    stage: &str,
) -> Result<gorp_core::writing::Skill, String> {
    if sample.trim().is_empty() {
        return Err("样文不能为空".into());
    }
    let prompt = gorp_core::writing::distill_prompt(sample, request);
    let reply = stream_model(config, &prompt, CancellationToken::new(), |_| {})
        .await
        .map_err(text)?;
    gorp_core::writing::parse_distilled_skill(&reply, stage).map_err(text)
}

#[tauri::command]
pub async fn distill_writing_skill(
    sample: String,
    request: Option<String>,
    stage: Option<String>,
    profile_id: String,
    state: State<'_, AppState>,
) -> Result<gorp_core::writing::Skill, String> {
    let settings = CardSettings::default();
    let stage_profile = resolve_profile(&state.store, &profile_id, "write", &settings)?;
    let config = model_config(&state.store, &stage_profile.id, 0.3, 8192)?;
    distill_writing_skill_with_config(
        &config,
        &sample,
        request.as_deref(),
        stage.as_deref().unwrap_or("write"),
    )
    .await
}

#[tauri::command]
pub fn story_get(chat_id: String, state: State<'_, AppState>) -> Result<StoryState, String> {
    Ok(story_state(&state.store, &chat_id))
}

#[tauri::command]
pub fn story_save(
    chat_id: String,
    story: StoryState,
    state: State<'_, AppState>,
) -> Result<StoryState, String> {
    state
        .store
        .doc_put(
            STORY_KIND,
            &chat_id,
            &chat_id,
            &serde_json::to_string(&story).map_err(text)?,
        )
        .map_err(text)?;
    Ok(story)
}

#[tauri::command]
pub async fn plan_turn(
    chat_id: String,
    profile_id: String,
    input: String,
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<String, String> {
    let chat = state
        .store
        .get_chat(&chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let settings = state.store.card_settings(&chat.card_id).unwrap_or_default();
    let plan = plan_turn_inner(&state, &app, &chat_id, &profile_id, &input, &settings).await?;
    // 回前端的构思文本不带 <recall> 块；召回核对在 generate 链路里做。
    Ok(recall_strip(&plan))
}

/// 构思阶段工具循环：与正文共用同一套工具与派发器，但持独立预算实例
/// [`ToolBudget::plan()`]（本地查资料 20 次；联网 / 骰子 / 插件另计），
/// 与正文 [`ToolBudget::write()`] 的计数互不影响。
pub(crate) async fn run_plan_agent<D: ToolDispatcher>(
    config: &ModelConfig,
    messages: &[PromptMessage],
    tools: &[AgentTool],
    dispatcher: &D,
    chat_id: &str,
) -> Result<AgentOutcome, gorp_core::CoreError> {
    crate::agent::run(
        config,
        messages,
        tools,
        ToolBudget::plan(),
        CancellationToken::new(),
        dispatcher,
        chat_id,
        |_| {},
    )
    .await
}

pub(crate) async fn plan_turn_inner(
    state: &AppState,
    app: &AppHandle,
    chat_id: &str,
    profile_id: &str,
    input: &str,
    settings: &CardSettings,
) -> Result<String, String> {
    let chat = state
        .store
        .get_chat(chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let raw_card = state.store.read_card(&chat.card_id).map_err(text)?;
    let card = crate::workbench::apply_profile_to_card(&state.store, &chat.card_id, raw_card);
    let profile = workbench::load_profile(&state.store, &chat.card_id)?;
    let story = story_state(&state.store, chat_id);
    let threads = load_threads(&state.store, chat_id)?;
    let history = state.store.all_messages(chat_id).map_err(text)?;
    let transcript = transcript(&history, settings.window() as usize);
    // 构思工具与正文同一套；预算实例独立（见 run_plan_agent）。
    let (memory, stat, user_name) =
        agent_dispatch_context(&state.store, &card, &chat.card_id, chat_id, &history)?;
    let tools = build_agent_tools(
        &state.store,
        state,
        Some(&card),
        Some(&chat.card_id),
        stat.as_ref(),
        &history,
        true,
    );
    let plan_guidance = profile.guidance.plan;
    let mut story_parts = Vec::new();
    if let Some(prompt) = story.prompt() {
        story_parts.push(prompt);
    }
    if let Some(script_note) = script_prompt_note(&state.store, settings, &memory) {
        story_parts.push(script_note);
    }
    if let Some(note) = threads.note() {
        story_parts.push(note);
    }
    let story_prompt = story_parts.join("\n\n");
    let plan_skills = skills_for_card_stage(&state.store, settings, "plan");
    let mut system = gorp_core::writing::PLAN.to_owned();
    if !plan_guidance.trim().is_empty() {
        system.push_str("\n\n【本卡的构思要求】\n");
        system.push_str(plan_guidance.trim());
    }
    if let Some(skills_note) = gorp_core::writing::prompt(&plan_skills, false) {
        system.push_str("\n\n");
        system.push_str(&skills_note);
    }
    let user = format!(
        "{}\n\n{}{}\n\n【最近的正文】\n{}\n\n【任务：构思下一段正文】\n玩家本轮输入：\n{}\n\n先从前情、表格和世界书里找出和本轮相关的内容，再规划本轮走向。不写正文。按格式输出：\n<plans>\n相关前情：\n- （人物、地点、物品、伏笔、未完成事件，各一行）\n本轮走向：\n- （3-6 条要点：发生什么、谁有什么反应、在哪里收住）\n注意：\n- （需要避免的重复、矛盾或越权）\n</plans>",
        card_context(&card),
        story_prompt,
        if story_prompt.is_empty() { "" } else { "\n" },
        transcript,
        input.trim()
    );
    // 有工具时补一句用法（对齐 Kotlin Stages.plan 的 tools 提示），没有就保持原提示词。
    let user = if tools.is_empty() {
        user
    } else {
        format!(
            "{user}\n\n上面没有的资料（世界书条目全文、变量、更早的剧情原文）可以调工具查，需要时也能联网核对设定；够用了就停。"
        )
    };
    let user = format!(
        "{}\n\n<recall>S0012（理由）, 名字（理由）</recall>\n\
         记忆召回：根据纪要索引与表格行，把本轮相关的纪要编码（如 S0012）或人物/地点/物品名（可写别名）用逗号分隔写入 <recall>，每项括号内附一句理由；确实无关则输出空的 <recall></recall>，不要编造。",
        user
    );
    let stage_profile = resolve_profile(&state.store, profile_id, "plan", settings)?;
    let config = model_config(&state.store, &stage_profile.id, 0.4, 8192)?;
    let messages = vec![PromptMessage::system(system), PromptMessage::user(user)];
    let dispatcher = AgentDispatcher::new(
        app.clone(),
        state,
        chat_id.to_owned(),
        stage_profile.id.clone(),
        &card,
        memory,
        stat,
        history,
        user_name,
    );
    let outcome = run_plan_agent(&config, &messages, &tools, &dispatcher, chat_id)
        .await
        .map_err(text)?;
    let reply = outcome.text;
    if reply.trim().is_empty() {
        return Err("模型没有返回正文".into());
    }
    // 构思正文与召回块一起返回；commands.rs 再把 <recall> 剥出核对表行。
    let plan_body = plan_text(&reply);
    let recall_raw = recall_tag(&reply);
    let combined = match (plan_body, recall_raw) {
        (Some(body), Some(raw)) => format!("{body}\n<recall>{raw}</recall>"),
        (Some(body), None) => body,
        (None, Some(raw)) => format!("<recall>{raw}</recall>"),
        (None, None) => reply.trim().to_owned(),
    };
    Ok(combined)
}

fn plan_text(reply: &str) -> Option<String> {
    for (open, close) in [("<plans>", "</plans>"), ("<plan>", "</plan>")] {
        if let Some(start) = reply.find(open) {
            let body = &reply[start + open.len()..];
            let end = body.find(close).unwrap_or(body.len());
            let text = body[..end].trim();
            if !text.is_empty() {
                return Some(text.to_owned());
            }
        }
    }
    let text = reply.trim();
    (!text.is_empty()).then(|| text.to_owned())
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReviewRecord {
    pub message_id: i64,
    pub chat_id: String,
    pub original: String,
    pub revised: String,
    pub score: Option<i64>,
    pub issues: Vec<String>,
    pub fixes: Vec<Fix>,
    pub applied: usize,
    pub at: i64,
    pub model: String,
}

#[tauri::command]
pub fn get_review(
    chat_id: String,
    message_id: i64,
    state: State<'_, AppState>,
) -> Result<Option<ReviewRecord>, String> {
    let id = format!("{chat_id}:{message_id}");
    let raw = state.store.doc_get(REVIEW_KIND, &id).map_err(text)?;
    Ok(raw
        .as_deref()
        .and_then(|text| serde_json::from_str::<ReviewRecord>(text).ok()))
}

#[tauri::command]
pub async fn review_message(
    chat_id: String,
    message_id: i64,
    profile_id: String,
    apply_edits: bool,
    state: State<'_, AppState>,
) -> Result<ReviewRecord, String> {
    let chat = state
        .store
        .get_chat(&chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let card = state.store.read_card(&chat.card_id).map_err(text)?;
    let profile = workbench::load_profile(&state.store, &chat.card_id)?;
    let messages = state.store.all_messages(&chat_id).map_err(text)?;
    let message = messages
        .iter()
        .find(|message| message.id == message_id)
        .ok_or_else(|| "楼层不存在".to_owned())?;
    if message.role == "user" {
        return Err("只评审角色回复".into());
    }
    let previous = messages
        .iter()
        .filter(|item| item.seq < message.seq && item.role != "opening")
        .rev()
        .take(4)
        .map(|item| item.content.clone())
        .collect::<Vec<_>>()
        .into_iter()
        .rev()
        .collect::<Vec<_>>()
        .join("\n\n");
    let config = model_config(&state.store, &profile_id, 0.2, 8192)?;
    let settings = state.store.card_settings(&chat.card_id).unwrap_or_default();
    let review_skills = skills_for_card_stage(&state.store, &settings, "review");
    let prompt_text = review::task(
        &card_context(&card),
        &previous,
        None,
        Some(&profile.guidance.write),
        &message.content,
        &review_skills,
    );
    let request = vec![
        PromptMessage::system(review::SYSTEM),
        PromptMessage::user(prompt_text),
    ];
    let reply = stream_model(&config, &request, CancellationToken::new(), |_| {})
        .await
        .map_err(text)?;
    let verdict = review::parse(&reply).map_err(text)?;
    let (revised, applied) = review::apply(&message.content, &verdict.fixes);
    if apply_edits && applied > 0 {
        state
            .store
            .update_message(message_id, Some(&revised), None)
            .map_err(text)?;
    }
    let record = ReviewRecord {
        message_id,
        chat_id: chat_id.clone(),
        original: message.content.clone(),
        revised: revised.clone(),
        score: verdict.score,
        issues: verdict.issues.clone(),
        fixes: verdict.fixes.clone(),
        applied,
        at: chrono::Utc::now().timestamp_millis(),
        model: config.model,
    };
    let id = format!("{chat_id}:{message_id}");
    state
        .store
        .doc_put(
            REVIEW_KIND,
            &id,
            &format!("#{}", message.seq),
            &serde_json::to_string(&record).map_err(text)?,
        )
        .map_err(text)?;
    Ok(record)
}

#[tauri::command]
pub fn restore_review(
    chat_id: String,
    message_id: i64,
    state: State<'_, AppState>,
) -> Result<Message, String> {
    let id = format!("{chat_id}:{message_id}");
    let record = get_review(chat_id.clone(), message_id, state.clone())?
        .ok_or_else(|| "没有评审记录".to_owned())?;
    let message = state
        .store
        .update_message(message_id, Some(&record.original), None)
        .map_err(text)?;
    let _ = state.store.doc_delete(REVIEW_KIND, &id);
    Ok(message)
}

#[allow(clippy::too_many_arguments)]
pub(crate) async fn fill_sheet_sql_with_config(
    store: &gorp_core::Store,
    card_id: &str,
    config: &ModelConfig,
    sheets: &[Sheet],
    data: &TableData,
    target: &Message,
    messages: &[Message],
    settings: &CardSettings,
    refill_guidance: Option<&str>,
) -> Result<(String, gorp_core::sheets::Applied, Usage), String> {
    let profile = workbench::load_profile(store, card_id)?;
    let floor_every = crate::commands::fill_every(store);
    let recap = recap_sheets(sheets, settings, settings.summary_every(), floor_every);
    let target_index = messages.iter().position(|message| message.id == target.id);
    // 对齐 ChatEngine.kt:1202：只有存在定期表时才计算剧情跨度。
    let span = if recap.is_empty() {
        None
    } else {
        target_index.and_then(|index| recap_span(messages, index, settings.window()))
    };
    let prev_context = target_index.and_then(|index| prev_turn_context(messages, index));
    let mut request = fill_prompt(
        &profile.guidance.update,
        sheets,
        data,
        prev_context.as_deref(),
        &target.content,
        &recap,
        span.as_deref(),
        refill_guidance,
        settings.checks.unwrap_or(true),
    );
    let update_skills = skills_for_card_stage(store, settings, "update");
    if let Some(skills_note) = gorp_core::writing::prompt(&update_skills, false) {
        request.push_str("\n\n");
        request.push_str(&skills_note);
    }
    let request = vec![PromptMessage::user(request)];
    let reply = stream_model(config, &request, CancellationToken::new(), |_| {})
        .await
        .map_err(text)?;
    let sql = gorp_core::sheets::extract_sql(&reply).unwrap_or_default();
    let applied = gorp_core::sheets::apply_sql(sheets, data, &sql);
    Ok((sql, applied, Usage::default()))
}

#[allow(clippy::too_many_arguments)]
async fn fill_sheet_sql(
    state: &AppState,
    card_id: &str,
    profile_id: &str,
    sheets: &[Sheet],
    data: &TableData,
    target: &Message,
    messages: &[Message],
    settings: &CardSettings,
    refill_guidance: Option<&str>,
) -> Result<(String, gorp_core::sheets::Applied, Usage), String> {
    let stage_profile = resolve_profile(&state.store, profile_id, "update", settings)?;
    let config = model_config(&state.store, &stage_profile.id, 0.1, 8192)?;
    fill_sheet_sql_with_config(
        &state.store,
        card_id,
        &config,
        sheets,
        data,
        target,
        messages,
        settings,
        refill_guidance,
    )
    .await
}

#[tauri::command]
pub async fn update_tables(
    chat_id: String,
    profile_id: String,
    message_id: Option<i64>,
    state: State<'_, AppState>,
) -> Result<Value, String> {
    let chat = state
        .store
        .get_chat(&chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let settings = state.store.card_settings(&chat.card_id).unwrap_or_default();
    let (payload, _usage) =
        update_tables_inner(&state, &chat_id, &profile_id, message_id, None, &settings).await?;
    Ok(payload)
}

/// 填表执行核心：使用已解析好的 `config` 和 `sheets` 执行单次填表（含到期定期表 recap）并落库。
pub(crate) async fn update_tables_with_config(
    store: &gorp_core::Store,
    chat_id: &str,
    card_id: &str,
    config: &ModelConfig,
    message_id: Option<i64>,
    sheets: &[Sheet],
    settings: &CardSettings,
) -> Result<(Value, Usage), String> {
    if sheets.is_empty() {
        return Err("这张卡没有可用记录表。原版在未导入模板时不会自动填表。".into());
    }
    let messages = store.all_messages(chat_id).map_err(text)?;
    let target = message_id
        .and_then(|id| messages.iter().find(|message| message.id == id))
        .or_else(|| {
            messages
                .iter()
                .rev()
                .find(|message| message.role == "assistant")
        })
        .ok_or_else(|| "还没有可填表的正文".to_owned())?;
    let memory = features::load_memory(store, chat_id)?;
    let data = memory.latest_tables();
    let (mut sql, mut applied, usage) = fill_sheet_sql_with_config(
        store, card_id, config, sheets, &data, target, &messages, settings, None,
    )
    .await?;
    if !applied.failures.is_empty() {
        let repair_hint = format!(
            "上一次填表 SQL 执行失败，请修正后重新输出完整合法 SQL（只输出 SQL）。\n失败详情：\n{}\n修正要点：若报 UNIQUE constraint failed，把重复 INSERT 改为 UPDATE 既有行；若报 CHECK constraint failed，严格对齐字段字数与时间格式约束。",
            applied.failures.join("\n")
        );
        if let Ok((retry_sql, retry_applied, _)) = fill_sheet_sql_with_config(
            store,
            card_id,
            config,
            sheets,
            &data,
            target,
            &messages,
            settings,
            Some(&repair_hint),
        )
        .await
        {
            sql = retry_sql;
            applied = retry_applied;
        }
    }
    if !applied.failures.is_empty() {
        return Ok((
            json!({
                "changed": 0,
                "failures": applied.failures,
                "sql": sql,
            }),
            usage,
        ));
    }
    let mut memory = memory;
    let filled: Vec<String> = sheets.iter().map(|sheet| sheet.name.clone()).collect();
    memory.put_tables_with_filled(target.id, applied.data.clone(), filled);
    features::save_memory(store, chat_id, &memory)?;
    Ok((
        json!({
            "changed": applied.changed,
            "failures": [],
            "sql": sql,
            "data": applied.data,
        }),
        usage,
    ))
}

/// 填表内部函数：`sheets_filter` 为 Some 时只填指定表（到期判定后调用），None 填全部启用表。
/// 返回前端 payload 与本轮 usage（旧流路径拿不到真实 usage 时返回全 0）。
pub(crate) async fn update_tables_inner(
    state: &AppState,
    chat_id: &str,
    profile_id: &str,
    message_id: Option<i64>,
    sheets_filter: Option<&[Sheet]>,
    settings: &CardSettings,
) -> Result<(Value, Usage), String> {
    let chat = state
        .store
        .get_chat(chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let sheets: Vec<Sheet> = match sheets_filter {
        Some(filter) => filter.to_vec(),
        None => features::resolve_card_sheets(&state.store, &chat.card_id)?,
    };
    if sheets.is_empty() {
        return Err("这张卡没有可用记录表。原版在未导入模板时不会自动填表。".into());
    }
    let stage_profile = resolve_profile(&state.store, profile_id, "update", settings)?;
    let config = model_config(&state.store, &stage_profile.id, 0.1, 8192)?;
    update_tables_with_config(
        &state.store,
        chat_id,
        &chat.card_id,
        &config,
        message_id,
        &sheets,
        settings,
    )
    .await
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SheetRefillResult {
    pub sheet: String,
    pub message_id: i64,
    pub changed: usize,
    pub failures: Vec<String>,
    pub sql: String,
    pub before: Vec<gorp_core::sheets::Row>,
    pub after: Vec<gorp_core::sheets::Row>,
    /// 重填后的整份表数据；失败时是未改动的上一份成功结果。
    pub data: TableData,
}

fn commit_sheet_refill(
    store: &gorp_core::Store,
    chat_id: &str,
    at: i64,
    sheet: &Sheet,
    applied: &gorp_core::sheets::Applied,
    sql: String,
) -> Result<SheetRefillResult, String> {
    let table = sheet.schema().map_err(text)?.table;
    let mut memory = features::load_memory(store, chat_id)?;
    let before_data = memory.latest_tables();
    let before = before_data.get(&table).cloned().unwrap_or_default();
    let payload = |changed,
                   failures,
                   before: Vec<gorp_core::sheets::Row>,
                   after: Vec<gorp_core::sheets::Row>,
                   data: TableData| {
        SheetRefillResult {
            sheet: sheet.name.clone(),
            message_id: at,
            changed,
            failures,
            sql: sql.clone(),
            before,
            after,
            data,
        }
    };
    if !applied.failures.is_empty() {
        return Ok(payload(
            0,
            applied.failures.clone(),
            before.clone(),
            before,
            before_data,
        ));
    }
    if applied.changed == 0 {
        return Ok(payload(0, Vec::new(), before.clone(), before, before_data));
    }
    let after_data = memory.put_sheet_refill(at, &table, &applied.data, &sheet.name)?;
    features::save_memory(store, chat_id, &memory)?;
    let after = after_data.get(&table).cloned().unwrap_or_default();
    Ok(payload(
        applied.changed,
        Vec::new(),
        before,
        after,
        after_data,
    ))
}

/// 单表重填：读其他表的当前/此前数据作参考，只生成并写回被点的那一张表；
/// 模型、SQL 或写库失败时不落盘，数据库保留上一次成功结果，可直接重试。
#[tauri::command]
pub async fn refill_sheet(
    chat_id: String,
    sheet: String,
    profile_id: String,
    message_id: Option<i64>,
    guidance: Option<String>,
    state: State<'_, AppState>,
) -> Result<SheetRefillResult, String> {
    let chat = state
        .store
        .get_chat(&chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let settings = state.store.card_settings(&chat.card_id).unwrap_or_default();
    let target_sheet = features::resolve_card_sheets(&state.store, &chat.card_id)?
        .into_iter()
        .find(|item| item.name == sheet)
        .ok_or_else(|| format!("当前模板没有表「{sheet}」"))?;
    let messages = state.store.all_messages(&chat_id).map_err(text)?;
    let target = match message_id {
        Some(id) => messages
            .iter()
            .find(|message| message.id == id && message.role == "assistant")
            .ok_or_else(|| "只能重填角色回复的记录表".to_owned())?,
        None => messages
            .iter()
            .rev()
            .find(|message| message.role == "assistant")
            .ok_or_else(|| "还没有可重填的正文".to_owned())?,
    };
    let assistant_ids: Vec<i64> = messages
        .iter()
        .filter(|message| message.role == "assistant")
        .map(|message| message.id)
        .collect();
    let memory = features::load_memory(&state.store, &chat_id)?;
    let base = gorp_core::memory::sheet_refill_plan(&assistant_ids, target.id, &memory)?;
    let (sql, applied, _usage) = fill_sheet_sql(
        &state,
        &chat.card_id,
        &profile_id,
        std::slice::from_ref(&target_sheet),
        &base,
        target,
        &messages,
        &settings,
        guidance.as_deref(),
    )
    .await?;
    commit_sheet_refill(
        &state.store,
        &chat_id,
        target.id,
        &target_sheet,
        &applied,
        sql,
    )
}

#[tauri::command]
pub fn export_novel(
    chat_id: String,
    path: String,
    title: Option<String>,
    state: State<'_, AppState>,
) -> Result<usize, String> {
    let chat = state
        .store
        .get_chat(&chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let messages = state.store.all_messages(&chat_id).map_err(text)?;
    let user_name = state
        .store
        .setting("user_name")
        .ok()
        .flatten()
        .filter(|value| !value.trim().is_empty())
        .unwrap_or_else(|| "你".into());
    let title = title
        .filter(|value| !value.trim().is_empty())
        .unwrap_or(chat.title);
    let cover_png = state.store.card_cover(&chat.card_id).ok().flatten();
    let chronicle_titles: Vec<String> = crate::features::load_memory(&state.store, &chat_id)
        .ok()
        .map(|mem| {
            let tables = mem.latest_tables();
            tables
                .get("chronicle")
                .or_else(|| tables.get("session_chronicle"))
                .or_else(|| tables.get("纪要表"))
                .map(|rows| {
                    rows.iter()
                        .filter_map(|row| row.get("summary").or_else(|| row.get("概览")).cloned())
                        .filter(|s| !s.trim().is_empty())
                        .collect()
                })
                .unwrap_or_default()
        })
        .unwrap_or_default();
    let options = gorp_core::novel::ExportOptions {
        mode: gorp_core::novel::NovelMode::PureNovel,
        target_chapter_chars: 4500,
        chronicle_titles,
        cover_png: cover_png.as_deref(),
        author: Some(&user_name),
    };
    gorp_core::novel::write_epub_with_options(
        Path::new(&path),
        &title,
        &user_name,
        &messages,
        &options,
    )
    .map_err(|error| error.to_string())
}

#[tauri::command]
pub fn export_card(
    card_id: String,
    path: String,
    state: State<'_, AppState>,
) -> Result<(), String> {
    let card = state.store.read_card(&card_id).map_err(text)?;
    fs::write(path, serde_json::to_vec_pretty(&card.raw).map_err(text)?).map_err(text)
}

/// 按勾选分类导出选择性备份包。Key 只存系统凭据库，包内只含服务参数、不落明文。
#[tauri::command]
pub fn export_selected_bundle(
    selection: gorp_core::backup::ExportSelection,
    path: String,
    state: State<'_, AppState>,
) -> Result<gorp_core::backup::ExportReport, String> {
    let root = state.store.root().to_path_buf();
    let db_path = root.join("gorp.db");
    gorp_core::backup::export_selected(&root, &db_path, &selection, Path::new(&path))
        .map_err(|error| error.to_string())
}

fn optional_stage_config(
    store: &gorp_core::Store,
    fallback_id: &str,
    stage: &str,
    settings: &gorp_core::cardsetup::CardSettings,
    temperature: f64,
    max_tokens: i64,
) -> Option<ModelConfig> {
    let profile = resolve_profile(store, fallback_id, stage, settings).ok()?;
    model_config(store, &profile.id, temperature, max_tokens).ok()
}

pub(crate) async fn edit_message_and_recompute_with_configs(
    store: &gorp_core::Store,
    chat_id: &str,
    message_id: i64,
    content: &str,
    mvu_config: Option<&ModelConfig>,
    update_config: Option<&ModelConfig>,
) -> Result<Message, String> {
    if content.trim().is_empty() {
        return Err("楼层正文不能为空".into());
    }
    let chat = store
        .get_chat(chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let card = store.read_card(&chat.card_id).map_err(text)?;
    let settings = store.card_settings(&chat.card_id).unwrap_or_default();
    let messages = store.all_messages(chat_id).map_err(text)?;
    let mut memory = crate::features::load_memory(store, chat_id)?;

    let alive_ids: Vec<i64> = messages.iter().map(|message| message.id).collect();
    let plan = gorp_core::memory::edit_recompute_plan(&alive_ids, message_id, &memory);
    if !plan.allowed {
        return Err(plan.reason.unwrap_or_else(|| "无法重算状态".into()));
    }
    if messages
        .last()
        .is_none_or(|message| message.id != message_id || message.role != "assistant")
    {
        return Err("只能对角色回复重算状态".into());
    }

    memory.clear_at(message_id);
    crate::features::save_memory(store, chat_id, &memory)?;

    let prior = &messages[..messages.len() - 1];
    let base_variables = prior.iter().rev().find_map(|message| {
        message
            .variables
            .as_deref()
            .and_then(|raw| serde_json::from_str::<Value>(raw).ok())
    });
    let base_stat = base_variables
        .as_ref()
        .and_then(|value| value.get(gorp_core::mvu::STAT).cloned())
        .or_else(|| gorp_core::mvu::initial(card.book.as_ref(), &card.first_mes));

    let inline_ops = gorp_core::mvu::inline_operations(content);
    let extracted_sql = gorp_core::sheets::extract_sql(content);
    let stripped = gorp_core::sheets::strip_table_edits(&gorp_core::mvu::strip(content));
    let clean_content = if stripped.trim().is_empty() {
        content.trim().to_owned()
    } else {
        stripped
    };

    let mvu_enabled = store.setting("mvu_enabled").map_err(text)?.as_deref() != Some("false");
    let encoded_variables = if mvu_enabled {
        if let Some(stat) = base_stat {
            let next_stat = if let Some(ops) = inline_ops {
                let applied = gorp_core::mvu::apply(&stat, &ops);
                if !applied.failures.is_empty() {
                    return Err(format!("MVU 拒绝：{}", applied.failures.join("；")));
                }
                applied.stat
            } else {
                let rules = gorp_core::mvu::rules(card.book.as_ref());
                if !rules.is_empty() {
                    if let Some(config) = mvu_config {
                        let prompt = gorp_core::mvu::request(&rules, &stat, &clean_content, None);
                        let mut computed = None;
                        for attempt in 0..2 {
                            let req = if attempt == 0 {
                                prompt.clone()
                            } else {
                                let mut retry_prompt = prompt.clone();
                                retry_prompt.push(PromptMessage::user(
                                    "上一次返回的 JSONPatch 格式不合法，请只输出合法的 JSONPatch 数组（无变化输出 []）。",
                                ));
                                retry_prompt
                            };
                            if let Ok(answer) =
                                stream_model(config, &req, CancellationToken::new(), |_| {}).await
                            {
                                if let Ok(ops) = gorp_core::mvu::parse_reply(&answer) {
                                    let applied = gorp_core::mvu::apply(&stat, &ops);
                                    if applied.failures.is_empty() {
                                        computed = Some(applied.stat);
                                        break;
                                    }
                                }
                            }
                        }
                        computed.unwrap_or(stat)
                    } else {
                        stat
                    }
                } else {
                    stat
                }
            };
            let mut root = base_variables
                .as_ref()
                .and_then(Value::as_object)
                .cloned()
                .unwrap_or_default();
            root.insert(gorp_core::mvu::STAT.into(), next_stat);
            Some(serde_json::to_string(&Value::Object(root)).map_err(text)?)
        } else {
            None
        }
    } else {
        None
    };

    let updated = store
        .update_message(
            message_id,
            Some(&clean_content),
            encoded_variables.as_deref().map(Some),
        )
        .map_err(text)?;

    if crate::features::table_enabled(store)? {
        let sheets = crate::features::resolve_card_sheets(store, &chat.card_id)?;
        if !sheets.is_empty() {
            if let Some(sql) = extracted_sql {
                let applied = gorp_core::sheets::apply_sql(&sheets, &plan.table_base, &sql);
                if !applied.failures.is_empty() {
                    return Err(format!("记录表拒绝：{}", applied.failures.join("；")));
                }
                if applied.changed > 0 {
                    let filled = crate::features::changed_sheet_names(
                        &sheets,
                        &plan.table_base,
                        &applied.data,
                    );
                    memory.put_tables_with_filled(message_id, applied.data, filled);
                    crate::features::save_memory(store, chat_id, &memory)?;
                }
            } else {
                let updated_messages = store.all_messages(chat_id).map_err(text)?;
                let due = crate::commands::due_sheets_for_turn_with_memory(
                    store,
                    &chat.card_id,
                    updated.seq.max(0),
                    &settings,
                    &memory,
                    &updated_messages,
                )?;
                if !due.is_empty() {
                    if let Some(config) = update_config {
                        let mut last_err = String::new();
                        let mut applied_data = None;
                        for attempt in 0..2 {
                            let hint = if attempt == 0 {
                                None
                            } else {
                                Some("上一次生成的 SQL 有语法或约束错误，请严格按 DDL 列名输出合法 SQLite 语句，放到 <tableEdit></tableEdit> 中。")
                            };
                            match fill_sheet_sql_with_config(
                                store,
                                &chat.card_id,
                                config,
                                &due,
                                &plan.table_base,
                                &updated,
                                &updated_messages,
                                &settings,
                                hint,
                            )
                            .await
                            {
                                Ok((sql, applied, _usage)) if applied.failures.is_empty() => {
                                    let _ = sql;
                                    applied_data = Some(applied.data);
                                    break;
                                }
                                Ok((sql, applied, _usage)) => {
                                    last_err = format!(
                                        "填表失败（{sql}）：{}",
                                        applied.failures.join("；")
                                    );
                                }
                                Err(err) => {
                                    last_err = err;
                                }
                            }
                        }
                        let data = applied_data.ok_or_else(|| {
                            if last_err.is_empty() {
                                "填表重算失败".to_owned()
                            } else {
                                last_err
                            }
                        })?;
                        let due_names: Vec<String> =
                            due.iter().map(|sheet| sheet.name.clone()).collect();
                        memory.put_tables_with_filled(message_id, data, due_names);
                        crate::features::save_memory(store, chat_id, &memory)?;
                    }
                }
            }
        }
    }

    Ok(updated)
}

#[tauri::command]
pub async fn edit_message_and_recompute(
    chat_id: String,
    message_id: i64,
    content: String,
    profile_id: String,
    state: State<'_, AppState>,
) -> Result<Message, String> {
    let chat = state
        .store
        .get_chat(&chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let settings = state.store.card_settings(&chat.card_id).unwrap_or_default();
    let mvu_config =
        optional_stage_config(&state.store, &profile_id, "write", &settings, 0.1, 8192);
    let update_config =
        optional_stage_config(&state.store, &profile_id, "update", &settings, 0.1, 8192);
    edit_message_and_recompute_with_configs(
        &state.store,
        &chat_id,
        message_id,
        &content,
        mvu_config.as_ref(),
        update_config.as_ref(),
    )
    .await
}

#[tauri::command]
pub fn update_message_content(
    message_id: i64,
    content: String,
    state: State<'_, AppState>,
) -> Result<Message, String> {
    if content.trim().is_empty() {
        return Err("楼层正文不能为空".into());
    }
    state
        .store
        .update_message(message_id, Some(&content), None)
        .map_err(text)
}

const MAX_ROLLBACK_SNAPSHOTS: usize = 3;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct RollbackSnapshot {
    pub id: String,
    pub chat_id: String,
    pub created_at: i64,
    pub keep_through_seq: i32,
    pub before_message_count: usize,
    pub after_message_count: usize,
    pub preview: String,
    pub messages: Vec<Message>,
    pub memory: gorp_core::memory::ChatMemory,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RollbackSnapshotSummary {
    pub id: String,
    pub chat_id: String,
    pub created_at: i64,
    pub keep_through_seq: i32,
    pub before_message_count: usize,
    pub after_message_count: usize,
    pub preview: String,
}

fn rollback_snapshots_key(chat_id: &str) -> String {
    format!("rollback_snapshots:{chat_id}")
}

fn load_rollback_snapshots(
    store: &gorp_core::Store,
    chat_id: &str,
) -> Result<Vec<RollbackSnapshot>, String> {
    let raw = store
        .setting(&rollback_snapshots_key(chat_id))
        .map_err(text)?;
    let Some(raw) = raw.filter(|s| !s.trim().is_empty()) else {
        return Ok(Vec::new());
    };
    Ok(serde_json::from_str(&raw).unwrap_or_default())
}

fn save_rollback_snapshots(
    store: &gorp_core::Store,
    chat_id: &str,
    snapshots: &[RollbackSnapshot],
) -> Result<(), String> {
    let json = serde_json::to_string(snapshots).map_err(text)?;
    store
        .set_setting(&rollback_snapshots_key(chat_id), Some(&json))
        .map_err(text)
}

pub(crate) fn delete_after_inner(
    store: &gorp_core::Store,
    chat_id: &str,
    keep_through_seq: i32,
) -> Result<usize, String> {
    let before_messages = store.all_messages(chat_id).map_err(text)?;
    let before_memory = crate::features::load_memory(store, chat_id)?;
    let will_delete = before_messages
        .iter()
        .filter(|m| m.seq > keep_through_seq)
        .count();
    if will_delete > 0 {
        let preview: String = before_messages
            .iter()
            .rev()
            .find(|m| m.seq > keep_through_seq && !m.content.trim().is_empty())
            .map(|m| {
                m.content
                    .trim()
                    .replace('\n', " ")
                    .chars()
                    .take(60)
                    .collect()
            })
            .unwrap_or_default();
        let mut snapshots = load_rollback_snapshots(store, chat_id)?;
        snapshots.insert(
            0,
            RollbackSnapshot {
                id: uuid::Uuid::new_v4().to_string(),
                chat_id: chat_id.to_owned(),
                created_at: std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .map(|d| d.as_millis() as i64)
                    .unwrap_or(0),
                keep_through_seq,
                before_message_count: before_messages.len(),
                after_message_count: before_messages.len().saturating_sub(will_delete),
                preview,
                messages: before_messages,
                memory: before_memory,
            },
        );
        snapshots.truncate(MAX_ROLLBACK_SNAPSHOTS);
        save_rollback_snapshots(store, chat_id, &snapshots)?;
    }
    let deleted = store
        .delete_messages_after(chat_id, keep_through_seq)
        .map_err(text)?;
    crate::commands::rewind_threads(store, chat_id, keep_through_seq)?;
    // 同步持久化按存活楼层裁剪后的记忆/表格快照/选项/剧本游标，避免孤立快照残留磁盘。
    let pruned = crate::features::load_memory(store, chat_id)?;
    crate::features::save_memory(store, chat_id, &pruned)?;
    Ok(deleted)
}

pub(crate) fn list_rollback_snapshots_inner(
    store: &gorp_core::Store,
    chat_id: &str,
) -> Result<Vec<RollbackSnapshotSummary>, String> {
    let snapshots = load_rollback_snapshots(store, chat_id)?;
    Ok(snapshots
        .into_iter()
        .map(|s| RollbackSnapshotSummary {
            id: s.id,
            chat_id: s.chat_id,
            created_at: s.created_at,
            keep_through_seq: s.keep_through_seq,
            before_message_count: s.before_message_count,
            after_message_count: s.after_message_count,
            preview: s.preview,
        })
        .collect())
}

pub(crate) fn restore_rollback_snapshot_inner(
    store: &gorp_core::Store,
    chat_id: &str,
    snapshot_id: &str,
) -> Result<usize, String> {
    let mut snapshots = load_rollback_snapshots(store, chat_id)?;
    let Some(pos) = snapshots.iter().position(|s| s.id == snapshot_id) else {
        return Err("找不到该回溯快照".into());
    };
    let snap = snapshots.remove(pos);
    let restored = store
        .replace_chat_messages(chat_id, &snap.messages)
        .map_err(text)?;
    crate::features::save_memory(store, chat_id, &snap.memory)?;
    save_rollback_snapshots(store, chat_id, &snapshots)?;
    Ok(restored)
}

#[tauri::command]
pub fn delete_after(
    chat_id: String,
    keep_through_seq: i32,
    state: State<'_, AppState>,
) -> Result<usize, String> {
    delete_after_inner(&state.store, &chat_id, keep_through_seq)
}

#[tauri::command]
pub fn list_rollback_snapshots(
    chat_id: String,
    state: State<'_, AppState>,
) -> Result<Vec<RollbackSnapshotSummary>, String> {
    list_rollback_snapshots_inner(&state.store, &chat_id)
}

#[tauri::command]
pub fn restore_rollback_snapshot(
    chat_id: String,
    snapshot_id: String,
    state: State<'_, AppState>,
) -> Result<usize, String> {
    restore_rollback_snapshot_inner(&state.store, &chat_id, &snapshot_id)
}

#[tauri::command]
pub fn dice_check(
    chat_id: String,
    expression: String,
    dc: i64,
    mode: String,
    state: State<'_, AppState>,
) -> Result<Value, String> {
    let span = state
        .logger
        .span(
            crate::logger::RuntimeLogger::new_trace_id("dice"),
            "dice",
            "dice.check",
        )
        .chat(&chat_id)
        .input(format!("expr={expression}, dc={dc}, mode={mode}"));
    // COC 1d100 口径，与正文检定 `check_outcome` 一致；掷骰固定 1d100，旧 `expression` 仅回显。
    let roll = gorp_core::dice::roll("1d100").map_err(text)?;
    let difficulty = normalize_difficulty(&mode);
    let outcome = gorp_core::dice::check_outcome("", roll.total, roll.modifier, dc, &difficulty)
        .map_err(text)?;
    let success = !matches!(
        outcome.tier,
        gorp_core::dice::Tier::Failure | gorp_core::dice::Tier::CriticalFailure
    );
    let total = outcome.roll + outcome.modifier;
    let margin = outcome.threshold - total;
    let id = uuid::Uuid::new_v4().to_string();
    let data = json!({
        "chatId": chat_id,
        "kind": "check",
        "expression": if expression.trim().is_empty() { "1d100".to_owned() } else { expression },
        "total": total,
        "rolls": roll.rolls,
        "kept": roll.kept,
        "modifier": outcome.modifier,
        "dc": outcome.target,
        "success": success,
        "margin": margin,
        "mode": mode,
        // 新增 COC 档位字段（旧前端忽略，不破坏 DiceCheck 类型）。
        "target": outcome.target,
        "threshold": outcome.threshold,
        "difficulty": difficulty,
        "tier": outcome.tier.label(),
        "grade": outcome.grade.map(|grade| grade.label()),
        "attribute": "",
        "text": outcome.text,
        "candidates": Vec::<Value>::new(),
        "at": chrono::Utc::now().timestamp_millis(),
    });
    state
        .store
        .doc_put("dice", &id, "1d100", &data.to_string())
        .map_err(text)?;
    span.finish_ok(outcome.text.clone(), Some(data.to_string()));
    Ok(data)
}

#[tauri::command]
pub fn dice_opposed(
    chat_id: String,
    left: String,
    right: String,
    dc: i64,
    mode: String,
    state: State<'_, AppState>,
) -> Result<Value, String> {
    let result = gorp_core::dice::opposed(&left, &right, dc, &mode).map_err(text)?;
    let id = uuid::Uuid::new_v4().to_string();
    let data = json!({
        "chatId": chat_id,
        "kind": "opposed",
        "left": result.left,
        "right": result.right,
        "winner": result.winner,
        "margin": result.margin,
        "at": chrono::Utc::now().timestamp_millis(),
    });
    state
        .store
        .doc_put(
            "dice",
            &id,
            &format!("{left} vs {right}"),
            &data.to_string(),
        )
        .map_err(text)?;
    Ok(data)
}

#[tauri::command]
pub fn dice_stats(
    chat_id: String,
    state: State<'_, AppState>,
) -> Result<Vec<gorp_core::dice::DiceStat>, String> {
    let logs = crate::commands::dice_log(chat_id, state)?;
    let values = logs
        .iter()
        .filter_map(|item| {
            Some((
                item.get("expression")?.as_str()?.to_owned(),
                item.get("total")?.as_i64()?,
            ))
        })
        .collect::<Vec<_>>();
    Ok(gorp_core::dice::stats(&values))
}

pub(crate) fn build_dice_world(
    store: &gorp_core::Store,
    chat_id: &str,
) -> Result<gorp_core::acu_dice::DiceWorld, String> {
    let chat = store
        .get_chat(chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let raw_card = store.read_card(&chat.card_id).map_err(text)?;
    let card = workbench::apply_profile_to_card(store, &chat.card_id, raw_card);
    let history = store.all_messages(chat_id).map_err(text)?;
    let stat = history
        .iter()
        .rev()
        .find_map(|message| {
            message
                .variables
                .as_deref()
                .and_then(|raw| serde_json::from_str::<Value>(raw).ok())
                .and_then(|value| value.get(gorp_core::mvu::STAT).cloned())
        })
        .or_else(|| gorp_core::mvu::initial(card.book.as_ref(), &card.first_mes));
    let (sheets, tables) = if features::table_enabled(store).unwrap_or(true) {
        let sheets = features::resolve_card_sheets(store, &chat.card_id)?;
        let memory = features::load_memory(store, chat_id)?;
        (sheets, memory.latest_tables())
    } else {
        (Vec::new(), TableData::new())
    };
    Ok(gorp_core::acu_dice::DiceWorld::of(
        &sheets,
        &tables,
        stat.as_ref(),
    ))
}

pub(crate) fn acu_dice_state_value(
    store: &gorp_core::Store,
    dice: &gorp_core::acu_dice::DiceService,
    chat_id: &str,
) -> Result<Value, String> {
    let world = build_dice_world(store, chat_id)?;
    let roster = world.book.roster();
    let mut attributes_by_char = serde_json::Map::new();
    let mut sources_by_char = serde_json::Map::new();
    for name in &roster {
        let attrs = world.book.attributes(name);
        let mut attr_map = serde_json::Map::new();
        let mut src_map = serde_json::Map::new();
        for (attr, val) in attrs {
            let source = world.book.source(name, &attr);
            attr_map.insert(attr.clone(), json!(val));
            src_map.insert(attr, json!(source));
        }
        attributes_by_char.insert(name.clone(), Value::Object(attr_map));
        sources_by_char.insert(name.clone(), Value::Object(src_map));
    }
    let options_enabled = store
        .get_chat(chat_id)
        .ok()
        .flatten()
        .and_then(|chat| store.card_settings(&chat.card_id).ok())
        .map(|s| s.options != Some(false))
        .unwrap_or(true);
    let suggestions: Vec<Value> = if !options_enabled {
        Vec::new()
    } else {
        world
            .suggestions
            .iter()
            .map(
                |item| match gorp_core::acu_dice::parse_command(&item.command) {
                    Ok(parsed) => {
                        let unknown_diff = match &parsed {
                            gorp_core::acu_dice::DiceCommand::Check {
                                difficulty: Some(diff),
                                ..
                            } if !gorp_core::acu_dice::knows_difficulty(Some(diff)) => {
                                Some(diff.clone())
                            }
                            _ => None,
                        };
                        json!({
                            "label": item.label(),
                            "command": item.command,
                            "caption": item.caption(),
                            "fixed": item.fixed(),
                            "unknownDifficulty": unknown_diff,
                            "error": Value::Null,
                        })
                    }
                    Err(error) => json!({
                        "label": item.label(),
                        "command": item.command,
                        "caption": item.caption(),
                        "fixed": item.fixed(),
                        "unknownDifficulty": Value::Null,
                        "error": error.to_string(),
                    }),
                },
            )
            .collect()
    };
    let history = dice.history(chat_id, gorp_core::acu_dice::DEFAULT_LIMIT, None);
    let pending_count = dice.pending(chat_id).len();
    Ok(json!({
        "roster": roster,
        "attributesByCharacter": Value::Object(attributes_by_char),
        "sourcesByCharacter": Value::Object(sources_by_char),
        "tableNames": world.table_names,
        "describe": world.book.describe(),
        "hasTables": world.has_tables(),
        "hasMvu": world.book.has_mvu(),
        "suggestions": suggestions,
        "options": world.options,
        "tableChips": world.table_chips,
        "history": gorp_core::acu_dice::wire_entries(&history),
        "pendingCount": pending_count,
    }))
}

#[tauri::command]
pub fn acu_dice_state(chat_id: String, state: State<'_, AppState>) -> Result<Value, String> {
    acu_dice_state_value(&state.store, &state.dice, &chat_id)
}

pub(crate) fn acu_dice_call_inner(
    store: &gorp_core::Store,
    dice: &gorp_core::acu_dice::DiceService,
    chat_id: &str,
    method: &str,
    args: Option<Value>,
) -> Result<Value, String> {
    let world = build_dice_world(store, chat_id)?;
    let arg_map = args
        .as_ref()
        .and_then(Value::as_object)
        .cloned()
        .unwrap_or_default();
    gorp_core::acu_dice::call_method(dice, chat_id, method, &arg_map, &world).map_err(text)
}

#[tauri::command]
pub fn acu_dice_call(
    chat_id: String,
    method: String,
    args: Option<Value>,
    state: State<'_, AppState>,
) -> Result<Value, String> {
    acu_dice_call_inner(&state.store, &state.dice, &chat_id, &method, args)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ScriptChunk {
    pub index: usize,
    pub start: usize,
    pub end: usize,
    pub preview: String,
    pub text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatScriptState {
    pub name: String,
    pub text: String,
    pub offset: usize,
    pub step: usize,
    pub percent: usize,
    pub current_chunk: usize,
    pub chunks: Vec<ScriptChunk>,
}

fn script_plugin_enabled(store: &gorp_core::Store) -> bool {
    !matches!(
        store.setting("plugin_script").ok().flatten().as_deref(),
        Some("false") | Some("0")
    )
}

pub(crate) fn script_prompt_note(
    store: &gorp_core::Store,
    settings: &CardSettings,
    memory: &ChatMemory,
) -> Option<String> {
    if !script_plugin_enabled(store) {
        return None;
    }
    let name = settings.script.as_deref()?.trim();
    if name.is_empty() {
        return None;
    }
    let body = store.story_scripts().text(name).ok().flatten()?;
    gorp_core::story_scripts::prompt_block(
        name,
        &body,
        memory.script_offset(),
        settings.script_step() as usize,
    )
}

pub(crate) fn advance_story_script(
    store: &gorp_core::Store,
    chat_id: &str,
    settings: &CardSettings,
    reply_id: i64,
) {
    if !script_plugin_enabled(store) {
        return;
    }
    let Some(name) = settings
        .script
        .as_deref()
        .map(str::trim)
        .filter(|value| !value.is_empty())
    else {
        return;
    };
    let Ok(Some(body)) = store.story_scripts().text(name) else {
        return;
    };
    let Ok(mut memory) = crate::features::load_memory(store, chat_id) else {
        return;
    };
    memory.advance_script(reply_id, &body, settings.script_step() as usize);
    let _ = crate::features::save_memory(store, chat_id, &memory);
}

fn build_chat_script_state(
    store: &gorp_core::Store,
    chat_id: &str,
) -> Result<Option<ChatScriptState>, String> {
    let chat = store
        .get_chat(chat_id)
        .map_err(text)?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let settings = store.card_settings(&chat.card_id).unwrap_or_default();
    let Some(name) = settings
        .script
        .as_deref()
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .map(str::to_owned)
    else {
        return Ok(None);
    };
    let Some(body) = store.story_scripts().text(&name).map_err(text)? else {
        return Ok(None);
    };
    let memory = crate::features::load_memory(store, chat_id)?;
    let chars: Vec<char> = body.chars().collect();
    let total = chars.len();
    let step = settings.script_step() as usize;
    let offset = memory.script_offset().min(total);
    let starts = gorp_core::story_scripts::chunks(&body, step);
    let current_chunk = starts.iter().rposition(|&s| s <= offset).unwrap_or(0);
    let chunks = starts
        .iter()
        .enumerate()
        .map(|(index, &start)| {
            let end = starts.get(index + 1).copied().unwrap_or(total);
            let slice: String = chars[start..end].iter().collect();
            let trimmed = slice.trim().to_owned();
            let preview = if trimmed.chars().count() > 140 {
                format!("{}…", trimmed.chars().take(140).collect::<String>())
            } else {
                trimmed.clone()
            };
            ScriptChunk {
                index,
                start,
                end,
                preview,
                text: trimmed,
            }
        })
        .collect();
    let percent = if total == 0 {
        0
    } else {
        (offset.saturating_mul(100)) / total.max(1)
    };
    Ok(Some(ChatScriptState {
        name,
        text: body,
        offset,
        step,
        percent,
        current_chunk,
        chunks,
    }))
}

#[tauri::command]
pub fn list_story_scripts(
    state: State<'_, AppState>,
) -> Result<Vec<gorp_core::story_scripts::StoryScriptSummary>, String> {
    state.store.story_scripts().summaries().map_err(text)
}

#[tauri::command]
pub fn import_story_script_file(
    path: String,
    state: State<'_, AppState>,
) -> Result<gorp_core::story_scripts::StoryScriptSummary, String> {
    let bytes = fs::read(&path).map_err(text)?;
    let file_name = Path::new(&path)
        .file_name()
        .and_then(|value| value.to_str())
        .unwrap_or("剧本.txt");
    let saved = state
        .store
        .story_scripts()
        .import_bytes(file_name, &bytes)
        .map_err(text)?;
    let chars = state
        .store
        .story_scripts()
        .text(&saved)
        .map_err(text)?
        .map(|body| body.chars().count())
        .unwrap_or(0);
    Ok(gorp_core::story_scripts::StoryScriptSummary { name: saved, chars })
}

#[tauri::command]
pub fn import_story_script_text(
    name: String,
    text_body: String,
    state: State<'_, AppState>,
) -> Result<gorp_core::story_scripts::StoryScriptSummary, String> {
    let saved = state
        .store
        .story_scripts()
        .import(&name, &text_body)
        .map_err(text)?;
    let chars = state
        .store
        .story_scripts()
        .text(&saved)
        .map_err(text)?
        .map(|body| body.chars().count())
        .unwrap_or(0);
    Ok(gorp_core::story_scripts::StoryScriptSummary { name: saved, chars })
}

#[tauri::command]
pub fn delete_story_script(name: String, state: State<'_, AppState>) -> Result<bool, String> {
    state.store.story_scripts().delete(&name).map_err(text)
}

#[tauri::command]
pub fn chat_script_state(
    chat_id: String,
    state: State<'_, AppState>,
) -> Result<Option<ChatScriptState>, String> {
    build_chat_script_state(&state.store, &chat_id)
}

#[tauri::command]
pub fn seek_chat_script(
    chat_id: String,
    offset: usize,
    state: State<'_, AppState>,
) -> Result<Option<ChatScriptState>, String> {
    let messages = state.store.all_messages(&chat_id).map_err(text)?;
    let at = messages.last().map(|m| m.id).unwrap_or(0);
    let Some(current) = build_chat_script_state(&state.store, &chat_id)? else {
        return Ok(None);
    };
    let clamped = offset.min(current.text.chars().count());
    let mut memory = crate::features::load_memory(&state.store, &chat_id)?;
    memory.put_script(at, clamped);
    crate::features::save_memory(&state.store, &chat_id, &memory)?;
    build_chat_script_state(&state.store, &chat_id)
}

/// Import a GoRP Android backup without overwriting the current desktop data.
/// It reads the backed-up SQLite database through a staging Store, then copies
/// cards, chats and messages into the desktop library.
#[tauri::command]
pub fn import_android_backup(path: String, state: State<'_, AppState>) -> Result<Value, String> {
    let staging = state.store.root().join("android-import");
    if staging.exists() {
        fs::remove_dir_all(&staging).map_err(text)?;
    }
    fs::create_dir_all(&staging).map_err(text)?;
    let file = fs::File::open(&path).map_err(text)?;
    let mut zip = zip::ZipArchive::new(file).map_err(text)?;
    for index in 0..zip.len() {
        let mut entry = zip.by_index(index).map_err(text)?;
        let name = entry.name().to_owned();
        if name.contains("..") || name.starts_with('/') {
            continue;
        }
        let target = staging.join(&name);
        if let Some(parent) = target.parent() {
            fs::create_dir_all(parent).map_err(text)?;
        }
        let mut out = fs::File::create(&target).map_err(text)?;
        std::io::copy(&mut entry, &mut out).map_err(text)?;
    }
    let database = staging.join("databases").join("gorp.db");
    if !database.exists() {
        return Err("不是 Parink 备份：缺少 databases/gorp.db".into());
    }
    // Stage in a separate Store root with the database moved up one level.
    let library = staging.join("library");
    fs::create_dir_all(&library).map_err(text)?;
    let staged_db = library.join("gorp.db");
    fs::copy(&database, &staged_db).map_err(text)?;
    let files = staging.join("files");
    if files.exists() {
        for entry in fs::read_dir(files).map_err(text)? {
            let entry = entry.map_err(text)?;
            let name = entry.file_name();
            let target = library.join(&name);
            if entry.file_type().map(|kind| kind.is_dir()).unwrap_or(false) {
                copy_dir(&entry.path(), &target)?;
            } else {
                fs::copy(entry.path(), target).map_err(text)?;
            }
        }
    }
    let source = gorp_core::Store::open(&library).map_err(text)?;
    let imported_cards = source.list_cards().map_err(text)?;
    let mut cards = 0usize;
    let mut chats = 0usize;
    let mut messages = 0usize;
    for summary in imported_cards {
        let card = source.read_card(&summary.id).map_err(text)?;
        let new_card = state.store.import_card(card.raw).map_err(text)?;
        cards += 1;
        for chat in source.list_chats(&summary.id).map_err(text)? {
            let created = state
                .store
                .create_chat(&new_card.id, Some(&chat.opening_id))
                .map_err(text)?;
            chats += 1;
            let history = source.all_messages(&chat.id).map_err(text)?;
            for message in history {
                if message.role == "opening" {
                    continue;
                }
                if message.role == "user" {
                    state
                        .store
                        .append_user(&created.id, &message.content)
                        .map_err(text)?;
                } else {
                    state
                        .store
                        .commit_assistant_with_variables(
                            &created.id,
                            &message.content,
                            message.variables.as_deref(),
                            None,
                        )
                        .map_err(text)?;
                }
                messages += 1;
            }
        }
    }
    // Presets, sheets and gallery are plain files in files/; copy each kind when present.
    for kind in ["presets", "sheets", "styles", "plugins", "gallery"] {
        let from = library.join(kind);
        if !from.exists() {
            continue;
        }
        for entry in fs::read_dir(&from).map_err(text)? {
            let entry = entry.map_err(text)?;
            let name = entry.file_name().to_string_lossy().into_owned();
            let data = fs::read_to_string(entry.path()).unwrap_or_default();
            let _ = state.store.doc_put(kind, &name, &name, &data);
        }
    }
    let _ = fs::remove_dir_all(&staging);
    Ok(json!({
        "cards": cards,
        "chats": chats,
        "messages": messages,
    }))
}

fn copy_dir(from: &Path, to: &Path) -> Result<(), String> {
    fs::create_dir_all(to).map_err(text)?;
    for entry in fs::read_dir(from).map_err(text)? {
        let entry = entry.map_err(text)?;
        let target = to.join(entry.file_name());
        if entry.file_type().map(|kind| kind.is_dir()).unwrap_or(false) {
            copy_dir(&entry.path(), &target)?;
        } else {
            fs::copy(entry.path(), target).map_err(text)?;
        }
    }
    Ok(())
}

/// 从本地图片文件导入卡封面：校验 png/jpg/jpeg/webp 与 8MB 上限后落库。
#[tauri::command]
pub fn import_card_cover(
    card_id: String,
    path: String,
    state: State<'_, AppState>,
) -> Result<(), String> {
    let bytes = fs::read(&path).map_err(|error| format!("读取图片失败：{error}"))?;
    const LIMIT: usize = 8 * 1024 * 1024;
    if bytes.len() > LIMIT {
        return Err("图片超过 8MB 上限".into());
    }
    let is_image = match bytes.as_slice() {
        [0x89, 0x50, 0x4E, 0x47, ..] => true, // PNG
        [0xFF, 0xD8, 0xFF, ..] => true,       // JPEG
        [0x52, 0x49, 0x46, 0x46, _, _, _, 0x57, 0x45, 0x42, 0x50] => true, // WebP
        _ => false,
    };
    if !is_image {
        return Err("只支持 png / jpg / jpeg / webp 图片，该文件不是图片".into());
    }
    state.store.set_card_cover(&card_id, &bytes).map_err(text)
}

/// Use a gallery image as a card cover. The original cover is preserved.
#[tauri::command]
pub fn set_card_cover(
    card_id: String,
    image_id: String,
    state: State<'_, AppState>,
) -> Result<(), String> {
    let source = state
        .store
        .root()
        .join("images")
        .join(format!("{image_id}.png"));
    let bytes = fs::read(&source).map_err(text)?;
    state.store.set_card_cover(&card_id, &bytes).map_err(text)
}

pub fn manual_diff(before: &str, after: &str) -> Vec<Value> {
    let before_lines = before.lines().collect::<Vec<_>>();
    let after_lines = after.lines().collect::<Vec<_>>();
    let mut out = Vec::new();
    for index in 0..before_lines.len().max(after_lines.len()) {
        let old = before_lines.get(index).copied().unwrap_or_default();
        let new = after_lines.get(index).copied().unwrap_or_default();
        if old != new {
            out.push(json!({ "line": index + 1, "before": old, "after": new }));
        }
    }
    out
}

#[tauri::command]
pub fn text_diff(before: String, after: String) -> Vec<Value> {
    manual_diff(&before, &after)
}

#[tauri::command]
pub fn android_backup_probe(path: String) -> Result<Value, String> {
    let file = fs::File::open(&path).map_err(text)?;
    let mut zip = zip::ZipArchive::new(file).map_err(text)?;
    let names = (0..zip.len())
        .filter_map(|index| {
            zip.by_index(index)
                .ok()
                .map(|entry| entry.name().to_owned())
        })
        .collect::<Vec<_>>();
    Ok(json!({
        "marker": names.iter().any(|name| name == "gorp-backup.json"),
        "database": names.iter().any(|name| name == "databases/gorp.db"),
        "entries": names.len(),
    }))
}

// ---------- 检定 <check> 解析（纯解析；掷骰与落库在 commands.rs） ----------

/// 默认六属性：表列里取不到属性名时兜底。
pub const DEFAULT_CHECK_ATTRS: [&str; 6] = ["力量", "敏捷", "体质", "智力", "感知", "魅力"];

/// 一条模型写出的 `<check 属性=… DC=… 难度=…>` 标签。
#[derive(Debug, Clone)]
pub struct CheckTag {
    /// 原始标签文本（含 `< >`），用于在正文里原位替换。
    pub raw: String,
    pub attribute: String,
    /// 目标值（Kotlin 语义：属性值/目标值），旧字段名 DC 同此。
    pub target: Option<i64>,
    /// 难度：普通 / 困难 / 极难；认不出按普通。
    pub difficulty: String,
    /// 旧版 模式（normal/advantage/disadvantage），仅记录用，不参与 COC 判定。
    pub mode: String,
    /// 解析错误；为 Some 时本条不掷骰，正文把裸标签剥掉。
    pub error: Option<String>,
}

const CHECK_MODES: [&str; 3] = ["normal", "advantage", "disadvantage"];

/// 难度归一化：认不出按普通。
fn normalize_difficulty(raw: &str) -> String {
    match raw.trim().to_lowercase().as_str() {
        "困难" | "hard" => "困难".to_owned(),
        "极难" | "极限" | "extreme" | "very hard" => "极难".to_owned(),
        _ => "普通".to_owned(),
    }
}

/// 从正文里找出所有 `<check ...>` 标签并解析属性 / 目标值 / 难度；解析失败记到 `error`，不 panic。
pub fn parse_check_tags(text: &str) -> Vec<CheckTag> {
    let lower = text.to_lowercase();
    let mut hits = Vec::new();
    let mut from = 0usize;
    while let Some(rel) = lower[from..].find("<check") {
        let start = from + rel;
        // 标签边界：`<check` 后必须是空白、`>` 或 `/`（闭合标签），避免误匹配 `<checks` 之类。
        let boundary = text[start + 6..].chars().next().unwrap_or('>');
        if !boundary.is_whitespace() && boundary != '>' && boundary != '/' {
            from = start + 6;
            continue;
        }
        let Some(end_rel) = text[start..].find('>') else {
            break;
        };
        let end = start + end_rel;
        let raw = text[start..=end].to_owned();
        let inner = &text[start + 6..end];

        let mut attribute = String::new();
        let mut target: Option<i64> = None;
        let mut difficulty = "普通".to_owned();
        let mut mode = "normal".to_owned();
        for token in inner.split_whitespace() {
            let Some((key, value)) = token.split_once('=') else {
                continue;
            };
            let value = value.trim().trim_matches(['"', '\'']);
            match key.trim().to_lowercase().as_str() {
                "属性" | "attribute" => attribute = value.to_owned(),
                "dc" | "target" | "目标值" => target = value.parse::<i64>().ok(),
                "难度" | "difficulty" => difficulty = normalize_difficulty(value),
                "模式" | "mode" => mode = value.to_ascii_lowercase(),
                _ => {}
            }
        }
        if !CHECK_MODES.contains(&mode.as_str()) {
            mode = "normal".to_owned();
        }
        let mut error = None;
        if attribute.is_empty() {
            error = Some("缺少属性".to_owned());
        } else if target.is_none() {
            error = Some("缺少目标值（DC）".to_owned());
        }
        hits.push(CheckTag {
            raw,
            attribute,
            target,
            difficulty,
            mode,
            error,
        });
        from = end + 1;
    }
    hits
}

/// 把正文里所有 `<check ...>` / `</check>` 标签整段删掉（含未闭合到结尾的情况），不掷骰。
pub fn strip_check_tags(text: &str) -> String {
    // 第一步：删闭合标签 `</check>`（`<check` 子串匹配不到带斜杠的写法，单独扫一遍）。
    let lower = text.to_lowercase();
    const CLOSE: &str = "</check>";
    let mut without_close = String::new();
    let mut from = 0usize;
    while let Some(rel) = lower[from..].find(CLOSE) {
        let start = from + rel;
        without_close.push_str(&text[from..start]);
        from = start + CLOSE.len();
    }
    without_close.push_str(&text[from..]);

    // 第二步：删开标签（未闭合到结尾也一并去掉）。
    let lower = without_close.to_lowercase();
    let mut out = String::new();
    from = 0;
    while let Some(rel) = lower[from..].find("<check") {
        let start = from + rel;
        let boundary = without_close[start + 6..].chars().next().unwrap_or('>');
        if !boundary.is_whitespace() && boundary != '>' {
            from = start + 6;
            continue;
        }
        out.push_str(&without_close[from..start]);
        let body = &without_close[start + 6..];
        let close = body.find('>');
        from = match close {
            Some(end) => start + 6 + end + 1,
            None => without_close.len(),
        };
    }
    out.push_str(&without_close[from..]);
    out.trim().to_owned()
}

/// 从卡内记录表的列名提取可用属性名；取不到就回退默认六属性。
pub fn check_attributes(sheets: &[Sheet]) -> Vec<String> {
    let mut attrs: Vec<String> = Vec::new();
    for sheet in sheets {
        let Ok(schema) = sheet.schema() else {
            continue;
        };
        for column in &schema.columns {
            let label = column.label.trim();
            let looks_attr = DEFAULT_CHECK_ATTRS.contains(&label)
                || label.contains("属性")
                || label.contains("检定");
            if looks_attr && !attrs.iter().any(|item| item == label) {
                attrs.push(label.to_owned());
            }
        }
    }
    if attrs.is_empty() {
        attrs = DEFAULT_CHECK_ATTRS
            .iter()
            .map(|item| item.to_string())
            .collect();
    }
    attrs
}

// ---------- 构思 <recall> 召回解析（纯解析；条目核对在 commands.rs） ----------

/// 构思召回的一项：`key` 是编码索引或条目名，`why` 是括号里的理由。
#[derive(Debug, Clone, PartialEq)]
pub struct RecallPick {
    pub key: String,
    pub why: String,
}

const RECALL_NONE: [&str; 6] = ["无", "没有", "none", "null", "-", "—"];

/// 取出 `<recall>...</recall>` 内文；没有或为空返回 None。
pub fn recall_tag(reply: &str) -> Option<String> {
    let lower = reply.to_lowercase();
    let start = lower.find("<recall>")?;
    let body = &reply[start + 8..];
    let end = body.find("</recall>").unwrap_or(body.len());
    let inner = body[..end].trim();
    (!inner.is_empty()).then(|| inner.to_owned())
}

/// 去掉构思文本里的 `<recall>` 块（含未闭合到结尾的情况），剩下的交给正文。
pub fn recall_strip(text: &str) -> String {
    let lower = text.to_lowercase();
    let mut out = String::new();
    let mut from = 0usize;
    while let Some(rel) = lower[from..].find("<recall>") {
        let start = from + rel;
        out.push_str(&text[from..start]);
        let body = &text[start + 8..];
        let close = body.find("</recall>");
        let take = close.unwrap_or(body.len());
        from = start + 8 + take + close.map(|_| 10).unwrap_or(0);
    }
    out.push_str(&text[from..]);
    out.trim().to_owned()
}

/// 把召回内文拆成一项项：逗号 / 顿号 / 分号 / 换行分隔，括号里的理由不拆。
pub fn recall_parse(raw: &str) -> Vec<RecallPick> {
    let mut parts: Vec<String> = Vec::new();
    let mut current = String::new();
    let mut depth = 0usize;
    for character in raw.chars() {
        match character {
            '（' | '(' => {
                depth += 1;
                current.push(character);
            }
            '）' | ')' => {
                depth = depth.saturating_sub(1);
                current.push(character);
            }
            ',' | '，' | '、' | ';' | '；' | '\n' if depth == 0 => {
                parts.push(current.clone());
                current.clear();
            }
            _ => current.push(character),
        }
    }
    parts.push(current);

    let mut picks: Vec<RecallPick> = Vec::new();
    for part in parts {
        let text = part
            .trim()
            .trim_start_matches(|ch: char| {
                matches!(ch, '：' | ':' | '；' | ';' | '，' | ',' | '、' | ' ')
            })
            .trim();
        if text.is_empty() {
            continue;
        }
        let open = text
            .char_indices()
            .find(|(_, ch)| *ch == '（' || *ch == '(');
        let (key, why) = match open {
            Some((index, opener)) => {
                let close = if opener == '（' { '）' } else { ')' };
                let why_start = index + opener.len_utf8();
                (
                    text[..index]
                        .trim()
                        .trim_matches(['「', '」', '"', '“', '”', '【', '】', '：', ':'])
                        .trim()
                        .to_owned(),
                    text[why_start..].trim_end_matches(close).trim().to_owned(),
                )
            }
            None => (
                text.trim_matches(['「', '」', '"', '“', '”', '【', '】', '：', ':'])
                    .trim()
                    .to_owned(),
                String::new(),
            ),
        };
        if key.is_empty() || RECALL_NONE.contains(&key.to_lowercase().as_str()) {
            continue;
        }
        if !picks.iter().any(|pick| pick.key == key) {
            picks.push(RecallPick { key, why });
        }
    }
    picks
}

/// 召回匹配的最小关键词长度：单字名不参与子串模糊。
const RECALL_MIN_KEY: usize = 2;

fn eq_ci(left: &str, right: &str) -> bool {
    left.trim().to_lowercase() == right.trim().to_lowercase()
}

fn contains_ci(haystack: &str, needle: &str) -> bool {
    haystack.to_lowercase().contains(&needle.to_lowercase())
}

fn render_row(sheet_name: &str, row: &gorp_core::sheets::Row) -> String {
    let cells: Vec<String> = row
        .iter()
        .filter(|(key, _)| key.as_str() != gorp_core::sheets::ROW_ID)
        .map(|(key, value)| format!("{key}：{value}"))
        .collect();
    format!("· 【{}】{}", sheet_name, cells.join("，"))
}

/// 三级表行匹配（对齐 Kotlin `TableLights.find`）：整条 id → 标题/别名整名（忽略大小写）→ 唯一子串模糊。
fn find_row(tables: &TableData, wanted: &str) -> Option<String> {
    let wanted = wanted.trim();
    if wanted.is_empty() {
        return None;
    }
    // 第一级：整条 id（`表格/<表名>/<行号>`）或 row_id 精确相等。
    for (sheet_name, rows) in tables {
        for row in rows {
            let row_id = row
                .get(gorp_core::sheets::ROW_ID)
                .map(String::as_str)
                .unwrap_or_default();
            let composite = format!("表格/{sheet_name}/{row_id}");
            if row_id == wanted || composite == wanted {
                return Some(render_row(sheet_name, row));
            }
        }
    }
    // 第二级：标题/别名整名，忽略大小写。
    for (sheet_name, rows) in tables {
        for row in rows {
            let exact = row.values().any(|cell| eq_ci(cell, wanted));
            if exact {
                return Some(render_row(sheet_name, row));
            }
        }
    }
    // 第三级：子串模糊，两边都至少 2 字，唯一一行命中才算；几行沾边就当认不出。
    if wanted.chars().count() < RECALL_MIN_KEY {
        return None;
    }
    let mut fuzzy: Vec<String> = Vec::new();
    for (sheet_name, rows) in tables {
        for row in rows {
            let near = row.values().any(|cell| {
                cell.trim().chars().count() >= RECALL_MIN_KEY
                    && (contains_ci(cell, wanted) || contains_ci(wanted, cell.trim()))
            });
            if near {
                let line = render_row(sheet_name, row);
                if !fuzzy.contains(&line) {
                    fuzzy.push(line);
                }
            }
        }
    }
    (fuzzy.len() == 1).then(|| fuzzy.into_iter().next().unwrap())
}

/// 核对构思 `<recall>` 挑出的条目：先按编码命中纪要，再三级匹配表行。
/// 返回（纪要行, 表行, 未识别 key）；取不到条目不编造，未识别项原样进 `unknown`。
pub(crate) fn resolve_recall(
    plan: &str,
    tables: &TableData,
    memory: &ChatMemory,
) -> (Vec<String>, Vec<String>, Vec<String>) {
    let Some(raw) = recall_tag(plan) else {
        return (Vec::new(), Vec::new(), Vec::new());
    };
    let picks = recall_parse(&raw);
    let mut summaries: Vec<String> = Vec::new();
    let mut lines: Vec<String> = Vec::new();
    let mut unknown: Vec<String> = Vec::new();
    for pick in picks {
        // 纪要编码优先：S0012 / s12 / 12 / 纪要S0012 都认。
        if let Some(summary) = memory.summary_by_code(&pick.key) {
            let block = format!(
                "【第 {}–{} 楼纪要】\n{}",
                summary.from,
                summary.to,
                summary.text.trim()
            );
            if !summaries.contains(&block) {
                summaries.push(block);
            }
            continue;
        }
        match find_row(tables, &pick.key) {
            Some(line) => {
                if !lines.contains(&line) {
                    lines.push(line);
                }
            }
            None => unknown.push(pick.key),
        }
    }
    (summaries, lines, unknown)
}

#[cfg(test)]
mod round_d_tests {
    use super::*;
    use std::collections::BTreeMap;

    fn memory_with_summary(from: i64, to: i64, text: &str) -> ChatMemory {
        let mut memory = ChatMemory::default();
        memory.put_summary(from, to, text.to_owned());
        memory
    }

    // ---------- 检定 <check> ----------

    #[test]
    fn parses_check_tag_target_and_difficulty() {
        let text = "他猛地扑过去。<check 属性=力量 DC=60 难度=困难 模式=advantage> 门被撞开。";
        let tags = parse_check_tags(text);
        assert_eq!(tags.len(), 1);
        let tag = &tags[0];
        assert_eq!(tag.attribute, "力量");
        assert_eq!(tag.target, Some(60));
        assert_eq!(tag.difficulty, "困难");
        assert_eq!(tag.mode, "advantage");
        assert!(tag.error.is_none());
    }

    #[test]
    fn strip_check_tags_removes_open_close_and_unclosed() {
        let text = "开场。<check 属性=敏捷 DC=50> 中间。</check> 尾巴。还有一条没闭合 <check 属性=力量 DC=70";
        let stripped = strip_check_tags(text);
        assert!(!stripped.contains("<check"));
        assert!(!stripped.contains("</check>"));
        assert!(stripped.contains("开场"));
        assert!(stripped.contains("中间"));
        assert!(stripped.contains("尾巴"));
    }

    #[test]
    fn dirty_check_tag_missing_target_is_stripped_without_panic() {
        let text = "行动。<check 属性=敏捷> 结果。";
        let tags = parse_check_tags(text);
        assert_eq!(tags.len(), 1);
        assert!(tags[0].error.is_some());
        let stripped = strip_check_tags(text);
        assert!(!stripped.contains("<check"));
        assert!(stripped.contains("行动"));
        assert!(stripped.contains("结果"));
    }

    #[test]
    fn check_outcome_text_coc_tiers() {
        // 自然 1 大成功；30/60 困难成功；90/60 失败。
        let critical = gorp_core::dice::check_outcome("力量", 1, 0, 60, "普通").unwrap();
        assert!(critical.text.contains("大成功"));
        let hard = gorp_core::dice::check_outcome("敏捷", 30, 0, 60, "困难").unwrap();
        assert!(hard.text.contains("困难成功"));
        let failure = gorp_core::dice::check_outcome("体质", 90, 0, 60, "普通").unwrap();
        assert!(failure.text.contains("失败"));
    }

    // ---------- 构思 <recall> ----------

    #[test]
    fn recall_parse_splits_respecting_parens() {
        let raw = "AM0003（档案室的线索）, 沈知遥；档案室、无";
        let picks = recall_parse(raw);
        assert_eq!(picks.len(), 3);
        assert_eq!(picks[0].key, "AM0003");
        assert_eq!(picks[0].why, "档案室的线索");
        assert_eq!(picks[1].key, "沈知遥");
        assert_eq!(picks[2].key, "档案室");
    }

    #[test]
    fn recall_strip_removes_tag_block() {
        let plan = "走向：调查档案室。\n<recall>AM0003, 沈知遥</recall>\n收尾：离开。";
        let stripped = recall_strip(plan);
        assert!(!stripped.contains("<recall>"));
        assert!(stripped.contains("调查档案室"));
        assert!(stripped.contains("离开"));
    }

    #[test]
    fn resolve_recall_matches_row_by_id() {
        let mut tables: TableData = BTreeMap::new();
        let mut row = BTreeMap::new();
        row.insert(gorp_core::sheets::ROW_ID.to_owned(), "AM0003".to_owned());
        row.insert("名字".to_owned(), "沈知遥".to_owned());
        tables.insert("人物表".to_owned(), vec![row]);
        let memory = ChatMemory::default();

        let plan = "<recall>AM0003（理由）</recall>";
        let (summaries, lines, unknown) = resolve_recall(plan, &tables, &memory);
        assert!(summaries.is_empty());
        assert_eq!(lines.len(), 1);
        assert!(lines[0].contains("人物表"));
        assert!(unknown.is_empty());
    }

    #[test]
    fn resolve_recall_matches_title_alias_ignore_case() {
        let mut tables: TableData = BTreeMap::new();
        let mut row = BTreeMap::new();
        row.insert(gorp_core::sheets::ROW_ID.to_owned(), "AM0003".to_owned());
        row.insert("别名".to_owned(), "Shen".to_owned());
        tables.insert("人物表".to_owned(), vec![row]);
        let memory = ChatMemory::default();

        let plan = "<recall>shen</recall>";
        let (_, lines, unknown) = resolve_recall(plan, &tables, &memory);
        assert_eq!(lines.len(), 1);
        assert!(unknown.is_empty());
    }

    #[test]
    fn resolve_recall_fuzzy_unique_hit_vs_ambiguous_rejected() {
        let mut tables: TableData = BTreeMap::new();
        let mut one = BTreeMap::new();
        one.insert(gorp_core::sheets::ROW_ID.to_owned(), "R1".to_owned());
        one.insert("名字".to_owned(), "散落的招新传单".to_owned());
        let mut two = BTreeMap::new();
        two.insert(gorp_core::sheets::ROW_ID.to_owned(), "R2".to_owned());
        two.insert("名字".to_owned(), "旧招新海报".to_owned());
        let mut three = BTreeMap::new();
        three.insert(gorp_core::sheets::ROW_ID.to_owned(), "R3".to_owned());
        three.insert("名字".to_owned(), "另一张招新简章".to_owned());
        tables.insert("物品表".to_owned(), vec![one, two, three]);
        let memory = ChatMemory::default();

        // 唯一沾边：传单 只命中 R1。
        let (_, unique, _) = resolve_recall("<recall>传单</recall>", &tables, &memory);
        assert_eq!(unique.len(), 1);
        assert!(unique[0].contains("散落的招新传单"));
        // 多行都沾边：招新 命中 R1/R2/R3，判不出。
        let (_, _, ambiguous) = resolve_recall("<recall>招新</recall>", &tables, &memory);
        assert_eq!(ambiguous, vec!["招新".to_owned()]);
    }

    #[test]
    fn resolve_recall_matches_summary_by_code() {
        let memory = memory_with_summary(12, 30, "档案室里发现了一封没署名的信。");
        let tables: TableData = BTreeMap::new();
        let plan = "<recall>S0012（前情）</recall>";
        let (summaries, lines, unknown) = resolve_recall(plan, &tables, &memory);
        assert_eq!(summaries.len(), 1);
        assert!(summaries[0].contains("第 12–30 楼纪要"));
        assert!(summaries[0].contains("没署名的信"));
        assert!(lines.is_empty());
        assert!(unknown.is_empty());
    }

    #[test]
    fn resolve_recall_unknown_not_fabricated() {
        let mut tables: TableData = BTreeMap::new();
        let mut row = BTreeMap::new();
        row.insert(gorp_core::sheets::ROW_ID.to_owned(), "AM0003".to_owned());
        row.insert("名字".to_owned(), "沈知遥".to_owned());
        tables.insert("人物表".to_owned(), vec![row]);
        let memory = ChatMemory::default();

        let plan = "<recall>不存在的人, AM0003</recall>";
        let (summaries, lines, unknown) = resolve_recall(plan, &tables, &memory);
        assert!(summaries.is_empty());
        assert_eq!(lines.len(), 1);
        assert_eq!(unknown, vec!["不存在的人".to_owned()]);
    }

    // ---------- 填表 recap 提示词段（对齐 Kotlin Stages.kt:126/:137） ----------

    use gorp_core::sheets::empty_sheet;

    fn fill_message(id: i64, role: &str, content: &str, seq: i32) -> Message {
        Message {
            id,
            chat_id: "c1".into(),
            seq,
            role: role.into(),
            content: content.into(),
            created_at: 0,
            variables: None,
            swipes: None,
            swipe_id: 0,
        }
    }

    #[test]
    fn recap_prompt_adds_note_and_span_for_periodic_sheet() {
        let mut recap = empty_sheet("chronicle", "纪要表");
        recap.periodic = true;
        let free = empty_sheet("actors", "角色表");
        let sheets = vec![recap.clone(), free.clone()];
        let settings = CardSettings::default();
        let recap_list = recap_sheets(&sheets, &settings, settings.summary_every(), 1);
        assert_eq!(recap_list.len(), 1);
        assert_eq!(recap_list[0].name, "纪要表");

        let messages = vec![
            fill_message(1, "user", "玩家推门进来。", 0),
            fill_message(2, "assistant", "角色回应了一句。", 1),
        ];
        let span = recap_span(&messages, 1, settings.window()).expect("应有剧情跨度");
        let prompt = fill_prompt(
            "",
            &sheets,
            &TableData::new(),
            None,
            "角色回应了一句。",
            &recap_list,
            Some(&span),
            None,
            true,
        );
        assert!(prompt.contains("【定期更新的表】纪要表"));
        assert!(prompt.contains("这一轮攒够了层数"));
        assert!(prompt.contains("【这一段剧情（定期更新的表依据它写）】"));
        assert!(prompt.contains("玩家推门进来"));
    }

    #[test]
    fn non_periodic_prompt_has_no_recap_note_or_span() {
        let free = empty_sheet("actors", "角色表");
        let settings = CardSettings::default();
        let binding = [free.clone()];
        let recap_list = recap_sheets(&binding, &settings, settings.summary_every(), 1);
        assert!(recap_list.is_empty());
        let messages = vec![fill_message(2, "assistant", "正文。", 1)];
        let span = recap_span(&messages, 0, settings.window());
        let prompt = fill_prompt(
            "",
            &[free],
            &TableData::new(),
            None,
            "正文。",
            &recap_list,
            span.as_deref(),
            None,
            true,
        );
        assert!(!prompt.contains("【定期更新的表】"));
        assert!(!prompt.contains("【这一段剧情"));
    }

    #[test]
    fn recap_sheets_honors_card_frequency_overrides() {
        let mut recap = empty_sheet("chronicle", "纪要表");
        recap.periodic = true;
        recap.frequency = 5;
        let actors = empty_sheet("actors", "角色表");
        let sheets = [recap, actors];

        let mut settings = CardSettings::default();
        // 卡级覆写把纪要表改成每层(1)，把角色表改成每 3 层(3)。
        settings.frequencies.insert("纪要表".into(), 1);
        settings.frequencies.insert("角色表".into(), 3);
        let list = recap_sheets(&sheets, &settings, settings.summary_every(), 1);
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].name, "角色表");
    }
}

#[cfg(test)]
mod refill_tests {
    use super::*;
    use gorp_core::sheets::{apply_sql, empty_sheet, Row, TableData};
    use gorp_core::Store;
    use std::collections::BTreeMap;

    fn row(value: &str) -> Vec<Row> {
        let mut row = BTreeMap::new();
        row.insert("row_id".into(), "1".into());
        row.insert("内容".into(), value.into());
        vec![row]
    }

    fn table_data(actors: &str, items: &str) -> TableData {
        let mut data = TableData::new();
        data.insert("actors".into(), row(actors));
        data.insert("items".into(), row(items));
        data
    }

    fn setup() -> (tempfile::TempDir, Store, String, i64, i64, Sheet, Sheet) {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        let card = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {"name": "测试", "first_mes": "你好，{{user}}"}
            }))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "第一轮").unwrap();
        let first = store.commit_assistant(&chat.id, "第一楼", None).unwrap();
        store.append_user(&chat.id, "第二轮").unwrap();
        let second = store.commit_assistant(&chat.id, "第二楼", None).unwrap();
        let mut memory = ChatMemory::default();
        memory.put_tables_with_filled(
            first.id,
            table_data("旧角色", "旧物品"),
            vec!["角色表".into(), "物品表".into()],
        );
        memory.put_tables_with_filled(
            second.id,
            table_data("填错角色", "新物品"),
            vec!["角色表".into(), "物品表".into()],
        );
        features::save_memory(&store, &chat.id, &memory).unwrap();
        (
            directory,
            store,
            chat.id,
            first.id,
            second.id,
            empty_sheet("actors", "角色表"),
            empty_sheet("items", "物品表"),
        )
    }

    /// 回归：删楼/回退后表格快照必须随存活楼层一起回退。
    ///
    /// 社区同类插件（龙血玄黄数据库）踩过的坑：把"已归纳行"记在**全局 chatMetadata** 里，
    /// 删掉触发总结的楼层后总结消失、但隐藏名单残留，导致前序剧情断代、表格被当成 0 行空表
    /// 从 AM0001 重编而撞唯一键。我们把表格状态按 `floor -> snapshot` 存（`ChatMemory.tables`），
    /// 删楼时由 `ChatMemory::alive` 裁掉已删楼层的快照，因此不会残留。
    #[test]
    fn delete_after_prunes_table_snapshots_and_reverts_to_surviving_floor() {
        let (_directory, store, chat_id, first, second, _actors, _items) = setup();
        let before = features::load_memory(&store, &chat_id).unwrap();
        assert_eq!(
            before
                .latest_tables()
                .get("actors")
                .and_then(|rows| rows.first())
                .and_then(|row| row.get("内容"))
                .map(String::as_str),
            Some("填错角色"),
            "删除前最新状态应来自第二楼"
        );

        // setup 的楼层：seq0 开场白、seq1 用户、seq2 第一楼、seq3 用户、seq4 第二楼
        delete_after_inner(&store, &chat_id, 2).expect("删楼应成功");

        let after = features::load_memory(&store, &chat_id).unwrap();
        assert!(
            after.tables.iter().all(|snapshot| snapshot.at != second),
            "已删楼层的表格快照必须被裁掉，不能残留"
        );
        assert_eq!(
            after
                .latest_tables()
                .get("actors")
                .and_then(|rows| rows.first())
                .and_then(|row| row.get("内容"))
                .map(String::as_str),
            Some("旧角色"),
            "删楼后表格状态必须回退到存活楼层（第一楼）"
        );
        assert!(
            after.tables.iter().any(|snapshot| snapshot.at == first),
            "存活楼层的快照必须保留"
        );
    }

    #[test]
    fn refill_writes_only_selected_sheet_and_survives_reopen() {
        let (directory, store, chat_id, _first, second, actors, items) = setup();
        let memory = features::load_memory(&store, &chat_id).unwrap();
        let base = gorp_core::memory::sheet_refill_base(&memory, second);
        let sql = "UPDATE actors SET 内容 = '重填角色' WHERE row_id = 1;";
        let applied = apply_sql(std::slice::from_ref(&actors), &base, sql);
        assert!(applied.failures.is_empty(), "{:?}", applied.failures);
        assert_eq!(applied.changed, 1);

        let result =
            commit_sheet_refill(&store, &chat_id, second, &actors, &applied, sql.into()).unwrap();
        assert_eq!(result.before[0]["内容"], "填错角色");
        assert_eq!(result.after[0]["内容"], "重填角色");
        assert_eq!(
            result.data["items"],
            table_data("重填角色", "新物品")["items"]
        );

        drop(store);
        let reopened = Store::open(directory.path()).unwrap();
        let persisted = features::load_memory(&reopened, &chat_id).unwrap();
        let latest = persisted.latest_tables();
        assert_eq!(latest["actors"][0]["内容"], "重填角色");
        assert_eq!(latest["items"][0]["内容"], "新物品", "其他表不能被覆盖");
        let snapshot = persisted.tables.last().unwrap();
        assert_eq!(snapshot.at, second);
        assert_eq!(snapshot.filled, vec!["角色表", "物品表"]);
        let _ = items;
    }

    #[test]
    fn failed_refill_keeps_last_success_then_retry_writes() {
        let (directory, store, chat_id, _first, second, actors, _items) = setup();
        let memory = features::load_memory(&store, &chat_id).unwrap();
        let base = gorp_core::memory::sheet_refill_base(&memory, second);
        let bad_sql = "UPDATE actors SET 内容 = '坏结果' WHERE row_id = 999;";
        let bad = apply_sql(std::slice::from_ref(&actors), &base, bad_sql);
        assert!(!bad.failures.is_empty());
        let failed =
            commit_sheet_refill(&store, &chat_id, second, &actors, &bad, bad_sql.into()).unwrap();
        assert!(!failed.failures.is_empty());
        assert_eq!(failed.before[0]["内容"], "填错角色");
        assert_eq!(failed.after[0]["内容"], "填错角色");

        // 重开数据库确认失败没有写盘，仍是上一次成功结果。
        drop(store);
        let reopened = Store::open(directory.path()).unwrap();
        let persisted = features::load_memory(&reopened, &chat_id).unwrap();
        assert_eq!(persisted.latest_tables()["actors"][0]["内容"], "填错角色");
        assert_eq!(persisted.latest_tables()["items"][0]["内容"], "新物品");

        // 同一张表重试成功。
        let base = gorp_core::memory::sheet_refill_base(&persisted, second);
        let good_sql = "UPDATE actors SET 内容 = '重试成功' WHERE row_id = 1;";
        let good = apply_sql(std::slice::from_ref(&actors), &base, good_sql);
        assert!(good.failures.is_empty(), "{:?}", good.failures);
        let success =
            commit_sheet_refill(&reopened, &chat_id, second, &actors, &good, good_sql.into())
                .unwrap();
        assert!(success.failures.is_empty());
        assert_eq!(success.after[0]["内容"], "重试成功");

        drop(reopened);
        let again = Store::open(directory.path()).unwrap();
        let persisted = features::load_memory(&again, &chat_id).unwrap();
        assert_eq!(persisted.latest_tables()["actors"][0]["内容"], "重试成功");
        assert_eq!(persisted.latest_tables()["items"][0]["内容"], "新物品");
    }
}

#[cfg(test)]
mod ejs_aux_tests {
    use super::*;

    #[test]
    fn card_context_renders_card_template_before_auxiliary_input() {
        // 辅助阶段路径：人物卡字段与世界书条目在进构思/评审上下文前先跑模板渲染。
        let card = gorp_core::card::parse_card(json!({
            "name": "艾琳",
            "description": "<%= charName %> 是一名游侠",
            "character_book": {
                "entries": [{"keys": [], "constant": true, "content": "据点：<%= charName %> 的小屋"}]
            }
        }))
        .unwrap();
        let context = card_context(&card);
        assert!(context.contains("艾琳 是一名游侠"));
        assert!(context.contains("据点：艾琳 的小屋"));
        assert!(!context.contains("<%"));
    }
}

/// 构思 / 正文工具预算的端到端回归：用本地假 HTTP 模型（OpenAI SSE）驱动真实的
/// [`crate::agent::run`] 工具循环，验证本地 20 次上限、超额回灌 LOCAL_SPENT、
/// 构思与正文独立计数，以及联网调用不占本地额度。
#[cfg(test)]
mod budget_loop_tests {
    use super::*;
    use crate::agent::{self, AgentTool, ToolDispatcher, ToolKind};
    use crate::webtools::WebSearchRuntime;
    use gorp_core::model::{ModelConfig, ToolSpec};
    use gorp_core::toolbudget::{ToolBudget, ToolFlags, LOCAL_CALLS, LOCAL_SPENT};
    use serde_json::{json, Value};
    use std::future::Future;
    use std::pin::Pin;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::{Arc, Mutex};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    type Handler = Arc<dyn Fn(&str, &Value) -> String + Send + Sync>;
    type RecordedRequests = Arc<Mutex<Vec<(String, Value)>>>;

    /// 起一个本地假 HTTP 服务：`/v1/chat/completions` 回模型 SSE，其余路径回检索 JSON。
    /// 返回基础地址和已收到的请求（路径 + body），用来断言模型每轮看到的工具。
    fn spawn_server(handler: Handler) -> (String, RecordedRequests) {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        listener.set_nonblocking(true).unwrap();
        let address = listener.local_addr().unwrap();
        let requests = Arc::new(Mutex::new(Vec::new()));
        let recorded = requests.clone();
        tokio::spawn(async move {
            let listener = tokio::net::TcpListener::from_std(listener).unwrap();
            loop {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                let (path, body) = read_request(&mut socket).await;
                recorded.lock().unwrap().push((path.clone(), body.clone()));
                let response = handler(&path, &body);
                let content_type = if path.starts_with("/v1") {
                    "text/event-stream"
                } else {
                    "application/json"
                };
                let http = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{response}",
                    response.len()
                );
                let _ = socket.write_all(http.as_bytes()).await;
            }
        });
        (format!("http://{address}"), requests)
    }

    async fn read_request(socket: &mut tokio::net::TcpStream) -> (String, Value) {
        let mut buffer: Vec<u8> = Vec::new();
        let mut chunk = [0u8; 8192];
        loop {
            if let Some(end) = buffer.windows(4).position(|window| window == b"\r\n\r\n") {
                let head = String::from_utf8_lossy(&buffer[..end]).into_owned();
                let length = head
                    .lines()
                    .find_map(|line| {
                        let (key, value) = line.split_once(':')?;
                        key.eq_ignore_ascii_case("content-length")
                            .then(|| value.trim().parse::<usize>().ok())
                            .flatten()
                    })
                    .unwrap_or(0);
                while buffer.len() < end + 4 + length {
                    let read = socket.read(&mut chunk).await.unwrap_or(0);
                    if read == 0 {
                        break;
                    }
                    buffer.extend_from_slice(&chunk[..read]);
                }
                let body_start = end + 4;
                let body_end = (body_start + length).min(buffer.len());
                let path = head
                    .lines()
                    .next()
                    .and_then(|line| line.split_whitespace().nth(1))
                    .unwrap_or("/")
                    .to_owned();
                let body = if body_end > body_start {
                    serde_json::from_slice(&buffer[body_start..body_end]).unwrap_or(Value::Null)
                } else {
                    Value::Null
                };
                return (path, body);
            }
            let read = socket.read(&mut chunk).await.unwrap_or(0);
            if read == 0 {
                break;
            }
            buffer.extend_from_slice(&chunk[..read]);
        }
        (String::new(), Value::Null)
    }

    fn sse(events: &[Value]) -> String {
        let mut out = String::new();
        for event in events {
            out.push_str("data: ");
            out.push_str(&event.to_string());
            out.push_str("\n\n");
        }
        out.push_str("data: [DONE]\n\n");
        out
    }

    fn text_reply(text: &str) -> String {
        sse(&[json!({"choices":[{"delta":{"content":text}}]})])
    }

    fn calls_reply(calls: &[(&str, Value)]) -> String {
        let tool_calls: Vec<Value> = calls
            .iter()
            .enumerate()
            .map(|(index, (name, arguments))| {
                json!({
                    "index": index,
                    "id": format!("call_{index}"),
                    "function": {"name": name, "arguments": arguments.to_string()},
                })
            })
            .collect();
        sse(&[json!({"choices":[{"delta":{"tool_calls":tool_calls}}]})])
    }

    fn config(base: &str) -> ModelConfig {
        ModelConfig {
            kind: "openai".into(),
            endpoint: format!("{base}/v1"),
            model: "fake".into(),
            api_key: String::new(),
            temperature: 0.4,
            max_tokens: 200,
            ..Default::default()
        }
    }

    fn tool(name: &str, kind: ToolKind, flags: ToolFlags) -> AgentTool {
        AgentTool {
            spec: ToolSpec {
                name: name.into(),
                description: name.into(),
                parameters: json!({"type": "object", "properties": {}}),
            },
            kind,
            flags,
        }
    }

    struct FakeDispatcher {
        local_hits: Arc<AtomicUsize>,
        web_endpoint: String,
    }

    impl FakeDispatcher {
        fn new(web_endpoint: impl Into<String>) -> (Self, Arc<AtomicUsize>) {
            let hits = Arc::new(AtomicUsize::new(0));
            (
                Self {
                    local_hits: hits.clone(),
                    web_endpoint: web_endpoint.into(),
                },
                hits,
            )
        }
    }

    impl ToolDispatcher for FakeDispatcher {
        fn plugin_tool<'a>(
            &'a self,
            _plugin_id: &str,
            _tool_name: &str,
            _args: &Value,
            _chat_id: &str,
        ) -> Pin<Box<dyn Future<Output = String> + Send + 'a>> {
            Box::pin(async { "插件结果".to_owned() })
        }

        fn roll_dice(&self, _expression: &str) -> String {
            "1d20=12".to_owned()
        }

        fn list_book(&self, _args: &Value) -> String {
            "目录".to_owned()
        }

        fn read_entries(&self, _args: &Value) -> String {
            "条目".to_owned()
        }

        fn search_book(&self, _args: &Value) -> String {
            "命中".to_owned()
        }

        fn read_variables(&self, _args: &Value) -> String {
            self.local_hits.fetch_add(1, Ordering::SeqCst);
            "变量".to_owned()
        }

        fn recall_history(&self, _args: &Value) -> String {
            self.local_hits.fetch_add(1, Ordering::SeqCst);
            "历史".to_owned()
        }

        fn web_search_runtime(&self) -> WebSearchRuntime {
            WebSearchRuntime {
                endpoint: self.web_endpoint.clone(),
                ..Default::default()
            }
        }
    }

    fn tool_names(body: &Value) -> Vec<String> {
        body.get("tools")
            .and_then(Value::as_array)
            .map(|tools| {
                tools
                    .iter()
                    .filter_map(|tool| tool.pointer("/function/name").and_then(Value::as_str))
                    .map(str::to_owned)
                    .collect()
            })
            .unwrap_or_default()
    }

    fn tool_results(body: &Value) -> Vec<String> {
        body.get("messages")
            .and_then(Value::as_array)
            .map(|messages| {
                messages
                    .iter()
                    .filter(|message| message.get("role").and_then(Value::as_str) == Some("tool"))
                    .filter_map(|message| message.get("content").and_then(Value::as_str))
                    .map(str::to_owned)
                    .collect()
            })
            .unwrap_or_default()
    }

    /// 正文路径：ToolBudget::write() 下第 21 次本地调用回灌 LOCAL_SPENT，额度用尽后工具从 offer 剔除。
    #[tokio::test]
    async fn write_path_caps_local_calls_at_twenty() {
        let round = Arc::new(AtomicUsize::new(0));
        let counter = round.clone();
        let (base, requests) = spawn_server(Arc::new(move |path, _body| {
            if !path.starts_with("/v1") {
                return String::new();
            }
            if counter.fetch_add(1, Ordering::SeqCst) == 0 {
                let pairs: Vec<(&str, Value)> = (0..=LOCAL_CALLS as usize)
                    .map(|index| ("read_variables", json!({"path": format!("v{index}")})))
                    .collect();
                calls_reply(&pairs)
            } else {
                text_reply("构思完成")
            }
        }));
        let (dispatcher, _hits) = FakeDispatcher::new("");
        let tools = vec![
            tool(
                "read_variables",
                ToolKind::ReadVariables,
                ToolFlags::local(),
            ),
            tool("roll_dice", ToolKind::RollDice, ToolFlags::other()),
        ];
        let outcome = agent::run(
            &config(&base),
            &[PromptMessage::user("写正文")],
            &tools,
            ToolBudget::write(),
            CancellationToken::new(),
            &dispatcher,
            "chat-write",
            |_| {},
        )
        .await
        .unwrap();

        let requests = requests.lock().unwrap();
        let model_requests: Vec<&Value> = requests
            .iter()
            .filter(|(path, _)| path.starts_with("/v1"))
            .map(|(_, body)| body)
            .collect();
        assert_eq!(model_requests.len(), 2);
        assert!(tool_names(model_requests[0]).contains(&"read_variables".to_owned()));
        assert!(!tool_names(model_requests[1]).contains(&"read_variables".to_owned()));
        assert_eq!(outcome.tool_calls, LOCAL_CALLS + 1);
        let results = tool_results(model_requests[1]);
        assert_eq!(results.len(), (LOCAL_CALLS + 1) as usize);
        assert!(results[..LOCAL_CALLS as usize]
            .iter()
            .all(|text| text == "变量"));
        assert_eq!(results[LOCAL_CALLS as usize], LOCAL_SPENT);
    }

    /// 构思路径：run_plan_agent 用独立的 ToolBudget::plan()，同样 20 次上限与明确文案；
    /// 构思用尽后正文的新预算仍能调用本地工具。
    #[tokio::test]
    async fn plan_path_caps_local_calls_at_twenty_and_write_stays_independent() {
        let round = Arc::new(AtomicUsize::new(0));
        let counter = round.clone();
        let (base, requests) = spawn_server(Arc::new(move |path, _body| {
            if !path.starts_with("/v1") {
                return String::new();
            }
            if counter.fetch_add(1, Ordering::SeqCst) == 0 {
                let pairs: Vec<(&str, Value)> = (0..=LOCAL_CALLS as usize)
                    .map(|index| ("read_variables", json!({"path": format!("v{index}")})))
                    .collect();
                calls_reply(&pairs)
            } else {
                text_reply("构思完成")
            }
        }));
        let (dispatcher, hits) = FakeDispatcher::new("");
        let tools = vec![
            tool(
                "read_variables",
                ToolKind::ReadVariables,
                ToolFlags::local(),
            ),
            tool("roll_dice", ToolKind::RollDice, ToolFlags::other()),
        ];
        let outcome = run_plan_agent(
            &config(&base),
            &[PromptMessage::user("构思下一段")],
            &tools,
            &dispatcher,
            "chat-plan",
        )
        .await
        .unwrap();

        let requests = requests.lock().unwrap();
        let model_requests: Vec<&Value> = requests
            .iter()
            .filter(|(path, _)| path.starts_with("/v1"))
            .map(|(_, body)| body)
            .collect();
        assert_eq!(model_requests.len(), 2);
        assert!(tool_names(model_requests[0]).contains(&"read_variables".to_owned()));
        assert!(!tool_names(model_requests[1]).contains(&"read_variables".to_owned()));
        assert_eq!(outcome.tool_calls, LOCAL_CALLS + 1);
        let results = tool_results(model_requests[1]);
        assert_eq!(results[LOCAL_CALLS as usize], LOCAL_SPENT);
        assert_eq!(hits.load(Ordering::SeqCst), LOCAL_CALLS as usize);

        // 构思预算用尽不影响正文预算：新实例 locals 从 0 起算。
        let write = ToolBudget::write();
        assert!(write.open(ToolFlags::local()));
        assert_eq!(write.locals, 0);
        assert!(ToolBudget::plan().local_calls == Some(LOCAL_CALLS));
    }

    /// 联网路径：web_search 计入 other，不占本地额度；连打 25 次后本地工具仍开放且可执行。
    #[tokio::test]
    async fn web_path_does_not_consume_local_quota() {
        let round = Arc::new(AtomicUsize::new(0));
        let counter = round.clone();
        let search_hits = Arc::new(AtomicUsize::new(0));
        let hits = search_hits.clone();
        let (base, requests) = spawn_server(Arc::new(move |path, _body| {
            if !path.starts_with("/v1") {
                hits.fetch_add(1, Ordering::SeqCst);
                return json!({"results": [{"title": "资料", "url": "https://example.com/a", "snippet": "摘要"}]})
                    .to_string();
            }
            match counter.fetch_add(1, Ordering::SeqCst) {
                0 => {
                    let pairs: Vec<(&str, Value)> = (0..25)
                        .map(|index| ("web_search", json!({"query": format!("问题{index}")})))
                        .collect();
                    calls_reply(&pairs)
                }
                1 => calls_reply(&[("read_variables", json!({"path": ""}))]),
                _ => text_reply("构思完成"),
            }
        }));
        let (dispatcher, local_hits) = FakeDispatcher::new(format!("{base}/search"));
        let tools = vec![
            tool("web_search", ToolKind::WebSearch, ToolFlags::other()),
            tool(
                "read_variables",
                ToolKind::ReadVariables,
                ToolFlags::local(),
            ),
        ];
        let outcome = run_plan_agent(
            &config(&base),
            &[PromptMessage::user("构思下一段")],
            &tools,
            &dispatcher,
            "chat-web",
        )
        .await
        .unwrap();

        assert_eq!(search_hits.load(Ordering::SeqCst), 25);
        assert_eq!(local_hits.load(Ordering::SeqCst), 1);
        assert_eq!(outcome.tool_calls, 26);
        let requests = requests.lock().unwrap();
        let model_requests: Vec<&Value> = requests
            .iter()
            .filter(|(path, _)| path.starts_with("/v1"))
            .map(|(_, body)| body)
            .collect();
        assert_eq!(model_requests.len(), 3);
        // 25 次联网后，本地工具仍在本轮 offer 里（未被联网消耗）。
        assert!(tool_names(model_requests[1]).contains(&"read_variables".to_owned()));
        assert!(tool_names(model_requests[2]).contains(&"read_variables".to_owned()));
    }

    #[tokio::test]
    async fn edit_message_and_recompute_rejects_non_last_floor() {
        let dir = tempfile::tempdir().unwrap();
        let store = gorp_core::Store::open(dir.path()).unwrap();
        let card = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {"name": "艾琳", "first_mes": "开场"}
            }))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "一").unwrap();
        let a1 = store.commit_assistant(&chat.id, "初版一", None).unwrap();
        store.append_user(&chat.id, "二").unwrap();
        let _a2 = store.commit_assistant(&chat.id, "初版二", None).unwrap();

        let err = super::edit_message_and_recompute_with_configs(
            &store, &chat.id, a1.id, "改一", None, None,
        )
        .await
        .unwrap_err();
        assert!(err.contains("最后一楼"));
        let msgs = store.all_messages(&chat.id).unwrap();
        assert_eq!(msgs[2].content, "初版一");
    }

    #[tokio::test]
    async fn edit_message_and_recompute_inline_resets_previous_state_without_compounding() {
        let dir = tempfile::tempdir().unwrap();
        let store = gorp_core::Store::open(dir.path()).unwrap();
        let sheet = gorp_core::sheets::empty_sheet("actors", "角色表");
        store
            .doc_put(
                crate::features::SHEET_KIND,
                "测试表",
                "测试表",
                &serde_json::to_string(&vec![sheet]).unwrap(),
            )
            .unwrap();
        store.set_setting("active_sheet", Some("测试表")).unwrap();

        let card = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {
                    "name": "艾琳",
                    "first_mes": "开场<initvar>{\"hp\": 100}</initvar>"
                }
            }))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "回合一").unwrap();
        let a1 = store
            .commit_assistant_with_variables(
                &chat.id,
                "一楼正文",
                Some(r#"{"stat_data":{"hp":100}}"#),
                None,
            )
            .unwrap();

        let mut base_row = std::collections::BTreeMap::new();
        base_row.insert("row_id".into(), "1".into());
        base_row.insert("内容".into(), "正常".into());
        let mut base_tables = TableData::new();
        base_tables.insert("actors".into(), vec![base_row]);

        store.append_user(&chat.id, "回合二").unwrap();
        // 先写入一条带旧累加错误状态的第2轮（hp=110，表被改成「旧错表」）
        let a2 = store
            .commit_assistant_with_variables(
                &chat.id,
                "二楼旧版",
                Some(r#"{"stat_data":{"hp":110}}"#),
                None,
            )
            .unwrap();

        let mut stale_row = std::collections::BTreeMap::new();
        stale_row.insert("row_id".into(), "1".into());
        stale_row.insert("内容".into(), "旧错状态".into());
        let mut stale_tables = TableData::new();
        stale_tables.insert("actors".into(), vec![stale_row]);

        let mut mem = crate::features::load_memory(&store, &chat.id).unwrap();
        mem.put_tables_with_filled(a1.id, base_tables, vec!["角色表".into()]);
        mem.put_tables_with_filled(a2.id, stale_tables, vec!["角色表".into()]);
        crate::features::save_memory(&store, &chat.id, &mem).unwrap();

        let edited = concat!(
            "二楼修订版。\n",
            "<UpdateVariable><JSONPatch>[{\"op\":\"delta\",\"path\":\"/hp\",\"value\":-15}]</JSONPatch></UpdateVariable>\n",
            "<tableEdit>UPDATE actors SET 内容='受伤' WHERE row_id=1;</tableEdit>"
        );
        let updated = super::edit_message_and_recompute_with_configs(
            &store, &chat.id, a2.id, edited, None, None,
        )
        .await
        .unwrap();

        assert_eq!(updated.content, "二楼修订版。");
        let vars: Value = serde_json::from_str(updated.variables.as_deref().unwrap()).unwrap();
        // 必须从上一楼 base_stat (100) 起算 100 + (-15) = 85，而非拿本楼旧的 110 起算！
        assert_eq!(vars["stat_data"]["hp"], 85);

        let after_mem = crate::features::load_memory(&store, &chat.id).unwrap();
        assert_eq!(after_mem.latest_tables()["actors"][0]["内容"], "受伤");
        assert_eq!(after_mem.tables.last().unwrap().at, a2.id);
    }

    #[tokio::test]
    async fn edit_message_and_recompute_uses_llm_when_no_inline_blocks() {
        let dir = tempfile::tempdir().unwrap();
        let store = gorp_core::Store::open(dir.path()).unwrap();
        let sheet = gorp_core::sheets::empty_sheet("actors", "角色表");
        store
            .doc_put(
                crate::features::SHEET_KIND,
                "心情表",
                "心情表",
                &serde_json::to_string(&vec![sheet]).unwrap(),
            )
            .unwrap();
        store.set_setting("active_sheet", Some("心情表")).unwrap();

        let card = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {
                    "name": "艾琳",
                    "first_mes": "开场<initvar>{\"hp\": 50}</initvar>",
                    "character_book": {
                        "entries": [{
                            "id": 1,
                            "comment": "[mvu_update] 更新规则",
                            "content": "受伤扣血",
                            "enabled": true
                        }]
                    }
                }
            }))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "一").unwrap();
        let a1 = store
            .commit_assistant_with_variables(
                &chat.id,
                "一楼",
                Some(r#"{"stat_data":{"hp":50}}"#),
                None,
            )
            .unwrap();
        let mut row1 = std::collections::BTreeMap::new();
        row1.insert("row_id".into(), "1".into());
        row1.insert("内容".into(), "平静".into());
        let mut t1 = TableData::new();
        t1.insert("actors".into(), vec![row1]);
        let mut mem = crate::features::load_memory(&store, &chat.id).unwrap();
        mem.put_tables_with_filled(a1.id, t1, vec!["角色表".into()]);
        crate::features::save_memory(&store, &chat.id, &mem).unwrap();

        store.append_user(&chat.id, "二").unwrap();
        let a2 = store
            .commit_assistant_with_variables(
                &chat.id,
                "旧二楼",
                Some(r#"{"stat_data":{"hp":20}}"#),
                None,
            )
            .unwrap();
        let mut stale = std::collections::BTreeMap::new();
        stale.insert("row_id".into(), "1".into());
        stale.insert("内容".into(), "旧错心情".into());
        let mut t2 = TableData::new();
        t2.insert("actors".into(), vec![stale]);
        mem.put_tables_with_filled(a2.id, t2, vec!["角色表".into()]);
        crate::features::save_memory(&store, &chat.id, &mem).unwrap();

        let (base, requests) = spawn_server(Arc::new(move |_path, body| {
            let text = body.to_string();
            if text.contains("JSONPatch") || text.contains("人物卡变量更新规则") {
                text_reply(r#"[{"op":"delta","path":"/hp","value":-5}]"#)
            } else {
                text_reply("UPDATE actors SET 内容='欣喜' WHERE row_id=1;")
            }
        }));
        let cfg = config(&base);
        let updated = super::edit_message_and_recompute_with_configs(
            &store,
            &chat.id,
            a2.id,
            "新二楼：艾琳露出了微笑。",
            Some(&cfg),
            Some(&cfg),
        )
        .await
        .unwrap();

        assert_eq!(updated.content, "新二楼：艾琳露出了微笑。");
        let vars: Value = serde_json::from_str(updated.variables.as_deref().unwrap()).unwrap();
        assert_eq!(vars["stat_data"]["hp"], 45);
        let after_mem = crate::features::load_memory(&store, &chat.id).unwrap();
        assert_eq!(after_mem.latest_tables()["actors"][0]["内容"], "欣喜");
        // 检查送去填表的基线确实是上一楼「平静」，而不是旧错「旧错心情」。
        let reqs = requests.lock().unwrap();
        assert_eq!(reqs.len(), 2);
        assert!(reqs[1].1.to_string().contains("平静"));
        assert!(!reqs[1].1.to_string().contains("旧错心情"));
    }

    #[tokio::test]
    async fn distill_writing_skill_with_config_parses_distilled_json() {
        let (base, requests) = spawn_server(Arc::new(|_path, _body| {
            text_reply(
                r#"```json
{"name":"雨夜白描","description":"用于潮湿孤寂的开场与独白；不用于多人快节奏打斗。","body":"- 多用短句与环境声效\n- 情绪藏在动作里"}
```"#,
            )
        }));
        let cfg = config(&base);
        let skill = super::distill_writing_skill_with_config(
            &cfg,
            "雨敲着铁皮屋檐，他把火机按灭。",
            Some("突出节制"),
            "write",
        )
        .await
        .unwrap();
        assert_eq!(skill.name, "雨夜白描");
        assert_eq!(skill.stage, "write");
        assert!(!skill.builtin);
        assert!(skill.body.contains("环境声效"));
        let reqs = requests.lock().unwrap();
        assert_eq!(reqs.len(), 1);
        assert!(reqs[0].1.to_string().contains("突出节制"));
    }

    #[test]
    fn story_script_prompt_advance_seek_and_rewind_match_kotlin_semantics() {
        let dir = tempfile::tempdir().unwrap();
        let store = gorp_core::Store::open(dir.path()).unwrap();
        let card = store
            .import_card(json!({"spec":"chara_card_v2","data":{"name":"艾琳","first_mes":"开场"}}))
            .unwrap();
        let script_body = (0..10)
            .map(|i| format!("第{i}幕：{}", "情节".repeat(300)))
            .collect::<Vec<_>>()
            .join("\n");
        let saved_name = store
            .story_scripts()
            .import("迷雾车站.txt", &script_body)
            .unwrap();
        let mut settings = CardSettings {
            script: Some(saved_name.clone()),
            script_step: Some(800),
            ..Default::default()
        };
        store.save_card_settings(&card.id, &settings).unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();

        let m1 = store.commit_assistant(&chat.id, "一楼", None).unwrap();
        let mem0 = crate::features::load_memory(&store, &chat.id).unwrap();
        let note0 = super::script_prompt_note(&store, &settings, &mem0).unwrap();
        assert!(note0.contains("进度 0%"));
        assert!(note0.contains("<script>"));

        super::advance_story_script(&store, &chat.id, &settings, m1.id);
        let state1 = super::build_chat_script_state(&store, &chat.id)
            .unwrap()
            .unwrap();
        assert!(state1.offset >= 800);
        assert!(state1.chunks.len() >= 2);

        // 停用 plugin_script 时不注入也不推进。
        store.set_setting("plugin_script", Some("false")).unwrap();
        let mem1 = crate::features::load_memory(&store, &chat.id).unwrap();
        assert!(super::script_prompt_note(&store, &settings, &mem1).is_none());
        store.set_setting("plugin_script", Some("true")).unwrap();

        // 第二楼再推进，然后删掉第二楼验证脚本进度回退。
        store.append_user(&chat.id, "继续").unwrap();
        let m2 = store.commit_assistant(&chat.id, "二楼", None).unwrap();
        super::advance_story_script(&store, &chat.id, &settings, m2.id);
        let state2 = super::build_chat_script_state(&store, &chat.id)
            .unwrap()
            .unwrap();
        assert!(state2.offset > state1.offset);

        store.delete_messages_after(&chat.id, m1.seq).unwrap();
        let state_rewound = super::build_chat_script_state(&store, &chat.id)
            .unwrap()
            .unwrap();
        assert_eq!(state_rewound.offset, state1.offset);

        // seek_chat_script 重设进度并按上限钳制 step。
        settings.script_step = Some(99999);
        assert_eq!(settings.script_step(), 6000);
    }
}
