package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.llm.LlmWire
import dev.gorp.app.data.llm.ModelConfig
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import dev.gorp.app.data.llm.Provider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 缓存断点的位置、触发条目挪到末尾、「世界书按原位置」兼容开关。合成数据。 */
class PromptCacheTest {
    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","description":"骑士","first_mes":"开场",
            "character_book":{"entries":[
              {"keys":["x"],"content":"常驻设定","constant":true,"position":"before_char"},
              {"keys":["王都"],"content":"王都在北方","position":"before_char"},
              {"keys":["龙"],"content":"龙在深处","constant":true,"position":"at_depth","extensions":{"position":4,"depth":2,"role":0}}
            ]}}}""",
        ).jsonObject,
    )

    private val preset = Preset.parse(
        "合成",
        Json.parseToJsonElement(
            """{"wi_format":"<wi>{0}</wi>","prompts":[
              {"identifier":"main","name":"main","role":"system","content":"主提示"},
              {"identifier":"worldInfoBefore","name":"wib","marker":true},
              {"identifier":"charDescription","name":"desc","marker":true},
              {"identifier":"chatHistory","name":"hist","marker":true}
            ]}""",
        ).jsonObject,
    )

    private val history = listOf(Turn("assistant", "开场", opening = true), Turn("user", "去王都找龙"), Turn("assistant", "她点头"), Turn("user", "出发去王都，小心龙"))

    @Test
    fun triggeredEntriesMoveToTheEndUnlessLegacy() {
        val moved = PromptBuilder.build(card, "小明", history, preset, lead = "【输出格式】标签")
        assertEquals("【输出格式】标签", moved.system)
        // 断点之前（历史前）是每轮一样的部分。
        fun head(prompt: dev.gorp.app.data.llm.Prompt) = prompt.messages.take(prompt.messages.indexOfFirst { it.cache } + 1).joinToString("\n") { it.text }
        assertTrue(head(moved), "<wi>常驻设定</wi>" in head(moved))
        assertFalse("触发的不在前面", "王都在北方" in head(moved))
        // 挪到历史末尾（深度 0），在最后一条玩家消息之后；自己指定深度的照原样。
        val at = moved.messages.indexOfFirst { "王都在北方" in it.text }
        assertTrue(moved.messages.joinToString(" | ") { it.role + ":" + it.text }, at > moved.messages.indexOfLast { it.role == "user" && "出发" in it.text })
        assertTrue(moved.messages.joinToString(" | ") { it.role + ":" + it.text }, moved.messages.any { it.text == "龙在深处" })
        // 兼容开关打开：照 ST 放回 worldInfoBefore。
        val legacy = PromptBuilder.build(card, "小明", history, preset, legacyWorld = true)
        assertTrue("<wi>常驻设定\n王都在北方</wi>" in head(legacy))
        assertEquals(1, legacy.messages.count { "王都在北方" in it.text })
    }

    @Test
    fun breakpointsSitBeforeHistoryAndOnTheLastReply() {
        val moved = PromptBuilder.build(card, "小明", history, preset)
        val first = moved.messages.indexOfFirst { it.cache }
        assertTrue(moved.messages.indexOfFirst { it.text == "主提示" } < first)
        assertEquals("历史前一条", "开场", moved.messages[first + 1].text)
        assertEquals("她点头", moved.messages.last { it.cache }.text)
        assertEquals(2, moved.messages.count { it.cache })
        // 不用预设的路径：开局对话末尾和最后一条回复。
        val plain = PromptBuilder.build(card, "小明", history)
        assertEquals(listOf(PromptBuilder.SEED.last().text, "她点头"), plain.messages.filter { it.cache }.map { it.text })
        assertFalse("没触发的不进 system", "王都在北方" in plain.system)
        assertTrue("王都在北方" in plain.messages.last().text)
        assertTrue("王都在北方" in PromptBuilder.build(card, "小明", history, legacyWorld = true).system)
    }

    private fun claude(prompt: Prompt): JsonObject {
        val config = ModelConfig(Provider.CLAUDE, apiKey = "k", maxTokens = 1000)
        return Json.parseToJsonElement(Buffer().also { LlmWire.request(config, prompt).body!!.writeTo(it) }.readUtf8()).jsonObject
    }

    @Test
    fun claudeGetsCacheControlOnMarkedBlocks() {
        val prompt = Prompt(
            "系统", listOf(PromptMessage("user", "稳定", cache = true), PromptMessage("user", "历史", cache = true), PromptMessage("user", "本轮")),
        )
        val body = claude(prompt)
        assertTrue(body["system"] is JsonArray)
        assertTrue(body["system"]!!.jsonArray.first().jsonObject.containsKey("cache_control"))
        val messages = body["messages"]!!.jsonArray
        assertEquals("相邻的 user 合成一条", 1, messages.size)
        val blocks = messages.first().jsonObject["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("稳定", "历史", "本轮"), blocks.map { it["text"]!!.jsonPrimitive.content })
        assertEquals(listOf(true, true, false), blocks.map { it.containsKey("cache_control") })
        // 没标断点的照旧发纯文本。
        val plain = claude(Prompt("系统", listOf(PromptMessage("user", "嗨"))))
        assertEquals("系统", plain["system"]!!.jsonPrimitive.content)
        // 最多 3 个消息断点（加 system 一共 4 个）。
        val many = claude(Prompt("s", (1..6).map { PromptMessage(if (it % 2 == 0) "assistant" else "user", "第$it", cache = true) }))
        val marks = many["messages"]!!.jsonArray.flatMap { it.jsonObject["content"]!!.jsonArray }.count { it.jsonObject.containsKey("cache_control") }
        assertEquals(LlmWire.MESSAGE_BREAKPOINTS, marks)
    }

    @Test
    fun stageStablePrefixIsTheSameAcrossTurns() {
        val one = Stages.plan(Stages.Context("【人物卡】合成", "第一轮"), null, "去王都", "构思要求")
        val two = Stages.plan(Stages.Context("【人物卡】合成", "第一轮\n\n第二轮"), "【前情纪要】x", "找龙", "构思要求")
        assertEquals(one.system, two.system)
        assertEquals(one.messages.first(), two.messages.first())
        assertTrue(two.messages[1].text.startsWith(one.messages[1].text))
    }
}
