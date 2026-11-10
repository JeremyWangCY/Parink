package dev.gorp.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.ImageClient
import dev.gorp.app.data.image.ImageConfig
import dev.gorp.app.data.image.ImageOptions
import dev.gorp.app.data.image.ImageTuning
import dev.gorp.app.data.image.NaiUc
import dev.gorp.app.data.image.NovelAi
import dev.gorp.app.data.image.PromptFamily
import dev.gorp.app.data.llm.ServiceModel
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import kotlinx.coroutines.launch

/**
 * 插图页。第一行选生图工具（各服务里配好的生图模型），这是逻辑起点：下面的模型、尺寸、出图参数、画风写法都跟着它变，
 * 只显示这个工具用得上的项。出图参数写回服务里那个模型（[dev.gorp.app.data.llm.ModelSettings.updateModel]），
 * 服务页只管连接和模型名。每张卡用哪个画风在卡设置里选，这里没有「当前画风」。
 */
@Composable
fun ImageList(app: GoRPApp) {
    val settings = app.images
    var styling by remember { mutableStateOf<Illustrator.Style?>(null) }
    var tuning by remember { mutableStateOf(false) }
    val custom by settings.styles.collectAsStateWithLifecycle()
    val profiles by settings.profiles.collectAsStateWithLifecycle()
    val defaultId by settings.defaultId.collectAsStateWithLifecycle()
    val config = remember(profiles, defaultId) { settings.config.takeIf { profiles.isNotEmpty() } }
    val family = config?.api?.family
    fun update(change: (ServiceModel) -> ServiceModel) { config?.let { app.settings.updateModel(it.id, change) } }
    fun tune(change: (ImageTuning) -> ImageTuning) = update { it.copy(tuning = change(it.tuning)) }

    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item {
            Group {
                if (config == null) {
                    GroupRow("生图工具", first = true, leading = { Monogram("", Icons.Outlined.Image) }, trailing = { Faint("未配置", Modifier.padding(end = 12.dp)) })
                } else {
                    ValueRow("生图工具", config.id, profiles.map { it.id to it.label }, first = true, leading = { Monogram("", Icons.Outlined.Image) }) { settings.setDefault(it) }
                    ToolRows(config, ::update, ::tune, onTuning = { tuning = true })
                }
            }
        }
        item {
            Group {
                Illustrator.Styles.all(custom).forEachIndexed { index, style ->
                    val own = custom.any { it.name == style.name }
                    GroupRow(
                        style.name,
                        first = index == 0,
                        subtitle = style.variant(family ?: PromptFamily.TAGS).positive,
                        leading = { Monogram("", if (own) Icons.Outlined.Brush else Icons.Outlined.Palette) },
                        // 全是内置时每行都挂「内置」没有信息量；有了自建的才用它把两类分开。
                        badge = if (!own && custom.isNotEmpty()) ({ Tag("内置") }) else null,
                        onClick = { styling = style },
                    )
                }
                AddRow("添加画风") { styling = Illustrator.Style(name = "") }
            }
        }
    }
    if (tuning && config != null) TuningSheet(config, ::update, ::tune, onDismiss = { tuning = false })
    styling?.let { style ->
        val own = custom.any { it.name == style.name }
        StyleEditor(
            style,
            family = family ?: PromptFamily.TAGS,
            onDismiss = { styling = null },
            onSave = { settings.saveStyle(it, style.name.takeIf { own }); styling = null },
            onDelete = if (own) ({ settings.deleteStyle(style.name); styling = null }) else null,
        )
    }
}

/** 工具下面紧跟的几行：NovelAI 的模型、尺寸档、OpenAI / Gemini 的质量档，和进出图参数的入口。 */
@Composable
private fun ColumnScope.ToolRows(config: ImageConfig, update: ((ServiceModel) -> ServiceModel) -> Unit, tune: ((ImageTuning) -> ImageTuning) -> Unit, onTuning: () -> Unit) {
    val api = config.api
    if (api == ImageApi.NOVELAI) {
        val models = ImageOptions.NAI_MODELS.map { it.value to it.label }.let { list -> if (list.any { it.first == config.model }) list else list + (config.model to config.model) }
        ValueRow("模型", config.model, models) { picked -> update { it.copy(model = picked) } }
    }
    val sizes = ImageOptions.sizes(api, config.model).map { it.value to sizeLabel(api, it) }
        .let { list -> if (list.any { it.first == config.size }) list else list + (config.size to config.size.replace('x', '×')) }
    ValueRow("尺寸", config.size, sizes) { picked -> update { it.copy(size = picked) } }
    val grades = ImageOptions.grades(api, config.model)
    if (grades.isNotEmpty()) SegmentRow(if (api == ImageApi.GEMINI) "图片大小" else "质量", config.tuning.grade, grades.map { it.value to it.label }) { picked -> tune { it.copy(grade = picked) } }
    if (api == ImageApi.OPENAI && config.model.lowercase().startsWith("dall-e-3")) {
        SegmentRow("风格", config.style, listOf("" to "默认", "vivid" to "鲜明", "natural" to "自然")) { picked -> update { it.copy(style = picked) } }
    }
    if (api == ImageApi.NOVELAI || api == ImageApi.SD_WEBUI || api == ImageApi.COMFYUI) {
        NavRow("出图参数", tuningSummary(config), leading = { Monogram("", Icons.Outlined.Tune) }, onClick = onTuning)
    }
}

