package dev.gorp.app.ui.settings

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * 弹层高度规则：以顺眼为准，不按固定比例。
 * - 内容短的面板随内容变矮，底边贴着屏幕底；
 * - 内容长的面板往上长，长到状态栏下面再留一截遮罩为止：看得出是弹层，点那截遮罩能关；
 * - 再长就在面板里滚动，高度变化平滑过渡（CappedSheet 里的 animateContentSize）。
 */

/** 面板长满时，状态栏下面留出的遮罩：约一个顶栏高，手指点得中，一眼看得出后面还有页面。 */
internal val SHEET_SCRIM_GAP = 56.dp

/** 拿不到状态栏高度（全屏、对话框窗口还没挂上）时按这个算。 */
internal val STATUS_BAR_FALLBACK = 24.dp

/** 面板至少能有半屏：横屏、分屏这种矮窗口里遮罩不能把面板挤没。 */
internal fun sheetCapPx(screenPx: Int, statusBarPx: Int, gapPx: Int): Int =
    maxOf(screenPx - statusBarPx - gapPx, screenPx / 2)

/**
 * 整个面板（含导航栏内边距）的上限。窗口高取像素（含系统栏），`screenHeightDp` 不含系统栏，拿它算会偏。
 */
@Composable
internal fun rememberSheetCap(): Dp {
    val context = LocalContext.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val status = maxOf(WindowInsets.statusBars.getTop(density), with(density) { STATUS_BAR_FALLBACK.roundToPx() })
    return remember(context, density, configuration, status) {
        with(density) { sheetCapPx(windowHeightPx(context), status, SHEET_SCRIM_GAP.roundToPx()).toDp() }
    }
}

/**
 * 普通 ModalBottomSheet（标题 + 一块滚动正文，导航栏内边距由 sheet 自己加）里正文的上限：
 * 面板上限减去标题、说明、底部留白 [chrome] 和导航栏。
 */
@Composable
internal fun rememberSheetBodyCap(chrome: Dp = SHEET_BODY_CHROME): Dp =
    rememberSheetCap() - chrome - WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/** 标题一行、说明一行、底部 24dp 留白。 */
internal val SHEET_BODY_CHROME = 96.dp

private fun windowHeightPx(context: Context): Int {
    val manager = context.getSystemService(WindowManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return manager.currentWindowMetrics.bounds.height()
    val metrics = DisplayMetrics()
    @Suppress("DEPRECATION")
    manager.defaultDisplay.getRealMetrics(metrics)
    return metrics.heightPixels
}
