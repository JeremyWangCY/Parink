package dev.gorp.app.ui.settings

import dev.gorp.app.Format
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import dev.gorp.app.chat.InitFlow
import dev.gorp.app.chat.Workbench
import dev.gorp.app.chat.Workbench.Step
import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.card.CardProfiles.Spent
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.ui.theme.FoldIn
import dev.gorp.app.ui.theme.FoldOut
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
 * 面板高度按 [CappedSheet] 的规则（内容长就长到状态栏下留一截遮罩）：顶上一行是初始化的合计用量和进度条，底下一行是主操作，中间滚动。
 */
@Composable
fun WorkbenchSheet(cardId: String, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val bench = app.workbench
    val scope = rememberCoroutineScope()
    val statuses by bench.status.collectAsStateWithLifecycle()
    val progress by bench.progress.collectAsStateWithLifecycle()
    val models by app.settings.profiles.collectAsStateWithLifecycle()
    // 联网入口跟着插件页的总闸走：插件里没开「联网搜索」，这里就不给这个按钮（和输入框的图标同一个规矩）。
    val installed by app.plugins.store.all.collectAsStateWithLifecycle()
    val webOpen = installed.any { it.manifest.id == dev.gorp.app.plugin.Builtins.WEB.id && it.enabled }
    LaunchedEffect(cardId) { withContext(Dispatchers.IO) { bench.load(cardId) } }
    val status = statuses[cardId] ?: Workbench.Status()
    val run = progress[cardId]
    val profile by app.profiles.observe(cardId).collectAsStateWithLifecycle(app.profiles.peek(cardId)?.value)
    // 标题带卡名：几张卡的面板长得一样，不写卡名容易点错了卡还不知道。
    @Suppress("ProduceStateDoesNotAssignValue") // 误报：lambda 里确实赋了 value
    val cardName by produceState<String?>(null, cardId) { value = withContext(Dispatchers.IO) { runCatching { app.cards.load(cardId).name }.getOrNull() } }
    val initialized = profile != null
    val customs = profile?.customs.orEmpty()
    // 初始化没跑完，或保存了但验收还有未过项。
    val pending = run != null && (!run.saved || run.review?.any { !it.pass } == true)
    var model by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<Step?>(null) }
    // 默认不联网：联网时读卡分析会反复搜卡里已有的东西、把卡名和设定送出去，初始化明显变慢（实测 25 请求、177k 输入）。
    // 要核对改编原作时手动打开。
    var online by remember(run?.web, webOpen) { mutableStateOf((run?.web ?: false) && webOpen) }
    var request by remember { mutableStateOf("") }
    var started by remember { mutableStateOf(false) }
    // 步骤格子默认只在没跑完时展开；跑着初始化时总是展开。
    var steps by remember(initialized, run != null) { mutableStateOf(run != null && (!initialized || pending)) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var diffing by remember { mutableStateOf<Int?>(null) }
    var rollbackTo by remember { mutableStateOf<Int?>(null) }
    val initRunning = status.running && status.step != Step.CUSTOM
    val viewable = run?.let { r -> STEPS.filter { it != Step.SAVE && done(r, it) } }.orEmpty()
    // 跑完了清掉输入框。
    LaunchedEffect(status.running, status.error) { if (started && !status.running && status.error == null) { request = ""; started = false } }
    fun initialize(fresh: Boolean) { started = true; bench.start(cardId, model, fresh = fresh, online = online && webOpen, request = request.takeIf { fresh || it.isNotBlank() }) }

    CappedSheet(
        onDismiss,
        header = {
            if (run != null || status.running) {
                SheetTitle(
                    // 不带模型名：底栏的模型下拉里已经写着，带上只会把卡名挤成省略号。
                    listOfNotNull("初始化", cardName?.takeIf(String::isNotBlank)).joinToString(" · "),
                    aside = run?.spent?.values?.reduceOrNull(Spent::plus)?.let { "用时 " + it.time() },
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
            // 开没开靠勾看：只靠浅蓝底，看不出是按钮还是开关。
            if (webOpen) FilterChip(
                selected = online, onClick = { online = !online }, label = { Text("联网") }, enabled = !status.running, colors = onChip(),
                leadingIcon = if (online) ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }) else null,
            )
            Pick(model, listOf<Pair<String?, String>>(null to "默认（${app.settings.config.label}）") + models.map { it.id to it.label }, Modifier.weight(1f), !status.running) { model = it }
            if (viewable.isNotEmpty()) SecondaryAction("查看产出") { viewing = viewable.last() }
            when {
                status.running -> PrimaryAction("停止") { bench.stop(cardId) }
                initialized -> PrimaryAction("改造", enabled = request.isNotBlank()) { started = true; bench.customize(cardId, model, request, online && webOpen) }
                pending -> PrimaryAction(if (run?.saved == true) "回修" else "继续") { initialize(fresh = false) }
                else -> PrimaryAction("初始化") { initialize(fresh = true) }
            }
        },
    ) {
        AnimatedVisibility(
            run != null && (steps || initRunning),
            enter = FoldIn,
            exit = FoldOut,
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
        customs.asReversed().forEachIndexed { index, custom ->
            val at = customs.lastIndex - index
            HistoryRow(
                custom.request,
                "v${at + 1} · " + custom.score?.let { "$it 分 · " }.orEmpty() + custom.spent.values.reduceOrNull(Spent::plus)?.let { "用时 " + it.time() + " · " }.orEmpty() + custom.result,
                onClick = { diffing = at },
                trailing = {
                    IconButton(
                        enabled = !status.running,
                        onClick = {
                            if (index == 0) scope.launch { bench.undoCustom(cardId) }
                            else rollbackTo = at
                        },
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.Undo,
                            contentDescription = if (index == 0) "撤销" else "回到这版之前",
                            tint = LocalTones.current.faint,
                        )
                    }
                },
            )
        }
    }

    // 重新初始化和清除都会丢掉初始化结果和改造记录（原卡不动），先确认。
    confirm?.let { action ->
        Confirm("$action？", action = action, onConfirm = {
            if (action == "清除初始化") scope.launch { bench.reset(cardId) } else initialize(fresh = true)
        }, onDismiss = { confirm = null })
    }

    // 回到更早的版本会丢掉之后几次改造的结果，先确认；撤销最近一次沿用原来的直接执行。
    rollbackTo?.let { at ->
        Confirm(
            "回到第 ${at + 1} 次改造之前？之后 ${customs.size - at} 次改造会一起丢掉",
            action = "回滚",
            onConfirm = { if (!status.running) scope.launch { bench.undoCustom(cardId, at) } },
            onDismiss = { rollbackTo = null },
        )
    }

    diffing?.let { at ->
        val custom = customs.getOrNull(at)
        val current = profile
        if (custom == null || current == null) diffing = null
        else {
            // 改造后的样子 = 下一次改造前存下的，最新一次就是现在的。
            val next = customs.getOrNull(at + 1)
            CustomDiff(
                custom,
                afterBook = next?.let { it.beforeBook } ?: current.book,
                afterPlan = next?.beforePlan ?: current.plan,
                afterWrite = next?.beforeWrite ?: current.write,
            ) { diffing = null }
        }
    }

    val shown = viewing
    if (shown != null && run != null) StepOutput(
        cardId, run, profile, shown, viewable.ifEmpty { listOf(shown) },
        editable = !status.running,
        onSave = { step, values -> scope.launch { app.profiles.update(cardId) { apply(it, step, values) } } },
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
    else listOfNotNull(spent, if (current && status.running) status.action else errorOf(run, step) ?: status.error?.takeIf { current }).joinToString(" · ").ifEmpty { null }
    StatusTile(step.label, state(run, status, step), detail(run, step), note, expanded, enabled = done(run, step) && step != Step.SAVE, modifier = modifier, onClick = onView)
}

/** 产出弹层要对照的原卡和原模板。 */
private class Origin(val card: CharacterCard?, val template: List<Sheet>)

/** 世界书、正则、记录表、开场白各自改了什么，逐条对照原卡；没有可对照的那块不出现。 */
private fun parts(run: Workbench.Run, origin: Origin): Map<String, List<StepChanges.Change>> = listOfNotNull(
    run.book?.ifEmpty { null }?.let { "世界书" to StepChanges.book(origin.card?.book?.entries.orEmpty(), it, run.before?.book.orEmpty()) },
    run.regex?.let { "正则" to StepChanges.regex(run.before?.regex ?: origin.card?.extensions?.get("regex_scripts") as? JsonArray, it) },
    run.sheetPlan?.takeIf { run.sheets != null }?.let { "表" to StepChanges.sheets(it, run.before?.sheets ?: origin.template, run.sheets) },
    run.openings?.let { "开场白" to StepChanges.openings(origin.card?.openings.orEmpty(), it, run.before?.openings.orEmpty()) },
).toMap()

/** 一步合了哪几块：正则一步连开场白一起改。 */
private val STEP_PARTS = mapOf(Step.BOOK to listOf("世界书"), Step.REGEX to listOf("正则", "开场白"), Step.SHEETS to listOf("表"))

/** 一步的改动；这一步没有可对照的块返回 null。 */
private fun changes(parts: Map<String, List<StepChanges.Change>>, step: Step): List<StepChanges.Change>? =
    STEP_PARTS[step]?.mapNotNull { parts[it] }?.ifEmpty { null }?.flatten()

/** 一步合并了几块，各块单独记的错误键。 */
private val ERROR_PARTS = mapOf(Step.SHEETS to listOf(InitFlow.GUIDE_PART), Step.REGEX to listOf(InitFlow.TUNE_STEP, InitFlow.OPENING_PART))

/** 一步和它各块的错误，合成一行；都没有是 null。 */
private fun errorOf(run: Workbench.Run, step: Step): String? =
    (listOf(step.name) + ERROR_PARTS[step].orEmpty()).mapNotNull { key -> run.errors[key]?.let { if (key == step.name) it else "$key：$it" } }
        .joinToString("；").ifEmpty { null }

/** 一步的产出：顶上切换步骤和改动汇总，中间可滚动，底下复制、编辑（阶段要求和结构分析）、关闭。 */
@Composable
private fun StepOutput(
    cardId: String, run: Workbench.Run, profile: CardProfiles.Profile?, first: Step, steps: List<Step>, editable: Boolean,
    onSave: (Step, List<String>) -> Unit, onDismiss: () -> Unit,
) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val clipboard = LocalClipboardManager.current
    var step by remember { mutableStateOf(first) }
    var draft by remember { mutableStateOf<List<String>?>(null) }
    // 原卡和建表时用的模板，和工作台取法一样；读不到就只列产出。
    @Suppress("ProduceStateDoesNotAssignValue") // 误报：lambda 里确实赋了 value
    val origin by produceState(Origin(null, emptyList()), cardId) {
        value = withContext(Dispatchers.IO) {
            Origin(
                runCatching { app.cards.load(cardId) }.getOrNull(),
                runCatching { app.setups.get(cardId).sheets?.ifEmpty { null }?.let(app.sheets::get) ?: app.sheets.resolve(null).orEmpty() }.getOrDefault(emptyList()),
            )
        }
    }
    val split = remember(run, origin) { parts(run, origin) }
    val all = remember(split) { STEPS.associateWith { changes(split, it) } }
    val summary = StepChanges.summary(listOf("世界书", "正则", "表", "开场白").map { it to split[it].orEmpty() })
    val fields = profile?.let { fields(it, step) }
    val copy = all[step]?.let { problems(run, step) + StepChanges.describe(it) + extra(run, profile, step) + log(run, step) } ?: view(run, profile, step)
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
                PrimaryAction("保存") { if (profile != null) onSave(step, values); draft = null }
            }
        },
    ) { shown ->
        val values = draft
        val issues = run.issues[shown.name]
        val counted = issues?.let(::tally)
        if (issues != null && counted != null) Block(counted, MaterialTheme.colorScheme.error) {
            issues.messages.asReversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        } else errorOf(run, shown)?.let { ErrorLine(it, maxLines = Int.MAX_VALUE) }
        val changes = all[shown]
        when {
            values != null && fields != null && shown == step -> fields.forEachIndexed { index, (name, _) ->
                FilledField(
                    values.getOrElse(index) { "" }, { value -> draft = values.toMutableList().also { it[index] = value } },
                    label = { Text(name) }, minLines = 3, textStyle = MaterialTheme.typography.bodySmall,
                )
            }
            // 验收含回修：先是现在的验收结果（没证据的不过项是灰色建议），再按轮列回修。
            shown == Step.VERIFY && run.review != null -> {
                run.review.sortedBy { if (!it.pass) 0 else if (it.advice) 1 else 2 }.forEach { CheckItem(it.pass, it.item, it.note, it.advice) }
                if (run.fixes.isNotEmpty()) Rounds(run.fixes)
            }
            else -> {
                if (changes != null) {
                    if (changes.isEmpty()) Faint("没有改动")
                    // 改了的排前面，保留的放最后。
                    changes.sortedBy { it.mark == StepChanges.Mark.KEEP }.forEach { ChangeItem(it) }
                } else if (shown == Step.SHEETS && run.sheets != null) run.sheets.forEach { SheetCard(it) }
                // 有改动对照时正文只放这一步另外产出的那块（阶段要求）；没对照就整段正文。
                if (changes == null && shown != Step.SHEETS) BodyText(body(run, profile, shown))
                else extra(run, profile, shown).trim().takeIf(String::isNotEmpty)?.let { Block(if (shown == Step.SHEETS) "阶段要求" else null) { BodyText(it) } }
            }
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

/** 能改的产出：阶段要求四段（在记录表一步）、结构分析（在读卡分析一步），改的是存下的改造结果。 */
private fun fields(profile: CardProfiles.Profile, step: Step): List<Pair<String, String>>? = when (step) {
    Step.SHEETS -> listOf("构思" to profile.plan, "正文" to profile.write, "填表" to profile.update, "总结" to profile.summary, "评审" to profile.reviewGuide)
    Step.READ -> listOf("结构分析" to profile.analysis)
    else -> null
}

private fun apply(profile: CardProfiles.Profile, step: Step, values: List<String>): CardProfiles.Profile = when (step) {
    Step.SHEETS -> profile.copy(plan = values[0], write = values[1], update = values[2], summary = values[3], reviewGuide = values[4])
    Step.READ -> profile.copy(analysis = values[0])
    else -> profile
}

/** 阶段要求全文：存过的以改造结果为准（可能手改过）。 */
private fun guideText(run: Workbench.Run, profile: CardProfiles.Profile?): String = when {
    profile != null && profile.write.isNotBlank() -> "【构思】\n${profile.plan}\n\n【正文】\n${profile.write}\n\n【填表】\n${profile.update}\n\n【总结】\n${profile.summary}" + profile.reviewGuide.takeIf(String::isNotBlank)?.let { "\n\n【评审】\n$it" }.orEmpty()
    else -> run.guidance?.let { "【构思】\n${it.plan}\n\n【正文】\n${it.write}\n\n【填表】\n${it.update}\n\n【总结】\n${it.summary}\n\n【评审】\n${it.review}" }.orEmpty()
}

/** 有改动对照时另外要列的正文：记录表一步的阶段要求；别的步没有。 */
private fun extra(run: Workbench.Run, profile: CardProfiles.Profile?, step: Step): String = when (step) {
    Step.SHEETS -> guideText(run, profile).takeIf(String::isNotBlank)?.let { "\n\n【阶段要求】\n$it" }.orEmpty()
    else -> ""
}

/** 正文：结构分析以改造结果为准（可能手改过），后面跟验收清单和被拦下的额外项。 */
private fun body(run: Workbench.Run, profile: CardProfiles.Profile?, step: Step): String = when (step) {
    Step.READ -> listOfNotNull(
        (profile?.analysis?.takeIf(String::isNotBlank) ?: run.analysis)?.takeIf(String::isNotBlank),
        run.contract?.let { "【验收清单】\n" + Workbench.describe(it) },
        run.dropped.takeIf { it.isNotEmpty() }?.joinToString("\n", "【没采纳的额外项】\n") { "· ${it.item}（${it.why}）" },
    ).joinToString("\n\n").ifEmpty { output(run, step) }
    Step.SHEETS -> listOfNotNull(
        run.sheets?.joinToString("\n\n") { sheet ->
            sheet.name + "\n" + sheet.schema.columns.filter { it.name != "row_id" }.joinToString("、") { it.label } + sheet.note.trim().takeIf(String::isNotEmpty)?.let { "\n$it" }.orEmpty()
        },
        guideText(run, profile).takeIf(String::isNotBlank)?.let { "【阶段要求】\n$it" },
    ).joinToString("\n\n").ifEmpty { output(run, step) }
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
    return errorOf(run, step)?.let { "✗ $it\n\n" }.orEmpty()
}

/** 「出错 2 次 · 重试 1 次」；都没有时为 null。 */
private fun tally(issues: Workbench.Issues): String? =
    listOfNotNull("出错 ${issues.errors} 次".takeIf { issues.errors > 0 }, "重试 ${issues.retries} 次".takeIf { issues.retries > 0 }).joinToString(" · ").ifEmpty { null }

/**
 * 格子里的用量：「12k → 1.2k tok · 45s」（输入 → 输出）。
 * 原来是「12k/1.2k 80% 45s」：三个数字挨在一起，没有单位也没有主语，分不清哪个是输入、80% 又是什么。
 * 格子里只有一行的宽度，所以「输入/输出」压成一个箭头；缓存命中率不是这一格的产出，留在详情里。
 */
private fun short(spent: Spent): String =
    (if (spent.input + spent.output > 0) {
        "${Format.number(spent.input)} → ${Format.number(spent.output)} tok"
    } else "${spent.requests} 次请求") + " · " + spent.time()

/** 跳过的步骤，或验收还有未过项。 */
private fun bad(run: Workbench.Run, step: Step) = errorOf(run, step) != null || (step == Step.VERIFY && run.review?.any { !it.pass } == true)

private val STEPS = Step.entries.filter { it != Step.CUSTOM }

private fun done(run: Workbench.Run, step: Step) = when (step) {
    Step.INVENTORY -> run.inventory != null
    Step.VERIFY -> run.review != null
    Step.READ -> run.analysis != null && run.contract != null
    Step.SHEETS -> run.sheetsDone && run.guidance != null
    Step.BOOK -> run.bookDone
    Step.REGEX -> run.regexDone && run.openingsDone
    Step.SAVE -> run.saved
    Step.CUSTOM -> false
}

private fun detail(run: Workbench.Run, step: Step): String? = when (step) {
    Step.INVENTORY -> run.inventory?.type
    Step.READ -> listOfNotNull(
        when (run.readMode) {
            Workbench.READ_WHOLE -> "全文"
            Workbench.READ_INDEX -> "目录 · 读 ${run.readEntries.size} 条"
            else -> null
        },
        run.contract?.let { "${it.accept.size} 项验收" },
    ).joinToString(" · ").ifEmpty { null }
    Step.VERIFY -> run.review?.let { review ->
        val left = review.count { !it.pass }
        val advice = review.count { it.advice }
        (if (left == 0) "全部通过" else "$left 项未过") + advice.takeIf { it > 0 }?.let { " · $it 条建议" }.orEmpty() +
            run.fixes.size.takeIf { n -> n > 0 }?.let { n -> " · 回修 $n 轮" }.orEmpty()
    }
    Step.SHEETS -> "没成，沿用模板".takeIf { Step.SHEETS.name in run.errors } ?: run.sheets?.let { "${it.size} 张" } ?: "不填表".takeIf { run.sheetsDone }
        ?: run.sheetPlan?.count { it.action == "edit" || it.action == "new" }?.let { "${run.sheetDraft.size}/$it" }
    Step.BOOK -> "没成，不改".takeIf { Step.BOOK.name in run.errors } ?: run.book?.ifEmpty { null }?.let { "改 ${it.size} 处" } ?: "不改".takeIf { run.bookDone }
    Step.REGEX -> listOfNotNull(
        "正则没成，沿用".takeIf { Step.REGEX.name in run.errors } ?: run.regex?.let { "${it.size} 条" } ?: "沿用".takeIf { run.regexDone },
        run.openings?.let { "开场白 ${it.size} 个" },
    ).joinToString(" · ").ifEmpty { null }
    Step.SAVE -> run.model.takeIf { run.saved }
    else -> null
}

private fun output(run: Workbench.Run, step: Step): String = when (step) {
    Step.INVENTORY -> run.inventory?.let { Workbench.describe(it) }.orEmpty()
    Step.VERIFY -> run.review?.sortedBy { if (!it.pass) 0 else if (it.advice) 1 else 2 }?.joinToString("\n") { (if (it.advice) "· 建议：" else if (it.pass) "✓ " else "✗ ") + it.item + it.note.takeIf(String::isNotBlank)?.let { note -> "\n   $note" }.orEmpty() }.orEmpty() +
        rounds(run.fixes).takeIf(String::isNotEmpty)?.let { "\n\n【回修】\n$it" }.orEmpty()
    // 旧的分批读卡留下的笔记，老运行还能看。
    Step.READ -> run.notes.mapIndexed { index, note -> "【${index + 1}】\n$note" }.joinToString("\n\n")
    Step.BOOK -> run.book?.ifEmpty { null }?.let(BookEdits::describe) ?: "不改"
    Step.REGEX -> run.regex?.joinToString("\n") { item ->
        val obj = item as? JsonObject
        fun str(key: String) = (obj?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
        "· ${str("scriptName")}  ${str("findRegex").take(80)}"
    }.let { regex -> listOfNotNull(regex ?: "卡没有正则", run.openings?.entries?.joinToString("\n\n", "【开场白】\n") { "【${it.key}】\n${it.value}" }).joinToString("\n\n") }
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
    val setup by app.setups.observe(cardId).collectAsStateWithLifecycle(app.setups.peek(cardId) ?: CardSetups.Setup())
    val scope = rememberCoroutineScope()
    // 选「不用」是明确的选择，不能当成没选；只有「跟设置」而又没有全局预设时才没东西可用。
    val none = setup.write.preset == null && active == null
    Pick(
        setup.write.preset,
        listOf<Pair<String?, String>>(null to "聊天预设：跟设置（${active?.name ?: "没有"}）", "" to "聊天预设：不用") + names.map { it to "聊天预设：$it" },
        Modifier.fillMaxWidth(), enabled,
    ) { preset -> scope.launch { app.setups.update(cardId) { it.copy(write = it.write.copy(preset = preset)) } } }
    // 提示不是错误：没有预设也能初始化，只是正文按内置提示词写。
    if (none) Text("还没有聊天预设，正文按内置提示词写", style = MaterialTheme.typography.labelMedium, color = LocalTones.current.faint)
}

@Composable
private fun PresetEditor(old: String?, names: List<String>, onDismiss: () -> Unit) {
    val bench = (LocalContext.current.applicationContext as GoRPApp).workbench
    val saved = remember(old) { old?.let(bench::presetText).orEmpty() }
    var name by rememberSaveable { mutableStateOf(old.orEmpty()) }
    var text by rememberSaveable { mutableStateOf(saved) }
    var deleting by remember { mutableStateOf(false) }
    val trimmed = name.trim()
    val valid = trimmed.isNotEmpty() && trimmed.none { it in "/\\:*?\"<>|" } && (trimmed == old || trimmed !in names)
    // 多行要求，点到外面就丢稿太狠：走编辑壳，改过先问。
    EditSheet(dirty = name != old.orEmpty() || text != saved, onDismiss = onDismiss) {
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(SheetPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledField(name, { name = it }, placeholder = { Text("预设名") }, singleLine = true)
            FilledField(text, { text = it }, placeholder = { Text(PRESET_HINT) }, minLines = 6, maxLines = 12, textStyle = MaterialTheme.typography.bodyMedium)
            SheetActions(
                onDismiss = onDismiss,
                saveEnabled = valid,
                onSave = { bench.savePreset(old, trimmed, text); onDismiss() },
                onDelete = old?.let { { deleting = true } },
            )
        }
    }
    if (deleting && old != null) Confirm("删除工作台预设「$old」？", onConfirm = { bench.deletePreset(old); onDismiss() }, onDismiss = { deleting = false })
}

private const val NEW_PRESET = "\u0000new"
private const val PRESET_HINT = "改完的格式要求"
