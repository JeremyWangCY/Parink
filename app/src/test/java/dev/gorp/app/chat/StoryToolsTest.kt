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
    fun readsBookVariablesTablesAndHistory() {
        assertEquals(listOf("worldbook_list", "worldbook_grep", "worldbook_read", "read_variables", "read_table", "recall_history"), tools.all.map { it.spec.name })
        tools.inPrompt = setOf(card.book!!.entries[2].raw)
        val list = call("worldbook_list")
        assertTrue(!list.contains("mvu_update") && list.contains("1「龙王」") && list.contains("已在提示词里"))
        assertTrue(call("worldbook_grep", "query" to "城市").startsWith("0「学院」"))
        assertEquals("卡塞尔学院位于路明非的城市", call("worldbook_read", "index" to 0))
        assertEquals("12", call("read_variables", "path" to "角色.艾拉.好感度"))
        assertTrue(!call("read_variables").contains("meta"))
        assertThrows(IllegalArgumentException::class.java) { call("read_variables", "path" to "角色.莉莉") }
        val table = call("read_table", "name" to "人物", "query" to "诺诺")
        assertTrue(table.contains("诺诺") && !table.contains("芬格尔"))
        assertTrue(call("recall_history", "query" to "伞").contains("第 2 楼（路明非）"))
        assertTrue(call("recall_history", "floor" to 1).contains("递来一把伞"))
    }

    @Test
    fun streamsOpenAiToolCallFragments() {
        val stream = ToolStream(Provider.OPENAI)
        listOf(
            """{"choices":[{"delta":{"reasoning_content":"想一想"}}]}""",
            """{"choices":[{"delta":{"content":"先查"}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"worldbook_grep","arguments":""}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"query\":"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"龙王\"}"}}]}}]}""",
            """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
        ).forEach { stream.feed(it) }
        val reply = stream.finish()
        assertEquals("先查", reply.text)
        assertEquals("tool_calls", reply.finish)
        assertEquals("worldbook_grep", reply.calls.single().name)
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

    @Test fun catalogListsEntriesOutsidePromptAndOverflowFirst() {
        val entries = card.book!!.entries
        tools.inPrompt = setOf(entries[0].raw)
        tools.overflow = setOf(entries[2].raw)
        val catalog = tools.catalog()!!
        assertTrue(catalog.contains("写之前先读：\n1「龙王」 龙王 · 4 字"))
        assertTrue("学院" !in catalog.substringAfter("】"))
        assertTrue(call("worldbook_read", "index" to 0).contains("已经在本轮提示词里"))
        tools.inPrompt = entries.map { it.raw }.toSet()
        assertEquals(null, tools.catalog())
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
