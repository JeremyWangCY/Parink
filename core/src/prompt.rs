use std::collections::HashSet;

use crate::model::{CharacterBook, CharacterCard, Message, PromptMessage, WorldEntry};
use crate::worldbook;

/// 对齐 Kotlin `Stages.fitBudget` 的默认字符预算（48000 字符）。
pub const DEFAULT_CHAR_BUDGET: usize = 48_000;

/// Build model input from the persisted history. Display pagination is deliberately absent here;
/// history is first reduced to the recent window and character budget by [`trim_history`].
pub fn build_prompt(
    card: &CharacterCard,
    history: &[Message],
    user_name: &str,
) -> Vec<PromptMessage> {
    let history = trim_history(history, 0, DEFAULT_CHAR_BUDGET);
    let mut system = Vec::new();
    let instructions = if card.system_prompt.trim().is_empty() {
        "你正在参与一场高质量的角色扮演。保持人物性格、时间线和叙事风格一致，不代替用户行动。"
    } else {
        &card.system_prompt
    };
    system.push(instructions.to_owned());
    for (title, content) in [
        ("角色描述", &card.description),
        ("性格", &card.personality),
        ("场景", &card.scenario),
        ("对话示例", &card.mes_example),
    ] {
        if !content.trim().is_empty() {
            system.push(format!("【{title}】\n{content}"));
        }
    }
    let active = active_worldbook(card, &history);
    let rendered_entries = render_active_entries(card, &active, &history, user_name);
    system.extend(
        rendered_entries
            .iter()
            .filter(|(_, after)| !after)
            .map(|(content, _)| content.clone()),
    );
    let mut result = vec![PromptMessage::system(render(
        &system.join("\n\n"),
        &card.name,
        user_name,
    ))];
    result.extend(
        history
            .iter()
            .filter(|message| !message.content.trim().is_empty())
            .map(|message| {
                let content = render(&message.content, &card.name, user_name);
                if message.role == "user" {
                    PromptMessage::user(content)
                } else {
                    PromptMessage::assistant(content)
                }
            }),
    );
    let mut footer = rendered_entries
        .into_iter()
        .filter(|(_, after)| *after)
        .map(|(content, _)| content)
        .collect::<Vec<_>>();
    if !card.post_history_instructions.trim().is_empty() {
        footer.push(card.post_history_instructions.clone());
    }
    if !footer.is_empty() {
        result.push(PromptMessage::system(render(
            &footer.join("\n\n"),
            &card.name,
            user_name,
        )));
    }
    result
}

/// 书页条目在注入提示词前先跑 EJS 模板渲染（对齐 Kotlin 书页注入路径）；失败降级为原文，
/// 不中断提示词组装。setvar 只进本次任务内存副本、不落盘；activewi 仅作只读参考编号。
fn render_active_entries(
    card: &CharacterCard,
    active: &[(&WorldEntry, bool)],
    history: &[Message],
    user_name: &str,
) -> Vec<(String, bool)> {
    let mut context = crate::ejs::EjsContext::new(user_name, &card.name);
    context.card = [
        ("name", card.name.as_str()),
        ("description", card.description.as_str()),
        ("personality", card.personality.as_str()),
        ("scenario", card.scenario.as_str()),
    ]
    .into_iter()
    .map(|(key, value)| (key.to_owned(), value.to_owned()))
    .collect();
    context.entries = active
        .iter()
        .map(|entry| crate::ejs::EjsEntry {
            uid: entry.0.id.unwrap_or_default(),
            comment: entry.0.comment.clone(),
            content: entry.0.content.clone(),
        })
        .collect();
    context.history = history
        .iter()
        .map(|message| crate::ejs::EjsMessage {
            role: message.role.clone(),
            text: message.content.clone(),
        })
        .collect();

    let texts: Vec<(String, String)> = active
        .iter()
        .enumerate()
        .map(|(index, (entry, _))| (format!("wi:{index}"), entry.content.clone()))
        .collect();
    let result = crate::ejs::render(&texts, &mut context);

    active
        .iter()
        .enumerate()
        .map(|(index, (entry, after))| {
            let id = format!("wi:{index}");
            let rendered = result
                .texts
                .get(&id)
                .cloned()
                .unwrap_or_else(|| entry.content.clone());
            // 子集覆盖不了的模板按失败降级为原文，不把 `<% ... %>` 标签交给模型。
            let rendered = if result.failed.contains(&id) {
                entry.content.clone()
            } else {
                rendered
            };
            (rendered, *after)
        })
        .collect()
}

