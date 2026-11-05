package dev.gorp.app.ui.cards

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import dev.gorp.app.chat.ChatBook
import dev.gorp.app.chat.ChatEngine
import dev.gorp.app.chat.WorldCond
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.db.RecentChat
import dev.gorp.app.ui.settings.AddRow
import dev.gorp.app.ui.settings.Confirm
import dev.gorp.app.ui.settings.Faint
import dev.gorp.app.ui.settings.FilledField
import dev.gorp.app.ui.settings.Group
import dev.gorp.app.ui.settings.GroupRow
import dev.gorp.app.ui.settings.Lamp
import dev.gorp.app.ui.settings.NavRow
import dev.gorp.app.ui.settings.RowTextPadding
import dev.gorp.app.ui.settings.SheetActions
import dev.gorp.app.ui.settings.SwitchRow
import dev.gorp.app.ui.settings.Tag
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.tight
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// 对话世界书：每个对话自己的一本（原书 + 对话里的改动 + 记录表），改动只落在这个对话里。

/** 选对话：最近的对话列表。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPickSheet(recent: List<RecentChat>, onPick: (RecentChat) -> Unit, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = tones.page) {
        Text("选一个对话", style = MaterialTheme.typography.titleMedium.tight(), modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
        if (recent.isEmpty()) Faint("还没有对话", Modifier.padding(24.dp))
        else LazyColumn(Modifier.heightIn(max = twoThirds()).padding(bottom = 24.dp)) {
            item {
                Group {
                    recent.forEachIndexed { index, chat ->
                        NavRow(chat.cardName, value = chat.title.takeIf { it != chat.cardName }, first = index == 0) { onPick(chat) }
                    }
                }
            }
        }
    }
}

/** 一个对话的世界书：按来源分组，条目标题带「〔条件〕」，本轮生效的标「生效中」。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatBookSheet(
    title: String,
    view: ChatEngine.ChatBookView?,
    onSave: (uid: Int?, raw: JsonObject) -> Unit,
    onRevert: (uid: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val tones = LocalTones.current
    var editing by remember { mutableStateOf<ChatBook.Item?>(null) }
    var adding by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = tones.page, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text(title, style = MaterialTheme.typography.titleMedium.tight(), modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
        if (view == null) {
            Faint("读取中…", Modifier.padding(24.dp))
            return@ModalBottomSheet
        }
        LazyColumn(Modifier.heightIn(max = twoThirds()).padding(bottom = 24.dp)) {
            ChatBook.Source.entries.forEach { source ->
                val list = view.items.filter { it.source == source }
                if (list.isEmpty() && source != ChatBook.Source.ADDED) return@forEach
                item(key = "h:${source.name}") {
                    Faint(source.label + (if (list.isNotEmpty()) " · ${list.size}" else "") + if (source == ChatBook.Source.TABLE) " · $FROM_TABLES" else "", Modifier.padding(start = 32.dp, top = 12.dp))
                }
                item(key = "g:${source.name}") {
                    Group {
                        list.forEachIndexed { index, item ->
                            GroupRow(
                                titleOf(item),
                                subtitle = subtitleOf(item),
                                first = index == 0,
                                leading = item.blue?.let { blue -> { Lamp(blue) } },
                                badge = { if (item.id in view.active) Tag("生效中") },
                                onClick = { editing = item },
                            )
                        }
                        if (source == ChatBook.Source.ADDED) AddRow("新增条目", first = list.isEmpty()) { adding = true }
                    }
                }
            }
        }
    }
    editing?.let { item ->
        val raw = view?.entries?.get(item.id)
        if (raw == null) TextSheet(titleOf(item), view?.texts?.get(item.id).orEmpty(), note = FROM_TABLES.takeIf { item.source == ChatBook.Source.TABLE }) { editing = null }
        else EntrySheet(
            raw = raw,
            canRevert = item.source != ChatBook.Source.ORIGINAL,
            revertLabel = if (item.source == ChatBook.Source.ADDED) "删除" else "撤销改动",
            onSave = { onSave(item.id.toInt(), it); editing = null },
            onRevert = { onRevert(item.id.toInt()); editing = null },
            onDismiss = { editing = null },
        )
    }
    if (adding) EntrySheet(raw = null, canRevert = false, revertLabel = "", onSave = { onSave(null, it); adding = false }, onRevert = {}, onDismiss = { adding = false })
}

private fun titleOf(item: ChatBook.Item) = (item.cond?.let { "〔$it〕" } ?: "") + item.title.ifBlank { "（无标题）" }

private fun subtitleOf(item: ChatBook.Item) = listOfNotNull(
    item.how.takeIf { item.cond == null }, "${item.chars} 字", "已关闭".takeIf { !item.enabled },
).joinToString(" · ")

private const val FROM_TABLES = "来自记录表·只读，改表格请去表格界面"

@Composable
private fun twoThirds() = (LocalConfiguration.current.screenHeightDp * 2 / 3).dp

/** 只读的全文（记录表）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TextSheet(title: String, text: String, note: String? = null, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = LocalTones.current.page) {
        Text(title, style = MaterialTheme.typography.titleMedium.tight(), modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
        note?.let { Faint(it, Modifier.padding(start = 24.dp, bottom = 8.dp)) }
        Group(Modifier.padding(bottom = 24.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.heightIn(max = twoThirds()).verticalScroll(rememberScrollState()).padding(RowTextPadding))
        }
    }
}

/**
 * 改一条：标题框里写「〔条件〕标题」，存的时候拆成条件字段和标题，条件不进标题也不进正文。
 * [raw] 为 null 是新增。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EntrySheet(
    raw: JsonObject?,
    canRevert: Boolean,
    revertLabel: String,
    onSave: (JsonObject) -> Unit,
    onRevert: () -> Unit,
    onDismiss: () -> Unit,
) {
    val entry = remember(raw) { raw?.let(WorldEntry::from) }
    var title by remember(raw) { mutableStateOf(entry?.let(WorldCond::title).orEmpty()) }
    var content by remember(raw) { mutableStateOf(entry?.content.orEmpty()) }
    var keys by remember(raw) { mutableStateOf(entry?.keys.orEmpty().joinToString(", ")) }
    var constant by remember(raw) { mutableStateOf(entry?.constant ?: false) }
    var enabled by remember(raw) { mutableStateOf(entry?.enabled ?: true) }
    var reverting by remember { mutableStateOf(false) }
    val badPrefix = title.trim().startsWith("〔") && WorldCond.splitTitle(title).first == null
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = LocalTones.current.page, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.heightIn(max = twoThirds()).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text(if (raw == null) "新增条目" else "改条目", style = MaterialTheme.typography.titleMedium.tight(), modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
            FilledField(title, { title = it }, label = { Text("标题") }, singleLine = true)
            Faint(
                if (badPrefix) "〔〕里的条件认不出：写成「变量 运算符 值」，运算符 ≥ ≤ = ≠ > <，多条用「且」「或」"
                else "按变量生效的写成「〔好感≥30〕标题」，只给你看，不会发给模型",
                Modifier.padding(8.dp, 4.dp, 8.dp, 8.dp),
            )
            FilledField(keys, { keys = it }, label = { Text("关键词（逗号隔开）") }, singleLine = true)
            FilledField(content, { content = it }, label = { Text("内容") }, minLines = 4, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Group(Modifier.padding(vertical = 4.dp)) {
                SwitchRow("常驻", constant, first = true) { constant = it }
                SwitchRow("启用", enabled) { enabled = it }
            }
            SheetActions(
                onDismiss = onDismiss,
                saveEnabled = !badPrefix && (title.isNotBlank() || content.isNotBlank()),
                onSave = { onSave(edited(raw, title, content, keys, constant, enabled)) },
            )
            if (canRevert) TextButton(onClick = { reverting = true }, modifier = Modifier.padding(start = 4.dp)) { Text(revertLabel) }
        }
    }
    if (reverting) Confirm(if (revertLabel == "删除") "删掉这条对话里新增的条目？" else "撤销这条在对话里的改动，回到原书？", action = revertLabel, onConfirm = onRevert, onDismiss = { reverting = false })
}

/** 套上界面里改的字段。条件和原来推出来的不一样时才明写（去掉前缀 = 明确不要条件）。 */
internal fun edited(raw: JsonObject?, title: String, content: String, keys: String, constant: Boolean, enabled: Boolean): JsonObject {
    val (cond, comment) = WorldCond.splitTitle(title)
    val base = raw ?: JsonObject(emptyMap())
    val list = keys.split(',', '，').map(String::trim).filter(String::isNotEmpty)
    val next = JsonObject(
        base + mapOf(
            "comment" to JsonPrimitive(comment),
            "content" to JsonPrimitive(content),
            "keys" to JsonArray(list.map(::JsonPrimitive)),
            "constant" to JsonPrimitive(constant),
            "enabled" to JsonPrimitive(enabled),
        ),
    )
    return if (cond?.format() != WorldCond.of(WorldEntry.from(next))?.format()) WorldCond.withCond(next, cond) else next
}
