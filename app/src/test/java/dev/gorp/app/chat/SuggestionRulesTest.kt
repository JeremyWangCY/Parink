package dev.gorp.app.chat

import dev.gorp.app.data.memory.Sheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 候选行动规则写进建议表的 note：每轮只给一句开关；初始化把行数上限改成 4（老的 5、6 行表也改）。合成数据。 */
class SuggestionRulesTest {
    private fun suggest(rows: Int, note: String = "") = Sheet(
        "检定建议表",
        "CREATE TABLE t_suggest (\n  row_id INTEGER PRIMARY KEY CHECK(row_id BETWEEN 1 AND $rows), -- 行号\n  text TEXT, -- 展示文本\n  dice TEXT -- 骰子命令\n);",
        note = note,
    )

    @Test fun prepareWritesRulesIntoTheNoteAndSetsTheRowLimit() {
        listOf(3, 5, 6).forEach { rows ->
            val ready = Checks.prepare(suggest(rows, "口吻跟着卡走，属性用力量、敏捷。"))
            assertEquals(4, ready.schema.maxRows)
            assertTrue("CHECK(row_id BETWEEN 1 AND 4)" in ready.ddl)
            assertTrue(ready.note, ready.note.startsWith(Checks.RULES_HEAD))
            assertTrue(ready.note, "固定 4 条" in ready.note && "结果不确定的行动才要检定" in ready.note && "一律写「无」" in ready.note)
            assertFalse("不写死几条检定", Regex("其中 \\d 条要检定").containsMatchIn(ready.note))
            assertTrue("选项不是唯一出路" in ready.note)
            assertTrue("卡自己的规则留在后面", ready.note.endsWith("口吻跟着卡走，属性用力量、敏捷。"))
            // 再整理一次不叠两份规则。
            assertEquals(ready, Checks.prepare(ready))
        }
        // 不是检定建议表的原样。
        val other = Sheet("全局数据表", "CREATE TABLE g (\n  row_id INTEGER PRIMARY KEY CHECK(row_id BETWEEN 1 AND 2), -- 行号\n  t TEXT -- 时间\n);")
        assertEquals(other, Checks.prepare(other))
    }

    @Test fun ruleHintIsShortAndFollowsTheSwitch() {
        val ready = Checks.prepare(suggest(4))
        assertEquals("【候选行动】本轮检定：开", Checks.rules(ready, true))
        assertEquals("【候选行动】本轮检定：关", Checks.rules(ready, false))
        // 填表提示里规则来自 note，一句开关跟在后面。
        val prompt = Stages.update(Stages.Context("【人物卡】合成"), listOf(ready), emptyMap(), "他推开门。", null, null, checks = true).system
        assertTrue(Checks.RULES_HEAD in prompt && "本轮检定：开" in prompt)
        assertFalse("不和 note 重复", "【候选行动（" in prompt)
    }

    @Test fun staleRulesInAnOldCardsNoteAreOverridden() {
        // 老卡初始化时写进 note 的是旧规则：每轮要给整段新规则，并说明以它为准。
        val stale = Checks.RULES_HEAD + "每轮整表重写，固定 6 条，一条一行。\n检定开时：其中 3 条要检定。\n选项不是唯一出路，玩家也可以不选，自己写行动。\n口吻跟着卡走。"
        val old = suggest(6, stale)
        assertEquals(4, Checks.capacity(old))
        val on = Checks.rules(old, true)
        assertTrue(on, "固定 4 条" in on && "结果不确定的行动才要检定" in on && "以这里为准" in on)
        assertTrue("关着也给整段", "4 条都不需要检定" in Checks.rules(old, false))
        // 重新初始化后换成新规则，回到只给一句开关。
        assertEquals("【候选行动】本轮检定：开", Checks.rules(Checks.prepare(old), true))
    }

    @Test fun smallerTableStillWorksWhenThePlayerChangesIt() {
        val three = Checks.prepare(suggest(4)).let { it.copy(ddl = it.ddl.replace("AND 4", "AND 3")) }
        assertEquals(3, Checks.capacity(three))
        val hint = Checks.rules(three, true)
        assertTrue(hint, "只放得下 3 条" in hint)
        assertTrue("老卡 note 里没规则：照旧给整段", "固定 3 条" in Checks.rules(suggest(3), true))
    }

    @Test fun fourRowTableChecksOnlyCountAndTheOffSwitch() {
        val four = Checks.prepare(suggest(4))
        val data = mapOf("t_suggest" to (1..4).map { i -> mapOf("row_id" to "$i", "text" to "行动 $i", "dice" to if (i <= 3) "检定 主角 敏捷 难度=困难" else "无") })
        assertEquals(null, Checks.problem(listOf(four), data, true))
        assertTrue(Checks.problem(listOf(four), data, false)!!.contains("3 条要检定"))
    }
}
