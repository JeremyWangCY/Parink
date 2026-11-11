package dev.gorp.app.ui.settings

import dev.gorp.app.data.memory.Sheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 表卡片表名下的白话说明：只有「每层 / 每 N 层」是常驻，其余只在例外时出现；不出现旧术语。 */
class SheetFactsTest {
    private fun sheet(extra: String = "", periodic: Boolean = false, keyed: Boolean = false, frequency: Int = 0) =
        Sheet("t", "CREATE TABLE t (row_id INTEGER PRIMARY KEY$extra, v TEXT);", periodic = periodic, keyed = keyed, frequency = frequency)

    @Test fun plainTableOnlySaysEveryFloor() {
        assertEquals(listOf("每层更新"), sheetFacts(sheet()))
    }

    @Test fun chronicleDefaultsToEveryFiveFloors() {
        assertEquals(listOf("每 5 层更新"), sheetFacts(sheet(periodic = true)))
        assertEquals(listOf("每 3 层更新"), sheetFacts(sheet(periodic = true, frequency = 3)))
    }

    @Test fun keyedAndRowLimitAreExceptions() {
        val facts = sheetFacts(sheet(keyed = true))
        assertEquals(2, facts.size)
        assertEquals("平时只给模型看索引，正文提到某一行时才给全文", facts[1])
        val all = sheetFacts(sheet(periodic = true, keyed = true))
        assertFalse(all.any { it.contains("触发") || it.contains("总结") || it.contains("periodic") })
    }

    @Test fun rowLimitComesFromTheSchema() {
        val limited = Sheet("t", "CREATE TABLE t (row_id INTEGER PRIMARY KEY CHECK (row_id = 1), v TEXT);")
        assertEquals(listOf("每层更新", "只有 1 行"), sheetFacts(limited))
    }
}
