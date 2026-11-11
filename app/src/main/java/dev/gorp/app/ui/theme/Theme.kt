package dev.gorp.app.ui.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 手札：暖灰点阵手账纸，赭红陶土做强调色；深色是「台灯夜读」——暖棕黑底，琥珀光做强调色。
 *
 * 分工：
 * - 赭红 / 琥珀：唯一的强调色。发送键、开关开态、链接、选中态、用户气泡。
 * - 强调淡底（tint）：选中胶囊、引用块、输入框聚焦光晕。
 * - 页（点阵底）/ 纸（卡片，比页亮一档）/ 线：三层，层与层靠圆润软阴影托起。
 * - 五种柔和标签色（鼠尾草绿 / 蜜桃 / 天蓝 / 丁香紫 / 奶油黄）见 [Craft]，只做分类与贴纸。
 * - 次要文字在页、纸、淡底三种背景上都过 AA（PaletteTest 钉住）。
 */
private object Hue {
    // 浅色
    val Paper = Color(0xFFF1EBDD)
    val Leaf = Color(0xFFF8F4EA)
    val Accent = Color(0xFF9E4B2D)
    val AccentWash = Color(0xFFF3DCCD)
    val OnAccent = Color(0xFFFFF8EF)
    val Ink = Color(0xFF3A322A)
    val Muted = Color(0xFF675C4C)
    val Line = Color(0xFFDDD3BF)
    val Good = Color(0xFF4C6340)
    val Warm = Color(0xFF7A6420)
    val Bad = Color(0xFFB2402F)
    val BadWash = Color(0xFFF4D6CF)
    val OnBadWash = Color(0xFF6E1D18)

    // 深色：台灯夜读。
    val PageDark = Color(0xFF231B15)
    val RaisedDark = Color(0xFF2A211A)
    val LineDark = Color(0xFF40332A)
    val InkDark = Color(0xFFEDE0CC)
    val MutedDark = Color(0xFFB8A78F)
    val AccentDark = Color(0xFFE9A94F)
    val OnAccentDark = Color(0xFF2A1C08)
    val AccentWashDark = Color(0xFF4A3820)
    val GoodDark = Color(0xFFB9D3A6)
    val WarmDark = Color(0xFFF0DC8E)
    val BadDark = Color(0xFFEF7D68)
    val BadWashDark = Color(0xFF4A2A24)
    val OnBadWashDark = Color(0xFFF8DCD6)
}

/**
 * Material 槽位之外，界面真正会用到的那几个面与文字色。
 * 只有七个槽，且每个槽都在多处复用；深浅两套都从这里取，组件不自己定颜色。
 */
@Immutable
data class Tones(
    /** 页面底、弹出层底。 */
    val page: Color,
    /** 浮起的面：卡片、输入框、抽屉、未选中的分段。 */
    val raised: Color,
    /** 发丝线：分隔线、卡片描边、输入框描边。 */
    val rule: Color,
    /** 次要文字：时间戳、说明、占位。 */
    val faint: Color,
    /** 强调色的淡底：选中胶囊、引用块、聚焦光晕。 */
    val tint: Color,
    /** 绿：加进来的行、通过的项。 */
    val good: Color,
    /** 琥珀：图表分类色。 */
    val warm: Color,
)

internal val LightTones = Tones(
    page = Hue.Paper,
    raised = Hue.Leaf,
    rule = Hue.Line,
    faint = Hue.Muted,
    tint = Hue.AccentWash,
    good = Hue.Good,
    warm = Hue.Warm,
)

internal val DarkTones = Tones(
    page = Hue.PageDark,
    raised = Hue.RaisedDark,
    rule = Hue.LineDark,
    faint = Hue.MutedDark,
    tint = Hue.AccentWashDark,
    good = Hue.GoodDark,
    warm = Hue.WarmDark,
)

/**
 * 当前是不是深色那一套。发丝线在纸上够看，在黑上只有 1.6:1，圆形/胶囊描边这种贴着字的线要另给透明度。
 */
internal val Tones.isDark: Boolean get() = page.luminance() < 0.2f

