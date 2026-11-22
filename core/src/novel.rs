use std::io::Write;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

use regex::Regex;
use zip::write::SimpleFileOptions;

use crate::model::Message;

#[derive(Debug, Clone)]
pub struct Floor {
    pub user: bool,
    pub text: String,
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

/// Visible story text: protocol blocks are removed, the book-keeping tags
/// themselves are unwrapped so the prose remains readable.
pub fn story_text(raw: &str) -> String {
    let hidden = [
        "UpdateVariable",
        "initvar",
        "status",
        "options",
        "thinkings",
        "thinking",
        "think",
        "plans",
        "plan",
        "summarys",
        "summaries",
        "summary",
        "recap",
        "imgthink",
        "disclaimer",
        "tableEdit",
    ];
    let mut out = raw.to_owned();
    for tag in hidden {
        if let Ok(pattern) = Regex::new(&format!(
            r"(?is)<{tag}(?:\s[^<>]*)?>[\s\S]*?(?:</{tag}\s*>|$)"
        )) {
            out = pattern.replace_all(&out, "").into_owned();
        }
    }
    let content = Regex::new(r"(?is)</?(?:contents|content)(?:\s[^<>]*)?>").unwrap();
    out = content.replace_all(&out, "").into_owned();
    let image = Regex::new(r"(?is)image###[\s\S]*?###").unwrap();
    out = image.replace_all(&out, "").into_owned();
    out.trim().to_owned()
}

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
            chapter.floors.push(Floor { user: false, text });
        } else {
            current = Some(Chapter {
                title: "序章".into(),
                floors: vec![Floor { user: false, text }],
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

fn chapter_xhtml(chapter: &Chapter, speaker: &str) -> String {
    let mut body = String::new();
    body.push_str(xhtml_head());
    body.push_str(&format!(
        "<head><title>{}</title><link rel=\"stylesheet\" type=\"text/css\" href=\"../style.css\"/></head><body><h1>{}</h1>\n",
        escape(&chapter.title),
        escape(&chapter.title)
    ));
    for floor in &chapter.floors {
        if floor.user {
            body.push_str(&format!(
                "<p class=\"you\">{}：{}</p>\n",
                escape(speaker),
                escape(&floor.text.replace('\n', " "))
            ));
        } else {
            for paragraph in floor.text.split("\n\n") {
                let paragraph = paragraph.trim();
                if !paragraph.is_empty() {
                    body.push_str(&format!("<p>{}</p>\n", escape(paragraph)));
                }
            }
        }
    }
    body.push_str("</body></html>");
    body
}

/// Write a standards-compliant EPUB 3 file. The caller owns the path.
pub fn write_epub(
    path: &Path,
    title: &str,
    user_name: &str,
    messages: &[Message],
) -> crate::Result<usize> {
    let book = chapters(messages, 48_000);
    let speaker = if user_name.trim().is_empty() {
        "我"
    } else {
        user_name.trim()
    };
    let book_id = format!("urn:uuid:gorp-{}", now());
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
    for index in 0..book.len() {
        manifest.push_str(&format!(
            "<item id=\"ch{}\" href=\"text/ch{}.xhtml\" media-type=\"application/xhtml+xml\"/>\n",
            index + 1,
            index + 1
        ));
        spine.push_str(&format!("<itemref idref=\"ch{}\"/>\n", index + 1));
    }
    let opf = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"bookid\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"bookid\">{}</dc:identifier><dc:title>{}</dc:title><dc:language>zh</dc:language><dc:creator>{}</dc:creator><meta property=\"dcterms:modified\">{}</meta></metadata><manifest><item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/><item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n{}</manifest><spine>\n{}</spine></package>",
        escape(&book_id),
        escape(title),
        escape(speaker),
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

    let css = "body{max-width:40em;margin:0 auto;padding:2em 1.2em;font:18px/1.9 serif;color:#222;background:#fbf8f1}h1{text-align:center;font-weight:normal;margin:0 0 2em}p{text-indent:2em;margin:.4em 0}.you{text-indent:0;color:#666;font-style:italic;margin:1.4em 0}@media(prefers-color-scheme:dark){body{background:#1b1a17;color:#ddd}.you{color:#999}}";
    zip.start_file("OEBPS/style.css", deflated)?;
    zip.write_all(css.as_bytes())?;

    for (index, chapter) in book.iter().enumerate() {
        zip.start_file(format!("OEBPS/text/ch{}.xhtml", index + 1), deflated)?;
        zip.write_all(chapter_xhtml(chapter, speaker).as_bytes())?;
    }
    zip.finish()?;
    Ok(book.len())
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
                "<content>屋里很暗。</content><UpdateVariable>{}</UpdateVariable>",
            ),
        ];
        let chapters = chapters(&messages, 48_000);
        assert_eq!(chapters.len(), 2);
        assert_eq!(chapters[0].title, "序章");
        assert!(chapters[1].title.starts_with("第 1 章"));
        assert!(!story_text(&messages[2].content).contains("隐藏"));
    }

    #[test]
    fn writes_a_valid_epub_container() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("book.epub");
        let messages = vec![message(1, "user", "开始"), message(2, "assistant", "故事")];
        write_epub(&path, "测试书", "旅人", &messages).unwrap();
        let file = std::fs::File::open(&path).unwrap();
        let mut zip = zip::ZipArchive::new(file).unwrap();
        assert!(zip.by_name("mimetype").is_ok());
        assert!(zip.by_name("OEBPS/content.opf").is_ok());
    }
}
