package dev.gorp.app.ui.theme

import android.text.format.DateUtils
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.em

/*
 * 动效规矩（参考 Emil Kowalski 的 design-eng skill）：
 * - 只在有目的时动：按压反馈、状态变化、避免突兀出现；一天点上百次的东西不动。
 * - 进出场用强 ease-out，屏上移动用 ease-in-out，从不用 ease-in。
 * - 按压 100–160ms，小弹层 125–200ms，菜单 150–250ms，面板 200–500ms；出场比入场快。
 * - 不从 0 缩放：从 0.95 加淡入开始。按下缩到 0.97。
 */

/** 强 ease-out：进出场的默认曲线。 */
val EaseOutStrong = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

/** 强 ease-in-out：屏上位移和形变。 */
val EaseInOutStrong = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)

/** 小弹层入场：淡入加从 0.95 放大，180ms。 */
val PopIn: EnterTransition = fadeIn(tween(180, easing = EaseOutStrong)) + scaleIn(tween(180, easing = EaseOutStrong), initialScale = 0.95f)

/** 小弹层出场：比入场快，120ms。 */
val PopOut: ExitTransition = fadeOut(tween(120, easing = EaseOutStrong)) + scaleOut(tween(120, easing = EaseOutStrong), targetScale = 0.95f)

/** 按下缩到 0.97，160ms 强 ease-out。[source] 要和 clickable 用同一个。 */
@Composable
fun Modifier.pressScale(source: MutableInteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(160, easing = EaseOutStrong), label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

/** 会变的数字用等宽数字，不跳。 */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

/** 大标题收一点字距。 */
fun TextStyle.tight(): TextStyle = copy(letterSpacing = (-0.02).em)

/** 一周内用相对时间，再早就写绝对日期。 */
fun whenText(context: android.content.Context, time: Long): String =
    if (System.currentTimeMillis() - time < DateUtils.WEEK_IN_MILLIS) DateUtils.getRelativeTimeSpanString(time).toString()
    else DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
