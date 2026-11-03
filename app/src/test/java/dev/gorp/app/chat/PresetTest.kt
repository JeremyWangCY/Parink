package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.llm.LlmWire
import dev.gorp.app.data.llm.ModelConfig
import dev.gorp.app.data.llm.PromptMessage
import dev.gorp.app.data.llm.Provider
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PresetTest {
    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","description":"{{char}}是骑士","personality":"冷静","scenario":"王都",
            "character_book":{"entries":[
              {"keys":["x"],"content":"前置设定","constant":true,"position":"before_char"},
              {"keys":["x"],"content":"后置设定","constant":true,"position":"after_char"},
              {"keys":["x"],"content":"深度设定","constant":true,"extensions":{"position":4,"depth":1,"role":1}}
            ]}}}""",
        ).jsonObject,
    )

    private fun prompt(id: String, content: String = "", role: String = "system", marker: Boolean = false, position: Int = 0, depth: Int = 4) =
        """{"identifier":"$id","name":"$id","role":"$role","content":${Json.encodeToString(String.serializer(), content)},"marker":$marker,"injection_position":$position,"injection_depth":$depth}"""

    private val raw = Json.parseToJsonElement(
        """{"temperature":0.8,"top_p":1,"openai_max_tokens":30000,"squash_system_messages":true,"wi_format":"<wi>{0}</wi>",
        "scenario_format":"[场景: {{scenario}}]","personality_format":"[{{char}}的性格: {{personality}}]",
        "prompts":[
          ${prompt("init", "{{setvar::style::简洁}}")},
          ${prompt("main", "主提示，风格{{getvar::style}}")},
          ${prompt("worldInfoBefore", marker = true)},
          ${prompt("charDescription", marker = true)},
          ${prompt("charPersonality", marker = true)},
          ${prompt("scenario", marker = true)},
          ${prompt("worldInfoAfter", marker = true)},
          ${prompt("chatHistory", marker = true)},
          ${prompt("deep", "深度提醒", position = 1, depth = 0)},
          ${prompt("input", "玩家说：{{lastUserMessage}}", role = "user")},
          ${prompt("off", "关掉的")},
          ${prompt("prefill", "<think>", role = "assistant")}
        ],
        "prompt_order":[
          {"character_id":100000,"order":[{"identifier":"main","enabled":true}]},
          {"character_id":100001,"order":[
            {"identifier":"init","enabled":true},{"identifier":"main","enabled":true},{"identifier":"worldInfoBefore","enabled":true},
            {"identifier":"charDescription","enabled":true},{"identifier":"charPersonality","enabled":true},{"identifier":"scenario","enabled":true},
            {"identifier":"worldInfoAfter","enabled":true},{"identifier":"chatHistory","enabled":true},{"identifier":"deep","enabled":true},
            {"identifier":"input","enabled":true},{"identifier":"off","enabled":false},{"identifier":"prefill","enabled":true}
          ]}
        ],
        "extensions":{"regex_scripts":[{"scriptName":"删思考","findRegex":"/<think>[\\s\\S]*?</think>/g","replaceString":"","placement":[2],"promptOnly":true}]}}""",
    ).jsonObject

    private val preset = Preset.parse("测试", raw)

    @Test fun parsesGlobalOrder() {
        assertEquals(12, preset.prompts.size)
        assertEquals("init", preset.prompts.first().identifier)
        assertFalse(preset.prompts.first { it.identifier == "off" }.enabled)
        assertEquals(0.8, preset.sampling.temperature)
        assertEquals(null, preset.sampling.topP)
        assertEquals(30000, preset.sampling.maxTokens)
        assertEquals(1, preset.regex.size)
    }

    @Test fun assemblesInPromptOrder() {
        val history = listOf(Turn("assistant", "你好", opening = true), Turn("user", "拔剑"), Turn("assistant", "<think>想</think>她拔剑"), Turn("user", "前进"))
        val prompt = PromptBuilder.build(card, "小明", history, preset)
        assertEquals("", prompt.system)
        val roles = prompt.messages.map { it.role }
        assertEquals(listOf("system", "assistant", "user", "assistant", "user", "user", "system", "user", "assistant"), roles)
        // 开头的系统条目合成一条：setvar 先于 getvar，人物卡字段套格式，世界书套 wi_format。
        assertEquals(
            "主提示，风格简洁\n<wi>前置设定</wi>\n艾拉是骑士\n[艾拉的性格: 冷静]\n[场景: 王都]\n<wi>后置设定</wi>",
            prompt.messages[0].text,
        )
        // 深度 1 的世界书（user）插在最后一条玩家消息前；预设正则删掉了发给模型的思考。
        assertEquals("她拔剑", prompt.messages[3].text)
        assertEquals("深度设定", prompt.messages[4].text)
        assertEquals("前进", prompt.messages[5].text)
        assertEquals("深度提醒", prompt.messages[6].text)
        assertEquals("玩家说：前进", prompt.messages[7].text)
        assertEquals(PromptMessage("assistant", "<think>"), prompt.messages.last())
        assertFalse(prompt.messages.any { it.text.contains("关掉的") })
    }

    @Test fun cardSystemPromptOverridesMain() {
        val custom = CharacterCard.from(Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"艾拉","system_prompt":"卡片：{{original}}"}}""").jsonObject)
        val prompt = PromptBuilder.build(custom, "", listOf(Turn("user", "嗨")), preset)
        assertTrue(prompt.messages[0].text.startsWith("卡片：主提示，风格简洁"))
    }

    @Test fun claudeFoldsSystemMessages() {
        val prompt = PromptBuilder.build(card, "", listOf(Turn("user", "嗨")), preset)
        val config = ModelConfig(Provider.CLAUDE, apiKey = "k", maxTokens = 16000)
        val body = Json.parseToJsonElement(Buffer().also { LlmWire.request(config, prompt).body!!.writeTo(it) }.readUtf8()).jsonObject
        assertTrue(body["system"]!!.jsonPrimitive.content.startsWith("主提示"))
        assertEquals("16000", body["max_tokens"]!!.jsonPrimitive.content)
        assertEquals("0.8", body["temperature"]!!.jsonPrimitive.content)
        val roles = body["messages"]!!.jsonArray.map { it.jsonObject["role"]!!.jsonPrimitive.content }
        assertEquals(listOf("user", "assistant"), roles)
    }

    @Test fun rollAndHostMacros() {
        val macros = Macros("小明", "艾拉", random = Random(1), values = mapOf("lastUserMessage" to "前进"))
        assertEquals("前进", macros.render("{{lastusermessage}}"))
        val roll = macros.render("{{roll 1d6}}").toInt()
        assertTrue(roll in 1..6)
        assertEquals("7", Macros("", "", random = Random(1)).render("{{roll::d1+6}}"))
        assertTrue(macros.render("{{roll 20}}").toInt() in 1..20)
    }
}
