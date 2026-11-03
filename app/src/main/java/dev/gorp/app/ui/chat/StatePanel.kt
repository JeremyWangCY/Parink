package dev.gorp.app.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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

/** 平板右栏：最后一楼的 MVU 变量和记录表，跟着楼层实时更新。分组可折叠。 */
@Composable
fun StatePanel(chatId: String, modifier: Modifier = Modifier, summaries: Boolean = true, state: Boolean = true) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val tones = LocalTones.current
    val messages by remember(chatId) { app.chats.observeMessages(chatId) }.collectAsStateWithLifecycle(emptyList())
    var tables by remember(chatId) { mutableStateOf<TableData>(emptyMap()) }
    var notes by remember(chatId) { mutableStateOf<List<String>>(emptyList()) }
    val folded = remember(chatId) { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(messages) {
        val memory = withContext(Dispatchers.IO) { app.memory.load(chatId, messages.map { it.id }.toSet()) }
        tables = memory.latestTables
        notes = memory.summaries.map { it.text.trim() }
    }
    val variables = remember(messages) {
        messages.lastOrNull { it.variables != null }?.variables?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }
            ?.let { all -> (all as? JsonObject)?.let { (it["message"] as? JsonObject)?.get("stat_data") ?: it["stat_data"] } ?: all }
    }
    val groups = remember(variables, tables, notes) {
        buildList {
            if (summaries && notes.isNotEmpty()) add("摘要" to notes.flatMap { it.lines() + "" }.dropLast(1))
            if (!state) return@buildList
            (variables as? JsonObject)?.filterValues { !empty(it) }?.forEach { (key, value) -> add(key to lines(value, 0)) }
                ?: variables?.let { add("变量" to lines(it, 0)) }
            tables.filterValues { it.isNotEmpty() }.forEach { (name, rows) ->
                add(name.substringAfterLast('.') to rows.flatMap { row -> row.filterKeys { it != "row_id" }.map { (k, v) -> "$k：$v" } + "" }.dropLast(1))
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
                    Text(line, style = MaterialTheme.typography.bodySmall, color = tones.faint, modifier = Modifier.padding(horizontal = 16.dp, vertical = 1.dp))
                }
                item(key = "d:$title") { HorizontalDivider(Modifier.padding(top = 8.dp), color = tones.rule) }
            }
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
