package dev.gorp.app.chat

import dev.gorp.app.data.memory.Sheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 候选行动规则写进建议表的 note：每轮只给一句开关；老的 5 行表兼容，初始化改成 6 行。合成数据。 */
class SuggestionRulesTest {
    private fun suggest(rows: Int, note: String = "") = Sheet(
        "检定建议表",
        "CREATE TABLE t_suggest (\n  row_id INTEGER PRIMARY KEY CHECK(row_id BETWEEN 1 AND $rows), -- 行号\n  text TEXT, -- 展示文本\n  dice TEXT -- 骰子命令\n);",
        note = note,
    )

    @Test fun prepareWritesRulesIntoTheNoteAndRaisesTheRowLimit() {
        val old = suggest(5, "口吻跟着卡走，属性用力量、敏捷。")
        val ready = Checks.prepare(old)
        assertEquals(6, ready.schema.maxRows)
        assertTrue("CHECK(row_id BETWEEN 1 AND 6)" in ready.ddl)
        assertTrue(ready.note, ready.note.startsWith(Checks.RULES_HEAD))
        assertTrue(ready.note, "固定 6 条" in ready.note && "其中 3 条要检定" in ready.note && "一律写「无」" in ready.note)
        assertTrue("选项不是唯一出路" in ready.note)
        assertTrue("卡自己的规则留在后面", ready.note.endsWith("口吻跟着卡走，属性用力量、敏捷。"))
        // 再整理一次不叠两份规则。
        assertEquals(ready, Checks.prepare(ready))
        // 不是检定建议表的原样。
        val other = Sheet("全局数据表", "CREATE TABLE g (\n  row_id INTEGER PRIMARY KEY CHECK(row_id BETWEEN 1 AND 2), -- 行号\n  t TEXT -- 时间\n);")
        assertEquals(other, Checks.prepare(other))
    }

    @Test fun ruleHintIsShortAndFollowsTheSwitch() {
        val ready = Checks.prepare(suggest(6))
        val on = Checks.rules(ready, true)
        val off = Checks.rules(ready, false)
        assertEquals("【候选行动】本轮检定：开", on)
        assertEquals("【候选行动】本轮检定：关", off)
        // 填表提示里规则来自 note，一句开关跟在后面。
        val prompt = Stages.update(Stages.Context("【人物卡】合成"), listOf(ready), emptyMap(), "他推开门。", null, null, checks = true).system
        assertTrue(Checks.RULES_HEAD in prompt && "本轮检定：开" in prompt)
        assertFalse("不和 note 重复", "其中 3 条需要检定" in prompt)
    }

    @Test fun fiveRowTableStillWorksWhenThePlayerChangesItBack() {
        val five = Checks.prepare(suggest(6)).let { it.copy(ddl = it.ddl.replace("AND 6", "AND 5")) }
        assertEquals(5, Checks.capacity(five))
        val hint = Checks.rules(five, true)
        assertTrue(hint, "只放得下 5 条" in hint && "其中 3 条要检定" in hint)
        assertTrue("老卡 note 里没规则：照旧给整段", "固定 5 条" in Checks.rules(suggest(5), true))
    }

    @Test fun sixRowTableChecksCountAndSplit() {
        val six = Checks.prepare(suggest(6))
        val data = mapOf("t_suggest" to (1..6).map { i -> mapOf("row_id" to "$i", "text" to "行动 $i", "dice" to if (i <= 3) "检定 主角 敏捷 难度=12" else "无") })
        assertEquals(null, Checks.problem(listOf(six), data, true))
        assertTrue(Checks.problem(listOf(six), data, false)!!.contains("0 条要检定"))
    }
}
