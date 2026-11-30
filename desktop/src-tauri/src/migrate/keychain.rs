//! 钥匙串搬迁：service 从 `dev.gorp.GoRP` 换成 `dev.parink.app`。
//!
//! 与数据目录搬迁解耦，单独一段：数据目录先搬好、`Store` 打开之后才能列出
//! 需要搬的 account（模型、服务、联网插件、图像/语音服务），再逐条搬。
//!
//! 规则：
//! - 读到旧条目 → 写新条目 → 立刻在标记里记一条，中断后可以续。
//! - 写新 service 失败不阻断：只记日志，运行时 `secrets::Entry` 会继续读旧 service。
//! - 旧条目一律不删，保留回滚。

use std::collections::BTreeSet;
use std::path::Path;

use serde::{Deserialize, Serialize};

use crate::secrets::{LEGACY_SERVICE, SERVICE};

/// 钥匙串迁移标记，与数据目录标记分开，互不影响。
pub const MARKER: &str = "keychain-migration.json";

/// Key 在 SQLite 里对应的服务列表设置项。
const MEDIA_SERVICE_KEYS: [(&str, &str); 2] =
    [("image_services", "image"), ("tts_services", "tts")];
/// 联网插件的 Key account。
const WEB_SEARCH_ACCOUNT: &str = "web-search";

/// 凭据后端抽象：真实实现走系统钥匙串，测试用内存实现。
pub trait SecretStore {
    fn get(&self, service: &str, account: &str) -> Result<Option<String>, String>;
    fn set(&self, service: &str, account: &str, secret: &str) -> Result<(), String>;
}

#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct Report {
    pub migrated: Vec<String>,
    pub already: usize,
    pub missing: usize,
    pub failed: Vec<String>,
    pub finished: bool,
}

impl Report {
    pub fn summary(&self) -> String {
        let failed = if self.failed.is_empty() {
            String::new()
        } else {
            format!("；失败（继续读旧值）：{}", self.failed.join(", "))
        };
        format!(
            "钥匙串迁移：新写 {} 条，已迁 {} 条，旧库无此条目 {} 条{}",
            self.migrated.len(),
            self.already,
            self.missing,
            failed
        )
    }
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct Marker {
    #[serde(default)]
    done: bool,
    /// 已处理过的 account（迁移成功或旧库本来就没有），用于中断后续跑。
    #[serde(default)]
    handled: BTreeSet<String>,
}

/// 按 account 列表搬迁。返回的 [`Report`] 只用于日志与测试断言。
pub fn run(store: &dyn SecretStore, accounts: &[String], new_root: &Path) -> Report {
    let mut marker = read_marker(new_root);
    if marker.done {
        return Report {
            already: accounts.len(),
            finished: true,
            ..Report::default()
        };
    }
    let mut report = Report::default();

    for account in accounts {
        if marker.handled.contains(account) {
            report.already += 1;
            continue;
        }
        let secret = match store.get(LEGACY_SERVICE, account) {
            Ok(Some(secret)) => secret,
            Ok(None) => {
                marker.handled.insert(account.clone());
                report.missing += 1;
                let _ = write_marker(new_root, &marker);
                continue;
            }
            Err(error) => {
                eprintln!("[keychain-migrate] 读取旧凭据 {account} 失败：{error}");
                report.failed.push(account.clone());
                continue;
            }
        };
        match store.set(SERVICE, account, &secret) {
            Ok(()) => {
                marker.handled.insert(account.clone());
                report.migrated.push(account.clone());
                let _ = write_marker(new_root, &marker);
            }
            Err(error) => {
                // 降级：不写标记，运行时继续读旧 service，下次启动再试。
                eprintln!("[keychain-migrate] 写入新 service 失败，继续读旧值：{account}：{error}");
                report.failed.push(account.clone());
            }
        }
    }

    if report.failed.is_empty() {
        marker.done = true;
        report.finished = write_marker(new_root, &marker).is_ok();
    }
    report
}

fn read_marker(root: &Path) -> Marker {
    std::fs::read(root.join(MARKER))
        .ok()
        .and_then(|body| serde_json::from_slice(&body).ok())
        .unwrap_or_default()
}

fn write_marker(root: &Path, marker: &Marker) -> Result<(), String> {
    let body = serde_json::to_vec_pretty(marker).map_err(|error| error.to_string())?;
    let temp = root.join(format!("{MARKER}.tmp"));
    std::fs::write(&temp, body).map_err(|error| error.to_string())?;
    std::fs::rename(&temp, root.join(MARKER)).map_err(|error| error.to_string())
}

/// 从已打开的数据仓库反推需要搬的 account。列不全时运行时的旧 service 回退仍然兜底。
pub fn accounts(store: &parink_core::Store) -> Vec<String> {
    let mut accounts = BTreeSet::new();
    if let Ok(profiles) = store.profiles() {
        for profile in profiles {
            accounts.insert(profile.id.clone());
            accounts.insert(format!("profile:{}", profile.id));
            if !profile.service_id.is_empty() {
                accounts.insert(format!("service:{}", profile.service_id));
            }
        }
    }
    for (key, prefix) in MEDIA_SERVICE_KEYS {
        for id in service_ids(store, key) {
            accounts.insert(format!("{prefix}:{id}"));
        }
    }
    accounts.insert(WEB_SEARCH_ACCOUNT.to_owned());
    accounts.into_iter().collect()
}

fn service_ids(store: &parink_core::Store, key: &str) -> Vec<String> {
    let raw = store
        .setting(key)
        .ok()
        .flatten()
        .unwrap_or_else(|| "[]".into());
    serde_json::from_str::<Vec<serde_json::Value>>(&raw)
        .unwrap_or_default()
        .iter()
        .filter_map(|item| item.get("id").and_then(|id| id.as_str()))
        .map(str::to_owned)
        .collect()
}

/// 真实后端：系统钥匙串。Android 的应用沙箱随包名一起换，没有可搬的旧库。
#[cfg(not(target_os = "android"))]
pub struct KeyringStore;

#[cfg(not(target_os = "android"))]
impl SecretStore for KeyringStore {
    fn get(&self, service: &str, account: &str) -> Result<Option<String>, String> {
        crate::secrets::read_service_secret(service, account)
    }

