use std::collections::BTreeMap;
use std::io::{Cursor, Read};
use std::sync::OnceLock;
use std::time::Duration;

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::{CoreError, Result};

#[derive(Debug, Clone)]
pub struct ImageConfig {
    pub endpoint: String,
    pub model: String,
    pub api_key: String,
}

/// 插图后端家族：决定提示词语法（标签 / 自然语言）与请求体形状。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ImageFamily {
    /// NovelAI：逗号分隔 danbooru 标签，V4/V5 分角色 caption，NAI 专属采样参数。
    NovelAi,
    /// SD 系（SD WebUI / ComfyUI 等）：逗号分隔标签 + 负向提示词 + steps/cfg/sampler/尺寸/seed。
    SdTags,
    /// OpenAI / Gemini 等自然语言系：完整句子描述，不支持标签权重语法。
    NaturalLanguage,
}

impl ImageFamily {
    /// 持久化与前端对齐用的小写族名：`novelai` / `sd` / `natural`。
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::NovelAi => "novelai",
            Self::SdTags => "sd",
            Self::NaturalLanguage => "natural",
        }
    }

    /// 从小写族名解析；识别不了返回 `None`（调用方按未知归属处理，不静默套用）。
    pub fn from_name(value: &str) -> Option<Self> {
        match value.trim().to_ascii_lowercase().as_str() {
            "novelai" => Some(Self::NovelAi),
            "sd" | "sdwebui" | "sd-webui" | "webui" | "comfy" | "comfyui" => Some(Self::SdTags),
            "natural" | "openai" | "gemini" => Some(Self::NaturalLanguage),
            _ => None,
        }
    }
}

/// Kotlin `ImageApi` 五个生图后端，决定实际请求协议（不只是提示词家族）。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ImageApi {
    OpenAi,
    SdWebUi,
    ComfyUi,
    NovelAi,
    Gemini,
}

impl ImageApi {
    /// 持久化与前端对齐的 id：`openai` / `sd_webui` / `comfyui` / `novelai` / `gemini`。
    pub fn as_str(self) -> &'static str {
        match self {
            Self::OpenAi => "openai",
            Self::SdWebUi => "sd_webui",
            Self::ComfyUi => "comfyui",
            Self::NovelAi => "novelai",
            Self::Gemini => "gemini",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::OpenAi => "OpenAI 兼容",
            Self::SdWebUi => "SD WebUI",
            Self::ComfyUi => "ComfyUI",
            Self::NovelAi => "NovelAI",
            Self::Gemini => "Gemini",
        }
    }

    pub fn default_base_url(self) -> &'static str {
        match self {
            Self::OpenAi => "https://api.openai.com/v1",
            Self::SdWebUi => "http://127.0.0.1:7860",
            Self::ComfyUi => "http://127.0.0.1:8188",
            Self::NovelAi => "https://image.novelai.net",
            Self::Gemini => "https://generativelanguage.googleapis.com/v1beta",
        }
    }

    pub fn default_model(self) -> &'static str {
        match self {
            Self::OpenAi => "gpt-image-1",
            Self::SdWebUi => "sd_xl_base_1.0",
            Self::ComfyUi => "sd_xl_base_1.0.safetensors",
            Self::NovelAi => "nai-diffusion-4-5-full",
            Self::Gemini => "gemini-2.5-flash-image",
        }
    }

    pub fn needs_key(self) -> bool {
        !matches!(self, Self::SdWebUi | Self::ComfyUi)
    }

    pub fn family(self) -> ImageFamily {
        match self {
            Self::NovelAi => ImageFamily::NovelAi,
            Self::SdWebUi | Self::ComfyUi => ImageFamily::SdTags,
            Self::OpenAi | Self::Gemini => ImageFamily::NaturalLanguage,
        }
    }

    /// 识别枚举名与常见别名；拼写不认识返回 `None`。
    pub fn from_name(value: &str) -> Option<Self> {
        let normalized = value.trim().to_ascii_lowercase().replace('-', "_");
        match normalized.as_str() {
            "openai" | "open_ai" => Some(Self::OpenAi),
            "sd_webui" | "sdwebui" | "webui" | "sd" => Some(Self::SdWebUi),
            "comfyui" | "comfy" => Some(Self::ComfyUi),
            "novelai" | "nai" => Some(Self::NovelAi),
            "gemini" => Some(Self::Gemini),
            _ => None,
        }
    }
}

/// 判定纯函数：按显式 vendor/api、模型名、端点域名归类五个后端；判不出时退回 OpenAI 兼容。
pub fn image_api_of(endpoint: &str, model: &str, vendor: &str) -> ImageApi {
    if let Some(api) = ImageApi::from_name(vendor) {
        return api;
    }
    let endpoint = endpoint.trim().to_ascii_lowercase();
    let model = model.trim().to_ascii_lowercase();
    let is_openai_relay = !endpoint.contains("novelai.net")
        && (endpoint.ends_with("/v1")
            || endpoint.ends_with("/v1/")
            || endpoint.contains("/images/generations"));
    if is_openai_relay {
        return ImageApi::OpenAi;
    }
    if model.starts_with("nai")
        || endpoint.contains("novelai.net")
        || endpoint.contains("generate-image")
    {
        return ImageApi::NovelAi;
    }
    if endpoint.contains("generativelanguage.googleapis.com")
        || (model.starts_with("gemini") && model.contains("image"))
    {
        return ImageApi::Gemini;
    }
    if endpoint.contains("comfy") || endpoint.contains(":8188") || model.ends_with(".safetensors") {
        return ImageApi::ComfyUi;
    }
    if endpoint.contains(":7860")
        || endpoint.contains("sdapi")
        || model.contains("sd_xl")
        || model.contains("sdxl")
        || model.contains("stable-diffusion")
    {
        return ImageApi::SdWebUi;
    }
    ImageApi::OpenAi
}

/// 判定纯函数：按显式 vendor、模型名、端点域名归类家族；判不出时退回自然语言系。
pub fn family_of(endpoint: &str, model: &str, vendor: &str) -> ImageFamily {
    image_api_of(endpoint, model, vendor).family()
}

/// NovelAI V4/V5 单角色栏目及画面中心坐标（对齐 Kotlin `ImageFormats.Caption`）。
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct CharCaption {
    pub prompt: String,
    pub uc: String,
    pub x: Option<f64>,
    pub y: Option<f64>,
}

/// 标签系后端附带的采样参数；自然语言系不用这些键。
#[derive(Debug, Clone)]
pub struct ImageOptions {
    pub negative: String,
    pub steps: u32,
    pub cfg: f64,
    pub sampler: String,
    pub vendor: String,
    /// 显式后端 id（`openai` / `sd_webui` / `comfyui` / `novelai` / `gemini`）；空则按 endpoint/model/vendor 推断。
    pub api: String,
    /// OpenAI 兼容的 style（vivid / natural）；其它后端忽略。
    pub style: String,
    /// ComfyUI API 格式工作流；空则用内置文生图流程。
    pub workflow: String,
    /// 分镜规划产出的分角色提示词（NovelAI V4/V5 写入 `v4_prompt.caption.char_captions`）。
    pub characters: Vec<String>,
    /// 显式随机种子（固定人物种子或重绘保持原种子时使用）。
    pub seed: Option<i64>,
    /// 带独立负向词和中心坐标的角色栏列表；非空时优先于纯字符串 `characters`。
    pub char_captions: Vec<CharCaption>,
    /// NovelAI 引导重缩放（0.0–1.0，默认 0.0）。
    pub cfg_rescale: f64,
    /// NovelAI V4.5 Variety+（开启后写入 `skip_cfg_above_sigma: 58.0` 增强构图多样性）。
    pub variety_plus: bool,
    /// NovelAI 自动质量词开关（默认 Some(true)）。
    pub quality_toggle: Option<bool>,
    /// NovelAI 负面预设编号（0=Heavy, 1=Light, 2=Human Focus, 3=None；默认 None 沿用 3）。
    pub uc_preset: Option<u8>,
}

impl Default for ImageOptions {
    fn default() -> Self {
        Self {
            negative: String::new(),
            steps: 28,
            cfg: 7.0,
            sampler: "euler_ancestral".to_owned(),
            vendor: String::new(),
            api: String::new(),
            style: String::new(),
            workflow: String::new(),
            characters: Vec::new(),
            seed: None,
            char_captions: Vec::new(),
            cfg_rescale: 0.0,
            variety_plus: false,
            quality_toggle: None,
            uc_preset: None,
        }
    }
}

fn default_seed() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|value| value.as_secs() as i64)
        .unwrap_or(0)
        % 4_294_967_296
}

fn image_http_client() -> Result<&'static reqwest::Client> {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    if let Some(client) = CLIENT.get() {
        return Ok(client);
    }
    crate::ensure_rustls_provider();
    let built = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(15))
        .timeout(Duration::from_secs(180))
        .build()?;
    let _ = CLIENT.set(built);
    Ok(CLIENT.get().expect("image HTTP client initialized"))
}

/// OpenAI-compatible image generation. Accepts b64_json or a result URL.
pub async fn generate(config: &ImageConfig, prompt: &str, size: &str) -> Result<Vec<u8>> {
    generate_ex(config, prompt, size, &ImageOptions::default()).await
}

/// 带标签系采样参数的生成入口；`generate` 是它的默认参数薄封装。
pub async fn generate_ex(
    config: &ImageConfig,
    prompt: &str,
    size: &str,
    options: &ImageOptions,
) -> Result<Vec<u8>> {
    if config.endpoint.trim().is_empty() || config.model.trim().is_empty() {
        return Err(CoreError::Invalid("图片接口地址或模型为空".into()));
    }
    let api = ImageApi::from_name(&options.api)
        .unwrap_or_else(|| image_api_of(&config.endpoint, &config.model, &options.vendor));
    match api {
        ImageApi::NovelAi => generate_nai(config, prompt, size, options).await,
        ImageApi::SdWebUi => generate_sd(config, prompt, size, options).await,
        ImageApi::ComfyUi => generate_comfy(config, prompt, size, options).await,
        ImageApi::OpenAi => generate_natural(config, prompt, size, &options.style).await,
        ImageApi::Gemini => generate_gemini(config, prompt).await,
    }
}

/// 识别五个生图后端，返回与 Kotlin `ImageApi` / 前端选择器对齐的 id。纯函数，不读配置。
pub fn image_provider(endpoint: &str, model: &str, vendor: &str) -> &'static str {
    image_api_of(endpoint, model, vendor).as_str()
}

