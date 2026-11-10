package dev.gorp.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Image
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.data.image.ImageConfig
import dev.gorp.app.data.image.ImageSettings
import dev.gorp.app.data.image.PromptFamily
import dev.gorp.app.ui.theme.LocalTones

/**
 * 插图：绘画预设。生图模型在「模型」页配，预设里挑一个用（不挑就跟随默认）；
 * 预设同时管提示词的三段写法。每张卡用哪个预设在卡设置里选，这里没有「当前预设」。
 */
@Composable
fun ImageList(settings: ImageSettings, onOpenModels: () -> Unit = {}) {
    var styling by remember { mutableStateOf<Illustrator.Style?>(null) }
    val custom by settings.styles.collectAsStateWithLifecycle()
    val profiles by settings.profiles.collectAsStateWithLifecycle()
    val defaultId by settings.defaultId.collectAsStateWithLifecycle()
    val fallback = remember(profiles, defaultId) { settings.config.takeIf { profiles.isNotEmpty() } }
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item {
            Group {
                GroupRow(
                    "生图模型",
                    first = true,
                    leading = { Monogram("", Icons.Outlined.Image) },
                    subtitle = fallback?.let { c ->
                        val family = c.api.family.label
                        // 服务商名可能已经在配置名里（NovelAI · nai-diffusion…），别再拼一次。
                        if (family in c.label) c.label else "${c.label} · $family"
                    } ?: "还没配，去「模型」页加一个生图模型",
                    onClick = onOpenModels,
                )
            }
        }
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

/** 一行说明：用哪个模型 + 前置正面的开头，够分辨两套长得像的预设。 */
private fun summary(style: Illustrator.Style, profiles: List<ImageConfig>, fallback: ImageConfig?): String {
    val model = style.configId?.let { id -> profiles.firstOrNull { it.id == id }?.label } ?: "跟随默认"
    val head = style.positive.replace(Regex("""\{\{\w+\}\}"""), "").split(',').map(String::trim).filter(String::isNotEmpty).take(4).joinToString(", ")
    val where = if (style.configId == null && fallback != null) "$model（${fallback.label}）" else model
    return if (head.isBlank()) where else "$where · $head"
}

/**
 * 绘画预设：名称、用哪个生图模型，按 SD 标签 / NovelAI / 自然语言三类后端各存一套提示词。
 * 提示词分前置正面、后置正面和负面，画面（人物、动作、场景）由插图模型写在中间。
 * 模板里写 {{characters}} {{scene}} 这类占位符就按写的位置插，不写就夹在前置和后置之间。
 * [active] 是现在出图用的那类：打开时先停在这类，分段上带一个点。
 */
@Composable
internal fun StyleEditor(
    saved: Illustrator.Style,
    profiles: List<ImageConfig>,
    fallback: ImageConfig?,
    onOpenModels: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (Illustrator.Style) -> Unit,
    onCopy: (Illustrator.Style) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(saved.name) }
    var configId by remember { mutableStateOf(saved.configId) }
    var family by remember { mutableStateOf(saved.configId?.let { id -> profiles.firstOrNull { it.id == id }?.api?.family } ?: fallback?.api?.family ?: PromptFamily.TAGS) }
    // 三类各自的草稿；没单独写过的类先填推出来的写法，玩家改了才存。
    val drafts = remember { PromptFamily.entries.associateWith { mutableStateOf(saved.variant(it)) } }
    val draft = drafts.getValue(family)
    var deleting by remember { mutableStateOf(false) }
    val tones = LocalTones.current
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.imePadding()) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Field("名称", name, { name = it })
                ValueRow(
                    "生图模型",
                    configId,
                    listOf<Pair<String?, String>>(null to "跟随默认") + profiles.map { it.id to it.label } + (("ADD" as String?) to "去「模型」页添加"),
                ) { picked ->
                    if (picked == "ADD") onOpenModels() else configId = picked?.takeIf { profiles.any { p -> p.id == it } }
                }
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
                TextButton(onClick = {
                    onCopy(
                        saved.copy(
                            name = name, configId = configId,
                            variants = PromptFamily.entries.fold(saved) { style, each -> style.withVariant(each, drafts.getValue(each).value) }.variants,
                            positive = drafts.getValue(PromptFamily.TAGS).value.positive,
                            negative = drafts.getValue(PromptFamily.TAGS).value.negative,
                            suffix = drafts.getValue(PromptFamily.TAGS).value.suffix,
                        ),
                    )
                }) { Text("复制一份") }
            }
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                SheetActions(
                    onDismiss = onDismiss,
                    saveEnabled = name.isNotBlank() && drafts.getValue(PromptFamily.TAGS).value.positive.isNotBlank(),
                    onDelete = onDelete?.let { { deleting = true } },
                    onSave = {
                        onSave(PromptFamily.entries.fold(saved.copy(name = name, configId = configId)) { style, each -> style.withVariant(each, drafts.getValue(each).value) })
                    },
                )
            }
        }
    }
    if (deleting && onDelete != null) Confirm("删除绘画预设「${saved.name}」？", onConfirm = onDelete, onDismiss = { deleting = false })
}
