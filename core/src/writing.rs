use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::model::PromptMessage;
use crate::{CoreError, Result};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Skill {
    pub name: String,
    pub description: String,
    pub body: String,
    pub builtin: bool,
    /// write / review / plan / update / image；旧数据没有这个字段时按正文阶段。
    #[serde(default = "default_stage")]
    pub stage: String,
    /// 适用的生图后端家族（如 "novelai"）；为空表示不限家族。
    #[serde(default)]
    pub family: String,
}

fn default_stage() -> String {
    "write".into()
}

impl Skill {
    fn builtin(name: &str, description: &str, stage: &str, body: &str) -> Self {
        Self {
            name: name.into(),
            description: description.into(),
            body: body.trim().into(),
            builtin: true,
            stage: stage.into(),
            family: String::new(),
        }
    }

    fn builtin_for_family(
        name: &str,
        description: &str,
        stage: &str,
        family: &str,
        body: &str,
    ) -> Self {
        Self {
            family: family.into(),
            ..Self::builtin(name, description, stage, body)
        }
    }
}

/// 五个阶段的桌面内置 Skill：正文、评审、构思、填表、插图。它们只读，
/// 但可以按阶段开关；与 Kotlin `StagePresets.BUILTIN` 的规则一致。
pub fn builtins() -> Vec<Skill> {
    vec![
        Skill::builtin(
            "输出格式",
            "正文的输出格式和统一标签。",
            "write",
            r#"- 小说正文包在 <contents></contents> 里；要先想就把思考写在最前面的 <thinkings></thinkings> 里，界面不显示也不回传；需要附前情总结时包在 <summarys></summarys> 里。
- 若预设里的格式标签与 Parink 统一标签（<contents> / <thinkings> / <plans> / <summarys> / <status> / <options>）冲突，一律以 Parink 统一标签为准。
- 候选行动由填表写进记录表，正文里不输出 <options>；变量更新、状态栏、出图块照卡的规则写，名字不改。
- 不输出标题、说明、免责声明，也不替玩家说话或做决定。"#,
        ),
        Skill::builtin(
            "文风·克制",
            "写正文时用。句子短、形容词少，情绪靠动作和对白带出来。",
            "write",
            r#"- 一段只做一件事：人物动一下、说一句、看一个地方，不要一段里连翻三件事。
- 情绪不直说。「他很难过」改成他做了什么、没做成什么。
- 形容词一次最多连用两个；比喻一年难得用一次，用就用生活里的东西。
- 对白像说话：句子可以断，可以答非所问；不要每句都带解释性的后缀。
- 不总结。段落收在动作或一句话上，不写「这一刻他明白了……」这类收束。"#,
        ),
        Skill::builtin(
            "收尾留钩",
            "写正文的最后两段时用。不要收束，留一个没做完的动作或没答完的话。",
            "write",
            r#"- 最后一段不解决问题：留一个动作没做完、一句问话没回答、一个东西刚出现还没看清。
- 不要用「于是」「从这天起」「他不知道的是」这类预告句式，钩子要落在具体画面上。
- 结尾那一句尽量短，五个字到二十个字之间。
- 想收的时候先停一拍：把最有分量的信息放在倒数第二段，最后一段只给反应。"#,
        ),
        Skill::builtin(
            "评审范围",
            "评审的协议块保护与越权边界。",
            "review",
            r#"- 重点查：与角色卡设定或前文事实的矛盾、未在场/未获知情报的角色越界“读心”、替玩家说话或做决定的越权、和前文重复的句子或情节。
- 严禁触碰：任何尖括号标签与协议块（变量更新、状态栏、出图块等）一个字都不动。
- 正文里的 <options> 选项块不归评审管：有记录表时候选行动以表为准、程序不显示这一块，不用当问题提，也不要删。"#,
        ),
        Skill::builtin(
            "评审只改硬伤",
            "评审的最小改动原则：只修语病与机器味，保留作者留白与原叙事手感。",
            "review",
            r#"- 改动尽量小：能删一个词就不重写一句，优先修错别字、病句、指代不清、重复用词、翻译腔与总结腔。
- 保留原貌：不改情节走向、场景顺序、人物对白原意，以及作者刻意留的含糊与留白。
- 验收标准：改完读起来必须还是同一段故事；如果像换了个人写，退回局部修改。"#,
        ),
        Skill::builtin(
            "构思结构",
            "构思要给出的结构。",
            "plan",
            r#"- 本轮走向写清起点、冲突或阻碍、转折、落点，一轮只推进一件主要的事。
- 在场的人各写一句动机和接下来的反应，严守角色知识边界（未在场或未听闻的情报不可知晓），不替玩家决定。
- 用到的世界书、前情要点写在相关前情里，正文只看构思不再查资料。
- 收在一个留给玩家的选择点上。"#,
        ),
        Skill::builtin(
            "填表只记确凿",
            "只记录正文里明确发生的变化，不推测、不补完。",
            "update",
            r#"- 只写正文里写出来的事：说出口的话、做出来的动作、明确给出的时间地点。
- 内心活动、猜测、暗示不写进表；没提到的人物状态保持原样，不要顺手补全。
- 数值只在正文有依据时改；一次只改确实动了的那几列。
- 表里已有的行只更新、不重复插入；拿不准就不写这一行。"#,
        ),
        Skill::builtin(
            "纪要保留因果和伏笔",
            "写纪要类表（定期更新的表）时用：留下后面写作用得上的东西。",
            "update",
            r#"- 只在提示里点名「定期更新的表」的那一轮写纪要，其余轮不动它。
- 按时间顺序写清每件事的起因、经过、结果。
- 人物关系和状态的变化写明是谁对谁、因为什么。
- 没解决的伏笔、承诺、悬念单独写明；关键对白只记要义；不评价，不推测后续。"#,
        ),
        Skill::builtin(
            "挑镜头",
            "插图 agent 怎么挑瞬间：1~N 个、角色一致、有人物时保底一张。",
            "image",
            r#"- 只挑这一轮里真正发生、且画出来能让人一眼看懂的瞬间；没有就不出图。
- 人物外观、服装、发型要和角色卡、前文一致；同一场景里的光线和时间不能跳。
- 有玩家人物出场时至少保底一张；没有人物也可以出一张环境或道具特写。
- 一张图只讲一件事，不把几个动作硬塞进同一个画面。"#,
        ),
        Skill::builtin_for_family(
            "NAI V5 提示词",
            "仅 NovelAI V5 生效：danbooru 标签骨架 + 中文自然语言、分角色栏、权重语法；其他后端自动不套用。",
            "image",
            "novelai",
            r#"- 标签为骨、中文为肉：人数、景别、发色瞳色服装等离散属性、场景名词用英文 danbooru 标签；复杂动作链、「A 对 B 做了什么」、氛围、英文难译的概念可以用一句中文。
- 人数标签只写在 scene；每个人物各写一行 characters，只写自己的外貌、服装、动作、表情和朝向，用 boy / girl，不写人数。人物之间的动作用 source# / target# / mutual# 标明谁对谁。
- 人物名字用固定的英文标识，写在这个人物提示词开头，不加权重，不进 scene 和负面词；同一个人物每张图拼写一致，外貌每次写全。
- 权重：1.1~1.3 是常用强调区，1.5 以上少用；{} 约 ×1.05，[] 约 ×0.95；数字权重必须写闭合 ::。
- 质量词由预设按模型版本自动加，不要自己写；negative 只补这张图特有的要避开的东西。
- 每段别写太长：scene 一两句加几个标签，每个人物三四十到一百字，越重要的越靠前。"#,
        ),
        Skill::builtin_for_family(
            "NAI V4.5 提示词",
            "仅 NovelAI V4.5 生效：纯英文小写 danbooru 标签、分角色栏、V4.5 正负数值权重；其他后端自动不套用。",
            "image",
            "novelai",
            r#"- 纯英文小写 danbooru 标签，逗号分隔，不在 prompt 里混写中文或长篇自然语言散文。
- 推荐语序：人数（1girl / 1boy / 2girls）→ 景别与构图（upper body / cowboy shot / from below / cinematic composition）→ 画风与光影（dramatic lighting / rim light / rain）→ 场景与环境（gothic courtyard / night / wet cobblestone）。
- 人数标签只写在 scene；每个人物各写一行 characters，用 boy / girl 开头，只写自己的外貌、发色瞳色、服装、动作、表情和朝向，不重复写人数。人物间互动用 source# / target# / mutual# 标明方向。
- 人物外观每次写全、同一角色英文特征前后一致，不进 scene 和负面词。
- V4.5 数值权重：强调常用 1.1~1.5（如 1.2::detailed eyes::），必须写闭合 ::；支持 V4.5 负权重直接抑制不想要的元素（如 -1.5::hat::、-2::flat color::）；{} 约 ×1.05，[] 约 ×0.95。
- 质量词（very aesthetic, masterpiece, no text）由预设/后端自动追加，不要重复手写；negative 只补本图特有的避雷标签。"#,
        ),
    ]
}

