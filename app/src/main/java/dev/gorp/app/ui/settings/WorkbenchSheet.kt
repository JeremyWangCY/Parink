package dev.gorp.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.BookEdits
import dev.gorp.app.chat.TextDiff
import dev.gorp.app.data.card.CardProfiles
import androidx.compose.ui.graphics.Color
import dev.gorp.app.chat.Workbench
import dev.gorp.app.chat.Workbench.Step
import dev.gorp.app.ui.theme.LocalTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 工作台：一张卡的适配和改造都在这里。没初始化时按预设和要求把卡改造成 GoRP 的结构；
 * 初始化过以后写要求再改（加世界观、人物……），每次都能撤销。跑在应用作用域里，关掉面板也不停。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkbenchSheet(cardId: String, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val bench = app.workbench
    val scope = rememberCoroutineScope()
    val statuses by bench.status.collectAsStateWithLifecycle()
    val progress by bench.progress.collectAsStateWithLifecycle()
    val models by app.settings.profiles.collectAsStateWithLifecycle()
    val revision by app.profiles.revision.collectAsStateWithLifecycle()
    LaunchedEffect(cardId) { withContext(Dispatchers.IO) { bench.load(cardId) } }
    val status = statuses[cardId] ?: Workbench.Status()
    val run = progress[cardId]
    val initialized = remember(revision) { app.profiles.get(cardId) != null }
    val customs = remember(revision) { app.profiles.get(cardId)?.customs.orEmpty() }
    // 初始化没跑完，或保存了但验收还有未过项。
    val pending = run != null && (!run.saved || run.review?.any { !it.pass } == true)
    var model by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<Step?>(null) }
    var online by remember(run?.web) { mutableStateOf(run?.web ?: true) }
    var request by remember { mutableStateOf("") }
    var started by remember { mutableStateOf(false) }
    var steps by remember(initialized) { mutableStateOf(!initialized) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var diffing by remember { mutableStateOf<Int?>(null) }
    val tones = LocalTones.current
    // 跑完了清掉输入框。
    LaunchedEffect(status.running, status.error) { if (started && !status.running && status.error == null) { request = ""; started = false } }
    fun initialize(fresh: Boolean) { started = true; bench.start(cardId, model, fresh = fresh, online = online, request = request.takeIf { fresh || it.isNotBlank() }) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = tones.pageBottom) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = online, onClick = { online = !online }, label = { Text("联网") }, enabled = !status.running, colors = onChip())
                Pick(model, listOf<Pair<String?, String>>(null to "默认（${app.settings.config.label}）") + models.map { it.id to it.label }, Modifier.weight(1f), !status.running) { model = it }
                when {
                    status.running -> Button(onClick = { bench.stop(cardId) }) { Text("停止") }
                    initialized -> Button(onClick = { started = true; bench.customize(cardId, model, request, online) }, enabled = request.isNotBlank()) { Text("改造") }
                    pending -> Button(onClick = { initialize(fresh = false) }) { Text(if (run?.saved == true) "回修" else "继续") }
                    else -> Button(onClick = { initialize(fresh = true) }) { Text("初始化") }
                }
            }
            PresetPick(!status.running)
            ChatPresetPick(cardId, !status.running)
            FilledField(
                request, { request = it },
                placeholder = { Text(if (initialized) "加一个世界观、人物……" else "要求（可空）") },
                minLines = 3, maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            if (status.running && status.step == Step.CUSTOM) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(status.action ?: "改造中", style = MaterialTheme.typography.labelMedium, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp))
            }
            status.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            customs.asReversed().take(SHOWN_CUSTOMS).forEachIndexed { index, custom ->
                Row(Modifier.fillMaxWidth().clickable { diffing = customs.lastIndex - index }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(custom.request, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(custom.score?.let { "$it 分 · " }.orEmpty() + custom.spent.values.takeIf { it.isNotEmpty() }?.reduce { a, b -> a + b }?.let { it.brief() + " · " }.orEmpty() + custom.result, style = MaterialTheme.typography.labelMedium, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (index == 0 && !status.running) IconButton(onClick = { scope.launch { bench.undoCustom(cardId) } }) {
                        Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "撤销", tint = tones.faint)
                    }
                }
            }
            if (initialized) Row(Modifier.fillMaxWidth().clickable { steps = !steps }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("初始化" + run?.model?.let { " · $it" }.orEmpty(), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (pending && !steps) Text("验收未过", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(end = 8.dp))
                Icon(if (steps) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = if (steps) "收起" else "展开", tint = tones.faint)
            }
            if (steps) Step.entries.filter { it != Step.CUSTOM }.forEach { step ->
                val done = run != null && done(run, step)
                val current = status.step == step
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = done && step != Step.SAVE) { viewing = step }.padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                        when {
                            current && status.running -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            current && status.error != null -> Icon(Icons.Filled.ErrorOutline, contentDescription = "失败", tint = MaterialTheme.colorScheme.error)
                            done -> Icon(Icons.Filled.CheckCircle, contentDescription = "完成", tint = MaterialTheme.colorScheme.primary)
                            else -> Icon(Icons.Outlined.Circle, contentDescription = null, tint = tones.rule, modifier = Modifier.size(16.dp))
                        }
                    }
                    Text(step.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp).weight(1f))
                    // 跑着的那一步：正在做的事 + 实时用量（每次请求、工具调用后刷新）；跑完的：结果 + 用量。
                    val spent = run?.spent?.get(step.name)?.brief()
                    val note = if (current && status.running) listOfNotNull(spent, status.action).joinToString(" · ").ifEmpty { null }
                    else run?.let { listOfNotNull(detail(it, step), spent).joinToString(" · ").ifEmpty { null } }
                    note?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp).widthIn(max = 220.dp)) }
                }
            }
            if (steps && run != null && !status.running) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (initialized && pending) TextButton(onClick = { initialize(fresh = false) }) { Text("回修") }
                if (initialized) TextButton(onClick = { confirm = "重新初始化" }) { Text("重新初始化") }
                TextButton(onClick = { confirm = "清除初始化" }) { Text("清除初始化", color = MaterialTheme.colorScheme.error) }
            }
        }
    }

    // 重新初始化和清除都会丢掉初始化结果和改造记录（原卡不动），先确认。
    confirm?.let { action ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = { Text("$action？") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (action == "清除初始化") scope.launch { bench.reset(cardId) } else initialize(fresh = true)
                }) { Text(action, color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } },
        )
    }

    diffing?.let { at ->
        val profile = remember(revision) { app.profiles.get(cardId) }
        val custom = customs.getOrNull(at)
        if (custom == null || profile == null) diffing = null
        else {
            // 改造后的样子 = 下一次改造前存下的，最新一次就是现在的。
            val next = customs.getOrNull(at + 1)
            CustomDiff(
                custom,
                afterBook = next?.let { it.beforeBook } ?: profile.book,
                afterPlan = next?.beforePlan ?: profile.plan,
                afterWrite = next?.beforeWrite ?: profile.write,
            ) { diffing = null }
        }
    }

    val shown = viewing
    if (shown != null && run != null) {
        if (shown == Step.SHEETS && run.sheets != null) SheetsSheet(run.sheets) { viewing = null }
        else AlertDialog(
            onDismissRequest = { viewing = null },
            title = { Text(shown.label, style = MaterialTheme.typography.titleMedium) },
            text = {
                SelectionContainer {
                    Text(output(run, shown) + run.log[shown.name]?.joinToString("\n", "\n\n【过程】\n") { "· $it" }.orEmpty(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()))
                }
            },
            confirmButton = { TextButton(onClick = { viewing = null }) { Text("关闭") } },
        )
    }
}

