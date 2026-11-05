package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.template.TemplateJob
import dev.gorp.app.template.TemplateRenderer
import dev.gorp.app.template.TemplateResult
import dev.gorp.app.template.TemplateVariables
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 辅助阶段的 EJS：成功时只取渲染文本；失败时去掉 EJS 降级，绝不把源码交给模型；没有 EJS 不碰沙箱。 */
class EjsAuxiliaryTest {
    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","description":"人物卡描述","character_book":{"entries":[
            {"id":1,"comment":"设定","content":"前缀<% if (true) { %>正文<% } %>后缀"},
            {"id":2,"comment":"静态","content":"没有模板的条目"}]}}}""",
        ).jsonObject,
    )
    private val entry = card.book!!.entries.first()
    private val turns = listOf(Turn("user", "你好"))
    private val variables = TemplateVariables(
        global = JsonObject(mapOf("g" to JsonPrimitive(1))),
        local = JsonObject(mapOf("l" to JsonPrimitive(2))),
        message = JsonObject(mapOf("m" to JsonPrimitive(3))),
    )

    @Test
    fun rendersEjsAndDropsVariablesAndActivation() = runBlocking {
        var seen: TemplateJob? = null
        val renderer = object : TemplateRenderer {
            override suspend fun render(job: TemplateJob): TemplateResult {
                seen = job
                return TemplateResult(
                    outputs = job.templates.associate { it.id to "渲染后的正文" },
                    // 沙箱里 setvar / activewi 的“结果”故意给出来，辅助阶段必须丢弃。
                    variables = TemplateVariables(global = JsonObject(mapOf("g" to JsonPrimitive(99))), local = JsonObject(mapOf("l" to JsonPrimitive(99)))),
                    activated = listOf(1, 2),
                )
            }
        }
        val out = EjsAuxiliary.render(
            card, "乙", turns, variables, "chat", renderer,
            linkedMapOf("wi:0" to "<% if (true) { %>渲染成功<% } %>", "wi:1" to "静态条目"),
        )
        assertEquals("渲染后的正文", out.texts["wi:0"])
        assertEquals("静态条目", out.texts["wi:1"])
        assertTrue(out.errors.isEmpty())
        assertEquals("preparation", seen!!.runType)
        // 只持有调用方给的变量快照，不写回。
        assertEquals(variables, seen!!.variables)
        // 只把带 EJS 的交给沙箱。
        assertEquals(listOf("wi:0"), seen!!.templates.map { it.id })
        assertEquals(turns, seen!!.messages.map { Turn(it.role, it.text) })
    }

    @Test
    fun sandboxFailureDegradesWithoutSource() = runBlocking {
        val renderer = object : TemplateRenderer {
            override suspend fun render(job: TemplateJob): TemplateResult = throw IllegalStateException("沙箱炸了")
        }
        val out = EjsAuxiliary.render(card, "乙", turns, variables, "chat", renderer, mapOf("wi:0" to "前缀<% if (true) { %>正文<% } %>后缀"))
        assertEquals("前缀正文后缀", out.texts["wi:0"])
        assertTrue(out.errors.any { it.contains("沙箱") })
        assertFalse(out.texts.getValue("wi:0").contains("<%"))
    }

    @Test
    fun entryErrorThatEchoesSourceIsDegraded() = runBlocking {
        val renderer = object : TemplateRenderer {
            override suspend fun render(job: TemplateJob): TemplateResult =
                TemplateResult(outputs = job.templates.associate { it.id to it.text }, errors = listOf("wi:0: 模板出错"))
        }
        val out = EjsAuxiliary.render(card, "乙", turns, variables, "chat", renderer, mapOf("wi:0" to "<% if (true) { %>正文<% } %>"))
        assertFalse(out.texts.getValue("wi:0").contains("<%"))
        assertTrue(out.errors.any { "wi:0" in it })
    }

    @Test
    fun plainTextNeverTouchesTheSandbox() = runBlocking {
        var calls = 0
        val renderer = object : TemplateRenderer {
            override suspend fun render(job: TemplateJob): TemplateResult {
                calls++
                return TemplateResult()
            }
        }
        val out = EjsAuxiliary.render(card, "乙", turns, variables, "chat", renderer, mapOf("wi:0" to "没有模板的条目"))
        assertEquals("没有模板的条目", out.texts["wi:0"])
        assertEquals(0, calls)
    }

    @Test
    fun withoutSandboxTheEntryIsStaticTextOnly() = runBlocking {
        val out = EjsAuxiliary.render(card, "乙", turns, variables, "chat", null, mapOf("wi:0" to "前缀<% if (true) { %>正文<% } %>后缀"))
        assertEquals("前缀正文后缀", out.texts["wi:0"])
        assertTrue(out.errors.isNotEmpty())
        val blank = EjsAuxiliary.render(card, "乙", turns, variables, "chat", null, mapOf("wi:0" to "<% print('只有模板') %>"))
        assertEquals(EjsAuxiliary.OMITTED, blank.texts["wi:0"])
    }

    @Test
    fun stageContextNeverLeaksEjsEvenWithoutRenderedText() {
        val context = Stages.context(card, Macros("乙", "艾拉"), listOf(entry), emptyList(), "乙")
        assertFalse(context.stable.contains("<%"))
        val rendered = Stages.context(card, Macros("乙", "艾拉"), listOf(entry), emptyList(), "乙", entryTexts = mapOf(entry to "渲染后的正文"))
        assertTrue(rendered.stable.contains("渲染后的正文"))
        assertFalse(rendered.stable.contains("<%"))
        // 渲染成空的条目就是空：不能退回原文，否则被 EJS 压掉的内容会漏出来。
        val blank = Stages.context(card, Macros("乙", "艾拉"), listOf(entry), emptyList(), "乙", entryTexts = mapOf(entry to ""))
        assertFalse(blank.stable.contains("正文"))
        assertFalse(blank.stable.contains("<%"))
    }

    @Test
    fun unclosedEjsIsCutInsteadOfLeaked() {
        assertEquals("前缀", EjsAuxiliary.plain("前缀<% 未闭合"))
        assertEquals(EjsAuxiliary.OMITTED, EjsAuxiliary.plain("<% 未闭合"))
    }
}
