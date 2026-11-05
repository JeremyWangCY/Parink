package dev.gorp.app.ui.settings

import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import dev.gorp.app.ui.theme.EaseOutStrong
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.AutoFixHigh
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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.runtime.toMutableStateList
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.story.StoryScripts
import dev.gorp.app.data.story.WritingSkills
import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.chat.Review
import dev.gorp.app.chat.Stages
import dev.gorp.app.data.card.Worldbooks
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 一张卡的运行设置：每轮五个阶段各用哪个模型、预设和本卡要求、发几轮原文、记录表模板、工作台改造结果、额外挂的世界书。改了立即生效。
 * [mvu] 的卡填表阶段同时结算变量。[onAllSettings] 去全局设置。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CardSetupSheet(cardId: String, mvu: Boolean, onDismiss: () -> Unit, onAllSettings: (() -> Unit)? = null) {
    var bench by remember { mutableStateOf(false) }
    var staging by remember { mutableStateOf(false) }
    var looks by remember { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext as GoRPApp
    val scope = rememberCoroutineScope()
    val revision by app.setups.revision.collectAsStateWithLifecycle()
    val profileRevision by app.profiles.revision.collectAsStateWithLifecycle()
    val setup = remember(cardId, revision) { app.setups.get(cardId) }
    val profile = remember(cardId, profileRevision) { app.profiles.get(cardId) }
    val presetNames by app.presets.all.collectAsStateWithLifecycle()
    val defaultPreset by app.presets.active.collectAsStateWithLifecycle()
    val models by app.settings.profiles.collectAsStateWithLifecycle()
    val sheetNames by app.sheets.all.collectAsStateWithLifecycle()
    val defaultSheets by app.sheets.active.collectAsStateWithLifecycle()
    val imageProfiles by app.images.profiles.collectAsStateWithLifecycle()
    val customStyles by app.images.styles.collectAsStateWithLifecycle()
    val scriptNames by app.scripts.names.collectAsStateWithLifecycle()
    val skillList by app.skills.all.collectAsStateWithLifecycle()
    fun save(next: CardSetups.Setup) = app.setups.put(cardId, next)
    // 检定没选过时显示按卡和预设猜的默认值，点了才写进设置。
    val checks by produceState(setup.checks ?: false, cardId, revision) { value = setup.checks ?: app.chats.checksOn(cardId) }

    val writer = app.settings.resolve(setup.write.model)
    val modelChoices = models.map { it.id to it.label }
    val presetChoices = presetNames.map { it to it }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocalTones.current.page,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            // 一行一个设置：左边名称，右边当前值。五个阶段的模型和预设在下一层。
            Group {
                val others = listOf(setup.plan, setup.review, setup.update, setup.summary).filter { it.enabled && it.model != null }.mapNotNull { app.settings.resolve(it.model).label.takeIf { label -> label != writer.label } }.distinct()
                NavRow("模型", (listOf(writer.label) + others).joinToString(" · "), first = true) { staging = true }
                StepperRow(
                    "原文", "${setup.window} 轮",
                    canMinus = setup.window > CardSetups.WINDOWS.first, canPlus = setup.window < CardSetups.WINDOWS.last,
                    onMinus = { save(setup.copy(window = setup.window - 1)) }, onPlus = { save(setup.copy(window = setup.window + 1)) },
                )
                ValueRow(
                    "表格",
                    if (profile?.sheets != null && setup.profile && setup.sheets != "") "改造" else setup.sheets,
                    buildList {
                        if (profile?.sheets != null && setup.profile) add("改造" to "改造版")
                        add(null to "默认（${defaultSheets ?: "无"}）")
                        add("" to "不填表")
                        addAll(sheetNames.map { it to it })
                    },
                ) { save(setup.copy(sheets = it.takeUnless { it == "改造" })) }
            }

            Group {
                SwitchRow("查资料", setup.tools, first = true) { save(setup.copy(tools = it, web = setup.web && it)) }
                SwitchRow("联网", setup.web) { save(setup.copy(web = it, tools = it || setup.tools)) }
                SwitchRow("检定", checks) { save(setup.copy(checks = it)) }
                ValueRow(
                    "剧本",
                    setup.script?.takeIf { it in scriptNames },
                    listOf<Pair<String?, String>>(null to if (scriptNames.isEmpty()) "无" else "自由游玩") + scriptNames.map { it to it },
                    enabled = scriptNames.isNotEmpty(),
                ) { save(setup.copy(script = it)) }
                if (setup.script != null) StepperRow(
                    "每步", "${setup.scriptStep} 字",
                    canMinus = setup.scriptStep > StoryScripts.STEPS.first, canPlus = setup.scriptStep < StoryScripts.STEPS.last,
                    onMinus = { save(setup.copy(scriptStep = setup.scriptStep - 500)) }, onPlus = { save(setup.copy(scriptStep = setup.scriptStep + 500)) },
                )
            }

            Group {
                SwitchRow("插图", setup.image, first = true) { save(setup.copy(image = it)) }
                AnimatedVisibility(setup.image, enter = fadeIn(tween(220, easing = EaseOutStrong)) + expandVertically(tween(220, easing = EaseOutStrong)), exit = fadeOut(tween(140)) + shrinkVertically(tween(140, easing = EaseOutStrong))) {
                    Column {
                        ValueRow(
                            "服务", setup.imageProfile,
                            listOf<Pair<String?, String>>(null to "默认（${app.images.config.takeIf { it.ready }?.label ?: "未配置"}）") + imageProfiles.map { it.id to it.label },
                        ) { save(setup.copy(imageProfile = it)) }
                        ValueRow("画风", setup.imageStyle ?: Illustrator.Style().name, Illustrator.Styles.all(customStyles).map { it.name to it.name }) { save(setup.copy(imageStyle = it)) }
                        ValueRow("分镜", setup.imageModel, listOf<Pair<String?, String>>(null to "同正文") + modelChoices) { save(setup.copy(imageModel = it)) }
                        ValueRow("每天", setup.imageBudget, listOf(0 to "不限") + listOf(5, 10, 20, 50).map { it to "$it 张" }) { save(setup.copy(imageBudget = it)) }
                        SwitchRow("固定种子", setup.imageSeed) { save(setup.copy(imageSeed = it)) }
                        NavRow("角色外貌", "${setup.appearances.size}") { looks = true }
                    }
                }
            }

            // 没适配过的卡只有初始化入口；初始化过的显示改造版开关和工作台入口。
            Group {
                if (profile == null) NavRow("初始化", first = true, leading = { Monogram("", Icons.Outlined.AutoFixHigh) }) { bench = true }
                else {
                    SwitchRow("改造版", setup.profile, first = true, leading = { Monogram("", Icons.Outlined.AutoFixHigh) }) { save(setup.copy(profile = it)) }
                    NavRow("工作台", profile.model) { bench = true }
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
        onGuide = { next -> app.profiles.put(cardId, next) },
        (listOf<Pair<String?, String>>(null to "默认（${app.settings.config.label}）") + modelChoices) to
            (listOf<Pair<String?, String>>(null to "默认（${defaultPreset?.name ?: "不用预设"}）", "" to "不用预设") + presetChoices),
        (listOf<Pair<String?, String>>(null to "同正文（${writer.label}）") + modelChoices) to (listOf<Pair<String?, String>>(null to "内置提示词") + presetChoices),
        onDismiss = { staging = false },
    ) { save(it) }
    if (looks) AppearanceSheet(setup.appearances, onDismiss = { looks = false }) { save(app.setups.get(cardId).copy(appearances = it)) }
}

/** 角色外貌库：一行一个人物，名字和外貌词。插图时自动记新人物，这里可以改、删、补。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearanceSheet(saved: Map<String, String>, onDismiss: () -> Unit, onSave: (Map<String, String>) -> Unit) {
    val rows = remember { saved.entries.map { it.key to it.value }.toMutableStateList() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocalTones.current.page,
    ) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            rows.forEachIndexed { index, (name, look) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledField(name, { rows[index] = it to look }, label = { Text("名字") }, singleLine = true, modifier = Modifier.width(96.dp))
                    Spacer(Modifier.width(6.dp))
                    FilledField(look, { rows[index] = name to it }, label = { Text("外貌") }, modifier = Modifier.weight(1f), maxLines = 3)
                    IconButton(onClick = { rows.removeAt(index) }) { Icon(Icons.Outlined.Delete, contentDescription = "删除") }
                }
            }
            TextButton(onClick = { rows.add("" to "") }) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text("添加人物", modifier = Modifier.padding(start = 4.dp))
            }
            SheetActions(onDismiss = onDismiss, onSave = {
                onSave(rows.filter { it.first.isNotBlank() && it.second.isNotBlank() }.associate { it.first.trim() to it.second.trim() })
                onDismiss()
            })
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
    skills: Map<String, List<WritingSkills.Skill>>,
    app: GoRPApp,
    profile: CardProfiles.Profile?,
    onGuide: (CardProfiles.Profile) -> Unit,
    write: Pair<List<Pair<String?, String>>, List<Pair<String?, String>>>,
    other: Pair<List<Pair<String?, String>>, List<Pair<String?, String>>>,
    onDismiss: () -> Unit,
    save: (CardSetups.Setup) -> Unit,
) {
    // 没初始化过的卡也能直接写：保存时新建一份只有阶段要求的改造结果。
    val base = profile ?: CardProfiles.Profile(model = "手写")
    fun guide(change: (CardProfiles.Profile) -> CardProfiles.Profile) = onGuide(change(base).let { if (profile == null) it.copy(createdAt = System.currentTimeMillis()) else it })
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocalTones.current.page,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            StageRow("正文", WritingSkills.WRITE, setup.write, null, write, skills, app, Guide(base.write, null) { text -> guide { it.copy(write = text) } }) { save(setup.copy(write = it)) }
            StageRow("评审", WritingSkills.REVIEW, setup.review, setup.review.enabled, other, skills, app, Guide(base.reviewGuide, Review.SYSTEM + "\n\n" + Review.RULES) { text -> guide { it.copy(reviewGuide = text) } }) {
                save(setup.copy(review = it))
            }
            StageRow("构思", WritingSkills.PLAN, setup.plan, setup.plan.enabled, other, skills, app, Guide(base.plan, Stages.PLAN) { text -> guide { it.copy(plan = text) } }) { save(setup.copy(plan = it)) }
            StageRow(if (mvu) "填表·变量" else "填表", WritingSkills.UPDATE, setup.update, setup.update.enabled, other, skills, app, Guide(base.update, Stages.UPDATE) { text -> guide { it.copy(update = text) } }) {
                save(setup.copy(update = it))
            }
            StageRow("总结", WritingSkills.SUMMARY, setup.summary, setup.summary.enabled, other, skills, app, Guide(base.summary, Stages.SUMMARY) { text -> guide { it.copy(summary = text) } }) { save(setup.copy(summary = it)) }
        }
    }
}

/** 一个阶段的本卡要求：[text] 是工作台写的（可改），[base] 是内置的基础提示词（只读，没有时为 null）。 */
private class Guide(val text: String, val base: String?, val onSave: (String) -> Unit)

/** 一个阶段一组：首行是名称（[enabled] 不为空时带开关），下面模型、预设、Skill、本卡要求各一行。 */
@Composable
private fun StageRow(
    label: String,
    key: String,
    stage: CardSetups.Stage,
    enabled: Boolean?,
    choices: Pair<List<Pair<String?, String>>, List<Pair<String?, String>>>,
    all: Map<String, List<WritingSkills.Skill>>,
    app: GoRPApp,
    guide: Guide,
    onChange: (CardSetups.Stage) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val skills = all[key].orEmpty()
    Group {
        if (enabled != null) SwitchRow(label, enabled, first = true) { onChange(stage.copy(enabled = it)) }
        else GroupRow(label, first = true)
        val active = enabled != false
        ValueRow("模型", stage.model, choices.first, enabled = active) { onChange(stage.copy(model = it)) }
        ValueRow("预设", stage.preset, choices.second, enabled = active) { onChange(stage.copy(preset = it)) }
        val names = skills.filter { it.name in stage.skills }.map { it.name }
        NavRow(
            "写作 Skill",
            when {
                names.isEmpty() -> "不用"
                names.size <= 2 -> names.joinToString(" · ")
                else -> "${names.size} 条"
            },
        ) { picking = true }
        NavRow("本卡要求", guide.text.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty) ?: "空") { editing = true }
    }
    if (picking) StageSkillsSheet(label, key, stage.skills, skills, app, onChange = { onChange(stage.copy(skills = it)) }) { picking = false }
    if (editing) GuideEditor(guide, onDismiss = { editing = false })
}

/** 本卡要求的编辑页：上面是可折叠的只读基础提示词，下面是本卡要求全文。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuideEditor(guide: Guide, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(guide.text) }
    var showBase by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalTones.current.page) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(SheetPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            guide.base?.let { base ->
                FilterChip(showBase, onClick = { showBase = !showBase }, label = { Text("基础提示词") }, shape = CircleShape, colors = onChip())
                AnimatedVisibility(showBase, enter = fadeIn(tween(220, easing = EaseOutStrong)) + expandVertically(tween(220, easing = EaseOutStrong)), exit = fadeOut(tween(140)) + shrinkVertically(tween(140, easing = EaseOutStrong))) {
                    Text(base, style = MaterialTheme.typography.bodySmall, color = LocalTones.current.faint)
                }
            }
            FilledField(text, { text = it }, label = { Text("本卡要求") }, minLines = 10, maxLines = 24, textStyle = MaterialTheme.typography.bodySmall)
            SheetActions(onDismiss = onDismiss, saveEnabled = text != guide.text, onSave = { guide.onSave(text.trim()); onDismiss() })
        }
    }
}

/**
 * 一个阶段用哪几条写作 Skill：一行一条，右边开关。点一行改内容。
 * 内置的带「内置」标记，改了等于另存一份，原来那条还在。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StageSkillsSheet(
    label: String,
    key: String,
    chosen: List<String>,
    skills: List<WritingSkills.Skill>,
    app: GoRPApp,
    onChange: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var editing by remember { mutableStateOf<WritingSkills.Skill?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocalTones.current.page,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(
                "「$label」这一步用哪几条写作方法。勾上的会写进这一阶段的提示词。",
                style = MaterialTheme.typography.bodySmall,
                color = LocalTones.current.faint,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Group {
                skills.forEachIndexed { index, skill ->
                    GroupRow(
                        skill.name,
                        first = index == 0,
                        subtitle = skill.description,
                        badge = if (skill.builtin) ({ Tag("内置") }) else null,
                        leading = { Monogram("", Icons.Outlined.EditNote) },
                        onClick = { editing = skill },
                        trailing = {
                            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                                Switch(
                                    skill.name in chosen,
                                    { on ->
                                        onChange(if (on) chosen + skill.name else chosen - skill.name)
                                    },
                                    modifier = Modifier.padding(end = 10.dp),
                                )
                            }
                        },
                    )
                }
                AddRow("新建${label} Skill", first = skills.isEmpty()) { editing = WritingSkills.Skill("") }
            }
        }
    }
    editing?.let { skill ->
        SkillEditor(
            app, key, skill,
            onDismiss = { editing = null },
            onSave = { next ->
                app.skills.save(key, next, skill.name.takeIf { it.isNotBlank() && it != next.name })
                // 刚建好就用上：这一步本来就要用它，才点进来建。
                if (next.name !in chosen) onChange(chosen + next.name)
                editing = null
            },
            onDelete = if (skill.name.isNotBlank() && !skill.builtin) ({
                app.skills.delete(key, skill.name)
                onChange(chosen - skill.name)
                editing = null
            }) else null,
        )
    }
}

/** 紧凑的下拉选择：一行字，点开菜单。 */
@Composable
internal fun <T> Pick(selected: T, options: List<Pair<T, String>>, modifier: Modifier = Modifier, enabled: Boolean = true, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val tones = LocalTones.current
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().clip(Radius.sm).background(tones.page).border(1.dp, tones.rule, Radius.sm).clickable(enabled) { open = true }.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                options.firstOrNull { it.first == selected }?.second ?: options.first().second,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else tones.faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = tones.faint, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { (value, text) -> DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(value); open = false }) }
        }
    }
}