/// SD 系（WebUI 兼容 /txt2img）请求体：标签 + 负向 + steps/cfg/sampler/尺寸/seed。
// 理由：9 个参数一一对应 SD WebUI 请求体字段，拆结构体反而要在调用处重新拼装；保持扁平签名对齐 Kotlin 原版。
#[allow(clippy::too_many_arguments)]
fn sd_body(
    model: &str,
    prompt: &str,
    negative: &str,
    width: u64,
    height: u64,
    seed: i64,
    steps: u32,
    cfg: f64,
    sampler: &str,
) -> Value {
    json!({
        "prompt": prompt,
        "negative_prompt": negative,
        "width": width,
        "height": height,
        "steps": steps,
        "cfg_scale": cfg,
        "sampler_name": sampler,
        "seed": seed,
        "override_settings": { "sd_model_checkpoint": model },
    })
}

/// 自然语言系（OpenAI 兼容）请求体：句子描述 + 尺寸；可选 style。若模型名是中转 NAI（nai-*），保留逗号标签语法。
fn natural_body(model: &str, prompt: &str, size: &str, style: &str) -> Value {
    let final_prompt = if model.trim().to_ascii_lowercase().starts_with("nai") {
        prompt.trim().to_owned()
    } else {
        strip_tag_weights(prompt)
    };
    let mut body = json!({
        "model": model,
        "prompt": final_prompt,
        "n": 1,
        "size": size,
        "response_format": "b64_json"
    });
    if !style.trim().is_empty() {
        body["style"] = Value::String(style.trim().to_owned());
    }
    body
}

/// 自然语言系降级：剥掉标签权重语法 `(word:1.2)` / `(word)` / `[word]`，逗号转空格，压掉多余空白。
pub fn strip_tag_weights(input: &str) -> String {
    static WEIGHT_RE: OnceLock<Regex> = OnceLock::new();
    static BRACKETS_RE: OnceLock<Regex> = OnceLock::new();
    static SPACES_RE: OnceLock<Regex> = OnceLock::new();
    let weight = WEIGHT_RE.get_or_init(|| Regex::new(r"\(([^()]*?):\s*[0-9.]+\)").unwrap());
    let mut text = weight.replace_all(input, "$1").into_owned();
    let brackets = BRACKETS_RE.get_or_init(|| Regex::new(r"[()\[\]]").unwrap());
    text = brackets.replace_all(&text, "").into_owned();
    text = text.replace(',', " ");
    let spaces = SPACES_RE.get_or_init(|| Regex::new(r"\s+").unwrap());
    spaces.replace_all(text.trim(), " ").into_owned()
}

fn normalize_sd_endpoint(endpoint: &str) -> String {
    let trimmed = endpoint.trim().trim_end_matches('/');
    if trimmed.ends_with("/txt2img") {
        trimmed.to_owned()
    } else if trimmed.contains("/sdapi/v1") {
        format!("{trimmed}/txt2img")
    } else {
        format!("{trimmed}/sdapi/v1/txt2img")
    }
}

/// SD WebUI 兼容出图：`images[0]` 是 base64（可能带 `base64,` 前缀）。
async fn generate_sd(
    config: &ImageConfig,
    prompt: &str,
    size: &str,
    options: &ImageOptions,
) -> Result<Vec<u8>> {
    let (width, height) = parse_size(size);
    let seed = options.seed.unwrap_or_else(default_seed);
    let body = sd_body(
        &config.model,
        prompt,
        &options.negative,
        width,
        height,
        seed,
        options.steps,
        options.cfg,
        &options.sampler,
    );
    let client = image_http_client()?;
    let mut request = client
        .post(normalize_sd_endpoint(&config.endpoint))
        .json(&body);
    if !config.api_key.trim().is_empty() {
        request = request.bearer_auth(config.api_key.trim());
    }
    let response = request.send().await?;
    let status = response.status();
    let text = response.text().await?;
    if !status.is_success() {
        let detail: String = text.chars().take(600).collect();
        return Err(CoreError::Invalid(format!(
            "SD 绘图服务返回 {status}：{detail}"
        )));
    }
    let value: Value = serde_json::from_str(&text)?;
    let encoded = value
        .get("images")
        .and_then(Value::as_array)
        .and_then(|items| items.first())
        .and_then(Value::as_str)
        .ok_or_else(|| CoreError::Invalid("SD 绘图服务没有返回 images".into()))?;
    let encoded = encoded.strip_prefix("base64,").unwrap_or(encoded);
    BASE64
        .decode(encoded)
        .map_err(|error| CoreError::Invalid(format!("图片 base64 无效：{error}")))
}

/// 自然语言系（OpenAI 兼容 / Gemini 接入点）出图：句子描述，接受 b64_json 或结果 URL。
async fn generate_natural(
    config: &ImageConfig,
    prompt: &str,
    size: &str,
    style: &str,
) -> Result<Vec<u8>> {
    let endpoint = normalize_endpoint(&config.endpoint);
    let client = image_http_client()?;
    let body = natural_body(&config.model, prompt, size, style);
    let response = client
        .post(&endpoint)
        .bearer_auth(&config.api_key)
        .json(&body)
        .send()
        .await?;
    let status = response.status();
    let text = response.text().await?;
    if !status.is_success() {
        let detail: String = text.chars().take(600).collect();
        return Err(CoreError::Invalid(format!(
            "图片服务返回 {status}：{detail}"
        )));
    }
    let value: Value = serde_json::from_str(&text)?;
    decode_openai_image(&value, client).await
}

async fn decode_openai_image(value: &Value, client: &reqwest::Client) -> Result<Vec<u8>> {
    let item = value
        .get("data")
        .or_else(|| value.get("images"))
        .and_then(Value::as_array)
        .and_then(|items| items.first());
    let Some(data) = item else {
        return Err(CoreError::Invalid(
            "图片服务没有返回 b64_json 或 url".into(),
        ));
    };
    if let Some(encoded) = data.get("b64_json").and_then(Value::as_str) {
        return BASE64
            .decode(encoded)
            .map_err(|error| CoreError::Invalid(format!("图片 base64 无效：{error}")));
    }
    if let Some(url) = data.get("url").and_then(Value::as_str) {
        let image = client.get(url).send().await?;
        if !image.status().is_success() {
            return Err(CoreError::Invalid(format!(
                "图片下载返回 {}",
                image.status()
            )));
        }
        return Ok(image.bytes().await?.to_vec());
    }
    Err(CoreError::Invalid(
        "图片服务没有返回 b64_json 或 url".into(),
    ))
}

/// 内置导演规则是否随当前插图请求注入：插件启用 *且* 当前服务是 NovelAI 才注入；
/// 其他绘图服务（OpenAI 兼容 / SD / ComfyUI / Gemini 等）一律不带导演规则。
pub fn director_applies(provider: &str, enabled: bool) -> bool {
    enabled && provider.eq_ignore_ascii_case("novelai")
}

/// Kotlin `ImageFormats.size`：按 `x` / `X` / `*` 拆宽高，缺省 1024。
pub fn parse_size_raw(size: &str) -> (u64, u64) {
    let parts: Vec<_> = size.split(['x', 'X', '*']).collect();
    let width = parts
        .first()
        .and_then(|value| value.trim().parse::<u64>().ok())
        .unwrap_or(1024);
    let height = parts
        .get(1)
        .and_then(|value| value.trim().parse::<u64>().ok())
        .or(Some(width))
        .unwrap_or(1024);
    (width, height)
}

fn parse_size(size: &str) -> (u64, u64) {
    let (width, height) = parse_size_raw(size);
    (width / 64 * 64, height / 64 * 64)
}

/// NovelAI 的官方/镜像出图：请求体按 Kotlin `ImageFormats.novelAiBody` 的
/// V4/V5 形状生成，回复可能是 JSON base64、PNG 或 zip 包里的 PNG。
async fn generate_nai(
    config: &ImageConfig,
    prompt: &str,
    size: &str,
    options: &ImageOptions,
) -> Result<Vec<u8>> {
    if config.api_key.trim().is_empty() {
        return Err(CoreError::Invalid("先填写 NovelAI API Key".into()));
    }
    let (width, height) = parse_size(size);
    let seed = options.seed.unwrap_or_else(default_seed);
    let body = nai_body_with_options(config, prompt, width, height, seed, options);
    let client = image_http_client()?;
    let urls = nai_candidate_urls(&config.endpoint);
    let mut last_error: Option<CoreError> = None;
    let mut response = None;
    for (index, url) in urls.iter().enumerate() {
        let has_fallback = index + 1 < urls.len();
        match client
            .post(url)
            .bearer_auth(config.api_key.trim())
            .json(&body)
            .send()
            .await
        {
            Ok(value) => {
                // 镜像端点路径不一致时（如直接挂在根路径而非 `/ai/generate-image`）会返回 404/405，
                // 有候选地址时继续回退，避免在第一个 404 就提前中止。
                if has_fallback && matches!(value.status().as_u16(), 404 | 405) {
                    response = Some(value);
                    continue;
                }
                response = Some(value);
                break;
            }
            Err(error) => last_error = Some(CoreError::from(error)),
        }
    }
    let response = response.ok_or_else(|| {
        last_error.unwrap_or_else(|| CoreError::Invalid("NovelAI 地址为空".into()))
    })?;
    let status = response.status();
    let content_type = response
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok())
        .unwrap_or_default()
        .to_owned();
    let bytes = response.bytes().await?.to_vec();
    if !status.is_success() {
        let detail = String::from_utf8_lossy(&bytes);
        let detail: String = detail.chars().take(500).collect();
        let message = match status.as_u16() {
            401 => "NovelAI API Key 无效（401），到模型页检查这个生图服务的 Key".to_owned(),
            402 => "NovelAI 账户 Anlas 不足（402）：换小尺寸或少步数后再试".to_owned(),
            429 => "NovelAI 请求太频繁（429）：稍后再试，或在模型页调大出图间隔".to_owned(),
            _ => format!("NovelAI 返回 {status}：{detail}"),
        };
        return Err(CoreError::Invalid(message));
    }
    decode_nai_image(&bytes, &content_type)
}

const DEFAULT_NAI_NEGATIVE: &str = "lowres, bad anatomy, bad hands, text, error, missing finger, extra digits, fewer digits, cropped, worst quality, low quality, bad face, jpeg artifacts, signature, watermark, username, blurry, nsfw, nude, child, loli";

fn normalize_nai_sampler(sampler: &str) -> String {
    let trimmed = sampler.trim();
    if trimmed.is_empty() {
        return "k_euler_ancestral".to_owned();
    }
    match trimmed.to_ascii_lowercase().as_str() {
        "euler_ancestral" | "euler a" => "k_euler_ancestral".to_owned(),
        "euler" => "k_euler".to_owned(),
        "dpmpp_2s_ancestral" => "k_dpmpp_2s_ancestral".to_owned(),
        "dpmpp_2m" => "k_dpmpp_2m".to_owned(),
        "dpmpp_2m_sde" => "k_dpmpp_2m_sde".to_owned(),
        "dpmpp_sde" => "k_dpmpp_sde".to_owned(),
        _ => trimmed.to_owned(),
    }
}

