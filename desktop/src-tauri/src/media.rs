use crate::secrets::Entry;
use parink_core::imagegen::{self, ImageApi};
use parink_core::Store;
use serde_json::Value;

/// 模型页登记的媒体服务：同一服务下一把 Key，插图/朗读只引用服务 id。
#[derive(Debug, Clone)]
pub struct MediaConfig {
    pub endpoint: String,
    pub model: String,
    pub size: String,
    pub style: String,
    pub api_key: String,
    pub vendor: String,
    /// 五个后端 id，与 Kotlin `ImageApi` 对齐。
    pub api: String,
    pub workflow: String,
    pub steps: u32,
    pub cfg: f64,
    pub sampler: String,
}

impl Default for MediaConfig {
    fn default() -> Self {
        Self {
            endpoint: String::new(),
            model: String::new(),
            size: "1024x1024".into(),
            style: String::new(),
            api_key: String::new(),
            vendor: String::new(),
            api: String::new(),
            workflow: String::new(),
            steps: 28,
            cfg: 7.0,
            sampler: "euler_ancestral".into(),
        }
    }
}

fn setting(store: &Store, key: &str) -> Option<String> {
    store
        .setting(key)
        .ok()
        .flatten()
        .filter(|value| !value.trim().is_empty())
}

fn secret(target: &str) -> Result<String, String> {
    match Entry::new(crate::secrets::SERVICE, target)
        .map_err(|error| format!("系统凭据库不可用：{error}"))?
        .get_password()
    {
        Ok(value) => Ok(value),
        Err(crate::secrets::Error::NoEntry) => Ok(String::new()),
        Err(error) => Err(format!("密钥读取失败：{error}")),
    }
}

fn services(store: &Store, key: &str) -> Vec<Value> {
    setting(store, key)
        .and_then(|text| serde_json::from_str::<Vec<Value>>(&text).ok())
        .unwrap_or_default()
}

fn find_service<'a>(list: &'a [Value], id: &str) -> Option<&'a Value> {
    list.iter()
        .find(|item| item.get("id").and_then(Value::as_str) == Some(id))
}

fn text_of(value: &Value, key: &str) -> String {
    value
        .get(key)
        .and_then(Value::as_str)
        .unwrap_or_default()
        .trim()
        .to_owned()
}

fn service_api(service: &Value) -> ImageApi {
    ImageApi::from_name(&text_of(service, "api"))
        .or_else(|| ImageApi::from_name(&text_of(service, "vendor")))
        .unwrap_or_else(|| {
            imagegen::image_api_of(
                &text_of(service, "endpoint"),
                &text_of(service, "model"),
                &text_of(service, "vendor"),
            )
        })
}

fn slot_text(slot: Option<&Value>, key: &str) -> String {
    slot.and_then(|value| value.get(key))
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim()
        .to_owned()
}

fn slot_or_service_text(slot: Option<&Value>, service: Option<&Value>, key: &str) -> String {
    let from_slot = slot_text(slot, key);
    if !from_slot.is_empty() {
        return from_slot;
    }
    service.map(|value| text_of(value, key)).unwrap_or_default()
}

fn as_u32(value: Option<&Value>, key: &str) -> Option<u32> {
    value.and_then(|item| item.get(key)).and_then(|raw| {
        raw.as_u64()
            .map(|number| number as u32)
            .or_else(|| raw.as_f64().map(|number| number as u32))
    })
}

fn as_f64(value: Option<&Value>, key: &str) -> Option<f64> {
    value.and_then(|item| item.get(key)).and_then(|raw| {
        raw.as_f64()
            .or_else(|| raw.as_u64().map(|number| number as f64))
    })
}

fn image_secret(api: ImageApi, service_id: &str) -> Result<String, String> {
    let mut candidates = vec![format!("image:{}", api.as_str())];
    if !service_id.is_empty() {
        candidates.push(format!("image:{service_id}"));
    }
    candidates.push("image-service".into());
    let mut seen = std::collections::HashSet::new();
    for target in candidates {
        if !seen.insert(target.clone()) {
            continue;
        }
        let value = secret(&target)?;
        if !value.trim().is_empty() {
            return Ok(value);
        }
    }
    Ok(String::new())
}

