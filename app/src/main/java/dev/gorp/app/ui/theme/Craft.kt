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
 * 手账零件的颜色：点阵底、阴影底色。
 * 没有标签五色、胶带、相纸色：全站只有一个强调色，标签和卡片都是暖色中性。
 */
@Immutable
data class Craft(
    /** 点阵底的圆点。 */
    val dot: Color,
    /** 阴影的染色（暖棕，不是纯黑）。 */
    val shadow: Color,
    /** 图标的第二色色板（只给图标用，见 [IconHues]）。 */
    val icons: IconHues,
)

/**
 * 图标的第二色色板：六个低到中饱和度的暖调色，每个图标最多用其中几个、面积只占 20–30%，不渐变、不整图填充。
 * 这是全站唯一允许「多色」的地方：界面控件和文字仍然只有一个强调色（见 [Tones.accent]），选中 / 强调状态也仍用它。
 * 语义对应：赭红=删除 / 失败 / 书签；鼠尾草=添加 / 选中 / 完成；蜜桃=输出 / 创作 / 人；天蓝灰=输入 / 数据 / 链接；奶油黄=搜索 / 保存 / 图（只做底色块，不做描边）；暖灰=设置 / 更多 / 系统。
 * 单测钉住：只有这六个、饱和度不超过 0.6、只能被图标代码引用（DesignRulesTest）。
 */
@Immutable
data class IconHues(
    val red: Color,
    val sage: Color,
    val peach: Color,
    val sky: Color,
    val butter: Color,
    val gray: Color,
) {
    fun of(key: String): Color = when (key) {
        "red" -> red
        "sage" -> sage
        "peach" -> peach
        "sky" -> sky
        "butter" -> butter
        "gray" -> gray
        else -> error("没有这个图标色：$key")
    }

    val all: List<Color> get() = listOf(red, sage, peach, sky, butter, gray)
}

internal val LightCraft = Craft(
    dot = Color(0x29785F3C),
    shadow = Color(0xFF50391A),
    icons = IconHues(
        red = Color(0xFFA9604A),
        sage = Color(0xFF7FA06A),
        peach = Color(0xFFE39B6F),
        sky = Color(0xFF6F96B0),
        butter = Color(0xFFF1D486),
        gray = Color(0xFFAFA28D),
    ),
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
    val strong = level >= 2
    val alpha = if (strong) 0.35f else 0.14f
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
