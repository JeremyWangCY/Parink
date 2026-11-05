package dev.gorp.app.chat

import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.Sheets
import dev.gorp.app.data.memory.TableData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 记录表的蓝灯 / 绿灯条目和构思的记忆召回。全部是合成数据（内置默认表格只检查结构）。 */
class TableLightsTest {
    private fun sheet(key: String, name: String, ddl: String, export: String) =
        """"$key":{"name":"$name","sourceData":{"note":"","ddl":${json(ddl)}},"exportConfig":$export}"""

    private fun json(text: String) = kotlinx.serialization.json.JsonPrimitive(text).toString()

    private val template = "{" + listOf(
        sheet(
            "sheet_a", "状态表",
            "CREATE TABLE status ( -- 状态表\n  row_id INTEGER PRIMARY KEY, -- 行号\n  place TEXT -- 地点\n);",
            """{"enabled":true,"splitByRow":false}""",
        ),
        sheet(
            "sheet_b", "角色表",
            "CREATE TABLE people ( -- 角色表\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT NOT NULL UNIQUE, -- 姓名\n  alias TEXT, -- 别名\n  intro TEXT, -- 介绍\n  secret TEXT -- 秘密\n);",
            """{"enabled":true,"splitByRow":true,"keywords":"姓名","gorpKeywordColumns":["姓名","别名"],"extraIndexEnabled":true,"extraIndexColumns":["姓名","介绍"],"extraIndexInjectionTemplate":"<登场>$1</登场>"}""",
        ),
        sheet(
            "sheet_c", "纪要表",
            "CREATE TABLE chronicle ( -- 纪要表\n  row_id INTEGER PRIMARY KEY, -- 行号\n  code TEXT NOT NULL UNIQUE, -- 编码索引\n  brief TEXT, -- 概览\n  body TEXT -- 纪要\n);",
            """{"enabled":true,"splitByRow":true,"keywords":"编码索引","extraIndexEnabled":true,"extraIndexColumns":["编码索引","概览"],"injectionTemplate":"<记忆回溯>$1</记忆回溯>"}""",
        ),
        sheet(
            "sheet_d", "任务表",
            "CREATE TABLE quests ( -- 任务表\n  row_id INTEGER PRIMARY KEY, -- 行号\n  title TEXT NOT NULL, -- 任务名称\n  state TEXT -- 状态标签\n);",
            """{"enabled":true,"splitByRow":true,"keywords":"任务名称","extraIndexEnabled":true,"extraIndexColumns":["任务名称","状态标签"],"gorpActiveFilter":{"column":"状态标签","constant":["进行中"]}}""",
        ),
        sheet(
            "sheet_e", "旧表",
            "CREATE TABLE legacy ( -- 旧表\n  row_id INTEGER PRIMARY KEY, -- 行号\n  note TEXT -- 备注\n);",
            """{"enabled":false,"splitByRow":false}""",
        ),
        sheet(
            "sheet_f", "检定建议表",
            "CREATE TABLE picks ( -- 检定建议表\n  row_id INTEGER PRIMARY KEY, -- 行号\n  text TEXT -- 文本\n);",
            """{"enabled":false,"splitByRow":false,"injectIntoWorldbook":false}""",
        ),
    ).joinToString(",") + "}"

    private val sheets: List<Sheet> = Sheets.importTemplate(template)

    private val data: TableData = mapOf(
        "status" to listOf(mapOf("row_id" to "1", "place" to "码头")),
        "people" to listOf(
            mapOf("row_id" to "1", "name" to "白鸦", "alias" to "鸦、小白鸦", "intro" to "情报商", "secret" to "欠债"),
            mapOf("row_id" to "2", "name" to "柳青", "alias" to "", "intro" to "船长", "secret" to "失忆"),
        ),
        "chronicle" to listOf(
            mapOf("row_id" to "1", "code" to "AM0001", "brief" to "抵港", "body" to "一行人在雨夜抵港"),
            mapOf("row_id" to "2", "code" to "AM0002", "brief" to "交易", "body" to "与白鸦交易海图"),
        ),
        "quests" to listOf(
            mapOf("row_id" to "1", "title" to "寻找海图", "state" to "进行中"),
            mapOf("row_id" to "2", "title" to "护送商队", "state" to "已完成"),
        ),
        "legacy" to listOf(mapOf("row_id" to "1", "note" to "旧数据")),
        "picks" to listOf(mapOf("row_id" to "1", "text" to "攀爬")),
    )

