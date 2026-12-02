use std::collections::BTreeMap;
use std::sync::OnceLock;

use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::{CoreError, Result};

pub type Row = BTreeMap<String, String>;
pub type TableData = BTreeMap<String, Vec<Row>>;
pub const ROW_ID: &str = "row_id";

/// WHERE 条件谓词：闭包捕获列名与取值，逐行判定是否命中。
type RowPredicate = Box<dyn Fn(&Row) -> bool>;

// 列定义解析里反复用到的四个判定正则；进程内只编译一次，避免在逐列循环里重复构造。
static CHECK_SINGLE_RE: OnceLock<Regex> = OnceLock::new();
static CHECK_BETWEEN_RE: OnceLock<Regex> = OnceLock::new();
static NOT_NULL_RE: OnceLock<Regex> = OnceLock::new();
static UNIQUE_RE: OnceLock<Regex> = OnceLock::new();

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct SheetColumn {
    pub name: String,
    pub label: String,
    pub not_null: bool,
    pub unique: bool,
    pub integer: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Schema {
    pub table: String,
    pub label: String,
    pub columns: Vec<SheetColumn>,
    pub max_rows: Option<i64>,
}

impl Schema {
    pub fn parse(ddl: &str) -> Result<Self> {
        static HEAD_RE: OnceLock<Regex> = OnceLock::new();
        static COLUMN_RE: OnceLock<Regex> = OnceLock::new();
        let head = HEAD_RE
            .get_or_init(|| {
                Regex::new(r#"(?is)CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?[`"]?(\w+)[`"]?\s*(?:--\s*(.*?))?\s*\("#)
                    .unwrap()
            })
            .captures(ddl)
            .ok_or_else(|| CoreError::Invalid("不是建表语句".into()))?;
        let table = head.get(1).map(|value| value.as_str()).unwrap_or_default();
        let label = head
            .get(2)
            .map(|value| value.as_str().trim())
            .filter(|value| !value.is_empty())
            .unwrap_or(table)
            .to_owned();
        let column_re = COLUMN_RE.get_or_init(|| {
            Regex::new(r#"(?i)^\s*(?:--[^\n]*\n\s*)?[`"]?(\w+)[`"]?\s+(INTEGER|TEXT|REAL|NUMERIC|INT)\b(.*?)(?:--\s*(.*))?$"#)
                .unwrap()
        });
        let check_single = CHECK_SINGLE_RE
            .get_or_init(|| Regex::new(r"(?i)CHECK\s*\(\s*row_id\s*=\s*1\s*\)").unwrap());
        let check_between = CHECK_BETWEEN_RE.get_or_init(|| {
            Regex::new(r"(?i)CHECK\s*\(\s*row_id\s+BETWEEN\s+1\s+AND\s+(\d+)\s*\)").unwrap()
        });
        let not_null = NOT_NULL_RE.get_or_init(|| Regex::new(r"(?i)NOT\s+NULL").unwrap());
        let unique = UNIQUE_RE.get_or_init(|| Regex::new(r"(?i)\bUNIQUE\b").unwrap());
        let mut columns = Vec::new();
        let mut max_rows = None;
        let open = head.get(0).map(|value| value.end()).unwrap_or(0);
        let close = ddl.rfind(')').unwrap_or(ddl.len());
        let body = ddl.get(open..close).unwrap_or_default();
        let mut definitions = split_definitions(body);
        reattach_inline_comments(&mut definitions);
        for definition in definitions {
            let line = definition.trim();
            if line.is_empty() {
                continue;
            }
            let Some(caps) = column_re.captures(line) else {
                continue;
            };
            let name = caps.get(1).unwrap().as_str().to_owned();
            if name.eq_ignore_ascii_case("PRIMARY")
                || name.eq_ignore_ascii_case("UNIQUE")
                || name.eq_ignore_ascii_case("CHECK")
                || name.eq_ignore_ascii_case("FOREIGN")
                || name.eq_ignore_ascii_case("CONSTRAINT")
            {
                continue;
            }
            let kind = caps.get(2).unwrap().as_str().to_uppercase();
            let rest = caps.get(3).map(|value| value.as_str()).unwrap_or_default();
            let comment = caps
                .get(4)
                .map(|value| value.as_str().trim())
                .unwrap_or_default();
            if name.eq_ignore_ascii_case(ROW_ID) {
                if check_single.is_match(rest) {
                    max_rows = Some(1);
                }
                if let Some(caps) = check_between.captures(rest) {
                    max_rows = caps.get(1).and_then(|value| value.as_str().parse().ok());
                }
            }
            columns.push(SheetColumn {
                name,
                label: {
                    let label = comment.split(['，', ',']).next().unwrap_or_default().trim();
                    if label.is_empty() {
                        caps.get(1).unwrap().as_str().to_owned()
                    } else {
                        label.to_owned()
                    }
                },
                not_null: not_null.is_match(rest),
                unique: unique.is_match(rest),
                integer: kind.starts_with("INT"),
            });
        }
        if !columns
            .iter()
            .any(|column| column.name.eq_ignore_ascii_case(ROW_ID))
        {
            return Err(CoreError::Invalid(format!("{table} 缺 row_id 列")));
        }
        Ok(Self {
            table: table.to_owned(),
            label,
            columns,
            max_rows,
        })
    }

    pub fn column(&self, name: &str) -> Option<&SheetColumn> {
        self.columns
            .iter()
            .find(|column| column.name.eq_ignore_ascii_case(name))
    }

    /// First UNIQUE text column, else first non-row_id text column.
    pub fn key(&self) -> Option<&SheetColumn> {
        self.columns
            .iter()
            .find(|column| column.unique && !column.integer)
            .or_else(|| {
                self.columns
                    .iter()
                    .find(|column| !column.name.eq_ignore_ascii_case(ROW_ID) && !column.integer)
            })
    }
}

/// 一张表怎么进世界书，字段与 Kotlin `SheetExport` 一致（列名都按中文表头写）：
/// - 不拆行：整表一条蓝灯（常驻）；
/// - 拆行：每行一条绿灯（关键词命中才注入整行），另有一条蓝灯索引；`active_values` 命中的行整行蓝灯。
///
/// `inject=false` 的按钮表 / 选项表不进世界书。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct SheetExport {
    #[serde(default = "default_true")]
    pub inject: bool,
    #[serde(default)]
    pub split: bool,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub keywords: Vec<String>,
    #[serde(default)]
    pub index: Vec<String>,
    #[serde(default)]
    pub index_name: String,
    #[serde(default)]
    pub template: String,
    #[serde(default)]
    pub index_template: String,
    #[serde(default)]
    pub active_column: Option<String>,
    #[serde(default)]
    pub active_values: Vec<String>,
}

fn default_true() -> bool {
    true
}

impl Default for SheetExport {
    fn default() -> Self {
        Self {
            inject: true,
            split: false,
            name: String::new(),
            keywords: Vec::new(),
            index: Vec::new(),
            index_name: String::new(),
            template: String::new(),
            index_template: String::new(),
            active_column: None,
            active_values: Vec::new(),
        }
    }
}

impl SheetExport {
    /// 读模板里的 `exportConfig`，对齐 Kotlin `SheetExport.from`：`gorpKeywordColumns`
    /// 优先于 `keywords`，`gorpActiveFilter` 提供整行蓝灯条件。
    pub fn from_config(config: &serde_json::Map<String, Value>) -> Option<Self> {
        fn text(config: &serde_json::Map<String, Value>, key: &str) -> String {
            match config.get(key) {
                Some(Value::String(value)) => value.trim().to_owned(),
                Some(Value::Bool(value)) => value.to_string(),
                Some(Value::Number(value)) => value.to_string(),
                _ => String::new(),
            }
        }
        fn flag(config: &serde_json::Map<String, Value>, key: &str) -> bool {
            text(config, key).to_lowercase() == "true"
        }
        fn list(config: &serde_json::Map<String, Value>, key: &str) -> Vec<String> {
            config
                .get(key)
                .and_then(Value::as_array)
                .map(|items| {
                    items
                        .iter()
                        .filter_map(|item| match item {
                            Value::String(value) => Some(value.trim().to_owned()),
                            Value::Bool(value) => Some(value.to_string()),
                            Value::Number(value) => Some(value.to_string()),
                            _ => None,
                        })
                        .filter(|value| !value.is_empty())
                        .collect()
                })
                .unwrap_or_default()
        }
        let split = flag(config, "splitByRow");
        let mut keywords = list(config, "gorpKeywordColumns");
        if keywords.is_empty() {
            keywords = text(config, "keywords")
                .split([',', '，'])
                .map(str::trim)
                .filter(|value| !value.is_empty())
                .map(str::to_owned)
                .collect();
        }
        let active = config.get("gorpActiveFilter").and_then(Value::as_object);
        Some(Self {
            inject: text(config, "injectIntoWorldbook").to_lowercase() != "false",
            split,
            name: text(config, "entryName"),
            keywords: if split { keywords } else { Vec::new() },
            index: if split && flag(config, "extraIndexEnabled") {
                list(config, "extraIndexColumns")
            } else {
                Vec::new()
            },
            index_name: text(config, "extraIndexEntryName"),
            template: text(config, "injectionTemplate"),
            index_template: text(config, "extraIndexInjectionTemplate"),
            active_column: active
                .map(|value| text(value, "column"))
                .filter(|value| !value.is_empty()),
            active_values: active
                .map(|value| list(value, "constant"))
                .unwrap_or_default(),
        })
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Sheet {
    pub name: String,
    pub ddl: String,
    #[serde(default)]
    pub note: String,
    #[serde(default)]
    pub examples: String,
    #[serde(default)]
    pub periodic: bool,
    /// 每几层更新一次；0 表示未指定（定期表默认 5 层，其余不定期，见 [`due`]）。
    #[serde(default)]
    pub frequency: i64,
    #[serde(default)]
    pub keyed: bool,
    #[serde(default)]
    pub index: Vec<String>,
    /// 模板 exportConfig 的蓝灯 / 绿灯设置；旧数据没有时按 `keyed`、`index` 推。
    #[serde(default)]
    pub export: Option<SheetExport>,
    #[serde(default)]
    pub schema: Option<Schema>,
}

impl Sheet {
    pub fn parsed(mut self) -> Result<Self> {
        self.schema = Some(Schema::parse(&self.ddl)?);
        Ok(self)
    }
    pub fn schema(&self) -> Result<Schema> {
        self.schema
            .clone()
            .map(Ok)
            .unwrap_or_else(|| Schema::parse(&self.ddl))
    }

    /// 有效世界书设置：新数据读 `export`，旧数据按 Kotlin 规则用 `keyed` / `index` 推。
    pub fn effective_export(&self) -> SheetExport {
        self.export.clone().unwrap_or_else(|| SheetExport {
            split: self.keyed,
            index: self.index.clone(),
            ..SheetExport::default()
        })
    }
}

/// 对齐 Kotlin `TableSchedule.frequency`：优先级为 卡级覆盖 `override_frequency` > 表自带
/// `sheet.frequency` > 周期表默认 `periodic_default`（桌面对应 `summary_every`，默认 5）>
/// 非周期表 1；`floor` 是全局最小填表间隔（Kotlin `fillEvery`），最终频率取较大值且不小于 1。
pub fn resolved_frequency(
    sheet: &Sheet,
    override_frequency: Option<u32>,
    periodic_default: u32,
    floor: u32,
) -> u32 {
    let own = override_frequency
        .filter(|&value| value > 0)
        .or(if sheet.frequency > 0 {
            Some(sheet.frequency as u32)
        } else {
            None
        })
        .or(if sheet.periodic {
            Some(periodic_default)
        } else {
            Some(1)
        })
        .unwrap_or(1);
    own.max(floor).max(1)
}

/// 这张表距上次填表已过 `floors_since_last` 层，是否到期该填（对齐 Kotlin
/// `TableSchedule.due`）：`n <= 1 || floors_since_last >= n`。
pub fn due(
    sheet: &Sheet,
    floors_since_last: u32,
    override_frequency: Option<u32>,
    periodic_default: u32,
    floor: u32,
) -> bool {
    let frequency = resolved_frequency(sheet, override_frequency, periodic_default, floor);
    frequency <= 1 || floors_since_last >= frequency
}

/// 对齐 Kotlin `TableSchedule.due`：返回本轮到期的表。`overrides` 是卡级逐表频率覆盖；
/// `last` 返回该表距上次填表过了几层。
pub fn due_sheets<'a>(
    sheets: &'a [Sheet],
    overrides: &std::collections::BTreeMap<String, u32>,
    periodic_default: u32,
    floor: u32,
    last: impl Fn(&Sheet) -> u32,
) -> Vec<&'a Sheet> {
    sheets
        .iter()
        .filter(|sheet| {
            let override_frequency = overrides.get(&sheet.name).copied().filter(|&v| v > 0);
            due(
                sheet,
                last(sheet),
                override_frequency,
                periodic_default,
                floor,
            )
        })
        .collect()
}

fn json_i64(value: &Value) -> Option<i64> {
    match value {
        Value::Number(num) => num.as_i64(),
        Value::String(text) => text.trim().parse::<i64>().ok(),
        _ => None,
    }
}

fn json_bool(value: &Value) -> bool {
    match value {
        Value::Bool(flag) => *flag,
        Value::String(text) => text.trim().eq_ignore_ascii_case("true"),
        _ => false,
    }
}

pub fn import_template(text: &str) -> Result<Vec<Sheet>> {
    let root: Value = serde_json::from_str(text)?;
    let object = root
        .as_object()
        .ok_or_else(|| CoreError::Invalid("不是 JSON 对象".into()))?;
    let mut sheets = Vec::new();
    for (_key, value) in object.iter().filter(|(key, _)| key.starts_with("sheet_")) {
        let Some(sheet) = value.as_object() else {
            continue;
        };
        let Some(source) = sheet.get("sourceData").and_then(Value::as_object) else {
            continue;
        };
        let Some(ddl) = source.get("ddl").and_then(Value::as_str) else {
            continue;
        };
        let schema = match Schema::parse(ddl) {
            Ok(schema) => schema,
            Err(_) => continue,
        };
        let source_text = |key: &str| {
            source
                .get(key)
                .and_then(Value::as_str)
                .filter(|value| !value.trim().is_empty())
                .map(str::to_owned)
        };
        let examples = ["initNode", "insertNode", "updateNode", "deleteNode"]
            .iter()
            .filter_map(|key| source_text(key))
            .collect::<Vec<_>>()
            .join("\n");
        let update = sheet.get("updateConfig").and_then(Value::as_object);
        let export = sheet.get("exportConfig").and_then(Value::as_object);
        let sheet_export = export.and_then(SheetExport::from_config);
        let frequency = update
            .and_then(|value| value.get("updateFrequency"))
            .and_then(json_i64)
            .unwrap_or(-1);
        let keyed = export
            .and_then(|value| value.get("enabled"))
            .is_some_and(json_bool)
            && export
                .and_then(|value| value.get("splitByRow"))
                .is_some_and(json_bool);
        let index = if export
            .and_then(|value| value.get("extraIndexEnabled"))
            .is_some_and(json_bool)
        {
            export
                .and_then(|value| value.get("extraIndexColumns"))
                .and_then(Value::as_array)
                .map(|items| {
                    items
                        .iter()
                        .filter_map(Value::as_str)
                        .map(str::to_owned)
                        .collect()
                })
                .unwrap_or_default()
        } else {
            Vec::new()
        };
        sheets.push((
            sheet.get("orderNo").and_then(json_i64).unwrap_or(i64::MAX),
            Sheet {
                name: sheet
                    .get("name")
                    .and_then(Value::as_str)
                    .unwrap_or(&schema.label)
                    .to_owned(),
                ddl: ddl.to_owned(),
                note: source_text("note").unwrap_or_default(),
                examples,
                periodic: frequency > 0,
                frequency,
                keyed,
                index,
                export: sheet_export,
                schema: Some(schema),
            },
        ));
    }
    if sheets.is_empty() {
        return Err(CoreError::Invalid("没有找到表（需要 sheet_* 条目）".into()));
    }
    sheets.sort_by_key(|(order, _)| *order);
    Ok(sheets.into_iter().map(|(_, sheet)| sheet).collect())
}

pub fn for_story(sheets: &[Sheet], data: &TableData, recent: &str) -> Option<String> {
    let blocks: Vec<String> = sheets
        .iter()
        .filter_map(|sheet| {
            let schema = sheet.schema().ok()?;
            let rows = data.get(&schema.table)?;
            if rows.is_empty() {
                return None;
            }
            let export = sheet.effective_export();
            if !export.inject {
                return None;
            }
            let columns: Vec<SheetColumn> = schema
                .columns
                .iter()
                .filter(|column| !column.name.eq_ignore_ascii_case(ROW_ID))
                .cloned()
                .collect();
            if !export.split {
                let title = if export.name.trim().is_empty() {
                    sheet.name.clone()
                } else {
                    export.name.clone()
                };
                return Some(format!("## {title}\n{}", table(&columns, rows)));
            }
            let resolve = |name: &str| {
                schema
                    .columns
                    .iter()
                    .find(|column| column.label == name || column.name == name)
            };
            let mut key_columns: Vec<SheetColumn> = export
                .keywords
                .iter()
                .filter_map(|name| resolve(name))
                .filter(|column| !column.name.eq_ignore_ascii_case(ROW_ID))
                .cloned()
                .collect();
            if key_columns.is_empty() {
                if let Some(key) = schema.key() {
                    key_columns.push(key.clone());
                }
            }
            let mut index_columns: Vec<SheetColumn> = export
                .index
                .iter()
                .filter_map(|name| resolve(name))
                .filter(|column| !column.name.eq_ignore_ascii_case(ROW_ID))
                .cloned()
                .collect();
            if index_columns.is_empty() {
                if let Some(key) = key_columns.first() {
                    index_columns.push(key.clone());
                }
            }
            let active_column = export.active_column.as_deref().and_then(resolve);
            let hit: Vec<Row> = rows
                .iter()
                .filter(|row| {
                    let active = active_column
                        .and_then(|column| row.get(&column.name))
                        .is_some_and(|value| {
                            let value = value.trim();
                            export.active_values.iter().any(|item| item.trim() == value)
                        });
                    active
                        || key_columns.iter().any(|column| {
                            row.get(&column.name).is_some_and(|value| {
                                split_keywords(value)
                                    .any(|key| key.chars().count() >= 2 && contains_ci(recent, key))
                            })
                        })
                })
                .cloned()
                .collect();
            let title = if export.index_name.trim().is_empty() {
                sheet.name.clone()
            } else {
                export.index_name.clone()
            };
            let mut text = format!("## {title}（索引）\n{}", table(&index_columns, rows));
            if !hit.is_empty() {
                text.push_str(&format!(
                    "\n\n## {}（本轮相关）\n{}",
                    sheet.name,
                    table(&columns, &hit)
                ));
            }
            Some(text)
        })
        .collect();
    if blocks.is_empty() {
        None
    } else {
        Some(blocks.join("\n\n"))
    }
}

fn split_keywords(text: &str) -> impl Iterator<Item = &str> {
    text.split(|ch: char| {
        ch.is_whitespace() || matches!(ch, ',' | '，' | '、' | ';' | '；' | '/' | '|')
    })
    .map(str::trim)
    .filter(|value| !value.is_empty())
}

fn contains_ci(haystack: &str, needle: &str) -> bool {
    haystack.to_lowercase().contains(&needle.to_lowercase())
}

pub fn for_update(sheets: &[Sheet], data: &TableData) -> String {
    sheets
        .iter()
        .filter_map(|sheet| {
            let schema = sheet.schema().ok()?;
            let rows = data.get(&schema.table);
            Some(format!(
                "## {}（{}）\n{}",
                sheet.name,
                schema.table,
                if rows.is_none_or(Vec::is_empty) {
                    "（空）".into()
                } else {
                    table(&schema.columns, rows.unwrap())
                }
            ))
        })
        .collect::<Vec<_>>()
        .join("\n\n")
}

pub fn rows_text(sheet: &Sheet, rows: &[Row]) -> Result<String> {
    let schema = sheet.schema()?;
    let columns: Vec<SheetColumn> = schema
        .columns
        .iter()
        .filter(|column| !column.name.eq_ignore_ascii_case(ROW_ID))
        .cloned()
        .collect();
    Ok(table(&columns, rows))
}

pub fn rules(sheets: &[Sheet]) -> String {
    sheets
        .iter()
        .map(|sheet| {
            let mut text = format!("### {}\n{}", sheet.name, sheet.ddl.trim());
            if !sheet.note.trim().is_empty() {
                text.push_str("\n规则：");
                text.push_str(sheet.note.trim());
            }
            if !sheet.examples.trim().is_empty() {
                text.push('\n');
                text.push_str(sheet.examples.trim());
            }
            text
        })
        .collect::<Vec<_>>()
        .join("\n\n")
}

pub fn table(columns: &[SheetColumn], rows: &[Row]) -> String {
    let header = columns
        .iter()
        .map(|column| column.label.as_str())
        .collect::<Vec<_>>()
        .join(" | ");
    let body = rows
        .iter()
        .map(|row| {
            columns
                .iter()
                .map(|column| {
                    row.get(&column.name)
                        .map(|value| value.replace('\n', " "))
                        .unwrap_or_else(|| "NULL".into())
                })
                .collect::<Vec<_>>()
                .join(" | ")
        })
        .collect::<Vec<_>>()
        .join("\n");
    if body.is_empty() {
        header
    } else {
        format!("{header}\n{body}")
    }
}

pub fn strip_table_edits(text: &str) -> String {
    static TABLE_EDIT_RE: OnceLock<Regex> = OnceLock::new();
    static BLANK_RE: OnceLock<Regex> = OnceLock::new();
    let table_edit =
        TABLE_EDIT_RE.get_or_init(|| Regex::new(r"(?is)<tableEdit>[\s\S]*?</tableEdit>").unwrap());
    let out = table_edit.replace_all(text, "").into_owned();
    if out == text {
        out
    } else {
        let blank = BLANK_RE.get_or_init(|| Regex::new(r"(?m)(?:[ \t]*\r?\n){3,}").unwrap());
        blank.replace_all(&out, "\n\n").trim().to_owned()
    }
}

pub fn extract_sql(reply: &str) -> Option<String> {
    static TABLE_EDIT_CAP_RE: OnceLock<Regex> = OnceLock::new();
    static FENCED_SQL_RE: OnceLock<Regex> = OnceLock::new();
    static DML_RE: OnceLock<Regex> = OnceLock::new();
    let table_edit = TABLE_EDIT_CAP_RE
        .get_or_init(|| Regex::new(r"(?is)<tableEdit>([\s\S]*?)</tableEdit>").unwrap());
    let fenced =
        FENCED_SQL_RE.get_or_init(|| Regex::new(r"(?is)```(?:sql)?\s*\n([\s\S]*?)```").unwrap());
    let edits: Vec<String> = table_edit
        .captures_iter(reply)
        .filter_map(|caps| caps.get(1))
        .map(|value| value.as_str().to_owned())
        .collect();
    if !edits.is_empty() {
        return Some(strip_fence(&edits.join("\n")));
    }
    let fences: Vec<String> = fenced
        .captures_iter(reply)
        .filter_map(|caps| caps.get(1))
        .map(|value| value.as_str().to_owned())
        .collect();
    if !fences.is_empty() {
        return Some(fences.join("\n"));
    }
    let dml = DML_RE.get_or_init(|| Regex::new(r"(?i)\b(INSERT|UPDATE|DELETE|REPLACE)\b").unwrap());
    if dml.is_match(reply) {
        Some(reply.to_owned())
    } else {
        None
    }
}

pub fn strip_fence(text: &str) -> String {
    static FENCE_RE: OnceLock<Regex> = OnceLock::new();
    static COMMENT_RE: OnceLock<Regex> = OnceLock::new();
    let fence = FENCE_RE.get_or_init(|| Regex::new(r"(?is)```(?:sql)?").unwrap());
    let comment = COMMENT_RE.get_or_init(|| Regex::new(r"(?is)<!--|-->").unwrap());
    comment
        .replace_all(&fence.replace_all(text, ""), "")
        .into_owned()
}

#[derive(Debug, Clone)]
pub struct Applied {
    pub data: TableData,
    pub failures: Vec<String>,
    pub changed: usize,
}

pub fn apply_sql(sheets: &[Sheet], data: &TableData, sql: &str) -> Applied {
    let schemas: Vec<Schema> = sheets
        .iter()
        .filter_map(|sheet| sheet.schema().ok())
        .collect();
    let mut tables = data.clone();
    let mut failures = Vec::new();
    let mut changed = 0usize;
    for statement in split_sql(sql) {
        let result = (|| -> Result<()> {
            let tokens = Lexer::new(&statement).tokens()?;
            if tokens.is_empty() {
                return Ok(());
            }
            let mut parser = Parser::new(tokens);
            let name = parser.table()?;
            let schema = schemas
                .iter()
                .find(|schema| schema.table.eq_ignore_ascii_case(&name))
                .ok_or_else(|| CoreError::Invalid(format!("没有表 {name}")))?;
            let before = tables.get(&schema.table).cloned().unwrap_or_default();
            let after = parser.execute(schema, &before)?;
            validate(schema, &after)?;
            tables.insert(schema.table.clone(), after);
            changed += 1;
            Ok(())
        })();
        if let Err(error) = result {
            failures.push(format!(
                "{} → {error}",
                statement.trim().chars().take(80).collect::<String>()
            ));
        }
    }
    Applied {
        data: tables,
        failures,
        changed,
    }
}

pub fn validate_data(sheets: &[Sheet], data: &TableData) -> Vec<String> {
    let mut failures = Vec::new();
    for sheet in sheets {
        if let Ok(schema) = sheet.schema() {
            if let Err(error) = validate(
                &schema,
                data.get(&schema.table).map(Vec::as_slice).unwrap_or(&[]),
            ) {
                failures.push(format!("{}：{error}", schema.label));
            }
        }
    }
    failures
}

fn validate(schema: &Schema, rows: &[Row]) -> Result<()> {
    if let Some(max) = schema.max_rows {
        if rows.len() as i64 > max {
            return Err(CoreError::Invalid(format!("{}最多 {max} 行", schema.label)));
        }
        for row in rows {
            let id = row
                .get(ROW_ID)
                .and_then(|value| value.parse::<i64>().ok())
                .unwrap_or(0);
            if id < 1 || id > max {
                return Err(CoreError::Invalid(format!(
                    "{}的 row_id 只能是 1-{max}",
                    schema.label
                )));
            }
        }
    }
    for column in &schema.columns {
        if column.name.eq_ignore_ascii_case(ROW_ID) {
            continue;
        }
        if column.not_null && rows.iter().any(|row| row.get(&column.name).is_none()) {
            return Err(CoreError::Invalid(format!(
                "{}（{}）不能为空",
                column.name, column.label
            )));
        }
        if column.unique {
            let values: Vec<&String> = rows
                .iter()
                .filter_map(|row| row.get(&column.name))
                .collect();
            let mut sorted = values.clone();
            sorted.sort();
            sorted.dedup();
            if sorted.len() != values.len() {
                let duplicate = sorted
                    .iter()
                    .find(|value| values.iter().filter(|item| *item == *value).count() > 1)
                    .unwrap();
                return Err(CoreError::Invalid(format!(
                    "{column_name}={duplicate} 已存在，应改用 UPDATE",
                    column_name = column.name
                )));
            }
        }
    }
    Ok(())
}

pub fn split_sql(sql: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut current = String::new();
    let mut quote: Option<char> = None;
    let chars: Vec<char> = sql.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        if let Some(q) = quote {
            current.push(c);
            if c == q {
                if chars.get(i + 1).copied() == Some(q) {
                    current.push(q);
                    i += 1;
                } else {
                    quote = None;
                }
            }
        } else if c == '\'' || c == '"' || c == '`' {
            quote = Some(c);
            current.push(c);
        } else if c == '-' && chars.get(i + 1).copied() == Some('-') {
            while i < chars.len() && chars[i] != '\n' {
                i += 1;
            }
            continue;
        } else if c == '/' && chars.get(i + 1).copied() == Some('*') {
            i += 2;
            while i + 1 < chars.len() && !(chars[i] == '*' && chars[i + 1] == '/') {
                i += 1;
            }
            i += 2;
            continue;
        } else if c == ';' {
            out.push(std::mem::take(&mut current));
        } else {
            current.push(c);
        }
        i += 1;
    }
    out.push(current);
    out.retain(|statement| !statement.trim().is_empty());
    out
}

#[derive(Debug, Clone)]
enum Token {
    Word(String),
    Value(Option<String>),
    Symbol(char),
}

struct Lexer<'a> {
    text: &'a str,
}
impl<'a> Lexer<'a> {
    fn new(text: &'a str) -> Self {
        Self { text }
    }
    fn tokens(&self) -> Result<Vec<Token>> {
        let mut out = Vec::new();
        let mut i = 0;
        while i < self.text.len() {
            let c = self.text[i..].chars().next().unwrap();
            if c.is_whitespace() {
                i += c.len_utf8();
            } else if c == '\'' {
                let mut value = String::new();
                i += 1;
                loop {
                    if i >= self.text.len() {
                        return Err(CoreError::Invalid("引号没闭合".into()));
                    }
                    let ch = self.text[i..].chars().next().unwrap();
                    if ch == '\'' {
                        if self.text[i + 1..].starts_with('\'') {
                            value.push('\'');
                            i += 2;
                            continue;
                        }
                        i += 1;
                        break;
                    }
                    value.push(ch);
                    i += ch.len_utf8();
                }
                out.push(Token::Value(Some(value)));
            } else if c == '"' || c == '`' {
                let rest = &self.text[i + 1..];
                let end = rest
                    .find(c)
                    .ok_or_else(|| CoreError::Invalid("引号没闭合".into()))?;
                out.push(Token::Word(rest[..end].to_owned()));
                i = i + 1 + end + 1;
            } else if c.is_ascii_digit()
                || (c == '-'
                    && self.text[i + 1..]
                        .chars()
                        .next()
                        .is_some_and(|d| d.is_ascii_digit()))
            {
                let start = i;
                i += 1;
                while i < self.text.len() {
                    let ch = self.text[i..].chars().next().unwrap();
                    if ch.is_ascii_digit() || ch == '.' {
                        i += 1;
                    } else {
                        break;
                    }
                }
                out.push(Token::Value(Some(self.text[start..i].to_owned())));
            } else if c.is_alphabetic() || c == '_' {
                let start = i;
                i += c.len_utf8();
                while i < self.text.len() {
                    let ch = self.text[i..].chars().next().unwrap();
                    if ch.is_alphanumeric() || ch == '_' {
                        i += ch.len_utf8();
                    } else {
                        break;
                    }
                }
                let word = self.text[start..i].to_owned();
                out.push(if word.eq_ignore_ascii_case("NULL") {
                    Token::Value(None)
                } else {
                    Token::Word(word)
                });
            } else if (c == '!' && self.text[i..].starts_with("!="))
                || (c == '<' && self.text[i..].starts_with("<>"))
            {
                out.push(Token::Symbol('≠'));
                i += 2;
            } else {
                out.push(Token::Symbol(c));
                i += c.len_utf8();
            }
        }
        Ok(out)
    }
}

