package dev.gorp.app.chat

import dev.gorp.app.data.story.StagePresets
import org.junit.Assert.assertEquals
import dev.gorp.app.data.memory.Sheet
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

    /** 变量结算先跑，填表后跑：填表提示词里要能看到这一楼结算后的变量，否则表按猜的写、变量按正文算，两边就对不上。 */
    @Test
    fun fillSeesTheSettledVariables() {
        val stat = kotlinx.serialization.json.buildJsonObject {
            put("体力", kotlinx.serialization.json.JsonPrimitive(3))
            put("\$meta", kotlinx.serialization.json.buildJsonObject { put("strictSet", kotlinx.serialization.json.JsonPrimitive(true)) })
        }
        val prompt = Stages.update(context, emptyList(), emptyMap(), "他推开门。", null, null, stat = stat)
        assertTrue(prompt.messages.last().text.contains("【当前变量】"))
        assertTrue(prompt.messages.last().text.contains("体力"))
        assertFalse("元数据不给模型", prompt.messages.last().text.contains("strictSet"))
        assertFalse("没有变量就不出现这一段", text(null).contains("【当前变量】"))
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
        val update = Stages.update(context, emptyList(), emptyMap(), "正文", null, null)
        assertEquals(context.stable, update.messages.first().text)
    }

    @Test
    fun stablePrefixDoesNotChangeBetweenTurns() {
        fun turn(story: String, data: String) = Stages.update(context, emptyList(), emptyMap(), story, null, data.takeIf { it.isNotEmpty() })
        val a = turn("他推开门。", "")
        val b = turn("她关上窗。", "第 2 条失败")
        assertEquals(a.system, b.system)
        assertEquals(a.messages.first(), b.messages.first())
    }

    /**
     * B03：评审、填表、总结挂的工具表只有只读查书三件（变量、回忆、联网都不给），
     * 提示词本身不带目录：有没有工具，稳定前缀都一样。合成数据。
     */
    @Test
    fun auxiliaryStagesOnlyGetReadOnlyBookTools() {
        val card = dev.gorp.app.data.card.CharacterCard.from(
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"合成","character_book":{"entries":[
                {"id":1,"comment":"灯塔","keys":["灯塔"],"content":"灯塔在北岸"}]}}}""",
            ) as kotlinx.serialization.json.JsonObject,
        )
        val stat = kotlinx.serialization.json.Json.parseToJsonElement("""{"体力":3}""") as kotlinx.serialization.json.JsonObject
        val tools = StoryTools(
            card.book, Macros("乙", "合成"), listOf(StoryTools.Floor(1, "合成", "他推开门。")), stat, emptyList(), emptyMap(),
            dev.gorp.app.data.web.Web(),
        )
        assertTrue("全量里还有变量和回忆", tools.all.any { it.spec.name == "read_variables" } && tools.all.any { it.spec.name == "recall_history" })
        assertEquals(listOf("list_book", "read_entries", "search_book"), tools.reading.map { it.spec.name })
        assertEquals(StoryTools.READING, tools.reading.map { it.spec.name }.toSet())
        assertTrue("都是查书（只读、算本地）", tools.reading.all { it.book && it.local })
        // 没有世界书也没有表：子集为空，阶段照旧直接请求。
        assertTrue(StoryTools(null, Macros("乙", "合成"), emptyList(), stat, emptyList(), emptyMap(), null).reading.isEmpty())
        // 填表阶段的提示词里没有目录。
        val update = Stages.update(context, emptyList(), emptyMap(), "他推开门。", null, null)
        listOf(update).forEach { assertFalse(all(it).contains("【世界书目录】")) }
        assertEquals(context.stable, update.messages.first().text)
    }

    @Test
    fun updatePromptCarriesPeriodicSheetsOnlyWhenDue() {
        val chronicle = Sheet("纪要表", "CREATE TABLE chronicle (\n  row_id INTEGER PRIMARY KEY,\n  chronicle_text TEXT NOT NULL -- 纪要\n);", periodic = true)
        val regular = Sheet("状态", "CREATE TABLE status (\n  row_id INTEGER PRIMARY KEY,\n  mood TEXT\n);")
        val plain = Stages.update(context, listOf(regular), emptyMap(), "他推开门。", null, null)
        assertFalse("没到期：不提纪要", all(plain).contains("定期更新的表"))
        val due = Stages.update(context, listOf(regular, chronicle), emptyMap(), "他推开门。", null, null, recap = listOf(chronicle), span = "第一段剧情")
        val text = all(due)
        assertTrue(text.contains("【定期更新的表】纪要表"))
        assertTrue("整段剧情给填表看", text.contains("第一段剧情"))
    }
}
