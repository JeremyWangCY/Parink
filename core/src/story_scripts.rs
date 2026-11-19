use std::collections::BTreeMap;
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::{CoreError, Result, Store};

pub const DEFAULT_STEP: usize = 1500;
pub const MIN_STEP: usize = 500;
pub const MAX_STEP: usize = 6000;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct StoryScriptSummary {
    pub name: String,
    pub chars: usize,
}

/// 独立剧本库：小说、大纲或剧本的纯文本，存在 `<root>/scripts/<名字>.txt`。
/// 对齐 Kotlin `dev.gorp.app.data.story.StoryScripts`。
pub struct StoryScripts {
    root: PathBuf,
}

impl StoryScripts {
    pub fn new(root: impl Into<PathBuf>) -> Self {
        Self { root: root.into() }
    }

    pub fn root(&self) -> &Path {
        &self.root
    }

    pub fn names(&self) -> Result<Vec<String>> {
        let mut list = match fs::read_dir(&self.root) {
            Ok(entries) => entries
                .filter_map(|entry| entry.ok())
                .filter(|entry| {
                    entry
                        .file_type()
                        .map(|kind| kind.is_file())
                        .unwrap_or(false)
                })
                .filter_map(|entry| entry.file_name().into_string().ok())
                .filter_map(|name| name.strip_suffix(".txt").map(str::to_owned))
                .collect::<Vec<_>>(),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Vec::new(),
            Err(error) => return Err(error.into()),
        };
        list.sort();
        Ok(list)
    }

    pub fn summaries(&self) -> Result<Vec<StoryScriptSummary>> {
        self.names()?
            .into_iter()
            .map(|name| {
                let chars = self
                    .text(&name)?
                    .map(|body| body.chars().count())
                    .unwrap_or(0);
                Ok(StoryScriptSummary { name, chars })
            })
            .collect()
    }

    pub fn text(&self, name: &str) -> Result<Option<String>> {
        let path = self.script_file(name)?;
        match fs::read_to_string(path) {
            Ok(text) => Ok(Some(text)),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(None),
            Err(error) => Err(error.into()),
        }
    }

    /// 存一个剧本，重名时加序号（`name 2`, `name 3`）；返回实际保存的名字。
    pub fn import(&self, name: &str, text: &str) -> Result<String> {
        let normalized = normalize(text);
        if normalized.trim().is_empty() {
            return Err(CoreError::Invalid("剧本正文不能为空".into()));
        }
        fs::create_dir_all(&self.root)?;
        let stem = name.rsplit_once('.').map(|(head, _)| head).unwrap_or(name);
        let sanitized: String = stem
            .chars()
            .map(|c| {
                if matches!(c, '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|') {
                    '_'
                } else {
                    c
                }
            })
            .collect();
        let base = sanitized.trim();
        let base = if base.is_empty() || base == "." || base == ".." {
            "剧本"
        } else {
            base
        };
        let mut unique = base.to_owned();
        let mut n = 2usize;
        while self.root.join(format!("{unique}.txt")).exists() {
            unique = format!("{base} {n}");
            n += 1;
        }
        let target = self.root.join(format!("{unique}.txt"));
        let temp = self.root.join(format!("{unique}.txt.tmp"));
        fs::write(&temp, normalized.as_bytes())?;
        if fs::rename(&temp, &target).is_err() {
            let _ = fs::remove_file(&target);
            fs::rename(&temp, &target)?;
        }
        Ok(unique)
    }

    /// 从原始文件名和字节导入 TXT / Markdown / EPUB；返回实际保存的名字。
    pub fn import_bytes(&self, file_name: &str, bytes: &[u8]) -> Result<String> {
        let lower = file_name.trim().to_ascii_lowercase();
        let text = if lower.ends_with(".epub") {
            epub(bytes)?
        } else {
            decode(bytes)
        };
        if text.trim().is_empty() {
            return Err(CoreError::Invalid("没有读到文字".into()));
        }
        self.import(file_name, &text)
    }

    pub fn delete(&self, name: &str) -> Result<bool> {
        let path = self.script_file(name)?;
        match fs::remove_file(path) {
            Ok(()) => Ok(true),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(false),
            Err(error) => Err(error.into()),
        }
    }

    fn script_file(&self, name: &str) -> Result<PathBuf> {
        let trimmed = name.trim();
        if trimmed.is_empty()
            || trimmed.contains('/')
            || trimmed.contains('\\')
            || trimmed.contains("..")
            || trimmed == "."
        {
            return Err(CoreError::Invalid("剧本名字无效".into()));
        }
        Ok(self.root.join(format!("{trimmed}.txt")))
    }
}

