package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验收报告：只认 JSON，三类动作能映射到面板按钮，元数据不进提示词。合成数据。 */
class AuditTest {
    private val stat = kotlinx.serialization.json.buildJsonObject {
        put("体力", kotlinx.serialization.json.JsonPrimitive(2))
        put("\$meta", kotlinx.serialization.json.buildJsonObject { put("strictSet", kotlinx.serialization.json.JsonPrimitive(true)) })
    }

    private fun text(prompt: dev.gorp.app.data.llm.Prompt) = (listOf(prompt.system) + prompt.messages.map { it.text }).joinToString("\n")

    @Test
    fun reportCarriesScoreIssuesAndFixableActions() {
        val report = Audit.parse(
            """
            ```json
            {"score": 5, "issues": ["第 3 段说他受伤，表里体力还是满的"],
             "actions": [{"kind":"tables","target":"状态表·体力","why":"没跟着正文减"},
                         {"kind":"image","target":"第 1 张","why":"画的是白天的码头，正文写夜里"},
                         {"kind":"notes","target":"","why":"认不出的类型"}]}
            ```
            """.trimIndent(),
        )
        assertEquals(5, report.score)
        assertEquals(1, report.issues.size)
        assertEquals(listOf(Audit.Fix.Tables, Audit.Fix.Image, null), report.actions.map { it.fix })
        assertEquals("重填本楼记录表", Audit.label(Audit.Fix.Tables, last = true))
        assertEquals("重算本楼状态", Audit.label(Audit.Fix.Variables, last = true))
        // 重填表和重算只支持最后一楼；插图哪楼都能重画。
        assertEquals("只能对最后一楼重做", Audit.label(Audit.Fix.Tables, last = false))
        assertEquals("重画本楼插图", Audit.label(Audit.Fix.Image, last = false))
    }

    @Test
    fun cleanRoundHasNoActions() {
        val report = Audit.parse("""{"score": 10, "issues": [], "actions": []}""")
        assertEquals(10, report.score)
        assertTrue(report.actions.isEmpty())
    }

    @Test
    fun missingScoreIsRejected() {
        val error = runCatching { Audit.parse("""{"issues": ["没打分"]}""") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun promptShowsTheFourThingsAndStripsMeta() {
        val prompt = text(
            Audit.prompt(
                "他推开门。", stat, "## 状态表（state）\n体力｜2",
                listOf("锚在「他推开门」：雨夜的码头，一盏灯"),
            ),
        )
        listOf("【正文】", "【变量】", "【记录表】", "【插图】", "体力").forEach { assertTrue(it, prompt.contains(it)) }
        assertFalse("元数据不给模型", prompt.contains("strictSet"))
        // 没有变量、没有表、没有图时也照样能跑，不给模型留空白段。
        val bare = text(Audit.prompt("他推开门。", null, "", emptyList()))
        assertFalse(bare.contains("【变量】"))
        assertTrue(bare.contains("没有记录表"))
        assertTrue(bare.contains("没有图"))
        assertNull(Audit.of(""))
    }
}
