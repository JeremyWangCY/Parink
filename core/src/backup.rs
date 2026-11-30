use std::collections::HashSet;
use std::fs::{self, File};
use std::io::{Read, Seek, Write};
use std::path::{Component, Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use serde::Deserialize;
use serde::Serialize;
use serde_json::{json, Value};
use zip::write::SimpleFileOptions;
use zip::{ZipArchive, ZipWriter};

use crate::{CoreError, Result, Store};

/// Android 原版恢复入口要求标记文件与 databases/gorp.db 同时存在。
/// 写新名 [`MARKER`]，同时继续写旧名 [`LEGACY_MARKER`]，否则原版 App 认不出新导出的包。
const MARKER: &str = "parink-backup.json";
/// 旧品牌标记文件名：只为读取升级前导出的包保留。
const LEGACY_MARKER: &str = "gorp-backup.json";
/// 保留 `gorp.db` 为历史磁盘库文件名（含 `-wal`/`-shm`/`-journal` 后缀）：老用户磁盘上
/// 的库与 Android 原版 App 的恢复入口都用这个名字，改名等于让老用户丢库。
/// 这是兼容锚点，不是品牌残留。
const DB_ENTRY: &str = "databases/gorp.db";
/// 桌面自己的完整快照。Android 不读它，但桌面恢复优先用它，避免重建时丢字段。
const SNAPSHOT: &str = "parink-snapshot.json";
/// 旧品牌快照条目名：只为读取历史备份保留。
const LEGACY_SNAPSHOT: &str = "gorp-snapshot.json";
const EXTRAS: &str = "parink-desktop-docs.json";
/// 旧品牌桌面扩展条目名：只为读取历史备份保留（旧名里带 `gorp-desktop`）。
const LEGACY_EXTRAS: &str = "gorp-desktop-docs.json";

/// 依次探测归档里的候选条目名，返回第一个存在的（新名在前，旧名兜底）。
fn first_entry<'a>(
    zip: &mut ZipArchive<File>,
    names: impl IntoIterator<Item = &'a str>,
) -> Option<String> {
    names
        .into_iter()
        .find(|name| zip.by_name(name).is_ok())
        .map(str::to_owned)
}
/// Android Room 2 版的 identity hash；桌面导出的数据库要能被原版 App 直接打开。
const ROOM_HASH: &str = "280f369204be6b1ccbcc185fdc49a193";
const ROOM_SCHEMA: &str = r#"
CREATE TABLE IF NOT EXISTS `cards` (
    `id` TEXT NOT NULL, `name` TEXT NOT NULL, `creator` TEXT NOT NULL, `tags` TEXT NOT NULL,
    `hasCover` INTEGER NOT NULL, `sourceSha256` TEXT NOT NULL, `cardSha256` TEXT NOT NULL,
    `importedAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`)
);
CREATE INDEX IF NOT EXISTS `index_cards_sourceSha256` ON `cards` (`sourceSha256`);
CREATE TABLE IF NOT EXISTS `chats` (
    `id` TEXT NOT NULL, `cardId` TEXT NOT NULL, `title` TEXT NOT NULL, `openingId` TEXT NOT NULL,
    `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`),
    FOREIGN KEY(`cardId`) REFERENCES `cards`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS `index_chats_cardId` ON `chats` (`cardId`);
CREATE TABLE IF NOT EXISTS `messages` (
    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `chatId` TEXT NOT NULL, `seq` INTEGER NOT NULL,
    `role` TEXT NOT NULL, `content` TEXT NOT NULL, `createdAt` INTEGER NOT NULL,
    `variables` TEXT, `swipes` TEXT, `swipeId` INTEGER NOT NULL,
    FOREIGN KEY(`chatId`) REFERENCES `chats`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS `index_messages_chatId_seq` ON `messages` (`chatId`, `seq`);
CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT);
INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '__ROOM_HASH__');
"#;

/// One archive usable by both Windows and Android.
///
/// Layout:
/// - `parink-backup.json` marker, plus the legacy `gorp-backup.json` alias: the
///   Android app's own restore entry point only looks for the legacy name
/// - `databases/gorp.db` a Room-compatible database for the Android app
///   (`gorp.db` is the historical on-disk database name, kept for compatibility)
/// - `files/` cards, covers, images and every other private file
/// - `parink-snapshot.json` desktop's lossless snapshot
///
/// Reading accepts both the new and the legacy marker/snapshot/extras entry
/// names, so archives written before the rename still import.
pub fn export_backup(store: &Store, path: &str) -> Result<usize> {
    let file = File::create(path)?;
    export_backup_file(store, file)
}

pub fn export_backup_file(store: &Store, file: File) -> Result<usize> {
    let mut snapshot = store.snapshot_json()?;
    if let Some(settings) = snapshot["settings"].as_array_mut() {
        settings.retain_mut(sanitize_setting);
    }
    let snapshot_data = serde_json::to_vec(&snapshot)?;
    let work = tempfile::Builder::new()
        .prefix("parink-export-")
        .tempdir()?;
    let portable_db = build_portable_db(&snapshot, work.path())?;

    let mut zip = ZipWriter::new(file);
    let options = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as u64)
        .unwrap_or(0);
    zip.start_file(MARKER, options)
        .map_err(|error| CoreError::Invalid(format!("无法创建备份标记：{error}")))?;
    zip.write_all(format!(r#"{{"version":1,"at":{now}}}"#).as_bytes())?;
    zip.start_file(LEGACY_MARKER, options)
        .map_err(|error| CoreError::Invalid(format!("无法创建备份标记：{error}")))?;
    zip.write_all(format!(r#"{{"version":1,"at":{now}}}"#).as_bytes())?;
    zip.start_file(SNAPSHOT, options)
        .map_err(|error| CoreError::Invalid(format!("无法写入备份快照：{error}")))?;
    zip.write_all(&snapshot_data)?;

    let extras = serde_json::json!({
        "documents": snapshot.get("documents").cloned().unwrap_or_else(|| serde_json::json!([])),
        "settings": snapshot.get("settings").cloned().unwrap_or_else(|| serde_json::json!([])),
        "profiles": snapshot.get("profiles").cloned().unwrap_or_else(|| serde_json::json!([])),
    });
    let extras_entry = format!("files/{EXTRAS}");
    zip.start_file(&extras_entry, options)
        .map_err(|error| CoreError::Invalid(format!("无法写入桌面扩展数据：{error}")))?;
    zip.write_all(&serde_json::to_vec(&extras)?)?;

    let mut database = File::open(&portable_db)?;
    zip.start_file(DB_ENTRY, options)
        .map_err(|error| CoreError::Invalid(format!("无法写入备份数据库：{error}")))?;
    std::io::copy(&mut database, &mut zip)?;

    let mut written = HashSet::new();
    written.insert(extras_entry);
    add_files(store.root(), store.root(), &mut zip, options, &mut written)?;
    add_android_covers(store.root(), &mut zip, options)?;
    add_android_documents(store, &mut zip, options, &mut written)?;
    zip.finish()
        .map_err(|error| CoreError::Invalid(format!("无法完成备份：{error}")))?;
    Ok(snapshot_data.len())
}

// ── 选择性导出 ────────────────────────────────────────────────────────────────

/// 勾选导出分类。前端按 camelCase 传入；字段语义见 [`export_selected`]。
#[derive(Debug, Clone, Copy, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct ExportSelection {
    /// 全局设置（非敏感键）+ 预设 / 记录表模板 / 文风 / 插件等配置类文档。
    pub settings: bool,
    /// 对话与消息、记忆纪要、剧情 / 评审 / 掷骰等文本文档。
    pub texts: bool,
    /// 插图目录与图库图片、图库索引。
    pub illustrations: bool,
    /// 模型服务 / API 配置（仅服务参数，不含 Key；Key 留在系统凭据库）。
    pub api: bool,
    /// 角色卡与封面（含旧版 `setups/` 卡级设置）。
    pub cards: bool,
}

impl ExportSelection {
    fn any_selected(&self) -> bool {
        self.settings || self.texts || self.illustrations || self.api || self.cards
    }
}

/// 单个分类的导出统计。
#[derive(Debug, Clone, Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct ExportSectionReport {
    pub selected: bool,
    pub entries: usize,
    pub bytes: u64,
}

/// 选择性导出结果：各分类选中 / 写出条目数 + 压缩包总字节数。
#[derive(Debug, Clone, Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct ExportReport {
    pub settings: ExportSectionReport,
    pub texts: ExportSectionReport,
    pub illustrations: ExportSectionReport,
    pub api: ExportSectionReport,
    pub cards: ExportSectionReport,
    pub entries: usize,
    pub bytes: u64,
}

/// 配置类文档 kind：随 `settings` 分类导出。
pub(crate) const SETTINGS_DOC_KINDS: [&str; 5] =
    ["preset", "preset_profile", "sheet", "style", "plugin"];
pub(crate) const CARD_DOC_KINDS: [&str; 3] = ["card_profile", "worldbook_profile", "setup"];
/// 文本类文档 kind：随 `texts` 分类导出。
pub(crate) const TEXT_DOC_KINDS: [&str; 5] = ["memory", "story", "review", "dice", "threads"];
/// 图库索引文档 kind：随 `illustrations` 分类导出。
pub(crate) const GALLERY_DOC_KIND: &str = "gallery";
const CARD_DIRS: &[&str] = &["cards", "setups", "worldbooks"];
const FULL_BACKUP_DIRS: &[&str] = &[
    "cards",
    "worldbooks",
    "setups",
    "illustrations",
    "images",
    "scripts",
];

pub(crate) fn selected_document(kind: &str, selection: &ExportSelection) -> bool {
    (selection.settings && SETTINGS_DOC_KINDS.contains(&kind))
        || (selection.cards && CARD_DOC_KINDS.contains(&kind))
        || (selection.texts && TEXT_DOC_KINDS.contains(&kind))
        || (selection.illustrations && kind == GALLERY_DOC_KIND)
}

/// 设置表键名命中这些敏感词时整条跳过，不进导出包。
fn sensitive_setting(key: &str) -> bool {
    let lower = key.to_ascii_lowercase();
    ["key", "secret", "token", "password", "apikey", "credential"]
        .iter()
        .any(|tag| lower.contains(tag))
}

/// JSON 字段名命中这些敏感词时整条剔除（递归清理嵌套对象 / 数组）。
fn sensitive_field(key: &str) -> bool {
    let lower = key.to_ascii_lowercase();
    [
        "apikey",
        "api_key",
        "key",
        "secret",
        "token",
        "password",
        "credential",
    ]
    .iter()
    .any(|tag| lower == *tag || lower.ends_with("_key"))
}

fn redact_value(value: &mut Value) {
    match value {
        Value::Object(map) => {
            map.retain(|key, _| !sensitive_field(key));
            for child in map.values_mut() {
                redact_value(child);
            }
        }
        Value::Array(items) => {
            for item in items {
                redact_value(item);
            }
        }
        _ => {}
    }
}

/// 统一清理单条设置项：命中敏感键直接跳过，服务配置 JSON 递归剔除敏感字段；
/// 服务配置若非合法 JSON 则整条跳过，避免未脱敏原样导出。
fn sanitize_setting(setting: &mut Value) -> bool {
    let key = setting
        .get("key")
        .and_then(Value::as_str)
        .unwrap_or_default();
    if sensitive_setting(key) {
        return false;
    }
    if matches!(
        key,
        "image_services" | "tts_services" | "plugin_storage:web-search"
    ) {
        let Some(mut value) = setting["value"]
            .as_str()
            .and_then(|text| serde_json::from_str::<Value>(text).ok())
        else {
            return false;
        };
        redact_value(&mut value);
        setting["value"] = Value::String(value.to_string());
    }
    true
}

/// 按勾选分类切分全量快照；未勾选分类对应的数组置空，敏感键 / 字段被剔除。
fn filter_snapshot(snapshot: &Value, selection: &ExportSelection) -> Result<Value> {
    let array = |key: &str| {
        snapshot
            .get(key)
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default()
    };

    let cards: Vec<Value> = if selection.cards {
        array("cards")
    } else {
        Vec::new()
    };
    let chats: Vec<Value> = if selection.texts {
        array("chats")
    } else {
        Vec::new()
    };
    let messages: Vec<Value> = if selection.texts {
        array("messages")
    } else {
        Vec::new()
    };

    let mut settings: Vec<Value> = Vec::new();
    if selection.settings {
        for mut setting in array("settings") {
            if sanitize_setting(&mut setting) {
                settings.push(setting);
            }
        }
    }

    let mut documents: Vec<Value> = Vec::new();
    for doc in array("documents") {
        let kind = doc.get("kind").and_then(Value::as_str).unwrap_or_default();
        if selected_document(kind, selection) {
            documents.push(doc);
        }
    }

    let mut profiles: Vec<Value> = Vec::new();
    if selection.api {
        for mut profile in array("profiles") {
            redact_value(&mut profile);
            if let Some(map) = profile.as_object_mut() {
                for key in ["apiKey", "api_key", "key", "secret", "token", "password"] {
                    map.remove(key);
                }
            }
            profiles.push(profile);
        }
    }

    Ok(json!({
        "format": "gorp-backup/1",
        "exportedAt": snapshot.get("exportedAt").cloned().unwrap_or(json!(0)),
        "cards": cards,
        "chats": chats,
        "messages": messages,
        "documents": documents,
        "settings": settings,
        "profiles": profiles,
    }))
}

