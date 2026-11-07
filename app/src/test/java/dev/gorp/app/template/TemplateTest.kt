package dev.gorp.app.template

import dev.gorp.app.chat.MessageRenderer
import dev.gorp.app.chat.PromptBuilder
import dev.gorp.app.chat.Turn
import dev.gorp.app.chat.WorldBook
import dev.gorp.app.data.card.CharacterCard
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** 用 Node 的 vm 上下文跑 assets 里同一份 runtime.js，模拟 JavaScriptSandbox。没装 Node 时跳过。 */
class TemplateTest {
    private val node = object : TemplateRenderer {
        override suspend fun render(job: TemplateJob): TemplateResult {
            val process = ProcessBuilder("node", "src/test/js/harness.js", "src/main/assets/template").start()
            process.outputStream.use { it.write(TemplateJson.encodeToString(TemplateJob.serializer(), job).toByteArray()) }
            val out = process.inputStream.bufferedReader().readText()
            val err = process.errorStream.bufferedReader().readText()
            process.waitFor(30, TimeUnit.SECONDS)
            check(process.exitValue() == 0) { err }
            return TemplateJson.decodeFromString(TemplateResult.serializer(), out)
        }
    }

    private fun nodeAvailable() = runCatching {
        File("src/test/js/harness.js").exists() && ProcessBuilder("node", "--version").start().waitFor() == 0
    }.getOrDefault(false)