struct Parser {
    tokens: Vec<Token>,
    at: usize,
    verb: String,
    mode: String,
}
impl Parser {
    fn new(tokens: Vec<Token>) -> Self {
        Self {
            tokens,
            at: 0,
            verb: String::new(),
            mode: String::new(),
        }
    }
    fn init(&mut self) -> Result<()> {
        self.verb = self.word()?.to_uppercase();
        match self.verb.as_str() {
            "INSERT" => {
                if self.keyword("OR") {
                    self.mode = self.word()?.to_uppercase();
                }
                self.expect("INTO")?;
            }
            "REPLACE" => {
                self.mode = "REPLACE".into();
                self.expect("INTO")?;
            }
            "DELETE" => self.expect("FROM")?,
            "UPDATE" => {}
            other => return Err(CoreError::Invalid(format!("不支持 {other}"))),
        }
        Ok(())
    }
    fn table(&mut self) -> Result<String> {
        self.init()?;
        self.word()
    }
    fn execute(&mut self, schema: &Schema, rows: &[Row]) -> Result<Vec<Row>> {
        match self.verb.as_str() {
            "UPDATE" => self.update(schema, rows),
            "DELETE" => {
                let where_clause = self.where_clause(schema)?;
                let kept: Vec<Row> = rows
                    .iter()
                    .filter(|row| !where_clause(row))
                    .cloned()
                    .collect();
                if kept.len() == rows.len() {
                    return Err(CoreError::Invalid("没有匹配的行".into()));
                }
                Ok(kept)
            }
            _ => self.insert(schema, rows),
        }
    }
    fn insert(&mut self, schema: &Schema, rows: &[Row]) -> Result<Vec<Row>> {
        let columns: Vec<String> = if self.symbol('(') {
            self.list(|parser| parser.column(schema))?
        } else {
            schema
                .columns
                .iter()
                .map(|column| column.name.clone())
                .collect()
        };
        self.expect("VALUES")?;
        let mut result = rows.to_vec();
        loop {
            if !self.symbol('(') {
                return Err(CoreError::Invalid("VALUES 后要括号".into()));
            }
            let values = self.list(|parser| parser.value())?;
            if values.len() != columns.len() {
                return Err(CoreError::Invalid(format!(
                    "列数 {} 和值数 {} 不一致",
                    columns.len(),
                    values.len()
                )));
            }
            let given: Row = columns
                .iter()
                .zip(values)
                .filter_map(|(column, value)| value.map(|value| (column.clone(), value)))
                .collect();
            let id = given.get(ROW_ID).cloned().unwrap_or_else(|| {
                let max = result
                    .iter()
                    .filter_map(|row| row.get(ROW_ID).and_then(|value| value.parse::<i64>().ok()))
                    .max()
                    .unwrap_or(0);
                (max + 1).to_string()
            });
            let mut row = given;
            row.insert(ROW_ID.into(), id.clone());
            let clash: Vec<Row> = result
                .iter()
                .filter(|old| {
                    old.get(ROW_ID) == Some(&id)
                        || schema.columns.iter().any(|column| {
                            column.unique
                                && !column.name.eq_ignore_ascii_case(ROW_ID)
                                && row.contains_key(&column.name)
                                && old.get(&column.name) == row.get(&column.name)
                        })
                })
                .cloned()
                .collect();
            if clash.is_empty() {
                result.push(row);
            } else if self.mode == "REPLACE" {
                let index = result
                    .iter()
                    .position(|old| old.get(ROW_ID) == Some(&id))
                    .unwrap_or(result.len());
                result.retain(|old| !clash.iter().any(|item| item == old));
                result.insert(index.min(result.len()), row);
            } else if self.mode == "IGNORE" {
                // Keep existing row.
            } else {
                return Err(CoreError::Invalid(
                    "行已存在（row_id 或唯一列重复），应改用 UPDATE".into(),
                ));
            }
            if !self.symbol(',') {
                break;
            }
        }
        result.sort_by_key(|row| {
            row.get(ROW_ID)
                .and_then(|value| value.parse::<i64>().ok())
                .unwrap_or(i64::MAX)
        });
        Ok(result)
    }
    fn update(&mut self, schema: &Schema, rows: &[Row]) -> Result<Vec<Row>> {
        self.expect("SET")?;
        let mut sets = BTreeMap::new();
        loop {
            let column = self.column(schema)?;
            if !self.symbol('=') {
                return Err(CoreError::Invalid("SET 后要 列=值".into()));
            }
            sets.insert(column, self.value()?);
            if !self.symbol(',') {
                break;
            }
        }
        let where_clause = self.where_clause(schema)?;
        let mut hit = 0;
        let result = rows
            .iter()
            .cloned()
            .map(|mut row| {
                if where_clause(&row) {
                    hit += 1;
                    for (key, value) in &sets {
                        match value {
                            Some(value) => {
                                row.insert(key.clone(), value.clone());
                            }
                            None => {
                                row.remove(key);
                            }
                        }
                    }
                }
                row
            })
            .collect();
        if hit == 0 {
            return Err(CoreError::Invalid("没有匹配的行，新行应 INSERT".into()));
        }
        Ok(result)
    }
    fn where_clause(&mut self, schema: &Schema) -> Result<RowPredicate> {
        if !self.keyword("WHERE") {
            if self.at < self.tokens.len() {
                return Err(CoreError::Invalid("多余的内容".into()));
            }
            return Ok(Box::new(|_| true));
        }
        let mut terms: Vec<RowPredicate> = Vec::new();
        loop {
            let column = self.column(schema)?;
            let term: RowPredicate = if self.symbol('=') {
                let value = self.value()?;
                Box::new(move |row: &Row| same(row.get(&column), value.as_deref()))
            } else if self.symbol('≠') {
                let value = self.value()?;
                Box::new(move |row: &Row| !same(row.get(&column), value.as_deref()))
            } else if self.keyword("IN") {
                if !self.symbol('(') {
                    return Err(CoreError::Invalid("IN 后要括号".into()));
                }
                let values = self.list(|parser| parser.value())?;
                Box::new(move |row: &Row| {
                    values
                        .iter()
                        .any(|value| same(row.get(&column), value.as_deref()))
                })
            } else if self.keyword("IS") {
                let not = self.keyword("NOT");
                if self.value()?.is_some() {
                    return Err(CoreError::Invalid("IS 后只能是 NULL".into()));
                }
                Box::new(move |row: &Row| (row.get(&column).is_none()) != not)
            } else {
                return Err(CoreError::Invalid("WHERE 只支持 =、!=、IN、IS NULL".into()));
            };
            terms.push(term);
            if !self.keyword("AND") {
                break;
            }
        }
        if self.at < self.tokens.len() {
            return Err(CoreError::Invalid("WHERE 里不支持 OR 或其他写法".into()));
        }
        Ok(Box::new(move |row: &Row| {
            terms.iter().all(|term| term(row))
        }))
    }
    fn column(&mut self, schema: &Schema) -> Result<String> {
        let name = self.word()?;
        schema
            .column(&name)
            .map(|column| column.name.clone())
            .ok_or_else(|| CoreError::Invalid(format!("{} 没有列 {name}", schema.table)))
    }
    fn value(&mut self) -> Result<Option<String>> {
        match self.tokens.get(self.at).cloned() {
            Some(Token::Value(value)) => {
                self.at += 1;
                Ok(value)
            }
            _ => Err(CoreError::Invalid("这里应是值".into())),
        }
    }
    fn list<T>(&mut self, mut item: impl FnMut(&mut Self) -> Result<T>) -> Result<Vec<T>> {
        let mut out = Vec::new();
        loop {
            out.push(item(self)?);
            if !self.symbol(',') {
                break;
            }
        }
        if !self.symbol(')') {
            return Err(CoreError::Invalid("括号没闭合".into()));
        }
        Ok(out)
    }
    fn word(&mut self) -> Result<String> {
        match self.tokens.get(self.at).cloned() {
            Some(Token::Word(word)) => {
                self.at += 1;
                Ok(word)
            }
            _ => Err(CoreError::Invalid("语句不完整".into())),
        }
    }
    fn keyword(&mut self, text: &str) -> bool {
        if let Some(Token::Word(word)) = self.tokens.get(self.at) {
            if word.eq_ignore_ascii_case(text) {
                self.at += 1;
                return true;
            }
        }
        false
    }
    fn expect(&mut self, text: &str) -> Result<()> {
        if self.keyword(text) {
            Ok(())
        } else {
            Err(CoreError::Invalid(format!("缺 {text}")))
        }
    }
    fn symbol(&mut self, symbol: char) -> bool {
        if matches!(self.tokens.get(self.at), Some(Token::Symbol(value)) if *value == symbol) {
            self.at += 1;
            true
        } else {
            false
        }
    }
}

