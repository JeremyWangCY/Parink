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
 * [periodic] 的表（如纪要）跟总结一起写，不在每轮填表时动；[keyed] 的表按行触发：平时只注入 [index] 列做索引，
 * 某行的主键在最近的正文里出现时才注入整行，像世界书条目一样省上下文。
 */
@Serializable
data class Sheet(
    val name: String,
    val ddl: String,
    val note: String = "",
    val examples: String = "",
    val periodic: Boolean = false,
    val keyed: Boolean = false,
    val index: List<String> = emptyList(),
    /** 模板 exportConfig 的蓝灯 / 绿灯设置；旧数据没有时按 [keyed]、[index] 推（见 TableLights）。 */
    val export: SheetExport? = null,
) {
    val schema: Schema by lazy { Schema.parse(ddl) }
}

/** 从建表语句读出的结构。[maxRows] 来自 row_id 的 CHECK（=1 或 BETWEEN 1 AND n）。 */
data class Schema(val table: String, val label: String, val columns: List<Column>, val maxRows: Int?) {
    data class Column(val name: String, val label: String, val notNull: Boolean, val unique: Boolean, val integer: Boolean)

    fun column(name: String) = columns.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** 按行触发时用来匹配正文的列：第一个 UNIQUE 文本列，没有就第一个文本列。 */
    val key: Column? get() = columns.firstOrNull { it.unique && !it.integer } ?: columns.firstOrNull { it.name != ROW_ID && !it.integer }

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

        fun parse(ddl: String): Schema {
            val head = HEAD.find(ddl) ?: throw IllegalArgumentException("不是建表语句")
            var maxRows: Int? = null
            val columns = ddl.substring(head.range.last + 1).lines().mapNotNull { line ->
                val match = COLUMN.find(line) ?: return@mapNotNull null
                val (name, type, rest) = match.destructured
                if (name.uppercase() in KEYWORDS) return@mapNotNull null
                if (name.equals(ROW_ID, ignoreCase = true)) {
                    if (SINGLE.containsMatchIn(rest)) maxRows = 1
                    RANGE.find(rest)?.let { maxRows = it.groupValues[1].toInt() }
                }
                Column(
                    name,
                    match.groupValues[4].trim().substringBefore('，').substringBefore(',').ifBlank { name },
                    notNull = Regex("NOT\\s+NULL", RegexOption.IGNORE_CASE).containsMatchIn(rest),
                    unique = Regex("\\bUNIQUE\\b", RegexOption.IGNORE_CASE).containsMatchIn(rest),
                    integer = type.uppercase().startsWith("INT"),
                )
            }
            if (columns.none { it.name.equals(ROW_ID, ignoreCase = true) }) throw IllegalArgumentException("${head.groupValues[1]} 缺 row_id 列")
            return Schema(head.groupValues[1], head.groupValues[2].trim().ifBlank { head.groupValues[1] }, columns, maxRows)
        }

        private val KEYWORDS = setOf("PRIMARY", "UNIQUE", "CHECK", "FOREIGN", "CONSTRAINT")
    }
}

const val ROW_ID = "row_id"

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
            Sheet(
                name = sheet.string("name") ?: schema.label,
                ddl = ddl,
                note = source.string("note").orEmpty(),
                examples = examples.joinToString("\n"),
                periodic = frequency > 0,
                keyed = export?.flag("enabled") == true && export.flag("splitByRow"),
                index = (export?.get("extraIndexColumns") as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
                    .takeIf { export?.flag("extraIndexEnabled") == true }.orEmpty(),
                export = SheetExport.from(export),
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
        val key = schema.key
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

    /** 填表规则：每张表的建表语句、规则和示例。 */
    fun rules(sheets: List<Sheet>): String = sheets.joinToString("\n\n") { sheet ->
        buildString {
            append("### ${sheet.name}\n").append(sheet.ddl.trim())
            if (sheet.note.isNotBlank()) append("\n规则：").append(sheet.note.trim())
            if (sheet.examples.isNotBlank()) append("\n").append(sheet.examples.trim())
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
