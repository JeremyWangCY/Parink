package dev.gorp.app.chat

import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.card.CardProfiles.Spent
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.llm.Meter
import dev.gorp.app.data.llm.Usage
import dev.gorp.app.data.memory.Sheet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkbenchTest {
    private val base = listOf(Sheet("人物", "CREATE TABLE people (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT NOT NULL UNIQUE -- 姓名\n);"))

    @Test
    fun parsesJsonFromFenceOrBraces() {
        assertEquals(JsonPrimitive("a"), (Workbench.parseJson("好的\n```json\n{\"plan\":\"a\"}\n```") as JsonObject)["plan"])
        assertEquals(2, (Workbench.parseJson("结果：[1, 2] 完") as JsonArray).size)
        val nested = "```json\n[{\"replaceString\":\"```html\\n<div/>\\n```\"}]\n```"
        assertEquals(1, (Workbench.parseJson(nested) as JsonArray).size)
    }

    @Test
    fun sheetsPlanThenEachTable() {
        // 有模板时只能 keep / edit / drop：初始化不许凭空加表。
        val noNew = assertThrows(IllegalArgumentException::class.java) {
            Workbench.sheetPlan(Workbench.parseJson("""[{"name":"人物","action":"keep"},{"name":"状态","action":"new","why":"体力"}]"""), base)
        }
        assertTrue("不许 new" in noNew.message!!)
        // 核心表（人物）连 edit 都不给；换成非核心表测 edit 的解析与替换。
        val frozen = assertThrows(IllegalArgumentException::class.java) {
            Workbench.sheetPlan(Workbench.parseJson("""[{"name":"人物","action":"edit"}]"""), base)
        }
        assertTrue("只能 keep 原样" in frozen.message!!)
        val editable = listOf(Sheet("任务表", "CREATE TABLE quests (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT NOT NULL -- 任务名称\n);"))
        val plan = Workbench.sheetPlan(Workbench.parseJson("""[{"name":"任务表","action":"edit"}]"""), editable)
        assertThrows(IllegalArgumentException::class.java) { Workbench.sheetPlan(Workbench.parseJson("""[{"name":"地点","action":"edit"}]"""), editable) }
        val state = Workbench.sheet(
            Workbench.parseJson("""{"name":"别名","ddl":"CREATE TABLE state (\n  row_id INTEGER PRIMARY KEY CHECK(row_id = 1), -- 行号\n  hp INTEGER NOT NULL -- 体力\n);","note":"一行"}"""),
            "任务表",
        )
        assertEquals("任务表", state.name)
        assertEquals(1, state.schema.maxRows)
        assertThrows(IllegalArgumentException::class.java) { Workbench.sheet(Workbench.parseJson("""{"name":"坏表","ddl":"随便写"}"""), "坏表") }
        val sheets = Workbench.assemble(plan, editable, mapOf("任务表" to state))
        assertEquals(listOf("任务表"), sheets.map { it.name })
        assertEquals(1, sheets[0].schema.maxRows)
    }

    @Test
    fun templateOnlyShrinksAndSummaryStaysFrozen() {
        // 没模板才允许 new 从零建；纪要表四列的功能、约束、note、periodic 一律冻结，连 edit 都不给。
        val fromScratch = Workbench.sheetPlan(Workbench.parseJson("""[{"name":"人物","action":"new","why":"体力"}]"""), emptyList())
        assertEquals(listOf("new"), fromScratch.map { it.action })
        val summary = Sheet("纪要表", "CREATE TABLE chronicle (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  summary TEXT NOT NULL -- 概览\n);", periodic = true)
        val ddl = """{"name":"纪要表","ddl":${Json.encodeToString(kotlinx.serialization.serializer<String>(), summary.ddl)},"note":"按时间追加"}"""
        val error = assertThrows(IllegalArgumentException::class.java) {
            Workbench.design(Workbench.parseJson("""[{"name":"纪要表","action":"edit","sheet":$ddl}]"""), listOf(summary))
        }
        assertTrue("只能 keep 原样" in error.message!!)
        val kept = Workbench.design(Workbench.parseJson("""[{"name":"纪要表","action":"keep"}]"""), listOf(summary))
        assertEquals(summary.ddl, kept.second.single().ddl)
        assertTrue(kept.second.single().periodic)
    }

    @Test
    fun optionsAndSummaryTablesAreNeverDropped() {
        val template = base + listOf(
            Sheet("检定建议表", "CREATE TABLE check_suggestions (\n  row_id INTEGER PRIMARY KEY CHECK(row_id BETWEEN 1 AND 5), -- 行号\n  display_text TEXT NOT NULL -- 展示文本\n);"),
            Sheet("纪要表", "CREATE TABLE chronicle (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  summary TEXT NOT NULL -- 概览\n);", periodic = true),
            Sheet("任务表", "CREATE TABLE quests (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  quest_name TEXT NOT NULL UNIQUE -- 任务名称\n);"),
        )
        // 候选行动和纪要每轮都要用：规划里不许 drop，别的表照旧可以去掉。
        assertThrows(IllegalArgumentException::class.java) {
            Workbench.sheetPlan(Workbench.parseJson("""[{"name":"检定建议表","action":"drop"},{"name":"人物","action":"keep"}]"""), template)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Workbench.sheetPlan(Workbench.parseJson("""[{"name":"纪要表","action":"drop"},{"name":"人物","action":"keep"}]"""), template)
        }
        val plan = Workbench.sheetPlan(Workbench.parseJson("""[{"name":"任务表","action":"drop","why":"MVU 变量里已有任务"},{"name":"人物","action":"keep"}]"""), template)
        // 规划里没提到的模板表按 keep 补上，不会被悄悄丢掉。
        assertEquals(listOf("任务表", "人物", "检定建议表", "纪要表"), plan.map { it.name })
        assertEquals(listOf("keep", "keep"), plan.drop(2).map { it.action })
        assertTrue(Workbench.mustKeep(template[1]))
        assertTrue(Workbench.mustKeep(template[2]))
        assertFalse(Workbench.mustKeep(template[3]))
    }

    @Test
    fun templateTablesAreNotThrownAwayInBulk() {
        val template = listOf("物品", "任务", "地点", "状态", "势力", "天气").map { Sheet(it, "CREATE TABLE t_$it (\n  row_id INTEGER PRIMARY KEY -- 行号\n);") }
        // 6 张去掉 3 张（超过三分之一）当成重画一套，交回去让它重新想。
        assertThrows(IllegalArgumentException::class.java) {
            Workbench.sheetPlan(
                Workbench.parseJson("""[{"name":"物品","action":"drop","why":"MVU 覆盖"},{"name":"任务","action":"drop","why":"MVU 覆盖"},{"name":"地点","action":"drop","why":"MVU 覆盖"}]"""),
                template,
            )
        }
        // 少数让位给变量系统是正常的，照旧放行。
        val plan = Workbench.sheetPlan(
            Workbench.parseJson("""[{"name":"物品","action":"drop","why":"变量里已有背包"},{"name":"任务","action":"drop","why":"MVU 的 stat_data 覆盖了任务"},{"name":"地点","action":"keep"}]"""),
            template,
        )
        assertEquals(6, plan.size)
    }

    @Test
    fun sheetTaskKeepsTheChosenTemplate() {
        val task = Workbench.sheetsTask(base)
        // 模板是玩家自己调的：默认 keep，删改要有理由（变量或别的表已经覆盖）。
        assertTrue(task.contains("默认 keep"))
        assertTrue(task.contains("MVU"))
        assertTrue(task.contains("不要顺手改列名"))
        // 没有模板时才新造。
        assertTrue(Workbench.sheetsTask(emptyList()).contains("没有模板"))
    }

    @Test
    fun analysisKnowsTheTablesTheUserAlreadyHas() {
        val template = listOf(Sheet("纪要表", "CREATE TABLE chronicle (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  summary TEXT NOT NULL -- 概览\n);", periodic = true))
        val withTemplate = InitFlow.readTask(card, Workbench.Inventory("角色卡", emptyList()), template, emptyList(), material = "材料")
        // 读卡分析就把模板表摆出来：后面建表那一步才不会照着分析另起一套，把玩家的表删掉。
        assertTrue(withTemplate.contains("纪要表"))
        assertTrue(withTemplate.contains("概览"))
        assertTrue(withTemplate.contains("默认沿用"))
        assertFalse(InitFlow.readTask(card, Workbench.Inventory("角色卡", emptyList()), emptyList(), emptyList(), material = "材料").contains("用户已有的记录表模板"))
    }

    @Test
    fun guideSendsTheFillerToTheOptionsTable() {
        val sheets = listOf(
            Sheet("检定建议表", "CREATE TABLE check_suggestions (\n  row_id INTEGER PRIMARY KEY CHECK(row_id BETWEEN 1 AND 5), -- 行号\n  display_text TEXT NOT NULL -- 展示文本\n  dice_command TEXT NOT NULL -- 骰子命令\n);"),
        )
        val task = Workbench.guideTask(card, null, sheets)
        // 候选行动不再另开一路：填写要求直接指着表里的那一列说，初始化不必新造一张表。
        assertTrue("检定建议表" in task)
        assertTrue("展示文本" in task)
        assertTrue("按钮" in task)
        assertTrue("正文不要再输出选项块" in task)
        // 没有记录表的纯文字卡：候选行动只能写在正文里，界面认 <options> 块。
        val bare = Workbench.guideTask(card, null, emptyList())
        assertTrue("没有记录表时正文要写 <options>", bare.contains("<options>"))
        assertFalse("没有表就别提记录表里的列", bare.contains("检定建议"))
    }

    @Test
    fun initializationTellsTheModelHowToTreatEjs() {
        // 卡里的 <% %> 是 EJS：正文和显示会执行，后台阶段只取渲染文本、不回写副作用。
        // 初始化必须知道这条边界，否则要么把有信息价值的动态文本整段删掉，要么把模板源码抄进阶段要求和表 note。
        val analysis = InitFlow.readTask(card, Workbench.Inventory("角色卡", emptyList()), emptyList(), emptyList(), material = "材料")
        assertTrue(analysis.contains("EJS"))

        val sheets = listOf(Sheet("人物", "CREATE TABLE people (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT -- 姓名\n);"))
        assertTrue(Workbench.sheetsTask(sheets).contains("不要放 EJS"))

        val guide = Workbench.guideTask(card, null, sheets)
        assertTrue(guide.contains("阶段要求一律写纯文字"))
        assertTrue(guide.contains("不要放 EJS"))

        val book = Workbench.bookTask(card, null, emptyList())
        assertTrue(book.contains("EJS"))
        assertTrue(book.contains("只取渲染后的文本"))
        assertTrue(book.contains("不要为了"))
    }

    @Test
    fun regexDecisionsApplyToOriginal() {
        val original = Json.parseToJsonElement(
            """[{"scriptName":"隐藏变量","findRegex":"/<UpdateVariable>[\\s\\S]*?<\/UpdateVariable>/g","replaceString":"","placement":[2]},
                {"scriptName":"状态栏","findRegex":"/<status>/g","replaceString":"<div>很长</div>","placement":[2],"markdownOnly":true}]""",
        ) as JsonArray
        val reply = """[{"index":0,"action":"drop","reason":"后台结算"},{"index":1,"action":"edit","findRegex":"/<status\\/?>/g"},
            {"action":"add","scriptName":"选项","findRegex":"/<options>([\\s\\S]*?)<\/options>/g","replaceString":"$1","placement":[2]}]"""
        val result = Workbench.regex(Workbench.parseJson(reply), original)
        assertEquals(2, result.size)
        val status = result[0] as JsonObject
        assertEquals("/<status\\/?>/g", (status["findRegex"] as JsonPrimitive).content)
        assertEquals("<div>很长</div>", (status["replaceString"] as JsonPrimitive).content)
        assertTrue((result[1] as JsonObject)["id"] != null)
        val broken = """[{"index":1,"action":"edit","findRegex":"/(未闭合/g"}]"""
        assertThrows(IllegalArgumentException::class.java) { Workbench.regex(Workbench.parseJson(broken), original) }
    }

    private val library = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"测试卡","description":"设定","first_mes":"开场一","alternate_greetings":["开场二长一些"],
            "character_book":{"entries":[{"comment":"总纲","constant":true,"content":"常驻内容"},{"comment":"城市","keys":["城","都"],"content":"城市内容"},
              {"comment":"废弃","enabled":false,"content":"旧的"},{"comment":"城市副本","keys":["城"],"content":"城市内容"},{"comment":"关常驻","constant":true,"enabled":false,"content":"关了"}]}}}""",
        ).jsonObject,
    )

    @Test
    fun catalogMarksEntries() {
        val parts = Workbench.material(library)
        val catalog = Workbench.catalog(library, null, parts, listOf("主书" to 3, "附加" to 2))
        val lines = catalog.lines()
        assertTrue(lines.first { it.startsWith("#0「总纲」") }.let { "常驻" in it && "书：主书" in it && "4 字" in it })
        assertTrue(lines.first { it.startsWith("#1「城市」") }.let { "关键词：城,都" in it && "重复" !in it })
        assertTrue(lines.first { it.startsWith("#2「废弃」") }.contains("关闭"))
        assertTrue(lines.first { it.startsWith("#3「城市副本」") }.let { "重复#1" in it && "书：附加" in it })
        assertTrue("开场白 2 个" in catalog)
        // 书的条目数对不上就不标所属书。
        assertFalse("书：" in Workbench.catalog(library, null, parts, listOf("主书" to 1)))
        // 必读全文：基本信息、第一个开场白、启用的常驻条目（关掉的常驻不给）。
        val given = Workbench.given(library, parts).map { parts[it].substringBefore('\n') }
        assertEquals(listOf("【名字】", "【开场白 1】"), given.take(2))
        assertEquals(1, given.count { it.startsWith("【世界书") })
        assertTrue(given.last().startsWith("【世界书 0「总纲」"))
    }

    @Test
    fun readEntriesByIndexOrKeyword() {
        val parts = Workbench.material(library)
        val tools = WorkbenchTools(library, parts, null, { null }, alreadyRead = setOf(0))
        val byRange = tools.entries("1-2, 9", null)
        assertTrue("城市内容" in byRange && "旧的" in byRange && "没有这些序号：9" in byRange)
        assertEquals(setOf(0, 1, 2), tools.readEntries)
        val byKeyword = tools.entries(null, "城市")
        assertTrue("城市副本" in byKeyword)
        assertEquals(setOf(0, 1, 2, 3), tools.readEntries)
        assertTrue(tools.entries(null, "没有的词").startsWith("没有找到"))
        assertThrows(IllegalArgumentException::class.java) { tools.entries(null, null) }
        // read_part 读到条目也算读过。
        tools.read(parts.indexOfFirst { it.startsWith("【世界书 4「") }, 0)
        assertTrue(4 in tools.readEntries)
    }

    @Test
    fun fitsEstimatesByModelContext() {
        assertEquals(1000, Workbench.estimateTokens("字".repeat(1000)))
        assertEquals(300, Workbench.estimateTokens("a".repeat(1000)))
        val small = listOf("字".repeat(10_000))
        assertTrue(Workbench.fits(small, 0, 4096))
        assertFalse(Workbench.fits(small, 16_000, 4096))
        val huge = List(50) { "字".repeat(10_000) }
        assertFalse(Workbench.fits(huge, 0, 4096))
        assertTrue(Workbench.fits(huge, 1_000_000, 8192))
        // maxTokens 设得大也只留笔记的余量：6 万字在 128k 上下文里一次全给。
        assertTrue(Workbench.fits(listOf("字".repeat(60_000)), 128_000, 16_384))
        assertEquals(128_000, dev.gorp.app.data.llm.ContextWindow.guess("deepseek-v4.1-flash-1017"))
        assertEquals(200_000, dev.gorp.app.data.llm.ContextWindow.guess("claude-opus-5-5"))
        assertEquals(0, dev.gorp.app.data.llm.ContextWindow.guess("my-local-model"))
    }

    @Test
    fun coverageCheckNeedsReadEntries() {
        val edits = listOf(BookEdits.Edit("edit", 1, "城市"), BookEdits.Edit("drop", 2, "废弃"), BookEdits.Edit("add"))
        fun coverage(run: Workbench.Run) = Workbench.checks(library, Workbench.inventory(library), run).firstOrNull { it.item == "改动的世界书条目都读过" }
        val unread = coverage(Workbench.Run("m", book = edits, readMode = Workbench.READ_INDEX, readEntries = setOf(0, 1)))!!
        assertFalse(unread.pass)
        assertTrue("#2" in unread.note && "#1" !in unread.note)
        assertTrue(coverage(Workbench.Run("m", book = edits, readMode = Workbench.READ_INDEX, readEntries = setOf(1, 2)))!!.pass)
        // 旧版切块精读的记录没有已读信息，不查。
        assertEquals(null, coverage(Workbench.Run("m", book = edits)))
    }

    private val ddl = "CREATE TABLE state (\n  row_id INTEGER PRIMARY KEY CHECK(row_id = 1), -- 行号\n  hp INTEGER NOT NULL -- 体力\n);"

    @Test
    fun sheetsDesignedInOneReply() {
        val reply = """[{"name":"人物","action":"keep"}]"""
        val (plan, sheets) = Workbench.design(Workbench.parseJson(reply), base)
        assertEquals(listOf("keep"), plan.map { it.action })
        assertEquals(listOf("人物"), sheets.map { it.name })
        // 有模板时 new 会被挡回去。
        val noNew = assertThrows(IllegalArgumentException::class.java) {
            Workbench.design(Workbench.parseJson("""[{"name":"人物","action":"keep"},{"name":"状态","action":"new","why":"体力","sheet":{"name":"状态","ddl":${Json.encodeToString(kotlinx.serialization.serializer<String>(), ddl)},"note":"一行"}}]"""), base)
        }
        assertTrue("不许 new" in noNew.message!!)
        // 核心表 edit 也被挡回去。
        val frozen = assertThrows(IllegalArgumentException::class.java) {
            Workbench.design(Workbench.parseJson("""[{"name":"人物","action":"edit","sheet":{"name":"人物","ddl":${Json.encodeToString(kotlinx.serialization.serializer<String>(), ddl)},"note":"一行"}}]"""), base)
        }
        assertTrue("只能 keep 原样" in frozen.message!!)
        // 非核心表：建表语句不合法、漏了 sheet，错误一起交回去改。
        val editable = listOf(Sheet("任务表", "CREATE TABLE quests (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT NOT NULL -- 任务名称\n);"))
        val bad = """[{"name":"任务表","action":"edit","sheet":{"name":"任务表","ddl":"people 表：名字"}}]"""
        val error = assertThrows(IllegalArgumentException::class.java) { Workbench.design(Workbench.parseJson(bad), editable) }
        // 缺 row_id 由程序补，不再算错（见 WorkbenchFixTest）；不是建表语句照样报。
        assertTrue(error.message, "建表语句" in error.message!!)
        val missing = assertThrows(IllegalArgumentException::class.java) { Workbench.design(Workbench.parseJson("""[{"name":"任务表","action":"edit"}]"""), editable) }
        assertTrue("要带 sheet" in missing.message!!)
    }

    @Test
    fun failedStepsBecomeChecksUntilFixed() {
        val run = Workbench.Run("m", errors = mapOf(Workbench.Step.SHEETS.name to "建表语句：缺 row_id 列"))
        val failed = Workbench.checks(library, Workbench.inventory(library), run).first { it.item == "记录表产出可用" }
        assertFalse(failed.pass)
        assertTrue("row_id" in failed.note)
        val patch = Workbench.parseJson("""{"sheets":[{"name":"状态","ddl":${Json.encodeToString(kotlinx.serialization.serializer<String>(), ddl)},"note":"一行"}]}""")
        val fixed = Workbench.fix(patch, run, library.book!!.entries, null).run
        assertTrue(fixed.errors.isEmpty())
        assertTrue(Workbench.checks(library, Workbench.inventory(library), fixed).none { it.item == "记录表产出可用" })
    }

    @Test
    fun unifiedTagCheckOnlyLooksAtOwnOutput() {
        val old = CharacterCard.from(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"旧卡","first_mes":"开场",
                "character_book":{"entries":[{"comment":"格式","constant":true,"content":"正文写在 <game> 里"},{"comment":"选项","constant":true,"content":"选项写在 <choice> 里"}]}}}""",
            ).jsonObject,
        )
        fun unified(run: Workbench.Run) = Workbench.checks(old, Workbench.inventory(old), run).first { it.item == "阶段要求和世界书用统一标签" }
        val guidance = Workbench.Guidance("构思", "正文包在 <content> 里，选项包在 <options> 里；卡原文的 <game> 以统一标签为准", "填表", "总结")
        // 没动的原条目不查（运行时认旧写法），说明性的提及不算。
        assertTrue(unified(Workbench.Run("m", guidance = guidance)).pass)
        // 工作台改写过的条目还留着旧标签就不过。
        val edit = BookEdits.Edit("edit", 1, "选项", "选项写在 <choice> 里".hashCode(), fields = JsonObject(mapOf("content" to JsonPrimitive("每轮给三个选项，写在 <choice> 里"))))
        val failed = unified(Workbench.Run("m", guidance = guidance, book = listOf(edit)))
        assertFalse(failed.pass)
        assertTrue("<choice>" in failed.note && "<game>" !in failed.note)
    }

    @Test
    fun everyAgentStepHasBudget() {
        val agentSteps = listOf(Workbench.Step.READ, Workbench.Step.SHEETS, Workbench.Step.BOOK, Workbench.Step.REGEX, Workbench.Step.VERIFY)
        assertTrue(agentSteps.all { (Workbench.STEP_BUDGET[it] ?: 0) > 0 })
        assertTrue(Workbench.FIX_BUDGET > 0)
    }

    @Test
    fun fiveModelStepsBetweenInventoryAndSave() {
        val steps = Workbench.Step.entries.filter { it != Workbench.Step.CUSTOM }.map { it.label }
        assertEquals(listOf("盘点", "读卡分析", "记录表与阶段要求", "世界书", "正则与开场白", "验收修正", "保存"), steps)
    }

    @Test
    fun oldNineStepRunMovesIntoTheMergedSteps() {
        // 旧进度：精读、分析、契约、阶段要求、开场白各占一步。
        val old = """{"model":"m","analysis":"分析","contract":{"goal":"g"},
            "spent":{"READ":{"requests":1},"ANALYZE":{"requests":2},"CONTRACT":{"requests":3},"GUIDE":{"requests":4},"SHEETS":{"requests":5},"OPENING":{"requests":6},"REGEX":{"requests":7}},
            "errors":{"GUIDE":"太长","OPENING":"剧情改了"},"log":{"ANALYZE":["读条目"],"READ":["读全文"]}}"""
        val run = Workbench.migrate(Json { ignoreUnknownKeys = true }.decodeFromString(Workbench.Run.serializer(), old))
        assertEquals(setOf("READ", "SHEETS", "REGEX"), run.spent.keys)
        assertEquals(6, run.spent["READ"]!!.requests)
        assertEquals(9, run.spent["SHEETS"]!!.requests)
        assertEquals(13, run.spent["REGEX"]!!.requests)
        // 现在的键在前：先是精读的过程，再接分析的。
        assertEquals(listOf("读全文", "读条目"), run.log["READ"])
        // 阶段要求、开场白的错误记在合并步骤的块名下，不把整步记成没成。
        assertEquals(mapOf(InitFlow.GUIDE_PART to "太长", InitFlow.OPENING_PART to "剧情改了"), run.errors)
    }

    @Test
    fun oldRunWithSeparateFixStepStillLoads() {
        // 旧进度：回修单列一步，用量、过程、出错按 "FIX" 存。
        val old = """{"model":"m","review":[{"item":"x","pass":false}],"fixes":[{"before":1,"after":1,"changes":"改了","kept":false}],
            "spent":{"VERIFY":{"requests":1,"input":100},"FIX":{"requests":2,"input":50}},
            "log":{"VERIFY":["查卡"],"FIX":["读条目"]},"issues":{"FIX":{"retries":1,"messages":["坏"]}},"openingsDone":false}"""
        val run = Workbench.migrate(Json { ignoreUnknownKeys = true }.decodeFromString(Workbench.Run.serializer(), old))
        assertEquals(setOf("VERIFY"), run.spent.keys)
        assertEquals(3, run.spent["VERIFY"]!!.requests)
        assertEquals(150, run.spent["VERIFY"]!!.input)
        assertEquals(listOf("查卡", "读条目"), run.log["VERIFY"])
        assertEquals(1, run.issues["VERIFY"]!!.retries)
        assertEquals(1, run.fixes.size)
        // 没有旧键的原样返回。
        val fresh = Workbench.Run("m", spent = mapOf("VERIFY" to Spent(requests = 1)))
        assertTrue(Workbench.migrate(fresh) === fresh)
    }

    @Test
    fun fixCanReformatOpeningsButNotTheStory() {
        val originals = mapOf("primary" to "夜深了。<choice>走</choice>", "alternate:1" to "清晨。")
        val run = Workbench.Run("m", openings = mapOf("primary" to "<content>夜深了。</content>"))
        val patch = Workbench.fix(
            Workbench.parseJson("""{"openings":{"alternate:1":"<content>清晨。</content>","primary":"<content>天亮了。</content>","nope":"<content>x</content>"}}"""),
            run, emptyList(), null, originalOpenings = originals,
        )
        assertEquals("<content>清晨。</content>", patch.run.openings!!["alternate:1"])
        // 改了剧情的退回，之前改写好的留着。
        assertEquals("<content>夜深了。</content>", patch.run.openings!!["primary"])
        assertEquals(setOf("primary", "nope"), patch.rejected.filter { it.part == "开场白" }.map { it.name }.toSet())
        val stale = Workbench.fix(Workbench.parseJson("""{"openings":{"alternate:1":"<game>清晨。</game>"}}"""), run, emptyList(), null, originalOpenings = originals)
        assertTrue(stale.changes.isEmpty())
        assertTrue(stale.rejected.single().error.startsWith("还有旧标签"))
    }

    @Test
    fun fixTaskShowsRewrittenOpenings() {
        val contract = CardProfiles.Contract("目标", listOf("红线"), listOf("开场白统一成 <content>"))
        val run = Workbench.Run("m", guidance = Workbench.Guidance(write = "写"), openings = mapOf("primary" to "<content>夜深了。</content>"))
        val task = Workbench.fixTask(card, contract, run, listOf(CardProfiles.Check("开场白统一成 <content>", false, "开场白 1 还有 <game>")), emptyList())
        assertTrue("edit_opening" in task)
        assertTrue("<content>夜深了。</content>" in task)
        assertTrue("【开场白】" in task)
    }

    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","first_mes":"夜深了。<initvar>{\"体力\":1}</initvar>\n<status/>",
            "character_book":{"entries":[{"comment":"[mvu_update]规则","constant":true,"content":"体力下降"},{"comment":"王都","keys":["王都"],"content":"城"},{"comment":"旧","enabled":false,"content":"x"}]},
            "extensions":{"tavern_helper":{"scripts":[{"name":"按钮"}]},"regex_scripts":[
              {"scriptName":"状态栏","findRegex":"/<status\\/>/g","replaceString":"<div>栏</div>","placement":[2],"markdownOnly":true},
              {"scriptName":"清理","findRegex":"/<think>[\\s\\S]*?<\\/think>/g","replaceString":"","placement":[2],"promptOnly":true}]}}}""",
        ).jsonObject,
    )

    @Test
    fun inventoryCountsParts() {
        val inventory = Workbench.inventory(card)
        assertEquals("MVU 变量卡 + 前端卡", inventory.type)
        assertEquals(listOf("status"), inventory.markers)
        assertTrue(inventory.facts.any { it == "世界书 3 条：常驻 1、关键词触发 1、关闭 1" })
        assertTrue(inventory.facts.any { it.startsWith("酒馆助手脚本 1 个") })
    }

    @Test
    fun checksAndContract() {
        val inventory = Workbench.inventory(card)
        val run = Workbench.Run("m", guidance = Workbench.Guidance("a", "b", "", "d"))
        val checks = Workbench.checks(card, inventory, run)
        assertFalse(checks.first { it.item == "阶段要求齐全" }.pass)
        assertTrue(checks.first { it.item.startsWith("开场白") }.pass)
        val dropped = JsonArray(emptyList())
        assertFalse(Workbench.checks(card, inventory, run.copy(regex = dropped)).first { it.item.startsWith("开场白") }.pass)
        assertThrows(IllegalArgumentException::class.java) { Workbench.contract(Workbench.parseJson("""{"goal":"","keep":[],"accept":["x"]}""")) }
        assertEquals(listOf("x", Tags.ACCEPT), Workbench.contract(Workbench.parseJson("""{"goal":"g","keep":["k",""],"accept":["x"]}""")).accept)
        assertEquals(listOf("用统一标签"), Workbench.contract(Workbench.parseJson("""{"goal":"g","keep":["k"],"accept":["用统一标签"]}""")).accept)
        val review = Workbench.review(Workbench.parseJson("""[{"item":"x","pass":false,"note":"没做"}]"""))
        assertEquals("没做", review.single().note)
        assertThrows(IllegalArgumentException::class.java) { Workbench.review(Workbench.parseJson("""[{"item":"x"}]""")) }
    }

    @Test
    fun unifiedTagChecks() {
        val old = CharacterCard.from(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"测","first_mes":"<game>开场</game>",
                "character_book":{"entries":[{"comment":"格式","constant":true,"content":"正文写在 <game></game> 里"}]},
                "extensions":{"regex_scripts":[{"scriptName":"正文","findRegex":"/<game>([\\s\\S]*?)<\\/game>/g","replaceString":"$1","placement":[2],"markdownOnly":true}]}}}""",
            ).jsonObject,
        )
        val inventory = Workbench.inventory(old)
        assertTrue(inventory.facts.any { it == "要统一的旧标签：<game>→<content>" })
        val run = Workbench.Run("m", guidance = Workbench.Guidance("a", "正文包在 <content> 里", "c", "d"))
        // 候选行动改由填表的表产出之后，正文要求只查 <content>，不再要求写 <options>。
        assertFalse(Workbench.checks(old, inventory, run.copy(guidance = run.guidance!!.copy(write = "文风冷一点"))).first { it.item.startsWith("正文要求写明") }.pass)
        assertTrue(Workbench.checks(old, inventory, run).first { it.item.startsWith("正文要求写明") }.pass)
        val before = Workbench.checks(old, inventory, run)
        // 没动的原条目不归工作台查（运行时认旧写法）；阶段要求里实打实用旧标签才不过。
        assertTrue(before.first { it.item == "阶段要求和世界书用统一标签" }.pass)
        assertFalse(Workbench.checks(old, inventory, run.copy(guidance = run.guidance!!.copy(plan = "每轮先在 <game> 里写场景"))).first { it.item == "阶段要求和世界书用统一标签" }.pass)
        assertFalse(before.first { it.item == "正则认 <content>（原 <game>）" }.pass)
        // 改名时把正则整条删掉也不行：旧楼层没人显示了。
        val dropped = Workbench.checks(old, inventory, run.copy(regex = JsonArray(emptyList())))
        assertTrue(dropped.first { it.item == "正则认 <content>（原 <game>）" }.note.contains("被删了"))
        val fixed = run.copy(
            book = BookEdits.parse(Workbench.parseJson("""[{"index":0,"action":"edit","content":"正文写在 <content></content> 里"}]"""), old.book!!.entries),
            regex = Workbench.regex(Workbench.parseJson("""[{"index":0,"action":"edit","findRegex":"/<(game|content)>([\\s\\S]*?)<\\/\\1>/g","replaceString":"$2"}]"""), old.extensions["regex_scripts"] as JsonArray),
        )
        val after = Workbench.checks(old, inventory, fixed)
        assertTrue(after.first { it.item == "阶段要求和世界书用统一标签" }.pass)
        assertTrue(after.first { it.item == "正则认 <content>（原 <game>）" }.pass)
        assertTrue(after.first { it.item.startsWith("开场白") }.pass)
    }

    @Test
    fun openingsRewriteTagsOnly() {
        val old = CharacterCard.from(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"测","first_mes":"<game class=\"a\">雨夜。</game>\n<choice>\n1. 进门\n</choice>",
                "alternate_greetings":["<content>好</content>","清晨，{{user}}醒来。<tucao>哈</tucao>"]}}""",
            ).jsonObject,
        )
        assertEquals("<content class=\"a\">雨夜。</content>\n<options>\n1. 进门\n</options>", Tags.rewrite(old.firstMes))
        val drafts = Workbench.openingDrafts(old)
        // 已经是统一标签、有 <content> 的不动；没有 <content> 的要整理格式。
        assertEquals(setOf("primary", "alternate:1"), drafts.keys)
        val reply = """{"primary":"<content>雨夜！</content>","alternate:1":"<content>\n清晨，{{user}}醒来。\n</content>\n<tucao>哈</tucao>"}"""
        val openings = Workbench.openings(Workbench.parseJson(reply), drafts)
        // 改了剧情（。→！）的作废，退回只换标签的底稿。
        assertEquals(drafts["primary"], openings["primary"])
        assertEquals("<content>\n清晨，{{user}}醒来。\n</content>\n<tucao>哈</tucao>", openings["alternate:1"])
        assertTrue(Workbench.openingChecks(old, openings).all { it.pass })
        val bad = Workbench.openingChecks(old, mapOf("primary" to "<game>雨夜</game>"))
        assertFalse(bad.first { it.item.endsWith("没有旧标签") }.pass)
        assertFalse(bad.first { it.item.endsWith("剧情没改") }.pass)
        val card = old.withOpenings(openings)
        assertEquals(openings["primary"], card.openings.first().text)
        assertEquals("<content>好</content>", card.alternateGreetings[0])
    }

    @Test
    fun presetIsMaterial() {
        val preset = Preset.parse(
            "测预设",
            Json.parseToJsonElement(
                """{"prompts":[{"identifier":"a","name":"格式","role":"system","content":"正文写在 <game> 里"},{"identifier":"b","name":"关掉的","content":"x"}],
                "prompt_order":[{"character_id":100001,"order":[{"identifier":"a","enabled":true},{"identifier":"b","enabled":false}]}]}""",
            ).jsonObject,
        )
        val parts = Workbench.material(card, preset)
        assertTrue(parts.any { it.startsWith("【聊天预设「测预设」条目「格式」") })
        assertFalse(parts.any { it.contains("关掉的") })
        val inventory = Workbench.inventory(card, preset)
        assertTrue(inventory.facts.any { it.startsWith("聊天预设「测预设」：启用条目 1 条") })
        assertTrue(inventory.facts.any { it == "要统一的旧标签：<game>→<content>" })
        assertTrue(Workbench.inventory(card).facts.any { it.startsWith("没选聊天预设") })
    }

    @Test
    fun spentMergesByStage() {
        val meter = dev.gorp.app.data.llm.Meter()
        meter.stage = "READ"
        meter.request(dev.gorp.app.data.llm.Usage(1000, 0, 200), 1500, null)
        meter.stage = "JUDGE"
        meter.request(null, 500, null)
        val merged = CardProfiles.Spent.merge(mapOf("READ" to CardProfiles.Spent(1, 0, 500, 100, 1000)), meter.round())
        assertEquals(CardProfiles.Spent(2, 0, 1500, 300, 2500), merged["READ"])
        assertEquals("1 次请求 · 用时 0s", merged["JUDGE"]!!.brief())
        assertEquals("输入 1.5k tok · 输出 300 tok · 缓存命中 0% · 用时 2s", merged["READ"]!!.brief().replace(',', '.'))
    }

    @Test
    fun originalFloorsKeepEarliest() {
        val profile = CardProfiles.Profile(
            beforeFloors = mapOf("a" to "初始化前"),
            customs = listOf(
                CardProfiles.Custom("r1", "", 1, beforeFloors = mapOf("a" to "改造1前", "b" to "b改造1前")),
                CardProfiles.Custom("r2", "", 2, beforeFloors = mapOf("b" to "b改造2前", "c" to "c改造2前")),
            ),
        )
        assertEquals(mapOf("a" to "初始化前", "b" to "b改造1前", "c" to "c改造2前"), Workbench.originalFloors(profile))
    }

    @Test
    fun undoToRestoresChosenVersion() {
        val customs = listOf(
            CardProfiles.Custom("r1", "", 1, beforePlan = "p0", beforeWrite = "w0", beforeUpdate = "u0", beforeSummary = "s0", beforeReview = "v0", beforeOpenings = mapOf("primary" to "o0")),
            CardProfiles.Custom("r2", "", 2, beforePlan = "p1", beforeWrite = "w1", beforeUpdate = "u1", beforeSummary = "s1", beforeReview = "v1", beforeOpenings = mapOf("primary" to "o1")),
            CardProfiles.Custom("r3", "", 3, beforePlan = "p2", beforeWrite = "w2", beforeUpdate = "u2", beforeSummary = "s2", beforeReview = "v2", beforeOpenings = mapOf("primary" to "o2")),
        )
        val profile = CardProfiles.Profile(
            plan = "p3", write = "w3", update = "u3", summary = "s3", reviewGuide = "v3",
            openings = mapOf("primary" to "o3"), customs = customs,
        )
        // 撤销最近一次 = 回到最后一版之前，两种写法结果一致。
        assertEquals(profile.undoLast(), profile.undoTo(2))
        assertEquals(2, profile.undoLast().customs.size)

        val back = profile.undoTo(1)
        assertEquals("p1", back.plan)
        assertEquals("w1", back.write)
        assertEquals("u1", back.update)
        assertEquals("s1", back.summary)
        assertEquals("v1", back.reviewGuide)
        assertEquals(mapOf("primary" to "o1"), back.openings)
        assertEquals(listOf("r1"), back.customs.map { it.request })

        val fresh = profile.undoTo(0)
        assertEquals("p0", fresh.plan)
        assertEquals(mapOf("primary" to "o0"), fresh.openings)
        assertTrue(fresh.customs.isEmpty())
        assertEquals(fresh, fresh.undoTo(0))
        assertThrows(IllegalArgumentException::class.java) { profile.undoTo(4) }
    }

    @Test
    fun floorsBeforeOnlyCoversRolledBackRange() {
        val customs = listOf(
            CardProfiles.Custom("r1", "", 1, beforeFloors = mapOf("a" to "a0", "b" to "b0")),
            CardProfiles.Custom("r2", "", 2, beforeFloors = mapOf("b" to "b1", "c" to "c1")),
            CardProfiles.Custom("r3", "", 3, beforeFloors = mapOf("c" to "c2", "d" to "d2")),
        )
        // 撤销最近一次：只恢复这一次同步过的首楼。
        assertEquals(mapOf("c" to "c2", "d" to "d2"), Workbench.floorsBefore(customs, 2))
        // 回到第 2 次之前：两次一起撤销，重叠的对话以更早那次记的为准；a 属于仍保留的 r1，不动。
        assertEquals(mapOf("b" to "b1", "c" to "c1", "d" to "d2"), Workbench.floorsBefore(customs, 1))
        // 回到最初：所有改造动过的首楼都恢复。
        assertEquals(mapOf("a" to "a0", "b" to "b0", "c" to "c1", "d" to "d2"), Workbench.floorsBefore(customs, 0))
        assertTrue(Workbench.floorsBefore(customs, 3).isEmpty())
    }

    @Test fun judgeVerdictClampsScoreAndDropsBlankIssues() {
        val verdict = Workbench.verdict(Json.parseToJsonElement("""{"score": 12.5, "issues": ["新人物没有关键词", " ", "和红线冲突"]}"""))
        assertEquals(10, verdict.score)
        assertEquals(listOf("新人物没有关键词", "和红线冲突"), verdict.issues)
        assertThrows(IllegalArgumentException::class.java) { Workbench.verdict(Json.parseToJsonElement("""{"issues": []}""")) }
    }

    @Test
    fun fixTaskTrustsAnalysisInsteadOfRereading() {
        val run = Workbench.Run("m", analysis = "龙族分三支，主角是混血种", guidance = Workbench.Guidance("a", "b", "c", "d"))
        val task = Workbench.fixTask(card, CardProfiles.Contract("g", listOf("k"), listOf("x")), run, listOf(CardProfiles.Check("x", false, "没做")), emptyList())
        assertTrue("不要重读整卡" in task)
        assertTrue("龙族分三支" in task.substringAfter("【结构分析】"))
        assertTrue(Workbench.FIX_CALLS < Agent.MAX_CALLS)
    }

    @Test
    fun activeMarkersSurviveUntilCleared() {
        val file = java.io.File(kotlin.io.path.createTempDirectory("bench").toFile(), "active.json")
        Workbench.writeActive(file, "a", Workbench.Active(modelId = "m1", online = false, fresh = true))
        Workbench.writeActive(file, "b", Workbench.Active(custom = true, request = "加个人物", resumes = 2))
        // 进程被杀后重新读：两张卡的活都还在，参数原样。
        val read = Workbench.readActives(file)
        assertEquals(setOf("a", "b"), read.keys)
        assertEquals(Workbench.Active(modelId = "m1", online = false, fresh = true), read["a"])
        assertEquals("加个人物", read["b"]!!.request)
        Workbench.writeActive(file, "a", null)
        Workbench.writeActive(file, "b", null)
        assertFalse(file.exists())
        assertTrue(Workbench.readActives(file).isEmpty())
    }

    @Test
    fun spentKeptWhenInterruptedAndAccumulatedOnResume() {
        val file = java.io.File.createTempFile("run", ".json").apply { deleteOnExit() }
        val json = Json { encodeDefaults = false }
        // 上次落盘时精读已经跑完；之后结构分析跑到一半被停。
        val base = mapOf("READ" to Spent(requests = 1, input = 5000))
        file.writeText(json.encodeToString(Workbench.Run.serializer(), Workbench.Run("m", total = 1, spent = base)))
        val first = Meter().apply { stage = "ANALYZE"; request(Usage(1000, 0, 200), 50, null) }
        Workbench.keepSpent(file, Spent.merge(base, first.round()))
        val stopped = json.decodeFromString(Workbench.Run.serializer(), file.readText())
        assertEquals(1, stopped.total)
        assertEquals(5000, stopped.spent["READ"]!!.input)
        assertEquals(1000, stopped.spent["ANALYZE"]!!.input)
        // 点「继续」：在文件里的用量上接着加，不从零算。
        val second = Meter().apply { stage = "ANALYZE"; request(Usage(300, 0, 10), 5, null) }
        val resumed = Spent.merge(stopped.spent, second.round())
        assertEquals(1300, resumed["ANALYZE"]!!.input)
        assertEquals(5000, resumed["READ"]!!.input)
        assertNull(Workbench.keepSpent(file, stopped.spent))
    }
}
