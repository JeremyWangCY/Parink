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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.story.StoryScripts
import dev.gorp.app.data.story.StagePresets
import dev.gorp.app.ui.theme.Hairline
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.tracked
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 写作素材：写作 Skill 和剧本两组。Skill 在卡设置的各个阶段里单独勾选，一条可以只给正文、不给构思。 */
@Composable
fun WritingPanel(app: GoRPApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tones = LocalTones.current
    val skills by app.skills.all.collectAsStateWithLifecycle()
    val scripts by app.scripts.names.collectAsStateWithLifecycle()
    // 正在编辑的：（阶段, Skill）。每个阶段的 Skill 在自己的目录里，同名互不相干。
    var editing by remember { mutableStateOf<Pair<String, StagePresets.Entry>?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var stage by rememberSaveable { mutableStateOf(StagePresets.STAGES.first()) }
    val stages = remember { StagePresets.STAGES.map { it to StagePresets.label(it) } + (SCRIPTS_KEY to "剧本") }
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
        // 五个阶段各有一组条目，全铺开是十五六行，一屏放不下，最后一个阶段永远要滚才看得见。
        // 改成上面一排阶段标签、下面只显示当前阶段：层变成了「先选层，再看层里的东西」。
        item(key = "tabs") { StageTabs(stages, stage) { stage = it } }
        if (stage == SCRIPTS_KEY) {
            item(key = "scripts") {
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
        } else {
            val list = skills[stage].orEmpty()
            item(key = "stage:$stage") {
                Group {
                    list.forEachIndexed { index, skill ->
                        GroupRow(
                            skill.name,
                            first = index == 0,
                            subtitle = skill.description,
                            badge = if (skill.builtin) ({ Tag("内置") }) else null,
                            leading = { Monogram("", Icons.Outlined.EditNote) },
                            onClick = { editing = stage to skill },
                        )
                    }
                    AddRow("添加${StagePresets.label(stage)} 条目", first = list.isEmpty()) { editing = stage to StagePresets.Entry("") }
                }
            }
        }
    }
    editing?.let { (stage, skill) ->
        SkillEditor(
            app, stage, skill,
            onDismiss = { editing = null },
            onSave = { app.skills.save(stage, it, skill.name.takeIf { name -> name.isNotBlank() && name != it.name }); editing = null },
            onDelete = if (skill.name.isNotBlank() && !skill.builtin) ({ app.skills.delete(stage, skill.name); editing = null }) else null,
        )
    }
    deleting?.let { name ->
        Confirm("删除剧本「$name」？绑定它的卡会变回自由游玩。", onConfirm = { app.scripts.delete(name) }, onDismiss = { deleting = null })
    }
}

/** 剧本这组的键，不是写作阶段，所以单独一支。 */
private const val SCRIPTS_KEY = "__scripts__"

/**
 * 阶段标签：一排疏排小字，选中的压一条墨蓝短线。
 *
 * 不用 M3 的 Tab：它自带指示器动画和 48dp 容器，在这套纸墨版面里太重。
 * 这里就是「目录上的一行章节」，选中的那条线是唯一的位置提示。
 */
@Composable
private fun StageTabs(items: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    val tones = LocalTones.current
    Column {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        ) {
            items.forEach { (key, label) ->
                val on = key == selected
                Column(
                    Modifier.clickable { onSelect(key) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge.tracked(0.08f),
                        color = if (on) MaterialTheme.colorScheme.primary else tones.faint,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                    Box(
                        Modifier.fillMaxWidth().height(2.dp)
                            .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent),
                    )
                }
            }
        }
        Hairline()
    }
}
