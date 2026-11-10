package dev.gorp.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.data.image.ImageConfig
import dev.gorp.app.data.image.ImageSettings
import dev.gorp.app.data.image.PromptFamily
import dev.gorp.app.data.llm.ModelSettings
import dev.gorp.app.ui.theme.LocalTones

/**
 * 插图：绘画预设列表。一套预设就是一份完整的绘画设置——生图模型、尺寸、分镜模型、种子、间隔，加上三段提示词；
 * 每张卡在卡设置里选一套，选好点右边的设置键直接进来改的就是这张表。
 */
@Composable
fun ImageList(settings: ImageSettings, models: ModelSettings, onOpenModels: () -> Unit = {}) {
    var styling by remember { mutableStateOf<Illustrator.Style?>(null) }
    val custom by settings.styles.collectAsStateWithLifecycle()
    val profiles by settings.profiles.collectAsStateWithLifecycle()
    val chats by models.profiles.collectAsStateWithLifecycle()
    val fallback = remember(profiles) { settings.config.takeIf { profiles.isNotEmpty() } }
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item {
            Group {
                Illustrator.Styles.all(custom).forEachIndexed { index, style ->
                    val own = custom.any { it.name == style.name }
                    GroupRow(
                        style.name,
                        first = index == 0,
                        subtitle = summary(style, profiles, fallback),
                        leading = { Monogram("", if (own) Icons.Outlined.Brush else Icons.Outlined.Palette) },
                        // 全是内置时每行都挂「内置」没有信息量；有了自建的才用它把两类分开。
                        badge = if (!own && custom.isNotEmpty()) ({ Tag("内置") }) else null,
                        onClick = { styling = style },
                    )
                }
                AddRow("新建绘画预设") { styling = Illustrator.Style(name = "") }
            }
        }
    }
    styling?.let { style ->
        val own = custom.any { it.name == style.name }
        StyleEditor(
            style,
            profiles,
            fallback,
            chats.map { it.id to it.label },
            onOpenModels = onOpenModels,
            onDismiss = { styling = null },
            onSave = { settings.saveStyle(it, style.name.takeIf { own }); styling = null },
            onCopy = { copy ->
                // 复制出来的先落盘，名字带上「副本」，不占用原来的名字。
                val base = copy.name.trim().ifBlank { "绘画预设" }
                var name = "$base 副本"
                var index = 2
                while (Illustrator.Styles.all(settings.styles.value).any { it.name == name }) name = "$base 副本 $index++"
                settings.saveStyle(copy.copy(name = name))
                styling = null
            },
            onDelete = if (own) ({ settings.deleteStyle(style.name); styling = null }) else null,
        )
    }
}

/** 一行说明：用哪个模型、多大，加前置正面的开头，够分辨两套长得像的预设。 */
private fun summary(style: Illustrator.Style, profiles: List<ImageConfig>, fallback: ImageConfig?): String {
    val where = when {
        style.configId != null -> profiles.firstOrNull { it.id == style.configId }?.label ?: "模型已删"
        fallback != null -> "跟随默认（${fallback.label}）"
        else -> "还没配生图模型"
    }
    val size = style.size
    val head = style.positive.replace(Regex("""\{\{\w+\}\}"""), "").split(',').map(String::trim).filter(String::isNotEmpty).take(3).joinToString(", ")
    return listOf(where, size, head).filter(String::isNotBlank).joinToString(" · ")
}

/**
 * 绘画设置：一套预设的全部内容。
 *
 * 上面是出图参数：生图模型、尺寸、分镜模型（谁写画面提示词）、间隔、种子，行内选；
 * 名称和种子填数值，所以是输入框。下面是提示词，按 SD 标签 / NovelAI / 自然语言三类各存一套。
 * 提示词分前置正面、后置正面和负面，画面（人物、动作、场景）由插图模型写在中间；
 * 模板里写 {{characters}} {{scene}} 这类占位符就按写的位置插，不写就夹在前置和后置之间。
 */