#[cfg_attr(not(test), allow(dead_code))]
fn nai_body(
    config: &ImageConfig,
    prompt: &str,
    width: u64,
    height: u64,
    seed: i64,
    negative: &str,
) -> Value {
    let options = ImageOptions {
        negative: negative.to_owned(),
        cfg: 5.0,
        ..Default::default()
    };
    nai_body_with_options(config, prompt, width, height, seed, &options)
}

fn nai_body_with_options(
    config: &ImageConfig,
    prompt: &str,
    width: u64,
    height: u64,
    seed: i64,
    options: &ImageOptions,
) -> Value {
    let model = config.model.trim();
    let v5 = model.contains("diffusion-5");
    let v4 = model.contains("diffusion-4") || v5;
    let negative = if options.negative.trim().is_empty() {
        DEFAULT_NAI_NEGATIVE
    } else {
        options.negative.trim()
    };
    let quality_toggle = options.quality_toggle.unwrap_or(true);
    let uc_preset = options.uc_preset.unwrap_or(3).min(3);
    let cfg_rescale = if options.cfg_rescale.is_finite() {
        options.cfg_rescale.clamp(0.0, 1.0)
    } else {
        0.0
    };
    let prompt = if v4 && quality_toggle {
        format!("{prompt}, very aesthetic, masterpiece, no text")
    } else {
        prompt.to_owned()
    };
    let steps = if options.steps > 0 {
        options.steps.clamp(1, 50)
    } else {
        28
    };
    let scale = if options.cfg.is_finite() && options.cfg > 0.0 {
        options.cfg.clamp(1.0, 20.0)
    } else {
        5.0
    };
    let sampler = normalize_nai_sampler(&options.sampler);
    let mut parameters = json!({
        "width": width,
        "height": height,
        "scale": scale,
        "sampler": sampler,
        "steps": steps,
        "n_samples": 1,
        "ucPreset": uc_preset,
        "qualityToggle": quality_toggle,
        "seed": seed,
        "negative_prompt": negative,
        "cfg_rescale": cfg_rescale,
        "legacy": false,
        "use_coords": false,
    });
    if options.variety_plus && v4 {
        parameters["skip_cfg_above_sigma"] = json!(58.0);
    }
    if v5 {
        parameters["noise_schedule"] = json!("karras");
        parameters["params_version"] = json!(4);
    } else if v4 {
        parameters["params_version"] = json!(3);
    }
    if v4 {
        let (char_captions, neg_char_captions, use_coords) = if !options.char_captions.is_empty() {
            let valid: Vec<&CharCaption> = options
                .char_captions
                .iter()
                .filter(|c| !c.prompt.trim().is_empty())
                .collect();
            let has_coords = valid.iter().any(|c| c.x.is_some() && c.y.is_some());
            let pos: Vec<Value> = valid
                .iter()
                .map(|c| {
                    json!({
                        "char_caption": c.prompt.trim(),
                        "centers": [{ "x": c.x.unwrap_or(0.5), "y": c.y.unwrap_or(0.5) }]
                    })
                })
                .collect();
            let neg: Vec<Value> = valid
                .iter()
                .map(|c| {
                    json!({
                        "char_caption": c.uc.trim(),
                        "centers": [{ "x": c.x.unwrap_or(0.5), "y": c.y.unwrap_or(0.5) }]
                    })
                })
                .collect();
            (pos, neg, has_coords)
        } else {
            let pos: Vec<Value> = options
                .characters
                .iter()
                .map(|text| text.trim())
                .filter(|text| !text.is_empty())
                .map(|text| {
                    json!({
                        "char_caption": text,
                        "centers": [{ "x": 0.5, "y": 0.5 }]
                    })
                })
                .collect();
            let neg: Vec<Value> = pos
                .iter()
                .map(|_| {
                    json!({
                        "char_caption": "",
                        "centers": [{ "x": 0.5, "y": 0.5 }]
                    })
                })
                .collect();
            (pos, neg, false)
        };
        parameters["use_coords"] = json!(use_coords);
        parameters["v4_prompt"] = json!({
            "caption": { "base_caption": prompt, "char_captions": char_captions },
            "use_coords": use_coords,
            "use_order": true
        });
        parameters["v4_negative_prompt"] = json!({
            "caption": { "base_caption": negative, "char_captions": neg_char_captions },
            "legacy_uc": false
        });
    }
    let mut body = json!({
        "input": prompt,
        "model": model,
        "action": "generate",
        "parameters": parameters,
    });
    if !is_official_nai(&config.endpoint) {
        body["use_new_shared_trial"] = json!(true);
    }
    body
}

fn is_official_nai(endpoint: &str) -> bool {
    let host = endpoint
        .trim()
        .split("://")
        .nth(1)
        .unwrap_or(endpoint)
        .split('/')
        .next()
        .unwrap_or_default()
        .split(':')
        .next()
        .unwrap_or_default()
        .to_ascii_lowercase();
    host == "novelai.net" || host.ends_with(".novelai.net")
}

fn nai_candidate_urls(endpoint: &str) -> Vec<String> {
    let base = endpoint.trim().trim_end_matches('/');
    if base.is_empty() {
        return Vec::new();
    }
    if base.to_ascii_lowercase().contains("generate-image") {
        return vec![base.to_owned()];
    }
    let first = format!("{base}/ai/generate-image");
    if is_official_nai(base) {
        vec![first]
    } else {
        vec![first, base.to_owned()]
    }
}

fn decode_nai_image(bytes: &[u8], content_type: &str) -> Result<Vec<u8>> {
    if bytes.is_empty() {
        return Err(CoreError::Invalid("NovelAI 返回了空内容".into()));
    }
    if is_image(bytes) {
        return Ok(bytes.to_vec());
    }
    if bytes.starts_with(b"PK") {
        let mut archive = zip::ZipArchive::new(Cursor::new(bytes))
            .map_err(|error| CoreError::Invalid(format!("NovelAI 返回的 zip 无效：{error}")))?;
        for index in 0..archive.len() {
            let mut entry = archive
                .by_index(index)
                .map_err(|error| CoreError::Invalid(format!("NovelAI zip 条目无效：{error}")))?;
            if !entry.is_file() {
                continue;
            }
            let mut data = Vec::new();
            entry.read_to_end(&mut data)?;
            if is_image(&data) {
                return Ok(data);
            }
        }
        return Err(CoreError::Invalid("NovelAI 返回的压缩包里没有图片".into()));
    }
    let text = String::from_utf8_lossy(bytes);
    let trimmed = text.trim();
    if content_type.contains("json") || trimmed.starts_with('{') || trimmed.starts_with('[') {
        let value: Value = serde_json::from_str(trimmed)
            .map_err(|error| CoreError::Invalid(format!("NovelAI 返回的 JSON 无效：{error}")))?;
        if let Some(encoded) = value
            .get("images")
            .and_then(Value::as_array)
            .and_then(|items| items.first())
            .and_then(Value::as_str)
        {
            return decode_base64_image(encoded);
        }
        if let Some(encoded) = value.get("image").and_then(Value::as_str) {
            return decode_base64_image(encoded);
        }
        let reason = value
            .get("message")
            .or_else(|| value.get("error"))
            .or_else(|| value.get("detail"))
            .and_then(Value::as_str)
            .unwrap_or("NovelAI 返回的 JSON 里没有图片");
        return Err(CoreError::Invalid(reason.to_owned()));
    }
    decode_base64_image(trimmed)
}

fn decode_base64_image(encoded: &str) -> Result<Vec<u8>> {
    let data = encoded
        .split_once(',')
        .map(|(_, tail)| tail)
        .unwrap_or(encoded);
    BASE64
        .decode(data.trim())
        .map_err(|error| CoreError::Invalid(format!("NovelAI 图片 base64 无效：{error}")))
}

fn is_image(bytes: &[u8]) -> bool {
    bytes.starts_with(&[0x89, b'P', b'N', b'G'])
        || bytes.starts_with(&[0xFF, 0xD8, 0xFF])
        || bytes.starts_with(b"GIF8")
        || bytes.starts_with(b"RIFF")
}

/// 从正文出图块里解析出的一张分镜：标题、场景构图、各角色提示词。
#[derive(Debug, Clone, Default)]
pub struct Shot {
    pub title: String,
    pub scene: String,
    pub characters: Vec<String>,
}

fn imgthink_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?is)<imgthink>[\s\S]*?(?:</imgthink>|$)").unwrap())
}

fn image_block_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?is)(?:【([^】\n]{1,40})】[ \t]*\n\s*)?image###([\s\S]*?)(?:###|$)").unwrap()
    })
}

fn shot_field_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)^\s*(Scene Composition|Scene UC|Character\s*(\d+)\s*(Prompt|UC))\s*[:：]\s*(.*)$",
        )
        .unwrap()
    })
}

/// 解析正文里写好的 `image### … ###` 出图块（对齐 Kotlin `ImageBlocks.parse`），按出现顺序返回。
/// 没收尾的块、缺 Scene Composition 的块不算一张分镜。
pub fn parse_shots(text: &str) -> Vec<Shot> {
    let source = imgthink_re().replace_all(text, "");
    let block = image_block_re();
    let field = shot_field_re();
    let mut shots = Vec::new();
    for capture in block.captures_iter(&source) {
        let Some(body) = capture.get(2) else { continue };
        let usable = capture[0].ends_with("###") && capture[0].len() > "image######".len();
        if !usable {
            continue;
        }
        let title = capture
            .get(1)
            .map(|item| item.as_str().trim().to_owned())
            .unwrap_or_default();
        let mut scene = String::new();
        let mut characters: Vec<(i32, String)> = Vec::new();
        let mut current: ShotField = ShotField::None;
        for line in body.as_str().lines() {
            if let Some(match_) = field.captures(line) {
                let kind = match_
                    .get(1)
                    .map(|item| item.as_str().to_owned())
                    .unwrap_or_default();
                let suffix = match_
                    .get(3)
                    .map(|item| item.as_str().to_ascii_lowercase())
                    .unwrap_or_default();
                let number = match_
                    .get(2)
                    .and_then(|item| item.as_str().parse::<i32>().ok());
                let value = match_
                    .get(4)
                    .map(|item| item.as_str().trim().to_owned())
                    .unwrap_or_default();
                current = match (number, suffix.as_str(), kind.to_ascii_lowercase().as_str()) {
                    (Some(number), "prompt", _) => {
                        characters.push((number, value));
                        ShotField::Character(number)
                    }
                    (None, _, "scene composition") => {
                        scene = value;
                        ShotField::Scene
                    }
                    _ => ShotField::None,
                };
            } else if !line.trim().is_empty() {
                match current {
                    ShotField::Scene => {
                        scene.push('\n');
                        scene.push_str(line.trim());
                    }
                    ShotField::Character(number) => {
                        if let Some(entry) = characters.iter_mut().find(|(id, _)| *id == number) {
                            entry.1.push('\n');
                            entry.1.push_str(line.trim());
                        }
                    }
                    ShotField::None => {}
                }
            }
        }
        let scene = scene.trim().trim_end_matches(';').trim().to_owned();
        if scene.is_empty() {
            continue;
        }
        characters.sort_by_key(|(number, _)| *number);
        let characters = characters
            .into_iter()
            .map(|(_, prompt)| prompt.trim().trim_end_matches(';').trim().to_owned())
            .filter(|prompt| !prompt.is_empty())
            .collect();
        shots.push(Shot {
            title,
            scene,
            characters,
        });
    }
    shots
}

