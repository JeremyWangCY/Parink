package dev.gorp.app.ui.settings

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 底部面板要贴着屏幕底、不顶进状态栏、内容滚动优先于下滑关闭。
 *
 * material3 1.3.x 的 ModalBottomSheet 用面板自己收到的约束高度当整屏高算锚点：展开位置 = 约束高 − 面板高，
 * 面板在全屏容器里顶对齐。限高加在 sheet 的 `modifier` 上，底边就停在上限处；不限高，内容一长面板就顶到状态栏。
 * 所以全应用只走 [BottomSheet]：限高放在内容上，按面板实际可用高度留出状态栏和一截遮罩。
 */
class SheetAnchorTest {
    /** 照 material3 1.3.1 `ModalBottomSheetContent` 里的锚点算式：展开时面板顶边、底边离屏幕顶多远。 */
    private fun expandedTop(anchorSpacePx: Int, sheetPx: Int): Int = maxOf(0, anchorSpacePx - sheetPx)
    private fun expandedBottom(anchorSpacePx: Int, sheetPx: Int): Int = expandedTop(anchorSpacePx, sheetPx) + sheetPx

    @Test
    fun capOnTheSheetModifierLeavesAGapUnderTheSheet() {
        val screen = 2400
        val cap = sheetCapPx(screen, statusBarPx = 63, gapPx = 147)
        // 内容 900px：约束被压成上限时，底边停在上限处，下面空出一截。
        assertEquals(cap, expandedBottom(anchorSpacePx = cap, sheetPx = 900))
        assertTrue(screen - cap > 0)
        // 限高放进内容里，锚点按整屏算，不管内容多高，底边都在屏幕底。
        for (sheet in listOf(200, 900, cap)) assertEquals(screen, expandedBottom(anchorSpacePx = screen, sheetPx = sheet))
    }

    @Test
    fun cappedContentNeverReachesTheStatusBar() {
        val screen = 2400
        val status = 63
        // 不限高：内容一长，面板顶边就是 0，压在时钟和信号图标上。
        assertEquals(0, expandedTop(anchorSpacePx = screen, sheetPx = screen))
        // 限高：最长时顶边也在状态栏和遮罩下面；键盘弹出（可用高度变矮）时同样。
        for (space in listOf(screen, 1500)) {
            val cap = sheetCapPx(space, status, gapPx = 147)
            assertTrue(expandedTop(anchorSpacePx = space, sheetPx = cap) >= status + 147)
        }
    }

    @Test
    fun onlyBottomSheetTalksToModalBottomSheet() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val direct = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "BottomSheet.kt" }
            .filter { CALL.containsMatchIn(it.readText()) }
            .map { it.relativeTo(root).path }
            .toList()
        assertTrue("底部面板统一用 BottomSheet，不直接调 ModalBottomSheet：\n" + direct.joinToString("\n"), direct.isEmpty())
        val sheet = File(root, "dev/gorp/app/ui/settings/BottomSheet.kt").readText()
        assertTrue(CALL.containsMatchIn(sheet))
    }

    @Test
    fun bottomSheetCapsItsContentAndPadsTheNavigationBarItself() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val sheet = File(dir, "BottomSheet.kt").readText()
        val call = sheet.substringAfter("ModalBottomSheet(").substringBefore("    ) {")
        // sheet 的 modifier 不限高；导航栏内边距由内容自己加。
        assertTrue(!call.contains("modifier"))
        assertTrue(call.contains("contentWindowInsets = { WindowInsets(0) }"))
        val column = sheet.substringAfter("    ) {").substringBefore("content = content")
        // 上限在导航栏内边距外面：导航栏算进上限，底色铺到导航栏后面。
        assertTrue(column.indexOf("sheetCapPx(") in 0 until column.indexOf("navigationBarsPadding()"))
        assertTrue(column.contains("animateContentSize("))
        assertTrue(column.contains("nestedScroll(guard)"))
    }

    @Test
    fun leftoverFlingFromScrollingContentDoesNotCloseTheSheet() = runBlocking {
        val guard = FlingGuard()
        // 内容往回滚：拖动全被内容吃掉，松手一甩，滚到顶还剩速度——吃掉，面板不动。
        guard.onPostScroll(consumed = Offset(0f, 300f), available = Offset.Zero, source = NestedScrollSource.UserInput)
        assertEquals(Velocity(0f, 4000f), guard.onPostFling(consumed = Velocity(0f, 2000f), available = Velocity(0f, 4000f)))
        // 惯性阶段剩下的位移也不算拖面板。
        guard.onPostScroll(consumed = Offset.Zero, available = Offset(0f, 50f), source = NestedScrollSource.SideEffect)
        assertEquals(Velocity(0f, 900f), guard.onPostFling(consumed = Velocity.Zero, available = Velocity(0f, 900f)))
    }

    @Test
    fun bigFlickFromMidContentDoesNotDragTheSheetAfterReachingTop() = runBlocking {
        val guard = FlingGuard()
        // 从中段大幅快甩：前半段被内容吃掉，手指还没抬起就到顶了，剩下的位移不交给面板。
        guard.onPostScroll(consumed = Offset(0f, 600f), available = Offset.Zero, source = NestedScrollSource.UserInput)
        assertEquals(Offset(0f, 200f), guard.onPostScroll(consumed = Offset(0f, 300f), available = Offset(0f, 200f), source = NestedScrollSource.UserInput))
        assertEquals(Offset(0f, 150f), guard.onPostScroll(consumed = Offset.Zero, available = Offset(0f, 150f), source = NestedScrollSource.UserInput))
        // 松手的速度也吃掉，面板不 settle 到隐藏。
        assertEquals(Velocity(0f, 6000f), guard.onPostFling(consumed = Velocity.Zero, available = Velocity(0f, 6000f)))
        // 下一次手势从顶上直接往下拉，才算拖面板。
        guard.onPostScroll(consumed = Offset.Zero, available = Offset(0f, 120f), source = NestedScrollSource.UserInput)
        assertEquals(Velocity.Zero, guard.onPostFling(consumed = Velocity.Zero, available = Velocity(0f, 3000f)))
    }

    @Test
    fun draggingTheSheetItselfStillDismissesOnRelease() = runBlocking {
        val guard = FlingGuard()
        // 内容已在顶，再往下拉：剩余位移交给了面板，松手的速度照常交给面板去决定关不关。
        guard.onPostScroll(consumed = Offset.Zero, available = Offset(0f, 120f), source = NestedScrollSource.UserInput)
        assertEquals(Velocity.Zero, guard.onPostFling(consumed = Velocity.Zero, available = Velocity(0f, 3000f)))
        // 一次手势结束就复位：下一次只滚内容，又不放行。
        guard.onPostScroll(consumed = Offset(0f, 80f), available = Offset.Zero, source = NestedScrollSource.UserInput)
        assertEquals(Velocity(0f, 3000f), guard.onPostFling(consumed = Velocity.Zero, available = Velocity(0f, 3000f)))
    }

    private companion object {
        val CALL = Regex("""(?<![\w.])ModalBottomSheet\(""")
    }
}
