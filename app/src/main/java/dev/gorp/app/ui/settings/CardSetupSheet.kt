package dev.gorp.app.ui.settings

import dev.gorp.app.ui.theme.FoldIn
import dev.gorp.app.ui.theme.FoldOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Slider
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import dev.gorp.app.ui.theme.tight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Close
import androidx.compose.runtime.toMutableStateList
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.story.StoryScripts
import dev.gorp.app.data.story.StagePresets
import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.chat.Review
import dev.gorp.app.chat.Stages
import dev.gorp.app.chat.PresetTune
import dev.gorp.app.chat.Workbench
import dev.gorp.app.data.card.Worldbooks
import dev.gorp.app.ui.theme.IconAction
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 一张卡的运行设置：每轮五个阶段各用哪个模型、预设和本卡要求、发几轮原文、记录表模板、工作台适配档案、额外挂的世界书。改了立即生效。
 * [mvu] 的卡填表阶段同时结算变量。[onAllSettings] 去全局设置。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CardSetupSheet(cardId: String, mvu: Boolean, onDismiss: () -> Unit, onAllSettings: (() -> Unit)? = null) {
    var bench by rememberSaveable { mutableStateOf(false) }
    var staging by rememberSaveable { mutableStateOf(false) }
    var sizing by rememberSaveable { mutableStateOf(false) }
    var editingStyle by remember { mutableStateOf<Illustrator.Style?>(null) }
    val app = LocalContext.current.applicationContext as GoRPApp
    val scope = rememberCoroutineScope()
    val installed by app.plugins.store.all.collectAsStateWithLifecycle()
    val webPlugin = installed.any { it.manifest.id == dev.gorp.app.plugin.Builtins.WEB.id && it.enabled }
    // 读走订阅（首读在 IO 线程），写走挂起的 update：点击回调里不碰文件。
    val setup by app.setups.observe(cardId).collectAsStateWithLifecycle(app.setups.peek(cardId) ?: CardSetups.Setup())
    val profile by app.profiles.observe(cardId).collectAsStateWithLifecycle(app.profiles.peek(cardId)?.value)
    // 「《卡名》适配版」里的卡名：取这张卡的名字，随卡库变化。
    val cardName by produceState("", cardId) { app.cards.observe().collect { list -> value = list.firstOrNull { it.id == cardId }?.name.orEmpty() } }
    val presetNames by app.presets.all.collectAsStateWithLifecycle()
    val defaultPreset by app.presets.active.collectAsStateWithLifecycle()
    val models by app.settings.profiles.collectAsStateWithLifecycle()
    val sheetNames by app.sheets.all.collectAsStateWithLifecycle()
    val defaultSheets by app.sheets.active.collectAsStateWithLifecycle()
    val customStyles by app.images.styles.collectAsStateWithLifecycle()
    val scriptNames by app.scripts.names.collectAsStateWithLifecycle()
    val skillList by app.skills.all.collectAsStateWithLifecycle()
    /** 在最新的设置上改：读改写在 IO 线程一步做完，不会用旧快照盖掉别处刚写的。 */
    fun save(change: (CardSetups.Setup) -> CardSetups.Setup) { scope.launch { app.setups.update(cardId, change) } }
    fun saveProfile(change: (CardProfiles.Profile) -> CardProfiles.Profile) { scope.launch { app.profiles.update(cardId, change) } }
    // 检定没选过时显示按卡和预设猜的默认值，点了才写进设置。
    // lint 的 ProduceStateDoesNotAssignValue 在这里是误报（lambda 里确实赋了 value），下面几处同理。
    @Suppress("ProduceStateDoesNotAssignValue")
    val checks by produceState(setup.checks ?: false, cardId, setup.checks) { value = setup.checks ?: app.chats.checksOn(cardId) }

    val writer = app.settings.resolve(setup.write.model)
    val modelChoices = models.map { it.id to it.label }
    val presetChoices = presetNames.map { it to it }

    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            // 一行一个设置：左边名称，右边当前值。五个阶段的模型和预设在下一层。
            Group {
                val others = listOf(setup.plan, setup.review, setup.update).filter { it.enabled && it.model != null }.mapNotNull { app.settings.resolve(it.model).label.takeIf { label -> label != writer.label } }.distinct()
                // 右边只写模型短名：「服务商 · 模型」两段一拼就被截断，截掉的恰好是认得出是哪个的那半截。
                NavRow("模型", (listOf(writer.label) + others).map(::shortModel).distinct().joinToString(" · "), first = true) { staging = true }
                StepperRow(
                    "原文", "${setup.window} 轮",
                    canMinus = setup.window > CardSetups.WINDOWS.first, canPlus = setup.window < CardSetups.WINDOWS.last,
                    onMinus = { save { it.copy(window = it.window - 1) } }, onPlus = { save { it.copy(window = it.window + 1) } },
                )
                // 跟随初始化的推荐值。
                NavRow("篇幅", (setup.words ?: profile?.words)?.label ?: "不限") { sizing = true }
                ValueRow(
                    "表格",
                    if (profile?.sheets != null && setup.sheets != "") ADAPTED else setup.sheets,
                    buildList {
                        if (profile?.sheets != null) add(ADAPTED to adaptedLabel(cardName))
                        add(null to "默认（${defaultSheets.ifEmpty { "无" }}）")
                        add("" to "不填表")
                        addAll(sheetNames.map { it to it })
                    },
                ) { choice -> save { it.copy(sheets = choice.takeUnless { c -> c == ADAPTED }) } }
            }

            Group {
                SwitchRow("查资料", setup.tools, first = true) { on -> save { it.copy(tools = on, web = if (webPlugin) it.web && on else it.web) } }
                // 联网插件关着时不显示：卡上原来的值留着，插件打开后照旧生效。
                if (webPlugin) SwitchRow("联网", setup.web) { on -> save { it.copy(web = on, tools = on || it.tools) } }
                SwitchRow("检定", checks) { on -> save { it.copy(checks = on) } }
                SwitchRow("世界书按原位置", setup.worldLegacy) { on -> save { it.copy(worldLegacy = on) } }
                SwitchRow("世界书按变量条件激活", setup.worldConditions) { on -> save { it.copy(worldConditions = on) } }
                ValueRow(
                    "人称", setup.person,
                    listOf<Pair<CardSetups.Person?, String>>(null to (profile?.tune?.person?.let { "默认（${it.label}）" } ?: "不指定")) + CardSetups.Person.entries.map { it to it.label },
                ) { person -> save { it.copy(person = person) } }
                // 初始化优化过的正文预设：文风和互斥组各一行，切换时对应正则跟着开关。
                profile?.tune?.let { tune ->
                    fun tuned(change: (PresetTune) -> PresetTune) = saveProfile { p -> p.tune?.let { p.copy(tune = change(it)) } ?: p }
                    if (tune.styles.size > 1) ValueRow("文风", tune.styles.firstOrNull { tune.entries[it] == true }, tune.styles.map { it to (presetItemName(app, setup, it)) }) { id ->
                        id?.let { style -> tuned { it.chooseStyle(style) } }
                    }
                    tune.groups.forEach { group ->
                        ValueRow(group.name, group.chosen, group.options.map { it.entry to it.label }) { option -> tuned { it.choose(group.name, option) } }
                    }
                }
                ValueRow(
                    "剧本",
                    setup.script?.takeIf { it in scriptNames },
                    listOf<Pair<String?, String>>(null to if (scriptNames.isEmpty()) "无" else "自由游玩") + scriptNames.map { it to it },
                    enabled = scriptNames.isNotEmpty(),
                ) { script -> save { it.copy(script = script) } }
                if (setup.script != null) StepperRow(
                    "每步", "${setup.scriptStep} 字",
                    canMinus = setup.scriptStep > StoryScripts.STEPS.first, canPlus = setup.scriptStep < StoryScripts.STEPS.last,
                    onMinus = { save { it.copy(scriptStep = it.scriptStep - 500) } }, onPlus = { save { it.copy(scriptStep = it.scriptStep + 500) } },
                )
            }

            Group {
                SwitchRow("插图", setup.image, first = true) { on -> save { it.copy(image = on) } }
                AnimatedVisibility(setup.image, enter = FoldIn, exit = FoldOut) {
                    // 预设连着生图模型、尺寸、分镜模型、种子、间隔，右边的设置键直接进这套预设的绘画设置。
                    val presets = Illustrator.Styles.all(customStyles)
                    val current = presets.firstOrNull { it.name == (setup.imageStyle ?: Illustrator.Style().name) } ?: presets.first()
                    PresetRow(
                        current.name,
                        presets.map { it.name },
                        onPick = { name -> save { it.copy(imageStyle = name) } },
                        onSettings = { editingStyle = current },
                    )
                }
            }

            // 没适配过的卡只有初始化入口；初始化过的显示工作台入口（适配档案有就生效，没有开关）。
            Group {
                if (profile == null) NavRow("初始化", first = true) { bench = true }
                else {
                    NavRow("工作台", shortModel(profile?.model.orEmpty()), first = true) { bench = true }
                    // 规则改进 note 之前初始化的卡：不自动迁移，点一下把候选行动规则写进建议表的填表规则（行数上限一并改成 6）。
                    profile?.sheets?.takeIf { sheets -> sheets.any { dev.gorp.app.chat.DiceTables.kindOf(it) == dev.gorp.app.chat.DiceTables.Kind.CHECK && !dev.gorp.app.chat.Checks.hasRules(it) } }?.let { sheets ->
                        NavRow("更新建议表规则", "写进填表规则") { saveProfile { p -> p.sheets?.let { p.copy(sheets = dev.gorp.app.chat.Checks.prepare(it)) } ?: p } }
                    }
                }
            }
            if (onAllSettings != null) {
                Group { NavRow("全部设置", first = true, onClick = onAllSettings) }
            }
        }
    }
    if (bench) WorkbenchSheet(cardId) { bench = false }
    if (staging) StagesSheet(
        setup, mvu, skillList, app, profile,
        // 没初始化过的卡第一次写要求是新建档案，没法用 update（它只改已有的），在 IO 线程直接存。
        onGuide = { next -> scope.launch { withContext(Dispatchers.IO) { app.profiles.put(cardId, next) } } },
        (listOf<Pair<String?, String>>(null to "默认（${app.settings.config.label}）") + modelChoices) to
            (listOf<Pair<String?, String>>(null to "默认（${defaultPreset?.name ?: "不用预设"}）", "" to "不用预设") + presetChoices),
        (listOf<Pair<String?, String>>(null to "同正文（${writer.label}）") + modelChoices) to (listOf<Pair<String?, String>>(null to "内置提示词") + presetChoices),
        onDismiss = { staging = false },
    ) { change -> save(change) }
    // 卡里只选预设，点齿轮改这一套：改哪存哪，内置的改完另存一份同名的。
    editingStyle?.let { style ->
        val own = app.images.styles.value.any { it.name == style.name }
        BottomSheet(onDismiss = { editingStyle = null }) {
            Column(Modifier.imePadding()) {
                Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        SheetTitle(
                            "绘画设置", style.name,
                            listOfNotNull(
                                MenuItem("复制预设") {
                                    val name = duplicate(app.images, style)
                                    save { it.copy(imageStyle = name) }
                                    editingStyle = app.images.styles.value.firstOrNull { it.name == name }
                                },
                                if (own) MenuItem("删除预设", danger = true) {
                                    app.images.deleteStyle(style.name)
                                    // 别的卡选过这套也一起改回默认；逐张读写放在 IO 线程。
                                    scope.launch { app.setups.renameImageStyleAsync(style.name, null) }
                                    editingStyle = null
                                } else null,
                            ),
                        )
                    }
                    IconAction(Icons.Outlined.Close, "关闭", onClick = { editingStyle = null })
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    PaintingSettings(app.images, app.settings, style, onOpenModels = { onAllSettings?.invoke() })
                }
            }
        }
    }
    if (sizing) WordsSheet(setup.words, profile?.words, onDismiss = { sizing = false }) { words -> save { it.copy(words = words) } }
}

