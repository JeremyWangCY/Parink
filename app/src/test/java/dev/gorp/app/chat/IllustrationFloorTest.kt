package dev.gorp.app.chat

import dev.gorp.app.data.image.Illustrations
import dev.gorp.app.data.image.Record
import dev.gorp.app.data.image.nextSlot
import dev.gorp.app.data.image.recordsAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * G05 插图序号错位的复现与回归。合成对话：4 楼（id 1/2/3/4），第 2 楼（序号 1）和第 4 楼（序号 3）配过图。
 *
 * 复现步骤（修之前）：
 * 1. 在第 3 楼（序号 2）拉分支：插图目录原样拷过去，index.json 里还是旧对话的楼 id，
 *    分支对话里第 2 楼的图不显示；第 4 楼不在分支里，它的图却留在索引里。
 * 2. 分支里接着聊出新的第 4 楼、给它配图：插件按楼层序号 3 数「这一楼已有的图」，数到的是旧对话第 4 楼的图——
 *    出图块 0 被当成画过而跳过，agent 配图的起始槽位也从 1 起。
 * 3. 删过槽位再配图：槽位按个数算，撞上还在的槽位。
 */
class IllustrationFloorTest {
    @get:Rule val folder = TemporaryFolder()

    private fun rec(messageId: Long?, floor: Int, slot: Int, block: Int? = null) = Record(
        id = "", prompt = "合成场景 $messageId-$slot", floor = floor, slot = slot, createdAt = 1000L + 10 * floor + slot,
        messageId = messageId, slotId = "s$messageId-$slot", selected = true, block = block,
    )

    private fun seed(files: File): Illustrations {
        val store = Illustrations(File(files, "illustrations"))
        listOf(rec(2, 1, 0), rec(2, 1, 1), rec(4, 3, 0, block = 0)).forEach { store.put("old", byteArrayOf(1), it) }
        return store
    }

    @Test fun forkRemapsIllustrationsToNewFloorIds() {
        val files = folder.newFolder("files")
        val store = seed(files)
        val dropped = store.list("old").first { it.messageId == 4L }.id
        // 在序号 2 拉分支：旧 1/2/3 → 新 101/102/103。
        StateBundle.forkState(files, "old", "new", StateBundle.buildIdMap(listOf(1L, 2L, 3L), listOf(101L, 102L, 103L)), 2)
        val copied = store.list("new")
        assertEquals("第 2 楼的两张跟到新楼 id", listOf(102L, 102L), copied.map { it.messageId })
        assertEquals(2, store.selectedByMessage("new", listOf(101L, 102L, 103L))[102L]!!.size)
        assertFalse("分支点之后那楼的 PNG 不带过去", store.image("new", dropped).exists())
        // 旧对话不动。
        assertEquals(3, store.list("old").size)
        // 分支里新长出来的第 4 楼（序号 3）：一张图也没有，出图块 0 要画，槽位从 0 起。
        val fresh = store.at("new", 204L, 3)
        assertTrue(fresh.isEmpty())
        assertEquals(0, nextSlot(fresh))
    }

    @Test fun legacyRecordsWithoutMessageIdFollowFloorIndexWithinBranch() {
        val index = kotlinx.serialization.json.Json.parseToJsonElement(
            """[{"id":"a","prompt":"x","floor":1},{"id":"b","prompt":"y","floor":5},{"id":"c","prompt":"z","messageId":9,"floor":1,"extra":"保留"}]""",
        ) as kotlinx.serialization.json.JsonArray
        val (next, dropped) = StateBundle.remapIllustrations(index, mapOf(1L to 11L, 9L to 19L))
        assertEquals(listOf("b"), dropped)
        assertEquals(2, next.size)
        val c = next[1] as kotlinx.serialization.json.JsonObject
        assertEquals("19", c["messageId"].toString())
        assertEquals("\"保留\"", c["extra"].toString())
    }

    @Test fun floorLookupUsesMessageIdNotShiftedIndex() {
        // 回退后重生成：序号 3 的楼换成了新 id 20，旧第 4 楼（id 4）的图还没清（或是分支前的老索引）。
        val records = listOf(rec(2, 1, 0), rec(4, 3, 0, block = 0))
        assertTrue("按 messageId 认，不数到别的楼", recordsAt(records, 20L, 3).isEmpty())
        assertEquals(listOf(4L), recordsAt(records, 4L, 3).map { it.messageId })
        // 旧数据没有 messageId：按序号回退，和正文显示同一规则。
        assertEquals(1, recordsAt(listOf(rec(null, 3, 0)), 20L, 3).size)
    }

    @Test fun nextSlotSkipsPastSurvivingSlots() {
        // 删掉槽位 0 后还剩槽位 1：按个数算会再给 1，撞上；接在最大的后面才对。
        assertEquals(2, nextSlot(listOf(rec(2, 1, 1))))
        assertEquals(0, nextSlot(emptyList()))
    }
}
