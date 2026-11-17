use gorp_core::Store;
use keyring::Entry;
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
}

fn setting(store: &Store, key: &str) -> Option<String> {
    store
        .setting(key)
        .ok()
        .flatten()
        .filter(|value| !value.trim().is_empty())
}

fn secret(target: &str) -> Result<String, String> {
    match Entry::new("dev.gorp.GoRP", target)
        .map_err(|error| format!("系统凭据库不可用：{error}"))?
        .get_password()
    {
        Ok(value) => Ok(value),
        Err(keyring::Error::NoEntry) => Ok(String::new()),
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

/// 生图配置：优先用模型页登记的服务；没有登记时退回旧版全局 image_* 设置。
pub fn image_config(store: &Store) -> Result<MediaConfig, String> {
    let list = services(store, "image_services");
    let selected = setting(store, "image_service_id")
        .and_then(|id| find_service(&list, &id).cloned())
        .or_else(|| list.first().cloned());
    if let Some(service) = selected {
        let id = text_of(&service, "id");
        let endpoint = text_of(&service, "endpoint");
        let model = text_of(&service, "model");
        if !endpoint.is_empty() && !model.is_empty() {
            let key = secret(&format!("image:{id}"))?;
            return Ok(MediaConfig {
                endpoint,
                model,
                size: text_of(&service, "size").if_empty("1024x1024"),
                style: text_of(&service, "style"),
                api_key: key,
                vendor: text_of(&service, "vendor").if_empty("openai"),
            });
        }
    }
    let endpoint =
        setting(store, "image_endpoint").unwrap_or_else(|| "https://api.openai.com/v1".into());
    let model = setting(store, "image_model").unwrap_or_else(|| "gpt-image-1".into());
    Ok(MediaConfig {
        endpoint,
        model,
        size: setting(store, "image_size").unwrap_or_else(|| "1024x1024".into()),
        style: setting(store, "image_style").unwrap_or_default(),
        api_key: secret("image-service")?,
        vendor: "openai".into(),
    })
}

/// 语音配置：与生图一样，服务在模型页登记，Key 只存一份。
pub fn tts_config(store: &Store) -> Result<MediaConfig, String> {
    let list = services(store, "tts_services");
    let selected = setting(store, "tts_service_id")
        .and_then(|id| find_service(&list, &id).cloned())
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
                style: String::new(),
                api_key: secret(&format!("tts:{id}"))?,
                vendor: text_of(&service, "vendor").if_empty("openai"),
            });
        }
    }
    Ok(MediaConfig {
        endpoint: setting(store, "tts_endpoint").unwrap_or_default(),
        model: setting(store, "tts_model").unwrap_or_default(),
        size: String::new(),
        style: String::new(),
        api_key: secret("tts-service")?,
        vendor: "openai".into(),
    })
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
