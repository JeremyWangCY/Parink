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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 底色是纸，字是墨，强调色是钢笔的蓝黑墨水。
 *
 * 这是个写字的应用，界面就该像一本印出来的书，而不是一块发光的仪表盘：纸不用纯白（纯白在手机上
 * 发青、扎眼），用带一点暖的米白；强调色不用品牌蓝（#3D5AF1 那种电光蓝属于 SaaS），用钢笔蓝黑，
 * 沉得下去、和纸配得上，且不跟语义色（绿 / 琥珀 / 红）抢。
 *
 * 分工：
 * - 墨蓝：唯一的强调色。发送键、开关开态、链接、选中态、图表第一支。浅色 10.2:1 / 深色 9.6:1。
 * - 墨蓝淡底：用户气泡、选中胶囊、引用块、缩略图占位。不再另配「气泡色」。
 * - 绿 / 琥珀 / 红：只表达对错与分类，不参与装饰。
 * - 纸 / 叶（更亮的一张纸）/ 发丝线：三层。卡片比页面亮一档，像纸叠在纸上，不用阴影。
 * - 墨两阶：正文与次要文字。次要文字在纸、叶两种底上都过 AA。
 */
private object Hue {
    // 浅色
    val Paper = Color(0xFFF6F4EF)
    val Leaf = Color(0xFFFFFEFA)
    val Blue = Color(0xFF24405C)
    val BlueWash = Color(0xFFE4EAF0)
    val Ink = Color(0xFF1A1917)
    val Muted = Color(0xFF67614F)
    val Line = Color(0xFFE2DCD0)
    val Good = Color(0xFF2A6A4A)
    val Warm = Color(0xFF8F6A22)
    val Bad = Color(0xFFA6322A)
    val BadWash = Color(0xFFF7E3DF)
    val OnBadWash = Color(0xFF6E1D18)

    // 深色：同一批角色，各自换一支。
    val PageDark = Color(0xFF17181A)
    val RaisedDark = Color(0xFF232528)
    val LineDark = Color(0xFF373A3E)
    val InkDark = Color(0xFFE9E6DF)
    val MutedDark = Color(0xFFA5A196)
    val BlueDark = Color(0xFFA6C2DA)
    val OnBlueDark = Color(0xFF14212C)
    val BlueWashDark = Color(0xFF26333F)
    val GoodDark = Color(0xFF6FBF97)
    val WarmDark = Color(0xFFD9B268)
    val BadDark = Color(0xFFE89184)
    val BadWashDark = Color(0xFF3A211D)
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
    /** 蓝的淡底：用户气泡、选中胶囊、引用块。 */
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
    tint = Hue.BlueWash,
    good = Hue.Good,
    warm = Hue.Warm,
)

internal val DarkTones = Tones(
    page = Hue.PageDark,
    raised = Hue.RaisedDark,
    rule = Hue.LineDark,
    faint = Hue.MutedDark,
    tint = Hue.BlueWashDark,
    good = Hue.GoodDark,
    warm = Hue.WarmDark,
)

/**
 * 当前是不是深色那一套。发丝线在纸上够看，在黑上只有 1.6:1，圆形/胶囊描边这种贴着字的线要另给透明度。
 */
internal val Tones.isDark: Boolean get() = page.luminance() < 0.2f

// 只用这几支色铺满 Material 的槽位；其余槽位一律指向最近的那一支，不另调色。
internal val LightScheme = lightColorScheme(
    primary = Hue.Blue,
    onPrimary = Hue.Leaf,
    primaryContainer = Hue.BlueWash,
    onPrimaryContainer = Hue.Blue,
    secondary = Hue.Muted,
    onSecondary = Hue.Leaf,
    secondaryContainer = Hue.Line,
    onSecondaryContainer = Hue.Ink,
    tertiary = Hue.Good,
    onTertiary = Hue.Leaf,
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
    onError = Hue.Leaf,
    errorContainer = Hue.BadWash,
    onErrorContainer = Hue.OnBadWash,
)

internal val DarkScheme = darkColorScheme(
    primary = Hue.BlueDark,
    onPrimary = Hue.OnBlueDark,
    primaryContainer = Hue.BlueWashDark,
    onPrimaryContainer = Hue.BlueDark,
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
 * 圆角五档：xs 3 / sm 6 / md 10 / lg 16 / xl 24。
 *
 * 比 M3 默认小一档，是刻意的：这是印刷品的切边，不是 App 的胶囊。小圆角让成块的封面、面板看起来像
 * 「贴上去的一张纸」，跟胶囊按钮、圆形图标并置时才有方圆对比；全都 14dp 的圆角是默认值的样子。
 */
object Radius {
    val xs = RoundedCornerShape(3.dp)
    val sm = RoundedCornerShape(6.dp)
    val md = RoundedCornerShape(10.dp)
    val lg = RoundedCornerShape(16.dp)
    val xl = RoundedCornerShape(24.dp)
}

/**
 * 标题一律衬线，正文一律无衬线。
 *
 * 这是编辑设计里最省力也最有效的一招：中文的宋体自带「书」的语义，和正文的黑体放在一起，
 * 层级不用靠加粗、加色、加框就能拉开。只给 ≥17sp 的标题用衬线——宋体在小字号会糊成一团。
 * 系统没装衬线中文字体时 FontFamily.Serif 会退回默认字族，版面不会坏，只是少了那点书卷气。
 */
private val Serif = FontFamily.Serif

// 中文系统字体通常只有 400 / 600 两档：层级靠字号和颜色拉开，粗体只给标题和按钮。
// 中文不加字距：M3 默认给 label/body 的 0.1–0.5sp 会把汉字撑散。
private val Type = Typography().run {
    copy(
        displaySmall = displaySmall.copy(fontFamily = Serif, fontWeight = FontWeight.Normal, fontSize = 36.sp, lineHeight = 44.sp),
        headlineLarge = headlineLarge.copy(fontFamily = Serif, fontWeight = FontWeight.Normal, fontSize = 32.sp, lineHeight = 40.sp),
        headlineMedium = headlineMedium.copy(fontFamily = Serif, fontWeight = FontWeight.Normal, fontSize = 28.sp, lineHeight = 36.sp),
        headlineSmall = headlineSmall.copy(fontFamily = Serif, fontWeight = FontWeight.Normal, fontSize = 24.sp, lineHeight = 32.sp),
        titleLarge = titleLarge.copy(fontFamily = Serif, fontWeight = FontWeight.Normal, fontSize = 22.sp, lineHeight = 30.sp),
        titleMedium = titleMedium.copy(fontFamily = Serif, fontWeight = FontWeight.Normal, fontSize = 18.sp, lineHeight = 26.sp, letterSpacing = 0.sp),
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
    CompositionLocalProvider(LocalTones provides tones, LocalReading provides reading) {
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

/** 页面底：一支纯色。不做渐变——深浅两套本来就是同色渐变，壁纸取色时那点渐变也看不出来。 */
@Composable
fun Modifier.page(): Modifier = background(LocalTones.current.page)

/**
 * 把一段文字切成衬线体。给「名字」用——列表里的角色名、书名、数值，不是正文。
 * 整页标题由 Typography 统一管，这里只补标题族覆盖不到的零散场合。
 */
fun TextStyle.serif(): TextStyle = copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal)
