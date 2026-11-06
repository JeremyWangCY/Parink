package dev.gorp.app.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.SheetStore
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 记录表模板：导入 TavernDB 模板 JSON，带勾的是默认模板，点开看各表的列和规则。 */
@Composable
fun SheetList(store: SheetStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val names by store.all.collectAsStateWithLifecycle()
    val active by store.active.collectAsStateWithLifecycle()
    var viewing by remember { mutableStateOf<String?>(null) }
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
                    "不填表",
                    first = true,
                    leading = { Monogram("", Icons.Outlined.Block) },
                    trailing = { DefaultMark(active.isEmpty()) { store.select(null) } },
                    onClick = { store.select(null) },
                )
                names.forEach { name ->
                    val sheets = remember(name) { store.get(name) }
                    GroupRow(
                        name,
                        subtitle = sheets?.joinToString("、") { it.name },
                        // 原来行首放的是子表数量，两行都是「1」，看着像序号又像 bug。改成模板名首字，和预设、卡列表一致；
                        // 有几张表下面那行直接列着名字。
                        leading = { Monogram(name) },
                        trailing = {
                            IconButton(onClick = {
                                val copied = runCatching { store.copy(name) }
                                Toast.makeText(context, copied.fold({ "已另存为：$it" }, { "另存失败：${it.message}" }), Toast.LENGTH_SHORT).show()
                            }) { Icon(Icons.Outlined.ContentCopy, contentDescription = "另存副本", tint = tones.faint) }
                            if (name != SheetStore.BUILTIN) IconButton(onClick = { deleting = name }) { Icon(Icons.Outlined.Delete, contentDescription = "删除模板", tint = tones.faint) }
                            DefaultMark(active == name) { store.select(name) }
                        },
                        onClick = { viewing = name },
                    )
                }
                AddRow("导入表格模板", Icons.Outlined.FileDownload) { picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
            }
        }
    }
    viewing?.let { name -> store.get(name)?.let { SheetsSheet(it) { viewing = null } } ?: run { viewing = null } }
    deleting?.let { name -> Confirm("删除表格模板「$name」？", onConfirm = { store.delete(name) }, onDismiss = { deleting = null }) }
}

/** 各表一张卡：表名和规则标记，列名做成胶囊，备注在最下。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SheetsSheet(sheets: List<Sheet>, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    ModalBottomSheet(dragHandle = null, onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = tones.page) {
        LazyColumn(Modifier.fillMaxHeight(0.92f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(sheets, key = { it.name }) { sheet -> SheetCard(sheet) }
        }
    }
}

/** 一张表：表名和规则标记，列名做成胶囊，备注在最下。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SheetCard(sheet: Sheet) {
    val tones = LocalTones.current
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(tones.raised).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(sheet.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (sheet.periodic) Tag("随总结")
            if (sheet.keyed) Tag("按行触发")
            sheet.schema.maxRows?.let { Tag("限 $it 行", warn = true) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            sheet.schema.columns.filter { it.name != "row_id" }.forEach { column ->
                Text(
                    column.label,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.clip(CircleShape).background(tones.page).padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        if (sheet.note.isNotBlank()) Text(sheet.note.trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
