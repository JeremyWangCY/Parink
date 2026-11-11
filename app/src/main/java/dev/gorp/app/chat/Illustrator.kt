package dev.gorp.app.chat

import dev.gorp.app.data.image.Caption
import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.ImageClient
import dev.gorp.app.data.image.ImageConfig
import dev.gorp.app.data.image.Illustrations
import dev.gorp.app.data.image.NaiUc
import dev.gorp.app.data.image.PromptFamily
import dev.gorp.app.data.image.PromptSyntax
import dev.gorp.app.data.image.Record
import dev.gorp.app.data.image.Ref
import dev.gorp.app.data.story.StagePresets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 插图（st-chatu8 的思路，GoRP 自己的实现）：正文写完后单独跑一个插图 agent，挑精彩的瞬间，
 * 按所用生图模型的写法写提示词，调 draw_image 出图，图按锚点插回正文显示。纯函数都在这里，方便单测。
 */
object Illustrator {
    /**
     * 画风模板在某一类后端下的写法：[positive] 是前置正面（质量词、画风词，模型对最前面权重最高），
     * [suffix] 是后置正面（拼在画面要点之后，收尾的强调），[negative] 是负面。
     * 画面要点（人物、动作、场景）由插图 agent 给，自动拼在两头之间。
     */
    @kotlinx.serialization.Serializable
    data class Variant(val positive: String = "", val negative: String = "", val suffix: String = "")

