package dev.gorp.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.BookEdits
import dev.gorp.app.chat.Workbench
import dev.gorp.app.chat.Workbench.Step
import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.card.CardProfiles.Spent
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.ui.theme.EaseOutStrong
import dev.gorp.app.ui.theme.LocalTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 工作台：一张卡的适配和改造都在这里。没初始化时按预设和要求把卡改造成 GoRP 的结构；
 * 初始化过以后写要求再改（加世界观、人物……），每次都能撤销。跑在应用作用域里，关掉面板也不停。
 *
 * 面板最高 2/3 屏：顶上一行是初始化的合计用量和进度条，底下一行是主操作，中间滚动。
 */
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
    var confirm by remember { mutableStateOf<String?>(null) }
    var diffing by remember { mutableStateOf<Int?>(null) }
    val initRunning = status.running && status.step != Step.CUSTOM
    val viewable = run?.let { r -> STEPS.filter { it != Step.SAVE && done(r, it) } }.orEmpty()
    // 跑完了清掉输入框。
    LaunchedEffect(status.running, status.error) { if (started && !status.running && status.error == null) { request = ""; started = false } }
    fun initialize(fresh: Boolean) { started = true; bench.start(cardId, model, fresh = fresh, online = online, request = request.takeIf { fresh || it.isNotBlank() }) }

    CappedSheet(
        onDismiss,
        header = {
            if (run != null || status.running) {
                SheetTitle(
                    "初始化" + run?.model?.let { " · $it" }.orEmpty(),
                    aside = run?.spent?.values?.reduceOrNull(Spent::plus)?.brief(),
                    menu = if (run == null || status.running) emptyList() else listOfNotNull(
                        MenuItem("回修") { initialize(fresh = false) }.takeIf { initialized && pending },
                        MenuItem("重新初始化") { confirm = "重新初始化" }.takeIf { initialized },
                        MenuItem("清除初始化", danger = true) { confirm = "清除初始化" },
                    ),
                    onClick = if (run != null && !initRunning) ({ steps = !steps }) else null,
                )
                run?.let { r -> SegmentBar(STEPS.map { state(r, status, it) }) }
            }
        },
        bar = {
            FilterChip(selected = online, onClick = { online = !online }, label = { Text("联网") }, enabled = !status.running, colors = onChip())
            Pick(model, listOf<Pair<String?, String>>(null to "默认（${app.settings.config.label}）") + models.map { it.id to it.label }, Modifier.weight(1f), !status.running) { model = it }
            if (viewable.isNotEmpty()) SecondaryAction("查看") { viewing = viewable.last() }
            when {
                status.running -> PrimaryAction("停止") { bench.stop(cardId) }
                initialized -> PrimaryAction("改造", enabled = request.isNotBlank()) { started = true; bench.customize(cardId, model, request, online) }
                pending -> PrimaryAction(if (run?.saved == true) "回修" else "继续") { initialize(fresh = false) }
                else -> PrimaryAction("初始化") { initialize(fresh = true) }
            }
        },
    ) {
        AnimatedVisibility(
            run != null && (steps || initRunning),
            enter = expandVertically(tween(220, easing = EaseOutStrong)) + fadeIn(tween(220, easing = EaseOutStrong)),
            exit = shrinkVertically(tween(160, easing = EaseOutStrong)) + fadeOut(tween(120, easing = EaseOutStrong)),
        ) {
            run?.let { r ->
                // 跑着的和出错的一步占满一行，多给一行写在做什么、错在哪。
                PairGrid(STEPS, wide = { (status.step == it && (status.running || status.error != null)) || it.name in r.errors }) { step, wide, modifier ->
                    StepTile(r, status, step, wide, modifier) { viewing = step }
                }
            }
        }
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
        if (status.running && status.step == Step.CUSTOM) Working(status.action ?: "改造中")
        status.error?.takeIf { !(steps && run != null) || status.step !in STEPS }?.let { ErrorLine(it) }
        customs.asReversed().take(SHOWN_CUSTOMS).forEachIndexed { index, custom ->
            HistoryRow(
                custom.request,
                custom.score?.let { "$it 分 · " }.orEmpty() + custom.spent.values.reduceOrNull(Spent::plus)?.let { it.brief() + " · " }.orEmpty() + custom.result,
                onClick = { diffing = customs.lastIndex - index },
                trailing = if (index == 0 && !status.running) ({
                    IconButton(onClick = { scope.launch { bench.undoCustom(cardId) } }) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "撤销", tint = LocalTones.current.faint) }
                }) else null,
            )
        }
    }

    // 重新初始化和清除都会丢掉初始化结果和改造记录（原卡不动），先确认。
    confirm?.let { action ->
        Confirm("$action？", action = action, onConfirm = {
            if (action == "清除初始化") scope.launch { bench.reset(cardId) } else initialize(fresh = true)
        }, onDismiss = { confirm = null })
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
        cardId, run, profile, shown, viewable.ifEmpty { listOf(shown) },
        editable = !status.running,
        onSave = { app.profiles.put(cardId, it) },
    ) { viewing = null }
}

