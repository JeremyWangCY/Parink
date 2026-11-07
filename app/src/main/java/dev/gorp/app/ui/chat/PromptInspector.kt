package dev.gorp.app.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gorp.app.chat.ChatEngine
import dev.gorp.app.chat.Mvu
import dev.gorp.app.chat.WorldBook
import dev.gorp.app.data.card.HelperEntries
import dev.gorp.app.data.db.MessageEntity
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.ui.theme.ContentPage
import dev.gorp.app.ui.settings.GorpSwitch
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.text.DateFormat
import java.util.Date

/**
 * 提示词面板，对照酒馆里常用的「字数统计」脚本：消息字数、最近一次实际发出的提示词、
 * 卡绑定的世界书条目（激活 / 启用未激活 / 未启用）和条目编辑。条目读写走和卡片页面同一套 TavernHelper 接口。
 */
class Inspector(
    val prompt: Prompt?,
    /** 发出时间；0 表示还没发过、按当前楼层预估。 */
    val at: Long,
    val user: Count,
    val reply: Count,
    val books: List<Book>,
)

class Count(val chars: Int, val messages: Int)

class Book(val name: String, val entries: List<Entry>)

class Entry(val book: String, val json: JsonObject, val active: Boolean) {
    val uid = json.int("uid") ?: -1
    val name = json.str("name").ifBlank { "条目 $uid" }
    val enabled = (json["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true
    val constant = json.obj("strategy").str("type") == "constant"
    val chars = visible(json.str("content"))
    val position = POSITIONS[json.obj("position").str("type")] ?: "定义前"
    val depth = json.obj("position").int("depth") ?: 4
}

/** 列表里位置的展示名：比编辑器里的短名多带上「角色」「示例对话」，不懂酒馆术语也看得懂插在哪。 */
private val POSITION_HINTS = mapOf(
    "定义前" to "角色定义前", "定义后" to "角色定义后",
    "示例前" to "示例对话前", "示例后" to "示例对话后",
)

internal val POSITIONS = linkedMapOf(
    "before_character_definition" to "定义前",
    "after_character_definition" to "定义后",
    "before_example_messages" to "示例前",
    "after_example_messages" to "示例后",
    "before_author_note" to "作者注前",
    "after_author_note" to "作者注后",
    "at_depth" to "指定深度",
)
private val ROLES = linkedMapOf("system" to "系统", "user" to "用户", "assistant" to "助手")

private fun visible(text: String) = text.count { !it.isWhitespace() }
private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.obj(key: String) = this[key] as? JsonObject ?: JsonObject(emptyMap())
private fun Int.grouped() = "%,d".format(this)
private fun Int.short() = if (this >= 10_000) "%.1f万".format(this / 10_000f) else grouped()

suspend fun loadInspector(engine: ChatEngine, chatId: String, messages: List<MessageEntity>): Inspector? {
    val chat = engine.chat(chatId) ?: return null
    val record = engine.lastPrompt(chatId) ?: engine.estimatePrompt(chatId)
    val raw = engine.rawCard(chat.cardId)
    val books = engine.charBooks(chat.cardId).mapNotNull { name ->
        val entries = engine.bookEntries(chat.cardId, raw, name) ?: return@mapNotNull null
        val helper = HelperEntries.toHelper(entries)
        Book(name, entries.zip(helper).map { (source, view) -> Entry(name, view as JsonObject, record?.activated?.contains(source) == true) })
    }
    fun count(roles: Set<String>) = messages.filter { it.role in roles }.let { list -> Count(list.sumOf { visible(Mvu.strip(it.content)) }, list.size) }
    return Inspector(record?.prompt, record?.at ?: 0L, count(setOf("user")), count(setOf("assistant", "opening")), books)
}

/** 改完一条后整本写回：[next] 为 null 表示删除。 */
fun replaced(book: Book, uid: Int, next: JsonObject?): JsonArray =
    JsonArray(book.entries.mapNotNull { if (it.uid == uid) next else it.json })

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptInspector(
    state: Inspector,
    onDismiss: () -> Unit,
    onSave: (book: String, uid: Int, entry: JsonObject?) -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(0) }
    var editing by remember { mutableStateOf<Entry?>(null) }
    ContentPage(title = "提示词与世界书", onClose = onDismiss) {
        Column(Modifier.fillMaxHeight(0.92f)) {
            // 顶上留 8dp：原来紧贴顶栏分隔线，数字上沿被裁掉一截。
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Stat("玩家", "${state.user.chars.grouped()} 字 · ${state.user.messages} 条")
                Stat("回复", "${state.reply.chars.grouped()} 字 · ${state.reply.messages} 条")
            }
            SecondaryTabRow(selectedTabIndex = tab, containerColor = LocalTones.current.page, modifier = Modifier.padding(top = 8.dp)) {
                Tab(tab == 0, onClick = { tab = 0 }, text = { Text("提示词") })
                Tab(tab == 1, onClick = { tab = 1 }, text = { Text("世界书") })
            }
            when (tab) {
                0 -> PromptTab(state)
                else -> BookTab(state, onToggle = { entry, on -> onSave(entry.book, entry.uid, JsonObject(entry.json + ("enabled" to JsonPrimitive(on)))) }, onOpen = { editing = it })
            }
        }
    }
    editing?.let { entry ->
        EntryEditor(
            entry,
            onDismiss = { editing = null },
            onSave = { onSave(entry.book, entry.uid, it); editing = null },
            onDelete = { onSave(entry.book, entry.uid, null); editing = null },
        )
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = LocalTones.current.faint)
        Text(value, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun PromptTab(state: Inspector) {
    val prompt = state.prompt ?: return
    val system = visible(prompt.system)
    val history = prompt.messages.sumOf { visible(it.text) }
    val tokens = WorldBook.estimateTokens(prompt.system) + prompt.messages.sumOf { WorldBook.estimateTokens(it.text) }
    val blocks = listOf("system" to prompt.system) + prompt.messages.map { it.role to it.text }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp, 12.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                // 一层读完：合计带 token 估算，系统和消息各一格，都带单位（原来「系统 / 消息 555 / 15,379」要猜）。
                Stat("合计", "${(system + history).grouped()} 字 · 约 ${tokens.grouped()} token")
                Stat("系统", "${system.grouped()} 字")
                Stat("消息", "${history.grouped()} 字")
            }
            Text(
                if (state.at == 0L) "预估 · 未发送" else "实际发送 · " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(state.at)),
                style = MaterialTheme.typography.labelSmall,
                color = LocalTones.current.faint,
            )
        }
        items(blocks.size) { index -> PromptBlock(blocks[index].first, blocks[index].second) }
    }
}

