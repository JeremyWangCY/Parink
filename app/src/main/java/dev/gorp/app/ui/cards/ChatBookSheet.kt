package dev.gorp.app.ui.cards

import dev.gorp.app.ui.settings.TrailingSwitch
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import dev.gorp.app.ui.settings.BottomSheet
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import dev.gorp.app.ui.theme.fullScreenNavigationPadding
import androidx.compose.foundation.layout.padding
import dev.gorp.app.ui.theme.fullScreenStatusPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import dev.gorp.app.ui.settings.rememberSheetBodyCap
import dev.gorp.app.ui.settings.SearchBox
import dev.gorp.app.ui.settings.StepperRow
import dev.gorp.app.ui.settings.SwitchRow
import dev.gorp.app.ui.settings.Tag
import dev.gorp.app.ui.settings.ValueRow
import dev.gorp.app.ui.settings.onChip
import dev.gorp.app.ui.settings.SegmentRow
import androidx.compose.ui.platform.LocalContext
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.whenText
import dev.gorp.app.ui.theme.tight
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

// 对话世界书：每个对话自己的一本（原书 + 对话里的改动 + 记录表），改动只落在这个对话里。

/** 选对话：最近的对话列表。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPickSheet(recent: List<RecentChat>, onPick: (RecentChat) -> Unit, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    BottomSheet(onDismiss = onDismiss) {
        Text("选一个对话", style = MaterialTheme.typography.titleMedium.tight(), modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
        if (recent.isEmpty()) Faint("无对话", Modifier.padding(24.dp))
        else LazyColumn(Modifier.heightIn(max = rememberSheetBodyCap()).padding(bottom = 24.dp)) {
            item {
                // 同名卡常常有好几个对话，光看卡名分不出来；右端补上标题和最后一次说话的时间。
                val context = LocalContext.current
                Group {
                    recent.forEachIndexed { index, chat ->
                        val title = chat.title.takeIf { it != chat.cardName }
                        NavRow(
                            chat.cardName,
                            value = listOfNotNull(title, whenText(context, chat.updatedAt)).joinToString(" · "),
                            first = index == 0,
                        ) { onPick(chat) }
                    }
                }
            }
        }
    }
}

private enum class BookFilter(val label: String) {
    ALL("全部"), ACTIVE("生效中"), OFF("已关闭"), EDITED("改动"), ADDED("新增"), TABLE("表格"),
}

private enum class BookSort(val label: String) {
    GROUP("按来源"), ORDER("插入顺序"), TITLE("标题"), SIZE("字数"),
}

/**
 * 一个对话的世界书：按来源分组，条目标题带「〔条件〕」，本轮生效的标「生效中」。
 * 搜索、筛选、排序只影响显示，不改数据。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(BookFilter.ALL) }
    var sort by remember { mutableStateOf(BookSort.GROUP) }
    /** 误退出去再回来，草稿还在；保存或撤销时清掉。 */
    val drafts = remember { mutableMapOf<String, EntryDraft>() }
    val orderOf = remember(view) {
        view?.items.orEmpty().associate { item ->
            item.id to (view?.entries?.get(item.id)?.let { runCatching { WorldEntry.from(it).insertionOrder }.getOrDefault(100) } ?: 100)
        }
    }
    val grouped = query.isBlank() && filter == BookFilter.ALL && sort == BookSort.GROUP
    val shown = remember(view, query, filter, sort, orderOf) {
        val items = view?.items.orEmpty().filterMatches(query, filter, view?.active.orEmpty())
        when (sort) {
            BookSort.GROUP -> items
            BookSort.ORDER -> items.sortedByDescending { orderOf[it.id] ?: 100 }
            BookSort.TITLE -> items.sortedBy { it.title }
            BookSort.SIZE -> items.sortedByDescending { it.chars }
        }
    }
    // 行尾开关：开关一条就是在这个对话里存一份改了 enabled 的副本，和进详情改开关是同一条路。
    // 记录表的条目和对话里删掉的原书条目没有开关（前者跟着表走，后者要进详情撤销）。
    val toggle: (ChatBook.Item) -> ((Boolean) -> Unit)? = { item ->
        view?.entries?.get(item.id)?.takeIf { !ChatBook.isRemoved(it) }?.let { raw ->
            { on: Boolean -> onSave(item.id.toInt(), edited(raw, EntryDraft.of(raw).copy(enabled = on))) }
        }
    }
    BottomSheet(onDismiss = onDismiss) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium.tight(),
            modifier = Modifier.padding(start = 24.dp, bottom = 8.dp),
        )
        if (view == null) {
            Faint("读取中…", Modifier.padding(24.dp))
            return@BottomSheet
        }
        SearchBox(query, { query = it }, "搜标题 / 条件 / 触发方式", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        // 筛选一行横滑：折成两行时「表格」单独占一行，白占一行高度。左右留 16dp，最后一个露半截就是「还能滑」的暗示。
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BookFilter.values().forEach { option ->
                FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option.label) }, shape = CircleShape, colors = onChip())
            }
        }
        // 「共 17 条 · 35 条总计」读起来像两句互相打架的话：筛过就说筛出几条、一共几条，没筛就只说总数。
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Faint(
                if (shown.size == view.items.size) "共 ${view.items.size} 条" else "筛出 ${shown.size} / ${view.items.size} 条",
                Modifier.weight(1f),
            )
            // 排序是四选一：下拉菜单带箭头，一眼看得出能点、有几种；整块 48dp 高，好按。
            var sorting by remember { mutableStateOf(false) }
            Box {
                Row(
                    Modifier
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .clickable { sorting = true }
                        .padding(start = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val tint = if (sort == BookSort.GROUP) tones.faint else MaterialTheme.colorScheme.primary
                    Text("排序：${sort.label}", style = MaterialTheme.typography.labelMedium, color = tint)
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                    BookSort.values().forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.label, color = if (option == sort) MaterialTheme.colorScheme.primary else Color.Unspecified) },
                            onClick = { sort = option; sorting = false },
                        )
                    }
                }
            }
        }
        LazyColumn(Modifier.heightIn(max = rememberSheetBodyCap()).padding(bottom = 24.dp)) {
            if (grouped) {
                ChatBook.Source.entries.forEach { source ->
                    val list = view.items.filter { it.source == source }
                    if (list.isEmpty() && source != ChatBook.Source.ADDED) return@forEach
                    item(key = "h:${source.name}") {
                        Faint(source.label + (if (list.isNotEmpty()) " · ${list.size}" else "") + if (source == ChatBook.Source.TABLE) " · $FROM_TABLES" else "", Modifier.padding(start = 32.dp, top = 12.dp))
                    }
                    item(key = "g:${source.name}") {
                        Group {
                            list.forEachIndexed { index, item -> BookRow(item, view.active, index == 0, onToggle = toggle(item)) { editing = item } }
                            if (source == ChatBook.Source.ADDED) AddRow("新增条目", first = list.isEmpty()) { adding = true }
                        }
                    }
                }
            } else {
                items(shown, key = { it.id }) { item ->
                    BookRow(item, view.active, false, Modifier.padding(horizontal = 16.dp), onToggle = toggle(item)) { editing = item }
                }
                if (query.isBlank() && filter == BookFilter.ALL) {
                    item(key = "add") { Group { AddRow("新增条目", first = shown.isEmpty()) { adding = true } } }
                }
            }
        }
    }
    editing?.let { item ->
        val raw = view?.entries?.get(item.id)
        if (raw == null) {
            TextSheet(titleOf(item), view?.texts?.get(item.id).orEmpty(), note = FROM_TABLES.takeIf { item.source == ChatBook.Source.TABLE }) { editing = null }
        } else {
            EntryPage(
                raw = raw,
                key = item.id,
                savedDraft = drafts[item.id],
                canRevert = item.source != ChatBook.Source.ORIGINAL,
                revertLabel = if (item.source == ChatBook.Source.ADDED) "删除" else "撤销改动",
                onDraftChange = { drafts[item.id] = it },
                onSave = { onSave(item.id.toInt(), it); drafts.remove(item.id); editing = null },
                onRevert = { onRevert(item.id.toInt()); drafts.remove(item.id); editing = null },
                onDismiss = { editing = null },
            )
        }
    }
    if (adding) EntryPage(
        raw = null,
        key = NEW_DRAFT,
        savedDraft = drafts[NEW_DRAFT],
        canRevert = false,
        revertLabel = "",
        onDraftChange = { drafts[NEW_DRAFT] = it },
        onSave = { onSave(null, it); drafts.remove(NEW_DRAFT); adding = false },
        onRevert = {},
        onDismiss = { adding = false },
    )
}

