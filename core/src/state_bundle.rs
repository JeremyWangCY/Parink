use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::memory::ChatMemory;
use crate::story::StoryState;
use crate::threads::PlotThread;

/// jsonl 首行 `chat_metadata.gorp_state` 承载的单局对话完整状态（不含插图 PNG）。
/// 对齐 Kotlin `StateBundle.GorpState`：插图只在同库分支时按映射整目录拷，绝不进 jsonl。
#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq)]
#[serde(rename_all = "camelCase", default)]
pub struct GorpState {
    /// 导出时按楼层顺序记下的旧楼 id；导入时与新插入楼 id 一一配对重映射。
    pub floor_ids: Vec<i64>,
    pub memory: ChatMemory,
    pub story: StoryState,
    /// 对话伏笔列表（按楼层序号记，分支时按目标楼层截断回滚）。
    pub threads: Vec<PlotThread>,
    /// 评审日志，键为旧 `message_id`（JSON 对象键会自动转为字符串）。
    pub reviews: BTreeMap<i64, Value>,
    /// 分支树元数据预留扩展位；单聊导入无法重建跨对话父子关系，导入时不写回。
    pub branches: Vec<Value>,
}

/// 按楼层顺序把旧楼 id 和新楼 id 配成一张映射表；两边长度不等时以短的为准。
#[must_use]
pub fn build_id_map(old_ids: &[i64], new_ids: &[i64]) -> BTreeMap<i64, i64> {
    old_ids
        .iter()
        .copied()
        .zip(new_ids.iter().copied())
        .collect()
}

/// 把长期记忆里所有按楼 id 记账的引用统一换成新楼 id；不在映射表内的条目直接丢弃，
/// 避免分支或导入后留下指向不存在楼层的孤儿记录。
#[must_use]
pub fn remap_memory(memory: &ChatMemory, id_map: &BTreeMap<i64, i64>) -> ChatMemory {
    let summaries = memory
        .summaries
        .iter()
        .filter_map(|summary| {
            let from = *id_map.get(&summary.from)?;
            let to = *id_map.get(&summary.to)?;
            let mut next = summary.clone();
            next.from = from;
            next.to = to;
            Some(next)
        })
        .collect();

    let tables = memory
        .tables
        .iter()
        .filter_map(|snapshot| {
            let at = *id_map.get(&snapshot.at)?;
            let mut next = snapshot.clone();
            next.at = at;
            Some(next)
        })
        .collect();

    let options = memory.options.as_ref().and_then(|options| {
        let at = *id_map.get(&options.at)?;
        let mut next = options.clone();
        next.at = at;
        Some(next)
    });

    let script = memory
        .script
        .iter()
        .filter_map(|mark| {
            let at = *id_map.get(&mark.at)?;
            let mut next = mark.clone();
            next.at = at;
            Some(next)
        })
        .collect();

    let mut out = ChatMemory {
        summaries,
        tables,
        options,
        script,
        revision: memory.revision,
    };
    out.ensure_codes();
    out
}

/// 重映射评审记录的键（旧 `message_id` → 新 `message_id`）及内部 `messageId` / `chatId` 字段；
/// 映射不到的评审记录直接丢弃。
#[must_use]
pub fn remap_reviews(
    reviews: &BTreeMap<i64, Value>,
    id_map: &BTreeMap<i64, i64>,
    target_chat_id: &str,
) -> BTreeMap<i64, Value> {
    reviews
        .iter()
        .filter_map(|(old_id, value)| {
            let new_id = *id_map.get(old_id)?;
            let mut next = value.clone();
            if let Some(obj) = next.as_object_mut() {
                obj.insert("messageId".into(), json!(new_id));
                obj.insert("chatId".into(), json!(target_chat_id));
            }
            Some((new_id, next))
        })
        .collect()
}