/// Parse a user-editable list. Built-ins are always available; a supplied
/// object with the same name only changes whether it is selected.
pub fn catalog(custom: &[Skill]) -> Vec<Skill> {
    let mut out = builtins();
    for skill in custom {
        if skill.name.trim().is_empty() {
            continue;
        }
        if let Some(existing) = out.iter_mut().find(|item| item.name == skill.name) {
            // Built-ins are read-only in Android; a same-name custom entry must not
            // rewrite their instructions, it only exists to be selected.
            if !existing.builtin {
                existing.description = skill.description.clone();
                existing.body = skill.body.clone();
            }
        } else {
            out.push(Skill {
                builtin: false,
                ..skill.clone()
            });
        }
    }
    out
}

/// 按阶段过滤 Skill；`stage` 为空串时视作默认阶段 `"write"`。
pub fn for_stage(skills: &[Skill], stage: &str) -> Vec<Skill> {
    let target = stage.trim();
    skills
        .iter()
        .filter(|skill| {
            let current = skill.stage.trim();
            let effective = if current.is_empty() { "write" } else { current };
            effective.eq_ignore_ascii_case(target)
        })
        .cloned()
        .collect()
}

fn image_skill_applies(skill: &Skill, family: &str) -> bool {
    let current = crate::imagegen::ImageFamily::from_name(family);
    let declared = skill.family.trim();
    if !declared.is_empty() {
        return match (crate::imagegen::ImageFamily::from_name(declared), current) {
            (Some(expected), Some(actual)) => expected == actual,
            _ => declared.eq_ignore_ascii_case(family.trim()),
        };
    }
    if skill.name.to_ascii_lowercase().contains("nai") {
        return current == Some(crate::imagegen::ImageFamily::NovelAi)
            || family.trim().eq_ignore_ascii_case("novelai");
    }
    true
}