@Composable
private fun BookRow(
    item: ChatBook.Item, active: Set<String>, first: Boolean, modifier: Modifier = Modifier,
    onToggle: ((Boolean) -> Unit)? = null, onClick: () -> Unit,
) {
    GroupRow(
        titleOf(item),
        modifier = modifier,
        subtitle = subtitleOf(item),
        first = first,
        leading = item.blue?.let { blue -> { Lamp(blue, item.enabled) } },
        badge = { if (item.id in active) Tag("生效中") else if (isRegex(item.how)) Tag("正则") },
        trailing = if (onToggle != null) ({ TrailingSwitch(item.enabled, onChange = onToggle) }) else null,
        onClick = onClick,
    )
}

/** 关键词里有 `/…/flags` 写法的就是正则触发。 */
internal fun isRegex(how: String): Boolean =
    how.substringAfter("关键词：", "").split(',').any { REGEX_KEY.matches(it.trim()) }

private val REGEX_KEY = Regex("""/.+/[a-z]*""")

private fun List<ChatBook.Item>.filterMatches(query: String, filter: BookFilter, active: Set<String>): List<ChatBook.Item> {
    val needle = query.trim()
    return filter { item ->
        val hit = needle.isEmpty() || item.title.contains(needle, true) || item.how.contains(needle, true) || item.cond?.contains(needle, true) == true
        hit && when (filter) {
            BookFilter.ALL -> true
            BookFilter.ACTIVE -> item.id in active
            BookFilter.OFF -> !item.enabled
            BookFilter.EDITED -> item.source == ChatBook.Source.EDITED
            BookFilter.ADDED -> item.source == ChatBook.Source.ADDED
            BookFilter.TABLE -> item.source == ChatBook.Source.TABLE
        }
    }
}