private fun sizeLabel(api: ImageApi, option: ImageOptions.Option): String {
    val size = option.value.replace('x', '×')
    val cost = if (api == ImageApi.NOVELAI && ImageOptions.naiCostsAnlas(option.value)) " · 扣 Anlas" else ""
    return "${option.label} $size$cost"
}

private fun tuningSummary(config: ImageConfig): String {
    val tuning = config.tuning
    val steps = tuning.steps.takeIf { it > 0 } ?: 28
    val cfg = tuning.cfg.takeIf { it > 0 } ?: if (config.api == ImageApi.NOVELAI) 5.0 else 7.0
    val sampler = when (config.api) {
        ImageApi.NOVELAI -> ImageOptions.NAI_SAMPLERS.firstOrNull { it.value == tuning.sampler.ifBlank { "k_euler_ancestral" } }?.label ?: tuning.sampler
        else -> tuning.sampler.ifBlank { null }
    }
    return listOfNotNull("$steps 步", "CFG ${number(cfg)}", sampler).joinToString(" · ")
}

private fun number(value: Double) = if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()

/**
 * 出图参数：只列当前工具的。NovelAI：采样器、步数 / scale、rescale / 噪点表、负面预设、质量词、分角色、出图间隔、Anlas；
 * SD WebUI / ComfyUI：采样器、步数 / CFG；ComfyUI 另有工作流。数字框留空用默认值。
 */
