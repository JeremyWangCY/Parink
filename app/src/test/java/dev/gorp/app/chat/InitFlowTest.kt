package dev.gorp.app.chat

import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.llm.ModelConfig
import dev.gorp.app.data.llm.ToolCall
import dev.gorp.app.data.llm.ToolReply
import dev.gorp.app.data.memory.Sheet
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 初始化流水线：额外验收项过滤、各步当场校验、评审出处、逐项回修，以及用假模型从头跑到尾。全是合成数据。 */
class InitFlowTest {
    private fun card(json: String) = CharacterCard.from(Json.parseToJsonElement(json).jsonObject)

    /** 合成卡：一个没标签的开场白、一个用旧标签 <game> 的开场白、一条世界书。 */
    private val harbor = card(
        """{"spec":"chara_card_v2","data":{"name":"雾港","description":"一座终年起雾的港口。","first_mes":"雾气漫过码头。",
        "alternate_greetings":["<game>天亮了。</game>"],
        "character_book":{"entries":[{"comment":"雾港","keys":["雾港"],"content":"港口终年起雾。"}]}}}""",
    )

    private val template = listOf(
        Sheet("人物", "CREATE TABLE people (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT NOT NULL UNIQUE -- 姓名\n);", note = "出场的人物一人一行。"),
        Sheet(
            "检定建议表",
            "CREATE TABLE check_suggestions (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  display_text TEXT NOT NULL, -- 展示文本\n  dice_command TEXT NOT NULL -- 骰子命令\n);",
            note = "每轮整表重写。",
        ),
    )

    private val guidance = """{"plan":"构思时先看雾港的天气和人物表，决定这一轮写什么。","write":"正文包在 <content>…</content> 里，人称用 {{person}}，写雾港的夜。",
        "update":"每轮更新「人物」表的姓名列；候选行动写进「检定建议表」的展示文本列。","summary":"纪要记下去过的地方。","review":"检查正文有没有 <content> 块。"}"""

    @Test
    fun extrasOutOfScopeAreDroppedWithReasons() {
        val fixed = listOf("每个开场白都改成统一标签，剧情一个字没改")
        val (kept, dropped) = InitFlow.extras(
            listOf(
                "给开场白补一段雨夜剧情",
                "改写卡的描述，加上港口的历史",
                "把变量「体力」改名为 hp",
                "修改预设条目原文「文风」",
                "世界书「雾港」关键词覆盖码头；人物表加天气列",
                "整体风格更统一",
                "每个开场白都改成统一标签，剧情一个字没改",
                "世界书「雾港」的关键词覆盖「码头」",
                "开场白「primary」用 <content> 标签",
            ),
            fixed,
        )
        assertEquals(listOf("世界书「雾港」的关键词覆盖「码头」", "开场白「primary」用 <content> 标签"), kept)
        val why = dropped.associate { it.item to it.why }
        assertTrue(why.getValue("给开场白补一段雨夜剧情").contains("不补剧情"))
        assertTrue(why.getValue("改写卡的描述，加上港口的历史").contains("描述"))
        assertTrue(why.getValue("把变量「体力」改名为 hp").contains("变量"))
        assertTrue(why.getValue("修改预设条目原文「文风」").contains("预设"))
        assertTrue(why.getValue("世界书「雾港」关键词覆盖码头；人物表加天气列").contains("一件事"))
        assertTrue(why.getValue("整体风格更统一").contains("点名"))
        assertTrue(why.getValue("每个开场白都改成统一标签，剧情一个字没改").contains("固定"))
        // 预设只改本卡的开关覆盖不算越界。
        assertTrue(InitFlow.extras(listOf("预设条目「吐槽」默认关闭")).second.isEmpty())
    }

