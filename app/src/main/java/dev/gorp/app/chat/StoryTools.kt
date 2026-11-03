package dev.gorp.app.chat

import dev.gorp.app.chat.Agent.Companion.int
import dev.gorp.app.chat.Agent.Companion.optString
import dev.gorp.app.chat.Agent.Companion.string
import dev.gorp.app.chat.Agent.Companion.tool
import dev.gorp.app.data.card.CharacterBook
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.Sheets
import dev.gorp.app.data.memory.TableData
import dev.gorp.app.data.web.Web
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 构思和正文 agent 的工具（参考 dsh-tavern 的前台）：程序已经推了常驻和触发到的世界书、最近几轮原文、纪要和表格索引，
 * 长尾的资料由 agent 按需拉：翻世界书目录、搜世界书、读条目全文、查变量、查表、搜更早的楼层原文，可选联网。
 * 全部只读。[inPrompt] 是这一轮已经进了提示词的条目（原始 JSON），目录里标出来免得重复读。
 * 对照 ElecKoi 的设定库：没进提示词的条目以 [catalog] 的目录形式给 agent 选读，命中但超预算的（[overflow]）标成必读。
 */
class StoryTools(
    private val book: CharacterBook?,
    private val macros: Macros,
    private val floors: List<Floor>,
    private val stat: JsonObject?,
    private val sheets: List<Sheet>,
    private val data: TableData,
    web: Web?,
    private val summaries: List<Summary> = emptyList(),
    private val threads: Threads? = null,
) {
    /** 一楼：[number] 从 1 起，[speaker] 是“玩家”或角色名，[text] 已去掉变量块。 */
    data class Floor(val number: Int, val speaker: String, val text: String)

    var inPrompt: Set<JsonObject> = emptySet()
    var overflow: Set<JsonObject> = emptySet()

    private val entries: List<WorldEntry> = book?.entries.orEmpty()
        .filter { it.enabled && !WorldBook.isMvuUpdate(it) && !WorldBook.isSpecial(it) && WorldBook.content(it).isNotBlank() }

    val all: List<Agent.Tool> = buildList {
        if (entries.isNotEmpty()) {
            add(
                tool(
                    "worldbook_list", "分页列出世界书条目：序号、名字、触发方式、字数，已经在本轮提示词里的会标出。不知道搜什么词时先浏览。",
                    mapOf("offset" to ("integer" to "从第几条开始，默认 0")), required = emptyList(),
                    describe = { "翻世界书目录" },
                ) { args -> list(args.int("offset") ?: 0) },
            )
            add(
                tool(
                    "worldbook_grep", "在世界书的名字、关键词和正文里按字面搜索，不区分大小写。没结果就换别名或更短的词。",
                    mapOf("query" to ("string" to "要找的词")),
                    describe = { "搜世界书：${it.optString("query")}" },
                ) { args -> grep(args.string("query")) },
            )
            add(
                tool(
                    "worldbook_read", "读世界书第 index 条的全文，长的从 offset 字开始分段读。",
                    mapOf("index" to ("integer" to "条目序号（见目录或搜索结果）"), "offset" to ("integer" to "起始字数，默认 0")),
                    required = listOf("index"),
                    describe = { "读世界书：${it.int("index")?.let(entries::getOrNull)?.comment ?: it.int("index")}" },
                ) { args -> read(args.int("index") ?: throw IllegalArgumentException("缺参数 index"), args.int("offset") ?: 0) },
            )
        }
        if (stat != null) add(
            tool(
                "read_variables", "查当前的变量（MVU 的 stat_data，上一轮结算后的值，只读）。不给 path 列出顶层；path 用点分隔逐层展开，如 角色.艾拉.好感度。",
                mapOf("path" to ("string" to "变量路径，默认顶层"), "offset" to ("integer" to "结果太长时的起始字数，默认 0")), required = emptyList(),
                describe = { "查变量：${it.optString("path") ?: "顶层"}" },
            ) { args -> variables(args.optString("path").orEmpty(), args.int("offset") ?: 0) },
        )
        if (sheets.isNotEmpty()) add(
            tool(
                "read_table", "查记录表的整行（提示词里按行触发的表平时只给索引）。query 按字面过滤行，不给就列全表。表：" + sheets.joinToString("、") { it.name },
                mapOf("name" to ("string" to "表名"), "query" to ("string" to "要找的人名、地名等"), "offset" to ("integer" to "从第几行起，默认 0")),
                required = listOf("name"),
                describe = { "查表：${it.optString("name")} ${it.optString("query").orEmpty()}".trim() },
            ) { args -> table(args.string("name"), args.optString("query"), args.int("offset") ?: 0) },
        )
        if (floors.isNotEmpty()) add(
            tool(
                "recall_history", "查已经发生过的剧情（提示词里只有最近几轮和纪要）。query 可以写几个词（空格隔开），按命中多少排出相关的纪要和楼层；给 floor 读那一楼全文。",
                mapOf("query" to ("string" to "要找的人名、地名、物品、事件，空格隔开"), "floor" to ("integer" to "楼层号"), "offset" to ("integer" to "读楼层时的起始字数")),
                required = emptyList(),
                describe = { args -> args.int("floor")?.let { "读第 $it 楼" } ?: "搜剧情：${args.optString("query")}" },
            ) { args -> recall(args.optString("query"), args.int("floor"), args.int("offset") ?: 0) },
        )
        threads?.let(::addAll)
        addAll(WebTools.of(web))
    }

    fun list(offset: Int): String {
        val start = offset.coerceIn(0, entries.size)
        val page = entries.subList(start, (start + PAGE_ENTRIES).coerceAtMost(entries.size))
        return page.mapIndexed { i, entry ->
            val how = if (entry.constant) "常驻" else entry.keys.joinToString(",", "关键词：").take(KEYS)
            "${start + i}「${entry.comment}」$how · ${entry.content.length} 字" + mark(entry)
        }.joinToString("\n") + if (start + page.size < entries.size) "\n（共 ${entries.size} 条，下一页 offset=${start + page.size}）" else ""
    }

    fun grep(query: String): String {
        if (query.isBlank()) throw IllegalArgumentException("query 是空的")
        val hits = mutableListOf<String>()
        entries.forEachIndexed { index, entry ->
            if (hits.size >= MAX_HITS) return@forEachIndexed
            val text = WorldBook.content(entry)
            val at = text.indexOf(query, ignoreCase = true)
            val named = entry.comment.contains(query, ignoreCase = true) || entry.keys.any { it.contains(query, ignoreCase = true) }
            if (at < 0 && !named) return@forEachIndexed
            val snippet = if (at >= 0) text.substring((at - CONTEXT).coerceAtLeast(0), (at + query.length + CONTEXT).coerceAtMost(text.length)) else text.take(CONTEXT * 2)
            hits += "$index「${entry.comment}」…${macros.render(snippet).replace('\n', ' ')}…" + mark(entry)
        }
        return if (hits.isEmpty()) "没有找到「$query」" else hits.joinToString("\n")
    }

    fun read(index: Int, offset: Int): String {
        val entry = entries.getOrNull(index) ?: throw IllegalArgumentException("序号 0-${entries.lastIndex}")
        if (entry.raw in inPrompt) return "「${entry.comment}」已经在本轮提示词里，不用再读。"
        return page(macros.render(WorldBook.content(entry)), offset)
    }

    /** 提示词里的世界书目录：没进提示词的条目，命中但超预算的排在前面要求先读；太多时只列一部分，其余用 worldbook_list 翻。 */
    fun catalog(): String? {
        val rest = entries.withIndex().filter { it.value.raw !in inPrompt }
        if (rest.isEmpty()) return null
        val (must, optional) = rest.partition { it.value.raw in overflow }
        fun line(item: IndexedValue<WorldEntry>) = "${item.index}「${item.value.comment}」" +
            (if (item.value.keys.isEmpty()) "" else item.value.keys.joinToString(",", " ").take(KEYS)) + " · ${WorldBook.content(item.value).length} 字"
        return buildString {
            append("【世界书目录】下面的条目没放进提示词，需要时用 worldbook_read 按序号读全文。")
            if (must.isNotEmpty()) append("\n本轮关键词命中、但篇幅放不下的，写之前先读：\n").append(must.joinToString("\n", transform = ::line))
            if (optional.isNotEmpty()) {
                if (must.isNotEmpty()) append("\n其余：")
                append("\n").append(optional.take(CATALOG_LINES).joinToString("\n", transform = ::line))
                if (optional.size > CATALOG_LINES) append("\n（还有 ${optional.size - CATALOG_LINES} 条，用 worldbook_list 从 offset=${optional[CATALOG_LINES].index} 往后翻）")
            }
        }
    }

    private fun mark(entry: WorldEntry) = when (entry.raw) {
        in inPrompt -> " · 已在提示词里"
        in overflow -> " · 本轮命中，需要读"
        else -> ""
    }

    fun variables(path: String, offset: Int = 0): String {
        var node: JsonElement = Mvu.withoutMeta(stat ?: throw IllegalArgumentException("这张卡没有变量"))
        path.split('.').map(String::trim).filter(String::isNotEmpty).forEach { key ->
            node = when (val current = node) {
                is JsonObject -> current[key] ?: throw IllegalArgumentException("没有「$key」，这一层有：${current.keys.joinToString("、")}")
                is JsonArray -> key.toIntOrNull()?.let(current::getOrNull) ?: throw IllegalArgumentException("「$key」不是有效的下标")
                else -> throw IllegalArgumentException("「$key」上一层已经是值了")
            }
        }
        val current = node
        if (current is JsonObject && current.toString().length > VALUE_LIMIT) {
            return current.entries.joinToString("\n") { (key, value) -> "$key：" + value.toString().let { if (it.length > SHORT) it.take(SHORT) + "…（展开看 path）" else it } }
        }
        return page(pretty.encodeToString(JsonElement.serializer(), current), offset)
    }

    fun table(name: String, query: String?, offset: Int = 0): String {
        val sheet = sheets.firstOrNull { it.name == name || it.schema.table.equals(name, ignoreCase = true) }
            ?: throw IllegalArgumentException("没有表「$name」，有：${sheets.joinToString("、") { it.name }}")
        val rows = data[sheet.schema.table].orEmpty()
        if (rows.isEmpty()) return "「${sheet.name}」是空的"
        val hit = if (query.isNullOrBlank()) rows else rows.filter { row -> row.values.any { it.contains(query, ignoreCase = true) } }
        if (hit.isEmpty()) return "「${sheet.name}」里没有「$query」"
        val start = offset.coerceIn(0, hit.size)
        val end = (start + MAX_ROWS).coerceAtMost(hit.size)
        return Sheets.rows(sheet, hit.subList(start, end)) + if (end < hit.size) "\n（共 ${hit.size} 行，下一页 offset=$end）" else ""
    }

    fun recall(query: String?, floor: Int?, offset: Int): String {
        if (floor != null) {
            val found = floors.firstOrNull { it.number == floor } ?: throw IllegalArgumentException("楼层 1-${floors.size}")
            return "第 ${found.number} 楼（${found.speaker}）\n" + page(found.text, offset)
        }
        if (query.isNullOrBlank()) throw IllegalArgumentException("给 query 或 floor")
        val words = keywords(query)
        // 纪要是按段落写的索引：先给命中的纪要和它覆盖的楼层，agent 再按楼层读原文。
        val notes = summaries.map { it to score(it.text, words) }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Summary, Int>> { it.second }.thenByDescending { it.first.to })
            .take(MAX_NOTES)
            .map { (note, _) -> "纪要（第 ${note.from}-${note.to} 楼）：" + note.text.replace('\n', ' ').take(NOTE_CHARS) }
        // 楼层按命中的关键词个数排，一样多的近的在前。
        val hits = floors.map { it to score(it.text, words) }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Floor, Int>> { it.second }.thenByDescending { it.first.number })
        val lines = hits.take(MAX_HITS).map { (item, _) ->
            val at = words.map { item.text.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
            "第 ${item.number} 楼（${item.speaker}）…" + item.text.substring((at - CONTEXT).coerceAtLeast(0), (at + CONTEXT * 2).coerceAtMost(item.text.length)).replace('\n', ' ') + "…"
        }
        if (notes.isEmpty() && lines.isEmpty()) return "没有找到「$query」，换个别名或更短的词"
        return (notes + lines).joinToString("\n") + if (hits.size > MAX_HITS) "\n（共 ${hits.size} 楼命中，只列最相关的 $MAX_HITS 楼）" else ""
    }

    /** 一段纪要和它覆盖的楼层（从 1 数）。 */
    data class Summary(val from: Int, val to: Int, val text: String)

    /** 按空格和中文标点拆成关键词，去重；没有分隔符就整句当一个词。 */
    internal fun keywords(query: String): List<String> =
        query.split(Regex("[\\s,，、;；/|]+")).map(String::trim).filter(String::isNotEmpty).distinct().ifEmpty { listOf(query.trim()) }

    private fun score(text: String, words: List<String>) = words.count { text.contains(it, ignoreCase = true) }

    private fun page(text: String, offset: Int): String {
        val start = offset.coerceIn(0, text.length)
        val end = (start + PAGE).coerceAtMost(text.length)
        return text.substring(start, end) + if (end < text.length) "\n（未完，下一段 offset=$end，共 ${text.length} 字）" else ""
    }

    private companion object {
        const val PAGE = 4000
        const val PAGE_ENTRIES = 50
        const val CATALOG_LINES = 60
        const val KEYS = 60
        const val MAX_HITS = 15
        const val MAX_NOTES = 5
        const val NOTE_CHARS = 300
        const val MAX_ROWS = 30
        const val CONTEXT = 60
        const val VALUE_LIMIT = 3000
        const val SHORT = 80
        val pretty = Json { prettyPrint = true }
    }
}
