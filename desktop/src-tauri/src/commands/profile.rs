use crate::secrets::Entry;
use parink_core::llm::{list_models, stream_model};
use parink_core::model::{ModelConfig, ModelProfile, PromptMessage};
use serde::Deserialize;
use tauri::State;
use tokio_util::sync::CancellationToken;

use super::stringify;
use crate::AppState;

#[tauri::command]
pub async fn test_profile(
    profile_id: String,
    state: State<'_, AppState>,
) -> Result<String, String> {
    let profile = state
        .store
        .profile(&profile_id)
        .map_err(stringify)?
        .ok_or_else(|| "配置不存在".to_owned())?;
    let kind = profile.kind.trim().to_ascii_lowercase();
    let api_key = read_secret(&profile.id)?;
    if kind == "embedding" {
        let vendor = parink_core::retrieval::infer_vendor(&kind, &profile.endpoint, &profile.style);
        let cfg = parink_core::retrieval::RetrievalConfig {
            vendor,
            base_url: profile.endpoint,
            model: profile.model,
            api_key,
        };
        let vectors = parink_core::retrieval::embed(&cfg, &["hi".into()])
            .await
            .map_err(stringify)?;
        let dims = vectors.first().map(Vec::len).unwrap_or(0);
        return Ok(format!("{dims} 维"));
    }
    if kind == "rerank" {
        let vendor = parink_core::retrieval::infer_vendor(&kind, &profile.endpoint, &profile.style);
        let cfg = parink_core::retrieval::RetrievalConfig {
            vendor,
            base_url: profile.endpoint,
            model: profile.model,
            api_key,
        };
        let ranked =
            parink_core::retrieval::rerank(&cfg, "hi", &["hello".into(), "world".into()], 2)
                .await
                .map_err(stringify)?;
        return Ok(format!("排出 {} 条", ranked.len()));
    }
    let config = ModelConfig {
        kind: profile.kind,
        endpoint: profile.endpoint,
        model: profile.model,
        api_key,
        temperature: 0.0,
        max_tokens: 16,
        ..Default::default()
    };
    let prompt = vec![PromptMessage::user("只回复 OK 两个字母，不要解释。")];
    let span = state
        .logger
        .span(
            crate::logger::RuntimeLogger::new_trace_id("test"),
            "llm",
            "llm.test_profile",
        )
        .model(&config.model)
        .input(crate::logger::format_prompt_messages(&prompt))
        .meta(serde_json::json!({ "endpoint": config.endpoint, "kind": config.kind }));
    match stream_model(&config, &prompt, CancellationToken::new(), |_| {}).await {
        Ok(answer) => {
            let trimmed: String = answer.trim().chars().take(120).collect();
            span.finish_ok(
                format!("连通测试成功：{}", config.model),
                Some(trimmed.clone()),
            );
            Ok(trimmed)
        }
        Err(error) => {
            let msg = stringify(error);
            span.finish_err(format!("连通测试失败：{}", config.model), &msg, None);
            Err(msg)
        }
    }
}

#[tauri::command]
pub async fn list_profile_models(
    profile_id: Option<String>,
    endpoint: Option<String>,
    kind: Option<String>,
    api_key: Option<String>,
    state: State<'_, AppState>,
) -> Result<Vec<String>, String> {
    let profile = profile_id
        .as_deref()
        .filter(|id| !id.is_empty())
        .and_then(|id| state.store.profile(id).ok().flatten());
    let endpoint = endpoint
        .filter(|value| !value.trim().is_empty())
        .or_else(|| profile.as_ref().map(|item| item.endpoint.clone()))
        .ok_or_else(|| "接口地址不能为空".to_owned())?;
    let key = api_key
        .filter(|value| !value.trim().is_empty())
        .map(|value| value.trim().to_owned())
        .or_else(|| profile_id.as_deref().and_then(|id| read_secret(id).ok()))
        .unwrap_or_default();
    list_models(&ModelConfig {
        kind: kind
            .filter(|value| !value.trim().is_empty())
            .or_else(|| profile.as_ref().map(|item| item.kind.clone()))
            .unwrap_or_else(|| "openai".to_owned()),
        endpoint,
        model: String::new(),
        api_key: key,
        temperature: 0.0,
        max_tokens: 0,
        ..Default::default()
    })
    .await
    .map_err(stringify)
}

fn retrieval_config_for_profile(
    store: &parink_core::Store,
    profile_id: &str,
) -> Result<parink_core::retrieval::RetrievalConfig, String> {
    let profile = store
        .profile(profile_id)
        .map_err(stringify)?
        .ok_or_else(|| "模型配置不存在".to_owned())?;
    let vendor =
        parink_core::retrieval::infer_vendor(&profile.kind, &profile.endpoint, &profile.style);
    Ok(parink_core::retrieval::RetrievalConfig {
        vendor,
        base_url: profile.endpoint,
        model: profile.model,
        api_key: read_secret(&profile.id)?,
    })
}

