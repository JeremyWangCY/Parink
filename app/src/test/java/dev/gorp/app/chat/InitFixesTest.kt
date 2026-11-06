package dev.gorp.app.chat

import dev.gorp.app.data.card.CardProfiles.Check
import dev.gorp.app.data.card.CardSetups.Person
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 第 1 组实测暴露的初始化问题：整组摘掉、新增正则补名、带 ~ 的思考标签、模型与程序检查去重、填表知道第几轮。合成数据。 */
class InitFixesTest {
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun preset(main: String = "正文。"): Preset = Preset.parse(
        "合成预设",
        obj(
            """{"prompts":[
                {"identifier":"main","name":"主提示","role":"system","content":${Json.encodeToString(String.serializer(), main)}},
                {"identifier":"n1","name":"尺度-收敛","role":"system","content":"收敛。"},
                {"identifier":"n2","name":"尺度-放开","role":"system","content":"放开。"}
              ],"prompt_order":[{"character_id":100001,"order":[
                {"identifier":"main","enabled":true},{"identifier":"n1","enabled":true},{"identifier":"n2","enabled":false}
              ]}]}""",
        ),
    )

    @Test fun emptyOptionRemovesTheWholeGroup() {
        val tune = PresetTune(
            styles = emptyList(),
            groups = listOf(PresetTune.Group("尺度", listOf(PresetTune.Option("n1", "收敛"), PresetTune.Option("n2", "放开")), "n1")),
            person = Person.FIRST,
        ).linked()
        val revision = PresetTune.revise(tune, obj("""{"groups":{"尺度":""}}"""), preset())
        assertTrue(revision.rejected.toString(), revision.rejected.isEmpty())
        assertTrue(revision.tune.groups.isEmpty())
        // 给错选项名时，报错里告诉模型空字符串能整组摘掉。
        val wrong = PresetTune.revise(tune, obj("""{"groups":{"尺度":"n9"}}"""), preset())
        assertTrue(wrong.rejected.single().second.contains("空字符串"))
    }

    @Test fun addedRegexWithoutNameGetsOne() {
        val reply = """[{"action":"add","findRegex":"/<aside>[\\s\\S]*?<\\/aside>/g","replaceString":"","reason":"隐藏旁白块"},
            {"action":"add","scriptName":"折叠状态栏","findRegex":"/<status>/g","replaceString":""}]"""
        val out = Workbench.regex(Workbench.parseJson(reply), JsonArray(emptyList()))
        val names = out.map { (it as JsonObject)["scriptName"]!!.jsonPrimitive.content }
        assertEquals(listOf("GoRP：隐藏旁白块", "折叠状态栏"), names)
        assertTrue(out.all { (it as JsonObject)["id"] != null })
    }

    @Test fun thinkTagsWithTildeAreUnifiedAndNotNested() {
        assertEquals("<think>计划</think>正文", PresetTune.unifyThink("<think>\n<konatan_planning~>计划</konatan_planning~>\n</think>正文"))
        assertEquals("<think>a</think>", PresetTune.unifyThink("<think_nya~>a</think_nya~>"))
        // 没有旧标签的原样返回，已有的 <think> 不动。
        assertEquals("<think>\n<think>x</think></think>", PresetTune.unifyThink("<think>\n<think>x</think></think>"))
        // 外层包了 <think>、里面还留着旧标签的，验收要查得出来。
        val left = PresetTune.thinkLeftovers(preset("<think><konatan_planning~>先想</konatan_planning~></think>"))
        assertEquals(listOf("<konatan_planning~>"), left)
    }

    @Test fun modelCheckRepeatingAProgramCheckCountsOnce() {
        val program = listOf(
            Check("互斥组正则", false, "互斥组「NSFW」四选一，选项缺对应正则"),
            Check("思考块已统一", true, "无残留"),
        )
        val model = listOf(
            Check("NSFW 无法联动", false, "NSFW 四个选项没有正则可以跟着切换"),
            Check("开局入口", false, "首轮建议里没有两条开局入口"),
            Check("文风", true, "合适"),
        )
        val merged = Workbench.dedupe(program, model)
        assertTrue(merged[0].advice)
        assertTrue(merged[0].note.contains("互斥组正则"))
        assertFalse(merged[1].advice)
        assertEquals(model[2], merged[2])
        // 程序检查都过了，模型项不动。
        assertEquals(model, Workbench.dedupe(program.map { it.copy(pass = true) }, model))
    }

    @Test fun fillStageIsToldWhichRound() {
        val context = Stages.Context("【人物卡：合成】测试", "【最近的正文】\n他推开门。", null)
        fun all(round: Int) = Stages.update(context, emptyList(), emptyMap(), "他推开门。", null, null, round = round)
            .let { (listOf(it.system) + it.messages.map { m -> m.text }).joinToString("\n") }
        assertTrue(all(1).contains("首轮"))
        assertTrue(all(3).contains("第 3 轮"))
        assertFalse(all(0).contains("【本轮】"))
        // 轮次只进用户消息，不动 system，缓存前缀不变。
        val a = Stages.update(context, emptyList(), emptyMap(), "他推开门。", null, null, round = 1)
        val b = Stages.update(context, emptyList(), emptyMap(), "他推开门。", null, null, round = 2)
        assertEquals(a.system, b.system)
    }
}
