package dev.gorp.app.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 填表只认表：候选行动写在那张表里，不再另外要一份 `<options>`。 */
class StagesTest {
    private fun text(guidance: String?) = Stages.update(null, "【人物卡】测试", emptyList(), emptyMap(), "他推开门。", guidance, null)
        .let { prompt -> (listOf(prompt.system) + prompt.messages.map { message -> message.text }).joinToString("\n") }

    @Test
    fun fillingOnlyAsksForTheTableSql() {
        val prompt = text(null)
        assertTrue("要 SQL", prompt.contains("<tableEdit>"))
        assertFalse("表的规则里已经写了要写什么，不必再单独要选项块", prompt.contains("<options>"))
    }

    @Test
    fun theCardFillRequirementsGoIntoTheSameRequest() {
        val prompt = text("候选行动写进检定建议表的展示文本，口吻跟着卡的文风。")
        assertTrue(prompt.contains("【本卡的填表要求】"))
        assertTrue(prompt.contains("检定建议表的展示文本"))
    }

    @Test
    fun eachStageCarriesItsOwnSkills() {
        val skill = dev.gorp.app.data.story.WritingSkills.Skill("填表只记确凿", "填表阶段用", "只写正文里写出来的事。", builtin = true)
        // 填表没有工具，Skill 直接给全文。
        val fill = Stages.update(null, "【人物卡】测试", emptyList(), emptyMap(), "他推开门。", null, null, listOf(skill))
            .let { (listOf(it.system) + it.messages.map { message -> message.text }).joinToString("\n") }
        assertTrue(fill.contains("【写作 Skills】"))
        assertTrue(fill.contains("只写正文里写出来的事。"))
        // 没勾就不出现，别把别的阶段的写法串过来。
        assertFalse(text(null).contains("【写作 Skills】"))
        // 构思有工具：只给简介，让它按需读全文。
        val plan = Stages.plan(null, "【人物卡】测试", null, "继续", null, tools = true, catalog = null, skills = listOf(skill))
            .let { (listOf(it.system) + it.messages.map { message -> message.text }).joinToString("\n") }
        assertTrue(plan.contains("read_skill"))
        assertFalse("有工具时不该把全文塞进提示词", plan.contains("只写正文里写出来的事。"))
    }
}
