package dev.gorp.app.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.gorp.app.ui.theme.LocalTones
import kotlin.math.roundToInt

/**
 * 长对话的楼层导航（借鉴 ElecKoi 的 TurnNavigator：一枚标记对应一次玩家输入）。
 * 贴在右边的一列短横线，最早的在上；当前看到的那一轮是主色、更长。点一下跳过去，按住上下拖能预览每一轮玩家说了什么，松手跳转。
 */
@Composable
internal fun TurnRail(turns: List<String>, current: Int, onJump: (Int) -> Unit, modifier: Modifier = Modifier) {
    if (turns.size < 2) return
    val tones = LocalTones.current
    val primary = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    var height by remember { mutableStateOf(1) }
    var hover by remember { mutableStateOf<Int?>(null) }
    val pad = with(density) { 6.dp.toPx() }
    fun at(y: Float): Int = (((y - pad) / (height - 2 * pad).coerceAtLeast(1f)) * (turns.size - 1)).roundToInt().coerceIn(0, turns.lastIndex)
    fun y(index: Int): Float = pad + (height - 2 * pad) * index / (turns.size - 1).toFloat()

    Box(modifier.fillMaxHeight().onSizeChanged { height = it.height }) {
        Canvas(
            Modifier
                .align(Alignment.CenterEnd)
                .width(22.dp)
                .fillMaxHeight()
                .pointerInput(turns.size) { detectTapGestures { onJump(at(it.y)) } }
                .pointerInput(turns.size) {
                    detectVerticalDragGestures(
                        onDragStart = { hover = at(it.y) },
                        onDragEnd = { hover?.let(onJump); hover = null },
                        onDragCancel = { hover = null },
                    ) { change, _ -> hover = at(change.position.y) }
                },
        ) {
            // 楼层太多时标记会挤成一片，按像素抽稀，当前的和悬停的总是画出来。
            val step = ((turns.size * 4.dp.toPx()) / size.height).coerceAtLeast(1f)
            var next = 0f
            turns.indices.forEach { index ->
                val focused = index == current || index == hover
                if (!focused && index < next) return@forEach
                if (!focused) next = index + step
                val length = if (focused) 14.dp.toPx() else 7.dp.toPx()
                val y = y(index)
                drawLine(
                    if (focused) primary else tones.faint.copy(alpha = 0.55f),
                    Offset(size.width - length - 4.dp.toPx(), y),
                    Offset(size.width - 4.dp.toPx(), y),
                    strokeWidth = if (focused) 3.dp.toPx() else 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }
        hover?.let { index ->
            val top = with(density) { (y(index) - 14.dp.toPx()).roundToInt() }
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 3.dp,
                modifier = Modifier.align(Alignment.TopEnd).offset { IntOffset(-with(density) { 30.dp.roundToPx() }, top) }.widthIn(max = 220.dp),
            ) {
                Text(
                    "${index + 1} · ${turns[index]}",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.background(tones.raised).padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}
