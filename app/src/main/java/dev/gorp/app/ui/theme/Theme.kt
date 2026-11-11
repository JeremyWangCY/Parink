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
 * 手札：暖灰点阵手账纸，深色是「台灯夜读」暖棕黑底。
 *
 * 全站颜色只有一条规矩：**一个强调色**（浅色赭红陶土 / 深色琥珀），只给主操作按钮（保存、发送、生成、确认）；
 * 其余文字、底、线、选中态、标签、开关、进度一律是偏暖的中性色：
 * - 页（点阵底）/ 纸（卡片，比页亮一档）/ 线：三层；
 * - mark：中性的「墨」，选中项、开关开态、进度、链接这类需要强调但不是主操作的地方（scheme.primary 就是它）；
 * - tint：中性淡底，选中胶囊、引用块、标签；
 * - 危险操作不另起高饱和色：用强调色再深一档（浅色）或琥珀再沉一档（深色）加文案区分。
 * 次要文字在页、纸、淡底三种背景上都过 AA（PaletteTest 钉住）。
 */
private object Hue {
    // 浅色
    val Paper = Color(0xFFF1EBDD)
    val Leaf = Color(0xFFF8F4EA)
    val Accent = Color(0xFF9E4B2D)
    val OnAccent = Color(0xFFFFF8EF)
    val Mark = Color(0xFF4A3F33)
    val OnMark = Color(0xFFF8F4EA)
    val Wash = Color(0xFFE7DECB)
    val Ink = Color(0xFF3A322A)
    val Muted = Color(0xFF675C4C)
    val Line = Color(0xFFDDD3BF)
    val Good = Color(0xFF5F5644)
    val Warm = Color(0xFF8A7A5E)
    val Bad = Color(0xFF7C3720)
    val BadWash = Color(0xFFEFDED3)
    val OnBadWash = Color(0xFF5A2412)

    // 深色：台灯夜读。
    val PageDark = Color(0xFF231B15)
    val RaisedDark = Color(0xFF2A211A)
    val LineDark = Color(0xFF40332A)
    val InkDark = Color(0xFFEDE0CC)
    val MutedDark = Color(0xFFB8A78F)
    val AccentDark = Color(0xFFE9A94F)
    val OnAccentDark = Color(0xFF2A1C08)
    val MarkDark = Color(0xFFE2D5BE)
    val OnMarkDark = Color(0xFF231B15)
    val WashDark = Color(0xFF3A2F26)
    val GoodDark = Color(0xFFCDBFA6)
    val WarmDark = Color(0xFF9C8B6E)
    val BadDark = Color(0xFFD98A55)
    val OnBadDark = Color(0xFF2A1C08)
    val BadWashDark = Color(0xFF4A3226)
    val OnBadWashDark = Color(0xFFF5DCC8)
}

/**
 * Material 槽位之外，界面真正会用到的面与文字色。深浅两套都从这里取，组件不自己定颜色。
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
    /** 中性淡底：选中胶囊、引用块、标签、用户气泡。 */
    val tint: Color,
    /** 中性偏绿的深褐：加进来的行、通过的项。 */
    val good: Color,
    /** 图表分类色之一。 */
    val warm: Color,
    /** 唯一的强调色：只用于主操作按钮的底。 */
    val accent: Color,
    /** 强调色底上的字。 */
    val onAccent: Color,
)

internal val LightTones = Tones(
    page = Hue.Paper,
    raised = Hue.Leaf,
    rule = Hue.Line,
    faint = Hue.Muted,
    tint = Hue.Wash,
    good = Hue.Good,
    warm = Hue.Warm,
    accent = Hue.Accent,
    onAccent = Hue.OnAccent,
)

internal val DarkTones = Tones(
    page = Hue.PageDark,
    raised = Hue.RaisedDark,
    rule = Hue.LineDark,
    faint = Hue.MutedDark,
    tint = Hue.WashDark,
    good = Hue.GoodDark,
    warm = Hue.WarmDark,
    accent = Hue.AccentDark,
    onAccent = Hue.OnAccentDark,
)

/**
 * 当前是不是深色那一套。发丝线在纸上够看，在黑上只有 1.6:1，圆形/胶囊描边这种贴着字的线要另给透明度。
 */
internal val Tones.isDark: Boolean get() = page.luminance() < 0.2f