/** 每轮正文的字数区间：上下限各填一个数，或点一个常用区间；不填就是不限。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun WordsSheet(saved: CardSetups.Words?, recommended: CardSetups.Words?, onDismiss: () -> Unit, onSave: (CardSetups.Words?) -> Unit) {
    val start = saved ?: recommended
    var min by rememberSaveable { mutableStateOf(start?.min?.toString().orEmpty()) }
    var max by rememberSaveable { mutableStateOf(start?.max?.toString().orEmpty()) }
    val low = min.toIntOrNull()
    val high = max.toIntOrNull()
    fun pick(words: CardSetups.Words) { min = words.min.toString(); max = words.max.toString() }
    val dirty = min != start?.min?.toString().orEmpty() || max != start?.max?.toString().orEmpty()
    EditSheet(dirty = dirty, onDismiss = onDismiss) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(SheetPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledField(min, { min = it.filter(Char::isDigit).take(4) }, label = { Text("下限") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                Text("–", color = LocalTones.current.faint)
                FilledField(max, { max = it.filter(Char::isDigit).take(4) }, label = { Text("上限") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CardSetups.Words.PRESETS.forEach { preset ->
                    FilterChip(selected = low == preset.min && high == preset.max, onClick = { pick(preset) }, label = { Text(preset.label) })
                }
            }
            if (low != null && high != null && !CardSetups.Words.valid(low, high)) {
                Faint("下限要小于上限，范围 ${CardSetups.Words.LIMITS.first}–${CardSetups.Words.LIMITS.last}")
            }
            // 自定义是覆盖，清掉就回到初始化的推荐（没有推荐就是不限）。
            TextButton(onClick = { onSave(null); onDismiss() }) { Text(if (recommended != null) "跟随初始化" else "不限") }
            SheetActions(
                onDismiss = onDismiss,
                saveEnabled = low != null && high != null && CardSetups.Words.valid(low, high),
                onSave = { onSave(CardSetups.Words(low!!, high!!)); onDismiss() },
            )
        }
    }
}

/**
 * 卡的模型页：每个阶段一组，名称行带开关，下面模型、预设、写作 Skill 各一行。
 * Skill 按阶段勾：同一个「收尾留钩」可以给正文，也可以不给构思；内置的只能开关，不能改。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StagesSheet(
    setup: CardSetups.Setup,
    mvu: Boolean,
    skills: Map<String, List<StagePresets.Entry>>,
    app: GoRPApp,
    profile: CardProfiles.Profile?,
    onGuide: (CardProfiles.Profile) -> Unit,
    write: Pair<List<Pair<String?, String>>, List<Pair<String?, String>>>,
    other: Pair<List<Pair<String?, String>>, List<Pair<String?, String>>>,
    onDismiss: () -> Unit,
    save: ((CardSetups.Setup) -> CardSetups.Setup) -> Unit,
) {
    // 没初始化过的卡也能直接写：保存时新建一份只有阶段要求的改造结果。
    val base = profile ?: CardProfiles.Profile(model = "手写")
    fun guide(change: (CardProfiles.Profile) -> CardProfiles.Profile) = onGuide(change(base).let { if (profile == null) it.copy(createdAt = System.currentTimeMillis()) else it })
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            StageRow("正文", StagePresets.WRITE, setup.write, null, write, skills, app, Guide(base.write, null) { text -> guide { it.copy(write = text) } }) { stage -> save { it.copy(write = stage) } }
            StageRow("评审", StagePresets.REVIEW, setup.review, setup.review.enabled, other, skills, app, Guide(base.reviewGuide, Review.SYSTEM + "\n\n" + Review.RULES) { text -> guide { it.copy(reviewGuide = text) } }) {
                save { s -> s.copy(review = it) }
            }
            StageRow("构思", StagePresets.PLAN, setup.plan, setup.plan.enabled, other, skills, app, Guide(base.plan, Stages.PLAN) { text -> guide { it.copy(plan = text) } }) { stage -> save { it.copy(plan = stage) } }
            StageRow(if (mvu) "填表·变量" else "填表", StagePresets.UPDATE, setup.update, setup.update.enabled, other, skills, app, Guide(base.update, Stages.UPDATE) { text -> guide { it.copy(update = text) } }) {
                save { s -> s.copy(update = it) }
            }
            StageRow("插图", StagePresets.IMAGE, setup.imageStage, null, other, skills, app, Guide(base.image, dev.gorp.app.plugin.ImagePlugin.SYSTEM) { text -> guide { it.copy(image = text) } }) { stage -> save { it.copy(imageStage = stage) } }
        }
    }
}

/** 正文预设里条目的显示名。 */
private fun presetItemName(app: GoRPApp, setup: CardSetups.Setup, id: String): String =
    app.presets.resolve(setup.write.preset)?.prompts?.firstOrNull { it.identifier == id }?.name ?: id

