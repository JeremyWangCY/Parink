package dev.gorp.app.ui.cards

import dev.gorp.app.chat.CardRegex
import dev.gorp.app.chat.Mvu
import dev.gorp.app.chat.Tags

/**
 * 开场白预览文本的生成：纯 Kotlin，不依赖 Android，便于 JVM 单测。
 *
 * 去掉统一标签一律交给 [Tags.content]（有 <content> 取块内正文，没有就去掉 think/options 等块），
 * 不自己写去统一标签的正则；这里只负责去掉剩下的 HTML 标签、折叠空白、长文截断，
 * 以及给长开场白标出「这是摘要」。
 */
object OpeningPreview {
    /** 小卡片里正文最多留这么多字，超了截前 N 字加省略号。 */
    const val LIMIT = 240

    /** 正文超过这个字数算「长开场白」，小卡片上明确标出「预览 · 全文 N 字」。 */
    const val LONG = 4000

    /** 小卡片预览的结果。 */
    data class Result(
        /** 要显示在小卡片上的预览文字，保证非空。 */
        val text: String,
        /** 去标签后的正文全文字数。 */
        val fullLength: Int,
        /** 是否发生了截断。 */
        val truncated: Boolean,
        /** 是否是长开场白（需要标摘要）。 */
        val long: Boolean,
    ) {
        /** 摘要标记，只有长开场白才有，如「预览 · 全文 5234 字」。 */
        val badge: String? = if (long) "预览 · 全文 $fullLength 字" else null
    }

    /** 去掉变量协议块、统一标签取正文、把 HTML 标签换成空白、折叠多余空白。 */
    fun plain(raw: String): String {
        // 先解实体：有的楼层把标签存成 &lt;think&gt;，不解开就认不出是思考块，原样漏进预览。
        // Mvu.strip 去掉 <UpdateVariable>/<initvar>/<StatusPlaceHolderImpl/> 协议块（含内容）；
        // 统一标签（content/think/options/...）交给 Tags.content，不自己写正则。
        val content = Tags.content(Mvu.strip(unescape(raw)))
        return SPACES.replace(HTML_TAG.replace(content, " "), " ").trim()
    }

    /** 整段只有 think / 前端标签时的兜底：标签名是源码，不该给用户看。 */
    const val NO_BODY = "（无正文）"

    /**
     * 对话列表的一行预览，和正文同一套处理：解实体 → 宏（{{user}}/{{char}} 等，由 [render] 给）→ 去协议块和标签。
     * 替换后还剩下的宏分两种：人称 / 人名类（旧楼里模型照抄的 {{person}}）换成 [name]，没给就写「对方」，
     * 免得「沿着{{person}}的视线」被删成「沿着的视线」；其它模板语法不显示。
     */
    fun line(raw: String, name: String = "", render: (String) -> String = { it }): String {
        val who = name.ifBlank { "对方" }
        val body = LEFT_MACRO.replace(render(raw)) { match ->
            val key = match.value.removePrefix("{{").removeSuffix("}}").trim().lowercase()
            if (key in PERSON_MACROS) who else ""
        }
        return plain(body).ifEmpty { NO_BODY }
    }

    /** 常见 HTML 实体解回字符；&amp; 最后解，免得 &amp;lt; 被解两层。 */
    fun unescape(text: String): String {
        if ('&' !in text) return text
        return ENTITY.replace(text) { ENTITIES.getValue(it.value.lowercase()) }.replace("&amp;", "&")
    }

    /** 小卡片预览：正文前 [LIMIT] 字 + 「…」，长开场白带摘要标记。 */
    fun build(raw: String): Result {
        val body = plain(raw)
        val fullLength = body.length
        val truncated = fullLength > LIMIT
        val text = when {
            truncated -> body.take(LIMIT).trimEnd() + "…"
            body.isEmpty() -> "…"
            else -> body
        }
        return Result(text, fullLength, truncated, long = fullLength > LONG)
    }

    /**
     * 大预览的渲染源：和真实楼层走同一条 [CardRegex.shown] 显示链（卡正则 → 去协议块 → 统一标签拆包 / 隐藏），
     * 调用方把结果交给 [CardRegex.segments] 拆段渲染。以前这里用 [Tags.content] 只取 `<content>` 块，
     * 开场白正文之外的状态栏、选项会凭空不见，和真实楼层对不上。
     * 不跑模板 / 变量结算 / 脚本层，纯字符串变换，预览零副作用。
     */
    fun renderSource(
        raw: String,
        scripts: List<CardRegex.Script>,
        render: (String) -> String = { it },
    ): String {
        // 宏要在显示正则之前跑，和真实开局一致；卡正则的替换文本里也可能带 {{user}} 一类宏，
        // 不展开的话大预览会显示字面 {{user}}，而真实楼层显示主角名。
        val expanded = scripts.map { it.copy(replace = render(it.replace)) }
        return CardRegex.shown(render(raw), expanded)
    }

    private val ENTITIES = mapOf("&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&#x27;" to "'", "&nbsp;" to " ")
    private val ENTITY = Regex("&(?:lt|gt|quot|#39|#x27|nbsp);", RegexOption.IGNORE_CASE)
    // 字符类里的花括号也要转义：ICU（Android）不接受裸的 { }，见 RegexPortabilityTest。
    private val LEFT_MACRO = Regex("\\{\\{[^\\{\\}]*\\}\\}")
    private val PERSON_MACROS = setOf("person", "user", "char", "username", "user_name", "name", "persona")
    private val HTML_TAG = Regex("<[^>]*>")
    private val SPACES = Regex("\\s+")
}
