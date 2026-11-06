package dev.gorp.app.data.memory

/**
 * 读建表语句的结构（表名、列名、中文列名、NOT NULL / UNIQUE、row_id 行数上限），给提示词、界面和中文表头映射用；
 * 真正的约束执行交给 SQLite（[TableDb]）。
 *
 * 按 SQLite 的语法切：括号里的列定义按顶层逗号分段（引号、括号嵌套、多行 CHECK 都不会切错），所以
 * - 列名可以是中文或带引号（`"姓名"`、`` `名` ``、`[名]`），表名同理；
 * - 类型可以没有、可以是 VARCHAR(20) / BOOLEAN 这类，按 SQLite 的规则含 INT 的算整数；
 * - 每列的中文名取跟在它后面的 `-- 注释`（逗号之后同一行，或最后一列行尾）；独占一行的注释算下一列的备选。
 */
internal object DdlParser {
    private val HEAD = Regex(
        """CREATE\s+(?:TEMP(?:ORARY)?\s+)?TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?("(?:[^"]|"")+"|`[^`]+`|\[[^\]]+\]|[^\s(]+)\s*\(""",
        RegexOption.IGNORE_CASE,
    )
    private val NAME = Regex("""^("(?:[^"]|"")+"|`[^`]+`|\[[^\]]+\]|[^\s(),]+)""")
    private val CONSTRAINT_WORD = Regex("""\b(CONSTRAINT|PRIMARY|NOT|NULL|UNIQUE|CHECK|DEFAULT|COLLATE|REFERENCES|GENERATED|AS)\b""", RegexOption.IGNORE_CASE)
    private val NOT_NULL = Regex("""\bNOT\s+NULL\b""", RegexOption.IGNORE_CASE)
    private val UNIQUE = Regex("""\bUNIQUE\b""", RegexOption.IGNORE_CASE)
    private val SINGLE = Regex("""CHECK\s*\(\s*["`]?row_id["`]?\s*=\s*1\s*\)""", RegexOption.IGNORE_CASE)
    private val RANGE = Regex("""CHECK\s*\(\s*["`]?row_id["`]?\s+BETWEEN\s+1\s+AND\s+(\d+)\s*\)""", RegexOption.IGNORE_CASE)
    private val TABLE_UNIQUE = Regex("""^(?:CONSTRAINT\s+\S+\s+)?UNIQUE\s*\(\s*([^,()]+?)\s*\)""", RegexOption.IGNORE_CASE)
    private val KEYWORDS = setOf("PRIMARY", "UNIQUE", "CHECK", "FOREIGN", "CONSTRAINT")

    private class Piece(val text: String, var comment: String?)