/// 按勾选分类导出 zip；未勾选的分类不会出现在压缩包里。
///
/// - `root`：数据根目录（`cards/`、`setups/`、`illustrations/`、`images/` 等）。
/// - `db_path`：线上数据库路径（约定 `root/gorp.db`）。
/// - `selection`：要导出的分类。
/// - `out`：输出 zip 路径，文件名由调用方决定。
///
/// **Key 策略**：模型 Key 只存在系统凭据库，不写入数据库快照；本函数导出的
/// API 配置只含服务 / 模型参数，任何 `apiKey/key/secret/token/password` 字段
/// 都会被剔除，设置表里键名命中敏感词的条目整条跳过。
pub fn export_selected(
    root: &Path,
    db_path: &Path,
    selection: &ExportSelection,
    out: &Path,
) -> Result<ExportReport> {
    if !selection.any_selected() {
        return Err(CoreError::Invalid("没有勾选任何导出分类".into()));
    }
    let file = File::create(out)?;
    export_selected_to_file(root, db_path, selection, file)
}

pub fn export_selected_to_file(
    root: &Path,
    db_path: &Path,
    selection: &ExportSelection,
    file: File,
) -> Result<ExportReport> {
    if !selection.any_selected() {
        return Err(CoreError::Invalid("没有勾选任何导出分类".into()));
    }
    let store = Store::open(root)?;
    // db_path 由调用方传入，约定即 root/gorp.db；这里二次连接只做只读快照。
    let _ = db_path;

    let snapshot = store.snapshot_json()?;
    let filtered = filter_snapshot(&snapshot, selection)?;

    let work = tempfile::Builder::new()
        .prefix("parink-selective-")
        .tempdir()?;
    let portable_db = if selection.cards || selection.texts {
        Some(build_portable_db(&filtered, work.path())?)
    } else {
        None
    };

    let mut zip = ZipWriter::new(file);
    let options = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as u64)
        .unwrap_or(0);
    let mut entries = 0usize;

    let marker = json!({
        "version": 1,
        "at": now,
        "selective": true,
        "selection": selection,
    });
    let marker_data = serde_json::to_vec(&marker)?;
    for name in [MARKER, LEGACY_MARKER] {
        zip.start_file(name, options)
            .map_err(|error| CoreError::Invalid(format!("无法创建备份标记：{error}")))?;
        zip.write_all(&marker_data)?;
        entries += 1;
    }

    let snapshot_data = serde_json::to_vec(&filtered)?;
    zip.start_file(SNAPSHOT, options)
        .map_err(|error| CoreError::Invalid(format!("无法写入备份快照：{error}")))?;
    zip.write_all(&snapshot_data)?;
    entries += 1;

    let extras = json!({
        "documents": filtered.get("documents").cloned().unwrap_or(json!([])),
        "settings": filtered.get("settings").cloned().unwrap_or(json!([])),
        "profiles": filtered.get("profiles").cloned().unwrap_or(json!([])),
    });
    let extras_entry = format!("files/{EXTRAS}");
    zip.start_file(&extras_entry, options)
        .map_err(|error| CoreError::Invalid(format!("无法写入桌面扩展数据：{error}")))?;
    zip.write_all(&serde_json::to_vec(&extras)?)?;
    entries += 1;

    if let Some(database) = &portable_db {
        let mut database = File::open(database)?;
        zip.start_file(DB_ENTRY, options)
            .map_err(|error| CoreError::Invalid(format!("无法写入备份数据库：{error}")))?;
        std::io::copy(&mut database, &mut zip)?;
        entries += 1;
    }

    let mut written = HashSet::new();
    written.insert(extras_entry);

    let cards_entries = if selection.cards {
        let files = add_files_filtered(root, root, &mut zip, options, &mut written, CARD_DIRS)?;
        let covers = add_android_covers(root, &mut zip, options)?;
        files + covers
    } else {
        0
    };

    let illustrations_entries = if selection.illustrations {
        add_files_filtered(
            root,
            root,
            &mut zip,
            options,
            &mut written,
            &["illustrations", "images"],
        )?
    } else {
        0
    };

    let texts_script_entries = if selection.texts {
        add_files_filtered(root, root, &mut zip, options, &mut written, &["scripts"])?
    } else {
        0
    };

    let (settings_doc_entries, texts_doc_entries) = add_android_documents_filtered(
        &store,
        &mut zip,
        options,
        &mut written,
        selection.settings,
        selection.texts,
    )?;

    let api_entries = filtered
        .get("profiles")
        .and_then(Value::as_array)
        .map(|items| items.len())
        .unwrap_or(0);

    let file_entries = cards_entries
        + illustrations_entries
        + texts_script_entries
        + settings_doc_entries
        + texts_doc_entries;
    entries += file_entries;

    let mut finished = zip
        .finish()
        .map_err(|error| CoreError::Invalid(format!("无法完成导出：{error}")))?;
    let bytes = finished
        .metadata()
        .map(|meta| meta.len())
        .or_else(|_| finished.stream_position())
        .unwrap_or(0);

    Ok(ExportReport {
        settings: ExportSectionReport {
            selected: selection.settings,
            entries: settings_doc_entries,
            bytes: 0,
        },
        texts: ExportSectionReport {
            selected: selection.texts,
            entries: texts_doc_entries + texts_script_entries,
            bytes: 0,
        },
        illustrations: ExportSectionReport {
            selected: selection.illustrations,
            entries: illustrations_entries,
            bytes: 0,
        },
        api: ExportSectionReport {
            selected: selection.api,
            entries: api_entries,
            bytes: 0,
        },
        cards: ExportSectionReport {
            selected: selection.cards,
            entries: cards_entries,
            bytes: 0,
        },
        entries,
        bytes,
    })
}

/// Accept all three generations:
/// - desktop `.gorpbackup` snapshot (old; `.parinkbackup` is the current name)
/// - portable archive written above
/// - Android's original `.zip` (`gorp-backup.json` + `databases/gorp.db` + `files/`)
fn read_android_db_snapshot(zip: &mut ZipArchive<File>, work: &Path) -> Result<Value> {
    let database = read_bytes(zip, DB_ENTRY)?;
    fs::write(work.join("gorp.db"), database)?;
    for suffix in ["-wal", "-shm"] {
        if let Ok(extra) = read_bytes(zip, &format!("{DB_ENTRY}{suffix}")) {
            fs::write(work.join(format!("gorp.db{suffix}")), extra)?;
        }
    }
    normalize_android_cards(work)?;
    Store::open(work)?.snapshot_json()
}

fn stage_backup(file: File, work: &Path) -> Result<(Value, Option<ExportSelection>, bool)> {
    let mut zip = ZipArchive::new(file)
        .map_err(|error| CoreError::Invalid(format!("备份压缩包无效：{error}")))?;
    let snapshot_entry = first_entry(&mut zip, [SNAPSHOT, LEGACY_SNAPSHOT]);
    let marker_entry = first_entry(&mut zip, [MARKER, LEGACY_MARKER]);
    let has_android = marker_entry.is_some() && zip.by_name(DB_ENTRY).is_ok();
    if snapshot_entry.is_none() && !has_android {
        return Err(CoreError::Invalid(
            "备份里既没有桌面快照，也没有 Android 原版 gorp-backup.json + databases/gorp.db".into(),
        ));
    }

    let marker: Option<Value> = match &marker_entry {
        Some(name) => Some(read_entry(&mut zip, name)?),
        None => None,
    };
    extract_files(&mut zip, work)?;
    let mut snapshot = match &snapshot_entry {
        Some(name) => read_entry(&mut zip, name)?,
        None => read_android_db_snapshot(&mut zip, work)?,
    };
    for name in [EXTRAS, LEGACY_EXTRAS] {
        let extras = work.join(name);
        if extras.is_file() {
            merge_extras(&extras, &mut snapshot)?;
            break;
        }
    }
    if snapshot.get("format").and_then(Value::as_str) != Some("gorp-backup/1") {
        return Err(CoreError::Invalid("不是 Parink 1 版备份".into()));
    }

    let is_selective = marker
        .as_ref()
        .and_then(|value| value.get("selective"))
        .and_then(Value::as_bool)
        == Some(true);
    let selection = is_selective.then(|| {
        marker
            .as_ref()
            .and_then(|value| value.get("selection"))
            .and_then(|value| serde_json::from_value::<ExportSelection>(value.clone()).ok())
            .unwrap_or_else(|| infer_selection(&snapshot, work))
    });
    Ok((snapshot, selection, snapshot_entry.is_some()))
}

fn inspect_archive(file: File) -> Result<(Value, Option<ExportSelection>)> {
    let mut zip = ZipArchive::new(file)
        .map_err(|error| CoreError::Invalid(format!("备份压缩包无效：{error}")))?;
    let snapshot_entry = first_entry(&mut zip, [SNAPSHOT, LEGACY_SNAPSHOT]);
    let marker_entry = first_entry(&mut zip, [MARKER, LEGACY_MARKER]);
    let has_android = marker_entry.is_some() && zip.by_name(DB_ENTRY).is_ok();
    if snapshot_entry.is_none() && !has_android {
        return Err(CoreError::Invalid(
            "备份里既没有桌面快照，也没有 Android 原版 gorp-backup.json + databases/gorp.db".into(),
        ));
    }

    let marker: Option<Value> = match &marker_entry {
        Some(name) => Some(read_entry(&mut zip, name)?),
        None => None,
    };
    let mut snapshot = match &snapshot_entry {
        Some(name) => read_entry(&mut zip, name)?,
        None => {
            let staging = tempfile::Builder::new()
                .prefix("parink-preview-")
                .tempdir()?;
            read_android_db_snapshot(&mut zip, staging.path())?
        }
    };
    let extras_names = [format!("files/{EXTRAS}"), format!("files/{LEGACY_EXTRAS}")];
    if let Some(name) = first_entry(&mut zip, extras_names.iter().map(String::as_str)) {
        let extras = read_entry(&mut zip, &name)?;
        merge_extras_value(&extras, &mut snapshot);
    }
    if snapshot.get("format").and_then(Value::as_str) != Some("gorp-backup/1") {
        return Err(CoreError::Invalid("不是 Parink 1 版备份".into()));
    }

    let is_selective = marker
        .as_ref()
        .and_then(|value| value.get("selective"))
        .and_then(Value::as_bool)
        == Some(true);
    let selection = is_selective.then(|| {
        marker
            .as_ref()
            .and_then(|value| value.get("selection"))
            .and_then(|value| serde_json::from_value::<ExportSelection>(value.clone()).ok())
            .unwrap_or_else(|| infer_selection_from_zip(&snapshot, &zip))
    });
    Ok((snapshot, selection))
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupPreview {
    pub selection: Option<ExportSelection>,
    pub cards: usize,
    pub chats: usize,
    pub messages: usize,
    pub replaced_chats: usize,
}

pub fn inspect_backup(store: &Store, path: &str) -> Result<BackupPreview> {
    inspect_backup_file(store, File::open(path)?)
}

pub fn inspect_backup_file(store: &Store, file: File) -> Result<BackupPreview> {
    let (snapshot, selection) = inspect_archive(file)?;
    let rows = |key: &str| {
        snapshot
            .get(key)
            .and_then(Value::as_array)
            .map_or(&[][..], Vec::as_slice)
    };
    let mut replaced_chats = 0;
    if selection.is_some_and(|s| s.texts) {
        let ids: HashSet<_> = rows("chats")
            .iter()
            .filter_map(|chat| chat.get("id").and_then(Value::as_str))
            .chain(
                rows("messages")
                    .iter()
                    .filter_map(|message| message.get("chatId").and_then(Value::as_str)),
            )
            .collect();
        for id in ids {
            if store.get_chat(id)?.is_some() {
                replaced_chats += 1;
            }
        }
    }
    Ok(BackupPreview {
        selection,
        cards: if selection.is_none_or(|s| s.cards) {
            rows("cards").len()
        } else {
            0
        },
        chats: if selection.is_none_or(|s| s.texts) {
            rows("chats").len()
        } else {
            0
        },
        messages: if selection.is_none_or(|s| s.texts) {
            rows("messages").len()
        } else {
            0
        },
        replaced_chats,
    })
}

/// Restore a full or selective archive, retaining a rollback directory.
pub fn restore_backup(store: &Store, path: &str) -> Result<PathBuf> {
    restore_backup_file(store, File::open(path)?)
}

pub fn restore_backup_file(store: &Store, file: File) -> Result<PathBuf> {
    let _restore_guard = store.lock_restore();
    let staging = tempfile::Builder::new()
        .prefix("parink-restore-")
        .tempdir()?;
    let work = staging.path();
    let (snapshot, selection, has_snapshot) = stage_backup(file, work)?;
    if let Some(selection) = selection {
        return restore_selective(store, work, &snapshot, &selection, has_snapshot);
    }

    // ── 阶段二：建立 rollback 目录，先完整备份现网库与全部数据目录，再写盘 ──
    let timestamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0);
    let rollback = store.root().join("rollback").join(format!("{timestamp}"));
    fs::create_dir_all(&rollback)?;

    if let Err(error) = store.copy_live_to_rollback(&rollback, FULL_BACKUP_DIRS) {
        let _ = fs::remove_dir_all(&rollback);
        return Err(error);
    }

    let install = (|| -> Result<()> {
        for dir in FULL_BACKUP_DIRS {
            let live_dir = store.root().join(dir);
            if live_dir.exists() {
                fs::remove_dir_all(&live_dir)?;
            }
        }
        store.restore_json(&snapshot)?;
        copy_files(work, store.root())?;
        if !has_snapshot {
            import_android_documents(store, work)?;
        }
        Ok(())
    })();

    if let Err(error) = install {
        // 补偿：装了一半的新数据清掉，rollback 里的原件原样挪回。
        if let Err(rb_error) = store.restore_selective_from_rollback(&rollback, FULL_BACKUP_DIRS) {
            return Err(CoreError::Invalid(format!(
                "{error}（回滚失败：{rb_error}，原数据保留在 {}）",
                rollback.display()
            )));
        }
        let _ = fs::remove_dir_all(&rollback);
        return Err(error);
    }

    // 成功后保留 rollback 目录（原数据目录与库文件都在里面）。
    Ok(rollback)
}

