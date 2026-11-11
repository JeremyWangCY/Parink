package dev.gorp.app.ui.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.gorp.app.data.image.Record
import dev.gorp.app.ui.settings.BottomSheet
import dev.gorp.app.ui.settings.Confirm
import dev.gorp.app.ui.theme.Feedback
import dev.gorp.app.ui.theme.FeedbackHost
import dev.gorp.app.ui.theme.FullScreenDialogWindow
import dev.gorp.app.ui.theme.GoRPIcons
import dev.gorp.app.ui.theme.IconAction
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.fullScreenNavigationPadding
import dev.gorp.app.ui.theme.fullScreenStatusPadding
import dev.gorp.app.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 删除确认的两句话：写清删的是什么、不能恢复。单测会钉住，别随手改。 */
const val VIEWER_DELETE_TEXT = "删除这张图？"
const val VIEWER_DELETE_NOTE = "删除这张图，无法恢复"

private const val MAX_ZOOM = 5f
private const val DOUBLE_TAP_ZOOM = 2.5f

/**
 * 对话里点开插图的全屏查看页：图居中、双指缩放 / 拖动，顶部「1 / N」页码和关闭，可左右滑切换同一楼的多张；
 * 图下面一排四个操作：重新生成、下载、查看参数、删除，每个都是「图标 + 文字」、整格 ≥48dp 可点。
 *
 * - [pages] 是同一楼的图（[IllustrationPages.of]），[initialSlotId] 是被点的那张所在的槽位。
 * - 转屏保留页码（pager 自己存）和缩放（rememberSaveable）；返回键 / 右上角叉关闭。
 * - [busy] 为真且是在这一页点的重新生成：原位置盖一层「生成中」，不关查看页；失败时 [failure] 显示在图下方，可复制、可关闭。
 * - 删除走 [Confirm]（destructive）：确认后 [onDelete] 删掉这一张（整个槽位），停在相邻的一张，一张不剩就关闭。
 */
@Composable
fun IllustrationViewer(
    pages: List<Record>,
    initialSlotId: String,
    fileFor: (Record) -> File,
    busy: Boolean,
    failure: String?,
    onReroll: (Record) -> Unit,
    onDelete: (Record) -> Unit,
    onDismissFailure: () -> Unit,
    onDismiss: () -> Unit,
) {
    // 删空了就关：不在组合期改状态。
    LaunchedEffect(pages.isEmpty()) { if (pages.isEmpty()) onDismiss() }
    if (pages.isEmpty()) return
    val n = pages.size
    val pager = rememberPagerState(initialPage = IllustrationPages.indexOf(pages, initialSlotId)) { n }
    val index = pager.currentPage.coerceIn(0, n - 1)
    val current = pages[index]

    // 缩放状态：只给当前页用，换页归位；转屏重建时记住的页和现在一致，所以缩放保留。
    var scale by rememberSaveable { mutableStateOf(1f) }
    var offsetX by rememberSaveable { mutableStateOf(0f) }
    var offsetY by rememberSaveable { mutableStateOf(0f) }
    var zoomPage by rememberSaveable { mutableStateOf(index) }
    LaunchedEffect(index) {
        if (zoomPage != index) {
            scale = 1f; offsetX = 0f; offsetY = 0f
            zoomPage = index
        }
    }

    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var showParams by rememberSaveable { mutableStateOf(false) }
    // 在哪一页点了重新生成：生成中的遮罩只盖这一页；转屏后还认得。
    var rerolling by rememberSaveable { mutableStateOf<String?>(null) }
    // 生成结束（成功或失败）就撤掉遮罩。点下去到 busy 变真之前 busy 没变，这个 effect 不会重跑，不会误清。
    LaunchedEffect(busy) { if (!busy) rerolling = null }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val scrim = Color.Black.copy(alpha = 0.45f)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        FullScreenDialogWindow(Color.Black)
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(
                pager, Modifier.fillMaxSize(),
                userScrollEnabled = scale <= 1.01f,
                key = { IllustrationPages.key(pages[it.coerceIn(0, pages.size - 1)]) },
            ) { page ->
                val record = pages[page.coerceIn(0, pages.size - 1)]
                ViewerPage(
                    record = record,
                    file = fileFor(record),
                    active = page == index,
                    scale = scale, offsetX = offsetX, offsetY = offsetY,
                    onTransform = { s, x, y -> scale = s; offsetX = x; offsetY = y },
                    reworking = busy && rerolling == IllustrationPages.key(record),
                )
            }

            // 顶栏：页码居中，关闭在右上角。半透明底，保证白字落在浅色插图上也读得清。
            Row(
                Modifier.fillMaxWidth().align(Alignment.TopCenter).background(scrim).fullScreenStatusPadding().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.size(48.dp))
                Text(
                    IllustrationPages.label(index, n),
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall.tabular(),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) { Icon(GoRPIcons.Close, contentDescription = "关闭", tint = Color.White) }
            }

            Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter)) {
                if (failure != null) {
                    FailureStrip(failure, onCopy = {
                        clipboard.setText(AnnotatedString(failure))
                        Feedback.show("已复制")
                    }, onDismiss = onDismissFailure)
                }
                // 图下面一排四个操作：四格等宽，每格至少 56dp 高，让开导航栏。
                Row(Modifier.fillMaxWidth().background(scrim).fullScreenNavigationPadding().padding(horizontal = 4.dp)) {
                    ViewerAction(GoRPIcons.Regenerate, "重新生成", enabled = !busy) {
                        rerolling = IllustrationPages.key(current)
                        onReroll(current)
                    }
                    ViewerAction(GoRPIcons.Download, "下载", enabled = current.done) {
                        val file = fileFor(current)
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { Gallery.save(context, file, "GoRP-${current.createdAt}-${current.id.take(6)}.png") } }
                                .onSuccess { Feedback.show("已保存") }
                                .onFailure { Feedback.failure("保存失败", it) }
                        }
                    }
                    ViewerAction(GoRPIcons.Sliders, "查看参数") { showParams = true }
                    ViewerAction(GoRPIcons.Trash, "删除") { confirmDelete = true }
                }
            }
            // 弹层在查看页这个独立窗口里，提示条要挂在这一层才看得见。
            FeedbackHost(Modifier.align(Alignment.BottomCenter).padding(bottom = 80.dp).fullScreenNavigationPadding())
        }
    }

    if (showParams) ParamsSheet(current, fileFor(current)) { showParams = false }
    if (confirmDelete) {
        Confirm(
            VIEWER_DELETE_TEXT,
            action = "删除",
            onConfirm = {
                onDelete(current)
                Feedback.show("已删除")
            },
            onDismiss = { confirmDelete = false },
            note = VIEWER_DELETE_NOTE,
        )
    }
}

