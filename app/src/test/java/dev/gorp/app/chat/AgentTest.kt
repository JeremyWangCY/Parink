package dev.gorp.app.chat

import dev.gorp.app.chat.Agent.Companion.string
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.llm.ModelConfig
import dev.gorp.app.data.llm.Provider
import dev.gorp.app.data.llm.ToolCall
import dev.gorp.app.data.llm.ToolReply
import dev.gorp.app.data.llm.ToolWire
import dev.gorp.app.data.llm.Turn
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTest {
    private val config = ModelConfig(apiKey = "k")
    private val echo = Agent.tool("echo", "回声", mapOf("text" to ("string" to "文本")), describe = { "回声：${it.string("text")}" }) { "听到 ${it.string("text")}" }

    @Test
    fun loopsThroughToolsThenRetriesBadAnswer() = runBlocking {
        val seen = mutableListOf<List<Turn>>()
        val replies = ArrayDeque(
            listOf(
                ToolReply("", listOf(ToolCall("c1", "echo", JsonObject(mapOf("text" to JsonPrimitive("龙"))))), null, "tool_calls"),
                ToolReply("不是数字", emptyList(), null, "stop"),
                ToolReply("42", emptyList(), null, "stop"),
            ),
        )
        val calls = mutableListOf<String>()
        val agent = Agent { _, _, turns, _, _ -> seen += turns.toList(); replies.removeFirst() }
        val answer = agent.run(config, "sys", "任务", listOf(echo), onCall = { calls += it }) { it.trim().toInt() }
        assertEquals(42, answer)
        assertEquals(listOf("回声：龙"), calls)
        val results = seen[1].last() as Turn.Results
        assertEquals("听到 龙", results.results.single().second)
        assertTrue((seen[2].last() as Turn.User).text.startsWith("上面的结果有问题"))
    }

    @Test
    fun stopsOfferingToolsAfterLimit() = runBlocking {
        var offered = -1
        val agent = Agent { _, _, _, tools, _ ->
            offered = tools.size
            if (tools.isEmpty()) ToolReply("好", emptyList(), null, "stop")
            else ToolReply("", listOf(ToolCall("c", "nope", JsonObject(emptyMap()))), null, "tool_calls")
        }
        assertEquals("好", agent.run(config, "", "t", listOf(echo), maxCalls = 2) { it })
        assertEquals(0, offered)
    }

    private val lookup = Agent.tool("lookup", "查本地", mapOf("text" to ("string" to "文本")), describe = { "查：${it.string("text")}" }, local = true) { "查到 ${it.string("text")}" }
    private val web = Agent.tool("web_search", "联网", mapOf("text" to ("string" to "文本")), describe = { "搜：${it.string("text")}" }) { "网上 ${it.string("text")}" }

    @Test
    fun storyStagesCapLocalLookupsAtTwenty() {
        assertEquals(20, Agent.LOCAL_CALLS)
        assertEquals(Agent.LOCAL_CALLS, ChatEngine.PLAN_LOCAL_CALLS)
        assertEquals(Agent.LOCAL_CALLS, ChatEngine.WRITE_LOCAL_CALLS)
        // 防死循环的安全阀还在，单独管联网和插件这类不计入 20 次的工具。
        assertEquals(Agent.SAFETY_CALLS, ChatEngine.PLAN_CALLS)
        assertEquals(Agent.SAFETY_CALLS, ChatEngine.WRITE_CALLS)
        assertTrue(Agent.SAFETY_CALLS >= 64 && Agent.BOOK_CALLS >= 64)
    }

    @Test
    fun localLookupsStopAtLimitButWebAndAnswerContinue() = runBlocking {
        val seen = mutableListOf<List<String>>()
        var last: List<Turn> = emptyList()
        var ran = 0
        val counted = Agent.tool("lookup", "查本地", mapOf("text" to ("string" to "文本")), describe = { "" }, cached = false, local = true) { ran++; "查到" }
        val agent = Agent { _, _, turns, tools, _ ->
            val names = tools.map { it.name }
            seen += names
            last = turns.toList()
            when {
                "lookup" in names -> ToolReply("", listOf(ToolCall("c${seen.size}", "lookup", JsonObject(mapOf("text" to JsonPrimitive("${seen.size}"))))), null, "tool_calls")
                "web_search" in names && seen.count { "lookup" !in it } == 1 -> ToolReply("", listOf(ToolCall("w", "web_search", JsonObject(mapOf("text" to JsonPrimitive("龙"))))), null, "tool_calls")
                else -> ToolReply("写完了", emptyList(), null, "stop")
            }
        }
        val answer = agent.run(config, "", "t", listOf(counted, web), maxCalls = ChatEngine.WRITE_CALLS, localCalls = ChatEngine.WRITE_LOCAL_CALLS) { it }
        assertEquals("写完了", answer)
        assertEquals(20, ran)
        assertEquals(20, seen.count { "lookup" in it })
        // 本地用完后联网照样给。
        assertEquals(listOf("web_search"), seen[20])
        val notes = last.filterIsInstance<Turn.Results>().mapNotNull { it.note }
        assertTrue(notes.any { it.contains("本地查询次数已用完，直接用已有资料继续") })
    }

    @Test
    fun oneBatchCannotOverrunLocalLimit() = runBlocking {
        var ran = 0
        val counted = Agent.tool("lookup", "查本地", mapOf("text" to ("string" to "文本")), describe = { "" }, cached = false, local = true) { ran++; "查到" }
        var asked = 0
        var results: Turn.Results? = null
        val agent = Agent { _, _, turns, tools, _ ->
            asked++
            if (asked == 2) results = turns.last() as Turn.Results
            if (tools.isEmpty()) ToolReply("好", emptyList(), null, "stop")
            else ToolReply("", (1..5).map { ToolCall("c$it", "lookup", JsonObject(mapOf("text" to JsonPrimitive("$it")))) }, null, "tool_calls")
        }
        assertEquals("好", agent.run(config, "", "t", listOf(counted), localCalls = 3) { it })
        assertEquals(3, ran)
        assertEquals(listOf("查到", "查到", "查到"), results!!.results.take(3).map { it.second })
        assertTrue(results!!.results.drop(3).all { it.second.contains("本地查询次数已用完") })
        assertEquals(2, asked)
    }

    @Test
    fun withoutLocalLimitLookupsOnlyHitSafetyValve() = runBlocking {
        var asked = 0
        val agent = Agent { _, _, _, tools, _ ->
            asked++
            if (asked > 30) ToolReply("好", emptyList(), null, "stop")
            else {
                assertTrue(tools.isNotEmpty())
                ToolReply("", listOf(ToolCall("c$asked", "lookup", JsonObject(mapOf("text" to JsonPrimitive("$asked"))))), null, "tool_calls")
            }
        }
        assertEquals("好", agent.run(config, "", "t", listOf(lookup), maxCalls = Agent.SAFETY_CALLS) { it })
        assertEquals(31, asked)
    }

    @Test
    fun stopsOfferingToolsWhenBudgetSpent() = runBlocking {
        val offered = mutableListOf<Int>()
        var spent = 0
        val agent = Agent { _, _, _, tools, _ ->
            offered += tools.size
            spent += 100
            if (tools.isEmpty()) ToolReply("好", emptyList(), null, "stop")
            else ToolReply("", listOf(ToolCall("c$spent", "echo", JsonObject(mapOf("text" to JsonPrimitive("$spent"))))), null, "tool_calls")
        }
        assertEquals("好", agent.run(config, "", "t", listOf(echo), stop = { spent >= 200 }) { it })
        assertEquals(listOf(1, 1, 0), offered)
    }

    @Test
    fun meterNotifiesEachRecord() {
        val meter = dev.gorp.app.data.llm.Meter()
        var changes = 0
        meter.onChange = { changes++; meter.round() }
        meter.stage = "BOOK"
        meter.request(dev.gorp.app.data.llm.Usage(1000, 0, 50), 10, null)
        meter.tool()
        assertEquals(2, changes)
        assertEquals(1000, meter.of("BOOK")?.input)
    }

    @Test
    fun wireRoundTripsOpenAiToolCalls() {
        val body = """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":"","reasoning_content":"想想",
            "tool_calls":[{"id":"call_1","type":"function","function":{"name":"web_search","arguments":"{\"query\": \"龙族\"}"}}],"provider_specific_fields":{}}}]}"""
        val reply = ToolWire.reply(Provider.OPENAI, body)
        assertEquals("龙族", reply.calls.single().arguments["query"]!!.jsonPrimitive.content)
        val turns = listOf(Turn.User("查"), Turn.Assistant(reply.text, reply.calls, reply.raw), Turn.Results(listOf(reply.calls.single() to "结果"), "够了"))
        val request = ToolWire.request(config, "sys", turns, listOf(echo.spec))
        val sent = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
        val messages = sent["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("system", "user", "assistant", "tool", "user"), messages.map { it["role"]!!.jsonPrimitive.content })
        assertEquals("想想", messages[2]["reasoning_content"]!!.jsonPrimitive.content)
        assertTrue("provider_specific_fields" !in messages[2])
        assertEquals("call_1", messages[3]["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("echo", sent["tools"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun claudeToolRequestsMarkCacheBreakpoints() {
        val call = ToolCall("t1", "echo", JsonObject(mapOf("text" to JsonPrimitive("a"))))
        val turns = listOf(Turn.User("任务"), Turn.Assistant("", listOf(call), null), Turn.Results(listOf(call to "结果"), null))
        val request = ToolWire.request(config.copy(provider = Provider.CLAUDE), "系统提示", turns, listOf(echo.spec))
        val sent = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
        val system = sent["system"]!!.jsonArray.single().jsonObject
        assertEquals("系统提示", system["text"]!!.jsonPrimitive.content)
        assertEquals("ephemeral", system["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val last = sent["messages"]!!.jsonArray.last().jsonObject["content"]!!.jsonArray.last().jsonObject
        assertEquals("tool_result", last["type"]!!.jsonPrimitive.content)
        assertTrue("cache_control" in last)
        // 只在末尾打一个，前面的消息不动。
        assertTrue(sent["messages"]!!.jsonArray.dropLast(1).none { "cache_control" in it.toString() })
    }

    @Test
    fun spentKeepsCacheHits() {
        val meter = dev.gorp.app.data.llm.Meter()
        meter.stage = "ANALYZE"
        meter.request(dev.gorp.app.data.llm.Usage(1000, 800, 50), 10, null)
        val spent = dev.gorp.app.data.card.CardProfiles.Spent.merge(emptyMap(), meter.round())["ANALYZE"]!!
        assertEquals(800, spent.cached)
        assertEquals(80, spent.hitRate)
        assertTrue("缓存命中 80%" in spent.brief())
    }

    @Test
    fun wireReadsClaudeAndGemini() {
        val claude = ToolWire.reply(Provider.CLAUDE, """{"content":[{"type":"text","text":"查一下"},{"type":"tool_use","id":"t1","name":"echo","input":{"text":"a"}}],"stop_reason":"tool_use"}""")
        assertEquals("查一下", claude.text)
        assertEquals("t1", claude.calls.single().id)
        assertTrue(claude.raw is JsonArray)
        val gemini = ToolWire.reply(Provider.GEMINI, """{"candidates":[{"content":{"role":"model","parts":[{"text":"想","thought":true},{"functionCall":{"name":"echo","args":{"text":"b"}},"thoughtSignature":"sig"}]},"finishReason":"STOP"}]}""")
        assertEquals("", gemini.text)
        assertEquals("echo", gemini.calls.single().name)
        val request = ToolWire.request(config.copy(provider = Provider.GEMINI), "", listOf(Turn.User("q"), Turn.Assistant("", gemini.calls, gemini.raw)), emptyList())
        assertTrue(Buffer().also { request.body!!.writeTo(it) }.readUtf8().contains("thoughtSignature"))
    }

    @Test
    fun workbenchToolsSearchReadAndTest() = runBlocking {
        val card = CharacterCard.from(Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"艾拉","first_mes":"夜深了 <status/>","description":"卡塞尔学院的学生"}}""").jsonObject)
        val tools = WorkbenchTools(card, Workbench.material(card), null, { null })
        assertTrue(tools.search("卡塞尔").startsWith("#0"))
        assertTrue(tools.read(1, 0).contains("夜深了"))
        assertTrue(tools.webTools.isEmpty())
        val tested = tools.testRegex.run(JsonObject(mapOf("findRegex" to JsonPrimitive("/<status\\/>/g"), "replaceString" to JsonPrimitive("[栏]"), "sample" to JsonPrimitive("a<status/>"))))
        assertEquals("a[栏]", tested)
        assertTrue(tools.checkSheet.run(JsonObject(mapOf("ddl" to JsonPrimitive("CREATE TABLE people (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT -- 名字\n);")))).startsWith("表 people"))
    }
}
