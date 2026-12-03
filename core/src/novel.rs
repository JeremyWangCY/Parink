use std::collections::HashMap;
use std::io::Write;
use std::path::Path;
use std::sync::OnceLock;
use std::time::{SystemTime, UNIX_EPOCH};

use regex::Regex;
use zip::write::SimpleFileOptions;

use crate::model::Message;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NovelMode {
    /// 纯小说模式（默认）：隐藏玩家指令与检定标签，只保留干净叙事正文。
    PureNovel,
    /// 跑团实录模式：保留玩家行动与检定记录，便于复盘。
    PlayLog,
}

#[derive(Debug, Clone)]
pub struct NovelIllustration {
    pub filename: String,
    pub mime: String,
    pub bytes: Vec<u8>,
    /// 文中锚点（命中的段落正后方插入插图，与对话页文中插图位置一致）。
    pub anchor: Option<String>,
    /// 段落序号兜底（0-based）；未命中 `anchor` 时按段落序号插在文中对应段落之后。
    pub block: Option<i32>,
}

#[derive(Debug, Clone)]
pub struct ExportOptions<'a> {
    pub mode: NovelMode,
    /// 目标单章字数（无纪要表时按该字数合并多楼；默认约 4500 字）。
    pub target_chapter_chars: usize,
    /// 来自纪要表的阶段章名，按楼层绑定；非空时优先按这些边界切章。
    pub chronicle_chapters: Vec<ChronicleChapter>,
    /// 角色卡封面 PNG 字节；非空时写入 EPUB cover-image 与封面页。
    pub cover_png: Option<&'a [u8]>,
    /// 作者/署名（留空则退回 `user_name`）。
    pub author: Option<&'a str>,
    /// 按 message_id 归属的楼层插图列表；EPUB 导出时自动内嵌进对应章节正文。
    pub illustrations: HashMap<i64, Vec<NovelIllustration>>,
    /// 导出 EPUB 时是否压缩图片并去除 PNG 元数据（`tEXt`/`iTXt`/`zTXt`/`eXIf` 等）；默认开启。
    pub compress_images: bool,
    /// 导出时在每层正文后附「本轮候选行动 + 所选路线」；默认开启。
    /// 候选行动优先取该层记录表快照（检定建议表／选项表，对齐界面「候选行动」），
    /// 没有再回退该层 assistant 原文的 `<options>`；所选路线取紧跟其后的 user 消息。
    pub keep_choices: bool,
    /// 按楼层（assistant 消息 **id**，与 `TableSnapshot::at` 同口径）索引的候选行动，
    /// 来自该层记录表快照；空表表示该层无表格候选。
    pub table_choices: HashMap<i64, Vec<String>>,
}

impl Default for ExportOptions<'_> {
    fn default() -> Self {
        Self {
            mode: NovelMode::PureNovel,
            target_chapter_chars: 4500,
            chronicle_chapters: Vec::new(),
            cover_png: None,
            author: None,
            illustrations: HashMap::new(),
            compress_images: true,
            keep_choices: true,
            table_choices: HashMap::new(),
        }
    }
}

/// 纪要表的一章：标题 + 它开始的楼层（assistant 消息 id）。
///
/// 按楼层绑定切章，不再按数量平均铺：纪要行数常比楼层少（周期表不是每层都写），
/// 平均铺会让第二章起标题整体错位一层。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChronicleChapter {
    pub title: String,
    /// 该章起点所在楼层的 assistant 消息 id；`None` 表示没有可绑定的楼层。
    pub at: Option<i64>,
}

/// 一层的候选行动与玩家实际选择；两者缺一就不生成（导出时不写空壳）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FloorChoices {
    pub options: Vec<String>,
    pub chosen: String,
}

#[derive(Debug, Clone)]
pub struct Floor {
    pub user: bool,
    pub text: String,
    pub message_id: Option<i64>,
    /// 本层导出的「路线选择」小块（仅 `ExportOptions::keep_choices` 打开且能配齐时才有）。
    pub choices: Option<FloorChoices>,
}

#[derive(Debug, Clone)]
pub struct Chapter {
    pub title: String,
    pub floors: Vec<Floor>,
}

fn now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|value| value.as_millis() as i64)
        .unwrap_or_default()
}

/// 成对直引号转为中文弯引号（跳过 HTML 属性，仅对纯正文调用）。
fn normalize_chinese_quotes(text: &str) -> String {
    let mut out = String::with_capacity(text.len() + 16);
    let mut open_double = true;
    for ch in text.chars() {
        if ch == '"' {
            out.push(if open_double { '“' } else { '”' });
            open_double = !open_double;
        } else {
            out.push(ch);
        }
    }
    out
}

struct StoryTextRegexes {
    strip_blocks: Vec<Regex>,
    outer_meta: Vec<Regex>,
    contents_block: Regex,
    hidden_blocks: Vec<Regex>,
    options_blocks: Vec<Regex>,
    option_tag: Regex,
    option_close: Regex,
    option_prefix: Regex,
    option_tips: Regex,
    content_tags: Regex,
    image_block: Regex,
    now_plot: Regex,
    plot_markup: Regex,
    dice_prefix: Regex,
    dice_roll_expr: Regex,
    speaker_prefix: Regex,
    multi_blank: Regex,
}

fn story_text_regexes() -> &'static StoryTextRegexes {
    static RE: OnceLock<StoryTextRegexes> = OnceLock::new();
    RE.get_or_init(|| {
        let tag_block = |tag: &str| {
            Regex::new(&format!(
                r"(?is)<{}(?:\s[^<>]*)?>[\s\S]*?(?:</{}\s*>|$)",
                regex::escape(tag),
                regex::escape(tag)
            ))
            .expect("valid static tag regex")
        };
        let strip_blocks = [
            r"(?is)<details\b[^>]*>[\s\S]*?</details\s*>",
            r#"(?is)<a\s+name=["'][^"']*["'][^>]*>\s*</a\s*>"#,
            r"(?is)<style\b[^>]*>[\s\S]*?</style\s*>",
            r"(?is)<script\b[^>]*>[\s\S]*?</script\s*>",
        ]
        .into_iter()
        .map(|pat| Regex::new(pat).expect("valid static strip regex"))
        .collect();

        let outer_meta = [
            "thinkings",
            "think_nya~",
            "konatan_planning~",
            "Chain_of_Thought",
            "thinking",
            "reasoning",
            "cot",
            "think",
            "plans",
            "plan",
            "summarys",
            "summaries",
            "summary",
            "recap",
            "summarization",
            "current_event",
            "imgthink",
            "disclaimer",
            "safety_check",
        ]
        .into_iter()
        .map(tag_block)
        .collect();

        let hidden_blocks = [
            "UpdateVariable",
            "updatevariable",
            "initvar",
            "Analysis",
            "status",
            "statuses",
            "statusbar",
            "status_bar",
            "options",
            "choice",
            "choices",
            "act_options",
            "actions",
            "plot",
            "tableEdit",
            "JSONPatch",
        ]
        .into_iter()
        .map(tag_block)
        .collect();

        let paired_block = |tag: &str| {
            Regex::new(&format!(
                r"(?is)<{}(?:\s[^<>]*)?>([\s\S]*?)</{}\s*>",
                regex::escape(tag),
                regex::escape(tag)
            ))
            .expect("valid static paired block regex")
        };
        let options_blocks = ["options", "choices", "act_options", "actions", "choice"]
            .into_iter()
            .map(paired_block)
            .collect();

        StoryTextRegexes {
            strip_blocks,
            outer_meta,
            contents_block: Regex::new(
                r"(?is)<(?:contents|content|game_content)(?:\s[^<>]*)?>([\s\S]*?)</(?:contents|content|game_content)\s*>",
            )
            .expect("valid contents regex"),
            hidden_blocks,
            options_blocks,
            option_tag: Regex::new(r"(?is)</?(?:option|choice)(?:\s[^<>]*)?>")
                .expect("valid option_tag regex"),
            option_close: Regex::new(r"(?is)</(?:option|choice)\s*>")
                .expect("valid option_close regex"),
            // 选项行前缀：编号、项目符号、字母序号、「选项一：」（与前端 `tags.ts` 的 OPTION_PREFIX 对齐）。
            option_prefix: Regex::new(
                r"^(?:[-*+•>]\s*|\d{1,2}[.、)）:：]\s*|[A-Da-d][.、)）:：]\s*|选项\s*[一二三四五六七八九十\d]+\s*[:：.、]?\s*)+",
            )
            .expect("valid option_prefix regex"),
            // `tips:` 一类说明只做提示，导出时截掉，避免选项块膨胀。
            option_tips: Regex::new(r"(?i)\s*[（(]?\s*tips?\s*[:：]")
                .expect("valid option_tips regex"),
            content_tags: Regex::new(r"(?is)</?(?:contents|content|game_content)(?:\s[^<>]*)?>")
                .expect("valid content_tags regex"),
            image_block: Regex::new(r"(?is)image###[\s\S]*?###").expect("valid image regex"),
            now_plot: Regex::new(r"(?is)<now_plot\s*>([\s\S]*?)</now_plot\s*>")
                .expect("valid now_plot regex"),
            plot_markup: Regex::new(
                r"(?is)</?(?:now_plot|scene|yanling|authority|check)(?:\s[^<>]*)?\s*/?>",
            )
            .expect("valid plot_markup regex"),
            dice_prefix: Regex::new(r"^【检定结果：[^】]*】\s*").expect("valid dice regex"),
            dice_roll_expr: Regex::new(r"(?i)\bd\d{1,3}\s*=").expect("valid dice_roll_expr regex"),
            speaker_prefix: Regex::new(r#"^\{([^{}\r\n]{1,20})\}\s*([「“"『])"#)
                .expect("valid speaker regex"),
            multi_blank: Regex::new(r"\n{3,}").expect("valid multi_blank regex"),
        }
    })
}