private fun titleOf(item: ChatBook.Item) = (item.cond?.let { "〔$it〕" } ?: "") + item.title.ifBlank { "（无标题）" }

// 关闭就是第三种状态，不再声称常驻还是触发；只留关闭标记和字数。
private fun subtitleOf(item: ChatBook.Item) = if (!item.enabled) {
    "已关闭 · ${item.chars} 字"
} else listOfNotNull(
    // 灯色只说模式，不再说颜色名：条目行上的圆点是蓝是绿已经画出来了，文字只补它表达不了的
    // 「常驻还是触发」（设计门禁 UX-003）。常驻条目的 how 本来就是「常驻」，会重复，跳过。
    item.blue?.let { if (it) "常驻" else "触发" },
    // 关键词为空时 joinToString 仍会留下「关键词：」这个空冒号，整段不显示。
    // 正则原文普通人读不懂，行上只挂「正则」标签，原文进详情看。
    item.how.takeIf { item.cond == null && item.blue != true && !it.endsWith("：") && !isRegex(it) },
    "${item.chars} 字",
).joinToString(" · ")

private const val FROM_TABLES = "记录表"
private const val NEW_DRAFT = "__new__"

/** 只读的全文（记录表）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TextSheet(title: String, text: String, note: String? = null, onDismiss: () -> Unit) {
    BottomSheet(onDismiss = onDismiss) {
        Text(title, style = MaterialTheme.typography.titleMedium.tight(), modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
        note?.let { Faint(it, Modifier.padding(start = 24.dp, bottom = 8.dp)) }
        Group(Modifier.padding(bottom = 24.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.heightIn(max = rememberSheetBodyCap()).verticalScroll(rememberScrollState()).padding(RowTextPadding))
        }
    }
}

/**
 * 条目的激活方式。酒馆存成 `enabled` + `constant` 两个布尔，但四组取值里只有三种说得通：
 * 开着的常驻、开着的关键词触发、关着的。第四个（关着的常驻）只是「关掉了一个常驻条目」，
 * 灯色仍在，用户看到的还是同一个开关没开——所以界面上按三态给，写回时再拆成两个字段。
 */
