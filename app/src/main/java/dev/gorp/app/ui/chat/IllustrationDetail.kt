package dev.gorp.app.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import dev.gorp.app.ui.theme.fullScreenNavigationPadding
import dev.gorp.app.ui.theme.fullScreenStatusPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.gorp.app.data.image.Record
import dev.gorp.app.ui.theme.FullScreenDialogWindow
import java.io.File

/** 顶栏里的提示词：两行起，点开看全，长按复制。展开后最多八行，再长就滚动，不让它把图挤没。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PromptText(prompt: String, full: Boolean, onToggle: () -> Unit, onCopy: () -> Unit) {
    Text(
        prompt,
        color = Color.White,
        maxLines = if (full) 8 else 2,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onToggle, onLongClick = onCopy)
            .padding(vertical = 2.dp),
    )
}

/**
 * 共用插图详情弹层：单对话图库（[ChatGallerySheet]）与全局图库（[dev.gorp.app.ui.gallery.GalleryScreen]）都用这一个。
 * 图铺满整屏，左右滑切版本；顶上一条半透明底放「关闭 + 提示词 + 删整槽」和「k / n · 当前/历史版本」，
 * 底下一条放「重画 / 到对话里看 / 设为当前 / 删除」，让开导航栏。
 * 窗口用 [FullScreenDialogWindow] 铺满整屏：以前 Dialog 窗口按 insets 缩进，底部 128px 落在窗口外被裁，控件只能全堆在顶上。
 *
 * 「预览」和「当前生效版本」是两件事：[initialId] 指定打开时定位到被点的那张（[dev.gorp.app.data.image.initialPreviewId] 兜底到选中 / 第一张），
 * 滑动只切预览、**不改**槽位的 selected；要真正换版本必须点「设为当前」[onSelect]。
 * 重抽用 [onReroll]，删除该版用 [onDelete]、删整槽用 [onDeleteSlot]（都作用在正在预览的那张，二次确认），
 * 「到对话里看」[onNavigate]，关闭 [onDismiss]。
 */
