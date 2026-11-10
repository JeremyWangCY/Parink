package dev.gorp.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.ImageClient
import dev.gorp.app.data.image.NovelAi
import dev.gorp.app.data.image.NaiUc
import dev.gorp.app.data.llm.ModelCatalog
import dev.gorp.app.data.llm.ModelKind
import dev.gorp.app.data.llm.Probe
import dev.gorp.app.data.llm.Provider
import dev.gorp.app.data.llm.Reasoning
import dev.gorp.app.data.llm.Service
import dev.gorp.app.data.llm.ServiceModel
import dev.gorp.app.data.llm.Vendor
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.tabular
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val ModelKind.icon: ImageVector
    get() = when (this) {
        ModelKind.CHAT -> Icons.Outlined.SmartToy
        ModelKind.IMAGE -> Icons.Outlined.Image
        ModelKind.EMBEDDING -> Icons.Outlined.Hub
        ModelKind.RERANK -> Icons.Outlined.Sort
        ModelKind.TTS -> Icons.Outlined.RecordVoiceOver
    }

/** 模型页：所有模型一张表，点进去编辑；添加时先选类型。地址和 Key 存在「连接」里，同一个连接下的模型共用。 */
@Composable
internal fun ServiceList(app: GoRPApp) {
    val settings = app.settings
    val services by settings.services.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Pair<Service?, ServiceModel?>?>(null) }
    val rows = services.flatMap { service -> service.models.map { service to it } }.sortedBy { it.second.kind.ordinal }
    val defaultText by settings.defaultId.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item {
            Group {
                rows.forEachIndexed { index, (service, model) ->
                    GroupRow(
                        model.model,
                        first = index == 0,
                        subtitle = listOfNotNull(service.label, summary(model)).joinToString(" · "),
                        leading = { Monogram("", model.kind.icon) },
                        badge = when {
                            service.missingKey -> ({ Tag("未填 Key", warn = true) })
                            model.kind == ModelKind.CHAT && model.id == defaultText -> ({ Tag("默认") })
                            else -> null
                        },
                        onClick = { editing = service to model },
                    )
                }
                AddRow("添加模型", first = rows.isEmpty()) { editing = null to null }
            }
        }
    }
    editing?.let { (service, model) ->
        ModelEditor(
            services = services,
            owner = service,
            saved = model,
            onDismiss = { editing = null },
            onSave = { connection, edited, extra -> settings.saveModel(connection, edited, extra); editing = null },
            onDelete = { model?.let { settings.deleteModel(it.id) }; editing = null },
        )
    }
}

/** 默认模型，放在「通用」里：各处没单独选模型时用这里的。 */
@Composable
internal fun DefaultModels(app: GoRPApp) {
    val settings = app.settings
    val text by settings.profiles.collectAsStateWithLifecycle()
    val images by app.images.profiles.collectAsStateWithLifecycle()
    val vectors by settings.embeddings.collectAsStateWithLifecycle()
    val rankers by settings.rerankers.collectAsStateWithLifecycle()
    val voices by settings.voices.collectAsStateWithLifecycle()
    val defaultText by settings.defaultId.collectAsStateWithLifecycle()
    val defaultImage by app.images.defaultId.collectAsStateWithLifecycle()
    val defaultVector by settings.defaultEmbeddingId.collectAsStateWithLifecycle()
    val defaultRanker by settings.defaultRerankId.collectAsStateWithLifecycle()
    val defaultVoice by settings.defaultVoiceId.collectAsStateWithLifecycle()
    Group {
        DefaultRow(ModelKind.CHAT, defaultText ?: text.firstOrNull()?.id, text.map { it.id to it.label }, first = true, onPick = settings::setDefault)
        // 生图 / 向量 / 重排 / 语音这四类默认值，只有已经配过服务才出现：
        // 没配的时候它们是四个「—」，白占四行，把真正要改的项挤到屏外。配完一家自然浮出来。
        if (images.isNotEmpty()) DefaultRow(ModelKind.IMAGE, defaultImage ?: images.firstOrNull()?.id, images.map { it.id to it.label }, onPick = app.images::setDefault)
        if (vectors.isNotEmpty()) DefaultRow(ModelKind.EMBEDDING, defaultVector ?: vectors.firstOrNull()?.id, vectors.map { it.id to it.label }, onPick = settings::setDefaultEmbedding)
        if (rankers.isNotEmpty()) DefaultRow(ModelKind.RERANK, defaultRanker ?: rankers.firstOrNull()?.id, rankers.map { it.id to it.label }, onPick = settings::setDefaultRerank)
        if (voices.isNotEmpty()) DefaultRow(ModelKind.TTS, defaultVoice ?: voices.firstOrNull()?.id, voices.map { it.id to it.label }, onPick = settings::setDefaultVoice)
    }
}