private fun state(run: Workbench.Run, status: Workbench.Status, step: Step): Progress {
    val current = status.step == step
    // 跑着的一步先算在跑：验收里回修时未过项还在，不该先标红。
    return when {
        current && status.running -> Progress.ACTIVE
        bad(run, step) || (current && status.error != null) -> Progress.FAILED
        done(run, step) -> Progress.DONE
        else -> Progress.IDLE
    }
}

@Composable
private fun StepTile(run: Workbench.Run, status: Workbench.Status, step: Step, expanded: Boolean, modifier: Modifier, onView: () -> Unit) {
    val current = status.step == step
    // 用量小字跟在步骤下面；展开的一步再写正在做的事或错在哪。
    val spent = listOfNotNull(run.spent[step.name]?.let(::short), run.issues[step.name]?.let(::tally)).joinToString(" · ").ifEmpty { null }
    val note = if (!expanded) spent
    else listOfNotNull(spent, if (current && status.running) status.action else run.errors[step.name] ?: status.error?.takeIf { current }).joinToString(" · ").ifEmpty { null }
    StatusTile(step.label, state(run, status, step), detail(run, step), note, expanded, enabled = done(run, step) && step != Step.SAVE, modifier = modifier, onClick = onView)
}

/** 产出弹层要对照的原卡和原模板。 */
private class Origin(val card: CharacterCard?, val template: List<Sheet>)

/** 各步改了什么：世界书、正则、记录表、开场白逐条对照原卡；没有可对照的返回 null。 */
private fun changes(run: Workbench.Run, origin: Origin, step: Step): List<StepChanges.Change>? = when (step) {
    Step.BOOK -> run.book?.ifEmpty { null }?.let { StepChanges.book(origin.card?.book?.entries.orEmpty(), it, run.before?.book.orEmpty()) }
    Step.REGEX -> run.regex?.let { StepChanges.regex(run.before?.regex ?: origin.card?.extensions?.get("regex_scripts") as? JsonArray, it) }
    Step.SHEETS -> run.sheetPlan?.takeIf { run.sheets != null }?.let { StepChanges.sheets(it, run.before?.sheets ?: origin.template, run.sheets) }
    Step.OPENING -> run.openings?.let { StepChanges.openings(origin.card?.openings.orEmpty(), it, run.before?.openings.orEmpty()) }
    else -> null
}

