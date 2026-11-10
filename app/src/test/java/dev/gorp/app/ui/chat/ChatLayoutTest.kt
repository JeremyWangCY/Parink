package dev.gorp.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对话页的位置规矩：头部行数、下标换算、插图回楼、插件效果路由。合成数据。 */
class ChatLayoutTest {
    private fun head(atLatest: Boolean = true, hasRound: Boolean = true, generating: Boolean = false, options: Boolean = false, input: Boolean = true, last: String? = "assistant", immersed: Boolean = false) =
        ChatLayout.head(immersed, generating, generating, options, false, input, atLatest, hasRound, last)

    @Test fun roundRowOnlyAtLatest() {
        // A3：跳到旧楼层时用量行不显示，跳楼换算也不能把它算进去。
        assertTrue(head().round)
        assertFalse(head(atLatest = false).round)
        assertFalse(head(last = "user").round)
        assertEquals(2, head().rows) // 「让 AI 接着写」+ 用量行
        assertEquals(1, head(atLatest = false).rows)
    }

    @Test fun tailFollowsQuickOptionsAndImmersion() {
        assertFalse(head(input = false, hasRound = false).tail)
        assertTrue(head(input = false, options = true, hasRound = false).tail)
        assertFalse(head(immersed = true, options = true).tail)
        val generating = head(generating = true)
        assertEquals(ChatLayout.Head(tail = false, generation = true, round = false), generating)
    }

    @Test fun indexAndPositionAreInverse() {
        val item = ChatLayout.itemIndex(head = 2, windowSize = 10, position = 3)
        assertEquals(8, item)
        assertEquals(3, ChatLayout.position(head = 2, windowSize = 10, item = item))
    }

    @Test fun imageFindsItsFloor() {
        val bySeq = mapOf(40 to 1040L)
        assertEquals(7L, ChatLayout.messageFor(7L, 40) { bySeq[it] })
        assertEquals(1040L, ChatLayout.messageFor(null, 40) { bySeq[it] })
        assertNull(ChatLayout.messageFor(null, 3) { bySeq[it] })
        assertNull(ChatLayout.messageFor(null, null) { bySeq[it] })
    }

    @Test fun globalEffectsGoOnlyToTheVisibleChat() {
        assertTrue(ChatLayout.acceptsEffect(null, "a", visible = true))
        assertFalse(ChatLayout.acceptsEffect(null, "b", visible = false))
        assertTrue(ChatLayout.acceptsEffect("a", "a", visible = false))
        assertFalse(ChatLayout.acceptsEffect("a", "b", visible = true))
    }
}
