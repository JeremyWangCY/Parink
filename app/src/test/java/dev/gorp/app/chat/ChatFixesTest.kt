package dev.gorp.app.chat

import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.Sheets
import dev.gorp.app.data.memory.TableData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** 第 1 组实测对话侧的问题：候选行动以表为准、表格行的标题取自己的名字、构思原文落盘和召回日志。合成数据。 */
class ChatFixesTest {
    @Test fun tableOptionsReplaceBodyOptions() {
        val body = listOf("推门", "敲窗", "离开", "等待")
        val table = listOf("问社长", "看杯子", "分糖", "翻笔记", "去三楼", "回家")
        assertEquals(table, DiceTables.pick(body, table, 8))
        // 表里这一轮没有（没填表、填表失败）才用正文的。
        assertEquals(body, DiceTables.pick(body, emptyList(), 8))
        assertEquals(body, DiceTables.pick(body, listOf(" "), 8))
    }

    private fun sheet(key: String, name: String, ddl: String, export: String) =
        """"$key":{"name":"$name","sourceData":{"note":"","ddl":${json(ddl)}},"exportConfig":$export}"""

    private fun json(text: String) = kotlinx.serialization.json.JsonPrimitive(text).toString()

    private val places = sheet(
        "sheet_a", "地点表",
        "CREATE TABLE places ( -- 地点表\n  row_id INTEGER PRIMARY KEY, -- 行号\n  location_name TEXT NOT NULL, -- 地点名称\n  intro TEXT -- 简介\n);",
        """{"enabled":true,"splitByRow":true}""",
    )

    private fun elements(export: String) = sheet(
        "sheet_b", "场景物件表",
        "CREATE TABLE scene_props ( -- 场景物件表\n  row_id INTEGER PRIMARY KEY, -- 行号\n  location_name TEXT, -- 所在地点\n  prop_name TEXT, -- 物件名称\n  state TEXT -- 状态\n);",
        export,
    )

    private val data: TableData = mapOf(
        "places" to listOf(mapOf("row_id" to "1", "location_name" to "旧社团室", "intro" to "二楼尽头")),
        "scene_props" to listOf(
            mapOf("row_id" to "1", "location_name" to "旧社团室", "prop_name" to "陶瓷茶壶", "state" to "缺口"),
            mapOf("row_id" to "2", "location_name" to "旧社团室", "prop_name" to "折叠椅", "state" to "吱呀"),
        ),
    )

    private fun template(vararg parts: String): List<Sheet> = Sheets.importTemplate("{" + parts.joinToString(",") + "}")

    private fun rows(sheets: List<Sheet>) = TableLights.entries(sheets, data).filter { it.sheet == "场景物件表" && it.row != null }

    @Test fun rowTitleIsTheRowsOwnNameNotTheColumnPointingElsewhere() {
        val split = """{"enabled":true,"splitByRow":true}"""
        val rows = rows(template(places, elements(split)))
        assertEquals(listOf("陶瓷茶壶", "折叠椅"), rows.map { it.title })
        assertEquals(listOf("陶瓷茶壶"), rows.first().keys)
        // 地点表自己的行还是地点名。
        assertEquals("旧社团室", TableLights.entries(template(places, elements(split)), data).single { it.sheet == "地点表" && it.row != null }.title)
        // 没有地点表可对照时，靠列名和表名对得上（prop_name ↔ scene_props、物件名称 ↔ 场景物件表）。
        assertEquals(listOf("陶瓷茶壶", "折叠椅"), rows(template(elements(split))).map { it.title })
    }

    @Test fun templateKeywordPointingElsewhereStaysAsExtraKeyword() {
        val rows = rows(template(places, elements("""{"enabled":true,"splitByRow":true,"keywords":"所在地点"}""")))
        assertEquals("陶瓷茶壶", rows.first().title)
        assertEquals(listOf("陶瓷茶壶", "旧社团室"), rows.first().keys)
    }

    @Test fun recallReportSaysWhichCase() {
        val none = Recall.Result(emptyList(), emptyList())
        assertNull(Recall.report(false, null, none))
        assertEquals("构思没写 <recall>", Recall.report(true, null, none))
        assertEquals("构思召回为空", Recall.report(true, "", none))
        assertEquals("构思召回 0 条：（无）；认不出：无名氏", Recall.report(true, "无名氏", Recall.Result(emptyList(), listOf("无名氏"))))
    }

    @Test fun planKeepsRawReplyAndPromptAsksForRecall() {
        val reply = "<plan>\n本轮走向：\n- 去旧社团室\n</plan>\n<recall>; 陶瓷茶壶（桌上那只）</recall>"
        val planned = Stages.planned(reply)!!
        assertEquals(reply, planned.raw)
        assertEquals("; 陶瓷茶壶（桌上那只）", planned.recall)
        assertFalse(planned.text.contains("<recall>"))

        val context = Stages.Context("【人物卡：合成】测试", "【最近的正文】\n他推开门。", null)
        fun text(recall: Boolean) = Stages.plan(context, null, "进去看看", null, recall = recall).let { (listOf(it.system) + it.messages.map { m -> m.text }).joinToString("\n") }
        assertTrue(text(true).contains("两块都要写"))
        assertFalse(text(false).contains("<recall>"))
    }

    @Test fun planLogKeepsPerFloorAndDropsDeletedFloors() {
        val log = PlanLog(Files.createTempDirectory("plans").toFile())
        log.put("c1", 10, PlanLog.Entry("原文一", null))
        log.put("c1", 12, PlanLog.Entry("原文二", "; 陶瓷茶壶", listOf("陶瓷茶壶"), listOf("铜铃")))
        assertEquals("构思没写", log.get("c1", 10)!!.recallLine())
        assertEquals("· 陶瓷茶壶\n认出：陶瓷茶壶\n认不出：铜铃", log.get("c1", 12)!!.recallLine())
        assertEquals("写了空的", PlanLog.Entry("x", "").recallLine())
        assertEquals("写了空的", PlanLog.Entry("x", "：;").recallLine())
        log.retain("c1", setOf(12))
        assertNull(log.get("c1", 10))
        assertEquals("原文二", log.get("c1", 12)!!.raw)
    }
}