/** 一个阶段的本卡要求：[text] 是工作台写的（可改），[base] 是内置的基础提示词（只读，没有时为 null）。 */
private class Guide(val text: String, val base: String?, val onSave: (String) -> Unit)

/** 一个阶段一组：首行是名称（[enabled] 不为空时带开关），下面模型、（正文才有的）ST 预设、阶段预设各一行。 */
@Composable
private fun StageRow(
    label: String,
    key: String,
    stage: CardSetups.Stage,
    enabled: Boolean?,
    choices: Pair<List<Pair<String?, String>>, List<Pair<String?, String>>>,
    all: Map<String, List<StagePresets.Entry>>,
    app: GoRPApp,
    guide: Guide,
    onChange: (CardSetups.Stage) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    val entries = all[key].orEmpty()
    Group {
        if (enabled != null) SwitchRow(label, enabled, first = true) { onChange(stage.copy(enabled = it)) }
        else GroupRow(label, first = true)
        val active = enabled != false
        ValueRow("模型", stage.model, choices.first, enabled = active) { onChange(stage.copy(model = it)) }
        // ST 预设只归正文。
        if (key == StagePresets.WRITE) ValueRow("ST 预设", stage.preset, choices.second, enabled = active) { onChange(stage.copy(preset = it)) }
        val on = entries.filter { StagePresets.isOn(it, stage) }
        val tokens = residentTokens(on, guide, stage)
        NavRow("预设", "${on.size + if (StagePresets.cardOn(stage) && guide.text.isNotBlank()) 1 else 0} 条 · ${tokens} tok") { picking = true }
    }
    if (picking) StagePresetSheet(key, stage, entries, guide, app, onChange) { picking = false }
}

