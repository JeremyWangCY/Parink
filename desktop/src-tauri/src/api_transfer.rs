//! Windows → Android 的 API 配置分享包。
//!
//! 复用 Kotlin `Transfer.kt` 的 `gorp-selective` 清单：选中的模型写成 Android
//! `api/services.json`，可选把对应服务的 Key 用 `KeyVault` 格式写进 `keys.enc`。
//! Android 原版「选择性导入」可以直接打开这个 zip。

use std::fs::File;
use std::io::{Read, Write};
use std::time::{SystemTime, UNIX_EPOCH};

use serde::Serialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use tauri::State;
use zip::write::SimpleFileOptions;
use zip::{ZipArchive, ZipWriter};

use crate::AppState;

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ApiExportResult {
    pub services: usize,
    pub keys: usize,
    pub bytes: u64,
    pub message: String,
}

/// One profile becomes one Android service with one chat model.
fn service_json(profile: &gorp_core::model::ModelProfile) -> Value {
    let kind_lower = profile.kind.to_ascii_lowercase();
    let model_kind = match kind_lower.as_str() {
        "embedding" => "EMBEDDING",
        "rerank" => "RERANK",
        _ => "CHAT",
    };
    let protocol = match kind_lower.as_str() {
        "claude" | "anthropic" => "CLAUDE",
        "gemini" => "GEMINI",
        "responses" => "RESPONSES",
        "embedding" | "rerank"
            if gorp_core::retrieval::infer_vendor(
                &kind_lower,
                &profile.endpoint,
                &profile.style,
            ) == "gemini" =>
        {
            "GEMINI"
        }
        _ => "OPENAI",
    };
    let model_id = format!("{}-model", profile.id);
    json!({
        "id": profile.id,
        "vendor": "custom",
        "name": profile.name,
        "baseUrl": profile.endpoint,
        "apiKey": "",
        "protocol": protocol,
        "models": [{
            "id": model_id,
            "model": profile.model,
            "kind": model_kind,
            "temperature": profile.temperature,
            "maxTokens": profile.max_tokens,
            "reasoning": profile.reasoning,
            "contextSize": profile.context_size,
            "style": profile.style,
        }],
    })
}

#[tauri::command]
pub fn export_api_bundle(
    path: String,
    profile_ids: Vec<String>,
    password: Option<String>,
    state: State<'_, AppState>,
) -> Result<ApiExportResult, String> {
    let profiles = state.store.profiles().map_err(|error| error.to_string())?;
    let selected: Vec<_> = profiles
        .into_iter()
        .filter(|profile| profile_ids.iter().any(|id| id == &profile.id))
        .collect();
    if selected.is_empty() {
        return Err("没有选中任何 API 配置".into());
    }
    let password = password.unwrap_or_default();
    if !password.is_empty() && password.chars().count() < 6 {
        return Err("导出 Key 的密码至少 6 位".into());
    }

    let services: Vec<Value> = selected.iter().map(service_json).collect();
    let defaults = json!({ "chat": format!("{}-model", selected[0].id) });
    let services_text = serde_json::to_string_pretty(&json!({
        "services": services,
        "defaults": defaults,
    }))
    .map_err(|error| error.to_string())?;
    let services_bytes = services_text.as_bytes();
    let services_sha = hex::encode(Sha256::digest(services_bytes));

    let mut items = Vec::new();
    for profile in &selected {
        let model_id = format!("{}-model", profile.id);
        items.push(json!({
            "id": format!("api:{}|{}", profile.id, model_id),
            "label": profile.name,
            "group": profile.name,
            "bytes": 512,
            "api": format!("{}|{}", profile.id, model_id),
        }));
    }

    let mut keys = Vec::new();
    if !password.is_empty() {
        for profile in &selected {
            let key = crate::commands::read_secret(&profile.id)?;
            if !key.trim().is_empty() {
                keys.push((profile.id.clone(), key));
            }
        }
    }
    let key_count = keys.len();
    let has_key_blob = !password.is_empty();
    let key_blob = if password.is_empty() {
        None
    } else {
        let payload = json!({ "services": keys.iter().cloned().collect::<std::collections::BTreeMap<_, _>>() });
        let bytes = serde_json::to_vec(&payload).map_err(|error| error.to_string())?;
        Some(gorp_core::keyvault::encrypt(&bytes, &password).map_err(|error| error.to_string())?)
    };

    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as u64)
        .unwrap_or(0);
    let manifest = json!({
        "format": "gorp-selective",
        "version": 1,
        "appVersion": env!("CARGO_PKG_VERSION"),
        "dbVersion": 2,
        "createdAt": now,
        "categories": {
            "api": {
                "count": items.len(),
                "bytes": services_bytes.len(),
                "files": [{ "path": "api/services.json", "sha256": services_sha, "bytes": services_bytes.len() }],
                "items": items,
            },
        },
        "keys": if has_key_blob {
            json!({ "present": true, "kdf": "PBKDF2WithHmacSHA256", "iterations": 210000 })
        } else {
            json!({ "present": false, "kdf": "", "iterations": 0 })
        },
    });
    let manifest_bytes = serde_json::to_vec_pretty(&manifest).map_err(|error| error.to_string())?;

    let file = File::create(&path).map_err(|error| format!("无法创建导出文件：{error}"))?;
    let mut zip = ZipWriter::new(file);
    let options = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
    zip.start_file("api/services.json", options)
        .map_err(|error| format!("无法写入 API 配置：{error}"))?;
    zip.write_all(services_bytes)
        .map_err(|error| format!("无法写入 API 配置：{error}"))?;
    if let Some(blob) = key_blob {
        zip.start_file("keys.enc", options)
            .map_err(|error| format!("无法写入 Key 文件：{error}"))?;
        zip.write_all(&blob)
            .map_err(|error| format!("无法写入 Key 文件：{error}"))?;
    }
    zip.start_file("gorp-export.json", options)
        .map_err(|error| format!("无法写入导出清单：{error}"))?;
    zip.write_all(&manifest_bytes)
        .map_err(|error| format!("无法写入导出清单：{error}"))?;
    zip.finish()
        .map_err(|error| format!("无法完成导出：{error}"))?;

    let bytes = std::fs::metadata(&path).map(|meta| meta.len()).unwrap_or(0);
    let message = if has_key_blob {
        format!(
            "已导出 {} 个 API 配置和 {} 个 Key",
            selected.len(),
            key_count
        )
    } else {
        format!("已导出 {} 个 API 配置（未包含 Key）", selected.len())
    };
    Ok(ApiExportResult {
        services: selected.len(),
        keys: key_count,
        bytes,
        message,
    })
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ApiImportResult {
    pub services: usize,
    pub models: usize,
    pub keys: usize,
    pub message: String,
}

