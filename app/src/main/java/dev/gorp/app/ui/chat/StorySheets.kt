package dev.gorp.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import dev.gorp.app.ui.settings.Confirm
import dev.gorp.app.ui.theme.Feedback
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.Audit
import dev.gorp.app.chat.ChatEngine
import dev.gorp.app.chat.Debugger
import dev.gorp.app.chat.Failures
import dev.gorp.app.chat.PlanLog
import dev.gorp.app.chat.Review
import dev.gorp.app.chat.TextDiff
import dev.gorp.app.data.story.StoryScripts
import dev.gorp.app.ui.theme.ContentPage
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 调试：描述问题 → agent 读现场诊断 → 有正则修改时可以一键写进改造结果。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugSheet(chatId: String, messageId: Long, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val scope = rememberCoroutineScope()
    val tones = LocalTones.current
    var problem by remember { mutableStateOf("") }
    val calls = remember { mutableStateListOf<String>() }
    var job by remember { mutableStateOf<Job?>(null) }
    var report by remember { mutableStateOf<Debugger.Report?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var applied by remember { mutableStateOf(false) }
    ContentPage(title = "诊断", onClose = { job?.cancel(); onDismiss() }) {
      // 按钮钉在底部（原来在输入框下面，下方四分之三是空白）；上面的内容自己滚。
      Column(Modifier.fillMaxSize().imePadding()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                problem, { problem = it },
                label = { Text("哪里不对") },
                // 点了会调模型，在字段下面写明，免得以为只是本地查看。
                supportingText = { Text("诊断会调用一次模型") },
                minLines = 2, maxLines = 5, enabled = job == null,
                modifier = Modifier.fillMaxWidth(),
            )
            if (job != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                calls.takeLast(4).forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = tones.faint) }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            report?.let { found ->
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(CAUSES[found.cause] ?: found.cause, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(found.diagnosis, style = MaterialTheme.typography.bodyMedium)
                        if (found.fix.isNotBlank()) Text(found.fix, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        found.regex?.let { decisions ->
                            Text(
                                decisions.joinToString("\n") { item -> item.toString().take(200) },
                                style = MaterialTheme.typography.labelSmall,
                                color = tones.faint,
                                modifier = Modifier.fillMaxWidth().clip(Radius.md).background(tones.tint).padding(10.dp),
                            )
                        }
                    }
                }
            }
        }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                report?.regex?.let {
                    TextButton(onClick = { scope.launch { app.debugger.apply(chatId, report!!); applied = true } }, enabled = !applied) {
                        Text(if (applied) "已应用" else "应用正则修改")
                    }
                }
                if (job != null) {
                    TextButton(onClick = { job?.cancel() }) { Text("停止") }
                } else {
                    Button(onClick = {
                        error = null; report = null; applied = false; calls.clear()
                        job = scope.launch {
                            try {
                                report = app.debugger.run(chatId, messageId, problem) { calls += it }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = Failures.of("诊断失败", e)
                            } finally {
                                job = null
                            }
                        }
                    }, colors = dev.gorp.app.ui.theme.accentButton()) { Text(if (report == null) "开始诊断" else "重新诊断") }
                }
            }
      }
    }
}

