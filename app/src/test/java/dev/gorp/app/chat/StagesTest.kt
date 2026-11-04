package dev.gorp.app.chat

import org.junit.Assert.assertTrue
import org.junit.Test

/** 填表那一趟顺带要候选行动：省掉一个只读同一段正文的 agent。 */
class StagesTest {
    private val text = Stages.update(null, "【人物卡】测试", emptyList(), emptyMap(), "他推开门。", null, null)
        .let { prompt -> (listOf(prompt.system) + prompt.messages.map { it.text }).joinToString("\n") }

    @Test
    fun fillingAlsoAsksForCandidateActions() {
        assertTrue("填表的任务里要写清 <options> 的格式", text.contains("<options>"))
        assertTrue("要写明这是给玩家的下一步行动", text.contains("下一步"))
        assertTrue("候选行动不能混进 SQL", text.contains("不进 SQL"))
    }

    @Test
    fun fillingStillAsksForTheTableSql() {
        assertTrue(text.contains("<tableEdit>"))
        assertTrue(text.contains("SQL"))
    }
}