/// 按插图阶段 + 绘图服务家族过滤 Skill（对齐 Kotlin `StagePresets.Entry.appliesTo`）：
/// 仅保留 `stage == "image"` 的条目；若声明了 `family` 则按家族匹配，否则名称含 `NAI`
/// （不区分大小写）的条目仅对 NovelAI 生效，其余插图 Skill 对所有绘图后端生效。
pub fn for_image_stage(skills: &[Skill], family: &str) -> Vec<Skill> {
    for_stage(skills, "image")
        .into_iter()
        .filter(|skill| image_skill_applies(skill, family))
        .collect()
}

/// 组装插图阶段上下文包：仅包含已启用且匹配当前生图家族的插图 Skill（如「挑镜头」与仅对
/// NovelAI 生效的「NAI V4.5 提示词」）。该包专供插图阶段内部使用，不进正文提示词，
/// 也不作为生图底层 API 的正向 Tag。
pub fn image_stage_pack(skills: &[Skill], family: &str) -> Option<String> {
    let image_skills = for_image_stage(skills, family);
    if image_skills.is_empty() {
        return None;
    }
    let body = image_skills
        .iter()
        .map(|skill| {
            format!(
                "## {}\n适用：{}\n{}",
                skill.name, skill.description, skill.body
            )
        })
        .collect::<Vec<_>>()
        .join("\n\n");
    Some(format!("【插图 Skills】\n{body}"))
}

pub fn prompt(skills: &[Skill], tools: bool) -> Option<String> {
    if skills.is_empty() {
        return None;
    }
    if tools {
        return Some(
            "【写作 Skills】下面是可用的写作方法简介。本轮场景用得上哪个，就先调 read_skill 读全文再写；用不上就不读。正文里不要提到 Skill。\n".to_owned()
                + &skills
                    .iter()
                    .map(|skill| format!("- {}：{}", skill.name, skill.description))
                    .collect::<Vec<_>>()
                    .join("\n"),
        );
    }
    Some(
        "【写作 Skills】按本轮场景取用适合的写作方法，用不上的忽略；正文里不要提到 Skill。\n\n"
            .to_owned()
            + &skills
                .iter()
                .map(|skill| {
                    format!(
                        "## {}\n适用：{}\n{}",
                        skill.name, skill.description, skill.body
                    )
                })
                .collect::<Vec<_>>()
                .join("\n\n"),
    )
}

pub const PLAN: &str = "你是长篇互动小说的剧情策划，只做构思，不写正文。\n根据人物卡、世界书、前情和最近的正文，为下一段正文列出相关前情并规划走向。\n人物保持独立意志，不替玩家做决定；走向要承接现场，推动有意义的变化。";