/**
 * 验收回看：一轮结束后引擎已经自动验过并按报告重做，这里直接显示那份报告，不再弹给玩家打断。
 * 想复核点「重新验收」；面板里的重做按钮是手动补一次，不是主流程。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuditSheet(chatId: String, messageId: Long, last: Boolean, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val scope = rememberCoroutineScope()
    val tones = LocalTones.current
    var report by remember { mutableStateOf<Audit.Report?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(true) }
    var fixing by remember { mutableStateOf<Int?>(null) }
    var submitted by remember { mutableStateOf(emptySet<Int>()) }
    var attempt by remember { mutableStateOf(0) }
    // 一轮结束后已经自动验过：先看那份报告，不重复烧一次请求；「重新验收」才再跑。
    LaunchedEffect(attempt) {
        running = true
        error = null
        try {
            report = (if (attempt == 0) app.chats.cachedAudit(messageId) else null)
                ?: app.chats.audit(chatId, messageId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = Failures.of("验收失败", e)
        } finally {
            running = false
        }
    }
    val fix: (Int, Audit.Fix) -> Unit = { index, kind ->
        scope.launch {
            fixing = index
            error = null
            try {
                when (kind) {
                    Audit.Fix.Tables -> app.chats.refillTables(chatId, messageId)
                    Audit.Fix.Variables -> app.chats.recomputeAfterEdit(chatId, messageId)
                    Audit.Fix.Image -> {
                        val records = app.chats.imagesAt(chatId, messageId)
                        if (records.isEmpty()) {
                            error = "这一楼还没有画好的插图"
                            return@launch
                        }
                        records.forEach { app.chats.redraw(chatId, it, null) }
                    }
                }
                // 重填 / 重算在后台任务里跑完才返回，但失败只写进对话底部；重画更是异步的。
                // 所以这里只记「已提交」，不自动再验一遍——立刻验看到的多半还是旧结果，还白烧一次请求。
                submitted = submitted + index
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = Failures.of("重做失败", e)
            } finally {
                fixing = null
            }
        }
    }
    ContentPage(title = "验收", onClose = onDismiss) {
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (running) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("读一遍正文、变量、记录表和插图", style = MaterialTheme.typography.labelSmall, color = tones.faint)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                report?.let { found ->
                    val low = found.score < Audit.HEALTHY
                    Text(
                        "验收 ${found.score} 分 · " + if (found.issues.isEmpty()) "没发现不一致" else "${found.issues.size} 处",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            found.issues.forEach { Text("· $it", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                    if (found.actions.isNotEmpty()) {
                        Text("建议重做", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                        found.actions.forEachIndexed { index, action ->
                            val kind = action.fix
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    action.target.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                    action.why.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = tones.faint) }
                                }
                                kind?.let {
                                    TextButton(
                                        onClick = { fix(index, it) },
                                        enabled = fixing == null && index !in submitted && (it == Audit.Fix.Image || last),
                                    ) { Text(if (fixing == index) "重做中…" else if (index in submitted) "已提交" else Audit.label(it, last)) }
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { report = null; submitted = emptySet(); attempt++ }, enabled = !running && fixing == null) {
                    Text(if (report == null) "重试" else "重新验收")
                }
            }
        }
    }
}

/** 评审：分数、改不掉的问题、改前改后对照；可以一键恢复原文，最后一楼还能按问题重写。 */
@Composable
private fun ReviewDiff(reviewed: ChatEngine.Reviewed, onRestore: () -> Unit, onRewrite: (String) -> Unit) {
    val tones = LocalTones.current
    val added = tones.good
    val removed = MaterialTheme.colorScheme.error
    val entry = reviewed.entry
    val hunks = remember(reviewed) { TextDiff.hunks(TextDiff.lines(entry.original, reviewed.current)) }
    var open by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf(false) }
    val low = (entry.score ?: Review.PASS) < Review.PASS
    // 这一行是改前改后对照的展开开关，带上箭头才看得出能点。
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
        Text(
            "评审 ${entry.score?.let { "$it 分" } ?: "—"} · 改 ${entry.applied} 处",
            style = MaterialTheme.typography.labelLarge,
            color = if (low) removed else MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = if (open) "收起对照" else "展开对照", tint = tones.faint)
    }
    entry.issues.forEach { Text("· $it", style = MaterialTheme.typography.bodySmall, color = if (low) removed else tones.faint) }
    // 「按问题重写」是主操作；「恢复原文」会覆盖当前正文，做成次要样式、点了先确认。
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { restoring = true }) { Text("恢复原文", color = tones.faint) }
        if (reviewed.last && entry.issues.isNotEmpty()) {
            FilledTonalButton(onClick = { onRewrite(entry.issues.joinToString("；")) }) { Text("按问题重写") }
        }
    }
    if (restoring) Confirm(
        "恢复评审前的原文？",
        action = "恢复",
        onConfirm = { restoring = false; onRestore() },
        onDismiss = { restoring = false },
        note = "当前正文会被原文覆盖",
    )
    if (open) SelectionContainer {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 320.dp).clip(Radius.md).background(tones.tint).verticalScroll(rememberScrollState()).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            hunks.forEach { line ->
                when (line?.kind) {
                    null -> Text("…", style = MaterialTheme.typography.bodySmall, color = tones.faint)
                    TextDiff.Kind.SAME -> Text(line.text, style = MaterialTheme.typography.bodySmall, color = tones.faint)
                    TextDiff.Kind.ADDED -> Text("+ " + line.text, style = MaterialTheme.typography.bodySmall, color = added)
                    TextDiff.Kind.REMOVED -> Text("- " + line.text, style = MaterialTheme.typography.bodySmall, color = removed)
                }
            }
        }
    }
}

