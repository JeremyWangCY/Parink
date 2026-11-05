package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 检定开关：候选行动固定 6 条，开着 3 条检定 3 条不检定，关着全不检定。全部用合成数据。 */
class ChecksTest {
    private fun suggestTable(rows: Int? = 6) = Sheet(
        "检定建议表",
        "CREATE TABLE t_suggest (\n  row_id INTEGER PRIMARY KEY" + (rows?.let { " CHECK(row_id BETWEEN 1 AND $it)" } ?: "") +
            ", -- 行号\n  text TEXT, -- 展示文本\n  dice TEXT -- 骰子命令\n);",
    )

    private fun data(vararg commands: String): TableData = mapOf(
        "t_suggest" to commands.mapIndexed { i, c -> mapOf("row_id" to "${i + 1}", "text" to "行动 ${i + 1}", "dice" to c) },
    )

    private val roll = "检定 主角 敏捷 难度=12"

    @Test
    fun promptFollowsTheSwitch() {
        val on = Checks.rules(suggestTable(), true)
        assertTrue(on, "固定 6 条" in on)
        assertTrue(on, "其中 3 条需要检定" in on)
        assertTrue(on, "另外 3 条不需要检定" in on)
        val off = Checks.rules(suggestTable(), false)
        assertTrue(off, "6 条都不需要检定" in off)
        assertFalse(off, "需要检定：" in off)
    }

    @Test
    fun fillPromptCarriesTheRulesOnlyWhenThereIsASuggestionTable() {
        fun fill(sheets: List<Sheet>, checks: Boolean) =
            Stages.update(null, "【人物卡】合成", sheets, emptyMap(), "他推开门。", null, null, checks = checks).messages.last().text
        assertTrue("其中 3 条需要检定" in fill(listOf(suggestTable()), true))
        assertTrue("6 条都不需要检定" in fill(listOf(suggestTable()), false))
        assertFalse("候选行动（" in fill(emptyList(), true))
    }

    @Test
    fun threeAndThreeIsChecked() {
        assertNull(Checks.problem(listOf(suggestTable()), data(roll, roll, roll, "无", "无", "必成"), true))
        // 检定条数不对、条数不对，都交回去重写。
        val wrong = Checks.problem(listOf(suggestTable()), data(roll, roll, "无", "无", "无", "无"), true)!!
        assertTrue(wrong, "DELETE" in wrong && "2 条要检定" in wrong)
        assertTrue(Checks.problem(listOf(suggestTable()), data(roll, roll, roll, "无", "无"), true)!!.contains("5 条"))
        // 关着时一条都不该检定。
        assertNull(Checks.problem(listOf(suggestTable()), data("无", "无", "无", "无", "无", "无"), false))
        assertTrue(Checks.problem(listOf(suggestTable()), data(roll, "无", "无", "无", "无", "无"), false) != null)
        // 没有建议表就不查。
        assertNull(Checks.problem(emptyList(), emptyMap(), true))
    }

    @Test
    fun oldFiveRowTemplateAdapts() {
        val five = suggestTable(5)
        assertEquals(5, Checks.capacity(five))
        assertEquals(3, Checks.checkedOf(5, true))
        assertEquals(6, Checks.capacity(suggestTable(null)))
        assertNull(Checks.problem(listOf(five), data(roll, roll, roll, "无", "无"), true))
    }

    @Test
    fun checkedOptionsAreMarked() {
        val marked = Checks.checked(listOf(suggestTable()), data(roll, "无", roll, "必败", "无", "无"))
        assertEquals(setOf("行动 1", "行动 3"), marked)
    }

    @Test
    fun defaultFollowsTheCard() {
        fun card(description: String) = CharacterCard.from(
            Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"合成卡","description":"$description"}}""").jsonObject,
        )
        assertTrue(Checks.detect(card("行动前按属性掷 d20 检定"), null))
        assertFalse(Checks.detect(card("一个安静的午后茶馆"), null))
    }
}
