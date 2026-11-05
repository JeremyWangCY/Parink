package dev.gorp.app.data.memory

/**
 * 一次填表 / 校验 / 宏查询用的内存库：按 ddl 建表 → 载入 [TableData] → 执行 → 导出回 [TableData]。用完即关。
 */
internal class TableDb(private val db: SqlDb) : AutoCloseable {
    /** 建表时的降级警告（ddl 里 SQLite 不认的 CHECK 被去掉等），给初始化工作台和日志看。 */
    val warnings = mutableListOf<String>()

    /** 实际建成的表：表名小写 → 结构。 */
    private val tables = linkedMapOf<String, Schema>()

    fun has(schema: Schema) = schema.table.lowercase() in tables

    /**
     * 按 ddl 建表，CHECK / UNIQUE / NOT NULL / DEFAULT 全部生效。SQLite 不认整条 ddl 时降级：
     * 先去掉全部 CHECK 试，能建就再把 CHECK 一条条加回来，只丢掉加回去会失败的那几条；
     * 连去掉 CHECK 都建不了，就按解析出的列建一张只有 NOT NULL / UNIQUE 的表。表本身不因此不可用。
     */
    fun create(sheet: Sheet): Schema? {
        val schema = runCatching { sheet.schema }.getOrElse {
            warnings += "「${sheet.name}」建表语句解析不了，跳过：${it.message}"
            return null
        }
        if (has(schema)) return schema
        val ddl = TableSql.split(DdlParser.repairCommas(sheet.ddl)).firstOrNull()?.trim().orEmpty()
        val full = attempt(ddl, schema.table, keep = true)
        if (full == null) return created(schema)
        val checks = checkSpans(ddl)
        val bare = if (checks.isEmpty()) full else attempt(without(ddl, checks), schema.table)
        if (bare == null) {
            val kept = mutableListOf<IntRange>()
            val dropped = mutableListOf<String>()
            for (check in checks) {
                val error = attempt(without(ddl, checks - (kept + listOf(check)).toSet()), schema.table)
                if (error == null) kept += check else dropped += "${ddl.substring(check.first, check.last + 1).squash()}（$error）"
            }
            if (attempt(without(ddl, checks - kept.toSet()), schema.table, keep = true) == null) {
                warnings += "「${sheet.name}」有 ${dropped.size} 条 CHECK SQLite 不认，已去掉后建表：" + dropped.joinToString("；")
                return created(schema)
            }
        }
        val loose = attempt(looseDdl(schema), schema.table, keep = true)
        if (loose != null) {
            warnings += "「${sheet.name}」建表语句 SQLite 不认（$full），按列重建也失败（$loose），这张表这次不可用"
            return null
        }
        warnings += "「${sheet.name}」建表语句 SQLite 不认（$full），改按解析出的列建表，CHECK 约束都不生效"
        return created(schema)
    }

    /** 没有 ddl 的表（数据里有、这次没给结构）：按行里出现过的列建一张无约束的表，只供查询。 */
    fun createLoose(table: String, rows: List<Row>): Schema {
        tables[table.lowercase()]?.let { return it }
        val columns = (listOf(ROW_ID) + rows.flatMap { it.keys }).distinct()
        exec("CREATE TABLE ${q(table)} (" + columns.joinToString(", ") { if (it == ROW_ID) "${q(it)} INTEGER PRIMARY KEY" else q(it) } + ")")
        return created(Schema(table, table, columns.map { Schema.Column(it, it, false, false, it == ROW_ID) }, null))
    }

    /**
     * 载入现有行，返回载入失败的原因（那一行不进库）。[checks] 为 false 时不查 CHECK：
     * 旧快照是在 CHECK 不生效时写的，可能有不合规的值，不能因此丢行；之后的语句照样受 CHECK 约束。
     */
    fun load(schema: Schema, rows: List<Row>, checks: Boolean): List<String> {
        val failures = mutableListOf<String>()
        if (!checks) exec("PRAGMA ignore_check_constraints = 1")
        try {
            rows.forEachIndexed { i, row ->
                val values = row.mapNotNull { (key, value) -> schema.column(key)?.let { it.name to value } }
                if (values.isEmpty()) return@forEachIndexed
                try {
                    db.run(
                        "INSERT INTO ${q(schema.table)} (${values.joinToString(", ") { q(it.first) }}) VALUES (${values.joinToString(", ") { "?" }})",
                        values.map { it.second },
                    )
                } catch (e: SqlException) {
                    failures += "第 ${i + 1} 行（row_id=${row[ROW_ID] ?: "空"}）${e.message}"
                }
            }
            fixRowIds(schema)
        } finally {
            if (!checks) exec("PRAGMA ignore_check_constraints = 0")
        }
        return failures
    }

    /** 一条模型的增删改，自成一个事务：出错（含 row_id 补号后超限）整条回滚。返回改动行数。 */
    fun execute(statement: String): Int = db.transaction {
        val changed = db.run(statement)
        tables.values.forEach { schema ->
            fixRowIds(schema)
            limit(schema)?.let { throw SqlException(it) }
        }
        changed
    }

    /** 只读查询；[readOnly] 时先打开 query_only，任何写入都会被 SQLite 拒绝。 */
    fun query(sql: String): SqlResult = db.query(sql)

    fun readOnly() = exec("PRAGMA query_only = 1")