// scheme.primary 是中性的 mark，不是强调色：开关、进度、选中态、文字按钮都自动是中性色。
// 主操作按钮显式用 [accentButton]。其余槽位一律指向最近的那一支，不另调色。
internal val LightScheme = lightColorScheme(
    primary = Hue.Mark,
    onPrimary = Hue.OnMark,
    primaryContainer = Hue.Wash,
    onPrimaryContainer = Hue.Ink,
    secondary = Hue.Muted,
    onSecondary = Hue.OnMark,
    secondaryContainer = Hue.Line,
    onSecondaryContainer = Hue.Ink,
    tertiary = Hue.Good,
    onTertiary = Hue.OnMark,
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
    primary = Hue.MarkDark,
    onPrimary = Hue.OnMarkDark,
    primaryContainer = Hue.WashDark,
    onPrimaryContainer = Hue.InkDark,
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
    onError = Hue.OnBadDark,
    errorContainer = Hue.BadWashDark,
    onErrorContainer = Hue.OnBadWashDark,
)

/** 主操作按钮的颜色：全站唯一用到强调色的地方。 */
@Composable
fun accentButton() = androidx.compose.material3.ButtonDefaults.buttonColors(
    containerColor = LocalTones.current.accent,
    contentColor = LocalTones.current.onAccent,
    disabledContainerColor = LocalTones.current.accent.copy(alpha = 0.4f),
    disabledContentColor = LocalTones.current.onAccent.copy(alpha = 0.8f),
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
 * 字号只有四档，页面里不再写 `NN.sp`：大数字 / 标题 / 正文 / 辅助文字。相邻两档差 ≥3sp，一眼分主次。
 * 正文（阅读）字号由 [Reading] 的用户设置决定，不在此列。
 */
object FontScale {
    val Num = 28.sp
    val NumLine = 36.sp
    val Title = 20.sp
    val TitleLine = 28.sp
    val Body = 15.sp
    val BodyLine = 22.sp
    val Caption = 12.sp
    val CaptionLine = 17.sp
}

/**
 * 标题一律宋体衬线加粗，界面小字用无衬线。没有手写体、斜体、全大写：层级只靠四档字号和粗细。
 * 系统没装衬线中文字体时 FontFamily.Serif 会退回默认字族，版面不会坏。
 */
private val Serif = FontFamily.Serif

// 中文不加字距：M3 默认给 label/body 的 0.1–0.5sp 会把汉字撑散。
// 十五个样式只落在四档上：display/headline(大) → Num；titleLarge/Medium、headlineSmall → Title；
// titleSmall、body*、labelLarge → Body；bodySmall、labelMedium/Small → Caption。
private val Type = Typography().run {
    copy(
        displaySmall = displaySmall.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = FontScale.Num, lineHeight = FontScale.NumLine, letterSpacing = 0.sp),
        headlineLarge = headlineLarge.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = FontScale.Num, lineHeight = FontScale.NumLine, letterSpacing = 0.sp),
        headlineMedium = headlineMedium.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = FontScale.Num, lineHeight = FontScale.NumLine, letterSpacing = 0.sp),
        headlineSmall = headlineSmall.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = FontScale.Title, lineHeight = FontScale.TitleLine, letterSpacing = 0.sp),
        titleLarge = titleLarge.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = FontScale.Title, lineHeight = FontScale.TitleLine, letterSpacing = 0.sp),
        titleMedium = titleMedium.copy(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = FontScale.Title, lineHeight = FontScale.TitleLine, letterSpacing = 0.sp),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.Medium, fontSize = FontScale.Body, lineHeight = FontScale.BodyLine, letterSpacing = 0.sp),
        bodyLarge = TextStyle(fontSize = FontScale.Body, lineHeight = FontScale.BodyLine, letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(fontSize = FontScale.Body, lineHeight = FontScale.BodyLine, letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(fontSize = FontScale.Caption, lineHeight = FontScale.CaptionLine, letterSpacing = 0.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.Medium, fontSize = FontScale.Body, lineHeight = FontScale.BodyLine, letterSpacing = 0.sp),
        labelMedium = labelMedium.copy(fontWeight = FontWeight.Normal, fontSize = FontScale.Caption, lineHeight = FontScale.CaptionLine, letterSpacing = 0.sp),
        labelSmall = labelSmall.copy(fontWeight = FontWeight.Normal, fontSize = FontScale.Caption, lineHeight = FontScale.CaptionLine, letterSpacing = 0.sp),
    )
}

val LocalTones = staticCompositionLocalOf { LightTones }

/**
 * 图表分类色：墨 / 深褐 / 驼 / 灰四支暖中性色，第 5 类起回到第一支压一半透明度。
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
            accent = if (dark) Hue.AccentDark else Hue.Accent,
            onAccent = if (dark) Hue.OnAccentDark else Hue.OnAccent,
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