pub const UPDATE: &str = "你是互动小说的记录员，负责在每段新正文之后更新记录表。\n只依据正文里实际发生的事，用 SQL 修改表格；没有变化的表不写。严格遵守每张表的规则和约束。";

pub const SUMMARY: &str = "你是互动小说的记录员，负责把一段已经发生的剧情压缩成可供后续写作参考的纪要。\n保留事件因果、人物关系和状态的变化、悬而未决的伏笔，以及关键对白的要义；不评价，不推测后续。";

pub const DISTILL: &str = "你是写作教练，负责从样文里提炼可执行的写作方法，整理成给小说写手看的写作 Skill。\n只总结样文里确实体现出来的手法，不自行发明；不评价好坏，不复述剧情。";

pub const DISTILL_SYSTEM: &str = DISTILL;

/// 文风提炼提示词（对齐 Kotlin `Stages.distill`）。
#[must_use]
pub fn distill_prompt(sample: &str, request: Option<&str>) -> Vec<PromptMessage> {
    let mut user = String::new();
    if let Some(req) = request.map(str::trim).filter(|value| !value.is_empty()) {
        user.push_str("【要求】\n");
        user.push_str(req);
        user.push_str("\n\n");
    }
    user.push_str("【样文】\n");
    user.push_str(sample.trim());
    user.push_str(
        "\n\n只输出 JSON：{\"name\":\"简短的名字\",\"description\":\"什么场景用、什么场景不用（一两句）\",\"body\":\"完整的写作方法\"}。\
body 写清适用场景、不适用场景、具体的写法规则（句式、节奏、视角、描写重点、对白处理、用词倾向）和一两个短例子；例子自己写，不要整段照抄样文。",
    );
    vec![
        PromptMessage::system(DISTILL_SYSTEM),
        PromptMessage::user(user),
    ]
}