/** 一步的产出：顶上切换步骤和改动汇总，中间可滚动，底下复制、编辑（阶段要求和结构分析）、关闭。 */
@Composable
private fun StepOutput(
    cardId: String, run: Workbench.Run, profile: CardProfiles.Profile?, first: Step, steps: List<Step>, editable: Boolean,
    onSave: (CardProfiles.Profile) -> Unit, onDismiss: () -> Unit,
) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val clipboard = LocalClipboardManager.current
    var step by remember { mutableStateOf(first) }
    var draft by remember { mutableStateOf<List<String>?>(null) }
    // 原卡和建表时用的模板，和工作台取法一样；读不到就只列产出。
    val origin by produceState(Origin(null, emptyList()), cardId) {
        value = withContext(Dispatchers.IO) {
            Origin(
                runCatching { app.cards.load(cardId) }.getOrNull(),
                runCatching { app.setups.get(cardId).sheets?.ifEmpty { null }?.let(app.sheets::get) ?: app.sheets.resolve(null).orEmpty() }.getOrDefault(emptyList()),
            )
        }
    }
    val all = remember(run, origin) { STEPS.associateWith { changes(run, origin, it) } }
    val summary = StepChanges.summary(listOf("世界书" to Step.BOOK, "正则" to Step.REGEX, "表" to Step.SHEETS, "开场白" to Step.OPENING).map { (name, s) -> name to all[s].orEmpty() })
    val fields = profile?.let { fields(it, step) }
    val copy = all[step]?.let { problems(run, step) + StepChanges.describe(it) + log(run, step) } ?: view(run, profile, step)
    OutputSheet(
        steps, step, label = { it.label }, onSelect = { step = it }, tabsEnabled = draft == null,
        summary = summary, footnote = run.spent[step.name]?.brief().orEmpty(), onDismiss = onDismiss,
        actions = {
            val values = draft
            if (values == null) {
                SecondaryAction("复制") { clipboard.setText(AnnotatedString(copy)) }
                if (fields != null && editable) SecondaryAction("编辑") { draft = fields.map { it.second } }
                PrimaryAction("关闭", onClick = onDismiss)
            } else {
                SecondaryAction("取消") { draft = null }
                PrimaryAction("保存") { profile?.let { onSave(apply(it, step, values)) }; draft = null }
            }
        },
    ) { shown ->
        val values = draft
        val issues = run.issues[shown.name]
        val counted = issues?.let(::tally)
        if (issues != null && counted != null) Block(counted, MaterialTheme.colorScheme.error) {
            issues.messages.asReversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        } else run.errors[shown.name]?.let { ErrorLine(it, maxLines = Int.MAX_VALUE) }
        val changes = all[shown]
        when {
            values != null && fields != null && shown == step -> fields.forEachIndexed { index, (name, _) ->
                FilledField(
                    values.getOrElse(index) { "" }, { value -> draft = values.toMutableList().also { it[index] = value } },
                    label = { Text(name) }, minLines = 3, textStyle = MaterialTheme.typography.bodySmall,
                )
            }
            changes != null -> {
                if (changes.isEmpty()) Faint("没有改动")
                // 改了的排前面，保留的放最后。
                changes.sortedBy { it.mark == StepChanges.Mark.KEEP }.forEach { ChangeItem(it) }
            }
            shown == Step.SHEETS && run.sheets != null -> run.sheets.forEach { SheetCard(it) }
            // 验收含回修：先是现在的验收结果，再按轮列回修。
            shown == Step.VERIFY && run.review != null -> {
                run.review.sortedBy { it.pass }.forEach { CheckItem(it.pass, it.item, it.note) }
                if (run.fixes.isNotEmpty()) Rounds(run.fixes)
            }
            else -> BodyText(body(run, profile, shown))
        }
        run.log[shown.name]?.takeIf { it.isNotEmpty() }?.let { lines -> Block("过程") { lines.forEach { Faint("· $it") } } }
    }
}

/** 回修每一轮：试修了哪几项、修好了哪几项、还剩哪些和原因；作废和撤回明说。 */
@Composable
private fun Rounds(fixes: List<Workbench.Fix>) {
    if (fixes.isEmpty()) { Faint("验收全部通过，不用回修"); return }
    val error = MaterialTheme.colorScheme.error
    val good = LocalTones.current.good
    StepChanges.rounds(fixes).forEach { round ->
        Block("第 ${round.number} 轮 · ${round.before} → ${round.after} 项未过", if (round.discarded != null || round.reverted) error else Color.Unspecified) {
            round.discarded?.let { Text("回修被丢弃：$it", style = MaterialTheme.typography.bodySmall, color = error) }
            if (round.reverted) Text("没减少未过项，已撤回", style = MaterialTheme.typography.bodySmall, color = error)
            round.tried?.let { Faint("试修：" + it.joinToString("、").ifEmpty { "无" }) } ?: Faint("试修：${round.before} 项")
            if (round.fixed.isNotEmpty()) Text("修好：" + round.fixed.joinToString("、"), style = MaterialTheme.typography.bodySmall, color = good)
            if (round.discarded == null) BodyText(round.changes)
            round.tries.forEachIndexed { index, (applied, rejected) ->
                Faint((if (index == 0) "产出" else "重试 $index") + "：采纳 " + applied.joinToString("、").ifEmpty { "无" })
                rejected.forEach { Text("退回 $it", style = MaterialTheme.typography.labelSmall, color = error) }
            }
            round.dropped.forEach { Text("丢掉 $it", style = MaterialTheme.typography.bodySmall, color = error) }
            round.left.forEach { left -> CheckItem(false, left.substringBefore('：'), left.substringAfter('：', "")) }
        }
    }
}

