package dev.gorp.app.data.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * G11：纪要按条编辑 / 删除，按 from..to（楼层 id 区间）定位，不影响其它条。
 * 全部用合成文本，不依赖用户真实卡 / 模板 / 预设。
 */
class SummaryEditTest {
    @get:Rule val folder = TemporaryFolder()

    private fun store() = MemoryStore(folder.root)

    @Test fun putSummaryReplacesThatEntryAndRemoveSummaryDropsIt() {
        val store = store()
        val alive = setOf(1L, 2L, 3L, 4L, 5L, 6L)
        store.addSummary("c", alive, MemoryStore.Summary(1, 3, "第一段纪要"))
        store.addSummary("c", alive, MemoryStore.Summary(4, 6, "第二段纪要"))

        // 按 from 定位改文字：区间和其它条都不动。
        store.putSummary("c", alive, 4, 6, "第二段·改过")
        val afterEdit = store.load("c", alive).summaries
        assertEquals(listOf("第一段纪要", "第二段·改过"), afterEdit.map { it.text })
        assertEquals(4L, afterEdit.last().from)
        assertEquals(6L, afterEdit.last().to)

        // 删掉第一条，只剩第二条。
        store.removeSummary("c", alive, 1L)
        val afterRemove = store.load("c", alive).summaries
        assertEquals(1, afterRemove.size)
        assertEquals(4L, afterRemove.single().from)
        assertEquals("第二段·改过", afterRemove.single().text)
    }

    @Test fun putSummaryInsertsWhenFromIsAbsent() {
        val store = store()
        val alive = setOf(1L, 2L, 3L)
        // 面板里手工补一条：原本没有这条时按 from 排好序插进去，不报错。
        store.putSummary("c", alive, 1, 3, "手工补的一条")
        val list = store.load("c", alive).summaries
        assertEquals(1, list.size)
        assertEquals("手工补的一条", list.single().text)
        assertTrue(list.single().from == 1L && list.single().to == 3L)
    }

    @Test fun editKeepsOtherStateIntact() {
        val store = store()
        val alive = setOf(1L, 2L, 3L)
        store.addSummary("c", alive, MemoryStore.Summary(1, 3, "旧纪要"))
        val data: TableData = mapOf("t" to listOf(mapOf("row_id" to "1", "v" to "值")))
        store.putTables("c", alive, MemoryStore.Tables(3, data))
        store.putOptions("c", alive, MemoryStore.Options(3, listOf("去做某事")))

        // 只改纪要，不该顺手抹掉表格快照和候选选项。
        store.putSummary("c", alive, 1, 3, "新纪要")
        val memory = store.load("c", alive)
        assertEquals("新纪要", memory.summaries.single().text)
        assertEquals(data, memory.latestTables)
        assertEquals(listOf("去做某事"), memory.options?.items)
    }
}
