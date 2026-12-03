use std::collections::BTreeSet;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Mutex;

use rusqlite::{params, Connection, OptionalExtension, Row, Transaction};
use serde_json::{json, Value};
use uuid::Uuid;

use crate::backup::{selected_document, ExportSelection};

use crate::card::parse_card;
use crate::card_file::decode_card_bytes;
use crate::model::{
    CardSummary, CharacterCard, ChatSummary, DocumentSummary, Message, ModelProfile, SwipeVersion,
};
use crate::usage::{UsageRecord, UsageSummary};
use crate::{now, CoreError, Result};
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};

pub const DEFAULT_RUNTIME_LOG_PRUNE_INTERVAL: usize = 50;

pub struct Store {
    root: PathBuf,
    conn: Mutex<Connection>,
    restore_lock: Mutex<()>,
    log_inserts: AtomicUsize,
    log_prune_every: AtomicUsize,
}

/// 表格模板文档的 kind（与 desktop `SHEET_KIND` 对齐）。
const SHEET_KIND: &str = "sheet";
/// 内置默认表格的文档 id 与 name（现有删除按 name 当 id 查删，二者必须一致）。
pub const DEFAULT_SHEET_NAME: &str = "默认表格";
/// 首启播种标记：存在即视为已播种过，重启不复活被删的默认表。
const DEFAULT_SHEETS_SEED_KEY: &str = "default_sheets_seeded";
/// 老库默认模板调度字段一次性迁移标记：完成后不再于后续启动覆写用户的自定义频率。
const DEFAULT_SHEET_SCHEDULE_MIGRATED_KEY: &str = "default_sheet_schedule_migrated";

impl Store {
    pub fn open(root: impl Into<PathBuf>) -> Result<Self> {
        let root = root.into();
        fs::create_dir_all(&root)?;
        let conn = open_connection(&root)?;
        Ok(Self {
            root,
            conn: Mutex::new(conn),
            restore_lock: Mutex::new(()),
            log_inserts: AtomicUsize::new(0),
            log_prune_every: AtomicUsize::new(DEFAULT_RUNTIME_LOG_PRUNE_INTERVAL),
        })
    }

    pub(crate) fn next_runtime_log_should_prune(&self) -> bool {
        let interval = self.log_prune_every.load(Ordering::Relaxed).max(1);
        let count = self.log_inserts.fetch_add(1, Ordering::Relaxed) + 1;
        count.is_multiple_of(interval)
    }

    #[cfg(test)]
    pub(crate) fn set_runtime_log_prune_every_for_test(&self, interval: usize) {
        self.log_prune_every
            .store(interval.max(1), Ordering::Relaxed);
    }

    pub fn root(&self) -> &Path {
        &self.root
    }