/** 常驻部分（开着的条目和本卡要求）的 token 估算。 */
private fun residentTokens(on: List<StagePresets.Entry>, guide: Guide, stage: CardSetups.Stage): Int =
    Workbench.estimateTokens((StagePresets.block(on).orEmpty()) + if (StagePresets.cardOn(stage)) guide.text else "")

/** 本卡要求的编辑页：上面是可折叠的只读基础提示词，下面是本卡要求全文。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuideEditor(guide: Guide, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(guide.text) }
    var showBase by remember { mutableStateOf(false) }
    val dirty = text != guide.text
    // 十行起步的正文，点一下遮罩或往下一滑就丢稿太狠：改脏了先问一句再关（编辑壳统一拦）。
    EditSheet(dirty = dirty, onDismiss = onDismiss) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(SheetPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            guide.base?.let { base ->
                Group {
                    RevealRow("基础提示词", showBase, first = true) { showBase = !showBase }
                }
                AnimatedVisibility(showBase, enter = FoldIn, exit = FoldOut) {
                    Text(base, style = MaterialTheme.typography.bodySmall, color = LocalTones.current.faint)
                }
            }
            FilledField(text, { text = it }, label = { Text("本卡要求") }, minLines = 10, maxLines = 24, textStyle = MaterialTheme.typography.bodySmall)
            SheetActions(onDismiss = onDismiss, saveEnabled = dirty, onSave = { guide.onSave(text.trim()); onDismiss() })
        }
    }
}

/**
 * 一个阶段的预设：基础提示词（只读，点开看）、内置条目、用户条目、本卡要求，各一行带开关；点一行看或改内容。
 * 常驻部分超过 [StagePresets.TOKEN_HINT] 时底下提示一句。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StagePresetSheet(
    key: String,
    stage: CardSetups.Stage,
    skills: List<StagePresets.Entry>,
    guide: Guide,
    app: GoRPApp,
    onChange: (CardSetups.Stage) -> Unit,
    onDismiss: () -> Unit,
) {
    var editing by remember { mutableStateOf<StagePresets.Entry?>(null) }
    var guiding by rememberSaveable { mutableStateOf(false) }
    var showBase by remember { mutableStateOf(false) }
    val chosen = stage.skills
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Group {
                guide.base?.let { base ->
                    GroupRow("基础提示词", first = true, badge = { Tag("只读") }, onClick = { showBase = !showBase })
                    AnimatedVisibility(showBase, enter = FoldIn, exit = FoldOut) {
                        Text(base, style = MaterialTheme.typography.bodySmall, color = LocalTones.current.faint, modifier = Modifier.padding(RowTextPadding))
                    }
                }
                skills.forEachIndexed { index, skill ->
                    GroupRow(
                        skill.name,
                        first = index == 0 && guide.base == null,
                        subtitle = skill.description,
                        badge = if (skill.builtin) ({ Tag("内置") }) else null,
                        leading = { Monogram("", Icons.Outlined.EditNote) },
                        onClick = { editing = skill },
                        trailing = {
                            TrailingSwitch(StagePresets.isOn(skill, stage)) { on ->
                                onChange(
                                    if (skill.builtin) stage.copy(off = if (on) stage.off - skill.name else stage.off + skill.name)
                                    else stage.copy(skills = if (on) chosen + skill.name else chosen - skill.name),
                                )
                            }
                        },
                    )
                }
                GroupRow(
                    StagePresets.CARD,
                    subtitle = guide.text.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty) ?: "空",
                    leading = { Monogram("", Icons.Outlined.EditNote) },
                    onClick = { guiding = true },
                    trailing = {
                        TrailingSwitch(StagePresets.cardOn(stage)) { on ->
                            onChange(stage.copy(off = if (on) stage.off - StagePresets.CARD else stage.off + StagePresets.CARD))
                        }
                    },
                )
                AddRow("新建条目") { editing = StagePresets.Entry("") }
            }
            val tokens = residentTokens(skills.filter { StagePresets.isOn(it, stage) }, guide, stage)
            if (tokens > StagePresets.TOKEN_HINT) Faint("常驻约 $tokens tok，偏长", Modifier.padding(RowTextPadding))
        }
    }
    if (guiding) GuideEditor(guide, onDismiss = { guiding = false })
    editing?.let { skill ->
        SkillEditor(
            app, key, skill,
            onDismiss = { editing = null },
            onSave = { next ->
                app.skills.save(key, next, skill.name.takeIf { it.isNotBlank() && it != next.name })
                // 刚建好就用上：这一步本来就要用它，才点进来建。
                if (next.name !in chosen) onChange(stage.copy(skills = chosen - skill.name + next.name))
                editing = null
            },
            onDelete = if (skill.name.isNotBlank() && !skill.builtin) ({
                app.skills.delete(key, skill.name)
                onChange(stage.copy(skills = chosen - skill.name))
                editing = null
            }) else null,
        )
    }
}

/**
 * 绘画预设：右边是一个选择器（换一套），选择器后面那枚齿轮直接进这套预设的绘画设置。
 * 选和改是两个动作，所以不并成一行「编辑预设」——换预设的时候不该先翻进编辑页。
 */
