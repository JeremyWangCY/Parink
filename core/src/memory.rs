use std::collections::BTreeSet;

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::sheets::TableData;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Summary {
    pub from: i64,
    pub to: i64,
    pub text: String,
    /// 稳定编码索引（`S{from:04}`），由起始楼层 id 推导；旧数据缺字段时反序列化为空串，加载后由 [`ChatMemory::ensure_codes`] 补齐。
    #[serde(default)]
    pub code: String,
}

impl Summary {
    /// 由起始楼层 id 推导稳定编码：删楼不重编号、重新加载不变。
    pub fn code_for(from: i64) -> String {
        format!("S{:04}", from)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct TableSnapshot {
    pub at: i64,
    pub data: TableData,
    /// 这一轮填表实际覆盖到的表名清单（对齐 Kotlin `Tables.filled`）；旧数据反序列化为空，
    /// 空清单时回退到按 `data` 键是否存在判断上次填表楼层。
    #[serde(default)]
    pub filled: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Options {
    pub at: i64,
    pub items: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ScriptMark {
    pub at: i64,
    pub offset: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq, Eq)]
#[serde(rename_all = "camelCase", default)]
pub struct ChatMemory {
    pub summaries: Vec<Summary>,
    pub tables: Vec<TableSnapshot>,
    pub options: Option<Options>,
    pub script: Vec<ScriptMark>,
    #[serde(skip)]
    pub revision: u64,
}

impl ChatMemory {
    pub fn alive(mut self, alive: &BTreeSet<i64>) -> Self {
        self.summaries
            .retain(|summary| alive.contains(&summary.from) && alive.contains(&summary.to));
        self.tables.retain(|snapshot| alive.contains(&snapshot.at));
        if self
            .options
            .as_ref()
            .is_some_and(|options| !alive.contains(&options.at))
        {
            self.options = None;
        }
        self.script.retain(|mark| alive.contains(&mark.at));
        self
    }

    pub fn script_offset(&self) -> usize {
        self.script.last().map(|mark| mark.offset).unwrap_or(0)
    }

    pub fn latest_tables(&self) -> TableData {
        self.tables
            .last()
            .map(|snapshot| snapshot.data.clone())
            .unwrap_or_default()
    }

    pub fn tables_before(&self, before: i64) -> TableData {
        self.tables
            .iter()
            .rev()
            .find(|snapshot| snapshot.at < before)
            .map(|snapshot| snapshot.data.clone())
            .unwrap_or_default()
    }

    pub fn add_summary(&mut self, mut summary: Summary) {
        if summary.code.trim().is_empty() {
            summary.code = Summary::code_for(summary.from);
        }
        self.summaries
            .retain(|item| item.to < summary.from && item.from != summary.from);
        self.summaries.push(summary);
        self.summaries.sort_by_key(|item| item.from);
    }

    pub fn put_summary(&mut self, from: i64, to: i64, text: String) {
        if let Some(summary) = self.summaries.iter_mut().find(|item| item.from == from) {
            summary.to = to;
            summary.text = text;
            if summary.code.trim().is_empty() {
                summary.code = Summary::code_for(from);
            }
        } else {
            self.summaries.push(Summary {
                from,
                to,
                text,
                code: Summary::code_for(from),
            });
            self.summaries.sort_by_key(|item| item.from);
        }
    }

    /// 反序列化后处理：把 code 为空的旧纪要按 [`Summary::code_for`] 补齐；已有编码保持不变。
    /// 补齐后随下次 [`memory_document`] 保存持久化。
    pub fn ensure_codes(&mut self) {
        for summary in self.summaries.iter_mut() {
            if summary.code.trim().is_empty() {
                summary.code = Summary::code_for(summary.from);
            }
        }
    }

    /// 按编码宽容匹配查询：`S0012`、`s12`、`12`、`纪要S0012` 都能命中 from=12 的纪要。
    pub fn summary_by_code(&self, query: &str) -> Option<&Summary> {
        self.summaries
            .iter()
            .find(|summary| code_matches(summary, query))
    }

    /// 从 JSON 值反序列化并立即补齐编码（旧数据加载入口）。
    pub fn from_value(value: Value) -> crate::Result<Self> {
        let mut memory: ChatMemory = serde_json::from_value(value)?;
        memory.ensure_codes();
        Ok(memory)
    }

    /// 从 JSON 字符串反序列化并立即补齐编码（旧数据加载入口）。
    pub fn from_json_str(text: &str) -> crate::Result<Self> {
        let value: Value = serde_json::from_str(text)?;
        Self::from_value(value)
    }

    pub fn remove_summary(&mut self, from: i64) {
        self.summaries.retain(|item| item.from != from);
    }

    pub fn put_tables(&mut self, at: i64, data: TableData) {
        self.put_tables_with_filled(at, data, Vec::new());
    }

    /// 落表快照并记录本轮覆盖到的表名清单（对齐 Kotlin `Tables.filled`）。
    /// 若同一楼层已有非空 `filled` 且本次 `filled` 也非空，则合并两批已填表名以免覆盖同楼先落盘的清单。
    pub fn put_tables_with_filled(&mut self, at: i64, data: TableData, mut filled: Vec<String>) {
        if !filled.is_empty() {
            if let Some(existing) = self.tables.iter().find(|snapshot| snapshot.at == at) {
                if !existing.filled.is_empty() {
                    let mut merged = existing.filled.clone();
                    for name in filled {
                        if !merged.iter().any(|item| item == &name) {
                            merged.push(name);
                        }
                    }
                    filled = merged;
                }
            }
        }
        self.tables.retain(|snapshot| snapshot.at < at);
        self.tables.push(TableSnapshot { at, data, filled });
        trim(&mut self.tables, 200, |value| value.at);
    }

    /// 单表重填落库：只替换 `table` 这一张表，其他表保持最新快照原样；同一楼的 `filled`
    /// 清单只并入被重填的表名，避免把其他表误记成这一轮填过。
    pub fn put_sheet_refill(
        &mut self,
        at: i64,
        table: &str,
        refilled: &TableData,
        sheet_name: &str,
    ) -> std::result::Result<TableData, String> {
        if self.tables.iter().any(|snapshot| snapshot.at > at) {
            return Err("只能重填最新一楼的记录表；后面已有更新，请先回退。".into());
        }
        let existing = self
            .tables
            .iter()
            .find(|snapshot| snapshot.at == at)
            .map(|snapshot| snapshot.filled.clone());
        let mut next = self.latest_tables();
        match refilled.get(table) {
            Some(rows) => {
                next.insert(table.to_owned(), rows.clone());
            }
            None => {
                next.remove(table);
            }
        }
        // 旧快照 filled 为空时保留空清单，让 last_filled_floor 继续按 data 键回退；
        // 新快照只记被重填的这一张表。
        let filled = match existing {
            Some(mut names) if !names.is_empty() => {
                if !names.iter().any(|name| name == sheet_name) {
                    names.push(sheet_name.to_owned());
                }
                names
            }
            Some(names) => names,
            None => vec![sheet_name.to_owned()],
        };
        self.put_tables_with_filled(at, next.clone(), filled);
        Ok(next)
    }

    pub fn put_version_state(
        &mut self,
        at: i64,
        data: Option<TableData>,
        options: Option<Vec<String>>,
    ) {
        self.tables.retain(|snapshot| snapshot.at != at);
        if let Some(data) = data {
            self.tables.push(TableSnapshot {
                at,
                data,
                filled: Vec::new(),
            });
            self.tables.sort_by_key(|snapshot| snapshot.at);
            trim(&mut self.tables, 200, |value| value.at);
        }
        if let Some(items) = options {
            self.options = Some(Options { at, items });
        } else if self.options.as_ref().is_some_and(|value| value.at == at) {
            self.options = None;
        }
    }

    pub fn clear_at(&mut self, at: i64) {
        self.tables.retain(|snapshot| snapshot.at != at);
        if self.options.as_ref().is_some_and(|value| value.at == at) {
            self.options = None;
        }
    }

    pub fn put_options(&mut self, at: i64, items: Vec<String>) {
        self.options = Some(Options { at, items });
    }

    pub fn put_script(&mut self, at: i64, offset: usize) {
        self.script.retain(|mark| mark.at < at);
        self.script.push(ScriptMark { at, offset });
        trim(&mut self.script, 800, |value| value.at);
    }

    /// 落楼后按楼推进剧本进度（对齐 Kotlin `ScriptPlugin.afterReply`）。
    ///
    /// 同一楼不重复推进；在上次偏移基础上推进 `step` 字，对齐到就近换行
    /// （300 字内），并封顶在剧本长度内。返回新的偏移量，供 W2 编排链路调用。
    pub fn advance_script(&mut self, at: i64, text: &str, step: usize) -> usize {
        if self.script.iter().any(|mark| mark.at == at) {
            return self.script_offset();
        }
        let from = self.script.last().map(|mark| mark.offset).unwrap_or(0);
        let next = align_script_offset(text, from.saturating_add(step));
        self.put_script(at, next);
        next
    }

    /// Plain text context for the next request. Keeps the most recent summaries only.
    pub fn summary_context(&self, max_chars: usize) -> String {
        let mut text = String::new();
        for summary in self.summaries.iter().rev() {
            let block = format!(
                "【第 {}–{} 楼纪要】\n{}\n",
                summary.from,
                summary.to,
                summary.text.trim()
            );
            if text.len() + block.len() > max_chars && !text.is_empty() {
                break;
            }
            text.insert_str(0, &block);
        }
        text.trim().to_owned()
    }
}

fn trim<T>(values: &mut Vec<T>, max: usize, key: impl Fn(&T) -> i64) {
    if values.len() <= max {
        return;
    }
    values.sort_by_key(|value| key(value));
    let excess = values.len() - max;
    values.drain(0..excess);
}

fn code_canonical(input: &str) -> String {
    input
        .chars()
        .filter(|character| character.is_alphanumeric())
        .collect::<String>()
        .to_lowercase()
}

fn code_digits(input: &str) -> Option<i64> {
    let digits: String = input
        .chars()
        .filter(|character| character.is_ascii_digit())
        .collect();
    if digits.is_empty() {
        None
    } else {
        digits.parse::<i64>().ok()
    }
}

/// 编码宽容匹配：忽略大小写、非字母数字字符；也接受纯楼层号 / 夹带中文前缀的写法。
fn code_matches(summary: &Summary, query: &str) -> bool {
    let query = query.trim();
    if query.is_empty() {
        return false;
    }
    if code_canonical(&summary.code) == code_canonical(query) {
        return true;
    }
    code_digits(query).is_some_and(|digits| digits == summary.from)
}

/// 把偏移对齐到其后 300 字内的第一个换行；找不到或越界则保持原值。
fn align_script_offset(text: &str, offset: usize) -> usize {
    let chars: Vec<char> = text.chars().collect();
    if offset == 0 {
        return 0;
    }
    if offset >= chars.len() {
        return chars.len();
    }
    match chars
        .iter()
        .skip(offset)
        .position(|character| *character == '\n')
    {
        Some(within) if within <= 300 => offset + within + 1,
        _ => offset,
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MemoryTrigger {
    None,
    Summary,
    Tables,
}

pub fn table_refill_plan(
    alive: &[i64],
    reply_id: i64,
    memory: &ChatMemory,
) -> std::result::Result<TableData, String> {
    let index = alive.iter().position(|id| *id == reply_id);
    match index {
        None => Err("这一楼已不存在，无法重填。".into()),
        Some(index) if index != alive.len() - 1 => Err(format!(
            "只能重填最后一楼的记录表；这一楼后面还有 {} 楼，请先回退。",
            alive.len() - 1 - index
        )),
        Some(_) => Ok(memory.tables_before(reply_id)),
    }
}

/// 单表重填的生成起点：`reply_id` 这一楼及之前最近一次成功填表结果（正常就是当前
/// 最新快照，含被点表的上一次结果，便于按反馈修正；没有该楼快照时沿用上一楼）。
/// 其他表只作模型参考，写回时不会替换它们。
#[must_use]
pub fn sheet_refill_base(memory: &ChatMemory, before: i64) -> TableData {
    memory
        .tables
        .iter()
        .rev()
        .find(|snapshot| snapshot.at <= before)
        .map(|snapshot| snapshot.data.clone())
        .unwrap_or_default()
}

/// 单表重填计划：仍只允许最后一楼（与 [`table_refill_plan`] 同一限制），起点取该楼
/// 当前成功结果，其他表保持原样供参考。
pub fn sheet_refill_plan(
    alive: &[i64],
    reply_id: i64,
    memory: &ChatMemory,
) -> std::result::Result<TableData, String> {
    table_refill_plan(alive, reply_id, memory)?;
    Ok(sheet_refill_base(memory, reply_id))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EditRecomputePlan {
    pub at: i64,
    pub allowed: bool,
    pub reason: Option<String>,
    pub table_base: TableData,
}

/// 改完重算计划（对齐 Kotlin `EditRecompute.plan`）：
/// 只允许对最后一楼做「重算状态」；重填起点取该楼之前最近一次填表快照，
/// 绝不含这一楼旧快照，避免拿编辑前算错的表当起点累加。
#[must_use]
pub fn edit_recompute_plan(alive: &[i64], reply_id: i64, memory: &ChatMemory) -> EditRecomputePlan {
    let index = alive.iter().position(|id| *id == reply_id);
    let allowed = index.is_some_and(|pos| pos + 1 == alive.len());
    let reason = match index {
        None => Some("这一楼已不存在，无法重算状态。".into()),
        Some(pos) if pos + 1 < alive.len() => Some(format!(
            "只能重算最后一楼的状态；这一楼后面还有 {} 楼，改动会连带影响后面各楼的记录表/纪要，请先「从这里删除」回退到这一楼，或改用「仅改文字」。",
            alive.len() - 1 - pos
        )),
        Some(_) => None,
    };
    EditRecomputePlan {
        at: reply_id,
        allowed,
        reason,
        table_base: memory.tables_before(reply_id),
    }
}

pub fn memory_document(memory: &ChatMemory) -> Value {
    json!({
        "summaries": memory.summaries,
        "tables": memory.tables,
        "options": memory.options,
        "script": memory.script,
    })
}

#[cfg(test)]
mod tests {
    use super::ChatMemory;
    use crate::sheets::TableData;
    use std::collections::BTreeMap;

    fn rows(value: &str) -> Vec<BTreeMap<String, String>> {
        let mut row = BTreeMap::new();
        row.insert("row_id".into(), "1".into());
        row.insert("内容".into(), value.into());
        vec![row]
    }

    fn tables(pairs: &[(&str, &str)]) -> TableData {
        pairs
            .iter()
            .map(|(table, value)| ((*table).to_owned(), rows(value)))
            .collect()
    }

    #[test]
    fn invalidates_summaries_on_rewind_and_sorts_tables() {
        let mut memory = ChatMemory::default();
        memory.add_summary(super::Summary {
            from: 1,
            to: 4,
            text: "a".into(),
            code: String::new(),
        });
        memory.add_summary(super::Summary {
            from: 5,
            to: 8,
            text: "b".into(),
            code: String::new(),
        });
        memory.put_tables(5, TableData::new());
        memory.put_tables(9, TableData::new());
        assert_eq!(memory.tables.last().unwrap().at, 9);
        let alive = [1i64, 2, 3, 4].into_iter().collect();
        let kept = memory.alive(&alive);
        assert_eq!(kept.summaries.len(), 1);
        assert!(kept.tables.is_empty());
    }

    #[test]
    fn tables_snapshot_records_filled_sheet_names() {
        let mut memory = ChatMemory::default();
        memory.put_tables_with_filled(7, TableData::new(), vec!["纪要表".into(), "角色表".into()]);
        let snapshot = memory.tables.last().unwrap();
        assert_eq!(
            snapshot.filled,
            vec!["纪要表".to_string(), "角色表".to_string()]
        );
        // 旧形态（put_tables）清单为空，回退按 data 键判断。
        memory.put_tables(10, TableData::new());
        assert!(memory.tables.last().unwrap().filled.is_empty());
    }

    #[test]
    fn filled_survives_serde_round_trip() {
        let mut memory = ChatMemory::default();
        memory.put_tables_with_filled(3, TableData::new(), vec!["纪要表".into()]);
        let value = serde_json::to_value(&memory).unwrap();
        let restored: ChatMemory = serde_json::from_value(value).unwrap();
        assert_eq!(
            restored.tables.last().unwrap().filled,
            vec!["纪要表".to_string()]
        );
    }

    #[test]
    fn advance_script_marks_floor_and_never_repeats_same_floor() {
        let mut memory = ChatMemory::default();
        let text = "甲。\n乙。\n丙。";
        let first = memory.advance_script(1, text, 1);
        assert!(first > 0);
        let second = memory.advance_script(2, text, 100);
        assert_eq!(second, text.chars().count());
        // 同一楼重复推进不重复记标。
        let again = memory.advance_script(2, text, 100);
        assert_eq!(again, second);
        assert_eq!(memory.script.len(), 2);
        assert_eq!(memory.script_offset(), second);
    }

    #[test]
    fn put_summary_assigns_stable_code() {
        let mut memory = ChatMemory::default();
        memory.put_summary(12, 20, "旧事".into());
        assert_eq!(memory.summaries.first().unwrap().code, "S0012");
        // 同一楼重写不重编。
        memory.put_summary(12, 22, "旧事更新".into());
        assert_eq!(memory.summaries.first().unwrap().code, "S0012");
    }

    #[test]
    fn legacy_summary_without_code_is_backfilled_on_load() {
        let legacy = r#"{"summaries":[{"from":5,"to":9,"text":"甲"}],"tables":[],"options":null,"script":[]}"#;
        let memory = ChatMemory::from_json_str(legacy).unwrap();
        assert_eq!(memory.summaries.len(), 1);
        assert_eq!(memory.summaries[0].code, "S0005");
        // 随文档保存后再加载，编码保持稳定。
        let document = serde_json::to_string(&super::memory_document(&memory)).unwrap();
        let again = ChatMemory::from_json_str(&document).unwrap();
        assert_eq!(again.summaries[0].code, "S0005");
    }

    #[test]
    fn summary_by_code_matches_tolerant_forms_and_misses_unknown() {
        let mut memory = ChatMemory::default();
        memory.put_summary(12, 20, "甲".into());
        for query in ["S0012", "s12", "12", "纪要S0012"] {
            assert!(memory.summary_by_code(query).is_some(), "应命中：{query}");
        }
        assert!(memory.summary_by_code("999").is_none());
        assert!(memory.summary_by_code("").is_none());
    }

    #[test]
    fn sheet_refill_base_starts_from_current_success_and_keeps_other_tables() {
        let mut memory = ChatMemory::default();
        memory.put_tables_with_filled(
            100,
            tables(&[("actors", "旧角色"), ("items", "旧物品")]),
            vec!["角色表".into(), "物品表".into()],
        );
        memory.put_tables_with_filled(
            200,
            tables(&[("actors", "填错角色"), ("items", "新物品")]),
            vec!["角色表".into(), "物品表".into()],
        );
        // 重填从当前成功结果起算，模型能看到填错的行并按反馈修正。
        let base = super::sheet_refill_base(&memory, 200);
        assert_eq!(base["actors"][0]["内容"], "填错角色");
        // 其他表读当前值，只作参考；写回时不会替换它们。
        assert_eq!(base["items"][0]["内容"], "新物品");
    }

    #[test]
    fn put_sheet_refill_only_replaces_selected_table_and_merges_filled() {
        let mut memory = ChatMemory::default();
        memory.put_tables_with_filled(
            100,
            tables(&[("actors", "旧角色"), ("items", "旧物品")]),
            vec!["角色表".into(), "物品表".into()],
        );
        memory.put_tables_with_filled(
            200,
            tables(&[("actors", "填错角色"), ("items", "新物品")]),
            vec!["角色表".into(), "物品表".into()],
        );
        let refilled = tables(&[("actors", "重填角色")]);
        let after = memory
            .put_sheet_refill(200, "actors", &refilled, "角色表")
            .unwrap();
        assert_eq!(after["actors"][0]["内容"], "重填角色");
        assert_eq!(after["items"][0]["内容"], "新物品");
        assert_eq!(memory.tables.len(), 2);
        let snapshot = memory.tables.last().unwrap();
        assert_eq!(snapshot.at, 200);
        assert_eq!(snapshot.filled, vec!["角色表", "物品表"]);
    }

    #[test]
    fn put_sheet_refill_refuses_floor_with_later_snapshot() {
        let mut memory = ChatMemory::default();
        memory.put_tables(100, tables(&[("actors", "旧角色")]));
        memory.put_tables(200, tables(&[("actors", "新角色")]));
        let error = memory
            .put_sheet_refill(100, "actors", &tables(&[("actors", "重填角色")]), "角色表")
            .unwrap_err();
        assert!(error.contains("最新一楼"));
        assert_eq!(memory.tables.len(), 2);
        assert_eq!(memory.latest_tables()["actors"][0]["内容"], "新角色");
    }

    #[test]
    fn sheet_refill_plan_requires_last_floor_and_returns_current_success() {
        let mut memory = ChatMemory::default();
        memory.put_tables(100, tables(&[("actors", "旧角色"), ("items", "旧物品")]));
        memory.put_tables(200, tables(&[("actors", "填错角色"), ("items", "新物品")]));
        let base = super::sheet_refill_plan(&[100, 200], 200, &memory).unwrap();
        assert_eq!(base["actors"][0]["内容"], "填错角色");
        assert_eq!(base["items"][0]["内容"], "新物品");
        assert!(super::sheet_refill_plan(&[100, 200], 100, &memory).is_err());
    }

    #[test]
    fn put_tables_with_filled_merges_same_floor_filled_and_preserves_summaries() {
        let mut memory = ChatMemory::default();
        memory.put_summary(1, 4, "长期记忆摘要".into());
        memory.put_tables_with_filled(
            200,
            tables(&[("actors", "行内改的角色")]),
            vec!["角色表".into()],
        );
        memory.put_tables_with_filled(
            200,
            tables(&[("actors", "行内改的角色"), ("chronicle", "本轮纪要")]),
            vec!["纪要表".into()],
        );
        assert_eq!(memory.tables.len(), 1);
        assert_eq!(memory.tables[0].filled, vec!["角色表", "纪要表"]);
        assert_eq!(memory.summaries.len(), 1);
        assert_eq!(memory.summaries[0].text, "长期记忆摘要");
    }

    #[test]
    fn legacy_table_snapshot_without_filled_deserializes_cleanly() {
        let legacy = r#"{
            "summaries":[{"from":1,"to":5,"text":"旧纪要"}],
            "tables":[{"at":50,"data":{"chronicle":[{"row_id":"1","内容":"旧事"}]}}],
            "options":null,
            "script":[]
        }"#;
        let memory = ChatMemory::from_json_str(legacy).unwrap();
        assert_eq!(memory.summaries.len(), 1);
        assert_eq!(memory.summaries[0].code, "S0001");
        assert_eq!(memory.tables.len(), 1);
        assert!(memory.tables[0].filled.is_empty());
        assert_eq!(memory.tables[0].data["chronicle"][0]["内容"], "旧事");
    }

    #[test]
    fn edit_recompute_plan_allows_only_last_floor_and_reads_previous_tables() {
        let mut memory = ChatMemory::default();
        memory.put_tables(1, tables(&[("actors", "一楼表")]));
        memory.put_tables(3, tables(&[("actors", "三楼旧错表")]));

        let ok = super::edit_recompute_plan(&[1, 2, 3], 3, &memory);
        assert!(ok.allowed);
        assert!(ok.reason.is_none());
        assert_eq!(ok.at, 3);
        assert_eq!(ok.table_base["actors"][0]["内容"], "一楼表");

        let middle = super::edit_recompute_plan(&[1, 2, 3], 2, &memory);
        assert!(!middle.allowed);
        assert!(middle.reason.as_deref().unwrap().contains("后面还有 1 楼"));

        let missing = super::edit_recompute_plan(&[1, 2, 3], 99, &memory);
        assert!(!missing.allowed);
        assert!(missing.reason.as_deref().unwrap().contains("已不存在"));

        let empty_before = super::edit_recompute_plan(&[1, 2, 3], 1, &memory);
        assert!(!empty_before.allowed);
        assert!(empty_before.table_base.is_empty());
    }
}
