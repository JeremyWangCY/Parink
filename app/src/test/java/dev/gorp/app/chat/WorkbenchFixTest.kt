package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Schema
import dev.gorp.app.data.memory.Sheet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 回修按项校验：缺 row_id 程序补；坏一项只丢那一项；出错和重试有记录。合成数据。 */
class WorkbenchFixTest {
    private fun ddl(name: String, rowId: Boolean) = "CREATE TABLE $name ( -- 合成表\n" +
        (if (rowId) "  row_id INTEGER PRIMARY KEY, -- 行号\n" else "") +
        "  title TEXT NOT NULL, -- 标题\n  note TEXT -- 备注\n);"

    private fun sheetJson(name: String, table: String, rowId: Boolean) =
        """{"name":"$name","ddl":${Json.encodeToString(kotlinx.serialization.serializer<String>(), ddl(table, rowId))},"note":"一行一条"}"""

    @Test
    fun missingRowIdIsAddedByTheProgram() {
        val fixed = Schema.withRowId(ddl("archive", rowId = false))
        val schema = Schema.parse(fixed)
        assertEquals(listOf("row_id", "title", "note"), schema.columns.map { it.name })
        assertEquals("标题", schema.columns[1].label)
        // 已经有的不动，单行表的 CHECK 照样认。
        assertEquals(ddl("archive", rowId = true), Schema.withRowId(ddl("archive", rowId = true)))
        val single = "CREATE TABLE state (\n  row_id INTEGER PRIMARY KEY CHECK(row_id = 1),\n  hp INTEGER -- 体力\n);"
        assertEquals(1, Schema.parse(Schema.withRowId(single)).maxRows)
        // 建表这一步的解析也一样不报错。
        val sheet = Workbench.sheet(Workbench.parseJson(sheetJson("档案", "archive", rowId = false)), "档案")
        assertEquals("row_id", sheet.schema.columns.first().name)
    }

    @Test
    fun oneBadItemDoesNotDropTheRest() {
        val regex = Json.parseToJsonElement("""[{"scriptName":"状态","findRegex":"/<s>/g","replaceString":"x"},{"scriptName":"折叠","findRegex":"/<u>/g","replaceString":""}]""") as JsonArray
        val run = Workbench.Run("m", guidance = Workbench.Guidance("p", "w", "u", "s"), regex = regex)
        val reply = Workbench.parseJson(
            """{"guidance":{"plan":"读好感里程碑表","bogus":"x"},
            "sheets":[${sheetJson("里程碑", "milestone", rowId = false)},{"name":"坏表","ddl":"不是建表语句"}],
            "regex":[{"index":1,"action":"drop"},{"index":0,"action":"edit","findRegex":"/(/g"}],
            "note":"补读取方"}""",
        )
        val patch = Workbench.fix(reply, run, emptyList(), null)
        // 能用的都采纳了：阶段要求、缺 row_id 的那张表、删正则那一条。
        assertEquals("读好感里程碑表", patch.run.guidance!!.plan)
        assertEquals(listOf("里程碑"), patch.run.sheets!!.map { it.name })
        assertEquals(listOf("状态"), patch.run.regex!!.map { (it as kotlinx.serialization.json.JsonObject)["scriptName"].let { name -> (name as JsonPrimitive).content } })
        // 坏的三项各自记下：哪一部分、哪一项、错误原文。
        assertEquals(setOf("阶段要求" to "bogus", "记录表" to "坏表", "正则" to "#0"), patch.rejected.map { it.part to it.name.substringBefore('「') }.toSet())
        assertTrue(patch.rejected.first { it.part == "记录表" }.error.contains("建表语句"))
        // 交回去的话只点名这几项。
        val feedback = Workbench.retryFeedback(patch.rejected)
        assertTrue(feedback.contains("坏表") && feedback.contains("其他改动已经采纳"))
        // 重试时接着前一次的正则决定累加，序号仍按回修前的正则算。
        val retry = Workbench.fix(
            Workbench.parseJson("""{"regex":[{"index":0,"action":"edit","findRegex":"/<t>/g"}]}"""),
            patch.run, emptyList(), null, regex, patch.regexDecisions,
        )
        assertTrue(retry.rejected.isEmpty())
        val names = retry.run.regex!!.map { it.toString() }
        assertEquals(1, names.size)
        assertTrue(names.single().contains("/<t>/g"))
        assertEquals("前一次的改动还在", listOf("里程碑"), retry.run.sheets!!.map { it.name })
    }

