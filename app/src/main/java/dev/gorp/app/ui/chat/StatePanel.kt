package dev.gorp.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.memory.ROW_ID
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import dev.gorp.app.ui.theme.EmptyState
import dev.gorp.app.ui.settings.InlineSegments
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.ScrollTabs
import dev.gorp.app.ui.theme.page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 面板里的一行：普通文本、一条可点开手改的记录表行、或一条可编辑/删除的纪要。 */
private sealed interface PanelLine {
    val text: String
    data class Plain(override val text: String) : PanelLine
    /** [column] 非空表示「精准编辑」：只改这一列，其余列原样保留；为空则退回整行编辑。 */
    data class Editable(override val text: String, val table: String, val index: Int, val column: String? = null, val label: String = "") : PanelLine
    /** 纪要按 [from]/[to]（楼层 id 区间）定位，[body] 是全文；点头行进编辑/删除。 */
    data class Note(override val text: String, val from: Long, val to: Long, val body: String) : PanelLine
    /** 变量区的可编辑叶子；[path] 是 stat_data 内的键路径（支持任意层嵌套），[original] 用来写回时保留类型与 MVU 数组格式。 */
    data class Variable(override val text: String, val path: List<String>, val value: String, val original: JsonElement) : PanelLine
}

/** 编辑框里的一列：数据库列名和中文标签。 */
private data class EditColumn(val name: String, val label: String)

/** 面板顶部一行切换的页签：文本页（摘要 / 变量）或一张真正的记录表。 */
private sealed interface PanelTab {
    val title: String

    /** 逐行文本，行可点开编辑（纪要、变量）。 */
    data class Text(override val title: String, val lines: List<PanelLine>) : PanelTab

    /** 记录表：列名取卡里的中文表头，行列对齐显示；点一行进编辑框。 */
    data class Grid(
        override val title: String,
        val table: String,
        val columns: List<EditColumn>,
        /** 行在 tables 里的下标 → 各列的值，顺序与 [columns] 一致。 */
        val rows: List<Pair<Int, List<String>>>,
        /** 每行的 row_id（没有就用序号），与 [rows] 一一对应。 */
        val ids: List<String>,
    ) : PanelTab
}

/** 表格单元格宽度：列多时整表横向滚动，不挤压文字；16sp 正文一行还能放下十来个汉字。 */
private val CELL_WIDTH: Dp = 200.dp

/**
 * 表格的两种视图。SillyTavern 骰子系统的「普通表格」其实是一行一张卡片、卡内「字段名 → 值」，
 * 短字段还能切成双列网格；只有列少且值短的表才适合行列网格。GoRP 两种都给，顶部可切换。
 */
private enum class TableMode(val label: String) {
    GRID("表格"), CARD("卡片"),
}

/** 卡片标题取名称类列（姓名 / 地点 / 展示文本…），没有就退到第一个非空单元格。 */
private fun cardTitle(tab: PanelTab.Grid, cells: List<String>): String {
    val nameCol = tab.columns.indexOfFirst { col ->
        listOf("名称", "姓名", "标题", "文本", "地点", "元素", "物品", "装备", "任务", "展示").any { it in col.label }
    }.takeIf { it >= 0 } ?: 0
    val text = cells.getOrNull(nameCol)?.takeIf { it.isNotBlank() }
        ?: cells.firstOrNull { it.isNotBlank() }
        ?: "（空行）"
    return if (text.length > 42) text.take(42) + "…" else text
}

