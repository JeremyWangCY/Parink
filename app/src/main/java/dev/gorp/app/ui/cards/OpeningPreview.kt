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

    /**
     * 对话列表的一行预览，和正文同一套处理：解实体 → 宏（{{user}}/{{char}} 等，由 [render] 给）→ 去协议块和标签。
     * 替换后还剩下的宏（模型照抄的 {{person}} 之类）不删：像在指玩家的换成 [user]，其余换成 [char]，句子才读得通；
     * 带参数的函数宏（{{getvar::x}} 之类）本来就不出字，去掉。
     */
    fun line(raw: String, user: String = "", char: String = "", render: (String) -> String = { it }): String =
        plain(LEFT_MACRO.replace(render(raw)) { leftover(it.value, user, char) })

    private fun leftover(macro: String, user: String, char: String): String {
        val name = macro.removePrefix("{{").removeSuffix("}}").trim().lowercase()
        if (name.isEmpty() || ':' in name) return ""
        return if (PLAYER.any { it in name }) user.ifBlank { char } else char.ifBlank { user }
    }

    /** 楼层之间、楼号和正文之间的分隔符（对话列表查询用 char(30) / char(31) 拼最近几楼）。 */
    const val FLOOR_SEP = '\u001e'
    const val SEQ_SEP = '\u001f'

    /** 把查询拼好的最近几楼拆开，新的在前。没有楼号的整段当成一楼。 */
    fun floors(joined: String): List<String> = joined.split(FLOOR_SEP).filter { it.isNotEmpty() }.map { part ->
        val at = part.indexOf(SEQ_SEP)
        if (at < 0) Int.MAX_VALUE to part else (part.substring(0, at).trim().toIntOrNull() ?: 0) to part.substring(at + 1)
    }.sortedByDescending { it.first }.map { it.second }

    /**
     * 对话列表的一行：从最近一楼往前找第一条有正文的楼层（只有思考 / 前端标签的楼跳过）。
     * 都没有正文时退回最近一楼的标签名，再没有就是「…」。
     */
    fun chatLine(joined: String, user: String = "", char: String = "", render: (String) -> String = { it }): String {
        val list = floors(joined)
        list.forEach { floor -> line(floor, user, char, render).takeIf { it.isNotEmpty() }?.let { return it } }
        return list.firstOrNull()?.let { TAG_NAME.find(unescape(it))?.let { m -> "<${m.groupValues[1]}>" } } ?: "…"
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
     * 大预览的渲染源：先跑卡的显示正则（很多开场白的 HTML 面板是正则替换出来的），
     * 去掉变量协议块，再用统一标签取正文。调用方把结果交给 [CardRegex.segments] 拆段渲染。
     * 不跑模板 / 变量结算 / 脚本层，纯字符串变换，预览零副作用。
     */
    fun renderSource(
        raw: String,
        scripts: List<CardRegex.Script>,
        render: (String) -> String = { it },
    ): String =
        // 宏要在显示正则之前跑，和真实开局一致（先 macros.render 再进渲染管线）。
        Tags.content(Mvu.strip(CardRegex.apply(render(raw), scripts, user = false, depth = 0, display = true)))

    private val ENTITIES = mapOf("&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&#x27;" to "'", "&nbsp;" to " ")
    private val ENTITY = Regex("&(?:lt|gt|quot|#39|#x27|nbsp);", RegexOption.IGNORE_CASE)
    // 字符类里的花括号也要转义：ICU（Android）不接受裸的 { }，见 RegexPortabilityTest。
    private val LEFT_MACRO = Regex("\\{\\{[^\\{\\}]*\\}\\}")
    private val HTML_TAG = Regex("<[^>]*>")
    private val TAG_NAME = Regex("</?([\\w-]+)")
    /** 宏名里含这些字的当成指玩家。 */
    private val PLAYER = listOf("user", "person", "player", "persona", "you", "玩家", "主角", "你")
    private val SPACES = Regex("\\s+")
}