    /// Acquires the SQLite connection mutex, guarding against poisoned locks in
    /// dev/test builds (while release builds use `panic = "abort"`).
    pub(crate) fn lock_conn(&self) -> Result<std::sync::MutexGuard<'_, Connection>> {
        self.conn
            .lock()
            .map_err(|_| CoreError::Invalid("数据库连接锁异常".into()))
    }

    pub fn import_card(&self, raw: Value) -> Result<CardSummary> {
        let card = parse_card(raw.clone())?;
        let bytes = serde_json::to_vec_pretty(&raw)?;
        let digest = crate::sha256_hex(&bytes);
        let id = Uuid::new_v4().to_string();
        let now = now();
        let summary = CardSummary {
            id: id.clone(),
            name: card.name,
            creator: card.creator,
            tags: card.tags,
            has_cover: false,
            source_sha256: digest.clone(),
            card_sha256: digest,
            imported_at: now,
            updated_at: now,
        };
        let directory = self.root.join("cards").join(&id);
        fs::create_dir_all(&directory)?;
        write_atomic(&directory.join("card.json"), &bytes)?;
        let result = self.lock_conn()?.execute(
            "INSERT INTO cards (id,name,creator,tags,hasCover,sourceSha256,cardSha256,importedAt,updatedAt) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9)",
            params![id, summary.name, summary.creator, serde_json::to_string(&summary.tags)?, 0, summary.source_sha256, summary.card_sha256, now, now],
        );
        if let Err(error) = result {
            let _ = fs::remove_dir_all(&directory);
            return Err(error.into());
        }
        Ok(summary)
    }

    pub fn import_card_bytes(&self, bytes: &[u8]) -> Result<CardSummary> {
        let is_png = bytes.starts_with(b"\x89PNG\r\n\x1a\n");
        let raw = decode_card_bytes(bytes)?;
        let mut summary = self.import_card(raw)?;
        let source_sha256 = crate::sha256_hex(bytes);
        if is_png {
            write_atomic(
                &self.root.join("cards").join(&summary.id).join("cover.png"),
                bytes,
            )?;
        }
        self.lock_conn()?.execute(
            "UPDATE cards SET sourceSha256 = ?2, hasCover = ?3 WHERE id = ?1",
            params![summary.id, source_sha256, if is_png { 1 } else { 0 }],
        )?;
        summary.source_sha256 = source_sha256;
        summary.has_cover = is_png;
        Ok(summary)
    }

    pub fn card_cover(&self, id: &str) -> Result<Option<Vec<u8>>> {
        let path = self.root.join("cards").join(id).join("cover.png");
        match fs::read(path) {
            Ok(bytes) => Ok(Some(bytes)),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(None),
            Err(error) => Err(error.into()),
        }
    }

    /// Replace the card cover. The raw card is untouched; only the local cover
    /// file and the hasCover flag change, matching the Android side.
    pub fn set_card_cover(&self, id: &str, bytes: &[u8]) -> Result<()> {
        if !bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
            return Err(CoreError::Invalid("封面必须是 PNG".into()));
        }
        let directory = self.root.join("cards").join(id);
        fs::create_dir_all(&directory)?;
        write_atomic(&directory.join("cover.png"), bytes)?;
        let conn = self.lock_conn()?;
        conn.execute(
            "UPDATE cards SET hasCover = 1, updatedAt = ?2 WHERE id = ?1",
            params![id, now()],
        )?;
        Ok(())
    }

    pub fn list_cards(&self) -> Result<Vec<CardSummary>> {
        let conn = self.lock_conn()?;
        let mut statement = conn.prepare("SELECT * FROM cards ORDER BY updatedAt DESC")?;
        let rows = statement
            .query_map([], |row| {
                Ok((
                    row.get::<_, String>("id")?,
                    row.get::<_, String>("name")?,
                    row.get::<_, String>("creator")?,
                    row.get::<_, String>("tags")?,
                    row.get::<_, i64>("hasCover")?,
                    row.get::<_, String>("sourceSha256")?,
                    row.get::<_, String>("cardSha256")?,
                    row.get::<_, i64>("importedAt")?,
                    row.get::<_, i64>("updatedAt")?,
                ))
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        rows.into_iter()
            .map(
                |(id, name, creator, tags, has_cover, source, card_hash, imported, updated)| {
                    Ok(CardSummary {
                        id,
                        name,
                        creator,
                        tags: parse_tags(&tags),
                        has_cover: has_cover != 0,
                        source_sha256: source,
                        card_sha256: card_hash,
                        imported_at: imported,
                        updated_at: updated,
                    })
                },
            )
            .collect()
    }

    pub fn read_card(&self, id: &str) -> Result<CharacterCard> {
        let text = fs::read_to_string(self.root.join("cards").join(id).join("card.json"))
            .map_err(|_| CoreError::Invalid("角色卡不存在或尚未迁移完整数据".into()))?;
        parse_card(serde_json::from_str(&text)?)
    }

    /// Replace a card's canonical raw JSON (card profile / world book / regex edits) and refresh its summary.
    pub fn save_card_raw(&self, id: &str, raw: Value) -> Result<CardSummary> {
        let card = parse_card(raw.clone())?;
        let bytes = serde_json::to_vec_pretty(&raw)?;
        let digest = crate::sha256_hex(&bytes);
        let conn = self.lock_conn()?;
        let previous = conn
            .query_row(
                "SELECT sourceSha256, hasCover, importedAt FROM cards WHERE id = ?1",
                params![id],
                |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, i64>(1)?,
                        row.get::<_, i64>(2)?,
                    ))
                },
            )
            .optional()?
            .ok_or_else(|| CoreError::Invalid("角色卡不存在".into()))?;
        write_atomic(&self.root.join("cards").join(id).join("card.json"), &bytes)?;
        let now = now();
        conn.execute(
            "UPDATE cards SET name = ?2, creator = ?3, tags = ?4, cardSha256 = ?5, updatedAt = ?6 WHERE id = ?1",
            params![
                id,
                card.name,
                card.creator,
                serde_json::to_string(&card.tags)?,
                digest,
                now
            ],
        )?;
        Ok(CardSummary {
            id: id.to_owned(),
            name: card.name,
            creator: card.creator,
            tags: card.tags,
            has_cover: previous.1 != 0,
            source_sha256: previous.0,
            card_sha256: digest,
            imported_at: previous.2,
            updated_at: now,
        })
    }

    pub fn doc_list(&self, kind: &str) -> Result<Vec<DocumentSummary>> {
        let conn = self.lock_conn()?;
        let mut statement = conn.prepare(
            "SELECT kind,id,name,updatedAt FROM documents WHERE kind = ?1 ORDER BY updatedAt DESC",
        )?;
        let rows = statement
            .query_map(params![kind], |row| {
                Ok(DocumentSummary {
                    kind: row.get(0)?,
                    id: row.get(1)?,
                    name: row.get(2)?,
                    updated_at: row.get(3)?,
                })
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows)
    }

    pub fn doc_get(&self, kind: &str, id: &str) -> Result<Option<String>> {
        self.lock_conn()?
            .query_row(
                "SELECT data FROM documents WHERE kind = ?1 AND id = ?2",
                params![kind, id],
                |row| row.get(0),
            )
            .optional()
            .map_err(Into::into)
    }

    pub fn doc_put(&self, kind: &str, id: &str, name: &str, data: &str) -> Result<()> {
        if kind.trim().is_empty() || id.trim().is_empty() {
            return Err(CoreError::Invalid("文档标识不能为空".into()));
        }
        let now = now();
        self.lock_conn()?.execute(
            "INSERT INTO documents (kind,id,name,data,createdAt,updatedAt) VALUES (?1,?2,?3,?4,?5,?6)
             ON CONFLICT(kind,id) DO UPDATE SET name=excluded.name, data=excluded.data, updatedAt=excluded.updatedAt",
            params![kind, id, name, data, now, now],
        )?;
        Ok(())
    }

    pub fn doc_delete(&self, kind: &str, id: &str) -> Result<()> {
        self.lock_conn()?.execute(
            "DELETE FROM documents WHERE kind = ?1 AND id = ?2",
            params![kind, id],
        )?;
        Ok(())
    }

    pub fn setting(&self, key: &str) -> Result<Option<String>> {
        self.lock_conn()?
            .query_row(
                "SELECT value FROM settings WHERE key = ?1",
                params![key],
                |row| row.get(0),
            )
            .optional()
            .map_err(Into::into)
    }

    pub fn set_setting(&self, key: &str, value: Option<&str>) -> Result<()> {
        let conn = self.lock_conn()?;
        if let Some(value) = value {
            conn.execute(
                "INSERT INTO settings (key,value,updatedAt) VALUES (?1,?2,?3)
                 ON CONFLICT(key) DO UPDATE SET value=excluded.value, updatedAt=excluded.updatedAt",
                params![key, value, now()],
            )?;
        } else {
            conn.execute("DELETE FROM settings WHERE key = ?1", params![key])?;
        }
        Ok(())
    }

    /// 首启播种内置默认表格一次。
    ///
    /// 只看 `default_sheets_seeded` 设置是否存在：不存在才解析打包模板写入
    /// `documents(kind="sheet", id/name="默认表格")` 并打上种子标记；已存在则直接
    /// 返回 false，**不检查文档是否还在**——用户删掉的默认表重启后不复活。
    pub fn ensure_default_sheets(&self) -> Result<bool> {
        if self.setting("default_sheets_deleted")?.as_deref() == Some("1") {
            return Ok(false);
        }
        let seeded = self.setting(DEFAULT_SHEETS_SEED_KEY)?.is_some();
        if seeded && !self.doc_list(SHEET_KIND)?.is_empty() {
            return Ok(false);
        }
        let sheets = crate::sheets::bundled_default_sheets()?;
        let data = serde_json::to_string(&sheets)?;
        self.doc_put(SHEET_KIND, DEFAULT_SHEET_NAME, DEFAULT_SHEET_NAME, &data)?;
        self.set_setting(DEFAULT_SHEETS_SEED_KEY, Some("1"))?;
        Ok(true)
    }

    /// 补齐老库默认模板的调度字段（一次性迁移）。
    ///
    /// 早期版本导入模板时没读 `updateFrequency`，存下来的每张表都是
    /// `periodic=false, frequency=-1`，于是纪要表被当成「每层都填」。
    /// 仅对尚未跑过迁移的库执行一次，且只修**DDL 与内置模板一致**且仍停留在
    /// 老版哨兵值（`!periodic && frequency < 0`）的表；用户通过
    /// `update_sheet_frequency` 或编辑 DDL 改过的配置一律保留。
    pub fn refresh_default_sheet_schedule(&self) -> Result<bool> {
        if self.setting(DEFAULT_SHEET_SCHEDULE_MIGRATED_KEY)?.is_some() {
            return Ok(false);
        }
        let Some(text) = self.doc_get(SHEET_KIND, DEFAULT_SHEET_NAME)? else {
            return Ok(false);
        };
        let mut sheets: Vec<crate::sheets::Sheet> = serde_json::from_str(&text)?;
        let bundled = crate::sheets::bundled_default_sheets()?;
        let mut changed = false;
        for sheet in &mut sheets {
            let Some(default) = bundled.iter().find(|item| item.name == sheet.name) else {
                continue;
            };
            if sheet.ddl.trim() != default.ddl.trim() {
                continue; // 用户改过这张表，保持原样
            }
            // 只迁移老版未解析 updateFrequency 留下的哨兵（periodic=false, frequency=-1）；
            // 用户自定义频率（含 0 表示清除固定间隔、或任意正整数）绝不覆盖。
            if !sheet.periodic
                && sheet.frequency < 0
                && (sheet.periodic != default.periodic || sheet.frequency != default.frequency)
            {
                sheet.periodic = default.periodic;
                sheet.frequency = default.frequency;
                changed = true;
            }
        }
        if changed {
            let data = serde_json::to_string(&sheets)?;
            self.doc_put(SHEET_KIND, DEFAULT_SHEET_NAME, DEFAULT_SHEET_NAME, &data)?;
        }
        self.set_setting(DEFAULT_SHEET_SCHEDULE_MIGRATED_KEY, Some("1"))?;
        Ok(changed)
    }

    /// 当前选中表格模板的文档内容；未选择或所选模板已被删除时返回 [`None`]。
    ///
    /// 不回退内置默认表——调用方拿到 [`None`] 即视为"没有表"，默认表可被删除且不复活。
    pub fn active_sheet_document(&self) -> Result<Option<String>> {
        let Some(name) = self.setting("active_sheet")? else {
            return Ok(None);
        };
        self.doc_get(SHEET_KIND, &name)
    }

    pub fn update_message(
        &self,
        id: i64,
        content: Option<&str>,
        variables: Option<Option<&str>>,
    ) -> Result<Message> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        let message = tx.query_row(
            "SELECT * FROM messages WHERE id = ?1",
            params![id],
            map_message,
        )?;
        let content = content.unwrap_or(&message.content);
        let variables = variables
            .map(|value| value.map(str::to_owned))
            .unwrap_or(message.variables.clone());
        if let Some(text) = variables.as_deref() {
            let _: Value = serde_json::from_str(text)?;
        }
        tx.execute(
            "UPDATE messages SET content = ?2, variables = ?3 WHERE id = ?1",
            params![id, content, variables],
        )?;
        let updated = tx.query_row(
            "SELECT * FROM messages WHERE id = ?1",
            params![id],
            map_message,
        )?;
        tx.commit()?;
        Ok(updated)
    }

    pub fn delete_messages_after(&self, chat_id: &str, keep_through_seq: i32) -> Result<usize> {
        let changed = self.lock_conn()?.execute(
            "DELETE FROM messages WHERE chatId = ?1 AND seq > ?2",
            params![chat_id, keep_through_seq],
        )?;
        Ok(changed)
    }

    /// 原子替换指定对话的全部消息（用于回溯快照恢复）。
    pub fn replace_chat_messages(&self, chat_id: &str, messages: &[Message]) -> Result<usize> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM messages WHERE chatId = ?1", params![chat_id])?;
        for msg in messages {
            tx.execute(
                "INSERT INTO messages (id,chatId,seq,role,content,createdAt,variables,swipes,swipeId) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9)",
                params![
                    msg.id,
                    chat_id,
                    msg.seq,
                    msg.role,
                    msg.content,
                    msg.created_at,
                    msg.variables,
                    msg.swipes,
                    msg.swipe_id,
                ],
            )?;
        }
        tx.execute(
            "UPDATE chats SET updatedAt = ?2 WHERE id = ?1",
            params![chat_id, now()],
        )?;
        tx.commit()?;
        Ok(messages.len())
    }

    // 理由：返回值是「卡ID / 会话ID / 标题 / 消息列表」四元组快照列表，供桌面端备份恢复一次性取用；
    // 抽成结构体要同步改调用方解构，收益有限，保留扁平元组签名。
    #[allow(clippy::type_complexity)]
    pub fn all_chat_data(&self) -> Result<Vec<(String, String, String, Vec<Message>)>> {
        let chats = self.recent_chats()?;
        let mut out = Vec::new();
        for chat in chats {
            out.push((
                chat.card_id.clone(),
                chat.id.clone(),
                chat.title.clone(),
                self.all_messages(&chat.id)?,
            ));
        }
        Ok(out)
    }

    /// Portable JSON snapshot used by desktop backup/restore.
    pub fn snapshot_json(&self) -> Result<Value> {
        let cards = self.list_cards()?;
        let mut card_values = Vec::new();
        for card in &cards {
            let raw = self
                .read_card(&card.id)
                .map(|card| card.raw)
                .unwrap_or(Value::Null);
            let cover = self.card_cover(&card.id)?.map(|bytes| BASE64.encode(bytes));
            card_values.push(serde_json::json!({
                "summary": card,
                "raw": raw,
                "cover": cover,
            }));
        }
        let conn = self.lock_conn()?;
        let mut chats_statement = conn.prepare(
            "SELECT id,cardId,title,openingId,createdAt,updatedAt FROM chats ORDER BY updatedAt DESC",
        )?;
        let chats = chats_statement
            .query_map([], |row| {
                Ok(serde_json::json!({
                    "id": row.get::<_, String>(0)?,
                    "cardId": row.get::<_, String>(1)?,
                    "title": row.get::<_, String>(2)?,
                    "openingId": row.get::<_, String>(3)?,
                    "createdAt": row.get::<_, i64>(4)?,
                    "updatedAt": row.get::<_, i64>(5)?,
                }))
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        let mut messages_statement = conn.prepare(
            "SELECT chatId,seq,role,content,createdAt,variables,swipes,swipeId FROM messages ORDER BY chatId,seq",
        )?;
        let messages = messages_statement
            .query_map([], |row| {
                Ok(serde_json::json!({
                    "chatId": row.get::<_, String>(0)?,
                    "seq": row.get::<_, i32>(1)?,
                    "role": row.get::<_, String>(2)?,
                    "content": row.get::<_, String>(3)?,
                    "createdAt": row.get::<_, i64>(4)?,
                    "variables": row.get::<_, Option<String>>(5)?,
                    "swipes": row.get::<_, Option<String>>(6)?,
                    "swipeId": row.get::<_, i32>(7)?,
                }))
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        let documents = conn
            .prepare("SELECT kind,id,name,data,createdAt,updatedAt FROM documents")?
            .query_map([], |row| {
                Ok(serde_json::json!({
                    "kind": row.get::<_, String>(0)?,
                    "id": row.get::<_, String>(1)?,
                    "name": row.get::<_, String>(2)?,
                    "data": row.get::<_, String>(3)?,
                    "createdAt": row.get::<_, i64>(4)?,
                    "updatedAt": row.get::<_, i64>(5)?,
                }))
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        let settings = conn
            .prepare("SELECT key,value FROM settings")?
            .query_map([], |row| {
                Ok(serde_json::json!({
                    "key": row.get::<_, String>(0)?,
                    "value": row.get::<_, String>(1)?,
                }))
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        let profiles = conn
            .prepare("SELECT id,name,kind,endpoint,model,temperature,maxTokens,updatedAt,serviceId,serviceName,size,style,voice,reasoning,contextSize FROM profiles")?
            .query_map([], |row| {
                Ok(serde_json::json!({
                    "id": row.get::<_, String>(0)?,
                    "name": row.get::<_, String>(1)?,
                    "kind": row.get::<_, String>(2)?,
                    "endpoint": row.get::<_, String>(3)?,
                    "model": row.get::<_, String>(4)?,
                    "temperature": row.get::<_, f64>(5)?,
                    "maxTokens": row.get::<_, i64>(6)?,
                    "updatedAt": row.get::<_, i64>(7)?,
                    "serviceId": row.get::<_, String>(8)?,
                    "serviceName": row.get::<_, String>(9)?,
                    "size": row.get::<_, String>(10)?,
                    "style": row.get::<_, String>(11)?,
                    "voice": row.get::<_, String>(12)?,
                    "reasoning": row.get::<_, Option<String>>(13)?,
                    "contextSize": row.get::<_, i64>(14)?,
                }))
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(serde_json::json!({
            "format": "gorp-backup/1",
            "exportedAt": now(),
            "cards": card_values,
            "chats": chats,
            "messages": messages,
            "documents": documents,
            "settings": settings,
            "profiles": profiles,
        }))
    }

    /// Replace this store with a snapshot. Destructive; callers must confirm in UI.
    pub fn restore_json(&self, snapshot: &Value) -> Result<()> {
        if snapshot.get("format").and_then(Value::as_str) != Some("gorp-backup/1") {
            return Err(CoreError::Invalid("不是 Parink 1 版备份".into()));
        }
        let cards = snapshot_array(snapshot, "cards");
        let chats = snapshot_array(snapshot, "chats");
        let messages = snapshot_array(snapshot, "messages");
        let documents = snapshot_array(snapshot, "documents");
        let settings = snapshot_array(snapshot, "settings");
        let profiles = snapshot_array(snapshot, "profiles");
        let root = self.root.join("cards");
        // 目录由备份恢复流程先整体挪入 rollback（见 backup.rs），这里只确保存在，
        // 不再在落库前先删目录，避免中途失败留下空卡片库。
        fs::create_dir_all(&root)?;
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM messages", [])?;
        tx.execute("DELETE FROM chats", [])?;
        tx.execute("DELETE FROM cards", [])?;
        tx.execute("DELETE FROM documents", [])?;
        tx.execute("DELETE FROM settings", [])?;
        tx.execute("DELETE FROM profiles", [])?;
        for value in &cards {
            upsert_snapshot_card(&tx, &root, value)?;
        }
        for value in &chats {
            upsert_snapshot_chat(&tx, value)?;
        }
        for value in &messages {
            insert_snapshot_message(&tx, value)?;
        }
        for value in &documents {
            upsert_snapshot_document(&tx, value)?;
        }
        for value in &settings {
            upsert_snapshot_setting(&tx, value)?;
        }
        for value in &profiles {
            upsert_snapshot_profile(&tx, value)?;
        }
        tx.commit()?;
        Ok(())
    }

    /// 按勾选分类把选择性备份快照合并进当前库，不清空未勾选分类的现有数据。
    pub fn restore_selective_json(
        &self,
        snapshot: &Value,
        selection: &ExportSelection,
    ) -> Result<()> {
        if snapshot.get("format").and_then(Value::as_str) != Some("gorp-backup/1") {
            return Err(CoreError::Invalid("不是 Parink 1 版备份".into()));
        }
        let cards = snapshot_array(snapshot, "cards");
        let chats = snapshot_array(snapshot, "chats");
        let messages = snapshot_array(snapshot, "messages");
        let documents = snapshot_array(snapshot, "documents");
        let settings = snapshot_array(snapshot, "settings");
        let profiles = snapshot_array(snapshot, "profiles");

        let root = self.root.join("cards");
        if selection.cards {
            fs::create_dir_all(&root)?;
        }

        let mut conn = self.lock_conn()?;
        // 仅导入文本/对话时目标库可能还没有对应角色卡：事务期间关闭外键检查，
        // 避免 chats(cardId) 触发 FOREIGN KEY constraint failed；守卫保证退出必恢复。
        if selection.texts {
            conn.pragma_update(None, "foreign_keys", "OFF")?;
        }
        struct ForeignKeysGuard<'a> {
            conn: &'a mut Connection,
            restore: bool,
        }
        impl Drop for ForeignKeysGuard<'_> {
            fn drop(&mut self) {
                if self.restore {
                    let _ = self.conn.pragma_update(None, "foreign_keys", "ON");
                }
            }
        }
        let fk_guard = ForeignKeysGuard {
            conn: &mut conn,
            restore: selection.texts,
        };

        let tx = fk_guard.conn.transaction()?;
        if selection.cards {
            for value in &cards {
                upsert_snapshot_card(&tx, &root, value)?;
            }
        }
        if selection.texts {
            let mut imported_chat_ids = BTreeSet::new();
            for value in &chats {
                let id = upsert_snapshot_chat(&tx, value)?;
                imported_chat_ids.insert(id);
            }
            for value in &messages {
                let chat_id = value
                    .get("chatId")
                    .and_then(Value::as_str)
                    .unwrap_or_default();
                if !safe_id(chat_id) {
                    return Err(CoreError::Invalid("备份里的消息对话 id 不安全".into()));
                }
                imported_chat_ids.insert(chat_id.to_owned());
            }
            for chat_id in &imported_chat_ids {
                tx.execute("DELETE FROM messages WHERE chatId = ?1", params![chat_id])?;
            }
            for value in &messages {
                insert_snapshot_message(&tx, value)?;
            }
        }
        for value in &documents {
            let kind = value
                .get("kind")
                .and_then(Value::as_str)
                .unwrap_or_default();
            if selected_document(kind, selection) {
                upsert_snapshot_document(&tx, value)?;
            }
        }
        if selection.settings {
            for value in &settings {
                upsert_snapshot_setting(&tx, value)?;
            }
        }
        if selection.api {
            for value in &profiles {
                upsert_snapshot_profile(&tx, value)?;
            }
        }
        tx.commit()?;
        drop(fk_guard);
        Ok(())
    }

    pub fn delete_card(&self, id: &str) -> Result<()> {
        self.lock_conn()?
            .execute("DELETE FROM cards WHERE id = ?1", params![id])?;
        fs::remove_dir_all(self.root.join("cards").join(id)).or_else(|error| {
            if error.kind() == std::io::ErrorKind::NotFound {
                Ok(())
            } else {
                Err(error)
            }
        })?;
        Ok(())
    }

    pub fn create_chat(&self, card_id: &str, opening_id: Option<&str>) -> Result<ChatSummary> {
        let card = self.read_card(card_id)?;
        let opening = opening_id
            .and_then(|id| card.openings().into_iter().find(|item| item.id == id))
            .or_else(|| card.openings().into_iter().next());
        let id = Uuid::new_v4().to_string();
        let now = now();
        let opening_id = opening
            .as_ref()
            .map(|item| item.id.clone())
            .unwrap_or_default();
        let title = if opening_id.starts_with("alternate:") {
            format!("{} · 另一开场", card.name)
        } else {
            card.name.clone()
        };
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        tx.execute("INSERT INTO chats (id,cardId,title,openingId,createdAt,updatedAt) VALUES (?1,?2,?3,?4,?5,?6)",
            params![id, card_id, title, opening_id, now, now])?;
        if let Some(opening) = opening {
            let content = render_macros(&opening.text, &card.name, "你")
                .trim()
                .to_owned();
            if !content.is_empty() {
                tx.execute("INSERT INTO messages (chatId,seq,role,content,createdAt,swipeId) VALUES (?1,0,'opening',?2,?3,0)",
                    params![id, content, now])?;
            }
        }
        tx.commit()?;
        drop(conn);
        self.get_chat(&id)?
            .ok_or_else(|| CoreError::Invalid("新建对话读取失败".into()))
    }

    pub fn get_chat(&self, id: &str) -> Result<Option<ChatSummary>> {
        let conn = self.lock_conn()?;
        conn.query_row(CHAT_SUMMARY_SQL, params![id], map_chat)
            .optional()
            .map_err(Into::into)
    }

    pub fn list_chats(&self, card_id: &str) -> Result<Vec<ChatSummary>> {
        let conn = self.lock_conn()?;
        let mut statement =
            conn.prepare(&CHAT_SUMMARY_SQL.replace("c.id = ?1", "c.cardId = ?1"))?;
        let rows = statement
            .query_map(params![card_id], map_chat)?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows)
    }

    pub fn recent_chats(&self) -> Result<Vec<ChatSummary>> {
        let conn = self.lock_conn()?;
        let sql = CHAT_SUMMARY_SQL.replace("WHERE c.id = ?1", "");
        let mut statement = conn.prepare(&sql)?;
        let rows = statement
            .query_map([], map_chat)?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows)
    }

    pub fn rename_chat(&self, id: &str, title: &str) -> Result<()> {
        if title.trim().is_empty() {
            return Err(CoreError::Invalid("对话标题不能为空".into()));
        }
        self.lock_conn()?.execute(
            "UPDATE chats SET title = ?2, updatedAt = ?3 WHERE id = ?1",
            params![id, title.trim(), now()],
        )?;
        Ok(())
    }

    pub fn delete_chat(&self, id: &str) -> Result<()> {
        self.lock_conn()?
            .execute("DELETE FROM chats WHERE id = ?1", params![id])?;
        Ok(())
    }

    pub fn messages_page(
        &self,
        chat_id: &str,
        before: Option<i32>,
        limit: u32,
    ) -> Result<Vec<Message>> {
        let conn = self.lock_conn()?;
        let mut statement = match before {
            Some(_) => conn.prepare("SELECT * FROM (SELECT * FROM messages WHERE chatId = ?1 AND seq < ?2 ORDER BY seq DESC LIMIT ?3) ORDER BY seq")?,
            None => conn.prepare("SELECT * FROM (SELECT * FROM messages WHERE chatId = ?1 AND ?2 IS NULL ORDER BY seq DESC LIMIT ?3) ORDER BY seq")?,
        };
        let rows = statement
            .query_map(params![chat_id, before, limit], map_message)?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows)
    }

    pub fn messages_from(&self, chat_id: &str, from: i32, limit: u32) -> Result<Vec<Message>> {
        let conn = self.lock_conn()?;
        let mut statement = conn.prepare(
            "SELECT * FROM messages WHERE chatId = ?1 AND seq >= ?2 ORDER BY seq LIMIT ?3",
        )?;
        let rows = statement
            .query_map(params![chat_id, from, limit], map_message)?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows)
    }

    pub fn all_messages(&self, chat_id: &str) -> Result<Vec<Message>> {
        let conn = self.lock_conn()?;
        let mut statement =
            conn.prepare("SELECT * FROM messages WHERE chatId = ?1 ORDER BY seq")?;
        let rows = statement
            .query_map(params![chat_id], map_message)?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows)
    }

    pub fn message(&self, id: i64) -> Result<Option<Message>> {
        self.lock_conn()?
            .query_row(
                "SELECT * FROM messages WHERE id = ?1",
                params![id],
                map_message,
            )
            .optional()
            .map_err(Into::into)
    }

    pub fn append_user(&self, chat_id: &str, content: &str) -> Result<Message> {
        if content.trim().is_empty() {
            return Err(CoreError::Invalid("消息不能为空".into()));
        }
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        let message = insert_message(&tx, chat_id, "user", content.trim())?;
        tx.execute(
            "UPDATE chats SET updatedAt = ?2 WHERE id = ?1",
            params![chat_id, now()],
        )?;
        tx.commit()?;
        Ok(message)
    }

    /// Commit a full response. A replacement keeps the previous current version durable in swipes.
    pub fn commit_assistant(
        &self,
        chat_id: &str,
        content: &str,
        replace: Option<i64>,
    ) -> Result<Message> {
        self.commit_assistant_with_variables(chat_id, content, None, replace)
    }

    /// Commit a response together with the MVU state produced by the turn.
    pub fn commit_assistant_with_variables(
        &self,
        chat_id: &str,
        content: &str,
        variables: Option<&str>,
        replace: Option<i64>,
    ) -> Result<Message> {
        if content.is_empty() {
            return Err(CoreError::Invalid("没有可保存的正文".into()));
        }
        if let Some(text) = variables {
            let _: Value = serde_json::from_str(text)?;
        }
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        let message = if let Some(id) = replace {
            let previous = tx.query_row(
                "SELECT * FROM messages WHERE id = ?1 AND chatId = ?2",
                params![id, chat_id],
                map_message,
            )?;
            let mut versions = swipe_versions(&previous)?;
            versions.push(SwipeVersion {
                content: content.to_owned(),
                variables: variables.map(str::to_owned),
            });
            let swipe_id = versions.len() as i32 - 1;
            let encoded = serde_json::to_string(&versions)?;
            tx.execute("UPDATE messages SET content = ?3, variables = ?6, swipes = ?4, swipeId = ?5 WHERE id = ?1 AND chatId = ?2",
                params![id, chat_id, content, encoded, swipe_id, variables])?;
            tx.query_row(
                "SELECT * FROM messages WHERE id = ?1",
                params![id],
                map_message,
            )?
        } else {
            let seq: i32 = tx.query_row(
                "SELECT COALESCE(MAX(seq),-1) + 1 FROM messages WHERE chatId = ?1",
                params![chat_id],
                |row| row.get(0),
            )?;
            tx.execute(
                "INSERT INTO messages (chatId,seq,role,content,createdAt,variables,swipeId) VALUES (?1,?2,'assistant',?3,?4,?5,0)",
                params![chat_id, seq, content, now(), variables],
            )?;
            tx.query_row(
                "SELECT * FROM messages WHERE rowid = last_insert_rowid()",
                [],
                map_message,
            )?
        };
        tx.execute(
            "UPDATE chats SET updatedAt = ?2 WHERE id = ?1",
            params![chat_id, now()],
        )?;
        tx.commit()?;
        Ok(message)
    }

    pub fn select_swipe(&self, message_id: i64, index: usize) -> Result<Message> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        let message = tx.query_row(
            "SELECT * FROM messages WHERE id = ?1",
            params![message_id],
            map_message,
        )?;
        let versions = swipe_versions(&message)?;
        let selected = versions
            .get(index)
            .ok_or_else(|| CoreError::Invalid("回复版本不存在".into()))?
            .clone();
        tx.execute("UPDATE messages SET content = ?2, variables = ?3, swipes = ?4, swipeId = ?5 WHERE id = ?1",
            params![message_id, selected.content, selected.variables, serde_json::to_string(&versions)?, index as i32])?;
        let updated = tx.query_row(
            "SELECT * FROM messages WHERE id = ?1",
            params![message_id],
            map_message,
        )?;
        tx.commit()?;
        Ok(updated)
    }

    pub fn update_variables(&self, message_id: i64, variables: Option<&str>) -> Result<()> {
        if let Some(text) = variables {
            let _: Value = serde_json::from_str(text)?;
        }
        self.lock_conn()?.execute(
            "UPDATE messages SET variables = ?2 WHERE id = ?1",
            params![message_id, variables],
        )?;
        Ok(())
    }

    pub fn search_messages(&self, chat_id: &str, query: &str, limit: u32) -> Result<Vec<Message>> {
        let conn = self.lock_conn()?;
        let pattern = format!(
            "%{}%",
            query
                .replace('\\', "\\\\")
                .replace('%', "\\%")
                .replace('_', "\\_")
        );
        let mut statement = conn.prepare("SELECT * FROM messages WHERE chatId = ?1 AND content LIKE ?2 ESCAPE '\\' ORDER BY seq DESC LIMIT ?3")?;
        let rows = statement
            .query_map(params![chat_id, pattern, limit], map_message)?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows)
    }

    pub fn fork_chat(&self, source_id: &str, through_seq: Option<i32>) -> Result<ChatSummary> {
        self.fork_chat_with_map(source_id, through_seq)
            .map(|(chat, _)| chat)
    }

    pub fn fork_chat_with_map(
        &self,
        source_id: &str,
        through_seq: Option<i32>,
    ) -> Result<(ChatSummary, Vec<(i64, i64)>)> {
        let id = Uuid::new_v4().to_string();
        let now = now();
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        let (title, card_id, opening_id) = tx.query_row(
            "SELECT title,cardId,openingId FROM chats WHERE id = ?1",
            params![source_id],
            |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                ))
            },
        )?;
        tx.execute("INSERT INTO chats (id,cardId,title,openingId,createdAt,updatedAt) VALUES (?1,?2,?3,?4,?5,?6)",
            params![id, card_id, format!("{title} · 分支"), opening_id, now, now])?;
        let mut id_map = Vec::new();
        {
            let mut statement = tx.prepare("SELECT id,chatId,seq,role,content,createdAt,variables,swipes,swipeId FROM messages WHERE chatId = ?1 AND (?2 IS NULL OR seq <= ?2) ORDER BY seq")?;
            let rows = statement
                .query_map(params![source_id, through_seq], |row| {
                    Ok((
                        row.get::<_, i64>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, i32>(2)?,
                        row.get::<_, String>(3)?,
                        row.get::<_, String>(4)?,
                        row.get::<_, i64>(5)?,
                        row.get::<_, Option<String>>(6)?,
                        row.get::<_, Option<String>>(7)?,
                        row.get::<_, i32>(8)?,
                    ))
                })?
                .collect::<rusqlite::Result<Vec<_>>>()?;
            for (old_id, _, seq, role, content, created, variables, swipes, swipe_id) in rows {
                tx.execute("INSERT INTO messages (chatId,seq,role,content,createdAt,variables,swipes,swipeId) VALUES (?1,?2,?3,?4,?5,?6,?7,?8)",
                    params![id, seq, role, content, created, variables, swipes, swipe_id])?;
                id_map.push((old_id, tx.last_insert_rowid()));
            }
        }
        tx.commit()?;
        drop(conn);
        let chat = self
            .get_chat(&id)?
            .ok_or_else(|| CoreError::Invalid("分支创建失败".into()))?;
        Ok((chat, id_map))
    }

    pub fn export_jsonl(&self, chat_id: &str) -> Result<String> {
        self.export_jsonl_with_state(chat_id, None)
    }

    pub fn export_jsonl_with_state(
        &self,
        chat_id: &str,
        state: Option<&crate::state_bundle::ParinkState>,
    ) -> Result<String> {
        let chat = self
            .get_chat(chat_id)?
            .ok_or_else(|| CoreError::Invalid("对话不存在".into()))?;
        let messages = self.all_messages(chat_id)?;
        let mut metadata = json!({
            "parink": true,
            "chatId": chat.id,
            "title": chat.title,
        });
        if let Some(state) = state {
            if let Some(obj) = metadata.as_object_mut() {
                obj.insert("gorp_state".into(), serde_json::to_value(state)?);
            }
        }
        let mut lines = vec![serde_json::to_string(
            &json!({ "chat_metadata": metadata }),
        )?];
        for message in messages {
            lines.push(serde_json::to_string(&json!({
                "name": if message.role == "user" { "你" } else { "角色" },
                "is_user": message.role == "user",
                "mes": message.content,
                "send_date": message.created_at,
                "gorp_seq": message.seq,
                "gorp_variables": message.variables,
                "swipes": message.swipes,
                "swipe_id": message.swipe_id,
            }))?);
        }
        Ok(lines.join("\n") + "\n")
    }

    pub fn import_jsonl(
        &self,
        card_id: &str,
        default_title: &str,
        content: &str,
    ) -> Result<(ChatSummary, Vec<i64>)> {
        let card = self.read_card(card_id)?;
        let non_empty: Vec<&str> = content
            .lines()
            .map(str::trim)
            .filter(|line| !line.is_empty())
            .collect();
        let meta_title = non_empty
            .first()
            .and_then(|line| serde_json::from_str::<Value>(line).ok())
            .and_then(|value| {
                value
                    .get("chat_metadata")
                    .and_then(|meta| meta.get("title"))
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|title| !title.is_empty())
                    .map(str::to_owned)
            });
        let title = meta_title.unwrap_or_else(|| {
            let trimmed = default_title.trim();
            if trimmed.is_empty() {
                format!("{} · 导入", card.name)
            } else {
                trimmed.to_owned()
            }
        });

        struct ImportedFloor {
            role: String,
            content: String,
            created_at: i64,
            variables: Option<String>,
            swipes: Option<String>,
            swipe_id: i32,
        }

        let now = now();
        let mut seen_user = false;
        let mut parsed: Vec<ImportedFloor> = Vec::new();
        for line in non_empty {
            let Ok(item) = serde_json::from_str::<Value>(line) else {
                continue;
            };
            let Some(mes) = item.get("mes").and_then(Value::as_str) else {
                continue;
            };
            if item.get("is_system").and_then(Value::as_bool) == Some(true) {
                continue;
            }
            let is_user = item
                .get("is_user")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            let raw_swipe_id = item
                .get("swipe_id")
                .and_then(Value::as_i64)
                .unwrap_or(0)
                .max(0) as usize;
            let st_vars = item.get("variables").and_then(Value::as_array);
            let (swipes, swipe_id) = match item.get("swipes") {
                Some(Value::String(raw_swipes)) => {
                    let count = serde_json::from_str::<Vec<SwipeVersion>>(raw_swipes)
                        .map(|versions| versions.len())
                        .unwrap_or(0);
                    if count > 0 {
                        (Some(raw_swipes.clone()), raw_swipe_id.min(count - 1) as i32)
                    } else {
                        (None, 0)
                    }
                }
                Some(Value::Array(arr)) => {
                    let texts: Vec<&str> = arr.iter().filter_map(Value::as_str).collect();
                    if !is_user && texts.len() >= 2 {
                        let versions: Vec<SwipeVersion> = texts
                            .iter()
                            .enumerate()
                            .map(|(index, text)| {
                                let vars = st_vars
                                    .and_then(|list| list.get(index))
                                    .and_then(non_empty_json_object);
                                SwipeVersion {
                                    content: (*text).to_owned(),
                                    variables: vars,
                                }
                            })
                            .collect();
                        let clamped = raw_swipe_id.min(versions.len() - 1) as i32;
                        (Some(serde_json::to_string(&versions)?), clamped)
                    } else {
                        (None, 0)
                    }
                }
                _ => (None, 0),
            };
            let variables = match item.get("gorp_variables") {
                Some(Value::String(raw)) => {
                    serde_json::from_str::<Value>(raw)?;
                    Some(raw.clone())
                }
                Some(value) => non_empty_json_object(value),
                None => st_vars
                    .and_then(|list| list.get(raw_swipe_id).or_else(|| list.first()))
                    .and_then(non_empty_json_object),
            };
            let created_at = item
                .get("send_date")
                .and_then(Value::as_i64)
                .filter(|value| *value > 0)
                .unwrap_or(now);
            let role = if is_user {
                seen_user = true;
                "user"
            } else if parsed.is_empty() && !seen_user {
                "opening"
            } else {
                "assistant"
            };
            parsed.push(ImportedFloor {
                role: role.to_owned(),
                content: mes.to_owned(),
                created_at,
                variables,
                swipes,
                swipe_id,
            });
        }

        if parsed.is_empty() {
            return Err(CoreError::Invalid(
                "JSONL 文件里没有可导入的对话楼层".into(),
            ));
        }

        let id = Uuid::new_v4().to_string();
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        tx.execute(
            "INSERT INTO chats (id,cardId,title,openingId,createdAt,updatedAt) VALUES (?1,?2,?3,'',?4,?5)",
            params![id, card_id, title, now, now],
        )?;
        let mut new_ids = Vec::with_capacity(parsed.len());
        for (seq, floor) in parsed.into_iter().enumerate() {
            tx.execute(
                "INSERT INTO messages (chatId,seq,role,content,createdAt,variables,swipes,swipeId) VALUES (?1,?2,?3,?4,?5,?6,?7,?8)",
                params![
                    id,
                    seq as i32,
                    floor.role,
                    floor.content,
                    floor.created_at,
                    floor.variables,
                    floor.swipes,
                    floor.swipe_id
                ],
            )?;
            new_ids.push(tx.last_insert_rowid());
        }
        tx.commit()?;
        drop(conn);
        let chat = self
            .get_chat(&id)?
            .ok_or_else(|| CoreError::Invalid("导入对话读取失败".into()))?;
        Ok((chat, new_ids))
    }

    pub fn save_profile(&self, profile: &ModelProfile) -> Result<()> {
        self.lock_conn()?.execute(
            "INSERT INTO profiles (id,name,kind,endpoint,model,temperature,maxTokens,updatedAt,serviceId,serviceName,size,style,voice,reasoning,contextSize)
             VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15) ON CONFLICT(id) DO UPDATE SET name=excluded.name,kind=excluded.kind,endpoint=excluded.endpoint,model=excluded.model,temperature=excluded.temperature,maxTokens=excluded.maxTokens,updatedAt=excluded.updatedAt,serviceId=excluded.serviceId,serviceName=excluded.serviceName,size=excluded.size,style=excluded.style,voice=excluded.voice,reasoning=excluded.reasoning,contextSize=excluded.contextSize",
            params![
                profile.id,
                profile.name,
                profile.kind,
                profile.endpoint,
                profile.model,
                profile.temperature,
                profile.max_tokens,
                profile.updated_at,
                if profile.service_id.is_empty() { &profile.id } else { &profile.service_id },
                profile.service_name,
                profile.size,
                profile.style,
                profile.voice,
                profile.reasoning.as_deref().map(str::trim).filter(|value| !value.is_empty()),
                profile.context_size.max(0)
            ],
        )?;
        Ok(())
    }

    /// 删除一个模型；同一个服务下还有别的模型时，服务 Key 保留。
    pub fn delete_profile(&self, id: &str) -> Result<()> {
        self.lock_conn()?
            .execute("DELETE FROM profiles WHERE id = ?1", params![id])?;
        Ok(())
    }

    pub fn profiles(&self) -> Result<Vec<ModelProfile>> {
        let conn = self.lock_conn()?;
        let mut statement = conn.prepare("SELECT id,name,kind,endpoint,model,temperature,maxTokens,updatedAt,serviceId,serviceName,size,style,voice,reasoning,contextSize FROM profiles ORDER BY updatedAt DESC")?;
        let rows = statement
            .query_map([], |row| {
                Ok(ModelProfile {
                    id: row.get(0)?,
                    name: row.get(1)?,
                    kind: row.get(2)?,
                    endpoint: row.get(3)?,
                    model: row.get(4)?,
                    temperature: row.get(5)?,
                    max_tokens: row.get(6)?,
                    updated_at: row.get(7)?,
                    service_id: row.get(8)?,
                    service_name: row.get(9)?,
                    size: row.get(10)?,
                    style: row.get(11)?,
                    voice: row.get(12)?,
                    reasoning: row.get(13)?,
                    context_size: row.get(14)?,
                })
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows)
    }

    pub fn profile(&self, id: &str) -> Result<Option<ModelProfile>> {
        self.lock_conn()?.query_row("SELECT id,name,kind,endpoint,model,temperature,maxTokens,updatedAt,serviceId,serviceName,size,style,voice,reasoning,contextSize FROM profiles WHERE id = ?1",
            params![id], |row| Ok(ModelProfile {
                id: row.get(0)?, name: row.get(1)?, kind: row.get(2)?, endpoint: row.get(3)?, model: row.get(4)?,
                temperature: row.get(5)?, max_tokens: row.get(6)?, updated_at: row.get(7)?,
                service_id: row.get(8)?, service_name: row.get(9)?, size: row.get(10)?, style: row.get(11)?, voice: row.get(12)?,
                reasoning: row.get(13)?, context_size: row.get(14)?,
            })).optional().map_err(Into::into)
    }

    /// 同一服务下的模型共用地址与服务名；编辑任意一个模型时把连接信息同步到整组。
    pub fn update_service(&self, service_id: &str, name: &str, endpoint: &str) -> Result<()> {
        if service_id.trim().is_empty() {
            return Ok(());
        }
        self.lock_conn()?.execute(
            "UPDATE profiles SET serviceName = ?2, endpoint = ?3 WHERE serviceId = ?1",
            params![service_id, name, endpoint],
        )?;
        Ok(())
    }

    // ── 卡级设置（契约第 2 节，W2 生成编排直接调用） ──────────────────────

    /// 读取一张卡的生成期设置；卡不存在报 `Invalid`，卡存在但未写过设置时返回默认值。
    pub fn card_settings(&self, card_id: &str) -> Result<crate::CardSettings> {
        crate::cardsetup::load(&self.root, card_id)
    }

    /// 写入卡级设置，回读卡文件并刷新 `cards` 摘要的 `updatedAt`，返回最新摘要。
    pub fn save_card_settings(
        &self,
        card_id: &str,
        settings: &crate::CardSettings,
    ) -> Result<CardSummary> {
        crate::cardsetup::save(&self.root, card_id, settings)?;
        let path = self.root.join("cards").join(card_id).join("card.json");
        let bytes = fs::read(&path)?;
        let card = parse_card(serde_json::from_slice(&bytes)?)?;
        let digest = crate::sha256_hex(&bytes);
        let conn = self.lock_conn()?;
        let previous = conn
            .query_row(
                "SELECT sourceSha256, hasCover, importedAt FROM cards WHERE id = ?1",
                params![card_id],
                |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, i64>(1)?,
                        row.get::<_, i64>(2)?,
                    ))
                },
            )
            .optional()?
            .ok_or_else(|| CoreError::Invalid("角色卡不存在".into()))?;
        let now = now();
        conn.execute(
            "UPDATE cards SET name = ?2, creator = ?3, tags = ?4, cardSha256 = ?5, updatedAt = ?6 WHERE id = ?1",
            params![
                card_id,
                card.name,
                card.creator,
                serde_json::to_string(&card.tags)?,
                digest,
                now
            ],
        )?;
        Ok(CardSummary {
            id: card_id.to_owned(),
            name: card.name,
            creator: card.creator,
            tags: card.tags,
            has_cover: previous.1 != 0,
            source_sha256: previous.0,
            card_sha256: digest,
            imported_at: previous.2,
            updated_at: now,
        })
    }

    // ── 用量落库（契约第 2 节） ──────────────────────────────────────────

    /// 记录一个阶段（plan/write/review/update/image）的调用用量。
    pub fn record_usage(&self, record: &UsageRecord) -> Result<()> {
        self.lock_conn()?.execute(
            "INSERT INTO usage_log (at, chatId, stage, model, inputTokens, cachedTokens, outputTokens, millis, firstTokenMillis, toolCalls)
             VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10)",
            params![
                record.at,
                record.chat_id,
                record.stage,
                record.model,
                record.input_tokens as i64,
                record.cached_tokens as i64,
                record.output_tokens as i64,
                record.millis as i64,
                record.first_token_millis as i64,
                record.tool_calls as i64,
            ],
        )?;
        Ok(())
    }

    /// 按 `at` 倒序取最近 `limit` 条；`chat_id` 为 `None` 时统计全库，totals 用
    /// `UsageTotals::add` 聚合。
    pub fn usage_summary(&self, chat_id: Option<&str>, limit: u32) -> Result<UsageSummary> {
        let limit = limit.max(1);
        let conn = self.lock_conn()?;
        let mut statement = match chat_id {
            Some(_) => conn.prepare(
                "SELECT at, chatId, stage, model, inputTokens, cachedTokens, outputTokens, millis, firstTokenMillis, toolCalls
                 FROM usage_log WHERE chatId = ?1 ORDER BY at DESC LIMIT ?2",
            )?,
            None => conn.prepare(
                "SELECT at, chatId, stage, model, inputTokens, cachedTokens, outputTokens, millis, firstTokenMillis, toolCalls
                 FROM usage_log ORDER BY at DESC LIMIT ?1",
            )?,
        };
        let rows = match chat_id {
            Some(chat_id) => statement.query_map(params![chat_id, limit], map_usage_record)?,
            None => statement.query_map(params![limit], map_usage_record)?,
        }
        .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(UsageSummary::from_rounds(rows))
    }

    // ── 恢复回滚支撑（事务安全，见 backup.rs） ───────────────────────────

    /// 序列化并发恢复操作，避免两个恢复流程交错写盘。
    pub fn lock_restore(&self) -> std::sync::MutexGuard<'_, ()> {
        self.restore_lock
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// 在持有 `self.conn` 互斥锁期间关闭数据库句柄、执行文件操作并在释放锁前重开连接，
    /// 确保并发请求永远不会看到未初始化的 `:memory:` 连接。
    fn with_closed_connection<T>(&self, action: impl FnOnce() -> Result<T>) -> Result<T> {
        let mut guard = self
            .conn
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let old = std::mem::replace(&mut *guard, Connection::open_in_memory()?);
        drop(old);
        let result = action();
        match open_connection(&self.root) {
            Ok(conn) => {
                *guard = conn;
                result
            }
            Err(reopen_error) => Err(result.err().unwrap_or(reopen_error)),
        }
    }

    /// 在根路径重新打开（必要时新建）数据库并补齐 schema / 列迁移。
    pub fn reopen_connection(&self) -> Result<()> {
        let mut guard = self
            .conn
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let conn = open_connection(&self.root)?;
        *guard = conn;
        Ok(())
    }

    /// 恢复前把现有 `cards/` 目录与 `gorp.db`（含 `-wal`/`-shm`/`-journal`）
    /// 整体挪到 `rollback/` 目录。句柄先关闭并在返回前重开新库；失败时
    /// 调用 [`restore_from_rollback`] 把原件挪回。
    pub fn move_live_to_rollback(&self, rollback: &Path) -> Result<()> {
        self.with_closed_connection(|| {
            let cards = self.root.join("cards");
            let saved_cards = rollback.join("cards");
            if cards.exists() {
                fs::rename(&cards, &saved_cards)?;
            }
            let saved_db = rollback.join("databases");
            fs::create_dir_all(&saved_db)?;
            for suffix in ["", "-wal", "-shm", "-journal"] {
                let db = self.root.join(format!("gorp.db{suffix}"));
                if db.exists() {
                    fs::rename(&db, saved_db.join(format!("gorp.db{suffix}")))?;
                }
            }
            Ok(())
        })
    }

    /// 补偿：清掉装了一半的新数据，把 rollback 里的 cards 目录与库文件原样挪回，
    /// 并重开连接。仅在 rollback 中确实存在 `gorp.db` 时才替换现网库，避免误删。
    pub fn restore_from_rollback(&self, rollback: &Path) -> Result<()> {
        self.with_closed_connection(|| {
            let saved_cards = rollback.join("cards");
            if saved_cards.exists() {
                let cards = self.root.join("cards");
                if cards.exists() {
                    fs::remove_dir_all(&cards)?;
                }
                fs::rename(&saved_cards, &cards)?;
            }
            let saved_db = rollback.join("databases");
            if saved_db.join("gorp.db").is_file() {
                for suffix in ["", "-wal", "-shm", "-journal"] {
                    let db = self.root.join(format!("gorp.db{suffix}"));
                    if db.exists() {
                        fs::remove_file(&db)?;
                    }
                }
                for entry in fs::read_dir(&saved_db)? {
                    let entry = entry?;
                    fs::rename(entry.path(), self.root.join(entry.file_name()))?;
                }
            }
            Ok(())
        })
    }

    /// 恢复前备份现网库文件与本次涉及写入的目录到 `rollback/`，不清空原件。
    pub fn copy_live_to_rollback(&self, rollback: &Path, dirs: &[&str]) -> Result<()> {
        self.with_closed_connection(|| {
            let saved_db = rollback.join("databases");
            fs::create_dir_all(&saved_db)?;
            for suffix in ["", "-wal", "-shm", "-journal"] {
                let db = self.root.join(format!("gorp.db{suffix}"));
                if db.exists() {
                    fs::copy(&db, saved_db.join(format!("gorp.db{suffix}")))?;
                }
            }
            for dir_name in dirs {
                let live_dir = self.root.join(dir_name);
                if live_dir.is_dir() {
                    copy_dir_recursive(&live_dir, &rollback.join(dir_name))?;
                }
            }
            Ok(())
        })
    }

    /// 恢复失败补偿：仅还原数据库与本次曾涉及写入的目录，不碰未选目录。
    pub fn restore_selective_from_rollback(&self, rollback: &Path, dirs: &[&str]) -> Result<()> {
        self.with_closed_connection(|| {
            let saved_db = rollback.join("databases");
            if saved_db.join("gorp.db").is_file() {
                for suffix in ["", "-wal", "-shm", "-journal"] {
                    let db = self.root.join(format!("gorp.db{suffix}"));
                    if db.exists() {
                        fs::remove_file(&db)?;
                    }
                }
                for entry in fs::read_dir(&saved_db)? {
                    let entry = entry?;
                    fs::rename(entry.path(), self.root.join(entry.file_name()))?;
                }
            }
            for dir_name in dirs {
                let live_dir = self.root.join(dir_name);
                if live_dir.exists() {
                    fs::remove_dir_all(&live_dir)?;
                }
                let saved_dir = rollback.join(dir_name);
                if saved_dir.exists() {
                    fs::rename(&saved_dir, &live_dir)?;
                }
            }
            Ok(())
        })
    }
}

