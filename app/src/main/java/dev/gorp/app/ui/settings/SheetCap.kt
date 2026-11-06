package dev.gorp.app.ui.settings

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 弹层最高占整屏的比例。 */
internal const val SHEET_FRACTION = 2f / 3

/** 整屏 [screenPx]（含状态栏、导航栏）对应的弹层上限像素。 */
internal fun sheetCapPx(screenPx: Int): Int = (screenPx * SHEET_FRACTION).toInt()

internal fun sheetCapDp(screenPx: Int, density: Float): Dp = (sheetCapPx(screenPx) / density).dp

/**
 * 弹层上限：整个窗口（含系统栏）高度的 2/3。`screenHeightDp` 不含系统栏，拿它算再减估计的拖动条高度会偏高，
 * 所以这里直接取窗口像素，上限加在整个弹层上，拖动条和导航栏内边距都算在里面。
 */
@Composable
internal fun rememberSheetCap(): Dp {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val configuration = LocalConfiguration.current
    return remember(context, density, configuration) { sheetCapDp(windowHeightPx(context), density) }
}

private fun windowHeightPx(context: Context): Int {
    val manager = context.getSystemService(WindowManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return manager.currentWindowMetrics.bounds.height()
    val metrics = DisplayMetrics()
    @Suppress("DEPRECATION")
    manager.defaultDisplay.getRealMetrics(metrics)
    return metrics.heightPixels
}
