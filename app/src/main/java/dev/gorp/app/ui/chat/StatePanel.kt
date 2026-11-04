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

/** 面板里的一行：普通文本，或一条可点开手改的记录表行。 */
private sealed interface PanelLine {
    val text: String
    data class Plain(override val text: String) : PanelLine
    data class Editable(override val text: String, val table: String, val index: Int) : PanelLine
}

/** 编辑框里的一列：数据库列名和中文标签。 */
private data class EditColumn(val name: String, val label: String)

/** 平板右栏：最后一楼的 MVU 变量和记录表，跟着楼层实时更新。分组可折叠；记录表行可点开手改。 */
@Composable
fun StatePanel(chatId: String, modifier: Modifier = Modifier, summaries: Boolean = true, state: Boolean = true) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val tones = LocalTones.current
    val messages by remember(chatId) { app.chats.observeMessages(chatId) }.collectAsStateWithLifecycle(emptyList())
    // 手改 / 重填都不改消息，靠这个版本号重新读表刷新面板。
    val revision by app.chats.tableRevision.collectAsStateWithLifecycle()
    var tables by remember(chatId) { mutableStateOf<TableData>(emptyMap()) }
    var notes by remember(chatId) { mutableStateOf<List<String>>(emptyList()) }
    var sheetDefs by remember(chatId) { mutableStateOf<List<Sheet>>(emptyList()) }
    var editing by remember(chatId) { mutableStateOf<PanelLine.Editable?>(null) }
    val folded = remember(chatId) { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(messages, revision) {
        val (memory, defs) = withContext(Dispatchers.IO) {
            val cardId = app.chats.chat(chatId)?.cardId
            app.memory.load(chatId, messages.map { it.id }.toSet()) to (cardId?.let { app.chats.sheets(it) } ?: emptyList())
        }
        tables = memory.latestTables
        notes = memory.summaries.map { it.text.trim() }
        sheetDefs = defs
    }
    val variables = remember(messages) {
        messages.lastOrNull { it.variables != null }?.variables?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }
            ?.let { all -> (all as? JsonObject)?.let { (it["message"] as? JsonObject)?.get("stat_data") ?: it["stat_data"] } ?: all }
    }
    val groups = remember(variables, tables, notes) {
        buildList<Pair<String, List<PanelLine>>> {
            if (summaries && notes.isNotEmpty()) add("摘要" to notes.flatMap { it.lines() + "" }.dropLast(1).map { PanelLine.Plain(it) })
            if (!state) return@buildList
            (variables as? JsonObject)?.filterValues { !empty(it) }?.forEach { (key, value) -> add(key to lines(value, 0).map { PanelLine.Plain(it) }) }
                ?: variables?.let { add("变量" to lines(it, 0).map { PanelLine.Plain(it) }) }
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
        if (!summaries || !state) Text("还没有", style = MaterialTheme.typography.bodyMedium, color = tones.faint, modifier = modifier.padding(24.dp))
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
                    val click = if (line is PanelLine.Editable) Modifier.clickable { editing = line } else Modifier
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
