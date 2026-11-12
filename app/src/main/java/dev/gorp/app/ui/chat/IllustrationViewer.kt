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
import androidx.compose.runtime.key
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

/** 删除确认的话：写清删的是什么、不能恢复；删到最后一版时说清该位置回到空位。单测会钉住，别随手改。 */
const val VIEWER_DELETE_TEXT = "删除这张图？"
const val VIEWER_DELETE_NOTE = "删除这张图，无法恢复"
const val VIEWER_LAST_NOTE = "这是最后一张，删除后该位置回到空位"

private const val MAX_ZOOM = 5f
private const val DOUBLE_TAP_ZOOM = 2.5f

/**
 * 对话里点开插图的全屏查看页：图居中、双指缩放 / 拖动，顶部「1 / N」页码和关闭；
 * 左右滑看**同一个位置之前生成过的版本**（新的在前，第 1 张是最新的），同一楼有多个位置时顶部有「位置 a / b」小标记切换。
 * 图下面一排：重新生成、下载、查看参数、删除（图标 + 文字，整格 ≥48dp），当前看的不是正文里显示的那张时多一个「设为当前」。
 *
 * - [positions] 是同一楼的各个位置，每个位置是它的版本（[IllustrationPages.positions]），[initialSlotId] / [initialRecordId] 是被点的那张。
 * - 转屏保留位置、页码（pager 自己存）和缩放（rememberSaveable）；返回键 / 右上角叉关闭。
 * - 重新生成：新版本进同一个位置、成为最新一张并自动设为当前（和正文一致），查看页不关，在原位置盖「生成中」，完成后翻到第 1 张；失败时 [failure] 显示在图下方，可复制、可关闭。
 * - 删除只删当前看的这一版，走 [Confirm]（destructive）；停在更旧的一张，位置删空了就切到相邻位置，一个位置都不剩就关闭。
 */
