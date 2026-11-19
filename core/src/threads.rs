use serde::{Deserialize, Serialize};

/// 对话级剧情伏笔条目（对齐 Kotlin `Threads.Thread`）：记录哪一楼埋线、打算怎么收、在哪一楼收掉。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PlotThread {
    pub id: i32,
    pub text: String,
    pub opened: i32,
    #[serde(default)]
    pub payoff: String,
    #[serde(default)]
    pub closed: Option<i32>,
}

/// 单局对话的伏笔表，构思 / 正文阶段由 agent 工具动态维护，未收的线每轮注入构思提示词。
#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq, Eq)]
#[serde(rename_all = "camelCase", default)]
pub struct ThreadBook {
    pub items: Vec<PlotThread>,
}

impl ThreadBook {
    #[must_use]
    pub fn open(&self) -> Vec<&PlotThread> {
        self.items
            .iter()
            .filter(|item| item.closed.is_none())
            .collect()
    }

    pub fn open_thread(
        &mut self,
        floor: i32,
        text: &str,
        payoff: &str,
    ) -> std::result::Result<i32, String> {
        let trimmed = text.trim();
        if trimmed.is_empty() {
            return Err("伏笔内容不能为空".into());
        }
        let next_id = self.items.iter().map(|item| item.id).max().unwrap_or(0) + 1;
        self.items.push(PlotThread {
            id: next_id,
            text: trimmed.to_owned(),
            opened: floor,
            payoff: payoff.trim().to_owned(),
            closed: None,
        });
        Ok(next_id)
    }

    pub fn close_thread(&mut self, floor: i32, id: i32) -> std::result::Result<(), String> {
        let Some(found) = self
            .items
            .iter_mut()
            .find(|item| item.id == id && item.closed.is_none())
        else {
            return Err(format!("没有未收的 #{id}"));
        };
        found.closed = Some(floor);
        Ok(())
    }

    /// 注入构思 / 正文提示词的未收伏笔段（对齐 Kotlin `Threads.note()`）。
    #[must_use]
    pub fn note(&self) -> Option<String> {
        let open = self.open();
        if open.is_empty() {
            return None;
        }
        let lines: Vec<String> = open
            .into_iter()
            .map(|item| {
                let tail = if item.payoff.trim().is_empty() {
                    String::new()
                } else {
                    format!(" → {}", item.payoff.trim())
                };
                format!("#{}（第 {} 楼）{}{}", item.id, item.opened, item.text, tail)
            })
            .collect();
        Some(format!(
            "【伏笔表（未收）】\n{}\n这一轮收掉了哪条就调 thread_close；埋了新的就调 thread_open。",
            lines.join("\n")
        ))
    }

    /// 删楼或分支至 `floor` 后：之后埋的伏笔丢掉，之后收掉的重新标回未收（对齐 Kotlin `Threads.rewind`）。
    pub fn rewind(&mut self, floor: i32) {
        self.items.retain(|item| item.opened <= floor);
        for item in &mut self.items {
            if item.closed.is_some_and(|closed_at| closed_at > floor) {
                item.closed = None;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn open_close_note_and_rewind_match_kotlin_semantics() {
        let mut book = ThreadBook::default();
        assert!(book.note().is_none());

        let id1 = book.open_thread(1, "神秘怀表", "教堂揭晓来源").unwrap();
        let id2 = book.open_thread(3, "港口黑影", "").unwrap();
        assert_eq!(id1, 1);
        assert_eq!(id2, 2);

        let note = book.note().unwrap();
        assert!(note.contains("#1（第 1 楼）神秘怀表 → 教堂揭晓来源"));
        assert!(note.contains("#2（第 3 楼）港口黑影"));

        book.close_thread(4, id1).unwrap();
        assert!(book.close_thread(5, id1).is_err());
        assert_eq!(book.open().len(), 1);
        assert_eq!(book.open()[0].id, id2);

        // 回滚到第 2 楼：第 3 楼埋的 #2 丢掉，第 4 楼收掉的 #1 重新打开。
        book.rewind(2);
        assert_eq!(book.items.len(), 1);
        assert_eq!(book.items[0].id, id1);
        assert_eq!(book.items[0].closed, None);
    }
}