/// 先按窗口取最近 `window` 层（一层 = user + assistant 成对；末尾不完整的一层也保留），
/// 再按字符预算从最早处整层裁掉。空内容楼层跳过；最后一层与首楼开场白不会被预算裁掉。
/// `window == 0` 表示不限制层数。
pub fn trim_history(history: &[Message], window: u32, char_budget: usize) -> Vec<Message> {
    let non_empty: Vec<&Message> = history
        .iter()
        .filter(|message| !message.content.trim().is_empty())
        .collect();
    if non_empty.is_empty() {
        return Vec::new();
    }

    // 分层：遇到 user 开新层；首条非 user（如 opening）自成第一层。
    let mut layer_starts: Vec<usize> = Vec::new();
    for (index, message) in non_empty.iter().enumerate() {
        if message.role == "user" || layer_starts.is_empty() {
            layer_starts.push(index);
        }
    }
    layer_starts.push(non_empty.len());
    let mut layers: Vec<Vec<&Message>> = (0..layer_starts.len() - 1)
        .map(|layer| non_empty[layer_starts[layer]..layer_starts[layer + 1]].to_vec())
        .collect();

    // 窗口裁剪：只保留最近 window 层。
    if window > 0 && layers.len() > window as usize {
        let drop_count = layers.len() - window as usize;
        layers.drain(0..drop_count);
    }

    // 字符预算：从最早整层裁起，绝不从层中间截断。
    let layer_chars: Vec<usize> = layers
        .iter()
        .map(|layer| {
            layer
                .iter()
                .map(|message| message.content.chars().count())
                .sum()
        })
        .collect();
    let total: usize = layer_chars.iter().sum();
    if total > char_budget && layers.len() > 1 {
        let opening_protected = layers
            .first()
            .map(|layer| layer.iter().any(|message| message.role == "opening"))
            .unwrap_or(false);
        let mut dropped = 0usize;
        let mut remaining = total;
        while remaining > char_budget && layers.len() - dropped > 1 {
            // 最后一层永不裁；首楼 opening 在预算内时也保留。
            if opening_protected && dropped == 0 && layers.len() - dropped == 2 {
                break;
            }
            remaining -= layer_chars[dropped];
            dropped += 1;
        }
        layers.drain(0..dropped);
    }

    layers.into_iter().flatten().cloned().collect()
}

fn active_worldbook<'a>(
    card: &'a CharacterCard,
    history: &[Message],
) -> Vec<(&'a WorldEntry, bool)> {
    let Some(book) = &card.book else {
        return Vec::new();
    };
    let scan_depth = book.scan_depth.max(0) as usize;
    let mut scan = history
        .iter()
        .rev()
        .take(scan_depth)
        .map(|message| message.content.as_str())
        .collect::<Vec<_>>()
        .join("\n")
        .to_lowercase();
    let mut active: Vec<usize> = Vec::new();
    for _ in 0..if book.recursive { 8 } else { 1 } {
        let previous = active.len();
        for (index, entry) in book.entries.iter().enumerate() {
            if active.contains(&index) || !entry.enabled {
                continue;
            }
            let primary = entry.constant
                || entry.keys.is_empty()
                || entry.keys.iter().any(|key| contains_key(&scan, key));
            let secondary = !entry.selective
                || entry.secondary_keys.is_empty()
                || entry
                    .secondary_keys
                    .iter()
                    .any(|key| contains_key(&scan, key));
            if primary && secondary {
                active.push(index);
                scan.push('\n');
                scan.push_str(&entry.content.to_lowercase());
            }
        }
        if active.len() == previous {
            break;
        }
    }
    active.sort_by_key(|index| book.entries[*index].insertion_order);
    active
        .into_iter()
        .map(|index| {
            let entry = &book.entries[index];
            (entry, entry.position.to_lowercase().contains("after"))
        })
        .collect()
}

fn contains_key(scan: &str, key: &str) -> bool {
    !key.trim().is_empty() && scan.contains(&key.to_lowercase())
}

/// 插图阶段用的世界观设定：按最近对话激活世界书条目，拼成一段可直接附进生图提示词的文本。
/// 没有世界书或没有激活条目时返回空串，调用方据此不出空段落。`recent` 按时间从新到旧排列。
pub fn worldbook_for_image(book: Option<&CharacterBook>, recent: &[String]) -> String {
    let activation = worldbook::activate(book, recent, &HashSet::new());
    activation
        .all()
        .iter()
        .filter_map(|entry| {
            let body = worldbook::content(entry).trim().to_owned();
            if body.is_empty() {
                None
            } else if entry.comment.trim().is_empty() {
                Some(body)
            } else {
                Some(format!("【{}】\n{}", entry.comment.trim(), body))
            }
        })
        .collect::<Vec<_>>()
        .join("\n\n")
}

pub fn render(text: &str, character: &str, user: &str) -> String {
    text.replace("{{char}}", character)
        .replace("{{user}}", user)
        .replace("<USER>", user)
}

pub fn estimated_tokens(messages: &[PromptMessage]) -> usize {
    messages
        .iter()
        .map(|message| message.content.chars().count() / 4 + 4)
        .sum()
}

#[cfg(test)]
mod tests {
    use super::{build_prompt, trim_history, worldbook_for_image, DEFAULT_CHAR_BUDGET};
    use crate::card::parse_card;
    use crate::model::Message;
    use serde_json::json;

