package dev.gorp.app.chat

import dev.gorp.app.data.image.Caption
import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.ImageClient
import dev.gorp.app.data.image.ImageConfig
import dev.gorp.app.data.image.Illustrations
import dev.gorp.app.data.image.Record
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
    /** 画风模板：正负向描述都按顺序拼，占位符是 {{scene}} 一类。 */
    @kotlinx.serialization.Serializable
    data class Style(
        val name: String = "默认",
        val positive: String = POSITIVE,
        val negative: String = NEGATIVE,
    ) {
        companion object {
            /** 通用二次元插画风格（st-chatu8 的写法：先质量词，再镜头和构图，避免具体画师名）。 */
            const val POSITIVE = "masterpiece, best quality, very aesthetic, absurdres, illustration, {{characters}}, {{action}}, " +
                "{{setting}}, {{lighting}}, detailed background, cinematic lighting, depth of field, {{camera}}"
            const val NEGATIVE = "lowres, bad anatomy, bad hands, text, error, missing fingers, extra digit, fewer digits, " +
                "cropped, worst quality, low quality, normal quality, jpeg artifacts, signature, watermark, username, blurry, " +
                "nsfw, nude, child, loli"
        }
    }

    /** 可选的画风模板：内置几套，玩家在插图设置里另存的排在后面，同名时玩家的优先。 */
    object Styles {
        val builtIn: List<Style> = listOf(
            Style(),
            Style(
                "厚涂",
                "masterpiece, best quality, painterly, thick impasto, semi-realistic, {{characters}}, {{action}}, {{setting}}, " +
                    "{{lighting}}, dramatic lighting, rich colors, textured brushstrokes, {{camera}}",
            ),
            Style(
                "水彩",
                "masterpiece, best quality, watercolor, traditional media, soft edges, pastel colors, {{characters}}, {{action}}, " +
                    "{{setting}}, {{lighting}}, paper texture, {{camera}}",
            ),
            Style(
                "写实",
                "photorealistic, highly detailed, realistic skin texture, {{characters}}, {{action}}, {{setting}}, {{lighting}}, " +
                    "natural lighting, sharp focus, {{camera}}",
                "cartoon, anime, illustration, painting, lowres, bad anatomy, bad hands, deformed, text, watermark, signature, " +
                    "blurry, worst quality, low quality, nsfw, nude, child",
            ),
            Style(
                "像素",
                "pixel art, 16-bit, retro game style, limited palette, {{characters}}, {{action}}, {{setting}}, {{lighting}}, {{camera}}",
                "blurry, smooth shading, photorealistic, text, watermark, signature, worst quality, low quality, nsfw, nude, child",
            ),
        )

        fun all(custom: List<Style>): List<Style> = custom + builtIn.filter { style -> custom.none { it.name == style.name } }

        fun resolve(name: String?, custom: List<Style> = emptyList()): Style = all(custom).firstOrNull { it.name == name } ?: Style()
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

    /** 一个人物：名字（外貌库的键）、提示词、负面词、画面中心。 */
    data class Figure(val name: String, val prompt: String, val uc: String = "", val x: Double? = null, val y: Double? = null)

    /** agent 要画的一张：插在第 [after] 段（从 1 数）后面。 */
    data class Shot(val after: Int, val scene: String, val figures: List<Figure> = emptyList(), val negative: String = "", val title: String = "")

    /** 一楼最多画几张。 */
    const val MAX_PER_FLOOR = 2

    /** 今天（本地时间）还能画几张；[budget] 为 0 不限，返回 [MAX_PER_FLOOR]。 */
    fun budgetLeft(createdAt: List<Long>, budget: Int, now: Long = System.currentTimeMillis(), zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Int {
        if (budget <= 0) return MAX_PER_FLOOR
        val day = (now + zone.getOffset(now)) / DAY
        val used = createdAt.count { (it + zone.getOffset(it)) / DAY == day }
        return (budget - used).coerceAtLeast(0)
    }

    private const val DAY = 24L * 60 * 60 * 1000

    /** 同一组人物（名字排序后）得到同一个种子；没有人物就随机。 */
    fun seed(figures: List<Figure>): Long? =
        figures.map { it.name.trim() }.filter(String::isNotEmpty).sorted().takeIf { it.isNotEmpty() }
            ?.joinToString("|")?.let { (it.hashCode().toLong() and 0x7fffffff) }
    /** 锚点取段落末尾这么多字。 */
    private const val ANCHOR = 24

    /** 正文按行分段，空行不算。 */
    fun paragraphs(story: String): List<String> = story.lines().map(String::trim).filter(String::isNotEmpty)

    /** 段落的锚点：显示时找这段话，图插在它所在那一段后面。 */
    fun anchor(paragraph: String): String = paragraph.trim().takeLast(ANCHOR)

    private fun isNatural(api: ImageApi) = api == ImageApi.OPENAI || api == ImageApi.GEMINI

    /** 不同生图模型的提示词写法（对照 st-chatu8 的各模型适配）。 */
    fun guide(api: ImageApi): String = when (api) {
        ImageApi.NOVELAI -> "NovelAI V4 以上：英文 danbooru 标签。scene 写人数（2girls / 1girl 1boy）、构图、景别、场景、光照、氛围；" +
            "人物分开写，每人只写自己的外貌、服装、表情、动作（用 girl / boy，不写 1girl），可以给画面中心 0~1。"
        ImageApi.SD_WEBUI, ImageApi.COMFYUI -> "Stable Diffusion：英文 danbooru 标签，逗号分隔，重要的放前面。scene 写人数、构图、景别、场景、光照；人物写外貌、服装、表情、动作。"
        ImageApi.OPENAI, ImageApi.GEMINI -> "自然语言模型：用一段英文完整描述画面（人物外貌、动作、场景、光线、镜头、画风），不要堆标签。人物也写成句子。"
    }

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
        return Shot(after, scene, figures, text("negative"), text("title"))
    }

    /**
     * 拼成最终提示词：外貌库里有的人物换成库里的外貌词（同一个人每张图一样），新人物记下来交给上层存库。
     * 标签类模型套画风模板，NovelAI 的人物走分角色栏；自然语言模型直接用 scene 加人物描述。
     */
    fun compose(shot: Shot, style: Style, api: ImageApi, library: Map<String, String>): Composed {
        val learned = linkedMapOf<String, String>()
        val figures = shot.figures.map { figure ->
            val known = library[figure.name]
            if (known == null && figure.name.isNotBlank() && figure.prompt != figure.name) learned[figure.name] = figure.prompt
            figure.copy(prompt = known ?: figure.prompt)
        }
        val negative = listOf(style.negative, shot.negative).filter(String::isNotBlank).joinToString(", ")
        if (isNatural(api)) {
            val positive = (listOf(shot.scene) + figures.map { "${it.name}: ${it.prompt}".trimStart(':', ' ') }).joinToString(" ")
            return Composed(positive, negative, emptyList(), learned)
        }
        val separate = api == ImageApi.NOVELAI
        val people = if (separate) "" else figures.joinToString(", ") { it.prompt }
        val template = style.positive
        val positive = template
            .replace("{{characters}}", people)
            .replace("{{scene}}", shot.scene)
            .replace("{{action}}", if ("{{scene}}" in template) "" else shot.scene)
            .replace(Regex("""\{\{(setting|lighting|camera)\}\}"""), "")
            .replace(Regex("\\s*,\\s*"), ", ")
            .replace(Regex("(, ){2,}"), ", ")
            .trim().trim(',').trim()
        val captions = if (separate) figures.map { Caption(it.prompt, it.uc, it.x, it.y) } else emptyList()
        return Composed(positive, negative, captions, learned)
    }

    data class Composed(val positive: String, val negative: String, val captions: List<Caption>, val learned: Map<String, String>)

    fun agentTask(
        cardName: String,
        context: String,
        paragraphs: List<String>,
        userName: String,
        api: ImageApi,
        style: Style,
        appearances: Map<String, String>,
        hint: String? = null,
    ) = buildString {
        append("给下面这一楼正文配图：挑最精彩、最有画面感的 1~$MAX_PER_FLOOR 个瞬间（宁缺毋滥，平淡的过场一张也可以不画），每个瞬间调一次 draw_image。\n")
        append("after 是图插在第几段之后（就插在那个瞬间所在的段落后面）；characters 每行一个人物：名字|提示词|负面词|中心x,y，后两项可空。\n")
        append("只画这一楼真实发生的事，人物外观以卡设定为准，不画正文没出现的人和物；不写画师名；不画露骨或血腥的内容。画完回复「完成」。\n\n")
        append("【提示词写法】\n").append(guide(api)).append('\n')
        append("【画风模板】").append(style.name).append("：").append(style.positive.replace(Regex("""\{\{\w+\}\}"""), "…")).append('\n')
        if (appearances.isNotEmpty()) {
            append("【角色外貌库（这些人物名字照抄，外貌会自动套用）】\n")
            appearances.forEach { (name, look) -> append(name).append(": ").append(look).append('\n') }
        }
        hint?.let { append("【指定画面】\n").append(it.trim()).append('\n') }
        append("\n【卡】").append(cardName).append("\n【玩家】").append(userName).append("\n【卡设定】\n").append(context)
        append("\n\n【正文】\n")
        paragraphs.forEachIndexed { index, paragraph -> append(index + 1).append(". ").append(paragraph).append('\n') }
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
