package dev.gorp.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 弹层上限：长到状态栏下面留一截遮罩为止，矮窗口里至少半屏。 */
class SheetCapTest {
    @Test
    fun capLeavesStatusBarAndAStripOfScrim() {
        // 2400px 的竖屏，状态栏 63px、遮罩 147px（56dp × 2.625）：面板最高 2190px，约 91%。
        assertEquals(2190, sheetCapPx(screenPx = 2400, statusBarPx = 63, gapPx = 147))
        // 没有状态栏也照样留出遮罩。
        assertEquals(2253, sheetCapPx(screenPx = 2400, statusBarPx = 0, gapPx = 147))
    }

    @Test
    fun shortWindowsStillGetHalfTheScreen() {
        assertEquals(300, sheetCapPx(screenPx = 600, statusBarPx = 200, gapPx = 200))
    }

    /**
     * 横屏加软键盘时窗口只剩约 394px：遮罩（147px）和状态栏一扣，面板只剩半屏 197px，输入框和下拉都看不见。
     * BottomSheet 在窗口矮于四个遮罩高时不留遮罩（scrim = 0），面板能用满状态栏下面的全部高度。
     */
    @Test
    fun veryShortWindowsDropTheScrimStrip() {
        val gap = 147
        val screen = 394
        assertTrue(screen < gap * 4)
        assertEquals(197, sheetCapPx(screenPx = screen, statusBarPx = 63, gapPx = gap))
        assertEquals(331, sheetCapPx(screenPx = screen, statusBarPx = 63, gapPx = 0))
        // 源码里确实有这条判断，且只在矮窗口里生效：普通窗口仍按原来的遮罩算。
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val sheet = File(dir, "BottomSheet.kt").readText()
        assertTrue(sheet.contains("val scrim = if (constraints.maxHeight < gap * 4) 0 else gap"))
        assertTrue(sheet.contains("sheetCapPx(constraints.maxHeight, status, scrim)"))
    }

    @Test
    fun noFixedFractionLeftInTheUi() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        root.walkTopDown().filter { it.isFile && it.extension == "kt" && "/ui/" in it.invariantSeparatorsPath }.forEach { file ->
            val source = file.readText()
            // 弹层以前按屏高比例限高（三分之二、更早的 0.9），现在统一走 rememberSheetCap。
            assertFalse(file.name, FRACTION.containsMatchIn(source))
            assertFalse(file.name, source.contains("SHEET_FRACTION"))
            assertFalse(file.name, source.contains("fraction = 0.9f"))
        }
        val kit = File(root, "dev/gorp/app/ui/settings/Kit.kt").readText()
        assertTrue(kit.contains("rememberSheetCap()"))
    }

    private companion object {
        val FRACTION = Regex("""screenHeightDp\s*\*\s*2\s*/\s*3""")
    }
}
