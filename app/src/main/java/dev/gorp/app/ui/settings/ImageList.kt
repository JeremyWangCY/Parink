package dev.gorp.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Image
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.data.image.ImageSettings
import dev.gorp.app.data.image.PromptFamily
import dev.gorp.app.ui.theme.LocalTones

/**
 * 插图：画风模板。生图模型在「模型」里随服务一起配，默认用哪个也在那里选。
 * 顶上一行写出现在用哪个生图模型、按哪类后端出图：画风模板按后端各存一套，不知道后端就不知道该改哪套。
 * 每张卡用哪个画风在卡设置里选，这里没有「当前画风」。
 */
@Composable
fun ImageList(settings: ImageSettings) {
    var styling by remember { mutableStateOf<Illustrator.Style?>(null) }
    val custom by settings.styles.collectAsStateWithLifecycle()
    val profiles by settings.profiles.collectAsStateWithLifecycle()
    val defaultId by settings.defaultId.collectAsStateWithLifecycle()
    val config = remember(profiles, defaultId) { settings.config.takeIf { profiles.isNotEmpty() } }
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item {
            Group {
                GroupRow(
                    "生图",
                    first = true,
                    leading = { Monogram("", Icons.Outlined.Image) },
                    trailing = {
                        Text(
                            config?.let { c ->
                                val family = c.api.family.label
                                // 服务商名可能已经在配置名里（NovelAI · nai-diffusion…），别再拼一次。
                                if (family in c.label) c.label else "${c.label} · $family"
                            } ?: "未配置",
                            style = MaterialTheme.typography.bodyMedium, color = LocalTones.current.faint,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 220.dp).padding(end = 12.dp),
                        )
                    },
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
                        subtitle = style.variant(config?.api?.family ?: PromptFamily.TAGS).positive,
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
    styling?.let { style ->
        val own = custom.any { it.name == style.name }
        StyleEditor(
            style,
            active = config?.api?.family,
            onDismiss = { styling = null },
            onSave = { settings.saveStyle(it, style.name.takeIf { own }); styling = null },
            onDelete = if (own) ({ settings.deleteStyle(style.name); styling = null }) else null,
        )
    }
}

/**
 * 画风模板：SD 标签、NovelAI、自然语言三类后端各一套正向和负面，出图时按所用后端取。
 * 正向里的 {{characters}} {{action}} {{setting}} {{lighting}} {{camera}} {{scene}} 会被画面要点替换。改内置的会另存一份同名的。
 * [active] 是现在出图用的那类：打开时先停在这类，分段上带一个点。
 */
@Composable
private fun StyleEditor(saved: Illustrator.Style, active: PromptFamily?, onDismiss: () -> Unit, onSave: (Illustrator.Style) -> Unit, onDelete: (() -> Unit)?) {
    var name by remember { mutableStateOf(saved.name) }
    var family by remember { mutableStateOf(active ?: PromptFamily.TAGS) }
    // 三类各自的草稿；没单独写过的类先填推出来的写法，玩家改了才存。
    val drafts = remember { PromptFamily.entries.associateWith { mutableStateOf(saved.variant(it)) } }
    val draft = drafts.getValue(family)
    var deleting by remember { mutableStateOf(false) }
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.imePadding()) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Field("名称", name, { name = it })
                InlineSegments(
                    PromptFamily.entries.map { it to if (it == active) "${it.label} •" else it.label },
                    family, { family = it }, Modifier.fillMaxWidth(), fill = true,
                )
                // 两个框行数固定：切后端时各套写法长短不一，框跟着变高，整个面板的上沿就上下跳。
                FilledField(
                    draft.value.positive, { draft.value = draft.value.copy(positive = it) },
                    label = { Text("正向") },
                    placeholder = { Text(if (family == PromptFamily.NATURAL) "{{scene}} {{characters}}" else "{{characters}} {{action}} {{setting}} {{lighting}} {{camera}}") },
                    minLines = 6, maxLines = 6, textStyle = MaterialTheme.typography.bodySmall,
                )
                FilledField(draft.value.negative, { draft.value = draft.value.copy(negative = it) }, label = { Text("负向") }, minLines = 3, maxLines = 3, textStyle = MaterialTheme.typography.bodySmall)
            }
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                SheetActions(
                    onDismiss = onDismiss,
                    saveEnabled = name.isNotBlank() && drafts.getValue(PromptFamily.TAGS).value.positive.isNotBlank(),
                    onDelete = onDelete?.let { { deleting = true } },
                    onSave = {
                        val base = Illustrator.Style(name, saved.positive, saved.negative, saved.variants)
                        onSave(PromptFamily.entries.fold(base) { style, each -> style.withVariant(each, drafts.getValue(each).value) })
                    },
                )
            }
        }
    }
    if (deleting && onDelete != null) Confirm("删除画风「${saved.name}」？", onConfirm = onDelete, onDismiss = { deleting = false })
}
