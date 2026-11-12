package dev.gorp.app.ui.chat

import dev.gorp.app.data.image.Caption
import dev.gorp.app.data.image.Record
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 全屏查看页的纯逻辑（数据全是合成的）：同一楼的位置、位置里的历史版本（新的在前）、页码、设为当前、
 * 删除版本后停在哪、参数脱敏，以及删除确认的文案和接线（源码扫描，界面本身没法在单测里点）。
 */
class IllustrationViewerTest {
    private fun record(
        id: String, slot: Int = 0, slotId: String = "s$slot", floor: Int = 1, messageId: Long? = 10,
        selected: Boolean = true, createdAt: Long = 1L, status: String = "",
    ) = Record(id = id, prompt = "p-$id", slot = slot, slotId = slotId, floor = floor, messageId = messageId, selected = selected, createdAt = createdAt, status = status)

    @Test fun positionsAreTheSlotsOfTheSameFloorEachWithItsVersionsNewestFirst() {
        val all = listOf(
            record("a1", slot = 0, selected = false, createdAt = 1),
            record("a2", slot = 0, selected = false, createdAt = 2),
            record("a3", slot = 0, selected = true, createdAt = 3),
            record("b1", slot = 1, createdAt = 5),
            record("elsewhere", slot = 0, slotId = "x", messageId = 11, floor = 2),
        )
        val positions = IllustrationPages.positions(all, all[3])
        assertEquals(2, positions.size)
        // 第一个位置：新的在前，第 1 张是最新生成的。
        assertEquals(listOf("a3", "a2", "a1"), positions[0].map { it.id })
        assertEquals(listOf("b1"), positions[1].map { it.id })
        // 另一楼的图不混进来。
        assertTrue(positions.flatten().none { it.id == "elsewhere" })
    }

    @Test fun differentPositionsAndDifferentVersionsAreNotOneSequence() {
        val all = listOf(record("a1", slot = 0, createdAt = 1), record("a2", slot = 0, createdAt = 2, selected = false), record("b1", slot = 1, createdAt = 3))
        val positions = IllustrationPages.positions(all, all[0])
        // 页码按位置内的版本数，不是整楼的图数。
        assertEquals("1 / 2", IllustrationPages.label(0, positions[0].size))
        assertEquals("1 / 1", IllustrationPages.label(0, positions[1].size))
        assertEquals("位置 a", IllustrationPages.positionLabel(0))
        assertEquals("位置 b", IllustrationPages.positionLabel(1))
    }

    @Test fun oldSingleImageIsAPositionWithOneVersion() {
        // 旧数据：没有 slotId、没有 messageId，只有楼层序号。
        val old = Record(id = "old", prompt = "p", floor = 4)
        val positions = IllustrationPages.positions(listOf(old), old)
        assertEquals(1, positions.size)
        assertEquals(listOf("old"), positions[0].map { it.id })
        assertEquals("old", IllustrationPages.key(old))
    }

    @Test fun unfinishedOrFailedVersionsAreNotHistoryButALoneOneStillShowsItsReason() {
        val done = record("ok", createdAt = 1)
        val failed = record("bad", createdAt = 2, selected = false, status = Record.FAILED)
        assertEquals(listOf("ok"), IllustrationPages.versions(listOf(done, failed)).map { it.id })
        assertEquals(listOf("bad"), IllustrationPages.versions(listOf(failed)).map { it.id })
    }

    @Test fun openingStopsOnTheTappedVersionThenTheCurrentOneThenTheNewest() {
        val versions = listOf(record("n", selected = false, createdAt = 3), record("m", selected = true, createdAt = 2), record("o", selected = false, createdAt = 1))
        assertEquals(2, IllustrationPages.initialIndex(versions, "o"))
        assertEquals(1, IllustrationPages.initialIndex(versions, null))
        assertEquals(1, IllustrationPages.initialIndex(versions, "missing"))
        assertEquals(0, IllustrationPages.initialIndex(versions.map { it.copy(selected = false) }, null))
        assertEquals("m", IllustrationPages.current(versions).id)
    }

