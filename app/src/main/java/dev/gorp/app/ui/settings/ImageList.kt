package dev.gorp.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.chat.Illustrator
import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.ImageConfig
import dev.gorp.app.data.image.ImageSettings
import dev.gorp.app.data.image.PromptFamily
import dev.gorp.app.ui.theme.LocalTones

/** 插图：画风模板。生图模型在「模型」里随服务一起配，默认用哪个也在那里选。 */
@Composable
fun ImageList(settings: ImageSettings) {
    var styling by remember { mutableStateOf<Illustrator.Style?>(null) }
    val custom by settings.styles.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item {
            Group {
                Illustrator.Styles.all(custom).forEachIndexed { index, style ->
                    val own = custom.any { it.name == style.name }
                    GroupRow(
                        style.name,
                        first = index == 0,
                        subtitle = style.variant(PromptFamily.TAGS).positive,
                        leading = { Monogram("", if (own) Icons.Outlined.Brush else Icons.Outlined.Palette) },
                        badge = if (own) null else ({ Tag("内置") }),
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
            onDismiss = { styling = null },
            onSave = { settings.saveStyle(it, style.name.takeIf { own }); styling = null },
            onDelete = if (own) ({ settings.deleteStyle(style.name); styling = null }) else null,
        )
    }
}

/**
 * 画风模板：SD 标签、NovelAI、自然语言三类后端各一套正向和负面，出图时按所用后端取。
 * 正向里的 {{characters}} {{action}} {{setting}} {{lighting}} {{camera}} {{scene}} 会被画面要点替换。改内置的会另存一份同名的。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StyleEditor(saved: Illustrator.Style, onDismiss: () -> Unit, onSave: (Illustrator.Style) -> Unit, onDelete: (() -> Unit)?) {
    var name by remember { mutableStateOf(saved.name) }
    var family by remember { mutableStateOf(PromptFamily.TAGS) }
    // 三类各自的草稿；没单独写过的类先填推出来的写法，玩家改了才存。
    val drafts = remember { PromptFamily.entries.associateWith { mutableStateOf(saved.variant(it)) } }
    val draft = drafts.getValue(family)
    var deleting by remember { mutableStateOf(false) }
    ModalBottomSheet(dragHandle = null, onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalTones.current.page) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(SheetPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Field("名称", name, { name = it })
            InlineSegments(PromptFamily.entries.map { it to it.label }, family, { family = it }, Modifier.fillMaxWidth(), fill = true)
            FilledField(
                draft.value.positive, { draft.value = draft.value.copy(positive = it) },
                label = { Text("正向") },
                placeholder = { Text(if (family == PromptFamily.NATURAL) "{{scene}} {{characters}}" else "{{characters}} {{action}} {{setting}} {{lighting}} {{camera}}") },
                minLines = 3, maxLines = 8, textStyle = MaterialTheme.typography.bodySmall,
            )
            FilledField(draft.value.negative, { draft.value = draft.value.copy(negative = it) }, label = { Text("负向") }, minLines = 2, maxLines = 6, textStyle = MaterialTheme.typography.bodySmall)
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
    if (deleting && onDelete != null) Confirm("删除画风「${saved.name}」？", onConfirm = onDelete, onDismiss = { deleting = false })
}