/** 一页：画好的是可缩放的图，占位是转圈，没画成的是原因；重新生成中在原位置盖一层转圈。 */
@Composable
private fun ViewerPage(
    record: Record,
    file: File,
    active: Boolean,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    onTransform: (Float, Float, Float) -> Unit,
    reworking: Boolean,
) {
    val context = LocalContext.current
    when {
        record.status == Record.PENDING -> Waiting("画图中")
        record.status == Record.FAILED -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(
                "这张没画成\n" + record.error,
                color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            )
        }
        else -> {
            var box by remember { mutableStateOf(IntSize.Zero) }
            val scaleNow by rememberUpdatedState(scale)
            val xNow by rememberUpdatedState(offsetX)
            val yNow by rememberUpdatedState(offsetY)
            val boxNow by rememberUpdatedState(box)
            Box(
                Modifier
                    .fillMaxSize()
                    .onSizeChanged { box = it }
                    // 双击放大 / 还原。
                    .pointerInput(active) {
                        if (active) detectTapGestures(onDoubleTap = {
                            if (scaleNow > 1.01f) onTransform(1f, 0f, 0f) else onTransform(DOUBLE_TAP_ZOOM, 0f, 0f)
                        })
                    }
                    // 双指缩放、放大后单指拖动；没放大时单指不接管，留给 pager 左右滑。
                    .pointerInput(active) {
                        if (!active) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.size > 1 || scaleNow > 1.01f) {
                                    val zoom = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    val next = (scaleNow * zoom).coerceIn(1f, MAX_ZOOM)
                                    val maxX = boxNow.width * (next - 1f) / 2f
                                    val maxY = boxNow.height * (next - 1f) / 2f
                                    onTransform(next, (xNow + pan.x).coerceIn(-maxX, maxX), (yNow + pan.y).coerceIn(-maxY, maxY))
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                coil.compose.AsyncImage(
                    model = coil.request.ImageRequest.Builder(context).data(file)
                        .memoryCacheKey("${record.id}:${record.createdAt}").diskCacheKey("${record.id}:${record.createdAt}").build(),
                    contentDescription = record.prompt,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        if (active) {
                            scaleX = scale; scaleY = scale
                            translationX = offsetX; translationY = offsetY
                        }
                    },
                )
            }
            if (reworking) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))) { Waiting("重新生成中…") }
        }
    }
}

@Composable
private fun Waiting(text: String) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp, color = Color.White)
        Text(text, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
    }
}

/** 一个操作格：上图标下文字，整格可点，至少 56dp 高。 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.ViewerAction(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val tint = Color.White.copy(alpha = if (enabled) 1f else 0.4f)
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = 56.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(label, color = tint, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
    }
}

/** 重新生成失败的原因：已脱敏的原文，可复制、可关闭。 */
@Composable
private fun FailureStrip(text: String, onCopy: () -> Unit, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.7f)).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = Color.White, style = MaterialTheme.typography.bodySmall, maxLines = 4, modifier = Modifier.weight(1f))
        IconAction(GoRPIcons.Copy, "复制失败原因", onCopy, tint = Color.White)
        IconAction(GoRPIcons.Close, "关闭", onDismiss, tint = Color.White)
    }
}

/** 「查看参数」弹层：这张图的生成参数，每行可复制，也可以复制全部。 */
@Composable
private fun ParamsSheet(record: Record, file: File, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    val clipboard = LocalClipboardManager.current
    // 尺寸读图片文件头，不解码整张图。
    val size by produceState<String?>(null, file) {
        value = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { BitmapFactory.decodeFile(file.path, bounds) }
            if (bounds.outWidth > 0) "${bounds.outWidth} × ${bounds.outHeight}" else null
        }
    }
    val params = remember(record, size) { IllustrationParams.of(record, size) }
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("生成参数", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(IllustrationParams.asText(params)))
                    Feedback.show("已复制")
                }) { Text("复制全部") }
            }
            params.forEach { param ->
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(param.label, style = MaterialTheme.typography.labelSmall, color = tones.faint)
                        SelectionContainer { Text(param.value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp)) }
                    }
                    IconAction(GoRPIcons.Copy, "复制${param.label}", {
                        clipboard.setText(AnnotatedString(param.value))
                        Feedback.show("已复制")
                    }, tint = tones.faint)
                }
            }
        }
    }
}
