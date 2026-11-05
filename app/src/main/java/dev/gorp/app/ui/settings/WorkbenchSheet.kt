package dev.gorp.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.BookEdits
import dev.gorp.app.chat.TextDiff
import dev.gorp.app.chat.Workbench
import dev.gorp.app.chat.Workbench.Step
import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.card.CardProfiles.Spent
import dev.gorp.app.ui.theme.EaseOutStrong
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.pressScale
import dev.gorp.app.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 工作台：一张卡的适配和改造都在这里。没初始化时按预设和要求把卡改造成 GoRP 的结构；
 * 初始化过以后写要求再改（加世界观、人物……），每次都能撤销。跑在应用作用域里，关掉面板也不停。
 *
 * 面板最高 2/3 屏：顶上一行是初始化的合计用量和进度条，底下一行是主操作，中间滚动。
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
    val profile = remember(revision) { app.profiles.get(cardId) }
    val initialized = profile != null
    val customs = profile?.customs.orEmpty()
    // 初始化没跑完，或保存了但验收还有未过项。
    val pending = run != null && (!run.saved || run.review?.any { !it.pass } == true)
    var model by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<Step?>(null) }
    var online by remember(run?.web) { mutableStateOf(run?.web ?: true) }
    var request by remember { mutableStateOf("") }
    var started by remember { mutableStateOf(false) }
    // 步骤格子默认只在没跑完时展开；跑着初始化时总是展开。
    var steps by remember(initialized, run != null) { mutableStateOf(run != null && (!initialized || pending)) }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var diffing by remember { mutableStateOf<Int?>(null) }
    val tones = LocalTones.current
    val initRunning = status.running && status.step != Step.CUSTOM
    val viewable = run?.let { r -> STEPS.filter { it != Step.SAVE && done(r, it) } }.orEmpty()
    // 拖动条和导航栏也算在面板里。
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 2 / 3).dp - SHEET_CHROME
    // 跑完了清掉输入框。
    LaunchedEffect(status.running, status.error) { if (started && !status.running && status.error == null) { request = ""; started = false } }
    fun initialize(fresh: Boolean) { started = true; bench.start(cardId, model, fresh = fresh, online = online, request = request.takeIf { fresh || it.isNotBlank() }) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = tones.page) {
        Column(Modifier.heightIn(max = maxHeight).padding(horizontal = 16.dp)) {
            if (run != null || status.running) Column(Modifier.fillMaxWidth().clip(Radius.sm).clickable(enabled = run != null && !initRunning) { steps = !steps }.padding(vertical = 2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("初始化" + run?.model?.let { " · $it" }.orEmpty(), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    run?.spent?.values?.reduceOrNull(Spent::plus)?.let {
                        Text(it.brief(), style = MaterialTheme.typography.labelSmall.tabular(), color = tones.faint, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                    }
                    if (run != null && !status.running) Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "更多", tint = tones.faint) }
                        DropdownMenu(menu, { menu = false }) {
                            if (initialized && pending) DropdownMenuItem(text = { Text("回修") }, onClick = { menu = false; initialize(fresh = false) })
                            if (initialized) DropdownMenuItem(text = { Text("重新初始化") }, onClick = { menu = false; confirm = "重新初始化" })
                            DropdownMenuItem(text = { Text("清除初始化", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; confirm = "清除初始化" })
                        }
                    }
                }
                run?.let { StepBar(it, status, Modifier.padding(top = 2.dp, bottom = 6.dp)) }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AnimatedVisibility(
                    run != null && (steps || initRunning),
                    enter = expandVertically(tween(220, easing = EaseOutStrong)) + fadeIn(tween(220, easing = EaseOutStrong)),
                    exit = shrinkVertically(tween(160, easing = EaseOutStrong)) + fadeOut(tween(120, easing = EaseOutStrong)),
                ) { run?.let { StepGrid(it, status) { step -> viewing = step } } }
                if (!status.running) {
                    PresetPick(true)
                    ChatPresetPick(cardId, true)
                }
                if (!initRunning) FilledField(
                    request, { request = it },
                    placeholder = { Text(if (initialized) "加一个世界观、人物……" else "要求（可空）") },
                    minLines = 2, maxLines = 5, enabled = !status.running,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (status.running && status.step == Step.CUSTOM) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    Text(status.action ?: "改造中", style = MaterialTheme.typography.labelMedium, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp))
                }
                status.error?.takeIf { !(steps && run != null) || status.step !in STEPS }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                customs.asReversed().take(SHOWN_CUSTOMS).forEachIndexed { index, custom ->
                    Row(Modifier.fillMaxWidth().clip(Radius.sm).clickable { diffing = customs.lastIndex - index }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(custom.request, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(custom.score?.let { "$it 分 · " }.orEmpty() + custom.spent.values.reduceOrNull(Spent::plus)?.let { it.brief() + " · " }.orEmpty() + custom.result, style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (index == 0 && !status.running) IconButton(onClick = { scope.launch { bench.undoCustom(cardId) } }) {
                            Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "撤销", tint = tones.faint)
                        }
                    }
                }
            }
            // 主操作固定在底部一行。
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = online, onClick = { online = !online }, label = { Text("联网") }, enabled = !status.running, colors = onChip())
                Pick(model, listOf<Pair<String?, String>>(null to "默认（${app.settings.config.label}）") + models.map { it.id to it.label }, Modifier.weight(1f), !status.running) { model = it }
                if (viewable.isNotEmpty()) TextButton(onClick = { viewing = viewable.last() }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("查看") }
                when {
                    status.running -> Button(onClick = { bench.stop(cardId) }, shape = CircleShape) { Text("停止") }
                    initialized -> Button(onClick = { started = true; bench.customize(cardId, model, request, online) }, enabled = request.isNotBlank(), shape = CircleShape) { Text("改造") }
                    pending -> Button(onClick = { initialize(fresh = false) }, shape = CircleShape) { Text(if (run?.saved == true) "回修" else "继续") }
                    else -> Button(onClick = { initialize(fresh = true) }, shape = CircleShape) { Text("初始化") }
                }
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
    if (shown != null && run != null) StepOutput(
        run, profile, shown, viewable.ifEmpty { listOf(shown) },
        editable = !status.running,
        onSave = { app.profiles.put(cardId, it) },
    ) { viewing = null }
}

