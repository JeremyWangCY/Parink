//! Kotlin `KeyVault.kt` 的 Rust 对等实现。
//!
//! 文件布局与 Android 完全一致：`GRPKEY1\n` + 一行 JSON 头 + `\n` + AES-256-GCM 密文。
//! 头整行作为 GCM 的 AAD，盐和 nonce 每次随机；明文只留在内存里。

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM};
use ring::pbkdf2::{derive, PBKDF2_HMAC_SHA256};
use ring::rand::{SecureRandom, SystemRandom};
use serde_json::{json, Value};
use std::num::NonZeroU32;
use thiserror::Error;

const MAGIC: &[u8] = b"GRPKEY1\n";
const KDF: &str = "PBKDF2WithHmacSHA256";
const ALG: &str = "AES-256-GCM";
pub const ITERATIONS: u32 = 210_000;
const MAX_ITERATIONS: u32 = 2_000_000;
const SALT_BYTES: usize = 16;
const NONCE_BYTES: usize = 12;

#[derive(Debug, Error)]
pub enum KeyVaultError {
    #[error("不是 Parink 的 Key 文件")]
    NotKeyFile,
    #[error("Key 文件头不完整")]
    Truncated,
    #[error("Key 文件头读不出来")]
    BadHeader,
    #[error("Key 文件用了这个版本不认识的加密方式")]
    Unsupported,
    #[error("密码不对，或 Key 文件已损坏")]
    WrongPassword,
    #[error("Key 文件内容读不出来")]
    BadPayload,
}

/// 解密 `keys.enc`；密码错误、密文被改动都返回 `WrongPassword`。
pub fn decrypt(blob: &[u8], password: &str) -> Result<Vec<u8>, KeyVaultError> {
    if blob.len() < MAGIC.len() + 2 || !blob.starts_with(MAGIC) {
        return Err(KeyVaultError::NotKeyFile);
    }
    let rest = &blob[MAGIC.len()..];
    let end = rest
        .iter()
        .position(|byte| *byte == b'\n')
        .ok_or(KeyVaultError::Truncated)?;
    let header = &rest[..end];
    let header_json: Value =
        serde_json::from_slice(header).map_err(|_| KeyVaultError::BadHeader)?;
    let kdf = header_json
        .get("kdf")
        .and_then(Value::as_str)
        .unwrap_or_default();
    let alg = header_json
        .get("alg")
        .and_then(Value::as_str)
        .unwrap_or_default();
    if kdf != KDF || alg != ALG {
        return Err(KeyVaultError::Unsupported);
    }
    let iterations = header_json
        .get("iter")
        .and_then(Value::as_u64)
        .ok_or(KeyVaultError::BadHeader)?;
    if iterations == 0 || iterations > MAX_ITERATIONS as u64 {
        return Err(KeyVaultError::BadHeader);
    }
    let salt = header_json
        .get("salt")
        .and_then(Value::as_str)
        .and_then(|text| BASE64.decode(text).ok())
        .ok_or(KeyVaultError::BadHeader)?;
    let nonce = header_json
        .get("nonce")
        .and_then(Value::as_str)
        .and_then(|text| BASE64.decode(text).ok())
        .filter(|bytes| bytes.len() == NONCE_BYTES)
        .ok_or(KeyVaultError::BadHeader)?;
    let ciphertext = &rest[end + 1..];
    if ciphertext.len() < 16 {
        return Err(KeyVaultError::Truncated);
    }
    let key = derive_key(password, &salt, iterations as u32)?;
    let key = LessSafeKey::new(
        UnboundKey::new(&AES_256_GCM, &key).map_err(|_| KeyVaultError::BadHeader)?,
    );
    let nonce = Nonce::try_assume_unique_for_key(&nonce).map_err(|_| KeyVaultError::BadHeader)?;
    let mut in_out = ciphertext.to_vec();
    let plain = key
        .open_in_place(nonce, Aad::from(header), &mut in_out)
        .map_err(|_| KeyVaultError::WrongPassword)?;
    Ok(plain.to_vec())
}