/** 能改的产出：阶段要求四段、结构分析，改的是存下的改造结果。 */
private fun fields(profile: CardProfiles.Profile, step: Step): List<Pair<String, String>>? = when (step) {
    Step.GUIDE -> listOf("构思" to profile.plan, "正文" to profile.write, "填表" to profile.update, "总结" to profile.summary, "评审" to profile.reviewGuide)
    Step.ANALYZE -> listOf("结构分析" to profile.analysis)
    else -> null
}

private fun apply(profile: CardProfiles.Profile, step: Step, values: List<String>): CardProfiles.Profile = when (step) {
    Step.GUIDE -> profile.copy(plan = values[0], write = values[1], update = values[2], summary = values[3], reviewGuide = values[4])
    Step.ANALYZE -> profile.copy(analysis = values[0])
    else -> profile
}

/** 正文：存过的阶段要求、结构分析以改造结果为准（可能手改过）。 */
private fun body(run: Workbench.Run, profile: CardProfiles.Profile?, step: Step): String = when {
    profile != null && step == Step.GUIDE -> "【构思】\n${profile.plan}\n\n【正文】\n${profile.write}\n\n【填表】\n${profile.update}\n\n【总结】\n${profile.summary}" + profile.reviewGuide.takeIf(String::isNotBlank)?.let { "\n\n【评审】\n$it" }.orEmpty()
    profile != null && step == Step.ANALYZE -> profile.analysis
    step == Step.SHEETS -> run.sheets?.joinToString("\n\n") { sheet ->
        sheet.name + "\n" + sheet.schema.columns.filter { it.name != "row_id" }.joinToString("、") { it.label } + sheet.note.trim().takeIf(String::isNotEmpty)?.let { "\n$it" }.orEmpty()
    } ?: output(run, step)
    else -> output(run, step)
}

private fun log(run: Workbench.Run, step: Step) = run.log[step.name]?.joinToString("\n", "\n\n【过程】\n") { "· $it" }.orEmpty()

/** 复制用的全文：错误、正文、过程。 */
private fun view(run: Workbench.Run, profile: CardProfiles.Profile?, step: Step): String =
    problems(run, step) + body(run, profile, step) + log(run, step)

/** 复制时顶上的出错记录：有次数就写次数和原文，没有就写最后一次错误。 */
private fun problems(run: Workbench.Run, step: Step): String {
    val issues = run.issues[step.name]
    val counted = issues?.let(::tally)
    if (issues != null && counted != null) return counted + issues.messages.joinToString("") { "\n✗ $it" } + "\n\n"
    return run.errors[step.name]?.let { "✗ $it\n\n" }.orEmpty()
}

/** 「出错 2 次 · 重试 1 次」；都没有时为 null。 */
private fun tally(issues: Workbench.Issues): String? =
    listOfNotNull("出错 ${issues.errors} 次".takeIf { issues.errors > 0 }, "重试 ${issues.retries} 次".takeIf { issues.retries > 0 }).joinToString(" · ").ifEmpty { null }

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
    Step.VERIFY -> run.review?.count { !it.pass }?.let { (if (it == 0) "全部通过" else "$it 项未过") + run.fixes.size.takeIf { n -> n > 0 }?.let { n -> " · 回修 $n 轮" }.orEmpty() }
    Step.SHEETS -> "没成，沿用模板".takeIf { Step.SHEETS.name in run.errors } ?: run.sheets?.let { "${it.size} 张" } ?: "不填表".takeIf { run.sheetsDone }
        ?: run.sheetPlan?.count { it.action == "edit" || it.action == "new" }?.let { "${run.sheetDraft.size}/$it" }
    Step.BOOK -> "没成，不改".takeIf { Step.BOOK.name in run.errors } ?: run.book?.ifEmpty { null }?.let { "改 ${it.size} 处" } ?: "不改".takeIf { run.bookDone }
    Step.REGEX -> "没成，沿用".takeIf { Step.REGEX.name in run.errors } ?: run.regex?.let { "${it.size} 条" } ?: "沿用".takeIf { run.regexDone }
    Step.OPENING -> run.openings?.let { "改 ${it.size} 个" } ?: "不用改".takeIf { run.openingsDone }
    Step.SAVE -> run.model.takeIf { run.saved }
    else -> null
}

