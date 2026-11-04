package dev.gorp.app.ui.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * DeepSeek 式配色：浅色是纯白页面、#4D6BFE 亮蓝、浅蓝用户气泡、浅灰输入框；深色是炭灰页面配同一支蓝。
 * 强调色只给发送键、开关的开启态、链接、进度；其余全靠灰阶分层。手工指定每个槽位，不走 fromSeed。
 */
@Immutable
data class Tones(
    val pageTop: Color,
    val pageBottom: Color,
    /** 用户气泡。 */
    val bubble: Color,
    /** 浮起的面：输入框、卡片、设置分组。 */
    val raised: Color,
    /** 发丝线。 */
    val rule: Color,
    val faint: Color,
    /** 抽屉、侧栏的底色，比页面略深。 */
    val side: Color,
    /** 开着的胶囊开关：浅蓝底、蓝字。 */
    val chipOn: Color,
)

private val LightTones = Tones(
    pageTop = Color(0xFFFFFFFF),
    pageBottom = Color(0xFFFFFFFF),
    bubble = Color(0xFFEFF6FF),
    raised = Color(0xFFF3F4F6),
    rule = Color(0xFFE8E9EC),
    // 次要文字要过 AA：原来的 #8B8E96 在灰卡片上只有 2.9:1，时间戳和小字几乎看不清。
    faint = Color(0xFF6B6E75),
    side = Color(0xFFF9FAFB),
    chipOn = Color(0xFFDBEAFE),
)

private val DarkTones = Tones(
    pageTop = Color(0xFF292A2D),
    pageBottom = Color(0xFF292A2D),
    bubble = Color(0xFF414158),
    raised = Color(0xFF404045),
    rule = Color(0xFF3C3D42),
    // 深色下 faint 常用在 raised 卡片上，原来的 #9C9DA3 只有 3.8:1，抬到 4.6:1。
    faint = Color(0xFFACAFB8),
    side = Color(0xFF212327),
    chipOn = Color(0xFF2F3A63),
)

private val Light = lightColorScheme(
    primary = Color(0xFF4D6BFE),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF52525B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF3F4F6),
    onSecondaryContainer = Color(0xFF262626),
    background = Color.White,
    onBackground = Color(0xFF262626),
    surface = Color.White,
    onSurface = Color(0xFF262626),
    surfaceVariant = Color(0xFFF3F4F6),
    onSurfaceVariant = Color(0xFF5F6168),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF9FAFB),
    surfaceContainer = Color(0xFFF5F6F8),
    surfaceContainerHigh = Color(0xFFF3F4F6),
    surfaceContainerHighest = Color(0xFFE9EAED),
    outline = Color(0xFFB4B6BC),
    outlineVariant = Color(0xFFE8E9EC),
    error = Color(0xFFDC2626),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF6D86FF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF2F3A63),
    onPrimaryContainer = Color(0xFFDBE3FF),
    secondary = Color(0xFFB8BAC2),
    onSecondary = Color(0xFF1E1F22),
    secondaryContainer = Color(0xFF404045),
    onSecondaryContainer = Color(0xFFE8E8EA),
    background = Color(0xFF292A2D),
    onBackground = Color(0xFFE8E8EA),
    surface = Color(0xFF292A2D),
    onSurface = Color(0xFFE8E8EA),
    surfaceVariant = Color(0xFF404045),
    onSurfaceVariant = Color(0xFFB8BAC2),
    surfaceContainerLowest = Color(0xFF1E1F22),
    surfaceContainerLow = Color(0xFF2E2F33),
    surfaceContainer = Color(0xFF333438),
    surfaceContainerHigh = Color(0xFF3A3B40),
    surfaceContainerHighest = Color(0xFF45464C),
    outline = Color(0xFF6E7077),
    outlineVariant = Color(0xFF3C3D42),
    error = Color(0xFFF87171),
    errorContainer = Color(0xFF4A2523),
    onErrorContainer = Color(0xFFFDE2E2),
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
 * [dynamic] 时用壁纸取色（Android 12 起），页面和描边从取到的配色里推出来；否则用手调的雾蓝。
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
        dark -> Dark
        else -> Light
    }
    val tones = when {
        !wallpaper -> if (dark) DarkTones else LightTones
        else -> Tones(
            pageTop = scheme.surfaceContainerLow,
            pageBottom = scheme.surface,
            bubble = scheme.secondaryContainer,
            raised = if (dark) scheme.surfaceContainer else scheme.surfaceContainerLowest,
            rule = scheme.outlineVariant,
            faint = scheme.onSurfaceVariant,
            side = scheme.surfaceContainerLow,
            chipOn = scheme.primaryContainer,
        )
    }
    CompositionLocalProvider(LocalTones provides tones, LocalReading provides reading) {
        MaterialTheme(
            colorScheme = scheme,
            typography = Type,
            shapes = Shapes(extraSmall = Radius.xs, small = Radius.sm, medium = Radius.md, large = Radius.lg, extraLarge = Radius.xl),
        ) {
            // 页面都是透明 Scaffold，不设的话文字默认是黑色，深色模式下看不见。
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides scheme.onSurface, content = content)
        }
    }
}

/** 页面底：纯色（壁纸取色时是极淡的竖向渐变）。 */
@Composable
fun Modifier.page(): Modifier {
    val tones = LocalTones.current
    return background(Brush.verticalGradient(listOf(tones.pageTop, tones.pageBottom)))
}