#[derive(Debug, Clone, Copy)]
enum ShotField {
    Scene,
    Character(i32),
    None,
}

/// 把一张分镜压成插图提示词里的分镜段文本：标题 + 场景构图 + 各角色提示词。
pub fn shot_text(shot: &Shot) -> String {
    let mut parts: Vec<String> = Vec::new();
    let title = shot.title.trim();
    if !title.is_empty() {
        parts.push(format!("镜头标题：{title}"));
    }
    let scene = shot.scene.trim();
    if !scene.is_empty() {
        parts.push(scene.to_owned());
    }
    for character in &shot.characters {
        let character = character.trim();
        if !character.is_empty() {
            parts.push(character.to_owned());
        }
    }
    parts.join("\n")
}

/// Kotlin `Illustrator.Style` 默认正向模板里的占位符。
/// 把画风模板套到画面要点上，对齐 Kotlin `Illustrator.compose`：
/// `{{characters}}` / `{{scene}}` / `{{action}}` 会被替换，`{{setting}}` /
/// `{{lighting}}` / `{{camera}}` 去掉。模板里没有占位符时，把场景接在模板后面，
/// 避免只留下质量词而丢掉正文要点。
pub fn apply_style_template(template: &str, scene: &str, characters: &str) -> String {
    let template = template.trim();
    let scene = scene.trim();
    let characters = characters.trim();
    if template.is_empty() {
        return scene.to_owned();
    }
    static PLACEHOLDER_RE: OnceLock<Regex> = OnceLock::new();
    static SETTING_RE: OnceLock<Regex> = OnceLock::new();
    let placeholder =
        PLACEHOLDER_RE.get_or_init(|| Regex::new(r"\{\{\w+\}\}").expect("valid placeholder regex"));
    if !placeholder.is_match(template) {
        return normalize_tag_list(&format!("{template}, {scene}"));
    }
    let has_scene_slot = template.contains("{{scene}}");
    let mut positive = template.replace("{{characters}}", characters);
    positive = positive.replace("{{scene}}", scene);
    let action = if has_scene_slot { "" } else { scene };
    positive = positive.replace("{{action}}", action);
    let setting = SETTING_RE.get_or_init(|| {
        Regex::new(r"\{\{(setting|lighting|camera)\}\}").expect("valid slot regex")
    });
    let positive = setting.replace_all(&positive, "");
    normalize_tag_list(&positive)
}

fn normalize_tag_list(input: &str) -> String {
    static COMMA_RE: OnceLock<Regex> = OnceLock::new();
    static MULTI_RE: OnceLock<Regex> = OnceLock::new();
    let comma = COMMA_RE.get_or_init(|| Regex::new(r"\s*,\s*").expect("valid comma regex"));
    let multi = MULTI_RE.get_or_init(|| Regex::new(r"(, ){2,}").expect("valid multi-comma regex"));
    let text = comma.replace_all(input, ", ");
    let text = multi.replace_all(&text, ", ");
    text.trim().trim_matches(',').trim().to_owned()
}

/// 按家族拼出最终正/负向提示词，对齐 Kotlin `Illustrator.compose` 的字段语义。
/// 自然语言系只用场景（加人物描述），不套标签模板；NovelAI 的人物不进底栏正向词；
/// 负面词是画风负面 + 本张图额外负面，空段不加。
pub fn compose_style_prompts(
    family: ImageFamily,
    scene: &str,
    style_positive: &str,
    style_negative: &str,
    shot_negative: &str,
    characters: &str,
) -> (String, String) {
    let negative = [style_negative, shot_negative]
        .into_iter()
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .collect::<Vec<_>>()
        .join(", ");
    let positive = match family {
        ImageFamily::NaturalLanguage => {
            let mut parts = Vec::new();
            if !scene.trim().is_empty() {
                parts.push(scene.trim().to_owned());
            }
            if !characters.trim().is_empty() {
                parts.push(characters.trim().to_owned());
            }
            let base_scene = parts.join(" ");
            let trimmed_style = style_positive.trim();
            if trimmed_style.contains("{{scene}}") && !trimmed_style.contains("{{characters}}") {
                apply_style_template(trimmed_style, &base_scene, "")
            } else {
                base_scene
            }
        }
        ImageFamily::NovelAi => apply_style_template(style_positive, scene, ""),
        ImageFamily::SdTags => apply_style_template(style_positive, scene, characters),
    };
    (positive, negative)
}

/// 插图阶段提示词拼装（纯函数，不依赖网络 / Store）。
///
/// 段落顺序：分镜段 → 世界观段 → 场景描述 → 角色 → 导演规则段 → 用户画风段。
/// 空段不出现；导演规则只在插件启用且服务为 NovelAI 时由调用方传入，`None` 即不含；
/// 场景、角色、用户画风始终原样保留，导演 / 世界观内容不覆盖它们。
#[allow(clippy::too_many_arguments)]
pub fn compose_image_prompt(
    scene: &str,
    card_name: &str,
    style: &str,
    shot: Option<&str>,
    worldbook: Option<&str>,
    director: Option<&str>,
) -> String {
    let mut parts: Vec<String> = Vec::new();
    if let Some(shot) = shot.map(str::trim).filter(|text| !text.is_empty()) {
        parts.push(format!("【分镜】\n{shot}"));
    }
    if let Some(worldbook) = worldbook.map(str::trim).filter(|text| !text.is_empty()) {
        parts.push(format!("【世界观】\n{worldbook}"));
    }
    let scene = scene.trim();
    if !scene.is_empty() {
        parts.push(scene.to_owned());
    }
    let card_name = card_name.trim();
    if !card_name.is_empty() {
        parts.push(format!("角色：{card_name}"));
    }
    if let Some(director) = director.map(str::trim).filter(|text| !text.is_empty()) {
        parts.push(format!("【插图导演规则】\n{director}"));
    }
    let style = style.trim();
    if !style.is_empty() {
        parts.push(format!("风格：{style}"));
    }
    parts.join("\n")
}

/// Kotlin 内置 ComfyUI 文生图工作流；占位符为 %prompt% %negative% %width% %height% %seed% %model%。
const DEFAULT_COMFY_WORKFLOW: &str = r#"{
  "4": {"class_type": "CheckpointLoaderSimple", "inputs": {"ckpt_name": "%model%"}},
  "6": {"class_type": "CLIPTextEncode", "inputs": {"text": "%prompt%", "clip": ["4", 1]}},
  "7": {"class_type": "CLIPTextEncode", "inputs": {"text": "%negative%", "clip": ["4", 1]}},
  "5": {"class_type": "EmptyLatentImage", "inputs": {"width": "%width%", "height": "%height%", "batch_size": 1}},
  "3": {"class_type": "KSampler", "inputs": {"seed": "%seed%", "steps": 28, "cfg": 7, "sampler_name": "euler_ancestral", "scheduler": "normal", "denoise": 1, "model": ["4", 0], "positive": ["6", 0], "negative": ["7", 0], "latent_image": ["5", 0]}},
  "8": {"class_type": "VAEDecode", "inputs": {"samples": ["3", 0], "vae": ["4", 2]}},
  "9": {"class_type": "SaveImage", "inputs": {"filename_prefix": "Parink", "images": ["8", 0]}}
}"#;

fn json_string_contents(value: &str) -> String {
    let encoded = serde_json::to_string(value).unwrap_or_else(|_| "\"\"".to_owned());
    encoded
        .strip_prefix('"')
        .and_then(|text| text.strip_suffix('"'))
        .unwrap_or(&encoded)
        .to_owned()
}

