package dev.gorp.app.ui.chat

/**
 * 构思原文按块拆开显示：`<recall>…</recall>`、`<plan>…</plan>` 这类块各成一段，块名做小标题；
 * 块外的散文字单独成段（没有标题）。纯 Kotlin，便于 JVM 单测。
 */
object PlanSections {
    data class Section(val title: String?, val text: String)

    /** 常见块名的中文小标题；没列到的直接用块名。 */
    private val TITLES = mapOf("recall" to "召回", "plan" to "构思", "think" to "思考", "thinking" to "思考", "outline" to "大纲")

    private val BLOCK = Regex("<([A-Za-z][\\w-]*)>([\\s\\S]*?)</\\1>")

    /** 段首模型留下的「：；」之类的标点残渣去掉。 */
    private val LEADING = Regex("^[\\s：；:;，,、]+")

    fun split(raw: String): List<Section> {
        val out = mutableListOf<Section>()
        var at = 0
        fun loose(text: String) {
            val clean = clean(text)
            if (clean.isNotEmpty()) out += Section(null, clean)
        }
        for (match in BLOCK.findAll(raw)) {
            loose(raw.substring(at, match.range.first))
            val name = match.groupValues[1]
            out += Section(TITLES[name.lowercase()] ?: name, clean(match.groupValues[2]))
            at = match.range.last + 1
        }
        loose(raw.substring(at))
        return out
    }

    private fun clean(text: String): String = LEADING.replace(text.trim(), "").trim()
}
