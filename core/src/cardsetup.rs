//! 卡级设置（对齐 Kotlin `ui/settings/CardSetups.kt` 的 Setup 语义）。
//!
//! 存储位置：`cards/<id>/card.json` 的 `extensions.gorpSettings` 对象。
//! 这样 `export_card` 导出的裸 JSON 会把设置一起带走，Android 侧忽略未知键即可。
//!
//! 该模块只负责结构与文件读写；数据库侧入口由 `Store::card_settings` /
//! `Store::save_card_settings` 提供（见 store.rs）。

use std::fs;
use std::path::Path;

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::{CoreError, Result};

/// Kotlin `Stages`/`ChatEngine` 默认窗口轮数。
pub const DEFAULT_WINDOW: u32 = 20;
/// Kotlin `TableSchedule` 中纪要类表的默认频率（每 5 层）。
pub const DEFAULT_SUMMARY_EVERY: u32 = 5;
/// 篇幅默认区间（字符）。
pub const DEFAULT_WORDS_MIN: u32 = 300;
pub const DEFAULT_WORDS_MAX: u32 = 900;
/// 剧本每步推进默认字数（对齐 Kotlin `StoryScripts.DEFAULT_STEP`）。
pub const DEFAULT_SCRIPT_STEP: u32 = 1500;

/// 分阶段的模型选择（存 profileId，空串/缺省表示沿用全局选中模型）。
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct StageModels {
    pub plan: Option<String>,
    pub write: Option<String>,
    pub update: Option<String>,
    pub review: Option<String>,
    pub image: Option<String>,
}

impl StageModels {
    pub fn get(&self, stage: &str) -> Option<String> {
        let value = match stage {
            "plan" => self.plan.as_deref(),
            "write" => self.write.as_deref(),
            "update" => self.update.as_deref(),
            "review" => self.review.as_deref(),
            "image" => self.image.as_deref(),
            _ => None,
        };
        value.filter(|v| !v.trim().is_empty()).map(|v| v.to_owned())
    }
}

/// 分阶段的写作 Skill 覆盖（`None` 跟随全局启用的同阶段 Skill；`Some([])` 表示本阶段不用 Skill）。
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct StageSkills {
    pub plan: Option<Vec<String>>,
    pub write: Option<Vec<String>>,
    pub update: Option<Vec<String>>,
    pub review: Option<Vec<String>>,
    pub image: Option<Vec<String>>,
}

impl StageSkills {
    pub fn get(&self, stage: &str) -> Option<&[String]> {
        match stage {
            "plan" => self.plan.as_deref(),
            "write" => self.write.as_deref(),
            "update" => self.update.as_deref(),
            "review" => self.review.as_deref(),
            "image" => self.image.as_deref(),
            _ => None,
        }
    }
}