    /**
     * 绘画预设：一套完整的绘画设置，卡设置里选一套就同时定了用哪个生图模型、多大、谁写分镜、种子和间隔。
     * [positive] / [negative] 是 SD 标签写法（也是没单独写变体时的底子），
     * [variants] 按 [PromptFamily] 的名字存 NovelAI、自然语言各自的写法，[configId] 是这套预设绑定的生图模型（null 跟随默认）。
     */
    @kotlinx.serialization.Serializable
    data class Style(
        val name: String = "默认",
        val positive: String = POSITIVE,
        val negative: String = NEGATIVE,
        val variants: Map<String, Variant> = emptyMap(),
        val configId: String? = null,
        /** 标签类后端的后置正面（NovelAI、自然语言各自在 [variants] 里另写）。 */
        val suffix: String = SUFFIX,
        /** 出图尺寸，空着按生图模型自己的尺寸。 */
        val size: String = "",
        /** 写分镜提示词用的文字模型（[dev.gorp.app.data.llm.ModelSettings] 里的 id）；null 跟卡里正文的模型。 */
        val storyboardId: String? = null,
        /** 固定种子，0 交给生图服务随机。 */
        val seed: Long = 0,
        /** 上一张画完后至少等几秒才开下一张，0 不等。 */
        val interval: Int = 0,
        /** 等生图服务回应的秒数（读超时）；镜像站排队时可能要等几分钟。 */
        val wait: Int = dev.gorp.app.data.image.ImageWait.DEFAULT,
        /** 步数、CFG（NovelAI 叫 Prompt Guidance）、采样器：0 / 空就是后端默认。 */
        val steps: Int = 0,
        val cfg: Double = 0.0,
        val sampler: String = "",
        /** NovelAI 的质量词开关和负面预设。 */
        val quality: Boolean = true,
        val uc: NaiUc = NaiUc.HEAVY,
        /** 一楼最多画几张。 */
        val shots: Int = DEFAULT_SHOTS,
        /** 尺寸交给插图模型按画面自己定（横构图就画横的）。 */
        val autoSize: Boolean = false,
        /** 拼好的提示词再去重、抹掉多余标点（自然语言不处理）。 */
        val clean: Boolean = true,
        /** 替换规则，一行「原 => 新」，按行顺序全量替换；新写法可以留空表示删掉。 */
        val replace: String = "",
        /**
         * 已废弃：旧版「分镜指令」文本框。界面没了，挑镜头改走卡设置「插图」阶段的 Skill；
         * 字段只为读老数据，启动时由 [dev.gorp.app.data.story.StagePresets.migrateStoryboards] 转成 Skill 后清空。
         */
        val storyboard: String = "",
        /** 提示词里有中文时，先让分镜模型翻成英文再发。 */
        val translate: Boolean = false,
        /** 调度器 / VAE / CLIP Skip：空、0 用后端默认，只给 SD 系。 */
        val scheduler: String = "",
        val vae: String = "",
        val clipSkip: Int = 0,
        /** 高清修复、ADetailer：给 SD 系。 */
        val hires: Boolean = false,
        val hiresScale: Double = 1.5,
        val hiresUpscaler: String = "",
        val hiresSteps: Int = 0,
        val hiresDenoise: Double = 0.5,
        val adetailer: Boolean = false,
        /** NovelAI 的 Prompt Guidance Rescale、透明背景和 Furry 数据集。 */
        val cfgRescale: Double = 0.0,
        val transparent: Boolean = false,
        /** 提示词最前面挂 fur dataset，让 NovelAI 走兽人数据集。 */
        val furry: Boolean = false,
        /** NovelAI 的参考图（Vibe Transfer / Character Reference）。 */
        val refs: List<Ref> = emptyList(),
        /** NovelAI 的模型，空跟生图模型的设置走；噪点表空按代际默认；分角色关了人物并进整句。 */
        val naiModel: String = "",
        val noise: String = "",
        val characters: Boolean = true,
    ) {
        /** 这一类后端用的写法：单独写了就用，没写就从标签底子推一份。 */
        fun variant(family: PromptFamily): Variant = variants[family.name]?.takeIf { it.positive.isNotBlank() } ?: when (family) {
            PromptFamily.TAGS -> Variant(positive, negative, suffix)
            // NovelAI 的质量词由出图时按模型版本自动加（插图设置里的「质量词」），这里去掉免得重复。
            PromptFamily.NOVELAI -> Variant(withoutQuality(positive), negative, suffix)
            PromptFamily.NATURAL -> Variant(naturalFrom(positive), NATURAL_NEGATIVE, suffix)
        }

        fun withVariant(family: PromptFamily, variant: Variant): Style = when (family) {
            PromptFamily.TAGS -> copy(positive = variant.positive, negative = variant.negative, suffix = variant.suffix)
            else -> copy(variants = variants + (family.name to variant))
        }

        companion object {
            /** 前置正面：质量词和画风词，模型对最前面权重最高。不写具体画师名。 */
            const val POSITIVE = "masterpiece, best quality, very aesthetic, absurdres, illustration"
            /** 后置正面：拼在人物、动作、场景之后，收尾的氛围和镜头。 */
            const val SUFFIX = "detailed background, cinematic lighting, depth of field"
            const val NEGATIVE = "lowres, bad anatomy, bad hands, text, error, missing fingers, extra digit, fewer digits, " +
                "cropped, worst quality, low quality, normal quality, jpeg artifacts, signature, watermark, username, blurry, " +
                "nsfw, nude, child, loli"
            /** 自然语言模型的负面：没有负面参数，出图时写成一句 Avoid；只放画面瑕疵，不写会触发审核的词。 */
            const val NATURAL_NEGATIVE = "text, captions, watermark, signature, extra fingers, distorted hands, blurry"
            val DEFAULT_VARIANTS = mapOf(
                PromptFamily.NOVELAI.name to Variant(
                    "illustration",
                    "bad anatomy, bad hands, text, signature, watermark, username, blurry, cropped, nsfw, nude, child, loli",
                    "detailed background, cinematic lighting, depth of field",
                ),
                PromptFamily.NATURAL.name to Variant(
                    "A polished anime-style illustration with clean line art, soft cel shading and a detailed background.",
                    NATURAL_NEGATIVE,
                    "Cinematic lighting with gentle depth of field, composed like a key frame from an animated film.",
                ),
            )
            private val QUALITY = Regex("""(?i)\b(masterpiece|best quality|amazing quality|high quality|very aesthetic|absurdres|highres|ultra-detailed)\b\s*,?\s*""")
            private val PLACEHOLDER = Regex("""\{\{\w+\}\}""")

            fun withoutQuality(tags: String) = QUALITY.replace(tags, "").trim().trim(',').trim()

            /** 只有标签底子的画风推一份自然语言写法：标签当风格描述，画面接在后面。 */
            fun naturalFrom(tags: String): String {
                val words = withoutQuality(PLACEHOLDER.replace(tags, "")).split(',').map(String::trim).filter(String::isNotEmpty)
                return if (words.isEmpty()) "{{scene}} {{characters}}" else "An image in this style: ${words.joinToString(", ")}. {{scene}} {{characters}}"
            }
        }
    }

