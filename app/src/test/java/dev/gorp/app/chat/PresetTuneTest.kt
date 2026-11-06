package dev.gorp.app.chat

import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.card.CardSetups.Person
import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 初始化优化正文预设：思考块统一、文风只开一个、互斥组只开一个且正则联动、人称、旧 profile 不受影响。合成数据。 */
class PresetTuneTest {
    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"合成","description":"阴冷的悬疑故事，雨夜古宅。","tags":["悬疑"],
            "first_mes":"我推开门。我听见雨声。我没有回头。"}}""",
        ).jsonObject,
    )

    private class Item(val id: String, val name: String, val content: String, val enabled: Boolean = true)

    private fun preset(): Preset {
        val items = listOf(
            Item("main", "主提示", "先在<thinking>里想清楚，再写。叙述用{{person}}。"),
            Item("s1", "文风-轻快", "明快活泼的日常。"),
            Item("s2", "文风-悬疑", "悬疑的氛围，雨夜和古宅的压迫感。"),
            Item("s3", "文风-热血", "热血战斗。", enabled = false),
            Item("e1", "小剧场-吐槽", "正文后写一段<tucao>吐槽</tucao>。"),
            Item("e2", "小剧场-弹幕", "正文后写一段<danmu>弹幕</danmu>。", enabled = false),
        )
        val prompts = items.joinToString(",") { "{\"identifier\":\"${it.id}\",\"name\":\"${it.name}\",\"role\":\"system\",\"content\":" + Json.encodeToString(String.serializer(), it.content) + "}" }
        val order = items.joinToString(",") { "{\"identifier\":\"${it.id}\",\"enabled\":${it.enabled}}" }
        val raw = """{"prompts":[$prompts],"prompt_order":[{"character_id":100001,"order":[$order]}],
            "extensions":{"regex_scripts":[
              {"scriptName":"隐藏思考","findRegex":"/<thinking>[\\s\\S]*?<\\/thinking>/g","replaceString":"","placement":[2]},
              {"scriptName":"吐槽美化","findRegex":"/<tucao>([\\s\\S]*?)<\\/tucao>/g","replaceString":"$1","placement":[2]},
              {"scriptName":"弹幕美化","findRegex":"/<danmu>([\\s\\S]*?)<\\/danmu>/g","replaceString":"$1","placement":[2],"disabled":true}
            ]}}"""
        return Preset.parse("合成预设", Json.parseToJsonElement(raw).jsonObject)
    }

    @Test
    fun thinkBlocksBecomeThink() {
        val preset = preset()
        val tune = PresetTune.derive(preset, card)!!
        val tuned = PresetTune.apply(preset, tune)
        val main = tuned.prompts.first { it.identifier == "main" }.content
        assertTrue(main, "<think>" in main && "<thinking>" !in main)
        val hide = tuned.scripts.first { it.name == "隐藏思考" }.find
        assertTrue(hide, "<think>" in hide && "thinking" !in hide)
        assertEquals("<think>a</think>", PresetTune.unifyThink("<thinking>a</thinking>"))
        assertEquals("<think>b</think>", PresetTune.unifyThink("<COT>b</cot>"))
    }

    @Test
    fun onlyTheBestStyleIsOn() {
        val preset = preset()
        val tune = PresetTune.derive(preset, card)!!
        assertEquals("最贴卡的排第一", "s2", tune.styles.first())
        assertTrue(tune.styles.size in 1..3)
        val tuned = PresetTune.apply(preset, tune)
        assertEquals(listOf("s2"), tuned.prompts.filter { PresetTune.isStyle(it) && it.enabled }.map { it.identifier })
        // 其余关闭但保留，可以换。
        assertEquals(3, tuned.prompts.count { PresetTune.isStyle(it) })
        val switched = PresetTune.apply(preset, tune.chooseStyle("s1"))
        assertEquals(listOf("s1"), switched.prompts.filter { PresetTune.isStyle(it) && it.enabled }.map { it.identifier })
    }

    @Test
    fun exclusiveGroupHasOneOnAndRegexFollows() {
        val preset = preset()
        val tune = PresetTune.derive(preset, card)!!
        val group = tune.groups.single()
        assertEquals("小剧场", group.name)
        assertEquals("e1", group.chosen)
        // 每个选项都有对应正则（弹幕那条原本关着，也认得出来）。
        assertEquals(listOf("吐槽美化"), group.options.first { it.entry == "e1" }.regex)
        assertEquals(listOf("弹幕美化"), group.options.first { it.entry == "e2" }.regex)
        assertEquals(emptyList<String>(), PresetTune.problems(tune, preset))
        val on = PresetTune.apply(preset, tune)
        assertTrue(on.regex.any { it.name == "吐槽美化" })
        assertFalse(on.regex.any { it.name == "弹幕美化" })
        // 切到弹幕：条目和正则一起换。
        val danmu = tune.choose("小剧场", "e2")
        val after = PresetTune.apply(preset, danmu)
        assertEquals(listOf("e2"), after.prompts.filter { it.identifier in setOf("e1", "e2") && it.enabled }.map { it.identifier })
        assertTrue(after.regex.any { it.name == "弹幕美化" })
        assertFalse(after.regex.any { it.name == "吐槽美化" })
        assertEquals(emptyList<String>(), PresetTune.problems(danmu, preset))
        // 正则开关和选项对不上时验收报出来。
        val broken = danmu.copy(regex = danmu.regex + ("弹幕美化" to false))
        assertTrue(PresetTune.problems(broken, preset).isNotEmpty())
    }

    @Test
    fun personIsDetectedAndAppliedThroughTheMacro() {
        val preset = preset()
        val tune = PresetTune.derive(preset, card)!!
        assertEquals(Person.FIRST, tune.person)
        assertTrue("叙述用第一人称" in PresetTune.apply(preset, tune).prompts.first { it.identifier == "main" }.content)
        // 卡设置改了人称，下一次组装就生效。
        assertTrue("叙述用第三人称" in PresetTune.apply(preset, tune, Person.THIRD).prompts.first { it.identifier == "main" }.content)
        assertNotNull(PresetTune.personNote(Person.SECOND))
    }

    /**
     * 初始化写的阶段要求（「人称按 {{person}}」）运行时要换掉：宏原文漏进提示词，模型会照抄进正文。
     * 不知道人称时也不能留宏原文。
     */
    @Test
    fun personMacroNeverLeaksIntoThePrompt() {
        val guide = "正文包在 <content> 里，人称按 {{person}}，{{person}}叙述时别跳视角。"
        assertEquals("正文包在 <content> 里，人称按 第二人称，第二人称叙述时别跳视角。", PresetTune.withPerson(guide, Person.SECOND))
        val unknown = PresetTune.withPerson(guide, null)
        assertFalse(unknown, PresetTune.PERSON_MACRO in unknown)
        assertTrue(unknown, PresetTune.PERSON_UNKNOWN in unknown)
        // 没调整、也没人称时，预设里的宏同样换掉；没宏的预设原样返回。
        val preset = preset()
        assertFalse(PresetTune.PERSON_MACRO in PresetTune.apply(preset, null).prompts.first { it.identifier == "main" }.content)
        val plain = preset.copy(prompts = preset.prompts.filter { PresetTune.PERSON_MACRO !in it.content })
        assertTrue(plain === PresetTune.apply(plain, null))
    }

    @Test
    fun oldProfilesAreUntouched() {
        val preset = preset()
        // 旧档案里没有 tune 字段：读出来是 null，预设原样用。
        val old = Json { ignoreUnknownKeys = true }.decodeFromString(CardProfiles.Profile.serializer(), """{"analysis":"旧","write":"旧要求"}""")
        assertNull(old.tune)
        val same = PresetTune.apply(preset, old.tune)
        assertEquals(preset, same)
        assertTrue(same.regex.none { it.name == "弹幕美化" })
        assertTrue(same.prompts.first { it.identifier == "main" }.content.contains("<thinking>"))
    }
}