@Composable
fun IllustrationViewer(
    positions: List<List<Record>>,
    initialSlotId: String,
    initialRecordId: String?,
    fileFor: (Record) -> File,
    busy: Boolean,
    failure: String?,
    onReroll: (Record) -> Unit,
    onSelect: (Record) -> Unit,
    onDelete: (Record) -> Unit,
    onDismissFailure: () -> Unit,
    onDismiss: () -> Unit,
) {
    // 删空了就关：不在组合期改状态。
    LaunchedEffect(positions.isEmpty()) { if (positions.isEmpty()) onDismiss() }
    if (positions.isEmpty()) return

    // 当前位置：记 slot id；它被删空了就落到相邻位置。
    var slotId by rememberSaveable { mutableStateOf(initialSlotId) }
    var lastPosition by rememberSaveable { mutableStateOf(0) }
    val found = positions.indexOfFirst { IllustrationPages.key(it.first()) == slotId }
    val position = if (found >= 0) found else lastPosition.coerceIn(0, positions.size - 1)
    LaunchedEffect(position, positions.size) {
        lastPosition = position
        slotId = IllustrationPages.key(positions[position].first())
    }
    val versions = positions[position]
    val slotKey = IllustrationPages.key(versions.first())
    val n = versions.size

    // 每个位置各有一个 pager（换位置重建）；首次打开停在被点的那张，之后换位置停在那里正文显示的那张。
    val pager = key(slotKey) {
        val start = IllustrationPages.initialIndex(versions, initialRecordId.takeIf { slotKey == initialSlotId })
        rememberPagerState(initialPage = start) { n }
    }
    val index = pager.currentPage.coerceIn(0, n - 1)
    val current = versions[index]

    // 缩放状态：只给当前页用，换页 / 换位置归位；转屏重建时记住的标记和现在一致，所以缩放保留。
    var scale by rememberSaveable { mutableStateOf(1f) }
    var offsetX by rememberSaveable { mutableStateOf(0f) }
    var offsetY by rememberSaveable { mutableStateOf(0f) }
    var zoomMark by rememberSaveable { mutableStateOf("$slotKey:$index") }
    LaunchedEffect(slotKey, index) {
        if (zoomMark != "$slotKey:$index") {
            scale = 1f; offsetX = 0f; offsetY = 0f
            zoomMark = "$slotKey:$index"
        }
    }

    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var showParams by rememberSaveable { mutableStateOf(false) }
    // 在哪一个位置点了重新生成：生成中的遮罩只盖这个位置的当前页；转屏后还认得。
    var rerolling by rememberSaveable { mutableStateOf<String?>(null) }
    // 生成结束（成功或失败）：撤掉遮罩，翻到第 1 张（新版本在最前）。点下去到 busy 变真之前 busy 没变，这个 effect 不会重跑，不会误清。
    LaunchedEffect(busy) {
        if (!busy && rerolling != null) {
            rerolling = null
            pager.animateScrollToPage(0)
        }
    }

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
                key = { versions[it.coerceIn(0, versions.size - 1)].id },
            ) { page ->
                val record = versions[page.coerceIn(0, versions.size - 1)]
                ViewerPage(
                    record = record,
                    file = fileFor(record),
                    active = page == index,
                    scale = scale, offsetX = offsetX, offsetY = offsetY,
                    onTransform = { s, x, y -> scale = s; offsetX = x; offsetY = y },
                    reworking = busy && rerolling == slotKey && page == index,
                )
            }

            // 顶栏：页码居中（下面一行小字说这张是不是正文里用的），关闭在右上角；多个位置时再加一排位置标记。
            Column(Modifier.fillMaxWidth().align(Alignment.TopCenter).background(scrim).fullScreenStatusPadding().padding(horizontal = 4.dp, vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.size(48.dp))
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            IllustrationPages.label(index, n),
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall.tabular(),
                        )
                        Text(
                            if (current.selected) "正文里是这一张" else "历史版本",
                            color = Color.White.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    IconButton(onClick = onDismiss) { Icon(GoRPIcons.Close, contentDescription = "关闭", tint = Color.White) }
                }
                if (positions.size > 1) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        positions.forEachIndexed { i, group ->
                            PositionMark(IllustrationPages.positionLabel(i), selected = i == position) {
                                slotId = IllustrationPages.key(group.first())
                            }
                        }
                    }
                }
            }

            Column(Modifier.fillMaxWidth().align(Alignment.BottomCenter)) {
                if (failure != null) {
                    FailureStrip(failure, onCopy = {
                        clipboard.setText(AnnotatedString(failure))
                        Feedback.show("已复制")
                    }, onDismiss = onDismissFailure)
                }
                // 图下面一排操作：等宽，每格至少 56dp 高，让开导航栏。
                Row(Modifier.fillMaxWidth().background(scrim).fullScreenNavigationPadding().padding(horizontal = 4.dp)) {
                    ViewerAction(GoRPIcons.Regenerate, "重新生成", enabled = !busy) {
                        rerolling = slotKey
                        onReroll(current)
                    }
                    // 只在需要时出现：正文里现在显示的不是这张。
                    if (IllustrationPages.canSetCurrent(current)) {
                        ViewerAction(GoRPIcons.Check, "设为当前") {
                            onSelect(current)
                            Feedback.show("正文里换成这一张了")
                        }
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
        val last = n <= 1
        Confirm(
            VIEWER_DELETE_TEXT,
            action = "删除",
            onConfirm = {
                onDelete(current)
                Feedback.show(if (last) "已删除，该位置回到空位" else "已删除")
            },
            onDismiss = { confirmDelete = false },
            note = IllustrationPages.deleteNote(n),
        )
    }
}

/** 位置标记：「位置 a」这样的小胶囊，整格 48dp 高好点。 */
@Composable
private fun PositionMark(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clickable(role = Role.Tab, onClick = onClick).padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) Color.Black else Color.White,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier
                .clip(MaterialTheme.shapes.large)
                .background(if (selected) Color.White else Color.White.copy(alpha = 0.18f))
                .padding(horizontal = 12.dp, vertical = 4.dp),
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
