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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.gorp.app.data.image.Record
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
 * 版式是「顶部三行 + 图片」，底部完全留空。真机实测：Dialog 窗口从 y=128 起、到 2400 止，
 * 但 Compose 仍按 2400 布局，**底部最后 128px 永远落在窗口外被裁**，任何贴在底部的行都不可见。
 * 所以全部控件搬到顶部（顶部区域实测完全可见，statusBarsPadding 返回 0，不会双倍偏移），
 * 三行统一包在一个半透明 Surface 里，保证白字落在浅色插图上也能读清：
 * 第 1 行「关闭 + 提示词 + 删整槽」，第 2 行「‹ 第 k 张，共 n 张 ›」版本导航，
 * 第 3 行「重画 / 回到这一层 / 用这张 / 删除」四个等宽按钮，中间图片 `weight(1f)` 吸收剩余高度。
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
    // 提示词默认两行；点一下铺开，长按整条复制（英文提示词经常比两行长，看不全也就没法照着改）。
    var fullPrompt by remember(current.id) { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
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
                // 顶部三行统一包一层半透明底，保证白字落在浅色插图上也能读清。
                Surface(color = Color.Black.copy(alpha = 0.45f), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth()) {
                        // 1. 关闭 + 提示词 + 删整槽图标（最右侧）+ 版本 / 状态标记
                        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp), verticalAlignment = Alignment.Top) {
                            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "关闭", tint = Color.White) }
                            Column(Modifier.weight(1f)) {
                                PromptText(
                                    current.prompt,
                                    full = fullPrompt,
                                    onToggle = { fullPrompt = !fullPrompt },
                                    onCopy = {
                                        clipboard.setText(AnnotatedString(current.prompt))
                                        android.widget.Toast.makeText(context, "已复制", android.widget.Toast.LENGTH_SHORT).show()
                                    },
                                )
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
                        // 2. 版本导航：原来贴在底部（不可见），整体搬到顶部第 2 行，横向居中。
                        //    左右箭头只切预览、不改 selected；高度就一行 IconButton，不再加 navigationBarsPadding。
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { if (index > 0) previewId = versions[index - 1].id }, enabled = index > 0) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一张", tint = Color.White)
                                }
                                Text("第 ${index + 1} 张，共 $n 张", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                                IconButton(onClick = { if (index < n - 1) previewId = versions[index + 1].id }, enabled = index < n - 1) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一张", tint = Color.White)
                                }
                            }
                        }
                        // 3. 操作行：四格等宽，纵向 12dp 内边距不额外撑高行。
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
                }
                // 4. 图片：吸收剩余高度。点图关闭。底部不再放任何内容（窗口最底部永远被裁）。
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
            }
        }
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
