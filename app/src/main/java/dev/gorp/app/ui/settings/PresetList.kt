package dev.gorp.app.ui.settings

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.chat.Preset
import dev.gorp.app.data.preset.PresetStore
import dev.gorp.app.ui.theme.LocalTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 预设列表：带勾的是默认预设；可导入、删除，条目开关在底部面板里。 */
@Composable
fun PresetList(store: PresetStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val names by store.all.collectAsStateWithLifecycle()
    val active by store.active.collectAsStateWithLifecycle()
    val revision by store.revision.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    val tones = LocalTones.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val message = try {
                val name = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("读不到文件")
                    store.import(displayName(context, uri), bytes)
                }
                "已导入：$name"
            } catch (e: Exception) {
                "导入失败：${e.message ?: e.javaClass.simpleName}"
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item {
            Group {
                GroupRow(
                    "不用预设",
                    first = true,
                    leading = { Monogram("", Icons.Outlined.Block) },
                    trailing = { DefaultMark(active == null) { store.select(null) } },
                    onClick = { store.select(null) },
                )
                names.forEach { name ->
                    val preset = remember(name, revision) { store.get(name) }
                    GroupRow(
                        name,
                        leading = { Monogram(name) },
                        trailing = {
                            IconButton(onClick = { deleting = name }) { Icon(Icons.Outlined.Delete, contentDescription = "删除预设", tint = tones.faint) }
                            DefaultMark(active?.name == name) { store.select(name) }
                        },
                        onClick = { editing = name },
                    )
                    // 已开条目占比：一眼看出预设是精简还是全开。
                    preset?.let {
                        val total = it.prompts.size.coerceAtLeast(1)
                        Row(Modifier.padding(start = 64.dp, end = 16.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            LinearProgressIndicator(
                                progress = { it.enabled.size / total.toFloat() },
                                modifier = Modifier.weight(1f).height(4.dp),
                                trackColor = tones.rule,
                                gapSize = 0.dp,
                                drawStopIndicator = {},
                            )
                            // 只写数字会被读成字数或版本号；「已开 58 / 180」把主语补上。
                            Faint("已开 ${it.enabled.size} / ${it.prompts.size}", Modifier.padding(start = 8.dp))
                        }
                    }
                }
                AddRow("导入预设", Icons.Outlined.FileDownload) { picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
            }
        }
    }
    editing?.let { name ->
        val preset = remember(name, revision) { store.get(name) }
        if (preset == null) editing = null
        else PresetSheet(preset, { editing = null }) { identifier, enabled -> store.toggle(name, identifier, enabled) }
    }
    deleting?.let { name -> Confirm("删除预设「$name」？", onConfirm = { store.delete(name) }, onDismiss = { deleting = null }) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresetSheet(preset: Preset, onDismiss: () -> Unit, onToggle: (String, Boolean) -> Unit) {
    // 筛选：全部 / 已开 / 已关；再加关键字搜索。
    var filter by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    val tones = LocalTones.current
    val shown = preset.prompts.filter {
        (filter == 0 || (filter == 1) == it.enabled) && (query.isBlank() || it.name.contains(query.trim(), ignoreCase = true))
    }
    ModalBottomSheet(dragHandle = null, 
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = tones.page,
    ) {
        Column(Modifier.fillMaxHeight(0.92f)) {
            Text(preset.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 16.dp))
            SearchBox(query, { query = it }, "搜索条目", Modifier.padding(16.dp, 10.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val labels = listOf("全部 ${preset.prompts.size}", "已开 ${preset.enabled.size}", "已关 ${preset.prompts.size - preset.enabled.size}")
                items(labels.size) { index ->
                    FilterChip(filter == index, onClick = { filter = index }, label = { Text(labels[index]) }, shape = CircleShape, colors = onChip())
                }
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.identifier }) { item ->
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                                Tag(if (item.marker) "占位" else item.role)
                                if (item.position == 1) Tag("@D${item.depth}")
                                if (!item.marker) Faint("${item.content.length}字")
                            }
                        }
                        Switch(item.enabled, onCheckedChange = { onToggle(item.identifier, it) })
                    }
                    HorizontalDivider(color = tones.rule, modifier = Modifier.padding(start = 20.dp))
                }
            }
        }
    }
}

internal fun displayName(context: android.content.Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: uri.lastPathSegment.orEmpty()
