package dev.gorp.app.chat

/**
 * 几千楼 / 几十万字的对话里找一段旧剧情：只靠 SQL 的 LIKE 全表扫。
 * 这里只放几件纯逻辑的事——把用户输入转成安全的 LIKE 模式、把命中位置切出来、把库里存的原文收敛成屏幕上那段文字。
 */
object FloorSearch {
    /** 一次最多回多少条：再多也找不到，列表反而卡。 */
    const val LIMIT = 60

    /** 关键词里这些字符对 LIKE 有特殊含义，不转义的话一个 "%" 会把整局都搜出来。 */
    fun escape(query: String): String = query
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")

    /** 排序用的 `<details>`、面板用的 `<div>` 这些标签本身不是正文。 */
    private val TAG = Regex("<[^<>]{1,400}>")

    /** 表格、面板里的制表和换行在片段里是一格空白，不要留成一串。 */
    private val SPACES = Regex("[ \\t\\u00a0]{2,}")

    /**
     * 库里存的是原文：思维链、选项、备忘、变量协议块、HTML 标签都在。
     * 检索要的是屏幕上真能读到的那段字——先走显示侧同一条 [CardRegex.shown] 链去掉隐藏块和协议块，
     * 再把剩下的标签换成空白、压平空白。判定命中与生成片段都走这里，
     * 否则「搜正文」会搜出一堆本来就不显示的内容。
     *
     * 卡正则脚本要按卡查，检索这一层拿不到，所以传空脚本：脚本注入的可见文字不进索引，
     * 但协议块、隐藏块不再混进索引，和显示侧一致。
     */
    fun visible(text: String): String = CardRegex.shown(text)
        .replace(TAG, " ")
        .replace(SPACES, " ")
        .trim()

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