private fun output(run: Workbench.Run, step: Step): String = when (step) {
    Step.INVENTORY -> run.inventory?.let { Workbench.describe(it) }.orEmpty()
    Step.CONTRACT -> run.contract?.let { Workbench.describe(it) }.orEmpty()
    Step.VERIFY -> run.review?.sortedBy { it.pass }?.joinToString("\n") { (if (it.pass) "✓ " else "✗ ") + it.item + it.note.takeIf(String::isNotBlank)?.let { note -> "\n   $note" }.orEmpty() }.orEmpty() +
        rounds(run.fixes).takeIf(String::isNotEmpty)?.let { "\n\n【回修】\n$it" }.orEmpty()
    Step.READ -> run.notes.mapIndexed { index, note -> "【${index + 1}】\n$note" }.joinToString("\n\n")
    Step.ANALYZE -> run.analysis.orEmpty()
    Step.GUIDE -> run.guidance?.let { "【构思】\n${it.plan}\n\n【正文】\n${it.write}\n\n【填表】\n${it.update}\n\n【总结】\n${it.summary}\n\n【评审】\n${it.review}" }.orEmpty()
    Step.BOOK -> run.book?.ifEmpty { null }?.let(BookEdits::describe) ?: "不改"
    Step.REGEX -> run.regex?.joinToString("\n") { item ->
        val obj = item as? JsonObject
        fun str(key: String) = (obj?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
        "· ${str("scriptName")}  ${str("findRegex").take(80)}"
    } ?: "卡没有正则"
    Step.OPENING -> run.openings?.entries?.joinToString("\n\n") { "【${it.key}】\n${it.value}" } ?: "开场白不用改"
    else -> ""
}

/** 回修各轮的文字版，复制用；没回修过是空串。 */
private fun rounds(fixes: List<Workbench.Fix>): String = StepChanges.rounds(fixes).joinToString("\n\n") { round ->
    "第 ${round.number} 轮：${round.before} → ${round.after} 项未过" +
        (round.discarded?.let { "\n回修被丢弃：$it" } ?: ((if (round.reverted) "\n没减少未过项，已撤回" else "") + "\n" + round.changes)) +
        round.tried?.let { "\n试修：" + it.joinToString("、") }.orEmpty() +
        round.fixed.takeIf { it.isNotEmpty() }?.let { "\n修好：" + it.joinToString("、") }.orEmpty() +
        round.tries.withIndex().joinToString("") { (index, t) -> "\n" + (if (index == 0) "产出" else "重试 $index") + "：采纳 " + t.first.joinToString("、").ifEmpty { "无" } + t.second.joinToString("") { "\n  退回 $it" } } +
        round.dropped.joinToString("") { "\n丢掉 $it" } +
        round.left.joinToString("") { "\n✗ $it" }
}

/** 工作台预设：接在内置要求后面的一段话，告诉 AI 改完要符合什么格式；可以自己新建、修改。 */
@Composable
private fun CustomDiff(custom: CardProfiles.Custom, afterBook: List<BookEdits.Edit>?, afterPlan: String, afterWrite: String, onDismiss: () -> Unit) {
    val parts = remember(custom, afterBook, afterPlan, afterWrite) {
        listOf(
            Triple("世界书", bookText(custom.beforeBook), bookText(afterBook)),
            Triple("构思", custom.beforePlan, afterPlan),
            Triple("正文", custom.beforeWrite, afterWrite),
        ).filter { (_, before, after) -> before != after }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(custom.request, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            DialogBody(scroll = true) {
                if (parts.isEmpty()) Faint("没有改动")
                custom.issues.forEach { CheckItem(false, it, "") }
                parts.forEach { (name, before, after) -> Block(name) { Diff(before, after) } }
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
            DialogBody {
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