/// Visible story text: protocol blocks, `<details>` easter eggs, empty anchors,
/// and Markdown residue are removed so the prose reads like a real novel.
pub fn story_text(raw: &str) -> String {
    let re = story_text_regexes();
    let mut out = raw.to_owned();
    // 1. 剥离 <details>...</details>（如预设彩蛋留言）与空 <a name="..."> </a> 锚点
    for pat in &re.strip_blocks {
        out = pat.replace_all(&out, "").into_owned();
    }
    // 2. 先剥离外层思考/构思/总结容器，避免思考块内提及 `<options>`/`<status>` 等字面量时吞掉后面的 `<contents>` 正文
    for pattern in &re.outer_meta {
        out = pattern.replace_all(&out, "").into_owned();
    }
    // 3. 若存在 <contents> / <content> / <game_content>，优先提取块内正文（彻底隔离块外的 <options>/<UpdateVariable> 等）
    let blocks: Vec<String> = re
        .contents_block
        .captures_iter(&out)
        .filter_map(|cap| cap.get(1).map(|m| m.as_str().trim().to_owned()))
        .filter(|s| !s.is_empty())
        .collect();
    if !blocks.is_empty() {
        out = blocks.join("\n\n");
    }
    // 4. 再剥离其余协议块与状态/选项块
    for pattern in &re.hidden_blocks {
        out = pattern.replace_all(&out, "").into_owned();
    }
    out = re.content_tags.replace_all(&out, "").into_owned();
    out = re.image_block.replace_all(&out, "").into_owned();
    // Dragon Raja uses these sibling blocks as routing metadata beside now_plot.
    let parts: Vec<&str> = re
        .now_plot
        .captures_iter(&out)
        .filter_map(|capture| capture.get(1).map(|body| body.as_str().trim()))
        .filter(|body| !body.is_empty())
        .collect();
    if !parts.is_empty() {
        out = parts.join("\n\n");
    }
    out = re.plot_markup.replace_all(&out, "").into_owned();

    // 5. 逐行清洗 Markdown 残留（裸分隔线 `---`、引用前缀 `> `、检定标记、卡片 `{角色名}「` 前缀）
    let mut cleaned_lines = Vec::new();
    for line in out.lines() {
        let trimmed = line.trim();
        if matches!(trimmed, "---" | "***" | "___" | "----" | "-----") {
            continue;
        }
        let no_quote = trimmed
            .strip_prefix("> ")
            .or_else(|| trimmed.strip_prefix('>'))
            .unwrap_or(trimmed)
            .trim();
        let no_dice = re.dice_prefix.replace(no_quote, "");
        let clean_speaker = re.speaker_prefix.replace(&no_dice, "$1：$2");
        cleaned_lines.push(clean_speaker.into_owned());
    }
    let joined = cleaned_lines.join("\n");
    let compact = re.multi_blank.replace_all(&joined, "\n\n");
    normalize_chinese_quotes(compact.trim())
}

/// 截掉选项里的 `tips:` 一类说明，保留可读的主干，避免导出时选项块膨胀。
fn cut_option_tips(text: &str) -> String {
    let re = story_text_regexes();
    let head = match re.option_tips.find(text) {
        Some(found) => text[..found.start()].trim(),
        None => text.trim(),
    };
    head.trim_end_matches([' ', '　', '—', '–', '-', '（', '(', '【', '·'])
        .trim()
        .to_owned()
}

/// 解析 assistant 原文里的候选行动（`<options>`，复用 `story_text` 的同一组标签别名）。
///
/// 取首个闭合块，支持 `<option>`/`<choice>` 子标签、行内并列、编号与项目符号前缀；
/// `tips:` 说明截掉。与前端 `parseReplyTags` 的选项清洗保持一致：去重、丢弃超过 120 字的碎块、最多 6 条。
pub fn reply_options(raw: &str) -> Vec<String> {
    let re = story_text_regexes();
    // 每个外层标签各自成对匹配，并取文中最早出现的块；避免 `<options>` 内嵌 `<choice>` 时
    // 在第一个 `</choice>` 处被提前截断。
    let Some(inner) = re
        .options_blocks
        .iter()
        .filter_map(|pat| {
            pat.captures(raw)
                .and_then(|capture| Some((capture.get(0)?.start(), capture.get(1)?.as_str())))
        })
        .min_by_key(|(start, _)| *start)
        .map(|(_, body)| body)
    else {
        return Vec::new();
    };
    let mut options: Vec<String> = Vec::new();
    for segment in re.option_close.split(inner) {
        for line in segment.split(['\n', '\r']) {
            let without_tags = re.option_tag.replace_all(line, "");
            let stripped = re
                .option_prefix
                .replace_all(without_tags.trim(), "")
                .into_owned();
            let text = cut_option_tips(&stripped);
            if text.is_empty()
                || text.chars().count() > 120
                || options.iter().any(|item| item == &text)
            {
                continue;
            }
            options.push(text);
            if options.len() >= 6 {
                return options;
            }
        }
    }
    options
}

/// 归一化玩家消息换行（保留 `\n\n` 段落分隔，供 [`split_picked`] 拆分 UI 追加的检定结果）。
fn user_choice_text(raw: &str) -> Option<String> {
    let normalized = raw.replace("\r\n", "\n").replace('\r', "\n");
    let text = normalized.trim();
    (!text.is_empty()).then(|| text.to_owned())
}

