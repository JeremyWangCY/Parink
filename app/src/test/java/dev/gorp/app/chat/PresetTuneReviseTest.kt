package dev.gorp.app.chat

import dev.gorp.app.data.card.CardSetups.Person
import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 回修改预设调整：换文风、换互斥组默认项、改人称、追加思考标签；逐项校验，坏的只丢那一项。合成数据。 */
class PresetTuneReviseTest {
    private val card = CharacterCard.from(
        Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"合成","first_mes":"我推开门。我听见雨声。"}}""").jsonObject,
    )

    private class Item(val id: String, val name: String, val content: String, val enabled: Boolean = true)

    private fun preset(): Preset {
        val items = listOf(
            Item("main", "主提示", "先在<musing>里想清楚，再写。"),
            Item("s1", "文风-轻快", "明快活泼的日常。"),
            Item("s2", "文风-悬疑", "悬疑的氛围。", enabled = false),
            Item("e1", "小剧场-吐槽", "正文后写一段<tucao>吐槽</tucao>。"),
            Item("e2", "小剧场-弹幕", "正文后写一段<danmu>弹幕</danmu>。", enabled = false),
        )
        val prompts = items.joinToString(",") { "{\"identifier\":\"${it.id}\",\"name\":\"${it.name}\",\"role\":\"system\",\"content\":" + Json.encodeToString(String.serializer(), it.content) + "}" }
        val order = items.joinToString(",") { "{\"identifier\":\"${it.id}\",\"enabled\":${it.enabled}}" }
        val raw = """{"prompts":[$prompts],"prompt_order":[{"character_id":100001,"order":[$order]}],
            "extensions":{"regex_scripts":[
              {"scriptName":"吐槽美化","findRegex":"/<tucao>([\\s\\S]*?)<\\/tucao>/g","replaceString":"$1","placement":[2]},
              {"scriptName":"弹幕美化","findRegex":"/<danmu>([\\s\\S]*?)<\\/danmu>/g","replaceString":"$1","placement":[2],"disabled":true}
            ]}}"""
        return Preset.parse("合成预设", Json.parseToJsonElement(raw).jsonObject)
    }

    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun tune(preset: Preset) = PresetTune(
        styles = listOf("s1", "s2"),
        groups = listOf(PresetTune.Group("小剧场", listOf(PresetTune.Option("e1", "吐槽", listOf("吐槽美化")), PresetTune.Option("e2", "弹幕", listOf("弹幕美化"))), "e1")),
        person = Person.FIRST,
    ).linked().copy(entries = mapOf("s1" to true, "s2" to false, "e1" to true, "e2" to false))

    @Test fun switchesStyleGroupPersonAndThink() {
        val preset = preset()
        val before = tune(preset)
        val revision = PresetTune.revise(
            before,
            obj("""{"style":"s2","groups":{"小剧场":"e2"},"person":"第三人称","think":["musing"],"why":{"文风":"更合悬疑"}}"""),
            preset,
        )
        assertTrue(revision.rejected.toString(), revision.rejected.isEmpty())
        val after = revision.tune
        val tuned = PresetTune.apply(preset, after)
        val on = tuned.prompts.associate { it.identifier to it.enabled }
        assertEquals(true, on["s2"])
        assertEquals(false, on["s1"])
        assertEquals(true, on["e2"])
        assertEquals(false, on["e1"])
        // 正则跟着互斥组联动。
        val regex = tuned.scripts.associate { it.name to it.enabled }
        assertEquals(true, regex["弹幕美化"])
        assertEquals(false, regex["吐槽美化"])
        assertEquals(Person.THIRD, after.person)
        assertTrue(tuned.prompts.first { it.identifier == "main" }.content.contains("<think>"))
        assertTrue(PresetTune.thinkLeftovers(tuned, after.think).isEmpty())
        assertEquals("更合悬疑", after.why["文风"])
        assertEquals("s2", after.styles.first())
        assertTrue(PresetTune.problems(after, preset).isEmpty())
        assertEquals(4, revision.changes.size)
    }

    @Test fun dropsOnlyBadItems() {
        val preset = preset()
        val before = tune(preset)
        val revision = PresetTune.revise(
            before,
            obj("""{"style":"e1","groups":{"小剧场":"s1","不存在":"e1"},"person":"第四人称","think":["<bad tag>"]}"""),
            preset,
        )
        assertEquals(listOf("文风", "互斥组「小剧场」", "互斥组「不存在」", "人称", "思考块"), revision.rejected.map { it.first })
        assertEquals(before, revision.tune)
        assertTrue(revision.changes.isEmpty())
    }

    @Test fun fixPatchAcceptsTuneAndClearsTuneStepError() {
        val preset = preset()
        val run = Workbench.Run("m", tune = tune(preset), errors = mapOf(Workbench.TUNE_STEP to "几次都没过"))
        val patch = Workbench.fix(obj("""{"tune":{"groups":{"小剧场":"e2"},"person":"不知道"},"note":"换小剧场"}"""), run, emptyList(), null, preset = preset)
        assertEquals("e2", patch.run.tune!!.groups.single().chosen)
        assertTrue(patch.changes.single().startsWith("预设调整："))
        assertEquals(listOf("预设调整" to "人称"), patch.rejected.map { it.part to it.name })
        assertTrue(Workbench.TUNE_STEP !in patch.run.errors)
        // 没有预设：整块丢掉，说明原因。
        val none = Workbench.fix(obj("""{"tune":{"person":"第二人称"}}"""), run, emptyList(), null)
        assertEquals(run.tune, none.run.tune)
        assertEquals("tune", none.rejected.single().name)
    }

    @Test fun fixTaskListsTuneOptionsWithIds() {
        val preset = preset()
        val text = PresetTune.options(tune(preset), preset)
        assertTrue(text, text.contains("s2「文风-悬疑」") && text.contains("互斥组「小剧场」选项：e1「小剧场-吐槽」、e2「小剧场-弹幕」"))
        assertEquals(JsonObject(emptyMap()), obj("{}"))
    }
}