fn read_json(zip: &mut ZipArchive<File>, name: &str) -> Result<Value, String> {
    let mut entry = zip
        .by_name(name)
        .map_err(|_| format!("分享包里缺少 {name}"))?;
    let mut bytes = Vec::new();
    entry
        .read_to_end(&mut bytes)
        .map_err(|error| format!("读取 {name} 失败：{error}"))?;
    serde_json::from_slice(&bytes).map_err(|error| format!("{name} 不是有效 JSON：{error}"))
}

fn read_optional_bytes(zip: &mut ZipArchive<File>, name: &str) -> Result<Option<Vec<u8>>, String> {
    let mut entry = match zip.by_name(name) {
        Ok(entry) => entry,
        Err(zip::result::ZipError::FileNotFound) => return Ok(None),
        Err(error) => return Err(format!("读取 {name} 失败：{error}")),
    };
    let mut bytes = Vec::new();
    entry
        .read_to_end(&mut bytes)
        .map_err(|error| format!("读取 {name} 失败：{error}"))?;
    Ok(Some(bytes))
}

/// 从 Android「选择性导出」zip 导入 API 配置；有 keys.enc 和密码时一并写入 Windows 凭据库。
#[tauri::command]
pub fn import_api_bundle(
    path: String,
    password: Option<String>,
    state: State<'_, AppState>,
) -> Result<ApiImportResult, String> {
    let file = File::open(&path).map_err(|error| format!("无法打开分享包：{error}"))?;
    let mut zip = ZipArchive::new(file).map_err(|error| format!("分享包无效：{error}"))?;
    let manifest = read_json(&mut zip, "gorp-export.json")?;
    if manifest.get("format").and_then(Value::as_str) != Some("gorp-selective") {
        return Err("不是 Parink 选择性导出包".into());
    }
    let root = read_json(&mut zip, "api/services.json")?;
    let services = root
        .get("services")
        .and_then(Value::as_array)
        .or_else(|| root.as_array())
        .ok_or_else(|| "分享包里没有 API 服务列表".to_string())?;

    let mut key_map = std::collections::BTreeMap::new();
    if let Some(password) = password.filter(|value| !value.trim().is_empty()) {
        if let Some(blob) = read_optional_bytes(&mut zip, "keys.enc")? {
            let plain = gorp_core::keyvault::decrypt(&blob, &password)
                .map_err(|error| format!("Key 文件解不开：{error}"))?;
            key_map = gorp_core::keyvault::parse_services(&plain)
                .map_err(|error| format!("Key 文件内容不对：{error}"))?
                .into_iter()
                .collect();
        }
    }

    let now = chrono::Utc::now().timestamp_millis();
    let mut imported_services = 0usize;
    let mut imported_models = 0usize;
    let mut imported_keys = 0usize;
    for service in services {
        let Some(sid) = service
            .get("id")
            .and_then(Value::as_str)
            .filter(|id| !id.is_empty())
        else {
            continue;
        };
        let service_name = service
            .get("name")
            .and_then(Value::as_str)
            .filter(|name| !name.is_empty())
            .unwrap_or(sid);
        let base_url = service
            .get("baseUrl")
            .and_then(Value::as_str)
            .filter(|url| !url.trim().is_empty())
            .unwrap_or("https://api.openai.com/v1");
        let protocol = service
            .get("protocol")
            .and_then(Value::as_str)
            .unwrap_or("OPENAI")
            .to_ascii_lowercase();
        let chat_kind = match protocol.as_str() {
            "claude" | "anthropic" => "claude",
            "gemini" => "gemini",
            "responses" => "responses",
            _ => "openai",
        };
        let models: Vec<Value> = service
            .get("models")
            .and_then(Value::as_array)
            .map(|models| {
                models
                    .iter()
                    .filter(|model| {
                        model
                            .get("kind")
                            .and_then(Value::as_str)
                            .map(|kind| kind != "IMAGE" && kind != "TTS")
                            .unwrap_or(true)
                    })
                    .cloned()
                    .collect()
            })
            .unwrap_or_default();
        if models.is_empty() {
            continue;
        }
        imported_services += 1;
        let multiple = models.len() > 1;
        for model in models {
            let model_name = model
                .get("model")
                .and_then(Value::as_str)
                .filter(|model| !model.is_empty());
            let Some(model_name) = model_name else {
                continue;
            };
            let model_id = model
                .get("id")
                .and_then(Value::as_str)
                .filter(|id| !id.is_empty())
                .unwrap_or(model_name);
            let profile_id = if multiple {
                format!("{sid}:{model_id}")
            } else {
                sid.to_string()
            };
            let label = if multiple {
                format!("{service_name} · {model_name}")
            } else {
                service_name.to_string()
            };
            let model_kind = model
                .get("kind")
                .and_then(Value::as_str)
                .unwrap_or("CHAT")
                .to_ascii_uppercase();
            let resolved_kind = match model_kind.as_str() {
                "EMBEDDING" => "embedding",
                "RERANK" => "rerank",
                _ => chat_kind,
            };
            let style = model
                .get("style")
                .and_then(Value::as_str)
                .map(str::to_owned)
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| {
                    if matches!(resolved_kind, "embedding" | "rerank") && protocol == "gemini" {
                        "gemini".into()
                    } else {
                        String::new()
                    }
                });
            let profile = gorp_core::model::ModelProfile {
                id: profile_id.clone(),
                name: label,
                kind: resolved_kind.to_string(),
                endpoint: base_url.to_string(),
                model: model_name.to_string(),
                temperature: model
                    .get("temperature")
                    .and_then(Value::as_f64)
                    .unwrap_or(0.7),
                max_tokens: model
                    .get("maxTokens")
                    .and_then(Value::as_i64)
                    .unwrap_or(8192),
                updated_at: now,
                service_id: sid.to_string(),
                service_name: service_name.to_string(),
                size: model
                    .get("size")
                    .and_then(Value::as_str)
                    .unwrap_or("1024x1024")
                    .to_string(),
                style,
                voice: model
                    .get("voice")
                    .and_then(Value::as_str)
                    .unwrap_or_default()
                    .to_string(),
                reasoning: model
                    .get("reasoning")
                    .and_then(Value::as_str)
                    .map(|value| value.trim().to_ascii_lowercase())
                    .filter(|value| !value.is_empty()),
                context_size: model
                    .get("contextSize")
                    .and_then(Value::as_i64)
                    .unwrap_or(0)
                    .max(0),
            };
            state
                .store
                .save_profile(&profile)
                .map_err(|error| format!("保存 API 配置失败：{error}"))?;
            imported_models += 1;
            if let Some(key) = key_map.get(sid) {
                if !key.trim().is_empty() {
                    let entry = crate::secrets::Entry::new("dev.gorp.GoRP", &profile_id)
                        .map_err(|error| format!("系统凭据库不可用：{error}"))?;
                    entry
                        .set_password(key)
                        .map_err(|error| format!("Key 写入失败：{error}"))?;
                    imported_keys += 1;
                }
            }
        }
    }
    if imported_services == 0 {
        return Err("分享包里没有可导入的对话模型".into());
    }
    let message = if imported_keys > 0 {
        format!(
            "已导入 {} 个服务、{} 个模型和 {} 个 Key",
            imported_services, imported_models, imported_keys
        )
    } else {
        format!(
            "已导入 {} 个服务、{} 个模型",
            imported_services, imported_models
        )
    };
    Ok(ApiImportResult {
        services: imported_services,
        models: imported_models,
        keys: imported_keys,
        message,
    })
}

#[cfg(test)]
mod tests {
    use super::service_json;

    #[test]
    fn writes_android_service_shape() {
        let profile = gorp_core::model::ModelProfile {
            id: "p1".into(),
            name: "Test".into(),
            kind: "openai".into(),
            endpoint: "https://example.test/v1".into(),
            model: "m1".into(),
            temperature: 0.7,
            max_tokens: 4096,
            updated_at: 0,
            service_id: "p1".into(),
            service_name: "Test".into(),
            size: "1024x1024".into(),
            style: String::new(),
            voice: String::new(),
            ..Default::default()
        };
        let value = service_json(&profile);
        assert_eq!(value["id"], "p1");
        assert_eq!(value["vendor"], "custom");
        assert_eq!(value["protocol"], "OPENAI");
        assert_eq!(value["models"][0]["id"], "p1-model");
        assert_eq!(value["models"][0]["kind"], "CHAT");
    }
}
