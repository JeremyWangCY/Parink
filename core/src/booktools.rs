//! 原生查书 / 本地工具的纯函数装配（对齐 Kotlin `chat/StoryTools.kt`）。
//!
//! 本模块只做数据读取、关键词打分、分页与文案拼装；EJS 渲染由调用方用
//! [`crate::ejs::render_for_tool`] 批量跑好后把结果表（条目编号 → 渲染正文）传进来，
//! 本模块不碰模板沙箱，也不直接读 Store。

use std::collections::{BTreeSet, HashMap};

use serde_json::Value;

use crate::memory::ChatMemory;
use crate::model::{CharacterBook, Message, WorldEntry};
use crate::mvu;
use crate::worldbook;

/// 单条分页字数（对齐 Kotlin `PAGE = 4000`）。
pub const PAGE: usize = 4_000;
/// 目录分页每页条目数（对齐 Kotlin `PAGE_ENTRIES = 50`）。
pub const PAGE_ENTRIES: usize = 50;
/// 检索最多返回的命中数（对齐 Kotlin `MAX_HITS = 15`）。
pub const MAX_HITS: usize = 15;
/// 纪要最多返回条数（对齐 Kotlin `MAX_NOTES = 5`）。
pub const MAX_NOTES: usize = 5;
/// 单条纪要摘要字数（对齐 Kotlin `NOTE_CHARS = 300`）。
pub const NOTE_CHARS: usize = 300;
/// 命中上下文前后字数（对齐 Kotlin `CONTEXT = 60`）。
pub const CONTEXT: usize = 60;
/// 变量对象展开时单值截断字数（对齐 Kotlin `SHORT = 80`）。
pub const SHORT: usize = 80;
/// 变量对象超过该字数时展开成行（对齐 Kotlin `VALUE_LIMIT = 3000`）。
const VALUE_LIMIT: usize = 3_000;

/// 目录里可见的条目：启用、非空、跳过 MVU 更新条目与特殊条目（对齐 Kotlin `world` 过滤）。
pub fn eligible_entries(book: Option<&CharacterBook>) -> Vec<&WorldEntry> {
    book.map(|current| {
        current
            .entries
            .iter()
            .filter(|entry| entry.enabled)
            .filter(|entry| !worldbook::is_special(entry) && !worldbook::is_mvu_update(entry))
            .filter(|entry| !worldbook::content(entry).trim().is_empty())
            .collect()
    })
    .unwrap_or_default()
}

/// 条目所属文件夹：ST 存在 `extensions.folder`，取不到归到「未分组」。
fn entry_folder(entry: &WorldEntry) -> &str {
    entry
        .raw
        .pointer("/extensions/folder")
        .and_then(Value::as_str)
        .filter(|folder| !folder.trim().is_empty())
        .or_else(|| entry.raw.get("folder").and_then(Value::as_str))
        .unwrap_or("未分组")
}

fn entry_uid(entry: &WorldEntry, index: usize) -> i64 {
    entry.id.unwrap_or(index as i64)
}

/// 目录一行：编号「标题」 关键词 · 字数（对齐 Kotlin `line`，未标本轮状态）。
fn line(entry: &WorldEntry, index: usize) -> String {
    let uid = entry_uid(entry, index);
    let chars = worldbook::content(entry).chars().count();
    let keys = entry.keys.join("、");
    if keys.is_empty() {
        format!("{uid}「{}」 · {chars} 字", entry.comment)
    } else {
        format!("{uid}「{}」 关键词：{keys} · {chars} 字", entry.comment)
    }
}

/// 条目正文：优先取 EJS 工具路径渲染结果；渲染表缺项时回退剥掉装饰器的静态正文。
fn content_of(entry: &WorldEntry, uid: i64, rendered: &HashMap<String, String>) -> String {
    rendered
        .get(&uid.to_string())
        .cloned()
        .filter(|text| !text.is_empty())
        .unwrap_or_else(|| worldbook::content(entry))
}