/// 把占位符换进工作流。字符串占位符按 JSON 转义；整个值就是 %width% 这类时换成数字。
/// 仅当模板为空、走内置流程时，才把保存的 steps/cfg/sampler 写进默认图。
#[allow(clippy::too_many_arguments)]
pub fn apply_comfy_workflow(
    template: &str,
    prompt: &str,
    negative: &str,
    width: u64,
    height: u64,
    seed: i64,
    model: &str,
    sampling: Option<(u32, f64, &str)>,
) -> Result<Value> {
    let mut text = if template.trim().is_empty() {
        let mut graph = DEFAULT_COMFY_WORKFLOW.to_string();
        if let Some((steps, cfg, sampler)) = sampling {
            graph = graph.replace("\"steps\": 28", &format!("\"steps\": {steps}"));
            graph = graph.replace("\"cfg\": 7", &format!("\"cfg\": {cfg}"));
            let escaped = json_string_contents(sampler);
            graph = graph.replace(
                "\"sampler_name\": \"euler_ancestral\"",
                &format!("\"sampler_name\": \"{escaped}\""),
            );
        }
        graph
    } else {
        template.to_string()
    };
    for (key, value) in [
        ("%width%", width.to_string()),
        ("%height%", height.to_string()),
        ("%seed%", seed.to_string()),
    ] {
        text = text.replace(&format!("\"{key}\""), &value);
        text = text.replace(key, &value);
    }
    for (key, value) in [
        ("%prompt%", prompt),
        ("%negative%", negative),
        ("%model%", model),
    ] {
        text = text.replace(key, &json_string_contents(value));
    }
    let parsed: Value = serde_json::from_str(&text)
        .map_err(|error| CoreError::Invalid(format!("ComfyUI 工作流不是 JSON：{error}")))?;
    if !parsed.is_object() {
        return Err(CoreError::Invalid("ComfyUI 工作流不是 JSON 对象".into()));
    }
    Ok(parsed)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ComfyFile {
    pub name: String,
    pub subfolder: String,
    pub kind: String,
}

/// `/history/{id}` 里第一张输出图；还没跑完返回 `None`。
pub fn comfy_output(history: &Value, id: &str) -> Option<ComfyFile> {
    let outputs = history.get(id)?.get("outputs")?.as_object()?;
    for node in outputs.values() {
        let Some(images) = node.get("images").and_then(Value::as_array) else {
            continue;
        };
        let Some(image) = images.first() else {
            continue;
        };
        let name = image
            .get("filename")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned();
        if name.is_empty() {
            continue;
        }
        let subfolder = image
            .get("subfolder")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned();
        let kind = image
            .get("type")
            .and_then(Value::as_str)
            .filter(|value| !value.is_empty())
            .unwrap_or("output")
            .to_owned();
        return Some(ComfyFile {
            name,
            subfolder,
            kind,
        });
    }
    None
}

fn comfy_base(endpoint: &str) -> String {
    endpoint.trim().trim_end_matches('/').to_owned()
}

async fn comfy_send(request: reqwest::RequestBuilder, api_key: &str) -> Result<reqwest::Response> {
    let request = if api_key.trim().is_empty() {
        request
    } else {
        request.bearer_auth(api_key.trim())
    };
    Ok(request.send().await?)
}

async fn generate_comfy(
    config: &ImageConfig,
    prompt: &str,
    size: &str,
    options: &ImageOptions,
) -> Result<Vec<u8>> {
    let (width, height) = parse_size_raw(size);
    let seed = options.seed.unwrap_or_else(default_seed);
    let sampling = Some((options.steps, options.cfg, options.sampler.as_str()));
    let graph = apply_comfy_workflow(
        &options.workflow,
        prompt,
        &options.negative,
        width,
        height,
        seed,
        &config.model,
        sampling,
    )?;
    let base = comfy_base(&config.endpoint);
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(180))
        .build()?;
    let response = comfy_send(
        client
            .post(format!("{base}/prompt"))
            .json(&json!({ "prompt": graph })),
        &config.api_key,
    )
    .await?;
    let status = response.status();
    let text = response.text().await?;
    if !status.is_success() {
        let detail: String = text.chars().take(600).collect();
        return Err(CoreError::Invalid(format!(
            "ComfyUI 返回 {status}：{detail}"
        )));
    }
    let value: Value = serde_json::from_str(&text)?;
    let id = value
        .get("prompt_id")
        .and_then(Value::as_str)
        .ok_or_else(|| {
            CoreError::Invalid(format!(
                "ComfyUI 没有返回 prompt_id：{}",
                text.chars().take(200).collect::<String>()
            ))
        })?
        .to_owned();
    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(300);
    while std::time::Instant::now() < deadline {
        tokio::time::sleep(std::time::Duration::from_millis(1500)).await;
        let history =
            comfy_send(client.get(format!("{base}/history/{id}")), &config.api_key).await?;
        if !history.status().is_success() {
            continue;
        }
        let text = history.text().await?;
        let Ok(parsed) = serde_json::from_str::<Value>(&text) else {
            continue;
        };
        let Some(file) = comfy_output(&parsed, &id) else {
            continue;
        };
        let mut url = reqwest::Url::parse(&format!("{base}/view"))
            .map_err(|error| CoreError::Invalid(format!("ComfyUI 地址无效：{error}")))?;
        url.query_pairs_mut()
            .append_pair("filename", &file.name)
            .append_pair("subfolder", &file.subfolder)
            .append_pair("type", &file.kind);
        let image = comfy_send(client.get(url), &config.api_key).await?;
        let status = image.status();
        if !status.is_success() {
            let detail: String = image
                .text()
                .await
                .unwrap_or_default()
                .chars()
                .take(600)
                .collect();
            return Err(CoreError::Invalid(format!(
                "ComfyUI 返回 {status}：{detail}"
            )));
        }
        return Ok(image.bytes().await?.to_vec());
    }
    Err(CoreError::Invalid("ComfyUI 超过 5 分钟没出图".into()))
}

pub fn gemini_generate_url(endpoint: &str, model: &str) -> String {
    format!(
        "{}/models/{}:generateContent",
        endpoint.trim().trim_end_matches('/'),
        model.trim().trim_start_matches('/')
    )
}

pub fn gemini_body(prompt: &str) -> Value {
    json!({
        "contents": [{ "parts": [{ "text": prompt }] }],
        "generationConfig": { "responseModalities": ["IMAGE"] }
    })
}

/// generateContent 返回里第一段 inlineData / inline_data 的 base64。
pub fn gemini_image(response: &Value) -> Option<String> {
    let candidates = response.get("candidates")?.as_array()?;
    for candidate in candidates {
        let Some(parts) = candidate
            .get("content")
            .and_then(|content| content.get("parts"))
            .and_then(Value::as_array)
        else {
            continue;
        };
        for part in parts {
            let data = part
                .get("inlineData")
                .or_else(|| part.get("inline_data"))
                .and_then(|value| value.get("data"))
                .and_then(Value::as_str)
                .unwrap_or_default();
            if !data.is_empty() {
                return Some(data.to_owned());
            }
        }
    }
    None
}

async fn generate_gemini(config: &ImageConfig, prompt: &str) -> Result<Vec<u8>> {
    if config.api_key.trim().is_empty() {
        return Err(CoreError::Invalid("先填写 Gemini API Key".into()));
    }
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(180))
        .build()?;
    let response = client
        .post(gemini_generate_url(&config.endpoint, &config.model))
        .header("x-goog-api-key", config.api_key.trim())
        .json(&gemini_body(prompt))
        .send()
        .await?;
    let status = response.status();
    let text = response.text().await?;
    if !status.is_success() {
        let detail: String = text.chars().take(600).collect();
        return Err(CoreError::Invalid(format!(
            "Gemini 返回 {status}：{detail}"
        )));
    }
    let value: Value = serde_json::from_str(&text)?;
    let encoded = gemini_image(&value).ok_or_else(|| {
        CoreError::Invalid(format!(
            "Gemini 没有返回图片：{}",
            text.split_whitespace()
                .collect::<Vec<_>>()
                .join(" ")
                .chars()
                .take(200)
                .collect::<String>()
        ))
    })?;
    BASE64
        .decode(encoded)
        .map_err(|error| CoreError::Invalid(format!("图片 base64 无效：{error}")))
}

fn normalize_endpoint(endpoint: &str) -> String {
    let trimmed = endpoint.trim().trim_end_matches('/');
    if trimmed.ends_with("/images/generations") {
        trimmed.to_owned()
    } else if trimmed.ends_with("/v1") {
        format!("{trimmed}/images/generations")
    } else {
        format!("{trimmed}/v1/images/generations")
    }
}

// ---------------------------------------------------------------------------
// Illustrator & ImageBlocks 纯函数（对齐 Kotlin `Illustrator.kt` / `ImageBlocks.kt`）
// ---------------------------------------------------------------------------

pub const MAX_PER_FLOOR: usize = 2;
pub const ANCHOR_CHARS: usize = 24;
const MS_PER_DAY: i64 = 24 * 60 * 60 * 1000;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct Figure {
    pub name: String,
    pub prompt: String,
    pub uc: String,
    pub x: Option<f64>,
    pub y: Option<f64>,
}

/// 今日（本地时区 `offset_secs`）剩余自动配图额度；`budget == 0` 表示不限，返回 [`MAX_PER_FLOOR`]。
pub fn budget_left(created_at_ms: &[i64], budget: u32, now_ms: i64, offset_secs: i32) -> usize {
    if budget == 0 {
        return MAX_PER_FLOOR;
    }
    let offset_ms = i64::from(offset_secs) * 1000;
    let today = (now_ms + offset_ms).div_euclid(MS_PER_DAY);
    let used = created_at_ms
        .iter()
        .filter(|&&ts| (ts + offset_ms).div_euclid(MS_PER_DAY) == today)
        .count();
    (budget as usize).saturating_sub(used)
}

/// 同一组人物（名字排序去空后以 `|` 拼接）生成确定性正种子（对齐 Kotlin `Illustrator.seed`）。
pub fn character_seed(names: &[&str]) -> Option<i64> {
    let mut cleaned: Vec<&str> = names
        .iter()
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .collect();
    if cleaned.is_empty() {
        return None;
    }
    cleaned.sort();
    let joined = cleaned.join("|");
    Some(i64::from(crate::book_edits::java_string_hash(&joined)) & 0x7fff_ffff)
}

pub fn paragraphs(story: &str) -> Vec<String> {
    story
        .lines()
        .map(str::trim)
        .filter(|line| !line.is_empty())
        .map(str::to_owned)
        .collect()
}

pub fn anchor_of(paragraph: &str) -> String {
    let trimmed = paragraph.trim();
    let count = trimmed.chars().count();
    trimmed
        .chars()
        .skip(count.saturating_sub(ANCHOR_CHARS))
        .collect()
}

/// 解析 `名字|提示词|负面词|x,y` 行（后两项可空）。
pub fn parse_figure_line(line: &str) -> Option<Figure> {
    let parts: Vec<&str> = line.split('|').map(str::trim).collect();
    let name = parts.first().copied().unwrap_or("");
    let raw_prompt = parts.get(1).copied().unwrap_or("");
    if name.is_empty() && raw_prompt.is_empty() {
        return None;
    }
    let prompt = if raw_prompt.is_empty() {
        name.to_owned()
    } else {
        raw_prompt.to_owned()
    };
    let uc = parts.get(2).copied().unwrap_or("").to_owned();
    let center: Vec<f64> = parts
        .get(3)
        .copied()
        .unwrap_or("")
        .split([',', '，'])
        .filter_map(|item| item.trim().parse::<f64>().ok().map(|v| v.clamp(0.0, 1.0)))
        .collect();
    Some(Figure {
        name: name.to_owned(),
        prompt,
        uc,
        x: center.first().copied(),
        y: center.get(1).copied(),
    })
}