/// 一张卡的生成期设置。全部字段可选，缺省走 Kotlin 基线默认值。
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct CardSettings {
    /// 送进请求的历史窗口（最近 N 楼）。
    pub window: Option<u32>,
    /// 单楼篇幅区间（字符）。
    pub words_min: Option<u32>,
    pub words_max: Option<u32>,
    /// 人称：`first` / `third`（默认 `third`）。
    pub person: Option<String>,
    /// AI 抢话：`forbid`（默认，不抢话）/ `allow`（允许抢话）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub hijack: Option<String>,
    /// 转述输入：`forbid`（默认，不转述）/ `allow`（允许转述）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub paraphrase: Option<String>,
    /// 是否启用表格候选行动（检定建议表/选项表，默认开启）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub options: Option<bool>,
    /// 是否启用卡/预设自带的正文选项块（`<options>`，默认关闭；开启后保留卡/预设里的选项条目并在前端兜底展示）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub prose_options: Option<bool>,
    /// 是否把检定规则注入正文提示词。
    pub checks: Option<bool>,
    pub temperature: Option<f64>,
    pub max_tokens: Option<u32>,
    /// 纪要（前情提要）触发周期，单位：层。
    pub summary_every: Option<u32>,
    /// 逐表更新频率覆盖（每几层一次），键是表名；对齐 Kotlin `Setup.frequencies`（CardSetups.kt:77）。
    #[serde(default)]
    pub frequencies: std::collections::BTreeMap<String, u32>,
    /// 落楼后是否自动配图。
    pub auto_illustrate: Option<bool>,
    /// 是否启用工作台/调试器产出的改造配置覆盖原卡（默认开启，对齐 Kotlin Setup.profile）。
    pub profile: Option<bool>,
    /// 卡级生图服务 id；空走全局默认。
    pub image_profile: Option<String>,
    /// 卡级画风名称；空走全局画风。
    pub image_style: Option<String>,
    /// 每日自动配图预算（0 不限）。
    pub image_budget: Option<u32>,
    /// 按角色固定随机种子，保持同一组人物外貌与画风一致。
    pub image_seed: Option<bool>,
    /// 角色外貌库：名字 -> 英文外貌词。
    #[serde(default)]
    pub appearances: std::collections::BTreeMap<String, String>,
    /// 各阶段单独指定的写作 Skill 名单；缺省按全局启用设置。
    pub stage_skills: StageSkills,
    /// 绑定的剧本名称；空表示自由游玩。
    pub script: Option<String>,
    /// 剧本每次推进字数（默认 1500，范围 500..=6000）。
    pub script_step: Option<u32>,
    pub stage_models: StageModels,
}

impl CardSettings {
    pub fn window(&self) -> u32 {
        self.window.unwrap_or(DEFAULT_WINDOW).clamp(1, 200)
    }

    pub fn summary_every(&self) -> u32 {
        self.summary_every
            .unwrap_or(DEFAULT_SUMMARY_EVERY)
            .clamp(1, 100)
    }

    pub fn checks(&self) -> bool {
        self.checks.unwrap_or(true)
    }

    pub fn auto_illustrate(&self) -> bool {
        self.auto_illustrate.unwrap_or(false)
    }

    pub fn use_profile(&self) -> bool {
        self.profile.unwrap_or(true)
    }

    pub fn image_budget(&self) -> u32 {
        self.image_budget.unwrap_or(0)
    }

    pub fn image_seed(&self) -> bool {
        self.image_seed.unwrap_or(false)
    }

    pub fn stage_skills(&self, stage: &str) -> Option<&[String]> {
        self.stage_skills.get(stage)
    }

    pub fn script_step(&self) -> u32 {
        self.script_step
            .unwrap_or(DEFAULT_SCRIPT_STEP)
            .clamp(500, 6000)
    }

    /// 篇幅区间的规范化版本，保证 min <= max。
    pub fn words(&self) -> (u32, u32) {
        let min = self.words_min.unwrap_or(DEFAULT_WORDS_MIN);
        let max = self.words_max.unwrap_or(DEFAULT_WORDS_MAX).max(min);
        (min, max)
    }

    /// 人称对应的提示词片段，仅区分第一/第三人称（默认第三人称；与预设人称条目统一切换而非对撞）。
    pub fn person_note(&self) -> Option<String> {
        let directive = match self.person.as_deref().unwrap_or("third") {
            "first" => "叙事人称：第一人称（以「我」为主角视角叙述）。",
            _ => "叙事人称：第三人称（以主角名字或「他/她」叙述，旁白不用「我」指代主角）。",
        };
        Some(directive.to_owned())
    }

