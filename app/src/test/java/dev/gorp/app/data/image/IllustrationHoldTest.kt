package dev.gorp.app.data.image

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 插图先占位、再逐张填图；没画成标失败可重试；上次中断的占位按失败算。合成数据。 */
class IllustrationHoldTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun rec(slot: Int, anchor: String) = Record(
        id = "", prompt = "合成场景$slot", negative = "", model = "m", floor = 1, slot = slot,
        createdAt = 1000L + slot, anchor = anchor, messageId = 5L, slotId = "slot$slot", selected = true,
    )

    @Test fun placeholdersAreReplacedOneByOne() {
        val store = Illustrations(tmp.newFolder("img"))
        val before = store.revision.value
        val held = listOf(store.hold("c", rec(0, "第一段")), store.hold("c", rec(1, "第二段")))
        assertTrue("占位会让聊天页重读", store.revision.value > before)
        assertEquals(listOf(Record.PENDING, Record.PENDING), store.list("c").map { it.status })
        assertTrue("占位没有 PNG", held.none { store.image("c", it.id).exists() })
        // 选中版本里就有占位：正文按锚点先显示「画图中」。
        assertEquals(2, store.selectedByMessage("c", listOf(5L))[5L]!!.size)

        store.fill("c", held[0].id, byteArrayOf(1, 2))
        val first = store.list("c").associateBy { it.id }
        assertTrue(first[held[0].id]!!.done)
        assertEquals("第二张还在画", Record.PENDING, first[held[1].id]!!.status)
        assertArrayEquals(byteArrayOf(1, 2), store.image("c", held[0].id).readBytes())
        assertEquals("锚点不变", "第一段", first[held[0].id]!!.anchor)

        store.fill("c", held[1].id, byteArrayOf(3))
        assertTrue(store.list("c").all { it.done })
    }

    @Test fun failureKeepsErrorAndCanRetry() {
        val store = Illustrations(tmp.newFolder("img"))
        val held = store.hold("c", rec(0, "段落"))
        store.fail("c", held.id, "额度不够")
        val failed = store.list("c").single()
        assertEquals(Record.FAILED, failed.status)
        assertEquals("额度不够", failed.error)
        assertFalse(failed.done)

        val again = store.retry("c", held.id)!!
        assertEquals(Record.PENDING, again.status)
        assertEquals("", again.error)
        assertEquals("提示词不变", "合成场景0", again.prompt)
        assertNull("不是失败的不能重试", store.retry("c", held.id))
        store.fill("c", held.id, byteArrayOf(7))
        assertTrue(store.list("c").single().done)
    }

    @Test fun failureDetailSurvivesRestartAndRetryClearsIt() {
        val dir = tmp.newFolder("img")
        val store = Illustrations(dir)
        val held = store.hold("c", rec(0, "段落"))
        store.fail("c", held.id, "等了 180 秒没有回应", "失败环节：等响应超时 | 试过的地址 1. https://m.test/ai/generate-image → 超时")
        // 进程重启后红框和详情都还在，能重试。
        val reopened = Illustrations(dir).list("c").single()
        assertEquals(Record.FAILED, reopened.status)
        assertTrue(reopened.detail.contains("失败环节：等响应超时"))
        val again = Illustrations(dir).retry("c", held.id)!!
        assertEquals("", again.detail)
        assertEquals("", again.error)
    }

    @Test fun interruptedPlaceholderCountsAsFailed() {
        val dir = tmp.newFolder("img")
        Illustrations(dir).hold("c", rec(0, "段落"))
        // 换一个实例 = 进程重启：索引里还是占位，但没人在画。
        val reopened = Illustrations(dir).list("c").single()
        assertEquals(Record.FAILED, reopened.status)
        assertTrue(reopened.error.isNotBlank())
    }

    @Test fun fillAfterDeleteDropsTheImage() {
        val store = Illustrations(tmp.newFolder("img"))
        val held = store.hold("c", rec(0, "段落"))
        store.delete("c", held.id)
        assertNull(store.fill("c", held.id, byteArrayOf(1)))
        assertTrue(store.list("c").isEmpty())
    }
}
