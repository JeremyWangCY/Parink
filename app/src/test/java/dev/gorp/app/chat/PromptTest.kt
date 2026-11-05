package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.llm.LlmWire
import dev.gorp.app.data.llm.ModelConfig
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import dev.gorp.app.data.llm.Provider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptTest {
    private fun card(book: String = "[]", extra: String = "") = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","description":"{{char}}是骑士","personality":"冷静","system_prompt":"别替{{user}}说话",
            "post_history_instructions":"保持第三人称","first_mes":"*{{char}}抬头*",$extra
            "character_book":{"scan_depth":2,"entries":$book}}}""",
        ).jsonObject,
    )

    private val book = """[
        {"keys":["王都"],"content":"王都在北方","insertion_order":10},
        {"keys":["龙"],"content":"龙已灭绝","insertion_order":5},
        {"keys":["x"],"content":"常驻设定","constant":true},
        {"keys":["长剑"],"secondary_keys":["折断"],"selective":true,"content":"断剑传说","extensions":{"selectiveLogic":0}},
        {"keys":["/月[亮光]/"],"content":"月神","insertion_order":1},
        {"keys":["王都"],"comment":"[mvu_update] 规则","content":"更新规则"},
        {"keys":["王都"],"comment":"[InitialVariables]","content":"初始: 1","enabled":false},
        {"keys":["狼"],"content":"禁用","enabled":false}
    ]"""

    @Test fun systemHoldsStableCardContext() {
        val prompt = PromptBuilder.build(card(book), "小明", listOf(Turn("assistant", "艾拉抬头", opening = true), Turn("user", "你好")))
        assertTrue(prompt.system.startsWith("你是小说续写引擎"))
        assertTrue(prompt.system.contains("【故事设定 · 人物卡】\n名字: 艾拉"))
        assertTrue(prompt.system.contains("设定: 艾拉是骑士\n小明 表示玩家。"))
        assertTrue(prompt.system.contains("【人物卡系统提示】\n别替小明说话"))
        assertTrue(prompt.system.contains("【常驻世界书】\n常驻设定"))
        assertEquals(PromptBuilder.SEED, prompt.messages.take(3).map { it.copy(cache = false) })
        assertTrue("开局对话末尾打断点", prompt.messages[2].cache)
        assertEquals(PromptMessage("assistant", "艾拉抬头"), prompt.messages[3].copy(cache = false))
        assertEquals("【附加要求】\n保持第三人称\n\n【本轮演出指引】\n你好", prompt.messages.last().text)
    }

    @Test fun triggeredEntriesGoToLatestInputOnly() {
        val history = listOf(
            Turn("assistant", "王都的钟声", opening = true),
            Turn("user", "说说龙"),
            Turn("assistant", "很久以前"),
            Turn("user", "去王都，看月光"),
        )
        val last = PromptBuilder.build(card(book), "", history).messages.last().text
        // 开场白不扫描；scan_depth 2 = 本轮输入 + 上一条回复，"说说龙"已在范围外。
        assertTrue(last.startsWith("【本轮世界书上下文】\n月神\n\n王都在北方"))
        assertFalse(last.contains("龙已灭绝"))
        assertFalse(last.contains("更新规则"))
        assertFalse(last.contains("初始"))
    }

    @Test fun selectiveAndHanSingleKey() {
        val entry = card(book).book!!.entries[3]
        assertTrue(WorldBook.matches(entry, listOf("长剑被折断了")))
        assertFalse(WorldBook.matches(entry, listOf("一把长剑")))
        val single = card("""[{"keys":["龙"],"content":"c"}]""").book!!.entries[0]
        assertTrue(WorldBook.matches(single, listOf("看，龙！")))
        assertFalse(WorldBook.matches(single, listOf("恐龙化石")))
    }

    @Test fun claudeAndGeminiAlternate() {
        val merged = LlmWire.alternating(listOf(PromptMessage("assistant", "a"), PromptMessage("user", "b"), PromptMessage("user", "c")))
        assertEquals(listOf("user", "assistant", "user"), merged.map { it.role })
        assertEquals("b\n\nc", merged.last().text)
    }

    @Test fun requestShapes() {
        val prompt = Prompt("系统", listOf(PromptMessage("user", "你好")))
        fun body(provider: Provider, base: String): Pair<String, JsonObject> {
            val request = LlmWire.request(ModelConfig(provider, base, "m", "k"), prompt)
            val buffer = Buffer().also { request.body!!.writeTo(it) }
            return request.url.toString() to Json.parseToJsonElement(buffer.readUtf8()).jsonObject
        }
        val (openAiUrl, openAi) = body(Provider.OPENAI, "https://api.deepseek.com/")
        assertEquals("https://api.deepseek.com/chat/completions", openAiUrl)
        assertEquals("system", openAi["messages"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
        val (claudeUrl, claude) = body(Provider.CLAUDE, "https://api.anthropic.com")
        assertEquals("https://api.anthropic.com/v1/messages", claudeUrl)
        assertEquals("系统", claude["system"]!!.jsonPrimitive.content)
        val (geminiUrl, gemini) = body(Provider.GEMINI, "https://generativelanguage.googleapis.com")
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/m:streamGenerateContent?alt=sse", geminiUrl)
        assertTrue(gemini.containsKey("systemInstruction"))
    }

    @Test fun streamDeltas() {
        assertEquals("你", LlmWire.delta(Provider.OPENAI, """{"choices":[{"delta":{"content":"你"}}]}"""))
        assertNull(LlmWire.delta(Provider.OPENAI, """{"choices":[{"delta":{"reasoning_content":"想"}}]}"""))
        assertEquals("好", LlmWire.delta(Provider.CLAUDE, """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"好"}}"""))
        assertNull(LlmWire.delta(Provider.CLAUDE, """{"type":"message_start","message":{}}"""))
        assertEquals("啊", LlmWire.delta(Provider.GEMINI, """{"candidates":[{"content":{"parts":[{"text":"想","thought":true},{"text":"啊"}]}}]}"""))
        assertEquals("length", LlmWire.finishReason(Provider.OPENAI, """{"choices":[{"delta":{},"finish_reason":"length"}]}"""))
        assertEquals("max_tokens", LlmWire.finishReason(Provider.CLAUDE, """{"type":"message_delta","delta":{"stop_reason":"max_tokens"}}"""))
        assertNull(LlmWire.finishReason(Provider.OPENAI, """{"choices":[{"delta":{"content":"你"},"finish_reason":null}]}"""))
        assertThrows(Exception::class.java) { LlmWire.delta(Provider.CLAUDE, """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""") }
        assertEquals("HTTP 401：bad key", LlmWire.httpError(401, """{"error":{"message":"bad key"}}"""))
    }

    @Test fun personaGoesIntoSystemWithMacros() {
        val prompt = PromptBuilder.build(card(), "小明", listOf(Turn("user", "你好")), persona = "{{user}} 是流浪剑客")
        assertTrue(prompt.system.contains("【玩家人设】\n小明 是流浪剑客"))
        assertFalse(PromptBuilder.build(card(), "小明", listOf(Turn("user", "你好"))).system.contains("玩家人设"))
    }
}