private fun done(run: Workbench.Run, step: Step) = when (step) {
    Step.INVENTORY -> run.inventory != null
    Step.CONTRACT -> run.contract != null
    Step.VERIFY -> run.review != null
    Step.READ -> run.total > 0 && run.notes.size >= run.total
    Step.ANALYZE -> run.analysis != null
    Step.GUIDE -> run.guidance != null
    Step.SHEETS -> run.sheetsDone
    Step.BOOK -> run.bookDone
    Step.REGEX -> run.regexDone
    Step.FIX -> run.review != null && (run.fixes.isNotEmpty() || run.review.all { it.pass })
    Step.OPENING -> run.openingsDone
    Step.SAVE -> run.saved
    Step.CUSTOM -> false
}

private fun detail(run: Workbench.Run, step: Step): String? = when (step) {
    Step.INVENTORY -> run.inventory?.type
    Step.READ -> when (run.readMode) {
        Workbench.READ_WHOLE -> "全文"
        Workbench.READ_INDEX -> "目录 · 读 ${run.readEntries.size} 条"
        else -> if (run.total > 0) "${run.notes.size}/${run.total}" else null
    }
    Step.CONTRACT -> run.contract?.let { "${it.accept.size} 项验收" }
    Step.VERIFY -> run.review?.count { !it.pass }?.let { if (it == 0) "全部通过" else "$it 项未过" }
    Step.SHEETS -> "没成，沿用模板".takeIf { Step.SHEETS.name in run.errors } ?: run.sheets?.let { "${it.size} 张" } ?: "不填表".takeIf { run.sheetsDone }
        ?: run.sheetPlan?.count { it.action == "edit" || it.action == "new" }?.let { "${run.sheetDraft.size}/$it" }
    Step.BOOK -> "没成，不改".takeIf { Step.BOOK.name in run.errors } ?: run.book?.ifEmpty { null }?.let { "改 ${it.size} 处" } ?: "不改".takeIf { run.bookDone }
    Step.REGEX -> "没成，沿用".takeIf { Step.REGEX.name in run.errors } ?: run.regex?.let { "${it.size} 条" } ?: "沿用".takeIf { run.regexDone }
    Step.FIX -> if (run.fixes.isEmpty()) "不用".takeIf { done(run, step) } else "${run.fixes.size} 轮 · 剩 ${run.review?.count { !it.pass }} 项"
    Step.OPENING -> run.openings?.let { "改 ${it.size} 个" } ?: "不用改".takeIf { run.openingsDone }
    Step.SAVE -> run.model.takeIf { run.saved }
    else -> null
}