fn snapshot_array(snapshot: &Value, key: &str) -> Vec<Value> {
    snapshot
        .get(key)
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default()
}

fn upsert_snapshot_card(tx: &Transaction<'_>, cards_root: &Path, value: &Value) -> Result<()> {
    let id = value
        .get("summary")
        .and_then(|summary| summary.get("id"))
        .and_then(Value::as_str)
        .ok_or_else(|| CoreError::Invalid("角色卡备份缺 id".into()))?;
    if !safe_id(id) {
        return Err(CoreError::Invalid("备份里的角色卡 id 不安全".into()));
    }
    let summary = value.get("summary").cloned().unwrap_or_default();
    let raw = value.get("raw").cloned().unwrap_or(Value::Null);
    let dir = cards_root.join(id);
    fs::create_dir_all(&dir)?;
    write_atomic(&dir.join("card.json"), &serde_json::to_vec_pretty(&raw)?)?;
    if let Some(cover) = value.get("cover").and_then(Value::as_str) {
        if let Ok(bytes) = BASE64.decode(cover) {
            write_atomic(&dir.join("cover.png"), &bytes)?;
        }
    }
    tx.execute(
        "INSERT INTO cards (id,name,creator,tags,hasCover,sourceSha256,cardSha256,importedAt,updatedAt)
         VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9)
         ON CONFLICT(id) DO UPDATE SET
             name = excluded.name,
             creator = excluded.creator,
             tags = excluded.tags,
             hasCover = excluded.hasCover,
             sourceSha256 = excluded.sourceSha256,
             cardSha256 = excluded.cardSha256,
             importedAt = excluded.importedAt,
             updatedAt = excluded.updatedAt",
        params![
            id,
            summary.get("name").and_then(Value::as_str).unwrap_or_default(),
            summary.get("creator").and_then(Value::as_str).unwrap_or_default(),
            summary
                .get("tags")
                .map(|value| value.to_string())
                .unwrap_or_else(|| "[]".into()),
            value.get("cover").and_then(Value::as_str).is_some() as i64,
            summary
                .get("sourceSha256")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            summary
                .get("cardSha256")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            summary.get("importedAt").and_then(Value::as_i64).unwrap_or_else(now),
            summary.get("updatedAt").and_then(Value::as_i64).unwrap_or_else(now),
        ],
    )?;
    Ok(())
}

