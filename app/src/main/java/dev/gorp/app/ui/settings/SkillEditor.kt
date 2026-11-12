package dev.gorp.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import dev.gorp.app.ui.theme.GoRPIcons
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.story.StagePresets
import dev.gorp.app.ui.theme.FoldIn
import dev.gorp.app.ui.theme.FoldOut
import dev.gorp.app.ui.theme.LocalTones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 写作 Skill 的编辑页：手写，或贴一段样文让模型提炼文风后再改。
 *
 * 内置的那几条（[StagePresets.isBuiltin]）是保底：只读，不能改名、改内容、删除，只能在各阶段里开关。
 * 想按自己的口味改，就点「另存一份」，从副本上改——原来的那条还在，随时能切回去。副本存在同一个阶段（[stage]）里。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SkillEditor(
    app: GoRPApp,
    stage: String,
    saved: StagePresets.Entry,
    onDismiss: () -> Unit,
    onSave: (StagePresets.Entry) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val builtin = saved.builtin || app.skills.isBuiltin(stage, saved.name)
    // 内置的进来是只读；点了「另存一份」才切成可编辑的副本。
    var readonly by rememberSaveable { mutableStateOf(builtin) }
    var name by rememberSaveable { mutableStateOf(saved.name) }
    var description by rememberSaveable { mutableStateOf(saved.description) }
    var body by rememberSaveable { mutableStateOf(saved.body) }
    var sample by rememberSaveable { mutableStateOf("") }
    var distilling by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSample by remember { mutableStateOf(saved.name.isBlank()) }
    var deleting by remember { mutableStateOf(false) }
    // 表单在中间滚，删除/取消/保存钉在底部；「样文提炼」是辅助工具，放在主字段（名称、场景、写法）下面。
    // 写法六行起步，点到外面就丢稿太狠：走编辑壳，改过先问。
    val dirty = name != saved.name || description != saved.description || body != saved.body || sample.isNotBlank()
    EditSheet(dirty = dirty, onDismiss = onDismiss) {
        // 键盘开着时面板只剩一小截高度（横屏几乎是一条缝）：固定底栏照旧占高，滚动区就被压没了。
        // 紧凑时改成底栏跟着内容滚（见 CompactSheetScope）。
        val actions: @Composable (Boolean) -> Unit = { inScroll ->
            Column(Modifier.padding(start = if (inScroll) 0.dp else 16.dp, end = if (inScroll) 0.dp else 16.dp, bottom = 8.dp)) {
                if (readonly) {
                    SheetActions(
                        onDismiss = onDismiss,
                        onSave = {
                            name = saved.name + "·改"
                            readonly = false
                        },
                        saveLabel = "另存一份",
                    )
                } else {
                    SheetActions(
                        onDismiss = onDismiss,
                        saveEnabled = name.isNotBlank() && body.isNotBlank(),
                        onDelete = onDelete?.takeIf { saved.name.isNotBlank() && !builtin }?.let { { deleting = true } },
                        onSave = { onSave(StagePresets.Entry(name.trim(), description.trim(), body.trim())) },
                    )
                }
            }
        }
        CompactSheetScope { imeOpen ->
        Column(Modifier.imePadding()) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (readonly) {
                    Text(
                        "内置方法，只读",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalTones.current.faint,
                    )
                }
                Field("名称", name, { name = it }, enabled = !readonly)
                FilledField(description, { description = it }, label = { Text("适用场景") }, minLines = 1, maxLines = 3, enabled = !readonly, textStyle = MaterialTheme.typography.bodySmall)
                FilledField(body, { body = it }, label = { Text("写法") }, minLines = 6, maxLines = 12, enabled = !readonly, textStyle = MaterialTheme.typography.bodySmall)
                if (!readonly) {
                    Group {
                        RevealRow("样文提炼", showSample, first = true, icon = GoRPIcons.Sparkle) { showSample = !showSample }
                    }
                    AnimatedVisibility(showSample, enter = FoldIn, exit = FoldOut) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledField(
                                sample, { sample = it },
                                label = { Text("样文") },
                                placeholder = { Text("贴一段文字") },
                                minLines = 3, maxLines = 8, enabled = !distilling,
                                textStyle = MaterialTheme.typography.bodySmall,
                            )
                            if (distilling) LinearProgressIndicator(Modifier.fillMaxWidth())
                            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            FilledTonalButton(
                                onClick = {
                                    distilling = true; error = null
                                    scope.launch {
                                        try {
                                            val skill = app.chats.distillSkill(sample, null)
                                            if (name.isBlank()) name = skill.name
                                            description = skill.description
                                            body = skill.body
                                            showSample = false
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            error = e.message ?: e.javaClass.simpleName
                                        } finally {
                                            distilling = false
                                        }
                                    }
                                },
                                enabled = sample.isNotBlank() && !distilling,
                                shape = CircleShape,
                                colors = onTonal(),
                            ) { Text("提炼文风") }
                        }
                    }
                }
                if (imeOpen) actions(true)
            }
            if (!imeOpen) actions(false)
        }
        }
    }
    if (deleting && onDelete != null) Confirm("删除「${saved.name}」？", onConfirm = onDelete, onDismiss = { deleting = false })
}