/// `list_book`：folder 为空按文件夹分组列条数；给 folder 分页列条目。
pub fn list_book(
    book: Option<&CharacterBook>,
    folder: Option<&str>,
    offset: usize,
) -> Result<String, String> {
    let all = eligible_entries(book);
    let folder = folder.map(str::trim).filter(|value| !value.is_empty());
    match folder {
        None => {
            if all.is_empty() {
                return Ok("世界书是空的".to_owned());
            }
            let mut folders: Vec<(&str, usize)> = Vec::new();
            for entry in &all {
                let name = entry_folder(entry);
                match folders.iter().position(|(existing, _)| *existing == name) {
                    Some(position) => folders[position].1 += 1,
                    None => folders.push((name, 1)),
                }
            }
            Ok(folders
                .iter()
                .map(|(name, count)| format!("{name}（{count} 条）"))
                .collect::<Vec<_>>()
                .join("\n"))
        }
        Some(folder) => {
            let inside: Vec<&&WorldEntry> = all
                .iter()
                .filter(|entry| {
                    entry_folder(entry) == folder
                        || entry_folder(entry).starts_with(&format!("{folder}/"))
                })
                .collect();
            if inside.is_empty() {
                let available: Vec<&str> = all
                    .iter()
                    .map(|entry| entry_folder(entry))
                    .collect::<BTreeSet<_>>()
                    .into_iter()
                    .collect();
                return Err(format!(
                    "没有文件夹「{folder}」，有：{}",
                    available.join("、")
                ));
            }
            let start = offset.min(inside.len());
            let page: Vec<&&WorldEntry> = inside
                .iter()
                .skip(start)
                .take(PAGE_ENTRIES)
                .copied()
                .collect();
            let mut out = page
                .iter()
                .enumerate()
                .map(|(index, entry)| line(entry, start + index))
                .collect::<Vec<_>>()
                .join("\n");
            if start + page.len() < inside.len() {
                out.push_str(&format!(
                    "\n（共 {} 条，下一页 offset={}）",
                    inside.len(),
                    start + page.len()
                ));
            }
            Ok(out)
        }
    }
}

/// 按编号解析条目：先按数字 uid 命中，再按标题 / 关键词精确匹配。
pub fn resolve_entry<'a>(
    book: Option<&'a CharacterBook>,
    id: &str,
) -> Option<(i64, &'a WorldEntry)> {
    let all = eligible_entries(book);
    let trimmed = id.trim();
    if let Ok(uid) = trimmed.parse::<i64>() {
        if let Some(entry) = all.iter().find(|entry| entry.id == Some(uid)) {
            return Some((uid, entry));
        }
    }
    let lower = trimmed.to_lowercase();
    all.iter()
        .find(|entry| {
            entry.comment.to_lowercase() == lower
                || entry.keys.iter().any(|key| key.to_lowercase() == lower)
        })
        .map(|entry| (entry.id.unwrap_or_default(), *entry))
}