private enum class Mode(val label: String) { ALWAYS("常驻"), TRIGGER("触发"), OFF("关闭") }

private val MODES = Mode.entries.map { it to it.label }

private fun modeOf(draft: EntryDraft): Mode = when {
    !draft.enabled -> Mode.OFF
    draft.constant -> Mode.ALWAYS
    else -> Mode.TRIGGER
}

private fun withMode(draft: EntryDraft, mode: Mode): EntryDraft = when (mode) {
    Mode.ALWAYS -> draft.copy(enabled = true, constant = true)
    Mode.TRIGGER -> draft.copy(enabled = true, constant = false)
    // 关掉时不动 constant：原来常驻的条目重新打开还是常驻，不会自己变成关键词触发。
    Mode.OFF -> draft.copy(enabled = false)
}

/** 编辑器里能改的字段。数字用字符串存，方便清空/逐位输入；写回时只解析成功的。 */
internal data class EntryDraft(
    val title: String = "",
    val content: String = "",
    val keys: String = "",
    val secondaryKeys: String = "",
    val constant: Boolean = false,
    val enabled: Boolean = true,
    val selective: Boolean = false,
    val selectiveLogic: Int = 0,
    val caseSensitive: Boolean = false,
    val matchWholeWords: Boolean = false,
    val insertionOrder: String = "100",
    val scanDepth: String = "2",
    val depth: String = "4",
    val placement: Int = 0,
    val role: Int = 0,
    val ignoreBudget: Boolean = false,
    val preventRecursion: Boolean = false,
) {
    companion object {
        fun of(raw: JsonObject?): EntryDraft {
            val entry = raw?.let(WorldEntry::from)
            val placement = when (entry?.position) {
                "before_char" -> 0
                "after_char" -> 1
                else -> raw.extValue("position")?.intOrNull ?: 0
            }
            return EntryDraft(
                title = entry?.let(WorldCond::title).orEmpty(),
                content = entry?.content.orEmpty(),
                keys = entry?.keys.orEmpty().joinToString(", "),
                secondaryKeys = entry?.secondaryKeys.orEmpty().joinToString(", "),
                constant = entry?.constant ?: false,
                enabled = entry?.enabled ?: true,
                selective = entry?.selective ?: false,
                selectiveLogic = raw.extValue("selectiveLogic")?.intOrNull ?: 0,
                caseSensitive = raw.extBool("case_sensitive"),
                matchWholeWords = raw.extBool("match_whole_words"),
                insertionOrder = (entry?.insertionOrder ?: 100).toString(),
                scanDepth = (raw.extValue("scan_depth")?.intOrNull ?: raw.topInt("scan_depth") ?: 2).toString(),
                depth = (raw.extValue("depth")?.intOrNull ?: raw.topInt("depth") ?: 4).toString(),
                placement = placement,
                role = raw.extValue("role")?.intOrNull ?: raw.topInt("role") ?: 0,
                ignoreBudget = raw.extBool("ignore_budget"),
                preventRecursion = raw.extBool("prevent_recursion"),
            )
        }
    }
}

/** 引擎真正读取、用户玩卡时也会改的字段。其余 extensions 一律原样保留。 */
private val EDITABLE_EXT = setOf(
    "selectiveLogic", "position", "depth", "role", "scan_depth", "ignore_budget",
    "case_sensitive", "match_whole_words", "prevent_recursion",
)

private val PLACEMENTS = listOf(
    0 to "角色定义前", 1 to "角色定义后", 2 to "作者注释前", 3 to "作者注释后",
    4 to "@D 按深度插入", 5 to "示例对话前", 6 to "示例对话后",
)
/** 四段等分，标签统一四字：五个字在窄屏会被裁掉末尾一个字。 */
private val LOGICS = listOf(0 to "任一命中", 1 to "未全命中", 2 to "全未命中", 3 to "全部命中")
private val ROLES = listOf(0 to "system", 1 to "user", 2 to "assistant")

private fun JsonObject?.extValue(key: String): JsonPrimitive? = ((this?.get("extensions") as? JsonObject)?.get(key) as? JsonPrimitive)
private fun JsonObject?.topInt(key: String): Int? = ((this?.get(key)) as? JsonPrimitive)?.intOrNull
private fun JsonObject?.extBool(key: String): Boolean =
    this.extValue(key)?.booleanOrNull ?: ((this?.get(key)) as? JsonPrimitive)?.booleanOrNull ?: false

