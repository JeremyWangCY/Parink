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
    /** 对话里改过或新增的条目号（目录里分「原书 / 改动 / 新增」）和原书条数。 */
    private val edited: Set<Int> = emptySet(),
    private val originalCount: Int = book?.entries?.size ?: 0,
    /** 按变量条件激活开着时，目录里显示条件。 */
    private val conditions: Boolean = false,
    /**
     * 条目正文的 EJS 批量渲染器（[EjsAuxiliary.render] + [EjsAuxiliary.Rendered.forTool]）：键是条目编号，
     * 查书工具只把渲染后的文本交给模型。沙箱每个任务都要新建 isolate、重载脚本，所以第一次需要时
     * 把本实例里所有含 EJS 的条目放进一个任务，之后都命中缓存。不给时按 [EjsAuxiliary.plain] 降级，绝不返回原始源码。
     */
    private val ejs: (suspend (Map<String, String>) -> Map<String, String>)? = null,
) {
    /** 一楼：[number] 从 1 起，[speaker] 是“玩家”或角色名，[text] 已去掉变量块。 */
    data class Floor(val number: Int, val speaker: String, val text: String)

    var inPrompt: Set<JsonObject> = emptySet()
    /** 本轮已经进了提示词的表格条目编号（蓝灯、触发的绿灯、构思召回的）。 */
    var tablesInPrompt: Set<String> = emptySet()
    var overflow: Set<JsonObject> = emptySet()

    /** 世界书条目（目录项, 原始条目）和记录表（目录项, 全文）合成一本书的目录。 */
    private val world: List<Pair<ChatBook.Item, WorldEntry>> = book?.let { current ->
        current.entries.filter { it.enabled && ChatBook.visible(it) }.map { ChatBook.item(current, it, edited, originalCount, conditions) to it }
    }.orEmpty()
    /** 表格条目（蓝灯 / 绿灯），ChatEngine 也用它算本轮注入哪些。 */
    val lights: List<TableLights.Entry> = TableLights.entries(sheets, data)
    private val tables: List<Pair<ChatBook.Item, String>> = ChatBook.tables(lights)
    private val items: List<ChatBook.Item> = world.map { it.first } + tables.map { it.first }

    val all: List<Agent.Tool> = buildList {
        if (items.isNotEmpty() || sheets.isNotEmpty()) {
            add(
                tool(
                    "list_book", "看世界书目录（记录表也在里面，在「表格」文件夹）。不给 folder 列出各文件夹；给 folder 列出里面的条目：编号、标题、条件、触发方式、字数、本轮是否已在提示词里。",
                    mapOf("folder" to ("string" to "文件夹名，如「设定」「表格/重要角色表」"), "offset" to ("integer" to "从第几条开始，默认 0")), required = emptyList(),
                    describe = { "翻世界书：${it.optString("folder") ?: "目录"}" }, book = true,
                ) { args -> list(args.optString("folder"), args.int("offset") ?: 0) },
            )
            add(
                tool(
                    "read_entries", "按编号读世界书条目或记录表的全文，可以一次读几条（逗号隔开）。只读一条且很长时用 offset 分段读。查表格也用它，如「表格/重要角色表/3」。",
                    mapOf("ids" to ("string" to "条目编号，逗号隔开，见目录"), "offset" to ("integer" to "只读一条时的起始字数，默认 0")),
                    required = listOf("ids"),
                    describe = { args -> "读世界书：" + (args.optString("ids").orEmpty().split(',').mapNotNull { titleOf(it.trim()) }.joinToString("、").ifBlank { args.optString("ids").orEmpty() }) },
                    book = true,
                ) { args -> read(args.string("ids"), args.int("offset") ?: 0) },
            )
            add(
                tool(
                    "search_book", "在世界书和记录表的标题、关键词和正文里按字面搜，不区分大小写。没结果就换别名或更短的词。",
                    mapOf("query" to ("string" to "要找的词")),
                    describe = { "搜世界书：${it.optString("query")}" }, book = true,
                ) { args -> grep(args.string("query")) },
            )
        }
        if (stat != null) add(
            tool(
                "read_variables", "查当前的变量（MVU 的 stat_data，上一轮结算后的值，只读）。不给 path 列出顶层；path 用点分隔逐层展开，如 角色.艾拉.好感度。",
                mapOf("path" to ("string" to "变量路径，默认顶层"), "offset" to ("integer" to "结果太长时的起始字数，默认 0")), required = emptyList(),
                describe = { "查变量：${it.optString("path") ?: "顶层"}" }, local = true,
            ) { args -> variables(args.optString("path").orEmpty(), args.int("offset") ?: 0) },
        )
        if (floors.isNotEmpty()) add(
            tool(
                "recall_history", "查已经发生过的剧情（提示词里只有最近几轮和纪要）。query 可以写几个词（空格隔开），按命中多少排出相关的纪要和楼层；给 floor 读那一楼全文。",
                mapOf("query" to ("string" to "要找的人名、地名、物品、事件，空格隔开"), "floor" to ("integer" to "楼层号"), "offset" to ("integer" to "读楼层时的起始字数")),
                required = emptyList(),
                describe = { args -> args.int("floor")?.let { "读第 $it 楼" } ?: "搜剧情：${args.optString("query")}" }, local = true,
            ) { args -> recall(args.optString("query"), args.int("floor"), args.int("offset") ?: 0) },
        )
        threads?.let(::addAll)
        addAll(WebTools.of(web))
    }

    /**
     * 评审、填表、总结挂的只读子集：只有查书三件（[READING]），不带变量、回忆、线索和联网。
     * 目录不进这几个阶段的提示词（稳定前缀不变），要看目录让模型自己调 list_book。
     */
    val reading: List<Agent.Tool> = all.filter { it.spec.name in READING }

    private fun entryOf(item: ChatBook.Item) = world.firstOrNull { it.first === item }?.second
    private fun inPrompt(item: ChatBook.Item) = entryOf(item)?.raw?.let { it in inPrompt } == true || item.id in tablesInPrompt

    /** 编号不在目录里时，按表格行的关键词（编码索引、姓名、别名）找：「AM0003」「表格/重要角色表/沈知遥」都行。 */
    private fun resolve(id: String): String = if (items.any { it.id == id }) id else TableLights.find(lights, id.substringAfterLast('/'))?.id ?: id
    private fun mustRead(item: ChatBook.Item) = entryOf(item)?.raw?.let { it in overflow } == true
    private fun titleOf(id: String) = items.firstOrNull { it.id == id }?.title
    /** 本实例所有含 EJS 条目的渲染结果（条目编号 → 文本）；第一次需要时一次批量渲染，之后反复读、反复搜都不再跑沙箱。 */
    private var renderedTexts: Map<String, String>? = null

    /** 条目正文：先展开宏再交给模板沙箱，渲染不了就降级（查书工具绝不漏源码，降级后什么也不剩就给占位）。 */
    private suspend fun textOf(item: ChatBook.Item): String {
        val entry = entryOf(item) ?: return tables.first { it.first === item }.second
        val text = macros.render(WorldBook.content(entry))
        if (!EjsAuxiliary.hasEjs(text)) return text
        val all = renderedTexts ?: renderAll().also { renderedTexts = it }
        return all[item.id] ?: fallback(text)
    }

    private suspend fun renderAll(): Map<String, String> {
        val pending = LinkedHashMap<String, String>()
        for ((item, entry) in world) macros.render(WorldBook.content(entry)).takeIf(EjsAuxiliary::hasEjs)?.let { pending[item.id] = it }
        val out = if (pending.isEmpty()) emptyMap() else ejs?.invoke(pending).orEmpty()
        return pending.mapValues { (id, text) -> out[id]?.takeUnless(EjsAuxiliary::hasEjs) ?: fallback(text) }
    }

    private fun fallback(text: String) = EjsAuxiliary.plain(text).ifBlank { EjsAuxiliary.OMITTED }

    /** 目录里的一行：编号「标题」 条件 触发方式 · 字数；[live] 时再标本轮状态。条件是单独一栏，不拼进标题。 */
    private fun line(item: ChatBook.Item, live: Boolean): String = buildString {
        append(item.id).append("「").append(item.title).append("」")
        item.cond?.let { append(" 条件：").append(it) }
        if (item.cond == null) append(" ").append(item.how)
        append(" · ").append(item.chars).append(" 字")
        if (live) append(
            when {
                inPrompt(item) -> " · 已在提示词里"
                mustRead(item) -> " · 本轮命中，需要读"
                item.cond != null -> " · 条件没满足"
                else -> ""
            },
        )
    }

    fun list(folder: String?, offset: Int): String {
        if (folder.isNullOrBlank()) {
            val lines = items.groupBy { it.folder }.map { (name, list) ->
                if (name.startsWith(ChatBook.TABLES + "/")) "$name（${list.size} 条，${list.count(::inPrompt)} 条已在提示词里）"
                else "$name（${list.size} 条，${list.count(::inPrompt)} 条已在提示词里）"
            }
            val empty = sheets.filter { sheet -> TableLights.export(sheet) != null && items.none { it.id == "${ChatBook.TABLES}/${sheet.name}" || it.folder == "${ChatBook.TABLES}/${sheet.name}" } }
                .map { "${ChatBook.TABLES}/${it.name}（空）" }
            return (lines + empty).joinToString("\n").ifBlank { "世界书是空的" }
        }
        val inside = items.filter { it.folder == folder || it.folder.startsWith("$folder/") || it.id == folder }
        if (inside.isEmpty()) throw IllegalArgumentException("没有文件夹「$folder」，有：${items.map { it.folder }.distinct().joinToString("、")}")
        val start = offset.coerceIn(0, inside.size)
        val page = inside.subList(start, (start + PAGE_ENTRIES).coerceAtMost(inside.size))
        return page.joinToString("\n") { line(it, live = true) } + if (start + page.size < inside.size) "\n（共 ${inside.size} 条，下一页 offset=${start + page.size}）" else ""
    }

    suspend fun grep(query: String): String {
        if (query.isBlank()) throw IllegalArgumentException("query 是空的")
        val hits = mutableListOf<String>()
        for (item in items) {
            if (hits.size >= MAX_HITS) break
            // 只在渲染后的正文里找：EJS 源码不参与匹配，也不会出现在摘要里。
            val text = textOf(item)
            val at = text.indexOf(query, ignoreCase = true)
            val named = item.title.contains(query, ignoreCase = true) || entryOf(item)?.keys.orEmpty().any { it.contains(query, ignoreCase = true) }
            if (at < 0 && !named) continue
            val snippet = if (at >= 0) text.substring((at - CONTEXT).coerceAtLeast(0), (at + query.length + CONTEXT).coerceAtMost(text.length)) else text.take(CONTEXT * 2)
            hits += line(item, live = true) + "\n  …" + snippet.replace('\n', ' ') + "…"
        }
        return if (hits.isEmpty()) "没有找到「$query」" else hits.joinToString("\n")
    }

    /** 读一条或几条：已经在提示词里的只说一声；几条一起读时每条最多 [PAGE] 字。 */
    suspend fun read(ids: String, offset: Int = 0): String {
        val wanted = ids.split(Regex("[,，、\\s]+")).map(String::trim).filter(String::isNotEmpty).map(::resolve).distinct()
        if (wanted.isEmpty()) throw IllegalArgumentException("ids 是空的")
        if (wanted.none { id -> items.any { it.id == id } }) throw IllegalArgumentException("没有编号 ${wanted.joinToString("、")}，先用 list_book 看目录")
        val single = wanted.size == 1
        val out = StringBuilder()
        for (id in wanted) {
            if (out.isNotEmpty()) out.append("\n\n")
            val item = items.firstOrNull { it.id == id }
            if (item == null) {
                out.append("$id：没有这个编号")
                continue
            }
            val head = "【$id「${item.title}」" + (item.cond?.let { " 条件：$it" } ?: "") + "】"
            if (inPrompt(item)) {
                out.append("$head 已经在本轮提示词里，不用再读。")
                continue
            }
            val text = textOf(item)
            out.append(head).append("\n")
            if (single) out.append(page(text, offset))
            else {
                out.append(text.take(PAGE))
                if (text.length > PAGE) out.append("\n（未完，单独读这一条并给 offset=$PAGE）")
            }
        }
        return out.toString()
    }

    /**
     * 放进稳定前缀的目录：各文件夹里的条目（编号、标题、条件、触发方式、字数），不标本轮状态，对话里不改书就整局不变。
     * 表格只列表名，行在 list_book 里看。太多时只列一部分，其余用 list_book 翻。
     */
    fun catalog(): String? {
        if (items.isEmpty() && sheets.isEmpty()) return null
        return buildString {
            append("【世界书目录】常驻的和本轮触发的已经放进提示词；其余的需要时用 read_entries 按编号读，list_book 翻目录、看本轮哪些已经生效，search_book 按字面搜。")
            append("带「条件」的条目在条件满足时自动生效。查记录表也用这几个工具，表在「${ChatBook.TABLES}」文件夹。")
            world.map { it.first }.groupBy { it.folder }.forEach { (folder, list) ->
                append("\n## ").append(folder).append("\n")
                append(list.take(CATALOG_LINES).joinToString("\n") { line(it, live = false) })
                if (list.size > CATALOG_LINES) append("\n（还有 ${list.size - CATALOG_LINES} 条，用 list_book 看「$folder」从 offset=$CATALOG_LINES 往后翻）")
            }
            val shown = sheets.mapNotNull { sheet -> TableLights.export(sheet)?.let { sheet to it } }
            if (shown.isNotEmpty()) append("\n## ${ChatBook.TABLES}\n").append(
                shown.joinToString("\n") { (sheet, export) ->
                    "${ChatBook.TABLES}/${sheet.name}" + if (export.split) "（按行：索引常驻，提到才给整行；可直接按编码索引、名字读）" else "（整表常驻）"
                },
            )
        }
    }

    /** 本轮才有的提示：关键词命中、篇幅放不下的条目要先读（放在本轮任务旁边，不进稳定前缀）。 */
    fun mustReadNote(): String? = world.filter { it.second.raw in overflow && it.second.raw !in inPrompt }.takeIf { it.isNotEmpty() }
        ?.joinToString("、", "【本轮必读】关键词命中、但篇幅放不下的条目，写之前先用 read_entries 读：") { "${it.first.id}「${it.first.title}」" }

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

    companion object {
        /** 只读查书的三个工具名，见 [reading]。 */
        val READING = setOf("list_book", "read_entries", "search_book")
        private const val PAGE = 4000
        private const val PAGE_ENTRIES = 50
        private const val CATALOG_LINES = 60
        private const val MAX_HITS = 15
        private const val MAX_NOTES = 5
        private const val NOTE_CHARS = 300
        private const val CONTEXT = 60
        private const val VALUE_LIMIT = 3000
        private const val SHORT = 80
        private val pretty = Json { prettyPrint = true }
    }
}