    private val entries = TableLights.entries(sheets, data)
    private fun byId(id: String) = entries.single { it.id == id }

    @Test fun buildsBlueAndGreenEntriesFromExportConfig() {
        assertEquals(
            listOf(
                "表格/状态表",
                "表格/角色表/索引", "表格/角色表/1", "表格/角色表/2",
                "表格/纪要表/索引", "表格/纪要表/1", "表格/纪要表/2",
                "表格/任务表/索引", "表格/任务表/1", "表格/任务表/2",
                "表格/旧表",
            ),
            entries.map { it.id },
        )
        // 不拆行：整表一条蓝灯；enabled=false 的旧表也按蓝灯；检定建议表不进。
        assertEquals(TableLights.Light.BLUE, byId("表格/状态表").light)
        assertEquals(TableLights.Light.BLUE, byId("表格/旧表").light)
        assertTrue(entries.none { it.sheet == "检定建议表" })
        // 拆行：索引蓝灯套模板，只有索引列；每行绿灯，关键词是姓名和拆开的别名。
        val index = byId("表格/角色表/索引")
        assertEquals("角色表-索引", index.title)
        assertTrue(index.text.startsWith("<登场>") && index.text.contains("白鸦 | 情报商") && !index.text.contains("欠债"))
        val crow = byId("表格/角色表/1")
        assertEquals(TableLights.Light.GREEN, crow.light)
        assertEquals("白鸦", crow.title)
        assertEquals(listOf("白鸦", "鸦", "小白鸦"), crow.keys)
        assertTrue(crow.text.contains("欠债"))
        assertEquals("<记忆回溯>", byId("表格/纪要表/1").text.take(6))
        // 进行中的任务整行蓝灯，结束的只进索引和绿灯。
        assertEquals(TableLights.Light.BLUE, byId("表格/任务表/1").light)
        assertEquals(TableLights.Light.GREEN, byId("表格/任务表/2").light)
    }

    @Test fun greenRowsFollowScanAndRenderOncePerSheet() {
        val quiet = TableLights.render(TableLights.active(entries, "风平浪静。"))!!
        assertTrue(quiet.contains("码头") && quiet.contains("旧数据") && quiet.contains("寻找海图 | 进行中"))
        assertTrue(!quiet.contains("欠债") && !quiet.contains("一行人在雨夜抵港"))
        val hit = TableLights.render(TableLights.active(entries, "小白鸦和柳青都在 AM0002 那次见过"))!!
        assertTrue(hit.contains("欠债") && hit.contains("失忆") && hit.contains("与白鸦交易海图"))
        // 同表的几行合成一张：表头只出现一次。
        assertEquals(1, Regex("姓名 \\| 别名").findAll(hit.substringAfter("## 角色表（本轮相关）")).count())
    }

    @Test fun parsesRecallWithEitherPunctuation() {
        val picks = Recall.parse("AM0001（初到港口，同一个码头）, AM0002(交易，和白鸦有关)；鸦，柳青（船长）、 无")
        assertEquals(listOf("AM0001", "AM0002", "鸦", "柳青"), picks.map { it.key })
        assertEquals("初到港口，同一个码头", picks[0].why)
        assertEquals("交易，和白鸦有关", picks[1].why)
        assertEquals("", picks[2].why)
        assertEquals(picks, Recall.parse("AM0001（初到港口，同一个码头）;AM0002(交易，和白鸦有关)\n鸦，柳青（船长）"))
    }

    @Test fun resolvesAliasesAndDropsUnknown() {
        val result = Recall.of("<plan>x</plan>\n<recall>AM0001（抵港）, AM9999（没有）; 鸦（老熟人）, 小白鸦, 不存在的人</recall>", entries)
        assertEquals(listOf("表格/纪要表/1", "表格/角色表/1"), result.items.map { it.entry.id })
        assertEquals(listOf("AM9999", "不存在的人"), result.unknown)
        assertEquals("老熟人", result.items[1].why)
    }

