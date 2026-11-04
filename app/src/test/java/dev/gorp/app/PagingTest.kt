package dev.gorp.app

import dev.gorp.app.data.db.MessageEntity
import dev.gorp.app.ui.chat.ChatPaging
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 列表分页窗口的纯逻辑：接页、剔除回退掉的楼、还有没有更早的。 */
class PagingTest {
    private fun floor(seq: Int, role: String = if (seq % 2 == 0) "assistant" else "user") =
        MessageEntity(id = seq + 1L, chatId = "c", seq = seq, role = role, content = "第 $seq 楼", createdAt = seq.toLong())

    private fun range(from: Int, to: Int) = (from..to).map(::floor)

    @Test fun tailAloneWhenNoOlderPages() {
        val tail = range(60, 99)
        assertEquals(tail, ChatPaging.merge(emptyList(), tail))
    }

    @Test fun olderPagesGoInFrontOfTail() {
        val older = range(20, 59)
        val tail = range(60, 99)
        val merged = ChatPaging.merge(older, tail)
        assertEquals(80, merged.size)
        assertEquals(listOf(20, 21, 59, 60, 99), listOf(merged[0].seq, merged[1].seq, merged[39].seq, merged[40].seq, merged[79].seq))
    }

    @Test fun rewoundFloorsAreDropped() {
        // 翻出 20-59 之后又回退到第 50 楼：60 以后的楼已经删了，旧的尾巴更新成 50-79。
        val older = range(20, 59)
        val tail = range(50, 79)
        val merged = ChatPaging.merge(older, tail)
        assertEquals(20, merged.first().seq)
        assertEquals(79, merged.last().seq)
        // 50-59 在旧页里也有，但已经属于新尾巴：只留尾巴那份，不能出现重复楼号。
        assertEquals(merged.map { it.seq }.distinct().size, merged.size)
        assertEquals(60, merged.size)
    }

    @Test fun tailWinsWhenOlderPagesAreAllGone() {
        val merged = ChatPaging.merge(range(0, 10), range(500, 520))
        assertEquals(range(500, 520), merged)
    }

    @Test fun firstLoadBeforeTailArrives() {
        val older = range(0, 30)
        assertEquals(older, ChatPaging.merge(older, emptyList()))
    }

    @Test fun hasOlderOnlyWhenWindowDoesNotStartAtZero() {
        assertTrue(ChatPaging.hasOlder(range(60, 99)))
        assertFalse(ChatPaging.hasOlder(range(0, 39)))
        assertFalse(ChatPaging.hasOlder(emptyList()))
    }
}