@Composable
private fun DefaultRow(kind: ModelKind, selected: String?, options: List<Pair<String, String>>, first: Boolean = false, onPick: (String?) -> Unit) {
    GroupRow(
        // 「默认对话」会被读成「某一个默认的对话」，带上「模型」才是指这一类的默认模型。
        "默认${kind.label}模型",
        first = first,
        leading = { Monogram("", kind.icon) },
        trailing = {
            if (options.isEmpty()) Text("—", color = LocalTones.current.faint, modifier = Modifier.padding(end = 12.dp))
            // 收起时只写模型名，服务商留给菜单：`tokenrhythm · deepseek-v4.1-flash` 在 200dp 里
            // 会先截掉模型名——恰好是唯一能认出「是哪一个」的那半截。
            else Pick<String?>(selected, options, Modifier.width(200.dp).padding(end = 8.dp), compact = { it.substringAfter(" · ", it) }) { onPick(it) }
        },
    )
}

/** 服务商预设：选一家带出地址和默认协议，只列能挂这类模型的。最后一项是自定义地址。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VendorSheet(kind: ModelKind, onDismiss: () -> Unit, onPick: (Vendor) -> Unit) {
    BottomSheet(onDismiss = onDismiss) {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Group {
                    Vendor.all.filter { kind in it.kinds }.forEachIndexed { index, vendor ->
                        GroupRow(
                            vendor.label,
                            first = index == 0,
                            subtitle = capability(vendor),
                            leading = { VendorMark(vendor) },
                            onClick = { onPick(vendor) },
                        )
                    }
                }
            }
        }
    }
}

private fun capability(vendor: Vendor) = (vendor.kinds.map { it.label } + listOfNotNull("本地".takeIf { !vendor.needsKey })).joinToString(" · ")

private const val NEW = "new"

/**
 * 编辑或添加一个模型。最上面选类型，然后选连接（已有的，或新建：服务商预设、地址、Key、协议），
 * 再填模型名和参数。对话模型的参数照 SillyTavern：上下文长度、最大输出、思考强度、温度。
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ModelEditor(
    services: List<Service>,
    owner: Service?,
    saved: ServiceModel?,
    onDismiss: () -> Unit,
    onSave: (Service, ServiceModel, List<ServiceModel>) -> Unit,
    onDelete: () -> Unit,
) {
    val tones = LocalTones.current
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf(saved?.kind ?: ModelKind.CHAT) }
    var connection by remember { mutableStateOf(owner ?: services.firstOrNull { kind in it.kind.kinds } ?: Service(vendor = "deepseek")) }
    var model by remember { mutableStateOf(saved ?: ServiceModel(model = "")) }
    var contextSize by remember { mutableStateOf(model.contextSize.takeIf { it > 0 }?.toString().orEmpty()) }
    var maxTokens by remember { mutableStateOf(model.maxTokens.toString()) }
    // NovelAI：两张图的间隔（防 429）和账户剩余 Anlas
    var intervalText by remember { mutableStateOf(model.tuning.interval.takeIf { it > 0 }?.toString().orEmpty()) }
    var anlas by remember { mutableStateOf<String?>(null) }
    var anlasLoading by remember { mutableStateOf(false) }
    var cfgText by remember { mutableStateOf(model.tuning.cfg.takeIf { it > 0 }?.toString().orEmpty()) }
    val extra = remember { mutableStateListOf<String>() }
    var showKey by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var fetched by remember { mutableStateOf<List<String>?>(null) }
    var fetching by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val vendor = connection.kind
    val existing = services.any { it.id == connection.id }
    val connections = services.filter { kind in it.kind.kinds }

    fun current() = model.copy(
        model = model.model.trim(),
        kind = kind,
        contextSize = contextSize.toIntOrNull()?.coerceIn(0, 10_000_000) ?: 0,
        maxTokens = maxTokens.toIntOrNull()?.coerceIn(1, 1_000_000) ?: model.maxTokens,
    )
    fun pickKind(next: ModelKind) {
        kind = next
        result = null
        // 当前连接挂不了这类模型时，换到能挂的第一个，没有就新建。
        if (next !in vendor.kinds) connection = connections.firstOrNull { next in it.kind.kinds } ?: services.firstOrNull { next in it.kind.kinds }
            ?: Service(vendor = Vendor.all.first { next in it.kinds }.id)
    }

    // 三段：类型分段钉在顶上、删除/取消/保存钉在底部，中间的表单在两者之间滚。
    // 原来底栏跟着表单一起滚，刚打开只露出半截，得先往下滑才能保存。
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.imePadding()) {
            // 模型类型五选一：并排一次看完，不用点开下拉。
            InlineSegments(
                options = ModelKind.entries.map { it to it.label },
                selected = kind,
                onSelect = { pickKind(it) },
                fill = true,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
            )
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 选的东西（连接、服务商、协议）都是分组里的行，填的东西（地址、Key、模型名、数字）都是输入框：一张表单一种规矩。
                Panel {
                    ValueRow(
                        "连接",
                        if (existing) connection.id else NEW,
                        connections.map { it.id to it.label } + (NEW to "新建连接"),
                        first = true,
                    ) { id ->
                        result = null
                        connection = services.firstOrNull { it.id == id } ?: Service(vendor = Vendor.all.first { kind in it.kinds }.id)
                    }
                    GroupRow(vendor.label, subtitle = capability(vendor), leading = { VendorMark(vendor) }, onClick = { switching = true })
                    if (kind == ModelKind.CHAT && vendor.protocol != null) {
                        // 和预设一样时存空，以后预设改了跟着走。
                        ValueRow("API 协议", connection.chat, Provider.entries.map { it to it.label }) { picked ->
                            connection = connection.copy(protocol = picked.takeIf { it != vendor.protocol })
                        }
                    }
                }
                if (!existing) Field("连接名称", connection.name, { connection = connection.copy(name = it) }, placeholder = vendor.label)
                Field("地址", connection.baseUrl, { connection = connection.copy(baseUrl = it) }, KeyboardType.Uri)
                FilledField(
                    value = connection.apiKey,
                    onValueChange = { connection = connection.copy(apiKey = it.trim()) },
                    label = { Text(if (vendor.needsKey) "API Key" else "API Key（可留空）") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = if (showKey) "隐藏" else "显示")
                        }
                    },
                )
                FilledField(
                    value = model.model,
                    onValueChange = { model = model.copy(model = it); result = null },
                    label = { Text("模型") },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(
                            enabled = !fetching && connection.baseUrl.isNotBlank(),
                            onClick = {
                                fetching = true
                                error = null
                                scope.launch {
                                    runCatching { ModelCatalog.list(connection) }
                                        .onSuccess { fetched = it.ifEmpty { vendor.suggested } }
                                        .onFailure { error = it.message ?: "获取失败"; fetched = vendor.suggested.takeIf { list -> list.isNotEmpty() } }
                                    fetching = false
                                }
                            },
                        ) {
                            if (fetching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Icon(Icons.AutoMirrored.Outlined.List, contentDescription = "获取模型列表")
                        }
                    },
                )
                if (extra.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        extra.toList().forEach { name -> FilterChip(true, onClick = { extra.remove(name) }, label = { Text(name) }, shape = CircleShape, colors = onChip()) }
                    }
                }
                if (model.model.isBlank() && extra.isEmpty()) {
                    val suggested = vendor.suggested.filter { Service.guessKind(it, vendor) == kind }
                    if (suggested.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        suggested.forEach { option -> FilterChip(false, onClick = { model = model.copy(model = option) }, label = { Text(option) }, shape = CircleShape, colors = onChip()) }
                    }
                }
                when (kind) {
                    ModelKind.CHAT -> {
                        // 快选档就是上下文长度的值，贴在它下面成一组；最大输出另起一行。
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Field("上下文长度", contextSize, { contextSize = it.filter(Char::isDigit) }, KeyboardType.Number, placeholder = "不限")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(32_000, 64_000, 128_000, 200_000, 1_000_000).forEach { option ->
                                    FilterChip(contextSize == option.toString(), onClick = { contextSize = option.toString() }, label = { Text(tokens(option)) }, shape = CircleShape, colors = onChip())
                                }
                            }
                        }
                        Field("最大输出", maxTokens, { maxTokens = it.filter(Char::isDigit) }, KeyboardType.Number)
                        // 温度：未设置不等于 0。先选「默认 / 自定义」，选自定义才出滑杆，
                        // 免得一个停住不动的滑杆既不能拖也看不出是没设过。
                        val temperature = model.temperature?.toFloat()
                        Panel {
                            // 思考强度互斥、选项少：分段一次看全，不用点开下拉。
                            SegmentRow(
                                "思考", model.reasoning,
                                listOf<Pair<Reasoning?, String>>(null to "自动") + Reasoning.entries.map { it to it.label },
                                first = true,
                            ) { model = model.copy(reasoning = it) }
                            SegmentRow(
                                "温度", temperature != null, listOf(false to "默认", true to "自定义"),
                            ) { custom -> model = model.copy(temperature = if (custom) (temperature ?: 1f).toDouble() else null) }
                            if (temperature != null) {
                                Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Slider(
                                        value = temperature,
                                        onValueChange = { model = model.copy(temperature = ((it * 20).roundToInt() / 20f).toDouble()) },
                                        valueRange = 0f..2f,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "%.2f".format(temperature),
                                        style = MaterialTheme.typography.bodyMedium.tabular(),
                                        modifier = Modifier.width(52.dp).padding(start = 8.dp),
                                    )
                                }
                            }
                        }
                    }
                    ModelKind.IMAGE -> {
                        val api = vendor.image
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            imageSizes(api, model.model).forEach { option ->
                                FilterChip(model.size == option, onClick = { model = model.copy(size = option) }, label = { Text(option) }, shape = CircleShape, colors = onChip())
                            }
                        }
                        Field("尺寸", model.size, { model = model.copy(size = it) }, placeholder = "1024x1024")
                        if (api == ImageApi.OPENAI) Field("风格", model.style, { model = model.copy(style = it) }, placeholder = "留空或 vivid / natural")
                        if (api == ImageApi.NOVELAI) {
                            Panel {
                                SwitchRow("质量词", model.tuning.quality, first = true) { model = model.copy(tuning = model.tuning.copy(quality = it)) }
                                SegmentRow("负面预设", model.tuning.uc, NaiUc.entries.map { it to it.label }) { model = model.copy(tuning = model.tuning.copy(uc = it)) }
                                GroupRow(
                                    "剩余 Anlas",
                                    subtitle = anlas ?: "点右边刷新",
                                    trailing = {
                                        IconButton(
                                            enabled = !anlasLoading,
                                            onClick = {
                                                anlasLoading = true
                                                scope.launch {
                                                    anlas = runCatching { ImageClient().novelAiAnlas(connection.baseUrl, connection.apiKey) }
                                                        .fold({ "%,d".format(it) }, { it.message ?: "查询失败" })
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
                            Field(
                                "出图间隔（秒）", intervalText,
                                { text ->
                                    intervalText = text.filter(Char::isDigit).take(2)
                                    model = model.copy(tuning = model.tuning.copy(interval = intervalText.toIntOrNull()?.coerceAtMost(NovelAi.MAX_INTERVAL) ?: 0))
                                },
                                KeyboardType.Number, placeholder = NovelAi.DEFAULT_INTERVAL.toString(),
                            )
                        }
                        if (api == ImageApi.NOVELAI || api == ImageApi.SD_WEBUI || api == ImageApi.COMFYUI) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Field(
                                    "步数", model.tuning.steps.takeIf { it > 0 }?.toString().orEmpty(),
                                    { text -> model = model.copy(tuning = model.tuning.copy(steps = text.filter(Char::isDigit).take(3).toIntOrNull() ?: 0)) },
                                    KeyboardType.Number, Modifier.weight(1f), placeholder = "28",
                                )
                                Field(
                                    "CFG", cfgText,
                                    { text -> cfgText = text.filter { it.isDigit() || it == '.' }.take(5); model = model.copy(tuning = model.tuning.copy(cfg = cfgText.toDoubleOrNull() ?: 0.0)) },
                                    KeyboardType.Decimal, Modifier.weight(1f), placeholder = if (api == ImageApi.NOVELAI) "5" else "7",
                                )
                            }
                            Field(
                                "采样器", model.tuning.sampler, { model = model.copy(tuning = model.tuning.copy(sampler = it.trim())) },
                                placeholder = when (api) {
                                    ImageApi.NOVELAI -> "k_euler_ancestral"
                                    ImageApi.COMFYUI -> "euler_ancestral"
                                    else -> "DPM++ 2M"
                                },
                            )
                        }
                        if (vendor.image == ImageApi.COMFYUI) {
                            FilledField(
                                model.workflow,
                                { model = model.copy(workflow = it) },
                                label = { Text("工作流") },
                                placeholder = { Text("%prompt% %negative% %width% %height% %seed% %model%") },
                                minLines = 3,
                                maxLines = 8,
                                textStyle = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    ModelKind.TTS -> Field("音色", model.voice, { model = model.copy(voice = it) }, placeholder = voiceHint(vendor))
                    else -> Unit
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = !checking && model.model.isNotBlank() && connection.baseUrl.isNotBlank(),
                        onClick = {
                            checking = true
                            scope.launch {
                                result = runCatching { Probe.check(connection, current()) }.fold({ true to it }, { false to (it.message ?: it.javaClass.simpleName) })
                                checking = false
                            }
                        },
                    ) {
                        if (checking) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Icon(Icons.Outlined.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("检测", modifier = Modifier.padding(start = 6.dp))
                    }
                    result?.let { (ok, text) ->
                        Text(text, style = MaterialTheme.typography.labelSmall, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, maxLines = 2)
                    }
                }
                error?.let { Faint(it) }
            }
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                SheetActions(
                    onDismiss = onDismiss,
                    saveEnabled = model.model.isNotBlank() && connection.baseUrl.isNotBlank(),
                    onDelete = if (saved != null) ({ deleting = true }) else null,
                    onSave = {
                        val edited = current()
                        // 一起勾选的其他模型用同样的参数，各自一个 id。
                        onSave(connection, edited, extra.filter { it != edited.model }.map { edited.copy(id = java.util.UUID.randomUUID().toString(), model = it) })
                    },
                )
            }
        }
    }
    if (switching) VendorSheet(kind, onDismiss = { switching = false }) { next ->
        // 地址还是上一家的默认值时跟着换，改过的不动；协议回到新预设。
        val baseUrl = if (connection.baseUrl == vendor.baseUrl || connection.baseUrl.isBlank()) next.baseUrl else connection.baseUrl
        connection = connection.copy(vendor = next.id, baseUrl = baseUrl, protocol = null)
        switching = false
    }
    fetched?.let { list ->
        val taken = services.flatMap { it.models }.filter { it.id != saved?.id }.map { it.model }.toSet()
        ModelPicker(list, vendor, kind, taken, onDismiss = { fetched = null }) { picked ->
            picked.firstOrNull()?.let { model = model.copy(model = it) }
            extra.clear()
            extra.addAll(picked.drop(1))
            fetched = null
        }
    }
    if (deleting) Confirm("删除「${saved?.model}」？", onConfirm = onDelete, onDismiss = { deleting = false })
}

private fun summary(model: ServiceModel): String? = when (model.kind) {
    ModelKind.CHAT -> listOfNotNull(
        model.contextSize.takeIf { it > 0 }?.let { "上下文 ${tokens(it)}" },
        "输出 ${tokens(model.maxTokens)}",
        model.reasoning?.let { "思考 ${it.label}" },
    ).joinToString(" · ")
    ModelKind.IMAGE -> model.size
    ModelKind.TTS -> model.voice.ifBlank { null }
    else -> model.kind.label
}

/** 各后端常用的尺寸档：OpenAI 只收固定几档，NovelAI 用官网的竖 / 横 / 方，Gemini 按宽高比。 */
internal fun imageSizes(api: ImageApi?, model: String): List<String> = when {
    api == ImageApi.OPENAI && model.startsWith("dall-e-3") -> listOf("1024x1024", "1792x1024", "1024x1792")
    api == ImageApi.OPENAI -> listOf("1024x1024", "1536x1024", "1024x1536")
    api == ImageApi.NOVELAI -> listOf("832x1216", "1216x832", "1024x1024")
    api == ImageApi.GEMINI -> listOf("1024x1024", "768x1344", "1344x768", "896x1152")
    else -> listOf("1024x1024", "832x1216", "1216x832", "768x1344")
}