/// 生图配置：优先用卡级指定服务（`preferred_service_id`），否则用插图页按后端保存的槽位，再合并模型页登记的服务，最后退回旧版全局 image_*。
pub fn image_config_for(
    store: &Store,
    preferred_service_id: Option<&str>,
) -> Result<MediaConfig, String> {
    let list = services(store, "image_services");
    let slots = setting(store, "image_backend_settings")
        .and_then(|text| serde_json::from_str::<Value>(&text).ok());
    let preferred_service = preferred_service_id
        .map(str::trim)
        .filter(|id| !id.is_empty())
        .and_then(|id| find_service(&list, id).cloned());
    let selected_id = setting(store, "image_service_id");
    let selected_service = preferred_service
        .clone()
        .or_else(|| {
            selected_id
                .as_deref()
                .and_then(|id| find_service(&list, id).cloned())
        })
        .or_else(|| list.first().cloned());
    let api = preferred_service
        .as_ref()
        .map(service_api)
        .or_else(|| setting(store, "image_backend").and_then(|value| ImageApi::from_name(&value)))
        .or_else(|| selected_service.as_ref().map(service_api))
        .unwrap_or(ImageApi::OpenAi);
    let slot = slots.as_ref().and_then(|value| value.get(api.as_str()));
    let matching = preferred_service
        .or_else(|| list.iter().find(|item| service_api(item) == api).cloned())
        .or(selected_service.clone());
    let endpoint = slot_or_service_text(slot, matching.as_ref(), "endpoint").if_empty(
        setting(store, "image_endpoint")
            .unwrap_or_else(|| api.default_base_url().to_owned())
            .as_str(),
    );
    let model = slot_or_service_text(slot, matching.as_ref(), "model").if_empty(
        setting(store, "image_model")
            .unwrap_or_else(|| api.default_model().to_owned())
            .as_str(),
    );
    let size = slot_or_service_text(slot, matching.as_ref(), "size")
        .if_empty(
            setting(store, "illustration_size")
                .unwrap_or_default()
                .as_str(),
        )
        .if_empty(setting(store, "image_size").unwrap_or_default().as_str())
        .if_empty("1024x1024");
    let style = slot_or_service_text(slot, matching.as_ref(), "style")
        .if_empty(setting(store, "image_style").unwrap_or_default().as_str());
    let workflow = slot_or_service_text(slot, matching.as_ref(), "workflow");
    let steps = as_u32(slot, "steps")
        .or_else(|| as_u32(matching.as_ref(), "steps"))
        .unwrap_or(28);
    let default_cfg = if api == ImageApi::NovelAi { 5.0 } else { 7.0 };
    let cfg = as_f64(slot, "cfg")
        .or_else(|| as_f64(matching.as_ref(), "cfg"))
        .unwrap_or(default_cfg);
    let sampler =
        slot_or_service_text(slot, matching.as_ref(), "sampler").if_empty("euler_ancestral");
    let service_id = matching
        .as_ref()
        .map(|item| text_of(item, "id"))
        .filter(|value| !value.is_empty())
        .unwrap_or_else(|| api.as_str().to_owned());
    Ok(MediaConfig {
        endpoint,
        model,
        size,
        style,
        api_key: image_secret(api, &service_id)?,
        vendor: api.as_str().to_owned(),
        api: api.as_str().to_owned(),
        workflow,
        steps,
        cfg,
        sampler,
    })
}

pub fn image_config(store: &Store) -> Result<MediaConfig, String> {
    image_config_for(store, None)
}

/// 语音配置：可指定服务 id，未指定则取默认语音服务，再退回旧版全局 tts_*。
pub fn tts_config_for(
    store: &Store,
    preferred_service_id: Option<&str>,
) -> Result<MediaConfig, String> {
    let list = services(store, "tts_services");
    let selected = preferred_service_id
        .map(str::trim)
        .filter(|id| !id.is_empty())
        .and_then(|id| find_service(&list, id).cloned())
        .or_else(|| {
            setting(store, "tts_service_id").and_then(|id| find_service(&list, &id).cloned())
        })
        .or_else(|| list.first().cloned());
    if let Some(service) = selected {
        let id = text_of(&service, "id");
        let endpoint = text_of(&service, "endpoint");
        let model = text_of(&service, "model");
        if !endpoint.is_empty() && !model.is_empty() {
            return Ok(MediaConfig {
                endpoint,
                model,
                size: text_of(&service, "voice"),
                api_key: secret(&format!("tts:{id}"))?,
                vendor: text_of(&service, "vendor").if_empty("openai"),
                ..MediaConfig::default()
            });
        }
    }
    Ok(MediaConfig {
        endpoint: setting(store, "tts_endpoint").unwrap_or_default(),
        model: setting(store, "tts_model").unwrap_or_default(),
        size: String::new(),
        api_key: secret("tts-service")?,
        vendor: "openai".into(),
        ..MediaConfig::default()
    })
}

/// 语音配置：与生图一样，服务在模型页登记，Key 只存一份。
pub fn tts_config(store: &Store) -> Result<MediaConfig, String> {
    tts_config_for(store, None)
}

trait EmptyFallback {
    fn if_empty(self, fallback: &str) -> String;
}

impl EmptyFallback for String {
    fn if_empty(self, fallback: &str) -> String {
        if self.is_empty() {
            fallback.to_owned()
        } else {
            self
        }
    }
}
