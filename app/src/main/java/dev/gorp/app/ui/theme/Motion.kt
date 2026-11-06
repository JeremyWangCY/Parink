package dev.gorp.app.ui.theme

import android.text.format.DateUtils
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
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

/**
 * 时长档位：只有四档，别的地方不要现写毫秒数。
 * 出场永远比入场短——用户已经决定走了，界面不该再拖着他看一段动画。
 */
object Motion {
    /** 按压反馈，跟着手指走。 */
    const val Press = 140

    /** 小弹层、浮动钮、分段选中块。 */
    const val Small = 180

    /** 面板、展开 / 收起、分页。 */
    const val Panel = 220

    /** 一切出场。 */
    const val Exit = 120
}

/** 小弹层入场：淡入加从 0.95 放大。[Motion.Small] */
val PopIn: EnterTransition = fadeIn(tween(Motion.Small, easing = EaseOutStrong)) + scaleIn(tween(Motion.Small, easing = EaseOutStrong), initialScale = 0.95f)

/** 小弹层出场：比入场快。[Motion.Exit] */
val PopOut: ExitTransition = fadeOut(tween(Motion.Exit, easing = EaseOutStrong)) + scaleOut(tween(Motion.Exit, easing = EaseOutStrong), targetScale = 0.95f)

/**
 * 往下长出来一块（草稿、样文、追加设置）：高度展开加淡入。
 *
 * 收起比展开快一档：展开时用户在等它出现，收起时内容已经不要了。
 * 比 `if (open) { ... }` 直接出现好的是——它把「从哪儿长出来的」交代清楚，页面不会突然跳一下。
 */
val FoldIn: EnterTransition = expandVertically(tween(Motion.Panel, easing = EaseOutStrong), expandFrom = Alignment.Top) + fadeIn(tween(Motion.Panel, easing = EaseOutStrong))

/** 往上收起一块，比展开快。 */
val FoldOut: ExitTransition = shrinkVertically(tween(Motion.Exit, easing = EaseOutStrong), shrinkTowards = Alignment.Top) + fadeOut(tween(Motion.Exit, easing = EaseOutStrong))

/** 只要淡入淡出时用它，别用无参的 fadeIn()（无参是弹簧，会拖）。 */
fun <T> fade(ms: Int = Motion.Small): TweenSpec<T> = tween(ms, easing = EaseOutStrong)

/**
 * 按下缩一点，160ms 强 ease-out。[source] 要和 clickable 用同一个。
 *
 * 小方钮缩得比整行多一点：面积越小，同样的位移越看不出来，得给足 0.96。
 */
@Composable
fun Modifier.pressScale(source: MutableInteractionSource, depth: Float = 0.97f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) depth else 1f, tween(Motion.Press, easing = EaseOutStrong), label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

/** 会变的数字用等宽数字，不跳。 */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

/** 大标题收一点字距。 */
fun TextStyle.tight(): TextStyle = copy(letterSpacing = (-0.02).em)

/**
 * 小标签疏排：汉字之间拉开一点，是中文 / 日文排版里唯一能做出「标签感」的手法（中文没有大小写可用）。
 * 只给 10–12sp 的全大写式标签用，正文和标题都不能用，一用就散。
 */
fun TextStyle.tracked(amount: Float = 0.14f): TextStyle = copy(letterSpacing = amount.em)

/**
 * 一周内用相对时间，再早就写绝对日期。
 *
 * 不用 `DateUtils.getRelativeTimeSpanString`：它跟系统语言走，设备是英文就整屏中文里冒出
 * 「34 minutes ago」。这里自己算，年/月/日仍交给 `formatDateTime` 以便跟随系统日期格式。
 */
fun whenText(context: android.content.Context, time: Long): String {
    val diff = System.currentTimeMillis() - time
    return when {
        diff < 0L -> "刚刚"
        diff < DateUtils.MINUTE_IN_MILLIS -> "刚刚"
        diff < DateUtils.HOUR_IN_MILLIS -> "${diff / DateUtils.MINUTE_IN_MILLIS} 分钟前"
        diff < DateUtils.DAY_IN_MILLIS -> "${diff / DateUtils.HOUR_IN_MILLIS} 小时前"
        diff < 7 * DateUtils.DAY_IN_MILLIS -> "${diff / DateUtils.DAY_IN_MILLIS} 天前"
        else -> DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    }
}
