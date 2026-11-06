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
