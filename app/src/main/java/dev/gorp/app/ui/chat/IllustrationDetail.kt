package dev.gorp.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.gorp.app.data.image.Record
import java.io.File

/**
 * 共用插图详情弹层：单对话图库（[ChatGallerySheet]）与全局图库（[dev.gorp.app.ui.gallery.GalleryScreen]）都用这一个。
 * 版式是上中下三段：顶部「关闭 + 提示词 + 版本标记」，中间图片 `weight(1f)` 吸收**剩余**高度，
 * 底部操作栏按内在高度测量、永远完整落在窗口内（不再用 Spacer 去抢 weight，那样底部栏会被压扁）。
 * 底部栏内最多四行：版本行 / 用这张行 / 操作行 / 槽位行。
 *
 * 「预览」和「当前生效版本」是两件事：[initialId] 指定打开时定位到被点的那张（[dev.gorp.app.data.image.initialPreviewId] 兜底到选中 / 第一张），
 * 左右箭头只切预览、**不改**槽位的 selected；要真正换版本必须点「用这张（设为当前版本）」[onSelect]。
 * 重抽用 [onReroll]，删除该版用 [onDelete]、删整槽用 [onDeleteSlot]（都作用在正在预览的那张，二次确认），
 * 「回到那一层」[onNavigate]，关闭 [onDismiss]。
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
) {
    // 整槽被删空后自动关闭。
    LaunchedEffect(versions.isEmpty()) { if (versions.isEmpty()) onDismiss() }
    // 正在预览哪一张：局部状态，只有点「用这张」才轮到 onSelect 改磁盘上的 selected。
    var previewId by remember(versions.map { it.id }) {
        mutableStateOf(dev.gorp.app.data.image.initialPreviewId(versions, initialId))
    }
    val current = versions.firstOrNull { it.id == previewId } ?: versions.firstOrNull() ?: return
    val index = versions.indexOf(current)
    val n = versions.size
    val isSelected = current.selected
    var confirmDelete by remember(current.id) { mutableStateOf(false) }
    var confirmSlot by remember(current.id) { mutableStateOf(false) }
    val context = LocalContext.current
    // 底部栏按钮统一内边距：横向 8dp、纵向 12dp，配合 M3 自带的 48dp 最小交互尺寸，不额外撑高行。
    val actionsPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 12.dp)

    // 窗口自己铺满并接管 insets：decorFitsSystemWindows=false 让窗口 bounds 从 y=0 开始，
    // 否则窗口会从状态栏下方起步、Compose 仍按整屏高布局，内容整体下移、底部被裁。
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                // 1. 顶部：关闭 + 提示词 + 版本 / 状态标记
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp), verticalAlignment = Alignment.Top) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "关闭", tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text(current.prompt, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        dev.gorp.app.data.image.versionBadge(n, isSelected)?.let {
                            Text(it, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                // 2. 图片：吸收剩余高度（关键：weight 给图片，底部栏才拿得到内在高度）。点图关闭。
                Box(Modifier.fillMaxWidth().weight(1f).clickable(onClick = onDismiss)) {
                    coil.compose.AsyncImage(
                        model = coil.request.ImageRequest.Builder(context).data(fileFor(current))
                            .memoryCacheKey("${chatId}:${current.id}:${current.createdAt}")
                            .diskCacheKey("${chatId}:${current.id}:${current.createdAt}").build(),
                        contentDescription = current.prompt,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                // 3. 底部栏：内在高度 + navigationBarsPadding，永远完整。
                Surface(color = Color.Black.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.navigationBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp)) {
                        // 第 1 行：上一张 / 第 k 张，共 n 张 / 下一张。只切预览，不改当前生效版本。
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                            IconButton(onClick = { if (index > 0) previewId = versions[index - 1].id }, enabled = index > 0) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一张", tint = Color.White)
                            }
                            Text("第 ${index + 1} 张，共 $n 张", color = Color.White, style = MaterialTheme.typography.labelLarge)
                            IconButton(onClick = { if (index < n - 1) previewId = versions[index + 1].id }, enabled = index < n - 1) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一张", tint = Color.White)
                            }
                        }
                        // 第 2 行：用这张（独立一行，避免和操作行挤等宽格子）；已选中则显示状态文字。
                        if (isSelected) {
                            Text(
                                "当前版本",
                                color = Color.White.copy(alpha = 0.7f),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        } else {
                            TextButton(
                                onClick = { onSelect(current) },
                                contentPadding = actionsPadding,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) { Text("用这张（设为当前版本）", color = Color.White) }
                        }
                        // 第 3 行：三个等宽短文案按钮，重画 / 回到这一层 / 删除。
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { onReroll(current) }, contentPadding = actionsPadding, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, tint = Color.White)
                                Text("重画", color = Color.White)
                            }
                            TextButton(onClick = { onNavigate(current) }, contentPadding = actionsPadding, modifier = Modifier.weight(1f)) {
                                Text("回到这一层", color = Color.White)
                            }
                            TextButton(onClick = { confirmDelete = true }, contentPadding = actionsPadding, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                Text("删除", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        // 第 4 行：仅多版本时出现，删整槽。
                        if (n > 1) {
                            TextButton(
                                onClick = { confirmSlot = true },
                                contentPadding = actionsPadding,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text("删除整个槽位（共 $n 版）", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (n > 1) "删除这一版？" else "删除这张插图？") },
            text = { Text(if (n > 1) "该槽位共 $n 版。删除后不可恢复，且会自动切换到其它版本。" else "删除后不可恢复，且会从对话正文与导出中移除。") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete(current) }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
    if (confirmSlot) {
        AlertDialog(
            onDismissRequest = { confirmSlot = false },
            title = { Text("删除整个槽位共 $n 版？") },
            text = { Text("这会删除该槽位的全部 $n 个版本，不可恢复，且会从对话正文与导出中移除。") },
            confirmButton = { TextButton(onClick = { confirmSlot = false; onDeleteSlot(current) }) { Text("全部删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmSlot = false }) { Text("取消") } },
        )
    }
}