/// `read_entries`：编号按逗号 / 顿号 / 空白切分去重；单条分页，多条每条截断 [`PAGE`] 字。
pub fn read_entries<'a>(
    book: Option<&'a CharacterBook>,
    ids: &str,
    offset: usize,
    rendered: &HashMap<String, String>,
) -> Result<String, String> {
    let wanted: Vec<String> = ids
        .split(|character: char| [',', '，', '、', ' ', '\t', '\n', ';'].contains(&character))
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .map(str::to_owned)
        .collect();
    let mut dedup: Vec<String> = Vec::new();
    for id in wanted {
        if !dedup.contains(&id) {
            dedup.push(id);
        }
    }
    if dedup.is_empty() {
        return Err("ids 是空的".to_owned());
    }
    let resolved: Vec<(String, Option<(i64, &'a WorldEntry)>)> = dedup
        .iter()
        .map(|id| (id.clone(), resolve_entry(book, id)))
        .collect();
    if resolved.iter().all(|(_, item)| item.is_none()) {
        return Err(format!(
            "没有编号 {}，先用 list_book 看目录",
            dedup.join("、")
        ));
    }
    let single = resolved.len() == 1;
    let mut out = String::new();
    for (id, item) in resolved {
        if !out.is_empty() {
            out.push_str("\n\n");
        }
        let Some((uid, entry)) = item else {
            out.push_str(&format!("{id}：没有这个编号"));
            continue;
        };
        let head = format!("【{uid}「{}」】", entry.comment);
        let text = content_of(entry, uid, rendered);
        out.push_str(&head);
        if single {
            out.push('\n');
            out.push_str(&page(&text, offset, PAGE));
        } else {
            let taken: String = text.chars().take(PAGE).collect();
            out.push('\n');
            out.push_str(&taken);
            if text.chars().count() > PAGE {
                out.push_str(&format!("\n（未完，单独读这一条并给 offset={PAGE}）"));
            }
        }
    }
    Ok(out)
}

/// `search_book`：只在渲染后正文、标题、关键词里按字面找，不区分大小写。
pub fn search_book(
    book: Option<&CharacterBook>,
    query: &str,
    rendered: &HashMap<String, String>,
) -> String {
    let query = query.trim();
    if query.is_empty() {
        return "query 是空的".to_owned();
    }
    let all = eligible_entries(book);
    let needle = query.to_lowercase();
    let mut hits: Vec<String> = Vec::new();
    for (index, entry) in all.iter().enumerate() {
        if hits.len() >= MAX_HITS {
            break;
        }
        let uid = entry_uid(entry, index);
        let text = content_of(entry, uid, rendered);
        let at = text.to_lowercase().find(&needle);
        let named = entry.comment.to_lowercase().contains(&needle)
            || entry
                .keys
                .iter()
                .any(|key| key.to_lowercase().contains(&needle));
        let Some(at) = at else {
            if !named {
                continue;
            }
            let snippet: String = text.chars().take(CONTEXT * 2).collect();
            hits.push(format!(
                "{}\n  …{}…",
                line(entry, index),
                snippet.replace('\n', " ")
            ));
            continue;
        };
        let at_char = byte_to_char(&text, at);
        let snippet = snippet_around(&text, at_char, query.chars().count());
        hits.push(format!(
            "{}\n  …{}…",
            line(entry, index),
            snippet.replace('\n', " ")
        ));
    }
    if hits.is_empty() {
        format!("没有找到「{query}」")
    } else {
        hits.join("\n")
    }
}

/// 字节偏移换算成字符下标（`find` 返回字节位置，字符切片需要字符下标）。
fn byte_to_char(text: &str, byte: usize) -> usize {
    text.char_indices()
        .take_while(|(position, _)| *position < byte)
        .count()
}

/// 命中位置前后各留 [`CONTEXT`] 字的片段（按字符边界截取，不切坏多字节字符）。
fn snippet_around(text: &str, at_char: usize, query_len: usize) -> String {
    let chars: Vec<char> = text.chars().collect();
    let start = at_char.saturating_sub(CONTEXT);
    let end = (at_char + query_len + CONTEXT).min(chars.len());
    chars[start..end].iter().collect()
}

/// `read_variables`：按 `.` 路径下钻对象 / 数组；对象过大时展开成 `key：值` 行并截断单值。
pub fn read_variables(stat: Option<&Value>, path: &str, offset: usize) -> Result<String, String> {
    let stat = stat.ok_or_else(|| "这张卡没有变量".to_owned())?;
    let mut node = mvu::without_meta(stat);
    for key in path
        .split('.')
        .map(str::trim)
        .filter(|value| !value.is_empty())
    {
        node = match node {
            Value::Object(map) => map.get(key).cloned().ok_or_else(|| {
                let keys: Vec<&str> = map.keys().map(String::as_str).collect();
                format!("没有「{key}」，这一层有：{}", keys.join("、"))
            })?,
            Value::Array(array) => key
                .parse::<usize>()
                .ok()
                .and_then(|index| array.get(index).cloned())
                .ok_or_else(|| format!("「{key}」不是有效的下标"))?,
            _ => return Err(format!("「{key}」上一层已经是值了")),
        };
    }
    if let Value::Object(map) = &node {
        let serialized = serde_json::to_string_pretty(&node).unwrap_or_default();
        if serialized.len() > VALUE_LIMIT {
            let lines: Vec<String> = map
                .iter()
                .map(|(key, value)| {
                    let raw = value.to_string();
                    if raw.chars().count() > SHORT {
                        let head: String = raw.chars().take(SHORT).collect();
                        format!("{key}：{head}…（展开看 path）")
                    } else {
                        format!("{key}：{raw}")
                    }
                })
                .collect();
            return Ok(lines.join("\n"));
        }
    }
    let pretty = serde_json::to_string_pretty(&node).unwrap_or_else(|_| node.to_string());
    Ok(page(&pretty, offset, PAGE))
}

/// `recall_history`：给 floor 读整层；否则按关键词打分命中纪要与楼层，分别排序取前若干。
pub fn recall_history(
    memory: &ChatMemory,
    history: &[Message],
    query: Option<&str>,
    floor: Option<i64>,
    offset: usize,
    user_name: &str,
    char_name: &str,
) -> Result<String, String> {
    if let Some(floor) = floor {
        let index = (floor - 1).max(0) as usize;
        let message = history
            .get(index)
            .ok_or_else(|| format!("楼层 1-{}", history.len()))?;
        let speaker = if message.role == "user" {
            user_name
        } else {
            char_name
        };
        let text = mvu::shared_prompt_cache().for_prompt(message.id, &message.content);
        return Ok(format!(
            "第 {floor} 楼（{speaker}）\n{}",
            page(&text, offset, PAGE)
        ));
    }
    let query = query.unwrap_or_default().trim();
    if query.is_empty() {
        return Err("给 query 或 floor".to_owned());
    }
    let words = keywords(query);

    let mut notes: Vec<(&crate::memory::Summary, usize)> = memory
        .summaries
        .iter()
        .map(|summary| (summary, score(&summary.text, &words)))
        .filter(|(_, score)| *score > 0)
        .collect();
    notes.sort_by(|left, right| right.1.cmp(&left.1).then(right.0.to.cmp(&left.0.to)));
    let notes: Vec<String> = notes
        .iter()
        .take(MAX_NOTES)
        .map(|(summary, _)| {
            let body: String = summary
                .text
                .replace('\n', " ")
                .chars()
                .take(NOTE_CHARS)
                .collect();
            format!("纪要（第 {}-{} 楼）：{body}", summary.from, summary.to)
        })
        .collect();

    let mut hits: Vec<(usize, &Message, usize)> = history
        .iter()
        .enumerate()
        .map(|(index, message)| {
            let text = mvu::shared_prompt_cache().for_prompt(message.id, &message.content);
            (index, message, score(&text, &words))
        })
        .filter(|(_, _, score)| *score > 0)
        .collect();
    hits.sort_by(|left, right| right.2.cmp(&left.2).then(left.0.cmp(&right.0)));
    let lines: Vec<String> = hits
        .iter()
        .take(MAX_HITS)
        .map(|(index, message, _)| {
            let speaker = if message.role == "user" {
                user_name
            } else {
                char_name
            };
            let text = mvu::shared_prompt_cache().for_prompt(message.id, &message.content);
            let at = words
                .iter()
                .filter_map(|word| text.to_lowercase().find(&word.to_lowercase()))
                .min()
                .unwrap_or(0);
            let snippet = snippet_around(&text, byte_to_char(&text, at), 0);
            format!("第 {} 楼（{speaker}）…{snippet}…", index + 1)
        })
        .collect();

    if notes.is_empty() && lines.is_empty() {
        return Ok(format!("没有找到「{query}」，换个别名或更短的词"));
    }
    let mut out = [notes, lines].concat().join("\n");
    if hits.len() > MAX_HITS {
        out.push_str(&format!(
            "\n（共 {} 楼命中，只列最相关的 {MAX_HITS} 楼）",
            hits.len()
        ));
    }
    Ok(out)
}

/// 按空格 / 中文标点 / 分隔符拆关键词，去重；没有分隔符就整句当一个词（对齐 Kotlin `keywords`）。
pub fn keywords(query: &str) -> Vec<String> {
    let split: Vec<String> = query
        .split(|character: char| [' ', ',', '，', '、', ';', '；', '/', '|'].contains(&character))
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .map(str::to_owned)
        .collect();
    if split.is_empty() {
        vec![query.trim().to_owned()]
    } else {
        let mut dedup: Vec<String> = Vec::new();
        for word in split {
            if !dedup.contains(&word) {
                dedup.push(word);
            }
        }
        dedup
    }
}

/// 关键词命中个数打分（不区分大小写，对齐 Kotlin `score`）。
pub fn score(text: &str, words: &[String]) -> usize {
    let lower = text.to_lowercase();
    words
        .iter()
        .filter(|word| lower.contains(&word.to_lowercase()))
        .count()
}

/// 按字符分页；尾部提示下一段 offset 与总字数（对齐 Kotlin `page`）。
pub fn page(text: &str, offset: usize, limit: usize) -> String {
    let chars: Vec<char> = text.chars().collect();
    let start = offset.min(chars.len());
    let end = (start + limit).min(chars.len());
    let body: String = chars[start..end].iter().collect();
    if end < chars.len() {
        format!(
            "{body}\n（未完，下一段 offset={end}，共 {} 字）",
            chars.len()
        )
    } else {
        body
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::memory::ChatMemory;
    use crate::model::CharacterBook;

    fn book_with(entries: Vec<WorldEntry>) -> CharacterBook {
        CharacterBook {
            name: "测试书".into(),
            entries,
            scan_depth: 2,
            token_budget: 1000,
            recursive: false,
        }
    }

    fn entry(id: i64, comment: &str, keys: Vec<&str>, content: &str) -> WorldEntry {
        WorldEntry {
            id: Some(id),
            comment: comment.into(),
            keys: keys.into_iter().map(str::to_owned).collect(),
            secondary_keys: Vec::new(),
            content: content.into(),
            enabled: true,
            constant: false,
            selective: true,
            insertion_order: 0,
            position: "before_char".into(),
            raw: serde_json::json!({}),
        }
    }

    #[test]
    fn list_book_groups_by_folder_and_reports_empty_book() {
        let empty = list_book(None, None, 0).unwrap();
        assert_eq!(empty, "世界书是空的");

        let book = book_with(vec![
            entry(1, "码头", vec!["港口"], "红砖站台"),
            entry(2, "酒馆", vec!["吧台"], "木桌长凳"),
        ]);
        let catalog = list_book(Some(&book), None, 0).unwrap();
        assert!(catalog.contains("未分组（2 条）"));

        let folder = list_book(Some(&book), Some("未分组"), 0).unwrap();
        assert!(folder.contains("1「码头」"));
        assert!(folder.contains("2「酒馆」"));

        let missing = list_book(Some(&book), Some("不存在"), 0).unwrap_err();
        assert!(missing.contains("没有文件夹"));
    }

    #[test]
    fn resolve_entry_matches_uid_then_title_and_misses_unknown() {
        let book = book_with(vec![entry(7, "艾琳", vec!["女主"], "设定")]);
        assert_eq!(resolve_entry(Some(&book), "7").unwrap().0, 7);
        assert_eq!(resolve_entry(Some(&book), "艾琳").unwrap().0, 7);
        assert!(resolve_entry(Some(&book), "女主").is_some());
        assert!(resolve_entry(Some(&book), "999").is_none());
    }

    #[test]
    fn read_entries_pages_single_and_truncates_multi() {
        let long: String = "甲".repeat(5_000);
        let book = book_with(vec![entry(3, "长条目", vec![], &long)]);
        let rendered = HashMap::new();
        let single = read_entries(Some(&book), "3", 0, &rendered).unwrap();
        assert!(single.contains("【3「长条目」】"));
        assert!(single.contains("下一段 offset=4000"));

        let two = book_with(vec![
            entry(1, "甲", vec![], "第一条正文"),
            entry(2, "乙", vec![], "第二条正文"),
        ]);
        let multi = read_entries(Some(&two), "1, 2", 0, &rendered).unwrap();
        assert!(multi.contains("【1「甲」】"));
        assert!(multi.contains("【2「乙」】"));

        let missing = read_entries(Some(&two), "42", 0, &rendered).unwrap_err();
        assert!(missing.contains("先用 list_book"));
    }

    #[test]
    fn search_book_matches_title_keys_and_rendered_body() {
        let book = book_with(vec![
            entry(1, "码头", vec!["港口"], "红砖站台与缆绳"),
            entry(2, "酒馆", vec!["吧台"], "木桌长凳"),
        ]);
        let rendered = HashMap::new();
        let hit = search_book(Some(&book), "码头", &rendered);
        assert!(hit.contains("1「码头」"));
        assert!(!hit.contains("2「酒馆」"));

        let by_key = search_book(Some(&book), "吧台", &rendered);
        assert!(by_key.contains("2「酒馆」"));

        let none = search_book(Some(&book), "不存在的词", &rendered);
        assert_eq!(none, "没有找到「不存在的词」");
    }

    #[test]
    fn read_variables_drills_object_array_and_errors_missing_key() {
        // 传入的就是 stat_data 快照本体（对齐 FeatureContext.stat）；`$` 前缀键按元数据剥掉。
        let stat = serde_json::json!({
            "好感": 80,
            "队伍": [{ "名": "艾琳" }],
            "$meta": { "x": 1 }
        });
        let top = read_variables(Some(&stat), "", 0).unwrap();
        assert!(top.contains("好感"));
        let nested = read_variables(Some(&stat), "队伍.0.名", 0).unwrap();
        assert!(nested.contains("艾琳"));
        let missing = read_variables(Some(&stat), "队伍.0.不存在", 0).unwrap_err();
        assert!(missing.contains("没有「不存在」"));
        let missing_root = read_variables(None, "", 0).unwrap_err();
        assert_eq!(missing_root, "这张卡没有变量");
    }

    #[test]
    fn recall_history_scores_summaries_and_floors_by_keywords() {
        let mut memory = ChatMemory::default();
        memory.put_summary(1, 4, "码头边艾琳遇见了男主".into());
        memory.put_summary(5, 8, "酒馆里的争吵".into());
        let history = vec![
            Message {
                id: 1,
                chat_id: "c".into(),
                seq: 1,
                role: "user".into(),
                content: "他们走到了码头".into(),
                created_at: 0,
                variables: None,
                swipes: None,
                swipe_id: 0,
            },
            Message {
                id: 2,
                chat_id: "c".into(),
                seq: 2,
                role: "assistant".into(),
                content: "艾琳在码头停下脚步".into(),
                created_at: 0,
                variables: None,
                swipes: None,
                swipe_id: 0,
            },
        ];
        let hit = recall_history(
            &memory,
            &history,
            Some("码头 艾琳"),
            None,
            0,
            "玩家",
            "艾琳",
        )
        .unwrap();
        assert!(hit.contains("纪要（第 1-4 楼）"));
        assert!(hit.contains("第 2 楼"));

        let floor = recall_history(&memory, &history, None, Some(2), 0, "玩家", "艾琳").unwrap();
        assert!(floor.contains("第 2 楼（艾琳）"));

        let none =
            recall_history(&memory, &history, Some("飞船火星"), None, 0, "玩家", "艾琳").unwrap();
        assert!(none.contains("没有找到"));

        let empty = recall_history(&memory, &history, None, None, 0, "玩家", "艾琳").unwrap_err();
        assert_eq!(empty, "给 query 或 floor");
    }

    #[test]
    fn keywords_split_dedup_and_score_case_insensitive() {
        let words = keywords("码头, 艾琳、艾琳 酒馆");
        assert_eq!(words, vec!["码头", "艾琳", "酒馆"]);
        assert_eq!(score("艾琳在码头", &words), 2);
        assert_eq!(score("无关内容", &words), 0);
    }

    #[test]
    fn page_paginates_and_reports_next_offset() {
        let text: String = "甲".repeat(4_500);
        let first = page(&text, 0, PAGE);
        assert!(first.contains("下一段 offset=4000"));
        let second = page(&text, 4_000, PAGE);
        assert!(!second.contains("未完"));
    }
}
