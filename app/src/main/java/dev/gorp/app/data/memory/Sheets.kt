package dev.gorp.app.data.memory

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** 一行：列名 → 值，NULL 不存。总带 row_id。 */
typealias Row = Map<String, String>

/** 全部表的当前内容：建表名 → 行。 */
typealias TableData = Map<String, List<Row>>

/**
 * 一张记录表，结构沿用 TavernDB（shujuku）模板：建表语句定列和约束，[note] 是填表规则，[examples] 是 SQL 示例。
 * [periodic] 的表（如纪要）定期更新：按 [frequency]（默认 5 层）由填表一并写，其余层不动；[keyed] 的表按行触发：平时只注入 [index] 列做索引，
 * 某行的主键在最近的正文里出现时才注入整行，像世界书条目一样省上下文。
 */
@Serializable
data class Sheet(
    val name: String,
    val ddl: String,
    val note: String = "",
    val examples: String = "",
    val periodic: Boolean = false,
    /** 每几层更新一次；0 是没指定（定期更新的表按 5，其余按 1，见 [dev.gorp.app.chat.TableSchedule]）。 */
    val frequency: Int = 0,
    val keyed: Boolean = false,
    val index: List<String> = emptyList(),
    /** 模板 exportConfig 的蓝灯 / 绿灯设置；旧数据没有时按 [keyed]、[index] 推（见 TableLights）。 */
    val export: SheetExport? = null,
    /**
     * 模板里的中文表头（TavernDB 的 content 第一行），按位置对应 ddl 的列；和 ddl 列注释对不上时以它为准。
     * 列数对不上（ddl 改过、表头没跟着改）就不用，退回 ddl 的 `-- 注释`。
     */
    val headers: List<String> = emptyList(),
) {
    val schema: Schema by lazy { Schema.parse(ddl).labelled(headers) }
}

/**
 * 从建表语句读出的结构。[Column.name] 是 SQL 里的列名（数据 [Row] 的键），[Column.label] 是中文表头（提示词、界面、
 * 索引列和骰子表按它认列）。[maxRows] 来自 row_id 的 CHECK（=1 或 BETWEEN 1 AND n）。解析见 [DdlParser]。
 */
data class Schema(val table: String, val label: String, val columns: List<Column>, val maxRows: Int?) {
    data class Column(val name: String, val label: String, val notNull: Boolean, val unique: Boolean, val integer: Boolean)

    fun column(name: String) = columns.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** 按中文表头找列，找不到再按列名找。 */
    fun columnByLabel(label: String) = columns.firstOrNull { it.label == label.trim() } ?: column(label.trim())

    /** 按行触发时用来匹配正文的列：第一个 UNIQUE 文本列，没有就第一个文本列。看得到别的表时用 [name]。 */
    val key: Column? get() = columns.firstOrNull { it.unique && !it.integer } ?: columns.firstOrNull { it.name != ROW_ID && !it.integer }

    /**
     * 指向别的表的列：和 [others] 里另一张表的 [key] 同列名或同表头（地图元素表的 location_name 指的是地点表那一行）。
     * name、title、「名称」这类通用名不算：几张表各自都叫 name 时，说的是各自那一行。
     */
    fun references(others: List<Schema>): List<Column> {
        val refs = others.filter { it.table != table }.mapNotNull { it.key }
        return columns.filter { column ->
            refs.any { ref ->
                (ref.name.equals(column.name, ignoreCase = true) && column.name.lowercase() !in GENERIC_NAMES) ||
                    (ref.label == column.label && column.label.trim() !in NAME_LABELS)
            }
        }
    }

    /**
     * 这一行自己的名字（进世界书的标题、按行触发的主关键词）。文本列按这个顺序排：UNIQUE；像名字（*_name、*名称、名字、标题）
     * 且和表名对得上的（element_name ↔ map_elements、元素名称 ↔ 地图元素）；像名字的；最后其余的。
     * 指向别的表的列（[references]）在同一档里排后面。给了 [rows] 且不止一行时，跳过值有重复的候选
     * （五行都写「活动室」的那列是「在哪」，不是「叫什么」）。
     */
    fun name(others: List<Schema> = emptyList(), rows: List<Row> = emptyList()): Column? {
        val text = columns.filter { it.name != ROW_ID && !it.integer }
        if (text.isEmpty()) return null
        val refs = references(others).map { it.name }.toSet()
        fun rank(column: Column) = when {
            column.unique -> 0
            namelike(column) && ofTable(column) -> 1
            namelike(column) -> 2
            else -> 4
        } + if (column.name in refs) 1 else 0
        val ranked = text.sortedBy(::rank)
        if (rows.size < 2) return ranked.first()
        return ranked.filter { rank(it) < 4 }.firstOrNull { distinct(it, rows) } ?: ranked.first()
    }

    /** 这一列在 [rows] 里的非空值没有重复。 */
    fun distinct(column: Column, rows: List<Row>): Boolean {
        val values = rows.mapNotNull { it[column.name]?.trim()?.ifEmpty { null } }
        return values.isNotEmpty() && values.size == values.toSet().size
    }