fn same(stored: Option<&String>, given: Option<&str>) -> bool {
    match (stored, given) {
        (Some(stored), Some(given)) => {
            if stored == given {
                return true;
            }
            match (stored.parse::<f64>(), given.parse::<f64>()) {
                (Ok(left), Ok(right)) => (left - right).abs() < f64::EPSILON,
                _ => false,
            }
        }
        (None, None) => true,
        _ => false,
    }
}

/// 顶层逗号后的行内 `-- 注释` 会被 [`split_definitions`] 挂到下一列定义开头；
/// 这里把它挪回上一列，保证 `-- 状态标签` 之类的列标签与列名对应。
fn reattach_inline_comments(definitions: &mut [String]) {
    for index in 1..definitions.len() {
        let raw = definitions[index].clone();
        let mut rest = raw.as_str();
        let mut comments = Vec::new();
        while let Some(tail) = rest.strip_prefix("--") {
            let (comment, after) = tail.split_once('\n').unwrap_or((tail, ""));
            comments.push(comment.trim().to_owned());
            rest = after.trim_start();
        }
        if comments.is_empty() {
            continue;
        }
        if !definitions[index - 1].contains("--") {
            definitions[index - 1].push_str(&format!(" -- {}", comments.join(" ")));
        }
        definitions[index] = rest.to_owned();
    }
}