    @Test fun setAsCurrentOnlyShowsWhenTheViewedOneIsNotTheOneInTheText() {
        assertTrue(IllustrationPages.canSetCurrent(record("old", selected = false)))
        assertFalse(IllustrationPages.canSetCurrent(record("now", selected = true)))
        // 没画成 / 画图中的不能设为当前。
        assertFalse(IllustrationPages.canSetCurrent(record("bad", selected = false, status = Record.FAILED)))
        assertFalse(IllustrationPages.canSetCurrent(record("busy", selected = false, status = Record.PENDING)))
    }

    @Test fun afterDeleteStaysOnTheAdjacentVersionOrCloses() {
        assertEquals(1, IllustrationPages.afterDelete(1, remaining = 2))
        assertEquals(1, IllustrationPages.afterDelete(2, remaining = 2))
        assertEquals(0, IllustrationPages.afterDelete(0, remaining = 2))
        assertNull(IllustrationPages.afterDelete(0, remaining = 0))
    }

    @Test fun deletingTheLastVersionSaysThePositionGoesBackToEmpty() {
        assertEquals(VIEWER_LAST_NOTE, IllustrationPages.deleteNote(1))
        assertTrue(VIEWER_LAST_NOTE.contains("最后一张"))
        assertTrue(VIEWER_LAST_NOTE.contains("回到空位"))
        assertEquals(VIEWER_DELETE_NOTE, IllustrationPages.deleteNote(3))
        assertTrue(VIEWER_DELETE_NOTE.contains("无法恢复"))
    }

    @Test fun parametersAreRedactedAndNeverCarryKeys() {
        val secret = "sk-ABCDEF1234567890XYZ"
        val novelAi = "pst-QWERTY9876543210"
        val record = Record(
            id = "x",
            prompt = "1girl, Authorization: Bearer $secret",
            negative = "bad hands https://api.example.com/draw?api_key=$novelAi&x=1",
            model = "中转站 · nai-diffusion-4 (Bearer $secret)",
            seed = 12345L,
            characters = listOf(Caption(prompt = "白鸟, key $novelAi", uc = "blur", x = 0.3, y = 0.5)),
        )
        val params = IllustrationParams.of(record, "832 × 1216")
        val text = IllustrationParams.asText(params)
        assertFalse(text.contains(secret))
        assertFalse(text.contains(novelAi))
        assertFalse(text.contains("Bearer $secret"))
        assertFalse(text.contains("api_key=$novelAi"))
        // 脱敏不能把有用的参数一起抹掉。
        assertTrue(text.contains("832 × 1216"))
        assertTrue(text.contains("12345"))
        assertTrue(text.contains("1girl"))
        assertTrue(text.contains("白鸟"))
        assertTrue(params.any { it.label == "角色 1 位置" && it.value == "0.3, 0.5" })
    }

    @Test fun blankFieldsAreNotListed() {
        val params = IllustrationParams.of(Record(id = "x", prompt = "p"), size = null)
        assertEquals(listOf("提示词"), params.map { it.label })
    }

    @Test fun deleteConfirmAndActionRowAreWiredThroughTheSharedComponents() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val viewer = File(root, "dev/gorp/app/ui/chat/IllustrationViewer.kt").readText()
        // 删除只能走统一的 Confirm（默认 destructive），后果说明来自 deleteNote；不手写 AlertDialog。
        assertTrue(viewer.contains("Confirm("))
        assertTrue(viewer.contains("IllustrationPages.deleteNote(n)"))
        assertFalse(viewer.contains("AlertDialog("))
        assertFalse(viewer.contains("destructive = false"))
        // 四个常驻操作 + 一个按需出现的「设为当前」：图标 + 文字。
        listOf("重新生成", "下载", "查看参数", "删除", "设为当前").forEach { assertTrue("缺操作 $it", viewer.contains("\"$it\"")) }
        assertEquals(5, Regex("""ViewerAction\(GoRPIcons\.""").findAll(viewer).count())
        assertTrue(viewer.contains("IllustrationPages.canSetCurrent(current)"))
    }
}
