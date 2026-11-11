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
 * 全屏查看页的纯逻辑（数据全是合成的）：同一楼的页、页码、删除后停在哪、参数脱敏，
 * 以及删除确认的文案和接线（源码扫描，界面本身没法在单测里点）。
 */
class IllustrationViewerTest {
    private fun record(id: String, slot: Int = 0, slotId: String = id, floor: Int = 1, messageId: Long? = 10, selected: Boolean = true, createdAt: Long = 1L) =
        Record(id = id, prompt = "p-$id", slot = slot, slotId = slotId, floor = floor, messageId = messageId, selected = selected, createdAt = createdAt)

    @Test fun pagesAreTheImagesOfTheSameFloorOnePerSlot() {
        val all = listOf(
            record("a", slot = 0, createdAt = 1),
            record("b", slot = 1, createdAt = 2),
            record("other", slot = 0, messageId = 11, floor = 2),
        )
        val pages = IllustrationPages.of(all, all[1])
        assertEquals(listOf("a", "b"), pages.map { it.id })
    }

    @Test fun aSlotShowsItsSelectedVersionNotAllVersions() {
        val all = listOf(
            record("v1", slotId = "s", selected = false, createdAt = 1),
            record("v2", slotId = "s", selected = true, createdAt = 2),
            record("v3", slotId = "s", selected = false, createdAt = 3),
        )
        assertEquals(listOf("v2"), IllustrationPages.of(all, all[0]).map { it.id })
        // 没有任何一版标生效：取最新的。
        val none = all.map { it.copy(selected = false) }
        assertEquals(listOf("v3"), IllustrationPages.of(none, none[0]).map { it.id })
    }

    @Test fun oldDataWithoutMessageIdFallsBackToFloor() {
        val all = listOf(record("a", messageId = null, floor = 3), record("b", messageId = null, floor = 3, slot = 1), record("c", messageId = null, floor = 4))
        assertEquals(listOf("a", "b"), IllustrationPages.of(all, all[0]).map { it.id })
    }

    @Test fun pageLabelAndInitialIndex() {
        val pages = listOf(record("a"), record("b", slot = 1), record("c", slot = 2))
        assertEquals("1 / 3", IllustrationPages.label(0, pages.size))
        assertEquals("3 / 3", IllustrationPages.label(2, pages.size))
        assertEquals(1, IllustrationPages.indexOf(pages, "b"))
        // 找不到回第一页，不崩。
        assertEquals(0, IllustrationPages.indexOf(pages, "missing"))
    }

    @Test fun afterDeleteStaysOnTheAdjacentImageOrCloses() {
        // 删中间一张：原位置现在是后一张。
        assertEquals(1, IllustrationPages.afterDelete(1, remaining = 2))
        // 删最后一张：退到前一张。
        assertEquals(1, IllustrationPages.afterDelete(2, remaining = 2))
        // 删第一张：还是第一页（原来的第二张）。
        assertEquals(0, IllustrationPages.afterDelete(0, remaining = 2))
        // 一张不剩：关闭。
        assertNull(IllustrationPages.afterDelete(0, remaining = 0))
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

    @Test fun deleteConfirmSaysWhatIsDeletedAndThatItCannotBeUndone() {
        assertTrue(VIEWER_DELETE_NOTE.contains("无法恢复"))
        assertTrue(VIEWER_DELETE_NOTE.contains("这张图"))
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val viewer = File(root, "dev/gorp/app/ui/chat/IllustrationViewer.kt").readText()
        // 删除只能走统一的 Confirm（默认 destructive），确认后才调 onDelete；不手写 AlertDialog。
        assertTrue(viewer.contains("Confirm("))
        assertTrue(viewer.contains("note = VIEWER_DELETE_NOTE"))
        assertFalse(viewer.contains("AlertDialog("))
        assertFalse(viewer.contains("destructive = false"))
        // 四个操作：图标 + 文字，一个不多。
        listOf("重新生成", "下载", "查看参数", "删除").forEach { assertTrue("缺操作 $it", viewer.contains("ViewerAction(GoRPIcons.") && viewer.contains("\"$it\"")) }
        assertEquals(4, Regex("""ViewerAction\(GoRPIcons\.""").findAll(viewer).count())
    }
}
