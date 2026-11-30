//! 跨平台凭据存储封装：
//! - Windows / macOS / Linux：直接委托系统原生 `keyring::Entry`。
//! - Android：使用 `parink_core::keyvault`（AES-256-GCM）加密写入应用私有数据目录。

use std::fmt;
use std::path::PathBuf;
use std::sync::OnceLock;

static DATA_ROOT: OnceLock<PathBuf> = OnceLock::new();

/// 当前凭据条目的 service 名，与 bundle identifier 保持一致。
pub const SERVICE: &str = "dev.parink.app";
/// 旧 service 名。只用于「读旧值」，写永远落到 [`SERVICE`]。
pub const LEGACY_SERVICE: &str = "dev.gorp.GoRP";

fn legacy_service_for(service: &str) -> Option<&str> {
    (service == SERVICE).then_some(LEGACY_SERVICE)
}

pub fn init_data_root(root: PathBuf) {
    let _ = DATA_ROOT.set(root);
}

#[derive(Debug)]
pub enum Error {
    NoEntry,
    Other(String),
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::NoEntry => write!(f, "no matching entry found"),
            Self::Other(message) => write!(f, "{message}"),
        }
    }
}

impl std::error::Error for Error {}

#[cfg(not(target_os = "android"))]
pub struct Entry {
    inner: keyring::Entry,
    legacy: Option<keyring::Entry>,
}

#[cfg(not(target_os = "android"))]
impl Entry {
    pub fn new(service: &str, user: &str) -> Result<Self, Error> {
        let inner =
            keyring::Entry::new(service, user).map_err(|error| Error::Other(error.to_string()))?;
        let legacy = legacy_service_for(service)
            .map(|legacy| keyring::Entry::new(legacy, user))
            .transpose()
            .map_err(|error| Error::Other(error.to_string()))?;
        Ok(Self { inner, legacy })
    }

    /// 先读新 service；新条目缺失时退回旧 service，并在读取成功后把值补写进新 service。
    /// 补写失败只降级为「继续读旧值」，不阻断本次读取。
    pub fn get_password(&self) -> Result<String, Error> {
        match self.inner.get_password().map_err(map_keyring_err) {
            Ok(value) => Ok(value),
            Err(Error::NoEntry) => {
                let Some(legacy) = self.legacy.as_ref() else {
                    return Err(Error::NoEntry);
                };
                let value = legacy.get_password().map_err(map_keyring_err)?;
                if let Err(error) = self.inner.set_password(&value) {
                    eprintln!("[secrets] 旧凭据补写新 service 失败（继续读旧值）：{error}");
                }
                Ok(value)
            }
            Err(error) => Err(error),
        }
    }

    pub fn set_password(&self, password: &str) -> Result<(), Error> {
        self.inner.set_password(password).map_err(map_keyring_err)
    }

    pub fn delete_credential(&self) -> Result<(), Error> {
        self.inner.delete_credential().map_err(map_keyring_err)
    }
}

#[cfg(not(target_os = "android"))]
fn map_keyring_err(error: keyring::Error) -> Error {
    match error {
        keyring::Error::NoEntry => Error::NoEntry,
        other => Error::Other(other.to_string()),
    }
}

/// 直接按 service/account 读一条凭据，不做旧 service 回退。迁移逻辑自己决定读哪个 service。
#[cfg(not(target_os = "android"))]
pub fn read_service_secret(service: &str, account: &str) -> Result<Option<String>, String> {
    let entry = keyring::Entry::new(service, account).map_err(|error| error.to_string())?;
    match entry.get_password() {
        Ok(value) => Ok(Some(value)),
        Err(keyring::Error::NoEntry) => Ok(None),
        Err(error) => Err(error.to_string()),
    }
}

/// 直接按 service/account 写一条凭据，不做旧 service 回退。
#[cfg(not(target_os = "android"))]
pub fn write_service_secret(service: &str, account: &str, secret: &str) -> Result<(), String> {
    keyring::Entry::new(service, account)
        .map_err(|error| error.to_string())?
        .set_password(secret)
        .map_err(|error| error.to_string())
}

#[cfg(target_os = "android")]
mod android_vault {
    use super::{Error, DATA_ROOT};
    use std::collections::BTreeMap;
    use std::fs;
    use std::path::PathBuf;
    use std::sync::Mutex;

