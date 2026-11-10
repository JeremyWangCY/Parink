package dev.gorp.app.chat

/**
 * 构思的「记忆召回」：构思在 `<recall>` 里写这一轮牵涉的过往事件和人物，
 * 如 `<recall>AM0003（理由）, AM0011（理由）; 沈知遥, 档案室</recall>`：分号前是纪要的编码索引，分号后是表格行的名字或别名，几条都行，也可以一条没有。
 * 程序按表格条目（[TableLights]）核对，认不出的丢掉并记日志；认出来的算本轮触发的绿灯，和关键词命中的同一行只注入一次。
 */
object Recall {
    /** 构思写的一项：[key] 是编码或名字，[why] 是括号里的理由。 */
    data class Pick(val key: String, val why: String)

    /** 认出来的一项。 */
    data class Item(val key: String, val why: String, val entry: TableLights.Entry)

    data class Result(val items: List<Item>, val unknown: List<String>) {
        /** 要单独注入的：已经是蓝灯常驻的不重复给。 */
        val green get() = items.filter { it.entry.light == TableLights.Light.GREEN }
        val ids get() = green.map { it.entry.id }.toSet()
    }

    private val TAG = Regex("""<recall>([\s\S]*?)(?:</recall>|$)""", RegexOption.IGNORE_CASE)
    private val NONE = setOf("无", "没有", "none", "null", "-", "—")
    /** 模型常在块首留一个「：」再写分号（`<recall>：; 名字</recall>`），这一截不是一项。 */
    private val LEADING = Regex("""^[\s：；:;，,、]+""")

    /** 构思回复里 `<recall>` 的内容；没有就是 null。 */
    fun tag(reply: String): String? = TAG.find(reply)?.groupValues?.get(1)?.trim()

    /** 去掉 `<recall>` 块，剩下的构思给正文看。 */
    fun strip(text: String): String = text.replace(TAG, "").trim()

    /** 拆成一项项：逗号、顿号、分号、换行都算分隔，括号里的理由不拆。 */
    fun parse(raw: String?): List<Pick> {
        if (raw.isNullOrBlank()) return emptyList()
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        for (c in raw) {
            when {
                c == '（' || c == '(' -> { depth++; current.append(c) }
                c == '）' || c == ')' -> { depth = (depth - 1).coerceAtLeast(0); current.append(c) }
                depth == 0 && c in SEPARATORS -> { parts += current.toString(); current.clear() }
                else -> current.append(c)
            }
        }
        parts += current.toString()
        return parts.mapNotNull { part ->
            val text = LEADING.replace(part.trim(), "")
            val open = text.indexOfFirst { it == '（' || it == '(' }
            val key = (if (open >= 0) text.substring(0, open) else text).trim().trim('「', '」', '"', '“', '”', '【', '】', '：', ':').trim()
            val why = if (open >= 0) text.substring(open + 1).trimEnd().removeSuffix("）").removeSuffix(")").trim() else ""
            key.takeIf { it.isNotEmpty() && it.lowercase() !in NONE }?.let { Pick(it, why) }
        }.distinctBy { it.key }
    }

    /** 显示用：一项一行，前面加「· 」，理由放括号里；段首的「：;」之类分隔符残渣自然就没了。 */
    fun lines(raw: String?): String = parse(raw).joinToString("\n") { "· " + it.key + it.why.takeIf(String::isNotEmpty)?.let { why -> "（$why）" }.orEmpty() }

    /** 按表格条目核对：编码索引、名字、别名都行；同一行写了两次只算一次。 */
    fun resolve(picks: List<Pick>, entries: List<TableLights.Entry>): Result {
        val items = mutableListOf<Item>()
        val unknown = mutableListOf<String>()
        picks.forEach { pick ->
            val entry = TableLights.find(entries, pick.key)
            when {
                entry == null -> unknown += pick.key
                items.none { it.entry.id == entry.id } -> items += Item(pick.key, pick.why, entry)
            }
        }
        return Result(items, unknown)
    }

    /**
     * 召回的日志一行：构思没写 `<recall>`、写了空的、认出几条（和认不出的）。[on] 为 false（没有按行的表格，
     * 提示词里也没要求写）时 null。
     */
    fun report(on: Boolean, raw: String?, result: Result): String? = when {
        !on -> null
        raw == null -> "构思没写 <recall>"
        result.items.isEmpty() && result.unknown.isEmpty() -> "构思召回为空"
        else -> "构思召回 ${result.items.size} 条：" + result.items.joinToString("、") { it.key }.ifEmpty { "（无）" } +
            result.unknown.takeIf { it.isNotEmpty() }?.joinToString("、", "；认不出：").orEmpty()
    }

    /** 从构思的整段回复里取 `<recall>` 再认表格行。 */
    fun of(reply: String?, entries: List<TableLights.Entry>): Result = resolve(parse(reply?.let(::tag)), entries)

    /** [Stages.planned] 已经把 `<recall>` 的内文剥出来了（[Stages.Planned.recall]），直接认，不要再找一次标签。 */
    fun of(planned: Stages.Planned?, entries: List<TableLights.Entry>): Result = resolve(parse(planned?.recall), entries)

    /** 给正文的一段：构思挑出来的记忆全文，按表合并。没有就是 null。 */
    fun note(result: Result): String? = TableLights.render(result.green.map { it.entry })?.let { "【相关记忆】下面这些是构思挑出来的相关记忆，是既定事实，自然地用上，别复述。\n$it" }

    private val SEPARATORS = setOf(',', '，', '、', ';', '；', '\n')
}