fn split_definitions(body: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut current = String::new();
    let mut depth = 0i32;
    let mut quote: Option<char> = None;
    for c in body.chars() {
        if let Some(q) = quote {
            current.push(c);
            if c == q {
                quote = None;
            }
            continue;
        }
        if c == '\'' || c == '"' || c == '`' {
            quote = Some(c);
            current.push(c);
        } else if c == '(' {
            depth += 1;
            current.push(c);
        } else if c == ')' {
            depth -= 1;
            current.push(c);
        } else if c == ',' && depth == 0 {
            out.push(current.trim().trim_matches(['(', ')']).to_owned());
            current.clear();
        } else {
            current.push(c);
        }
    }
    if !current.trim().is_empty() {
        out.push(current.trim().trim_matches(['(', ')']).to_owned());
    }
    out
}

pub fn empty_sheet(name: &str, label: &str) -> Sheet {
    let schema = Schema {
        table: name.to_owned(),
        label: label.to_owned(),
        columns: vec![
            SheetColumn {
                name: ROW_ID.into(),
                label: "行号".into(),
                not_null: true,
                unique: false,
                integer: true,
            },
            SheetColumn {
                name: "内容".into(),
                label: "内容".into(),
                not_null: false,
                unique: false,
                integer: false,
            },
        ],
        max_rows: None,
    };
    Sheet {
        name: label.to_owned(),
        ddl: format!("CREATE TABLE {name} -- {label}\n(row_id INTEGER PRIMARY KEY, 内容 TEXT)"),
        note: String::new(),
        examples: String::new(),
        periodic: false,
        frequency: 0,
        keyed: false,
        index: Vec::new(),
        export: None,
        schema: Some(schema),
    }
}