    @Test
    fun reworkCannotAddTablesOrRewriteCoreSheets() {
        // 真实流程里回修在「记录表与阶段要求」之后，run.sheets 一定非空：
        // 这时新表一律退回、核心表整张冻结，只有非核心表可以按 name 替换。
        val core = Sheet("纪要表", "CREATE TABLE chronicle (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  summary TEXT NOT NULL -- 概览\n);", periodic = true)
        val plain = Sheet("任务表", "CREATE TABLE quests (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  title TEXT NOT NULL -- 任务名称\n);")
        val run = Workbench.Run("m", sheets = listOf(core, plain))
        val patch = Workbench.fix(
            Workbench.parseJson(
                """{"sheets":[${sheetJson("场景天候", "weather", rowId = true)},
                ${sheetJson("纪要表", "chronicle2", rowId = true)},
                ${sheetJson("任务表", "quests2", rowId = true)}],"note":"回修"}""",
            ),
            run, emptyList(), null,
        )
        assertEquals(listOf("纪要表", "任务表"), patch.run.sheets!!.map { it.name })
        assertEquals(core.ddl, patch.run.sheets!!.first().ddl)
        assertEquals("quests2", patch.run.sheets!!.last().schema.table)
        assertTrue(patch.rejected.any { it.name == "场景天候" && "不能新增表" in it.error })
        assertTrue(patch.rejected.any { it.name == "纪要表" && "核心表只能 keep" in it.error })
    }

    @Test
    fun issuesCountErrorsAndRetries() {
        val issues = Workbench.Issues().retry("缺 name").retry("缺 name").error("几次都没过")
        assertEquals(1, issues.errors)
        assertEquals(2, issues.retries)
        assertEquals(listOf("缺 name", "缺 name", "几次都没过"), issues.messages)
        // 旧进度文件没有这些字段也能读。
        val old = Json { ignoreUnknownKeys = true }.decodeFromString(Workbench.Run.serializer(), """{"model":"m","fixes":[{"before":3,"after":3,"changes":"x","kept":false}]}""")
        assertTrue(old.issues.isEmpty() && old.before == null && old.fixes.single().tries.isEmpty())
    }

    @Test
    fun beforeKeepsOnlyWhatWasTouched() {
        val card = CharacterCard.from(
            Json.parseToJsonElement(
                """{"spec":"chara_card_v2","data":{"name":"合成","first_mes":"<旧>开场</旧>","character_book":{"entries":[
                {"id":1,"comment":"甲","keys":["甲"],"content":"甲的设定"},{"id":2,"comment":"乙","keys":["乙"],"content":"乙的设定"}]}}}""",
            ).jsonObject,
        )
        val edits = BookEdits.parse(Workbench.parseJson("""[{"index":1,"action":"edit","content":"乙的新设定"},{"action":"add","comment":"丙","content":"丙","keys":["丙"]}]"""), card.book!!.entries)
        val id = card.openings.first().id
        val run = Workbench.Run("m", book = edits, openings = mapOf(id to "<content>开场</content>"))
        val before = Workbench.before(card, run, emptyList())
        assertEquals("只存被改的原条目，新增的没有改前", setOf(1), before.book.keys)
        assertTrue(before.book.getValue(1).toString().contains("乙的设定"))
        assertEquals(mapOf(id to "<旧>开场</旧>"), before.openings)
        assertTrue(before.regex == null && before.sheets == null)
    }
}
