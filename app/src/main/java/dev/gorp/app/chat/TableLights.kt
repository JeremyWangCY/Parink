package dev.gorp.app.chat

import dev.gorp.app.data.memory.ROW_ID
import dev.gorp.app.data.memory.Row
import dev.gorp.app.data.memory.Schema
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.SheetExport
import dev.gorp.app.data.memory.TableData

/**
 * 记录表在对话世界书里的条目，沿用酒馆的蓝灯（常驻）/ 绿灯（关键词）语义，设置见 [SheetExport]。
 * 条目每轮从当前表数据现生成，不落盘：填表后自然是新的。
 *
 * 放的位置：表格每轮都可能变，蓝灯不进稳定前缀，和本轮触发的绿灯一起放在历史之后（[render] 的结果跟纪要一起进本轮信息）。
 * 绿灯的触发范围是玩家这轮输入 + 最近几楼正文 + 本轮构思；构思挑出来的（recall）和关键词命中的同一行只注入一次。
 */
object TableLights {
    enum class Light(val label: String) { BLUE("蓝灯"), GREEN("绿灯") }

    /**
     * 一条表格条目。[id] 是 read_entries 用的编号：「表格/表名」「表格/表名/索引」「表格/表名/行号」。
     * [text] 是单独读这一条时的全文（套过模板）；[row] 是行号，整表和索引没有。
     * 同一张表本轮触发的几行合在一起注入，用 [header]、[line]、[template] 重新拼，表头只出现一次。
     */
    data class Entry(
        val id: String,
        val sheet: String,
        val title: String,
        val light: Light,
        val keys: List<String>,
        val text: String,
        val row: String? = null,
        val header: String = "",
        val line: String = "",
        val template: String = "",
    )

    const val FOLDER = "表格"
    const val INDEX = "索引"

    /** 表的设置：模板里写了就用，旧数据按 keyed / index 推；检定建议、选项这类按钮表和 injectIntoWorldbook=false 的不进世界书。 */
    fun export(sheet: Sheet, others: List<Sheet> = emptyList()): SheetExport? {
        if (DiceTables.kindOf(sheet).let { it == DiceTables.Kind.CHECK || it == DiceTables.Kind.OPTION }) return null
        val export = sheet.export ?: SheetExport(split = sheet.keyed, index = sheet.index)
        if (!export.inject) return null
        return if (export.split && export.keywords.isEmpty()) export.copy(keywords = listOfNotNull(sheet.schema.name(others.map { it.schema })?.label)) else export
    }

    fun entries(sheets: List<Sheet>, data: TableData): List<Entry> = sheets.flatMap { sheet ->
        val export = export(sheet, sheets) ?: return@flatMap emptyList()
        val schema = sheet.schema
        val rows = data[schema.table].orEmpty()
        if (rows.isEmpty()) return@flatMap emptyList()
        val folder = "$FOLDER/${sheet.name}"
        val columns = schema.columns.filter { it.name != ROW_ID }
        if (!export.split) return@flatMap listOf(Entry(folder, sheet.name, export.name.ifBlank { sheet.name }, Light.BLUE, emptyList(), wrap(export.template, table(columns, rows))))
        fun column(label: String) = schema.columns.firstOrNull { it.label == label || it.name == label }
        // 标题取这一行自己的名字：模板指定的关键词列里第一个不指向别的表的，没有就推断（[Schema.name]）；
        // 指向别的表的列（所在地点之类）只作附加关键词，不当标题。
        val others = sheets.map { it.schema }
        val listed = export.keywords.mapNotNull(::column)
        val refs = schema.references(others).map { it.name }.toSet()
        val titleColumn = listed.firstOrNull { it.name !in refs && (rows.size < 2 || schema.distinct(it, rows)) } ?: schema.name(others, rows) ?: listed.firstOrNull()
        // export() 补的默认关键词列是没看数据推的；按数据推出来的标题列换掉它，模板自己写的照留作附加关键词。
        val keyColumns = (listOfNotNull(titleColumn) + listed.filter { sheet.export?.keywords.orEmpty().isNotEmpty() }).distinctBy { it.name }
        val indexColumns = export.index.mapNotNull(::column).filter { it.name != ROW_ID }.ifEmpty { keyColumns.take(1) }
        val active = export.activeColumn?.let(::column)
        val header = header(columns)
        buildList {
            add(Entry("$folder/$INDEX", sheet.name, export.indexName.ifBlank { "${sheet.name}-$INDEX" }, Light.BLUE, emptyList(), wrap(export.indexTemplate, table(indexColumns, rows))))
            rows.forEach { row ->
                val id = row[ROW_ID] ?: return@forEach
                val keys = keyColumns.flatMap { column -> row[column.name].orEmpty().split(SEPARATORS) }.map(String::trim).filter(String::isNotEmpty).distinct()
                val constant = active != null && row[active.name]?.trim() in export.activeValues
                val title = keyColumns.firstOrNull()?.let { row[it.name] }?.trim()?.ifBlank { null } ?: "第 $id 行"
                val line = line(columns, row)
                add(Entry("$folder/$id", sheet.name, title, if (constant) Light.BLUE else Light.GREEN, keys, wrap(export.template, "$header\n$line"), id, header, line, export.template))
            }
        }
    }

