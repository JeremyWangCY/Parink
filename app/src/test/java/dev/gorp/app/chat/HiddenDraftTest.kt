package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 评审开着时正文不推给界面，只报进度；关着照常边写边显示。合成数据。 */
class HiddenDraftTest {
    private val deltas = listOf("她推开门", "，", "走廊尽头亮着灯。", "\n\n脚步声越来越近")

    private fun stream(hidden: Boolean): List<Generation> {
        var text = ""
        return listOf(Generation.writing("", hidden)) + deltas.map { text += it; Generation.writing(text, hidden) }
    }

    @Test fun reviewOnSendsNoTextDeltas() {
        val states = stream(hidden = true)
        assertTrue("界面拿不到正文", states.all { it.text.isEmpty() })
        assertTrue(states.all { it.phase!!.startsWith("正文 · ") })
        assertEquals(deltas.joinToString(""), states.last().draft)
        assertEquals("正文 · 0 字", states.first().phase)
    }

    @Test fun reviewOffStreamsAsBefore() {
        val states = stream(hidden = false)
        assertEquals(deltas.runningReduce { a, b -> a + b }, states.drop(1).map { it.text })
        assertTrue(states.all { it.draft.isEmpty() && it.phase == null })
    }

    @Test fun sizeCountsNonBlankAndRoundsToThousands() {
        assertEquals("3 字", Generation.size("一 二\n三"))
        assertEquals("999 字", Generation.size("字".repeat(999)))
        assertEquals("1.2k 字", Generation.size("字".repeat(1234)))
    }
}