/// 旧的单表内置表（剧情笔记）。仅保留以兼容历史引用；`active_sheets` 已不再回退它，
/// 首启默认模板走 [`bundled_default_sheets`] 播种。
pub fn default_sheets() -> Vec<Sheet> {
    let mut notes = empty_sheet("story_notes", "剧情笔记");
    // 剧情笔记按纪要节奏每 5 层随填表阶段刷新一次。
    notes.periodic = true;
    notes.frequency = 0;
    vec![notes]
}

/// Kotlin 原版全量默认表格模板（字节级原样打包，不手改、不精简）。
pub fn bundled_default_text() -> &'static str {
    include_str!("../assets/sheets/default.json")
}

/// 解析打包的全量默认模板，返回 [`Sheet`] 列表。
pub fn bundled_default_sheets() -> Result<Vec<Sheet>> {
    import_template(bundled_default_text())
}

#[cfg(test)]
mod tests {
    use super::{
        apply_sql, bundled_default_sheets, due, due_sheets, empty_sheet, for_story,
        import_template, resolved_frequency, Schema, SheetExport, TableData,
    };
    use serde_json::json;

    #[test]
    fn bundled_default_marks_chronicle_as_periodic_five_floors() {
        // 纪要表不带 periodic/频率时会被当成「每层都填」，实测十层长出 8 条纪要。
        let sheets = bundled_default_sheets().unwrap();
        let chronicle = sheets
            .iter()
            .find(|sheet| sheet.name.contains("纪要"))
            .expect("默认模板缺少纪要表");
        assert!(chronicle.periodic, "纪要表必须是定期表");
        assert_eq!(chronicle.frequency, 5, "纪要表默认每 5 层更新一次");
    }

