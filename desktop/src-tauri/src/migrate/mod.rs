//! bundle identifier 迁移：`dev.gorp.desktop` → `dev.parink.app`。
//!
//! 数据目录名就是 bundle identifier，改 identifier 等于换了数据目录；
//! 不做搬迁等于把用户已有的角色卡、对话、记录表全部静默丢掉。
//!
//! 调用点只有一处：`lib.rs` 的 `.setup()` 里，拿到新数据目录之后、
//! `secrets::init_data_root` 与 `Store::open` 之前。入参全是路径，
//! 不碰 `AppHandle`，所以可以拿临时目录单测。
//!
//! 约定：
//! - 完成判定只认原子标记 [`MARKER`]，不靠「目录存不存在」猜。
//! - 复制一律走临时目录 → 校验 → rename 就位 → 写标记，中途失败不留半成品。
//! - 旧目录只读不删，出问题可以直接回滚。

use std::fs;
use std::io;
use std::path::{Path, PathBuf};

// 钥匙串只在桌面端需要搬：Android 的应用沙箱随包名一起换，旧库不存在。
#[cfg(not(target_os = "android"))]
pub mod keychain;

/// 旧 bundle identifier，同时也是旧数据目录的目录名。
pub const LEGACY_IDENTIFIER: &str = "dev.gorp.desktop";
/// 迁移完成标记：只有搬迁全部成功后才写。
pub const MARKER: &str = "migration.json";
/// 主数据库文件名。
pub const DATABASE: &str = "gorp.db";

const STAGING_PREFIX: &str = ".migrating-";
const SHELVE_TAG: &str = ".aborted-";

/// 迁移结果，只用于日志与测试断言。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Outcome {
    /// 标记已在，什么都不做。
    AlreadyDone,
    /// 旧目录不存在：全新用户。
    NoLegacy,
    /// 正常搬完。
    Migrated {
        files: usize,
        bytes: u64,
        shelved: Option<PathBuf>,
    },
    /// 目标已有业务库，不覆盖，只补建缺失子目录。
    Merged { added_dirs: usize },
}

impl Outcome {
    pub fn summary(&self) -> String {
        match self {
            Self::AlreadyDone => "数据目录已迁移过（标记存在）".into(),
            Self::NoLegacy => "没有旧数据目录，全新用户，无需迁移".into(),
            Self::Migrated {
                files,
                bytes,
                shelved,
            } => {
                let shelved = shelved
                    .as_ref()
                    .map(|path| format!("；残留目录已挪到 {}", path.display()))
                    .unwrap_or_default();
                format!("已迁移 {files} 个文件 / {bytes} 字节{shelved}")
            }
            Self::Merged { added_dirs } => {
                format!("目标已有数据库，未覆盖；补建 {added_dirs} 个缺失子目录")
            }
        }
    }
}

/// 由新数据目录反推旧数据目录：两者是同一父目录下的兄弟（目录名 = identifier）。
pub fn legacy_root_for(new_root: &Path) -> Option<PathBuf> {
    new_root
        .parent()
        .map(|parent| parent.join(LEGACY_IDENTIFIER))
}