    private fun namelike(column: Column): Boolean {
        val name = column.name.lowercase()
        return name == "name" || name == "title" || name.endsWith("_name") || name.endsWith("_title") || NAME_LABELS.any { column.label.trim().endsWith(it) }
    }

    private fun ofTable(column: Column): Boolean {
        val stem = column.name.lowercase().removeSuffix("_name").removeSuffix("_title")
        val labelStem = NAME_LABELS.fold(column.label.trim()) { text, suffix -> text.removeSuffix(suffix) }
        return (stem.length >= 3 && stem != column.name.lowercase() && table.lowercase().contains(stem)) ||
            (labelStem.length >= 2 && labelStem != column.label.trim() && label.contains(labelStem))
    }

    /**
     * 用模板表头覆盖列的中文名：表头和列一样多时逐列对应；少一列且第一列是 row_id 时从第二列起对应（表头没写 row_id）。
     * row_id 那一格（模板里常写成 "row_id"）不覆盖；空格子保留原来的名字。对不上就原样返回。
     */
    fun labelled(headers: List<String>): Schema {
        if (headers.isEmpty()) return this
        val offset = when {
            headers.size == columns.size -> 0
            headers.size == columns.size - 1 && columns.firstOrNull()?.name.equals(ROW_ID, ignoreCase = true) -> 1
            else -> return this
        }
        return copy(
            columns = columns.mapIndexed { i, column ->
                val header = headers.getOrNull(i - offset)?.trim().orEmpty()
                if (i < offset || column.name.equals(ROW_ID, ignoreCase = true) || header.isBlank()) column else column.copy(label = header)
            },
        )
    }

    companion object {
        private val HEAD = Regex("""CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?[`"]?(\w+)[`"]?\s*\((?:\s*--\s*(.*))?""", RegexOption.IGNORE_CASE)
        private val COLUMN = Regex("""^\s*[`"]?(\w+)[`"]?\s+(INTEGER|TEXT|REAL|NUMERIC|INT)\b(.*?)(?:--\s*(.*))?$""", RegexOption.IGNORE_CASE)
        private val SINGLE = Regex("""CHECK\s*\(\s*row_id\s*=\s*1\s*\)""", RegexOption.IGNORE_CASE)
        private val RANGE = Regex("""CHECK\s*\(\s*row_id\s+BETWEEN\s+1\s+AND\s+(\d+)\s*\)""", RegexOption.IGNORE_CASE)

        /**
         * row_id 是程序用的内部列，不要模型负责：建表语句里没有就补在第一列（紧跟 CREATE TABLE 那一行）。
         * 有了就原样返回；不是建表语句也原样返回，交给 [parse] 报错。
         */
        fun withRowId(ddl: String): String {
            val head = HEAD.find(ddl) ?: return ddl
            val body = ddl.substring(head.range.last + 1)
            if (body.lines().any { line -> COLUMN.find(line)?.groupValues?.get(1)?.equals(ROW_ID, ignoreCase = true) == true }) return ddl
            return ddl.substring(0, head.range.last + 1) + "\n  row_id INTEGER PRIMARY KEY," + body
        }

        fun parse(ddl: String): Schema = DdlParser.parse(ddl)
    }
}

const val ROW_ID = "row_id"

/** 表头像「名字」的结尾（[Schema.name] 用）；长的在前，去后缀时先去长的。 */
private val NAME_LABELS = listOf("名称", "名字", "姓名", "标题", "称呼", "名")

/** 几张表都可能有、各指各的行的列名：同名不算引用。 */
private val GENERIC_NAMES = setOf("name", "title", "id", "code", "text", "note", "content", "description", "status", "type")

