use std::fs;
use std::path::PathBuf;

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use tauri::State;

use gorp_core::imagegen::{self, ImageConfig};

use crate::AppState;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Illustration {
    pub id: String,
    #[serde(default)]
    pub prompt: String,
    #[serde(default)]
    pub negative: String,
    #[serde(default)]
    pub model: String,
    #[serde(default)]
    pub floor: Option<i32>,
    #[serde(default)]
    pub slot: i32,
    #[serde(default)]
    pub created_at: i64,
    #[serde(default)]
    pub seed: Option<i64>,
    #[serde(default)]
    pub characters: Vec<Value>,
    #[serde(default)]
    pub block: Option<i32>,
    #[serde(default)]
    pub anchor: Option<String>,
    #[serde(default)]
    pub message_id: Option<i64>,
    #[serde(default)]
    pub slot_id: String,
    #[serde(default = "default_selected")]
    pub selected: bool,
}

fn default_selected() -> bool {
    true
}

fn safe(value: &str) -> bool {
    !value.is_empty()
        && value.chars().all(|character| {
            character.is_ascii_alphanumeric() || character == '-' || character == '_'
        })
}

fn directory(root: &std::path::Path, chat_id: &str) -> Result<PathBuf, String> {
    if !safe(chat_id) {
        return Err("对话 id 无效".into());
    }
    let path = root.join("illustrations").join(chat_id);
    fs::create_dir_all(&path).map_err(|error| format!("插图目录不可写：{error}"))?;
    Ok(path)
}

fn index_path(root: &std::path::Path, chat_id: &str) -> Result<PathBuf, String> {
    Ok(directory(root, chat_id)?.join("index.json"))
}

fn read_index(root: &std::path::Path, chat_id: &str) -> Result<Vec<Illustration>, String> {
    let path = index_path(root, chat_id)?;
    if !path.is_file() {
        return Ok(Vec::new());
    }
    let raw = fs::read_to_string(&path).map_err(|error| format!("插图索引读取失败：{error}"))?;
    let mut records: Vec<Illustration> =
        serde_json::from_str(&raw).map_err(|error| format!("插图索引格式错误：{error}"))?;
    for record in &mut records {
        if record.slot_id.is_empty() {
            record.slot_id = record.id.clone();
        }
    }
    records.sort_by_key(|record| record.created_at);
    Ok(records)
}

