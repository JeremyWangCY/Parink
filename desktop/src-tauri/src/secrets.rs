//! 跨平台凭据存储封装：
//! - Windows / macOS / Linux：直接委托系统原生 `keyring::Entry`。
//! - Android：使用 `parink_core::keyvault`（AES-256-GCM）加密写入应用私有数据目录。

use std::fmt;
use std::path::PathBuf;
use std::sync::OnceLock;

static DATA_ROOT: OnceLock<PathBuf> = OnceLock::new();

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
}

#[cfg(not(target_os = "android"))]
impl Entry {
    pub fn new(service: &str, user: &str) -> Result<Self, Error> {
        keyring::Entry::new(service, user)
            .map(|inner| Self { inner })
            .map_err(|error| Error::Other(error.to_string()))
    }

    pub fn get_password(&self) -> Result<String, Error> {
        self.inner.get_password().map_err(map_keyring_err)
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
    }

    impl Entry {
        pub fn new(service: &str, user: &str) -> Result<Self, Error> {
            Ok(Self {
                key: format!("{service}:{user}"),
            })
        }

        pub fn get_password(&self) -> Result<String, Error> {
            let _guard = VAULT_LOCK
                .lock()
                .map_err(|_| Error::Other("凭据库锁失效".into()))?;
            let root = root_dir()?;
            let secret = device_secret(&root)?;
            let map = load_map(&root, &secret)?;
            map.get(&self.key).cloned().ok_or(Error::NoEntry)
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
