package dev.gorp.app.chat

import dev.gorp.app.data.memory.ROW_ID
import dev.gorp.app.data.memory.Row
import dev.gorp.app.data.memory.Schema
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import kotlinx.serialization.json.JsonObject

/**
 * 记录表 → 这一局能用的东西：角色属性、检定建议、行动选项。
 *
 * 读的是 GoRP 自己的记录表（[Sheet] + [TableData]，也就是 [dev.gorp.app.data.memory.MemoryStore] 里这局最新的那份），
 * 不另存一份表。识别规则照上游「表格模板兼容说明」：**表名和列名都按关键词包含判断**，不是全等；
 * 表名同时试 [Sheet.name] 和 [Sheet.schema] 的中文名（DDL 里 CREATE TABLE x ( -- 中文名 的注释）。
 *
 * 这里只做纯计算：不碰 Android、不读文件，测试用合成表就够了。
 */
object DiceTables {
    /** 主角表的表名关键词（含其一即可）。 */
    val HERO_WORDS = listOf("主角", "玩家", "角色信息", "user", "<user>")

    /** NPC 表的表名关键词。 */
    val NPC_WORDS = listOf("重要角色表", "重要人物表", "npc", "人物", "角色", "伙伴", "队友")

    /** 属性列的列名关键词：基础属性、特有属性、特别属性都认。 */
    val ATTRIBUTE_WORDS = listOf("属性")

    /** 名称列的列名关键词。 */
    val NAME_WORDS = listOf("姓名", "名称")

    /** 检定建议表的表名关键词。 */
    const val CHECK_TABLE = "检定建议"

    /** 选项表的表名关键词。 */
    const val OPTION_TABLE = "选项"

    /** 交互列的列名关键词。 */
    val INTERACTION_WORDS = listOf("交互")

    /** 一条候选行动最长多少字（再长就不是「选项」了，多半是描述）。 */
    const val OPTION_LIMIT = 80

    /** 一张记录表对骰子来说是什么。 */
    enum class Kind(val label: String) {
        HERO("主角表"),
        NPC("NPC 表"),
        CHECK("检定建议表"),
        OPTION("选项表"),
        OTHER(""),
    }

    /** 一张表被读成属性表之后的账：用哪一列当名字、哪些列当属性、读成没读成。 */
    data class TableRead(
        val name: String,
        val label: String,
        val kind: Kind,
        val nameColumn: String?,
        val attributeColumns: List<String>,
        val rows: Int,
        /** 没读成的原因；读成了就是 null。 */
        val reason: String? = null,
    )

    /** 从记录表读出来的角色属性。空表就是「这局没有可用的表」，查值会明确失败，不编一个数。 */
    data class SheetBook(
        val roles: Map<String, Map<String, Int>> = emptyMap(),
        val reads: List<TableRead> = emptyList(),
        /** 这一局导入的表名，查不到时用来告诉玩家「表里有这些」。 */
        val tableNames: List<String> = emptyList(),
        /** 主角表里读到的行名（默认模板是「主角」）。主角表整表常驻，这一行每轮都在提示词里。 */
        val heroNames: List<String> = emptyList(),
    ) {
        val isEmpty: Boolean get() = roles.isEmpty()

        fun roster(): List<String> = roles.keys.toList()

        fun attributes(name: String): Map<String, Int> = roles[name.trim()].orEmpty()

        /** 查值：先按 角色.属性 全名找，再按属性名找，最后找以 .属性 结尾的项（和 MVU 那边一致）。 */
        fun value(name: String, attribute: String): Int? {
            val attr = attribute.trim().removePrefix(DiceStats.GROUP + ".").trim()
            if (attr.isEmpty()) return null
            val clean = name.trim()
            val table = attributes(clean)
            if (clean.isNotEmpty() && clean != DiceStats.GROUP) table[clean + "." + attr]?.let { return it }
            table[attr]?.let { return it }
            return table.entries.firstOrNull { it.key.endsWith("." + attr) }?.value
        }

        /** 认出来的表和列，一句话。面板上给玩家看「属性是从哪张表读的」。 */
        fun describe(): String {
            val used = reads.filter { it.reason == null && it.attributeColumns.isNotEmpty() }
            if (used.isNotEmpty()) {
                return used.joinToString("；") { read ->
                    read.name + "（" + read.kind.label + "，名称列 " + read.nameColumn + "，属性列 " +
                        read.attributeColumns.joinToString("、") + "，" + read.rows + " 行）"
                }
            }
            val failed = reads.filter { it.reason != null }
            if (failed.isNotEmpty()) {
                return "没有读成：" + failed.joinToString("；") { read -> read.name + "（" + read.kind.label + "，" + read.reason + "）" }
            }
            return "没有认出主角表或 NPC 表"
        }
    }