/** 平板右栏 / 对话页 ⋮：最后一楼的 MVU 变量和记录表，跟着楼层实时更新。顶部一行切换页签，记录表按行列显示，行可点开手改，纪要按条编辑/删除。 */
@Composable
fun StatePanel(chatId: String, modifier: Modifier = Modifier, summaries: Boolean = true, state: Boolean = true) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val tones = LocalTones.current
    val messages by remember(chatId) { app.chats.observeMessages(chatId) }.collectAsStateWithLifecycle(emptyList())
    // 手改 / 重填都不改消息，靠这个版本号重新读表刷新面板。
    val revision by app.chats.tableRevision.collectAsStateWithLifecycle()
    var tables by remember(chatId) { mutableStateOf<TableData>(emptyMap()) }
    var notes by remember(chatId) { mutableStateOf<List<dev.gorp.app.data.memory.MemoryStore.Summary>>(emptyList()) }
    var sheetDefs by remember(chatId) { mutableStateOf<List<Sheet>>(emptyList()) }
    var editing by remember(chatId) { mutableStateOf<PanelLine.Editable?>(null) }
    var editingNote by remember(chatId) { mutableStateOf<PanelLine.Note?>(null) }
    var confirmDeleteNote by remember(chatId) { mutableStateOf(false) }
    /** 挂起的纪要写操作：(纪要, 新文本)；新文本为 null 表示删除。null 表示没有待办。 */
    var pendingNote by remember(chatId) { mutableStateOf<Pair<PanelLine.Note, String?>?>(null) }
    var editingVariable by remember(chatId) { mutableStateOf<PanelLine.Variable?>(null) }
    /** 挂起的变量写操作：(要改的那行, 新值文本)；null 表示没有待办。 */
    var pendingVariable by remember(chatId) { mutableStateOf<Pair<PanelLine.Variable, String>?>(null) }
    val alive = remember(messages) { messages.map { it.id }.toSet() }
    LaunchedEffect(messages, revision) {
        val (memory, defs) = withContext(Dispatchers.IO) {
            val cardId = app.chats.chat(chatId)?.cardId
            app.memory.load(chatId, messages.map { it.id }.toSet()) to (cardId?.let { app.chats.sheets(it) } ?: emptyList())
        }
        tables = memory.latestTables
        notes = memory.summaries
        sheetDefs = defs
    }
    // 纪要写盘在后台做，做完重新读一遍（编辑/删除都不改消息，没法靠 messages 触发刷新）。
    LaunchedEffect(pendingNote) {
        val job = pendingNote ?: return@LaunchedEffect
        val refreshed = withContext(Dispatchers.IO) {
            if (job.second == null) app.memory.removeSummary(chatId, alive, job.first.from)
            else app.memory.putSummary(chatId, alive, job.first.from, job.first.to, job.second!!)
            app.memory.load(chatId, alive).summaries
        }
        notes = refreshed
        editingNote = null
        confirmDeleteNote = false
        pendingNote = null
    }
    // 楼层 id → 第几楼（1 起）。纪要按楼 id 记，转成序号给玩家定位「第 N–M 楼」。
    fun floorNo(id: Long): String {
        val index = messages.indexOfFirst { it.id == id }
        return if (index >= 0) "${index + 1}" else "?"
    }
    // 变量快照所在的楼：改变量要写回这一楼，不能默认写最后一楼（最后一楼可能是没结算的玩家消息）。
    val variableAt = remember(messages) { messages.indexOfLast { it.variables != null } }
    // 写回用的外壳：FloorVariables.message（没有「message」壳时退回整份变量）。
    val messageVariables = remember(messages) {
        messages.getOrNull(variableAt)?.variables
            ?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            ?.let { (it["message"] as? JsonObject) ?: it }
    }
    val variables = remember(messages) {
        messages.lastOrNull { it.variables != null }?.variables?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }
            ?.let { all -> (all as? JsonObject)?.let { (it["message"] as? JsonObject)?.get("stat_data") ?: it["stat_data"] } ?: all }
    }
    // 点值 → 输入 → setVariables：在后台写回，写完提示「记录表不会自动跟着重算」。
    LaunchedEffect(pendingVariable) {
        val job = pendingVariable ?: return@LaunchedEffect
        val shown = variables as? JsonObject
        val base = messageVariables
        if (variableAt >= 0 && shown != null && base != null) {
            val edited = setAtPath(shown, job.first.path, typedValue(job.first.original, job.second))
            val nextMessage = if ("stat_data" in base) JsonObject(base + ("stat_data" to edited)) else edited
            try {
                app.chats.setVariables(chatId, "message", variableAt, nextMessage, queue = false)
                android.widget.Toast.makeText(app, "已保存", android.widget.Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                android.widget.Toast.makeText(app, "没保存：${e.message}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        editingVariable = null
        pendingVariable = null
    }
    val tabs = remember(variables, tables, notes, messages, sheetDefs, summaries, state) {
        buildList<PanelTab> {
            if (summaries && notes.isNotEmpty()) {
                // 每条纪要一个「第 N–M 楼」标题行（点它编辑/删除），后面跟全文，条与条之间空一行。
                val body = notes.flatMap { summary ->
                    val label = "第 ${floorNo(summary.from)}–${floorNo(summary.to)} 楼"
                    val paras = paragraphs(summary.text.trim())
                    listOf(PanelLine.Note(label, summary.from, summary.to, summary.text.trim())) +
                        paras.flatMapIndexed { i, p -> if (i == 0) listOf(PanelLine.Plain(p)) else listOf(PanelLine.Plain(""), PanelLine.Plain(p)) } +
                        listOf(PanelLine.Plain(""))
                }.dropLast(1)
                add(PanelTab.Text("摘要", body))
            }
            if (!state) return@buildList
            // 变量树的所有叶子都可点改：stat_data 常是嵌套对象（角色状态.某人.好感度），
            // 只把顶层标量做成可编辑会让整页一个入口都没有。按路径写回，嵌套结构原样保留。
            val varLines = buildList<PanelLine> {
                variables?.let { variableLines(it, emptyList(), 0, this) }
            }
            if (varLines.isNotEmpty()) add(PanelTab.Text("变量", varLines))
            // 每张表一个页签：列用卡里定义的中文表头，卡里没写的列按实际数据键补上，
            // 这样卡内脚本 / 骰子系统自己定义的表也能显示成表格，不用写死列名。
            tables.filterValues { it.isNotEmpty() }.forEach { (name, rows) ->
                val schema = sheetDefs.firstOrNull {
                    it.schema.table == name || it.schema.table == name.substringAfterLast('.')
                }?.schema
                val defined = schema?.columns.orEmpty().filter { it.name != ROW_ID }
                    .map { EditColumn(it.name, it.label) }
                val extra = rows.flatMap { it.keys }.distinct()
                    .filter { key -> key != ROW_ID && defined.none { it.name.equals(key, ignoreCase = true) } }
                    .map { EditColumn(it, it) }
                val columns = defined + extra
                add(PanelTab.Grid(
                    title = schema?.label?.takeIf { it.isNotBlank() } ?: name.substringAfterLast('.'),
                    table = name,
                    columns = columns,
                    rows = rows.mapIndexed { index, row -> index to columns.map { row[it.name].orEmpty() } },
                    ids = rows.mapIndexed { index, row -> row[ROW_ID]?.ifBlank { null } ?: "${index + 1}" },
                ))
            }
        }
    }
    if (tabs.isEmpty()) {
        // 单独打开某一块（对话页 ⋮ 里）时给个空状态，侧栏里就整块不显示。
        if (!summaries || !state) {
            val what = when {
                summaries && !state -> "无纪要"
                // 「无数据」看不出是什么没有；这里是记录表，说清楚是哪一样空了。
                state && !summaries -> "还没有记录表"
                else -> "无内容"
            }
            Text(what, style = MaterialTheme.typography.bodyMedium, color = tones.faint, modifier = modifier.padding(24.dp))
        }
        return
    }
    // 默认落在第一张表：玩家点「变量与表格」是想看表，不是看摘要 / 变量。
    var picked by remember(chatId) { mutableStateOf<Int?>(null) }
    val selected = (picked ?: (tabs.indexOfFirst { it is PanelTab.Grid }.takeIf { it >= 0 } ?: 0))
        .coerceIn(0, tabs.lastIndex)
    /** 视图覆盖：null = 按表自动选（列多或长文本 → 卡片），玩家切过就记住。 */
    var modeOverride by remember(chatId) { mutableStateOf<TableMode?>(null) }
    SelectionContainer(if (summaries && state) modifier.page().statusBarsPadding() else modifier) {
        Column(Modifier.fillMaxWidth()) {
            if (tabs.size > 1) {
                // 一张表一个标签：切换看哪张表，不是筛内容。
                ScrollTabs(
                    items = tabs.map { it.title },
                    selected = selected,
                    onSelect = { picked = it },
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            when (val tab = tabs[selected]) {
                is PanelTab.Text -> Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    tab.lines.forEach { line ->
                        val click = when (line) {
                            is PanelLine.Editable -> Modifier.clickable { editing = line }
                            is PanelLine.Note -> Modifier.clickable { editingNote = line; confirmDeleteNote = false }
                            is PanelLine.Variable -> Modifier.clickable { editingVariable = line }
                            else -> Modifier
                        }
                        Text(
                            line.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (line is PanelLine.Plain) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth().then(click).padding(horizontal = 16.dp, vertical = 3.dp),
                        )
                    }
                }
                is PanelTab.Grid -> Column(Modifier.fillMaxWidth().weight(1f)) {
                    // 默认卡片：一行一卡才读得了长文本；想看紧凑行列网格可手动切「表格」，切过就记住。
                    val mode = modeOverride ?: TableMode.CARD
                    // 一行工具条：数据规模 + 视图切换。跟着骰子系统把「切换视图」放在表格页顶部。
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "${tab.rows.size} 行 · ${tab.columns.size} 列",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        InlineSegments(
                            options = TableMode.values().map { it to it.label },
                            selected = mode,
                            onSelect = { modeOverride = it },
                        )
                    }
                    when (mode) {
                        TableMode.CARD -> CardTable(tab) { rowIndex, colIndex ->
                            tab.columns.getOrNull(colIndex)?.let { col ->
                                editing = PanelLine.Editable("", tab.table, rowIndex, col.name, col.label)
                            }
                        }
                        TableMode.GRID -> {
                            GridTable(tab) { rowIndex, colIndex ->
                                tab.columns.getOrNull(colIndex)?.let { col ->
                                    editing = PanelLine.Editable("", tab.table, rowIndex, col.name, col.label)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 点一行 → 每列一个输入框 → 保存。整表交给 ChatEngine.editTables 过一遍 TableSql 校验再写回该楼。
    editing?.let { line ->
        val row = tables[line.table].orEmpty().getOrNull(line.index)
        if (row == null) {
            editing = null
        } else {
            val columns = sheetDefs.firstOrNull { it.schema.table == line.table }?.schema?.columns
                ?.filter { it.name != ROW_ID }?.map { EditColumn(it.name, it.label) }
                ?: row.keys.filter { it != ROW_ID }.map { EditColumn(it, it) }
            val targets = columns.filter { line.column == null || it.name == line.column }
            var values by remember(line) { mutableStateOf(targets.associate { it.name to (row[it.name] ?: "") }) }
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text(line.label.ifBlank { "编辑" }) },
                text = {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        targets.forEach { col ->
                            OutlinedTextField(
                                value = values[col.name] ?: "",
                                onValueChange = { values = values + (col.name to it) },
                                label = { Text(col.label) },
                                minLines = 1, maxLines = 8,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val rows = tables[line.table].orEmpty().toMutableList()
                        if (line.index in rows.indices) {
                            // 从原行复制，只覆盖点中的那一格：ROW_ID 和卡内脚本自定义的额外列都不动。
                            val newRow = row.toMutableMap()
                            targets.forEach { col ->
                                val v = values[col.name]
                                if (v.isNullOrEmpty()) newRow.remove(col.name) else newRow[col.name] = v
                            }
                            rows[line.index] = newRow
                            val newData = tables.toMutableMap().also { it[line.table] = rows }
                            app.chats.editTables(chatId, messages.lastOrNull()?.id ?: 0L, newData)
                        }
                        editing = null
                    }) { Text("保存") }
                },
                dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } },
            )
        }
    }

    // 纪要按条编辑 / 删除：先确认删除，避免误删不可恢复的一段回忆。
    editingNote?.let { note ->
        var text by remember(note) { mutableStateOf(note.body) }
        if (!confirmDeleteNote) {
            AlertDialog(
                onDismissRequest = { editingNote = null },
                title = { Text("第 ${floorNo(note.from)}–${floorNo(note.to)} 楼") },
                text = {
                    OutlinedTextField(
                        text, { text = it },
                        label = { Text("纪要内容") },
                        minLines = 4, maxLines = 10,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { pendingNote = Pair<PanelLine.Note, String?>(note, text.trim()) }) { Text("保存") }
                },
                dismissButton = {
                    androidx.compose.foundation.layout.Row {
                        TextButton(onClick = { editingNote = null }) { Text("取消") }
                        TextButton(onClick = { confirmDeleteNote = true }) { Text("删除") }
                    }
                },
            )
        } else {
            AlertDialog(
                onDismissRequest = { confirmDeleteNote = false },
                title = { Text("删除这一条纪要？") },
                text = { Text("删除后不能恢复。") },
                confirmButton = {
                    TextButton(onClick = { pendingNote = Pair<PanelLine.Note, String?>(note, null) }) { Text("删除") }
                },
                dismissButton = { TextButton(onClick = { confirmDeleteNote = false }) { Text("返回") } },
            )
        }
    }

    // 变量区：点值 → 输入 → 保存。走 ChatEngine.setVariables（type=message, queue = false），生成中会明确拒绝。
    editingVariable?.let { variable ->
        var text by remember(variable) { mutableStateOf(variable.value) }
        AlertDialog(
            onDismissRequest = { editingVariable = null },
            title = { Text(variable.path.joinToString(" / ")) },
            text = {
                OutlinedTextField(
                    text, { text = it },
                    label = { Text("新值") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = { pendingVariable = Pair<PanelLine.Variable, String>(variable, text) }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editingVariable = null }) { Text("取消") } },
        )
    }
}

/** 真正的表格：表头一行列名，下面每行一格一格的值；列多时整表横向滚动。
 *  每个单元格单独可点，进编辑框时只带这一列，不会把整行字段一起摊开。 */
@Composable
private fun GridTable(tab: PanelTab.Grid, onCell: (rowIndex: Int, colIndex: Int) -> Unit) {
    val tones = LocalTones.current
    val horizontal = rememberScrollState()
    val vertical = rememberScrollState()
    val fullWidth = 44.dp + CELL_WIDTH * tab.columns.size
    Column(Modifier.fillMaxWidth().horizontalScroll(horizontal).verticalScroll(vertical).padding(bottom = 16.dp)) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
            GridCell("#", 44.dp, true)
            tab.columns.forEach { GridCell(it.label, CELL_WIDTH, true) }
        }
        HorizontalDivider(Modifier.width(fullWidth), color = tones.rule)
        tab.rows.forEachIndexed { i, (index, cells) ->
            Row(
                Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GridCell(tab.ids.getOrElse(i) { "${i + 1}" }, 44.dp, false)
                tab.columns.forEachIndexed { ci, col ->
                    val value = cells.getOrElse(ci) { "" }
                    GridCell(value.ifBlank { "—" }, CELL_WIDTH, false,
                        onClick = { onCell(index, ci) }, column = col.label)
                }
            }
            HorizontalDivider(Modifier.width(fullWidth), color = tones.rule)
        }
        if (tab.rows.isEmpty()) EmptyState("无记录")
    }
}

/**
 * 卡片视图：一行一张卡，卡内是「字段名 → 值」的字段行，长文本整行换行不截断。
 * 对齐 SillyTavern 骰子系统 `acu-data-card` 的读法（顶部卡片标题、字段标签与值分离、整卡可点编辑），
 * 手机单列天然等价于它的「长字段占满整行」。
 */
/**
 * 纪要常常是一次写满三百字的一整段，整段读下来找不到头。按句末切段，每段一百字上下：
 * 一屏里能看见两三个段落，扫读时知道自己读到哪儿了。短行原样留着。
 */
private fun paragraphs(text: String, size: Int = 110): List<String> = text.lines().flatMap { line ->
    val trimmed = line.trim()
    if (trimmed.length <= size) listOf(line) else {
        val out = mutableListOf<String>()
        val buffer = StringBuilder()
        Regex("[^。！？!?…]*(?:[。！？!?…]+|$)").findAll(trimmed).forEach { match ->
            val sentence = match.value
            if (sentence.isEmpty()) return@forEach
            if (buffer.isNotEmpty() && buffer.length + sentence.length > size) { out += buffer.toString(); buffer.clear() }
            buffer.append(sentence)
        }
        if (buffer.isNotEmpty()) out += buffer.toString()
        out.ifEmpty { listOf(line) }
    }
}

/** 卡片视图先露几个字段；其余折起来。 */
private const val FIELDS_SHOWN = 3

@Composable
private fun CardTable(tab: PanelTab.Grid, onCell: (rowIndex: Int, colIndex: Int) -> Unit) {
    val tones = LocalTones.current
    if (tab.rows.isEmpty()) {
        EmptyState("无记录")
        return
    }
    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(tab.rows, key = { _, (index, _) -> index }) { i, (index, cells) ->
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(tones.raised)
                    .border(1.dp, tones.rule, RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "#${tab.ids.getOrElse(i) { "${i + 1}" }}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        cardTitle(tab, cells),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                }
                HorizontalDivider(color = tones.rule)
                // 一张卡不摊开所有字段：六个字段铺满一整屏，翻一次只看得到一个人。
                // 先露前三个（名字、状态这类最常看的），其余折进「还有 N 项」，要看再点开。
                // 只有一行的表（主角状态这类）没有「翻一屏只看一个人」的问题，直接摊开，省一次点。
                val open = remember(index, tab.rows.size) { mutableStateOf(tab.rows.size == 1) }
                val shown = if (open.value) tab.columns.indices.toList() else tab.columns.indices.take(FIELDS_SHOWN)
                shown.forEach { ci ->
                    val col = tab.columns[ci]
                    val value = cells.getOrElse(ci) { "" }
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClickLabel = "编辑${col.label}") { onCell(index, ci) }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                    ) {
                        Text(col.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value.ifBlank { "—" }, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
                val rest = tab.columns.size - FIELDS_SHOWN
                if (rest > 0) Text(
                    if (open.value) "收起" else "还有 $rest 项",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { open.value = !open.value }.padding(vertical = 4.dp, horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun GridCell(text: String, width: Dp, header: Boolean, onClick: (() -> Unit)? = null, column: String = "") {
    // 正文用 16sp / onSurfaceVariant；数据格各自可点，onClickLabel 让读屏知道改的是哪一列。
    Text(
        text,
        style = if (header) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyLarge,
        fontWeight = if (header) FontWeight.SemiBold else null,
        color = if (header) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .width(width)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = "编辑$column") { onClick() } else Modifier)
            .padding(horizontal = 6.dp, vertical = if (onClick != null) 8.dp else 0.dp),
    )
}

/** 改标量时尽量保留原来的类型（数字别悄悄变成字符串）；MVU 的 [值, "说明"] 只改值，说明原样留着。 */
private fun typedValue(original: JsonElement, text: String): JsonElement {
    if (original is JsonArray && original.size == 2 && original[0] is JsonPrimitive) {
        return JsonArray(listOf(typedValue(original[0], text), original[1]))
    }
    val primitive = original as? JsonPrimitive ?: return JsonPrimitive(text)
    if (primitive.isString) return JsonPrimitive(text)
    if (primitive.content == "true" || primitive.content == "false") return JsonPrimitive(text.equals("true", ignoreCase = true))
    if (primitive.content.toLongOrNull() != null) return text.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(text)
    if (primitive.content.toDoubleOrNull() != null) return text.toDoubleOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(text)
    return JsonPrimitive(text)
}

/** 变量树展开成行：叶子（含 MVU `[值, 说明]`）可点改，分组行只读；缩进保留层级关系。 */
private fun variableLines(element: JsonElement, path: List<String>, depth: Int, out: MutableList<PanelLine>) {
    // 每层缩进一个全角空格（约 14dp，原来两个半角空格只有 6dp，看不出层级）。
    val pad = "\u3000".repeat(depth)
    when (element) {
        is JsonObject -> element.filterValues { !empty(it) }.forEach { (key, value) ->
            val shown = leaf(value)
            if (shown != null) out.add(PanelLine.Variable("$pad$key：$shown", path + key, shown, value))
            else {
                out.add(PanelLine.Plain("$pad$key"))
                variableLines(value, path + key, depth + 1, out)
            }
        }
        is JsonArray -> element.forEachIndexed { i, value ->
            val shown = leaf(value)
            if (shown != null) out.add(PanelLine.Variable("$pad#$i：$shown", path + i.toString(), shown, value))
            else {
                out.add(PanelLine.Plain("$pad#$i"))
                variableLines(value, path + i.toString(), depth + 1, out)
            }
        }
        is JsonPrimitive -> out.add(PanelLine.Variable("$pad${element.content}", path, element.content, element))
    }
}

/** 按 [path] 精确替换 stat_data 里的一个叶子，其余层级与键顺序原样保留。 */
private fun setAtPath(root: JsonObject, path: List<String>, value: JsonElement): JsonObject {
    val head = path.firstOrNull() ?: return root
    val rest = path.drop(1)
    if (rest.isEmpty()) return JsonObject(root + (head to value))
    val child = root[head]
    val next = when (child) {
        is JsonObject -> setAtPath(child, rest, value)
        is JsonArray -> {
            val i = rest.singleOrNull()?.toIntOrNull()
            if (i != null && i in child.indices) JsonArray(child.mapIndexed { index, e -> if (index == i) value else e }) else child
        }
        else -> value
    }
    return JsonObject(root + (head to next))
}

private fun empty(element: JsonElement): Boolean = when (element) {
    is JsonPrimitive -> element.content.isBlank() || element.content == "null"
    is JsonArray -> element.all(::empty)
    is JsonObject -> element.values.all(::empty)
}

private fun leaf(element: JsonElement): String? = when {
    element is JsonPrimitive -> element.content
    element is JsonArray && element.size == 2 && element[0] is JsonPrimitive && element[1] is JsonPrimitive -> (element[0] as JsonPrimitive).content
    element is JsonArray && element.all { it is JsonPrimitive } && element.size <= 6 -> element.joinToString("、") { (it as JsonPrimitive).content }
    else -> null
}
