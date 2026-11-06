package dev.gorp.app.data.memory

/**
 * 填表的 SQL 执行：每次开一个内存 SQLite（[TableDb]），按 ddl 建表（CHECK / UNIQUE / NOT NULL / DEFAULT 全部生效），
 * 载入当前快照，逐条执行模型的 SQL，最后导出回 [TableData]。持久格式仍是按楼层的 JSON 快照，SQLite 只当执行引擎。
 * 逐条执行：每条自成一个事务，出错的那条整条回滚并记下原因（SQLite 原话），其余照常。
 * 只接受 INSERT [OR …] / REPLACE / UPDATE / DELETE；UPDATE、DELETE 一行都没匹配上也算错（多半是主键写错了，该 INSERT）。
 * note 里的 `{[sql "SELECT …"]}` 宏由 [expand] 换成查询结果。
 */
object TableSql {
    class Applied(val data: TableData, val failures: List<String>, val changed: Int, val warnings: List<String> = emptyList())

    /** App 里是 Android 自带的 SQLite；JVM 单测里换成 sqlite-jdbc 的实现（测试源码里的 JdbcSqlDriver，按名字找）。 */
    @Volatile
    var driver: SqlDriver = defaultDriver()

    private fun defaultDriver(): SqlDriver {
        if (System.getProperty("java.vm.name").orEmpty().contains("Dalvik", ignoreCase = true)) return AndroidSqlDriver
        return runCatching { Class.forName("dev.gorp.app.data.memory.JdbcSqlDriver").getField("INSTANCE").get(null) as SqlDriver }
            .getOrDefault(AndroidSqlDriver)
    }

    private val WRITES = setOf("INSERT", "REPLACE", "UPDATE", "DELETE")

    fun apply(sheets: List<Sheet>, data: TableData, sql: String): Applied {
        val statements = split(sql)
        if (statements.isEmpty()) return Applied(data, emptyList(), 0)
        val failures = mutableListOf<String>()
        var changed = 0
        val tables = data.toMutableMap()
        return TableDb(driver.open()).use { db ->
            val schemas = sheets.mapNotNull { db.create(it) }
            val loading = schemas.flatMap { schema -> db.load(schema, data[schema.table].orEmpty(), checks = false).map { "${schema.label}载入时丢了一行：$it" } }
            val before = schemas.associate { it.table to db.export(it) }
            for (statement in statements) {
                val verb = Regex("""^\s*(\w+)""").find(statement)?.groupValues?.get(1)?.uppercase().orEmpty()
                try {
                    if (verb !in WRITES) throw SqlException("不支持 $verb，填表只能用 INSERT / UPDATE / DELETE")
                    val rows = db.execute(statement)
                    if (rows == 0 && verb == "UPDATE") throw SqlException("没有匹配的行，新行应 INSERT")
                    if (rows == 0 && verb == "DELETE") throw SqlException("没有匹配的行")
                    changed++
                } catch (e: SqlException) {
                    failures += "${statement.trim().take(80)} → ${e.message}"
                }
            }
            // 没变的表原样留着旧快照（不因类型归一化之类的细节改写）。
            schemas.forEach { schema ->
                val after = db.export(schema)
                if (after != before[schema.table]) tables[schema.table] = after
            }
            Applied(tables, failures, changed, db.warnings + loading)
        }
    }

    /**
     * 只按约束校验一遍现有表格，不改动内容。手改单元格存表前过一遍：
     * NOT NULL 为空、UNIQUE 重复、CHECK 不过、row_id 越界或行数超限都会被拦下。返回逐表原因，空列表表示合法。
     */
    fun validate(sheets: List<Sheet>, data: TableData): List<String> {
        val failures = mutableListOf<String>()
        TableDb(driver.open()).use { db ->
            for (sheet in sheets) {
                val schema = db.create(sheet) ?: continue
                db.load(schema, data[schema.table].orEmpty(), checks = true).forEach { failures += "${schema.label}：$it" }
                db.limit(schema)?.let { failures += it }
            }
        }
        return failures
    }

    /**
     * 建表语句在 SQLite 里能不能原样用、note 里的查询宏能不能跑：返回警告（降级去掉的 CHECK、查询失败），空表示都行。
     * 给初始化工作台的 check_sheet 和程序检查用。
     */
    fun check(sheets: List<Sheet>): List<String> {
        val warnings = mutableListOf<String>()
        TableDb(driver.open()).use { db ->
            sheets.forEach { db.create(it) }
            warnings += db.warnings
            db.readOnly()
            sheets.forEach { sheet ->
                MACRO.findAll(sheet.note + "\n" + sheet.examples).forEach { match ->
                    val result = runMacro(db, unescape(match.groupValues[1]))
                    if (result.startsWith(FAILED)) warnings += "「${sheet.name}」规则里的查询$result"
                }
            }
        }
        return warnings
    }

    /** `{[sql "SELECT …"]}`：TavernDB 模板 note 里的查询宏，双引号里是 SQL，里面的双引号写作 \"。 */
    private val MACRO = Regex("""\{\[sql\s+"((?:[^"\\]|\\.)*)"\s*\]\}""", RegexOption.IGNORE_CASE)
    private const val FAILED = "（查询失败："

    /**
     * 把 [texts] 里的查询宏换成查询结果：每行一行、列之间用「 | 」、带表头。只允许 SELECT 和 WITH…SELECT，
     * 别的语句和出错的查询在原处写「（查询失败：原因）」，不抛异常。查询能看到 [sheets] 的表和 [data] 里其余的表。
     * 一次调用只开一个库，没有宏就不开。
     */
    fun expand(texts: List<String>, sheets: List<Sheet>, data: TableData): List<String> {
        if (texts.none { MACRO.containsMatchIn(it) }) return texts
        return try {
            TableDb(driver.open()).use { db ->
                sheets.forEach { sheet -> db.create(sheet)?.let { db.load(it, data[it.table].orEmpty(), checks = false) } }
                data.forEach { (table, rows) ->
                    if (sheets.none { runCatching { it.schema.table.equals(table, ignoreCase = true) }.getOrDefault(false) }) {
                        runCatching { db.load(db.createLoose(table, rows), rows, checks = false) }
                    }
                }
                db.readOnly()
                texts.map { text -> MACRO.replace(text) { runMacro(db, unescape(it.groupValues[1])) } }
            }
        } catch (e: SqlException) {
            texts.map { text -> MACRO.replace(text) { "$FAILED${e.message}）" } }
        }
    }

    fun expand(text: String, sheets: List<Sheet>, data: TableData): String = expand(listOf(text), sheets, data).single()

    private fun runMacro(db: TableDb, sql: String): String {
        val statements = split(sql)
        val verb = statements.firstOrNull()?.let { Regex("""^\s*\(*\s*(\w+)""").find(it)?.groupValues?.get(1)?.uppercase() }.orEmpty()
        if (statements.size != 1) return "${FAILED}宏里只能有一条查询）"
        if (verb != "SELECT" && verb != "WITH") return "${FAILED}只允许 SELECT 或 WITH…SELECT，不能执行 ${verb.ifBlank { "空语句" }}）"
        return try {
            val result = db.query(statements.single())
            val lines = listOf(result.columns.joinToString(" | ")) +
                result.rows.map { row -> row.joinToString(" | ") { it.orEmpty().replace('\n', ' ') } }
            (if (result.rows.isEmpty()) lines + "（无结果）" else lines).joinToString("\n")
        } catch (e: SqlException) {
            "$FAILED${e.message}）"
        }
    }

    private fun unescape(sql: String) = sql.replace(Regex("""\\(.)""")) { it.groupValues[1] }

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
}