// 只用这几支色铺满 Material 的槽位；其余槽位一律指向最近的那一支，不另调色。
internal val LightScheme = lightColorScheme(
    primary = Hue.Accent,
    onPrimary = Hue.OnAccent,
    primaryContainer = Hue.AccentWash,
    onPrimaryContainer = Hue.Accent,
    secondary = Hue.Muted,
    onSecondary = Hue.OnAccent,
    secondaryContainer = Hue.Line,
    onSecondaryContainer = Hue.Ink,
    tertiary = Hue.Good,
    onTertiary = Hue.OnAccent,
    background = Hue.Paper,
    onBackground = Hue.Ink,
    surface = Hue.Paper,
    onSurface = Hue.Ink,
    surfaceVariant = Hue.Leaf,
    onSurfaceVariant = Hue.Muted,
    surfaceContainerLowest = Hue.Paper,
    surfaceContainerLow = Hue.Leaf,
    surfaceContainer = Hue.Leaf,
    surfaceContainerHigh = Hue.Leaf,
    surfaceContainerHighest = Hue.Line,
    surfaceDim = Hue.Line,
    surfaceBright = Hue.Leaf,
    outline = Hue.Line,
    outlineVariant = Hue.Line,
    error = Hue.Bad,
    onError = Hue.OnAccent,
    errorContainer = Hue.BadWash,
    onErrorContainer = Hue.OnBadWash,
)

internal val DarkScheme = darkColorScheme(
    primary = Hue.AccentDark,
    onPrimary = Hue.OnAccentDark,
    primaryContainer = Hue.AccentWashDark,
    onPrimaryContainer = Hue.AccentDark,
    secondary = Hue.MutedDark,
    onSecondary = Hue.PageDark,
    secondaryContainer = Hue.LineDark,
    onSecondaryContainer = Hue.InkDark,
    tertiary = Hue.GoodDark,
    onTertiary = Hue.PageDark,
    background = Hue.PageDark,
    onBackground = Hue.InkDark,
    surface = Hue.PageDark,
    onSurface = Hue.InkDark,
    surfaceVariant = Hue.RaisedDark,
    onSurfaceVariant = Hue.MutedDark,
    surfaceContainerLowest = Hue.PageDark,
    surfaceContainerLow = Hue.RaisedDark,
    surfaceContainer = Hue.RaisedDark,
    surfaceContainerHigh = Hue.RaisedDark,
    surfaceContainerHighest = Hue.LineDark,
    surfaceDim = Hue.PageDark,
    surfaceBright = Hue.RaisedDark,
    outline = Hue.LineDark,
    outlineVariant = Hue.LineDark,
    error = Hue.BadDark,
    onError = Hue.PageDark,
    errorContainer = Hue.BadWashDark,
    onErrorContainer = Hue.OnBadWashDark,
)

/**
 * 圆角五档：xs 4 / sm 8 / md 12 / lg 16 / xl 24。
 *
 * 手账纸的圆润切角：卡片 14–16、输入与按钮 12、小标签 7–8，弹层顶 24。
 */
object Radius {
    val xs = RoundedCornerShape(4.dp)
    val sm = RoundedCornerShape(8.dp)
    val md = RoundedCornerShape(12.dp)
    val lg = RoundedCornerShape(16.dp)
    val xl = RoundedCornerShape(24.dp)
}

/**
 * 标题一律宋体衬线加粗，界面小字用无衬线，批注 / 计数用手写体（[Hand]）。
 *
 * 系统没装衬线 / 楷体中文字体时 FontFamily.Serif / Cursive 会退回默认字族，版面不会坏，只是少了点手账味；
 * 不下载字体。只给 ≥17sp 的标题用衬线——宋体在小字号会糊成一团。
 */
private val Serif = FontFamily.Serif

/** 手写感批注：系统楷体 / 手写体，只用于计数、署名、分节小标这类短句。 */
val Hand: FontFamily = FontFamily.Cursive