fn upsert_snapshot_chat(tx: &Transaction<'_>, value: &Value) -> Result<String> {
    let id = value.get("id").and_then(Value::as_str).unwrap_or_default();
    let card_id = value
        .get("cardId")
        .and_then(Value::as_str)
        .unwrap_or_default();
    if !safe_id(id) || !safe_id(card_id) {
        return Err(CoreError::Invalid("备份里的对话 id 不安全".into()));
    }
    tx.execute(
        "INSERT INTO chats (id,cardId,title,openingId,createdAt,updatedAt) VALUES (?1,?2,?3,?4,?5,?6)
         ON CONFLICT(id) DO UPDATE SET
             cardId = excluded.cardId,
             title = excluded.title,
             openingId = excluded.openingId,
             createdAt = excluded.createdAt,
             updatedAt = excluded.updatedAt",
        params![
            id,
            card_id,
            value.get("title").and_then(Value::as_str).unwrap_or_default(),
            value
                .get("openingId")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            value.get("createdAt").and_then(Value::as_i64).unwrap_or_else(now),
            value.get("updatedAt").and_then(Value::as_i64).unwrap_or_else(now),
        ],
    )?;
    Ok(id.to_owned())
}

fn insert_snapshot_message(tx: &Transaction<'_>, value: &Value) -> Result<()> {
    let chat_id = value
        .get("chatId")
        .and_then(Value::as_str)
        .unwrap_or_default();
    if !safe_id(chat_id) {
        return Err(CoreError::Invalid("备份里的消息对话 id 不安全".into()));
    }
    tx.execute(
        "INSERT INTO messages (chatId,seq,role,content,createdAt,variables,swipes,swipeId)
         VALUES (?1,?2,?3,?4,?5,?6,?7,?8)",
        params![
            chat_id,
            value.get("seq").and_then(Value::as_i64).unwrap_or(0) as i32,
            value
                .get("role")
                .and_then(Value::as_str)
                .unwrap_or("assistant"),
            value
                .get("content")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            value
                .get("createdAt")
                .and_then(Value::as_i64)
                .unwrap_or_else(now),
            value.get("variables").and_then(Value::as_str),
            value.get("swipes").and_then(Value::as_str),
            value.get("swipeId").and_then(Value::as_i64).unwrap_or(0) as i32,
        ],
    )?;
    Ok(())
}

