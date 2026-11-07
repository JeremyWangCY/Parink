package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.Sheets
import dev.gorp.app.data.memory.TableData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 检定开关：候选行动默认 4 条；开着时结果不确定的才检定（条数不定），关着全不检定。全部用合成数据。 */
class ChecksTest {
    private fun suggestTable(rows: Int? = 4) = Sheet(
        "检定建议表",
        "CREATE TABLE t_suggest (\n  row_id INTEGER PRIMARY KEY" + (rows?.let { " CHECK(row_id BETWEEN 1 AND $it)" } ?: "") +
            ", -- 行号\n  text TEXT, -- 展示文本\n  dice TEXT -- 骰子命令\n);",
    )

    private fun data(vararg commands: String): TableData = mapOf(
        "t_suggest" to commands.mapIndexed { i, c -> mapOf("row_id" to "${i + 1}", "text" to "行动 ${i + 1}", "dice" to c) },
    )

    private val roll = "检定 主角 敏捷 难度=困难"

    @Test
    fun promptFollowsTheSwitch() {
        val on = Checks.rules(suggestTable(), true)
        assertTrue(on, "固定 4 条" in on)
        assertTrue(on, "结果不确定的行动才要检定" in on)
        assertTrue(on, "不要为凑数" in on)
        assertTrue("命令格式沿用骰子默认规则", "难度=普通/困难/极难" in on && "对抗" in on)
        assertFalse("不再写死几条检定", Regex("其中 \\d 条").containsMatchIn(on))
        val off = Checks.rules(suggestTable(), false)
        assertTrue(off, "4 条都不需要检定" in off)
        assertFalse(off, "结果不确定" in off)
    }

    /** 难度由填表模型按动作选，提示词里得把「普通/困难/极难」的门槛和例子写死，别让它一律写普通。 */
    @Test
    fun difficultyRuleTellsTheModelHowToPickByAction() {
        listOf(Checks.rules(suggestTable(), true), Checks.note()).forEach { text ->
            assertTrue(text, "困难 = ≤ 目标值的一半" in text)
            assertTrue(text, "极难 = ≤ 目标值的五分之一" in text)
            assertTrue(text, "侦查 75 → 普通 ≤75、困难 ≤37、极难 ≤15" in text)
            assertTrue(text, "按行动逐条判断" in text)
        }
        assertTrue(Checks.WRITE_NOTE, "困难成功" in Checks.WRITE_NOTE)
    }

    @Test
    fun fillPromptCarriesTheRulesOnlyWhenThereIsASuggestionTable() {
        fun fill(sheets: List<Sheet>, checks: Boolean) =
            Stages.update(Stages.Context("【人物卡】合成"), sheets, emptyMap(), "他推开门。", null, null, checks = checks).system
        assertTrue("结果不确定的行动才要检定" in fill(listOf(suggestTable()), true))
        assertTrue("4 条都不需要检定" in fill(listOf(suggestTable()), false))
        assertFalse("候选行动（" in fill(emptyList(), true))
    }

    @Test
    fun checkCountIsFreeWhenOnButRowCountIsNot() {
        // 开着：几条检定都行，全检定、全不检定也行。
        assertNull(Checks.problem(listOf(suggestTable()), data(roll, roll, roll, "无"), true))
        assertNull(Checks.problem(listOf(suggestTable()), data(roll, "无", "无", "必成"), true))
        assertNull(Checks.problem(listOf(suggestTable()), data(roll, roll, roll, roll), true))
        assertNull(Checks.problem(listOf(suggestTable()), data("无", "无", "必成", "必败"), true))
        // 条数不对交回去重写。
        val short = Checks.problem(listOf(suggestTable()), data(roll, roll, "无"), true)!!
        assertTrue(short, "DELETE" in short && "3 条" in short && "应是 4 条" in short)
        // 关着时一条都不该检定。
        assertNull(Checks.problem(listOf(suggestTable()), data("无", "无", "无", "无"), false))
        val off = Checks.problem(listOf(suggestTable()), data(roll, "无", "无", "无"), false)!!
        assertTrue(off, "检定已关" in off)
        // 没有建议表就不查。
        assertNull(Checks.problem(emptyList(), emptyMap(), true))
    }

    @Test
    fun smallerTableAdapts() {
        val three = suggestTable(3)
        assertEquals(3, Checks.capacity(three))
        assertEquals(4, Checks.capacity(suggestTable(null)))
        assertEquals("老的 6 行表按 4 条算", 4, Checks.capacity(suggestTable(6)))
        assertNull(Checks.problem(listOf(three), data(roll, "无", "无"), true))
    }

    @Test
    fun checkedOptionsAreMarked() {
        val marked = Checks.checked(listOf(suggestTable()), data(roll, "无", roll, "必败"))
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

    /** 内置默认表格的检定建议表：4 行，检定条数不写死，命令格式和骰子默认规则一致。 */
    @Test
    fun builtinDefaultSuggestionSheetHasFourFreeRows() {
        val file = listOf(File("src/main/assets/sheets/default.json"), File("app/src/main/assets/sheets/default.json")).first { it.exists() }
        val sheet = Sheets.importTemplate(file.readText()).single { DiceTables.kindOf(it) == DiceTables.Kind.CHECK }
        assertEquals(4, sheet.schema.maxRows)
        assertEquals(4, Checks.capacity(sheet))
        assertFalse(sheet.note, "恰好" in sheet.note)
        assertTrue(sheet.note, "固定4行" in sheet.note && "结果不确定的行动才要检定" in sheet.note && "难度=普通/困难/极难" in sheet.note)
        // 初始化整理后规则段在前，检定条数同样不写死。
        val ready = Checks.prepare(sheet)
        assertEquals(4, ready.schema.maxRows)
        assertTrue(ready.note.startsWith(Checks.RULES_HEAD) && "固定 4 条" in ready.note)
    }
}
