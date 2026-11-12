package dev.gorp.app.ui.theme

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * 全 App 用的图标：和 Material 的 Icon 签名一样（所以调用点只换 import），区别在于认得 [GoRPIcons]：
 * 墨线层照旧按 [tint] 着色，再把图标自带的第二色小块（[Glyph.hue]，色板见 [IconHues]）叠在墨线下面。
 *
 * 灰态：[tint] 不是不透明的（禁用、半透明的次要图标）时，第二色层一起去色并跟着降透明度——
 * 禁用的东西不该还花着。含义不靠颜色分：每个图标的形状本身已经能认（颜色只是性格）。
 * 不是 [GoRPIcons] 的图标（没有第二色层）原样交给 Material 的 Icon。
 */
@Composable
fun Icon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    val hue = Glyph.of(imageVector)?.hue
    if (hue == null) {
        androidx.compose.material3.Icon(imageVector, contentDescription, modifier, tint)
        return
    }
    val muted = tint.alpha < 0.99f
    val gray = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }
    // 默认 24dp；调用方给了 size 就用调用方的（先写的 size 赢）。
    Box(modifier.size(24.dp).semantics { if (contentDescription != null) this.contentDescription = contentDescription }) {
        Image(
            rememberVectorPainter(hue), contentDescription = null, modifier = Modifier.fillMaxSize(),
            colorFilter = if (muted) gray else null,
            alpha = if (muted) tint.alpha else 1f,
        )
        androidx.compose.material3.Icon(imageVector, contentDescription = null, modifier = Modifier.fillMaxSize(), tint = tint)
    }
}