#[tauri::command]
pub async fn embed_texts(
    profile_id: String,
    texts: Vec<String>,
    state: State<'_, AppState>,
) -> Result<Vec<Vec<f32>>, String> {
    let cfg = retrieval_config_for_profile(&state.store, &profile_id)?;
    parink_core::retrieval::embed(&cfg, &texts)
        .await
        .map_err(stringify)
}

#[tauri::command]
pub async fn rerank_documents(
    profile_id: String,
    query: String,
    documents: Vec<String>,
    top: Option<usize>,
    state: State<'_, AppState>,
) -> Result<Vec<(usize, f64)>, String> {
    let cfg = retrieval_config_for_profile(&state.store, &profile_id)?;
    let limit = top.unwrap_or(documents.len()).max(1);
    parink_core::retrieval::rerank(&cfg, &query, &documents, limit)
        .await
        .map_err(stringify)
}

#[tauri::command]
pub fn list_profiles(state: State<'_, AppState>) -> Result<Vec<ModelProfile>, String> {
    state.store.profiles().map_err(stringify)
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SaveProfileRequest {
    pub profile: ModelProfile,
    pub api_key: Option<String>,
}

#[tauri::command]
pub fn save_profile(
    request: SaveProfileRequest,
    state: State<'_, AppState>,
) -> Result<ModelProfile, String> {
    let mut profile = request.profile;
    if profile.id.is_empty() {
        profile.id = uuid::Uuid::new_v4().to_string();
    }
    profile.updated_at = parink_core::now_millis();
    if profile.endpoint.trim().is_empty() || profile.model.trim().is_empty() {
        return Err("接口地址与模型名称不能为空".into());
    }
    if profile.service_id.trim().is_empty() {
        profile.service_id = profile.id.clone();
    }
    if profile.service_name.trim().is_empty() {
        profile.service_name = profile.name.clone();
    }
    if let Some(key) = request.api_key.filter(|key| !key.is_empty()) {
        service_secret_entry(&profile.service_id)?
            .set_password(&key)
            .map_err(|error| format!("服务密钥保存失败：{error}"))?;
        // Kotlin 的同一个 Service 下所有模型共用一把 Key；保存时同步整组，
        // 否则老模型仍会拿旧 Key 发请求。
        let siblings = state.store.profiles().map_err(stringify)?;
        for item in siblings
            .iter()
            .filter(|item| item.service_id == profile.service_id)
        {
            secret_entry(&item.id)?
                .set_password(&key)
                .map_err(|error| format!("密钥同步失败：{error}"))?;
        }
        secret_entry(&profile.id)?
            .set_password(&key)
            .map_err(|error| format!("密钥保存失败：{error}"))?;
    } else if let Ok(key) = service_secret_entry(&profile.service_id)?.get_password() {
        if !key.trim().is_empty() && profile.id != profile.service_id {
            secret_entry(&profile.id)?
                .set_password(&key)
                .map_err(|error| format!("密钥同步失败：{error}"))?;
        }
    }
    state.store.save_profile(&profile).map_err(stringify)?;
    state
        .store
        .update_service(
            &profile.service_id,
            &profile.service_name,
            &profile.endpoint,
        )
        .map_err(stringify)?;
    Ok(profile)
}

#[tauri::command]
pub fn delete_profile(id: String, state: State<'_, AppState>) -> Result<bool, String> {
    let profiles = state.store.profiles().map_err(stringify)?;
    let Some(target) = profiles.iter().find(|item| item.id == id) else {
        return Ok(false);
    };
    state.store.delete_profile(&id).map_err(stringify)?;
    if let Ok(entry) = secret_entry(&id) {
        let _ = entry.delete_credential();
    }
    let service_id = target.service_id.clone();
    let remaining = profiles
        .iter()
        .any(|item| item.id != id && item.service_id == service_id);
    if !remaining && !service_id.is_empty() {
        if let Ok(entry) = service_secret_entry(&service_id) {
            let _ = entry.delete_credential();
        }
    }
    Ok(!remaining)
}

pub(crate) fn read_secret(profile_id: &str) -> Result<String, String> {
    match secret_entry(profile_id)?.get_password() {
        Ok(secret) => Ok(secret),
        Err(crate::secrets::Error::NoEntry) => Ok(String::new()),
        Err(error) => Err(format!("密钥读取失败：{error}")),
    }
}

pub(super) fn secret_entry(profile_id: &str) -> Result<Entry, String> {
    Entry::new(crate::secrets::SERVICE, &format!("profile:{profile_id}"))
        .map_err(|error| format!("系统凭据库不可用：{error}"))
}

pub(super) fn service_secret_entry(service_id: &str) -> Result<Entry, String> {
    Entry::new(crate::secrets::SERVICE, &format!("service:{service_id}"))
        .map_err(|error| format!("系统凭据库不可用：{error}"))
}