/// 选择性导入：识别 `gorp-backup.json` 中的 `selective: true`，仅合入勾选分类，
/// 不清空目标库中未勾选分类的已有数据，同时保留完整的 rollback 兜底。
fn restore_selective(
    store: &Store,
    work: &Path,
    snapshot: &Value,
    selection: &ExportSelection,
    has_snapshot: bool,
) -> Result<PathBuf> {
    let timestamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0);
    let rollback = store.root().join("rollback").join(format!("{timestamp}"));
    fs::create_dir_all(&rollback)?;

    let mut touched_dirs = Vec::new();
    if selection.cards {
        touched_dirs.extend_from_slice(CARD_DIRS);
    }
    if selection.texts {
        touched_dirs.push("scripts");
    }
    if selection.illustrations {
        touched_dirs.push("illustrations");
        touched_dirs.push("images");
    }

    if let Err(error) = store.copy_live_to_rollback(&rollback, &touched_dirs) {
        let _ = fs::remove_dir_all(&rollback);
        return Err(error);
    }

    let install = (|| -> Result<()> {
        store.restore_selective_json(snapshot, selection)?;
        if selection.cards {
            normalize_android_cards(work)?;
            for dir in CARD_DIRS {
                copy_files(&work.join(dir), &store.root().join(dir))?;
            }
        }
        if selection.texts {
            copy_files(&work.join("scripts"), &store.root().join("scripts"))?;
        }
        if selection.illustrations {
            copy_files(
                &work.join("illustrations"),
                &store.root().join("illustrations"),
            )?;
            copy_files(&work.join("images"), &store.root().join("images"))?;
        }
        if !has_snapshot {
            import_android_documents_filtered(store, work, selection)?;
        }
        Ok(())
    })();

    if let Err(error) = install {
        if let Err(rb_error) = store.restore_selective_from_rollback(&rollback, &touched_dirs) {
            return Err(CoreError::Invalid(format!(
                "{error}（回滚失败：{rb_error}，原数据保留在 {}）",
                rollback.display()
            )));
        }
        let _ = fs::remove_dir_all(&rollback);
        return Err(error);
    }

    Ok(rollback)
}

/// 兼容旧版未在 `gorp-backup.json` 中显式写出 `selection` 字段的选择性包：
/// 根据快照数组和解压目录反推出勾选了哪些分类。
fn infer_selection(snapshot: &Value, work: &Path) -> ExportSelection {
    infer_selection_with_dir(snapshot, |dir| work.join(dir).is_dir())
}

fn infer_selection_from_zip(snapshot: &Value, zip: &ZipArchive<File>) -> ExportSelection {
    let dirs: HashSet<String> = zip
        .file_names()
        .filter_map(safe_archive_relative)
        .filter_map(|rel| {
            let mut comps = rel.components();
            let first = comps.next()?;
            // Only treat a top-level segment as a directory if there is a child under it.
            comps.next()?;
            Some(first.as_os_str().to_string_lossy().into_owned())
        })
        .collect();
    infer_selection_with_dir(snapshot, |dir| dirs.contains(dir))
}

fn infer_selection_with_dir(snapshot: &Value, has_dir: impl Fn(&str) -> bool) -> ExportSelection {
    let has_items = |key: &str| {
        snapshot
            .get(key)
            .and_then(Value::as_array)
            .map(|items| !items.is_empty())
            .unwrap_or(false)
    };
    let has_doc_kind = |kinds: &[&str]| {
        snapshot
            .get("documents")
            .and_then(Value::as_array)
            .map(|docs| {
                docs.iter().any(|doc| {
                    doc.get("kind")
                        .and_then(Value::as_str)
                        .map(|kind| kinds.contains(&kind))
                        .unwrap_or(false)
                })
            })
            .unwrap_or(false)
    };
    ExportSelection {
        settings: has_items("settings")
            || has_doc_kind(&SETTINGS_DOC_KINDS)
            || ["presets", "sheets", "styles", "plugins", "skills"]
                .iter()
                .any(|dir| has_dir(dir)),
        texts: has_items("chats")
            || has_items("messages")
            || has_doc_kind(&TEXT_DOC_KINDS)
            || has_dir("memory")
            || has_dir("scripts"),
        illustrations: has_doc_kind(&[GALLERY_DOC_KIND])
            || has_dir("illustrations")
            || has_dir("images"),
        api: has_items("profiles"),
        cards: has_items("cards")
            || has_doc_kind(&CARD_DOC_KINDS)
            || CARD_DIRS.iter().any(|dir| has_dir(dir)),
    }
}

fn merge_extras(path: &Path, snapshot: &mut Value) -> Result<()> {
    if !path.is_file() {
        return Ok(());
    }
    let extras: Value = serde_json::from_slice(&fs::read(path)?)?;
    merge_extras_value(&extras, snapshot);
    Ok(())
}

fn merge_extras_value(extras: &Value, snapshot: &mut Value) {
    let Some(object) = snapshot.as_object_mut() else {
        return;
    };
    for key in ["documents", "settings", "profiles"] {
        let empty = object
            .get(key)
            .and_then(Value::as_array)
            .map(|items| items.is_empty())
            .unwrap_or(true);
        if empty {
            if let Some(value) = extras.get(key) {
                object.insert(key.to_owned(), value.clone());
            }
        }
    }
}

fn read_bytes(zip: &mut ZipArchive<File>, name: &str) -> Result<Vec<u8>> {
    let mut entry = zip
        .by_name(name)
        .map_err(|_| CoreError::Invalid(format!("备份里缺少 {name}")))?;
    let mut bytes = Vec::new();
    entry.read_to_end(&mut bytes)?;
    Ok(bytes)
}

fn read_entry(zip: &mut ZipArchive<File>, name: &str) -> Result<Value> {
    let bytes = read_bytes(zip, name)?;
    Ok(serde_json::from_slice(&bytes)?)
}

fn build_portable_db(snapshot: &Value, directory: &Path) -> Result<PathBuf> {
    let path = directory.join("gorp.db");
    let connection = rusqlite::Connection::open(&path)?;
    // 便携库是临时重建的只读快照：关闭建库期外键约束，允许选择性导出里
    // 只带对话 / 消息而不带父卡片；数据完整性以源库为准。
    connection.execute_batch("PRAGMA journal_mode=DELETE; PRAGMA foreign_keys=OFF;")?;
    connection.execute_batch(&ROOM_SCHEMA.replace("__ROOM_HASH__", ROOM_HASH))?;
    let transaction = connection.unchecked_transaction()?;
    for card in snapshot
        .get("cards")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
    {
        let summary = card.get("summary").unwrap_or(card);
        let tags = summary.get("tags").cloned().unwrap_or(Value::Null);
        let tags = if let Some(items) = tags.as_array() {
            items
                .iter()
                .filter_map(Value::as_str)
                .collect::<Vec<_>>()
                .join(",")
        } else {
            tags.as_str().unwrap_or_default().to_owned()
        };
        transaction.execute(
            "INSERT INTO cards (id,name,creator,tags,hasCover,sourceSha256,cardSha256,importedAt,updatedAt) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9)",
            rusqlite::params![
                summary.get("id").and_then(Value::as_str).unwrap_or_default(),
                summary.get("name").and_then(Value::as_str).unwrap_or_default(),
                summary.get("creator").and_then(Value::as_str).unwrap_or_default(),
                tags,
                summary.get("hasCover").and_then(Value::as_bool).unwrap_or(false) as i64,
                summary.get("sourceSha256").and_then(Value::as_str).unwrap_or_default(),
                summary.get("cardSha256").and_then(Value::as_str).unwrap_or_default(),
                summary.get("importedAt").and_then(Value::as_i64).unwrap_or(0),
                summary.get("updatedAt").and_then(Value::as_i64).unwrap_or(0),
            ],
        )?;
    }
    for chat in snapshot
        .get("chats")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
    {
        transaction.execute(
            "INSERT INTO chats (id,cardId,title,openingId,createdAt,updatedAt) VALUES (?1,?2,?3,?4,?5,?6)",
            rusqlite::params![
                chat.get("id").and_then(Value::as_str).unwrap_or_default(),
                chat.get("cardId").and_then(Value::as_str).unwrap_or_default(),
                chat.get("title").and_then(Value::as_str).unwrap_or_default(),
                chat.get("openingId").and_then(Value::as_str).unwrap_or_default(),
                chat.get("createdAt").and_then(Value::as_i64).unwrap_or(0),
                chat.get("updatedAt").and_then(Value::as_i64).unwrap_or(0),
            ],
        )?;
    }
    for message in snapshot
        .get("messages")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
    {
        transaction.execute(
            "INSERT INTO messages (chatId,seq,role,content,createdAt,variables,swipes,swipeId) VALUES (?1,?2,?3,?4,?5,?6,?7,?8)",
            rusqlite::params![
                message.get("chatId").and_then(Value::as_str).unwrap_or_default(),
                message.get("seq").and_then(Value::as_i64).unwrap_or(0),
                message.get("role").and_then(Value::as_str).unwrap_or_default(),
                message.get("content").and_then(Value::as_str).unwrap_or_default(),
                message.get("createdAt").and_then(Value::as_i64).unwrap_or(0),
                message.get("variables").and_then(Value::as_str),
                message.get("swipes").and_then(Value::as_str),
                message.get("swipeId").and_then(Value::as_i64).unwrap_or(0),
            ],
        )?;
    }
    transaction.commit()?;
    connection.pragma_update(None, "user_version", 2)?;
    Ok(path)
}

fn add_files(
    root: &Path,
    current: &Path,
    zip: &mut ZipWriter<File>,
    options: SimpleFileOptions,
    written: &mut HashSet<String>,
) -> Result<()> {
    for entry in fs::read_dir(current)? {
        let entry = entry?;
        let path = entry.path();
        if path.is_dir() {
            let name = path
                .file_name()
                .and_then(|name| name.to_str())
                .unwrap_or_default();
            if matches!(name, "android-import" | "restore" | "rollback") {
                continue;
            }
            add_files(root, &path, zip, options, written)?;
        } else if path.is_file() && include_file(&path) {
            let relative = path
                .strip_prefix(root)
                .map_err(|_| CoreError::Invalid("备份路径不在数据目录内".into()))?;
            let name = format!("files/{}", relative.to_string_lossy().replace('\\', "/"));
            if !written.insert(name.clone()) {
                continue;
            }
            zip.start_file(name, options)
                .map_err(|error| CoreError::Invalid(format!("无法写入备份文件：{error}")))?;
            let mut file = File::open(&path)?;
            std::io::copy(&mut file, zip)?;
        }
    }
    Ok(())
}