fn flatten_one_line(raw: &str) -> String {
    raw.split(['\n', '\r'])
        .map(str::trim)
        .filter(|part| !part.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
}

fn looks_like_dice_outcome(tail: &str) -> bool {
    let trimmed = tail.trim();
    if trimmed.is_empty() {
        return false;
    }
    if trimmed.starts_with("【检定结果")
        || trimmed.starts_with("（检定")
        || trimmed.starts_with("(检定")
        || trimmed.starts_with("（判定")
        || trimmed.starts_with("(判定")
        || trimmed.starts_with("检定：")
        || trimmed.starts_with("检定:")
        || trimmed.starts_with("判定：")
        || trimmed.starts_with("判定:")
        || trimmed.starts_with("对抗检定：")
        || trimmed.starts_with("对抗检定:")
        || trimmed.contains("不用掷骰")
        || trimmed.contains("不掷骰")
    {
        return true;
    }
    let has_roll = story_text_regexes().dice_roll_expr.is_match(trimmed);
    has_roll
        && (trimmed.contains('≤')
            || trimmed.contains('≥')
            || trimmed.contains('→')
            || trimmed.contains("目标值"))
}

/// 「路线选择」抬头。选项**逐条单独成行**：四条挤在一个段落里时，
/// 阅读器会把超长段截断（实测只显示到第 2 条），单独成行才能保证四条都看得见。
const CHOICES_HEADING: &str = "〔路线选择〕";

fn numbered_options(choices: &FloorChoices) -> Vec<String> {
    choices
        .options
        .iter()
        .enumerate()
        .map(|(index, option)| format!("{}. {}", index + 1, option))
        .collect()
}

/// 拆开「本轮选择」里的检定记录：兼容两类来源——
/// 1. 历史/脚本前缀格式：`【检定结果】（…）<行动>` 或 `【检定结果：…】<行动>`；
/// 2. 桌面端真实发送格式：`"<行动>\n\n<检定结果>"`（`ChatView.tsx` 拼接 `pendingDiceOutcome`）。
fn split_picked(text: &str) -> (String, Option<String>) {
    let normalized = text.replace("\r\n", "\n").replace('\r', "\n");
    let trimmed = normalized.trim();
    if let Some(rest) = trimmed.strip_prefix("【检定结果】") {
        let rest = rest.trim();
        // 检定结果是「（检定：…）」这种括号段，后面才是行动文本。
        let dice_end = rest.find('）').map(|index| index + '）'.len_utf8());
        return match dice_end {
            Some(end) if rest.starts_with('（') => (
                flatten_one_line(&rest[end..]),
                Some(unwrap_dice(&rest[..end])),
            ),
            _ => (flatten_one_line(rest), None),
        };
    }
    if let Some(rest) = trimmed
        .strip_prefix("【检定结果：")
        .or_else(|| trimmed.strip_prefix("【检定结果:"))
    {
        if let Some(end) = rest.find('】') {
            let dice = unwrap_dice(&rest[..end]);
            let picked = flatten_one_line(&rest[end + '】'.len_utf8()..]);
            if !picked.is_empty() && !dice.is_empty() {
                return (picked, Some(dice));
            }
        }
    }
    if let Some((head, tail)) = trimmed.rsplit_once("\n\n") {
        let head = head.trim();
        let tail = tail.trim();
        if !head.is_empty() && looks_like_dice_outcome(tail) {
            let dice = unwrap_dice(tail);
            if !dice.is_empty() {
                return (flatten_one_line(head), Some(dice));
            }
        }
    }
    (flatten_one_line(trimmed), None)
}

/// 骰子文本自带「（检定：…）」外壳，渲染时还会再加一次「检定：」前缀。
/// 这里先脱掉外壳与内层前缀，避免出现「检定：（检定：力量 …）」的双前缀。
fn unwrap_dice(raw: &str) -> String {
    let flat = flatten_one_line(raw);
    let mut text = flat.trim();
    if let Some(rest) = text.strip_prefix("【检定结果】") {
        text = rest.trim();
    }
    if let Some(inner) = text
        .strip_prefix('（')
        .and_then(|it| it.strip_suffix('）'))
        .or_else(|| text.strip_prefix('(').and_then(|it| it.strip_suffix(')')))
        .or_else(|| text.strip_prefix('【').and_then(|it| it.strip_suffix('】')))
    {
        text = inner.trim();
    }
    for prefix in [
        "检定结果：",
        "检定结果:",
        "检定：",
        "检定:",
        "判定：",
        "判定:",
    ] {
        if let Some(inner) = text.strip_prefix(prefix) {
            return inner.trim().to_owned();
        }
    }
    text.to_owned()
}

fn chinese_chapter_number(n: usize) -> String {
    let digits = ["零", "一", "二", "三", "四", "五", "六", "七", "八", "九"];
    if n == 0 {
        return "零".to_owned();
    }
    if n < 10 {
        return digits[n].to_owned();
    }
    if n < 20 {
        return if n == 10 {
            "十".to_owned()
        } else {
            format!("十{}", digits[n % 10])
        };
    }
    if n < 100 {
        let tens = n / 10;
        let ones = n % 10;
        return if ones == 0 {
            format!("{}十", digits[tens])
        } else {
            format!("{}十{}", digits[tens], digits[ones])
        };
    }
    n.to_string()
}

/// Legacy chapter splitter (1 player turn per chapter, kept for backwards compatibility).
pub fn chapters(messages: &[Message], max_chars: usize) -> Vec<Chapter> {
    let mut chapters: Vec<Chapter> = Vec::new();
    let mut current: Option<Chapter> = None;
    let mut number = 0;
    for message in messages {
        let text = story_text(&message.content);
        if text.is_empty() {
            continue;
        }
        if message.role == "user" {
            if let Some(chapter) = current.take() {
                if !chapter.floors.is_empty() {
                    chapters.push(chapter);
                }
            }
            number += 1;
            let brief: String = text.replace('\n', " ").chars().take(14).collect();
            let title = if brief.trim().is_empty() {
                format!("第 {number} 章")
            } else {
                format!("第 {number} 章 {brief}")
            };
            current = Some(Chapter {
                title,
                floors: vec![Floor {
                    user: true,
                    text: text.clone(),
                    message_id: Some(message.id),
                    choices: None,
                }],
            });
            if current
                .as_ref()
                .map(|c| c.floors[0].text.len())
                .unwrap_or(0)
                > max_chars.saturating_mul(4)
            {
                // A very long player turn still belongs to its own chapter.
            }
        } else if let Some(chapter) = current.as_mut() {
            chapter.floors.push(Floor {
                user: false,
                text,
                message_id: Some(message.id),
                choices: None,
            });
        } else {
            current = Some(Chapter {
                title: "序章".into(),
                floors: vec![Floor {
                    user: false,
                    text,
                    message_id: Some(message.id),
                    choices: None,
                }],
            });
        }
    }
    if let Some(chapter) = current {
        if !chapter.floors.is_empty() {
            chapters.push(chapter);
        }
    }
    if chapters.is_empty() {
        chapters.push(Chapter {
            title: "正文".into(),
            floors: Vec::new(),
        });
    }
    chapters
}

/// 智能合章：支持「纯小说模式 / 跑团实录模式」、按纪要表阶段分章或按目标字数合章。
pub fn chapters_with_options(messages: &[Message], options: &ExportOptions<'_>) -> Vec<Chapter> {
    let mut opening_floors: Vec<Floor> = Vec::new();
    let mut turns: Vec<Vec<Floor>> = Vec::new();
    let mut current_turn: Vec<Floor> = Vec::new();

    let html_tag_re = Regex::new(r"<[^>]+>").unwrap();
    for (index, message) in messages.iter().enumerate() {
        if message.role == "opening" {
            let text = story_text(&message.content);
            // 跳过纯 HTML 封面/无正文开场白
            let plain = html_tag_re.replace_all(&text, "").trim().to_owned();
            if plain.chars().count() >= 30 {
                opening_floors.push(Floor {
                    user: false,
                    text: plain,
                    message_id: Some(message.id),
                    choices: None,
                });
            }
            continue;
        }
        if message.role == "user" {
            if !current_turn.is_empty() {
                turns.push(std::mem::take(&mut current_turn));
            }
            if options.mode == NovelMode::PlayLog {
                let raw_user = message.content.trim().to_owned();
                if !raw_user.is_empty() {
                    current_turn.push(Floor {
                        user: true,
                        text: raw_user,
                        message_id: Some(message.id),
                        choices: None,
                    });
                }
            }
            continue;
        }
        let text = story_text(&message.content);
        if !text.is_empty() {
            // 候选行动优先取本层记录表快照（实战默认走表格候选），没有再回退原始回复里的 `<options>`
            //（`story_text` 会把该块剥掉）；所选路线取紧跟其后的 user 消息。两者缺一就整块跳过，不留空壳。
            let choices = if options.keep_choices {
                let from_tables = options
                    .table_choices
                    .get(&message.id)
                    .cloned()
                    .unwrap_or_default();
                let options_list = if from_tables.is_empty() {
                    reply_options(&message.content)
                } else {
                    from_tables
                };
                let chosen = messages[index + 1..]
                    .iter()
                    .find(|next| next.role == "user")
                    .and_then(|next| user_choice_text(&next.content));
                match chosen {
                    Some(chosen) if !options_list.is_empty() => Some(FloorChoices {
                        options: options_list,
                        chosen,
                    }),
                    _ => None,
                }
            } else {
                None
            };
            current_turn.push(Floor {
                user: false,
                text,
                message_id: Some(message.id),
                choices,
            });
        }
    }
    if !current_turn.is_empty() {
        turns.push(current_turn);
    }

    let mut out: Vec<Chapter> = Vec::new();
    if !opening_floors.is_empty() {
        out.push(Chapter {
            title: "序章".into(),
            floors: opening_floors,
        });
    }

    if !options.chronicle_chapters.is_empty() && !turns.is_empty() {
        // 纪要行的 `at` 是这一行**总结到的最后一层**（区间右端），不是下一章的起点。
        // 所以第 i 章 = 上一行 `at` 的下一层 … 本行 `at`；把 `at` 当起点会把整章
        // 错位一个回合，第一章还会变成没有标题的空壳（守关走查抓到）。
        let mut buckets: Vec<(Option<String>, Vec<Floor>)> = Vec::new();
        let mut pending: Vec<Floor> = Vec::new();
        let mut marker = 0usize;
        let mut matched = 0usize;
        for turn in &turns {
            let turn_min = turn.iter().filter_map(|floor| floor.message_id).min();
            let turn_max = turn.iter().filter_map(|floor| floor.message_id).max();

            // 若纪要行的 `at` 指向已删除或因无正文而被跳过的楼层（`at < turn_min`），
            // 先把此前攒下的楼层按该边界收章并推进 `marker`，避免卡死后续所有章节。
            if let Some(min_id) = turn_min {
                let mut prior_closing: Option<String> = None;
                while let Some(chapter) = options.chronicle_chapters.get(marker) {
                    match chapter.at {
                        Some(at) if at < min_id => {
                            if !chapter.title.trim().is_empty() || prior_closing.is_none() {
                                prior_closing = Some(chapter.title.clone());
                            }
                            marker += 1;
                        }
                        Some(_) => break,
                        // 老数据没有消息 id，这一行无法定位，跳过。
                        None => marker += 1,
                    }
                }
                if let Some(title) = prior_closing {
                    if !pending.is_empty() {
                        buckets.push((Some(title), std::mem::take(&mut pending)));
                        matched += 1;
                    }
                }
            }

            pending.extend(turn.iter().cloned());

            // 同一快照可能写入多条纪要（共享同一 `at`），连续消费所有 `at <= turn_max`
            // 的条目并取该边界的最新非空标题，避免第二条把 `marker` 永久卡死。
            if let Some(max_id) = turn_max {
                let mut closing: Option<String> = None;
                while let Some(chapter) = options.chronicle_chapters.get(marker) {
                    match chapter.at {
                        Some(at) if at <= max_id => {
                            if !chapter.title.trim().is_empty() || closing.is_none() {
                                closing = Some(chapter.title.clone());
                            }
                            marker += 1;
                        }
                        // 这一行的 `at` 在后面的回合里，先攒着。
                        Some(_) => break,
                        // 老数据没有消息 id，这一行无法定位，跳过。
                        None => marker += 1,
                    }
                }
                if let Some(title) = closing {
                    buckets.push((Some(title), std::mem::take(&mut pending)));
                    matched += 1;
                }
            }
        }
        // 最后一个纪要行之后还有楼层：单独收成一章，不硬塞进上一章的区间。
        if !pending.is_empty() {
            buckets.push((None, pending));
        }
        if matched == 0 {
            // 纪要楼层对不上（老数据没有消息 id）：退化成每层一章，标题按序编号。
            buckets = turns.iter().map(|turn| (None, turn.clone())).collect();
            out.extend(
                buckets
                    .drain(..)
                    .enumerate()
                    .map(|(idx, (_, floors))| Chapter {
                        title: format!("第{}章", chinese_chapter_number(idx + 1)),
                        floors,
                    }),
            );
        } else {
            for (idx, (raw_title, floors)) in buckets.into_iter().enumerate() {
                let num = chinese_chapter_number(idx + 1);
                let title = match raw_title {
                    Some(text) if !text.trim().is_empty() => format!("第{num}章 {}", text.trim()),
                    _ => format!("第{num}章"),
                };
                if !floors.is_empty() {
                    out.push(Chapter { title, floors });
                }
            }
        }
    } else if !turns.is_empty() {
        let target = options.target_chapter_chars.max(1200);
        let mut bucket: Vec<Floor> = Vec::new();
        let mut bucket_chars = 0usize;
        let mut ch_idx = 0usize;
        for turn in turns {
            let turn_chars: usize = turn.iter().map(|f| f.text.chars().count()).sum();
            if !bucket.is_empty()
                && bucket_chars + turn_chars > target
                && bucket_chars >= target / 2
            {
                ch_idx += 1;
                out.push(Chapter {
                    title: format!("第{}章", chinese_chapter_number(ch_idx)),
                    floors: std::mem::take(&mut bucket),
                });
                bucket_chars = 0;
            }
            bucket.extend(turn);
            bucket_chars += turn_chars;
        }
        if !bucket.is_empty() {
            ch_idx += 1;
            out.push(Chapter {
                title: format!("第{}章", chinese_chapter_number(ch_idx)),
                floors: bucket,
            });
        }
    }

    if out.is_empty() {
        out.push(Chapter {
            title: "正文".into(),
            floors: Vec::new(),
        });
    }
    out
}

fn escape(value: &str) -> String {
    value
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

fn xhtml_head() -> &'static str {
    "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!DOCTYPE html>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" lang=\"zh\">"
}

fn chapter_xhtml(
    chapter: &Chapter,
    speaker: &str,
    illustrations: &HashMap<i64, Vec<NovelIllustration>>,
) -> String {
    let mut body = String::new();
    body.push_str(xhtml_head());
    body.push_str(&format!(
        "<head><title>{}</title><link rel=\"stylesheet\" type=\"text/css\" href=\"../style.css\"/></head><body><h1>{}</h1>\n",
        escape(&chapter.title),
        escape(&chapter.title)
    ));
    for (idx, floor) in chapter.floors.iter().enumerate() {
        if floor.user {
            body.push_str(&format!(
                "<p class=\"you\">{}：{}</p>\n",
                escape(speaker),
                escape(&floor.text.replace('\n', " "))
            ));
        } else {
            if idx > 0 && !chapter.floors[idx - 1].user {
                body.push_str("<div class=\"scene-break\">· · ·</div>\n");
            }
            let paragraphs: Vec<&str> = floor
                .text
                .split("\n\n")
                .map(str::trim)
                .filter(|p| !p.is_empty())
                .collect();
            let floor_ills: &[NovelIllustration] = floor
                .message_id
                .and_then(|id| illustrations.get(&id))
                .map(Vec::as_slice)
                .unwrap_or(&[]);
            // 按 anchor / block 把每张插图分配到文中对应段落之后（无锚点且无段号时再落到本楼末尾）
            let mut after_para: Vec<Vec<&NovelIllustration>> = vec![Vec::new(); paragraphs.len()];
            let mut trailing: Vec<&NovelIllustration> = Vec::new();
            for ill in floor_ills {
                if paragraphs.is_empty() {
                    trailing.push(ill);
                    continue;
                }
                let anchor_idx = ill
                    .anchor
                    .as_deref()
                    .map(str::trim)
                    .filter(|a| !a.is_empty())
                    .and_then(|a| paragraphs.iter().position(|p| p.contains(a)));
                let block_idx = ill
                    .block
                    .filter(|&b| b >= 0)
                    .map(|b| (b as usize).min(paragraphs.len() - 1));
                if let Some(target_idx) = anchor_idx.or(block_idx) {
                    after_para[target_idx].push(ill);
                } else {
                    trailing.push(ill);
                }
            }
            for (p_idx, paragraph) in paragraphs.iter().enumerate() {
                body.push_str(&format!("<p>{}</p>\n", escape(paragraph)));
                for ill in &after_para[p_idx] {
                    body.push_str(&format!(
                        "<figure class=\"illus\"><img src=\"../images/{}\" alt=\"插图\"/></figure>\n",
                        escape(&ill.filename)
                    ));
                }
            }
            for ill in trailing {
                body.push_str(&format!(
                    "<figure class=\"illus\"><img src=\"../images/{}\" alt=\"插图\"/></figure>\n",
                    escape(&ill.filename)
                ));
            }
            if let Some(choices) = &floor.choices {
                body.push_str(&format!("<p class=\"choices\">{CHOICES_HEADING}</p>\n"));
                for line in numbered_options(choices) {
                    body.push_str(&format!("<p class=\"choice\">{}</p>\n", escape(&line)));
                }
                let (picked, dice) = split_picked(&choices.chosen);
                body.push_str(&format!(
                    "<p class=\"picked\">→ 本轮选择：{}</p>\n",
                    escape(&picked)
                ));
                if let Some(dice) = dice {
                    body.push_str(&format!(
                        "<p class=\"picked\">检定：{}</p>\n",
                        escape(&dice)
                    ));
                }
            }
        }
    }
    body.push_str("</body></html>");
    body
}

/// Export as clean UTF-8 TXT for plain-text readers.
pub fn write_txt_with_options(
    path: &Path,
    title: &str,
    user_name: &str,
    messages: &[Message],
    options: &ExportOptions<'_>,
) -> crate::Result<usize> {
    let book = chapters_with_options(messages, options);
    let speaker = if user_name.trim().is_empty() {
        "我"
    } else {
        user_name.trim()
    };
    let mut out = String::new();
    out.push_str(title.trim());
    out.push('\n');
    if let Some(author) = options.author.filter(|a| !a.trim().is_empty()) {
        out.push_str(&format!("作者：{}\n", author.trim()));
    }
    out.push_str("\n\n");
    for chapter in &book {
        out.push_str(&chapter.title);
        out.push_str("\n\n");
        for (idx, floor) in chapter.floors.iter().enumerate() {
            if floor.user {
                out.push_str(&format!(
                    "【{}】{}\n\n",
                    speaker,
                    floor.text.replace('\n', " ")
                ));
            } else {
                if idx > 0 && !chapter.floors[idx - 1].user {
                    out.push_str("　　· · ·\n\n");
                }
                for para in floor.text.split("\n\n") {
                    let p = para.trim();
                    if !p.is_empty() {
                        out.push_str("　　");
                        out.push_str(p);
                        out.push_str("\n\n");
                    }
                }
                if let Some(choices) = &floor.choices {
                    out.push_str(CHOICES_HEADING);
                    out.push('\n');
                    for line in numbered_options(choices) {
                        out.push_str(&line);
                        out.push('\n');
                    }
                    let (picked, dice) = split_picked(&choices.chosen);
                    out.push_str(&format!("→ 本轮选择：{picked}\n"));
                    if let Some(dice) = dice {
                        out.push_str(&format!("检定：{dice}\n"));
                    }
                    out.push('\n');
                }
            }
        }
        out.push('\n');
    }
    std::fs::write(path, out)?;
    Ok(book.len())
}

fn png_crc32(chunk_type: &[u8; 4], data: &[u8]) -> u32 {
    let mut crc = 0xffff_ffffu32;
    for &byte in chunk_type.iter().chain(data.iter()) {
        crc ^= u32::from(byte);
        for _ in 0..8 {
            crc = if crc & 1 != 0 {
                (crc >> 1) ^ 0xedb8_8320
            } else {
                crc >> 1
            };
        }
    }
    !crc
}

fn push_png_chunk(out: &mut Vec<u8>, chunk_type: &[u8; 4], data: &[u8]) {
    out.extend_from_slice(&(data.len() as u32).to_be_bytes());
    out.extend_from_slice(chunk_type);
    out.extend_from_slice(data);
    out.extend_from_slice(&png_crc32(chunk_type, data).to_be_bytes());
}

/// 去除 PNG 非像素元数据（`tEXt`/`iTXt`/`zTXt`/`eXIf`/`tIME`/`pHYs`/`iCCP` 等，包含角色卡 `ccv3` 与生图 prompt），
/// 并尝试用最高压缩级别重压缩 `IDAT` 流，取更小者。非 PNG 或解析失败时原样返回。
pub fn compress_png_strip_metadata(bytes: &[u8]) -> Vec<u8> {
    const SIG: &[u8; 8] = b"\x89PNG\r\n\x1a\n";
    if bytes.len() < 16 || &bytes[..8] != SIG {
        return bytes.to_vec();
    }
    let mut pos = 8usize;
    let mut pre_idat: Vec<([u8; 4], Vec<u8>)> = Vec::new();
    let mut idat_concat: Vec<u8> = Vec::new();
    let mut saw_ihdr = false;
    let mut saw_iend = false;
    while pos + 12 <= bytes.len() {
        let len = u32::from_be_bytes([bytes[pos], bytes[pos + 1], bytes[pos + 2], bytes[pos + 3]])
            as usize;
        let end = pos + 12 + len;
        if end > bytes.len() {
            return bytes.to_vec();
        }
        let ct: [u8; 4] = [
            bytes[pos + 4],
            bytes[pos + 5],
            bytes[pos + 6],
            bytes[pos + 7],
        ];
        let payload = &bytes[pos + 8..pos + 8 + len];
        match &ct {
            b"IHDR" => {
                saw_ihdr = true;
                pre_idat.push((ct, payload.to_vec()));
            }
            b"PLTE" | b"tRNS" => {
                pre_idat.push((ct, payload.to_vec()));
            }
            b"IDAT" => {
                idat_concat.extend_from_slice(payload);
            }
            b"IEND" => {
                saw_iend = true;
                break;
            }
            _ => {
                // 丢弃 tEXt / iTXt / zTXt / eXIf / pHYs / tIME / iCCP 等所有元数据块
            }
        }
        pos = end;
    }
    if !saw_ihdr || !saw_iend || idat_concat.is_empty() {
        return bytes.to_vec();
    }
    // 尝试解压并按最高级别重压 IDAT 流，若更小则采用
    let final_idat = {
        use flate2::read::ZlibDecoder;
        use flate2::write::ZlibEncoder;
        use flate2::Compression;
        use std::io::Read;
        let mut raw = Vec::new();
        let recompressed = if ZlibDecoder::new(idat_concat.as_slice())
            .read_to_end(&mut raw)
            .is_ok()
        {
            let mut enc = ZlibEncoder::new(Vec::new(), Compression::best());
            if enc.write_all(&raw).is_ok() {
                enc.finish().ok()
            } else {
                None
            }
        } else {
            None
        };
        match recompressed {
            Some(smaller) if !smaller.is_empty() && smaller.len() < idat_concat.len() => smaller,
            _ => idat_concat,
        }
    };
    let mut out = Vec::with_capacity(8 + final_idat.len() + 64);
    out.extend_from_slice(SIG);
    for (ct, data) in &pre_idat {
        push_png_chunk(&mut out, ct, data);
    }
    push_png_chunk(&mut out, b"IDAT", &final_idat);
    push_png_chunk(&mut out, b"IEND", &[]);
    out
}

fn prepare_epub_image(bytes: &[u8], compress: bool) -> std::borrow::Cow<'_, [u8]> {
    if compress {
        std::borrow::Cow::Owned(compress_png_strip_metadata(bytes))
    } else {
        std::borrow::Cow::Borrowed(bytes)
    }
}