private fun output(run: Workbench.Run, step: Step): String = when (step) {
    Step.INVENTORY -> run.inventory?.let { Workbench.describe(it) }.orEmpty()
    Step.CONTRACT -> run.contract?.let { Workbench.describe(it) }.orEmpty()
    Step.VERIFY -> run.review?.sortedBy { it.pass }?.joinToString("\n") { (if (it.pass) "✓ " else "✗ ") + it.item + it.note.takeIf(String::isNotBlank)?.let { note -> "\n   $note" }.orEmpty() }.orEmpty()
    Step.READ -> run.notes.mapIndexed { index, note -> "【${index + 1}】\n$note" }.joinToString("\n\n")
    Step.ANALYZE -> run.analysis.orEmpty()
    Step.GUIDE -> run.guidance?.let { "【构思】\n${it.plan}\n\n【正文】\n${it.write}\n\n【填表】\n${it.update}\n\n【总结】\n${it.summary}" }.orEmpty()
    Step.BOOK -> run.book?.ifEmpty { null }?.let(BookEdits::describe) ?: "不改"
    Step.REGEX -> run.regex?.joinToString("\n") { item ->
        val obj = item as? JsonObject
        fun str(key: String) = (obj?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
        "· ${str("scriptName")}  ${str("findRegex").take(80)}"
    } ?: "卡没有正则"
    Step.FIX -> run.fixes.mapIndexed { index, fix ->
        "第 ${index + 1} 轮：${fix.before} → ${fix.after} 项未过" + (if (fix.kept) "" else "，已撤回") + "\n" + fix.changes +
            fix.failed.joinToString("") { "\n✗ $it" }
    }.joinToString("\n\n").ifEmpty { "验收全部通过，不用回修" }
    Step.OPENING -> run.openings?.entries?.joinToString("\n\n") { "【${it.key}】\n${it.value}" } ?: "开场白不用改"
    else -> ""
}

/** 工作台预设：接在内置要求后面的一段话，告诉 AI 改完要符合什么格式；可以自己新建、修改。 */
@Composable
private fun CustomDiff(custom: CardProfiles.Custom, afterBook: List<BookEdits.Edit>?, afterPlan: String, afterWrite: String, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    val added = Color(0xFF22A06B)
    val removed = MaterialTheme.colorScheme.error
    val parts = remember(custom, afterBook, afterPlan, afterWrite) {
        listOf(
            "世界书" to TextDiff.lines(bookText(custom.beforeBook), bookText(afterBook)),
            "构思" to TextDiff.lines(custom.beforePlan, afterPlan),
            "正文" to TextDiff.lines(custom.beforeWrite, afterWrite),
        ).map { (name, lines) -> name to TextDiff.hunks(lines) }.filter { (_, hunks) -> hunks.any { it != null && it.kind != TextDiff.Kind.SAME } }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(custom.request, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            SelectionContainer {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (parts.isEmpty()) Text("没有改动", style = MaterialTheme.typography.bodySmall, color = tones.faint)
                    custom.issues.forEach { Text("· $it", style = MaterialTheme.typography.labelMedium, color = removed) }
                    parts.forEach { (name, hunks) ->
                        Text(name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                        hunks.forEach { line ->
                            when (line?.kind) {
                                null -> Text("…", style = MaterialTheme.typography.bodySmall, color = tones.faint)
                                TextDiff.Kind.SAME -> Text("  " + line.text, style = MaterialTheme.typography.bodySmall, color = tones.faint)
                                TextDiff.Kind.ADDED -> Text("+ " + line.text, style = MaterialTheme.typography.bodySmall, color = added)
                                TextDiff.Kind.REMOVED -> Text("- " + line.text, style = MaterialTheme.typography.bodySmall, color = removed)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/** 世界书改动逐条写成一行，好按行比较。 */
private fun bookText(edits: List<BookEdits.Edit>?): String =
    edits.orEmpty().joinToString("\n") { edit -> "${edit.action} ${edit.comment.ifBlank { edit.index?.toString().orEmpty() }}：${edit.fields}" }

@Composable
private fun PresetPick(enabled: Boolean) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val names by app.workbench.presets.collectAsStateWithLifecycle()
    val chosen by app.workbench.preset.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<String?>(null) }
    val tones = LocalTones.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Pick(
            chosen,
            listOf<Pair<String?, String>>(null to "工作台预设：内置") + names.map { it to "工作台预设：$it" } + (NEW_PRESET to "新建工作台预设…"),
            Modifier.weight(1f), enabled,
        ) { if (it == NEW_PRESET) editing = "" else app.workbench.choosePreset(it) }
        if (chosen != null) IconButton(onClick = { editing = chosen }, enabled = enabled) { Icon(Icons.Outlined.Edit, contentDescription = "编辑预设", tint = tones.faint) }
    }
    editing?.let { name -> PresetEditor(name.ifEmpty { null }, names) { editing = null } }
}

/** 这张卡写正文用的聊天预设（和卡设置里「正文」那一项是同一个）：初始化要读它，没选时在这里就能选。 */
@Composable
private fun ChatPresetPick(cardId: String, enabled: Boolean) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val names by app.presets.all.collectAsStateWithLifecycle()
    val active by app.presets.active.collectAsStateWithLifecycle()
    val revision by app.setups.revision.collectAsStateWithLifecycle()
    val setup = remember(cardId, revision) { app.setups.get(cardId) }
    val none = setup.write.preset == "" || (setup.write.preset == null && active == null)
    Pick(
        setup.write.preset,
        listOf<Pair<String?, String>>(null to "聊天预设：默认（${active?.name ?: "未选"}）", "" to "聊天预设：不用") + names.map { it to "聊天预设：$it" },
        Modifier.fillMaxWidth(), enabled,
    ) { app.setups.put(cardId, setup.copy(write = setup.write.copy(preset = it))) }
    if (none) Text("未选聊天预设，初始化不会对齐预设", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun PresetEditor(old: String?, names: List<String>, onDismiss: () -> Unit) {
    val bench = (LocalContext.current.applicationContext as GoRPApp).workbench
    var name by remember { mutableStateOf(old.orEmpty()) }
    var text by remember { mutableStateOf(old?.let(bench::presetText).orEmpty()) }
    val trimmed = name.trim()
    val valid = trimmed.isNotEmpty() && trimmed.none { it in "/\\:*?\"<>|" } && (trimmed == old || trimmed !in names)
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledField(name, { name = it }, placeholder = { Text("预设名") }, singleLine = true)
                FilledField(text, { text = it }, placeholder = { Text(PRESET_HINT) }, minLines = 6, maxLines = 12, textStyle = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { TextButton(onClick = { bench.savePreset(old, trimmed, text); onDismiss() }, enabled = valid) { Text("保存") } },
        dismissButton = {
            if (old != null) TextButton(onClick = { bench.deletePreset(old); onDismiss() }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            else TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private const val NEW_PRESET = "\u0000new"
private const val PRESET_HINT = "改完的格式要求"
private const val SHOWN_CUSTOMS = 3
