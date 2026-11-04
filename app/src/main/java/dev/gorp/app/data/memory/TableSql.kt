package dev.gorp.app.data.memory

/**
 * 填表用的 SQL 子集，够执行 TavernDB 模板那类写法：
 * INSERT [OR REPLACE | OR IGNORE] INTO / REPLACE INTO …VALUES（可多行），UPDATE … SET … WHERE，DELETE FROM … WHERE；
 * WHERE 只认 `列 = 值`、`列 IN (…)`、`列 IS [NOT] NULL` 用 AND 连起来。
 * 逐条执行，出错的那条整条不生效并记下原因，其余照常；约束查 NOT NULL、UNIQUE 和 row_id 的行数上限。
 */
object TableSql {
    class Applied(val data: TableData, val failures: List<String>, val changed: Int)

    fun apply(sheets: List<Sheet>, data: TableData, sql: String): Applied {
        val schemas = sheets.associate { it.schema.table.lowercase() to it.schema }
        val tables = data.toMutableMap()
        val failures = mutableListOf<String>()
        var changed = 0
        for (statement in split(sql)) {
            try {
                val tokens = Lexer(statement).tokens()
                if (tokens.isEmpty()) continue
                val parser = Parser(tokens)
                val name = parser.table()
                val schema = schemas[name.lowercase()] ?: throw IllegalArgumentException("没有表 $name")
                val before = tables[schema.table].orEmpty()
                val after = parser.execute(schema, before)
                check(schema, after)
                tables[schema.table] = after
                changed++
            } catch (e: IllegalArgumentException) {
                failures += "${statement.trim().take(80)} → ${e.message}"
            }
        }
        return Applied(tables, failures, changed)
    }

    /**
     * 只按约束校验一遍现有表格，不改动内容。手改单元格存表前过一遍：
     * NOT NULL 为空、UNIQUE 重复、row_id 越界或行数超限都会被拦下。返回逐表原因，空列表表示合法。
     */
    fun validate(sheets: List<Sheet>, data: TableData): List<String> {
        val failures = mutableListOf<String>()
        for (sheet in sheets) {
            val schema = sheet.schema
            try {
                check(schema, data[schema.table].orEmpty())
            } catch (e: IllegalArgumentException) {
                failures += "${schema.label}：${e.message}"
            }
        }
        return failures
    }