fn write_index(
    root: &std::path::Path,
    chat_id: &str,
    records: &[Illustration],
) -> Result<(), String> {
    let path = index_path(root, chat_id)?;
    fs::write(
        path,
        serde_json::to_vec_pretty(records).map_err(|error| error.to_string())?,
    )
    .map_err(|error| format!("插图索引写入失败：{error}"))
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct GalleryGroup {
    pub chat_id: String,
    pub chat_title: String,
    pub card_name: String,
    pub illustrations: Vec<Illustration>,
}

/// 从登记的生图服务 JSON 里取标签系附带参数（负向 / 步数 / CFG / 采样器）；
/// 取不到就用 [`imagegen::ImageOptions`] 默认值。厂商随配置一起带入家族判定。
fn image_options(
    store: &gorp_core::Store,
    media: &crate::media::MediaConfig,
) -> imagegen::ImageOptions {
    let mut options = imagegen::ImageOptions {
        vendor: media.vendor.clone(),
        api: media.api.clone(),
        style: media.style.clone(),
        workflow: media.workflow.clone(),
        steps: media.steps,
        cfg: media.cfg,
        sampler: media.sampler.clone(),
        ..Default::default()
    };
    let Some(text) = store.setting("image_services").ok().flatten() else {
        return options;
    };
    let Ok(list) = serde_json::from_str::<Vec<Value>>(&text) else {
        return options;
    };
    let Some(service) = list.iter().find(|item| {
        item.get("endpoint").and_then(Value::as_str) == Some(media.endpoint.as_str())
            && item.get("model").and_then(Value::as_str) == Some(media.model.as_str())
    }) else {
        return options;
    };
    let text_of = |key: &str| {
        service
            .get(key)
            .and_then(Value::as_str)
            .unwrap_or_default()
            .trim()
            .to_owned()
    };
    options.negative = text_of("negative");
    options
}

fn setting_text(store: &gorp_core::Store, key: &str) -> String {
    store
        .setting(key)
        .ok()
        .flatten()
        .unwrap_or_default()
        .trim()
        .to_owned()
}

/// 插图面板当前正/负向提示词：优先用设置里正在编辑的值（重启后仍在），
/// 否则回退到已套用的命名风格，再回退到生图服务上的 style / negative。
fn resolve_style_prompts(
    store: &gorp_core::Store,
    media: &crate::media::MediaConfig,
    service_negative: &str,
) -> (String, String) {
    let mut positive = setting_text(store, "illustration_prompt");
    let mut negative = setting_text(store, "illustration_negative");
    if positive.is_empty() || negative.is_empty() {
        if let Ok(docs) = store.doc_list(crate::features::STYLE_KIND) {
            let wanted = setting_text(store, "active_style");
            if !wanted.is_empty() {
                if let Some(doc) = docs.iter().find(|item| item.name == wanted || item.id == wanted)
                {
                    if let Ok(Some(raw)) = store.doc_get(crate::features::STYLE_KIND, &doc.id) {
                        if let Ok(value) = serde_json::from_str(&raw) {
                            let preset = gorp_core::preset::parse_image_preset(&doc.name, &value);
                            if positive.is_empty() {
                                positive = preset.positive;
                            }
                            if negative.is_empty() {
                                negative = preset.negative;
                            }
                        }
                    }
                }
            }
        }
    }
    if positive.is_empty() {
        positive = media.style.clone();
    }
    if negative.is_empty() {
        negative = service_negative.to_owned();
    }
    (positive, negative)
}

#[tauri::command]
pub fn list_illustrations(
    chat_id: String,
    state: State<'_, AppState>,
) -> Result<Vec<Illustration>, String> {
    let mut records = read_index(state.store.root(), &chat_id)?;
    records.sort_by_key(|record| (record.floor.unwrap_or(-1), record.slot, record.created_at));
    Ok(records)
}

/// 汇总所有对话的插图，按 chatId 分组，带对话标题与卡名。
#[tauri::command]
pub fn list_all_illustrations(state: State<'_, AppState>) -> Result<Vec<GalleryGroup>, String> {
    let chats = state
        .store
        .recent_chats()
        .map_err(|error| error.to_string())?;
    let mut groups = Vec::new();
    for chat in chats {
        let mut records = read_index(state.store.root(), &chat.id).unwrap_or_default();
        if records.is_empty() {
            continue;
        }
        records.sort_by_key(|record| (record.floor.unwrap_or(-1), record.slot, record.created_at));
        let card_name = state
            .store
            .read_card(&chat.card_id)
            .map(|card| card.name)
            .unwrap_or_default();
        groups.push(GalleryGroup {
            chat_id: chat.id,
            chat_title: chat.title,
            card_name,
            illustrations: records,
        });
    }
    Ok(groups)
}

#[tauri::command]
pub fn illustration_data(
    chat_id: String,
    id: String,
    state: State<'_, AppState>,
) -> Result<String, String> {
    if !safe(&id) {
        return Err("插图 id 无效".into());
    }
    let path = directory(state.store.root(), &chat_id)?.join(format!("{id}.png"));
    let bytes = fs::read(&path).map_err(|error| format!("插图读取失败：{error}"))?;
    Ok(format!("data:image/png;base64,{}", BASE64.encode(bytes)))
}

#[tauri::command]
pub fn delete_illustration(
    chat_id: String,
    id: String,
    state: State<'_, AppState>,
) -> Result<(), String> {
    if !safe(&id) {
        return Err("插图 id 无效".into());
    }
    let root = state.store.root();
    let records = read_index(root, &chat_id)?;
    let Some(target) = records.iter().find(|record| record.id == id).cloned() else {
        return Ok(());
    };
    let remaining = records
        .into_iter()
        .filter(|record| record.id != id)
        .collect::<Vec<_>>();
    let siblings = remaining
        .iter()
        .filter(|record| record.slot_id == target.slot_id)
        .cloned()
        .collect::<Vec<_>>();
    let next = if target.selected && siblings.iter().all(|record| !record.selected) {
        if let Some(keeper_id) = siblings
            .iter()
            .max_by_key(|record| record.created_at)
            .map(|record| record.id.clone())
        {
            remaining
                .into_iter()
                .map(|mut record| {
                    if record.id == keeper_id {
                        record.selected = true;
                    }
                    record
                })
                .collect::<Vec<_>>()
        } else {
            remaining
        }
    } else {
        remaining
    };
    let _ = fs::remove_file(directory(root, &chat_id)?.join(format!("{id}.png")));
    write_index(root, &chat_id, &next)
}

#[tauri::command]
pub fn select_illustration(
    chat_id: String,
    id: String,
    state: State<'_, AppState>,
) -> Result<Illustration, String> {
    if !safe(&id) {
        return Err("插图 id 无效".into());
    }
    let root = state.store.root();
    let mut records = read_index(root, &chat_id)?;
    let target = records
        .iter()
        .find(|record| record.id == id)
        .cloned()
        .ok_or_else(|| "插图不存在".to_owned())?;
    for record in &mut records {
        if record.slot_id == target.slot_id && record.message_id == target.message_id {
            record.selected = record.id == id;
        }
    }
    write_index(root, &chat_id, &records)?;
    Ok(target)
}

#[tauri::command]
pub async fn generate_illustration(
    chat_id: String,
    message_id: i64,
    prompt: Option<String>,
    state: State<'_, AppState>,
) -> Result<Illustration, String> {
    illustrate_message(&state, &chat_id, message_id, prompt.as_deref()).await
}

/// 插图请求发送前的纯组装结果：把面向生图 API 的 `full_prompt` 与面向插图阶段
/// 决策/提示词组织的 `stage_pack`（插图阶段 Skill + `z-illustration` 分镜世界书）解耦。
#[derive(Debug, Clone)]
pub(crate) struct PreparedIllustration {
    pub full_prompt: String,
    pub options: imagegen::ImageOptions,
    pub composed_negative: String,
    #[allow(dead_code)]
    pub stage_pack: Option<String>,
    #[allow(dead_code)]
    pub family: imagegen::ImageFamily,
}

pub(crate) fn prepare_illustration(
    store: &gorp_core::Store,
    card: &gorp_core::CharacterCard,
    history: &[gorp_core::Message],
    message: &gorp_core::Message,
    prompt: Option<&str>,
    media: &crate::media::MediaConfig,
    api: imagegen::ImageApi,
) -> PreparedIllustration {
    // 场景正文：手动给的提示词优先；否则取本楼可见正文（去掉 imgthink / image### 等协议块）。
    let scene = prompt
        .filter(|value| !value.trim().is_empty())
        .map(str::to_owned)
        .unwrap_or_else(|| {
            gorp_core::novel::story_text(&message.content)
                .chars()
                .take(1200)
                .collect()
        });
    // 分镜：本楼正文里写好的出图块（标题 + 场景构图 + 角色提示词）；没有块就不出分镜段。
    let parsed_shots = gorp_core::imagegen::parse_shots(&message.content);
    let shot = parsed_shots.first().map(gorp_core::imagegen::shot_text);
    // 世界观：按最近对话激活的角色卡世界书条目；空就不出世界观段。
    let recent: Vec<String> = history
        .iter()
        .rev()
        .map(|item| item.content.clone())
        .collect();
    let worldbook = gorp_core::prompt::worldbook_for_image(card.book.as_ref(), &recent);

    let family = api.family();
    // 插图阶段读取已启用的插图 Skill（按后端家族过滤 NAI 条目）以及 z-illustration 分镜世界书；
    // 导演词只进 stage_pack，不直接拼入发给生图 API 的 full_prompt。
    let skills = crate::extras::skills_from_settings(store);
    let director = crate::plugin::illustration_stage_director(store);
    let stage_pack =
        gorp_core::writing::image_stage_pack(&skills, family.as_str(), director.as_deref());

    let mut options = image_options(store, media);
    let (style_positive, style_negative) = resolve_style_prompts(store, media, &options.negative);
    let characters = parsed_shots
        .first()
        .map(|item| item.characters.join(", "))
        .unwrap_or_default();
    let (composed_scene, composed_negative) = gorp_core::imagegen::compose_style_prompts(
        family,
        &scene,
        &style_positive,
        &style_negative,
        "",
        &characters,
    );
    options.negative = composed_negative.clone();
    let full_prompt = gorp_core::imagegen::compose_image_prompt(
        &composed_scene,
        &card.name,
        "",
        shot.as_deref(),
        Some(worldbook.as_str()),
        None,
    );

    PreparedIllustration {
        full_prompt,
        options,
        composed_negative,
        stage_pack,
        family,
    }
}

/// 自动配图 / 手动配图共用的内部生成函数，不重复实现生成逻辑。
pub(crate) async fn illustrate_message(
    state: &AppState,
    chat_id: &str,
    message_id: i64,
    prompt: Option<&str>,
) -> Result<Illustration, String> {
    let chat = state
        .store
        .get_chat(chat_id)
        .map_err(|error| error.to_string())?
        .ok_or_else(|| "对话不存在".to_owned())?;
    let card = state
        .store
        .read_card(&chat.card_id)
        .map_err(|error| error.to_string())?;
    let history = state
        .store
        .all_messages(chat_id)
        .map_err(|error| error.to_string())?;
    let message = history
        .iter()
        .find(|message| message.id == message_id)
        .ok_or_else(|| "这一楼不存在".to_owned())?;

    let media = crate::media::image_config(&state.store)?;
    let api = gorp_core::imagegen::ImageApi::from_name(&media.api).unwrap_or_else(|| {
        gorp_core::imagegen::image_api_of(&media.endpoint, &media.model, &media.vendor)
    });
    if api.needs_key() && media.api_key.trim().is_empty() {
        return Err("这个生图服务还没有保存 API Key，请到「设置 → 模型」的服务卡片里填写".into());
    }
    let prepared = prepare_illustration(
        &state.store,
        &card,
        &history,
        message,
        prompt,
        &media,
        api,
    );
    let endpoint = media.endpoint;
    let model = media.model;
    let size = if !media.size.is_empty() {
        media.size.clone()
    } else {
        let chosen = setting_text(&state.store, "illustration_size");
        if chosen.is_empty() {
            "1024x1024".to_owned()
        } else {
            chosen
        }
    };
    let api_key = media.api_key;
    let bytes = imagegen::generate_ex(
        &ImageConfig {
            endpoint,
            model: model.clone(),
            api_key,
        },
        &prepared.full_prompt,
        &size,
        &prepared.options,
    )
    .await
    .map_err(|error| error.to_string())?;

    let root = state.store.root();
    let records = read_index(root, chat_id)?;
    let slot_id = records
        .iter()
        .find(|record| record.message_id == Some(message_id))
        .map(|record| record.slot_id.clone())
        .filter(|value| !value.is_empty())
        .unwrap_or_else(|| uuid::Uuid::new_v4().to_string());
    let updated = records
        .into_iter()
        .map(|mut record| {
            if record.message_id == Some(message_id) {
                record.selected = false;
            }
            record
        })
        .collect::<Vec<_>>();
    let id = uuid::Uuid::new_v4().to_string();
    let record = Illustration {
        id: id.clone(),
        prompt: prepared.full_prompt.clone(),
        negative: prepared.composed_negative,
        model,
        floor: Some(message.seq),
        slot: 0,
        created_at: chrono::Utc::now().timestamp_millis(),
        seed: None,
        characters: Vec::new(),
        block: None,
        anchor: None,
        message_id: Some(message_id),
        slot_id,
        selected: true,
    };
    let path = directory(root, chat_id)?.join(format!("{id}.png"));
    fs::write(path, bytes).map_err(|error| format!("插图写入失败：{error}"))?;
    let mut all = updated;
    all.push(record.clone());
    write_index(root, chat_id, &all)?;
    Ok(record)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn temp_store(tag: &str) -> gorp_core::Store {
        let dir = std::env::temp_dir().join(format!("gorp-illust-{tag}-{}", uuid::Uuid::new_v4()));
        gorp_core::Store::open(dir).expect("临时 Store 打开失败")
    }

    #[test]
    fn prepare_illustration_builds_stage_pack_without_leaking_director_to_image_api() {
        let store = temp_store("pack");
        crate::plugin::seed_builtin_plugin(&store).expect("播种失败");
        store
            .set_setting(
                "writing_skills_enabled",
                Some(
                    &serde_json::to_string(&vec![
                        "文风·克制",
                        "挑镜头",
                        "NAI V5 提示词",
                    ])
                    .unwrap(),
                ),
            )
            .unwrap();

        let summary = store
            .import_card(json!({
                "spec": "chara_card_v2",
                "data": {
                    "name": "林澈",
                    "first_mes": "开场",
                    "character_book": {
                        "entries": [
                            {
                                "id": 1,
                                "keys": ["车站"],
                                "content": "旧城区雨夜车站，霓虹微光。",
                                "enabled": true,
                                "constant": false
                            }
                        ]
                    }
                }
            }))
            .unwrap();
        let card = store.read_card(&summary.id).unwrap();
        let chat = store.create_chat(&summary.id, None).unwrap();
        let message = store
            .commit_assistant(&chat.id, "林澈撑伞走进雨后的车站。", None)
            .unwrap();
        let history = store.all_messages(&chat.id).unwrap();
        let media = crate::media::MediaConfig::default();

        // 1. 插件启用 + NovelAI：stage_pack 含 挑镜头 + NAI V5 提示词 + z插图分镜世界书；
        //    发给生图 API 的 full_prompt 仍保留卡世界观，但不含导演词。
        let nai = prepare_illustration(
            &store,
            &card,
            &history,
            &message,
            None,
            &media,
            imagegen::ImageApi::NovelAi,
        );
        let nai_pack = nai.stage_pack.as_deref().expect("NovelAI 应组装 stage_pack");
        assert!(nai_pack.contains("挑镜头"));
        assert!(nai_pack.contains("NAI V5 提示词"));
        assert!(nai_pack.contains("分镜世界书"));
        assert!(nai_pack.contains("每轮必出图"));
        assert!(!nai_pack.contains("文风·克制"));
        assert!(nai.full_prompt.contains("旧城区雨夜车站"));
        assert!(!nai.full_prompt.contains("每轮必出图"));
        assert!(!nai.full_prompt.contains("插图导演规则"));
        assert!(!nai.full_prompt.contains("image###"));

        // 2. 插件启用 + OpenAI：stage_pack 含 挑镜头 与 z插图分镜世界书，但不含 NAI V5 提示词。
        let openai = prepare_illustration(
            &store,
            &card,
            &history,
            &message,
            None,
            &media,
            imagegen::ImageApi::OpenAi,
        );
        let openai_pack = openai
            .stage_pack
            .as_deref()
            .expect("OpenAI 应组装 stage_pack");
        assert!(openai_pack.contains("挑镜头"));
        assert!(!openai_pack.contains("NAI V5 提示词"));
        assert!(openai_pack.contains("每轮必出图"));
        assert!(!openai.full_prompt.contains("每轮必出图"));
        assert!(!openai.full_prompt.contains("插图导演规则"));

        // 3. 禁用 z-illustration 插件：stage_pack 不再含分镜世界书 / 导演词。
        crate::plugin::set_plugin_enabled(&store, crate::plugin::Z_ILLUSTRATION_PLUGIN_ID, false)
            .expect("禁用失败");
        let disabled = prepare_illustration(
            &store,
            &card,
            &history,
            &message,
            None,
            &media,
            imagegen::ImageApi::NovelAi,
        );
        let disabled_pack = disabled
            .stage_pack
            .as_deref()
            .expect("仍有已启用插图 Skill");
        assert!(disabled_pack.contains("挑镜头"));
        assert!(!disabled_pack.contains("分镜世界书"));
        assert!(!disabled_pack.contains("每轮必出图"));

        // 4. 清空已启用插图 Skill 且插件禁用：stage_pack 为 None。
        store
            .set_setting("writing_skills_enabled", Some("[\"文风·克制\"]"))
            .unwrap();
        let empty_pack = prepare_illustration(
            &store,
            &card,
            &history,
            &message,
            None,
            &media,
            imagegen::ImageApi::NovelAi,
        );
        assert!(empty_pack.stage_pack.is_none());
    }
}