/// 从 JSONL 首行 `chat_metadata.gorp_state` 读取私有状态包；老格式或格式损坏一律返回 `None`，
/// 调用方按普通对话楼层继续导入，不报错。
#[must_use]
pub fn read_state_from_jsonl(jsonl: &str) -> Option<GorpState> {
    let head = jsonl.lines().map(str::trim).find(|line| !line.is_empty())?;
    let root: Value = serde_json::from_str(head).ok()?;
    let state_value = root.get("chat_metadata")?.get("gorp_state")?;
    if !state_value.is_object() {
        return None;
    }
    let mut state: GorpState = serde_json::from_value(state_value.clone()).ok()?;
    state.memory.ensure_codes();
    Some(state)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::memory::{Options, ScriptMark, Summary, TableSnapshot};
    use crate::sheets::TableData;
    use crate::story::{Clue, Script, Thread};

    fn sample_tables(text: &str) -> TableData {
        let mut row = BTreeMap::new();
        row.insert("row_id".into(), "1".into());
        row.insert("内容".into(), text.into());
        let mut data = TableData::new();
        data.insert("actors".into(), vec![row]);
        data
    }

    #[test]
    fn build_id_map_stops_at_shorter_slice() {
        assert_eq!(
            build_id_map(&[10, 20, 30], &[101, 205, 399]),
            BTreeMap::from([(10, 101), (20, 205), (30, 399)])
        );
        assert_eq!(
            build_id_map(&[10, 20, 30], &[101]),
            BTreeMap::from([(10, 101)])
        );
        assert_eq!(
            build_id_map(&[10], &[101, 205]),
            BTreeMap::from([(10, 101)])
        );
    }

    #[test]
    fn remap_memory_keeps_mapped_and_drops_orphans() {
        let id_map = build_id_map(&[10, 20, 30], &[101, 205, 399]);
        let memory = ChatMemory {
            summaries: vec![
                Summary {
                    from: 10,
                    to: 20,
                    text: "有效纪要".into(),
                    code: "S0010".into(),
                },
                Summary {
                    from: 20,
                    to: 99,
                    text: "越界纪要".into(),
                    code: "S0020".into(),
                },
            ],
            tables: vec![
                TableSnapshot {
                    at: 20,
                    data: sample_tables("角色甲"),
                    filled: vec!["角色表".into()],
                },
                TableSnapshot {
                    at: 99,
                    data: sample_tables("孤儿"),
                    filled: vec!["角色表".into()],
                },
            ],
            options: Some(Options {
                at: 30,
                items: vec!["去码头".into()],
            }),
            script: vec![
                ScriptMark { at: 10, offset: 42 },
                ScriptMark { at: 99, offset: 99 },
            ],
            revision: 3,
        };

        let remapped = remap_memory(&memory, &id_map);
        assert_eq!(remapped.summaries.len(), 1);
        assert_eq!(remapped.summaries[0].from, 101);
        assert_eq!(remapped.summaries[0].to, 205);
        assert_eq!(remapped.summaries[0].code, "S0010");
        assert_eq!(remapped.tables.len(), 1);
        assert_eq!(remapped.tables[0].at, 205);
        assert_eq!(remapped.tables[0].filled, vec!["角色表".to_string()]);
        assert_eq!(
            remapped.options,
            Some(Options {
                at: 399,
                items: vec!["去码头".into()],
            })
        );
        assert_eq!(
            remapped.script,
            vec![ScriptMark {
                at: 101,
                offset: 42,
            }]
        );

        let truncated = remap_memory(&memory, &build_id_map(&[10, 20], &[101, 205]));
        assert!(truncated.options.is_none());
    }

    #[test]
    fn remap_reviews_updates_keys_message_id_and_chat_id() {
        let id_map = build_id_map(&[10, 20], &[101, 205]);
        let mut reviews = BTreeMap::new();
        reviews.insert(
            20,
            json!({
                "messageId": 20,
                "chatId": "old-chat",
                "original": "原文",
                "revised": "修改",
                "score": 88,
                "issues": [],
                "fixes": [],
                "applied": 0,
                "at": 123,
                "model": "m1",
            }),
        );
        reviews.insert(
            99,
            json!({
                "messageId": 99,
                "chatId": "old-chat",
                "original": "越界",
            }),
        );

        let remapped = remap_reviews(&reviews, &id_map, "new-chat");
        assert_eq!(remapped.len(), 1);
        let entry = remapped.get(&205).unwrap();
        assert_eq!(entry["messageId"], 205);
        assert_eq!(entry["chatId"], "new-chat");
        assert_eq!(entry["score"], 88);
    }

    #[test]
    fn read_state_from_jsonl_round_trips_and_returns_none_on_legacy() {
        let state = GorpState {
            floor_ids: vec![10, 20],
            memory: ChatMemory {
                summaries: vec![Summary {
                    from: 10,
                    to: 20,
                    text: "摘要".into(),
                    code: String::new(),
                }],
                tables: vec![TableSnapshot {
                    at: 20,
                    data: sample_tables("甲"),
                    filled: vec!["角色表".into()],
                }],
                options: None,
                script: vec![],
                revision: 0,
            },
            story: StoryState {
                threads: vec![Thread {
                    id: "t1".into(),
                    title: "失踪案".into(),
                    status: "进行中".into(),
                    note: "港口".into(),
                    next: "查账".into(),
                }],
                clues: vec![Clue::default()],
                options: vec!["去码头".into()],
                script: Some(Script {
                    name: "第一章".into(),
                    text: "下雨了".into(),
                    progress: 10,
                }),
            },
            threads: vec![PlotThread {
                id: 1,
                text: "港口黑影".into(),
                opened: 1,
                payoff: "第三章揭晓".into(),
                closed: None,
            }],
            reviews: BTreeMap::from([(20, json!({"messageId": 20, "chatId": "c1", "score": 90}))]),
            branches: vec![],
        };

        let head = json!({
            "chat_metadata": {
                "gorp": true,
                "chatId": "c1",
                "title": "测试",
                "gorp_state": state,
            }
        });
        let jsonl = format!("{head}\n{{\"is_user\":true,\"mes\":\"hi\"}}\n");
        let parsed = read_state_from_jsonl(&jsonl).unwrap();
        assert_eq!(parsed.floor_ids, vec![10, 20]);
        assert_eq!(parsed.memory.summaries[0].code, "S0010");
        assert_eq!(parsed.story.threads[0].title, "失踪案");
        assert_eq!(parsed.reviews.get(&20).unwrap()["score"], 90);

        let legacy = "{\"user_name\":\"你\",\"character_name\":\"角色\"}\n{\"is_user\":true,\"mes\":\"hi\"}\n";
        assert!(read_state_from_jsonl(legacy).is_none());

        let legacy_meta = "{\"chat_metadata\":{}}\n{\"is_user\":true,\"mes\":\"hi\"}\n";
        assert!(read_state_from_jsonl(legacy_meta).is_none());
    }
}
