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
 * 保留全屏大图，加「上一张 / 第 k 张共 n 张 / 下一张」切换（[versions] 按 createdAt 排）、
 * 「用相同提示词重画」、删除（**必须二次确认**，标题按版本数写「删除这一版 / 删除整个槽位共 N 版」，确认按钮用 error 色）、
 * 「回到那一层」、关闭；显示 prompt 与历史版本标记。删除当前版由 [onDelete]、删整槽由 [onDeleteSlot]。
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
) {
    // 整槽被删空后自动关闭。
    LaunchedEffect(versions.isEmpty()) { if (versions.isEmpty()) onDismiss() }
    val current = versions.firstOrNull { it.selected } ?: versions.firstOrNull() ?: return
    val index = versions.indexOf(current)
    val n = versions.size
    var confirmDelete by remember(current.id) { mutableStateOf(false) }
    var confirmSlot by remember(current.id) { mutableStateOf(false) }
    val context = LocalContext.current

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            coil.compose.AsyncImage(
                model = coil.request.ImageRequest.Builder(context).data(fileFor(current))
                    .memoryCacheKey("${chatId}:${current.id}:${current.createdAt}")
                    .diskCacheKey("${chatId}:${current.id}:${current.createdAt}").build(),
                contentDescription = current.prompt,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().clickable(onClick = onDismiss),
            )
            // 顶部：关闭 + 提示词 + 历史版本标记
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp), verticalAlignment = Alignment.Top) {
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "关闭", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(current.prompt, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    if (n > 1) Text("历史版本 · 共 $n 张", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
                }
            }
            // 底部操作栏
            Surface(color = Color.Black.copy(alpha = 0.55f), modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                Column(Modifier.navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                        IconButton(onClick = { if (index > 0) onSelect(versions[index - 1]) }, enabled = index > 0) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一张", tint = Color.White)
                        }
                        Text("第 ${index + 1} 张，共 $n 张", color = Color.White, style = MaterialTheme.typography.labelLarge)
                        IconButton(onClick = { if (index < n - 1) onSelect(versions[index + 1]) }, enabled = index < n - 1) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一张", tint = Color.White)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(onClick = { onReroll(current) }) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, tint = Color.White)
                            Text("用相同提示词重画", color = Color.White)
                        }
                        TextButton(onClick = { onNavigate(current) }) { Text("回到那一层", color = Color.White) }
                        TextButton(onClick = { confirmDelete = true }) {
                            Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            Text("删除", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (n > 1) {
                        TextButton(onClick = { confirmSlot = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                            Text("删除整个槽位（共 $n 版）", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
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