@Composable
private fun TuningSheet(config: ImageConfig, update: ((ServiceModel) -> ServiceModel) -> Unit, tune: ((ImageTuning) -> ImageTuning) -> Unit, onDismiss: () -> Unit) {
    val api = config.api
    val tuning = config.tuning
    val scope = rememberCoroutineScope()
    var steps by remember { mutableStateOf(tuning.steps.takeIf { it > 0 }?.toString().orEmpty()) }
    var cfg by remember { mutableStateOf(tuning.cfg.takeIf { it > 0 }?.let(::number).orEmpty()) }
    var rescale by remember { mutableStateOf(tuning.cfgRescale.takeIf { it > 0 }?.let(::number).orEmpty()) }
    var interval by remember { mutableStateOf(tuning.interval.takeIf { it > 0 }?.toString().orEmpty()) }
    var anlas by remember { mutableStateOf<String?>(null) }
    var anlasLoading by remember { mutableStateOf(false) }
    BottomSheet(onDismiss = onDismiss) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (api == ImageApi.NOVELAI) {
                SheetPanel {
                    ValueRow("采样器", tuning.sampler.ifBlank { "k_euler_ancestral" }, ImageOptions.NAI_SAMPLERS.map { it.value to it.label }, first = true) { picked -> tune { it.copy(sampler = picked) } }
                    ValueRow("噪点表", tuning.noise, ImageOptions.NAI_NOISE.map { it.value to it.label }) { picked -> tune { it.copy(noise = picked) } }
                    SegmentRow("负面预设", tuning.uc, NaiUc.entries.map { it to it.label }) { picked -> tune { it.copy(uc = picked) } }
                    SwitchRow("质量词", tuning.quality) { on -> tune { it.copy(quality = on) } }
                    SwitchRow("分角色", tuning.characters) { on -> tune { it.copy(characters = on) } }
                    GroupRow(
                        "剩余 Anlas",
                        trailing = {
                            anlas?.let { Faint(it) }
                            IconButton(
                                enabled = !anlasLoading,
                                onClick = {
                                    anlasLoading = true
                                    scope.launch {
                                        anlas = runCatching { ImageClient().novelAiAnlas(config.baseUrl, config.apiKey) }.fold({ "%,d".format(it) }, { it.message ?: "查询失败" })
                                        anlasLoading = false
                                    }
                                },
                            ) {
                                if (anlasLoading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Outlined.Refresh, contentDescription = "刷新余额")
                            }
                        },
                    )
                }
            } else {
                Field(
                    "采样器", tuning.sampler, { text -> tune { it.copy(sampler = text.trim()) } },
                    placeholder = if (api == ImageApi.COMFYUI) "euler_ancestral" else "DPM++ 2M",
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(
                    "步数", steps,
                    { text -> steps = text.filter(Char::isDigit).take(3); tune { it.copy(steps = steps.toIntOrNull() ?: 0) } },
                    KeyboardType.Number, Modifier.weight(1f), placeholder = "28",
                )
                Field(
                    if (api == ImageApi.NOVELAI) "Scale" else "CFG", cfg,
                    { text -> cfg = decimal(text); tune { it.copy(cfg = cfg.toDoubleOrNull() ?: 0.0) } },
                    KeyboardType.Decimal, Modifier.weight(1f), placeholder = if (api == ImageApi.NOVELAI) "5" else "7",
                )
            }
            if (api == ImageApi.NOVELAI) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(
                        "Rescale", rescale,
                        { text -> rescale = decimal(text); tune { it.copy(cfgRescale = rescale.toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: 0.0) } },
                        KeyboardType.Decimal, Modifier.weight(1f), placeholder = "0",
                    )
                    Field(
                        "出图间隔（秒）", interval,
                        { text -> interval = text.filter(Char::isDigit).take(2); tune { it.copy(interval = interval.toIntOrNull()?.coerceAtMost(NovelAi.MAX_INTERVAL) ?: 0) } },
                        KeyboardType.Number, Modifier.weight(1f), placeholder = NovelAi.DEFAULT_INTERVAL.toString(),
                    )
                }
            }
            Field("自定义尺寸", config.size, { text -> update { it.copy(size = text.filter { c -> c.isDigit() || c == 'x' || c == 'X' }.lowercase()) } }, placeholder = "1024x1024")
            if (api == ImageApi.COMFYUI) {
                FilledField(
                    config.workflow,
                    { text -> update { it.copy(workflow = text) } },
                    label = { Text("工作流") },
                    placeholder = { Text("%prompt% %negative% %width% %height% %seed% %model% %steps% %cfg% %sampler%") },
                    minLines = 3,
                    maxLines = 8,
                    textStyle = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private fun decimal(text: String) = text.filter { it.isDigit() || it == '.' }.take(5)

/** 抽屉里的分组底板。 */
@Composable
private fun SheetPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(LocalTones.current.raised).padding(horizontal = 12.dp), content = content)
}

/**
 * 画风模板：按当前工具的写法（[family]）编辑正向和负面，出图时按所用工具取对应写法；换工具时自动换到那一类，不用自己挑。
 * 正向里会被替换的占位：标签类是 {{scene}} {{characters}}，NovelAI 的人物走分角色栏只用 {{scene}}，自然语言是 {{scene}} {{characters}}。
 * 改内置的会另存一份同名的。
 */
@Composable
private fun StyleEditor(saved: Illustrator.Style, family: PromptFamily, onDismiss: () -> Unit, onSave: (Illustrator.Style) -> Unit, onDelete: (() -> Unit)?) {
    var name by remember { mutableStateOf(saved.name) }
    var draft by remember { mutableStateOf(saved.variant(family)) }
    var deleting by remember { mutableStateOf(false) }
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.imePadding()) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Field("名称", name, { name = it })
                FilledField(
                    draft.positive, { draft = draft.copy(positive = it) },
                    label = { Text("正向") },
                    placeholder = { Text(placeholder(family)) },
                    minLines = 6, maxLines = 6, textStyle = MaterialTheme.typography.bodySmall,
                )
                FilledField(draft.negative, { draft = draft.copy(negative = it) }, label = { Text("负向") }, minLines = 3, maxLines = 3, textStyle = MaterialTheme.typography.bodySmall)
            }
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                SheetActions(
                    onDismiss = onDismiss,
                    saveEnabled = name.isNotBlank() && draft.positive.isNotBlank(),
                    onDelete = onDelete?.let { { deleting = true } },
                    onSave = { onSave(saved.copy(name = name.trim()).withVariant(family, draft)) },
                )
            }
        }
    }
    if (deleting && onDelete != null) Confirm("删除画风「${saved.name}」？", onConfirm = onDelete, onDismiss = { deleting = false })
}

private fun placeholder(family: PromptFamily) = when (family) {
    PromptFamily.TAGS -> "illustration, {{scene}}, {{characters}}, detailed background"
    PromptFamily.NOVELAI -> "illustration, {{scene}}, detailed background"
    PromptFamily.NATURAL -> "An anime-style illustration. {{scene}} {{characters}}"
}
