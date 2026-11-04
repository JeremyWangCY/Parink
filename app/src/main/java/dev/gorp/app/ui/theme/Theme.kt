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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 全应用就用底下这几支颜色，界面代码里不再出现 `Color(0x…)`。
 * 要画新的东西先在这里挑，挑不出来才加，并且优先给已有的那一支换个用法（底色 / 描边 / 半透明），
 * 而不是再调一个新色号——颜色一多，深浅两套主题就要各自维护一遍，对比度也会失控。
 *
 * 分工：
 * - 蓝：唯一的强调色。发送键、开关开态、链接、选中态文字、图表第一支。深浅两套各一支，
 *   白底与浅蓝底上的对比度都过 AA（浅色 5.3:1 / 4.6:1，深色 6.4:1 / 5.3:1）。
 * - 浅蓝：蓝的淡底。用户气泡、选中胶囊、引用块、缩略图占位都用它，不再另配「气泡色」。
 * - 绿 / 琥珀 / 红：只表达对错与分类。绿=正文里加进来的行、通过的项；琥珀=图表第三支；
 *   红=错误，连同它的淡底与深字一起，成套出现。
 * - 灰三阶：页面 / 浮起面 / 发丝线。发丝线同时充当输入框描边，不再单设 outline。
 * - 墨两阶：正文与次要文字。次要文字在页面、浮起面、浅蓝底三种底上都过 AA。
 */
private object Hue {
    // 浅色
    val Blue = Color(0xFF3D5AF1)
    val BlueWash = Color(0xFFE8EFFF)
    val Ink = Color(0xFF262626)
    val Muted = Color(0xFF5F6168)
    val Line = Color(0xFFDFE1E7)
    val Raised = Color(0xFFF3F4F6)
    val Good = Color(0xFF1D7A50)
    val Warm = Color(0xFFC57F1E)
    val Bad = Color(0xFFDC2626)
    val BadWash = Color(0xFFFEE2E2)
    val OnBadWash = Color(0xFF7F1D1D)

    // 深色：同一批角色，各自换一支。
    val PageDark = Color(0xFF292A2D)
    val RaisedDark = Color(0xFF404045)
    val LineDark = Color(0xFF45464C)
    val InkDark = Color(0xFFE8E8EA)
    val MutedDark = Color(0xFFACAFB8)
    val BlueDark = Color(0xFF93A8FF)
    val OnBlueDark = Color(0xFF1A2140)
    val BlueWashDark = Color(0xFF2C3555)
    val GoodDark = Color(0xFF4ECB8E)
    val WarmDark = Color(0xFFE8B45C)
    val BadDark = Color(0xFFF87171)
    val BadWashDark = Color(0xFF4A2523)
    val OnBadWashDark = Color(0xFFFDE2E2)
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
    page = Color(0xFFFFFFFF),
    raised = Hue.Raised,
    rule = Hue.Line,
    // #6B6E75 与 #5F6168 原本是两支几乎一样的灰，合成一支：在三种底上都有 5.4:1 以上。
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

// 只用这几支色铺满 Material 的槽位；其余槽位一律指向最近的那一支，不另调色。
internal val LightScheme = lightColorScheme(
    primary = Hue.Blue,
    onPrimary = Color.White,
    primaryContainer = Hue.BlueWash,
    onPrimaryContainer = Hue.Blue,
    secondary = Hue.Muted,
    onSecondary = Color.White,
    secondaryContainer = Hue.Raised,
    onSecondaryContainer = Hue.Ink,
    tertiary = Hue.Good,
    onTertiary = Color.White,
    background = Color.White,
    onBackground = Hue.Ink,
    surface = Color.White,
    onSurface = Hue.Ink,
    surfaceVariant = Hue.Raised,
    onSurfaceVariant = Hue.Muted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Hue.Raised,
    surfaceContainer = Hue.Raised,
    surfaceContainerHigh = Hue.Raised,
    surfaceContainerHighest = Hue.Raised,
    surfaceDim = Hue.Raised,
    surfaceBright = Color.White,
    outline = Hue.Line,
    outlineVariant = Hue.Line,
    error = Hue.Bad,
    onError = Color.White,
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
    secondaryContainer = Hue.RaisedDark,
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
    surfaceContainerHighest = Hue.RaisedDark,
    surfaceDim = Hue.PageDark,
    surfaceBright = Hue.RaisedDark,
    outline = Hue.LineDark,
    outlineVariant = Hue.LineDark,
    error = Hue.BadDark,
    onError = Hue.PageDark,
    errorContainer = Hue.BadWashDark,
    onErrorContainer = Hue.OnBadWashDark,
)

/** 圆角五档：xs 6 / sm 10 / md 14 / lg 20 / xl 28；胶囊用 CircleShape。 */
object Radius {
    val xs = RoundedCornerShape(6.dp)
    val sm = RoundedCornerShape(10.dp)
    val md = RoundedCornerShape(14.dp)
    val lg = RoundedCornerShape(20.dp)
    val xl = RoundedCornerShape(28.dp)
}

// 中文系统字体通常只有 400 / 600 两档：层级靠字号和颜色拉开，粗体只给标题和按钮。
// 中文不加字距：M3 默认给 label/body 的 0.1–0.5sp 会把汉字撑散。
private val Type = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 32.sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 28.sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 24.sp, letterSpacing = 0.sp),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 27.sp, letterSpacing = 0.2.sp),
        bodyMedium = bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 0.sp),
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
            CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
        }
    }
}

/** 页面底：一支纯色。不做渐变——深浅两套本来就是同色渐变，壁纸取色时那点渐变也看不出来。 */
@Composable
fun Modifier.page(): Modifier = background(LocalTones.current.page)