    /// AI 抢话对应的内联宏文本（用于 `{{gorp_hijack}}`）。
    pub fn hijack_macro(&self) -> &'static str {
        match self.hijack.as_deref() {
            Some("allow") => "允许自然衔接并适度补全玩家行动细节与简短应答，但不得违背玩家意图",
            _ => "严禁替玩家抢话、代写额外动作或心理",
        }
    }

    /// AI 抢话对应的提示词段（预设未使用 `{{gorp_hijack}}` 时兜底注入）。
    pub fn hijack_note(&self) -> String {
        format!("【AI 抢话】{}。", self.hijack_macro())
    }

    /// 转述输入对应的内联宏文本（用于 `{{gorp_paraphrase}}`）。
    pub fn paraphrase_macro(&self) -> &'static str {
        match self.paraphrase.as_deref() {
            Some("allow") => "可在开头用自然叙事适度转述衔接玩家上一轮的动作与台词，再往下推进",
            _ => "不复述或转述玩家上一轮的输入内容，直接从玩家行动之后推进",
        }
    }

    /// 转述输入对应的提示词段（预设未使用 `{{gorp_paraphrase}}` 时兜底注入）。
    pub fn paraphrase_note(&self) -> String {
        format!("【转述输入】{}。", self.paraphrase_macro())
    }

    pub fn stage_model(&self, stage: &str) -> Option<String> {
        self.stage_models.get(stage)
    }

    /// 卡级逐表频率覆盖；该表没列出（或为 0）时返回 `None`，回退表定义自身频率（对齐 Kotlin `TableSchedule.frequency`）。
    pub fn frequency_override(&self, sheet_name: &str) -> Option<u32> {
        self.frequencies
            .get(sheet_name)
            .copied()
            .filter(|&value| value > 0)
    }

    pub fn is_empty(&self) -> bool {
        self == &CardSettings::default()
    }

    /// 从 `card.json` 原始 JSON 里读设置。
    pub fn from_card_raw(raw: &Value) -> Self {
        raw.get("extensions")
            .and_then(|ext| ext.get("gorpSettings"))
            .and_then(|value| serde_json::from_value(value.clone()).ok())
            .unwrap_or_default()
    }

    /// 把设置写回 `card.json` 原始 JSON（保留其它 extensions 键）。
    pub fn apply_to_card_raw(&self, raw: &mut Value) {
        let Some(object) = raw.as_object_mut() else {
            return;
        };
        let extensions = object
            .entry("extensions")
            .or_insert_with(|| Value::Object(Default::default()));
        if !extensions.is_object() {
            *extensions = Value::Object(Default::default());
        }
        let Some(ext_object) = extensions.as_object_mut() else {
            return;
        };
        ext_object.insert(
            "gorpSettings".into(),
            serde_json::to_value(self).unwrap_or(Value::Null),
        );
    }
}

fn card_json_path(root: &Path, card_id: &str) -> std::path::PathBuf {
    root.join("cards").join(card_id).join("card.json")
}

/// 读卡级设置；卡不存在时报错，卡存在但没有设置时返回默认值。
///
/// 优先级：`card.json` 的 `extensions.gorpSettings` 键存在（哪怕空对象）就以它为准；
/// 仅当缺键时回流旧 Kotlin `setups/<id>.json`，文件缺失或坏 JSON 静默回落默认值。
pub fn load(root: &Path, card_id: &str) -> Result<CardSettings> {
    let path = card_json_path(root, card_id);
    let text = fs::read_to_string(&path)
        .map_err(|_| CoreError::Invalid("角色卡不存在或尚未迁移完整数据".into()))?;
    let raw: Value = serde_json::from_str(&text)?;

    if raw
        .get("extensions")
        .and_then(|ext| ext.get("gorpSettings"))
        .is_some()
    {
        return Ok(CardSettings::from_card_raw(&raw));
    }
    Ok(legacy_setups(root, card_id).unwrap_or_default())
}

