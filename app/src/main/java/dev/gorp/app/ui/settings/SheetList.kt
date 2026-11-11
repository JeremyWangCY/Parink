package dev.gorp.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.chat.TableSchedule
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.SheetStore
import dev.gorp.app.ui.theme.Feedback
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
    val revision by store.revision.collectAsStateWithLifecycle()
    var viewing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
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
                Feedback.failure("导入", e)
                return@launch
            }
            Feedback.show(message)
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
                    // 带上版本号：导入覆盖同名模板后，副标题跟着换（N4）。读文件在 IO 线程。
                    val sheets = rememberLoaded(name, revision) { store.get(name) }
                    GroupRow(
                        name,
                        subtitle = sheets?.joinToString("、") { it.name },
                        // 原来行首放的是子表数量，两行都是「1」，看着像序号又像 bug。改成模板名首字，和预设、卡列表一致；
                        // 有几张表下面那行直接列着名字。
                        leading = { Monogram(name) },
                        // 内置模板的名字本身就写着「（内置）」，再挂一个同样的标签只是重复；它删不了，⋮ 里也就没有删除。
                        // 另存、删除收进 ⋮：行尾只剩 ⋮ 和单选圈两个固定槽位，删除标红，不和单选圈挨着。
                        trailing = {
                            RowMenu(
                                listOfNotNull(
                                    MenuItem("另存副本") {
                                        scope.launch {
                                            runCatching { withContext(Dispatchers.IO) { store.copy(name) } }
                                                .onSuccess { Feedback.show("已另存为：$it") }
                                                .onFailure { Feedback.failure("另存", it) }
                                        }
                                    },
                                    MenuItem("删除", danger = true) { deleting = name }.takeIf { name != SheetStore.BUILTIN },
                                ),
                            )
                            DefaultMark(active == name) { store.select(name) }
                        },
                        onClick = { viewing = name },
                    )
                }
                AddRow("导入表格模板", Icons.Outlined.FileDownload) { picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
            }
        }
    }
    viewing?.let { name -> store.get(name)?.let { SheetsSheet(it, title = name) { viewing = null } } ?: run { viewing = null } }
    deleting?.let { name -> Confirm("删除表格模板「$name」？", onConfirm = { store.delete(name) }, onDismiss = { deleting = null }) }
}

/** 一套模板的各表：顶上模板名，每张表一张卡。各表说明开头那句一样时（模板的通用规则）只在顶上写一次。 */
@Composable
internal fun SheetsSheet(sheets: List<Sheet>, title: String? = null, onDismiss: () -> Unit) {
    val lead = remember(sheets) { sharedLead(sheets.map { it.note }) }
    BottomSheet(onDismiss = onDismiss) {
        LazyColumn(Modifier.fillMaxHeight(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null || lead != null) item(key = "title") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                    lead?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            items(sheets, key = { it.name }) { sheet -> SheetCard(sheet, note = lead?.let { sheet.note.trim().removePrefix(it).trim() } ?: sheet.note) }
        }
    }
}

/** 两张表以上、说明的第一句全都一样时返回这句（含句号），否则 null。 */
internal fun sharedLead(notes: List<String>): String? {
    if (notes.size < 2) return null
    val leads = notes.map { note -> note.trim().let { text -> text.indexOf('。').takeIf { it >= 0 }?.let { text.substring(0, it + 1) } } }
    val first = leads.first() ?: return null
    return first.takeIf { lead -> lead.length > 1 && leads.all { it == lead } }
}

/**
 * 表卡片表名下的白话说明：更新频率一定写；「给模型看」和「行数」只在例外时才写（平时全文给、行数不限，就不提）。
 * 频率用表自己的默认（没设过：纪要类每 5 层、其余每层）；卡里逐表覆盖的值在填表管理里看。
 */
internal fun sheetFacts(sheet: Sheet): List<String> = buildList {
    val every = TableSchedule.frequency(sheet, emptyMap(), 1)
    add(if (every <= 1) "每层更新" else "每 $every 层更新")
    if (sheet.keyed) add("平时只给模型看索引，正文提到某一行时才给全文")
    sheet.schema.maxRows?.let { add(if (it == 1) "只有 1 行" else "最多 $it 行") }
}

/** 一张表：表名和白话说明，列名是一行表头字（不做成胶囊，免得像能点的 chip），备注在最下。 */
@Composable
internal fun SheetCard(sheet: Sheet, note: String = sheet.note) {
    val tones = LocalTones.current
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(tones.raised).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(sheet.name, style = MaterialTheme.typography.titleSmall)
            // 表名下一行白话小字：多数表只有「每层更新」；只有例外（只给索引、行数有上限）才多一行。
            sheetFacts(sheet).forEach { Text(it, style = MaterialTheme.typography.labelMedium, color = tones.faint) }
        }
        Text(
            sheet.schema.columns.filter { it.name != "row_id" }.joinToString("  ·  ") { it.label },
            style = MaterialTheme.typography.labelMedium,
            color = tones.faint,
        )
        if (note.isNotBlank()) Text(note.trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
