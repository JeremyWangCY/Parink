package dev.gorp.app.chat

import dev.gorp.app.data.memory.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「改完重算状态」能不能做、从哪份表格算起：纯函数单测。
 * 全部用合成表数据，不依赖数据库 / 模型 / 真实卡 / 模板 / 预设。
 */
class EditRecomputeTest {
    private fun table(text: String): dev.gorp.app.data.memory.TableData =
        mapOf("t" to listOf(mapOf("row_id" to "1", "v" to text)))

    private fun memory() = MemoryStore.Memory(
        tables = listOf(
            MemoryStore.Tables(1, table("一")),
            MemoryStore.Tables(2, table("二")),
            MemoryStore.Tables(3, table("三-旧正文填的")),
        ),
        options = MemoryStore.Options(3, listOf("旧选项")),
    )

    @Test fun lastFloorIsAllowedAndBaseExcludesItsOwnOldSnapshot() {
        val plan = EditRecompute.plan(listOf(1, 2, 3), 3, memory())
        assertTrue(plan.allowed)
        assertEquals(3L, plan.at)
        // 起点是 2 楼的数据，绝不含 3 楼那份旧正文填错的表：重算不会拿它当起点累加。
        assertEquals(table("二"), plan.tableBase)
        assertNull(plan.reason)
    }

    @Test fun middleFloorIsRejectedWithHint() {
        val plan = EditRecompute.plan(listOf(1, 2, 3), 2, memory())
        assertFalse(plan.allowed)
        assertTrue(plan.reason!!.contains("最后一楼"))
        assertTrue(plan.reason!!.contains("回退"))
    }

    @Test fun deadFloorIsRejected() {
        val plan = EditRecompute.plan(listOf(1, 2, 3), 99, memory())
        assertFalse(plan.allowed)
        assertTrue(plan.reason!!.contains("不存在"))
    }

    @Test fun reasonCountsFloorsAfterTheMiddleOne() {
        // 5 楼里改第 2 楼：后面还有 3 楼会被连带影响，提示里要点出来。
        val plan = EditRecompute.plan(listOf(1, 2, 3, 4, 5), 2, memory())
        assertFalse(plan.allowed)
        assertTrue(plan.reason!!.contains("3 楼"))
    }
}