/// 旧 Kotlin 形态 `setups/<id>.json` → [`CardSettings`]；读不到 / 解析失败返回 `None`。
/// 只读，不回写；未知键与 `imageStyle` 一律忽略。
fn legacy_setups(root: &Path, card_id: &str) -> Option<CardSettings> {
    let path = root.join("setups").join(format!("{card_id}.json"));
    let text = fs::read_to_string(&path).ok()?;
    let raw: Value = serde_json::from_str(&text).ok()?;
    let stage_skill_list = |key: &str| -> Option<Vec<String>> {
        let items: Vec<String> = raw
            .get(key)
            .and_then(|s| s.get("skills"))
            .and_then(Value::as_array)?
            .iter()
            .filter_map(|v| {
                v.as_str()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_owned)
            })
            .collect();
        (!items.is_empty()).then_some(items)
    };
    let appearances = raw
        .get("appearances")
        .and_then(Value::as_object)
        .map(|obj| {
            obj.iter()
                .filter_map(|(k, v)| {
                    v.as_str()
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                        .map(|s| (k.clone(), s.to_owned()))
                })
                .collect()
        })
        .unwrap_or_default();
    let mut write_skills = stage_skill_list("write");
    if write_skills.is_none() {
        write_skills = raw
            .get("skills")
            .and_then(Value::as_array)
            .map(|arr| {
                arr.iter()
                    .filter_map(|v| {
                        v.as_str()
                            .map(str::trim)
                            .filter(|s| !s.is_empty())
                            .map(str::to_owned)
                    })
                    .collect::<Vec<_>>()
            })
            .filter(|v| !v.is_empty());
    }
    Some(CardSettings {
        checks: raw.get("checks").and_then(Value::as_bool),
        person: raw
            .get("person")
            .and_then(Value::as_str)
            .and_then(legacy_person),
        auto_illustrate: raw.get("image").and_then(Value::as_bool),
        profile: raw.get("profile").and_then(Value::as_bool),
        image_profile: raw
            .get("imageProfile")
            .and_then(Value::as_str)
            .map(str::to_owned),
        image_style: raw
            .get("imageStyle")
            .and_then(Value::as_str)
            .map(str::to_owned),
        image_budget: raw
            .get("imageBudget")
            .and_then(Value::as_u64)
            .map(|n| n as u32),
        image_seed: raw.get("imageSeed").and_then(Value::as_bool),
        appearances,
        stage_skills: StageSkills {
            plan: stage_skill_list("plan"),
            write: write_skills,
            update: stage_skill_list("update"),
            review: stage_skill_list("review"),
            image: None,
        },
        script: raw.get("script").and_then(Value::as_str).map(str::to_owned),
        script_step: raw
            .get("scriptStep")
            .and_then(Value::as_u64)
            .map(|n| n as u32),
        ..Default::default()
    })
}

/// Kotlin 人称 `FIRST/SECOND/THIRD`（含小写）映射为内部 `first/second/third`；其它值忽略。
fn legacy_person(raw: &str) -> Option<String> {
    match raw.trim().to_lowercase().as_str() {
        "first" => Some("first".into()),
        "second" => Some("second".into()),
        "third" => Some("third".into()),
        _ => None,
    }
}