/// 执行搬迁。成功返回 [`Outcome`]，失败返回可读错误（调用方只记录日志，不阻断启动）。
pub fn run(new_root: &Path, legacy_root: &Path) -> Result<Outcome, String> {
    if new_root.join(MARKER).is_file() {
        return Ok(Outcome::AlreadyDone);
    }
    if !legacy_root.is_dir() {
        return Ok(Outcome::NoLegacy);
    }

    if has_business_database(new_root) {
        let added_dirs = supplement_dirs(legacy_root, new_root)
            .map_err(|error| format!("补建子目录失败：{error}"))?;
        return Ok(Outcome::Merged { added_dirs });
    }

    let parent = new_root
        .parent()
        .ok_or_else(|| format!("数据目录没有父目录：{}", new_root.display()))?;
    fs::create_dir_all(parent).map_err(|error| format!("创建父目录失败：{error}"))?;

    // 目标存在但只有残留（空壳）：挪去 `.aborted-<ts>` 留档，再在干净路径上就位。
    let shelved = match fs::read_dir(new_root) {
        Err(_) => None,
        Ok(mut entries) => {
            if entries.next().is_none() {
                // 纯空目录：直接删掉，走正常搬迁。
                fs::remove_dir(new_root).map_err(|error| format!("清理空数据目录失败：{error}"))?;
                None
            } else {
                let dest = shelve_path(new_root);
                fs::rename(new_root, &dest)
                    .map_err(|error| format!("挪开残留数据目录失败：{error}"))?;
                Some(dest)
            }
        }
    };

    let staging = staging_path(parent);
    remove_stale_staging(parent, &staging);

    let copied = match copy_tree(legacy_root, &staging) {
        Ok(copied) => copied,
        Err(error) => {
            let _ = fs::remove_dir_all(&staging);
            return Err(format!("复制数据目录失败：{error}"));
        }
    };
    if let Err(error) = verify(&staging, &copied) {
        let _ = fs::remove_dir_all(&staging);
        return Err(format!("迁移数据校验失败：{error}"));
    }
    if let Err(error) = fs::rename(&staging, new_root) {
        let _ = fs::remove_dir_all(&staging);
        return Err(format!("迁移目录落位失败：{error}"));
    }
    write_marker(new_root, &copied, shelved.as_deref())?;

    Ok(Outcome::Migrated {
        files: copied.files,
        bytes: copied.bytes,
        shelved,
    })
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Copied {
    files: usize,
    bytes: u64,
    has_database: bool,
}

fn has_business_database(root: &Path) -> bool {
    fs::metadata(root.join(DATABASE))
        .map(|meta| meta.is_file() && meta.len() > 0)
        .unwrap_or(false)
}

/// 旧目录里所有顶层子目录，在目标里缺哪个就建哪个；不搬文件、不覆盖。
fn supplement_dirs(legacy_root: &Path, new_root: &Path) -> io::Result<usize> {
    let mut added = 0;
    for entry in fs::read_dir(legacy_root)? {
        let entry = entry?;
        if !entry.file_type()?.is_dir() {
            continue;
        }
        let target = new_root.join(entry.file_name());
        if !target.exists() {
            fs::create_dir_all(&target)?;
            added += 1;
            eprintln!(
                "[migrate] 目标已有业务库，只补建子目录：{}",
                target.display()
            );
        }
    }
    Ok(added)
}

fn shelve_path(new_root: &Path) -> PathBuf {
    let name = new_root
        .file_name()
        .map(|name| name.to_string_lossy().into_owned())
        .unwrap_or_else(|| "data".into());
    let stamp = chrono::Local::now().format("%Y%m%d-%H%M%S");
    new_root.with_file_name(format!("{name}{SHELVE_TAG}{stamp}"))
}

fn staging_path(parent: &Path) -> PathBuf {
    parent.join(format!("{STAGING_PREFIX}{}", std::process::id()))
}

/// 清掉上次中断留下的临时目录，避免把旧文件混进本次复制。
fn remove_stale_staging(parent: &Path, keep: &Path) {
    let Ok(entries) = fs::read_dir(parent) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if path == keep || !path.is_dir() {
            continue;
        }
        let is_staging = path
            .file_name()
            .map(|name| name.to_string_lossy().starts_with(STAGING_PREFIX))
            .unwrap_or(false);
        if is_staging {
            let _ = fs::remove_dir_all(&path);
        }
    }
}

fn copy_tree(from: &Path, to: &Path) -> io::Result<Copied> {
    fs::create_dir_all(to)?;
    let mut copied = Copied {
        files: 0,
        bytes: 0,
        has_database: false,
    };
    copy_into(from, to, from, &mut copied)?;
    Ok(copied)
}

