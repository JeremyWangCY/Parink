package dev.gorp.app.chat

import dev.gorp.app.chat.Agent.Companion.int
import dev.gorp.app.chat.Agent.Companion.optString
import dev.gorp.app.chat.Agent.Companion.string
import dev.gorp.app.chat.Agent.Companion.tool
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.memory.Schema
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableSql
import dev.gorp.app.data.web.Web
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * 工作台 agent 的工具：查卡、读卡的某一部分、联网搜原作设定、试正则、校验建表语句、预览开场白显示效果。
 * [parts] 是 [Workbench.material] 切好的卡材料；[draft] 给出当前改好的正则（还没改时为 null，预览用原卡的），[bookDraft] 同理给世界书改动。
 */
class WorkbenchTools(
    private val card: CharacterCard,
    private val parts: List<String>,
    private val web: Web?,
    private val draft: () -> JsonArray?,
    private val bookDraft: () -> List<BookEdits.Edit>? = { null },
    alreadyRead: Set<Int> = emptySet(),
    /** 改写过的开场白（id → 全文），预览和查显示优先用它；没改写时为 null。 */
    private val openingDraft: () -> Map<String, String>? = { null },
) {
    /** 世界书条目序号 → 它在 [parts] 里的部分编号。 */
    private val entryParts: Map<Int, Int> = parts.withIndex().mapNotNull { (at, part) -> ENTRY.find(part)?.groupValues?.get(1)?.toIntOrNull()?.let { it to at } }.toMap()

    /** agent 读过全文的世界书条目序号（read_part 读到条目、read_entries），验收查改动覆盖用。 */
    val readEntries: MutableSet<Int> = alreadyRead.toMutableSet()

    /** 卡材料目录：每部分一行，给 agent 定位用；部分太多时只列前 [TOC_LINES] 行，其余靠搜索和按序号读。 */
    fun toc(): String = parts.take(TOC_LINES).mapIndexed { index, part -> "#$index ${part.lineSequence().first().take(TITLE)}（${part.length} 字）" }.joinToString("\n") +
        if (parts.size > TOC_LINES) "\n……共 ${parts.size} 部分，其余用 search_card 找、用 read_entries 按世界书序号或关键词批量读" else ""

    val readCard = listOf(
        tool(
            "search_card", "在卡的全部材料（基本信息、开场白、世界书、正则）里按字面搜索，不区分大小写。返回命中的部分编号和上下文。",
            mapOf("query" to ("string" to "要找的词；没结果就换别名或更短的词")),
            describe = { "查卡：${it.optString("query")}" },
        ) { args -> search(args.string("query")) },
        tool(
            "read_part", "读卡材料的第 index 部分（编号见目录），长的从 offset 字开始分段读。",
            mapOf("index" to ("integer" to "部分编号"), "offset" to ("integer" to "起始字数，默认 0")),
            required = listOf("index"),
            describe = { "读卡：#${it.int("index")}" },
        ) { args -> read(args.int("index") ?: throw IllegalArgumentException("缺参数 index"), args.int("offset") ?: 0) },
        tool(
            "read_entries", "批量读世界书条目全文：indices 按世界书序号（如 \"3,5-8\"），或 keyword 按标题、关键词、内容找。一次最多约 ${PAGE * 2} 字，读不完会列出剩下的序号。",
            mapOf("indices" to ("string" to "世界书序号，逗号分隔，可写区间"), "keyword" to ("string" to "按字面找条目，不区分大小写")),
            required = emptyList(),
            describe = { "读条目：" + (it.optString("indices") ?: it.optString("keyword")).orEmpty().take(30) },
        ) { args -> entries(args.optString("indices"), args.optString("keyword")) },
    )

    val webTools = WebTools.of(web)

    val testRegex = tool(
        "test_regex", "试一条正则：用 JS 写法的 findRegex（/…/flags）和 replaceString 处理样例文本，返回结果。改正则前后都可以拿开场白试。" +
            "display=true 按显示侧试（带变量宏，{{体力}} 会换成值）；display=false 按发给模型的文本试（不看仅显示的正则）。",
        mapOf(
            "findRegex" to ("string" to "/…/flags"),
            "replaceString" to ("string" to "替换文本，可用 \$1"),
            "sample" to ("string" to "样例文本"),
            "display" to ("boolean" to "按显示侧试，默认 true"),
        ),
        required = listOf("findRegex", "sample"),
        describe = { "试正则：${it.optString("findRegex")?.take(40)}" },
    ) { args ->
        val find = args.string("findRegex")
        CardRegex.compile(find) ?: throw IllegalArgumentException("编译不过")
        val script = CardRegex.Script("test", find, args.optString("replaceString").orEmpty(), emptyList(), setOf(1, 2), false, false, null, null)
        val sample = args.string("sample")
        val display = (args["display"] as? JsonPrimitive)?.booleanOrNull != false
        val out = CardRegex.apply(sample, listOf(script), user = false, depth = 0, display = display)
        if (out == sample) "没有匹配，文本没变" else out.take(PREVIEW)
    }

    val checkSheet = tool(
        "check_sheet", "校验一条记录表的建表语句（SQLite），返回解析出的表名和列，或错误。",
        mapOf("ddl" to ("string" to "CREATE TABLE …")),
        describe = { "校验建表" },
    ) { args ->
        val schema = Schema.parse(Schema.withRowId(args.string("ddl")))
        val bad = (listOf(schema.table) + schema.columns.map { it.name }).filterNot { SQL_NAME.matches(it) }
        buildString {
            append("表 ").append(schema.table)
            schema.maxRows?.let { append("（最多 $it 行）") }
            append("\n").append(schema.columns.joinToString("\n") { "- ${it.name}：${it.label}" + if (it.notNull) " 必填" else "" })
            if (bad.isNotEmpty()) append("\n问题：表名和列名要用英文 snake_case：${bad.joinToString()}")
            // 真在 SQLite 里建一次：CHECK 写法 SQLite 不认时，填表会去掉那条 CHECK 降级建表，这里提前告诉设计者。
            TableSql.check(listOf(Sheet(schema.label, args.string("ddl")))).forEach { append("\nSQLite：").append(it) }
        }
    }

    val renderOpening = tool(
        "render_opening", "看第 index 个开场白（从 0 起）在显示时的样子：去掉变量块，套上当前的正则（开场白和正则已改过就用改过的）。" +
            "变量宏（如 {{体力}}）按开场白里的变量初值展开，和 GoRP 实际显示一致。",
        mapOf("index" to ("integer" to "开场白编号，默认 0")),
        required = emptyList(),
        describe = { "预览开场白 ${it.int("index") ?: 0}" },
    ) { args ->
        val opening = card.openings.getOrNull(args.int("index") ?: 0) ?: throw IllegalArgumentException("共 ${card.openings.size} 个开场白")
        val text = openingDraft()?.get(opening.id) ?: opening.text
        val scripts = draft()?.let(CardRegex::parse) ?: CardRegex.scripts(card)
        val macros = Macros("", card.name, values = Mvu.macroValues(Mvu.initial(bookCard(), text)))
        Tags.display(CardRegex.apply(Mvu.strip(text), scripts, user = false, depth = 0, display = true, macros)).take(PREVIEW)
    }

    /** 套上世界书改动之后的卡（初值条目可能被改过）。 */
    private fun bookCard() = card.copy(book = BookEdits.apply(card.book, bookDraft()))

    val checkDisplay = tool(
        "check_display", "按 GoRP 实际显示的顺序检查一段文本：先用开场白或样例里的变量初值展开变量宏（{{体力}} 之类），再套显示侧正则，" +
            "最后报告还留着哪些没渲染的标记 <xxx> 和没展开的宏 {{xxx}}。改正则前后都能试。",
        mapOf("sample" to ("string" to "样例文本，默认用第一个开场白")),
        required = emptyList(),
        describe = { "查显示" },
    ) { args ->
        val raw = args.optString("sample")?.takeIf(String::isNotBlank)
            ?: card.openings.firstOrNull()?.let { openingDraft()?.get(it.id) ?: it.text } ?: throw IllegalArgumentException("卡里没有开场白，请给 sample")
        val scripts = draft()?.let(CardRegex::parse) ?: CardRegex.scripts(card)
        val macros = Macros("", card.name, values = Mvu.macroValues(Mvu.initial(bookCard(), raw)))
        // 卡正则之后 GoRP 还会按统一标签表拆包或隐藏，和实际显示一致。
        val shown = Tags.display(CardRegex.apply(Mvu.strip(raw), scripts, user = false, depth = 0, display = true, macros))
        val markers = MARKER.findAll(shown).map { it.groupValues[1] }.filterNot { it.lowercase() in HTML_TAGS }.distinct().toList()
        val macrosLeft = MACRO.findAll(shown).map { it.value }.distinct().toList()
        buildString {
            append("没渲染的标记：").append(markers.joinToString(" ") { "<$it>" }.ifEmpty { "无" }).append('\n')
            append("没展开的宏：").append(macrosLeft.joinToString(" ").ifEmpty { "无" }).append("\n\n显示效果：\n")
            append(shown.take(PREVIEW))
        }
    }

    val testBook = tool(
        "test_book", "用世界书（已改过就用改过的）扫描一段样例文本，看哪些条目常驻、哪些被关键词触发。改关键词前后都可以试。",
        mapOf("sample" to ("string" to "样例文本，比如一段可能的用户输入或正文")),
        describe = { "试世界书：${it.optString("sample")?.take(30)}" },
    ) { args ->
        val book = BookEdits.apply(card.book, bookDraft()) ?: throw IllegalArgumentException("卡没有世界书")
        val activation = WorldBook.activate(book, listOf(args.string("sample")))
        fun line(entry: WorldEntry) = "${book.entries.indexOf(entry)}「${entry.comment}」"
        "常驻：" + activation.constant.joinToString("、", transform = ::line).ifEmpty { "无" } +
            "\n触发：" + activation.triggered.joinToString("、", transform = ::line).ifEmpty { "无" } +
            activation.overflow.takeIf { it.isNotEmpty() }?.joinToString("、", "\n超预算未注入（世界书预算 ${book.tokenBudget} token 放不下）：", transform = ::line).orEmpty() +
            book.entries.filter { it.enabled && WorldBook.isMvuUpdate(it) }.takeIf { it.isNotEmpty() }
                ?.joinToString("、", "\n变量规则（不进正文提示词，只给后台结算变量，总是生效）：", transform = ::line).orEmpty()
    }

    fun search(query: String): String {
        if (query.isBlank()) throw IllegalArgumentException("query 是空的")
        val hits = mutableListOf<String>()
        parts.forEachIndexed { index, part ->
            var from = 0
            while (hits.size < MAX_HITS) {
                val at = part.indexOf(query, from, ignoreCase = true)
                if (at < 0) break
                val start = (at - CONTEXT).coerceAtLeast(0)
                val end = (at + query.length + CONTEXT).coerceAtMost(part.length)
                hits += "#$index @$at：…${part.substring(start, end).replace('\n', ' ')}…"
                from = at + query.length
            }
        }
        return if (hits.isEmpty()) "没有找到「$query」" else hits.joinToString("\n") + if (hits.size >= MAX_HITS) "\n（只列前 $MAX_HITS 处）" else ""
    }

    /** 按序号或关键词读世界书条目全文，记进 [readEntries]。 */
    fun entries(indices: String?, keyword: String?): String {
        val wanted = when {
            !indices.isNullOrBlank() -> indices.split(',', '，', ' ').filter(String::isNotBlank).flatMap { item ->
                val range = item.split('-').mapNotNull { it.trim().toIntOrNull() }
                when (range.size) {
                    1 -> listOf(range[0])
                    2 -> (range[0]..range[1]).take(MAX_ENTRIES)
                    else -> throw IllegalArgumentException("看不懂序号：$item")
                }
            }.distinct()
            !keyword.isNullOrBlank() -> entryParts.entries.sortedBy { it.key }.filter { parts[it.value].contains(keyword, ignoreCase = true) }.map { it.key }
            else -> throw IllegalArgumentException("indices 和 keyword 至少给一个")
        }
        if (wanted.isEmpty()) return "没有找到「$keyword」"
        val missing = wanted.filter { it !in entryParts }
        val out = StringBuilder()
        val left = mutableListOf<Int>()
        for (index in wanted.filter { it in entryParts }) {
            val part = parts[entryParts.getValue(index)]
            if (out.isNotEmpty() && out.length + part.length > PAGE * 2) { left += index; continue }
            out.append(part.take(PAGE * 2)).append("\n\n")
            readEntries += index
        }
        if (missing.isNotEmpty()) out.append("没有这些序号：").append(missing.joinToString(",")).append('\n')
        if (left.isNotEmpty()) out.append("还没读：").append(left.joinToString(",")).append("（再调一次 read_entries）")
        return out.toString().trim()
    }

    fun read(index: Int, offset: Int): String {
        val part = parts.getOrNull(index) ?: throw IllegalArgumentException("部分编号 0-${parts.lastIndex}")
        entryParts.entries.firstOrNull { it.value == index }?.let { readEntries += it.key }
        val start = offset.coerceIn(0, part.length)
        val end = (start + PAGE).coerceAtMost(part.length)
        return part.substring(start, end) + if (end < part.length) "\n（未完，下一段 offset=$end，共 ${part.length} 字）" else ""
    }

    internal companion object {
        private const val TITLE = 60
        private const val MAX_HITS = 20
        private const val CONTEXT = 60
        private const val PAGE = 6000
        private const val TOC_LINES = 400
        private const val MAX_ENTRIES = 200
        private val ENTRY = Regex("^【世界书 (\\d+)「")
        const val PREVIEW = 4000
        private val SQL_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
        /** 显示后还留着的宏；{{// 注释}} 和 {{trim}} 一类不是变量，不算。花括号在 ICU 上必须转义。 */
        internal val MACRO = Regex("\\{\\{[^\\}]*\\}\\}")
        internal val MARKER = Regex("<([A-Za-z][A-Za-z0-9_-]*)")
        val HTML_TAGS = setOf(
            "html", "head", "body", "div", "span", "p", "br", "hr", "b", "i", "u", "s", "em", "strong", "small", "font", "a", "img", "pre", "code",
            "details", "summary", "style", "script", "table", "thead", "tbody", "tr", "td", "th", "ul", "ol", "li", "section", "button", "input", "label",
            "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "center", "svg",
        )
    }
}