object Sheets {
    /** 读 TavernDB 模板导出的 JSON（sheet_* 键）。认不出的表跳过。 */
    fun importTemplate(text: String): List<Sheet> {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("不是 JSON 对象")
        val sheets = root.entries.filter { it.key.startsWith("sheet_") }.mapNotNull { (_, value) ->
            val sheet = value as? JsonObject ?: return@mapNotNull null
            val source = sheet["sourceData"] as? JsonObject ?: return@mapNotNull null
            val ddl = source.string("ddl") ?: return@mapNotNull null
            val export = sheet["exportConfig"] as? JsonObject
            val update = sheet["updateConfig"] as? JsonObject
            val schema = runCatching { Schema.parse(ddl) }.getOrNull() ?: return@mapNotNull null
            val examples = listOf("initNode", "insertNode", "updateNode", "deleteNode").mapNotNull { source.string(it)?.ifBlank { null } }.distinct()
            val frequency = update?.string("updateFrequency")?.toIntOrNull() ?: -1
            // content 第一行是中文表头（第一格通常是 "row_id" 或 null），按位置对应 ddl 的列。
            val headers = ((sheet["content"] as? JsonArray)?.firstOrNull() as? JsonArray).orEmpty()
                .map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
            Sheet(
                name = sheet.string("name") ?: schema.label,
                ddl = ddl,
                note = source.string("note").orEmpty(),
                examples = examples.joinToString("\n"),
                periodic = frequency > 0,
                frequency = frequency.coerceAtLeast(0),
                keyed = export?.flag("enabled") == true && export.flag("splitByRow"),
                index = (export?.get("extraIndexColumns") as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
                    .takeIf { export?.flag("extraIndexEnabled") == true }.orEmpty(),
                export = SheetExport.from(export),
                headers = headers.takeIf { schema.labelled(it) != schema }.orEmpty(),
            ) to (sheet.string("orderNo")?.toIntOrNull() ?: Int.MAX_VALUE)
        }
        if (sheets.isEmpty()) throw IllegalArgumentException("没有找到表（sheet_*）")
        return sheets.sortedBy { it.second }.map { it.first }
    }

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.flag(key: String) = string(key)?.lowercase() == "true"

    /**
     * 给正文和构思看的表：按行触发的表平时只给索引，[recent] 里提到了主键的行给全文。空表不出现。
     */
    fun forStory(sheets: List<Sheet>, data: TableData, recent: String): String? = sheets.mapNotNull { sheet ->
        val schema = sheet.schema
        val rows = data[schema.table].orEmpty().ifEmpty { return@mapNotNull null }
        val columns = schema.columns.filter { it.name != ROW_ID }
        if (!sheet.keyed) return@mapNotNull "## ${sheet.name}\n" + table(columns, rows)
        val key = schema.name(sheets.map { it.schema }, rows)
        val hit = rows.filter { row -> key != null && row[key.name]?.let { it.length >= 2 && recent.contains(it) } == true }
        val indexColumns = columns.filter { it.label in sheet.index }.ifEmpty { listOfNotNull(key) }
        buildString {
            append("## ${sheet.name}（索引）\n").append(table(indexColumns, rows))
            if (hit.isNotEmpty()) append("\n## ${sheet.name}（本轮相关）\n").append(table(columns, hit))
        }
    }.joinToString("\n\n").ifBlank { null }

    /** 给填表看的表：带 row_id 和列名，原样全量。 */
    fun forUpdate(sheets: List<Sheet>, data: TableData): String = sheets.joinToString("\n\n") { sheet ->
        val schema = sheet.schema
        val rows = data[schema.table].orEmpty()
        "## ${sheet.name}（${schema.table}）\n" + if (rows.isEmpty()) "（空）" else table(schema.columns, rows, names = true)
    }

    /** 一张表的若干行，中文列名，不带 row_id（前台工具查表用）。 */
    fun rows(sheet: Sheet, rows: List<Row>): String = table(sheet.schema.columns.filter { it.name != ROW_ID }, rows)

    /**
     * 填表规则：每张表的建表语句、规则和示例。给了 [data] 就把规则和示例里的 `{[sql "SELECT …"]}` 宏换成当前表的查询结果
     * （见 [TableSql.expand]）；不给就原样输出宏（工作台改表设计时要看到宏本身）。
     */
    fun rules(sheets: List<Sheet>, data: TableData? = null): String {
        val texts = sheets.flatMap { listOf(it.note.trim(), it.examples.trim()) }
        val expanded = if (data == null) texts else TableSql.expand(texts, sheets, data)
        return sheets.indices.joinToString("\n\n") { i ->
            val sheet = sheets[i]
            val note = expanded[i * 2]
            val examples = expanded[i * 2 + 1]
            buildString {
                append("### ${sheet.name}\n").append(sheet.ddl.trim())
                if (note.isNotBlank()) append("\n规则：").append(note)
                if (examples.isNotBlank()) append("\n").append(examples)
            }
        }
    }

    private fun table(columns: List<Schema.Column>, rows: List<Row>, names: Boolean = false): String {
        val header = columns.joinToString(" | ") { if (names) it.name else it.label }
        return (listOf(header) + rows.map { row -> columns.joinToString(" | ") { row[it.name]?.replace("\n", " ") ?: "NULL" } }).joinToString("\n")
    }

    /** 回复里的 SQL：<tableEdit> 块或 ```sql 代码块，都没有就当整段都是。 */
    fun extract(reply: String): String? {
        Regex("""<tableEdit>([\s\S]*?)</tableEdit>""", RegexOption.IGNORE_CASE).findAll(reply).map { it.groupValues[1] }.toList()
            .takeIf { it.isNotEmpty() }?.let { return it.joinToString("\n").stripFence() }
        Regex("""```(?:sql)?\s*\n([\s\S]*?)```""", RegexOption.IGNORE_CASE).findAll(reply).map { it.groupValues[1] }.toList()
            .takeIf { it.isNotEmpty() }?.let { return it.joinToString("\n") }
        return reply.takeIf { Regex("""\b(INSERT|UPDATE|DELETE|REPLACE)\b""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
    }

    private fun String.stripFence() = replace(Regex("""```(?:sql)?"""), "").replace(Regex("""<!--|-->"""), "")
}
