package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.llm.Meter
import dev.gorp.app.data.llm.ModelConfig
import dev.gorp.app.data.llm.StageName
import dev.gorp.app.data.llm.ToolCall
import dev.gorp.app.data.llm.ToolReply
import dev.gorp.app.data.memory.Sheet
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** 对话世界书：条件、写时复制、激活位置、表格条目、目录、计数。全部是合成数据。 */
class ChatBookTest {
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun entry(text: String) = WorldEntry.from(obj(text))

    private val card = CharacterCard.from(
        obj(
            """{"spec":"chara_card_v2","data":{"name":"甲","character_book":{"entries":[
            {"id":1,"comment":"常驻","constant":true,"content":"常驻内容"},
            {"id":2,"comment":"告白","keys":["学院"],"content":"告白内容","extensions":{"gorp_condition":"好感≥30"}},
            {"id":3,"comment":"学院","keys":["学院"],"content":"学院内容"},
            {"id":4,"comment":"结局","content":"结局内容","extensions":{"gorp_condition":"好感≥90"}},
            {"id":5,"comment":"推断","content":"<% if (getvar('stat_data.章节') == 2) { %>第二章内容<% } %>"}]}}}""",
        ),
    )
    private val state = obj("""{"stat_data":{"好感":[35,"好感度"],"章节":2}}""")

    @Test fun conditionRoundTrips() {
        val text = "好感≥30 且 地点=学校 或 章节>2"
        assertEquals(text, WorldCond.parse(text)!!.format())
        assertEquals(text, WorldCond.parse(WorldCond.parse(text)!!.format())!!.format())
        assertEquals("好感≥30 且 地点≠家", WorldCond.parse("stat_data.好感 >= 30 && 地点 != 家")!!.format())
        assertNull(WorldCond.parse("随便写写"))

        val (cond, title) = WorldCond.splitTitle("〔好感≥30〕告白")
        assertEquals("好感≥30" to "告白", cond!!.format() to title)
        assertEquals(null to "〔看不懂〕标题", WorldCond.splitTitle("〔看不懂〕标题").let { it.first to it.second })
        val written = WorldEntry.from(WorldCond.withCond(obj("""{"comment":"告白","content":"x"}"""), cond))
        assertEquals("〔好感≥30〕告白", WorldCond.title(written))
        assertEquals("告白", written.comment)
        // 去掉条件写成空串：连 EJS 推断也不做。
        val cleared = WorldEntry.from(WorldCond.withCond(card.book!!.entries[4].raw, null))
        assertNull(WorldCond.of(cleared))
    }

    @Test fun infersConditionFromWrappedEjsOnly() {
        assertEquals("章节=2", WorldCond.of(card.book!!.entries[4])!!.format())
        assertNull(WorldCond.fromEjs("<% if (getvar('a') > 1) { %>甲<% } else { %>乙<% } %>"))
        assertNull(WorldCond.fromEjs("前面有字 <% if (getvar('a') > 1) { %>甲<% } %>"))
        assertNull(WorldCond.fromEjs("<% if (check(a)) { %>甲<% } %>"))
    }

    @Test fun conditionTestsState() {
        assertTrue(WorldCond.parse("好感≥30")!!.test(state))
        assertTrue(!WorldCond.parse("好感≥90")!!.test(state))
        assertTrue(WorldCond.parse("好感≥90 或 章节=2")!!.test(state))
        assertTrue(!WorldCond.parse("体力>1")!!.test(state))
        assertTrue(!WorldCond.parse("好感≥30")!!.test(null))
    }