private fun splitKeys(text: String) = text.split(',', '，').map(String::trim).filter(String::isNotEmpty)
private fun positionName(placement: Int) = when (placement) { 0 -> "before_char"; 1 -> "after_char"; else -> "at_depth" }

/** 导入元数据：随卡带进来、导出无损、本版本不提供编辑的字段，只读展示。 */
private fun importedMeta(raw: JsonObject?): List<Pair<String, String>> {
    val ext = raw?.get("extensions") as? JsonObject ?: return emptyList()
    return ext.filterKeys { it !in EDITABLE_EXT && !it.startsWith("gorp_") }
        .map { (key, value) -> key to value.display() }
        .sortedBy { it.first }
}

private fun JsonElement.display(): String = when (this) {
    is JsonPrimitive -> (contentOrNull ?: content).take(70)
    is JsonArray -> "[${size} 项]"
    is JsonObject -> "{${size} 字段}"
}

/**
 * 改一条：标题框里写「〔条件〕标题」，存的时候拆成条件字段和标题，条件不进标题也不进正文。
 * 全屏页而不是叠一层 ModalBottomSheet：没有下滑手势和遮罩误触，返回键先过未保存确认，草稿留给下次打开。
 * 操作按钮全在顶栏——Dialog 窗口底部会被系统窗口裁掉（见 OpeningPreviewSheet 的实测注释）。
 */