    /** 本轮注入的：蓝灯全部 + 绿灯里关键词出现在 [scan] 里的 + [recalled] 里的编号。 */
    fun active(entries: List<Entry>, scan: String, recalled: Set<String> = emptySet()): List<Entry> = entries.filter { entry ->
        entry.light == Light.BLUE || entry.id in recalled || entry.keys.any { it.length >= MIN_KEY && scan.contains(it, ignoreCase = true) }
    }

    /**
     * 按编号或关键词（编码索引、姓名、别名）找一行：recall 和 read_entries 都用它。
     * 先认整名；整名对不上再按子串认（「招新传单」认出「散落的招新传单」，反过来写长了也行），
     * 只有唯一一行对得上才算，几行都沾边就当认不出，免得认错。
     */
    fun find(entries: List<Entry>, key: String): Entry? {
        val wanted = key.trim().ifEmpty { return null }
        return entries.firstOrNull { it.id == wanted }
            ?: entries.firstOrNull { it.row != null && (it.title.equals(wanted, ignoreCase = true) || it.keys.any { k -> k.equals(wanted, ignoreCase = true) }) }
            ?: fuzzy(entries, wanted)
    }

    /** 子串匹配，唯一命中才返回。两边都至少 [MIN_KEY] 个字，单字名不参与。 */
    private fun fuzzy(entries: List<Entry>, wanted: String): Entry? {
        if (wanted.length < MIN_KEY) return null
        fun near(name: String) = name.length >= MIN_KEY && (name.contains(wanted, ignoreCase = true) || wanted.contains(name, ignoreCase = true))
        return entries.filter { it.row != null && (near(it.title) || it.keys.any(::near)) }.distinctBy { it.id }.singleOrNull()
    }

    /** 拼成本轮信息里的一段：按表分组，整表 / 索引在前，同表的几行合成一张表（表头一次，模板套一次）。 */
    fun render(entries: List<Entry>): String? = entries.groupBy { it.sheet }.map { (sheet, list) ->
        val whole = list.filter { it.row == null }.map { "## ${it.title}\n${it.text}" }
        val rows = list.filter { it.row != null }
        val lines = rows.takeIf { it.isNotEmpty() }?.let { "## $sheet（本轮相关）\n" + wrap(it.first().template, it.first().header + "\n" + it.joinToString("\n") { row -> row.line }) }
        (whole + listOfNotNull(lines)).joinToString("\n")
    }.joinToString("\n\n").ifBlank { null }

    private fun wrap(template: String, text: String) = if ("$1" !in template) text else template.replace("$1", text)

    private fun header(columns: List<Schema.Column>) = columns.joinToString(" | ") { it.label }

    private fun line(columns: List<Schema.Column>, row: Row) = columns.joinToString(" | ") { row[it.name]?.replace("\n", " ") ?: "NULL" }

    private fun table(columns: List<Schema.Column>, rows: List<Row>): String = (listOf(header(columns)) + rows.map { line(columns, it) }).joinToString("\n")

    /** 扫正文时关键词至少这么长，单字别名只在按名字找（recall、read_entries）时用。 */
    private const val MIN_KEY = 2

    private val SEPARATORS = Regex("""[,，、;；/|\s]+""")
}