fn upsert_snapshot_document(tx: &Transaction<'_>, value: &Value) -> Result<()> {
    tx.execute(
        "INSERT INTO documents (kind,id,name,data,createdAt,updatedAt) VALUES (?1,?2,?3,?4,?5,?6)
         ON CONFLICT(kind,id) DO UPDATE SET
             name = excluded.name,
             data = excluded.data,
             createdAt = excluded.createdAt,
             updatedAt = excluded.updatedAt",
        params![
            value
                .get("kind")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            value.get("id").and_then(Value::as_str).unwrap_or_default(),
            value
                .get("name")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            value
                .get("data")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            value
                .get("createdAt")
                .and_then(Value::as_i64)
                .unwrap_or_else(now),
            value
                .get("updatedAt")
                .and_then(Value::as_i64)
                .unwrap_or_else(now),
        ],
    )?;
    Ok(())
}

fn upsert_snapshot_setting(tx: &Transaction<'_>, value: &Value) -> Result<()> {
    tx.execute(
        "INSERT INTO settings (key,value,updatedAt) VALUES (?1,?2,?3)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value, updatedAt = excluded.updatedAt",
        params![
            value.get("key").and_then(Value::as_str).unwrap_or_default(),
            value
                .get("value")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            now(),
        ],
    )?;
    Ok(())
}

