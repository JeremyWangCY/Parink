package dev.gorp.app.ui.settings

import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import dev.gorp.app.ui.theme.EaseOutStrong
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.story.StoryScripts
import dev.gorp.app.data.story.WritingSkills
import dev.gorp.app.ui.theme.LocalTones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 写作素材：写作 Skill 和剧本两组。卡设置里勾选给哪张卡用。 */
@Composable
fun WritingPanel(app: GoRPApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tones = LocalTones.current
    val skills by app.skills.all.collectAsStateWithLifecycle()
    val scripts by app.scripts.names.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<WritingSkills.Skill?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val name = displayName(context, uri)
            runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    val text = if (name.endsWith(".epub", ignoreCase = true)) StoryScripts.epub(bytes) else StoryScripts.decode(bytes)
                    require(text.isNotBlank()) { "没有读到文字" }
                    app.scripts.import(name, text)
                }
            }.onFailure { android.widget.Toast.makeText(context, "导入失败：${it.message}", android.widget.Toast.LENGTH_LONG).show() }
            importing = false
        }
    }
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item {
            Group {
                skills.forEachIndexed { index, skill ->
                    GroupRow(
                        skill.name,
                        first = index == 0,
                        subtitle = skill.description,
                        leading = { Monogram("", Icons.Outlined.EditNote) },
                        onClick = { editing = skill },
                    )
                }
                AddRow("添加写作 Skill", first = skills.isEmpty()) { editing = WritingSkills.Skill("") }
            }
        }
        item {
            Group {
                scripts.forEachIndexed { index, name ->
                    GroupRow(
                        name,
                        first = index == 0,
                        leading = { Monogram("", Icons.Outlined.MenuBook) },
                        trailing = { IconButton(onClick = { deleting = name }) { Icon(Icons.Outlined.Delete, contentDescription = "删除", tint = tones.faint) } },
                    )
                }
                if (importing) LinearProgressIndicator(Modifier.fillMaxWidth())
                AddRow("导入剧本（TXT / Markdown / EPUB）", Icons.Outlined.FileDownload, enabled = !importing, first = scripts.isEmpty() && !importing) {
                    opener.launch(arrayOf("text/*", "application/epub+zip", "application/octet-stream"))
                }
            }
        }
    }
    editing?.let { skill ->
        SkillEditor(
            app, skill,
            onDismiss = { editing = null },
            onSave = { app.skills.save(it, skill.name.ifBlank { null }); editing = null },
            onDelete = if (skill.name.isNotBlank()) ({ app.skills.delete(skill.name); editing = null }) else null,
        )
    }
    deleting?.let { name ->
        Confirm("删除剧本「$name」？绑定它的卡会变回自由游玩。", onConfirm = { app.scripts.delete(name) }, onDismiss = { deleting = null })
    }
}

/** 写作 Skill：手写，或贴一段样文让模型提炼文风后再改。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkillEditor(app: GoRPApp, saved: WritingSkills.Skill, onDismiss: () -> Unit, onSave: (WritingSkills.Skill) -> Unit, onDelete: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(saved.name) }
    var description by remember { mutableStateOf(saved.description) }
    var body by remember { mutableStateOf(saved.body) }
    var sample by remember { mutableStateOf("") }
    var distilling by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSample by remember { mutableStateOf(saved.name.isBlank()) }
    var deleting by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalTones.current.pageBottom) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(SheetPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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
            Field("名称", name, { name = it })
            FilledField(description, { description = it }, label = { Text("适用场景") }, minLines = 1, maxLines = 3)
            FilledField(body, { body = it }, label = { Text("写法") }, minLines = 6, maxLines = 16, textStyle = MaterialTheme.typography.bodySmall)
            SheetActions(
                onDismiss = onDismiss,
                saveEnabled = name.isNotBlank() && body.isNotBlank(),
                onDelete = onDelete?.let { { deleting = true } },
                onSave = { onSave(WritingSkills.Skill(name.trim(), description.trim(), body.trim())) },
            )
        }
    }
    if (deleting && onDelete != null) Confirm("删除写作 Skill「${saved.name}」？", onConfirm = onDelete, onDismiss = { deleting = false })
}
