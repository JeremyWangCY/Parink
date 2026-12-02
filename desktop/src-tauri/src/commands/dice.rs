use parink_core::sheets::Sheet;
use serde_json::Value;
use tauri::{AppHandle, State};

use super::generate::emit;
use super::stringify;
use crate::AppState;

pub(crate) fn check_note(sheets: &[Sheet]) -> String {
    let attrs = crate::extras::check_attributes(sheets);
    let attr_list = attrs.join("、");
    format!(
        "【检定】本轮检定已开启（COC 1d100：普通 ≤目标值，困难 ≤目标值/2，极难 ≤目标值/5；属性：{attr_list}）。\n\
         - 只有结果有悬念、有风险或与人对抗时才检定；稳稳能做到的日常举动不要检定。\n\
         - 若当前工具列表包含 `roll_dice`，写到需要判定成败的关键动作前**优先调用 `roll_dice(expression=\"1d100\")` 获取真实骰点**，再严格按真实成败结果书写本轮后续剧情（大失败必须落实严重受挫，绝不强行圆成成功）。\n\
         - 若无掷骰工具，则在对应位置单独写一行 `<check 属性=力量 DC=60 难度=普通>`，由程序落楼前真实掷骰并替换进正文，不要自报骰点。"
    )
}

/// 掷一条模型写出的检定标签（COC 1d100，对齐 Kotlin `CheckRoller`），结果落进现有 dice 文档存储。
fn roll_check_tag(
    store: &parink_core::Store,
    chat_id: &str,
    tag: &crate::extras::CheckTag,
) -> Result<parink_core::dice::CheckOutcome, String> {
    if let Some(error) = &tag.error {
        return Err(error.clone());
    }
    let target = tag.target.unwrap_or(0);
    let roll = parink_core::dice::roll("1d100").map_err(stringify)?;
    let outcome = parink_core::dice::check_outcome(
        &tag.attribute,
        roll.total,
        roll.modifier,
        target,
        &tag.difficulty,
    )
    .map_err(stringify)?;
    let success = !matches!(
        outcome.tier,
        parink_core::dice::Tier::Failure | parink_core::dice::Tier::CriticalFailure
    );
    let margin = outcome.threshold - outcome.roll - outcome.modifier;
    let id = uuid::Uuid::new_v4().to_string();
    let data = serde_json::json!({
        "chatId": chat_id,
        "kind": "check",
        "attribute": tag.attribute,
        "roll": outcome.roll,
        "modifier": outcome.modifier,
        "target": outcome.target,
        "threshold": outcome.threshold,
        "difficulty": tag.difficulty,
        "tier": outcome.tier.label(),
        "grade": outcome.grade.map(|grade| grade.label()),
        "success": success,
        "margin": margin,
        "mode": tag.mode,
        "at": parink_core::now_millis(),
    });
    store
        .doc_put("dice", &id, "1d100", &data.to_string())
        .map_err(stringify)?;
    Ok(outcome)
}

/// 解析正文里的 `<check>` 行并逐条掷骰落库；原位替换成可读结果。
/// 关闭开关时整段剥掉标签；解析不了/未闭合的脏标签也剥掉，只留能解析的结果文本。
pub(super) fn process_checks(
    store: &parink_core::Store,
    app: &AppHandle,
    chat_id: &str,
    generation_id: &str,
    text: &str,
    enabled: bool,
) -> String {
    if !enabled {
        return crate::extras::strip_check_tags(text);
    }
    let tags = crate::extras::parse_check_tags(text);
    let mut out = text.to_owned();
    for tag in tags {
        let replacement = match roll_check_tag(store, chat_id, &tag) {
            Ok(outcome) => outcome.text,
            Err(error) => {
                if tag.error.is_none() {
                    emit(
                        app,
                        chat_id,
                        generation_id,
                        "error",
                        "",
                        Some(format!("检定掷骰失败（{}）：{error}", tag.attribute)),
                    );
                }
                // 脏标签不留裸文本：剥掉原位标签，正文其余部分保留。
                String::new()
            }
        };
        out = out.replace(&tag.raw, &replacement);
    }
    // 兜底：剥掉解析器没覆盖到的未闭合/残留标签。
    // 替换产生的空标签位置可能留下多余空行，交给上游正文；仅返回剥离结果。
    crate::extras::strip_check_tags(&out)
}

#[tauri::command]
pub fn roll_dice(
    chat_id: String,
    expression: String,
    state: State<'_, AppState>,
) -> Result<Value, String> {
    let result = parink_core::dice::roll(&expression).map_err(stringify)?;
    let id = uuid::Uuid::new_v4().to_string();
    let data = serde_json::json!({
        "chatId": chat_id,
        "expression": result.expression,
        "total": result.total,
        "rolls": result.rolls,
        "kept": result.kept,
        "modifier": result.modifier,
        "at": parink_core::now_millis(),
    });
    state
        .store
        .doc_put("dice", &id, &result.expression, &data.to_string())
        .map_err(stringify)?;
    Ok(data)
}

#[tauri::command]
pub fn dice_log(chat_id: String, state: State<'_, AppState>) -> Result<Vec<Value>, String> {
    let docs = state.store.doc_list("dice").map_err(stringify)?;
    let mut out = Vec::new();
    for doc in docs {
        if let Some(text) = state.store.doc_get("dice", &doc.id).map_err(stringify)? {
            if let Ok(value) = serde_json::from_str::<Value>(&text) {
                if value.get("chatId").and_then(Value::as_str) == Some(chat_id.as_str()) {
                    out.push(value);
                }
            }
        }
    }
    out.sort_by_key(|value| {
        std::cmp::Reverse(value.get("at").and_then(Value::as_i64).unwrap_or(0))
    });
    out.truncate(50);
    Ok(out)
}

pub(crate) fn dice_prompt_note(
    store: &parink_core::Store,
    dice: &parink_core::acu_dice::DiceService,
    chat_id: &str,
) -> Option<String> {
    if store.setting("plugin_dice").ok().flatten().as_deref() == Some("false") {
        return None;
    }
    dice.prompt_note(chat_id)
}
