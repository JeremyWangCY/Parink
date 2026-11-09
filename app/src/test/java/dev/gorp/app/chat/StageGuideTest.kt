package dev.gorp.app.chat

import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Sheet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 本卡要求（五个阶段，含评审）和记录表保护。全部用合成数据。 */
class StageGuideTest {
    @Test
    fun reviewTaskCarriesTheCardGuide() {
        val context = Stages.Context("卡设定", "前文")
        val prompt = Review.prompt(context, null, "正文要求", "正文", guidance = "她从不叫玩家「主人」")
        assertTrue("【本卡的评审要求】\n她从不叫玩家「主人」" in prompt.system)
        // 固定的都在 system（前缀不变，缓存能命中），卡设定和前文各打一个断点，要评审的正文在最后。
        assertTrue(prompt.system.startsWith(Review.SYSTEM))
        assertTrue(prompt.system.indexOf("【本卡的评审要求】") < prompt.system.indexOf(Review.RULES))
        assertTrue("【正文的阶段要求】\n正文要求" in prompt.system)
        assertEquals("【卡设定】\n卡设定", prompt.messages[0].text)
        assertTrue(prompt.messages[0].cache && prompt.messages[1].cache)
        assertEquals("【正文】\n正文", prompt.messages.last().text)
        assertFalse("【本卡的评审要求】" in Review.prompt(context, null, null, "正文").system)
        assertFalse("【本卡的评审要求】" in Review.prompt(context, null, null, "正文", guidance = "  ").system)
    }

    @Test
    fun undoRestoresAllFiveGuides() {
        val profile = CardProfiles.Profile(
            plan = "新构思", write = "新正文", update = "新填表", summary = "新总结", reviewGuide = "新评审",
            customs = listOf(
                CardProfiles.Custom(
                    "加个人物", "加了", 1, beforePlan = "旧构思", beforeWrite = "旧正文",
                    beforeUpdate = "旧填表", beforeSummary = "旧总结", beforeReview = "旧评审",
                ),
            ),
        )
        val undone = profile.undoLast()
        assertEquals(listOf("旧构思", "旧正文", "旧填表", "旧总结", "旧评审"), listOf(undone.plan, undone.write, undone.update, undone.summary, undone.reviewGuide))
        assertTrue(undone.customs.isEmpty())
        // 没有改造可撤时原样返回。
        assertEquals(undone, undone.undoLast())
    }

    @Test
    fun undoOfOldRecordKeepsTheGuidesItNeverTouched() {
        // 旧版改造只动构思和正文，记录里没有另外三段：撤销时保持现值，不能清空。
        val old = """{"plan":"新构思","write":"新正文","update":"填表","summary":"总结",
            "customs":[{"request":"r","result":"x","at":1,"beforePlan":"旧构思","beforeWrite":"旧正文"}]}"""
        val dir = kotlin.io.path.createTempDirectory("profiles").toFile()
        java.io.File(dir, "card.json").writeText(old)
        val profile = CardProfiles(dir).get("card")!!
        assertEquals("", profile.reviewGuide)
        assertNull(profile.customs.single().beforeUpdate)
        val undone = profile.undoLast()
        assertEquals(listOf("旧构思", "旧正文", "填表", "总结", ""), listOf(undone.plan, undone.write, undone.update, undone.summary, undone.reviewGuide))
    }

    @Test
    fun oldGuidanceJsonHasEmptyReview() {
        val guidance = Json { ignoreUnknownKeys = true }.decodeFromString(Workbench.Guidance.serializer(), """{"plan":"p","write":"w","update":"u","summary":"s"}""")
        assertEquals("", guidance.review)
        val run = Json { ignoreUnknownKeys = true }.decodeFromString(Workbench.Run.serializer(), """{"model":"m","guidance":{"plan":"p","write":"w","update":"u","summary":"s"}}""")
        assertEquals("", run.guidance!!.review)
    }

    @Test
    fun guideStepWritesReviewToo() {
        assertTrue("\"review\"" in Workbench.guideTask(card, null, emptyList()))
        // 空的评审要求算没写齐，回修时能单独补上。
        val run = Workbench.Run("m", guidance = Workbench.Guidance("a", "正文包在 <content> 里", "c", "d"))
        val checks = Workbench.checks(card, Workbench.inventory(card), run)
        assertEquals("缺：评审", checks.first { it.item == "阶段要求齐全" }.note)
        val patch = Workbench.fix(Workbench.parseJson("""{"guidance":{"review":"盯住称呼"},"note":"补评审"}"""), run, emptyList(), null)
        val fixed = patch.run
        assertEquals("盯住称呼", fixed.guidance!!.review)
        assertEquals("c", fixed.guidance!!.update)
        assertTrue(patch.changes.any { "review" in it })
        assertTrue(Workbench.checks(card, Workbench.inventory(card), fixed).first { it.item == "阶段要求齐全" }.pass)
        val unknown = Workbench.fix(Workbench.parseJson("""{"guidance":{"judge":"x","plan":"新构思"}}"""), run, emptyList(), null)
        assertEquals("judge", unknown.rejected.single().name)
        assertEquals("认得的那段照样采纳", "新构思", unknown.run.guidance!!.plan)
    }