    /** 一局里和记录表有关的东西：属性书、检定建议、行动选项。 */
    data class World(
        val book: DiceBook,
        val suggestions: List<CheckSuggestion> = emptyList(),
        val options: List<String> = emptyList(),
        val tableNames: List<String> = emptyList(),
    ) {
        val hasTables: Boolean get() = tableNames.isNotEmpty()
    }

    /** 一局的全貌：记录表（可能没有）+ MVU 变量（可能没有）。两个都没有也能用，只是查不到属性。 */
    fun world(sheets: List<Sheet>, data: TableData, stat: JsonObject?): World = World(
        book = DiceBook.of(sheets, data, stat),
        suggestions = suggestions(sheets, data),
        options = options(sheets, data),
        tableNames = sheets.map { it.name },
    )

    // ---- 表名 ----

    /** 一张表可能的名字：导入时的名字和 DDL 注释里的中文名。 */
    fun names(sheet: Sheet): List<String> = listOf(sheet.name, runCatching { sheet.schema.label }.getOrNull())
        .filterNotNull().filter { it.isNotBlank() }.distinct()

    /** 按表名认这张表是干什么的。检定建议 / 选项这类专用表优先，免得被「角色」这种宽关键词抢走。 */
    fun kindOf(names: List<String>): Kind {
        fun any(word: String) = names.any { it.contains(word, ignoreCase = true) }
        return when {
            any(CHECK_TABLE) -> Kind.CHECK
            any(OPTION_TABLE) -> Kind.OPTION
            HERO_WORDS.any { any(it) } -> Kind.HERO
            NPC_WORDS.any { any(it) } -> Kind.NPC
            else -> Kind.OTHER
        }
    }

    fun kindOf(sheet: Sheet): Kind = kindOf(names(sheet))

    // ---- 属性 ----

    /** 属性串的分隔符：中英文分号、逗号、顿号、换行。 */
    private val SEPARATORS = Regex("""[;；,，、\n\r]+""")

    /**
     * 力量:55; 敏捷:40; 侦查:70 → 有序的属性表。
     * 容忍中英文冒号、前后空格、引号；值不是整数的条目、没有冒号的条目整条跳过，不因为一格写坏就整块失败。
     * 同一格出现重名时以先写的为准（基础属性排在特有属性前面，所以基础属性赢）。
     */
    fun parseAttributes(text: String): Map<String, Int> {
        val out = linkedMapOf<String, Int>()
        if (text.isBlank()) return out
        text.split(SEPARATORS).forEach { part ->
            val item = part.trim()
            if (item.isEmpty()) return@forEach
            val cut = item.indexOfFirst { it == ':' || it == '：' }
            if (cut <= 0) return@forEach
            val name = item.substring(0, cut).trim().trim('"', '\'', '「', '」', '*', '-', '·').trim()
            val value = item.substring(cut + 1).trim().toIntOrNull() ?: return@forEach
            if (name.isEmpty()) return@forEach
            if (name !in out) out[name] = value
        }
        return out
    }