fn add_android_covers(
    root: &Path,
    zip: &mut ZipWriter<File>,
    options: SimpleFileOptions,
) -> Result<usize> {
    let mut count = 0usize;
    let cards = root.join("cards");
    if !cards.is_dir() {
        return Ok(count);
    }
    for entry in fs::read_dir(cards)? {
        let entry = entry?;
        let cover = entry.path().join("cover.png");
        if !cover.is_file() || entry.path().join("cover").is_file() {
            continue;
        }
        let id = entry.file_name().to_string_lossy().into_owned();
        zip.start_file(format!("files/cards/{id}/cover"), options)
            .map_err(|error| CoreError::Invalid(format!("无法写入 Android 封面：{error}")))?;
        let mut file = File::open(&cover)?;
        std::io::copy(&mut file, zip)?;
        count += 1;
    }
    Ok(count)
}

/// 选择性导出用的文件遍历：只打包相对路径命中 `prefixes` 的文件。
fn add_files_filtered(
    root: &Path,
    current: &Path,
    zip: &mut ZipWriter<File>,
    options: SimpleFileOptions,
    written: &mut HashSet<String>,
    prefixes: &[&str],
) -> Result<usize> {
    let mut count = 0usize;
    for entry in fs::read_dir(current)? {
        let entry = entry?;
        let path = entry.path();
        if path.is_dir() {
            let name = path
                .file_name()
                .and_then(|name| name.to_str())
                .unwrap_or_default();
            if name == "android-import" || name == "restore" || name == "rollback" {
                continue;
            }
            count += add_files_filtered(root, &path, zip, options, written, prefixes)?;
        } else if path.is_file() && include_file(&path) && in_prefix(root, &path, prefixes) {
            let relative = path
                .strip_prefix(root)
                .map_err(|_| CoreError::Invalid("备份路径不在数据目录内".into()))?;
            let name = format!("files/{}", relative.to_string_lossy().replace('\\', "/"));
            if !written.insert(name.clone()) {
                continue;
            }
            zip.start_file(name, options)
                .map_err(|error| CoreError::Invalid(format!("无法写入备份文件：{error}")))?;
            let mut file = File::open(&path)?;
            std::io::copy(&mut file, zip)?;
            count += 1;
        }
    }
    Ok(count)
}

fn in_prefix(root: &Path, path: &Path, prefixes: &[&str]) -> bool {
    let Ok(relative) = path.strip_prefix(root) else {
        return false;
    };
    let text = relative.to_string_lossy().replace('\\', "/");
    prefixes
        .iter()
        .any(|prefix| text == *prefix || text.starts_with(&format!("{prefix}/")))
}

fn include_name(name: &str) -> bool {
    !matches!(
        name,
        "gorp.db"
            | "gorp.db-wal"
            | "gorp.db-shm"
            | "gorp.db-journal"
            | "keys.json"
            | "keys.enc"
            | ".vault.key"
            | "secrets.enc"
            | "secrets.enc.tmp"
    )
}

fn include_file(path: &Path) -> bool {
    path.file_name()
        .and_then(|name| name.to_str())
        .map(include_name)
        .unwrap_or(true)
}

fn safe_archive_relative(name: &str) -> Option<PathBuf> {
    if name.contains('\\') || name.contains('\0') {
        return None;
    }
    let relative = name.strip_prefix("files/")?;
    if relative.is_empty() {
        return None;
    }
    let mut clean = PathBuf::new();
    for part in relative.split('/') {
        if part.is_empty() || part == "." || part == ".." || part.contains(':') {
            return None;
        }
        clean.push(part);
    }
    if clean.as_os_str().is_empty()
        || !clean
            .components()
            .all(|component| matches!(component, Component::Normal(_)))
    {
        return None;
    }
    Some(clean)
}

fn extract_files(zip: &mut ZipArchive<File>, work: &Path) -> Result<()> {
    for index in 0..zip.len() {
        let mut entry = zip
            .by_index(index)
            .map_err(|error| CoreError::Invalid(format!("备份条目损坏：{error}")))?;
        let name = entry.name().to_owned();
        let Some(relative) = safe_archive_relative(&name) else {
            continue;
        };
        if !relative
            .file_name()
            .and_then(|file_name| file_name.to_str())
            .map(include_name)
            .unwrap_or(false)
        {
            continue;
        }
        let target = work.join(&relative);
        if let Some(parent) = target.parent() {
            fs::create_dir_all(parent)?;
        }
        if !entry.is_dir() {
            let mut file = File::create(&target)?;
            std::io::copy(&mut entry, &mut file)?;
        }
    }
    Ok(())
}

fn normalize_android_cards(work: &Path) -> Result<()> {
    let cards = work.join("cards");
    if !cards.is_dir() {
        return Ok(());
    }
    for entry in fs::read_dir(cards)? {
        let entry = entry?;
        let directory = entry.path();
        let android_cover = directory.join("cover");
        let desktop_cover = directory.join("cover.png");
        if android_cover.is_file() && !desktop_cover.exists() {
            fs::copy(&android_cover, &desktop_cover)?;
        }
    }
    Ok(())
}

fn copy_files(source: &Path, destination: &Path) -> Result<()> {
    if !source.is_dir() {
        return Ok(());
    }
    fs::create_dir_all(destination)?;
    for entry in fs::read_dir(source)? {
        let entry = entry?;
        let path = entry.path();
        let target = destination.join(entry.file_name());
        if path.is_dir() {
            copy_files(&path, &target)?;
        } else if path.is_file()
            && include_file(&path)
            && path.file_name().and_then(|name| name.to_str()) != Some(EXTRAS)
        {
            if let Some(parent) = target.parent() {
                fs::create_dir_all(parent)?;
            }
            fs::copy(&path, &target)?;
        }
    }
    Ok(())
}

/// Android keeps presets, sheets, memory, skills and plugins as files under `files/`.
/// Desktop keeps the same payloads in SQLite documents. This maps the Android side
/// after a restore so the desktop UI can actually see them.
fn import_android_documents(store: &Store, work: &Path) -> Result<()> {
    import_android_documents_filtered(
        store,
        work,
        &ExportSelection {
            settings: true,
            texts: true,
            illustrations: true,
            api: true,
            cards: true,
        },
    )
}

fn import_android_documents_filtered(
    store: &Store,
    work: &Path,
    selection: &ExportSelection,
) -> Result<()> {
    if selection.settings {
        import_json_documents(store, work, "presets", "preset")?;
        import_json_documents(store, work, "sheets", "sheet")?;
    }
    if selection.texts {
        import_json_documents(store, work, "memory", "memory")?;
    }

    let skills = work.join("skills");
    if selection.settings && skills.is_dir() {
        let mut custom: Vec<Value> = store
            .setting("writing_skills")?
            .and_then(|raw| serde_json::from_str::<Vec<Value>>(&raw).ok())
            .unwrap_or_default();
        for entry in fs::read_dir(&skills)? {
            let entry = entry?;
            let path = entry.path();
            if path.extension().and_then(|value| value.to_str()) != Some("json") {
                continue;
            }
            let Ok(text) = fs::read_to_string(&path) else {
                continue;
            };
            let Ok(value) = serde_json::from_str::<Value>(&text) else {
                continue;
            };
            let name = value
                .get("name")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|name| !name.is_empty())
                .map(ToOwned::to_owned)
                .unwrap_or_else(|| {
                    path.file_stem()
                        .and_then(|value| value.to_str())
                        .unwrap_or("Android Skill")
                        .to_owned()
                });
            if value
                .get("builtin")
                .and_then(Value::as_bool)
                .unwrap_or(false)
            {
                continue;
            }
            if !custom
                .iter()
                .any(|item| item.get("name").and_then(Value::as_str) == Some(name.as_str()))
            {
                custom.push(json!({
                    "name": name,
                    "description": value.get("description").and_then(Value::as_str).unwrap_or_default(),
                    "body": value.get("body").and_then(Value::as_str).unwrap_or_default(),
                    "builtin": false,
                }));
            }
        }
        custom.sort_by(|left, right| {
            left.get("name")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .cmp(
                    right
                        .get("name")
                        .and_then(Value::as_str)
                        .unwrap_or_default(),
                )
        });
        store.set_setting("writing_skills", Some(&serde_json::to_string(&custom)?))?;
    }

    let plugins = work.join("plugins");
    if selection.settings && plugins.is_dir() {
        for entry in fs::read_dir(&plugins)? {
            let entry = entry?;
            let path = entry.path();
            if path.extension().and_then(|value| value.to_str()) != Some("js") {
                continue;
            }
            let id = path
                .file_stem()
                .and_then(|value| value.to_str())
                .unwrap_or_default();
            if id.is_empty() {
                continue;
            }
            let source = fs::read_to_string(&path)?;
            store.doc_put("plugin", id, id, &json!({ "source": source }).to_string())?;
        }
    }
    Ok(())
}

fn import_json_documents(store: &Store, work: &Path, directory: &str, kind: &str) -> Result<()> {
    let path = work.join(directory);
    if !path.is_dir() {
        return Ok(());
    }
    for entry in fs::read_dir(&path)? {
        let entry = entry?;
        let file = entry.path();
        if file.extension().and_then(|value| value.to_str()) != Some("json") {
            continue;
        }
        let Some(id) = file.file_stem().and_then(|value| value.to_str()) else {
            continue;
        };
        if id.is_empty() {
            continue;
        }
        let Ok(text) = fs::read_to_string(&file) else {
            continue;
        };
        // Only import payloads that the desktop parser can understand.
        let valid = match kind {
            "preset" => serde_json::from_str::<Value>(&text)
                .ok()
                .and_then(|value| value.get("prompts").cloned())
                .is_some(),
            "sheet" | "memory" => serde_json::from_str::<Value>(&text).is_ok(),
            _ => false,
        };
        if valid {
            store.doc_put(kind, id, id, &text)?;
        }
    }
    Ok(())
}

/// Put desktop documents back into the Android file layout inside `files/`.
/// Android ignores desktop documents otherwise; a round trip would lose them.
fn add_android_documents(
    store: &Store,
    zip: &mut ZipWriter<File>,
    options: SimpleFileOptions,
    written: &mut HashSet<String>,
) -> Result<()> {
    let mut used = HashSet::new();
    for doc in store.doc_list("preset")? {
        let Some(text) = store.doc_get("preset", &doc.id)? else {
            continue;
        };
        if serde_json::from_str::<Value>(&text)
            .ok()
            .and_then(|value| value.get("prompts").cloned())
            .is_none()
        {
            continue;
        }
        let name = unique_android_name(&doc.name, &doc.id, &mut used);
        let path = format!("files/presets/{name}.json");
        if !written.insert(path.clone()) {
            continue;
        }
        zip.start_file(path, options)
            .map_err(|error| CoreError::Invalid(format!("无法写入预设文件：{error}")))?;
        zip.write_all(text.as_bytes())?;
    }
    for doc in store.doc_list("sheet")? {
        let Some(text) = store.doc_get("sheet", &doc.id)? else {
            continue;
        };
        if serde_json::from_str::<Value>(&text).is_err() {
            continue;
        }
        let name = unique_android_name(&doc.name, &doc.id, &mut used);
        let path = format!("files/sheets/{name}.json");
        if !written.insert(path.clone()) {
            continue;
        }
        zip.start_file(path, options)
            .map_err(|error| CoreError::Invalid(format!("无法写入记录表文件：{error}")))?;
        zip.write_all(text.as_bytes())?;
    }
    for doc in store.doc_list("memory")? {
        let Some(text) = store.doc_get("memory", &doc.id)? else {
            continue;
        };
        if serde_json::from_str::<Value>(&text).is_err() {
            continue;
        }
        let id = unique_android_name(&doc.name, &doc.id, &mut used);
        let path = format!("files/memory/{id}.json");
        if !written.insert(path.clone()) {
            continue;
        }
        zip.start_file(path, options)
            .map_err(|error| CoreError::Invalid(format!("无法写入记忆文件：{error}")))?;
        zip.write_all(text.as_bytes())?;
    }
    for doc in store.doc_list("plugin")? {
        let Some(text) = store.doc_get("plugin", &doc.id)? else {
            continue;
        };
        let Some(source) = serde_json::from_str::<Value>(&text).ok().and_then(|value| {
            value
                .get("source")
                .and_then(Value::as_str)
                .map(ToOwned::to_owned)
        }) else {
            continue;
        };
        let name = android_file_name(&doc.id);
        let path = format!("files/plugins/{name}.js");
        if !written.insert(path.clone()) {
            continue;
        }
        zip.start_file(path, options)
            .map_err(|error| CoreError::Invalid(format!("无法写入插件文件：{error}")))?;
        zip.write_all(source.as_bytes())?;
    }
    if let Some(raw) = store.setting("writing_skills")? {
        if let Ok(skills) = serde_json::from_str::<Vec<Value>>(&raw) {
            for skill in skills {
                let Some(name) = skill.get("name").and_then(Value::as_str) else {
                    continue;
                };
                let id = skill.get("id").and_then(Value::as_str).unwrap_or(name);
                let name = unique_android_name(name, id, &mut used);
                let path = format!("files/skills/{name}.json");
                if !written.insert(path.clone()) {
                    continue;
                }
                zip.start_file(path, options)
                    .map_err(|error| CoreError::Invalid(format!("无法写入 Skill 文件：{error}")))?;
                zip.write_all(serde_json::to_string(&skill)?.as_bytes())?;
            }
        }
    }
    Ok(())
}

