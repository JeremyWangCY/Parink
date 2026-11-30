use std::fs;
use std::time::Duration;

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use parink_core::model::DocumentSummary;
use serde::Serialize;
use serde_json::Value;
use tauri::State;

use super::profile::{read_secret, secret_entry, service_secret_entry};
use super::stringify;
use crate::secrets::Entry;
use crate::AppState;

#[tauri::command]
pub fn save_image_key(key: String) -> Result<(), String> {
    save_service_secret("image-service", &key, "图片")
}

#[tauri::command]
pub fn save_image_service_key(service_id: String, key: String) -> Result<(), String> {
    save_service_secret(&format!("image:{service_id}"), &key, "图片服务")
}

#[tauri::command]
pub fn save_tts_service_key(service_id: String, key: String) -> Result<(), String> {
    save_service_secret(&format!("tts:{service_id}"), &key, "语音服务")
}

#[tauri::command]
pub fn media_key_present(kind: String, service_id: String) -> Result<bool, String> {
    let prefix = match kind.as_str() {
        "image" => "image",
        "tts" => "tts",
        _ => return Err("未知的媒体服务类型".into()),
    };
    let entry =
        crate::secrets::Entry::new(crate::secrets::SERVICE, &format!("{prefix}:{service_id}"))
            .map_err(|error| format!("系统凭据库不可用：{error}"))?;
    Ok(match entry.get_password() {
        Ok(secret) => !secret.trim().is_empty(),
        Err(crate::secrets::Error::NoEntry) => false,
        Err(error) => return Err(format!("读取服务 Key 失败：{error}")),
    })
}

fn save_service_secret(service: &str, key: &str, label: &str) -> Result<(), String> {
    if key.is_empty() {
        return Ok(());
    }
    Entry::new(crate::secrets::SERVICE, service)
        .map_err(|error| format!("系统凭据库不可用：{error}"))?
        .set_password(key)
        .map_err(|error| format!("{label}密钥保存失败：{error}"))
}

