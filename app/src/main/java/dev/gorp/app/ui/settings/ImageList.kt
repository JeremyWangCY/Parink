package dev.gorp.app.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.SaveAs
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.ImageOptions
import dev.gorp.app.data.image.RefMode
import dev.gorp.app.data.image.ImageSettings
import dev.gorp.app.data.image.NaiUc
import dev.gorp.app.data.image.PromptFamily
import dev.gorp.app.data.image.Ref
import dev.gorp.app.data.llm.ModelSettings
import dev.gorp.app.ui.theme.IconAction
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 插图：一套预设就是一份完整的绘画设置——生图模型、尺寸、每楼张数、分镜模型、间隔、种子、
 * 出图参数（采样、高清修复、VAE、CLIP Skip、参考图）和三段提示词。
 * 顶上选预设，选中的这套内容就在下面，改哪存哪，没有保存键；换一套就是整套换。
 */
@Composable
fun ImageList(settings: ImageSettings, models: ModelSettings, setups: CardSetups, onOpenModels: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val custom by settings.styles.collectAsStateWithLifecycle()
    val selected by settings.selected.collectAsStateWithLifecycle()
    val presets = remember(custom) { Illustrator.Styles.all(custom) }
    val style = presets.firstOrNull { it.name == selected } ?: presets.first()
    // 没存过、或这套被删了，就记下当前这套；退出页面再进来、改内置另存成同名自建项，选中都不会飘到别的预设。
    LaunchedEffect(selected, presets) {
        if (selected == null || presets.none { it.name == selected }) settings.selectStyle(presets.first().name)
    }
    val own = custom.any { it.name == style.name }
    var naming by remember { mutableStateOf<NameAction?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var exportText by remember { mutableStateOf<String?>(null) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = exportText
        exportText = null
        if (uri != null && text != null) {
            runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } }
                .onFailure { dev.gorp.app.ui.theme.Feedback.failure("导出失败", it) }
        }
    }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: error("读不到文件")
                    settings.importStyles(text)
                }
            }
            result.fold({ dev.gorp.app.ui.theme.Feedback.show("已导入 ${it.size} 套") }, { dev.gorp.app.ui.theme.Feedback.failure("导入失败", it) })
        }
    }

    fun export() {
        exportText = settings.exportStyles(listOf(style))
        saver.launch("gorp-绘画预设-${style.name}.json")
    }

    fun confirmName(action: NameAction, name: String) {
        // 内置预设是代码里的模板，改不了名字；动过任意设置才落成同名自建项，那时候才算 own。
        // 没落成自建项时「改名」只会多一份内容相同的副本，还会把卡里指向内置名的引用一起改掉。
        if (action == NameAction.RENAME && (!own || name == style.name)) { naming = null; return }
        when (action) {
            NameAction.NEW -> {
                settings.saveStyle(Illustrator.Style(name = name))
                settings.selectStyle(name)
            }
            // 另存为只多一份：原来那套不改、当前选中的也不动，所以给一句回执免得以为没生效。
            NameAction.SAVE_AS -> {
                settings.saveStyle(style.copy(name = name))
                dev.gorp.app.ui.theme.Feedback.show("已存为 $name")
            }
            NameAction.RENAME -> {
                settings.renameStyle(style.name, name)
                setups.renameImageStyle(style.name, name)
            }
        }
        naming = null
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Row(Modifier.padding(start = 20.dp, end = 16.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            PresetPicker(style.name, presets.map { it.name }, Modifier.weight(1f)) { settings.selectStyle(it) }
            PresetActionsMenu(
                own = own,
                onNew = { naming = NameAction.NEW },
                onCopy = { settings.selectStyle(duplicate(settings, style)) },
                onSaveAs = { naming = NameAction.SAVE_AS },
                onRename = { naming = NameAction.RENAME },
                onImport = { opener.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                onExport = { export() },
                onDelete = { confirmDelete = true },
            )
        }
        PaintingSettings(settings, models, style, onOpenModels)
    }

    naming?.let { action ->
        val taken = presets.map { it.name }.toSet()
        val initial = when (action) {
            NameAction.NEW -> freshName("新预设", taken)
            NameAction.SAVE_AS -> freshName("${style.name} 副本", taken)
            NameAction.RENAME -> style.name
        }
        NameSheet(
            title = when (action) { NameAction.NEW -> "新建预设"; NameAction.SAVE_AS -> "另存为"; NameAction.RENAME -> "重命名" },
            initial = initial, taken = if (action == NameAction.RENAME) taken - style.name else taken,
            onDismiss = { naming = null },
            onConfirm = { confirmName(action, it) },
        )
    }
    if (confirmDelete) Confirm("删除预设「${style.name}」？", onConfirm = {
        settings.deleteStyle(style.name)
        setups.renameImageStyle(style.name, null)
    }, onDismiss = { confirmDelete = false })
}

/**
 * 预设选择器：一格当前这套的名字，点开换。不做成一行「预设 · 名称 ›」，
 * 是因为下面整页都是这一套的内容，选择器得先被看见。
 */
@Composable
private fun PresetPicker(name: String, names: List<String>, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val tones = LocalTones.current
    // 预设多了换成带搜索的面板；少的仍是下拉菜单。
    if (open && needsSearch(names.size)) SearchablePicker(
        options = names.map { PickerOption(it, it) },
        selected = name,
        onSelect = { onSelect(it); open = false },
        onDismiss = { open = false },
        hint = "搜索预设",
    )
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().height(44.dp)
                .clip(Radius.md).border(1.dp, tones.rule, Radius.md)
                .clickable { open = true }
                .padding(start = 12.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(Icons.Filled.ArrowDropDown, contentDescription = "换预设", tint = tones.faint)
        }
        DropdownMenu(open && !needsSearch(names.size), { open = false }) {
            names.forEach { each ->
                DropdownMenuItem(
                    text = { Text(each, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = if (each == name) ({ Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) else null,
                    onClick = { onSelect(each); open = false },
                )
            }
        }
    }
}

/** 复制出来的预设默认叫「X 副本」，重名了往后编号；新名字一并选中。 */
internal fun duplicate(settings: ImageSettings, style: Illustrator.Style): String {
    val stem = style.name.trim().ifBlank { "绘画预设" }
    val taken = Illustrator.Styles.all(settings.styles.value)
    var name = "$stem 副本"
    var index = 2
    while (taken.any { it.name == name }) {
        name = "$stem 副本 $index"
        index++
    }
    settings.saveStyle(style.copy(name = name))
    return name
}

/**
 * 一套预设的内容，插图和卡设置里改的是同一份。
 *
 * 上面是出图参数，行内选；下面是提示词，按 SD 标签 / NovelAI / 自然语言三类各存一套，
 * 每类分前置正面、后置正面和负面，画面（人物、动作、场景）由插图模型写在中间。
 * 改动即存：内置的第一次改动会另存一份同名的，之后就是自建的那份。调用方自己加滚动。
 */
@Composable
internal fun PaintingSettings(
    settings: ImageSettings,
    models: ModelSettings,
    style: Illustrator.Style,
    onOpenModels: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val custom by settings.styles.collectAsStateWithLifecycle()
    val profiles by settings.profiles.collectAsStateWithLifecycle()
    val chats by models.profiles.collectAsStateWithLifecycle()
    val fallback = remember(profiles) { settings.config.takeIf { profiles.isNotEmpty() } }
    val own = custom.any { it.name == style.name }
    var draft by remember(style.name) { mutableStateOf(style) }
    // 存完 style 就跟上 draft，effect 重跑时两者相等，不会再写一次。
    LaunchedEffect(style, draft) {
        if (draft != style) settings.saveStyle(draft, previous = style.name.takeIf { own })
    }
    var seeding by remember { mutableStateOf(false) }
    var refsOpen by remember { mutableStateOf(false) }
    // CFG 是小数，输入中途会停在「6.」这种半截状态，所以文本自己存一份。
    var cfgText by remember(style.name) { mutableStateOf(style.cfg.takeIf { it > 0 }?.toString().orEmpty()) }
    // 尺寸档跟着选中的生图模型走：换模型就换成那家的常用尺寸。
    val model = profiles.firstOrNull { it.id == draft.configId } ?: fallback ?: profiles.firstOrNull()
    // 提示词按生图模型那类后端的写法编辑（没单独写过的类先填推出来的写法，改了才存进 variants）；
    // 换生图模型就跟着换写法，不用自己挑——不再有「SD 标签 / NovelAI / 自然语言」三选一。
    val family = model?.api?.family ?: PromptFamily.TAGS
    val variant = draft.variant(family)
    val api = model?.api
    val tones = LocalTones.current
    val context = LocalContext.current

    Column(modifier) {
        Group {
            val sizes = imageSizes(api, model?.model.orEmpty())
            ValueRow(
                "生图模型",
                draft.configId,
                listOf<Pair<String?, String>>(null to if (profiles.isEmpty()) "还没配" else "跟随默认") +
                    profiles.map { it.id to it.label } + (("ADD" as String?) to "去「模型」页添加"),
                first = true,
            ) { picked -> if (picked == "ADD") onOpenModels() else draft = draft.copy(configId = picked?.takeIf { id -> profiles.any { it.id == id } }) }
            if (api == ImageApi.NOVELAI) {
                val naiModels = listOf("" to "跟模型（${model?.model.orEmpty()}）") + ImageOptions.NAI_MODELS.map { it.value to it.label } +
                    listOf(draft.naiModel).filter { it.isNotBlank() && ImageOptions.NAI_MODELS.none { option -> option.value == it } }.map { it to it }
                ValueRow("NAI 模型", draft.naiModel, naiModels) { draft = draft.copy(naiModel = it) }
            }
            ValueRow(
                "尺寸", draft.size,
                listOf("" to "跟模型${model?.let { "（${it.size}）" }.orEmpty()}") +
                    (sizes + listOf(draft.size).filter { it.isNotBlank() && it !in sizes }).distinct()
                        .map { it to if (api == ImageApi.NOVELAI && ImageOptions.naiCostsAnlas(it)) "$it · 扣 Anlas" else it },
                enabled = model != null && !draft.autoSize,
            ) { draft = draft.copy(size = it) }
            SwitchRow("AI 选尺寸", draft.autoSize) { on ->
                // 交给插图模型定尺寸时，固定尺寸就没有意义了，一并清掉，免得放着两边打架。
                draft = draft.copy(autoSize = on, size = if (on) "" else draft.size)
            }
            ValueRow("每楼张数", draft.shots, (1..Illustrator.MAX_SHOTS).map { it to "$it 张" }) { draft = draft.copy(shots = it) }
            ValueRow("分镜模型", draft.storyboardId, listOf<Pair<String?, String>>(null to "同正文") + chats.map { it.id to it.label }) { draft = draft.copy(storyboardId = it) }
            ValueRow("间隔", draft.interval, listOf(0 to "不等") + listOf(5, 10, 20, 30, 60).map { it to "$it 秒" }) { draft = draft.copy(interval = it) }
            ValueRow("等待时间", draft.wait, dev.gorp.app.data.image.ImageWait.CHOICES.map { it to "$it 秒" }) { draft = draft.copy(wait = it) }
            NavRow("种子", if (draft.seed == 0L) "随机" else "${draft.seed}") { seeding = true }
        }
        // 参数按生图模型的后端来：SD、ComfyUI、NovelAI 要步数、CFG 和采样器，NovelAI 还多质量词和负面预设；
        // 原生生图接口这几样都不收，就不摆出来。
        if (api == ImageApi.SD_WEBUI || api == ImageApi.COMFYUI || api == ImageApi.NOVELAI) {
            Column(
                Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledField(
                        draft.steps.takeIf { it > 0 }?.toString().orEmpty(),
                        { text -> draft = draft.copy(steps = text.filter(Char::isDigit).take(3).toIntOrNull() ?: 0) },
                        label = { Text("步数") }, placeholder = { Text("28") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
                    )
                    FilledField(
                        cfgText,
                        { text ->
                            cfgText = text.filter { it.isDigit() || it == '.' }.take(5)
                            draft = draft.copy(cfg = cfgText.toDoubleOrNull() ?: 0.0)
                        },
                        label = { Text(if (api == ImageApi.NOVELAI) "提示词强度" else "CFG") },
                        placeholder = { Text(if (api == ImageApi.NOVELAI) "5" else "7") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f),
                    )
                }
                if (api == ImageApi.NOVELAI) Group {
                    ValueRow(
                        "采样器", draft.sampler.ifBlank { ImageOptions.NAI_SAMPLERS.first().value },
                        ImageOptions.NAI_SAMPLERS.map { it.value to it.label } +
                            listOf(draft.sampler).filter { it.isNotBlank() && ImageOptions.NAI_SAMPLERS.none { option -> option.value == it } }.map { it to it },
                        first = true,
                    ) { draft = draft.copy(sampler = it) }
                    ValueRow("噪点表", draft.noise, ImageOptions.NAI_NOISE.map { it.value to it.label }) { draft = draft.copy(noise = it) }
                } else FilledField(
                    draft.sampler, { draft = draft.copy(sampler = it.trim()) },
                    label = { Text("采样器") }, singleLine = true,
                    placeholder = {
                        Text(
                            when (api) {
                                ImageApi.NOVELAI -> "k_euler_ancestral"
                                ImageApi.COMFYUI -> "euler_ancestral"
                                else -> "DPM++ 2M"
                            },
                        )
                    },
                )
            }
        }
        if (api == ImageApi.SD_WEBUI || api == ImageApi.COMFYUI) {
            Group {
                ValueRow("调度器", draft.scheduler, listOf("" to "跟模型") + listOf("karras", "exponential", "sgm_uniform", "simple", "ddim_uniform").map { it to it }, first = true) { draft = draft.copy(scheduler = it) }
                FilledField(
                    draft.vae, { draft = draft.copy(vae = it.trim()) },
                    label = { Text("VAE") }, singleLine = true, placeholder = { Text("留空用模型自带的") },
                    modifier = Modifier.padding(vertical = 6.dp),
                )
                ValueRow("CLIP Skip", draft.clipSkip, listOf(0 to "默认") + (1..4).map { it to "$it" }) { draft = draft.copy(clipSkip = it) }
            }
            if (api == ImageApi.SD_WEBUI) {
                Group {
                    SwitchRow("高清修复", draft.hires, first = true) { draft = draft.copy(hires = it) }
                    if (draft.hires) {
                        ValueRow("放大倍数", draft.hiresScale, listOf(1.25, 1.5, 2.0, 2.5, 3.0).map { it to "${it}×" }) { draft = draft.copy(hiresScale = it) }
                        ValueRow("重绘幅度", draft.hiresDenoise, listOf(0.3, 0.4, 0.5, 0.6, 0.7).map { it to it.toString() }) { draft = draft.copy(hiresDenoise = it) }
                        FilledField(
                            draft.hiresSteps.takeIf { it > 0 }?.toString().orEmpty(),
                            { text -> draft = draft.copy(hiresSteps = text.filter(Char::isDigit).take(3).toIntOrNull() ?: 0) },
                            label = { Text("修复步数") }, placeholder = { Text("0 = 同步数") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.padding(vertical = 6.dp),
                        )
                        FilledField(
                            draft.hiresUpscaler, { draft = draft.copy(hiresUpscaler = it.trim()) },
                            label = { Text("放大算法") }, singleLine = true, placeholder = { Text("如 R-ESRGAN 4x+ Anime6B") },
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                    SwitchRow("ADetailer 修脸", draft.adetailer) { draft = draft.copy(adetailer = it) }
                }
            }
        }
        if (api == ImageApi.NOVELAI) {
            Group {
                SwitchRow("质量词", draft.quality, first = true) { draft = draft.copy(quality = it) }
                ValueRow("负面预设", draft.uc, NaiUc.entries.map { it to it.label }) { draft = draft.copy(uc = it) }
                SwitchRow("透明背景", draft.transparent) { draft = draft.copy(transparent = it) }
                SwitchRow("福瑞数据集", draft.furry) { draft = draft.copy(furry = it) }
                SwitchRow("分角色", draft.characters) { draft = draft.copy(characters = it) }
                ValueRow("提示词重缩放", draft.cfgRescale, listOf(0.0, 0.2, 0.4, 0.6, 0.8, 1.0).map { it to if (it == 0.0) "关" else it.toString() }) {
                    draft = draft.copy(cfgRescale = it)
                }
                NavRow("参考图", if (draft.refs.isEmpty()) "无" else "${draft.refs.size} 张") { refsOpen = true }
            }
        }
        Column(
            Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 三个框行数固定：切后端时各套写法长短不一，框跟着变高，整页就上下跳。
            FilledField(
                variant.positive, { draft = draft.withVariant(family, variant.copy(positive = it)) },
                label = { Text("前置正面") },
                placeholder = { Text(if (family == PromptFamily.NATURAL) "A polished anime-style illustration…" else "masterpiece, best quality, illustration") },
                minLines = 4, maxLines = 4, textStyle = MaterialTheme.typography.bodySmall,
            )
            Text(
                "画面（人物、动作、场景）由插图模型补在这里；写 {{characters}} 这类占位符就按你排的位置插",
                style = MaterialTheme.typography.labelSmall, color = tones.faint,
            )
            FilledField(
                variant.suffix, { draft = draft.withVariant(family, variant.copy(suffix = it)) },
                label = { Text("后置正面") },
                placeholder = { Text("detailed background, cinematic lighting, depth of field") },
                minLines = 3, maxLines = 3, textStyle = MaterialTheme.typography.bodySmall,
            )
            FilledField(variant.negative, { draft = draft.withVariant(family, variant.copy(negative = it)) }, label = { Text("负面") }, minLines = 3, maxLines = 3, textStyle = MaterialTheme.typography.bodySmall)
            FilledField(
                draft.replace, { draft = draft.copy(replace = it) },
                label = { Text("替换规则") }, minLines = 3, maxLines = 5, textStyle = MaterialTheme.typography.bodySmall,
                placeholder = { Text("一行一条，出图前换上：\n1girl => 1girl, solo\n光剑 => glowing sword") },
            )
            Group {
                SwitchRow("提示词清洗", draft.clean, first = true) { draft = draft.copy(clean = it) }
                SwitchRow("提示词翻译", draft.translate) { draft = draft.copy(translate = it) }
            }
            Text(
                if (draft.clean) "清洗：去掉重复标签和多出来的逗号；带括号或 :: 的写法不动。" else "清洗：关着就原样发给生图服务。",
                style = MaterialTheme.typography.labelSmall, color = tones.faint,
            )
            Text(
                if (draft.translate) "翻译：提示词里有中文时，先让分镜模型翻成英文再画。" else "翻译：关着就把提示词原样发出去。",
                style = MaterialTheme.typography.labelSmall, color = tones.faint,
            )
            Box(Modifier.height(8.dp))
        }
    }
    if (seeding) SeedSheet(draft.seed, onDismiss = { seeding = false }) { draft = draft.copy(seed = it) }
    if (refsOpen) {
        val library = (context.applicationContext as dev.gorp.app.GoRPApp).imageReferences
        RefsSheet(
            refs = draft.refs,
            library = library,
            onChange = { draft = draft.copy(refs = it) },
            onDismiss = { refsOpen = false },
            resolve = { uri -> importRef(context, library, uri) },
        )
    }
}

/**
 * 参考图：NovelAI 的 Vibe Transfer（按画风参考）和角色参考（参考角色、风格或两者，风格就是导演参考）。
 * 图放在参考图库里，各套预设都能挑同一张；预设里记库里的 id 和文件路径，图删了就当没这张，不影响出图。
 * 角色参考一次只发第一张，而且和 vibe 不能同时用——有角色参考时 vibe 不发。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun RefsSheet(
    refs: List<Ref>,
    library: dev.gorp.app.data.image.ImageReferences,
    onChange: (List<Ref>) -> Unit,
    onDismiss: () -> Unit,
    resolve: (Uri) -> Ref?,
) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) resolve(uri)?.let { ref -> onChange(refs + ref) }
    }
    val stored by library.all.collectAsStateWithLifecycle()
    val unused = stored.filter { item -> refs.none { it.id == item.id } }
    var browsing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<Int?>(null) }
    BottomSheet(onDismiss = onDismiss) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                SheetTitle("参考图", if (refs.isEmpty()) "没有" else "${refs.size} 张", emptyList())
            }
            refs.forEachIndexed { index, ref ->
                val file = remember(ref.id, ref.path) { ref.id.takeIf(String::isNotBlank)?.let(library::file)?.takeIf { it.exists() } ?: File(ref.path) }
                Group {
                    GroupRow(
                        "参考图 ${index + 1}",
                        subtitle = "强度 ${ref.strength} · ${if (ref.character) "参考${ref.mode.label}" else "画风参考"}",
                        first = true,
                        leading = {
                            if (file.exists()) coil.compose.AsyncImage(
                                model = file,
                                contentDescription = null,
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)),
                            ) else Box(Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)))
                        },
                        trailing = { IconAction(Icons.Outlined.Delete, "删除参考图 ${index + 1}", onClick = { confirmDelete = index }) },
                    )
                    ValueRow("强度", ref.strength, listOf(0.2, 0.4, 0.6, 0.8, 1.0).map { it to "${(it * 100).toInt()}%" }) {
                        onChange(refs.toMutableList().also { list -> list[index] = ref.copy(strength = it) })
                    }
                    ValueRow(
                        "类型", if (ref.character) ref.mode.name else VIBE,
                        listOf(VIBE to "画风（Vibe）") + RefMode.entries.map { it.name to "参考${it.label}" },
                    ) { picked ->
                        val next = if (picked == VIBE) ref.copy(character = false) else ref.copy(character = true, mode = RefMode.valueOf(picked))
                        onChange(refs.toMutableList().also { list -> list[index] = next })
                    }
                    if (ref.character) {
                        ValueRow("保真度", ref.fidelity, listOf(0.25, 0.5, 0.75, 1.0).map { it to "${(it * 100).toInt()}%" }) {
                            onChange(refs.toMutableList().also { list -> list[index] = ref.copy(fidelity = it) })
                        }
                    }
                }
            }
            Group {
                AddRow("加参考图", first = true) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                if (unused.isNotEmpty()) NavRow("从参考图库选", "${unused.size} 张") { browsing = !browsing }
                if (browsing) unused.forEach { item ->
                    GroupRow(
                        item.name.ifBlank { "参考图" },
                        leading = {
                            coil.compose.AsyncImage(
                                model = library.file(item.id),
                                contentDescription = null,
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)),
                            )
                        },
                        onClick = { onChange(refs + Ref(path = library.file(item.id).absolutePath, id = item.id)); browsing = false },
                    )
                }
            }
            Faint(
                "参考图只给 NovelAI 用；同一套预设画图时会带着它一起发。人物参考需要 V4.5 以上的模型。",
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
    confirmDelete?.let { index ->
        Confirm("删掉参考图 ${index + 1}？", onConfirm = {
            onChange(refs.filterIndexed { i, _ -> i != index })
            confirmDelete = null
        }, onDismiss = { confirmDelete = null })
    }
}

/** 把相册里选的图收进参考图库：相册给的临时权限过一阵就失效，光存 uri 下次读不到；进了库别的预设也能挑。 */
private fun importRef(context: android.content.Context, library: dev.gorp.app.data.image.ImageReferences, uri: Uri): Ref? = runCatching {
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    val item = library.put(bytes)
    Ref(path = library.file(item.id).absolutePath, id = item.id)
}.getOrNull()

/** 参考图类型里「画风（Vibe）」那一项的键，其余是 [RefMode] 的名字。 */
private const val VIBE = "VIBE"

/** 种子：填一个数就固定用它，留空或 0 交给生图服务随机。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SeedSheet(saved: Long, onDismiss: () -> Unit, onSave: (Long) -> Unit) {
    var text by remember { mutableStateOf(if (saved == 0L) "" else saved.toString()) }
    BottomSheet(onDismiss = onDismiss) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FilledField(
                text, { text = it.filter(Char::isDigit).take(10) },
                label = { Text("种子") }, placeholder = { Text("0 = 随机") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Faint("留空或 0 就是随机。填同一个数会反复出同一个构图和人物，只换提示词时脸和画面更接近。")
            SheetActions(onDismiss = onDismiss, onSave = { onSave(text.toLongOrNull() ?: 0L); onDismiss() })
        }
    }
}

private enum class NameAction { NEW, SAVE_AS, RENAME }

private fun freshName(stem: String, taken: Set<String>): String {
    var name = stem
    var index = 2
    while (name in taken) { name = "$stem $index"; index++ }
    return name
}

/** 点的是顶上这枚 ⋮，菜单就贴着它展开，不另外从屏幕底下升一层抽屉。 */
@Composable
private fun PresetActionsMenu(
    own: Boolean,
    onNew: () -> Unit,
    onCopy: () -> Unit,
    onSaveAs: () -> Unit,
    onRename: () -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconAction(Icons.Filled.MoreVert, "预设操作", onClick = { open = true })
        DropdownMenu(open, { open = false }, shape = Radius.md) {
            MenuEntry("新建", Icons.Outlined.Add) { open = false; onNew() }
            MenuEntry("复制", Icons.Outlined.ContentCopy) { open = false; onCopy() }
            MenuEntry("另存为", Icons.Outlined.SaveAs) { open = false; onSaveAs() }
            MenuEntry("重命名", Icons.Outlined.Edit, enabled = own) { open = false; onRename() }
            MenuEntry("导入", Icons.Outlined.FileDownload) { open = false; onImport() }
            MenuEntry("导出", Icons.Outlined.FileUpload) { open = false; onExport() }
            HorizontalDivider()
            MenuEntry("删除", Icons.Outlined.Delete, danger = true, enabled = own) { open = false; onDelete() }
        }
    }
}

@Composable
private fun MenuEntry(
    label: String,
    icon: ImageVector,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        enabled = enabled,
        onClick = onClick,
    )
}

/** 新建 / 另存为 / 重命名共用的命名框；重名时确定键不可点，不静默覆盖别的预设。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun NameSheet(title: String, initial: String, taken: Set<String>, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val ok = text.isNotBlank() && text.trim() !in taken
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.imePadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SheetTitle(title, null, emptyList())
            FilledField(text, { text = it }, label = { Text("名称") }, singleLine = true)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("取消") }
                TextButton(enabled = ok, onClick = { onConfirm(text.trim()) }) { Text("确定") }
            }
        }
    }
}