/// 选择性导出：按分类把桌面文档写成 Android 文件布局。
/// 返回（配置类条目数, 文本类条目数）。
fn add_android_documents_filtered(
    store: &Store,
    zip: &mut ZipWriter<File>,
    options: SimpleFileOptions,
    written: &mut HashSet<String>,
    include_settings: bool,
    include_texts: bool,
) -> Result<(usize, usize)> {
    let mut settings_count = 0usize;
    let mut texts_count = 0usize;
    let mut used = HashSet::new();

    if include_settings {
        for doc in store.doc_list("preset")? {
            let Some(text) = store.doc_get("preset", &doc.id)? else {
                continue;
            };
            if serde_json::from_str::<Value>(&text)
                .ok()
                .and_then(|value| value.get("prompts").cloned())
                .is_none()
            {
                continue;
            }
            let name = unique_android_name(&doc.name, &doc.id, &mut used);
            let path = format!("files/presets/{name}.json");
            if written.insert(path.clone()) {
                zip.start_file(path, options)
                    .map_err(|error| CoreError::Invalid(format!("无法写入预设文件：{error}")))?;
                zip.write_all(text.as_bytes())?;
                settings_count += 1;
            }
        }
        for doc in store.doc_list("sheet")? {
            let Some(text) = store.doc_get("sheet", &doc.id)? else {
                continue;
            };
            if serde_json::from_str::<Value>(&text).is_err() {
                continue;
            }
            let name = unique_android_name(&doc.name, &doc.id, &mut used);
            let path = format!("files/sheets/{name}.json");
            if written.insert(path.clone()) {
                zip.start_file(path, options)
                    .map_err(|error| CoreError::Invalid(format!("无法写入记录表文件：{error}")))?;
                zip.write_all(text.as_bytes())?;
                settings_count += 1;
            }
        }
        for doc in store.doc_list("style")? {
            let Some(text) = store.doc_get("style", &doc.id)? else {
                continue;
            };
            if serde_json::from_str::<Value>(&text).is_err() {
                continue;
            }
            let name = unique_android_name(&doc.name, &doc.id, &mut used);
            let path = format!("files/styles/{name}.json");
            if written.insert(path.clone()) {
                zip.start_file(path, options)
                    .map_err(|error| CoreError::Invalid(format!("无法写入文风文件：{error}")))?;
                zip.write_all(text.as_bytes())?;
                settings_count += 1;
            }
        }
        for doc in store.doc_list("plugin")? {
            let Some(text) = store.doc_get("plugin", &doc.id)? else {
                continue;
            };
            let Some(source) = serde_json::from_str::<Value>(&text).ok().and_then(|value| {
                value
                    .get("source")
                    .and_then(Value::as_str)
                    .map(ToOwned::to_owned)
            }) else {
                continue;
            };
            let name = android_file_name(&doc.id);
            let path = format!("files/plugins/{name}.js");
            if written.insert(path.clone()) {
                zip.start_file(path, options)
                    .map_err(|error| CoreError::Invalid(format!("无法写入插件文件：{error}")))?;
                zip.write_all(source.as_bytes())?;
                settings_count += 1;
            }
        }
        if let Some(raw) = store.setting("writing_skills")? {
            if let Ok(skills) = serde_json::from_str::<Vec<Value>>(&raw) {
                for skill in skills {
                    let Some(name) = skill.get("name").and_then(Value::as_str) else {
                        continue;
                    };
                    let id = skill.get("id").and_then(Value::as_str).unwrap_or(name);
                    let name = unique_android_name(name, id, &mut used);
                    let path = format!("files/skills/{name}.json");
                    if written.insert(path.clone()) {
                        zip.start_file(path, options).map_err(|error| {
                            CoreError::Invalid(format!("无法写入 Skill 文件：{error}"))
                        })?;
                        zip.write_all(serde_json::to_string(&skill)?.as_bytes())?;
                        settings_count += 1;
                    }
                }
            }
        }
    }

    if include_texts {
        for doc in store.doc_list("memory")? {
            let Some(text) = store.doc_get("memory", &doc.id)? else {
                continue;
            };
            if serde_json::from_str::<Value>(&text).is_err() {
                continue;
            }
            let id = unique_android_name(&doc.name, &doc.id, &mut used);
            let path = format!("files/memory/{id}.json");
            if written.insert(path.clone()) {
                zip.start_file(path, options)
                    .map_err(|error| CoreError::Invalid(format!("无法写入记忆文件：{error}")))?;
                zip.write_all(text.as_bytes())?;
                texts_count += 1;
            }
        }
    }

    Ok((settings_count, texts_count))
}

fn unique_android_name(name: &str, id: &str, used: &mut HashSet<String>) -> String {
    let base = android_file_name(name);
    if used.insert(base.clone()) {
        return base;
    }
    let suffix = android_file_name(id);
    let candidate = format!("{base}-{suffix}");
    if used.insert(candidate.clone()) {
        return candidate;
    }
    let mut index = 2;
    loop {
        let candidate = format!("{base}-{suffix}-{index}");
        if used.insert(candidate.clone()) {
            return candidate;
        }
        index += 1;
    }
}

