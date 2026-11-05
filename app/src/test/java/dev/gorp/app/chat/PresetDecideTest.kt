package dev.gorp.app.chat

import dev.gorp.app.data.card.CardSetups.Person
import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 预设调整由模型判断、程序校验；字面匹配只当提示。合成数据。 */
class PresetDecideTest {
    private val card = CharacterCard.from(
        Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"合成","description":"轻快的校园日常。","first_mes":"我推开门。我听见雨声。我没有回头。"}}""").jsonObject,
    )

    private val preset: Preset = run {
        val items = listOf(
            Triple("main", "主提示", "先在<neixin>里想，再写。叙述用{{person}}。"),
            Triple("s1", "文风-轻快", "明快活泼的日常。"),
            Triple("s2", "文风-悬疑", "悬疑的氛围。"),
            Triple("p1", "笔调一", "冷峻克制的白描。"),
            Triple("e1", "小剧场-吐槽", "正文后写一段<tucao>吐槽</tucao>。"),
            Triple("e2", "小剧场-弹幕", "正文后写一段<danmu>弹幕</danmu>。"),
        )
        val prompts = items.joinToString(",") { (id, name, content) -> "{\"identifier\":\"$id\",\"name\":\"$name\",\"role\":\"system\",\"content\":" + Json.encodeToString(String.serializer(), content) + "}" }
        val order = items.joinToString(",") { "{\"identifier\":\"${it.first}\",\"enabled\":true}" }
        val raw = """{"prompts":[$prompts],"prompt_order":[{"character_id":100001,"order":[$order]}],
            "extensions":{"regex_scripts":[
              {"scriptName":"吐槽美化","findRegex":"/<tucao>([\\s\\S]*?)<\\/tucao>/g","replaceString":"$1","placement":[2]},
              {"scriptName":"弹幕美化","findRegex":"/<danmu>([\\s\\S]*?)<\\/danmu>/g","replaceString":"$1","placement":[2]}
            ]}}"""
        Preset.parse("合成预设", Json.parseToJsonElement(raw).jsonObject)
    }

    private fun decide(reply: String) = PresetTune.decide(Workbench.parseJson(reply), preset, PresetTune.derive(preset, card))

    @Test fun modelChoicesWinAndStayConsistent() {
        val tune = decide(
            """{"styles":["p1","s2"],"style":"p1","styleWhy":"原作是冷峻白描","groups":[{"name":"小剧场","options":["e1","e2"],"chosen":"e2","why":"弹幕更合"}],
               "person":"第三人称","personWhy":"开场白虽用我，卡要求旁观视角","think":["neixin"]}""",
        )
        assertEquals(listOf("p1", "s2"), tune.styles)
        // 字面匹配认成文风的 s1 没被选，关掉；只开 p1。
        assertEquals(mapOf("s1" to false, "s2" to false, "p1" to true), tune.entries.filterKeys { it in setOf("s1", "s2", "p1") })
        assertEquals(Person.THIRD, tune.person)
        assertEquals("弹幕更合", tune.why["小剧场"])
        val applied = PresetTune.apply(preset, tune)
        assertEquals(false, applied.scripts.first { it.name == "吐槽美化" }.enabled)
        assertEquals(true, applied.scripts.first { it.name == "弹幕美化" }.enabled)
        assertTrue(PresetTune.problems(tune, preset).isEmpty())
        // 模型另认的思考标签也统一了。
        assertTrue(PresetTune.thinkLeftovers(applied, tune.think).isEmpty())
        assertTrue("<think>" in applied.prompts.first { it.identifier == "main" }.content)
        assertTrue(PresetTune.thinkLeftovers(PresetTune.apply(preset, PresetTune.derive(preset, card)), listOf("neixin")).isNotEmpty())
        // 验收看得到调整的结果和理由。
        val shown = Workbench.describeTune(tune, preset)
        assertTrue(shown, "开 「笔调一」" in shown && "原作是冷峻白描" in shown && "人称：第三人称" in shown)
    }

    @Test fun badChoicesGoBackToTheModel() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            decide("""{"styles":["s1","nope"],"style":"s2","groups":[{"name":"小剧场","options":["e1"],"chosen":"e2"}],"person":"随便"}""")
        }.message!!
        assertTrue(error, "「nope」不是预设条目的 id" in error)
        assertTrue(error, "style「s2」要是 styles 里的一个" in error)
        assertTrue(error, "至少要两个选项" in error && "chosen「e2」" in error)
        assertTrue(error, "person 要写" in error)
        val overlap = assertThrows(IllegalArgumentException::class.java) {
            decide("""{"styles":["s1"],"style":"s1","groups":[{"name":"a","options":["e1","e2"],"chosen":"e1"},{"name":"b","options":["e2","main"],"chosen":"e2"}],"person":"第一人称"}""")
        }.message!!
        assertTrue(overlap, "同时在两个互斥组里" in overlap)
    }
}
