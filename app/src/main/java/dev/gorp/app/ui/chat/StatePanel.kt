package dev.gorp.app.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.memory.ROW_ID
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import dev.gorp.app.ui.theme.LocalTones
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
    data class Editable(override val text: String, val table: String, val index: Int) : PanelLine
    /** 纪要按 [from]/[to]（楼层 id 区间）定位，[body] 是全文；点头行进编辑/删除。 */
    data class Note(override val text: String, val from: Long, val to: Long, val body: String) : PanelLine
    /** 变量区可点开改值的顶层标量；[original] 用来写回时保留原来的类型。 */
    data class Variable(override val text: String, val key: String, val value: String, val original: JsonElement) : PanelLine
}

/** 编辑框里的一列：数据库列名和中文标签。 */
private data class EditColumn(val name: String, val label: String)

/** 平板右栏：最后一楼的 MVU 变量和记录表，跟着楼层实时更新。分组可折叠；记录表行可点开手改，纪要按条编辑/删除。 */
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
    val folded = remember(chatId) { mutableStateMapOf<String, Boolean>() }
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
            val edited = JsonObject(shown + (job.first.key to typedValue(job.first.original, job.second)))
            val nextMessage = if ("stat_data" in base) JsonObject(base + ("stat_data" to edited)) else edited
            try {
                app.chats.setVariables(chatId, "message", variableAt, nextMessage)
                android.widget.Toast.makeText(app, "变量已保存；记录表不会自动重算，可在楼层菜单「重填本楼记录表」重算", android.widget.Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                android.widget.Toast.makeText(app, "没保存：${e.message}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        editingVariable = null
        pendingVariable = null
    }
    val groups = remember(variables, tables, notes, messages) {
        buildList<Pair<String, List<PanelLine>>> {
            if (summaries && notes.isNotEmpty()) {
                // 每条纪要一个「第 N–M 楼」标题行（点它编辑/删除），后面跟全文，条与条之间空一行。
                val body = notes.flatMap { summary ->
                    val label = "第 ${floorNo(summary.from)}–${floorNo(summary.to)} 楼"
                    listOf(PanelLine.Note("$label · 编辑/删除", summary.from, summary.to, summary.text.trim())) +
                        summary.text.trim().lines().map { PanelLine.Plain(it) } + listOf(PanelLine.Plain(""))
                }.dropLast(1)
                add("摘要" to body)
            }
            if (!state) return@buildList
            (variables as? JsonObject)?.filterValues { !empty(it) }?.forEach { (key, value) ->
                // 顶层标量（金币、体力这类）点一下就能改；嵌套对象 / 数组仍只读，免得改坏复杂的结构。
                val body = if (value is JsonPrimitive) {
                    listOf(PanelLine.Variable("$key：${value.content} · 点击修改", key, value.content, value))
                } else {
                    lines(value, 0).map { PanelLine.Plain(it) }
                }
                add(key to body)
            } ?: variables?.let { add("变量" to lines(it, 0).map { PanelLine.Plain(it) }) }
            // 每张表一个分组，每条记录一行；点这一行弹出「列名：值」编辑框。
            tables.filterValues { it.isNotEmpty() }.forEach { (name, rows) ->
                val body = rows.mapIndexed { index, row ->
                    val text = row.filterKeys { it != ROW_ID }.entries.joinToString("   ") { (k, v) -> "$k：$v" }.ifBlank { "（空行）" }
                    PanelLine.Editable(text, name, index)
                }
                add(name.substringAfterLast('.') to body)
            }
        }
    }
    if (groups.isEmpty()) {
        // 单独打开某一块（对话页 ⋮ 里）时给个空状态，侧栏里就整块不显示。
        if (!summaries || !state) {
            val what = when {
                summaries && !state -> "这一局还没有纪要。攒够几轮会写一条，点开就能改。"
                state && !summaries -> "这一局还没有变量和记录表。落楼后填表写进去的内容会显示在这里。"
                else -> "这里还没有内容。"
            }
            Text(what, style = MaterialTheme.typography.bodyMedium, color = tones.faint, modifier = modifier.padding(24.dp))
        }
        return
    }
    SelectionContainer(if (summaries && state) modifier.page().statusBarsPadding() else modifier) {
        LazyColumn(Modifier.padding(top = 8.dp)) {
            groups.forEach { (title, body) ->
                item(key = "h:$title") {
                    val open = folded[title] != true
                    Text(
                        (if (open) "▾ " else "▸ ") + title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.fillMaxWidth().clickable { folded[title] = open }.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                if (folded[title] != true) items(body) { line ->
                    val click = when (line) {
                        is PanelLine.Editable -> Modifier.clickable { editing = line }
                        is PanelLine.Note -> Modifier.clickable { editingNote = line; confirmDeleteNote = false }
                        is PanelLine.Variable -> Modifier.clickable { editingVariable = line }
                        else -> Modifier
                    }
                    Text(
                        line.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = tones.faint,
                        modifier = Modifier.fillMaxWidth().then(click).padding(horizontal = 16.dp, vertical = 1.dp),
                    )
                }
                item(key = "d:$title") { HorizontalDivider(Modifier.padding(top = 8.dp), color = tones.rule) }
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
            var values by remember(line) { mutableStateOf(columns.associate { it.name to (row[it.name] ?: "") }) }
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text("编辑这一行") },
                text = {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        columns.forEach { col ->
                            OutlinedTextField(
                                value = values[col.name] ?: "",
                                onValueChange = { values = values + (col.name to it) },
                                label = { Text(col.label) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val rows = tables[line.table].orEmpty().toMutableList()
                        if (line.index in rows.indices) {
                            val newRow = buildMap {
                                row[ROW_ID]?.let { put(ROW_ID, it) }
                                columns.forEach { col -> values[col.name]?.takeIf { it.isNotEmpty() }?.let { put(col.name, it) } }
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
                title = { Text("编辑纪要 · 第 ${floorNo(note.from)}–${floorNo(note.to)} 楼") },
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

    // 变量区：点值 → 输入 → 保存。走 ChatEngine.setVariables（type=message），生成中会明确拒绝。
    editingVariable?.let { variable ->
        var text by remember(variable) { mutableStateOf(variable.value) }
        AlertDialog(
            onDismissRequest = { editingVariable = null },
            title = { Text("修改变量 · ${variable.key}") },
            text = {
                OutlinedTextField(
                    text, { text = it },
                    label = { Text("新值（数字 / 布尔按原来的类型写回）") },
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

/** 改标量时尽量保留原来的类型（数字别悄悄变成字符串）；认不出就按文本存。 */
private fun typedValue(original: JsonElement, text: String): JsonPrimitive {
    val primitive = original as? JsonPrimitive ?: return JsonPrimitive(text)
    if (primitive.isString) return JsonPrimitive(text)
    if (primitive.content == "true" || primitive.content == "false") return JsonPrimitive(text.equals("true", ignoreCase = true))
    if (primitive.content.toLongOrNull() != null) return text.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(text)
    if (primitive.content.toDoubleOrNull() != null) return text.toDoubleOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(text)
    return JsonPrimitive(text)
}

/** 变量树压成缩进的行；MVU 的 [值, "说明"] 只显示值。 */
private fun lines(element: JsonElement, depth: Int): List<String> {
    val pad = "  ".repeat(depth)
    return when (element) {
        is JsonObject -> element.filterValues { !empty(it) }.flatMap { (key, value) ->
            val leaf = leaf(value)
            if (leaf != null) listOf("$pad$key：$leaf") else listOf("$pad$key") + lines(value, depth + 1)
        }
        is JsonArray -> leaf(element)?.let { listOf(pad + it) } ?: element.flatMapIndexed { i, value ->
            leaf(value)?.let { listOf("$pad- $it") } ?: (listOf("$pad#${i + 1}") + lines(value, depth + 1))
        }
        is JsonPrimitive -> listOf(pad + element.content)
    }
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