    private fun card(book: String) = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","description":"<%- getvar('称号') %>{{char}}","first_mes":"你好",
            "character_book":{"entries":$book}}}""",
        ).jsonObject,
    )

    private val book = """[
        {"id":1,"comment":"[InitialVariables]","content":"称号: 骑士\n好感: 10\n背包:\n  - 剑","enabled":false},
        {"id":2,"comment":"状态","constant":true,"content":"<% incvar('好感', 5) %>好感 <%= getvar('好感') %>"},
        {"id":3,"keys":["森林"],"content":"<% if (getvar('好感') > 12) { await activewi('秘密') } %>森林很静"},
        {"id":4,"comment":"秘密","keys":["不会命中"],"content":"秘密：<%= getvar('背包')[0] %>"},
        {"id":5,"keys":["森林"],"content":"<% setvar('计数', 1, 'global') %>"},
        {"id":6,"keys":["森林"],"content":"<%= 没定义 %>"}
    ]"""

    @Test fun rendersTemplatesWithVariablesAndForcedEntries() = runBlocking {
        assumeTrue(nodeAvailable())
        val history = listOf(Turn("assistant", "你好", opening = true), Turn("user", "走进森林"))
        val built = PromptBuilder.compose(card(book), "小明", history, node, TemplateVariables(local = buildJsonObject { put("旧", 1) }))
        val system = built.prompt.system
        val last = built.prompt.messages.last().text

        assertTrue(system.contains("设定: 骑士艾拉"))
        assertTrue(system.contains("【常驻世界书】\n好感 15"))
        // activewi 拉进来的条目第二轮才出现，并用同一份初始变量渲染。
        assertTrue(last, last.contains("森林很静"))
        assertTrue(last, last.contains("秘密：剑"))
        // 只写变量的条目渲染为空，不占位置；出错的条目保留原文并报告。
        assertTrue(last.contains("<%= 没定义 %>"))
        assertEquals(1, built.errors.size)

        val vars = built.variables!!
        assertEquals(15, vars.message["好感"]!!.jsonPrimitive.int)
        assertEquals(1, vars.global["计数"]!!.jsonPrimitive.int)
        assertEquals(1, vars.local["旧"]!!.jsonPrimitive.int)
        assertNull(vars.message["称号"]) // 初始变量不落盘，每次重算
    }

    @Test fun startsFromPreviousSnapshot() = runBlocking {
        assumeTrue(nodeAvailable())
        val history = listOf(Turn("user", "走进森林"))
        val base = TemplateVariables(message = buildJsonObject { put("好感", 20) })
        val built = PromptBuilder.compose(card(book), "小明", history, node, base)
        assertTrue(built.prompt.system.contains("好感 25"))
    }

    @Test fun rendersMessageForDisplay() = runBlocking {
        assumeTrue(nodeAvailable())
        val hooks = card(
            """[
            {"comment":"[RENDER:AFTER] 状态栏","constant":true,"enabled":false,"content":"\n[好感 <%= getvar('好感') %>]"},
            {"comment":"[RENDER:BEFORE] 页眉","keys":["不会"],"enabled":false,"content":"不该出现"}
            ]""",
        )
        val history = listOf(Turn("assistant", "你好", opening = true), Turn("user", "嗨"), Turn("assistant", "第<%= message_id %>楼<% setvar('好感', 99) %>"))
        val shown = MessageRenderer.render(hooks, "小明", history, 2, node, TemplateVariables(message = buildJsonObject { put("好感", 7) }))
        // AFTER 条目在正文之后执行，看得到正文写的变量（只在这次渲染里有效，不保存）。
        assertEquals("第2楼\n[好感 99]", shown)
        assertTrue(WorldBook.hasRenderHooks(hooks.book))
    }

    /** 原书里 try/catch、if/else 分块写（`<% } %>` 换行再 `<% catch (e) { %>`）：不再报错降级成静态文字。合成条目。 */
    @Test fun splitTryCatchAndElseBlocksCompile() = runBlocking {
        assumeTrue(nodeAvailable())
        val split = card(
            """[
            {"id":1,"comment":"试","constant":true,"content":"<% try { %>甲<%= 没定义 %><% } %>\n<% catch (e) { %>乙<% } %>"},
            {"id":2,"comment":"修剪","constant":true,"content":"<%_ try { _%>\n丙\n<%_ } _%>\n<%_ finally { _%>\n丁\n<%_ } _%>"},
            {"id":3,"comment":"否则","constant":true,"content":"<% if (getvar('好感') > 100) { %>高<% } %>\n<% else { %>低<% } %>"}
            ]""",
        )
        val built = PromptBuilder.compose(split, "小明", listOf(Turn("user", "你好")), node, TemplateVariables())
        assertEquals(built.errors.joinToString(), 0, built.errors.size)
        val system = built.prompt.system
        assertTrue(system, system.contains("乙") && !system.contains("catch"))
        assertTrue(system, system.contains("丙") && system.contains("丁"))
        assertTrue(system, system.contains("低") && !system.contains("高"))
    }

    @Test fun skipsSandboxWithoutTemplates() = runBlocking {
        val plain = CharacterCard.from(Json.parseToJsonElement("""{"name":"艾拉","description":"骑士"}""").jsonObject)
        val built = PromptBuilder.compose(plain, "小明", listOf(Turn("user", "你好")), { error("不该调用") }, TemplateVariables())
        assertNull(built.variables)
        assertTrue(built.prompt.system.contains("设定: 骑士"))
    }

    @Test fun specialEntriesAndDecorators() {
        val book = card(
            """[
            {"keys":["a"],"content":"@@activate\n常驻"},
            {"keys":["a"],"content":"@@dont_activate\n不触发"},
            {"keys":["a"],"comment":"注入 @INJECT","content":"x"},
            {"keys":["a"],"content":"@@generate_after\n钩子"},
            {"keys":["a"],"content":"@@@转义\n普通"}
            ]""",
        ).book!!
        val activation = WorldBook.activate(book, listOf("a"))
        assertEquals(listOf("常驻"), activation.constant.map(WorldBook::content))
        assertEquals(listOf("@@@转义\n普通"), activation.triggered.map(WorldBook::content))
        val forced = WorldBook.activate(book, listOf("无关"), setOf(1))
        assertEquals(listOf("不触发"), forced.triggered.map(WorldBook::content))
    }

    @Test fun floorVariablesRoundTrip() {
        val floor = FloorVariables(buildJsonObject { put("a", 1) }, buildJsonObject { put("b", JsonPrimitive("x")) })
        assertEquals(floor, FloorVariables.decode(floor.encode()))
        assertEquals(FloorVariables(), FloorVariables.decode("坏数据"))
        assertEquals(FloorVariables(), FloorVariables.decode(null))
    }
}