    fn set(&self, service: &str, account: &str, secret: &str) -> Result<(), String> {
        crate::secrets::write_service_secret(service, account, secret)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;
    use std::collections::BTreeMap;

    #[derive(Default)]
    struct MemoryStore {
        entries: RefCell<BTreeMap<(String, String), String>>,
        fail_writes: RefCell<BTreeSet<String>>,
    }

    impl MemoryStore {
        fn with_legacy(account: &str, secret: &str) -> Self {
            let store = Self::default();
            store.entries.borrow_mut().insert(
                (LEGACY_SERVICE.to_owned(), account.to_owned()),
                secret.to_owned(),
            );
            store
        }

        fn get_current(&self, account: &str) -> Option<String> {
            self.entries
                .borrow()
                .get(&(SERVICE.to_owned(), account.to_owned()))
                .cloned()
        }

        fn legacy_len(&self) -> usize {
            self.entries
                .borrow()
                .keys()
                .filter(|(service, _)| service == LEGACY_SERVICE)
                .count()
        }
    }

    impl SecretStore for MemoryStore {
        fn get(&self, service: &str, account: &str) -> Result<Option<String>, String> {
            Ok(self
                .entries
                .borrow()
                .get(&(service.to_owned(), account.to_owned()))
                .cloned())
        }

        fn set(&self, service: &str, account: &str, secret: &str) -> Result<(), String> {
            if self.fail_writes.borrow().contains(account) {
                return Err("模拟写入失败".into());
            }
            self.entries
                .borrow_mut()
                .insert((service.to_owned(), account.to_owned()), secret.to_owned());
            Ok(())
        }
    }

    fn temp_root(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "parink-keychain-{name}-{}-{}",
            std::process::id(),
            chrono::Local::now()
                .timestamp_nanos_opt()
                .unwrap_or_default()
        ));
        std::fs::create_dir_all(&dir).expect("create temp root");
        dir
    }

    #[test]
    fn moves_entries_to_new_service_and_keeps_legacy() {
        let root = temp_root("move");
        let store = MemoryStore::with_legacy("profile:p1", "sk-1");
        let report = run(&store, &["profile:p1".into()], &root);

        assert_eq!(report.migrated, vec!["profile:p1".to_owned()]);
        assert!(report.finished);
        assert_eq!(store.get_current("profile:p1").as_deref(), Some("sk-1"));
        // 旧条目不删。
        assert_eq!(store.legacy_len(), 1);
        assert!(root.join(MARKER).is_file());
    }

    #[test]
    fn resumes_from_marker_without_rewriting() {
        let root = temp_root("resume");
        let store = MemoryStore::with_legacy("profile:p1", "sk-1");
        let first = run(&store, &["profile:p1".into()], &root);
        assert_eq!(first.migrated.len(), 1);

        let second = run(&store, &["profile:p1".into()], &root);
        assert_eq!(second.migrated.len(), 0);
        assert_eq!(second.already, 1);
        assert!(second.finished);
    }

    #[test]
    fn degrades_on_write_failure_and_retries_next_boot() {
        let root = temp_root("degrade");
        let store = MemoryStore::with_legacy("service:s1", "sk-2");
        store.fail_writes.borrow_mut().insert("service:s1".into());

        let report = run(&store, &["service:s1".into()], &root);
        assert_eq!(report.failed, vec!["service:s1".to_owned()]);
        assert!(!report.finished);
        assert!(store.get_current("service:s1").is_none());
        assert_eq!(store.legacy_len(), 1);

        store.fail_writes.borrow_mut().clear();
        let retry = run(&store, &["service:s1".into()], &root);
        assert_eq!(retry.migrated, vec!["service:s1".to_owned()]);
        assert!(retry.finished);
    }

    #[test]
    fn counts_missing_accounts_and_still_finishes() {
        let root = temp_root("missing");
        let store = MemoryStore::default();
        let report = run(&store, &["web-search".into()], &root);

        assert_eq!(report.missing, 1);
        assert!(report.finished);
        assert!(store.get_current("web-search").is_none());
    }
}