/** 进度条：每步一段，做完的填满，出错的标红。 */
@Composable
private fun StepBar(run: Workbench.Run, status: Workbench.Status, modifier: Modifier = Modifier) {
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        STEPS.forEach { step ->
            val current = status.step == step
            val target = when {
                bad(run, step) || (current && status.error != null) -> scheme.error
                done(run, step) -> scheme.primary
                current && status.running -> scheme.primary.copy(alpha = 0.4f)
                else -> tones.rule
            }
            val color by animateColorAsState(target, tween(200, easing = EaseOutStrong), label = "step")
            Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(color))
        }
    }
}

/** 步骤两列一行；跑着的和出错的一步占满一行，多给一行写在做什么、错在哪。 */
@Composable
private fun StepGrid(run: Workbench.Run, status: Workbench.Status, onView: (Step) -> Unit) {
    fun wide(step: Step) = (status.step == step && (status.running || status.error != null)) || step.name in run.errors
    val rows = buildList {
        var half: Step? = null
        STEPS.forEach { step ->
            when {
                wide(step) -> { half?.let { add(listOf(it)) }; half = null; add(listOf(step)) }
                half == null -> half = step
                else -> { add(listOf(half!!, step)); half = null }
            }
        }
        half?.let { add(listOf(it)) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEach { row ->
            if (row.size == 1 && wide(row[0])) StepCell(run, status, row[0], expanded = true, Modifier.fillMaxWidth(), onView)
            else Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { StepCell(run, status, it, expanded = false, Modifier.weight(1f), onView) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StepCell(run: Workbench.Run, status: Workbench.Status, step: Step, expanded: Boolean, modifier: Modifier, onView: (Step) -> Unit) {
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    val done = done(run, step)
    val current = status.step == step
    val failed = bad(run, step) || (current && status.error != null)
    val press = remember { MutableInteractionSource() }
    Column(
        modifier.pressScale(press).clip(Radius.sm)
            .background(if (failed) scheme.errorContainer.copy(alpha = 0.35f) else tones.raised)
            .clickable(interactionSource = press, indication = LocalIndication.current, enabled = done && step != Step.SAVE) { onView(step) }
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                when {
                    current && status.running -> CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                    failed -> Icon(Icons.Filled.ErrorOutline, contentDescription = "失败", tint = scheme.error, modifier = Modifier.size(16.dp))
                    done -> Icon(Icons.Filled.CheckCircle, contentDescription = "完成", tint = scheme.primary, modifier = Modifier.size(16.dp))
                    else -> Icon(Icons.Outlined.Circle, contentDescription = null, tint = tones.rule, modifier = Modifier.size(12.dp))
                }
            }
            Text(step.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
            detail(run, step)?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
            }
        }
        // 用量小字跟在步骤下面；展开的一步再写正在做的事或错在哪。
        val spent = run.spent[step.name]?.let(::short)
        val note = if (!expanded) spent
        else listOfNotNull(spent, if (current && status.running) status.action else run.errors[step.name] ?: status.error?.takeIf { current }).joinToString(" · ").ifEmpty { null }
        note?.let {
            Text(
                it, style = MaterialTheme.typography.labelSmall.tabular(), color = if (expanded && failed) scheme.error else tones.faint,
                maxLines = if (expanded) 3 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 22.dp),
            )
        }
    }
}

/** 一步的产出：顶上切换步骤，中间可滚动，底下复制、编辑（阶段要求和结构分析）、关闭。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StepOutput(
    run: Workbench.Run, profile: CardProfiles.Profile?, first: Step, steps: List<Step>, editable: Boolean,
    onSave: (CardProfiles.Profile) -> Unit, onDismiss: () -> Unit,
) {
    val tones = LocalTones.current
    val clipboard = LocalClipboardManager.current
    var step by remember { mutableStateOf(first) }
    var draft by remember { mutableStateOf<List<String>?>(null) }
    val fields = profile?.let { fields(it, step) }
    val text = view(run, profile, step)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = tones.page) {
        val chips = rememberLazyListState()
        LaunchedEffect(step) { steps.indexOf(step).takeIf { it >= 0 }?.let { chips.animateScrollToItem((it - 1).coerceAtLeast(0)) } }
        Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.9f).dp).padding(horizontal = 16.dp)) {
            LazyRow(Modifier.fillMaxWidth(), state = chips, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(steps) { FilterChip(selected = it == step, onClick = { step = it }, label = { Text(it.label) }, enabled = draft == null || it == step, colors = onChip()) }
            }
            Crossfade(step to (draft != null), Modifier.weight(1f, fill = false).padding(top = 8.dp), animationSpec = tween(180, easing = EaseOutStrong), label = "output") { (shown, editing) ->
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val values = draft
                    when {
                        editing && values != null && fields != null -> fields.forEachIndexed { index, (name, _) ->
                            FilledField(
                                values.getOrElse(index) { "" }, { value -> draft = values.toMutableList().also { it[index] = value } },
                                label = { Text(name) }, minLines = 3, textStyle = MaterialTheme.typography.bodySmall,
                            )
                        }
                        shown == Step.SHEETS && run.sheets != null -> run.sheets.forEach { SheetCard(it) }
                        else -> SelectionContainer { Text(view(run, profile, shown), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    run.spent[step.name]?.brief().orEmpty(), style = MaterialTheme.typography.labelSmall.tabular(), color = tones.faint,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                val values = draft
                if (values == null) {
                    TextButton(onClick = { clipboard.setText(AnnotatedString(text)) }) { Text("复制") }
                    if (fields != null && editable) TextButton(onClick = { draft = fields.map { it.second } }) { Text("编辑") }
                    Button(onClick = onDismiss, shape = CircleShape) { Text("关闭") }
                } else {
                    TextButton(onClick = { draft = null }) { Text("取消") }
                    Button(onClick = { profile?.let { onSave(apply(it, step, values)) }; draft = null }, shape = CircleShape) { Text("保存") }
                }
            }
        }
    }
}

/** 能改的产出：阶段要求四段、结构分析，改的是存下的改造结果。 */
private fun fields(profile: CardProfiles.Profile, step: Step): List<Pair<String, String>>? = when (step) {
    Step.GUIDE -> listOf("构思" to profile.plan, "正文" to profile.write, "填表" to profile.update, "总结" to profile.summary)
    Step.ANALYZE -> listOf("结构分析" to profile.analysis)
    else -> null
}

private fun apply(profile: CardProfiles.Profile, step: Step, values: List<String>): CardProfiles.Profile = when (step) {
    Step.GUIDE -> profile.copy(plan = values[0], write = values[1], update = values[2], summary = values[3])
    Step.ANALYZE -> profile.copy(analysis = values[0])
    else -> profile
}

/** 弹层里显示和复制的文字：存过的阶段要求、结构分析以改造结果为准（可能手改过）。 */
private fun view(run: Workbench.Run, profile: CardProfiles.Profile?, step: Step): String {
    val body = when {
        profile != null && step == Step.GUIDE -> "【构思】\n${profile.plan}\n\n【正文】\n${profile.write}\n\n【填表】\n${profile.update}\n\n【总结】\n${profile.summary}"
        profile != null && step == Step.ANALYZE -> profile.analysis
        step == Step.SHEETS -> run.sheets?.joinToString("\n\n") { sheet ->
            sheet.name + "\n" + sheet.schema.columns.filter { it.name != "row_id" }.joinToString("、") { it.label } + sheet.note.trim().takeIf(String::isNotEmpty)?.let { "\n$it" }.orEmpty()
        } ?: output(run, step)
        else -> output(run, step)
    }
    return run.errors[step.name]?.let { "✗ $it\n\n" }.orEmpty() + body + run.log[step.name]?.joinToString("\n", "\n\n【过程】\n") { "· $it" }.orEmpty()
}

/** 「12k/1.2k 80% 45s」：格子里放得下的用量。 */
private fun short(spent: Spent): String {
    fun k(n: Int) = when {
        n >= 10_000 -> "${n / 1000}k"
        n >= 1000 -> "%.1fk".format(n / 1000.0)
        else -> "$n"
    }
    val time = if (spent.millis >= 60_000) "${spent.millis / 60_000}m${spent.millis / 1000 % 60}s" else "${spent.millis / 1000}s"
    return (if (spent.input + spent.output > 0) "${k(spent.input)}/${k(spent.output)} ${spent.hitRate}%" else "${spent.requests} 次") + " $time"
}

/** 跳过的步骤，或验收还有未过项。 */
private fun bad(run: Workbench.Run, step: Step) = step.name in run.errors || (step == Step.VERIFY && run.review?.any { !it.pass } == true)

private val STEPS = Step.entries.filter { it != Step.CUSTOM }
private val SHEET_CHROME = 80.dp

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
    val added = tones.good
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
