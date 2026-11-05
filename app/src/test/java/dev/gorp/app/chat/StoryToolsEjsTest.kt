package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 查书工具里的 EJS：读和搜都只给渲染后的正文，渲染不了就降级，源码不漏给模型。 */
class StoryToolsEjsTest {
    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","character_book":{"entries":[
            {"id":1,"comment":"秘密","content":"开头<% if (true) { %>隐藏正文<% } %>结尾"},
            {"id":2,"comment":"静态","content":"普通的设定"}]}}}""",
        ).jsonObject,
    )

    private fun makeTools(ejs: (suspend (String) -> String)? = null) =
        StoryTools(card.book, Macros("乙", "艾拉"), emptyList(), null, emptyList(), emptyMap(), null, ejs = ejs)

    private fun call(tools: StoryTools, name: String, vararg args: Pair<String, String>) = runBlocking {
        tools.all.first { it.spec.name == name }.run(JsonObject(args.associate { (key, value) -> key to JsonPrimitive(value) }))
    }

    @Test
    fun readEntriesReturnsRenderedText() {
        val tools = makeTools { "渲染后的正文" }
        val out = call(tools, "read_entries", "ids" to "1")
        assertTrue(out.endsWith("渲染后的正文"))
        assertFalse(out.contains("<%"))
    }

    @Test
    fun readEntriesWithoutSandboxNeverLeaksSource() {
        val tools = makeTools()
        val out = call(tools, "read_entries", "ids" to "1")
        assertTrue(out.contains("开头隐藏正文结尾"))
        assertFalse(out.contains("<%"))
        assertTrue(call(tools, "read_entries", "ids" to "2").endsWith("普通的设定"))
    }

    @Test
    fun searchBookMatchesRenderedTextOnly() {
        val tools = makeTools { "渲染后的正文" }
        val out = call(tools, "search_book", "query" to "渲染后")
        assertTrue(out.startsWith("1「秘密」"))
        assertTrue(out.contains("渲染后的正文"))
        assertFalse(out.contains("<%"))
        // EJS 源码里的词不该被搜到，也不会把源码带出来。
        assertFalse(call(tools, "search_book", "query" to "if (true)").contains("1「秘密」"))
    }

    @Test
    fun renderedEntryIsCachedPerToolInstance() {
        var renders = 0
        val tools = makeTools {
            renders++
            "渲染后的正文"
        }
        call(tools, "read_entries", "ids" to "1")
        call(tools, "read_entries", "ids" to "1")
        org.junit.Assert.assertEquals(1, renders)
    }
}