/// 解析模型提炼出的写作 Skill JSON（支持直接 JSON 或 Markdown 代码块包裹）。
pub fn parse_distilled_skill(reply: &str, stage: &str) -> Result<Skill> {
    let trimmed = reply.trim();
    let parsed = serde_json::from_str::<Value>(trimmed).ok().or_else(|| {
        let start = trimmed.find('{')?;
        let end = trimmed.rfind('}')?;
        (start < end)
            .then(|| serde_json::from_str::<Value>(&trimmed[start..=end]).ok())
            .flatten()
    });
    let Some(Value::Object(obj)) = parsed else {
        return Err(CoreError::Invalid("要一个 JSON 对象".into()));
    };
    let text = |key: &str| {
        obj.get(key)
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or_default()
            .to_owned()
    };
    let name = text("name");
    let description = text("description");
    let body = text("body");
    if name.is_empty() || body.is_empty() {
        return Err(CoreError::Invalid("name 和 body 不能为空".into()));
    }
    let stage = if stage.trim().is_empty() {
        "write".into()
    } else {
        stage.trim().to_owned()
    };
    Ok(Skill {
        name,
        description,
        body,
        builtin: false,
        stage,
        family: String::new(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_builtins_read_only_and_renders_prompt() {
        let catalog = catalog(&[Skill {
            name: "文风·克制".into(),
            description: "覆盖说明".into(),
            body: "不应覆盖内置正文".into(),
            builtin: false,
            stage: "write".into(),
            family: String::new(),
        }]);
        let builtin = catalog
            .iter()
            .find(|item| item.name == "文风·克制")
            .unwrap();
        assert!(builtin.builtin);
        assert!(!builtin.body.contains("不应覆盖"));
        let prompt_all = prompt(&catalog, false).unwrap();
        assert!(prompt_all.contains("## 文风·克制"));
        assert!(prompt_all.contains("评审只改硬伤"));

        let write_only = for_stage(&catalog, "write");
        let write_prompt = prompt(&write_only, false).unwrap();
        assert!(write_prompt.contains("## 文风·克制"));
        assert!(!write_prompt.contains("挑镜头"));
        assert!(!write_prompt.contains("NAI V4.5 提示词"));
        assert!(!write_prompt.contains("评审只改硬伤"));
    }

    #[test]
    fn legacy_skill_json_without_family_deserializes() {
        let legacy = r#"{"name":"旧Skill","description":"desc","body":"body","builtin":false,"stage":"image"}"#;
        let parsed: Skill = serde_json::from_str(legacy).unwrap();
        assert_eq!(parsed.family, "");
        assert_eq!(parsed.stage, "image");
    }

    #[test]
    fn builtins_include_image_stage_skills_with_novelai_family() {
        let items = builtins();
        let shot = items.iter().find(|item| item.name == "挑镜头").unwrap();
        assert_eq!(shot.stage, "image");
        assert_eq!(shot.family, "");
        let nai = items
            .iter()
            .find(|item| item.name == "NAI V4.5 提示词")
            .unwrap();
        assert_eq!(nai.stage, "image");
        assert_eq!(nai.family, "novelai");
    }

    #[test]
    fn for_stage_and_image_family_filtering_match_contract() {
        let mut skills = builtins();
        skills.push(Skill {
            name: "自定义 NAI 光影".into(),
            description: "仅名称含 NAI".into(),
            body: "nai body".into(),
            builtin: false,
            stage: "image".into(),
            family: String::new(),
        });
        skills.push(Skill {
            name: "默认阶段自定义".into(),
            description: "空 stage 默认 write".into(),
            body: "write body".into(),
            builtin: false,
            stage: String::new(),
            family: String::new(),
        });

        let write_names: Vec<_> = for_stage(&skills, "write")
            .into_iter()
            .map(|s| s.name)
            .collect();
        assert!(write_names.contains(&"文风·克制".to_owned()));
        assert!(write_names.contains(&"默认阶段自定义".to_owned()));
        assert!(!write_names.contains(&"挑镜头".to_owned()));
        assert!(!write_names.contains(&"NAI V4.5 提示词".to_owned()));
        assert!(!write_names.contains(&"评审范围".to_owned()));

        let nai_names: Vec<_> = for_image_stage(&skills, "novelai")
            .into_iter()
            .map(|s| s.name)
            .collect();
        assert!(nai_names.contains(&"挑镜头".to_owned()));
        assert!(nai_names.contains(&"NAI V4.5 提示词".to_owned()));
        assert!(nai_names.contains(&"自定义 NAI 光影".to_owned()));
        assert!(!nai_names.contains(&"文风·克制".to_owned()));

        let openai_names: Vec<_> = for_image_stage(&skills, "openai")
            .into_iter()
            .map(|s| s.name)
            .collect();
        assert!(openai_names.contains(&"挑镜头".to_owned()));
        assert!(!openai_names.contains(&"NAI V4.5 提示词".to_owned()));
        assert!(!openai_names.contains(&"自定义 NAI 光影".to_owned()));

        let sd_names: Vec<_> = for_image_stage(&skills, "sd")
            .into_iter()
            .map(|s| s.name)
            .collect();
        assert!(sd_names.contains(&"挑镜头".to_owned()));
        assert!(!sd_names.contains(&"NAI V4.5 提示词".to_owned()));
        assert!(!sd_names.contains(&"自定义 NAI 光影".to_owned()));
    }

    #[test]
    fn image_stage_pack_includes_only_filtered_image_skills() {
        let skills = builtins();
        let pack_nai = image_stage_pack(&skills, "novelai").unwrap();
        assert!(pack_nai.contains("【插图 Skills】"));
        assert!(pack_nai.contains("挑镜头"));
        assert!(pack_nai.contains("NAI V4.5 提示词"));
        assert!(!pack_nai.contains("分镜世界书"));
        assert!(!pack_nai.contains("每轮必出图"));
        assert!(!pack_nai.contains("文风·克制"));

        let pack_openai = image_stage_pack(&skills, "openai").unwrap();
        assert!(pack_openai.contains("挑镜头"));
        assert!(!pack_openai.contains("NAI V4.5 提示词"));
        assert!(!pack_openai.contains("分镜世界书"));
        assert!(!pack_openai.contains("每轮必出图"));

        let write_only = for_stage(&skills, "write");
        assert!(image_stage_pack(&write_only, "novelai").is_none());
        assert!(image_stage_pack(&[], "openai").is_none());
    }

    #[test]
    fn distill_prompt_and_parse_extract_skill() {
        let prompt = super::distill_prompt("雨下得很大，他只点了一支烟。", Some("偏冷峻"));
        assert_eq!(prompt.len(), 2);
        assert!(prompt[1].content.contains("【要求】\n偏冷峻"));
        assert!(prompt[1].content.contains("雨下得很大"));

        let reply = "```json\n{\"name\":\"冷峻短句\",\"description\":\"悬疑夜景适用\",\"body\":\"- 句短\\n- 克制形容\"}\n```";
        let skill = super::parse_distilled_skill(reply, "write").unwrap();
        assert_eq!(skill.name, "冷峻短句");
        assert_eq!(skill.description, "悬疑夜景适用");
        assert!(!skill.builtin);
        assert_eq!(skill.stage, "write");

        assert!(super::parse_distilled_skill("{\"name\":\"\"}", "write").is_err());
    }
}