    /** 按分号切语句，引号里的分号不算。 */
    fun split(sql: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            when {
                quote != null -> {
                    current.append(c)
                    if (c == quote) {
                        if (i + 1 < sql.length && sql[i + 1] == quote) { current.append(quote); i++ } else quote = null
                    }
                }
                c == '\'' || c == '"' || c == '`' -> { quote = c; current.append(c) }
                c == '-' && sql.startsWith("--", i) -> { while (i < sql.length && sql[i] != '\n') i++; continue }
                c == ';' -> { out += current.toString(); current.clear() }
                else -> current.append(c)
            }
            i++
        }
        out += current.toString()
        return out.filter { it.isNotBlank() }
    }

    private fun check(schema: Schema, rows: List<Row>) {
        schema.maxRows?.let { max ->
            if (rows.size > max) throw IllegalArgumentException("${schema.label}最多 $max 行")
            rows.forEach { row -> if ((row[ROW_ID]?.toIntOrNull() ?: 0) !in 1..max) throw IllegalArgumentException("${schema.label}的 row_id 只能是 1-$max") }
        }
        for (column in schema.columns) {
            if (column.name == ROW_ID) continue
            if (column.notNull && rows.any { it[column.name] == null }) throw IllegalArgumentException("${column.name}（${column.label}）不能为空")
            if (column.unique) {
                val values = rows.mapNotNull { it[column.name] }
                values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull()
                    ?.let { throw IllegalArgumentException("${column.name}=$it 已存在，应改用 UPDATE") }
            }
        }
    }

    private sealed interface Token {
        data class Word(val text: String) : Token
        data class Value(val text: String?) : Token
        data class Symbol(val char: Char) : Token
    }

    private class Lexer(val text: String) {
        fun tokens(): List<Token> {
            val out = mutableListOf<Token>()
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c.isWhitespace() -> i++
                    c == '\'' -> {
                        val value = StringBuilder()
                        i++
                        while (true) {
                            if (i >= text.length) throw IllegalArgumentException("引号没闭合")
                            if (text[i] == '\'') {
                                if (i + 1 < text.length && text[i + 1] == '\'') { value.append('\''); i += 2; continue }
                                i++; break
                            }
                            value.append(text[i]); i++
                        }
                        out += Token.Value(value.toString())
                    }
                    c == '"' || c == '`' -> {
                        val end = text.indexOf(c, i + 1).takeIf { it > 0 } ?: throw IllegalArgumentException("引号没闭合")
                        out += Token.Word(text.substring(i + 1, end)); i = end + 1
                    }
                    c.isDigit() || (c == '-' && i + 1 < text.length && text[i + 1].isDigit()) -> {
                        val start = i
                        i++
                        while (i < text.length && (text[i].isDigit() || text[i] == '.')) i++
                        out += Token.Value(text.substring(start, i))
                    }
                    c.isLetter() || c == '_' -> {
                        val start = i
                        while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                        val word = text.substring(start, i)
                        out += if (word.equals("NULL", ignoreCase = true)) Token.Value(null) else Token.Word(word)
                    }
                    c == '!' && text.startsWith("!=", i) -> { out += Token.Symbol('≠'); i += 2 }
                    c == '<' && text.startsWith("<>", i) -> { out += Token.Symbol('≠'); i += 2 }
                    else -> { out += Token.Symbol(c); i++ }
                }
            }
            return out
        }
    }

    private class Parser(val tokens: List<Token>) {
        var at = 0
        val verb: String
        var mode = ""

        init {
            verb = word().uppercase()
            when (verb) {
                "INSERT" -> {
                    if (keyword("OR")) mode = word().uppercase()
                    expect("INTO")
                }
                "REPLACE" -> { mode = "REPLACE"; expect("INTO") }
                "DELETE" -> expect("FROM")
                "UPDATE" -> {}
                else -> throw IllegalArgumentException("不支持 $verb")
            }
        }

        fun table(): String = word()

        fun execute(schema: Schema, rows: List<Row>): List<Row> = when (verb) {
            "UPDATE" -> update(schema, rows)
            "DELETE" -> {
                val where = where(schema)
                val kept = rows.filterNot(where)
                if (kept.size == rows.size) throw IllegalArgumentException("没有匹配的行")
                kept
            }
            else -> insert(schema, rows)
        }

        private fun insert(schema: Schema, rows: List<Row>): List<Row> {
            val columns = if (symbol('(')) list { column(schema) } else schema.columns.map { it.name }
            expect("VALUES")
            val result = rows.toMutableList()
            do {
                if (!symbol('(')) throw IllegalArgumentException("VALUES 后要括号")
                val values = list { value() }
                if (values.size != columns.size) throw IllegalArgumentException("列数 ${columns.size} 和值数 ${values.size} 不一致")
                val given = columns.zip(values).mapNotNull { (column, value) -> value?.let { column to it } }.toMap()
                val id = given[ROW_ID] ?: ((result.maxOfOrNull { it[ROW_ID]?.toIntOrNull() ?: 0 } ?: 0) + 1).toString()
                val row = given + (ROW_ID to id)
                val clash = result.filter { old ->
                    old[ROW_ID] == id || schema.columns.any { it.unique && it.name != ROW_ID && row[it.name] != null && old[it.name] == row[it.name] }
                }
                when {
                    clash.isEmpty() -> result += row
                    mode == "REPLACE" -> { val index = result.indexOf(clash.first()); result.removeAll(clash); result.add(index.coerceAtMost(result.size), row) }
                    mode == "IGNORE" -> {}
                    else -> throw IllegalArgumentException("行已存在（row_id 或唯一列重复），应改用 UPDATE")
                }
            } while (symbol(','))
            return result.sortedBy { it[ROW_ID]?.toIntOrNull() ?: Int.MAX_VALUE }
        }

        private fun update(schema: Schema, rows: List<Row>): List<Row> {
            expect("SET")
            val sets = mutableMapOf<String, String?>()
            do {
                val column = column(schema)
                if (!symbol('=')) throw IllegalArgumentException("SET 后要 列=值")
                sets[column] = value()
            } while (symbol(','))
            val where = where(schema)
            var hit = 0
            val result = rows.map { row ->
                if (!where(row)) row else {
                    hit++
                    sets.entries.fold(row) { acc, (key, value) -> if (value == null) acc - key else acc + (key to value) }
                }
            }
            if (hit == 0) throw IllegalArgumentException("没有匹配的行，新行应 INSERT")
            return result
        }

        private fun where(schema: Schema): (Row) -> Boolean {
            if (!keyword("WHERE")) {
                if (at < tokens.size) throw IllegalArgumentException("多余的内容")
                return { true }
            }
            val terms = mutableListOf<(Row) -> Boolean>()
            do {
                val column = column(schema)
                terms += when {
                    symbol('=') -> value().let { v -> { row: Row -> same(row[column], v) } }
                    symbol('≠') -> value().let { v -> { row: Row -> !same(row[column], v) } }
                    keyword("IN") -> {
                        if (!symbol('(')) throw IllegalArgumentException("IN 后要括号")
                        val values = list { value() }
                        val match: (Row) -> Boolean = { row -> values.any { same(row[column], it) } }
                        match
                    }
                    keyword("IS") -> {
                        val not = keyword("NOT")
                        if (value() != null) throw IllegalArgumentException("IS 后只能是 NULL")
                        val match: (Row) -> Boolean = { row -> (row[column] == null) != not }
                        match
                    }
                    else -> throw IllegalArgumentException("WHERE 只支持 =、!=、IN、IS NULL")
                }
            } while (keyword("AND"))
            if (at < tokens.size) throw IllegalArgumentException("WHERE 里不支持 OR 或其他写法")
            return { row -> terms.all { it(row) } }
        }

        private fun same(stored: String?, given: String?): Boolean {
            if (stored == null || given == null) return stored == given
            if (stored == given) return true
            val a = stored.toDoubleOrNull()
            val b = given.toDoubleOrNull()
            return a != null && b != null && a == b
        }

        private fun column(schema: Schema): String {
            val name = word()
            return schema.column(name)?.name ?: throw IllegalArgumentException("${schema.table} 没有列 $name")
        }

        private fun value(): String? = when (val token = tokens.getOrNull(at++)) {
            is Token.Value -> token.text
            else -> throw IllegalArgumentException("这里应是值")
        }

        private fun <T> list(item: () -> T): List<T> {
            val out = mutableListOf<T>()
            do out += item() while (symbol(','))
            if (!symbol(')')) throw IllegalArgumentException("括号没闭合")
            return out
        }

        private fun word(): String = (tokens.getOrNull(at++) as? Token.Word)?.text ?: throw IllegalArgumentException("语句不完整")

        private fun keyword(text: String): Boolean {
            val token = tokens.getOrNull(at)
            if (token is Token.Word && token.text.equals(text, ignoreCase = true)) { at++; return true }
            return false
        }

        private fun expect(text: String) { if (!keyword(text)) throw IllegalArgumentException("缺 $text") }

        private fun symbol(char: Char): Boolean {
            if ((tokens.getOrNull(at) as? Token.Symbol)?.char == char) { at++; return true }
            return false
        }
    }
}