/// 应用角色外貌库：库里已有的人物替换为固定外貌词；未入库且 `prompt != name` 的新人物记入 `learned` 交由上层存卡设置。
pub fn apply_appearances(
    figures: &[Figure],
    library: &BTreeMap<String, String>,
) -> (Vec<Figure>, BTreeMap<String, String>) {
    let mut learned = BTreeMap::new();
    let mut out = Vec::with_capacity(figures.len());
    for fig in figures {
        let mut next = fig.clone();
        if let Some(known) = library.get(&fig.name).filter(|s| !s.trim().is_empty()) {
            next.prompt = known.clone();
        } else if !fig.name.trim().is_empty()
            && !fig.prompt.trim().is_empty()
            && fig.prompt.trim() != fig.name.trim()
        {
            learned.insert(fig.name.clone(), fig.prompt.clone());
        }
        out.push(next);
    }
    (out, learned)
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct ImageBlockPayload {
    pub title: String,
    pub scene: String,
    pub scene_uc: String,
    pub characters: Vec<CharCaption>,
}

/// 完整解析 `image### … ###` 出图块（含 `Scene UC`、`Character N UC`、`|centers:x,y` 与 `1girl/1boy` 规范化）。
pub fn parse_image_blocks(text: &str) -> Vec<ImageBlockPayload> {
    static CENTER_RE: OnceLock<Regex> = OnceLock::new();
    static COUNT_WORD_RE: OnceLock<Regex> = OnceLock::new();
    let source = imgthink_re().replace_all(text, "");
    let block = image_block_re();
    let field = shot_field_re();
    let center_re = CENTER_RE.get_or_init(|| {
        Regex::new(r"(?i)\|\s*centers?\s*[:：]\s*\[?\s*([\d.]+)\s*,\s*([\d.]+)").unwrap()
    });
    let count_word_re = COUNT_WORD_RE.get_or_init(|| Regex::new(r"(?i)\b1(girl|boy)\b").unwrap());

    let mut out = Vec::new();
    for capture in block.captures_iter(&source) {
        let matched = &capture[0];
        if !matched.ends_with("###") || matched.len() <= "image######".len() {
            continue;
        }
        let body = capture.get(2).map(|m| m.as_str()).unwrap_or("");
        let title = capture
            .get(1)
            .map(|m| m.as_str().trim().to_owned())
            .unwrap_or_default();
        let mut fields: BTreeMap<String, String> = BTreeMap::new();
        let mut active_key: Option<String> = None;
        for line in body.lines() {
            if let Some(m) = field.captures(line) {
                let kind = m.get(1).map(|v| v.as_str()).unwrap_or("");
                let key = match (m.get(2), m.get(3)) {
                    (Some(num), Some(suffix)) => {
                        format!("c{}.{}", num.as_str(), suffix.as_str().to_ascii_lowercase())
                    }
                    _ => kind.to_ascii_lowercase(),
                };
                let val = m.get(4).map(|v| v.as_str()).unwrap_or("");
                fields.entry(key.clone()).or_default().push_str(val);
                active_key = Some(key);
            } else if !line.trim().is_empty() {
                if let Some(ref key) = active_key {
                    let entry = fields.entry(key.clone()).or_default();
                    entry.push('\n');
                    entry.push_str(line.trim());
                }
            }
        }
        let clean = |key: &str| -> String {
            fields
                .get(key)
                .map(|s| s.trim().trim_end_matches(';').trim().to_owned())
                .unwrap_or_default()
        };
        let scene = clean("scene composition");
        if scene.is_empty() {
            continue;
        }
        let scene_uc = clean("scene uc");
        let mut char_ids: Vec<i32> = fields
            .keys()
            .filter_map(|k| {
                k.strip_prefix('c')
                    .and_then(|rest| rest.strip_suffix(".prompt"))
                    .and_then(|num| num.parse::<i32>().ok())
            })
            .collect();
        char_ids.sort();
        char_ids.dedup();
        let mut characters = Vec::new();
        for id in char_ids {
            let prompt_raw = clean(&format!("c{id}.prompt"));
            if prompt_raw.is_empty() {
                continue;
            }
            let uc_raw = clean(&format!("c{id}.uc"));
            let center_caps = center_re.captures(&prompt_raw);
            let before_pipe = prompt_raw.split('|').next().unwrap_or("").trim();
            let normalized = count_word_re
                .replace_all(before_pipe, "$1")
                .trim()
                .to_owned();
            if normalized.is_empty() {
                continue;
            }
            let coord = |idx: usize| -> Option<f64> {
                center_caps
                    .as_ref()
                    .and_then(|c| c.get(idx))
                    .and_then(|m| m.as_str().parse::<f64>().ok())
                    .map(|v| v.clamp(0.0, 1.0))
            };
            characters.push(CharCaption {
                prompt: normalized,
                uc: uc_raw,
                x: coord(1),
                y: coord(2),
            });
        }
        out.push(ImageBlockPayload {
            title,
            scene,
            scene_uc,
            characters,
        });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    fn config(endpoint: &str, model: &str) -> ImageConfig {
        ImageConfig {
            endpoint: endpoint.into(),
            model: model.into(),
            api_key: "k".into(),
        }
    }

    #[test]
    fn nai_45_body_uses_v4_prompt_and_45_params() {
        let body = nai_body(
            &config("https://image.novelai.net", "nai-diffusion-4-5-full"),
            "1girl, solo",
            1024,
            1024,
            42,
            "",
        );
        let parameters = &body["parameters"];
        assert_eq!(body["model"], "nai-diffusion-4-5-full");
        assert_eq!(body["action"], "generate");
        assert_eq!(parameters["params_version"], 3);
        assert_eq!(parameters["width"], 1024);
        assert_eq!(parameters["height"], 1024);
        assert!(parameters["v4_prompt"]["caption"]["base_caption"]
            .as_str()
            .unwrap()
            .contains("very aesthetic"));
        assert!(parameters.get("noise_schedule").is_none());
        assert!(body.get("use_new_shared_trial").is_none());
    }

    #[test]
    fn nai_v5_body_uses_params_version_4_and_noise_schedule() {
        let body = nai_body(
            &config("https://image.novelai.net", "nai-diffusion-5-full"),
            "1girl",
            832,
            1216,
            7,
            "",
        );
        assert_eq!(body["parameters"]["params_version"], 4);
        assert_eq!(body["parameters"]["noise_schedule"], "karras");
        assert_eq!(body["parameters"]["width"], 832);
        assert_eq!(body["parameters"]["height"], 1216);
    }

    #[test]
    fn mirror_gets_shared_trial_and_fallback_url() {
        let mirror = "https://nai.example.test";
        let body = nai_body(
            &config(mirror, "nai-diffusion-4-5-full"),
            "x",
            1024,
            1024,
            1,
            "",
        );
        assert_eq!(body["use_new_shared_trial"], true);
        assert_eq!(
            nai_candidate_urls(mirror),
            vec![
                "https://nai.example.test/ai/generate-image".to_owned(),
                "https://nai.example.test".to_owned()
            ]
        );
        assert_eq!(
            nai_candidate_urls("https://image.novelai.net"),
            vec!["https://image.novelai.net/ai/generate-image".to_owned()]
        );
    }

    #[test]
    fn director_applies_only_for_novelai() {
        assert!(director_applies("novelai", true));
        assert!(!director_applies("novelai", false));
        assert!(!director_applies("openai", true));
        assert!(!director_applies("gemini", true));
        assert!(!director_applies("sd-webui", true));
    }

    #[test]
    fn image_provider_recognizes_nai_model_and_endpoint() {
        assert_eq!(
            image_provider("https://image.novelai.net", "nai-diffusion-5-full", ""),
            "novelai"
        );
        assert_eq!(
            image_provider("https://nai.example.test/ai/generate-image", "sd_xl", ""),
            "novelai"
        );
        assert_eq!(image_provider("", "nai-diffusion-4-5-full", ""), "novelai");
        assert_eq!(
            image_provider("https://api.openai.com/v1", "gpt-image-1", "openai"),
            "openai"
        );
        assert_eq!(
            image_provider("http://127.0.0.1:7860", "sd_xl_base_1.0", "sd-webui"),
            "sd_webui"
        );
        assert_eq!(
            image_provider("http://127.0.0.1:8188", "sd_xl_base_1.0.safetensors", ""),
            "comfyui"
        );
        assert_eq!(
            image_provider(
                "https://generativelanguage.googleapis.com/v1beta",
                "gemini-2.5-flash-image",
                ""
            ),
            "gemini"
        );
    }

    #[test]
    fn image_api_defaults_match_kotlin_enum() {
        let expected = [
            (
                ImageApi::OpenAi,
                "openai",
                "OpenAI 兼容",
                "https://api.openai.com/v1",
                "gpt-image-1",
                true,
            ),
            (
                ImageApi::SdWebUi,
                "sd_webui",
                "SD WebUI",
                "http://127.0.0.1:7860",
                "sd_xl_base_1.0",
                false,
            ),
            (
                ImageApi::ComfyUi,
                "comfyui",
                "ComfyUI",
                "http://127.0.0.1:8188",
                "sd_xl_base_1.0.safetensors",
                false,
            ),
            (
                ImageApi::NovelAi,
                "novelai",
                "NovelAI",
                "https://image.novelai.net",
                "nai-diffusion-4-5-full",
                true,
            ),
            (
                ImageApi::Gemini,
                "gemini",
                "Gemini",
                "https://generativelanguage.googleapis.com/v1beta",
                "gemini-2.5-flash-image",
                true,
            ),
        ];
        for (api, id, label, url, model, needs_key) in expected {
            assert_eq!(api.as_str(), id);
            assert_eq!(api.label(), label);
            assert_eq!(api.default_base_url(), url);
            assert_eq!(api.default_model(), model);
            assert_eq!(api.needs_key(), needs_key);
            assert_eq!(ImageApi::from_name(id), Some(api));
        }
        assert_eq!(ImageApi::from_name("SD-WEBUI"), Some(ImageApi::SdWebUi));
        assert_eq!(ImageApi::from_name("comfy"), Some(ImageApi::ComfyUi));
        assert_eq!(ImageApi::from_name("nai"), Some(ImageApi::NovelAi));
        assert_eq!(ImageApi::from_name("mystery"), None);
        assert_eq!(ImageApi::OpenAi.family(), ImageFamily::NaturalLanguage);
        assert_eq!(ImageApi::Gemini.family(), ImageFamily::NaturalLanguage);
        assert_eq!(ImageApi::SdWebUi.family(), ImageFamily::SdTags);
        assert_eq!(ImageApi::ComfyUi.family(), ImageFamily::SdTags);
        assert_eq!(ImageApi::NovelAi.family(), ImageFamily::NovelAi);
    }

    #[test]
    fn apply_comfy_workflow_escapes_strings_and_unquotes_numbers() {
        let graph = apply_comfy_workflow(
            "",
            "a \"cat\"\nsitting",
            "bad",
            832,
            1216,
            42,
            "model.safetensors",
            None,
        )
        .unwrap();
        assert_eq!(graph["6"]["inputs"]["text"], "a \"cat\"\nsitting");
        assert_eq!(graph["5"]["inputs"]["width"], 832);
        assert_eq!(graph["5"]["inputs"]["height"], 1216);
        assert_eq!(graph["3"]["inputs"]["seed"], 42);
        assert_eq!(graph["3"]["inputs"]["steps"], 28);
        assert_eq!(graph["4"]["inputs"]["ckpt_name"], "model.safetensors");
    }

    #[test]
    fn apply_comfy_workflow_uses_sampling_only_on_default_graph() {
        let default_graph = apply_comfy_workflow(
            "",
            "a",
            "b",
            1024,
            1024,
            1,
            "m.safetensors",
            Some((30, 6.0, "euler")),
        )
        .unwrap();
        assert_eq!(default_graph["3"]["inputs"]["steps"], 30);
        assert_eq!(default_graph["3"]["inputs"]["cfg"], 6.0);
        assert_eq!(default_graph["3"]["inputs"]["sampler_name"], "euler");
        let custom = r#"{"1":{"class_type":"SaveImage","inputs":{"text":"%prompt%","steps":28}}}"#;
        let custom_graph =
            apply_comfy_workflow(custom, "hello", "", 8, 8, 1, "m", Some((40, 9.0, "ddim")))
                .unwrap();
        assert_eq!(custom_graph["1"]["inputs"]["text"], "hello");
        assert_eq!(custom_graph["1"]["inputs"]["steps"], 28);
    }

    #[test]
    fn comfy_output_reads_first_saved_image() {
        let history: Value = serde_json::from_str(
            r#"{"x":{"outputs":{"9":{"images":[{"filename":"Parink_1.png","subfolder":"","type":"output"}]}}}}"#,
        )
        .unwrap();
        assert_eq!(
            comfy_output(&history, "x"),
            Some(ComfyFile {
                name: "Parink_1.png".into(),
                subfolder: String::new(),
                kind: "output".into(),
            })
        );
        let empty: Value = serde_json::from_str("{}").unwrap();
        assert_eq!(comfy_output(&empty, "x"), None);
    }

    #[test]
    fn gemini_body_and_image_match_kotlin() {
        let body = gemini_body("一幅雨后车站");
        assert_eq!(body["contents"][0]["parts"][0]["text"], "一幅雨后车站");
        assert_eq!(body["generationConfig"]["responseModalities"][0], "IMAGE");
        assert_eq!(
            gemini_generate_url(
                "https://generativelanguage.googleapis.com/v1beta/",
                "gemini-2.5-flash-image"
            ),
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-image:generateContent"
        );
        let response: Value = serde_json::from_str(
            r#"{"candidates":[{"content":{"parts":[{"text":"好的"},{"inlineData":{"mimeType":"image/png","data":"QUJD"}}]}}]}"#,
        )
        .unwrap();
        assert_eq!(gemini_image(&response).as_deref(), Some("QUJD"));
        let snake: Value = serde_json::from_str(
            r#"{"candidates":[{"content":{"parts":[{"inline_data":{"data":"QUJD"}}]}}]}"#,
        )
        .unwrap();
        assert_eq!(gemini_image(&snake).as_deref(), Some("QUJD"));
    }

    #[test]
    fn natural_body_includes_optional_style() {
        let plain = natural_body("gpt-image-1", "a cat", "1024x1024", "");
        assert!(plain.get("style").is_none());
        let styled = natural_body("gpt-image-1", "a cat", "1024x1024", "vivid");
        assert_eq!(styled["style"], "vivid");
    }

    #[test]
    fn parse_size_accepts_star_separator() {
        assert_eq!(parse_size_raw("832*1216"), (832, 1216));
        assert_eq!(parse_size("832x1216"), (832, 1216));
    }

    #[test]
    fn family_of_recognizes_novelai() {
        assert_eq!(
            family_of("https://image.novelai.net", "nai-diffusion-5-full", ""),
            ImageFamily::NovelAi
        );
        assert_eq!(
            family_of("", "nai-diffusion-4-5-full", ""),
            ImageFamily::NovelAi
        );
        assert_eq!(
            family_of(
                "https://nai.example.test/ai/generate-image",
                "anything",
                "novelai"
            ),
            ImageFamily::NovelAi
        );
    }

    #[test]
    fn family_of_recognizes_sd_tags() {
        assert_eq!(
            family_of(
                "http://127.0.0.1:8188",
                "sd_xl_base_1.0.safetensors",
                "comfyui"
            ),
            ImageFamily::SdTags
        );
        assert_eq!(
            family_of("http://127.0.0.1:7860", "sd_xl_base_1.0", "sd-webui"),
            ImageFamily::SdTags
        );
        assert_eq!(
            family_of("https://example.test", "stable-diffusion-xl-1.0", ""),
            ImageFamily::SdTags
        );
    }

    #[test]
    fn family_of_recognizes_natural_language() {
        assert_eq!(
            family_of("https://api.openai.com/v1", "gpt-image-1", "openai"),
            ImageFamily::NaturalLanguage
        );
        assert_eq!(
            family_of(
                "https://generativelanguage.googleapis.com/v1beta",
                "gemini-2.5-flash-image",
                "gemini"
            ),
            ImageFamily::NaturalLanguage
        );
        assert_eq!(
            family_of("https://api.openai.com/v1", "gpt-image-1", ""),
            ImageFamily::NaturalLanguage
        );
    }

    #[test]
    fn sd_body_keeps_tag_syntax_and_sd_param_keys() {
        let body = sd_body(
            "sd_xl_base_1.0",
            "1girl, solo, rain, neon light",
            "lowres, bad hands",
            1024,
            1024,
            42,
            30,
            7.5,
            "euler_ancestral",
        );
        // 标签原样进 prompt；负向独立键；SD 采样参数齐备。
        assert_eq!(body["prompt"], "1girl, solo, rain, neon light");
        assert_eq!(body["negative_prompt"], "lowres, bad hands");
        assert_eq!(body["steps"], 30);
        assert_eq!(body["cfg_scale"], 7.5);
        assert_eq!(body["sampler_name"], "euler_ancestral");
        assert_eq!(body["width"], 1024);
        assert_eq!(body["height"], 1024);
        assert_eq!(body["seed"], 42);
        assert_eq!(
            body["override_settings"]["sd_model_checkpoint"],
            "sd_xl_base_1.0"
        );
        // 不混用自然语言系的响应格式键。
        assert!(body.get("response_format").is_none());
        assert!(body.get("n").is_none());
    }

    #[test]
    fn natural_body_sentence_strips_weights_and_has_no_sd_keys() {
        let body = natural_body(
            "gpt-image-1",
            "(1girl:1.2), solo, rain; neon light",
            "1024x1024",
            "",
        );
        let prompt = body["prompt"].as_str().unwrap().to_owned();
        // 权重括号与冒号倍率被剥掉，逗号降级为空格。
        assert!(!prompt.contains('('));
        assert!(!prompt.contains(')'));
        assert!(!prompt.contains("1.2"));
        assert!(prompt.contains("1girl"));
        assert_eq!(body["model"], "gpt-image-1");
        assert_eq!(body["size"], "1024x1024");
        assert_eq!(body["response_format"], "b64_json");
        // 自然语言系不带标签系参数键。
        for key in [
            "negative_prompt",
            "steps",
            "cfg_scale",
            "sampler_name",
            "seed",
            "width",
            "height",
        ] {
            assert!(
                body.get(key).is_none(),
                "natural body should not carry {key}"
            );
        }
    }

    #[test]
    fn nai_body_does_not_carry_sd_cfg_keys() {
        let body = nai_body(
            &config("https://image.novelai.net", "nai-diffusion-4-5-full"),
            "1girl, solo",
            1024,
            1024,
            42,
            "",
        );
        assert_eq!(
            body["input"],
            "1girl, solo, very aesthetic, masterpiece, no text"
        );
        assert!(body.get("cfg_scale").is_none());
        assert!(body.get("sampler_name").is_none());
        assert!(body.get("negative_prompt").is_none());
        // NAI 参数在 parameters 子对象里。
        assert!(body["parameters"].get("negative_prompt").is_some());
    }

    #[test]
    fn nai_body_uses_custom_negative_when_provided() {
        let body = nai_body(
            &config("https://image.novelai.net", "nai-diffusion-4-5-full"),
            "1girl, solo",
            1024,
            1024,
            42,
            "worst quality, text",
        );
        assert_eq!(body["parameters"]["negative_prompt"], "worst quality, text");
        assert_eq!(
            body["parameters"]["v4_negative_prompt"]["caption"]["base_caption"],
            "worst quality, text"
        );
    }

    #[test]
    fn compose_style_prompts_matches_kotlin_family_rules() {
        let template = "masterpiece, best quality, very aesthetic, absurdres, illustration, {{characters}}, {{action}}, {{setting}}, {{lighting}}, detailed background, cinematic lighting, depth of field, {{camera}}";
        let scene = "2girls, doorway, night";
        let characters = "silver hair, red eyes";
        let (nai, negative) = compose_style_prompts(
            ImageFamily::NovelAi,
            scene,
            template,
            "lowres, bad anatomy",
            "hat",
            characters,
        );
        assert!(nai.starts_with("masterpiece"));
        assert!(nai.contains("2girls, doorway, night"));
        assert!(!nai.contains("silver hair"));
        assert!(!nai.contains("{{"));
        assert_eq!(negative, "lowres, bad anatomy, hat");

        let (sd, _) = compose_style_prompts(
            ImageFamily::SdTags,
            scene,
            template,
            "lowres, bad anatomy",
            "",
            characters,
        );
        assert!(sd.contains("silver hair, red eyes"));

        let (natural, nat_neg) = compose_style_prompts(
            ImageFamily::NaturalLanguage,
            "Two girls stand in a doorway at night.",
            template,
            "",
            "",
            "white hair",
        );
        assert!(natural.starts_with("Two girls"));
        assert!(!natural.contains("masterpiece"));
        assert!(natural.contains("white hair"));
        assert_eq!(nat_neg, "");
    }

    #[test]
    fn apply_style_template_appends_scene_when_no_placeholders() {
        let prompt = apply_style_template("masterpiece, best quality", "1girl, rain", "");
        assert_eq!(prompt, "masterpiece, best quality, 1girl, rain");
    }

    #[test]
    fn strip_tag_weights_removes_markers_and_collapses_commas() {
        assert_eq!(
            strip_tag_weights("(masterpiece:1.2), best quality, [1girl], solo"),
            "masterpiece best quality 1girl solo"
        );
        assert_eq!(strip_tag_weights("  a , b ,  c  "), "a b c");
    }

    #[test]
    fn parse_shots_extracts_title_scene_and_characters() {
        let text = "【雨中站台】\nimage###\nScene Composition: 雨后的车站，路灯倒映在积水里;\nCharacter 1 Prompt: 林澈, black hair;\nCharacter 1 UC: bad hands;\n###";
        let shots = parse_shots(text);
        assert_eq!(shots.len(), 1);
        let shot = &shots[0];
        assert_eq!(shot.title, "雨中站台");
        assert!(shot.scene.contains("雨后的车站"));
        assert_eq!(shot.characters, vec!["林澈, black hair"]);
        let flattened = shot_text(shot);
        assert!(flattened.contains("镜头标题：雨中站台"));
        assert!(flattened.contains("雨后的车站"));
    }

    #[test]
    fn parse_shots_skips_unclosed_and_sceneless_blocks() {
        let open = "image###\nScene Composition: 还没写完";
        assert!(parse_shots(open).is_empty());
        let no_scene = "image###\nCharacter 1 Prompt: 路人;\n###";
        assert!(parse_shots(no_scene).is_empty());
    }

    #[test]
    fn compose_prompt_orders_sections_and_keeps_user_style() {
        let shot = "镜头标题：特写\n林澈的侧脸";
        let worldbook = "【城市设定】雨夜，旧城区";
        let director = "导演规则：每轮必出图，image### 三件套。";
        let prompt = compose_image_prompt(
            "雨后车站",
            "林澈",
            "水彩",
            Some(shot),
            Some(worldbook),
            Some(director),
        );
        // 顺序：分镜 → 世界观 → 场景 → 角色 → 导演规则 → 风格。
        let shot_pos = prompt.find("【分镜】").unwrap();
        let book_pos = prompt.find("【世界观】").unwrap();
        let scene_pos = prompt.find("雨后车站").unwrap();
        let card_pos = prompt.find("角色：林澈").unwrap();
        let director_pos = prompt.find("【插图导演规则】").unwrap();
        let style_pos = prompt.find("风格：水彩").unwrap();
        assert!(shot_pos < book_pos && book_pos < scene_pos && scene_pos < card_pos);
        assert!(card_pos < director_pos && director_pos < style_pos);
        assert!(prompt.contains(worldbook));
        assert!(prompt.contains(director));
    }

    #[test]
    fn compose_prompt_omits_empty_worldbook_section() {
        let prompt = compose_image_prompt("雨后车站", "林澈", "水彩", None, Some(""), None);
        assert!(!prompt.contains("【世界观】"));
        assert!(prompt.contains("雨后车站"));
        assert!(prompt.contains("风格：水彩"));
    }

    #[test]
    fn compose_prompt_falls_back_to_scene_when_shot_and_worldbook_empty() {
        let prompt = compose_image_prompt("雨后车站", "林澈", "水彩", None, None, None);
        assert_eq!(prompt, "雨后车站\n角色：林澈\n风格：水彩");
        assert!(!prompt.contains("【分镜】"));
        assert!(!prompt.contains("【世界观】"));
        assert!(!prompt.contains("导演规则"));
    }

    #[test]
    fn compose_prompt_omits_director_when_disabled() {
        let prompt = compose_image_prompt("雨后车站", "林澈", "水彩", None, None, None);
        assert!(prompt.contains("雨后车站"));
        assert!(prompt.contains("角色：林澈"));
        assert!(prompt.contains("风格：水彩"));
        assert!(!prompt.contains("插图导演规则"));
    }

    #[test]
    fn decodes_zip_and_plain_png() {
        let png = vec![0x89, b'P', b'N', b'G', 1, 2, 3];
        assert_eq!(decode_nai_image(&png, "image/png").unwrap(), png);

        let mut buffer = Vec::new();
        {
            let mut writer = zip::ZipWriter::new(Cursor::new(&mut buffer));
            writer
                .start_file("image.png", zip::write::SimpleFileOptions::default())
                .unwrap();
            writer.write_all(&png).unwrap();
            writer.finish().unwrap();
        }
        assert_eq!(decode_nai_image(&buffer, "application/zip").unwrap(), png);
    }

    #[test]
    fn nai_body_with_options_honors_sampling_and_v4_char_captions() {
        let options = ImageOptions {
            negative: "blurry".into(),
            steps: 32,
            cfg: 5.5,
            sampler: "euler_ancestral".into(),
            characters: vec![
                "girl, silver hair, smiling".into(),
                "boy, dark coat, holding lantern".into(),
            ],
            ..Default::default()
        };
        let body = nai_body_with_options(
            &config("https://image.novelai.net", "nai-diffusion-4-5-full"),
            "1girl, 1boy, night street",
            832,
            1216,
            99,
            &options,
        );
        let params = &body["parameters"];
        assert_eq!(params["steps"], 32);
        assert_eq!(params["scale"], 5.5);
        assert_eq!(params["sampler"], "k_euler_ancestral");
        let pos_chars = params["v4_prompt"]["caption"]["char_captions"]
            .as_array()
            .unwrap();
        assert_eq!(pos_chars.len(), 2);
        assert_eq!(pos_chars[0]["char_caption"], "girl, silver hair, smiling");
        assert_eq!(
            pos_chars[1]["char_caption"],
            "boy, dark coat, holding lantern"
        );
        let neg_chars = params["v4_negative_prompt"]["caption"]["char_captions"]
            .as_array()
            .unwrap();
        assert_eq!(neg_chars.len(), 2);
        assert_eq!(neg_chars[0]["char_caption"], "");
    }

    #[tokio::test]
    async fn nai_mirror_falls_back_when_first_candidate_returns_404() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let png = vec![0x89, b'P', b'N', b'G', 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4];
        let png_reply = png.clone();
        let server = tokio::spawn(async move {
            let mut seen_paths = Vec::new();
            for _ in 0..2 {
                let (mut socket, _) = listener.accept().await.unwrap();
                let mut buf = vec![0u8; 4096];
                let n = socket.read(&mut buf).await.unwrap();
                let req = String::from_utf8_lossy(&buf[..n]);
                let path = req
                    .lines()
                    .next()
                    .and_then(|line| line.split_whitespace().nth(1))
                    .unwrap_or("")
                    .to_owned();
                seen_paths.push(path.clone());
                if path == "/ai/generate-image" {
                    let resp =
                        "HTTP/1.1 404 Not Found\r\nContent-Length: 9\r\nConnection: close\r\n\r\nnot found";
                    socket.write_all(resp.as_bytes()).await.unwrap();
                } else {
                    let header = format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                        png_reply.len()
                    );
                    socket.write_all(header.as_bytes()).await.unwrap();
                    socket.write_all(&png_reply).await.unwrap();
                }
            }
            seen_paths
        });

        let cfg = ImageConfig {
            endpoint: format!("http://{addr}"),
            model: "nai-diffusion-4-5-full".into(),
            api_key: "test-key".into(),
        };
        let bytes = generate_ex(
            &cfg,
            "1girl",
            "512x512",
            &ImageOptions {
                api: "novelai".into(),
                ..Default::default()
            },
        )
        .await
        .unwrap();
        assert_eq!(bytes, png);
        let paths = server.await.unwrap();
        assert_eq!(paths, vec!["/ai/generate-image", "/"]);
    }

    #[test]
    fn illustrator_appearances_seed_budget_anchor_and_image_blocks() {
        // 1. budget_left
        let day_ms = 20_000 * MS_PER_DAY;
        let created = vec![day_ms + 1000, day_ms + 2000, day_ms - MS_PER_DAY];
        assert_eq!(budget_left(&created, 5, day_ms + 5000, 0), 3);
        assert_eq!(budget_left(&created, 2, day_ms + 5000, 0), 0);
        assert_eq!(budget_left(&created, 0, day_ms + 5000, 0), MAX_PER_FLOOR);

        // 2. deterministic character_seed independent of input order
        assert_eq!(
            character_seed(&["艾拉", "林澈"]),
            character_seed(&["林澈", " 艾拉 "])
        );
        assert!(character_seed(&["   "]).is_none());

        // 3. paragraphs & anchor
        let paras = paragraphs("第一段。\n\n  第二段雨夜长长的结尾在这里出现  ");
        assert_eq!(paras.len(), 2);
        let anc = anchor_of(&paras[1]);
        assert!(anc.ends_with("在这里出现"));
        assert!(anc.chars().count() <= ANCHOR_CHARS);

        // 4. parse_figure_line & apply_appearances
        let fig1 = parse_figure_line("艾拉|silver hair, blue eyes|lowres|0.3,0.6").unwrap();
        let fig2 = parse_figure_line("林澈|black hair, trench coat||0.7,0.5").unwrap();
        let mut library = BTreeMap::new();
        library.insert("艾拉".into(), "white hair, red eyes".into());
        let (resolved, learned) = apply_appearances(&[fig1, fig2], &library);
        assert_eq!(resolved[0].prompt, "white hair, red eyes");
        assert_eq!(resolved[1].prompt, "black hair, trench coat");
        assert_eq!(learned.len(), 1);
        assert_eq!(
            learned.get("林澈").map(String::as_str),
            Some("black hair, trench coat")
        );

        // 5. parse_image_blocks + NAI char_captions use_coords
        let blocks = parse_image_blocks(
            "<imgthink>思考</imgthink>\n【巷口相遇】\nimage###\nScene Composition: 1girl, 1boy, rainy alley;\nScene UC: blurry;\nCharacter 1 Prompt: 1girl, white hair|centers:0.3,0.5;\nCharacter 1 UC: hat;\n###",
        );
        assert_eq!(blocks.len(), 1);
        assert_eq!(blocks[0].title, "巷口相遇");
        assert_eq!(blocks[0].scene_uc, "blurry");
        assert_eq!(blocks[0].characters[0].prompt, "girl, white hair");
        assert_eq!(blocks[0].characters[0].uc, "hat");
        assert_eq!(blocks[0].characters[0].x, Some(0.3));
        assert_eq!(blocks[0].characters[0].y, Some(0.5));

        let body = nai_body_with_options(
            &config("https://image.novelai.net", "nai-diffusion-4-5-full"),
            &blocks[0].scene,
            832,
            1216,
            123,
            &ImageOptions {
                seed: Some(123),
                char_captions: blocks[0].characters.clone(),
                ..Default::default()
            },
        );
        assert_eq!(body["parameters"]["use_coords"], true);
        assert_eq!(body["parameters"]["v4_prompt"]["use_coords"], true);
        assert_eq!(
            body["parameters"]["v4_prompt"]["caption"]["char_captions"][0]["centers"][0]["x"],
            0.3
        );
        assert_eq!(
            body["parameters"]["v4_negative_prompt"]["caption"]["char_captions"][0]["char_caption"],
            "hat"
        );
    }

    #[test]
    fn compose_style_prompts_supports_front_and_back_positive_across_families() {
        let (nat_pos, nat_neg) = compose_style_prompts(
            ImageFamily::NaturalLanguage,
            "rainy alley at night",
            "cinematic watercolor, {{scene}}, soft lantern glow",
            "blurry",
            "watermark",
            "girl in coat",
        );
        assert_eq!(
            nat_pos,
            "cinematic watercolor, rainy alley at night girl in coat, soft lantern glow"
        );
        assert_eq!(nat_neg, "blurry, watermark");

        let (nai_pos, _) = compose_style_prompts(
            ImageFamily::NovelAi,
            "1girl, rainy alley",
            "masterpiece, {{scene}}, dramatic lighting",
            "",
            "",
            "",
        );
        assert_eq!(
            nai_pos,
            "masterpiece, 1girl, rainy alley, dramatic lighting"
        );
    }
}