@Composable
private fun PresetRow(value: String, options: List<String>, onPick: (String) -> Unit, onSettings: () -> Unit) {
    GroupRow(
        "绘画预设",
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pick(value, options.map { it to it }, Modifier.width(132.dp)) { onPick(it) }
                IconAction(Icons.Outlined.Settings, "绘画设置", onSettings)
            }
        },
    )
}

/** 紧凑的下拉选择：一行字，点开菜单。 */@Composable
internal fun <T> Pick(
    selected: T,
    options: List<Pair<T, String>>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** 收起时显示的名字短一些；菜单里仍是全称。 */
    compact: (String) -> String = { it },
    onSelect: (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val tones = LocalTones.current
    // 选项多了换成带搜索的面板；少的仍是下拉菜单。
    if (open && needsSearch(options.size)) SearchablePicker(
        options = options.map { PickerOption(it.first, it.second) },
        selected = selected,
        onSelect = { onSelect(it); open = false },
        onDismiss = { open = false },
    )
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().clip(Radius.sm).background(tones.page).border(1.dp, tones.rule, Radius.sm).clickable(enabled) { open = true }.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                compact(options.firstOrNull { it.first == selected }?.second ?: options.first().second),
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else tones.faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = tones.faint, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(open && !needsSearch(options.size), { open = false }) {
            options.forEach { (value, text) -> DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(value); open = false }) }
        }
    }
}

/** 「服务商 · 模型」只留模型名；没有服务商前缀的原样返回。 */
internal fun shortModel(label: String): String = label.substringAfter(" · ")

/** 表格选项里「适配档案自带的表」的内部键（不会和用户模板名撞上）。 */
private const val ADAPTED = "\u0000adapted"

/** 「《卡名》适配版」：卡名太长截断加省略号，保证一行放得下。 */
internal fun adaptedLabel(cardName: String): String {
    val name = cardName.trim()
    val shown = if (name.length > ADAPTED_NAME_MAX) name.take(ADAPTED_NAME_MAX) + "…" else name
    return if (shown.isEmpty()) "适配版" else "《$shown》适配版"
}

private const val ADAPTED_NAME_MAX = 6