fn android_file_name(value: &str) -> String {
    let cleaned = value
        .chars()
        .map(|character| match character {
            '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|' => '_',
            other => other,
        })
        .collect::<String>();
    if cleaned.trim().is_empty() {
        "未命名".into()
    } else {
        cleaned.trim().to_owned()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn portable_backup_is_android_readable_and_roundtrips() {
        let source = tempfile::tempdir().unwrap();
        let store = Store::open(source.path()).unwrap();
        let card = store
            .import_card(json!({"spec":"chara_card_v2","data":{"name":"备份卡","first_mes":"你好","tags":["测试","备份"]}}))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "继续").unwrap();
        store.commit_assistant(&chat.id, "回复", None).unwrap();
        store
            .doc_put("preset", "示例", "示例", "{\"prompts\":[]}")
            .unwrap();
        let archive = source.path().join("backup.zip");
        export_backup(&store, archive.to_str().unwrap()).unwrap();

        let file = File::open(&archive).unwrap();
        let mut zip = ZipArchive::new(file).unwrap();
        assert!(zip.by_name(MARKER).is_ok());
        assert!(zip.by_name(DB_ENTRY).is_ok());
        assert!(zip.by_name(SNAPSHOT).is_ok());
        assert!(zip.by_name("files/parink-desktop-docs.json").is_ok());
        assert!(zip
            .by_name(&format!("files/cards/{}/card.json", card.id))
            .is_ok());
        assert!(zip.by_name("files/presets/示例.json").is_ok());
        drop(zip);

        let portable = tempfile::tempdir().unwrap();
        let file = File::open(&archive).unwrap();
        let mut zip = ZipArchive::new(file).unwrap();
        let mut database = zip.by_name(DB_ENTRY).unwrap();
        let mut bytes = Vec::new();
        database.read_to_end(&mut bytes).unwrap();
        fs::write(portable.path().join("gorp.db"), bytes).unwrap();
        let connection = rusqlite::Connection::open(portable.path().join("gorp.db")).unwrap();
        let version: i64 = connection
            .pragma_query_value(None, "user_version", |row| row.get(0))
            .unwrap();
        assert_eq!(version, 2);
        let hash: String = connection
            .query_row(
                "SELECT identity_hash FROM room_master_table WHERE id=42",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(hash, ROOM_HASH);
        let tags: String = connection
            .query_row("SELECT tags FROM cards WHERE id=?1", [&card.id], |row| {
                row.get(0)
            })
            .unwrap();
        assert_eq!(tags, "测试,备份");

        let target = tempfile::tempdir().unwrap();
        let restored = Store::open(target.path()).unwrap();
        let preview = inspect_backup_file(&restored, File::open(&archive).unwrap()).unwrap();
        assert!(preview.selection.is_none());
        assert_eq!((preview.cards, preview.chats, preview.messages), (1, 1, 3));
        assert!(restored.list_cards().unwrap().is_empty());
        assert!(!target.path().join("rollback").exists());
        restore_backup_file(&restored, File::open(&archive).unwrap()).unwrap();
        assert_eq!(restored.list_cards().unwrap().len(), 1);
        assert_eq!(restored.all_messages(&chat.id).unwrap().len(), 3);
        assert!(target
            .path()
            .join("cards")
            .join(&card.id)
            .join("card.json")
            .is_file());
        assert!(restored.doc_get("preset", "示例").unwrap().is_some());
    }

    #[test]
    fn restores_android_export_without_desktop_snapshot() {
        let source = tempfile::tempdir().unwrap();
        let store = Store::open(source.path()).unwrap();
        let card = store
            .import_card(json!({"spec":"chara_card_v2","data":{"name":"安卓卡","first_mes":"开始","tags":["a","b"]}}))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "你好").unwrap();
        for (dir, name, body) in [
            ("presets", "安卓预设", r#"{"prompts":[]}"#),
            ("sheets", "安卓表格", "[]"),
            (
                "memory",
                &chat.id,
                r#"{"summaries":[],"tables":[],"options":null,"script":[]}"#,
            ),
            (
                "skills",
                "安卓写法",
                r#"{"name":"安卓写法","description":"","body":"正文"}"#,
            ),
            (
                "plugins",
                "安卓插件",
                "/*@gorp {\"id\":\"android\",\"name\":\"安卓插件\"} */\n0;",
            ),
        ] {
            let path = source.path().join(dir);
            fs::create_dir_all(&path).unwrap();
            let extension = if dir == "plugins" { "js" } else { "json" };
            fs::write(path.join(format!("{name}.{extension}")), body).unwrap();
        }
        let snapshot = store.snapshot_json().unwrap();
        let work = tempfile::tempdir().unwrap();
        let portable = build_portable_db(&snapshot, work.path()).unwrap();
        let archive = source.path().join("android.zip");
        let file = File::create(&archive).unwrap();
        let mut zip = ZipWriter::new(file);
        let options =
            SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
        zip.start_file(MARKER, options).unwrap();
        zip.write_all(b"{\"version\":1}").unwrap();
        let mut database = File::open(portable).unwrap();
        zip.start_file(DB_ENTRY, options).unwrap();
        std::io::copy(&mut database, &mut zip).unwrap();
        add_files(
            source.path(),
            source.path(),
            &mut zip,
            options,
            &mut HashSet::new(),
        )
        .unwrap();
        zip.finish().unwrap();

        let target = tempfile::tempdir().unwrap();
        let restored = Store::open(target.path()).unwrap();
        let preview = inspect_backup(&restored, archive.to_str().unwrap()).unwrap();
        assert!(preview.selection.is_none());
        assert_eq!((preview.cards, preview.chats, preview.messages), (1, 1, 2));
        assert!(!target.path().join("rollback").exists());
        restore_backup(&restored, archive.to_str().unwrap()).unwrap();
        let cards = restored.list_cards().unwrap();
        assert_eq!(cards.len(), 1);
        assert_eq!(cards[0].tags, vec!["a".to_owned(), "b".to_owned()]);
        assert_eq!(restored.all_messages(&chat.id).unwrap().len(), 2);
        assert!(restored.doc_get("preset", "安卓预设").unwrap().is_some());
        assert!(restored.doc_get("sheet", "安卓表格").unwrap().is_some());
        assert!(restored.doc_get("memory", &chat.id).unwrap().is_some());
        assert!(restored.doc_get("plugin", "安卓插件").unwrap().is_some());
        assert!(restored
            .setting("writing_skills")
            .unwrap()
            .unwrap_or_default()
            .contains("安卓写法"));
    }

    #[test]
    fn duplicate_document_names_get_unique_android_files() {
        let mut used = HashSet::new();
        assert_eq!(unique_android_name("izumi", "a", &mut used), "izumi");
        assert_eq!(unique_android_name("izumi", "b", &mut used), "izumi-b");
        assert_eq!(unique_android_name("izumi", "b", &mut used), "izumi-b-2");
    }

    #[test]
    fn corrupt_backup_leaves_original_data_readable() {
        let source = tempfile::tempdir().unwrap();
        let store = Store::open(source.path()).unwrap();
        let card = store
            .import_card(json!({"spec":"chara_card_v2","data":{"name":"原卡","first_mes":"你好"}}))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "继续").unwrap();
        store.commit_assistant(&chat.id, "原回复", None).unwrap();

        let broken = source.path().join("broken.zip");
        fs::write(&broken, b"not a zip archive").unwrap();
        let result = restore_backup(&store, broken.to_str().unwrap());
        assert!(result.is_err(), "损坏压缩包必须返回错误");

        // 原卡片、消息、卡文件都还在，没有被删空。
        assert_eq!(store.list_cards().unwrap().len(), 1);
        assert_eq!(store.all_messages(&chat.id).unwrap().len(), 3);
        assert!(source
            .path()
            .join("cards")
            .join(&card.id)
            .join("card.json")
            .is_file());
    }

    #[test]
    fn rollback_restores_cards_and_database_after_failure() {
        let source = tempfile::tempdir().unwrap();
        let store = Store::open(source.path()).unwrap();
        let card = store
            .import_card(
                json!({"spec":"chara_card_v2","data":{"name":"回滚卡","first_mes":"开场"}}),
            )
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "继续").unwrap();
        store.commit_assistant(&chat.id, "回复", None).unwrap();
        store
            .doc_put("preset", "保留", "保留", "{\"prompts\":[]}")
            .unwrap();

        let rollback = source.path().join("rollback").join("1700000000000");
        fs::create_dir_all(&rollback).unwrap();
        store.move_live_to_rollback(&rollback).unwrap();
        // 模拟安装中途失败：线上 cards 目录已被挪走，新库是空的。
        assert!(!source.path().join("cards").exists());

        store.restore_from_rollback(&rollback).unwrap();
        assert_eq!(store.list_cards().unwrap().len(), 1);
        assert_eq!(store.all_messages(&chat.id).unwrap().len(), 3);
        assert!(store.doc_get("preset", "保留").unwrap().is_some());
        assert!(source
            .path()
            .join("cards")
            .join(&card.id)
            .join("card.json")
            .is_file());
    }

    #[test]
    fn malformed_snapshot_archive_does_not_touch_live_data() {
        let source = tempfile::tempdir().unwrap();
        let store = Store::open(source.path()).unwrap();
        let card = store
            .import_card(json!({"spec":"chara_card_v2","data":{"name":"旧卡"}}))
            .unwrap();

        // 合法 zip，但既没有桌面快照也没有 Android 库文件。
        let archive = source.path().join("empty.zip");
        let file = File::create(&archive).unwrap();
        let mut writer = ZipWriter::new(file);
        let options =
            SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
        writer.start_file("files/readme.txt", options).unwrap();
        writer.write_all(b"hi").unwrap();
        writer.finish().unwrap();

        assert!(restore_backup(&store, archive.to_str().unwrap()).is_err());
        assert_eq!(store.list_cards().unwrap().len(), 1);
        assert_eq!(store.list_cards().unwrap()[0].id, card.id);
    }

    fn sample_profile() -> crate::model::ModelProfile {
        crate::model::ModelProfile {
            id: "prof-1".into(),
            name: "测试模型".into(),
            kind: "openai".into(),
            endpoint: "https://example.test/v1".into(),
            model: "parink-m1".into(),
            temperature: 0.7,
            max_tokens: 4096,
            updated_at: 0,
            service_id: "prof-1".into(),
            service_name: "测试模型".into(),
            size: "1024x1024".into(),
            style: String::new(),
            voice: String::new(),
            reasoning: None,
            context_size: 0,
        }
    }

    fn seed_selective_data(
        store: &Store,
        root: &Path,
    ) -> (crate::model::CardSummary, crate::model::ChatSummary) {
        let card = store
            .import_card(json!({"spec":"chara_card_v2","data":{"name":"勾选卡","first_mes":"开场","tags":["a"]}}))
            .unwrap();
        let chat = store.create_chat(&card.id, None).unwrap();
        store.append_user(&chat.id, "玩家说").unwrap();
        store.commit_assistant(&chat.id, "角色回", None).unwrap();
        store
            .doc_put("preset", "预设一", "预设一", r#"{"prompts":[]}"#)
            .unwrap();
        store
            .doc_put(
                "memory",
                &chat.id,
                "纪要",
                r#"{"summaries":[],"tables":[],"options":null,"script":[]}"#,
            )
            .unwrap();
        let illus_dir = root.join("illustrations").join(&chat.id);
        fs::create_dir_all(&illus_dir).unwrap();
        fs::write(illus_dir.join("index.json"), "[]").unwrap();
        fs::create_dir_all(root.join("images")).unwrap();
        fs::write(root.join("images").join("img1.png"), b"\x89PNG fake").unwrap();
        store.save_profile(&sample_profile()).unwrap();
        (card, chat)
    }

    fn zip_entry_names(archive: &Path) -> Vec<String> {
        let file = File::open(archive).unwrap();
        let mut zip = ZipArchive::new(file).unwrap();
        (0..zip.len())
            .filter_map(|index| {
                zip.by_index(index)
                    .ok()
                    .map(|entry| entry.name().to_owned())
            })
            .collect()
    }

    #[test]
    fn export_selected_only_includes_checked() {
        let source = tempfile::tempdir().unwrap();
        let store = Store::open(source.path()).unwrap();
        let (_card, chat) = seed_selective_data(&store, source.path());

        let selection = ExportSelection {
            settings: false,
            texts: true,
            illustrations: false,
            api: false,
            cards: false,
        };
        let archive = source.path().join("texts.zip");
        let report = export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &selection,
            &archive,
        )
        .unwrap();

        let names = zip_entry_names(&archive);
        assert!(
            names.iter().all(|name| !name.starts_with("files/cards/")),
            "未勾选项不应出现在包内"
        );
        assert!(names.iter().all(|name| !name.starts_with("files/setups/")));
        assert!(names
            .iter()
            .all(|name| !name.starts_with("files/illustrations/")));
        assert!(names.iter().all(|name| !name.starts_with("files/images/")));
        assert!(names.iter().all(|name| !name.starts_with("files/presets/")));
        assert!(names.iter().any(|name| name.starts_with("files/memory/")));
        assert!(names.iter().any(|name| name.as_str() == DB_ENTRY));

        assert!(report.texts.selected);
        assert!(!report.cards.selected);
        assert!(!report.illustrations.selected);
        assert!(!report.api.selected);
        assert!(!report.settings.selected);
        assert_eq!(report.entries, names.len());
        assert!(report.bytes > 0);
        // 文本分类条目数与包内 memory 文件一致。
        assert_eq!(
            report.texts.entries,
            names
                .iter()
                .filter(|name| name.starts_with("files/memory/"))
                .count()
        );
        assert!(!chat.id.is_empty());
    }

    #[test]
    fn export_selected_all_sections() {
        let source = tempfile::tempdir().unwrap();
        let store = Store::open(source.path()).unwrap();
        let (card, chat) = seed_selective_data(&store, source.path());

        let selection = ExportSelection {
            settings: true,
            texts: true,
            illustrations: true,
            api: true,
            cards: true,
        };
        let archive = source.path().join("all.zip");
        let report = export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &selection,
            &archive,
        )
        .unwrap();

        let names = zip_entry_names(&archive);
        assert!(names
            .iter()
            .any(|name| name == &format!("files/cards/{}/card.json", card.id)));
        assert!(names
            .iter()
            .any(|name| name.starts_with("files/illustrations/")));
        assert!(names.iter().any(|name| name.starts_with("files/images/")));
        assert!(names.iter().any(|name| name.starts_with("files/presets/")));
        assert!(names.iter().any(|name| name.starts_with("files/memory/")));

        let file = File::open(&archive).unwrap();
        let mut zip = ZipArchive::new(file).unwrap();
        let extras = read_entry(&mut zip, &format!("files/{EXTRAS}")).unwrap();
        let profiles = extras.get("profiles").and_then(Value::as_array).unwrap();
        assert_eq!(profiles.len(), 1);
        assert_eq!(profiles[0]["id"], "prof-1");

        assert!(report.cards.entries > 0);
        assert!(report.illustrations.entries > 0);
        assert!(report.settings.entries > 0);
        assert!(report.texts.entries > 0);
        assert_eq!(report.api.entries, 1);
        assert_eq!(report.entries, names.len());
        assert!(!chat.id.is_empty());
    }

    #[test]
    fn api_section_has_no_plaintext_key() {
        let source = tempfile::tempdir().unwrap();
        let store = Store::open(source.path()).unwrap();
        seed_selective_data(&store, source.path());
        let fake_key = "sk-fake-secret-9f8e7d6c5b4a";
        let fake_token = "tok-abcdef-123456";
        store.set_setting("api_key", Some(fake_key)).unwrap();
        store
            .set_setting("service_secret", Some(fake_token))
            .unwrap();

        let selection = ExportSelection {
            settings: false,
            texts: false,
            illustrations: false,
            api: true,
            cards: false,
        };
        let archive = source.path().join("api.zip");
        export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &selection,
            &archive,
        )
        .unwrap();

        let file = File::open(&archive).unwrap();
        let mut zip = ZipArchive::new(file).unwrap();
        for index in 0..zip.len() {
            let mut entry = zip.by_index(index).unwrap();
            let mut bytes = Vec::new();
            entry.read_to_end(&mut bytes).unwrap();
            let text = String::from_utf8_lossy(&bytes);
            assert!(!text.contains(fake_key), "明文 Key 不得进入导出包");
            assert!(!text.contains(fake_token), "明文 Token 不得进入导出包");
            assert!(!text.contains("apiKey"), "API 配置不应带 Key 字段");
        }

        let extras = read_entry(&mut zip, &format!("files/{EXTRAS}")).unwrap();
        let profiles = extras.get("profiles").and_then(Value::as_array).unwrap();
        assert_eq!(profiles.len(), 1);
        let profile = &profiles[0];
        assert!(profile.get("apiKey").is_none());
        assert!(profile.get("key").is_none());
        assert_eq!(profile["model"], "parink-m1");
    }

    #[test]
    fn export_selected_empty_selection_is_error_or_empty_zip() {
        let source = tempfile::tempdir().unwrap();
        let store = Store::open(source.path()).unwrap();
        seed_selective_data(&store, source.path());

        let selection = ExportSelection::default();
        let archive = source.path().join("empty.zip");
        let result = export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &selection,
            &archive,
        );
        // 行为选定：什么都不勾直接报错，不产出空包。
        assert!(result.is_err());
        assert!(!archive.exists());
    }

    #[test]
    fn restore_selective_texts_only_into_empty_store_succeeds() {
        let source = tempfile::tempdir().unwrap();
        let src_store = Store::open(source.path()).unwrap();
        let (_card, chat) = seed_selective_data(&src_store, source.path());
        src_store
            .doc_put("story", &chat.id, "剧情", r#"{"chapters":[]}"#)
            .unwrap();

        let archive = source.path().join("texts-only.zip");
        export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &ExportSelection {
                texts: true,
                ..Default::default()
            },
            &archive,
        )
        .unwrap();

        let target = tempfile::tempdir().unwrap();
        let dst_store = Store::open(target.path()).unwrap();
        restore_backup(&dst_store, archive.to_str().unwrap()).unwrap();

        assert!(dst_store.list_cards().unwrap().is_empty());
        assert!(!target.path().join("cards").exists());
        let chats = dst_store.recent_chats().unwrap();
        assert_eq!(chats.len(), 1);
        assert_eq!(chats[0].id, chat.id);
        assert_eq!(dst_store.all_messages(&chat.id).unwrap().len(), 3);
        assert!(dst_store.doc_get("memory", &chat.id).unwrap().is_some());
        assert!(dst_store.doc_get("story", &chat.id).unwrap().is_some());
        assert!(dst_store.doc_list("preset").unwrap().is_empty());
        assert!(dst_store.profiles().unwrap().is_empty());

        // 导入后的仅文本对话可继续追加消息，且外键约束在导入后已恢复开启。
        dst_store.append_user(&chat.id, "继续推进").unwrap();
        dst_store
            .commit_assistant(&chat.id, "后续回复", None)
            .unwrap();
        assert_eq!(dst_store.all_messages(&chat.id).unwrap().len(), 5);
        let preview = inspect_backup(&dst_store, archive.to_str().unwrap()).unwrap();
        let selection = preview.selection.unwrap();
        assert!(selection.texts && !selection.cards);
        assert_eq!((preview.cards, preview.chats, preview.messages), (0, 1, 3));
        assert_eq!(preview.replaced_chats, 1);
        assert_eq!(dst_store.all_messages(&chat.id).unwrap().len(), 5);
        restore_backup(&dst_store, archive.to_str().unwrap()).unwrap();
        assert_eq!(dst_store.all_messages(&chat.id).unwrap().len(), 3);
    }

    #[test]
    fn restore_selective_settings_only_preserves_unselected_live_data() {
        let source = tempfile::tempdir().unwrap();
        let src_store = Store::open(source.path()).unwrap();
        src_store.set_setting("theme", Some("light")).unwrap();
        src_store
            .doc_put("preset", "导入预设", "导入预设", r#"{"prompts":[]}"#)
            .unwrap();
        src_store
            .doc_put("style", "导入文风", "导入文风", r#"{"tone":"warm"}"#)
            .unwrap();
        src_store
            .doc_put("plugin", "导入插件", "导入插件", r#"{"source":"0;"}"#)
            .unwrap();

        let archive = source.path().join("settings-only.zip");
        export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &ExportSelection {
                settings: true,
                ..Default::default()
            },
            &archive,
        )
        .unwrap();

        let target = tempfile::tempdir().unwrap();
        let dst_store = Store::open(target.path()).unwrap();
        let (live_card, live_chat) = seed_selective_data(&dst_store, target.path());
        dst_store
            .set_setting("existing_key", Some("keep-me"))
            .unwrap();
        dst_store
            .set_setting("api_key", Some("sk-local-keep"))
            .unwrap();
        dst_store
            .doc_put("gallery", "gal-1", "图库", r#"{"items":[]}"#)
            .unwrap();

        restore_backup(&dst_store, archive.to_str().unwrap()).unwrap();

        assert_eq!(
            dst_store.setting("theme").unwrap().as_deref(),
            Some("light")
        );
        assert!(dst_store.doc_get("preset", "导入预设").unwrap().is_some());
        assert!(dst_store.doc_get("style", "导入文风").unwrap().is_some());
        assert!(dst_store.doc_get("plugin", "导入插件").unwrap().is_some());

        // 目标库原有角色卡、对话、插图、API、敏感设置及原有配置均未被清空。
        assert_eq!(dst_store.list_cards().unwrap().len(), 1);
        assert_eq!(dst_store.list_cards().unwrap()[0].id, live_card.id);
        assert_eq!(dst_store.all_messages(&live_chat.id).unwrap().len(), 3);
        assert!(dst_store
            .doc_get("memory", &live_chat.id)
            .unwrap()
            .is_some());
        assert!(dst_store.doc_get("preset", "预设一").unwrap().is_some());
        assert!(dst_store.doc_get("gallery", "gal-1").unwrap().is_some());
        assert_eq!(dst_store.profiles().unwrap().len(), 1);
        assert_eq!(
            dst_store.setting("existing_key").unwrap().as_deref(),
            Some("keep-me")
        );
        assert_eq!(
            dst_store.setting("api_key").unwrap().as_deref(),
            Some("sk-local-keep")
        );
        assert!(target
            .path()
            .join("cards")
            .join(&live_card.id)
            .join("card.json")
            .is_file());
        assert!(target
            .path()
            .join("illustrations")
            .join(&live_chat.id)
            .join("index.json")
            .is_file());
        assert!(target.path().join("images").join("img1.png").is_file());
    }

    #[test]
    fn restore_selective_illustrations_api_and_cards_merge_without_wiping_live_data() {
        // 源库准备三份单项包：仅插图、仅 API、仅角色卡。
        let source = tempfile::tempdir().unwrap();
        let src_store = Store::open(source.path()).unwrap();
        let (src_card, src_chat) = seed_selective_data(&src_store, source.path());
        src_store
            .doc_put("gallery", "src-gal", "源图库", r#"{"items":["img1.png"]}"#)
            .unwrap();
        fs::write(
            source.path().join("images").join("src-img.png"),
            b"\x89PNG src",
        )
        .unwrap();
        let src_illus = source.path().join("illustrations").join(&src_chat.id);
        fs::create_dir_all(&src_illus).unwrap();
        fs::write(src_illus.join("scene.json"), r#"{"scene":1}"#).unwrap();

        let illus_zip = source.path().join("illus.zip");
        export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &ExportSelection {
                illustrations: true,
                ..Default::default()
            },
            &illus_zip,
        )
        .unwrap();

        let api_zip = source.path().join("api.zip");
        export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &ExportSelection {
                api: true,
                ..Default::default()
            },
            &api_zip,
        )
        .unwrap();

        let cards_zip = source.path().join("cards.zip");
        export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &ExportSelection {
                cards: true,
                ..Default::default()
            },
            &cards_zip,
        )
        .unwrap();

        // 目标库先有自己的角色卡、对话、设置、另一个 API 配置与本地图片。
        let target = tempfile::tempdir().unwrap();
        let dst_store = Store::open(target.path()).unwrap();
        let dst_card = dst_store
            .import_card(
                json!({"spec":"chara_card_v2","data":{"name":"本地卡","first_mes":"本地开场"}}),
            )
            .unwrap();
        let dst_chat = dst_store.create_chat(&dst_card.id, None).unwrap();
        dst_store.append_user(&dst_chat.id, "本地发言").unwrap();
        dst_store.set_setting("local_opt", Some("1")).unwrap();
        let mut local_profile = sample_profile();
        local_profile.id = "prof-local".into();
        local_profile.name = "本地模型".into();
        local_profile.service_id = "prof-local".into();
        dst_store.save_profile(&local_profile).unwrap();
        fs::create_dir_all(target.path().join("images")).unwrap();
        fs::write(
            target.path().join("images").join("local.png"),
            b"\x89PNG local",
        )
        .unwrap();

        // 1) 仅插图导入：新增图库与图片，保留本地图片与其他分类。
        restore_backup(&dst_store, illus_zip.to_str().unwrap()).unwrap();
        assert!(dst_store.doc_get("gallery", "src-gal").unwrap().is_some());
        assert!(target.path().join("images").join("src-img.png").is_file());
        assert!(target.path().join("images").join("local.png").is_file());
        assert_eq!(dst_store.list_cards().unwrap().len(), 1);
        assert_eq!(dst_store.all_messages(&dst_chat.id).unwrap().len(), 2);

        // 2) 仅 API 导入：合入 prof-1，保留 prof-local 与本地数据。
        restore_backup(&dst_store, api_zip.to_str().unwrap()).unwrap();
        let profiles = dst_store.profiles().unwrap();
        assert_eq!(profiles.len(), 2);
        assert!(profiles.iter().any(|p| p.id == "prof-1"));
        assert!(profiles.iter().any(|p| p.id == "prof-local"));
        assert_eq!(
            dst_store.setting("local_opt").unwrap().as_deref(),
            Some("1")
        );

        // 3) 仅角色卡导入：新增 src_card，保留 dst_card 及其对话；再次导入同一卡片也不级联删对话。
        restore_backup(&dst_store, cards_zip.to_str().unwrap()).unwrap();
        let cards = dst_store.list_cards().unwrap();
        assert_eq!(cards.len(), 2);
        assert!(cards.iter().any(|c| c.id == src_card.id));
        assert!(cards.iter().any(|c| c.id == dst_card.id));
        assert_eq!(dst_store.all_messages(&dst_chat.id).unwrap().len(), 2);
        assert!(target
            .path()
            .join("cards")
            .join(&src_card.id)
            .join("card.json")
            .is_file());

        // 对同一张卡建一条对话后再次导入仅角色卡包，验证 ON CONFLICT DO UPDATE 不会级联清掉已有对话。
        let attached_chat = dst_store.create_chat(&src_card.id, None).unwrap();
        dst_store
            .append_user(&attached_chat.id, "卡上新对话")
            .unwrap();
        restore_backup(&dst_store, cards_zip.to_str().unwrap()).unwrap();
        assert_eq!(dst_store.all_messages(&attached_chat.id).unwrap().len(), 2);
    }

    #[test]
    fn restore_selective_without_explicit_selection_marker_infers_categories() {
        let source = tempfile::tempdir().unwrap();
        let src_store = Store::open(source.path()).unwrap();
        src_store.set_setting("inferred_theme", Some("ok")).unwrap();

        let archive = source.path().join("legacy-selective.zip");
        export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &ExportSelection {
                settings: true,
                ..Default::default()
            },
            &archive,
        )
        .unwrap();

        // 重写 marker 为仅含 `"selective":true`（无 `"selection"` 字段）的兼容包。
        let legacy = source.path().join("legacy-no-selection-field.zip");
        {
            let in_file = File::open(&archive).unwrap();
            let mut reader = ZipArchive::new(in_file).unwrap();
            let out_file = File::create(&legacy).unwrap();
            let mut writer = ZipWriter::new(out_file);
            let options =
                SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
            for idx in 0..reader.len() {
                let mut entry = reader.by_index(idx).unwrap();
                let name = entry.name().to_owned();
                let mut buf = Vec::new();
                entry.read_to_end(&mut buf).unwrap();
                writer.start_file(&name, options).unwrap();
                if name == MARKER {
                    writer
                        .write_all(br#"{"version":1,"at":1,"selective":true}"#)
                        .unwrap();
                } else {
                    writer.write_all(&buf).unwrap();
                }
            }
            writer.finish().unwrap();
        }

        let target = tempfile::tempdir().unwrap();
        let dst_store = Store::open(target.path()).unwrap();
        let (card, _) = seed_selective_data(&dst_store, target.path());

        restore_backup(&dst_store, legacy.to_str().unwrap()).unwrap();
        assert_eq!(
            dst_store.setting("inferred_theme").unwrap().as_deref(),
            Some("ok")
        );
        assert_eq!(dst_store.list_cards().unwrap().len(), 1);
        assert_eq!(dst_store.list_cards().unwrap()[0].id, card.id);
    }

    #[test]
    fn restore_selective_failure_rolls_back_without_wiping_unselected_data() {
        let target = tempfile::tempdir().unwrap();
        let dst_store = Store::open(target.path()).unwrap();
        let (card, chat) = seed_selective_data(&dst_store, target.path());

        let broken = target.path().join("broken-selective.zip");
        let file = File::create(&broken).unwrap();
        let mut writer = ZipWriter::new(file);
        let options =
            SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
        writer.start_file(MARKER, options).unwrap();
        writer
            .write_all(br#"{"version":1,"at":1,"selective":true,"selection":{"settings":false,"texts":false,"illustrations":false,"api":false,"cards":true}}"#)
            .unwrap();
        writer.start_file(SNAPSHOT, options).unwrap();
        writer
            .write_all(
                json!({
                    "format": "gorp-backup/1",
                    "exportedAt": 1,
                    "cards": [{ "summary": { "id": "../bad-card" }, "raw": {} }],
                    "chats": [],
                    "messages": [],
                    "documents": [],
                    "settings": [],
                    "profiles": []
                })
                .to_string()
                .as_bytes(),
            )
            .unwrap();
        writer.finish().unwrap();

        assert!(restore_backup(&dst_store, broken.to_str().unwrap()).is_err());
        assert_eq!(dst_store.list_cards().unwrap().len(), 1);
        assert_eq!(dst_store.list_cards().unwrap()[0].id, card.id);
        assert_eq!(dst_store.all_messages(&chat.id).unwrap().len(), 3);
        assert!(target
            .path()
            .join("illustrations")
            .join(&chat.id)
            .join("index.json")
            .is_file());
    }

    #[test]
    fn restore_full_backup_still_replaces_existing_store() {
        let source = tempfile::tempdir().unwrap();
        let src_store = Store::open(source.path()).unwrap();
        let (src_card, _) = seed_selective_data(&src_store, source.path());
        src_store.set_setting("from_full", Some("yes")).unwrap();
        let archive = source.path().join("full.zip");
        export_backup(&src_store, archive.to_str().unwrap()).unwrap();

        let target = tempfile::tempdir().unwrap();
        let dst_store = Store::open(target.path()).unwrap();
        let extra_card = dst_store
            .import_card(json!({"spec":"chara_card_v2","data":{"name":"将被全量替换掉的卡"}}))
            .unwrap();
        dst_store.set_setting("extra_only", Some("gone")).unwrap();

        restore_backup(&dst_store, archive.to_str().unwrap()).unwrap();
        let cards = dst_store.list_cards().unwrap();
        assert_eq!(cards.len(), 1);
        assert_eq!(cards[0].id, src_card.id);
        assert_ne!(cards[0].id, extra_card.id);
        assert_eq!(
            dst_store.setting("from_full").unwrap().as_deref(),
            Some("yes")
        );
        assert!(dst_store.setting("extra_only").unwrap().is_none());
    }

    #[test]
    fn full_backup_omits_credentials_and_leaves_target_vault_intact() {
        let source = tempfile::tempdir().unwrap();
        let src = Store::open(source.path()).unwrap();
        seed_selective_data(&src, source.path());
        src.set_setting("api_key", Some("test-source-key")).unwrap();
        src.set_setting(
            "image_services",
            Some(r#"[{"model":"keep","apiKey":"test-source-key"}]"#),
        )
        .unwrap();
        let vault_files = [
            ".vault.key",
            "secrets.enc",
            "secrets.enc.tmp",
            "keys.json",
            "keys.enc",
        ];
        for name in vault_files {
            fs::write(source.path().join(name), "test-source-key").unwrap();
        }
        let archive = source.path().join("full.zip");
        export_backup(&src, archive.to_str().unwrap()).unwrap();
        let mut zip = ZipArchive::new(File::open(&archive).unwrap()).unwrap();
        for name in vault_files {
            assert!(zip.by_name(&format!("files/{name}")).is_err());
        }
        for name in [SNAPSHOT, &format!("files/{EXTRAS}")] {
            let text = String::from_utf8(read_bytes(&mut zip, name).unwrap()).unwrap();
            assert!(!text.contains("test-source-key"));
        }
        drop(zip);

        let target = tempfile::tempdir().unwrap();
        let dst = Store::open(target.path()).unwrap();
        let target_vault = target.path().join("secrets.enc");
        fs::write(&target_vault, "test-local-vault").unwrap();
        restore_backup(&dst, archive.to_str().unwrap()).unwrap();
        assert_eq!(
            fs::read_to_string(target_vault).unwrap(),
            "test-local-vault"
        );
        assert_eq!(dst.profiles().unwrap().len(), 1);
        assert_eq!(
            dst.setting("image_services").unwrap().as_deref(),
            Some(r#"[{"model":"keep"}]"#)
        );
    }

    #[test]
    fn all_selected_round_trip_preserves_workbench_and_keeps_other_cards() {
        let source = tempfile::tempdir().unwrap();
        let src = Store::open(source.path()).unwrap();
        let (card, chat) = seed_selective_data(&src, source.path());
        let docs = [
            ("card_profile", card.id.as_str()),
            ("preset_profile", "preset-mod"),
            ("worldbook_profile", "linked-book"),
            ("setup", card.id.as_str()),
            ("threads", chat.id.as_str()),
        ];
        for (kind, id) in docs {
            src.doc_put(kind, id, id, r#"{"key":"literal-rule"}"#)
                .unwrap();
        }
        let binding = format!("worldbooks/bindings/{}.json", card.id);
        fs::create_dir_all(source.path().join("worldbooks/bindings")).unwrap();
        fs::write(source.path().join(&binding), r#"{"primary":"linked-book"}"#).unwrap();
        src.set_setting(
            "image_services",
            Some(r#"[{"model":"keep","apiKey":"test-source-key"}]"#),
        )
        .unwrap();
        let path = source.path().join("selected.zip");
        let selection = ExportSelection {
            cards: true,
            texts: true,
            illustrations: true,
            api: true,
            settings: true,
        };
        export_selected(
            source.path(),
            &source.path().join("gorp.db"),
            &selection,
            &path,
        )
        .unwrap();

        let target = tempfile::tempdir().unwrap();
        let dst = Store::open(target.path()).unwrap();
        let unrelated = dst.import_card(json!({"name":"Unrelated"})).unwrap();
        assert!(inspect_backup(&dst, path.to_str().unwrap())
            .unwrap()
            .selection
            .is_some());
        restore_backup(&dst, path.to_str().unwrap()).unwrap();
        assert_eq!(dst.list_cards().unwrap().len(), 2);
        assert!(dst.read_card(&unrelated.id).is_ok());
        for (kind, id) in docs {
            assert_eq!(
                dst.doc_get(kind, id).unwrap(),
                src.doc_get(kind, id).unwrap()
            );
        }
        assert_eq!(
            fs::read(target.path().join(&binding)).unwrap(),
            fs::read(source.path().join(&binding)).unwrap()
        );
        assert_eq!(
            dst.setting("image_services").unwrap().as_deref(),
            Some(r#"[{"model":"keep"}]"#)
        );
    }

    #[test]
    fn extract_files_rejects_windows_zip_slip_and_backslash_paths() {
        let dir = tempfile::tempdir().unwrap();
        let archive = dir.path().join("evil.zip");
        {
            let file = File::create(&archive).unwrap();
            let mut zip = ZipWriter::new(file);
            let options = SimpleFileOptions::default();
            for entry in [
                r"files/..\..\evil.txt",
                r"files/sub\gorp.db",
                r"files/C:\evil.txt",
                "files/../escape.txt",
                "files/cards/safe.txt",
            ] {
                zip.start_file(entry, options).unwrap();
                zip.write_all(b"payload").unwrap();
            }
            zip.finish().unwrap();
        }
        let work = dir.path().join("staging");
        fs::create_dir_all(&work).unwrap();
        let mut zip = ZipArchive::new(File::open(&archive).unwrap()).unwrap();
        extract_files(&mut zip, &work).unwrap();

        assert!(work.join("cards").join("safe.txt").is_file());
        assert!(!dir.path().join("evil.txt").exists());
        assert!(!dir.path().join("escape.txt").exists());
        assert!(!work.join("sub").exists());
        let top_entries: Vec<String> = fs::read_dir(&work)
            .unwrap()
            .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
            .collect();
        assert_eq!(top_entries, vec!["cards".to_owned()]);
    }

    #[test]
    fn full_restore_failure_rolls_back_db_and_all_data_dirs() {
        let target = tempfile::tempdir().unwrap();
        let store = Store::open(target.path()).unwrap();
        let card = store
            .import_card(json!({"spec":"chara_card_v2","data":{"name":"原卡"}}))
            .unwrap();
        fs::create_dir_all(target.path().join("worldbooks")).unwrap();
        fs::write(target.path().join("worldbooks/keep.json"), "wb-old").unwrap();
        fs::create_dir_all(target.path().join("illustrations")).unwrap();
        fs::write(target.path().join("illustrations/keep.png"), "ill-old").unwrap();
        fs::create_dir_all(target.path().join("scripts")).unwrap();
        fs::write(target.path().join("scripts/keep.js"), "js-old").unwrap();

        // Build a full backup whose snapshot has an unsafe card id so restore_json fails mid-install.
        let archive = target.path().join("bad-full.zip");
        {
            let file = File::create(&archive).unwrap();
            let mut zip = ZipWriter::new(file);
            let options = SimpleFileOptions::default();
            zip.start_file(MARKER, options).unwrap();
            zip.write_all(br#"{"version":1,"at":1}"#).unwrap();
            let bad_snapshot = json!({
                "format": "gorp-backup/1",
                "exportedAt": 1,
                "cards": [{ "summary": { "id": "../bad-id" }, "raw": {} }],
                "chats": [],
                "messages": [],
                "documents": [],
                "settings": [],
                "profiles": []
            });
            zip.start_file(SNAPSHOT, options).unwrap();
            zip.write_all(&serde_json::to_vec(&bad_snapshot).unwrap())
                .unwrap();
            zip.finish().unwrap();
        }

        assert!(restore_backup(&store, archive.to_str().unwrap()).is_err());
        assert_eq!(store.list_cards().unwrap().len(), 1);
        assert!(store.read_card(&card.id).is_ok());
        assert_eq!(
            fs::read_to_string(target.path().join("worldbooks/keep.json")).unwrap(),
            "wb-old"
        );
        assert_eq!(
            fs::read_to_string(target.path().join("illustrations/keep.png")).unwrap(),
            "ill-old"
        );
        assert_eq!(
            fs::read_to_string(target.path().join("scripts/keep.js")).unwrap(),
            "js-old"
        );
    }

    #[test]
    fn full_export_redacts_substring_secret_keys_and_malformed_service_json() {
        let source = tempfile::tempdir().unwrap();
        let src = Store::open(source.path()).unwrap();
        src.set_setting("openai_apiKey", Some("secret-1")).unwrap();
        src.set_setting("service_secret", Some("secret-2")).unwrap();
        src.set_setting("authToken", Some("secret-3")).unwrap();
        src.set_setting("image_services", Some("{not-json-secret-4"))
            .unwrap();
        src.set_setting("theme", Some("warm")).unwrap();

        let archive = source.path().join("redacted.zip");
        export_backup(&src, archive.to_str().unwrap()).unwrap();
        let mut zip = ZipArchive::new(File::open(&archive).unwrap()).unwrap();
        let snap_text = String::from_utf8(read_bytes(&mut zip, SNAPSHOT).unwrap()).unwrap();
        for leaked in ["secret-1", "secret-2", "secret-3", "secret-4"] {
            assert!(!snap_text.contains(leaked), "leaked {leaked}");
        }
        assert!(snap_text.contains("warm"));
    }

    /// 升级前导出的包只带旧名（`gorp-backup.json` / `gorp-snapshot.json` /
    /// `files/gorp-desktop-docs.json`）与旧 format 字符串 `gorp-backup/1`：必须仍能导入。
    #[test]
    fn restore_accepts_legacy_gorp_marker_snapshot_and_format() {
        let source = tempfile::tempdir().unwrap();
        let src = Store::open(source.path()).unwrap();
        src.set_setting("legacy_theme", Some("ok")).unwrap();
        let current = source.path().join("current.zip");
        export_backup(&src, current.to_str().unwrap()).unwrap();

        // 把新名全部改回旧名，模拟升级前的包。
        let legacy = source.path().join("legacy-gorp.zip");
        {
            let mut reader = ZipArchive::new(File::open(&current).unwrap()).unwrap();
            let mut writer = ZipWriter::new(File::create(&legacy).unwrap());
            let options =
                SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
            // 新包同时写了新旧两个标记，改回旧名后只保留一份。
            let mut emitted: HashSet<String> = HashSet::new();
            for idx in 0..reader.len() {
                let mut entry = reader.by_index(idx).unwrap();
                let name = entry.name().to_owned();
                let mut buf = Vec::new();
                entry.read_to_end(&mut buf).unwrap();
                let legacy_name = match name.as_str() {
                    MARKER => LEGACY_MARKER.to_owned(),
                    SNAPSHOT => LEGACY_SNAPSHOT.to_owned(),
                    _ if name == format!("files/{EXTRAS}") => format!("files/{LEGACY_EXTRAS}"),
                    _ => name,
                };
                if !emitted.insert(legacy_name.clone()) {
                    continue;
                }
                writer.start_file(&legacy_name, options).unwrap();
                writer.write_all(&buf).unwrap();
            }
            writer.finish().unwrap();
        }

        let target = tempfile::tempdir().unwrap();
        let dst = Store::open(target.path()).unwrap();
        restore_backup(&dst, legacy.to_str().unwrap()).unwrap();
        assert_eq!(dst.setting("legacy_theme").unwrap().as_deref(), Some("ok"));
    }

    #[test]
    fn full_restore_then_reexport_has_no_duplicate_extras_or_documents() {
        let source = tempfile::tempdir().unwrap();
        let src = Store::open(source.path()).unwrap();
        src.doc_put("preset", "p:1", "A:B", r#"{"prompts":[]}"#)
            .unwrap();
        let first = source.path().join("first.zip");
        export_backup(&src, first.to_str().unwrap()).unwrap();

        let target = tempfile::tempdir().unwrap();
        let dst = Store::open(target.path()).unwrap();
        fs::create_dir_all(target.path().join("worldbooks")).unwrap();
        fs::write(target.path().join("worldbooks/stale.json"), "stale").unwrap();
        restore_backup(&dst, first.to_str().unwrap()).unwrap();

        assert!(!target.path().join("worldbooks/stale.json").exists());
        assert!(!target.path().join(EXTRAS).exists());
        assert_eq!(dst.doc_list("preset").unwrap().len(), 1);

        let second = target.path().join("second.zip");
        export_backup(&dst, second.to_str().unwrap()).unwrap();
        let zip = ZipArchive::new(File::open(&second).unwrap()).unwrap();
        let extras_count = zip
            .file_names()
            .filter(|name| *name == format!("files/{EXTRAS}"))
            .count();
        assert_eq!(extras_count, 1);
    }
}
