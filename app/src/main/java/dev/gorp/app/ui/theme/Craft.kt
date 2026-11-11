package dev.gorp.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * 手账零件的颜色：点阵底、阴影底色。深浅各一套。
 * 没有标签五色、胶带、相纸色：全站只有一个强调色，标签和卡片都是暖色中性。
 */
@Immutable
data class Craft(
    /** 点阵底的圆点。 */
    val dot: Color,
    /** 阴影的染色（暖棕，不是纯黑）。 */
    val shadow: Color,
)

internal val LightCraft = Craft(
    dot = Color(0x29785F3C),
    shadow = Color(0xFF50391A),
)

internal val DarkCraft = Craft(
    dot = Color(0x12FFDCAA),
    shadow = Color(0xFF000000),
)

val LocalCraft = staticCompositionLocalOf { LightCraft }

/**
 * 阴影两档。
 * - 1（默认）：卡片、气泡、输入框——只看得出轻微浮起（1.5dp，很淡）。
 * - 2：真正浮在最上层的东西（Toast、悬浮钮）。下拉菜单、弹层、抽屉用 Material 自带的重阴影，不走这里。
 * 没有发光、没有模糊。
 */
@Composable
fun Modifier.softShadow(shape: Shape, level: Int = 1): Modifier {
    val tint = LocalCraft.current.shadow
    val dark = LocalTones.current.isDark
    val strong = level >= 2
    val alpha = when {
        strong -> if (dark) 0.6f else 0.35f
        else -> if (dark) 0.35f else 0.14f
    }
    return shadow(
        elevation = if (strong) 8.dp else 1.5.dp,
        shape = shape,
        ambientColor = tint.copy(alpha = alpha),
        spotColor = tint.copy(alpha = alpha),
    )
}

/** 小标签：圆角 7 的暖灰淡底（tint），辅助字号。所有标签同一个颜色，不按内容区分色相。 */
@Composable
fun TagPill(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(7.dp)).background(LocalTones.current.tint).padding(horizontal = 8.dp, vertical = 1.dp),
    )
}