    fun export(schema: Schema): List<Row> {
        val result = db.query("SELECT * FROM ${q(schema.table)} ORDER BY ${q(ROW_ID)}")
        val names = result.columns.map { schema.column(it)?.name ?: it }
        return result.rows.map { values -> names.zip(values).mapNotNull { (name, value) -> value?.let { name to it } }.toMap() }
    }

    /**
     * 行数上限的兜底检查：ddl 里 row_id 的 CHECK 正常时 SQLite 自己会拦，这里管的是那条 CHECK 被降级去掉的情况。
     */
    fun limit(schema: Schema): String? {
        val max = schema.maxRows ?: return null
        val (count, low, high) = db.query("SELECT COUNT(*), MIN(${q(ROW_ID)}), MAX(${q(ROW_ID)}) FROM ${q(schema.table)}").rows.single()
        if ((count?.toIntOrNull() ?: 0) > max) return "${schema.label}最多 $max 行"
        if (count != "0" && ((low?.toIntOrNull() ?: 0) < 1 || (high?.toIntOrNull() ?: Int.MAX_VALUE) > max)) return "${schema.label}的 row_id 只能是 1-$max"
        return null
    }

    override fun close() = db.close()

    /** 没写 row_id 的行按「现有最大 + 1」补号：row_id 是 INTEGER PRIMARY KEY 时 SQLite 自己就这么做，这里管不是的情况。 */
    private fun fixRowIds(schema: Schema) {
        val table = q(schema.table)
        // WITHOUT ROWID 的表没有 rowid；那种表 row_id 只能是主键，本来就不会空。
        val missing = try {
            db.query("SELECT rowid FROM $table WHERE ${q(ROW_ID)} IS NULL ORDER BY rowid").rows
        } catch (e: SqlException) {
            return
        }
        missing.forEach { (rowid) ->
            db.run("UPDATE $table SET ${q(ROW_ID)} = (SELECT COALESCE(MAX(${q(ROW_ID)}), 0) + 1 FROM $table) WHERE rowid = ?", listOf(rowid?.toLong()))
        }
    }

    private fun created(schema: Schema): Schema {
        tables[schema.table.lowercase()] = schema
        return schema
    }

    private fun exec(sql: String) = db.exec(sql)

    /** 试建一次，返回 SQLite 的报错，能建返回 null；不 [keep] 就建完再删掉。 */
    private fun attempt(ddl: String, table: String, keep: Boolean = false): String? = try {
        db.exec(ddl)
        if (!keep) db.exec("DROP TABLE IF EXISTS ${q(table)}")
        null
    } catch (e: SqlException) {
        e.message ?: "未知错误"
    }

    private fun looseDdl(schema: Schema) = "CREATE TABLE ${q(schema.table)} (" + schema.columns.joinToString(", ") { column ->
        q(column.name) + (if (column.integer) " INTEGER" else " TEXT") +
            when {
                column.name == ROW_ID -> " PRIMARY KEY"
                else -> (if (column.notNull) " NOT NULL" else "") + (if (column.unique) " UNIQUE" else "")
            }
    } + ")"

    private fun String.squash() = replace(Regex("""\s+"""), " ").trim().let { if (it.length > 80) it.take(80) + "…" else it }

    companion object {
        fun q(name: String) = "\"" + name.replace("\"", "\"\"") + "\""

        private val CHECK = Regex("""\b(?:CONSTRAINT\s+(?:"[^"]*"|`[^`]*`|\w+)\s+)?CHECK\s*\(""", RegexOption.IGNORE_CASE)

        /** ddl 里每条 CHECK（含前面的 CONSTRAINT 名）的范围，括号按嵌套和引号配对。 */
        fun checkSpans(ddl: String): List<IntRange> {
            val spans = mutableListOf<IntRange>()
            var from = 0
            while (true) {
                val match = CHECK.find(ddl, from) ?: break
                if (inQuote(ddl, match.range.first)) { from = match.range.last + 1; continue }
                var depth = 0
                var quote: Char? = null
                var end = -1
                var i = match.range.last
                while (i < ddl.length) {
                    val c = ddl[i]
                    when {
                        quote != null -> if (c == quote) quote = null
                        c == '\'' || c == '"' || c == '`' -> quote = c
                        c == '(' -> depth++
                        c == ')' -> { depth--; if (depth == 0) { end = i; break } }
                    }
                    i++
                }
                if (end < 0) break
                spans += match.range.first..end
                from = end + 1
            }
            return spans
        }

        /** 去掉 [spans] 那几段，顺手清掉因此多出来的逗号（表级 CHECK 前面那个）。 */
        fun without(ddl: String, spans: Collection<IntRange>): String {
            if (spans.isEmpty()) return ddl
            val out = StringBuilder()
            var at = 0
            spans.sortedBy { it.first }.forEach { span ->
                out.append(ddl, at, span.first).append(' ')
                at = span.last + 1
            }
            out.append(ddl.substring(at))
            return out.toString()
                .replace(Regex(""",(\s*,)+"""), ",")
                .replace(Regex(""",\s*\)"""), ")")
                .replace(Regex("""\(\s*,"""), "(")
        }

        private fun inQuote(text: String, index: Int): Boolean {
            var quote: Char? = null
            for (i in 0 until index) {
                val c = text[i]
                if (quote != null) { if (c == quote) quote = null } else if (c == '\'' || c == '"' || c == '`') quote = c
            }
            return quote != null
        }
    }
}
