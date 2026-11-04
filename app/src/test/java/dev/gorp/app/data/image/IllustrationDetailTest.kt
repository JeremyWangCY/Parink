package dev.gorp.app.data.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 详情弹层的定位与版本标记（纯函数）：全合成数据，不读写磁盘。 */
class IllustrationDetailTest {

    private fun rec(id: String, selected: Boolean) = Record(
        id = id, prompt = "猫", floor = 0, slot = 0, createdAt = 0L, slotId = "s", selected = selected,
    )

    private val versions = listOf(rec("a1", false), rec("a2", false), rec("a3", true))

    @Test fun initialPreviewIdUsesClickedHistoricalVersion() {
        // 被点的是历史版本 a1，不能定位到选中版本 a3。
        assertEquals("a1", initialPreviewId(versions, "a1"))
    }

    @Test fun initialPreviewIdFallsBackToSelected() {
        assertEquals("a3", initialPreviewId(versions, null))
    }

    @Test fun initialPreviewIdFallsBackWhenIdMissing() {
        assertEquals("a3", initialPreviewId(versions, "gone"))
        assertEquals("only", initialPreviewId(listOf(rec("only", true)), "gone"))
    }

    @Test fun versionBadgeByCountAndSelection() {
        assertNull(versionBadge(1, selected = true))
        assertNull(versionBadge(1, selected = false))
        assertEquals("历史版本 · 共 3 张", versionBadge(3, selected = false))
        assertEquals("当前版本 · 共 3 张", versionBadge(3, selected = true))
    }
}