impl Store {
    pub fn story_scripts(&self) -> StoryScripts {
        StoryScripts::new(self.root().join("scripts"))
    }
}

/// 文本文件按 UTF-8 读，不是合法 UTF-8 就按 GB18030 解码（老的中文 TXT 小说多是 GBK）。
pub fn decode(bytes: &[u8]) -> String {
    let raw = match std::str::from_utf8(bytes) {
        Ok(text) => text.to_owned(),
        Err(_) => decode_gb18030(bytes),
    };
    raw.strip_prefix('\u{FEFF}').unwrap_or(&raw).to_owned()
}

#[cfg(windows)]
fn decode_gb18030(bytes: &[u8]) -> String {
    const CP_GB18030: u32 = 54936;
    extern "system" {
        fn MultiByteToWideChar(
            code_page: u32,
            flags: u32,
            multi_byte_str: *const u8,
            cb_multi_byte: i32,
            wide_char_str: *mut u16,
            cch_wide_char: i32,
        ) -> i32;
    }
    if bytes.is_empty() {
        return String::new();
    }
    let Ok(len) = i32::try_from(bytes.len()) else {
        return String::from_utf8_lossy(bytes).into_owned();
    };
    unsafe {
        let needed =
            MultiByteToWideChar(CP_GB18030, 0, bytes.as_ptr(), len, std::ptr::null_mut(), 0);
        if needed <= 0 {
            return String::from_utf8_lossy(bytes).into_owned();
        }
        let mut wide = vec![0u16; needed as usize];
        let written = MultiByteToWideChar(
            CP_GB18030,
            0,
            bytes.as_ptr(),
            len,
            wide.as_mut_ptr(),
            needed,
        );
        if written <= 0 {
            return String::from_utf8_lossy(bytes).into_owned();
        }
        String::from_utf16_lossy(&wide[..written as usize])
    }
}

#[cfg(not(windows))]
fn decode_gb18030(bytes: &[u8]) -> String {
    String::from_utf8_lossy(bytes).into_owned()
}

pub fn normalize(text: &str) -> String {
    static BLANK_RE: OnceLock<Regex> = OnceLock::new();
    let unified = text.replace("\r\n", "\n").replace('\r', "\n");
    let re = BLANK_RE.get_or_init(|| Regex::new(r"\n{3,}").unwrap());
    re.replace_all(&unified, "\n\n").trim().to_owned()
}

/// 把字符偏移挪到最近的段落开头（往后找不超过 300 字，找不到就原地）。
pub fn align(text: &str, offset: usize) -> usize {
    let chars: Vec<char> = text.chars().collect();
    if offset == 0 {
        return 0;
    }
    if offset >= chars.len() {
        return chars.len();
    }
    match chars[offset..].iter().position(|&c| c == '\n') {
        Some(delta) if delta <= 300 => offset + delta + 1,
        _ => offset,
    }
}

/// 按段落切块，每块大约 `step` 字；返回各块的字符起点。
pub fn chunks(text: &str, step: usize) -> Vec<usize> {
    let total = text.chars().count();
    let size = step.max(1);
    let mut starts = vec![0usize];
    let mut position = 0usize;
    while position.saturating_add(size) < total {
        let next = align(text, position + size);
        if next <= position {
            break;
        }
        starts.push(next);
        position = next;
    }
    starts
}

/// 从 `offset`（字符偏移）起的原文：本轮要推进的一段加上下一段的开头，给模型看走向。
pub fn excerpt(text: &str, offset: usize, step: usize) -> String {
    let chars: Vec<char> = text.chars().collect();
    let total = chars.len();
    if total == 0 {
        return String::new();
    }
    let start = align(text, offset.min(total)).min(total);
    let end = align(text, start.saturating_add(step.saturating_mul(2))).min(total);
    if end <= start {
        return String::new();
    }
    chars[start..end]
        .iter()
        .collect::<String>()
        .trim()
        .to_owned()
}

/// 组装构思/正文看到的剧本提示词片段（对齐 Kotlin `Stages.script` + `ScriptPlugin.prompt`）。
pub fn prompt_block(name: &str, text: &str, offset: usize, step: usize) -> Option<String> {
    let total = text.chars().count();
    if total == 0 || offset >= total {
        return None;
    }
    let body = excerpt(text, offset, step);
    if body.is_empty() {
        return None;
    }
    let percent = (offset.saturating_mul(100)) / total.max(1);
    Some(format!(
        "【剧本：{name}（进度 {percent}%）】\n下面是剧本当前进度附近的原文。本轮沿着它把接下来的情节自然地演出来，不照抄原文，不一次演完；玩家偏离剧本时尊重玩家的选择，不硬拉回主线，等合适的时机再靠拢。\n<script>\n{body}\n</script>"
    ))
}

fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(hex) = std::str::from_utf8(&bytes[i + 1..i + 3]) {
                if let Ok(val) = u8::from_str_radix(hex, 16) {
                    out.push(val);
                    i += 3;
                    continue;
                }
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn attr_value(tag: &str, name: &str) -> String {
    let pattern = format!(r#"\b{name}\s*=\s*"([^"]*)""#);
    Regex::new(&pattern)
        .ok()
        .and_then(|re| re.captures(tag))
        .and_then(|caps| caps.get(1))
        .map(|m| m.as_str().to_owned())
        .unwrap_or_default()
}

/// 读 EPUB：按 spine 顺序取各章 XHTML，去掉标签。没有 OPF 时按文件名顺序。
pub fn epub(bytes: &[u8]) -> Result<String> {
    let cursor = std::io::Cursor::new(bytes);
    let mut archive = zip::ZipArchive::new(cursor)?;
    let mut files: BTreeMap<String, Vec<u8>> = BTreeMap::new();
    for i in 0..archive.len() {
        let mut entry = archive.by_index(i)?;
        if entry.is_dir() {
            continue;
        }
        let mut buf = Vec::new();
        entry.read_to_end(&mut buf)?;
        files.insert(entry.name().to_owned(), buf);
    }
    let opf_path = files.get("META-INF/container.xml").and_then(|raw| {
        let text = String::from_utf8_lossy(raw);
        static FULL_PATH_RE: OnceLock<Regex> = OnceLock::new();
        let re = FULL_PATH_RE.get_or_init(|| Regex::new(r#"full-path\s*=\s*"([^"]+)""#).unwrap());
        re.captures(&text)
            .and_then(|caps| caps.get(1))
            .map(|m| m.as_str().to_owned())
    });
    let chapters: Vec<String> = if let Some(opf_rel) = opf_path.as_deref().and_then(|p| {
        files
            .get(p)
            .map(|raw| (p, String::from_utf8_lossy(raw).into_owned()))
    }) {
        let (path_str, opf) = opf_rel;
        let dir = match path_str.rsplit_once('/') {
            Some((prefix, _)) if !prefix.is_empty() => format!("{prefix}/"),
            _ => String::new(),
        };
        static ITEM_RE: OnceLock<Regex> = OnceLock::new();
        let item_re = ITEM_RE.get_or_init(|| Regex::new(r"<item\b[^>]*>").unwrap());
        let mut manifest: BTreeMap<String, String> = BTreeMap::new();
        for m in item_re.find_iter(&opf) {
            let tag = m.as_str();
            manifest.insert(attr_value(tag, "id"), attr_value(tag, "href"));
        }
        static ITEMREF_RE: OnceLock<Regex> = OnceLock::new();
        let itemref_re = ITEMREF_RE
            .get_or_init(|| Regex::new(r#"<itemref\b[^>]*idref\s*=\s*"([^"]+)""#).unwrap());
        itemref_re
            .captures_iter(&opf)
            .filter_map(|caps| caps.get(1).and_then(|m| manifest.get(m.as_str())))
            .map(|href| format!("{dir}{}", percent_decode(href)))
            .collect()
    } else {
        files
            .keys()
            .filter(|name| {
                let lower = name.to_ascii_lowercase();
                lower.ends_with(".xhtml") || lower.ends_with(".html") || lower.ends_with(".htm")
            })
            .cloned()
            .collect()
    };

    let parts: Vec<String> = chapters
        .iter()
        .filter_map(|path| files.get(path))
        .map(|raw| strip_html(&String::from_utf8_lossy(raw)))
        .filter(|text| !text.is_empty())
        .collect();
    Ok(normalize(&parts.join("\n\n")))
}

pub fn strip_html(source: &str) -> String {
    static HEAD_SCRIPT_STYLE: OnceLock<Regex> = OnceLock::new();
    static BR_RE: OnceLock<Regex> = OnceLock::new();
    static BLOCK_END_RE: OnceLock<Regex> = OnceLock::new();
    static TAG_RE: OnceLock<Regex> = OnceLock::new();

    // regex crate 不支持回溯引用 \1，因此分别剥离 head / script / style 块。
    let hss = HEAD_SCRIPT_STYLE.get_or_init(|| {
        Regex::new(
            r"(?is)<head\b[^>]*>.*?</head>|<script\b[^>]*>.*?</script>|<style\b[^>]*>.*?</style>",
        )
        .unwrap()
    });
    let br = BR_RE.get_or_init(|| Regex::new(r"(?i)<br\s*/?>").unwrap());
    let block_end = BLOCK_END_RE
        .get_or_init(|| Regex::new(r"(?i)</(?:p|div|h[1-6]|li|section|blockquote)>").unwrap());
    let any_tag = TAG_RE.get_or_init(|| Regex::new(r"<[^>]+>").unwrap());

    let step1 = hss.replace_all(source, "");
    let step2 = br.replace_all(&step1, "\n");
    let step3 = block_end.replace_all(&step2, "\n");
    let step4 = any_tag.replace_all(&step3, "");
    let unescaped = step4
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&");
    let collapsed = unescaped
        .lines()
        .map(str::trim)
        .collect::<Vec<_>>()
        .join("\n");
    normalize(&collapsed)
}

#[cfg(test)]
mod tests {
    use std::io::Write;

    use super::*;
    use tempfile::tempdir;

    #[test]
    fn imports_lists_reads_dedupes_and_deletes_scripts() {
        let dir = tempdir().unwrap();
        let store = Store::open(dir.path()).unwrap();
        let scripts = store.story_scripts();

        let first = scripts
            .import("迷雾镇:剧本?.txt", "第一章\r\n\r\n\r\n雨夜站台。")
            .unwrap();
        assert_eq!(first, "迷雾镇_剧本_");
        let second = scripts.import("迷雾镇:剧本?.txt", "另一份正文").unwrap();
        assert_eq!(second, "迷雾镇_剧本_ 2");

        let summaries = scripts.summaries().unwrap();
        assert_eq!(summaries.len(), 2);
        assert_eq!(
            scripts.text(&first).unwrap().unwrap(),
            "第一章\n\n雨夜站台。"
        );
        assert!(scripts.text("../secret").is_err());

        assert!(scripts.delete(&second).unwrap());
        assert!(!scripts.delete(&second).unwrap());
        assert_eq!(scripts.names().unwrap(), vec!["迷雾镇_剧本_".to_string()]);
    }

    #[test]
    fn decodes_utf8_bom_and_gbk_bytes() {
        let with_bom = b"\xEF\xBB\xBF\xE5\xBC\x80\xE5\x9C\xBA\xE7\x99\xBD";
        assert_eq!(decode(with_bom), "开场白");

        #[cfg(windows)]
        {
            // "剧本" in GBK/GB18030: BE E7 B1 BE
            let gbk = [0xBEu8, 0xE7, 0xB1, 0xBE];
            assert_eq!(decode(&gbk), "剧本");
        }
    }

    #[test]
    fn chunks_aligns_excerpts_and_renders_prompt_block() {
        let para1 = "甲".repeat(8);
        let para2 = "乙".repeat(8);
        let para3 = "丙".repeat(8);
        let text = format!("{para1}\n{para2}\n{para3}");
        // Step = 6 -> offset 6 lands inside para1, next newline is 2 chars ahead (at index 8) -> aligns to 9
        let starts = chunks(&text, 6);
        assert_eq!(starts[0], 0);
        assert_eq!(starts[1], 9);

        let block = prompt_block("序章", &text, 0, 6).unwrap();
        assert!(block.contains("【剧本：序章（进度 0%）】"));
        assert!(block.contains("<script>"));
        assert!(prompt_block("序章", &text, text.chars().count(), 6).is_none());
    }

    #[test]
    fn parses_epub_spine_in_order() {
        let mut buf = Vec::new();
        {
            let mut zip = zip::ZipWriter::new(std::io::Cursor::new(&mut buf));
            let opts = zip::write::SimpleFileOptions::default();
            zip.start_file("META-INF/container.xml", opts).unwrap();
            zip.write_all(br#"<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>"#).unwrap();
            zip.start_file("OEBPS/content.opf", opts).unwrap();
            zip.write_all(
                br#"<package>
                <manifest>
                  <item id="c2" href="ch2.xhtml"/>
                  <item id="c1" href="ch1.xhtml"/>
                </manifest>
                <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
                </package>"#,
            )
            .unwrap();
            zip.start_file("OEBPS/ch2.xhtml", opts).unwrap();
            zip.write_all(
                "<html><head><title>x</title></head><body><p>第二章：重逢</p></body></html>"
                    .as_bytes(),
            )
            .unwrap();
            zip.start_file("OEBPS/ch1.xhtml", opts).unwrap();
            zip.write_all(
                "<html><body><p>第一章：出发&amp;黎明</p><script>bad()</script></body></html>"
                    .as_bytes(),
            )
            .unwrap();
            zip.finish().unwrap();
        }
        let extracted = epub(&buf).unwrap();
        assert_eq!(extracted, "第一章：出发&黎明\n\n第二章：重逢");
    }
}