@Composable
private fun EntryPage(
    raw: JsonObject?,
    key: String,
    savedDraft: EntryDraft?,
    canRevert: Boolean,
    revertLabel: String,
    onDraftChange: (EntryDraft) -> Unit,
    onSave: (JsonObject) -> Unit,
    onRevert: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tones = LocalTones.current
    val origin = remember(raw) { EntryDraft.of(raw) }
    var draft by remember(key) { mutableStateOf(savedDraft ?: origin) }
    val update: (EntryDraft) -> Unit = { next -> draft = next; onDraftChange(next) }
    val dirty = draft != origin
    val badPrefix = draft.title.trim().startsWith("〔") && WorldCond.splitTitle(draft.title).first == null
    val saveEnabled = !badPrefix && (draft.title.isNotBlank() || draft.content.isNotBlank())
    var asking by remember { mutableStateOf(false) }
    var reverting by remember { mutableStateOf(false) }
    var fullText by remember { mutableStateOf(false) }
    var metaOpen by remember { mutableStateOf(false) }
    val meta = remember(raw) { importedMeta(raw) }
    // Dialog 的 onDismissRequest 本身就接返回键；有改动时先确认，退出不清草稿。
    val requestClose: () -> Unit = { if (dirty) asking = true else onDismiss() }
    Dialog(
        onDismissRequest = { if (fullText) fullText = false else requestClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(color = tones.page, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().imePadding()) {
                if (fullText) {
                    Row(Modifier.fillMaxWidth().fullScreenStatusPadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { fullText = false }) { Icon(Icons.Outlined.Close, contentDescription = "返回表单") }
                        Text("正文 · ${draft.content.length} 字", style = MaterialTheme.typography.titleMedium.tight(), modifier = Modifier.weight(1f).padding(horizontal = 4.dp))
                        Button(onClick = { fullText = false }, shape = CircleShape) { Text("完成") }
                    }
                    FilledField(
                        draft.content, { update(draft.copy(content = it)) }, label = { Text("内容") },
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(16.dp).fullScreenNavigationPadding(),
                    )
                } else {
                    Row(Modifier.fillMaxWidth().fullScreenStatusPadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = requestClose) { Icon(Icons.Outlined.Close, contentDescription = "关闭") }
                        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                            Text(if (raw == null) "新增条目" else "编辑条目", style = MaterialTheme.typography.titleMedium.tight(), maxLines = 1)
                            Text(
                                if (dirty) "未保存" else origin.title.ifBlank { "（无标题）" },
                                style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 1,
                            )
                        }
                        Button(onClick = { onSave(edited(raw, draft)) }, enabled = saveEnabled, shape = CircleShape) { Text("保存") }
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).fullScreenNavigationPadding().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                        FilledField(draft.title, { update(draft.copy(title = it)) }, label = { Text("标题") }, singleLine = true)
                        Faint(
                            if (badPrefix) "条件格式无法识别" else "〔条件〕标题",
                            Modifier.padding(8.dp, 4.dp, 8.dp, 8.dp),
                        )
                        FilledField(draft.keys, { update(draft.copy(keys = it)) }, label = { Text("主要关键词") }, singleLine = true)
                        FilledField(draft.secondaryKeys, { update(draft.copy(secondaryKeys = it)) }, label = { Text("次要关键词") }, singleLine = true)
                        Group(Modifier.padding(vertical = 4.dp)) {
                            SegmentRow("激活", modeOf(draft), MODES, first = true) { update(withMode(draft, it)) }
                            // 次要关键词只在关键词触发时才有意义；其他状态不显示，原值留在 draft 里不动。
                            if (modeOf(draft) == Mode.TRIGGER) {
                                SwitchRow("启用次要关键词逻辑", draft.selective) { update(draft.copy(selective = it)) }
                                SegmentRow("次要关键词逻辑", draft.selectiveLogic, LOGICS, enabled = draft.selective) { update(draft.copy(selectiveLogic = it)) }
                            }
                            SwitchRow("区分大小写", draft.caseSensitive) { update(draft.copy(caseSensitive = it)) }
                            SwitchRow("完整单词", draft.matchWholeWords) { update(draft.copy(matchWholeWords = it)) }
                        }
                        // 选了关键词触发却没填关键词，条目不会被翻出来。属于状态本身的问题，不是说明文字。
                        if (modeOf(draft) == Mode.TRIGGER && draft.keys.isBlank()) {
                            Faint("没有关键词", Modifier.padding(start = 24.dp, top = 6.dp))
                        }
                        Faint("插入与位置", Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp))
                        FilledField(
                            draft.insertionOrder, { value -> update(draft.copy(insertionOrder = value.filter(Char::isDigit))) },
                            label = { Text("插入顺序") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                        Group(Modifier.padding(vertical = 8.dp)) {
                            // 扫描深度 0–10：档位少，步进比弹键盘快，也输不进非法值。
                            val scan = draft.scanDepth.toIntOrNull() ?: 0
                            StepperRow(
                                "扫描深度", draft.scanDepth,
                                canMinus = scan > 0, canPlus = scan < 10, first = true,
                                onMinus = { update(draft.copy(scanDepth = (scan - 1).toString())) },
                                onPlus = { update(draft.copy(scanDepth = (scan + 1).toString())) },
                            )
                            ValueRow("位置", draft.placement, PLACEMENTS) { update(draft.copy(placement = it)) }
                            SegmentRow("@D 插入角色", draft.role, ROLES, enabled = draft.placement == 4) { update(draft.copy(role = it)) }
                            // 深度只在插进 @D 时才有意义，跟着角色那一行出现。
                            if (draft.placement == 4) {
                                val at = draft.depth.toIntOrNull() ?: 0
                                StepperRow(
                                    "@D 插入深度", draft.depth,
                                    canMinus = at > 0, canPlus = at < 10,
                                    onMinus = { update(draft.copy(depth = (at - 1).toString())) },
                                    onPlus = { update(draft.copy(depth = (at + 1).toString())) },
                                )
                            }
                            SwitchRow("不计入预算", draft.ignoreBudget) { update(draft.copy(ignoreBudget = it)) }
                            SwitchRow("内容不参与递归", draft.preventRecursion) { update(draft.copy(preventRecursion = it)) }
                        }
                        FilledField(
                            draft.content, { update(draft.copy(content = it)) }, label = { Text("内容") }, minLines = 4,
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        )
                        TextButton(onClick = { fullText = true }) { Text("全屏编辑") }
                        Group(Modifier.padding(vertical = 4.dp)) {
                            GroupRow(
                                "导入元数据 · ${meta.size} 项",
                                subtitle = "只读",
                                first = true,
                                onClick = { metaOpen = !metaOpen },
                                trailing = { Text(if (metaOpen) "收起" else "展开", style = MaterialTheme.typography.labelSmall, color = tones.faint) },
                            )
                        }
                        if (metaOpen) {
                            if (meta.isEmpty()) Faint("无", Modifier.padding(8.dp))
                            else meta.forEach { (name, value) -> Faint("$name = $value", Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) }
                        }
                        if (canRevert) TextButton(onClick = { reverting = true }, modifier = Modifier.padding(start = 4.dp)) { Text(revertLabel) }
                    }
                }
            }
        }
    }
    if (asking) Confirm(
        "放弃未保存的改动？", action = "放弃",
        onConfirm = { asking = false; onDismiss() }, onDismiss = { asking = false },
    )
    if (reverting) Confirm(
        if (revertLabel == "删除") "删除这条新增条目？" else "撤销改动，回到原书？",
        action = revertLabel, onConfirm = { reverting = false; onRevert() }, onDismiss = { reverting = false },
    )
}

