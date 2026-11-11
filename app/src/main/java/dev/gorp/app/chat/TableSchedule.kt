package dev.gorp.app.chat

import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.memory.Sheet

/**
 * 每张表多久填一次，纯规则（不碰模型和存储），好单测。
 *
 * 频率是「每 N 层更新一次」：层 = 消息楼层（玩家一层、回复一层）。没设过时：定期更新的表（纪要，[Sheet.periodic]）默认 [PERIODIC]，
 * 其余 1（每层都填）。卡设置里可以逐表覆盖（[dev.gorp.app.data.card.CardSetups.Setup.frequencies]），
 * 还有一个整体的「自动填表间隔」当下限，所以最终频率取两者较大的。
 * 「未记录楼数」= 当前层数 − 这张表上次被填表覆盖到的层数；到了频率就该填。
 */
object TableSchedule {
    const val PERIODIC = 5
    val RANGE = 1..50

    fun frequency(sheet: Sheet, overrides: Map<String, Int>, every: Int): Int {
        val own = overrides[sheet.name] ?: sheet.frequency.takeIf { it > 0 } ?: if (sheet.periodic) PERIODIC else 1
        return maxOf(own, every, 1)
    }

    /**
     * 这张表上次被填表覆盖到第几层（1 起；0 是从没填过）。快照里有 [MemoryStore.Tables.filled] 就认它（即使那次没改任何行也算填过）；
     * 旧快照没有这份记录，退回「表内容比上一份快照变了」。
     */
    fun lastFilled(alive: List<Long>, tables: List<MemoryStore.Tables>, sheet: Sheet): Int {
        val table = sheet.schema.table
        for (i in tables.indices.reversed()) {
            val snapshot = tables[i]
            val covered = if (snapshot.filled.isNotEmpty()) sheet.name in snapshot.filled else snapshot.data[table] != tables.getOrNull(i - 1)?.data?.get(table)
            if (covered) return alive.indexOf(snapshot.at) + 1
        }
        return 0
    }

    /** 未记录楼数：[floor]（当前层，1 起）落后上次填表几层。 */
    fun behind(floor: Int, last: Int): Int = (floor - last).coerceAtLeast(0)

    /** [floor] 这一层该填哪些表：频率 1 的每层都填，其余攒够层数才填。 */
    fun due(sheets: List<Sheet>, overrides: Map<String, Int>, every: Int, floor: Int, last: (Sheet) -> Int): List<Sheet> =
        sheets.filter { sheet ->
            val n = frequency(sheet, overrides, every)
            n <= 1 || floor - last(sheet) >= n
        }

    /** 手动填表：把层 [indices] 每 [batch] 层并成一次请求。 */
    fun chunks(indices: List<Int>, batch: Int): List<List<Int>> = indices.chunked(batch.coerceAtLeast(1))

    /** 手动填表的范围：到最后一条回复为止的最近 [floors] 层（起点不早于第 0 层）。没有回复返回空。 */
    fun range(lastReply: Int, floors: Int): List<Int> =
        if (lastReply < 0) emptyList() else ((lastReply + 1 - floors.coerceAtLeast(1)).coerceAtLeast(0)..lastReply).toList()
}