    @Test fun chatCopiesAreIsolated() {
        val root = Files.createTempDirectory("chatbook").toFile()
        try {
            val books = ChatBooks(root)
            val changed = JsonObject(card.book!!.entries[2].raw + ("content" to JsonPrimitive("甲对话改过")))
            books.put("a", 3, changed)
            assertEquals(setOf(3), books.overrides("a").keys)
            assertTrue(books.overrides("b").isEmpty())
            val a = ChatBook.apply(card.book, books.overrides("a"))!!
            val b = ChatBook.apply(card.book, books.overrides("b"))!!
            assertEquals("甲对话改过", a.entries[2].content)
            assertEquals("学院内容", b.entries[2].content)
            assertEquals("学院内容", card.book!!.entries[2].content)

            val uid = ChatBook.nextUid(card.book, books.overrides("a"))
            assertEquals(6, uid)
            books.put("a", uid, obj("""{"id":6,"comment":"新","content":"新内容"}"""))
            val items = ChatBook.apply(card.book, books.overrides("a"))!!.let { book ->
                book.entries.map { ChatBook.item(book, it, books.overrides("a").keys, card.book!!.entries.size) }
            }
            assertEquals(listOf(ChatBook.Source.ORIGINAL, ChatBook.Source.EDITED, ChatBook.Source.ADDED), listOf(items[0].source, items[2].source, items[5].source))

            books.copy("a", "c")
            assertEquals(setOf(3, 6), books.overrides("c").keys)
            assertTrue(books.revert("a", 3))
            assertEquals(setOf(6), books.overrides("a").keys)
            assertEquals(setOf(3, 6), books.overrides("c").keys)
            books.delete("a")
            assertTrue(books.overrides("a").isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun activationPlacesAndDedupes() {
        val on = WorldBook.activate(card.book, listOf("去学院"), state = state, conditions = true)
        assertEquals(listOf("常驻"), on.constant.map { it.comment })
        assertEquals(listOf("告白", "推断"), on.conditional.map { it.comment }.sorted().let { listOf("告白", "推断").filter(it::contains) })
        // 有条件的条目不再按关键词触发，也不重复。
        assertEquals(listOf("学院"), on.triggered.map { it.comment })
        assertEquals(listOf("结局"), on.unmet.map { it.comment })
        assertEquals(on.all.size, on.all.distinct().size)

        // 关掉条件：和以前一样，条件条目按关键词走。
        val off = WorldBook.activate(card.book, listOf("去学院"), state = state, conditions = false)
        assertTrue(off.conditional.isEmpty() && off.unmet.isEmpty())
        assertEquals(setOf("告白", "学院"), off.triggered.map { it.comment }.toSet())
    }

    @Test fun stagePromptPutsConditionalBetweenStableAndHistory() {
        val on = WorldBook.activate(card.book, listOf("去学院"), state = state, conditions = true)
        val macros = Macros("乙", "甲")
        val context = Stages.context(card, macros, on.constant, listOf(Turn("user", "去学院")), "乙", on.triggered, on.conditional)
        val prompt = Stages.stage("sys", emptyList(), null, null, context, null, "任务")
        val texts = prompt.messages.map { it.text }
        assertTrue(texts[0].contains("常驻内容") && !texts[0].contains("告白内容"))
        assertTrue(texts[1].startsWith("【当前状态相关设定】") && texts[1].contains("告白内容"))
        assertTrue(texts[2].startsWith("【最近的正文】"))
        assertTrue(texts[3].contains("学院内容") && texts[3].endsWith("任务"))
        assertTrue(texts.none { "〔" in it || "结局内容" in it })
    }

    private val people = Sheet(
        "人物",
        """CREATE TABLE people ( -- 人物
  row_id INTEGER PRIMARY KEY, -- 行号
  name TEXT NOT NULL UNIQUE, -- 姓名
  intro TEXT NOT NULL -- 简介
);""",
        keyed = true,
    )
    private val places = Sheet(
        "地点",
        """CREATE TABLE places ( -- 地点
  row_id INTEGER PRIMARY KEY, -- 行号
  name TEXT NOT NULL -- 名字
);""",
    )

    @Test fun tableEntriesFollowFilling() {
        val before = ChatBook.tables(listOf(people, places), mapOf("people" to listOf(mapOf("row_id" to "1", "name" to "丙", "intro" to "学长"))))
        assertEquals(listOf("表格/人物/索引", "表格/人物/1"), before.map { it.first.id })
        assertEquals("丙", before[1].first.title)
        assertEquals(listOf(true, false), before.map { it.first.blue })
        val after = ChatBook.tables(
            listOf(people, places),
            mapOf(
                "people" to listOf(mapOf("row_id" to "1", "name" to "丙", "intro" to "学长，已毕业"), mapOf("row_id" to "2", "name" to "丁", "intro" to "师姐")),
                "places" to listOf(mapOf("row_id" to "1", "name" to "图书馆")),
            ),
        )
        assertEquals(listOf("表格/人物/索引", "表格/人物/1", "表格/人物/2", "表格/地点"), after.map { it.first.id })
        assertTrue(after[1].second.contains("已毕业"))
        assertTrue(after.all { it.first.source == ChatBook.Source.TABLE })
        // 按行的表一行一条（绿灯），不整表常驻；不按行的整表一条蓝灯。
        assertTrue(after.filter { it.first.id.last().isDigit() && it.first.folder == "表格/人物" }.all { !it.second.contains("师姐") || !it.second.contains("学长") })
        assertEquals(true, after.last().first.blue)
    }

    @Test fun catalogShowsConditionAsItsOwnField() {
        val tools = StoryTools(card.book, Macros("乙", "甲"), emptyList(), null, listOf(people), emptyMap(), null, conditions = true)
        val catalog = tools.catalog()!!
        assertTrue(catalog.contains("2「告白」 条件：好感≥30"))
        assertTrue(catalog.contains("5「推断」 条件：章节=2"))
        assertTrue("〔" !in catalog)
        assertTrue(catalog.contains("表格/人物（按行：索引常驻，提到才给整行"))
        val read = runBlocking { tools.all.first { it.spec.name == "read_entries" }.run(obj("""{"ids":"2,4"}""")) }
        assertTrue(read.contains("告白内容") && read.contains("结局内容") && "〔" !in read)
    }

    @Test fun bookReadsAreCountedApartAndDoNotUseCalls() = runBlocking {
        var read = 0
        val book = Agent.tool("read_entries", "读", mapOf("ids" to ("string" to "编号")), describe = { "读" }, book = true) { read++; "内容" }
        val replies = ArrayDeque(
            List(3) { ToolReply("", listOf(ToolCall("c$it", "read_entries", obj("""{"ids":"$it"}"""))), null, "tool_calls") } +
                ToolReply("完", emptyList(), null, "stop"),
        )
        val meter = Meter()
        val agent = Agent { _, _, _, tools, _ -> assertTrue(tools.isNotEmpty() || replies.size == 1); replies.removeFirst() }
        val answer = kotlinx.coroutines.withContext(meter + StageName("构思")) { agent.run(ModelConfig(apiKey = "k"), "", "t", listOf(book), maxCalls = 1) { it } }
        assertEquals("完", answer)
        assertEquals(3, read)
        assertEquals(3, meter.of("构思")!!.bookReads)
        assertEquals(0, meter.of("构思")!!.tools)
        assertEquals(3, meter.round().bookReads)
    }

    @Test fun bookEditsMoveConditionIntoExtensions() {
        val entries = card.book!!.entries
        val edits = BookEdits.parse(
            Workbench.parseJson("""[{"index":2,"action":"edit","condition":"好感≥50"},{"action":"add","comment":"新","content":"新内容","condition":"章节=3"}]"""),
            entries,
        )
        assertEquals(2, edits.size)
        val book = BookEdits.apply(card.book, edits)!!
        assertEquals("好感≥50", WorldCond.explicit(book.entries[2]))
        assertTrue("condition" !in book.entries[2].raw)
        assertEquals("章节=3", WorldCond.of(book.entries.last())!!.format())
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { BookEdits.parse(Workbench.parseJson("""[{"index":2,"action":"edit","condition":"乱写"}]"""), entries) }
    }
}