    #[test]
    fn parses_taverndb_schema_and_runs_sql() {
        let text = json!({"sheet_1":{"name":"角色","sourceData":{"ddl":"CREATE TABLE actors -- 角色\n(row_id INTEGER PRIMARY KEY, 姓名 TEXT UNIQUE NOT NULL)","note":"n"},"exportConfig":{"enabled":"false"}}}).to_string();
        let sheets = import_template(&text).unwrap();
        let schema = sheets[0].schema().unwrap();
        assert_eq!(schema.label, "角色");
        let data = TableData::new();
        let applied = apply_sql(
            &sheets,
            &data,
            "INSERT INTO actors (row_id, 姓名) VALUES (1, '艾拉;')",
        );
        assert_eq!(applied.changed, 1);
        assert!(applied.failures.is_empty(), "{:?}", applied.failures);
        assert_eq!(applied.data["actors"][0]["姓名"], "艾拉;");
    }

    #[test]
    fn rejects_bad_schema_without_row_id() {
        assert!(Schema::parse("CREATE TABLE x (name TEXT)").is_err());
    }

    #[test]
    fn bundled_template_parses_all_tables() {
        let sheets = bundled_default_sheets().unwrap();
        assert_eq!(sheets.len(), 10, "Kotlin 全量模板应解析出 10 张表");
        let names: Vec<&str> = sheets.iter().map(|sheet| sheet.name.as_str()).collect();
        let expected = [
            "全局数据表",
            "世界地图点",
            "地图元素表",
            "势力",
            "主角信息",
            "重要角色表",
            "物品装备表",
            "任务表",
            "纪要表",
            "检定建议表",
        ];
        for name in expected {
            assert!(names.contains(&name), "缺少表：{name}，实际 {names:?}");
        }
        for sheet in &sheets {
            assert!(!sheet.ddl.trim().is_empty());
            assert!(!sheet.schema().unwrap().columns.is_empty());
        }
    }

