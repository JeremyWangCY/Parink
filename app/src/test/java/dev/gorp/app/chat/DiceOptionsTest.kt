package dev.gorp.app.chat

import dev.gorp.app.data.memory.Row
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 表驱动的行动选项：选项表、交互列、两者同时、都没有时返回空；
 * 以及和正文自带 <options> 的合并规则（正文为准，表驱动的排在后面）。
 */
class DiceOptionsTest {
    private fun sheet(table: String, label: String, vararg columns: Pair<String, String>) = Sheet(
        label,
        "CREATE TABLE " + table + " ( -- " + label + "\n" +
            (listOf("row_id" to "行号") + columns.toList()).joinToString(",\n") { (name, comment) -> "  " + name + " TEXT -- " + comment } +
            "\n);",
    )

    private fun row(vararg pairs: Pair<String, String>): Row = mapOf(*pairs)

    private val choice = sheet("choice", "选项表", "a" to "甲", "b" to "乙")
    private val place = sheet("place", "地点表", "name" to "名称", "act" to "交互选项")

    @Test fun readsEveryNonEmptyCellOfTheOptionTable() {
        val data: TableData = mapOf("choice" to listOf(row("row_id" to "1", "a" to "推门进去", "b" to "转身离开")))
        assertEquals(listOf("推门进去", "转身离开"), DiceTables.options(listOf(choice), data))
    }

    @Test fun splitsTheInteractionColumn() {
        val data: TableData = mapOf("place" to listOf(row("row_id" to "1", "name" to "客栈", "act" to "交谈,观察,离开")))
        assertEquals(listOf("交谈", "观察", "离开"), DiceTables.options(listOf(place), data))
    }

    @Test fun bothSourcesAtOnceKeepTheirOrderAndDropDuplicates() {
        val data: TableData = mapOf(
            "choice" to listOf(row("row_id" to "1", "a" to "推门进去", "b" to "交谈")),
            "place" to listOf(
                row("row_id" to "1", "name" to "客栈", "act" to "交谈,观察"),
                row("row_id" to "2", "name" to "酒窖", "act" to "搜索；离开"),
            ),
        )
        assertEquals(listOf("推门进去", "交谈", "观察", "搜索", "离开"), DiceTables.options(listOf(choice, place), data))
    }

    @Test fun emptyTablesGiveNothing() {
        assertTrue(DiceTables.options(emptyList(), emptyMap()).isEmpty())
        assertTrue(DiceTables.options(listOf(choice, place), emptyMap()).isEmpty())
        val blanks: TableData = mapOf("choice" to listOf(row("row_id" to "1", "a" to "  ", "b" to "")))
        assertTrue(DiceTables.options(listOf(choice), blanks).isEmpty())
    }

    @Test fun ignoresCellsThatAreTooLongToBeAnOption() {
        val long = "很".repeat(DiceTables.OPTION_LIMIT + 1)
        val data: TableData = mapOf("choice" to listOf(row("row_id" to "1", "a" to long, "b" to "短选项")))
        assertEquals(listOf("短选项"), DiceTables.options(listOf(choice), data))
    }

    @Test fun theBodyOptionsComeFirstAndAreNeverDropped() {
        val body = listOf("正文的甲", "正文的乙")
        val fromTables = listOf("正文的甲", "表里的丙")
        val merged = DiceTables.merge(body, fromTables)
        assertEquals(listOf("正文的甲", "正文的乙", "表里的丙"), merged)
        assertEquals("正文的那几条一个都不能少", body, merged.take(body.size))
    }

    @Test fun mergeWithOnlyOneSideWorks() {
        assertEquals(listOf("甲"), DiceTables.merge(emptyList(), listOf("甲")))
        assertEquals(listOf("甲"), DiceTables.merge(listOf("甲"), emptyList()))
        assertTrue(DiceTables.merge(emptyList(), emptyList()).isEmpty())
    }

    @Test fun theInteractionColumnIsRecognisedByKeywordNotEquality() {
        val extra = sheet("npc", "重要角色表", "name" to "姓名", "talk" to "调查交互选项")
        val data: TableData = mapOf("npc" to listOf(row("row_id" to "1", "name" to "艾拉", "talk" to "问路|送礼")))
        assertEquals(listOf("问路", "送礼"), DiceTables.options(listOf(extra), data))
    }

    /** 检定建议表：两列，展示文本给候选条用，骰子命令不该被当成候选行动。 */
    private val check = Sheet(
        "检定建议表",
        "CREATE TABLE checks ( -- 检定建议表\n  row_id INTEGER -- 行号,\n  text TEXT -- 展示文本,\n  cmd TEXT -- 骰子命令\n);",
    )

    @Test fun chipsPutTheCheckTableFirstThenTheInteractionColumns() {
        val data: TableData = mapOf(
            "checks" to listOf(row("row_id" to "1", "text" to "问清登记流程", "cmd" to "检定 主角 智力")),
            "place" to listOf(row("row_id" to "1", "name" to "会客室", "act" to "坐下,查看")),
        )
        val chips = DiceTables.chips(listOf(check, place), data)
        assertEquals(listOf("问清登记流程", "坐下", "查看"), chips)
        assertTrue("骰子命令不能当候选行动露出来", chips.none { it.contains("检定") })
    }

    @Test fun chipsStayEmptyWhenTheTablesAreEmpty() {
        assertTrue(DiceTables.chips(listOf(check, place), emptyMap()).isEmpty())
        assertTrue(DiceTables.chips(emptyList(), emptyMap()).isEmpty())
    }

    @Test fun chipsNeverExceedTheLimit() {
        val rows = (1..20).map { row("row_id" to "$it", "text" to "第 $it 条", "cmd" to "必成") }
        assertEquals(3, DiceTables.chips(listOf(check), mapOf("checks" to rows), limit = 3).size)
    }
}