    /**
     * 读属性：主角表在前、NPC 表在后，同一个角色同名的属性以先读到的为准（所以主角表压过 NPC 表）；
     * 一张表里 基础属性 排在 特有属性 / 特别属性 前面，同名以基础属性为准。
     */
    fun book(sheets: List<Sheet>, data: TableData): SheetBook {
        if (sheets.isEmpty()) return SheetBook()
        val reads = mutableListOf<TableRead>()
        val roles = linkedMapOf<String, LinkedHashMap<String, Int>>()
        val heroNames = mutableListOf<String>()
        // 稳定排序：主角表整块提到前面，表之间的先后不变。
        val ordered = sheets.map { it to kindOf(it) }.sortedBy { if (it.second == Kind.HERO) 0 else 1 }
        for ((sheet, kind) in ordered) {
            if (kind != Kind.HERO && kind != Kind.NPC) continue
            val schema = runCatching { sheet.schema }.getOrNull()
            if (schema == null) {
                reads += TableRead(sheet.name, sheet.name, kind, null, emptyList(), 0, "建表语句看不懂")
                continue
            }
            val rows = data[schema.table] ?: data[sheet.name].orEmpty()
            val nameColumn = schema.columns.firstOrNull { it.name != ROW_ID && it.name.equals("name", ignoreCase = true) }
                ?: schema.columns.firstOrNull { column -> column.name != ROW_ID && NAME_WORDS.any { column.label.contains(it) } }
            if (nameColumn == null) {
                reads += TableRead(sheet.name, schema.label, kind, null, emptyList(), rows.size, "没有列名含 姓名/名称 的列")
                continue
            }
            val attributeColumns = attributeColumns(schema)
            if (attributeColumns.isEmpty()) {
                reads += TableRead(sheet.name, schema.label, kind, nameColumn.label, emptyList(), rows.size, "没有列名含「属性」的列")
                continue
            }
            reads += TableRead(sheet.name, schema.label, kind, nameColumn.label, attributeColumns.map { it.label }, rows.size)
            rows.forEach { row ->
                val name = row[nameColumn.name]?.trim().orEmpty()
                if (name.isEmpty()) return@forEach
                // 主角表整表常驻，行名就是提示词里那个名字；记下来供主角别名解析用。
                if (kind == Kind.HERO && name !in heroNames) heroNames += name
                val table = roles.getOrPut(name) { linkedMapOf() }
                readAttributes(row, attributeColumns).forEach { (key, value) -> table.putNew(key, value) }
            }
        }
        val live = roles.filterValues { it.isNotEmpty() }
        return SheetBook(live, reads, sheets.map { it.name }, heroNames.filter { it in live })
    }

    /** 列名（或列注释）含「属性」的列；基础属性 排在前面，后面合并时它先写、先赢。 */
    private fun attributeColumns(schema: Schema): List<Schema.Column> = schema.columns
        .filter { it.name != ROW_ID && (ATTRIBUTE_WORDS.any { word -> it.label.contains(word) } || it.name.contains("attr", ignoreCase = true)) }
        .sortedBy { if (it.label.contains("基础")) 0 else 1 }

    private fun readAttributes(row: Row, columns: List<Schema.Column>): Map<String, Int> {
        val out = linkedMapOf<String, Int>()
        columns.forEach { column ->
            parseAttributes(row[column.name].orEmpty()).forEach { (key, value) -> out.putNew(key, value) }
        }
        return out
    }

    private fun MutableMap<String, Int>.putNew(key: String, value: Int) {
        if (key !in this) this[key] = value
    }

    // ---- 检定建议 ----

    /** 检定建议表：展示文本 / 骰子命令 两列，找不到时用建表语句里的第 2、3 列兜底。 */
    fun suggestions(sheets: List<Sheet>, data: TableData, limit: Int = 12): List<CheckSuggestion> {
        val out = mutableListOf<CheckSuggestion>()
        for (sheet in sheets) {
            if (out.size >= limit) break
            if (kindOf(sheet) != Kind.CHECK) continue
            val schema = runCatching { sheet.schema }.getOrNull() ?: continue
            val rows = data[schema.table] ?: data[sheet.name].orEmpty()
            val display = schema.columns.firstOrNull { it.name != ROW_ID && it.label.contains("展示文本") } ?: schema.columns.getOrNull(1)
            val command = schema.columns.firstOrNull {
                it.name != ROW_ID && it !== display && (it.label.contains("骰子命令") || it.label.contains("命令"))
            } ?: schema.columns.getOrNull(2)?.takeIf { it !== display }
            for (row in rows) {
                if (out.size >= limit) break
                val text = display?.let { row[it.name] }?.trim().orEmpty()
                val raw = command?.let { row[it.name] }?.trim().orEmpty()
                if (text.isEmpty() && raw.isEmpty()) continue
                out += CheckSuggestion(text, raw)
            }
        }
        return out
    }