    @Test
    fun extrasStopAtEight() {
        val items = (1..10).map { "世界书「条目$it」写明来历" }
        val (kept, dropped) = InitFlow.extras(items)
        assertEquals(InitFlow.EXTRA_LIMIT, kept.size)
        assertEquals(2, dropped.size)
        assertTrue(dropped.all { "最多" in it.why })
    }

    @Test
    fun readNeedsAnalysisThenJsonFence() {
        val analysis = "结构分析：雾港是一张纯文本卡，世界书只有一条设定。".repeat(12)
        val reading = InitFlow.read(
            "$analysis\n```json\n{\"goal\":\"适配 GoRP\",\"keep\":[\"雾港终年起雾\"],\"accept\":[\"世界书「雾港」的关键词覆盖「码头」\",\"给开场白补一段剧情\"]}\n```",
            listOf("固定项"),
        )
        assertEquals(analysis.trim(), reading.analysis)
        assertEquals(listOf("固定项", "世界书「雾港」的关键词覆盖「码头」"), reading.contract.accept)
        assertEquals(listOf("给开场白补一段剧情"), reading.dropped.map { it.item })
        assertThrows(IllegalArgumentException::class.java) { InitFlow.read("太短\n```json\n{\"goal\":\"g\",\"keep\":[\"k\"]}\n```", emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { InitFlow.read(analysis, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { InitFlow.read("$analysis\n```json\n{\"goal\":\"\",\"keep\":[]}\n```", emptyList()) }
    }

    /** 读卡时顺带定的字数区间：不写是不限；写坏了丢掉这一段（按不限）并记下来，不拦整次初始化。 */
    @Test
    fun readTakesWordsRange() {
        val analysis = "结构分析：雾港是一张纯文本卡，世界书只有一条设定。".repeat(12)
        fun reply(extra: String) = "$analysis\n```json\n{\"goal\":\"g\",\"keep\":[\"k\"]$extra}\n```"
        assertEquals(CardSetups.Words(1500, 2000), InitFlow.read(reply(",\"words\":[1500,2000]"), emptyList()).words)
        assertNull(InitFlow.read(reply(""), emptyList()).words)
        listOf(",\"words\":[2000,1500]", ",\"words\":[1500]", ",\"words\":[100,200]", ",\"words\":\"1500-2000\"").forEach { bad ->
            val reading = InitFlow.read(reply(bad), emptyList())
            assertNull(reading.words)
            assertEquals(listOf("每轮字数区间"), reading.dropped.map { it.item })
        }
    }

    @Test
    fun sheetsAndGuideKeepsThePartThatPassed() {
        val sheets = """[{"name":"人物","action":"keep","why":"够用"},{"name":"检定建议表","action":"keep","why":"候选行动"}]"""
        val badGuide = guidance.replace("正文包在 <content>…</content> 里，", "正文写在 <game> 里，")
        var sheetsOk: Any? = null
        var guideOk: Any? = null
        val error = assertThrows(IllegalArgumentException::class.java) {
            InitFlow.sheetsAndGuide(Workbench.parseJson("""{"sheets":$sheets,"guidance":$badGuide}"""), template, { sheetsOk = it }, { guideOk = it })
        }
        assertTrue(error.message!!.contains("<content>"))
        assertTrue(error.message!!.contains("旧标签"))
        assertNotNull("记录表过了校验照常采纳", sheetsOk)
        assertNull(guideOk)
        // 没有候选行动表也当场退回。
        val bare = assertThrows(IllegalArgumentException::class.java) {
            InitFlow.sheetsAndGuide(Workbench.parseJson("""{"sheets":[{"name":"人物","action":"keep"}],"guidance":$guidance}"""), template.take(1))
        }
        assertTrue(bare.message!!.contains("候选行动表"))
        val (design, guide) = InitFlow.sheetsAndGuide(Workbench.parseJson("""{"sheets":$sheets,"guidance":$guidance}"""), template)
        assertEquals(listOf("人物", "检定建议表"), design.second.map { it.name })
        assertTrue("<content>" in guide.write)
    }

    @Test
    fun bookProblemsCatchUnreadOldTagsAndDanglingVariables() {
        val entries = harbor.book!!.entries
        val unread = BookEdits.parse(Workbench.parseJson("""[{"index":0,"action":"edit","keys":["雾港","码头"],"reason":"关键词太窄"}]"""), entries)
        assertTrue(InitFlow.bookProblems(harbor, unread, emptySet()).single().contains("没读过原文"))
        assertTrue(InitFlow.bookProblems(harbor, unread, setOf(0)).isEmpty())
        assertTrue(InitFlow.bookProblems(harbor, unread, null).isEmpty())
        val old = BookEdits.parse(Workbench.parseJson("""[{"index":0,"action":"edit","content":"正文写在 <game> 里","reason":"格式"}]"""), entries)
        assertTrue(InitFlow.bookProblems(harbor, old, null).single().contains("旧标签"))

        val mvu = card(
            """{"spec":"chara_card_v2","data":{"name":"雾港","first_mes":"雾气漫过码头。",
            "character_book":{"entries":[{"comment":"[initvar]初值","constant":true,"content":"{\"体力\":1,\"天气\":\"雾\"}"},
            {"comment":"天气描写","keys":["天气"],"content":"现在的天气是 {{天气}}。"}]}}}""",
        )
        val moved = BookEdits.parse(Workbench.parseJson("""[{"index":0,"action":"edit","content":"{\"体力\":1}","reason":"天气交给记录表"}]"""), mvu.book!!.entries)
        assertEquals(setOf("天气"), InitFlow.goneVariables(mvu, moved))
        val dangling = InitFlow.bookProblems(mvu, moved, null).single()
        assertTrue(dangling.contains("天气描写") && dangling.contains("没改"))
        assertTrue(InitFlow.readsVariable("<%= getvar('stat_data.天气') %>", "天气"))
        assertFalse(InitFlow.readsVariable("天气很好", "天气"))
    }

    @Test
    fun finishNeedsADecisionForEveryRegexAndKeepsTheStory() {
        val regex = Workbench.parseJson("""[{"scriptName":"状态栏","findRegex":"/<status>([\\s\\S]*?)<\\/status>/g","replaceString":"$1"}]""") as JsonArray
        val drafts = Workbench.openingDrafts(harbor)
        val salvage = InitFlow.Salvage()
        val error = assertThrows(IllegalArgumentException::class.java) {
            InitFlow.finish(
                Workbench.parseJson("""{"regex":[],"openings":{"primary":"<content>雾气漫过码头。</content>"}}"""),
                harbor, regex, emptyList(), null, null, drafts, salvage,
            )
        }
        assertTrue(error.message!!.contains("没给决定"))
        assertNull(salvage.regex)
        // 开场白那块过了，整步没成也照常采纳。
        assertEquals("<content>雾气漫过码头。</content>", salvage.openings!!["primary"])

        val story = assertThrows(IllegalArgumentException::class.java) {
            InitFlow.finish(Workbench.parseJson("""{"openings":{"primary":"<content>雾气散了。</content>"}}"""), harbor, null, emptyList(), null, null, drafts)
        }
        assertTrue(story.message!!.contains("剧情"))
        val ok = InitFlow.finish(
            Workbench.parseJson("""{"regex":[{"index":0,"action":"keep"}],"openings":{"primary":"<content>雾气漫过码头。</content>"}}"""),
            harbor, regex, emptyList(), null, null, drafts,
        )
        assertEquals(1, ok.regex!!.size)
        // 没给的底稿已经有 <content>，用底稿。
        assertEquals("<content>天亮了。</content>", ok.openings!!.values.last())
    }

    @Test
    fun failWithoutEvidenceBecomesAdvice() {
        val haystack = "构思时先看雾港的天气和人物表"
        val checks = InitFlow.review(
            Workbench.parseJson(
                """[{"item":"a","pass":true},{"item":"b","pass":false,"note":"感觉不够"},
                {"item":"c","pass":false,"note":"引文是编的","target":"阶段要求 plan","quote":"先看潮汐"},
                {"item":"d","pass":false,"note":"没提纪要","target":"阶段要求 plan","quote":"先看「雾港」的天气…人物表"}]""",
            ),
            haystack,
        )
        assertEquals(listOf(true, true, true, false), checks.map { it.pass })
        assertEquals(listOf(false, true, true, false), checks.map { it.advice })
        assertTrue(checks[3].note.contains("阶段要求 plan"))
    }

    /** 假模型：按任务认步骤，回修时先调工具（一项改对、一项改坏），再交 note。 */
    private class Fake(private val failFirst: Boolean, private val reword: Boolean = false) {
        val tasks = mutableListOf<String>()
        var reviews = 0

        fun agent(guidance: String, analysis: String) = Agent { _, prompt, turns, _, _ ->
            val task = prompt.messages.first().text
            if (turns.isEmpty()) tasks += task
            fun text(value: String) = ToolReply(value, emptyList(), null, "stop")
            when {
                "读完一次交出两样" in task ->
                    text("$analysis\n```json\n{\"goal\":\"适配 GoRP\",\"keep\":[\"雾港终年起雾\"],\"accept\":[\"世界书「雾港」的关键词覆盖「码头」\",\"给开场白补一段剧情\"]}\n```")
                "这一步一次交出两样：记录表" in task ->
                    text("""{"sheets":[{"name":"人物","action":"keep","why":"够用"},{"name":"检定建议表","action":"keep","why":"候选行动"}],"guidance":$guidance}""")
                "世界书在 GoRP 流程里是否合用" in task -> text("""[{"index":0,"action":"edit","keys":["雾港","码头"],"reason":"关键词太窄"}]""")
                "openings" in task && "这一步一次交出" in task -> text("""{"openings":{"primary":"<content>雾气漫过码头。</content>"}}""")
                "验收没过" in task ->
                    if (turns.isEmpty()) ToolReply(
                        "",
                        listOf(
                            ToolCall("c1", "edit_guide", JsonObject(mapOf("field" to JsonPrimitive("plan"), "text" to JsonPrimitive("构思时先看雾港的天气、人物表和纪要，决定这一轮写什么。")))),
                            ToolCall("c2", "edit_opening", JsonObject(mapOf("id" to JsonPrimitive("primary"), "text" to JsonPrimitive("<content>雾气散了。</content>")))),
                        ),
                        null, "tool_calls",
                    ) else text("""{"note":"开场白只能改格式，那一项放下了"}""")
                "独立的验收人" in task -> {
                    reviews++
                    if (reword && reviews >= 2) text("""[{"item":"构思用到纪要","pass":false,"note":"构思没提检定建议表","target":"阶段要求 plan","quote":"决定这一轮写什么"}]""")
                    else if (failFirst && reviews == 1) text("""[{"item":"构思用到纪要","pass":false,"note":"构思没提纪要","target":"阶段要求 plan","quote":"决定这一轮写什么"}]""")
                    else text("""[{"item":"构思用到纪要","pass":true,"note":""},{"item":"世界书「雾港」的关键词覆盖「码头」","pass":true,"note":""}]""")
                }
                else -> error("没认出的任务：" + task.take(80))
            }
        }
    }

    private val analysis = "结构分析：雾港是一张纯文本卡，开场白两个，世界书一条，没有正则和变量。".repeat(8)

    private fun flow(fake: Fake) = InitFlow(
        fake.agent(guidance, analysis), ModelConfig(apiKey = "k"), "系统", harbor, null, template, Workbench.material(harbor), null,
    )

    @Test
    fun fakeModelRunsTheWholeFlowWithoutFailures() = runBlocking {
        val fake = Fake(failFirst = false)
        val run = flow(fake).execute(Workbench.Run("m"))
        assertEquals(emptyMap<String, String>(), run.errors)
        assertEquals(emptyList<String>(), run.review!!.filter { !it.pass }.map { it.item + "：" + it.note })
        // 5 个模型步骤各一次：读卡分析、记录表与阶段要求、世界书、正则与开场白、验收。
        assertEquals(5, fake.tasks.size)
        assertEquals(Workbench.READ_WHOLE, run.readMode)
        assertEquals(listOf("给开场白补一段剧情"), run.dropped.map { it.item })
        assertTrue(run.contract!!.accept.contains("世界书「雾港」的关键词覆盖「码头」"))
        assertEquals(listOf("人物", "检定建议表"), run.sheets!!.map { it.name })
        assertTrue("<content>" in run.guidance!!.write)
        assertEquals(1, run.book!!.size)
        assertEquals("<content>雾气漫过码头。</content>", run.openings!!["primary"])
        assertEquals("<content>天亮了。</content>", run.openings!!.values.last())
        assertTrue(run.sheetsDone && run.bookDone && run.regexDone && run.openingsDone)
        assertTrue(run.fixes.isEmpty())
    }

    @Test
    fun fixingAppliesGoodEditsAndDropsOnlyTheBadOne() = runBlocking {
        val fake = Fake(failFirst = true)
        val run = flow(fake).execute(Workbench.Run("m"))
        assertEquals(2, fake.reviews)
        assertEquals(1, run.fixes.size)
        val fix = run.fixes.single()
        assertTrue(fix.kept)
        assertEquals(0, fix.after)
        // 改对的那段阶段要求套上了，改了剧情的开场白被退回，原来的改写留着。
        assertTrue("纪要" in run.guidance!!.plan)
        assertEquals("<content>雾气漫过码头。</content>", run.openings!!["primary"])
        assertEquals(listOf("开场白"), fix.rejected.map { it.part })
        assertTrue(run.review!!.all { it.pass })
        assertEquals(emptyMap<String, String>(), run.errors)
    }

    @Test
    fun sameItemFailingForANewReasonKeepsTheRound() = runBlocking {
        // 第 1 轮把「纪要」改对了，复核时同一项换了个理由（检定建议表）再失败、没有新增未过项：算部分修复，这轮改动留着。
        val fake = Fake(failFirst = true, reword = true)
        val run = flow(fake).execute(Workbench.Run("m"))
        val first = run.fixes.first()
        assertTrue(first.kept)
        assertEquals(1, first.before)
        assertEquals(1, first.after)
        assertTrue(first.changes, "部分修复" in first.changes)
        assertTrue("纪要" in run.guidance!!.plan)
        // 第 2 轮再改不出东西（理由没变）就停，第 1 轮的改动不受影响。
        assertEquals(Workbench.FIX_ROUNDS, run.fixes.size)
        assertFalse(run.fixes.last().kept)
        assertTrue(run.fixStopped)
        assertTrue("纪要" in run.guidance!!.plan)
    }

    @Test
    fun oldProgressResumesFromTheNearestNewStep() = runBlocking {
        // 旧进度：分析和契约做完了、记录表做完了，阶段要求还没做。
        val fake = Fake(failFirst = false)
        val start = Workbench.Run(
            "m", inventory = Workbench.inventory(harbor), analysis = analysis,
            contract = dev.gorp.app.data.card.CardProfiles.Contract("适配", listOf("雾港终年起雾"), listOf(Tags.ACCEPT)),
            sheetsDone = true, sheets = template,
        )
        val run = flow(fake).execute(start)
        assertFalse(fake.tasks.any { "读完一次交出两样" in it })
        assertTrue(fake.tasks.first().contains("这一步一次交出两样：记录表"))
        assertNotNull(run.guidance)
        assertEquals(emptyMap<String, String>(), run.errors)
    }
}
