use std::io::{Cursor, Read};

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use regex::Regex;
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

/// 判定纯函数：按显式 vendor、模型名、端点域名归类家族；判不出时退回自然语言系。
pub fn family_of(endpoint: &str, model: &str, vendor: &str) -> ImageFamily {
    let endpoint = endpoint.trim().to_ascii_lowercase();
    let model = model.trim().to_ascii_lowercase();
    let vendor = vendor.trim().to_ascii_lowercase();

    if vendor == "novelai"
        || model.starts_with("nai")
        || endpoint.contains("novelai.net")
        || endpoint.contains("generate-image")
    {
        return ImageFamily::NovelAi;
    }
    if matches!(
        vendor.as_str(),
        "sd" | "sd-webui" | "sdwebui" | "webui" | "comfy" | "comfyui"
    ) || endpoint.contains("comfy")
        || endpoint.contains(":7860")
        || endpoint.contains(":8188")
        || model.contains("sd_xl")
        || model.contains("sdxl")
        || model.contains("stable-diffusion")
        || model.ends_with(".safetensors")
    {
        return ImageFamily::SdTags;
    }
    ImageFamily::NaturalLanguage
}

/// 标签系后端附带的采样参数；自然语言系不用这些键。
#[derive(Debug, Clone)]
pub struct ImageOptions {
    pub negative: String,
    pub steps: u32,
    pub cfg: f64,
    pub sampler: String,
    pub vendor: String,
}

impl Default for ImageOptions {
    fn default() -> Self {
        Self {
            negative: String::new(),
            steps: 28,
            cfg: 7.0,
            sampler: "euler_ancestral".to_owned(),
            vendor: String::new(),
        }
    }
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
    match family_of(&config.endpoint, &config.model, &options.vendor) {
        ImageFamily::NovelAi => generate_nai(config, prompt, size, &options.negative).await,
        ImageFamily::SdTags => generate_sd(config, prompt, size, options).await,
        ImageFamily::NaturalLanguage => generate_natural(config, prompt, size).await,
    }
}

/// 识别生图服务厂商：NovelAI（官方域名 / 镜像 / nai 系模型名 / 显式 vendor）返回 `"novelai"`，
/// 其余按 OpenAI 兼容类处理。纯函数，不读配置。
pub fn image_provider(endpoint: &str, model: &str, vendor: &str) -> &'static str {
    match family_of(endpoint, model, vendor) {
        ImageFamily::NovelAi => "novelai",
        _ => "openai",
    }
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

/// 自然语言系请求体：句子描述 + 尺寸；不带 negative_prompt/steps/cfg/sampler 等标签系键。
fn natural_body(model: &str, prompt: &str, size: &str) -> Value {
    json!({
        "model": model,
        "prompt": strip_tag_weights(prompt),
        "n": 1,
        "size": size,
        "response_format": "b64_json"
    })
}

