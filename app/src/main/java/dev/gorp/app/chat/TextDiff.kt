package dev.gorp.app.chat

/** 按行比较两段文字（最长公共子序列），给改造前后对照用。 */
object TextDiff {
    enum class Kind { SAME, ADDED, REMOVED }

    data class Line(val kind: Kind, val text: String)

    /** 太长的文本不逐行比，免得 O(n·m) 卡住界面，直接整段删加。 */
    private const val MAX_LINES = 2000

    fun lines(before: String, after: String): List<Line> {
        val a = before.lines()
        val b = after.lines()
        if (before == after) return a.map { Line(Kind.SAME, it) }
        if (a.size * b.size > MAX_LINES * MAX_LINES / 4) return a.map { Line(Kind.REMOVED, it) } + b.map { Line(Kind.ADDED, it) }
        val table = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            table[i][j] = if (a[i] == b[j]) table[i + 1][j + 1] + 1 else maxOf(table[i + 1][j], table[i][j + 1])
        }
        val out = mutableListOf<Line>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) when {
            a[i] == b[j] -> { out += Line(Kind.SAME, a[i]); i++; j++ }
            table[i + 1][j] >= table[i][j + 1] -> out += Line(Kind.REMOVED, a[i++])
            else -> out += Line(Kind.ADDED, b[j++])
        }
        while (i < a.size) out += Line(Kind.REMOVED, a[i++])
        while (j < b.size) out += Line(Kind.ADDED, b[j++])
        return out
    }

    /** 只留改动和前后各 [context] 行，中间省略处给 null。 */
    fun hunks(lines: List<Line>, context: Int = 1): List<Line?> {
        val keep = BooleanArray(lines.size)
        lines.forEachIndexed { index, line ->
            if (line.kind != Kind.SAME) for (k in (index - context).coerceAtLeast(0)..(index + context).coerceAtMost(lines.lastIndex)) keep[k] = true
        }
        val out = mutableListOf<Line?>()
        lines.forEachIndexed { index, line ->
            if (keep[index]) out += line else if (out.isEmpty() || out.last() != null) out += null
        }
        return out.dropLastWhile { it == null }
    }
}