/// 写卡级设置（读-改-写，原子落盘）。
pub fn save(root: &Path, card_id: &str, settings: &CardSettings) -> Result<()> {
    let path = card_json_path(root, card_id);
    let text = fs::read_to_string(&path)
        .map_err(|_| CoreError::Invalid("角色卡不存在或尚未迁移完整数据".into()))?;
    let mut raw: Value = serde_json::from_str(&text)?;
    settings.apply_to_card_raw(&mut raw);
    let bytes = serde_json::to_vec_pretty(&raw)?;
    let temp = path.with_extension("json.tmp");
    fs::write(&temp, &bytes)?;
    fs::rename(&temp, &path)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn write_card(root: &Path, card_id: &str, raw: Value) {
        let dir = root.join("cards").join(card_id);
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("card.json"), serde_json::to_string(&raw).unwrap()).unwrap();
    }

    fn write_setup(root: &Path, card_id: &str, contents: &str) {
        let dir = root.join("setups");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join(format!("{card_id}.json")), contents).unwrap();
    }

    fn setup_path(root: &Path, card_id: &str) -> std::path::PathBuf {
        root.join("setups").join(format!("{card_id}.json"))
    }

    #[test]
    fn defaults_match_kotlin_baseline() {
        let settings = CardSettings::default();
        assert_eq!(settings.window(), DEFAULT_WINDOW);
        assert_eq!(settings.summary_every(), DEFAULT_SUMMARY_EVERY);
        assert_eq!(settings.words(), (DEFAULT_WORDS_MIN, DEFAULT_WORDS_MAX));
        assert!(settings.checks());
        assert!(!settings.auto_illustrate());
        assert!(settings.is_empty());
    }

    #[test]
    fn frequencies_round_trip_and_override_lookup() {
        let mut settings = CardSettings::default();
        assert!(settings.frequencies.is_empty());
        assert!(settings.frequency_override("纪要表").is_none());
        settings.frequencies.insert("纪要表".into(), 3);
        assert_eq!(settings.frequency_override("纪要表"), Some(3));
        assert!(settings.frequency_override("角色表").is_none());

        let mut raw = serde_json::json!({ "name": "测试卡" });
        settings.apply_to_card_raw(&mut raw);
        let parsed = CardSettings::from_card_raw(&raw);
        assert_eq!(parsed.frequencies, settings.frequencies);
        assert_eq!(parsed.frequency_override("纪要表"), Some(3));

        // 0 视作未设置覆盖，不误把周期表压成每层填。
        let mut zero_override = CardSettings::default();
        zero_override.frequencies.insert("纪要表".into(), 0);
        assert_eq!(zero_override.frequency_override("纪要表"), None);

        // 旧卡缺少 frequencies / summaryEvery 字段时兼容反序列化并回落默认值。
        let legacy_raw = serde_json::json!({
            "name": "旧卡",
            "extensions": { "gorpSettings": { "window": 16, "checks": false } }
        });
        let legacy = CardSettings::from_card_raw(&legacy_raw);
        assert!(legacy.frequencies.is_empty());
        assert_eq!(legacy.summary_every(), DEFAULT_SUMMARY_EVERY);
        assert_eq!(legacy.frequency_override("纪要表"), None);
    }

    #[test]
    fn round_trips_through_card_raw() {
        let mut settings = CardSettings {
            window: Some(30),
            person: Some("third".into()),
            checks: Some(false),
            ..Default::default()
        };
        settings.stage_models.plan = Some("profile-plan".into());
        let mut raw = serde_json::json!({ "name": "测试卡", "extensions": { "other": 1 } });
        settings.apply_to_card_raw(&mut raw);
        let parsed = CardSettings::from_card_raw(&raw);
        assert_eq!(parsed, settings);
        assert_eq!(parsed.stage_model("plan").as_deref(), Some("profile-plan"));
        assert!(parsed.stage_model("write").is_none());
        assert_eq!(raw["extensions"]["other"], serde_json::json!(1));
        assert!(
            parsed
                .person_note()
                .as_deref()
                .is_some_and(|s| s.contains("第三人称"))
        );
    }

    #[test]
    fn file_round_trip_is_atomic_and_preserving() {
        let root = std::env::temp_dir().join(format!("gorp-cardsetup-{}", std::process::id()));
        let dir = root.join("cards").join("card-1");
        let _ = fs::remove_dir_all(&root);
        fs::create_dir_all(&dir).unwrap();
        fs::write(
            dir.join("card.json"),
            serde_json::json!({ "name": "卡", "extensions": { "keep": true } }).to_string(),
        )
        .unwrap();
        let settings = CardSettings {
            window: Some(12),
            person: Some("first".into()),
            ..Default::default()
        };
        save(&root, "card-1", &settings).unwrap();
        assert_eq!(load(&root, "card-1").unwrap(), settings);
        let text = fs::read_to_string(dir.join("card.json")).unwrap();
        assert!(text.contains("\"keep\""));
        assert!(!dir.join("card.json.tmp").exists());
        assert!(load(&root, "missing").is_err());
        fs::remove_dir_all(&root).unwrap();
    }

    #[test]
    fn legacy_only_card_seeds_from_kotlin_setups() {
        let dir = tempfile::tempdir().unwrap();
        write_card(dir.path(), "c1", serde_json::json!({ "name": "卡" }));
        write_setup(
            dir.path(),
            "c1",
            r#"{"image":true,"imageStyle":"默认","checks":true,"person":"FIRST"}"#,
        );
        let settings = load(dir.path(), "c1").unwrap();
        assert_eq!(settings.checks, Some(true));
        assert_eq!(settings.auto_illustrate, Some(true));
        assert_eq!(settings.person, Some("first".into()));
        // imageStyle 无对应字段，不得臆造。
        assert!(settings.stage_models.plan.is_none());
    }

    #[test]
    fn existing_gorp_settings_take_precedence_over_legacy() {
        let dir = tempfile::tempdir().unwrap();
        write_card(
            dir.path(),
            "c1",
            serde_json::json!({ "extensions": { "gorpSettings": { "checks": false } } }),
        );
        write_setup(
            dir.path(),
            "c1",
            r#"{"image":true,"checks":true,"person":"SECOND"}"#,
        );
        let settings = load(dir.path(), "c1").unwrap();
        // 以新设置为准：checks=false，legacy 的配图 / 人称不得回流。
        assert_eq!(settings.checks, Some(false));
        assert_eq!(settings.auto_illustrate, None);
        assert_eq!(settings.person, None);
    }

    #[test]
    fn missing_or_corrupt_legacy_falls_back_to_default_without_panic() {
        let dir = tempfile::tempdir().unwrap();
        write_card(dir.path(), "c1", serde_json::json!({ "name": "卡" }));
        // legacy 文件缺失 → 默认值。
        let missing = load(dir.path(), "c1").unwrap();
        assert!(missing.checks.is_none());
        assert!(missing.auto_illustrate.is_none());
        assert!(missing.person.is_none());
        // legacy 坏 JSON → 默认值，不抛错。
        write_setup(dir.path(), "c1", "{not-json");
        let corrupt = load(dir.path(), "c1").unwrap();
        assert!(corrupt.checks.is_none());
        assert!(corrupt.auto_illustrate.is_none());
        assert!(corrupt.person.is_none());
    }

    #[test]
    fn save_persists_gorp_settings_and_leaves_legacy_bytes_untouched() {
        let dir = tempfile::tempdir().unwrap();
        write_card(dir.path(), "c1", serde_json::json!({ "name": "卡" }));
        let legacy = r#"{"image":true,"checks":true,"person":"THIRD"}"#;
        write_setup(dir.path(), "c1", legacy);
        let before = fs::read(setup_path(dir.path(), "c1")).unwrap();

        let settings = CardSettings {
            checks: Some(true),
            person: Some("third".into()),
            auto_illustrate: Some(false),
            ..Default::default()
        };
        save(dir.path(), "c1", &settings).unwrap();

        let after = load(dir.path(), "c1").unwrap();
        assert_eq!(after, settings);
        // legacy setups 文件只读、原样不动。
        let legacy_after = fs::read(setup_path(dir.path(), "c1")).unwrap();
        assert_eq!(before, legacy_after);
    }

    #[test]
    fn stage_skills_image_overrides_appearances_and_script_round_trip() {
        let mut settings = CardSettings {
            profile: Some(false),
            image_profile: Some("img-svc-1".into()),
            image_style: Some("厚涂".into()),
            image_budget: Some(10),
            image_seed: Some(true),
            script: Some("雨夜孤舟".into()),
            script_step: Some(2000),
            ..Default::default()
        };
        settings
            .appearances
            .insert("艾拉".into(), "girl, silver hair, blue eyes".into());
        settings.stage_skills = StageSkills {
            plan: Some(vec!["伏笔安排".into()]),
            write: Some(vec![]),
            update: None,
            review: Some(vec!["文风·克制".into()]),
            image: Some(vec!["挑镜头".into()]),
        };

        let mut raw = serde_json::json!({ "name": "测试" });
        settings.apply_to_card_raw(&mut raw);
        let parsed = CardSettings::from_card_raw(&raw);
        assert_eq!(parsed, settings);
        assert!(!parsed.use_profile());
        assert_eq!(parsed.image_budget(), 10);
        assert!(parsed.image_seed());
        assert_eq!(parsed.script_step(), 2000);
        assert_eq!(
            parsed.stage_skills("plan"),
            Some(&["伏笔安排".to_owned()][..])
        );
        assert_eq!(parsed.stage_skills("write"), Some(&[][..]));
        assert_eq!(parsed.stage_skills("update"), None);
    }
}