/// 自然语言系降级：剥掉标签权重语法 `(word:1.2)` / `(word)` / `[word]`，逗号转空格，压掉多余空白。
pub fn strip_tag_weights(input: &str) -> String {
    let weight = Regex::new(r"\(([^()]*?):\s*[0-9.]+\)").unwrap();
    let mut text = weight.replace_all(input, "$1").into_owned();
    let brackets = Regex::new(r"[()\[\]]").unwrap();
    text = brackets.replace_all(&text, "").into_owned();
    text = text.replace(',', " ");
    let spaces = Regex::new(r"\s+").unwrap();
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
    let seed = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|value| value.as_secs() as i64)
        .unwrap_or(0)
        % 4_294_967_296;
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
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(180))
        .build()?;
    let response = client
        .post(normalize_sd_endpoint(&config.endpoint))
        .bearer_auth(&config.api_key)
        .json(&body)
        .send()
        .await?;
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
async fn generate_natural(config: &ImageConfig, prompt: &str, size: &str) -> Result<Vec<u8>> {
    let endpoint = normalize_endpoint(&config.endpoint);
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(180))
        .build()?;
    let body = natural_body(&config.model, prompt, size);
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
    if let Some(data) = value
        .get("data")
        .and_then(Value::as_array)
        .and_then(|items| items.first())
    {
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

fn parse_size(size: &str) -> (u64, u64) {
    let parts: Vec<_> = size.split(['x', 'X']).collect();
    let width = parts
        .first()
        .and_then(|value| value.trim().parse::<u64>().ok())
        .unwrap_or(1024);
    let height = parts
        .get(1)
        .and_then(|value| value.trim().parse::<u64>().ok())
        .unwrap_or(1024);
    (width / 64 * 64, height / 64 * 64)
}

/// NovelAI 的官方/镜像出图：请求体按 Kotlin `ImageFormats.novelAiBody` 的
/// V4/V5 形状生成，回复可能是 JSON base64、PNG 或 zip 包里的 PNG。
async fn generate_nai(config: &ImageConfig, prompt: &str, size: &str, negative: &str) -> Result<Vec<u8>> {
    if config.api_key.trim().is_empty() {
        return Err(CoreError::Invalid("先填写 NovelAI API Key".into()));
    }
    let (width, height) = parse_size(size);
    let seed = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|value| value.as_secs() as i64)
        .unwrap_or(0)
        % 4_294_967_296;
    let body = nai_body(config, prompt, width, height, seed, negative);
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(180))
        .build()?;
    let urls = nai_candidate_urls(&config.endpoint);
    let mut last_error: Option<CoreError> = None;
    let mut response = None;
    for url in urls {
        match client
            .post(&url)
            .bearer_auth(config.api_key.trim())
            .json(&body)
            .send()
            .await
        {
            Ok(value) => {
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

fn nai_body(config: &ImageConfig, prompt: &str, width: u64, height: u64, seed: i64, negative: &str) -> Value {
    let model = config.model.trim();
    let v5 = model.contains("diffusion-5");
    let v4 = model.contains("diffusion-4") || v5;
    let negative = if negative.trim().is_empty() {
        DEFAULT_NAI_NEGATIVE
    } else {
        negative.trim()
    };
    let prompt = if v4 {
        format!("{prompt}, very aesthetic, masterpiece, no text")
    } else {
        prompt.to_owned()
    };
    let mut parameters = json!({
        "width": width,
        "height": height,
        "scale": 5.0,
        "sampler": "k_euler_ancestral",
        "steps": 28,
        "n_samples": 1,
        "ucPreset": 3,
        "qualityToggle": true,
        "seed": seed,
        "negative_prompt": negative,
        "cfg_rescale": 0.0,
        "legacy": false,
        "use_coords": false,
    });
    if v5 {
        parameters["noise_schedule"] = json!("karras");
        parameters["params_version"] = json!(4);
    } else if v4 {
        parameters["params_version"] = json!(3);
    }
    if v4 {
        parameters["v4_prompt"] = json!({
            "caption": { "base_caption": prompt, "char_captions": [] },
            "use_coords": false,
            "use_order": true
        });
        parameters["v4_negative_prompt"] = json!({
            "caption": { "base_caption": negative, "char_captions": [] },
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

/// 解析正文里写好的 `image### … ###` 出图块（对齐 Kotlin `ImageBlocks.parse`），按出现顺序返回。
/// 没收尾的块、缺 Scene Composition 的块不算一张分镜。
pub fn parse_shots(text: &str) -> Vec<Shot> {
    let think = Regex::new(r"(?is)<imgthink>[\s\S]*?(?:</imgthink>|$)").unwrap();
    let source = think.replace_all(text, "");
    let block =
        Regex::new(r"(?is)(?:【([^】\n]{1,40})】[ \t]*\n\s*)?image###([\s\S]*?)(?:###|$)").unwrap();
    let field = Regex::new(
        r"(?i)^\s*(Scene Composition|Scene UC|Character\s*(\d+)\s*(Prompt|UC))\s*[:：]\s*(.*)$",
    )
    .unwrap();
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
    let placeholder = Regex::new(r"\{\{\w+\}\}").expect("valid placeholder regex");
    if !placeholder.is_match(template) {
        return normalize_tag_list(&format!("{template}, {scene}"));
    }
    let has_scene_slot = template.contains("{{scene}}");
    let mut positive = template.replace("{{characters}}", characters);
    positive = positive.replace("{{scene}}", scene);
    let action = if has_scene_slot { "" } else { scene };
    positive = positive.replace("{{action}}", action);
    let setting = Regex::new(r"\{\{(setting|lighting|camera)\}\}").expect("valid slot regex");
    let positive = setting.replace_all(&positive, "");
    normalize_tag_list(&positive)
}

fn normalize_tag_list(input: &str) -> String {
    let comma = Regex::new(r"\s*,\s*").expect("valid comma regex");
    let multi = Regex::new(r"(, ){2,}").expect("valid multi-comma regex");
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
            parts.join(" ")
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
            "openai"
        );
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
}
