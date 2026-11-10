package dev.gorp.app.ui.settings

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.ImageSettings
import dev.gorp.app.data.image.NaiUc
import dev.gorp.app.data.image.PromptFamily
import dev.gorp.app.data.llm.ModelSettings
import dev.gorp.app.ui.theme.IconAction
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius

/**
 * 插图：一套预设就是一份完整的绘画设置——生图模型、尺寸、分镜模型、间隔、种子和三段提示词。
 * 顶上选预设，选中的这套内容就在下面，改哪存哪，没有保存键；换一套就是整套换。
 */
@Composable
fun ImageList(settings: ImageSettings, models: ModelSettings, onOpenModels: () -> Unit = {}) {
    val custom by settings.styles.collectAsStateWithLifecycle()
    val presets = remember(custom) { Illustrator.Styles.all(custom) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val style = presets.firstOrNull { it.name == picked } ?: presets.first()
    val own = custom.any { it.name == style.name }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Row(Modifier.padding(start = 20.dp, end = 16.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            PresetPicker(style.name, presets.map { it.name }, Modifier.weight(1f)) { picked = it }
            IconAction(Icons.Outlined.ContentCopy, "复制预设", onClick = { picked = duplicate(settings, style) })
        }
        PaintingSettings(settings, models, style, onOpenModels)
        if (own) {
            Row(Modifier.padding(start = 8.dp, top = 4.dp)) {
                TextButton(onClick = { settings.deleteStyle(style.name); picked = null }) {
                    Text("删除「${style.name}」", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/**
 * 预设选择器：一格当前这套的名字，点开换。不做成一行「预设 · 名称 ›」，
 * 是因为下面整页都是这一套的内容，选择器得先被看见。
 */
@Composable
private fun PresetPicker(name: String, names: List<String>, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val tones = LocalTones.current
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
        DropdownMenu(open, { open = false }) {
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
    // CFG 是小数，输入中途会停在「6.」这种半截状态，所以文本自己存一份。
    var cfgText by remember(style.name) { mutableStateOf(style.cfg.takeIf { it > 0 }?.toString().orEmpty()) }
    // 尺寸档跟着选中的生图模型走：换模型就换成那家的常用尺寸。
    val model = profiles.firstOrNull { it.id == draft.configId } ?: fallback ?: profiles.firstOrNull()
    // 三类各自的写法：没单独写过的类先填推出来的写法，改了才存进 variants。
    // 换生图模型时跟着切到那类后端——给 NovelAI 画图，打开还是「自然语言」的框就不对了。
    var family by remember(style.name, model?.api) { mutableStateOf(model?.api?.family ?: PromptFamily.TAGS) }
    val variant = draft.variant(family)
    val tones = LocalTones.current

    Column(modifier) {
        Group {
            val sizes = imageSizes(model?.api, model?.model.orEmpty())
            ValueRow(
                "生图模型",
                draft.configId,
                listOf<Pair<String?, String>>(null to if (profiles.isEmpty()) "还没配" else "跟随默认") +
                    profiles.map { it.id to it.label } + (("ADD" as String?) to "去「模型」页添加"),
                first = true,
            ) { picked -> if (picked == "ADD") onOpenModels() else draft = draft.copy(configId = picked?.takeIf { id -> profiles.any { it.id == id } }) }
            ValueRow(
                "尺寸", draft.size,
                listOf("" to "跟模型${model?.let { "（${it.size}）" }.orEmpty()}") +
                    (sizes + listOf(draft.size).filter { it.isNotBlank() && it !in sizes }).distinct().map { it to it },
                enabled = model != null,
            ) { draft = draft.copy(size = it) }
            ValueRow("分镜模型", draft.storyboardId, listOf<Pair<String?, String>>(null to "同正文") + chats.map { it.id to it.label }) { draft = draft.copy(storyboardId = it) }
            ValueRow("间隔", draft.interval, listOf(0 to "不等") + listOf(5, 10, 20, 30, 60).map { it to "$it 秒" }) { draft = draft.copy(interval = it) }
            NavRow("种子", if (draft.seed == 0L) "随机" else "${draft.seed}") { seeding = true }
        }
        // 参数按生图模型的后端来：SD、ComfyUI、NovelAI 要步数、CFG 和采样器，NovelAI 还多质量词和负面预设；
        // 原生生图接口这几样都不收，就不摆出来。
        val api = model?.api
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
                FilledField(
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
        if (api == ImageApi.NOVELAI) {
            Group {
                SwitchRow("质量词", draft.quality, first = true) { draft = draft.copy(quality = it) }
                ValueRow("负面预设", draft.uc, NaiUc.entries.map { it to it.label }) { draft = draft.copy(uc = it) }
            }
        }
        Column(
            Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            InlineSegments(
                PromptFamily.entries.map { it to if (it == family) "${it.label} •" else it.label },
                family, { family = it }, Modifier.fillMaxWidth(), fill = true,
            )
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
        }
    }
    if (seeding) SeedSheet(draft.seed, onDismiss = { seeding = false }) { draft = draft.copy(seed = it) }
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