// 中文不加字距：M3 默认给 label/body 的 0.1–0.5sp 会把汉字撑散。
private val Type = Typography().run {
    copy(
        displaySmall = displaySmall.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 36.sp, lineHeight = 44.sp),
        headlineLarge = headlineLarge.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 40.sp),
        headlineMedium = headlineMedium.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 36.sp),
        headlineSmall = headlineSmall.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 30.sp),
        titleLarge = titleLarge.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 28.sp),
        titleMedium = titleMedium.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 25.sp, letterSpacing = 0.sp),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 27.sp, letterSpacing = 0.2.sp),
        bodyMedium = bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.Medium, fontSize = 14.sp, letterSpacing = 0.sp),
        labelMedium = labelMedium.copy(fontWeight = FontWeight.Normal, fontSize = 12.sp, letterSpacing = 0.sp),
        labelSmall = labelSmall.copy(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp),
    )
}

val LocalTones = staticCompositionLocalOf { LightTones }

/**
 * 图表分类色：只有蓝 / 绿 / 琥珀 / 灰四支，第 5 类起回到第一支压一半透明度。
 * 分类再多也还是这四支，不为了「区分度」去调新的色号。
 */
@Composable
fun chartHues(): List<Color> {
    val tones = LocalTones.current
    val base = listOf(MaterialTheme.colorScheme.primary, tones.good, tones.warm, tones.faint)
    return base + base.map { it.copy(alpha = 0.45f) }
}

/**
 * [dynamic] 时用壁纸取色（Android 12 起），只替换面与强调色，语义色（绿 / 琥珀 / 红）保持固定；
 * [reading] 是正文字号 / 行距 / 字族，由外观设置提供，正文组件从 [LocalReading] 取。
 */
@Composable
fun GoRPTheme(
    dark: Boolean = isSystemInDarkTheme(),
    dynamic: Boolean = false,
    reading: Reading = Reading(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val wallpaper = dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val scheme = when {
        wallpaper && dark -> dynamicDarkColorScheme(context)
        wallpaper -> dynamicLightColorScheme(context)
        dark -> DarkScheme
        else -> LightScheme
    }
    val tones = if (!wallpaper) {
        if (dark) DarkTones else LightTones
    } else {
        Tones(
            page = scheme.surface,
            raised = scheme.surfaceContainer,
            rule = scheme.outlineVariant,
            faint = scheme.onSurfaceVariant,
            tint = scheme.primaryContainer,
            good = if (dark) Hue.GoodDark else Hue.Good,
            warm = if (dark) Hue.WarmDark else Hue.Warm,
        )
    }
    CompositionLocalProvider(LocalTones provides tones, LocalCraft provides if (dark) DarkCraft else LightCraft, LocalReading provides reading) {
        MaterialTheme(
            colorScheme = scheme,
            typography = Type,
            shapes = Shapes(extraSmall = Radius.xs, small = Radius.sm, medium = Radius.md, large = Radius.lg, extraLarge = Radius.xl),
        ) {
            // 页面都是透明 Scaffold，不设的话文字默认是黑色，深色模式下看不见。
            // 一次性提示（Feedback.show）的根宿主也挂在这里，页面不用各自放 SnackbarHost。
            CompositionLocalProvider(LocalContentColor provides scheme.onSurface) { FeedbackRoot(content) }
        }
    }
}

/**
 * 页面底：手账纸——一支纯色加一层 18dp 间距的小圆点点阵。
 * 点阵只在尺寸变化或明暗切换时重算，一次 drawPoints 画完。
 */
@Composable
fun Modifier.page(): Modifier {
    val tones = LocalTones.current
    val dot = LocalCraft.current.dot
    return background(tones.page).drawWithCache {
        val step = 18.dp.toPx()
        val cols = (size.width / step).toInt() + 1
        val rows = (size.height / step).toInt() + 1
        val points = ArrayList<Offset>(cols * rows)
        for (r in 0 until rows) for (c in 0 until cols) points += Offset(c * step + step / 2, r * step + step / 2)
        onDrawBehind {
            drawPoints(points, PointMode.Points, dot, strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}

/**
 * 把一段文字切成衬线体。给「名字」用——列表里的角色名、书名、数值，不是正文。
 * 整页标题由 Typography 统一管，这里只补标题族覆盖不到的零散场合。
 */
fun TextStyle.serif(): TextStyle = copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal)