    @Test fun recalledRowsAreInjectedOnceAndEmptyRecallAddsNothing() {
        val result = Recall.of("<recall>AM0001（抵港）; 白鸦（要讨债）, 寻找海图</recall>", entries)
        // 进行中的任务本来就常驻，召回不重复给。
        assertEquals(setOf("表格/纪要表/1", "表格/角色表/1"), result.ids)
        val note = Recall.note(result)!!
        assertTrue(note.contains("既定事实") && note.contains("一行人在雨夜抵港") && note.contains("欠债"))
        // 关键词也命中了白鸦：记录表那段跳过召回的行，整个提示里只出现一次。
        val memory = Stages.memory(emptyList(), entries, "白鸦来了", result.ids)!!
        assertTrue(!memory.contains("欠债"))
        assertEquals(1, Regex("欠债").findAll(memory + note).count())

        val empty = Recall.of("<plan>只有构思</plan><recall></recall>", entries)
        assertTrue(empty.items.isEmpty() && empty.unknown.isEmpty())
        assertNull(Recall.note(empty))
        assertNull(Recall.note(Recall.of("没有召回块", entries)))
        assertEquals(Stages.memory(emptyList(), entries, "风平浪静"), Stages.memory(emptyList(), entries, "风平浪静", empty.ids))
    }

    @Test fun plannedStripsRecallFromPlanText() {
        val planned = Stages.planned("<plan>相关前情：白鸦\n本轮走向：讨债</plan>\n<recall>AM0001（抵港）</recall>")!!
        assertEquals("相关前情：白鸦\n本轮走向：讨债", planned.text)
        assertEquals("AM0001（抵港）", planned.recall)
        val inside = Stages.planned("<plan>走向<recall>鸦</recall></plan>")!!
        assertEquals("走向", inside.text)
        assertEquals("鸦", inside.recall)
    }

    @Test fun readEntriesFindsRowsByCodeOrAliasAndSkipsWhatIsInPrompt() {
        val tools = StoryTools(null, Macros("乙", "甲"), emptyList(), null, sheets, data, null)
        val read = kotlinx.coroutines.runBlocking { tools.all.first { it.spec.name == "read_entries" }.run(kotlinx.serialization.json.buildJsonObject { put("ids", kotlinx.serialization.json.JsonPrimitive("AM0002, 鸦")) }) }
        assertTrue(read.contains("与白鸦交易海图") && read.contains("欠债"))
        tools.tablesInPrompt = setOf("表格/角色表/1")
        val again = kotlinx.coroutines.runBlocking { tools.all.first { it.spec.name == "read_entries" }.run(kotlinx.serialization.json.buildJsonObject { put("ids", kotlinx.serialization.json.JsonPrimitive("白鸦")) }) }
        assertTrue(again.contains("已经在本轮提示词里"))
        assertTrue(tools.catalog()!!.contains("表格/角色表（按行") && !tools.catalog()!!.contains("检定建议表"))
    }

    /** 内置的默认表格：能解析，灯的分配和约定一致。 */
    @Test fun builtinDefaultSheetsHaveTheAgreedLights() {
        val file = listOf(File("src/main/assets/sheets/default.json"), File("app/src/main/assets/sheets/default.json")).first { it.exists() }
        val builtin = Sheets.importTemplate(file.readText())
        val exports = builtin.associate { it.name to TableLights.export(it) }
        assertNull(exports.entries.single { it.key.contains("检定") }.value)
        val split = exports.filterValues { it?.split == true }.mapValues { it.value!! }
        assertEquals(listOf("姓名", "别名"), split.entries.single { it.key.contains("角色") }.value.keywords)
        assertTrue(split.entries.single { it.key.contains("纪要") }.value.template.contains("$1"))
        assertEquals("状态标签", split.entries.single { it.key.contains("任务") }.value.activeColumn)
        assertEquals(3, exports.count { it.value?.split == false })
    }
}