    // ---- 行动选项 ----

    /** 选项串的分隔符：中英文逗号、分号、顿号、竖线、换行。 */
    private val OPTION_SEPARATORS = Regex("""[,，;；、|\n\r]+""")

    /**
     * 正文自带的候选行动（[dev.gorp.app.chat.Tags.options] 从 <options> 块读的）在前，表驱动的在后。
     * 两边同名的只留正文那条：**以正文为准，表驱动的不得覆盖或删除正文的选项**。
     */
    fun merge(body: List<String>, fromTables: List<String>, limit: Int = 24): List<String> {
        val out = linkedSetOf<String>()
        body.mapNotNull { it.trim().ifBlank { null } }.forEach { out += it }
        fromTables.mapNotNull { it.trim().ifBlank { null } }.forEach { out += it }
        return out.take(limit)
    }

    /**
     * 楼层下方的候选行动：表里这一轮有就以表为准，正文自带的 <options> 不再显示——有建议表 / 选项表的卡，
     * 候选行动由填表那一趟写，正文里多出来的那块只会和表重复，还会把表里的挤出条数上限。
     * 表里一条都没有（没填表、填表失败、纯文字卡）才用正文的。
     */
    fun pick(body: List<String>, fromTables: List<String>, limit: Int): List<String> =
        merge(if (fromTables.any(String::isNotBlank)) emptyList() else body, fromTables, limit)

    /**
     * 表驱动的候选行动，两个来源：
     * ① 表名含「选项」的表，除 row_id 外每个非空单元格都是一条；
     * ② 任意表里列名含「交互」的单元格，交谈,观察,离开 拆成三条。
     * 去重、保持出现顺序、超长的丢掉。
     */
    fun options(sheets: List<Sheet>, data: TableData, limit: Int = 16): List<String> {
        val out = linkedSetOf<String>()
        fun add(text: String) {
            if (out.size >= limit) return
            val clean = text.trim().trim('"', '\'', '「', '」', '*', '-', '·').trim()
            if (clean.isEmpty() || clean.length > OPTION_LIMIT) return
            out += clean
        }
        for (sheet in sheets) {
            if (kindOf(sheet) != Kind.OPTION) continue
            val schema = runCatching { sheet.schema }.getOrNull() ?: continue
            val rows = data[schema.table] ?: data[sheet.name].orEmpty()
            val columns = schema.columns.filter { it.name != ROW_ID }
            for (row in rows) for (column in columns) add(row[column.name].orEmpty())
        }
        for (sheet in sheets) {
            val schema = runCatching { sheet.schema }.getOrNull() ?: continue
            val columns = schema.columns.filter { column ->
                column.name != ROW_ID && INTERACTION_WORDS.any { column.label.contains(it) }
            }
            if (columns.isEmpty()) continue
            val rows = data[schema.table] ?: data[sheet.name].orEmpty()
            for (row in rows) for (column in columns) {
                row[column.name].orEmpty().split(OPTION_SEPARATORS).forEach { add(it) }
            }
        }
        return out.toList()
    }

    /**
     * 楼层下方候选条用的行动：不调模型，直接读这一楼表里已经写好的那几行。
     * 检定建议表的展示文本在前（每轮由填表写出，本来就是「下一步能做什么」），选项表和交互列在后
     * （多半是「交谈 / 观察 / 离开」这类短词）。纯文字卡上因此不用再为候选行动单独跑一个 agent。
     */
    fun chips(sheets: List<Sheet>, data: TableData, limit: Int = 10): List<String> =
        merge(emptyList(), suggestions(sheets, data).mapNotNull { it.display.trim().ifBlank { null } } + options(sheets, data), limit)
}