    #[test]
    fn import_template_keeps_light_export_config() {
        let text = json!({
            "sheet_1": {
                "name": "角色",
                "sourceData": {
                    "ddl": "CREATE TABLE actors -- 角色\n(row_id INTEGER PRIMARY KEY, name TEXT UNIQUE NOT NULL, alias TEXT, state TEXT)",
                    "note": "n"
                },
                "exportConfig": {
                    "injectIntoWorldbook": "true",
                    "splitByRow": "true",
                    "entryName": "角色表",
                    "gorpKeywordColumns": ["name", "alias"],
                    "extraIndexEnabled": "true",
                    "extraIndexColumns": ["name", "state"],
                    "extraIndexEntryName": "角色索引",
                    "gorpActiveFilter": { "column": "state", "constant": ["在场", "进行中"] }
                }
            }
        })
        .to_string();
        let sheets = import_template(&text).unwrap();
        let export = sheets[0]
            .export
            .as_ref()
            .expect("exportConfig 应保存到 Sheet.export");
        assert!(export.inject);
        assert!(export.split);
        assert_eq!(export.name, "角色表");
        assert_eq!(export.keywords, vec!["name", "alias"]);
        assert_eq!(export.index, vec!["name", "state"]);
        assert_eq!(export.index_name, "角色索引");
        assert_eq!(export.active_column.as_deref(), Some("state"));
        assert_eq!(export.active_values, vec!["在场", "进行中"]);

        // 旧数据只有 keyed / index：有效设置按 Kotlin TableLights 回退。
        let mut legacy = empty_sheet("legacy", "旧表");
        legacy.keyed = true;
        legacy.index = vec!["内容".into()];
        let effective = legacy.effective_export();
        assert!(effective.split);
        assert_eq!(effective.index, vec!["内容"]);
    }

    #[test]
    fn bundled_template_keeps_chinese_column_labels_after_checks() {
        let sheets = bundled_default_sheets().unwrap();
        let task = sheets.iter().find(|sheet| sheet.name == "任务表").unwrap();
        let schema = task.schema().unwrap();
        let status = schema.column("status_tag").unwrap();
        assert_eq!(status.label, "状态标签");
        assert_eq!(task.name, "任务表");
    }

    #[test]
    fn bundled_template_has_blue_green_lights_and_check_table_off() {
        let sheets = bundled_default_sheets().unwrap();
        let task = sheets.iter().find(|sheet| sheet.name == "任务表").unwrap();
        let export = task.export.as_ref().unwrap();
        assert!(export.split, "任务表按行触发：绿灯");
        assert_eq!(export.active_column.as_deref(), Some("状态标签"));
        assert_eq!(export.active_values, vec!["未开始", "进行中"]);

        let check = sheets
            .iter()
            .find(|sheet| sheet.name == "检定建议表")
            .unwrap();
        assert!(
            !check.export.as_ref().unwrap().inject,
            "检定建议表不进世界书"
        );
    }

    #[test]
    fn for_story_uses_green_keywords_blue_active_rows_and_inject_off() {
        let mut sheet = empty_sheet("actors", "角色表");
        sheet.export = Some(SheetExport {
            split: true,
            keywords: vec!["内容".into()],
            index: vec!["内容".into()],
            active_column: Some(super::ROW_ID.into()),
            active_values: vec!["2".into()],
            ..SheetExport::default()
        });
        let data = TableData::from([(
            "actors".to_owned(),
            vec![
                std::collections::BTreeMap::from([
                    ("row_id".to_owned(), "1".to_owned()),
                    ("内容".to_owned(), "艾拉".to_owned()),
                ]),
                std::collections::BTreeMap::from([
                    ("row_id".to_owned(), "2".to_owned()),
                    ("内容".to_owned(), "路人".to_owned()),
                ]),
                std::collections::BTreeMap::from([
                    ("row_id".to_owned(), "3".to_owned()),
                    ("内容".to_owned(), "店主".to_owned()),
                ]),
            ],
        )]);
        let story = for_story(&[sheet.clone()], &data, "艾拉推门进来").unwrap();
        assert!(story.contains("（索引）"));
        let related = story.split("（本轮相关）").nth(1).expect("应有本轮相关行");
        assert!(related.contains("艾拉"), "绿灯关键词命中");
        assert!(related.contains("路人"), "row_id=2 是蓝灯常驻，不靠关键词");
        assert!(!related.contains("店主"), "普通绿灯行未命中");

        sheet.export.as_mut().unwrap().inject = false;
        assert!(for_story(&[sheet], &data, "艾拉推门进来").is_none());
    }

    #[test]
    fn schedule_due_follows_frequency_or_periodic_default() {
        let mut every_three = empty_sheet("t3", "三层表");
        every_three.frequency = 3;
        every_three.periodic = true;
        assert!(!due(&every_three, 2, None, 5, 1));
        assert!(due(&every_three, 3, None, 5, 1));

        // 纪要类未指定频率：默认 5 层。
        let mut summary = empty_sheet("summary", "纪要");
        summary.periodic = true;
        summary.frequency = 0;
        assert!(!due(&summary, 4, None, 5, 1));
        assert!(due(&summary, 5, None, 5, 1));

        // 未指定频率且非定期：Kotlin 默认每层都填（n=1）。
        let free = empty_sheet("free", "自由表");
        assert!(due(&free, 0, None, 5, 1));
        assert!(due(&free, 99, None, 5, 1));

        let mut every_floor = empty_sheet("t1", "每层表");
        every_floor.frequency = 1;
        assert!(due(&every_floor, 0, None, 5, 1));
    }

