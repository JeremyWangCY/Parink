package dev.gorp.app.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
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
 * 插图详情弹层（原全屏看图重写版）：保留全屏大图，加版本切换 / 重新抽卡 / 删除（二次确认） / 回到那一层 / 关闭。
 * 显示的始终是组内 [Record.selected] 的那张；[group] 由调用方从图库状态里按 groupId 过滤、随操作实时刷新。
 * 删除确认由本弹层自带，确认后才回调 [onDelete]；组被删空自动 [onDismiss]。
 */
@Composable
fun IllustrationDetail(
    chatId: String,
    group: List<Record>,
    fileFor: (Record) -> File,
    onSelect: (Record) -> Unit,
    onReroll: (Record) -> Unit,
    onDelete: (Record) -> Unit,
    onNavigate: (Record) -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(group.isEmpty()) { if (group.isEmpty()) onDismiss() }
    val current = group.firstOrNull { it.selected } ?: group.firstOrNull() ?: return
    val index = group.indexOf(current)
    val n = group.size
    var confirmDelete by remember(current.id) { mutableStateOf(false) }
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
                        IconButton(onClick = { if (index > 0) onSelect(group[index - 1]) }, enabled = index > 0) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一张", tint = Color.White)
                        }
                        Text("第 ${index + 1} 张，共 $n 张", color = Color.White, style = MaterialTheme.typography.labelLarge)
                        IconButton(onClick = { if (index < n - 1) onSelect(group[index + 1]) }, enabled = index < n - 1) {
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
                            Icon(Icons.Filled.Delete, contentDescription = null, tint = Color(0xFFFF8A80.toInt()))
                            Text("删除", color = Color(0xFFFF8A80.toInt()))
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除这张插图？") },
            text = { Text("删除后不可恢复，且会从对话正文与导出中移除。") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete(current) }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
}

/** 图库网格：含全部版本，非选中版本标「历史版本」；[items] 为 chatId 到记录的配对。 */
@Composable
fun GalleryGrid(
    items: List<Pair<String, Record>>,
    fileFor: (String, Record) -> File,
    onOpen: (String, Record) -> Unit,
    labelFor: ((String, Record) -> String)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(120.dp),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxSize(),
    ) {
        items(items, key = { (chatId, record) -> "$chatId:${record.id}" }) { (chatId, record) ->
            val file = fileFor(chatId, record)
            Box(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onOpen(chatId, record) }
                    .aspectRatio(1f),
            ) {
                if (file.exists()) {
                    coil.compose.AsyncImage(
                        model = coil.request.ImageRequest.Builder(context).data(file)
                            .memoryCacheKey("${record.id}:${record.createdAt}").diskCacheKey("${record.id}:${record.createdAt}").build(),
                        contentDescription = record.prompt,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (!record.selected) {
                    Text(
                        "历史版本", color = Color.White, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.TopStart).background(Color.Black.copy(alpha = 0.6f)).padding(4.dp, 2.dp),
                    )
                }
                labelFor?.let { label ->
                    val text = label(chatId, record)
                    if (text.isNotEmpty()) Text(
                        text, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).padding(4.dp, 2.dp),
                    )
                }
            }
        }
    }
}