    /** 可选的画风模板：内置几套，玩家在插图设置里另存的排在后面，同名时玩家的优先。 */
    object Styles {
        val builtIn: List<Style> = listOf(
            Style(variants = Style.DEFAULT_VARIANTS),
            Style(
                "厚涂",
                "masterpiece, best quality, painterly, thick impasto, semi-realistic",
                suffix = "dramatic lighting, rich colors, textured brushstrokes",
                variants = mapOf(
                    PromptFamily.NOVELAI.name to Variant(
                        "painterly, impasto, semi-realistic",
                        "flat color, lineart, sketch, text, signature, watermark, blurry, nsfw, nude, child, loli",
                        "dramatic lighting, rich colors, textured brushstrokes",
                    ),
                    PromptFamily.NATURAL.name to Variant(
                        "A semi-realistic digital painting with thick, visible impasto brushstrokes and rich saturated colors.",
                        Style.NATURAL_NEGATIVE,
                        "Dramatic lighting carves out the forms; the brushwork stays loose in the background.",
                    ),
                ),
            ),
            Style(
                "水彩",
                "masterpiece, best quality, watercolor, traditional media, soft edges, pastel colors",
                suffix = "paper texture",
                variants = mapOf(
                    PromptFamily.NOVELAI.name to Variant(
                        "watercolor (medium), traditional media, soft edges, pastel colors",
                        "3d, photorealistic, harsh lineart, text, signature, watermark, nsfw, nude, child, loli",
                        "paper texture",
                    ),
                    PromptFamily.NATURAL.name to Variant(
                        "A delicate watercolor painting on textured paper, with soft bleeding edges and a pastel palette.",
                        Style.NATURAL_NEGATIVE,
                        "Light washes of color, white paper showing through the highlights.",
                    ),
                ),
            ),
            Style(
                "写实",
                "photorealistic, highly detailed, realistic skin texture",
                "cartoon, anime, illustration, painting, lowres, bad anatomy, bad hands, deformed, text, watermark, signature, " +
                    "blurry, worst quality, low quality, nsfw, nude, child",
                variants = mapOf(
                    PromptFamily.NOVELAI.name to Variant(
                        "realistic, photorealistic",
                        "anime, cartoon, flat color, lineart, text, signature, watermark, nsfw, nude, child, loli",
                        "natural lighting, sharp focus",
                    ),
                    PromptFamily.NATURAL.name to Variant(
                        "A photorealistic cinematic still, shot on a full-frame camera with a 50mm lens and natural light.",
                        "cartoon, illustration, text, watermark, extra fingers, distorted hands, blurry",
                        "Realistic skin and fabric texture, sharp focus on the subject, shallow depth of field.",
                    ),
                ),
                suffix = "natural lighting, sharp focus",
            ),
            Style(
                "像素",
                "pixel art, 16-bit, retro game style, limited palette",
                "blurry, smooth shading, photorealistic, text, watermark, signature, worst quality, low quality, nsfw, nude, child",
                variants = mapOf(
                    PromptFamily.NOVELAI.name to Variant(
                        "pixel art, retro artstyle, limited palette",
                        "blurry, gradient, photorealistic, 3d, text, signature, watermark, nsfw, nude, child, loli",
                    ),
                    PromptFamily.NATURAL.name to Variant(
                        "A 16-bit pixel art scene in the style of a retro console RPG, with a limited color palette and crisp hard-edged pixels.",
                        "smooth gradients, photorealism, anti-aliasing, text, watermark",
                    ),
                ),
            ),
        )