private fun tokens(value: Int) = if (value >= 1000 && value % 1000 == 0) "${value / 1000}k" else value.toString()

private fun voiceHint(vendor: Vendor) = when (vendor.id) {
    "gemini" -> "Kore"
    "minimax" -> "female-shaonv"
    "siliconflow" -> "FunAudioLLM/CosyVoice2-0.5B:alex"
    else -> "alloy"
}

/** 拉回来的模型列表：搜索、勾选，可以一次加好几个；像当前类型的排前面。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelPicker(options: List<String>, vendor: Vendor, kind: ModelKind, existing: Set<String>, onDismiss: () -> Unit, onPick: (List<String>) -> Unit) {
    var query by remember { mutableStateOf("") }
    val picked = remember { mutableStateListOf<String>() }
    val shown = options.filter { query.isBlank() || it.contains(query.trim(), ignoreCase = true) }.sortedBy { Service.guessKind(it, vendor) != kind }
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SearchBox(query, { query = it }, "搜索 ${options.size} 个模型", Modifier.weight(1f))
                TextButton(onClick = { onPick(picked.toList()) }, enabled = picked.isNotEmpty()) { Text("选好 ${picked.size}") }
            }
            LazyColumn(Modifier.heightIn(max = 520.dp)) {
                itemsIndexed(shown, key = { _, it -> it }) { _, option ->
                    val added = option in existing
                    Row(
                        Modifier.fillMaxWidth().clickable(!added) { if (option in picked) picked.remove(option) else picked.add(option) }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(added || option in picked, onCheckedChange = null, enabled = !added, modifier = Modifier.padding(12.dp))
                        Text(option, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Service.guessKind(option, vendor).takeIf { it != kind }?.let { Tag(it.label) }
                    }
                }
            }
        }
    }
}

/** 抽屉里的分组底板：和 [Group] 一样的圆角浅底，行字离底板边 12dp。 */
@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(LocalTones.current.raised).padding(horizontal = 12.dp), content = content)
}

/** 服务商的标：一般是名字首字；「自定义」没有品牌，首字「自」像个占位，换成链接图标。 */
@Composable
internal fun VendorMark(vendor: Vendor) {
    if (vendor.id == Vendor.CUSTOM) Monogram("", Icons.Outlined.Link) else Monogram(vendor.label)
}