/**
 * 评审对照：独立菜单项，不再藏在调试「日志」里。看改前改后、按问题重写、一键恢复原文。
 * 恢复走 [ChatEngine.restoreReview]（写回 original 并清掉该楼评审记录），只改文字，不重算状态。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewSheet(chatId: String, messageId: Long, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val scope = rememberCoroutineScope()
    val tones = LocalTones.current
    var reviewed by remember { mutableStateOf<ChatEngine.Reviewed?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(chatId, messageId) {
        reviewed = app.chats.reviewed(chatId, messageId)
        loaded = true
    }
    ContentPage(title = "评审对照", onClose = onDismiss) {
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val current = reviewed
            if (current == null) {
                if (!loaded) CircularProgressIndicator() else Text("这一楼没有评审记录", color = tones.faint)
            } else {
                ReviewDiff(
                    current,
                    onRestore = {
                        if (!busy) {
                            busy = true
                            scope.launch {
                                try {
                                    val ok = app.chats.restoreReview(chatId, messageId)
                                    Feedback.show(if (ok) "已恢复" else "这一楼没有评审记录")
                                    onDismiss()
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    },
                    onRewrite = { feedback -> app.chats.regenerate(chatId, feedback); onDismiss() },
                )
            }
        }
    }
}

/** 构思原文：这一楼构思回了什么、`<recall>` 写了什么、程序认出了哪些。召回栏没出现时在这里看是哪种情况。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanSheet(chatId: String, messageId: Long, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val tones = LocalTones.current
    var entry by remember { mutableStateOf<PlanLog.Entry?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(chatId, messageId) {
        entry = app.chats.planLog(chatId, messageId)
        loaded = true
    }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    ContentPage(
        title = "构思原文",
        onClose = onDismiss,
        actions = {
            entry?.let { current ->
                IconButton(onClick = {
                    clipboard.setText(AnnotatedString(current.raw))
                    Feedback.show("已复制")
                }) { Icon(Icons.Outlined.ContentCopy, contentDescription = "复制原文") }
            }
        },
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val current = entry
            if (current == null) {
                if (!loaded) CircularProgressIndicator() else Text("这一楼没有构思记录：构思关着，或是更新前的楼", color = tones.faint)
            } else {
                // 原样的 <recall>/<plan> 标签读起来像源码：按块拆开，块名做小标题；召回段放最前，一项一行。
                val sections = remember(current) { PlanSections.of(current) }
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        sections.forEachIndexed { index, section ->
                            key(index, section.title) {
                            section.title?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp)) }
                            if (section.text.isNotEmpty()) Text(section.text, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

private val CAUSES = mapOf("card" to "卡的问题", "app" to "App 的问题", "model" to "模型服务的问题", "usage" to "使用方式")

/** 剧本进度：按块列出剧本，当前读到的那块高亮；点开一块看全文，可以「从这里继续」。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptSheet(chatId: String, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val scope = rememberCoroutineScope()
    val tones = LocalTones.current
    var state by remember { mutableStateOf<ChatEngine.ScriptState?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(chatId) { state = app.chats.scriptState(chatId); loaded = true }
    ContentPage(title = "剧本", onClose = onDismiss) {
        val current = state
        if (current == null) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!loaded) CircularProgressIndicator() else Text("没有绑定剧本", color = tones.faint)
            }
            return@ContentPage
        }
        val starts = remember(current.text, current.step) { StoryScripts.chunks(current.text, current.step) }
        val here = starts.indexOfLast { it <= current.offset }.coerceAtLeast(0)
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (here - 1).coerceAtLeast(0))
        Text(
            "${current.name} · ${current.offset * 100 / current.text.length.coerceAtLeast(1)}% · ${here + 1}/${starts.size}",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(start = 20.dp, bottom = 8.dp),
        )
        LazyColumn(Modifier.heightIn(max = 560.dp), state = list) {
            itemsIndexed(starts, key = { _, start -> start }) { index, start ->
                val end = starts.getOrNull(index + 1) ?: current.text.length
                val text = current.text.substring(start, end).trim()
                val expanded = open == index
                Column(
                    Modifier.fillMaxWidth()
                        .clickable { open = if (expanded) null else index }
                        .background(if (index == here) tones.tint else androidx.compose.ui.graphics.Color.Transparent)
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${index + 1}", style = MaterialTheme.typography.labelMedium, color = tones.faint, modifier = Modifier.width(36.dp))
                        Text(
                            text,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = if (expanded) Int.MAX_VALUE else 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (expanded) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    app.chats.seekScript(chatId, start)
                                    state = app.chats.scriptState(chatId)
                                    open = null
                                }
                            },
                            modifier = Modifier.align(Alignment.End),
                        ) { Text("从这里继续") }
                    }
                }
            }
        }
        Spacer(Modifier.padding(bottom = 16.dp))
    }
}
