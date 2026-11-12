package dev.gorp.app.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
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
import dev.gorp.app.ui.theme.FeedbackHost
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Motion
import kotlinx.coroutines.launch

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
 *
 * - 关闭拦截：[confirmDismiss] 返回 false 时，下滑、点遮罩、返回键都不关面板（调用方借机弹「放弃改动？」）。
 *   要表单的地方直接用 [EditSheet]，不用自己接这个参数。
 * - 一次性提示（[dev.gorp.app.ui.theme.Feedback]）在面板开着时画在面板底部，不会被面板盖住。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BottomSheet(
    onDismiss: () -> Unit,
    containerColor: Color = LocalTones.current.page,
    confirmDismiss: () -> Boolean = { true },
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val status = maxOf(WindowInsets.statusBars.getTop(density), with(density) { STATUS_BAR_FALLBACK.roundToPx() })
    val gap = with(density) { SHEET_SCRIM_GAP.roundToPx() }
    val guard = remember { FlingGuard() }
    val allowDismiss by rememberUpdatedState(confirmDismiss)
    val scope = rememberCoroutineScope()
    // material3 1.3 的遮罩点击和返回键也先问 confirmValueChange(Hidden)，拦这一处三条路都拦住。
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || allowDismiss() })
    ModalBottomSheet(
        // 兜底：万一面板已经收起又被拦下（库的行为变了），把它重新拉起来，不留一个看不见的面板。
        onDismissRequest = { if (allowDismiss()) onDismiss() else scope.launch { state.show() } },
        sheetState = state,
        containerColor = containerColor,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Box(Modifier.fillMaxWidth()) {
        Column(
            // 按面板实际拿到的高度算上限：键盘弹出时外层已经让掉了键盘，按整窗算会又顶进状态栏。
            Modifier.fillMaxWidth()
                .layout { measurable, constraints ->
                    val capped = if (constraints.hasBoundedHeight) {
                        // 窗口矮到不足四个遮罩高（横屏加软键盘只剩 400px 上下）时不留遮罩：键盘开着没人去点那截遮罩，
                        // 留着只是把本来就很矮的面板再挤掉一半。
                        val scrim = if (constraints.maxHeight < gap * 4) 0 else gap
                        constraints.copy(maxHeight = sheetCapPx(constraints.maxHeight, status, scrim).coerceAtLeast(constraints.minHeight))
                    } else constraints
                    val placeable = measurable.measure(capped)
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                .animateContentSize(tween(Motion.Panel, easing = EaseInOutStrong))
                .nestedScroll(guard)
                .navigationBarsPadding(),
            content = content,
        )
        FeedbackHost(Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
    }
}

/**
 * 夹在面板和内容之间的滑动规则：内容滚动优先，只有一次手势从头到尾都没滚动内容、直接拖的面板，松手的速度才交给面板。
 *
 * material3 1.3.x 的面板在 `onPostFling` 里把内容没用完的速度整个拿去 settle：往回滚内容时一甩，
 * 滚到顶还剩的速度超过阈值，面板就直接落到「隐藏」——「向下滑内容，弹层被关掉」就是这样。
 * 另一条路：从内容中段大幅快甩，手指还没抬起内容就到顶了，剩下的拖动位移（UserInput）被面板接走往下拖，
 * 再带着松手速度关掉（实测对话世界书中段 900px 快甩）。所以按手势记：这一次手势里内容滚过，
 * 到顶后剩的位移这里吃掉、面板不动，松手剩的速度也吃掉；要拖面板得在内容已经到顶时重新按下。
 */
internal class FlingGuard : NestedScrollConnection {
    /** 这次手势里手指直接拖了面板。 */
    private var dragged = false
    /** 这次手势里内容滚过。 */
    private var scrolled = false

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        // 惯性阶段的剩余位移面板不接（1.3.x 只认 UserInput）。这里不吃：吃了内容会以为还在滚，
        // 惯性动画空转到速度耗尽，期间下一次点按只会被当成「停住滚动」。
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (consumed.y != 0f) scrolled = true
        if (available.y == 0f) return Offset.Zero
        if (scrolled) return available.copy(x = 0f)
        dragged = true
        return Offset.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val pass = dragged
        dragged = false
        scrolled = false
        return if (pass) Velocity.Zero else available
    }
}
