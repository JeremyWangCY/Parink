package dev.gorp.app.chat

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TranscriptTest {
    @Test
    fun roundTripKeepsRolesTextAndVariables() {
        val vars = buildJsonObject { put("stat_data", buildJsonObject { put("hp", JsonPrimitive(10)) }) }
        val floors = listOf(
            Transcript.Floor("opening", "你好，旅人。"),
            Transcript.Floor("user", "我推门进去\n看看四周"),
            Transcript.Floor("assistant", "屋里很暗。", vars),
        )
        val parsed = Transcript.parse(Transcript.export("我", "店主", floors, 1_700_000_000_000))
        assertEquals(floors.map { it.role to it.text }, parsed.map { it.role to it.text })
        assertEquals(vars, parsed[2].variables)
        assertNull(parsed[0].variables)
    }

    @Test
    fun skipsSystemFloorsAndReadsCurrentSwipe() {
        val text = """
            {"user_name":"u","character_name":"c","chat_metadata":{}}
            {"name":"c","is_user":false,"mes":"开场"}
            {"name":"c","is_user":false,"mes":"第二段 AI"}
            {"name":"sys","is_user":false,"is_system":true,"mes":"系统提示"}
            {"name":"u","is_user":true,"mes":"嗨"}
            {"name":"c","is_user":false,"mes":"B","swipe_id":1,"swipes":["A","B"],"variables":[{"x":1},{"x":2}]}
        """.trimIndent()
        val parsed = Transcript.parse(text)
        assertEquals(listOf("opening", "assistant", "user", "assistant"), parsed.map { it.role })
        assertEquals(buildJsonObject { put("x", JsonPrimitive(2)) }, parsed.last().variables)
        assertEquals(listOf("A", "B"), parsed.last().swipes.map { it.first })
        assertEquals(1, parsed.last().swipeId)
        val again = Transcript.parse(Transcript.export("u", "c", parsed, 0)).last()
        assertEquals(parsed.last().swipes, again.swipes)
        assertEquals("B", again.text)
    }

    /** 回归保护：jsonl（ST 兼容）产物是纯文本，绝不含图片 / base64 / 插图字段。 */
    @Test fun exportHasNoImageOrBase64Data() {
        val text = Transcript.export(
            "u", "c",
            listOf(Transcript.Floor("user", "推开门"), Transcript.Floor("assistant", "屋里很暗。")),
            1_700_000_000_000,
        )
        assertFalse(text.contains("base64", ignoreCase = true))
        assertFalse(text.contains("data:image", ignoreCase = true))
        assertFalse(text.contains("<figure"))
        assertFalse(text.contains("<img"))
        assertFalse(text.contains("data:"))
        assertFalse(text.contains("slotId"))
        assertFalse(text.contains("picture", ignoreCase = true))
    }
}