#[tauri::command]
pub fn profile_key_present(profile_id: String, state: State<'_, AppState>) -> Result<bool, String> {
    if !read_secret(&profile_id)?.trim().is_empty() {
        return Ok(true);
    }
    let service_id = state
        .store
        .profile(&profile_id)
        .map_err(stringify)?
        .map(|profile| profile.service_id)
        .unwrap_or_default();
    if service_id.is_empty() || service_id == profile_id {
        return Ok(false);
    }
    Ok(!service_secret_entry(&service_id)?
        .get_password()
        .unwrap_or_default()
        .trim()
        .is_empty())
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct KeyImportResult {
    pub service_count: usize,
    pub applied_text: bool,
    pub kept_existing: bool,
    pub message: String,
}

/// 导入 Android `keys.enc`：解密后把每个服务 Key 存进 Windows 凭据库；
/// 若目标文本模型还没有 Key，则把文件里的第一个服务 Key 写给它。
/// 已有 Key 永不覆盖，避免一份旧文件把正在用的 Key 冲掉。
#[tauri::command]
pub fn import_key_file(
    path: String,
    password: String,
    profile_id: Option<String>,
    state: State<'_, AppState>,
) -> Result<KeyImportResult, String> {
    if password.is_empty() {
        return Err("请输入导出 Key 文件时设置的密码".into());
    }
    let blob = fs::read(&path).map_err(|error| format!("读取 Key 文件失败：{error}"))?;
    let plain = parink_core::keyvault::decrypt(&blob, &password).map_err(stringify)?;
    let services = parink_core::keyvault::parse_services(&plain).map_err(stringify)?;
    if services.is_empty() {
        return Err("Key 文件里没有可用的服务 Key".into());
    }
    for (service_id, key) in &services {
        if key.trim().is_empty() {
            continue;
        }
        if let Ok(entry) = Entry::new(
            crate::secrets::SERVICE,
            &format!("android-service:{service_id}"),
        ) {
            let _ = entry.set_password(key);
        }
    }
    let profiles = state.store.profiles().map_err(stringify)?;
    let target = profile_id
        .filter(|id| !id.trim().is_empty())
        .and_then(|id| profiles.iter().find(|profile| profile.id == id).cloned())
        .or_else(|| (profiles.len() == 1).then(|| profiles[0].clone()));
    let Some(target) = target else {
        return Ok(KeyImportResult {
            service_count: services.len(),
            applied_text: false,
            kept_existing: false,
            message: format!(
                "已解密 {} 个服务 Key 并存入凭据库；请先选择一个文本模型，再决定写给它哪一个。",
                services.len()
            ),
        });
    };
    let existing = read_secret(&target.id)?;
    if !existing.trim().is_empty() {
        return Ok(KeyImportResult {
            service_count: services.len(),
            applied_text: false,
            kept_existing: true,
            message: format!(
                "已解密 {} 个服务 Key；当前模型「{}」已有 Key，未覆盖。",
                services.len(),
                target.name
            ),
        });
    }
    let (service_id, key) = services
        .iter()
        .find(|(_, key)| !key.trim().is_empty())
        .ok_or_else(|| "Key 文件里的 Key 都是空值".to_owned())?;
    secret_entry(&target.id)?
        .set_password(key)
        .map_err(|error| format!("密钥写入失败：{error}"))?;
    Ok(KeyImportResult {
        service_count: services.len(),
        applied_text: true,
        kept_existing: false,
        message: format!(
            "已解密 {} 个服务 Key，并把服务 {} 的 Key 写给了「{}」。",
            services.len(),
            service_id,
            target.name
        ),
    })
}

#[tauri::command]
pub async fn generate_image(
    prompt: String,
    state: State<'_, AppState>,
) -> Result<DocumentSummary, String> {
    let prompt = prompt.trim().to_owned();
    if prompt.is_empty() {
        return Err("图片提示词为空".into());
    }
    let media = crate::media::image_config(&state.store)?;
    let api = parink_core::imagegen::ImageApi::from_name(&media.api).unwrap_or_else(|| {
        parink_core::imagegen::image_api_of(&media.endpoint, &media.model, &media.vendor)
    });
    if api.needs_key() && media.api_key.trim().is_empty() {
        return Err("这个生图服务还没有保存 API Key，请到「设置 → 模型」的服务卡片里填写".into());
    }
    let endpoint = media.endpoint;
    let model = media.model;
    let size = media.size;
    let api_key = media.api_key;
    let options = parink_core::imagegen::ImageOptions {
        api: media.api,
        vendor: media.vendor,
        style: media.style,
        workflow: media.workflow,
        steps: media.steps,
        cfg: media.cfg,
        sampler: media.sampler,
        ..Default::default()
    };
    let span = state
        .logger
        .span(
            crate::logger::RuntimeLogger::new_trace_id("img"),
            "media",
            "media.generate_image",
        )
        .model(&model)
        .input(&prompt)
        .meta(serde_json::json!({ "endpoint": endpoint, "size": size }));
    let bytes = match parink_core::imagegen::generate_ex(
        &parink_core::imagegen::ImageConfig {
            endpoint,
            model: model.clone(),
            api_key,
        },
        &prompt,
        &size,
        &options,
    )
    .await
    {
        Ok(bytes) => {
            span.finish_ok(
                format!("生图完成（{} KB）", bytes.len() / 1024),
                Some(format!("size={size}, bytes={}", bytes.len())),
            );
            bytes
        }
        Err(error) => {
            let msg = stringify(error);
            span.finish_err(format!("生图失败：{model}"), &msg, None);
            return Err(msg);
        }
    };
    let id = uuid::Uuid::new_v4().to_string();
    let directory = state.store.root().join("images");
    fs::create_dir_all(&directory).map_err(stringify)?;
    fs::write(directory.join(format!("{id}.png")), &bytes).map_err(stringify)?;
    let name: String = prompt.chars().take(40).collect();
    state
        .store
        .doc_put(
            "gallery",
            &id,
            &name,
            &serde_json::json!({ "path": format!("images/{id}.png"), "prompt": prompt, "size": size })
                .to_string(),
        )
        .map_err(stringify)?;
    state
        .store
        .doc_list("gallery")
        .map_err(stringify)?
        .into_iter()
        .find(|item| item.id == id)
        .ok_or_else(|| "图片已保存但索引读取失败".to_owned())
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SpeechReply {
    pub audio: String,
    pub format: String,
}

async fn synthesize_speech(
    config: &crate::media::MediaConfig,
    text: &str,
) -> Result<SpeechReply, String> {
    if config.endpoint.trim().is_empty() || config.model.trim().is_empty() {
        return Err("先在「设置 → 模型」登记语音服务和模型".into());
    }
    if config.api_key.trim().is_empty() {
        return Err("这个语音服务还没有保存 API Key".into());
    }
    let client = crate::http::shared()?;
    let endpoint = config.endpoint.trim().trim_end_matches('/');
    let vendor = config.vendor.to_ascii_lowercase();
    if vendor == "gemini" {
        let root = if endpoint.contains("/v1beta") || endpoint.contains("/v1") {
            endpoint.to_owned()
        } else {
            format!("{endpoint}/v1beta")
        };
        let url = format!("{root}/models/{}:generateContent", config.model);
        let body = serde_json::json!({
            "contents": [{ "parts": [{ "text": text }] }],
            "generationConfig": {
                "responseModalities": ["AUDIO"],
                "speechConfig": {
                    "voiceConfig": { "prebuiltVoiceConfig": { "voiceName": if config.size.is_empty() { "Kore" } else { config.size.as_str() } } }
                }
            }
        });
        let response = client
            .post(&url)
            .timeout(Duration::from_secs(90))
            .header("x-goog-api-key", &config.api_key)
            .json(&body)
            .send()
            .await
            .map_err(stringify)?;
        let status = response.status();
        let bytes = response.bytes().await.map_err(stringify)?.to_vec();
        if !status.is_success() {
            return Err(format!(
                "语音服务返回 {status}：{}",
                String::from_utf8_lossy(&bytes)
                    .chars()
                    .take(300)
                    .collect::<String>()
            ));
        }
        let value: Value = serde_json::from_slice(&bytes).map_err(stringify)?;
        let data = value["candidates"][0]["content"]["parts"]
            .as_array()
            .and_then(|parts| {
                parts
                    .iter()
                    .find_map(|part| part["inlineData"]["data"].as_str())
            })
            .ok_or_else(|| "Gemini 返回里没有音频".to_owned())?;
        let pcm = BASE64.decode(data).map_err(stringify)?;
        let wav = pcm_to_wav(&pcm, 24_000);
        return Ok(SpeechReply {
            audio: format!("data:audio/wav;base64,{}", BASE64.encode(wav)),
            format: "wav".into(),
        });
    }
    if vendor == "minimax" {
        let url = format!("{endpoint}/t2a_v2");
        let body = serde_json::json!({
            "model": config.model,
            "text": text,
            "stream": false,
            "voice_setting": { "voice_id": if config.size.is_empty() { "female-shaonv" } else { config.size.as_str() } },
            "audio_setting": { "format": "mp3" }
        });
        let response = client
            .post(&url)
            .timeout(Duration::from_secs(90))
            .bearer_auth(&config.api_key)
            .json(&body)
            .send()
            .await
            .map_err(stringify)?;
        let status = response.status();
        let bytes = response.bytes().await.map_err(stringify)?.to_vec();
        if !status.is_success() {
            return Err(format!(
                "语音服务返回 {status}：{}",
                String::from_utf8_lossy(&bytes)
                    .chars()
                    .take(300)
                    .collect::<String>()
            ));
        }
        let value: Value = serde_json::from_slice(&bytes).map_err(stringify)?;
        let hex_text = value["data"]["audio"]
            .as_str()
            .ok_or_else(|| "MiniMax 返回里没有音频".to_owned())?
            .trim();
        let audio = hex::decode(hex_text).map_err(|error| format!("音频解码失败：{error}"))?;
        return Ok(SpeechReply {
            audio: format!("data:audio/mp3;base64,{}", BASE64.encode(audio)),
            format: "mp3".into(),
        });
    }
    let url = if endpoint.ends_with("/audio/speech") {
        endpoint.to_owned()
    } else {
        format!("{endpoint}/audio/speech")
    };
    let body = serde_json::json!({
        "model": config.model,
        "input": text,
        "voice": if config.size.is_empty() { "alloy" } else { config.size.as_str() },
        "response_format": "mp3"
    });
    let response = client
        .post(&url)
        .timeout(Duration::from_secs(90))
        .bearer_auth(&config.api_key)
        .json(&body)
        .send()
        .await
        .map_err(stringify)?;
    let status = response.status();
    let bytes = response.bytes().await.map_err(stringify)?.to_vec();
    if !status.is_success() {
        return Err(format!(
            "语音服务返回 {status}：{}",
            String::from_utf8_lossy(&bytes)
                .chars()
                .take(300)
                .collect::<String>()
        ));
    }
    Ok(SpeechReply {
        audio: format!("data:audio/mp3;base64,{}", BASE64.encode(bytes)),
        format: "mp3".into(),
    })
}

/// 朗读：只使用模型页登记的语音服务和它自己的 Key，不碰正文模型的 Key。
#[tauri::command]
pub async fn speak_text(text: String, state: State<'_, AppState>) -> Result<SpeechReply, String> {
    let text = text.trim().to_owned();
    if text.is_empty() {
        return Err("朗读文本为空".into());
    }
    let config = crate::media::tts_config(&state.store)?;
    synthesize_speech(&config, &text).await
}

/// 测试媒体服务连通性（生图 / 语音），对齐 Kotlin `Probe.kt`。
#[tauri::command]
pub async fn test_media_service(
    kind: String,
    service_id: String,
    state: State<'_, AppState>,
) -> Result<String, String> {
    match kind.trim().to_ascii_lowercase().as_str() {
        "image" => {
            let media = crate::media::image_config_for(&state.store, Some(&service_id))?;
            if media.endpoint.trim().is_empty() || media.model.trim().is_empty() {
                return Err("请先填写生图服务的地址与模型".into());
            }
            let api = parink_core::imagegen::ImageApi::from_name(&media.api).unwrap_or_else(|| {
                parink_core::imagegen::image_api_of(&media.endpoint, &media.model, &media.vendor)
            });
            if api.needs_key() && media.api_key.trim().is_empty() {
                return Err("该生图服务尚未保存 API Key".into());
            }
            let bytes = parink_core::imagegen::generate_ex(
                &parink_core::imagegen::ImageConfig {
                    endpoint: media.endpoint,
                    model: media.model.clone(),
                    api_key: media.api_key,
                },
                "minimalist blue dot on white background",
                if media.size.is_empty() {
                    "512x512"
                } else {
                    media.size.as_str()
                },
                &parink_core::imagegen::ImageOptions {
                    api: media.api,
                    vendor: media.vendor,
                    style: String::new(),
                    workflow: media.workflow,
                    steps: media.steps.min(12),
                    cfg: media.cfg,
                    sampler: media.sampler,
                    ..Default::default()
                },
            )
            .await
            .map_err(stringify)?;
            Ok(format!(
                "生图连通成功（{} KB · {}）",
                (bytes.len() / 1024).max(1),
                media.model
            ))
        }
        "tts" => {
            let config = crate::media::tts_config_for(&state.store, Some(&service_id))?;
            let reply = synthesize_speech(&config, "你好").await?;
            Ok(format!(
                "语音连通成功（{} · {} KB）",
                reply.format,
                (reply.audio.len() / 1024).max(1)
            ))
        }
        other => Err(format!("不支持的媒体服务类型：{other}")),
    }
}

fn pcm_to_wav(pcm: &[u8], sample_rate: u32) -> Vec<u8> {
    let data_len = pcm.len() as u32;
    let mut wav = Vec::with_capacity(44 + pcm.len());
    wav.extend_from_slice(b"RIFF");
    wav.extend_from_slice(&(36 + data_len).to_le_bytes());
    wav.extend_from_slice(b"WAVEfmt ");
    wav.extend_from_slice(&16u32.to_le_bytes());
    wav.extend_from_slice(&1u16.to_le_bytes());
    wav.extend_from_slice(&1u16.to_le_bytes());
    wav.extend_from_slice(&sample_rate.to_le_bytes());
    wav.extend_from_slice(&(sample_rate * 2).to_le_bytes());
    wav.extend_from_slice(&2u16.to_le_bytes());
    wav.extend_from_slice(&16u16.to_le_bytes());
    wav.extend_from_slice(b"data");
    wav.extend_from_slice(&data_len.to_le_bytes());
    wav.extend_from_slice(pcm);
    wav
}

#[tauri::command]
pub fn image_data(id: String, state: State<'_, AppState>) -> Result<String, String> {
    if !id
        .chars()
        .all(|character| character.is_ascii_alphanumeric() || character == '-')
    {
        return Err("图片 id 无效".into());
    }
    let bytes = fs::read(state.store.root().join("images").join(format!("{id}.png")))
        .map_err(|error| format!("图片读取失败：{error}"))?;
    Ok(format!("data:image/png;base64,{}", BASE64.encode(bytes)))
}

#[tauri::command]
pub fn delete_image(id: String, state: State<'_, AppState>) -> Result<(), String> {
    if !id
        .chars()
        .all(|character| character.is_ascii_alphanumeric() || character == '-')
    {
        return Err("图片 id 无效".into());
    }
    let _ = fs::remove_file(state.store.root().join("images").join(format!("{id}.png")));
    state.store.doc_delete("gallery", &id).map_err(stringify)
}