@Composable
private fun PromptBlock(role: String, text: String) {
    var open by rememberSaveable(text.hashCode()) { mutableStateOf(false) }
    Surface(shape = Radius.md, color = LocalTones.current.raised, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.clickable { open = !open }.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ROLES[role] ?: role, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                Text("${visible(text).grouped()} 字", style = MaterialTheme.typography.labelSmall, color = LocalTones.current.faint)
            }
            if (open) SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
            else Text(text.take(160).replace('\n', ' '), style = MaterialTheme.typography.bodySmall, color = LocalTones.current.faint, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun BookTab(state: Inspector, onToggle: (Entry, Boolean) -> Unit, onOpen: (Entry) -> Unit) {
    var filter by rememberSaveable { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    val all = state.books.flatMap { it.entries }.filter { query.isBlank() || query.trim() in it.name || query.trim() in it.json.str("content") }
    val groups = listOf(
        "激活" to all.filter { it.enabled && it.active },
        "未激活" to all.filter { it.enabled && !it.active },
        "未启用" to all.filter { !it.enabled },
    )
    val shown = groups[filter].second
    val multi = state.books.size > 1
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
        item {
            dev.gorp.app.ui.settings.SearchBox(query, { query = it }, "搜索名称或内容", Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                groups.forEachIndexed { index, (label, list) ->
                    // 胶囊形，和预设页的筛选一致（默认是 8dp 圆角矩形）。
                    FilterChip(filter == index, onClick = { filter = index }, shape = androidx.compose.foundation.shape.CircleShape, label = { Text("$label ${list.size} · ${list.sumOf { it.chars }.short()}字", maxLines = 1) })
                }
            }
            if (state.at == 0L && filter == 0) Text("按当前楼层模拟", style = MaterialTheme.typography.labelSmall, color = LocalTones.current.faint, modifier = Modifier.padding(horizontal = 20.dp))
        }
        items(shown, key = { it.book + ":" + it.uid }) { entry ->
            Row(Modifier.fillMaxWidth().clickable { onOpen(entry) }.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val meta = listOfNotNull(
                        if (entry.constant) "常驻" else "关键词",
                        // 酒馆写法 @D4 / 定义前 换成读得懂的说法。
                        if (entry.position == "指定深度") "深度 ${entry.depth}" else POSITION_HINTS[entry.position] ?: entry.position,
                        "${entry.chars.grouped()}字",
                        entry.book.takeIf { multi },
                    )
                    Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = LocalTones.current.faint)
                }
                GorpSwitch(entry.enabled, onChange = { onToggle(entry, it) })
            }
            HorizontalDivider(color = LocalTones.current.rule, modifier = Modifier.padding(start = 20.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EntryEditor(entry: Entry, onDismiss: () -> Unit, onSave: (JsonObject) -> Unit, onDelete: () -> Unit) {
    val json = entry.json
    val strategy = json.obj("strategy")
    val position = json.obj("position")
    var name by remember { mutableStateOf(entry.name) }
    var keys by remember { mutableStateOf((strategy["keys"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString(", ")) }
    var content by remember { mutableStateOf(json.str("content")) }
    var constant by remember { mutableStateOf(entry.constant) }
    var type by remember { mutableStateOf(position.str("type").ifBlank { "before_character_definition" }) }
    var role by remember { mutableStateOf(position.str("role").ifBlank { "system" }) }
    var depth by remember { mutableStateOf(entry.depth.toString()) }
    var order by remember { mutableStateOf((position.int("order") ?: 100).toString()) }
    var probability by remember { mutableStateOf((json.int("probability") ?: 100).toString()) }
    var deleting by remember { mutableStateOf(false) }

    fun build(): JsonObject {
        val keyList = keys.split(',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        return JsonObject(
            json + mapOf(
                "name" to JsonPrimitive(name),
                "content" to JsonPrimitive(content),
                "probability" to JsonPrimitive(probability.toIntOrNull() ?: 100),
                "strategy" to JsonObject(strategy + mapOf("type" to JsonPrimitive(if (constant) "constant" else "selective"), "keys" to JsonArray(keyList.map(::JsonPrimitive)))),
                "position" to JsonObject(
                    position + mapOf<String, JsonElement>(
                        "type" to JsonPrimitive(type),
                        "role" to JsonPrimitive(role),
                        "depth" to JsonPrimitive(depth.toIntOrNull() ?: 4),
                        "order" to JsonPrimitive(order.toIntOrNull() ?: 100),
                    ),
                ),
            ),
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(entry.book, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true, shape = Radius.md, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("常驻", Modifier.weight(1f))
                    GorpSwitch(constant, onChange = { constant = it })
                }
                if (!constant) OutlinedTextField(keys, { keys = it }, label = { Text("关键词") }, shape = Radius.md, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(content, { content = it }, label = { Text("内容 · ${visible(content).grouped()}字") }, shape = Radius.md, modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp))
                Picker("位置", POSITIONS, type) { type = it }
                if (type == "at_depth") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(depth, { depth = it.filter(Char::isDigit) }, label = { Text("深度") }, singleLine = true, shape = Radius.md, modifier = Modifier.width(96.dp))
                    Picker("角色", ROLES, role, Modifier.weight(1f)) { role = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(order, { order = it.filter { c -> c.isDigit() || c == '-' } }, label = { Text("顺序") }, singleLine = true, shape = Radius.md, modifier = Modifier.weight(1f))
                    OutlinedTextField(probability, { probability = it.filter(Char::isDigit).take(3) }, label = { Text("概率 %") }, singleLine = true, shape = Radius.md, modifier = Modifier.weight(1f))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(build()) }) { Text("保存") } },
        dismissButton = {
            Row {
                TextButton(onClick = { deleting = true }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        text = { Text("删除「${entry.name}」？") },
        confirmButton = { TextButton(onClick = onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Picker(label: String, options: Map<String, String>, value: String, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, onExpandedChange = { open = it }, modifier = modifier) {
        OutlinedTextField(
            options[value] ?: value, {}, readOnly = true, label = { Text(label) }, singleLine = true, shape = Radius.md,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(open, onDismissRequest = { open = false }) {
            options.forEach { (key, text) -> DropdownMenuItem(text = { Text(text) }, onClick = { onPick(key); open = false }) }
        }
    }
}