fn copy_into(from: &Path, to: &Path, legacy_root: &Path, copied: &mut Copied) -> io::Result<()> {
    for entry in fs::read_dir(from)? {
        let entry = entry?;
        let file_type = entry.file_type()?;
        let target = to.join(entry.file_name());
        if file_type.is_dir() {
            fs::create_dir_all(&target)?;
            copy_into(&entry.path(), &target, legacy_root, copied)?;
        } else if file_type.is_file() {
            let bytes = fs::copy(entry.path(), &target)?;
            copied.files += 1;
            copied.bytes += bytes;
            if entry.path() == legacy_root.join(DATABASE) {
                copied.has_database = true;
            }
        }
        // 符号链接等非常规条目直接跳过：数据目录里不该有，也不该跨设备复制。
    }
    Ok(())
}

/// 校验：文件数 / 总字节数与源目录一致，主库过 `PRAGMA integrity_check`。
fn verify(staging: &Path, copied: &Copied) -> Result<(), String> {
    let (files, bytes) = measure(staging).map_err(|error| format!("统计复制结果失败：{error}"))?;
    if files != copied.files || bytes != copied.bytes {
        return Err(format!(
            "文件数/大小不一致：源 {} 个 / {} 字节，副本 {} 个 / {} 字节",
            copied.files, copied.bytes, files, bytes
        ));
    }
    if copied.has_database {
        let ok = database_integrity_ok(&staging.join(DATABASE))?;
        if !ok {
            return Err(format!("{} 未通过 integrity_check", DATABASE));
        }
    }
    Ok(())
}

fn measure(root: &Path) -> io::Result<(usize, u64)> {
    let mut files = 0;
    let mut bytes = 0;
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        for entry in fs::read_dir(dir)? {
            let entry = entry?;
            let file_type = entry.file_type()?;
            if file_type.is_dir() {
                stack.push(entry.path());
            } else if file_type.is_file() {
                files += 1;
                bytes += entry.metadata()?.len();
            }
        }
    }
    Ok((files, bytes))
}

fn database_integrity_ok(path: &Path) -> Result<bool, String> {
    let connection =
        rusqlite::Connection::open(path).map_err(|error| format!("打开数据库失败：{error}"))?;
    let mut statement = connection
        .prepare("PRAGMA integrity_check")
        .map_err(|error| format!("integrity_check 无法执行：{error}"))?;
    let result: String = statement
        .query_row([], |row| row.get(0))
        .map_err(|error| format!("integrity_check 无返回：{error}"))?;
    Ok(result.eq_ignore_ascii_case("ok"))
}

