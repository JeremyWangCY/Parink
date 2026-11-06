package dev.gorp.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 初始化面板和各产出弹层最高整屏（含状态栏、导航栏）的 2/3。 */
class SheetCapTest {
    @Test
    fun capIsTwoThirdsOfTheWholeScreen() {
        // 验收机：屏高 2400px，上限 1600px；世界书对照 1619px、回修详情 1640px 都该被压住。
        assertEquals(1600, sheetCapPx(2400))
        assertEquals(1280, sheetCapPx(1920))
    }

    @Test
    fun capIsDpOfTheSamePixels() {
        assertEquals(1600f, sheetCapDp(2400, density = 2.625f).value * 2.625f, 0.5f)
    }

    @Test
    fun workbenchSheetsUseTheSharedCap() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val kit = File(dir, "Kit.kt").readText()
        // 产出弹层以前单独放宽到 0.9 屏。
        assertFalse(kit.contains("fraction = 0.9f"))
        assertTrue(kit.contains("rememberSheetCap()"))
    }
}