/// Write a standards-compliant EPUB 3 file with full novel options (pure-novel mode,
/// smart chaptering, Chinese typography normalization, and optional cover image).
pub fn write_epub_with_options(
    path: &Path,
    title: &str,
    user_name: &str,
    messages: &[Message],
    options: &ExportOptions<'_>,
) -> crate::Result<usize> {
    let book = chapters_with_options(messages, options);
    let speaker = if user_name.trim().is_empty() {
        "我"
    } else {
        user_name.trim()
    };
    let creator = options
        .author
        .filter(|a| !a.trim().is_empty())
        .unwrap_or(speaker);
    let book_id = format!("urn:uuid:parink-{}", now());
    let modified = chrono::Utc::now().format("%Y-%m-%dT%H:%M:%SZ").to_string();
    let file = std::fs::File::create(path)?;
    let mut zip = zip::ZipWriter::new(file);
    let stored = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
    let deflated =
        SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

    zip.start_file("mimetype", stored)?;
    zip.write_all(b"application/epub+zip")?;

    zip.start_file("META-INF/container.xml", deflated)?;
    zip.write_all(
        b"<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>",
    )?;

    let mut manifest = String::new();
    let mut spine = String::new();
    let has_cover = options.cover_png.is_some_and(|b| !b.is_empty());
    if has_cover {
        manifest.push_str(
            "<item id=\"cover-img\" href=\"cover.png\" media-type=\"image/png\" properties=\"cover-image\"/>\n\
             <item id=\"cover-page\" href=\"text/cover.xhtml\" media-type=\"application/xhtml+xml\"/>\n",
        );
        spine.push_str("<itemref idref=\"cover-page\"/>\n");
    }
    // 收集本次实际被引用的楼层插图，去重后写入 OEBPS/images/ 与 manifest
    let mut embedded_images: Vec<&NovelIllustration> = Vec::new();
    let mut seen_filenames = std::collections::HashSet::new();
    for chapter in &book {
        for floor in &chapter.floors {
            if !floor.user {
                if let Some(msg_id) = floor.message_id {
                    if let Some(items) = options.illustrations.get(&msg_id) {
                        for ill in items {
                            if !ill.bytes.is_empty() && seen_filenames.insert(ill.filename.clone())
                            {
                                embedded_images.push(ill);
                            }
                        }
                    }
                }
            }
        }
    }
    for (idx, ill) in embedded_images.iter().enumerate() {
        manifest.push_str(&format!(
            "<item id=\"ill-{}\" href=\"images/{}\" media-type=\"{}\"/>\n",
            idx + 1,
            escape(&ill.filename),
            escape(&ill.mime)
        ));
    }
    for index in 0..book.len() {
        manifest.push_str(&format!(
            "<item id=\"ch{}\" href=\"text/ch{}.xhtml\" media-type=\"application/xhtml+xml\"/>\n",
            index + 1,
            index + 1
        ));
        spine.push_str(&format!("<itemref idref=\"ch{}\"/>\n", index + 1));
    }
    let opf = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"bookid\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"bookid\">{}</dc:identifier><dc:title>{}</dc:title><dc:language>zh-CN</dc:language><dc:creator>{}</dc:creator><meta property=\"dcterms:modified\">{}</meta></metadata><manifest><item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/><item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n{}</manifest><spine>\n{}</spine></package>",
        escape(&book_id),
        escape(title),
        escape(creator),
        modified,
        manifest,
        spine
    );
    zip.start_file("OEBPS/content.opf", deflated)?;
    zip.write_all(opf.as_bytes())?;

    let nav = format!(
        "{}<head><title>目录</title><link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/></head><body><nav epub:type=\"toc\" id=\"toc\"><h1>目录</h1><ol>{}</ol></nav></body></html>",
        xhtml_head(),
        book.iter()
            .enumerate()
            .map(|(index, chapter)| format!(
                "<li><a href=\"text/ch{}.xhtml\">{}</a></li>",
                index + 1,
                escape(&chapter.title)
            ))
            .collect::<String>()
    );
    zip.start_file("OEBPS/nav.xhtml", deflated)?;
    zip.write_all(nav.as_bytes())?;

    let css = "body{max-width:40em;margin:0 auto;padding:2em 1.2em;font:18px/1.9 serif;color:#222;background:#fbf8f1}h1{text-align:center;font-weight:normal;margin:0 0 2em;font-size:1.35em;letter-spacing:.04em}p{text-indent:2em;margin:.55em 0;text-align:justify}.you{text-indent:0;color:#666;font-style:italic;margin:1.2em 0}.scene-break{text-align:center;color:#999;margin:1.4em 0;letter-spacing:.35em}.choices,.choice,.picked{text-indent:0;color:#777;font-size:.92em;margin:.25em 0;text-align:left}.choices{margin-top:.8em}.choice{margin-left:1.5em}.picked{margin-bottom:1.5em}.illus{text-align:center;margin:1.5em 0}.illus img{max-width:100%;height:auto;border-radius:6px;box-shadow:0 4px 16px rgba(0,0,0,.12)}.cover{text-align:center;padding:2em 0}.cover img{max-width:75%;max-height:70vh;border-radius:6px;box-shadow:0 6px 24px rgba(0,0,0,.15)}.cover h1{margin:1.2em 0 .4em}.cover .author{text-indent:0;text-align:center;color:#777;font-size:.95em}@media(prefers-color-scheme:dark){body{background:#1b1a17;color:#ddd}.you,.choices,.choice,.picked,.scene-break,.cover .author{color:#999}}";
    zip.start_file("OEBPS/style.css", deflated)?;
    zip.write_all(css.as_bytes())?;

    for ill in &embedded_images {
        let img_bytes = prepare_epub_image(&ill.bytes, options.compress_images);
        zip.start_file(format!("OEBPS/images/{}", ill.filename), stored)?;
        zip.write_all(&img_bytes)?;
    }

    if let Some(cover_bytes) = options.cover_png.filter(|b| !b.is_empty()) {
        let prepared_cover = prepare_epub_image(cover_bytes, options.compress_images);
        zip.start_file("OEBPS/cover.png", stored)?;
        zip.write_all(&prepared_cover)?;
        let cover_html = format!(
            "{}<head><title>{}</title><link rel=\"stylesheet\" type=\"text/css\" href=\"../style.css\"/></head><body class=\"cover\"><img src=\"../cover.png\" alt=\"封面\"/><h1>{}</h1><p class=\"author\">{}</p></body></html>",
            xhtml_head(),
            escape(title),
            escape(title),
            escape(creator)
        );
        zip.start_file("OEBPS/text/cover.xhtml", deflated)?;
        zip.write_all(cover_html.as_bytes())?;
    }

    for (index, chapter) in book.iter().enumerate() {
        zip.start_file(format!("OEBPS/text/ch{}.xhtml", index + 1), deflated)?;
        zip.write_all(chapter_xhtml(chapter, speaker, &options.illustrations).as_bytes())?;
    }
    zip.finish()?;
    Ok(book.len())
}

