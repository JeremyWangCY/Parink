package dev.gorp.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.DeleteSweep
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
 * 版式是「顶部两行 + 图片 + 底部一行」。真机实测：Dialog 窗口从 y=128 起、到 2400 止，
 * 但 Compose 仍按 2400 布局，**底部最后 128px 永远落在窗口外被裁**，底部再挤两行必有一行被压成 0。
 * 所以操作按钮全部搬到顶部（顶部区域实测完全可见，statusBarsPadding 返回 0，不会双倍偏移）：
 * 第 1 行「关闭 + 提示词 + 删整槽」，第 2 行「重画 / 回到这一层 / 用这张 / 删除」四个等宽按钮，
 * 中间图片 `weight(1f)` 吸收剩余高度，底部只留一行版本导航（左右箭头 + 张数）。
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
    // 操作行按钮统一内边距：横向 4dp、纵向 12dp，四格等宽，不额外撑高行。
    val actionsPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 12.dp)

    Dialog(
        onDismissRequest = onDismiss,
        // 窗口自己铺满并接管 insets；setLayout 实测无效（窗口 bounds 仍是 128..2400），已移除。
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                // 1. 顶部：关闭 + 提示词 + 删整槽图标（最右侧）+ 版本 / 状态标记
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp), verticalAlignment = Alignment.Top) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "关闭", tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text(current.prompt, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        dev.gorp.app.data.image.versionBadge(n, isSelected)?.let {
                            Text(it, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    // 删整槽放在顶部最右侧：小图标 + 原有二次确认，不占操作行的格子。
                    if (n > 1) {
                        IconButton(onClick = { confirmSlot = true }) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = "删除整个槽位（共 $n 版）", tint = Color.White.copy(alpha = 0.85f))
                        }
                    }
                }
                // 2. 操作行：原来在底部栏的第 2 行，整体搬到顶部第 2 行（顶部完全可见，底部最后 128px 会被裁）。
                //    半透明底保证白字落在浅色插图上也能看清；四格等宽，纵向 12dp 内边距不额外撑高行。
                Surface(color = Color.Black.copy(alpha = 0.35f), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onReroll(current) }, contentPadding = actionsPadding, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, tint = Color.White)
                            Text("重画", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                        TextButton(onClick = { onNavigate(current) }, contentPadding = actionsPadding, modifier = Modifier.weight(1f)) {
                            Text("回到这一层", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                        if (isSelected) {
                            // 已生效：占同宽格子但不可点，避免点到自己把自己再选一遍。
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                Text(
                                    "当前版本",
                                    color = Color.White.copy(alpha = 0.4f),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                )
                            }
                        } else {
                            TextButton(onClick = { onSelect(current) }, contentPadding = actionsPadding, modifier = Modifier.weight(1f)) {
                                Text("用这张", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            }
                        }
                        TextButton(onClick = { confirmDelete = true }, contentPadding = actionsPadding, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            Text("删除", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    }
                }
                // 3. 图片：吸收剩余高度（weight 给图片，底部一行才拿得到内在高度）。点图关闭。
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
                // 4. 底部：只剩一行版本导航（上一张 / 第 k 张，共 n 张 / 下一张），一行约 126px，落在实测可见的 258px 里。
                Surface(color = Color.Black.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { if (index > 0) previewId = versions[index - 1].id }, enabled = index > 0) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一张", tint = Color.White)
                        }
                        Text("第 ${index + 1} 张，共 $n 张", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        IconButton(onClick = { if (index < n - 1) previewId = versions[index + 1].id }, enabled = index < n - 1) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一张", tint = Color.White)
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
