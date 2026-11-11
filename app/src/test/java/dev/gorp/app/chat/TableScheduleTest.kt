package dev.gorp.app.chat

import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.Sheets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 每表频率、未记录楼数、清空、手动填表范围：全部合成数据。 */
class TableScheduleTest {
    @get:Rule val folder = TemporaryFolder()

    private fun sheet(name: String, periodic: Boolean = false, frequency: Int = 0) =
        Sheet(name, "CREATE TABLE ${tableOf(name)} (row_id INTEGER PRIMARY KEY, v TEXT);", periodic = periodic, frequency = frequency)

    private fun tableOf(name: String) = when (name) { "状态" -> "t_status"; "纪要" -> "t_chron"; else -> "t_other" }

    private val status = sheet("状态")
    private val chronicle = sheet("纪要", periodic = true)
    private fun row(v: String) = mapOf("row_id" to "1", "v" to v)

    @Test fun defaultFrequencyIsOneAndChronicleIsFive() {
        assertEquals(1, TableSchedule.frequency(status, emptyMap(), 1))
        assertEquals(5, TableSchedule.frequency(chronicle, emptyMap(), 1))
        // 模板自带的频率优先于默认；逐表覆盖优先于模板。
        assertEquals(3, TableSchedule.frequency(sheet("模板", periodic = true, frequency = 3), emptyMap(), 1))
        assertEquals(8, TableSchedule.frequency(chronicle, mapOf("纪要" to 8), 1))
    }

    @Test fun fillEveryIsAFloorForAllTables() {
        assertEquals(4, TableSchedule.frequency(status, emptyMap(), 4))
        assertEquals(5, TableSchedule.frequency(chronicle, emptyMap(), 4))
        assertEquals(6, TableSchedule.frequency(chronicle, mapOf("纪要" to 2), 6))
    }

    @Test fun dueFollowsBehindFloors() {
        val last = mapOf("状态" to 9, "纪要" to 6)
        fun due(floor: Int) = TableSchedule.due(listOf(status, chronicle), emptyMap(), 1, floor) { last.getValue(it.name) }.map { it.name }
        assertEquals(listOf("状态"), due(10))      // 纪要落后 4 层，还没到 5
        assertEquals(listOf("状态", "纪要"), due(11)) // 落后 5 层，到期
    }

    @Test fun neverFilledChronicleWaitsForFirstFiveFloors() {
        fun due(floor: Int) = TableSchedule.due(listOf(chronicle), emptyMap(), 1, floor) { 0 }.map { it.name }
        assertTrue(due(4).isEmpty())
        assertEquals(listOf("纪要"), due(5))
        assertEquals(listOf("纪要"), due(6)) // 第 5 层那次没填成：补上，不用等到第 10 层
    }

    @Test fun lastFilledReadsMarkersEvenWhenTableDidNotChange() {
        val alive = (1L..10L).toList()
        val tables = listOf(
            MemoryStore.Tables(4, mapOf("t_chron" to listOf(row("a"))), listOf("纪要", "状态")),
            MemoryStore.Tables(8, mapOf("t_chron" to listOf(row("a"))), listOf("状态")), // 这次只填了状态，纪要没动
        )
        assertEquals(4, TableSchedule.lastFilled(alive, tables, chronicle))
        assertEquals(8, TableSchedule.lastFilled(alive, tables, status))
        assertEquals(0, TableSchedule.lastFilled(alive, emptyList(), chronicle))
        assertEquals(6, TableSchedule.behind(10, 4))
        assertEquals(0, TableSchedule.behind(3, 5))
    }

    @Test fun lastFilledFallsBackToContentChangeForOldSnapshots() {
        val alive = (1L..10L).toList()
        val old = listOf(
            MemoryStore.Tables(2, mapOf("t_status" to listOf(row("a")))),
            MemoryStore.Tables(5, mapOf("t_status" to listOf(row("a")))), // 没变：不算填过
            MemoryStore.Tables(7, mapOf("t_status" to listOf(row("b")))),
        )
        assertEquals(7, TableSchedule.lastFilled(alive, old, status))
    }

    @Test fun clearOnlyTouchesPickedSheets() {
        val store = MemoryStore(folder.newFolder("mem"))
        val alive = setOf(1L, 2L, 3L)
        val data = mapOf("t_chron" to listOf(row("纪")), "t_status" to listOf(row("状")))
        store.putTables("c", alive, MemoryStore.Tables(3, data, listOf("纪要", "状态")))
        store.clearSheets("c", alive, setOf("t_chron"), setOf("纪要"))
        val memory = store.load("c", alive)
        assertFalse("t_chron" in memory.latestTables)
        assertEquals("状", memory.latestTables.getValue("t_status").single()["v"])
        assertEquals(listOf("状态"), memory.tables.single().filled)
        // 清空后回到「从没填过」。
        assertEquals(0, TableSchedule.lastFilled(listOf(1L, 2L, 3L), memory.tables, chronicle))
    }

    @Test fun manualFillRangeAndBatches() {
        // 10 层，最后一条回复是第 9 层（索引 9）：取最近 4 层 = 索引 6..9，每 3 层并一批。
        assertEquals(listOf(6, 7, 8, 9), TableSchedule.range(9, 4))
        assertEquals(listOf(listOf(6, 7, 8), listOf(9)), TableSchedule.chunks(TableSchedule.range(9, 4), 3))
        // 层数比历史多：从头开始；没有回复：空。
        assertEquals((0..9).toList(), TableSchedule.range(9, 100))
        assertTrue(TableSchedule.range(-1, 100).isEmpty())
        // 每 5 层合并：100 层 → 20 批。
        assertEquals(20, TableSchedule.chunks((0 until 100).toList(), 5).size)
    }

    @Test fun templateImportKeepsUpdateFrequency() {
        val json = """{"sheet_a":{"name":"纪要","orderNo":1,"sourceData":{"ddl":"CREATE TABLE t_a (row_id INTEGER PRIMARY KEY, v TEXT);"},"updateConfig":{"updateFrequency":"7"}}}"""
        val imported = Sheets.importTemplate(json).single()
        assertEquals(7, imported.frequency)
        assertTrue(imported.periodic)
    }
}
