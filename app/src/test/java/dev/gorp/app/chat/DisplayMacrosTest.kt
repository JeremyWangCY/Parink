package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 显示时的宏：MVU 的 stat_data 要能按名字取到值，带说明的 [值, "说明"] 只给值。 */
class DisplayMacrosTest {
    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","first_mes":"艾拉在门口等你。\\n<initvar>{\"体力\":[100,\"0-100\"],\"好感度\":0,\"角色\":{\"艾拉\":{\"好感度\":12}}}</initvar>\\n\n<mvu-status/>","extensions":{"regex_scripts":[
              {"scriptName":"状态面板","findRegex":"/<mvu-status\\s*\\/?>/g","replaceString":"<div>体力 {{体力}} · 好感 {{好感度}} · {{角色.艾拉.好感度}}</div>","placement":[2],"markdownOnly":true},
              {"scriptName":"隐藏初值","findRegex":"/<initvar>[\\s\\S]*?<\\/initvar>/g","replaceString":"","placement":[2],"markdownOnly":true}
            ]}}}""",
        ).jsonObject,
    )

    @Test fun statValuesBecomeMacros() {
        val stat = Mvu.initial(card, card.openings.first().text)!!
        val values = Mvu.macroValues(stat)
        assertEquals("100", values["体力"])
        assertEquals("0", values["好感度"])
        assertEquals("12", values["角色.艾拉.好感度"])
        // 没给值时宏原样保留（不认识的宏不展开），给了才换成值。
        assertEquals("<div>体力 {{体力}} · 好感 {{好感度}}</div>", Macros("小明", "艾拉").render("<div>体力 {{体力}} · 好感 {{好感度}}</div>"))
        val withStat = Macros("小明", "艾拉", values = values).render("<div>体力 {{体力}} · 好感 {{好感度}}</div>")
        assertEquals("<div>体力 100 · 好感 0</div>", withStat)
    }

    @Test fun openingShowsValuesNotProtocolBlocks() {
        val opening = card.openings.first().text
        val stat = Mvu.initial(card, opening)!!
        val shown = CardRegex.apply(Mvu.strip(opening), CardRegex.scripts(card), user = false, depth = 0, display = true, Macros("小明", "艾拉", values = Mvu.macroValues(stat)))
        assertFalse(shown, shown.contains("initvar"))
        assertFalse(shown, shown.contains("mvu-status"))
        assertTrue(shown, shown.contains("体力 100 · 好感 0 · 12"))
    }
}
