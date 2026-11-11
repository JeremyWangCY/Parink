package dev.gorp.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 一对柔和标签色：底与字。 */
@Immutable
data class Label(val bg: Color, val ink: Color)

/** 五种标签色：鼠尾草绿 / 蜜桃 / 天蓝 / 丁香紫 / 奶油黄。 */
enum class LabelTone { Sage, Peach, Sky, Lilac, Butter }

/**
 * 手账零件的颜色：标签五色、胶带、点阵、阴影底色、相纸。
 * 和 [Tones] 一样深浅各一套，组件只从这里取，不自己写色号。
 */
@Immutable
data class Craft(
    val sage: Label,
    val peach: Label,
    val sky: Label,
    val lilac: Label,
    val butter: Label,
    /** 纸胶带：半透明赭 / 琥珀。 */
    val tape: Color,
    /** 点阵底的圆点。 */
    val dot: Color,
    /** 软阴影的染色（暖棕，不是纯黑）。 */
    val shadow: Color,
    /** 宝丽来相纸的白边。 */
    val photo: Color,
) {
    fun label(tone: LabelTone): Label = when (tone) {
        LabelTone.Sage -> sage
        LabelTone.Peach -> peach
        LabelTone.Sky -> sky
        LabelTone.Lilac -> lilac
        LabelTone.Butter -> butter
    }

    /** 按文字稳定地挑一种标签色，同一个标签永远是同一种颜色。 */
    fun labelFor(text: String): LabelTone = LabelTone.entries[(text.hashCode() and 0x7fffffff) % LabelTone.entries.size]
}

internal val LightCraft = Craft(
    sage = Label(Color(0xFFD5E0C8), Color(0xFF3F5434)),
    peach = Label(Color(0xFFF6D9C4), Color(0xFF7E4122)),
    sky = Label(Color(0xFFCFE1EA), Color(0xFF2F566B)),
    lilac = Label(Color(0xFFE1D8EC), Color(0xFF55437A)),
    butter = Label(Color(0xFFF4E6B4), Color(0xFF6B5718)),
    tape = Color(0x8CD98A5F),
    dot = Color(0x29785F3C),
    shadow = Color(0xFF50391A),
    photo = Color(0xFFFFFDF7),
)

internal val DarkCraft = Craft(
    sage = Label(Color(0xFF33402B), Color(0xFFB9D3A6)),
    peach = Label(Color(0xFF4D3223), Color(0xFFF1C3A2)),
    sky = Label(Color(0xFF2A3D49), Color(0xFFA8CFE3)),
    lilac = Label(Color(0xFF3D3250), Color(0xFFCDBDE8)),
    butter = Label(Color(0xFF4B4020), Color(0xFFF0DC8E)),
    tape = Color(0x66E9A94F),
    dot = Color(0x12FFDCAA),
    shadow = Color(0xFF000000),
    photo = Color(0xFF3A2E24),
)

val LocalCraft = staticCompositionLocalOf { LightCraft }

/** 圆润软阴影：两档。1 = 卡片，2 = 弹层 / 抽屉。阴影带暖棕染色，深色里更深。 */
@Composable
fun Modifier.softShadow(shape: Shape, level: Int = 1): Modifier {
    val tint = LocalCraft.current.shadow
    val dark = LocalTones.current.isDark
    val alpha = if (dark) 0.6f else 0.3f
    return shadow(
        elevation = if (level >= 2) 14.dp else 4.dp,
        shape = shape,
        ambientColor = tint.copy(alpha = alpha),
        spotColor = tint.copy(alpha = alpha),
    )
}

/** 纸胶带贴的位置：居中、偏左、偏右。 */
enum class TapeSpot { Center, Left, Right }

/**
 * 顶边斜纹纸胶带：压在内容上沿，略斜。纯绘制，不占布局。
 * [spot] 轮换着用，一列卡片上不会贴在同一个位置。
 */
fun Modifier.tape(color: Color, spot: TapeSpot = TapeSpot.Center, width: Dp = 54.dp, height: Dp = 16.dp): Modifier =
    drawWithContent {
        drawContent()
        val w = width.toPx()
        val h = height.toPx()
        val x = when (spot) {
            TapeSpot.Center -> (size.width - w) / 2
            TapeSpot.Left -> 22.dp.toPx()
            TapeSpot.Right -> size.width - w - 18.dp.toPx()
        }
        val angle = when (spot) {
            TapeSpot.Center -> -2f
            TapeSpot.Left -> 3f
            TapeSpot.Right -> -4f
        }
        rotate(angle, pivot = Offset(x + w / 2, -h / 2 + h / 2)) {
            val top = -7.dp.toPx()
            drawRoundRect(color, Offset(x, top), Size(w, h), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
            // 斜纹：每 8dp 一道浅线。
            val stripe = Color.White.copy(alpha = 0.28f)
            var sx = x - h
            while (sx < x + w) {
                val x0 = sx.coerceIn(x, x + w)
                val x1 = (sx + h).coerceIn(x, x + w)
                if (x1 > x0) drawLine(stripe, Offset(x0, top + h), Offset(x1, top), strokeWidth = 1.5.dp.toPx())
                sx += 8.dp.toPx()
            }
        }
    }

/** 轻微歪放：按序号交替 −0.35° / +0.3°。 */
fun Modifier.tilt(index: Int, degrees: Float = 0.35f): Modifier =
    graphicsLayer { rotationZ = if (index % 2 == 0) -degrees else degrees * 0.85f }

/** 小标签：圆角 7 的柔和色块，字 11sp。 */
@Composable
fun TagPill(text: String, tone: LabelTone, modifier: Modifier = Modifier) {
    val label = LocalCraft.current.label(tone)
    Text(
        text,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 19.sp),
        color = label.ink,
        maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(7.dp)).background(label.bg).padding(horizontal = 8.dp),
    )
}

/** 贴纸徽章（「连载中」）：奶油黄小胶囊、手写体、歪 8°，描一圈纸色边。 */
@Composable
fun Sticker(text: String, modifier: Modifier = Modifier) {
    val craft = LocalCraft.current
    val ring = LocalTones.current.raised
    Text(
        text,
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = Hand, fontSize = 12.sp),
        color = craft.butter.ink,
        maxLines = 1,
        modifier = modifier
            .graphicsLayer { rotationZ = 8f }
            .softShadow(CircleShape)
            .background(ring, CircleShape)
            .padding(2.dp)
            .background(craft.butter.bg, CircleShape)
            .padding(horizontal = 9.dp, vertical = 1.dp),
    )
}