    #[test]
    fn sheets_due_at_layer_returns_expected() {
        // frequency=3 的表：第 2 层不到期，第 3、6 层到期。
        let mut third = empty_sheet("t3x", "三层表");
        third.frequency = 3;
        assert!(!due(&third, 2, None, 5, 1));
        assert!(due(&third, 3, None, 5, 1));
        assert!(due(&third, 6, None, 5, 1));

        // 周期纪要表（frequency=0，periodic）：第 5 层才到期，第 4 层不填。
        let mut recap = empty_sheet("chronicle", "纪要表");
        recap.periodic = true;
        assert!(!due(&recap, 4, None, 5, 1));
        assert!(due(&recap, 5, None, 5, 1));
    }

    #[test]
    fn resolved_frequency_takes_sheet_value_with_global_floor() {
        // 表自带 2 层：表级频率生效（全局下限 1）。
        let mut fast = empty_sheet("fast", "快表");
        fast.frequency = 2;
        assert_eq!(resolved_frequency(&fast, None, 5, 1), 2);
        // 表自带 8 层：表级频率生效。
        let mut slow = empty_sheet("slow", "慢表");
        slow.frequency = 8;
        assert_eq!(resolved_frequency(&slow, None, 5, 1), 8);
        // 周期表未指定频率：取周期默认；全局下限再抬高整体频率。
        let mut recap = empty_sheet("chronicle", "纪要表");
        recap.periodic = true;
        assert_eq!(resolved_frequency(&recap, None, 3, 1), 3);
        assert_eq!(resolved_frequency(&recap, None, 9, 1), 9);
        let free = empty_sheet("free", "自由表");
        assert_eq!(resolved_frequency(&free, None, 5, 4), 4);
    }

    #[test]
    fn card_override_beats_sheet_frequency_and_falls_back() {
        let mut sheet = empty_sheet("chronicle", "纪要表");
        sheet.frequency = 8;
        // 卡级覆盖 2 层：压过表级 8 层。
        assert_eq!(resolved_frequency(&sheet, Some(2), 5, 1), 2);
        // 卡级未列出：回退表级 8 层。
        assert_eq!(resolved_frequency(&sheet, None, 5, 1), 8);
        // 覆盖 1：每层都填。
        assert_eq!(resolved_frequency(&sheet, Some(1), 5, 1), 1);
    }

    #[test]
    fn fill_every_floor_raises_non_periodic_sheet() {
        let free = empty_sheet("actors", "角色表");
        // 全局下限 fill_every=2：非周期表也要每 2 层才填。
        assert_eq!(resolved_frequency(&free, None, 5, 2), 2);
        assert!(!due(&free, 1, None, 5, 2));
        assert!(due(&free, 2, None, 5, 2));
    }

    #[test]
    fn due_sheets_picks_only_due_targets() {
        let mut recap = empty_sheet("chronicle", "纪要表");
        recap.periodic = true;
        let every_floor = empty_sheet("actors", "角色表");
        let sheets = [recap.clone(), every_floor.clone()];
        let overrides = std::collections::BTreeMap::new();
        let position = |name: &str| sheets.iter().position(|sheet| sheet.name == name).unwrap();
        // 第 4 层：每层表到期，纪要表（默认 5 层）不到期。
        let since: Vec<u32> = vec![4, 0];
        let due_at_4 = due_sheets(&sheets, &overrides, 5, 1, |sheet| {
            since[position(&sheet.name)]
        });
        assert_eq!(due_at_4.len(), 1);
        assert_eq!(due_at_4[0].name, "角色表");
        // 第 5 层：两张表都到期。
        let due_at_5 = due_sheets(&sheets, &overrides, 5, 1, |_| 5);
        assert_eq!(due_at_5.len(), 2);
    }

    #[test]
    fn bundled_template_marks_chronicle_periodic_every_five_and_orders_sheets() {
        let sheets = bundled_default_sheets().unwrap();
        assert_eq!(sheets.first().unwrap().name, "全局数据表");
        assert_eq!(sheets.last().unwrap().name, "检定建议表");
        let chronicle = sheets.iter().find(|sheet| sheet.name == "纪要表").unwrap();
        assert!(chronicle.periodic, "纪要表必须是定期表");
        assert_eq!(chronicle.frequency, 5, "纪要表应每 5 层更新一次");
        assert!(chronicle.keyed, "纪要表按行触发");
        assert_eq!(chronicle.index, vec!["编码索引", "概览"]);
        assert_eq!(resolved_frequency(chronicle, None, 5, 1), 5);
        assert!(!due(chronicle, 4, None, 5, 1));
        assert!(due(chronicle, 5, None, 5, 1));

        let actors = sheets
            .iter()
            .find(|sheet| sheet.name == "重要角色表")
            .unwrap();
        assert!(!actors.periodic);
        assert_eq!(resolved_frequency(actors, None, 5, 1), 1);
        assert!(due(actors, 1, None, 5, 1));
    }

    #[test]
    fn import_template_handles_string_and_numeric_frequencies() {
        let text = json!({
            "sheet_num": {
                "name": "数字频率表",
                "orderNo": 2,
                "sourceData": { "ddl": "CREATE TABLE num_recap (row_id INTEGER PRIMARY KEY, 内容 TEXT)" },
                "updateConfig": { "updateFrequency": 3 },
                "exportConfig": { "enabled": true, "splitByRow": true, "extraIndexEnabled": true, "extraIndexColumns": ["内容"] }
            },
            "sheet_str": {
                "name": "字符串频率表",
                "orderNo": "1",
                "sourceData": { "ddl": "CREATE TABLE str_recap (row_id INTEGER PRIMARY KEY, 内容 TEXT)" },
                "updateConfig": { "updateFrequency": "4" },
                "exportConfig": { "enabled": "true", "splitByRow": "false" }
            }
        })
        .to_string();
        let sheets = import_template(&text).unwrap();
        assert_eq!(sheets[0].name, "字符串频率表");
        assert!(sheets[0].periodic);
        assert_eq!(sheets[0].frequency, 4);
        assert!(!sheets[0].keyed);

        assert_eq!(sheets[1].name, "数字频率表");
        assert!(sheets[1].periodic);
        assert_eq!(sheets[1].frequency, 3);
        assert!(sheets[1].keyed);
        assert_eq!(sheets[1].index, vec!["内容"]);
    }

    #[test]
    fn legacy_sheet_json_without_frequency_or_export_defaults_cleanly() {
        let legacy = json!({
            "name": "剧情笔记",
            "ddl": "CREATE TABLE story_notes -- 剧情笔记\n(row_id INTEGER PRIMARY KEY, 内容 TEXT)",
            "periodic": true,
            "keyed": false,
            "index": []
        })
        .to_string();
        let sheet: super::Sheet = serde_json::from_str(&legacy).unwrap();
        assert!(sheet.periodic);
        assert_eq!(sheet.frequency, 0);
        assert!(sheet.export.is_none());
        // 旧周期表未存 frequency 时，按卡级 summary_every（如 6 层）调度，同时允许 0 覆盖忽略。
        assert_eq!(resolved_frequency(&sheet, None, 6, 1), 6);
        assert_eq!(resolved_frequency(&sheet, Some(0), 6, 1), 6);
        assert!(!due(&sheet, 5, None, 6, 1));
        assert!(due(&sheet, 6, None, 6, 1));
    }
}
