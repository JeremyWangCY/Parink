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

    private fun makeTools(card: CharacterCard = this.card, ejs: (suspend (Map<String, String>) -> Map<String, String>)? = null) =
        StoryTools(card.book, Macros("乙", "艾拉"), emptyList(), null, emptyList(), emptyMap(), null, ejs = ejs)

    private fun constant(text: String): suspend (Map<String, String>) -> Map<String, String> = { texts -> texts.mapValues { text } }

    private fun call(tools: StoryTools, name: String, vararg args: Pair<String, String>) = runBlocking {
        tools.all.first { it.spec.name == name }.run(JsonObject(args.associate { (key, value) -> key to JsonPrimitive(value) }))
    }

    @Test
    fun readEntriesReturnsRenderedText() {
        val tools = makeTools(ejs = constant("渲染后的正文"))
        val out = call(tools, "read_entries", "ids" to "1")
        assertTrue(out.endsWith("渲染后的正文"))
        assertFalse(out.contains("<%"))
    }

    @Test
    fun readEntriesWithoutSandboxNeverLeaksSource() {
        val tools = makeTools()
        val out = call(tools, "read_entries", "ids" to "1")
        // 带控制流的条目降级时整条不给，换成占位。
        assertTrue(out.endsWith(EjsAuxiliary.OMITTED))
        assertFalse(out.contains("隐藏正文"))
        assertFalse(out.contains("<%"))
        assertTrue(call(tools, "read_entries", "ids" to "2").endsWith("普通的设定"))
    }

    @Test
    fun searchBookMatchesRenderedTextOnly() {
        val tools = makeTools(ejs = constant("渲染后的正文"))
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
        val tools = makeTools { texts ->
            renders++
            texts.mapValues { "渲染后的正文" }
        }
        call(tools, "read_entries", "ids" to "1")
        call(tools, "read_entries", "ids" to "1")
        org.junit.Assert.assertEquals(1, renders)
    }

    @Test
    fun searchBookRendersAllEjsEntriesInOneBatch() {
        val many = CharacterCard.from(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"艾拉","character_book":{"entries":[""" +
                    (1..6).joinToString(",") { """{"id":$it,"comment":"条目$it","content":"第${it}条<%= x %>"}""" } +
                    """,{"id":7,"comment":"静态","content":"普通的设定"}]}}}""",
            ).jsonObject,
        )
        val batches = mutableListOf<Set<String>>()
        val tools = makeTools(many) { texts ->
            batches += texts.keys
            texts.mapValues { (id, _) -> "渲染$id" }
        }
        assertTrue(call(tools, "search_book", "query" to "渲染").contains("渲染6"))
        call(tools, "search_book", "query" to "别的")
        call(tools, "read_entries", "ids" to "3,5")
        org.junit.Assert.assertEquals(1, batches.size)
        org.junit.Assert.assertEquals(6, batches.single().size)
        assertTrue(call(tools, "read_entries", "ids" to "4").endsWith("渲染4"))
        org.junit.Assert.assertEquals(1, batches.size)
    }

    @Test
    fun renderedBlankStaysBlankWithoutPlaceholder() {
        val tools = makeTools(ejs = constant(""))
        val out = call(tools, "read_entries", "ids" to "1")
        assertFalse(out.contains(EjsAuxiliary.OMITTED))
        assertFalse(out.contains("<%"))
    }
}
