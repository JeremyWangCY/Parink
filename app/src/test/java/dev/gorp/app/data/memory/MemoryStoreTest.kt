package dev.gorp.app.data.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 记录表按楼层 id 记账，回退/重新生成删掉楼层后，失效的表快照读出来必须自动作废。
 * 全部用合成的表数据，不依赖用户真实模板或卡。
 */
class MemoryStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private fun store() = MemoryStore(folder.root)

    /** 合成的一张表：只有一个值列 v，用文本区分各楼快照。 */
    private fun table(text: String): TableData = mapOf("t" to listOf(mapOf("row_id" to "1", "v" to text)))

    /** 依次在 1、2、3 楼填表，写盘时都传当轮存活的楼层集合。 */
    private fun seed(): MemoryStore {
        val store = store()
        store.putTables("c", setOf(1), MemoryStore.Tables(1, table("一")))
        store.putTables("c", setOf(1, 2), MemoryStore.Tables(2, table("二")))
        store.putTables("c", setOf(1, 2, 3), MemoryStore.Tables(3, table("三")))
        return store
    }

    @Test fun loadDropsTablesOfRewoundFloors() {
        val store = seed()
        // 回退删掉第 3 楼：之后所有读都只带 {1,2}。
        val memory = store.load("c", setOf(1, 2))
        assertEquals(listOf(1L, 2L), memory.tables.map { it.at })
    }

    @Test fun latestTablesFallsBackToPreviousFloor() {
        val store = seed()
        val memory = store.load("c", setOf(1, 2))
        assertEquals(table("二"), memory.latestTables)
    }

    @Test fun tablesBeforePicksTheNearestEarlierSnapshot() {
        val store = seed()
        val memory = store.load("c", setOf(1, 2))
        // 重填第 3 楼要从第 2 楼的数据算起，不含第 3 楼自己的快照。
        assertEquals(table("二"), memory.tablesBefore(3))
        assertEquals(table("一"), memory.tablesBefore(2))
        assertTrue(memory.tablesBefore(1).isEmpty())
    }

    @Test fun aNewFloorDoesNotStartFromTheDeadSnapshot() {
        val store = store()
        store.putTables("c", setOf(1), MemoryStore.Tables(1, table("一")))
        store.putTables("c", setOf(1, 2), MemoryStore.Tables(2, table("二")))
        store.putTables("c", setOf(1, 2, 3), MemoryStore.Tables(3, table("三-填错了")))
        // 回退到 2 楼后重新生成：新楼 id=4 比失效的 3 楼还大，
        // 但 load 先按 {1,2,4} 过滤掉了 at=3，base 绝不会落到那份错数据上。
        val memory = store.load("c", setOf(1, 2, 4))
        assertTrue(memory.tables.none { it.at == 3L })
        assertEquals(table("二"), memory.tablesBefore(4))
    }

    @Test fun periodicTablesAndSummariesDieWithTheirFloor() {
        val store = store()
        store.putTables("c", setOf(1, 2), MemoryStore.Tables(2, table("二")))
        // summarize 在第 3 楼同时写摘要文字和周期表（都按楼层 id 记账）。
        store.addSummary("c", setOf(1, 2, 3), MemoryStore.Summary(1, 3, "这段的纪要"))
        store.putTables("c", setOf(1, 2, 3), MemoryStore.Tables(3, table("纪要表-三")))
        val memory = store.load("c", setOf(1, 2))
        assertTrue(memory.tables.none { it.at == 3L })
        assertTrue(memory.summaries.none { it.to == 3L })
        assertEquals(table("二"), memory.latestTables)
    }

    @Test fun snapshotsSurviveRewindWithinKeepRange() {
        val store = store()
        // 连续填 50 楼：KEEP_TABLES 提到 200 后，50 份快照全部保留。
        for (at in 1L..50L) {
            store.putTables("c", (1L..at).toSet(), MemoryStore.Tables(at, table("$at")))
        }
        val recent = store.load("c", (11L..50L).toSet())
        assertEquals(40, recent.tables.size)
        assertEquals(table("50"), recent.latestTables)
        // 长线玩回退到前 10 楼：当时的快照还在，latestTables / tablesBefore 都回到第 10 楼，
        // 不再像 KEEP_TABLES=40 时那样变成空表。
        val memory = store.load("c", (1L..10L).toSet())
        assertEquals(10, memory.tables.size)
        assertEquals(table("10"), memory.latestTables)
        assertEquals(table("10"), memory.tablesBefore(11))
        // 50 楼内任意点回退都能取回对应快照。
        assertEquals(table("25"), store.load("c", (1L..25L).toSet()).latestTables)
    }

    @Test fun keepTablesStillTrimsBeyondTheLimit() {
        val store = store()
        // 超过 KEEP_TABLES(200) 后仍按上限裁，避免文件无限增长。
        for (at in 1L..205L) {
            store.putTables("c", (1L..at).toSet(), MemoryStore.Tables(at, table("$at")))
        }
        // 最早的 5 份（at=1..5）已被裁掉，回退到那里才从空表重新记。
        assertTrue(store.load("c", (1L..5L).toSet()).tables.isEmpty())
        assertEquals(table("205"), store.load("c", (6L..205L).toSet()).latestTables)
    }

    // —— 重填计划（纯函数）：从哪个 base 起、写到哪一楼、中间楼拒绝 ——

    private fun fullMemory() = MemoryStore.Memory(
        tables = listOf(
            MemoryStore.Tables(1, table("一")),
            MemoryStore.Tables(2, table("二")),
            MemoryStore.Tables(3, table("三-填错了")),
        ),
    )

    @Test fun refillPlanStartsBeforeTargetFloorAndWritesToThatFloor() {
        val plan = TableRefill.plan(listOf(1, 2, 3), 3, fullMemory())
        assertTrue(plan.allowed)
        assertEquals(3L, plan.at)
        // 关键：起点是 2 楼的数据，绝不含 3 楼那份填错的数据。
        assertEquals(table("二"), plan.base)
    }

    @Test fun refillPlanRejectsMiddleFloor() {
        val plan = TableRefill.plan(listOf(1, 2, 3), 2, fullMemory())
        assertFalse(plan.allowed)
        assertTrue(plan.reason!!.contains("最后一楼"))
        assertTrue(plan.reason!!.contains("回退"))
    }

    @Test fun refillPlanRejectsDeadFloor() {
        val plan = TableRefill.plan(listOf(1, 2, 3), 99, fullMemory())
        assertFalse(plan.allowed)
        assertTrue(plan.reason!!.contains("不存在"))
    }

    // —— TableSql.validate：手改存表前过一遍约束 ——

    @Test fun validateAcceptsLegalDataAndRejectsBrokenNotNull() {
        val sheets = listOf(
            Sheet(
                "状态",
                """CREATE TABLE state ( -- 状态
  row_id INTEGER PRIMARY KEY CHECK(row_id = 1), -- 行号
  place TEXT NOT NULL -- 地点
);""",
            ),
        )
        val legal: TableData = mapOf("state" to listOf(mapOf("row_id" to "1", "place" to "长安")))
        assertEquals(emptyList<String>(), TableSql.validate(sheets, legal))
        // 手改把必填列清空，校验要拦下。
        val broken: TableData = mapOf("state" to listOf(mapOf("row_id" to "1")))
        assertTrue(TableSql.validate(sheets, broken).isNotEmpty())
    }
}