    static VAULT_LOCK: Mutex<()> = Mutex::new(());

    fn root_dir() -> Result<PathBuf, Error> {
        DATA_ROOT
            .get()
            .cloned()
            .ok_or_else(|| Error::Other("Android 数据目录尚未初始化".into()))
    }

    fn device_secret(root: &PathBuf) -> Result<String, Error> {
        let key_path = root.join(".vault.key");
        if let Ok(existing) = fs::read_to_string(&key_path) {
            let trimmed = existing.trim();
            if !trimmed.is_empty() {
                return Ok(trimmed.to_owned());
            }
        }
        let generated = format!(
            "{}{}",
            uuid::Uuid::new_v4().simple(),
            uuid::Uuid::new_v4().simple()
        );
        fs::create_dir_all(root).map_err(|err| Error::Other(err.to_string()))?;
        fs::write(&key_path, &generated).map_err(|err| Error::Other(err.to_string()))?;
        Ok(generated)
    }

    fn load_map(root: &PathBuf, secret: &str) -> Result<BTreeMap<String, String>, Error> {
        let vault_path = root.join("secrets.enc");
        if !vault_path.exists() {
            return Ok(BTreeMap::new());
        }
        let blob = fs::read(&vault_path).map_err(|err| Error::Other(err.to_string()))?;
        let plain = parink_core::keyvault::decrypt(&blob, secret)
            .map_err(|err| Error::Other(err.to_string()))?;
        serde_json::from_slice(&plain).map_err(|err| Error::Other(err.to_string()))
    }

    fn save_map(root: &PathBuf, secret: &str, map: &BTreeMap<String, String>) -> Result<(), Error> {
        let plain = serde_json::to_vec(map).map_err(|err| Error::Other(err.to_string()))?;
        let blob = parink_core::keyvault::encrypt(&plain, secret)
            .map_err(|err| Error::Other(err.to_string()))?;
        let vault_path = root.join("secrets.enc");
        let tmp_path = root.join("secrets.enc.tmp");
        fs::write(&tmp_path, blob).map_err(|err| Error::Other(err.to_string()))?;
        fs::rename(&tmp_path, &vault_path).map_err(|err| Error::Other(err.to_string()))?;
        Ok(())
    }

    pub struct Entry {
        key: String,
        legacy_key: Option<String>,
    }

    impl Entry {
        pub fn new(service: &str, user: &str) -> Result<Self, Error> {
            Ok(Self {
                key: format!("{service}:{user}"),
                legacy_key: super::legacy_service_for(service)
                    .map(|legacy| format!("{legacy}:{user}")),
            })
        }

        pub fn get_password(&self) -> Result<String, Error> {
            let _guard = VAULT_LOCK
                .lock()
                .map_err(|_| Error::Other("凭据库锁失效".into()))?;
            let root = root_dir()?;
            let secret = device_secret(&root)?;
            let map = load_map(&root, &secret)?;
            if let Some(value) = map.get(&self.key) {
                return Ok(value.clone());
            }
            let Some(legacy_key) = self.legacy_key.as_ref() else {
                return Err(Error::NoEntry);
            };
            let Some(value) = map.get(legacy_key) else {
                return Err(Error::NoEntry);
            };
            let value = value.clone();
            let mut next = map;
            next.insert(self.key.clone(), value.clone());
            save_map(&root, &secret, &next)?;
            Ok(value)
        }

        pub fn set_password(&self, password: &str) -> Result<(), Error> {
            let _guard = VAULT_LOCK
                .lock()
                .map_err(|_| Error::Other("凭据库锁失效".into()))?;
            let root = root_dir()?;
            let secret = device_secret(&root)?;
            let mut map = load_map(&root, &secret)?;
            map.insert(self.key.clone(), password.to_owned());
            save_map(&root, &secret, &map)
        }

        pub fn delete_credential(&self) -> Result<(), Error> {
            let _guard = VAULT_LOCK
                .lock()
                .map_err(|_| Error::Other("凭据库锁失效".into()))?;
            let root = root_dir()?;
            let secret = device_secret(&root)?;
            let mut map = load_map(&root, &secret)?;
            if map.remove(&self.key).is_none() {
                return Err(Error::NoEntry);
            }
            save_map(&root, &secret, &map)
        }
    }
}

#[cfg(target_os = "android")]
pub use android_vault::Entry;
