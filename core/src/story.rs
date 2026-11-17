use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Thread {
    pub id: String,
    pub title: String,
    pub status: String,
    #[serde(default)]
    pub note: String,
    #[serde(default)]
    pub next: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Clue {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub detail: String,
    /// hidden / hinted / revealed
    #[serde(default)]
    pub state: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Script {
    pub name: String,
    #[serde(default)]
    pub text: String,
    #[serde(default)]
    pub progress: i64,
}

/// Long-running narrative tools: plot threads, clues, offered choices and an
/// optional screenplay excerpt. It is injected into the next prompt, so the
/// model can follow threads without re-reading the whole transcript.
#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct StoryState {
    #[serde(default)]
    pub threads: Vec<Thread>,
    #[serde(default)]
    pub clues: Vec<Clue>,
    #[serde(default)]
    pub options: Vec<String>,
    #[serde(default)]
    pub script: Option<Script>,
}

impl StoryState {
    pub fn prompt(&self) -> Option<String> {
        let mut parts: Vec<String> = Vec::new();
        if !self.threads.is_empty() {
            parts.push(
                "【剧情线程】\n".to_owned()
                    + &self
                        .threads
                        .iter()
                        .filter(|item| !item.title.trim().is_empty())
                        .map(|item| {
                            format!(
                                "- [{}] {}｜{}｜下一步：{}",
                                if item.status.trim().is_empty() {
                                    "进行中"
                                } else {
                                    item.status.trim()
                                },
                                item.title.trim(),
                                item.note.trim(),
                                item.next.trim()
                            )
                        })
                        .collect::<Vec<_>>()
                        .join("\n"),
            );
        }
        if !self.clues.is_empty() {
            parts.push(
                "【伏笔与线索】\n".to_owned()
                    + &self
                        .clues
                        .iter()
                        .filter(|item| !item.title.trim().is_empty())
                        .map(|item| {
                            format!(
                                "- [{}] {}｜{}",
                                if item.state.trim().is_empty() {
                                    "未揭示"
                                } else {
                                    item.state.trim()
                                },
                                item.title.trim(),
                                item.detail.trim()
                            )
                        })
                        .collect::<Vec<_>>()
                        .join("\n"),
            );
        }
        if !self.options.is_empty() {
            parts.push(
                "【玩家可选行动】\n".to_owned()
                    + &self
                        .options
                        .iter()
                        .map(|item| format!("- {}", item.trim()))
                        .collect::<Vec<_>>()
                        .join("\n"),
            );
        }
        if let Some(script) = self
            .script
            .as_ref()
            .filter(|item| !item.text.trim().is_empty())
        {
            parts.push(format!(
                "【剧本：{}（进度 {}%）】\n下面是剧本当前进度附近的原文。本轮沿着它把接下来的情节自然地演出来，不照抄原文，不一次演完；玩家偏离剧本时尊重玩家的选择，不硬拉回主线，等合适的时机再靠拢。\n<script>\n{}\n</script>",
                script.name.trim(),
                script.progress.clamp(0, 100),
                script.text.trim()
            ));
        }
        (!parts.is_empty()).then(|| parts.join("\n\n"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn renders_threads_clues_options_and_script() {
        let state = StoryState {
            threads: vec![Thread {
                id: "t1".into(),
                title: "失踪的船".into(),
                status: "进行中".into(),
                note: "港口封了".into(),
                next: "找到船主".into(),
            }],
            clues: vec![Clue {
                id: "c1".into(),
                title: "半张航海图".into(),
                detail: "缺了右上角".into(),
                state: "已提示".into(),
            }],
            options: vec!["去码头".into()],
            script: Some(Script {
                name: "序章".into(),
                text: "雨停了。".into(),
                progress: 20,
            }),
        };
        let prompt = state.prompt().unwrap();
        assert!(prompt.contains("失踪的船"));
        assert!(prompt.contains("半张航海图"));
        assert!(prompt.contains("去码头"));
        assert!(prompt.contains("<script>"));
    }
}
