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
        val out = EjsAuxiliary.render(card, "乙", turns, variables, "chat", renderer, mapOf("wi:0" to "前缀<% if (true) { %>正文<% } %>后缀", "wi:1" to "名字<%= user %>"))
        // 带控制流的整条不注入；只有输出标签的保留静态文字。
        assertEquals("", out.texts["wi:0"])
        assertEquals("名字", out.texts["wi:1"])
        assertEquals(setOf("wi:0", "wi:1"), out.failed)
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
        val out = EjsAuxiliary.render(card, "乙", turns, variables, "chat", null, mapOf("wi:0" to "前缀<%- user %>后缀"))
        assertEquals("前缀后缀", out.texts["wi:0"])
        assertTrue(out.errors.isNotEmpty())
        val blank = EjsAuxiliary.render(card, "乙", turns, variables, "chat", null, mapOf("wi:0" to "<% if (a) { %>甲<% } %>"))
        assertEquals("", blank.texts["wi:0"])
    }

    @Test
    fun stageContextNeverLeaksEjsEvenWithoutRenderedText() {
        val context = Stages.context(card, Macros("乙", "艾拉"), listOf(entry), emptyList(), "乙")
        assertFalse(context.stable.contains("<%"))
        val rendered = Stages.context(card, Macros("乙", "艾拉"), listOf(entry), emptyList(), "乙", entryTexts = mapOf(entry to "渲染后的正文"))
        // 含 EJS 的常驻条目在历史之后的动态段里，不进稳定前缀。
        assertTrue(rendered.dynamic!!.contains("渲染后的正文"))
        assertFalse(rendered.stable.contains("渲染后的正文"))
        assertFalse(rendered.dynamic!!.contains("<%"))
        // 渲染成空的条目就是空：不能退回原文，否则被 EJS 压掉的内容会漏出来。
        val blank = Stages.context(card, Macros("乙", "艾拉"), listOf(entry), emptyList(), "乙", entryTexts = mapOf(entry to ""))
        assertFalse(blank.stable.contains("正文"))
        assertFalse(blank.stable.contains("<%"))
    }

    @Test
    fun unclosedEjsIsCutInsteadOfLeaked() {
        // 未闭合的标签看不出是不是控制流，整条不注入。
        assertEquals("", EjsAuxiliary.plain("前缀<% 未闭合"))
        assertEquals("", EjsAuxiliary.plain("<% 未闭合"))
    }

    @Test
    fun plainKeepsStaticTextAroundOutputTagsOnly() {
        assertEquals("你好，欢迎来到", EjsAuxiliary.plain("你好<%= user %>，欢迎来到<%- place %>"))
        assertEquals("没有模板", EjsAuxiliary.plain("没有模板"))
    }

    @Test
    fun plainDropsWholeEntryWithControlFlow() {
        // 以前会变成「甲乙」：两个分支都留下，前后矛盾。
        assertEquals("", EjsAuxiliary.plain("<% if (a) { %>甲<% } else { %>乙<% } %>"))
        assertEquals("", EjsAuxiliary.plain("开头<% for (const x of list) { %>项<% } %>"))
        assertEquals("", EjsAuxiliary.plain("前<% if (a) %>后"))
        assertEquals("", EjsAuxiliary.plain("前<%= a %>中<% } %>后"))
    }

    @Test
    fun stageContextSkipsControlFlowEntryInFallback() {
        val branchy = CharacterCard.from(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"艾拉","character_book":{"entries":[
                {"id":1,"comment":"分支","content":"<% if (a) { %>白天<% } else { %>夜晚<% } %>"}]}}}""",
            ).jsonObject,
        )
        val context = Stages.context(branchy, Macros("乙", "艾拉"), branchy.book!!.entries, emptyList(), "乙")
        val all = listOfNotNull(context.stable, context.dynamic, context.conditional, context.triggered).joinToString("\n")
        assertFalse(all.contains("白天"))
        assertFalse(all.contains("夜晚"))
        assertFalse(all.contains("<%"))
    }

    @Test
    fun constantEntriesWithEjsGoAfterHistoryToKeepTheCachePrefixStable() {
        val book = CharacterCard.from(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"艾拉","description":"人物卡描述","character_book":{"entries":[
                {"id":1,"comment":"静态","constant":true,"content":"静态常驻"},
                {"id":2,"comment":"动态","constant":true,"content":"好感<%= getvar('love') %>"}]}}}""",
            ).jsonObject,
        )
        val (static, dynamic) = book.book!!.entries
        val history = listOf(Turn("user", "你好"), Turn("assistant", "你好呀"))
        fun contextFor(love: String) = Stages.context(
            book, Macros("乙", "艾拉"), listOf(static, dynamic), history, "乙", entryTexts = mapOf(static to "静态常驻", dynamic to "好感$love"),
        )
        val first = contextFor("10")
        val second = contextFor("20")
        assertTrue(first.stable.contains("静态常驻"))
        assertFalse(first.stable.contains("好感"))
        // 变量变了，稳定前缀不变。
        assertEquals(first.stable, second.stable)
        assertTrue(first.dynamic!!.contains("好感10"))
        // 进提示词时排在历史之后，不打缓存断点。
        val prompt = Stages.update(first, emptyList(), emptyMap(), "新正文", null, null)
        val texts = prompt.messages.map { it.text }
        val historyAt = texts.indexOfFirst { it.contains("你好呀") }
        val dynamicAt = texts.indexOfFirst { it.contains("好感10") }
        assertTrue(historyAt >= 0 && dynamicAt > historyAt)
        assertFalse(prompt.messages[dynamicAt].cache)
    }

    @Test
    fun activatedEntriesAreAppendedReadOnly() = runBlocking {
        val book = CharacterCard.from(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"艾拉","description":"人物卡描述","character_book":{"entries":[
                {"id":1,"comment":"开关","constant":true,"content":"<% activewi('秘密') %>表面"},
                {"id":2,"comment":"秘密","content":"秘密<%= 1 %>内容"},
                {"id":3,"comment":"无关","content":"无关内容"}]}}}""",
            ).jsonObject,
        )
        val (switch, secret) = book.book!!.entries
        val jobs = mutableListOf<TemplateJob>()
        val tag = Regex("<%[\\s\\S]*?%>")
        val renderer = TemplateRenderer { job ->
            jobs += job
            TemplateResult(
                outputs = job.templates.associate { it.id to it.text.replace(tag, "") },
                activated = if (jobs.size == 1) listOf(2) else listOf(3),
                variables = TemplateVariables(global = JsonObject(mapOf("g" to JsonPrimitive(99)))),
            )
        }
        val staged = EjsAuxiliary.stage(book, "乙", turns, variables, "chat", renderer, Macros("乙", "艾拉"), listOf(switch))
        assertEquals(listOf(secret), staged.activated)
        assertEquals("秘密内容", staged.entryTexts[secret])
        assertEquals("表面", staged.entryTexts[switch])
        assertEquals("人物卡描述", staged.cardText)
        // 只追一层：被激活条目再 activewi 的不再拉；两次都只拿调用方的变量快照。
        assertEquals(2, jobs.size)
        assertTrue(jobs.all { it.variables == variables })
        val context = Stages.context(book, Macros("乙", "艾拉"), listOf(switch), turns, "乙", triggered = staged.activated, entryTexts = staged.entryTexts, cardText = staged.cardText)
        assertTrue(context.triggered!!.contains("秘密内容"))

        jobs.clear()
        val quiet = TemplateRenderer { job -> jobs += job; TemplateResult(outputs = job.templates.associate { it.id to "渲染" }) }
        val none = EjsAuxiliary.stage(book, "乙", turns, variables, "chat", quiet, Macros("乙", "艾拉"), listOf(switch))
        assertTrue(none.activated.isEmpty())
        // 没有激活就不多跑沙箱。
        assertEquals(1, jobs.size)
    }
}