        fun all(custom: List<Style>): List<Style> = custom + builtIn.filter { style -> custom.none { it.name == style.name } }

        fun resolve(name: String?, custom: List<Style> = emptyList()): Style = all(custom).firstOrNull { it.name == name } ?: builtIn.first()
    }

    /** 旧版本让正文模型写的 <image>…</image> 标记：现在不再要求，出现了就从正文里去掉。 */
    private val MARKER = Regex("""<image>([\s\S]*?)</image>""", RegexOption.IGNORE_CASE)


    /** 正文里的画面标记，和去掉标记后的正文。 */
    fun markers(text: String): Pair<List<String>, String> {
        val found = MARKER.findAll(text).map { it.groupValues[1].trim() }.toList()
        if (found.isEmpty()) return emptyList<String>() to text
        return found to text.replace(MARKER, "").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    // ── 插图 agent：正文写完后单独跑，挑精彩的瞬间、按生图模型的写法写提示词、调 draw_image 画，图按锚点拼回正文。
    // 图只存在插图库里，不进楼层原文，所以不会发给任何文字模型。

    /** 一个人物：名字、提示词、负面词、画面中心。 */
    data class Figure(val name: String, val prompt: String, val uc: String = "", val x: Double? = null, val y: Double? = null)

    /** agent 要画的一张：插在第 [after] 段（从 1 数）后面。[size] 只在预设开了「AI 选尺寸」时用。 */
    data class Shot(val after: Int, val scene: String, val figures: List<Figure> = emptyList(), val negative: String = "", val title: String = "", val size: String = "")

    /** 一楼最多画几张：默认值和上限。 */
    const val DEFAULT_SHOTS = 2
    const val MAX_SHOTS = 4

    /** 模板里能插画面的占位符：写了就按玩家排的位置插，没写就把画面夹在前置和后置中间。 */
    private val SLOT = Regex("""\{\{(scene|characters|action|setting|lighting|camera)\}\}""")
    /** 锚点取段落末尾这么多字。 */
    private const val ANCHOR = 24

    /** 正文按行分段，空行不算。 */
    fun paragraphs(story: String): List<String> = story.lines().map(String::trim).filter(String::isNotEmpty)

    /** 段落的锚点：显示时找这段话，图插在它所在那一段后面。 */
    fun anchor(paragraph: String): String = paragraph.trim().takeLast(ANCHOR)

    /** 不同生图后端的提示词写法：每类一份完整的规则和示例，按 [PromptFamily] 选。 */
    fun guide(api: ImageApi): String = when (api.family) {
        PromptFamily.NOVELAI -> GUIDE_NAI
        PromptFamily.TAGS -> if (api == ImageApi.COMFYUI) GUIDE_SD + GUIDE_COMFY else GUIDE_SD
        PromptFamily.NATURAL -> if (api == ImageApi.GEMINI) GUIDE_NATURAL + GUIDE_GEMINI else GUIDE_NATURAL + GUIDE_OPENAI
    }

    private val GUIDE_NAI = """
        |后端是 NovelAI（V4 / V4.5 / V5，按 danbooru 标签训练）。
        |- 全用英文 danbooru 标签，小写、逗号分隔，标签里的空格保留（long hair，不写 long_hair）。不写句子。
        |- scene 只写画面整体：人数（1girl / 2girls / 1girl, 1boy / no humans）放最前，再写构图和景别（cowboy shot, from above, close-up）、场景、时间、光照、氛围。
        |- 人物分开写在 characters 里，一行一个：每人只写自己——发型发色、眼睛、服装、表情、动作、朝向；用 girl / boy，不写 1girl。
        |  人物之间的动作用 source# / target# / mutual# 前缀标明谁对谁，例如甲 source#hug、乙 target#hug。
        |- 位置：中心x,y 取 0.1 / 0.3 / 0.5 / 0.7 / 0.9 这几档（x 左到右，y 上到下）；两个人一般 0.3,0.5 和 0.7,0.5。都不确定就留空，让 NovelAI 自己排。
        |- 强调用花括号，每层约 ×1.05：{smile}、{{red eyes}}；减弱用方括号：[background]。需要精确时写 1.3::glowing eyes:: 或 0.7::crowd::，别超过 1.5。
        |- 不写质量词（masterpiece 之类），出图时会按模型版本自动加；负面也有预设，negative 只写这张图特有的要避免的东西。
        |- 不支持 LoRA，不要写 <lora:…>。
        |示例：
        |scene: 2girls, cowboy shot, rooftop, night, city lights, wind, cinematic lighting
        |characters:
        |白鸟|girl, silver hair, long hair, red eyes, school uniform, smile, looking at viewer, source#holding hands|crying|0.3,0.5
        |新人|girl, blonde hair, twintails, maid, blush, target#holding hands||0.7,0.5
        """.trimMargin()

    private val GUIDE_SD = """
        |后端是 Stable Diffusion（SD WebUI / ComfyUI，SDXL、Illustrious、Pony 一类按标签训练的模型）。
        |- 英文 danbooru 标签，逗号分隔，越靠前权重越高：人数和主体 → 外貌服装 → 动作表情 → 场景 → 光照 → 镜头。
        |- 人物没有单独的栏：characters 里每人一行照写，会按顺序拼进正向；两人以上时每人的特征写全，避免串色。
        |- 强调写 (tag:1.2)，减弱写 (tag:0.8)，范围 0.5~1.5；(tag) 等于 ×1.1。花括号对 SD 无效，不要用。
        |- 想用 LoRA 就写 <lora:文件名:权重>，例如 <lora:detail_tweaker:0.6>，权重 0.3~1.0；只写卡设定里给过的 LoRA，不要编文件名。
        |- 画风模板里已经有质量词，scene 里不用再写；negative 只写这张图特有的（例如 extra arms, bad hands 这类易错点）。
        |示例：
        |scene: 2girls, cowboy shot, rooftop, night, city lights, (wind:1.2), cinematic lighting
        |characters:
        |白鸟|silver hair, long hair, red eyes, school uniform, smile, holding hands
        |新人|blonde hair, twintails, maid, blush, holding hands
        """.trimMargin()

    private val GUIDE_COMFY = """
        |
        |ComfyUI：玩家自己的工作流可能另有节点，这里只管写好正向和负面；分辨率和种子由插图设置决定，不写进提示词。
        """.trimMargin()

    private val GUIDE_NATURAL = """
        |后端是自然语言生图模型，读的是句子不是标签。
        |- scene 用 2~4 句完整的英文描述画面：谁在哪里、在做什么、表情和姿态、环境细节、光线和时间、镜头角度和景别。具体胜过形容词堆砌（"rain drips from the brim of her hat" 好过 "beautiful rain"）。
        |- 人物在 characters 里也写成句子，每人一行，写清外貌、服装和动作，名字照抄卡设定；多人时写清谁在左谁在右、谁对谁做了什么。
        |- 不写标签、不写权重括号、不写 LoRA，不写 masterpiece / best quality 这类词，也不要写负面清单式的长串；negative 一般留空。
        |- 画风模板会作为整体风格接在前面，scene 里不用再描述画风。
        |- 内容要含蓄：亲密、暴力的场面写成氛围和情绪（a tense standoff, a quiet embrace），不写露骨细节，否则会被服务拒绝。
        |示例：
        |scene: Two girls stand on a windy rooftop at night, holding hands against the glow of the city below. Their hair and skirts whip sideways in the wind. Seen from a low angle, framed from the knees up.
        |characters:
        |白鸟|A girl with long silver hair and red eyes in a navy school uniform, smiling softly at the viewer.
        |新人|A girl with blonde twintails in a black-and-white maid dress, blushing and looking away.
        """.trimMargin()

    private val GUIDE_OPENAI = """
        |
        |OpenAI（gpt-image / DALL·E）：尺寸只有方图、横图、竖图几档，按插图设置的宽高比就近取；画面里要出现的文字用英文引号写明，否则不要出现文字。
        """.trimMargin()

    private val GUIDE_GEMINI = """
        |
        |Gemini：宽高比按插图设置取；它会把描述理解成一整段创作要求，第一句就写清主体和动作，细节放后面。
        """.trimMargin()

    /**
     * 解析 draw_image 的参数。characters 是多行文字，每行「名字|提示词|负面词|x,y」，后两项可空；
     * 用文字而不是数组参数，是因为有的接口不收没写 items 的数组。
     */
    fun shot(args: JsonObject, total: Int): Shot {
        fun text(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val after = (args["after"] as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull()?.toInt()
            ?: throw IllegalArgumentException("缺 after")
        if (after !in 1..total) throw IllegalArgumentException("after 应在 1~$total")
        val scene = text("scene").ifEmpty { throw IllegalArgumentException("缺 scene") }
        val figures = text("characters").lines().map(String::trim).filter(String::isNotEmpty).mapNotNull { line ->
            val parts = line.split('|').map(String::trim)
            val prompt = parts.getOrNull(1).orEmpty()
            if (parts[0].isEmpty() && prompt.isEmpty()) return@mapNotNull null
            val center = parts.getOrNull(3)?.split(',', '，')?.mapNotNull { it.trim().toDoubleOrNull()?.coerceIn(0.0, 1.0) }
            Figure(parts[0], prompt.ifEmpty { parts[0] }, parts.getOrNull(2).orEmpty(), center?.getOrNull(0), center?.getOrNull(1))
        }
        return Shot(after, scene, figures, text("negative"), text("title"), text("size"))
    }

    /**
     * 拼成最终提示词：分三段：前置正面 + 画面要点（人物、动作、场景）+ 后置正面。模板里写了 {{characters}} 这类占位符的，
     * 按玩家排的位置插，不再自动补一段——老模板和自己排过版的都照这个走。
     */
    fun compose(shot: Shot, style: Style, api: ImageApi): Composed {
        val figures = shot.figures
        val variant = style.variant(api.family)
        val negative = listOf(variant.negative, shot.negative).filter(String::isNotBlank).joinToString(", ")
        val prefix = variant.positive
        val suffix = variant.suffix.trim()
        val scene = shot.scene.trim()
        if (api.family == PromptFamily.NATURAL) {
            val people = figures.joinToString(" ") { figure ->
                val text = figure.prompt.trim().let { if (it.endsWith('.')) it else "$it." }
                if (figure.name.isBlank() || text.contains(figure.name)) text else "${figure.name}: $text"
            }
            val template = prefix.ifBlank { "{{scene}}" }
            val placed = SLOT.containsMatchIn(template) || SLOT.containsMatchIn(suffix)
            val filled = fillNatural(template, scene, people)
            val positive = if (placed) sentences(filled, fillNatural(suffix, scene, people))
            else sentences(template.trim(), sentences(scene, people), fillNatural(suffix, scene, people))
            return Composed(polished(positive, style, api.family), polished(negative, style, api.family), emptyList())
        }
        val separate = api.family == PromptFamily.NOVELAI
        val people = if (separate) "" else figures.joinToString(", ") { it.prompt }
        val placed = SLOT.containsMatchIn(prefix) || SLOT.containsMatchIn(suffix)
        val positive = if (placed) tags(fillTags(prefix, people, scene) + ", " + fillTags(suffix, people, scene))
        else tags(listOf(fillTags(prefix, people, scene), listOf(people, scene).filter(String::isNotBlank).joinToString(", "), fillTags(suffix, people, scene))
            .filter(String::isNotBlank).joinToString(", "))
        val captions = if (separate) figures.map { Caption(it.prompt, it.uc, it.x, it.y) } else emptyList()
        return Composed(polished(positive, style, api.family), polished(negative, style, api.family), captions)
    }

    /** 拼好之后的收尾：先按玩家的替换规则改，再按开关去重和抹标点。自然语言是句子，不做去重。 */
    private fun polished(text: String, style: Style, family: PromptFamily): String {
        val replaced = PromptSyntax.replace(text, style.replace)
        return if (style.clean && family != PromptFamily.NATURAL) PromptSyntax.dedupe(replaced) else replaced
    }

    /** 前置、画面、后置里可能都写了占位符，各自填一次。 */
    private fun fillTags(template: String, people: String, scene: String): String = template
        .replace("{{characters}}", people)
        .replace("{{scene}}", scene)
        .replace("{{action}}", if ("{{scene}}" in template) "" else scene)
        .replace(Regex("""\{\{(setting|lighting|camera)\}\}"""), "")

    /** 逗号类的收尾：把空位、连逗号和首尾逗号抹干净。 */
    private fun tags(text: String): String = text
        .replace(Regex("\\s*,\\s*"), ", ")
        .replace(Regex("(, ){2,}"), ", ")
        .trim().trim(',').trim()

    private fun fillNatural(template: String, scene: String, people: String): String = template
        .replace("{{scene}}", scene)
        .replace("{{action}}", if ("{{scene}}" in template) "" else scene)
        .replace("{{characters}}", people)
        .replace(Regex("""\{\{\w+\}\}"""), "")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()

    /** 自然语言按句子接：各自收掉句号，中间加一个空格。 */
    private fun sentences(vararg parts: String): String = parts.map { it.trim().trimEnd('.') }.filter(String::isNotBlank)
        .joinToString(". ") + "."

    data class Composed(val positive: String, val negative: String, val captions: List<Caption>)

    fun agentTask(
        cardName: String,
        context: String,
        paragraphs: List<String>,
        userName: String,
        api: ImageApi,
        style: Style,
        hint: String? = null,
        /** 插图阶段开着的 Skill（内置没关的 + 用户勾的）；空就用内置默认的挑镜头文案。 */
        entries: List<StagePresets.Entry> = emptyList(),
        /** 本卡指引（已按开关过滤）。 */
        guidance: String? = null,
    ) = buildString {
        val count = style.shots.coerceIn(1, MAX_SHOTS)
        val skills = StagePresets.block(entries.filter { it.appliesTo(api.family) })?.replace("{{count}}", count.toString())
        append("给下面这一楼正文配图，每个瞬间调一次 draw_image，一楼最多 $count 张。\n")
        append("after 是图插在第几段之后（就插在那个瞬间所在的段落后面）；characters 每行一个人物：名字|提示词|负面词|中心x,y，后两项可空。\n")
        if (skills == null) append(PICK.replace("{{count}}", count.toString())).append('\n')
        else append("怎么挑瞬间、怎么写提示词按下面的【插图 Skill】；画完回复「完成」。\n\n【插图 Skill】\n").append(skills).append('\n')
        guidance?.takeIf { it.isNotBlank() }?.let { append("\n【本卡指引】\n").append(it.trim()).append('\n') }
        append('\n')
        append("【提示词写法】\n").append(guide(api)).append('\n')
        if (style.autoSize) append("【尺寸】按画面自己定，draw_image 的 size 填 $AUTO_SIZES。\n")
        append("【画风模板】").append(style.name).append("：").append(style.variant(api.family).positive.replace(Regex("""\{\{\w+\}\}"""), "…")).append('\n')
        hint?.let { append("【指定画面】\n").append(it.trim()).append('\n') }
        append("\n【卡】").append(cardName).append("\n【玩家】").append(userName).append("\n【卡设定】\n").append(context)
        append("\n\n【正文】\n")
        paragraphs.forEachIndexed { index, paragraph -> append(index + 1).append(". ").append(paragraph).append('\n') }
    }

    /** 内置默认的挑镜头文案（也是内置 Skill「挑镜头」的内容）；{{count}} 换成一楼最多几张。 */
    const val PICK = "挑最精彩、最有画面感的 1~{{count}} 个瞬间；平淡的纯过渡可以不画，但这一楼有人物出场时至少保一张能认出主要人物的镜头。" +
        "同一个人物在每张图里的外观、名字写法保持一致，外观以卡设定和记录表为准。" +
        "只画这一楼真实发生的事，不画正文没出现的人和物；不写画师名；不画露骨或血腥的内容。画完回复「完成」。"

    /** 让插图模型自己定尺寸时的几档（横、方、竖）。 */
    val AUTO_SIZES = "1024x1024 / 1216x832 / 832x1216"

    /** 提示词里有中文（玩家在指定画面里写了中文）才需要翻译。 */
    fun needsTranslation(text: String): Boolean = text.any { it.code in 0x3400..0x9FFF || it.code in 0xF900..0xFAFF }

    /** 把中文提示词翻成英文的任务：只出英文，不加解释。 */
    fun translateTask(text: String) = buildString {
        append("把下面的生图提示词翻成英文，保留原有的逗号分隔、权重括号和花括号写法，不要解释、不要加引号，只输出英文提示词本身。\n\n")
        append(text)
    }

    /** 生图服务以内容原因拒绝后，让文字模型改写一次提示词的任务。 */
    fun rewriteTask(prompt: String, api: ImageApi, reason: String) = buildString {
        append("下面这段生图提示词被生图服务以内容原因拒绝了（").append(reason.take(200)).append("）。\n")
        append("改写成同一个画面、但能通过审核的版本：保留人物、场景、构图和画风，把可能被判为露骨、暴力或涉及未成年人的描述改成含蓄的氛围和情绪描写；")
        append("不要解释，只输出改写后的提示词本身。\n\n【写法】\n").append(guide(api)).append("\n\n【原提示词】\n").append(prompt)
    }

    /** 图文交错的一块：一段正文，或一张图。 */
    sealed interface Piece<out T> {
        data class Part(val segment: CardRegex.Segment) : Piece<Nothing>
        data class Picture<T>(val image: T) : Piece<T>
    }

    /**
     * 把挂了锚点的图拼进显示的正文：锚点所在那一行后面切开插图。卡的正则可能改过显示的字，找不到全句就退到末尾几个字；
     * 还找不到的图原样返回，由界面放在楼尾。
     */
    fun <T> weave(segments: List<CardRegex.Segment>, images: List<Pair<String, T>>): Pair<List<Piece<T>>, List<T>> {
        val pending = images.toMutableList()
        val out = mutableListOf<Piece<T>>()
        for (segment in segments) {
            if (segment !is CardRegex.Segment.Text || pending.isEmpty()) { out += Piece.Part(segment); continue }
            var text = segment.text
            // 每张图在这段文字里的切点；同一处的多张按原顺序。
            val cuts = pending.mapNotNull { image ->
                val anchor = image.first.trim()
                val hit = listOf(anchor, anchor.takeLast(ANCHOR / 2)).filter { it.length >= 4 }.firstNotNullOfOrNull { key ->
                    text.indexOf(key).takeIf { it >= 0 }?.let { it + key.length }
                } ?: return@mapNotNull null
                val end = text.indexOf('\n', hit).let { if (it < 0) text.length else it }
                end to image
            }.sortedBy { it.first }
            var start = 0
            for ((end, image) in cuts) {
                text.substring(start, end).trim('\n').takeIf(String::isNotBlank)?.let { out += Piece.Part(CardRegex.Segment.Text(it)) }
                out += Piece.Picture(image.second)
                pending.remove(image)
                start = end
            }
            text = text.substring(start).trim('\n')
            if (text.isNotBlank()) out += Piece.Part(CardRegex.Segment.Text(text))
        }
        return out to pending.map { it.second }
    }
}