/// 生成与 Android 完全兼容的 `keys.enc`；主要给导出和回归测试用。
pub fn encrypt(plain: &[u8], password: &str) -> Result<Vec<u8>, KeyVaultError> {
    if password.is_empty() {
        return Err(KeyVaultError::BadHeader);
    }
    let mut salt = [0u8; SALT_BYTES];
    let mut nonce = [0u8; NONCE_BYTES];
    SystemRandom::new()
        .fill(&mut salt)
        .map_err(|_| KeyVaultError::BadHeader)?;
    SystemRandom::new()
        .fill(&mut nonce)
        .map_err(|_| KeyVaultError::BadHeader)?;
    let header = json!({
        "v": 1,
        "kdf": KDF,
        "iter": ITERATIONS,
        "salt": BASE64.encode(salt),
        "nonce": BASE64.encode(nonce),
        "alg": ALG,
    })
    .to_string()
    .into_bytes();
    let key = derive_key(password, &salt, ITERATIONS)?;
    let key = LessSafeKey::new(
        UnboundKey::new(&AES_256_GCM, &key).map_err(|_| KeyVaultError::BadHeader)?,
    );
    let nonce = Nonce::try_assume_unique_for_key(&nonce).map_err(|_| KeyVaultError::BadHeader)?;
    let mut output = plain.to_vec();
    key.seal_in_place_append_tag(nonce, Aad::from(&header), &mut output)
        .map_err(|_| KeyVaultError::BadHeader)?;
    let mut blob = Vec::with_capacity(MAGIC.len() + header.len() + 1 + output.len());
    blob.extend_from_slice(MAGIC);
    blob.extend_from_slice(&header);
    blob.push(b'\n');
    blob.extend_from_slice(&output);
    Ok(blob)
}

/// `keys.enc` 的明文结构：`{"services": {"服务 id": "Key"}}`。兼容 Kotlin 的 MapSerializer 输出。
pub fn parse_services(plain: &[u8]) -> Result<Vec<(String, String)>, KeyVaultError> {
    let value: Value = serde_json::from_slice(plain).map_err(|_| KeyVaultError::BadPayload)?;
    let services = value
        .get("services")
        .and_then(Value::as_object)
        .ok_or(KeyVaultError::BadPayload)?;
    Ok(services
        .iter()
        .filter_map(|(id, key)| key.as_str().map(|key| (id.clone(), key.to_owned())))
        .collect())
}

fn derive_key(password: &str, salt: &[u8], iterations: u32) -> Result<[u8; 32], KeyVaultError> {
    let rounds = NonZeroU32::new(iterations).ok_or(KeyVaultError::BadHeader)?;
    let mut key = [0u8; 32];
    derive(
        PBKDF2_HMAC_SHA256,
        rounds,
        salt,
        password.as_bytes(),
        &mut key,
    );
    Ok(key)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trips_android_key_file() {
        let plain = br#"{"services":{"svc-a":"sk-test-a","svc-b":"sk-test-b"}}"#;
        let blob = encrypt(plain, "correct horse").expect("encrypt");
        assert!(blob.starts_with(MAGIC));
        assert_eq!(decrypt(&blob, "correct horse").expect("decrypt"), plain);
        assert!(matches!(
            decrypt(&blob, "wrong"),
            Err(KeyVaultError::WrongPassword)
        ));
    }

    #[test]
    fn rejects_tampered_header_and_ciphertext() {
        let blob = encrypt(b"{\"services\":{\"a\":\"b\"}}", "pw").expect("encrypt");
        let mut changed = blob.clone();
        let header_at = MAGIC.len();
        changed[header_at] = b'}';
        assert!(decrypt(&changed, "pw").is_err());
        let mut changed_tail = blob;
        let last = changed_tail.len() - 1;
        changed_tail[last] ^= 1;
        assert!(matches!(
            decrypt(&changed_tail, "pw"),
            Err(KeyVaultError::WrongPassword)
        ));
    }

    #[test]
    fn parses_service_keys() {
        let plain = br#"{"services":{"s1":"k1","s2":"k2"}}"#;
        let values = parse_services(plain).expect("parse");
        assert_eq!(values.len(), 2);
        assert!(values.contains(&("s1".into(), "k1".into())));
    }
}
