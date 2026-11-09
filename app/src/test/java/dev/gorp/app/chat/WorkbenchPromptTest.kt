package dev.gorp.app.chat

import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 联网关掉时提示词里不能出现联网工具的名字：模型看见名字就会去调，
 * 而这次根本没给这两个工具，只会白跑一轮再报错。
 */
class WorkbenchPromptTest {
    @Test fun toolLineHidesWebWhenOff() {
        val off = Workbench.toolLine(web = false)
        assertFalse(off, off.contains("web_search"))
        assertFalse(off, off.contains("fetch_url"))
        assertTrue(off, off.contains("search_card"))
    }

    @Test fun toolLineShowsWebWhenOn() {
        val on = Workbench.toolLine(web = true)
        assertTrue(on, on.contains("web_search"))
        assertTrue(on, on.contains("fetch_url"))
        assertTrue(on, on.contains("search_card"))
    }

    /** 填表要求必须写清「哪张表 · 哪一列」，光说「更新进度」验收过不了。 */
    @Test fun guideTaskAsksForTableAndColumn() {
        val text = Workbench.guideTask(card(), preset = null, sheets = null)
        assertTrue(text, text.contains("哪张表"))
        assertTrue(text, text.contains("哪一列"))
        assertTrue(text, text.contains("更新进度"))
    }

    /** 验收那一侧要把「没点名」判成不通过，否则回修不知道改哪。 */
    @Test fun reviewTaskRejectsVagueUpdate() {
        val text = Workbench.reviewTask(card(), CardProfiles.Contract("目标", emptyList(), emptyList()), Workbench.Run(model = "m"), emptyList())
        assertTrue(text, text.contains("不点名的空话"))
    }

    /** 没选聊天预设时，验收不能再拿文风/人称那四项逼模型判不通过。 */
    @Test fun reviewTaskSkipsPresetChecksWithoutAPreset() {
        val text = Workbench.reviewTask(card(), CardProfiles.Contract("目标", emptyList(), emptyList()), Workbench.Run(model = "m"), emptyList())
        assertTrue(text, text.contains("没有聊天预设"))
        assertTrue(text, text.contains("四项不适用"))
        assertFalse(text, text.contains("预设调整逐项核对"))
    }

    /** 有预设的卡仍要逐项核对文风、互斥组、人称、思考块。 */
    @Test fun reviewTaskChecksPresetWhenThereIsOne() {
        val preset = Preset.parse("测试预设", Json.parseToJsonElement("{}").jsonObject)
        val text = Workbench.reviewTask(card(), CardProfiles.Contract("目标", emptyList(), emptyList()), Workbench.Run(model = "m"), emptyList(), preset)
        assertTrue(text, text.contains("预设调整逐项核对"))
        assertFalse(text, text.contains("四项不适用"))
    }

    private fun card() = CharacterCard.from(buildJsonObject { put("name", "测试卡") })
}
