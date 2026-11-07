package dev.gorp.app.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import dev.gorp.app.ui.theme.EaseInOutStrong
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Motion

/**
 * 全应用的底部面板，别处不直接用 ModalBottomSheet（SheetAnchorTest 会扫）。
 *
 * - 高度：内容短就矮、贴底；长了往上长到状态栏下留一截遮罩（[sheetCapPx]，按面板实际可用高度算，导航栏算在内），再长在面板里滚。
 *   限高放在内容上，不放在 sheet 的 `modifier` 上：material3 1.3.x 拿面板自己收到的约束高度当整屏高算锚点
 *   （展开 = 约束高 − 面板高），约束被压低后面板底边停在上限处、下面空一截；内容比上限高时又顶到状态栏。
 * - 导航栏内边距由内容自己加：底色铺到导航栏后面，且算进上限。高度变化 animateContentSize 平滑跟上。
 * - 滑动：内容先滚，见 [FlingGuard]。
 *
 * 内容是竖排的；长内容自己用 verticalScroll / LazyColumn，在这个限高里滚。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BottomSheet(
    onDismiss: () -> Unit,
    containerColor: Color = LocalTones.current.page,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val status = maxOf(WindowInsets.statusBars.getTop(density), with(density) { STATUS_BAR_FALLBACK.roundToPx() })
    val gap = with(density) { SHEET_SCRIM_GAP.roundToPx() }
    val guard = remember { FlingGuard() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = containerColor,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            // 按面板实际拿到的高度算上限：键盘弹出时外层已经让掉了键盘，按整窗算会又顶进状态栏。
            Modifier.fillMaxWidth()
                .layout { measurable, constraints ->
                    val capped = if (constraints.hasBoundedHeight) {
                        constraints.copy(maxHeight = sheetCapPx(constraints.maxHeight, status, gap).coerceAtLeast(constraints.minHeight))
                    } else constraints
                    val placeable = measurable.measure(capped)
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                .animateContentSize(tween(Motion.Panel, easing = EaseInOutStrong))
                .nestedScroll(guard)
                .navigationBarsPadding(),
            content = content,
        )
    }
}

/**
 * 夹在面板和内容之间的滑动规则：内容滚动优先，只有手指真把面板拖下来了，松手的速度才交给面板。
 *
 * material3 1.3.x 的面板在 `onPostFling` 里把内容没用完的速度整个拿去 settle：往回滚内容时一甩，
 * 滚到顶还剩的速度超过阈值，面板就直接落到「隐藏」——「向下滑内容，弹层被关掉」就是这样。
 * 这里在手指拖动阶段记下有没有剩余位移交给了面板（那才是在拖面板）；没有的话，松手剩的速度就地吃掉。
 */
internal class FlingGuard : NestedScrollConnection {
    private var dragged = false

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.y != 0f) dragged = true
        return Offset.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val pass = dragged
        dragged = false
        return if (pass) Velocity.Zero else available
    }
}
