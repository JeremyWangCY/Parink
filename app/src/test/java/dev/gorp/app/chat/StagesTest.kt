package dev.gorp.app.chat

import dev.gorp.app.data.story.StagePresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 阶段提示词：填表只认表；条目全文进 system；稳定部分在前、断点打在历史前后；只有构思带目录。合成数据。 */
class StagesTest {
    private val context = Stages.Context("【人物卡：合成】测试", "【最近的正文】\n他推开门。", null)

    private fun all(prompt: dev.gorp.app.data.llm.Prompt) = (listOf(prompt.system) + prompt.messages.map { it.text }).joinToString("\n")

    private fun text(guidance: String?) = all(Stages.update(context, emptyList(), emptyMap(), "他推开门。", guidance, null))

    @Test
    fun fillingOnlyAsksForTheTableSql() {
        val prompt = text(null)
        assertTrue("要 SQL", prompt.contains("<tableEdit>"))
        assertFalse("表的规则里已经写了要写什么，不必再单独要选项块", prompt.contains("<options>"))
    }

    @Test
    fun theCardFillRequirementsGoIntoTheSystemPrefix() {
        val prompt = Stages.update(context, emptyList(), emptyMap(), "他推开门。", "候选行动写进检定建议表的展示文本。", null)
        assertTrue(prompt.system.contains("【本卡的填表要求】"))
        assertTrue(prompt.system.contains("检定建议表的展示文本"))
    }

    @Test
    fun entriesGoIntoTheSystemInFull() {
        val entry = StagePresets.Entry("填表只记确凿", "填表阶段用", "只写正文里写出来的事。", builtin = true)
        val fill = Stages.update(context, emptyList(), emptyMap(), "他推开门。", null, null, listOf(entry))
        assertTrue(fill.system.contains("【填表只记确凿】"))
        assertTrue(fill.system.contains("只写正文里写出来的事。"))
        assertFalse(text(null).contains("【填表只记确凿】"))
        // 构思也直接给全文，不再用 read_skill 按需读。
        val plan = Stages.plan(context, null, "继续", null, tools = true, entries = listOf(entry))
        assertTrue(plan.system.contains("只写正文里写出来的事。"))
        assertFalse(all(plan).contains("read_skill"))
    }

    @Test
    fun orderIsStableThenHistoryThenTurn() {
        val plan = Stages.plan(
            context.copy(triggered = "【本轮世界书】\n钥匙在井里"), "【前情纪要】\n昨天下雨", "继续", "本卡构思要求", tools = true,
            catalog = "【世界书目录】\n1. 井", notes = "【重写要求】更短",
        )
        assertTrue(plan.system.startsWith(Stages.PLAN))
        assertTrue(plan.system.indexOf("本卡构思要求") > 0)
        val (stable, history, turn) = plan.messages
        assertTrue(stable.cache && history.cache && !turn.cache)
        assertTrue(stable.text.startsWith("【人物卡：合成】"))
        assertTrue("目录在断点前", stable.text.contains("【世界书目录】"))
        assertEquals(context.history, history.text)
        assertTrue("触发条目在最后", turn.text.startsWith("【本轮世界书】"))
        assertTrue(turn.text.contains("昨天下雨") && turn.text.contains("更短"))
        // 别的阶段不带目录：同一份上下文，稳定部分就是人物卡。
        val summary = Stages.summary(context, null, "正文", emptyList(), emptyMap(), null)
        assertEquals(context.stable, summary.messages.first().text)
    }

    @Test
    fun stablePrefixDoesNotChangeBetweenTurns() {
        fun turn(story: String, data: String) = Stages.update(context, emptyList(), emptyMap(), story, null, data.takeIf { it.isNotEmpty() })
        val a = turn("他推开门。", "")
        val b = turn("她关上窗。", "第 2 条失败")
        assertEquals(a.system, b.system)
        assertEquals(a.messages.first(), b.messages.first())
    }
}
