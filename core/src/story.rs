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

/// Long-running narrative tools: plot threads, clues, and offered choices.
/// It is injected into the next prompt, so the model can follow threads
/// without re-reading the whole transcript.
#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct StoryState {
    #[serde(default)]
    pub threads: Vec<Thread>,
    #[serde(default)]
    pub clues: Vec<Clue>,
    #[serde(default)]
    pub options: Vec<String>,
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
        (!parts.is_empty()).then(|| parts.join("\n\n"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn renders_threads_clues_and_options() {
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
        };
        let prompt = state.prompt().unwrap();
        assert!(prompt.contains("失踪的船"));
        assert!(prompt.contains("半张航海图"));
        assert!(prompt.contains("去码头"));
    }
}