fn write_marker(new_root: &Path, copied: &Copied, shelved: Option<&Path>) -> Result<(), String> {
    let marker = serde_json::json!({
        "from": LEGACY_IDENTIFIER,
        "to": new_root.file_name().map(|name| name.to_string_lossy().into_owned()),
        "at": chrono::Local::now().to_rfc3339(),
        "files": copied.files,
        "bytes": copied.bytes,
        "databaseChecked": copied.has_database,
        "shelved": shelved.map(|path| path.display().to_string()),
    });
    let body =
        serde_json::to_vec_pretty(&marker).map_err(|error| format!("标记序列化失败：{error}"))?;
    let path = new_root.join(MARKER);
    let temp = new_root.join(format!("{MARKER}.tmp"));
    fs::write(&temp, body).map_err(|error| format!("写标记失败：{error}"))?;
    fs::rename(&temp, &path).map_err(|error| format!("标记落位失败：{error}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_root(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "parink-migrate-{name}-{}-{}",
            std::process::id(),
            chrono::Local::now()
                .timestamp_nanos_opt()
                .unwrap_or_default()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).expect("create temp root");
        dir
    }

    fn write_file(root: &Path, relative: &str, body: &[u8]) {
        let path = root.join(relative);
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).expect("create parent");
        }
        fs::write(path, body).expect("write file");
    }

    fn build_legacy_artifacts(root: &Path) {
        fs::create_dir_all(root).expect("create legacy root");
        let connection = rusqlite::Connection::open(root.join(DATABASE)).expect("create db");
        connection
            .execute_batch("CREATE TABLE cards (id TEXT); INSERT INTO cards VALUES ('k1');")
            .expect("seed db");
        drop(connection);
        write_file(
            root,
            "cards/k1.json",
            b"{\"name\":\"\xe8\xa7\x92\xe8\x89\xb2\"}",
        );
        write_file(root, "chats/c1/messages.json", b"[]");
    }

    /// 分支 1：标记已在，直接返回，绝不重复搬。
    #[test]
    fn skips_when_marker_present() {
        let base = temp_root("marker");
        let legacy = base.join(LEGACY_IDENTIFIER);
        let target = base.join("dev.parink.app");
        build_legacy_artifacts(&legacy);
        fs::create_dir_all(&target).unwrap();
        write_file(&target, MARKER, b"{}");
        write_file(&target, "keep.txt", b"new");

        let outcome = run(&target, &legacy).expect("run");
        assert_eq!(outcome, Outcome::AlreadyDone);
        assert!(target.join("keep.txt").is_file());
        assert!(!target.join("cards").exists());
    }

    /// 分支 2：旧目录不存在 = 全新用户，什么都不做，也不写标记。
    #[test]
    fn noop_without_legacy_directory() {
        let base = temp_root("no-legacy");
        let legacy = base.join(LEGACY_IDENTIFIER);
        let target = base.join("dev.parink.app");

        let outcome = run(&target, &legacy).expect("run");
        assert_eq!(outcome, Outcome::NoLegacy);
        assert!(!target.exists());
        assert!(!target.join(MARKER).exists());
    }

    /// 分支 3：目标不存在 → 正常搬，旧目录保留。
    #[test]
    fn migrates_into_missing_target() {
        let base = temp_root("missing");
        let legacy = base.join(LEGACY_IDENTIFIER);
        let target = base.join("dev.parink.app");
        build_legacy_artifacts(&legacy);

        let outcome = run(&target, &legacy).expect("run");
        match outcome {
            Outcome::Migrated {
                files,
                bytes,
                shelved,
            } => {
                assert_eq!(files, 3);
                assert!(bytes > 0);
                assert!(shelved.is_none());
            }
            other => panic!("unexpected outcome: {other:?}"),
        }
        assert!(target.join("gorp.db").is_file());
        assert!(target.join("cards/k1.json").is_file());
        assert!(target.join("chats/c1/messages.json").is_file());
        assert!(target.join(MARKER).is_file());
        // 旧目录只读不删。
        assert!(legacy.join("gorp.db").is_file());
        // 临时目录不残留。
        assert!(fs::read_dir(&base).unwrap().flatten().all(|entry| !entry
            .file_name()
            .to_string_lossy()
            .starts_with(STAGING_PREFIX)));
    }

    /// 分支 3 变体：目标是已存在的空目录，直接落位、不留 `.aborted-*`。
    #[test]
    fn migrates_into_empty_existing_target() {
        let base = temp_root("empty-target");
        let legacy = base.join(LEGACY_IDENTIFIER);
        let target = base.join("dev.parink.app");
        build_legacy_artifacts(&legacy);
        fs::create_dir_all(&target).unwrap();

        let outcome = run(&target, &legacy).expect("run");
        assert!(matches!(outcome, Outcome::Migrated { shelved: None, .. }));
        assert!(target.join("cards/k1.json").is_file());
        assert!(target.join(MARKER).is_file());
    }

    /// 分支 4：目标是有残留的空壳 → 挪到 `.aborted-<ts>` 后再搬，旧残留不覆盖新数据。
    #[test]
    fn shelves_shell_target_before_migrating() {
        let base = temp_root("shell");
        let legacy = base.join(LEGACY_IDENTIFIER);
        let target = base.join("dev.parink.app");
        build_legacy_artifacts(&legacy);
        // 空壳：有目录结构但没有业务库。
        fs::create_dir_all(target.join("cards")).unwrap();
        write_file(&target, "cards/stale.json", b"stale");

        let outcome = run(&target, &legacy).expect("run");
        let shelved = match outcome {
            Outcome::Migrated { shelved, .. } => shelved.expect("shell should be shelved"),
            other => panic!("unexpected outcome: {other:?}"),
        };
        assert!(shelved
            .file_name()
            .unwrap()
            .to_string_lossy()
            .contains(SHELVE_TAG));
        assert!(shelved.join("cards/stale.json").is_file());
        assert!(!target.join("cards/stale.json").exists());
        assert!(target.join("cards/k1.json").is_file());
        assert!(target.join(MARKER).is_file());
    }

    /// 分支 5：目标已有非空业务库 → 不覆盖文件，只补建缺失子目录。
    #[test]
    fn merges_when_target_already_has_database() {
        let base = temp_root("merge");
        let legacy = base.join(LEGACY_IDENTIFIER);
        let target = base.join("dev.parink.app");
        build_legacy_artifacts(&legacy);
        write_file(&target, DATABASE, b"existing-db");
        write_file(&target, "cards/k1.json", b"{\"name\":\"keep\"}");

        let outcome = run(&target, &legacy).expect("run");
        assert_eq!(outcome, Outcome::Merged { added_dirs: 1 });
        assert_eq!(
            fs::read(target.join(DATABASE)).unwrap(),
            b"existing-db".to_vec()
        );
        assert_eq!(
            fs::read(target.join("cards/k1.json")).unwrap(),
            b"{\"name\":\"keep\"}".to_vec()
        );
        // 只补子目录，不搬旧文件。
        assert!(target.join("chats").is_dir());
        assert!(!target.join("chats/c1/messages.json").exists());
        assert!(!target.join(MARKER).exists());
    }

    /// 幂等：连跑两次，第二次只看到标记，数据不被二次覆盖。
    #[test]
    fn is_idempotent() {
        let base = temp_root("idempotent");
        let legacy = base.join(LEGACY_IDENTIFIER);
        let target = base.join("dev.parink.app");
        build_legacy_artifacts(&legacy);

        assert!(matches!(
            run(&target, &legacy).expect("first run"),
            Outcome::Migrated { .. }
        ));
        write_file(&target, "cards/k1.json", b"edited-after-migration");

        assert_eq!(
            run(&target, &legacy).expect("second run"),
            Outcome::AlreadyDone
        );
        assert_eq!(
            fs::read(target.join("cards/k1.json")).unwrap(),
            b"edited-after-migration".to_vec()
        );
    }

    /// 旧目录推导：同一父目录下的兄弟目录。
    #[test]
    fn derives_legacy_root_from_new_root() {
        let new_root = PathBuf::from("/data/dev.parink.app");
        assert_eq!(
            legacy_root_for(&new_root),
            Some(PathBuf::from("/data").join(LEGACY_IDENTIFIER))
        );
    }

    /// 真实旧数据目录里带着未合并的 `gorp.db-wal`：整棵树一起搬，
    /// 搬完必须还能读到只在 WAL 里的那些行。
    #[test]
    fn copies_uncheckpointed_wal() {
        let base = temp_root("wal");
        let legacy = base.join(LEGACY_IDENTIFIER);
        let target = base.join("dev.parink.app");
        fs::create_dir_all(&legacy).unwrap();

        let live = rusqlite::Connection::open(legacy.join(DATABASE)).unwrap();
        live.pragma_update(None, "journal_mode", "WAL").unwrap();
        live.execute_batch("CREATE TABLE cards (id TEXT); INSERT INTO cards VALUES ('k1');")
            .unwrap();

        // 连接还开着时抓一份现场，模拟进程被直接杀掉后留下的 db + -wal + -shm。
        let snapshot = base.join("snapshot");
        fs::create_dir_all(&snapshot).unwrap();
        for name in [DATABASE, "gorp.db-wal", "gorp.db-shm"] {
            let from = legacy.join(name);
            if from.is_file() {
                fs::copy(&from, snapshot.join(name)).unwrap();
            }
        }
        drop(live);
        fs::remove_dir_all(&legacy).unwrap();
        fs::rename(&snapshot, &legacy).unwrap();
        assert!(legacy.join("gorp.db-wal").is_file(), "现场里应当有 -wal");

        run(&target, &legacy).expect("run");

        let connection = rusqlite::Connection::open(target.join(DATABASE)).unwrap();
        let count: i64 = connection
            .query_row("SELECT COUNT(*) FROM cards", [], |row| row.get(0))
            .unwrap();
        assert_eq!(count, 1, "只在 WAL 里的行必须跟着过来");
        fs::remove_dir_all(&base).ok();
    }
}