    /**
     * 常见的手误：逗号写在了注释后面（`name TEXT -- 姓名,`），SQL 里那个逗号被注释掉了，整条 ddl 不成立。
     * 把这种行的逗号挪回注释前面；下一行就是右括号（最后一列）或代码本来就以逗号结尾时不动。
     */
    fun repairCommas(ddl: String): String {
        val lines = ddl.split('\n')
        var quote: Char? = null
        val code = lines.map { line ->
            var cut = -1
            var i = 0
            while (i < line.length) {
                val c = line[i]
                if (quote != null) { if (c == quote) quote = null }
                else if (c == '\'' || c == '"' || c == '`') quote = c
                else if (c == '-' && line.startsWith("--", i)) { cut = i; break }
                i++
            }
            cut
        }
        return lines.mapIndexed { index, line ->
            val cut = code[index]
            if (cut < 0) return@mapIndexed line
            val before = line.substring(0, cut).trimEnd()
            val comment = line.substring(cut + 2).trimEnd()
            val next = lines.drop(index + 1).map { it.substringBefore("--").trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            if (!comment.endsWith(",") || before.isBlank() || before.endsWith(",") || before.endsWith("(") || next.startsWith(")")) line
            else "$before, --" + comment.dropLast(1).trimEnd()
        }.joinToString("\n")
    }

    fun parse(source: String): Schema {
        val ddl = repairCommas(source)
        val head = HEAD.find(ddl) ?: throw IllegalArgumentException("不是建表语句")
        val table = unquote(head.groupValues[1])
        var tableComment: String? = null
        val pieces = mutableListOf<Piece>()
        val current = StringBuilder()
        var comment: String? = null
        var pending: String? = null // 独占一行的注释：留给下一列
        var newlineSinceComma = false
        var depth = 0
        var i = head.range.last + 1
        fun finish() {
            if (current.isNotBlank()) pieces += Piece(current.toString().trim(), comment ?: pending)
            current.clear(); comment = null; pending = null; newlineSinceComma = false
        }
        while (i < ddl.length) {
            val c = ddl[i]
            when {
                c == '\'' || c == '"' || c == '`' || c == '[' -> {
                    val close = if (c == '[') ']' else c
                    var j = i + 1
                    while (j < ddl.length) {
                        if (ddl[j] == close) { if (close != ']' && j + 1 < ddl.length && ddl[j + 1] == close) { j += 2; continue }; break }
                        j++
                    }
                    current.append(ddl, i, (j + 1).coerceAtMost(ddl.length)); i = j + 1; continue
                }
                c == '-' && ddl.startsWith("--", i) -> {
                    val end = ddl.indexOf('\n', i).let { if (it < 0) ddl.length else it }
                    val text = ddl.substring(i + 2, end).trim()
                    when {
                        current.isNotBlank() -> if (comment == null) comment = text
                        pieces.isEmpty() && depth == 0 -> if (tableComment == null) tableComment = text
                        !newlineSinceComma && pieces.isNotEmpty() -> if (pieces.last().comment == null) pieces.last().comment = text
                        else -> if (pending == null) pending = text
                    }
                    i = end; continue
                }
                c == '/' && ddl.startsWith("/*", i) -> {
                    i = ddl.indexOf("*/", i + 2).let { if (it < 0) ddl.length else it + 2 }; continue
                }
                c == '\n' -> { if (current.isBlank()) newlineSinceComma = true; current.append(' ') }
                c == '(' -> { depth++; current.append(c) }
                c == ')' -> if (depth == 0) { finish(); break } else { depth--; current.append(c) }
                c == ',' && depth == 0 -> { finish(); newlineSinceComma = false }
                else -> current.append(c)
            }
            i++
        }
        finish()

        var maxRows: Int? = null
        val tableUnique = mutableSetOf<String>()
        val columns = mutableListOf<Schema.Column>()
        for (piece in pieces) {
            val token = NAME.find(piece.text)?.value ?: continue
            if (!isQuoted(token) && token.uppercase() in KEYWORDS) {
                TABLE_UNIQUE.find(piece.text)?.let { tableUnique += unquote(it.groupValues[1]).lowercase() }
                if (piece.text.contains(ROW_ID, ignoreCase = true)) maxRows = limit(piece.text) ?: maxRows
                continue
            }
            val name = unquote(token)
            val rest = piece.text.substring(token.length)
            val type = CONSTRAINT_WORD.find(rest)?.let { rest.substring(0, it.range.first) } ?: rest
            val outside = stripParens(rest)
            if (name.equals(ROW_ID, ignoreCase = true)) maxRows = limit(rest) ?: maxRows
            columns += Schema.Column(
                name,
                piece.comment?.let(::label)?.ifBlank { null } ?: name,
                notNull = NOT_NULL.containsMatchIn(outside),
                unique = UNIQUE.containsMatchIn(outside),
                integer = type.uppercase().contains("INT"),
            )
        }
        val withUnique = columns.map { if (it.name.lowercase() in tableUnique) it.copy(unique = true) else it }
        if (withUnique.none { it.name.equals(ROW_ID, ignoreCase = true) }) throw IllegalArgumentException("$table 缺 row_id 列")
        return Schema(table, tableComment?.trim()?.ifBlank { null } ?: table, withUnique, maxRows)
    }

    /** 列注释到中文列名：取第一个逗号前（「行号，必须为 1」→「行号」）。 */
    private fun label(comment: String) = comment.trim().substringBefore('，').substringBefore(',').trim()

    private fun limit(text: String): Int? = if (SINGLE.containsMatchIn(text)) 1 else RANGE.find(text)?.groupValues?.get(1)?.toInt()

    private fun isQuoted(token: String) = token.first() in "\"`["

    fun unquote(token: String): String = when {
        token.length >= 2 && token.first() == '"' && token.last() == '"' -> token.substring(1, token.length - 1).replace("\"\"", "\"")
        token.length >= 2 && token.first() == '`' && token.last() == '`' -> token.substring(1, token.length - 1)
        token.length >= 2 && token.first() == '[' && token.last() == ']' -> token.substring(1, token.length - 1)
        else -> token
    }

    /** 去掉括号里的内容（CHECK(x IS NOT NULL) 里的 NOT NULL 不算列约束），引号里的括号不算。 */
    private fun stripParens(text: String): String {
        val out = StringBuilder()
        var depth = 0
        var quote: Char? = null
        for (c in text) {
            when {
                quote != null -> { if (c == quote) quote = null; if (depth == 0) out.append(c) }
                c == '\'' || c == '"' -> { quote = c; if (depth == 0) out.append(c) }
                c == '(' -> depth++
                c == ')' -> depth = (depth - 1).coerceAtLeast(0)
                depth == 0 -> out.append(c)
            }
        }
        return out.toString()
    }
}
