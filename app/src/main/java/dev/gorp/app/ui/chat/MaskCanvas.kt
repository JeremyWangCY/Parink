package dev.gorp.app.ui.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Undo
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.gorp.app.ui.settings.InlineSegments
import dev.gorp.app.ui.theme.FullScreenDialogWindow
import dev.gorp.app.ui.theme.fullScreenNavigationPadding
import dev.gorp.app.ui.theme.fullScreenStatusPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 局部重绘的画布：原图上用手指涂要改的地方，涂过的地方按提示词重画，其余保持原样。
 * 坐标按 0~1 归一化保存，落成遮罩时再乘回原图尺寸——屏幕上显示的是采样过的缩略图，和原图不是同一张。
 * 遮罩按约定是「白 = 要改」，OpenAI 那边要反过来，由 [dev.gorp.app.data.image.ImageClient] 转。
 */
@Composable
fun InpaintCanvas(file: File, onDismiss: () -> Unit, onConfirm: (mask: ByteArray, strength: Double) -> Unit) {
    var bitmap by remember(file) { mutableStateOf<ImageBitmap?>(null) }
    var ratio by remember(file) { mutableStateOf(1f) }
    var strokes by remember { mutableStateOf<List<List<Offset>>>(emptyList()) }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var brush by remember { mutableStateOf(BRUSHES[1]) }
    var strength by remember { mutableStateOf(0.55) }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(file) {
        withContext(Dispatchers.IO) {
            val decoded = decodeSampled(file, 1024)
            decoded?.let { ratio = it.width.toFloat() / it.height.toFloat(); bitmap = it.asImageBitmap() }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        FullScreenDialogWindow(Color.Black)
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            Row(
                Modifier.fillMaxWidth().fullScreenStatusPadding().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "关闭", tint = Color.White) }
                Text("局部重绘", color = Color.White, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = { strokes = strokes.dropLast(1) }, enabled = strokes.isNotEmpty()) {
                    Icon(Icons.Outlined.Undo, contentDescription = "撤销一笔", tint = if (strokes.isEmpty()) Color.White.copy(alpha = 0.3f) else Color.White)
                }
                TextButton(onClick = { strokes = emptyList() }, enabled = strokes.isNotEmpty()) {
                    Text("清空", color = if (strokes.isEmpty()) Color.White.copy(alpha = 0.3f) else Color.White)
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                val image = bitmap
                if (image == null) {
                    CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 2.dp)
                } else {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(ratio)
                            .pointerInput(brush) {
                                detectDragGestures(
                                    onDragStart = { offset -> current = listOf(offset.normalized(size.width, size.height)) },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        current = current + change.position.normalized(size.width, size.height)
                                    },
                                    onDragEnd = {
                                        if (current.isNotEmpty()) strokes = strokes + listOf(current)
                                        current = emptyList()
                                    },
                                    onDragCancel = { current = emptyList() },
                                )
                            },
                    ) {
                        androidx.compose.foundation.Image(
                            bitmap = image,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Canvas(Modifier.fillMaxSize()) {
                            val width = brush.fraction * size.width
                            (strokes + listOfNotNull(current.takeIf { it.isNotEmpty() })).forEach { points ->
                                if (points.isEmpty()) return@forEach
                                val path = Path()
                                points.forEachIndexed { index, point ->
                                    val x = point.x * size.width
                                    val y = point.y * size.height
                                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                }
                                if (points.size == 1) {
                                    drawCircle(MASK_COLOR, radius = width / 2, center = Offset(points[0].x * size.width, points[0].y * size.height))
                                } else {
                                    drawPath(path, MASK_COLOR, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
                                }
                            }
                        }
                    }
                }
            }
            Surface(color = Color.Black) {
                Column(Modifier.fillMaxWidth().fullScreenNavigationPadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InlineSegments(
                        BRUSHES.map { it to it.label },
                        brush, { brush = it }, Modifier.fillMaxWidth(), fill = true,
                    )
                    InlineSegments(
                        STRENGTHS.map { it to "${(it * 100).toInt()}%" },
                        strength, { strength = it }, Modifier.fillMaxWidth(), fill = true,
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            if (strokes.isEmpty()) "在要改的地方涂一下" else "改了 ${strokes.size} 笔",
                            color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall,
                        )
                        TextButton(
                            enabled = strokes.isNotEmpty() && !working,
                            onClick = {
                                working = true
                                scope.launch {
                                    val bytes = withContext(Dispatchers.IO) { maskOf(file, strokes, brush.fraction) }
                                    working = false
                                    if (bytes != null) {
                                        android.widget.Toast.makeText(context, "开始重绘", android.widget.Toast.LENGTH_SHORT).show()
                                        onConfirm(bytes, strength)
                                        onDismiss()
                                    } else {
                                        android.widget.Toast.makeText(context, "遮罩生成失败", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                        ) {
                            if (working) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                            else Text("开始重绘", color = if (strokes.isEmpty()) Color.White.copy(alpha = 0.3f) else Color.White)
                        }
                    }
                }
            }
        }
    }
}

/** 笔刷：屏幕宽度的比例，和遮罩上同样的比例。 */
private data class Brush(val label: String, val fraction: Float)

private val BRUSHES = listOf(Brush("细", 0.02f), Brush("中", 0.05f), Brush("粗", 0.10f))
private val STRENGTHS = listOf(0.35, 0.55, 0.75)
private val MASK_COLOR = Color(0xFFFF5252).copy(alpha = 0.45f)

private fun Offset.normalized(width: Int, height: Int) = Offset(
    (x / width.toFloat()).coerceIn(0f, 1f),
    (y / height.toFloat()).coerceIn(0f, 1f),
)

/** 采样解码：只用来显示，最长边不超过 [max]。 */
private fun decodeSampled(file: File, max: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (longest / sample > max) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()
}

/**
 * 按原图尺寸把笔画落成遮罩：白笔道是重绘区，其余是黑。返回 PNG 字节；读不到原图返回 null。
 * [fraction] 是笔宽占原图宽度的比例，和屏幕上看到的一模一样。
 */
private fun maskOf(file: File, strokes: List<List<Offset>>, fraction: Float): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0) return null
    val mask = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(mask)
    canvas.drawColor(android.graphics.Color.BLACK)
    val paint = android.graphics.Paint().apply {
        color = android.graphics.Color.WHITE
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
        strokeWidth = fraction * width
        isAntiAlias = true
    }
    strokes.forEach { points ->
        if (points.isEmpty()) return@forEach
        val path = android.graphics.Path()
        points.forEachIndexed { index, point ->
            val x = point.x * width
            val y = point.y * height
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (points.size == 1) {
            val dot = android.graphics.Paint(paint).apply { style = android.graphics.Paint.Style.FILL }
            canvas.drawCircle(points[0].x * width, points[0].y * height, fraction * width / 2, dot)
        } else {
            canvas.drawPath(path, paint)
        }
    }
    return ByteArrayOutputStream().use { stream ->
        mask.compress(Bitmap.CompressFormat.PNG, 100, stream)
        stream.toByteArray()
    }
}