fn upsert_snapshot_profile(tx: &Transaction<'_>, value: &Value) -> Result<()> {
    let id = value.get("id").and_then(Value::as_str).unwrap_or_default();
    tx.execute(
        "INSERT INTO profiles (id,name,kind,endpoint,model,temperature,maxTokens,updatedAt,serviceId,serviceName,size,style,voice,reasoning,contextSize)
         VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15)
         ON CONFLICT(id) DO UPDATE SET
             name = excluded.name,
             kind = excluded.kind,
             endpoint = excluded.endpoint,
             model = excluded.model,
             temperature = excluded.temperature,
             maxTokens = excluded.maxTokens,
             updatedAt = excluded.updatedAt,
             serviceId = excluded.serviceId,
             serviceName = excluded.serviceName,
             size = excluded.size,
             style = excluded.style,
             voice = excluded.voice,
             reasoning = excluded.reasoning,
             contextSize = excluded.contextSize",
        params![
            id,
            value.get("name").and_then(Value::as_str).unwrap_or_default(),
            value.get("kind").and_then(Value::as_str).unwrap_or("openai"),
            value
                .get("endpoint")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            value.get("model").and_then(Value::as_str).unwrap_or_default(),
            value
                .get("temperature")
                .and_then(Value::as_f64)
                .unwrap_or(0.8),
            value
                .get("maxTokens")
                .and_then(Value::as_i64)
                .unwrap_or(8192),
            value.get("updatedAt").and_then(Value::as_i64).unwrap_or_else(now),
            value
                .get("serviceId")
                .and_then(Value::as_str)
                .filter(|value| !value.is_empty())
                .unwrap_or(id),
            value
                .get("serviceName")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            value
                .get("size")
                .and_then(Value::as_str)
                .unwrap_or("1024x1024"),
            value.get("style").and_then(Value::as_str).unwrap_or_default(),
            value.get("voice").and_then(Value::as_str).unwrap_or_default(),
            value.get("reasoning").and_then(Value::as_str),
            value
                .get("contextSize")
                .and_then(Value::as_i64)
                .unwrap_or(0)
                .max(0),
        ],
    )?;
    Ok(())
}

fn copy_dir_recursive(source: &Path, destination: &Path) -> Result<()> {
    fs::create_dir_all(destination)?;
    for entry in fs::read_dir(source)? {
        let entry = entry?;
        let path = entry.path();
        let target = destination.join(entry.file_name());
        if path.is_dir() {
            copy_dir_recursive(&path, &target)?;
        } else if path.is_file() {
            fs::copy(&path, &target)?;
        }
    }
    Ok(())
}

fn open_connection(root: &Path) -> Result<Connection> {
    let conn = Connection::open(root.join("gorp.db"))?;
    conn.busy_timeout(std::time::Duration::from_secs(5))?;
    conn.pragma_update(None, "foreign_keys", "ON")?;
    conn.pragma_update(None, "journal_mode", "WAL")?;
    conn.execute_batch(SCHEMA)?;
    ensure_column(&conn, "messages", "swipes", "TEXT")?;
    ensure_column(&conn, "messages", "swipeId", "INTEGER NOT NULL DEFAULT 0")?;
    ensure_column(&conn, "profiles", "serviceId", "TEXT NOT NULL DEFAULT ''")?;
    ensure_column(&conn, "profiles", "serviceName", "TEXT NOT NULL DEFAULT ''")?;
    ensure_column(
        &conn,
        "profiles",
        "size",
        "TEXT NOT NULL DEFAULT '1024x1024'",
    )?;
    ensure_column(&conn, "profiles", "style", "TEXT NOT NULL DEFAULT ''")?;
    ensure_column(&conn, "profiles", "voice", "TEXT NOT NULL DEFAULT ''")?;
    ensure_column(&conn, "profiles", "reasoning", "TEXT")?;
    ensure_column(
        &conn,
        "profiles",
        "contextSize",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    conn.execute(
        "UPDATE profiles SET serviceId = id WHERE serviceId = ''",
        [],
    )?;
    conn.execute(
        "UPDATE profiles SET serviceName = name WHERE serviceName = ''",
        [],
    )?;
    conn.pragma_update(None, "user_version", 2)?;
    Ok(conn)
}

fn map_usage_record(row: &Row<'_>) -> rusqlite::Result<UsageRecord> {
    Ok(UsageRecord {
        at: row.get("at")?,
        chat_id: row.get("chatId")?,
        stage: row.get("stage")?,
        model: row.get("model")?,
        input_tokens: row.get::<_, i64>("inputTokens")? as u64,
        cached_tokens: row.get::<_, i64>("cachedTokens")? as u64,
        output_tokens: row.get::<_, i64>("outputTokens")? as u64,
        millis: row.get::<_, i64>("millis")? as u64,
        first_token_millis: row.get::<_, i64>("firstTokenMillis")? as u64,
        tool_calls: row.get::<_, i64>("toolCalls")? as u64,
        cost_usd: None,
    })
}

fn ensure_column(conn: &Connection, table: &str, column: &str, definition: &str) -> Result<()> {
    let mut statement = conn.prepare(&format!("PRAGMA table_info({table})"))?;
    let columns = statement
        .query_map([], |row| row.get::<_, String>(1))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    if !columns.iter().any(|name| name == column) {
        conn.execute(
            &format!("ALTER TABLE {table} ADD COLUMN {column} {definition}"),
            [],
        )?;
    }
    Ok(())
}

/// Android stores tags as a comma-separated string; desktop stores a JSON array.
/// Accept both so an Android ZIP can be inspected without rewriting it first.
fn parse_tags(value: &str) -> Vec<String> {
    serde_json::from_str::<Vec<String>>(value).unwrap_or_else(|_| {
        value
            .split(',')
            .map(str::trim)
            .filter(|tag| !tag.is_empty())
            .map(str::to_owned)
            .collect()
    })
}

fn insert_message(tx: &Connection, chat_id: &str, role: &str, content: &str) -> Result<Message> {
    let seq: i32 = tx.query_row(
        "SELECT COALESCE(MAX(seq),-1) + 1 FROM messages WHERE chatId = ?1",
        params![chat_id],
        |row| row.get(0),
    )?;
    tx.execute(
        "INSERT INTO messages (chatId,seq,role,content,createdAt,swipeId) VALUES (?1,?2,?3,?4,?5,0)",
        params![chat_id, seq, role, content, now()],
    )?;
    Ok(tx.query_row(
        "SELECT * FROM messages WHERE rowid = last_insert_rowid()",
        [],
        map_message,
    )?)
}

fn swipe_versions(message: &Message) -> Result<Vec<SwipeVersion>> {
    let current = SwipeVersion {
        content: message.content.clone(),
        variables: message.variables.clone(),
    };
    let stored: Vec<SwipeVersion> = message
        .swipes
        .as_deref()
        .map(serde_json::from_str)
        .transpose()?
        .unwrap_or_default();
    if stored.is_empty() {
        return Ok(vec![current]);
    }
    let index = (message.swipe_id.max(0) as usize).min(stored.len() - 1);
    Ok(stored
        .into_iter()
        .enumerate()
        .map(|(position, version)| {
            if position == index {
                current.clone()
            } else {
                version
            }
        })
        .collect())
}

fn map_message(row: &Row<'_>) -> rusqlite::Result<Message> {
    Ok(Message {
        id: row.get("id")?,
        chat_id: row.get("chatId")?,
        seq: row.get("seq")?,
        role: row.get("role")?,
        content: row.get("content")?,
        created_at: row.get("createdAt")?,
        variables: row.get("variables")?,
        swipes: row.get("swipes")?,
        swipe_id: row.get("swipeId")?,
    })
}

fn map_chat(row: &Row<'_>) -> rusqlite::Result<ChatSummary> {
    Ok(ChatSummary {
        id: row.get("id")?,
        card_id: row.get("cardId")?,
        title: row.get("title")?,
        opening_id: row.get("openingId")?,
        created_at: row.get("createdAt")?,
        updated_at: row.get("updatedAt")?,
        preview: row.get("preview")?,
        floors: row.get("floors")?,
    })
}

fn render_macros(text: &str, character: &str, user: &str) -> String {
    text.replace("{{char}}", character)
        .replace("{{user}}", user)
        .replace("<USER>", user)
}

fn safe_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 80
        && id.chars().all(|character| {
            character.is_ascii_alphanumeric() || character == '-' || character == '_'
        })
}

fn write_atomic(path: &Path, bytes: &[u8]) -> Result<()> {
    let temporary = path.with_extension("tmp");
    fs::write(&temporary, bytes)?;
    fs::rename(&temporary, path)?;
    Ok(())
}

const CHAT_SUMMARY_SQL: &str = "SELECT c.*, (SELECT content FROM messages m WHERE m.chatId = c.id ORDER BY seq DESC LIMIT 1) preview, (SELECT COUNT(*) FROM messages m WHERE m.chatId = c.id) floors FROM chats c WHERE c.id = ?1 ORDER BY c.updatedAt DESC";

fn non_empty_json_object(value: &Value) -> Option<String> {
    match value {
        Value::Object(map) if !map.is_empty() => serde_json::to_string(value).ok(),
        _ => None,
    }
}