@Composable
internal fun StyleEditor(
    saved: Illustrator.Style,
    profiles: List<ImageConfig>,
    fallback: ImageConfig?,
    textModels: List<Pair<String, String>>,
    onOpenModels: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (Illustrator.Style) -> Unit,
    onCopy: (Illustrator.Style) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(saved.name) }
    var configId by remember { mutableStateOf(saved.configId) }
    var size by remember { mutableStateOf(saved.size) }
    var storyboard by remember { mutableStateOf(saved.storyboardId) }
    var seed by remember { mutableStateOf(saved.seed) }
    var gap by remember { mutableStateOf(saved.interval) }
    var seeding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    // 尺寸档跟着选中的生图模型走：换模型就换成那家的常用尺寸。
    val model = profiles.firstOrNull { it.id == configId } ?: fallback ?: profiles.firstOrNull()
    // 三类各自的草稿；没单独写过的类先填推出来的写法，玩家改了才存。
    var family by remember { mutableStateOf(model?.api?.family ?: PromptFamily.TAGS) }
    val drafts = remember { PromptFamily.entries.associateWith { mutableStateOf(saved.variant(it)) } }
    val draft = drafts.getValue(family)
    val tones = LocalTones.current

    fun current(): Illustrator.Style = PromptFamily.entries.fold(
        saved.copy(name = name, configId = configId, size = size.trim(), storyboardId = storyboard, seed = seed, interval = gap),
    ) { style, each -> style.withVariant(each, drafts.getValue(each).value) }

    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.imePadding()) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp)) {
                    Field("名称", name, { name = it })
                }
                Group {
                    val sizes = imageSizes(model?.api, model?.model.orEmpty())
                    ValueRow(
                        "生图模型",
                        configId,
                        listOf<Pair<String?, String>>(null to if (profiles.isEmpty()) "还没配" else "跟随默认") + profiles.map { it.id to it.label } + (("ADD" as String?) to "去「模型」页添加"),
                        first = true,
                    ) { picked -> if (picked == "ADD") onOpenModels() else configId = picked?.takeIf { id -> profiles.any { it.id == id } } }
                    ValueRow(
                        "尺寸", size,
                        listOf("" to "跟模型${model?.let { "（${it.size}）" }.orEmpty()}") +
                            (sizes + listOf(size).filter { it.isNotBlank() && it !in sizes }).distinct().map { it to it },
                        enabled = model != null,
                    ) { size = it }
                    ValueRow("分镜模型", storyboard, listOf<Pair<String?, String>>(null to "同正文") + textModels) { storyboard = it }
                    ValueRow("间隔", gap, listOf(0 to "不等") + listOf(5, 10, 20, 30, 60).map { it to "$it 秒" }) { gap = it }
                    NavRow("种子", if (seed == 0L) "随机" else "$seed") { seeding = true }
                }
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    InlineSegments(
                        PromptFamily.entries.map { it to if (it == family) "${it.label} •" else it.label },
                        family, { family = it }, Modifier.fillMaxWidth(), fill = true,
                    )
                    // 三个框行数固定：切后端时各套写法长短不一，框跟着变高，整个面板的上沿就上下跳。
                    FilledField(
                        draft.value.positive, { draft.value = draft.value.copy(positive = it) },
                        label = { Text("前置正面") },
                        placeholder = { Text(if (family == PromptFamily.NATURAL) "A polished anime-style illustration…" else "masterpiece, best quality, illustration") },
                        minLines = 4, maxLines = 4, textStyle = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "画面（人物、动作、场景）由插图模型补在这里；写 {{characters}} 这类占位符就按你排的位置插",
                        style = MaterialTheme.typography.labelSmall, color = tones.faint,
                    )
                    FilledField(
                        draft.value.suffix, { draft.value = draft.value.copy(suffix = it) },
                        label = { Text("后置正面") },
                        placeholder = { Text("detailed background, cinematic lighting, depth of field") },
                        minLines = 3, maxLines = 3, textStyle = MaterialTheme.typography.bodySmall,
                    )
                    FilledField(draft.value.negative, { draft.value = draft.value.copy(negative = it) }, label = { Text("负面") }, minLines = 3, maxLines = 3, textStyle = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { onCopy(current()) }) { Text("复制一份") }
                }
            }
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                SheetActions(
                    onDismiss = onDismiss,
                    saveEnabled = name.isNotBlank() && drafts.getValue(PromptFamily.TAGS).value.positive.isNotBlank(),
                    onDelete = onDelete?.let { { deleting = true } },
                    onSave = { onSave(current()) },
                )
            }
        }
    }
    if (seeding) SeedSheet(seed, onDismiss = { seeding = false }) { seed = it }
    if (deleting && onDelete != null) Confirm("删除绘画预设「${saved.name}」？", onConfirm = onDelete, onDismiss = { deleting = false })
}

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