    private fun table(name: String, vararg columns: Pair<String, String>, periodic: Boolean = false) = Sheet(
        name,
        "CREATE TABLE t_${name.hashCode().toUInt()} (\n  row_id INTEGER PRIMARY KEY, -- 行号\n" +
            columns.joinToString(",\n") { "  ${it.first} TEXT -- ${it.second}" } + "\n);",
        periodic = periodic,
    )

    private val template = listOf(
        table("主角表", "hp" to "体力", "skills" to "技能"),
        table("重要人物表", "who" to "名字", "favor" to "好感"),
        table("同伴", "name" to "姓名", "mood" to "心情"),
        table("纪要表", "text" to "概览", periodic = true),
        table("检定建议表", "text" to "展示文本", "dice" to "骰子命令"),
        table("全局数据表", "time" to "时间", "place" to "地点"),
        table("物品", "item" to "名称", "count" to "数量"),
        table("地点", "place" to "名称"),
        table("任务", "quest" to "任务名"),
        table("天气", "kind" to "天气"),
    )

    private fun plan(json: String) = Workbench.sheetPlan(Workbench.parseJson(json), template)

    @Test
    fun recognisesProtectedTables() {
        assertEquals(
            listOf(true, true, true, true, true, true, false, false, false, false),
            template.map(Workbench::mustKeep),
        )
        // 表名没说，但结构一看就是记人的：名字列加上只有人才有的列。
        assertTrue(Workbench.mustKeep(table("随从", "who" to "名字", "age" to "年龄")))
        assertFalse(Workbench.mustKeep(table("商店", "who" to "名称", "price" to "价格")))
    }

    @Test
    fun protectedTablesCannotBeDroppedEvenWhenCovered() {
        listOf("主角表", "重要人物表", "同伴", "纪要表", "检定建议表", "全局数据表").forEach { name ->
            val error = assertThrows(IllegalArgumentException::class.java) {
                plan("""[{"name":"$name","action":"drop","why":"MVU 变量已经覆盖"}]""")
            }
            assertTrue(error.message!!, "不能 drop" in error.message!!)
        }
        // 核心表整张冻结：连「被变量覆盖，删掉那几列」的 edit 也不给——纪要表几列的功能是定式。
        val edited = assertThrows(IllegalArgumentException::class.java) {
            plan("""[{"name":"主角表","action":"edit","why":"MVU 里已有技能，删掉技能列"}]""")
        }
        assertTrue("只能 keep 原样" in edited.message!!)
        // 非核心表照旧可以 edit 删列、drop，模板里没提到的按 keep 补齐。
        val normal = plan("""[{"name":"天气","action":"edit","why":"MVU 里已有天气"}]""")
        assertEquals("edit", normal.first { it.name == "天气" }.action)
        assertEquals(template.size, normal.size)
    }

    @Test
    fun templateTableDropNeedsACoverageReason() {
        assertThrows(IllegalArgumentException::class.java) { plan("""[{"name":"天气","action":"drop","why":"用不上"}]""") }
        assertThrows(IllegalArgumentException::class.java) { plan("""[{"name":"天气","action":"drop"}]""") }
        val ok = plan("""[{"name":"天气","action":"drop","why":"MVU 的 stat_data 里已有天气"}]""")
        assertEquals("drop", ok.first { it.name == "天气" }.action)
        // 一次最多去掉三分之一：10 张里去 4 张被退回。
        assertThrows(IllegalArgumentException::class.java) {
            plan(listOf("物品", "地点", "任务", "天气").joinToString(",", "[", "]") { """{"name":"$it","action":"drop","why":"变量覆盖"}""" })
        }
    }

    @Test
    fun sheetTaskSpellsOutThePriority() {
        val task = Workbench.sheetsTask(template)
        assertTrue("主角信息表、重要角色表" in task)
        assertTrue("全局数据表" in task)
        assertTrue("三分之一" in task)
        // 核心表一律 keep 原样，连 edit 都不给（纪要表几列功能固定）。
        assertTrue("一律 keep 原样" in task)
        assertTrue("不能 edit" in task)
        assertTrue("不许 new 加表" in task)
    }

    private val card = CharacterCard.from(
        Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"合成卡","first_mes":"<content>开场</content>"}}""").jsonObject,
    )
}
