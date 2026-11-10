package dev.gorp.app.ui.settings

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import dev.gorp.app.ui.theme.ContentPage
import dev.gorp.app.ui.theme.SectionLabel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.chat.Preset
import dev.gorp.app.data.preset.PresetStore
import dev.gorp.app.ui.theme.Feedback
import dev.gorp.app.ui.theme.LocalTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 预设列表：带勾的是默认预设；可导入，删除收在行尾 ⋮ 里；点一行整页看条目、开关条目。 */
@Composable
fun PresetList(store: PresetStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val names by store.all.collectAsStateWithLifecycle()
    val active by store.active.collectAsStateWithLifecycle()
    val revision by store.revision.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("读不到文件")
                    store.import(displayName(context, uri), bytes)
                }
            }.onSuccess { Feedback.show("已导入：$it") }.onFailure { Feedback.failure("导入", it) }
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
                    val preset = rememberLoaded(name, revision) { store.get(name) }
                    GroupRow(
                        name,
                        // 已开条目数写成字：进度条会被读成「完成度」，这里只是开了几条。
                        subtitle = preset?.let { p -> p.prompts.filterNot { it.isHeading() }.let { list -> "已开 ${list.count { it.enabled }} / ${list.size}" } },
                        leading = { Monogram(name) },
                        trailing = {
                            RowMenu(listOf(MenuItem("删除", danger = true) { deleting = name }))
                            DefaultMark(active?.name == name) { store.select(name) }
                        },
                        onClick = { editing = name },
                    )
                }
                AddRow("导入预设", Icons.Outlined.FileDownload) { picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
            }
        }
    }
    editing?.let { name ->
        val preset = rememberLoaded(name, revision, onMissing = { editing = null }) { store.get(name) }
        if (preset != null) PresetPage(preset, { editing = null }) { identifier, enabled -> store.toggle(name, identifier, enabled) }
    }
    deleting?.let { name -> Confirm("删除预设「$name」？", onConfirm = { store.delete(name) }, onDismiss = { deleting = null }) }
}

/**
 * 在 IO 线程读 [key] 对应的东西，[revision] 变了重读；重读期间保留上一次的值，不闪空。
 * 读到 null 时调 [onMissing]（被删掉了就关页面）。代替组合期里直接 `remember(name, revision) { store.get(name) }`。
 */
@Composable
internal fun <T : Any> rememberLoaded(key: Any, revision: Int, onMissing: (() -> Unit)? = null, load: () -> T?): T? {
    var value by remember(key) { mutableStateOf<T?>(null) }
    val missing by rememberUpdatedState(onMissing)
    LaunchedEffect(key, revision) {
        val loaded = withContext(Dispatchers.IO) { load() }
        value = loaded
        if (loaded == null) missing?.invoke()
    }
    return value
}

/** 0 字、不是占位的条目：酒馆预设拿它当分组标题（「💡可选功能开始」），开关它没有意义。 */
internal fun Preset.Item.isHeading(): Boolean = !marker && content.isBlank()

/**
 * 预设的条目：一百多条的长列表，是内容页，整页打开（有自己的标题栏和返回），不再是叠在「预设」页上的弹层——
 * 弹层顶边会贴着下面那页的标题，预设名又成了第二个标题。点一行看条目原文。
 */
@Composable
private fun PresetPage(preset: Preset, onDismiss: () -> Unit, onToggle: (String, Boolean) -> Unit) {
    // 筛选：全部 / 已开 / 已关；再加关键字搜索。
    var filter by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf<Preset.Item?>(null) }
    val tones = LocalTones.current
    val items = preset.prompts.filterNot { it.isHeading() }
    val shown = preset.prompts
        .filter {
            val keep = it.isHeading() || filter == 0 || (filter == 1) == it.enabled
            keep && (query.isBlank() || it.isHeading() || it.name.contains(query.trim(), ignoreCase = true))
        }
        // 筛选或搜索后分组标题下面一条都不剩，标题也不留。
        .let { list -> list.filterIndexed { index, item -> !item.isHeading() || list.getOrNull(index + 1)?.isHeading() == false } }
    ContentPage(preset.name, onClose = onDismiss) {
        SearchBox(query, { query = it }, "搜索条目", Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp))
        // 全部 / 已开 / 已关互斥三选一：分段，不是可叠加的筛选 chip。
        InlineSegments(
            options = listOf(0 to "全部 ${items.size}", 1 to "已开 ${items.count { it.enabled }}", 2 to "已关 ${items.count { !it.enabled }}"),
            selected = filter,
            onSelect = { filter = it },
            fill = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
            items(shown, key = { it.identifier }) { item ->
                if (item.isHeading()) {
                    SectionLabel(item.name.trim(), indent = 20.dp)
                    return@items
                }
                Row(
                    Modifier.fillMaxWidth().clickable { reading = item }.padding(start = 20.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        ItemTags(item)
                    }
                    TrailingSwitch(item.enabled) { onToggle(item.identifier, it) }
                }
                HorizontalDivider(color = tones.rule, modifier = Modifier.padding(horizontal = 20.dp))
            }
        }
    }
    reading?.let { item -> PresetItemSheet(item, onDismiss = { reading = null }) }
}

@Composable
private fun ItemTags(item: Preset.Item) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        Tag(if (item.marker) "占位" else item.role)
        if (item.position == 1) Tag("@D${item.depth}")
        if (!item.marker) Faint("${item.content.length}字")
    }
}

/** 一条预设条目的原文：只读，可选中复制。 */
@Composable
private fun PresetItemSheet(item: Preset.Item, onDismiss: () -> Unit) {
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.padding(SheetPadding)) {
            Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Box(Modifier.padding(bottom = 10.dp)) { ItemTags(item) }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                if (item.marker) Faint("占位：${item.identifier}")
                else BodyText(item.content)
            }
        }
    }
}

internal fun displayName(context: android.content.Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: uri.lastPathSegment.orEmpty()
