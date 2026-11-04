package dev.gorp.app.chat

/**
 * 几千楼 / 几十万字的对话里找一段旧剧情：只靠 SQL 的 LIKE 全表扫。
 * 这里只放两件纯逻辑的事——把用户输入转成安全的 LIKE 模式，以及把命中位置切出来。
 */
object FloorSearch {
    /** 一次最多回多少条：再多也找不到，列表反而卡。 */
    const val LIMIT = 60

    /** 关键词里这些字符对 LIKE 有特殊含义，不转义的话一个 "%" 会把整局都搜出来。 */
    fun escape(query: String): String = query
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")

    /**
     * 命中段前后各留一点上下文。SQL 那边已经按 instr 切过，这里只负责把换行压平和掐头去尾的省略号。
     */
    fun snippet(preview: String, query: String, size: Int = 120): String {
        val flat = preview.replace('\n', ' ').trim()
        if (flat.length <= size) return flat
        // 命中的词在段里靠后就往前挪，保证关键词本身留在可见范围。
        val at = flat.indexOf(query, ignoreCase = true).coerceAtLeast(0)
        val start = (at - size / 3).coerceIn(0, (flat.length - size).coerceAtLeast(0))
        val cut = flat.substring(start, (start + size).coerceAtMost(flat.length))
        return (if (start > 0) "…" else "") + cut + (if (start + size < flat.length) "…" else "")
    }
}
