package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.llm.Provider
import dev.gorp.app.data.llm.ToolStream
import dev.gorp.app.data.memory.Sheet
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryToolsTest {
    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","character_book":{"entries":[
            {"id":1,"comment":"学院","keys":["学院"],"content":"卡塞尔学院位于{{user}}的城市"},
            {"id":2,"comment":"[mvu_update]规则","constant":true,"content":"体力在战斗后减少"},
            {"id":3,"comment":"龙王","keys":["龙王"],"content":"四大君主"}]}}}""",
        ).jsonObject,
    )
    private val people = Sheet(
        "人物",
        """CREATE TABLE people ( -- 人物
  row_id INTEGER PRIMARY KEY, -- 行号
  name TEXT NOT NULL UNIQUE, -- 姓名
  intro TEXT NOT NULL -- 简介
);""",
    )
    private val stat = Json.parseToJsonElement("""{"角色":{"艾拉":{"好感度":12}},"${'$'}meta":{}}""").jsonObject
    private val tools = StoryTools(
        card.book, Macros("路明非", "艾拉"),
        listOf(StoryTools.Floor(1, "艾拉", "雨夜，艾拉递来一把伞"), StoryTools.Floor(2, "路明非", "接过伞")),
        stat, listOf(people),
        mapOf("people" to listOf(mapOf("row_id" to "1", "name" to "芬格尔", "intro" to "学长"), mapOf("row_id" to "2", "name" to "诺诺", "intro" to "师姐"))),
        null,
    )

    private fun call(name: String, vararg args: Pair<String, Any>) = runBlocking {
        tools.all.first { it.spec.name == name }.run(JsonObject(args.associate { (key, value) -> key to if (value is Int) JsonPrimitive(value) else JsonPrimitive(value.toString()) }))
    }

    @Test
    fun localLookupToolsAreMarkedLocalWebIsNot() {
        val local = tools.all.filter { it.local }.map { it.spec.name }.toSet()
        assertEquals(setOf("list_book", "read_entries", "search_book", "read_variables", "recall_history"), local)
        assertTrue(WebTools.of(dev.gorp.app.data.web.Web()).none { it.local })
    }

    @Test
    fun readsBookVariablesTablesAndHistory() {
        assertEquals(listOf("list_book", "read_entries", "search_book", "read_variables", "recall_history"), tools.all.map { it.spec.name })
        assertTrue(tools.all.filter { it.spec.name.endsWith("_book") || it.spec.name == "read_entries" }.all { it.book })
        tools.inPrompt = setOf(card.book!!.entries[2].raw)
        val folders = call("list_book")
        assertTrue(folders.contains("设定（2 条，1 条已在提示词里）") && folders.contains("表格/人物（1 条"))
        val list = call("list_book", "folder" to "设定")
        assertTrue(!list.contains("mvu_update") && list.contains("3「龙王」") && list.contains("已在提示词里"))
        assertTrue(call("search_book", "query" to "城市").startsWith("1「学院」"))
        assertTrue(call("read_entries", "ids" to "1").endsWith("卡塞尔学院位于路明非的城市"))
        assertEquals("12", call("read_variables", "path" to "角色.艾拉.好感度"))
        assertTrue(!call("read_variables").contains("meta"))
        assertThrows(IllegalArgumentException::class.java) { call("read_variables", "path" to "角色.莉莉") }
        val table = call("search_book", "query" to "诺诺")
        assertTrue(table.startsWith("表格/人物「人物」") && table.contains("诺诺"))
        assertTrue(call("recall_history", "query" to "伞").contains("第 2 楼（路明非）"))
        assertTrue(call("recall_history", "floor" to 1).contains("递来一把伞"))
    }

    @Test
    fun streamsOpenAiToolCallFragments() {
        val stream = ToolStream(Provider.OPENAI)
        listOf(
            """{"choices":[{"delta":{"reasoning_content":"想一想"}}]}""",
            """{"choices":[{"delta":{"content":"先查"}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"search_book","arguments":""}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"query\":"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"龙王\"}"}}]}}]}""",
            """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
        ).forEach { stream.feed(it) }
        val reply = stream.finish()
        assertEquals("先查", reply.text)
        assertEquals("tool_calls", reply.finish)
        assertEquals("search_book", reply.calls.single().name)
        assertEquals("龙王", (reply.calls.single().arguments["query"] as JsonPrimitive).content)
        assertTrue(reply.raw.toString().contains("reasoning_content"))
    }

    @Test
    fun streamsClaudeToolUseBlocks() {
        val stream = ToolStream(Provider.CLAUDE)
        val shown = listOf(
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"查一下"}}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"tu_1","name":"read_variables","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"path\":\"角色\"}"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
        ).mapNotNull { stream.feed(it) }
        assertEquals(listOf("查一下"), shown)
        val call = stream.finish().calls.single()
        assertEquals("tu_1", call.id)
        assertEquals("角色", (call.arguments["path"] as JsonPrimitive).content)
    }

    @Test fun catalogIsStableAndOverflowGoesToNote() {
        val entries = card.book!!.entries
        tools.inPrompt = setOf(entries[0].raw)
        tools.overflow = setOf(entries[2].raw)
        val catalog = tools.catalog()!!
        // 目录稳定：不随本轮状态变。
        assertTrue(catalog.contains("1「学院」 关键词：学院 · ") && catalog.contains("3「龙王」 关键词：龙王 · 4 字"))
        assertTrue("已在提示词里" !in catalog && "mvu_update" !in catalog)
        assertEquals("【本轮必读】关键词命中、但篇幅放不下的条目，写之前先用 read_entries 读：3「龙王」", tools.mustReadNote())
        assertTrue(call("read_entries", "ids" to "1").contains("已经在本轮提示词里"))
        tools.inPrompt = entries.map { it.raw }.toSet()
        assertEquals(catalog, tools.catalog())
        assertEquals(null, tools.mustReadNote())
    }

    @Test fun overBudgetHitsBecomeOverflow() {
        val book = CharacterCard.from(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"艾拉","character_book":{"token_budget":10,"entries":[
                {"keys":["学院"],"content":"短"},{"keys":["学院"],"content":"${"很长".repeat(40)}"}]}}}""",
            ).jsonObject,
        ).book
        val activation = WorldBook.activate(book, listOf("去学院"))
        assertEquals(listOf("短"), activation.triggered.map { it.content })
        assertEquals(1, activation.overflow.size)
    }
}