    fn message(seq: i32, role: &str, content: &str) -> Message {
        Message {
            id: seq as i64,
            chat_id: "c".into(),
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
    fn complete_history_and_worldbook_survive_display_paging() {
        let card = parse_card(json!({"name":"A","description":"desc","character_book":{"scan_depth":1,"entries":[{"keys":["door"],"content":"The door is red"}]}})).unwrap();
        let history = (0..10)
            .map(|seq| {
                let content = if seq == 9 {
                    "open the door".to_owned()
                } else {
                    format!("old {seq}")
                };
                message(seq, "user", &content)
            })
            .collect::<Vec<_>>();
        let prompt = build_prompt(&card, &history, "U");
        assert_eq!(
            prompt
                .iter()
                .filter(|message| message.role == "user")
                .count(),
            10
        );
        assert!(prompt[0].content.contains("The door is red"));
    }

    #[test]
    fn book_page_entry_template_is_rendered_before_injection() {
        // 书页注入路径：条目模板在进提示词前渲染，成功时变量被替换，标签不残留。
        let card = parse_card(json!({
            "name": "艾琳",
            "character_book": {
                "scan_depth": 1,
                "entries": [{"keys": [], "constant": true, "content": "常驻：<%= charName %> 的宅邸"}]
            }
        }))
        .unwrap();
        let history = vec![message(0, "user", "开场")];
        let prompt = build_prompt(&card, &history, "U");
        let system = prompt[0].content.as_str();
        assert!(system.contains("艾琳 的宅邸"));
        assert!(!system.contains("<%"));
    }

    #[test]
    fn worldbook_for_image_activates_constant_and_keyed_entries() {
        let card = parse_card(
            json!({"name":"A","character_book":{"scan_depth":2,"entries":[
                {"keys":[],"constant":true,"content":"常驻设定：旧城区雨夜"},
                {"keys":["车站"],"content":"车站设定：红砖站台"}
            ]}}),
        )
        .unwrap();
        let recent = vec!["他们走到车站".to_owned()];
        let text = worldbook_for_image(card.book.as_ref(), &recent);
        assert!(text.contains("常驻设定：旧城区雨夜"));
        assert!(text.contains("车站设定：红砖站台"));
    }

    #[test]
    fn worldbook_for_image_empty_without_book() {
        assert!(worldbook_for_image(None, &["x".into()]).is_empty());
    }

    #[test]
    fn trim_history_keeps_recent_window_whole_layers() {
        let history = vec![
            message(0, "user", "u0"),
            message(1, "assistant", "a0"),
            message(2, "user", "u1"),
            message(3, "assistant", "a1"),
            message(4, "user", "u2"),
            message(5, "assistant", "a2"),
        ];
        let kept = trim_history(&history, 2, DEFAULT_CHAR_BUDGET);
        assert_eq!(kept.len(), 4);
        assert_eq!(kept[0].content, "u1");
        assert_eq!(kept[3].content, "a2");
    }

    #[test]
    fn trim_history_drops_oldest_whole_layers_over_budget() {
        let history = vec![
            message(0, "user", "x"),
            message(1, "assistant", "old assistant content"),
            message(2, "user", "y"),
            message(3, "assistant", "middle assistant"),
            message(4, "user", "z"),
            message(5, "assistant", "latest"),
        ];
        let kept = trim_history(&history, 0, 40);
        assert!(kept.iter().all(|m| m.content != "x"));
        assert!(kept.iter().all(|m| m.content != "old assistant content"));
        // 成对不被截半：保留下来的仍是 user 在前、assistant 在后。
        assert_eq!(kept[0].role, "user");
        assert_eq!(kept[1].role, "assistant");
        assert_eq!(kept.last().unwrap().role, "assistant");
    }

    #[test]
    fn trim_history_keeps_trailing_incomplete_layer() {
        let history = vec![
            message(0, "user", "u0"),
            message(1, "assistant", "a0"),
            message(2, "user", "u1"),
        ];
        let kept = trim_history(&history, 1, DEFAULT_CHAR_BUDGET);
        assert_eq!(kept.len(), 1);
        assert_eq!(kept[0].content, "u1");
    }

    #[test]
    fn trim_history_skips_empty_content() {
        let history = vec![
            message(0, "user", ""),
            message(1, "assistant", "  "),
            message(2, "user", "real"),
        ];
        let kept = trim_history(&history, 0, DEFAULT_CHAR_BUDGET);
        assert_eq!(kept.len(), 1);
        assert_eq!(kept[0].content, "real");
    }

    #[test]
    fn opening_first_layer_survives_budget_when_protected() {
        let history = vec![
            message(0, "opening", "开场白"),
            message(1, "user", "u"),
            message(2, "assistant", "long assistant text"),
        ];
        let kept = trim_history(&history, 0, 10);
        assert!(kept.iter().any(|m| m.role == "opening"));
    }
}
