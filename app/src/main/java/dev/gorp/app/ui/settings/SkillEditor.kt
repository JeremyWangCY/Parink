package dev.gorp.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.story.WritingSkills
import dev.gorp.app.ui.theme.EaseOutStrong
import dev.gorp.app.ui.theme.LocalTones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 写作 Skill 的编辑页：手写，或贴一段样文让模型提炼文风后再改。
 *
 * 内置的那几条（[WritingSkills.isBuiltin]）是保底：只读，不能改名、改内容、删除，只能在各阶段里开关。
 * 想按自己的口味改，就点「另存一份」，从副本上改——原来的那条还在，随时能切回去。副本存在同一个阶段（[stage]）里。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SkillEditor(
    app: GoRPApp,
    stage: String,
    saved: WritingSkills.Skill,
    onDismiss: () -> Unit,
    onSave: (WritingSkills.Skill) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val builtin = saved.builtin || app.skills.isBuiltin(stage, saved.name)
    // 内置的进来是只读；点了「另存一份」才切成可编辑的副本。
    var readonly by remember { mutableStateOf(builtin) }
    var name by remember { mutableStateOf(saved.name) }
    var description by remember { mutableStateOf(saved.description) }
    var body by remember { mutableStateOf(saved.body) }
    var sample by remember { mutableStateOf("") }
    var distilling by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSample by remember { mutableStateOf(saved.name.isBlank()) }
    var deleting by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalTones.current.page) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(SheetPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (readonly) {
                Text(
                    "内置的写作方法，不能改也不能删：要按自己的口味调，就另存一份再改。",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalTones.current.faint,
                )
            } else {
                FilterChip(
                    showSample,
                    onClick = { showSample = !showSample },
                    label = { Text("样文提炼") },
                    leadingIcon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
                    shape = CircleShape,
                    colors = onChip(),
                )
                AnimatedVisibility(showSample, enter = fadeIn(tween(220, easing = EaseOutStrong)) + expandVertically(tween(220, easing = EaseOutStrong)), exit = fadeOut(tween(140)) + shrinkVertically(tween(140, easing = EaseOutStrong))) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledField(
                            sample, { sample = it },
                            label = { Text("样文") },
                            placeholder = { Text("贴一段想学的文字，提炼成写作方法") },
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
            Field("名称", name, { name = it }, enabled = !readonly)
            FilledField(description, { description = it }, label = { Text("适用场景") }, minLines = 1, maxLines = 3, enabled = !readonly)
            FilledField(body, { body = it }, label = { Text("写法") }, minLines = 6, maxLines = 12, enabled = !readonly, textStyle = MaterialTheme.typography.bodySmall)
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
                    onSave = { onSave(WritingSkills.Skill(name.trim(), description.trim(), body.trim())) },
                )
            }
        }
    }
    if (deleting && onDelete != null) Confirm("删除写作 Skill「${saved.name}」？已经有卡在用的，那个阶段就变回不用。", onConfirm = onDelete, onDismiss = { deleting = false })
}