const SCHEMA: &str = r#"
CREATE TABLE IF NOT EXISTS cards (
    id TEXT PRIMARY KEY, name TEXT NOT NULL, creator TEXT NOT NULL, tags TEXT NOT NULL,
    hasCover INTEGER NOT NULL, sourceSha256 TEXT NOT NULL, cardSha256 TEXT NOT NULL,
    importedAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS cards_sourceSha256 ON cards(sourceSha256);
CREATE TABLE IF NOT EXISTS chats (
    id TEXT PRIMARY KEY, cardId TEXT NOT NULL REFERENCES cards(id) ON DELETE CASCADE,
    title TEXT NOT NULL, openingId TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS chats_cardId ON chats(cardId);
CREATE TABLE IF NOT EXISTS messages (
    id INTEGER PRIMARY KEY AUTOINCREMENT, chatId TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
    seq INTEGER NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, createdAt INTEGER NOT NULL,
    variables TEXT, swipes TEXT, swipeId INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS messages_chatId_seq ON messages(chatId,seq);
CREATE TABLE IF NOT EXISTS profiles (
    id TEXT PRIMARY KEY, name TEXT NOT NULL, kind TEXT NOT NULL, endpoint TEXT NOT NULL,
    model TEXT NOT NULL, temperature REAL NOT NULL, maxTokens INTEGER NOT NULL, updatedAt INTEGER NOT NULL,
    serviceId TEXT NOT NULL DEFAULT '', serviceName TEXT NOT NULL DEFAULT '',
    size TEXT NOT NULL DEFAULT '1024x1024', style TEXT NOT NULL DEFAULT '', voice TEXT NOT NULL DEFAULT '',
    reasoning TEXT, contextSize INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS documents (
    kind TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, data TEXT NOT NULL,
    createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(kind,id)
);
CREATE TABLE IF NOT EXISTS settings (
    key TEXT PRIMARY KEY, value TEXT NOT NULL, updatedAt INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS usage_log (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    at INTEGER NOT NULL,
    chatId TEXT NOT NULL DEFAULT '',
    stage TEXT,
    model TEXT,
    inputTokens INTEGER DEFAULT 0,
    cachedTokens INTEGER DEFAULT 0,
    outputTokens INTEGER DEFAULT 0,
    millis INTEGER DEFAULT 0,
    firstTokenMillis INTEGER DEFAULT 0,
    toolCalls INTEGER DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_usage_chat ON usage_log(chatId, at);
CREATE TABLE IF NOT EXISTS runtime_logs (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    traceId TEXT NOT NULL,
    parentId INTEGER,
    category TEXT NOT NULL,
    level TEXT NOT NULL,
    action TEXT NOT NULL,
    status TEXT NOT NULL,
    summary TEXT NOT NULL,
    chatId TEXT,
    cardId TEXT,
    messageId INTEGER,
    model TEXT,
    durationMs INTEGER NOT NULL DEFAULT 0,
    ttftMs INTEGER,
    tokensIn INTEGER,
    tokensOut INTEGER,
    httpStatus INTEGER,
    inputText TEXT,
    outputText TEXT,
    errorCode TEXT,
    errorMessage TEXT,
    errorAnalysis TEXT,
    metaJson TEXT,
    createdAt INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_runtime_logs_created ON runtime_logs(createdAt DESC);
CREATE INDEX IF NOT EXISTS idx_runtime_logs_trace ON runtime_logs(traceId);
CREATE INDEX IF NOT EXISTS idx_runtime_logs_cat_lvl ON runtime_logs(category, level);
"#;

#[cfg(test)]
mod tests {
    use super::Store;
    use crate::model::ModelProfile;
    use crate::preset::parse_image_preset;
    use crate::sheets::Sheet;
    use crate::usage::UsageRecord;
    use serde_json::json;

    fn fixture() -> (tempfile::TempDir, Store, String) {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        let card = store
            .import_card(
                json!({"spec":"chara_card_v2","data":{"name":"测试","first_mes":"你好，{{user}}"}}),
            )
            .unwrap();
        (directory, store, card.id)
    }

    #[test]
    fn regeneration_retains_old_and_new_versions() {
        let (_directory, store, card_id) = fixture();
        let chat = store.create_chat(&card_id, None).unwrap();
        store.append_user(&chat.id, "继续").unwrap();
        let old = store.commit_assistant(&chat.id, "旧回复", None).unwrap();
        let new = store
            .commit_assistant(&chat.id, "新回复", Some(old.id))
            .unwrap();
        assert_eq!(new.swipe_id, 1);
        let selected = store.select_swipe(new.id, 0).unwrap();
        assert_eq!(selected.content, "旧回复");
        let selected = store.select_swipe(new.id, 1).unwrap();
        assert_eq!(selected.content, "新回复");
    }

    #[test]
    fn display_page_does_not_change_full_history() {
        let (_directory, store, card_id) = fixture();
        let chat = store.create_chat(&card_id, None).unwrap();
        for index in 0..8 {
            store
                .append_user(&chat.id, &format!("第 {index} 楼"))
                .unwrap();
        }
        assert_eq!(store.messages_page(&chat.id, None, 2).unwrap().len(), 2);
        assert_eq!(store.all_messages(&chat.id).unwrap().len(), 9);
    }

    #[test]
    fn history_page_starts_at_requested_floor_and_excludes_other_chats() {
        let (_directory, store, card_id) = fixture();
        let chat = store.create_chat(&card_id, None).unwrap();
        let other = store.create_chat(&card_id, None).unwrap();
        for index in 1..=6 {
            store
                .append_user(&chat.id, &format!("floor {index}"))
                .unwrap();
            store.append_user(&other.id, "other chat").unwrap();
        }
        let page = store.messages_from(&chat.id, 3, 2).unwrap();
        assert_eq!(
            page.iter()
                .map(|message| (message.seq, message.content.as_str()))
                .collect::<Vec<_>>(),
            vec![(3, "floor 3"), (4, "floor 4")],
        );
        assert!(store.messages_from(&chat.id, 7, 2).unwrap().is_empty());
    }

    #[test]
    fn opens_android_v1_and_applies_swipe_migration() {
        let directory = tempfile::tempdir().unwrap();
        let connection = rusqlite::Connection::open(directory.path().join("gorp.db")).unwrap();
        connection.execute_batch(r#"
            CREATE TABLE cards (id TEXT PRIMARY KEY, name TEXT NOT NULL, creator TEXT NOT NULL, tags TEXT NOT NULL,
                hasCover INTEGER NOT NULL, sourceSha256 TEXT NOT NULL, cardSha256 TEXT NOT NULL,
                importedAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL);
            CREATE TABLE chats (id TEXT PRIMARY KEY, cardId TEXT NOT NULL, title TEXT NOT NULL,
                openingId TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL);
            CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, chatId TEXT NOT NULL,
                seq INTEGER NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL,
                createdAt INTEGER NOT NULL, variables TEXT);
            PRAGMA user_version = 1;
        "#).unwrap();
        drop(connection);
        let store = Store::open(directory.path()).unwrap();
        let connection = store.conn.lock().unwrap();
        let mut statement = connection.prepare("PRAGMA table_info(messages)").unwrap();
        let columns = statement
            .query_map([], |row| row.get::<_, String>(1))
            .unwrap()
            .collect::<rusqlite::Result<Vec<_>>>()
            .unwrap();
        assert!(columns.contains(&"swipes".to_owned()));
        assert!(columns.contains(&"swipeId".to_owned()));
        let version: i32 = connection
            .pragma_query_value(None, "user_version", |row| row.get(0))
            .unwrap();
        assert_eq!(version, 2);
    }

    #[test]
    fn inserts_into_android_room_messages_without_swipe_default() {
        let directory = tempfile::tempdir().unwrap();
        let connection = rusqlite::Connection::open(directory.path().join("gorp.db")).unwrap();
        connection
            .execute_batch(
                r#"
            CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, chatId TEXT NOT NULL,
                seq INTEGER NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL,
                createdAt INTEGER NOT NULL, variables TEXT, swipes TEXT,
                swipeId INTEGER NOT NULL);
        "#,
            )
            .unwrap();
        drop(connection);
        let store = Store::open(directory.path()).unwrap();
        let card = store
            .import_card(json!({"spec":"chara_card_v2","data":{"name":"测试","first_mes":"你好"}}))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "继续").unwrap();
        let reply = store.commit_assistant(&chat.id, "回复", None).unwrap();
        assert_eq!(reply.swipe_id, 0);
        assert_eq!(store.all_messages(&chat.id).unwrap().len(), 3);
    }

    #[test]
    fn deletes_a_profile_without_touching_the_service() {
        let (_directory, store, _card_id) = fixture();
        let profile = ModelProfile {
            id: "model-a".into(),
            name: "正文".into(),
            kind: "openai".into(),
            endpoint: "https://example.com/v1".into(),
            model: "demo".into(),
            temperature: 0.7,
            max_tokens: 2048,
            updated_at: 0,
            service_id: "service-a".into(),
            service_name: "示例服务".into(),
            size: "1024x1024".into(),
            style: String::new(),
            voice: String::new(),
            ..Default::default()
        };
        store.save_profile(&profile).unwrap();
        assert_eq!(store.profiles().unwrap().len(), 1);
        store.delete_profile("model-a").unwrap();
        assert!(store.profiles().unwrap().is_empty());
    }

    #[test]
    fn usage_summary_filters_chat_and_aggregates_totals() {
        let (_directory, store, _card_id) = fixture();
        store
            .record_usage(&UsageRecord {
                at: 1000,
                chat_id: "chat-a".into(),
                stage: "write".into(),
                model: "model-x".into(),
                input_tokens: 100,
                cached_tokens: 20,
                output_tokens: 50,
                millis: 1000,
                first_token_millis: 200,
                tool_calls: 1,
                cost_usd: None,
            })
            .unwrap();
        store
            .record_usage(&UsageRecord {
                at: 2000,
                chat_id: "chat-a".into(),
                stage: "review".into(),
                model: "model-x".into(),
                input_tokens: 80,
                output_tokens: 30,
                millis: 400,
                ..Default::default()
            })
            .unwrap();
        store
            .record_usage(&UsageRecord {
                at: 3000,
                chat_id: "chat-b".into(),
                stage: "write".into(),
                input_tokens: 500,
                ..Default::default()
            })
            .unwrap();

        let all = store.usage_summary(None, 10).unwrap();
        assert_eq!(all.totals.calls, 3);
        assert_eq!(all.totals.input_tokens, 680);
        assert_eq!(all.totals.cached_tokens, 20);
        assert_eq!(all.rounds.len(), 3);
        // 按 at 倒序
        assert_eq!(all.rounds[0].at, 3000);
        assert_eq!(all.rounds[2].at, 1000);

        let filtered = store.usage_summary(Some("chat-a"), 10).unwrap();
        assert_eq!(filtered.totals.calls, 2);
        assert_eq!(filtered.totals.input_tokens, 180);
        assert_eq!(filtered.totals.output_tokens, 80);
        assert_eq!(filtered.totals.tool_calls, 1);
        assert!(filtered
            .rounds
            .iter()
            .all(|record| record.chat_id == "chat-a"));

        let limited = store.usage_summary(None, 1).unwrap();
        assert_eq!(limited.rounds.len(), 1);
        assert_eq!(limited.rounds[0].at, 3000);
    }

    #[test]
    fn card_settings_round_trip_refreshes_summary() {
        let (_directory, store, card_id) = fixture();
        let settings = store.card_settings(&card_id).unwrap();
        assert_eq!(settings.window(), crate::cardsetup::DEFAULT_WINDOW);

        let mut updated = settings;
        updated.window = Some(12);
        updated.person = Some("third".into());
        let summary = store.save_card_settings(&card_id, &updated).unwrap();
        assert!(summary.updated_at > 0);

        let loaded = store.card_settings(&card_id).unwrap();
        assert_eq!(loaded, updated);
        assert!(store.card_settings("missing-card").is_err());
    }

    #[test]
    fn refresh_default_sheet_schedule_repairs_legacy_periodic_flags() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        store.ensure_default_sheets().unwrap();

        // 模拟老库：所有表都掉成 periodic=false / frequency=-1（早期导入没读 updateFrequency）。
        let text = store.doc_get("sheet", "默认表格").unwrap().unwrap();
        let mut sheets: Vec<Sheet> = serde_json::from_str(&text).unwrap();
        for sheet in &mut sheets {
            sheet.periodic = false;
            sheet.frequency = -1;
        }
        store
            .doc_put(
                "sheet",
                "默认表格",
                "默认表格",
                &serde_json::to_string(&sheets).unwrap(),
            )
            .unwrap();

        assert!(store.refresh_default_sheet_schedule().unwrap());
        let repaired: Vec<Sheet> =
            serde_json::from_str(&store.doc_get("sheet", "默认表格").unwrap().unwrap()).unwrap();
        let chronicle = repaired
            .iter()
            .find(|sheet| sheet.name.contains("纪要"))
            .expect("纪要表");
        assert!(chronicle.periodic, "纪要表应恢复成定期表");
        assert_eq!(chronicle.frequency, 5);
        // 幂等：再跑一次不再改动。
        assert!(!store.refresh_default_sheet_schedule().unwrap());
    }

    #[test]
    fn refresh_default_sheet_schedule_keeps_user_edited_tables() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        store.ensure_default_sheets().unwrap();
        let text = store.doc_get("sheet", "默认表格").unwrap().unwrap();
        let mut sheets: Vec<Sheet> = serde_json::from_str(&text).unwrap();
        let chronicle = sheets
            .iter_mut()
            .find(|sheet| sheet.name.contains("纪要"))
            .expect("纪要表");
        chronicle.ddl = "CREATE TABLE chronicle (row_id INTEGER PRIMARY KEY, custom TEXT);".into();
        chronicle.periodic = false;
        chronicle.frequency = -1;
        store
            .doc_put(
                "sheet",
                "默认表格",
                "默认表格",
                &serde_json::to_string(&sheets).unwrap(),
            )
            .unwrap();

        store.refresh_default_sheet_schedule().unwrap();
        let after: Vec<Sheet> =
            serde_json::from_str(&store.doc_get("sheet", "默认表格").unwrap().unwrap()).unwrap();
        let chronicle = after
            .iter()
            .find(|sheet| sheet.name.contains("纪要"))
            .unwrap();
        assert!(!chronicle.periodic, "用户改过 DDL 的表不能被覆盖");
    }

    #[test]
    fn refresh_default_sheet_schedule_preserves_user_customized_frequency() {
        // 1) 尚未迁移的老库里用户已经手工改过频率（DDL 未改），首次执行也不得覆写。
        let dir_pre = tempfile::tempdir().unwrap();
        let store_pre = Store::open(dir_pre.path()).unwrap();
        store_pre.ensure_default_sheets().unwrap();
        let text = store_pre.doc_get("sheet", "默认表格").unwrap().unwrap();
        let mut sheets: Vec<Sheet> = serde_json::from_str(&text).unwrap();
        for sheet in &mut sheets {
            if sheet.name.contains("纪要") {
                // 模拟 update_sheet_frequency(..., 0)：关闭周期调度
                sheet.periodic = false;
                sheet.frequency = 0;
            } else if sheet.name == "重要角色表" {
                // 模拟 update_sheet_frequency(..., 3)：改为每 3 层填一次
                sheet.periodic = true;
                sheet.frequency = 3;
            }
        }
        store_pre
            .doc_put(
                "sheet",
                "默认表格",
                "默认表格",
                &serde_json::to_string(&sheets).unwrap(),
            )
            .unwrap();

        assert!(!store_pre.refresh_default_sheet_schedule().unwrap());
        let after_pre: Vec<Sheet> =
            serde_json::from_str(&store_pre.doc_get("sheet", "默认表格").unwrap().unwrap())
                .unwrap();
        let chronicle = after_pre
            .iter()
            .find(|sheet| sheet.name.contains("纪要"))
            .unwrap();
        assert!(!chronicle.periodic);
        assert_eq!(chronicle.frequency, 0);
        let actors = after_pre
            .iter()
            .find(|sheet| sheet.name == "重要角色表")
            .unwrap();
        assert!(actors.periodic);
        assert_eq!(actors.frequency, 3);

        // 2) 老库完成一次性迁移后，用户再改频率，后续启动再调用 refresh 绝不覆写。
        let dir_post = tempfile::tempdir().unwrap();
        let store_post = Store::open(dir_post.path()).unwrap();
        store_post.ensure_default_sheets().unwrap();
        let mut legacy: Vec<Sheet> =
            serde_json::from_str(&store_post.doc_get("sheet", "默认表格").unwrap().unwrap())
                .unwrap();
        for sheet in &mut legacy {
            sheet.periodic = false;
            sheet.frequency = -1;
        }
        store_post
            .doc_put(
                "sheet",
                "默认表格",
                "默认表格",
                &serde_json::to_string(&legacy).unwrap(),
            )
            .unwrap();
        assert!(store_post.refresh_default_sheet_schedule().unwrap());

        let mut edited: Vec<Sheet> =
            serde_json::from_str(&store_post.doc_get("sheet", "默认表格").unwrap().unwrap())
                .unwrap();
        let chronicle = edited
            .iter_mut()
            .find(|sheet| sheet.name.contains("纪要"))
            .unwrap();
        chronicle.periodic = true;
        chronicle.frequency = 10;
        store_post
            .doc_put(
                "sheet",
                "默认表格",
                "默认表格",
                &serde_json::to_string(&edited).unwrap(),
            )
            .unwrap();

        // 模拟后续启动再次调用
        assert!(!store_post.refresh_default_sheet_schedule().unwrap());
        let final_sheets: Vec<Sheet> =
            serde_json::from_str(&store_post.doc_get("sheet", "默认表格").unwrap().unwrap())
                .unwrap();
        let chronicle = final_sheets
            .iter()
            .find(|sheet| sheet.name.contains("纪要"))
            .unwrap();
        assert!(chronicle.periodic);
        assert_eq!(chronicle.frequency, 10);
    }

    #[test]
    fn default_sheets_seeded_once_and_listed() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();

        // 首启播种：写入「默认表格」文档，且解析出多张表（Kotlin 全量模板，非单表 story_notes）。
        assert!(store.ensure_default_sheets().unwrap());
        let docs = store.doc_list("sheet").unwrap();
        assert!(
            docs.iter()
                .any(|doc| doc.id == "默认表格" && doc.name == "默认表格"),
            "{:?}",
            docs
        );

        let text = store.doc_get("sheet", "默认表格").unwrap().unwrap();
        let sheets: Vec<Sheet> = serde_json::from_str(&text).unwrap();
        assert!(
            sheets.len() > 1,
            "打包模板应包含多张表，实际 {}",
            sheets.len()
        );
        let global = sheets
            .iter()
            .find(|sheet| sheet.name == "全局数据表")
            .expect("全局数据表应在模板中");
        let schema = global.schema().unwrap();
        assert!(!schema.columns.is_empty());

        // 再次播种：标记已存在，什么都不做，返回 false。
        assert!(!store.ensure_default_sheets().unwrap());
    }

    #[test]
    fn default_sheet_detail_parseable() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        store.ensure_default_sheets().unwrap();

        let text = store.doc_get("sheet", "默认表格").unwrap().unwrap();
        let sheets: Vec<Sheet> = serde_json::from_str(&text).unwrap();
        assert!(!sheets.is_empty());
        for sheet in &sheets {
            assert!(!sheet.ddl.trim().is_empty());
            let schema = sheet.schema().unwrap();
            assert!(!schema.columns.is_empty());
        }
    }

    #[test]
    fn deleted_default_sheet_stays_deleted() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        store.ensure_default_sheets().unwrap();
        assert!(store
            .doc_list("sheet")
            .unwrap()
            .iter()
            .any(|doc| doc.id == "默认表格"));

        // 删除后再次播种：用户删除标记仍在，文档不复活。
        store.doc_delete("sheet", "默认表格").unwrap();
        store
            .set_setting("default_sheets_deleted", Some("1"))
            .unwrap();
        assert!(!store.ensure_default_sheets().unwrap());
        assert!(store.doc_list("sheet").unwrap().is_empty());

        // 另开一个 Store 实例指向同一 db（模拟重启）：依然不复活。
        let reopened = Store::open(directory.path()).unwrap();
        assert!(!reopened.ensure_default_sheets().unwrap());
        assert!(reopened.doc_list("sheet").unwrap().is_empty());
    }

    #[test]
    fn active_sheets_returns_empty_without_selection() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();

        // 无 active_sheet 设置 → 无文档内容（空表，不回退默认表）。
        assert!(store.active_sheet_document().unwrap().is_none());

        // 播种一张表并选中；删除该模板后，active 指向已删模板 → 仍为 None。
        store.ensure_default_sheets().unwrap();
        store.set_setting("active_sheet", Some("默认表格")).unwrap();
        assert!(store.active_sheet_document().unwrap().is_some());
        store.doc_delete("sheet", "默认表格").unwrap();
        assert!(store.active_sheet_document().unwrap().is_none());
    }

    #[test]
    fn image_style_presets_survive_store_reopen() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        let positive = "masterpiece, best quality, {{characters}}, {{action}}, {{setting}}, {{lighting}}, neon rain, {{camera}}";
        let data = json!({
            "positive": positive,
            "prompt": positive,
            "negative": "lowres, text, watermark",
            "size": "832x1216",
            "family": "novelai",
        });
        store
            .doc_put("style", "雨夜霓虹", "雨夜霓虹", &data.to_string())
            .unwrap();
        store
            .set_setting("illustration_prompt", Some(positive))
            .unwrap();
        store
            .set_setting("illustration_negative", Some("lowres, text, watermark"))
            .unwrap();
        store.set_setting("active_style", Some("雨夜霓虹")).unwrap();

        let reopened = Store::open(directory.path()).unwrap();
        let raw = reopened
            .doc_get("style", "雨夜霓虹")
            .unwrap()
            .expect("style should persist");
        let preset = parse_image_preset("雨夜霓虹", &serde_json::from_str(&raw).unwrap());
        assert!(preset.positive.contains("neon rain"));
        assert_eq!(preset.negative, "lowres, text, watermark");
        assert_eq!(preset.size, "832x1216");
        assert_eq!(
            reopened.setting("active_style").unwrap().as_deref(),
            Some("雨夜霓虹")
        );
        assert_eq!(
            reopened
                .setting("illustration_negative")
                .unwrap()
                .as_deref(),
            Some("lowres, text, watermark")
        );
        assert_eq!(
            reopened.setting("illustration_prompt").unwrap().as_deref(),
            Some(positive)
        );
    }

    #[test]
    fn image_backend_settings_survive_store_reopen() {
        let directory = tempfile::tempdir().unwrap();
        let store = Store::open(directory.path()).unwrap();
        let payload = json!({
            "novelai": { "endpoint": "https://nai.example.test", "model": "nai-diffusion-5-full", "size": "832x1216" },
            "comfyui": { "endpoint": "http://127.0.0.1:8188", "model": "my.safetensors", "size": "1024x1024", "steps": 30, "cfg": 6.0, "sampler": "euler" }
        })
        .to_string();
        store.set_setting("image_backend", Some("comfyui")).unwrap();
        store
            .set_setting("image_backend_settings", Some(payload.as_str()))
            .unwrap();
        let reopened = Store::open(directory.path()).unwrap();
        assert_eq!(
            reopened.setting("image_backend").unwrap().as_deref(),
            Some("comfyui")
        );
        let raw = reopened
            .setting("image_backend_settings")
            .unwrap()
            .expect("backend settings should persist");
        let value: serde_json::Value = serde_json::from_str(&raw).unwrap();
        assert_eq!(value["novelai"]["endpoint"], "https://nai.example.test");
        assert_eq!(value["comfyui"]["steps"], 30);
        assert_eq!(value["comfyui"]["sampler"], "euler");
    }

    #[test]
    fn fork_chat_with_map_returns_exact_old_to_new_ids_and_respects_through_seq() {
        let (_directory, store, card_id) = fixture();
        let chat = store.create_chat(&card_id, None).unwrap();
        let u1 = store.append_user(&chat.id, "一").unwrap();
        let a1 = store
            .commit_assistant_with_variables(
                &chat.id,
                "答一",
                Some(r#"{"stat_data":{"hp":10}}"#),
                None,
            )
            .unwrap();
        let u2 = store.append_user(&chat.id, "二").unwrap();
        let _a2 = store.commit_assistant(&chat.id, "答二", None).unwrap();

        let (forked, pairs) = store.fork_chat_with_map(&chat.id, Some(a1.seq)).unwrap();
        assert_ne!(forked.id, chat.id);
        let forked_msgs = store.all_messages(&forked.id).unwrap();
        assert_eq!(forked_msgs.len(), 3);
        assert_eq!(pairs.len(), 3);
        assert_eq!(pairs[1], (u1.id, forked_msgs[1].id));
        assert_eq!(pairs[2], (a1.id, forked_msgs[2].id));
        assert!(!pairs.iter().any(|(old_id, _)| *old_id == u2.id));
        assert_eq!(
            forked_msgs[2].variables.as_deref(),
            Some(r#"{"stat_data":{"hp":10}}"#)
        );
    }

    #[test]
    fn export_and_import_jsonl_round_trip_preserves_state_and_handles_legacy() {
        let (_directory, store, card_id) = fixture();
        let chat = store.create_chat(&card_id, None).unwrap();
        let _u1 = store.append_user(&chat.id, "你好").unwrap();
        let a1 = store
            .commit_assistant_with_variables(
                &chat.id,
                "版本一",
                Some(r#"{"stat_data":{"gold":5}}"#),
                None,
            )
            .unwrap();
        let a1_v2 = store
            .commit_assistant_with_variables(
                &chat.id,
                "版本二",
                Some(r#"{"stat_data":{"gold":9}}"#),
                Some(a1.id),
            )
            .unwrap();
        let switched = store.select_swipe(a1_v2.id, 0).unwrap();
        assert_eq!(switched.swipe_id, 0);
        let latest = store.all_messages(&chat.id).unwrap().pop().unwrap();
        assert_eq!(latest.swipe_id, 0);

        let all = store.all_messages(&chat.id).unwrap();
        let mut chat_state = crate::state_bundle::ParinkState {
            floor_ids: all.iter().map(|m| m.id).collect(),
            ..Default::default()
        };
        chat_state
            .memory
            .put_summary(all[0].id, all[2].id, "初期摘要".into());

        let exported = store
            .export_jsonl_with_state(&chat.id, Some(&chat_state))
            .unwrap();
        let parsed_state = crate::state_bundle::read_state_from_jsonl(&exported).unwrap();
        assert_eq!(parsed_state.floor_ids, chat_state.floor_ids);

        let (imported_chat, new_ids) = store.import_jsonl(&card_id, "备用标题", &exported).unwrap();
        assert_eq!(new_ids.len(), all.len());
        let imported_msgs = store.all_messages(&imported_chat.id).unwrap();
        assert_eq!(imported_msgs[0].role, "opening");
        assert_eq!(imported_msgs[1].role, "user");
        assert_eq!(imported_msgs[2].role, "assistant");
        assert_eq!(imported_msgs[2].swipe_id, 0);
        assert_eq!(imported_msgs[2].content, "版本一");
        assert!(imported_msgs[2].swipes.is_some());

        let legacy = concat!(
            r#"{"user_name":"你","character_name":"主角","create_date":"May 1, 2024"}"#,
            "\n",
            r#"{"is_user":false,"is_system":false,"mes":"开场白"}"#,
            "\n",
            r#"{"is_user":true,"is_system":true,"mes":"系统注释"}"#,
            "\n",
            r#"{"is_user":true,"is_system":false,"mes":"玩家行动"}"#,
            "\n",
            r#"{"is_user":false,"is_system":false,"mes":"新版答复","swipes":["旧版答复","新版答复"],"swipe_id":1,"variables":[{"hp":1},{"hp":2}]}"#,
            "\n",
        );
        let (st_chat, st_ids) = store.import_jsonl(&card_id, "ST 导入", legacy).unwrap();
        assert_eq!(st_chat.title, "ST 导入");
        assert_eq!(st_ids.len(), 3);
        let st_msgs = store.all_messages(&st_chat.id).unwrap();
        assert_eq!(st_msgs[0].role, "opening");
        assert_eq!(st_msgs[1].content, "玩家行动");
        assert_eq!(st_msgs[2].swipe_id, 1);
        assert_eq!(st_msgs[2].variables.as_deref(), Some("{\"hp\":2}"));
        assert!(st_msgs[2].swipes.is_some());
    }
}