/**
 * 只把界面里真的改过的字段写回，其余 raw 原样保留（导入 → 编辑 → 导出无损）。
 * 新增条目没有 raw，写全套。
 */
internal fun edited(raw: JsonObject?, draft: EntryDraft): JsonObject {
    val old = EntryDraft.of(raw)
    val isNew = raw == null
    val base = raw ?: JsonObject(emptyMap())
    val (cond, comment) = WorldCond.splitTitle(draft.title)
    fun changed(now: Any?, before: Any?) = isNew || now != before

    val top = LinkedHashMap<String, JsonElement>()
    fun put(key: String, value: JsonElement, differs: Boolean) { if (differs) top[key] = value }
    put("comment", JsonPrimitive(comment), changed(draft.title, old.title))
    put("content", JsonPrimitive(draft.content), changed(draft.content, old.content))
    put("keys", JsonArray(splitKeys(draft.keys).map(::JsonPrimitive)), changed(draft.keys, old.keys))
    put("secondary_keys", JsonArray(splitKeys(draft.secondaryKeys).map(::JsonPrimitive)), changed(draft.secondaryKeys, old.secondaryKeys))
    put("constant", JsonPrimitive(draft.constant), changed(draft.constant, old.constant))
    put("enabled", JsonPrimitive(draft.enabled), changed(draft.enabled, old.enabled))
    put("selective", JsonPrimitive(draft.selective), changed(draft.selective, old.selective))
    draft.insertionOrder.toIntOrNull()?.let { put("insertion_order", JsonPrimitive(it), changed(draft.insertionOrder, old.insertionOrder)) }
    put("position", JsonPrimitive(positionName(draft.placement)), changed(draft.placement, old.placement))

    val ext = LinkedHashMap<String, JsonElement>()
    fun putExt(key: String, value: JsonElement, differs: Boolean) { if (differs) ext[key] = value }
    putExt("selectiveLogic", JsonPrimitive(draft.selectiveLogic), changed(draft.selectiveLogic, old.selectiveLogic))
    putExt("case_sensitive", JsonPrimitive(draft.caseSensitive), changed(draft.caseSensitive, old.caseSensitive))
    putExt("match_whole_words", JsonPrimitive(draft.matchWholeWords), changed(draft.matchWholeWords, old.matchWholeWords))
    draft.scanDepth.toIntOrNull()?.let { putExt("scan_depth", JsonPrimitive(it), changed(draft.scanDepth, old.scanDepth)) }
    draft.depth.toIntOrNull()?.let { putExt("depth", JsonPrimitive(it), changed(draft.depth, old.depth)) }
    putExt("position", JsonPrimitive(draft.placement), changed(draft.placement, old.placement))
    putExt("role", JsonPrimitive(draft.role), changed(draft.role, old.role))
    putExt("ignore_budget", JsonPrimitive(draft.ignoreBudget), changed(draft.ignoreBudget, old.ignoreBudget))
    putExt("prevent_recursion", JsonPrimitive(draft.preventRecursion), changed(draft.preventRecursion, old.preventRecursion))

    var next = JsonObject(base + top)
    if (ext.isNotEmpty()) {
        val previous = (base["extensions"] as? JsonObject)?.toMap().orEmpty()
        next = JsonObject(next + ("extensions" to JsonObject(previous + ext)))
    }
    return if (cond?.format() != WorldCond.of(WorldEntry.from(next))?.format()) WorldCond.withCond(next, cond) else next
}