/// Write a standards-compliant EPUB 3 file using default pure-novel options.
pub fn write_epub(
    path: &Path,
    title: &str,
    user_name: &str,
    messages: &[Message],
) -> crate::Result<usize> {
    write_epub_with_options(path, title, user_name, messages, &ExportOptions::default())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::Message;

    fn message(seq: i32, role: &str, content: &str) -> Message {
        Message {
            id: seq as i64,
            chat_id: "chat".into(),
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
    fn splits_chapters_and_strips_protocol_blocks() {
        let messages = vec![
            message(0, "opening", "<content>开场</content><status>隐藏</status>"),
            message(1, "user", "我推开门"),
            message(
                2,
                "assistant",
                "<content>\"屋里很暗。\"</content><details><summary>彩蛋</summary>喵</details><UpdateVariable>{}</UpdateVariable>",
            ),
        ];
        let chapters = chapters(&messages, 48_000);
        assert_eq!(chapters.len(), 2);
        assert_eq!(chapters[0].title, "序章");
        assert!(chapters[1].title.starts_with("第 1 章"));
        let cleaned = story_text(&messages[2].content);
        assert_eq!(cleaned, "“屋里很暗。”");
        assert!(!cleaned.contains("彩蛋"));
    }

    #[test]
    fn pure_novel_mode_merges_by_chronicle_and_hides_user_commands() {
        let messages = vec![
            message(1, "user", "【检定结果：感知 24/68 → 成功】我走进旧馆"),
            message(2, "assistant", "<contents>走廊很暗。</contents>"),
            message(3, "user", "我打开404室"),
            message(4, "assistant", "<contents>地面有积水。</contents>"),
        ];
        let opts = ExportOptions {
            mode: NovelMode::PureNovel,
            chronicle_chapters: vec![
                ChronicleChapter {
                    title: "旧馆探查".into(),
                    at: Some(2),
                },
                ChronicleChapter {
                    title: "四〇四室".into(),
                    at: Some(4),
                },
            ],
            ..Default::default()
        };
        let book = chapters_with_options(&messages, &opts);
        assert_eq!(book.len(), 2);
        assert_eq!(book[0].title, "第一章 旧馆探查");
        assert_eq!(book[1].title, "第二章 四〇四室");
        assert!(book[0].floors.iter().all(|f| !f.user));
    }

    /// 纪要行数少于楼层数时，必须按楼层绑定切章；以前按数量平均铺，
    /// 结果从第二章起标题整体错位一层（守关走查抓到）。
    #[test]
    fn chronicle_boundaries_do_not_shift_when_rows_fewer_than_turns() {
        let mut messages = Vec::new();
        for turn in 0..5 {
            messages.push(message(turn * 2 + 1, "user", "推进"));
            messages.push(message(
                turn * 2 + 2,
                "assistant",
                &format!("<contents>第{}层正文。</contents>", turn + 1),
            ));
        }
        let opts = ExportOptions {
            mode: NovelMode::PureNovel,
            chronicle_chapters: vec![
                ChronicleChapter {
                    title: "第一段".into(),
                    at: Some(4),
                },
                ChronicleChapter {
                    title: "第二段".into(),
                    at: Some(10),
                },
            ],
            ..Default::default()
        };
        let book = chapters_with_options(&messages, &opts);
        assert_eq!(book.len(), 2, "应为两章");
        assert_eq!(book[0].title, "第一章 第一段");
        assert_eq!(book[1].title, "第二章 第二段");
        // `at` 是区间右端：第一章吃到第 2 层，第二章从第 3 层开始。
        let first: Vec<&str> = book[0].floors.iter().map(|f| f.text.as_str()).collect();
        assert_eq!(first.len(), 2, "第一章层数不对：{first:?}");
        assert!(first[1].contains("第2层正文"), "第一章结尾错位：{first:?}");
        let second: Vec<&str> = book[1].floors.iter().map(|f| f.text.as_str()).collect();
        assert_eq!(second.len(), 3, "第二章层数不对：{second:?}");
        assert!(
            second[0].contains("第3层正文"),
            "第二章起点错位：{second:?}"
        );
    }

    /// 10 层 + 2 条纪要（区间 1–5、6–10）时必须切成两章各 5 层，且都有标题。
    #[test]
    fn chronicle_ranges_cover_every_floor_without_blank_title() {
        let mut messages = Vec::new();
        for turn in 0..10 {
            messages.push(message(turn * 2 + 1, "user", "推进"));
            messages.push(message(
                turn * 2 + 2,
                "assistant",
                &format!("<contents>第{}层正文。</contents>", turn + 1),
            ));
        }
        let opts = ExportOptions {
            mode: NovelMode::PureNovel,
            chronicle_chapters: vec![
                ChronicleChapter {
                    title: "深夜公园".into(),
                    at: Some(10),
                },
                ChronicleChapter {
                    title: "便携电源".into(),
                    at: Some(20),
                },
            ],
            ..Default::default()
        };
        let book = chapters_with_options(&messages, &opts);
        assert_eq!(book.len(), 2, "应为两章");
        assert_eq!(book[0].floors.len(), 5, "第一章应覆盖 1–5 层");
        assert_eq!(book[1].floors.len(), 5, "第二章应覆盖 6–10 层");
        assert_eq!(book[0].title, "第一章 深夜公园");
        assert_eq!(book[1].title, "第二章 便携电源");
        assert!(book[0].floors[0].text.contains("第1层正文"));
        assert!(book[1].floors[0].text.contains("第6层正文"));
    }

    /// 纪要楼层对不上（老数据没有消息 id）时退回每层一章，而不是平均铺。
    #[test]
    fn unmatched_chronicle_falls_back_to_one_chapter_per_turn() {
        let messages = vec![
            message(1, "user", "推进"),
            message(2, "assistant", "<contents>甲。</contents>"),
            message(3, "user", "推进"),
            message(4, "assistant", "<contents>乙。</contents>"),
        ];
        let opts = ExportOptions {
            mode: NovelMode::PureNovel,
            chronicle_chapters: vec![ChronicleChapter {
                title: "对不上的纪要".into(),
                at: Some(999),
            }],
            ..Default::default()
        };
        let book = chapters_with_options(&messages, &opts);
        assert_eq!(book.len(), 2);
        assert_eq!(book[0].title, "第一章");
        assert_eq!(book[1].title, "第二章");
    }

    #[test]
    fn chronicle_handles_duplicate_at_without_stalling_later_chapters() {
        let messages = vec![
            message(1, "user", "推进1"),
            message(2, "assistant", "<contents>第一层正文。</contents>"),
            message(3, "user", "推进2"),
            message(4, "assistant", "<contents>第二层正文。</contents>"),
            message(5, "user", "推进3"),
            message(6, "assistant", "<contents>第三层正文。</contents>"),
        ];
        let opts = ExportOptions {
            mode: NovelMode::PureNovel,
            chronicle_chapters: vec![
                ChronicleChapter {
                    title: "同楼旧纪要".into(),
                    at: Some(2),
                },
                ChronicleChapter {
                    title: "同楼定稿纪要".into(),
                    at: Some(2),
                },
                ChronicleChapter {
                    title: "后半段剧情".into(),
                    at: Some(6),
                },
            ],
            ..Default::default()
        };
        let book = chapters_with_options(&messages, &opts);
        assert_eq!(book.len(), 2, "共享同一 at 的纪要不应卡死后续章节");
        assert_eq!(book[0].title, "第一章 同楼定稿纪要");
        assert_eq!(book[0].floors.len(), 1);
        assert!(book[0].floors[0].text.contains("第一层正文"));
        assert_eq!(book[1].title, "第二章 后半段剧情");
        assert_eq!(book[1].floors.len(), 2);
        assert!(book[1].floors[0].text.contains("第二层正文"));
        assert!(book[1].floors[1].text.contains("第三层正文"));
    }

    #[test]
    fn chronicle_advances_past_missing_and_empty_prose_floors() {
        let messages = vec![
            message(3, "user", "推进1"),
            message(4, "assistant", "<contents>第一段正文。</contents>"),
            // id=6 无正文（仅协议块），导出时会被跳过；同时 id=2 模拟已被删除的首楼。
            message(5, "user", "推进2"),
            message(6, "assistant", "<status>HP=100</status>"),
            message(7, "user", "推进3"),
            message(8, "assistant", "<contents>第二段正文甲。</contents>"),
            message(9, "user", "推进4"),
            message(10, "assistant", "<contents>第二段正文乙。</contents>"),
        ];
        let opts = ExportOptions {
            mode: NovelMode::PureNovel,
            chronicle_chapters: vec![
                ChronicleChapter {
                    title: "已删首楼纪要".into(),
                    at: Some(2),
                },
                ChronicleChapter {
                    title: "空正文楼层纪要".into(),
                    at: Some(6),
                },
                ChronicleChapter {
                    title: "后续正常章节".into(),
                    at: Some(10),
                },
            ],
            ..Default::default()
        };
        let book = chapters_with_options(&messages, &opts);
        assert_eq!(book.len(), 2, "跳过缺失/空正文楼层后后续章节应正常切分");
        assert_eq!(book[0].title, "第一章 空正文楼层纪要");
        assert_eq!(book[0].floors.len(), 1);
        assert!(book[0].floors[0].text.contains("第一段正文"));
        assert_eq!(book[1].title, "第二章 后续正常章节");
        assert_eq!(book[1].floors.len(), 2);
        assert!(book[1].floors[0].text.contains("第二段正文甲"));
        assert!(book[1].floors[1].text.contains("第二段正文乙"));
    }

    #[test]
    fn story_text_extracts_dragon_raja_prose_without_routing_metadata() {
        let raw = "<contents><story>这一幕</story><next>下一幕</next><time>今日</time><now_plot><scene location=\"西廊\">灯灭了。</scene>\n\n她推开门。</now_plot></contents><JSONPatch>[]</JSONPatch>";
        assert_eq!(story_text(raw), "灯灭了。\n\n她推开门。");
    }

    #[test]
    fn writes_a_valid_epub_container_with_cover() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("book.epub");
        let messages = vec![message(1, "user", "开始"), message(2, "assistant", "故事")];
        let opts = ExportOptions {
            cover_png: Some(b"\x89PNG\r\n\x1a\n"),
            ..Default::default()
        };
        write_epub_with_options(&path, "测试书", "旅人", &messages, &opts).unwrap();
        let file = std::fs::File::open(&path).unwrap();
        let mut zip = zip::ZipArchive::new(file).unwrap();
        assert!(zip.by_name("mimetype").is_ok());
        assert!(zip.by_name("OEBPS/content.opf").is_ok());
        assert!(zip.by_name("OEBPS/cover.png").is_ok());
        assert!(zip.by_name("OEBPS/text/cover.xhtml").is_ok());
    }

    #[test]
    fn writes_epub_with_embedded_chapter_illustrations() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("illustrated.epub");
        let messages = vec![
            message(1, "user", "雨夜出发"),
            message(
                2,
                "assistant",
                "<contents>第一段：雨幕笼罩卡塞尔广场。\n\n第二段：黑衣少年拔刀立于雨幕之中。\n\n第三段：远处的钟声响起。</contents>",
            ),
        ];
        let mut illustrations = HashMap::new();
        illustrations.insert(
            2,
            vec![NovelIllustration {
                filename: "ill_rain.png".into(),
                mime: "image/png".into(),
                bytes: b"\x89PNG\r\n\x1a\nfake".to_vec(),
                anchor: Some("黑衣少年拔刀".into()),
                block: Some(1),
            }],
        );
        let opts = ExportOptions {
            illustrations,
            ..Default::default()
        };
        write_epub_with_options(&path, "雨夜物语", "陆沉", &messages, &opts).unwrap();
        let file = std::fs::File::open(&path).unwrap();
        let mut zip = zip::ZipArchive::new(file).unwrap();
        assert!(zip.by_name("OEBPS/images/ill_rain.png").is_ok());
        let mut ch1 = String::new();
        std::io::Read::read_to_string(&mut zip.by_name("OEBPS/text/ch1.xhtml").unwrap(), &mut ch1)
            .unwrap();
        let p2 = ch1.find("黑衣少年拔刀").unwrap();
        let img = ch1.find("../images/ill_rain.png").unwrap();
        let p3 = ch1.find("远处的钟声响起").unwrap();
        assert!(
            p2 < img && img < p3,
            "illustration must be placed inline between p2 and p3"
        );
    }

    #[test]
    fn compress_png_strips_text_metadata_chunks_by_default() {
        // 构造合法最小 PNG 并塞入一段 2KB tEXt 元数据
        let mut png = b"\x89PNG\r\n\x1a\n".to_vec();
        push_png_chunk(&mut png, b"IHDR", &[0, 0, 0, 1, 0, 0, 0, 1, 8, 2, 0, 0, 0]);
        let secret_meta = format!("ccv3\0{}", "A".repeat(2048));
        push_png_chunk(&mut png, b"tEXt", secret_meta.as_bytes());
        let mut enc = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::fast());
        enc.write_all(&[0, 255, 0, 0]).unwrap();
        let idat = enc.finish().unwrap();
        push_png_chunk(&mut png, b"IDAT", &idat);
        push_png_chunk(&mut png, b"IEND", &[]);

        let stripped = compress_png_strip_metadata(&png);
        assert!(stripped.len() < png.len() - 2000);
        assert!(!stripped.windows(4).any(|w| w == b"tEXt"));
        assert!(!stripped.windows(4).any(|w| w == b"ccv3"));
        assert!(stripped.starts_with(b"\x89PNG\r\n\x1a\n"));
        assert!(stripped.windows(4).any(|w| w == b"IDAT"));
    }

    #[test]
    fn story_text_preserves_contents_when_thinkings_mentions_options_tag() {
        let raw = "<thinkings>格式规范：使用 `<thinkings>`、`<contents>` 及 `<options>`。</thinkings>\n<contents><now_plot>三峡水下五十米，头灯光柱刺入漆黑江水。</now_plot></contents>\n<options><option>抓紧岩石</option></options>";
        assert_eq!(story_text(raw), "三峡水下五十米，头灯光柱刺入漆黑江水。");
    }

    fn export_txt(messages: &[Message], options: &ExportOptions<'_>) -> String {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("book.txt");
        write_txt_with_options(&path, "测试书", "旅人", messages, options).unwrap();
        std::fs::read_to_string(&path).unwrap()
    }

    fn export_epub_chapter(messages: &[Message], options: &ExportOptions<'_>) -> String {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("book.epub");
        write_epub_with_options(&path, "测试书", "旅人", messages, options).unwrap();
        let file = std::fs::File::open(&path).unwrap();
        let mut zip = zip::ZipArchive::new(file).unwrap();
        let mut chapter = String::new();
        std::io::Read::read_to_string(
            &mut zip.by_name("OEBPS/text/ch1.xhtml").unwrap(),
            &mut chapter,
        )
        .unwrap();
        chapter
    }

    fn choice_messages() -> Vec<Message> {
        vec![
            message(1, "user", "我推开门"),
            message(
                2,
                "assistant",
                "<contents>屋里很暗，只有窗边一盏灯。</contents><options>1. 推门进屋\n2. 转身离开\n- 大声呼喊</options>",
            ),
            message(3, "user", "我转身离开"),
            message(4, "assistant", "<contents>走廊里传来脚步声。</contents>"),
        ]
    }

    #[test]
    fn export_keeps_choices_and_picked_route_in_txt_and_epub() {
        let messages = choice_messages();
        let options = ExportOptions::default();
        let txt = export_txt(&messages, &options);
        assert!(
            txt.contains("〔路线选择〕\n1. 推门进屋\n2. 转身离开\n3. 大声呼喊\n"),
            "txt missing options block:\n{txt}"
        );
        assert!(
            txt.contains("→ 本轮选择：我转身离开"),
            "txt missing picked route:\n{txt}"
        );
        // 纯小说模式仍不把玩家楼层当正文，选择只在路线块里出现一次。
        assert!(!txt.contains("【旅人】我转身离开"));
        assert_eq!(txt.matches("→ 本轮选择").count(), 1);

        let ch1 = export_epub_chapter(&messages, &options);
        assert!(
            ch1.contains("class=\"choices\""),
            "epub missing choices row"
        );
        assert!(ch1.contains("1. 推门进屋"), "epub missing option text");
        assert!(
            ch1.contains("本轮选择：我转身离开"),
            "epub missing picked route"
        );
        assert!(!ch1.contains("<options>"), "epub must not leak raw tags");
    }

    #[test]
    fn export_omits_choice_block_when_switch_is_off() {
        let messages = choice_messages();
        let options = ExportOptions {
            keep_choices: false,
            ..Default::default()
        };
        let txt = export_txt(&messages, &options);
        assert!(
            !txt.contains("路线选择"),
            "switch off still exported choices"
        );
        assert!(
            !txt.contains("我转身离开"),
            "switch off still exported route"
        );
        let ch1 = export_epub_chapter(&messages, &options);
        assert!(!ch1.contains("路线选择"));
        assert!(!ch1.contains("我转身离开"));
    }

    /// 「选项与判定」共用一个开关：判定结果写在玩家输入里（`【检定结果】…`），
    /// 开关打开时随「本轮选择」一起进书，关掉就整块消失。
    #[test]
    fn export_carries_check_outcome_with_picked_route_under_one_switch() {
        let messages = vec![
            message(1, "user", "我推开门"),
            message(
                2,
                "assistant",
                "<contents>屋里很暗。</contents><options>1. 推门进屋\n2. 转身离开</options>",
            ),
            message(
                3,
                "user",
                "【检定结果】（检定：感知 d100=24 / 普通 ≤50 → 成功）我推门进屋",
            ),
        ];
        let on = export_txt(&messages, &ExportOptions::default());
        // 骰子文本自带「（检定：…）」外壳，渲染只加一次「检定：」前缀。
        assert!(
            on.contains("→ 本轮选择：我推门进屋\n检定：感知 d100=24 / 普通 ≤50 → 成功\n"),
            "检定行格式不对：{on}"
        );
        assert!(!on.contains("检定：（检定"), "出现了双前缀");

        let off = export_txt(
            &messages,
            &ExportOptions {
                keep_choices: false,
                ..Default::default()
            },
        );
        assert!(!off.contains("检定"));
    }

    #[test]
    fn export_omits_choice_block_without_following_user_message() {
        let messages = vec![
            message(1, "user", "我推开门"),
            message(
                2,
                "assistant",
                "<contents>屋里很暗。</contents><options>1. 推门进屋\n2. 转身离开</options>",
            ),
        ];
        let txt = export_txt(&messages, &ExportOptions::default());
        assert!(txt.contains("屋里很暗。"));
        assert!(
            !txt.contains("路线选择"),
            "no trailing user turn must skip the block"
        );
    }

    #[test]
    fn export_omits_choice_block_without_options_tag() {
        let messages = vec![
            message(1, "user", "我推开门"),
            message(2, "assistant", "<contents>屋里很暗。</contents>"),
            message(3, "user", "我走进屋"),
        ];
        let txt = export_txt(&messages, &ExportOptions::default());
        assert!(txt.contains("屋里很暗。"));
        assert!(!txt.contains("路线选择"));
    }

    #[test]
    fn export_prefers_table_candidates_over_reply_tags() {
        // 实战默认关掉卡/预设 `<options>`，候选行动只活在记录表快照里：导出必须从表格取。
        let messages = vec![
            message(1, "user", "我推开门"),
            message(2, "assistant", "<contents>屋里很暗。</contents>"),
            message(3, "user", "我摸向窗边的灯"),
        ];
        let mut table_choices = HashMap::new();
        table_choices.insert(
            2,
            vec![
                "推门进屋".to_owned(),
                "转身离开".to_owned(),
                "大声呼喊".to_owned(),
            ],
        );
        let options = ExportOptions {
            table_choices,
            ..Default::default()
        };
        let txt = export_txt(&messages, &options);
        assert!(
            txt.contains("〔路线选择〕\n1. 推门进屋\n2. 转身离开\n3. 大声呼喊\n"),
            "table candidates missing:\n{txt}"
        );
        assert!(txt.contains("→ 本轮选择：我摸向窗边的灯"));
    }

    #[test]
    fn export_falls_back_to_reply_options_when_that_floor_has_no_table_candidates() {
        let messages = vec![
            message(1, "user", "我推开门"),
            message(
                2,
                "assistant",
                "<contents>屋里很暗。</contents><options>1. 推门进屋\n2. 转身离开</options>",
            ),
            message(3, "user", "我推门进屋"),
        ];
        let mut table_choices = HashMap::new();
        table_choices.insert(1, vec!["无关的一层".to_owned()]);
        let options = ExportOptions {
            table_choices,
            ..Default::default()
        };
        let txt = export_txt(&messages, &options);
        assert!(txt.contains("〔路线选择〕\n1. 推门进屋\n2. 转身离开\n"));
        assert!(!txt.contains("无关的一层"));
    }

    #[test]
    fn parses_multiline_options_with_subtags_and_trims_tips() {
        let raw = "<contents>灯灭了。</contents><options>\n1. 推门进屋 tips：触发隐藏剧情\n2. <option>爬上屋顶</option>\n3. 查看木箱（tips：获得线索）\n</options>";
        assert_eq!(
            reply_options(raw),
            vec![
                "推门进屋".to_owned(),
                "爬上屋顶".to_owned(),
                "查看木箱".to_owned()
            ]
        );

        let messages = vec![
            message(1, "user", "我推开门"),
            message(2, "assistant", raw),
            message(3, "user", "我爬上屋顶"),
        ];
        let txt = export_txt(&messages, &ExportOptions::default());
        assert!(txt.contains("〔路线选择〕\n1. 推门进屋\n2. 爬上屋顶\n3. 查看木箱\n"));
        assert!(!txt.contains("tips"), "tips 说明不应进导出文本");
    }

    #[test]
    fn choice_export_keeps_easter_eggs_and_variable_blocks_stripped() {
        let messages = vec![
            message(1, "user", "我推开门"),
            message(
                2,
                "assistant",
                "<contents>灯灭了。</contents><details><summary>彩蛋</summary>喵</details><UpdateVariable>{\"hp\":90}</UpdateVariable><options>1. 推门进屋\n2. 转身离开</options>",
            ),
            message(3, "user", "我推门进屋"),
        ];
        let txt = export_txt(&messages, &ExportOptions::default());
        assert!(txt.contains("灯灭了。"));
        assert!(!txt.contains("彩蛋"), "details 彩蛋应继续被剥掉");
        assert!(!txt.contains("UpdateVariable"), "变量块应继续被剥掉");
        assert!(txt.contains("→ 本轮选择：我推门进屋"));
    }

    #[test]
    fn reply_options_does_not_truncate_nested_choice_subtags() {
        let raw = "<contents>岔路口。</contents><options><choice>向左走</choice><choice>向右走</choice><choice>留在原地</choice></options>";
        assert_eq!(
            reply_options(raw),
            vec![
                "向左走".to_owned(),
                "向右走".to_owned(),
                "留在原地".to_owned(),
            ]
        );
        // 顶层裸 `<choice>` 容器仍能正常解析。
        let standalone = "<contents>岔路口。</contents><choice>1. 翻墙\n2. 敲门</choice>";
        assert_eq!(
            reply_options(standalone),
            vec!["翻墙".to_owned(), "敲门".to_owned()]
        );
    }

    #[test]
    fn export_splits_ui_chat_action_and_dice_outcome_paragraphs() {
        // 真实 UI（ChatView.tsx）发送 `<action>\n\n<diceOutcome>`，导出应拆出 `检定：` 行。
        let messages = vec![
            message(1, "user", "开始"),
            message(
                2,
                "assistant",
                "<contents>档案室一片漆黑。</contents><options><choice>摸黑找开关</choice><choice>借月光检查桌面</choice></options>",
            ),
            message(
                3,
                "user",
                "借月光检查桌面\n\n艾拉·侦查：d100=24 ≤ 50，成功\n目标值 50（角色表）",
            ),
            message(
                4,
                "assistant",
                "<contents>你摸到一本泛黄的笔记本。</contents><options>1. 翻开查看\n2. 收进包里</options>",
            ),
            message(
                5,
                "user",
                "翻开查看\n\n（检定：感知 d100=18 / 困难 ≤25 → 困难成功）",
            ),
            message(
                6,
                "assistant",
                "<contents>纸页间夹着一张门禁卡。</contents><options>1. 拿走\n2. 拍照</options>",
            ),
            // 普通两段玩家行动（不含检定结果）不得误拆成 `检定：` 行。
            message(7, "user", "我先拍了照。\n\n然后把门禁卡原样放回。"),
        ];
        let txt = export_txt(&messages, &ExportOptions::default());
        assert!(
            txt.contains(
                "→ 本轮选择：借月光检查桌面\n检定：艾拉·侦查：d100=24 ≤ 50，成功 目标值 50（角色表）\n"
            ),
            "AcuDice 检定结果未拆出：\n{txt}"
        );
        assert!(
            txt.contains("→ 本轮选择：翻开查看\n检定：感知 d100=18 / 困难 ≤25 → 困难成功\n"),
            "DicePanel 检定结果未拆出：\n{txt}"
        );
        assert!(
            txt.contains("→ 本轮选择：我先拍了照。 然后把门禁卡原样放回。\n"),
            "普通多段输入不应被误拆：\n{txt}"
        );
        assert_eq!(txt.matches("\n检定：").count(), 2, "只应拆出 2 条检定行");
    }
}