@Composable
fun IllustrationDetail(
    chatId: String,
    versions: List<Record>,
    fileFor: (Record) -> File,
    onSelect: (Record) -> Unit,
    onReroll: (Record) -> Unit,
    onDelete: (Record) -> Unit,
    onDeleteSlot: (Record) -> Unit,
    onNavigate: (Record) -> Unit,
    onDismiss: () -> Unit,
    initialId: String? = null,
    /** 涂一块重画：给 null 就不显示画笔（后端不支持，或调用方没接）。 */
    onInpaint: ((Record, ByteArray, String?, Double) -> Unit)? = null,
    /** 做成视频：给 null 就不显示。已经生成过的，同一颗按钮变成播放。 */
    onAnimate: ((Record) -> Unit)? = null,
) {
    // 整槽被删空后自动关闭。
    LaunchedEffect(versions.isEmpty()) { if (versions.isEmpty()) onDismiss() }
    if (versions.isEmpty()) return
    val n = versions.size
    // 正在预览哪一张就是 pager 的当前页：局部状态，只有点「设为当前」才轮到 onSelect 改磁盘上的 selected。
    // 版本列表变了（删掉一版）就重建，停在原来那张或它的邻居上。
    val pager = key(versions.map { it.id }) {
        val start = versions.indexOfFirst { it.id == dev.gorp.app.data.image.initialPreviewId(versions, initialId) }
        rememberPagerState(initialPage = start.coerceAtLeast(0)) { n }
    }
    val index = pager.currentPage.coerceIn(0, n - 1)
    val current = versions[index]
    val isSelected = current.selected
    var confirmDelete by remember(current.id) { mutableStateOf(false) }
    // 提示词默认两行；点一下铺开，长按整条复制（英文提示词经常比两行长，看不全也就没法照着改）。
    var fullPrompt by remember(current.id) { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    var confirmSlot by remember(current.id) { mutableStateOf(false) }
    var inpainting by remember { mutableStateOf<Record?>(null) }
    val context = LocalContext.current
    val scrim = Color.Black.copy(alpha = 0.45f)
    val actionsPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 12.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        FullScreenDialogWindow(Color.Black)
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), key = { versions[it].id }) { page ->
                val record = versions[page]
                // 点图关闭；左右滑由 pager 接管。
                Box(Modifier.fillMaxSize().clickable(onClick = onDismiss)) {
                    coil.compose.AsyncImage(
                        model = coil.request.ImageRequest.Builder(context).data(fileFor(record))
                            .memoryCacheKey("${chatId}:${record.id}:${record.createdAt}")
                            .diskCacheKey("${chatId}:${record.id}:${record.createdAt}").build(),
                        contentDescription = record.prompt,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            // 顶栏：半透明底，保证白字落在浅色插图上也能读清。
            Surface(color = scrim, modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
                Row(Modifier.fillMaxWidth().fullScreenStatusPadding().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "关闭", tint = Color.White) }
                    Column(Modifier.weight(1f).padding(top = 10.dp)) {
                        PromptText(
                            current.prompt,
                            full = fullPrompt,
                            onToggle = { fullPrompt = !fullPrompt },
                            onCopy = {
                                clipboard.setText(AnnotatedString(current.prompt))
                                android.widget.Toast.makeText(context, "已复制", android.widget.Toast.LENGTH_SHORT).show()
                            },
                        )
                        if (n > 1) {
                            Text(
                                "${index + 1} / $n · ${if (isSelected) "当前版本" else "历史版本"}",
                                color = Color.White.copy(alpha = 0.7f),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                    onAnimate?.let { animate ->
                        val video = File(fileFor(current).parentFile, "${current.id}.mp4")
                        IconButton(onClick = { if (video.exists()) playVideo(context, video) else animate(current) }) {
                            if (video.exists()) Icon(Icons.Filled.PlayCircle, contentDescription = "播放视频", tint = Color.White.copy(alpha = 0.85f))
                            else Icon(Icons.Outlined.Movie, contentDescription = "做成视频", tint = Color.White.copy(alpha = 0.85f))
                        }
                    }
                    if (onInpaint != null) {
                        IconButton(onClick = { inpainting = current }) {
                            Icon(Icons.Outlined.Brush, contentDescription = "局部重绘", tint = Color.White.copy(alpha = 0.85f))
                        }
                    }
                    if (n > 1) {
                        IconButton(onClick = { confirmSlot = true }) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = "删除整个槽位（共 $n 版）", tint = Color.White.copy(alpha = 0.85f))
                        }
                    }
                }
            }
            // 底栏：四格等宽、每格至少 48dp，让开导航栏（fullScreenNavigationPadding 取宿主 insets 兜底）。
            Surface(color = scrim, modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter)) {
                Row(Modifier.fillMaxWidth().fullScreenNavigationPadding().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onReroll(current) }, contentPadding = actionsPadding, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, tint = Color.White)
                        Text("重画", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                    TextButton(onClick = { onNavigate(current) }, contentPadding = actionsPadding, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("到对话里看", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                    if (isSelected) {
                        // 已生效：占同宽格子但不可点，避免点到自己把自己再选一遍。
                        Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                            Text("当前版本", color = Color.White.copy(alpha = 0.4f), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    } else {
                        TextButton(onClick = { onSelect(current) }, contentPadding = actionsPadding, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                            Text("设为当前", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    }
                    TextButton(onClick = { confirmDelete = true }, contentPadding = actionsPadding, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Text("删除", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
        }
    }

    inpainting?.let { record ->
        InpaintCanvas(
            file = fileFor(record),
            onDismiss = { inpainting = null },
            onConfirm = { mask, strength ->
                onInpaint?.invoke(record, mask, null, strength)
                inpainting = null
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (n > 1) "删除这一版？" else "删除这张插图？") },
            text = { Text("删除后不可恢复") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete(current) }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
    if (confirmSlot) {
        AlertDialog(
            onDismissRequest = { confirmSlot = false },
            title = { Text("删除整个槽位共 $n 版？") },
            text = { Text("不可恢复") },
            confirmButton = { TextButton(onClick = { confirmSlot = false; onDeleteSlot(current) }) { Text("全部删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmSlot = false }) { Text("取消") } },
        )
    }
}

/** 视频用系统播放器打开：FileProvider 给一个可读的 content uri，别把文件路径直接塞给别家应用。 */
private fun playVideo(context: android.content.Context, file: File) {
    runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/mp4")
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(intent)
    }.onFailure {
        android.widget.Toast.makeText(context, "没有能播放视频的应用", android.widget.Toast.LENGTH_SHORT).show()
    }
}
