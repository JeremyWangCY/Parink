package dev.gorp.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import dev.gorp.app.chat.ChatEngine
import dev.gorp.app.chat.Debugger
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
        Column(
            Modifier.imePadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                problem, { problem = it },
                label = { Text("哪里不对") },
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
            Row(verticalAlignment = Alignment.CenterVertically) {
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
                                error = e.message ?: e.javaClass.simpleName
                            } finally {
                                job = null
                            }
                        }
                    }) { Text(if (report == null) "开始调试" else "重新调试") }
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
    val low = (entry.score ?: Review.PASS) < Review.PASS
    Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
        Text(
            "评审 ${entry.score?.let { "$it 分" } ?: "—"} · 改 ${entry.applied} 处",
            style = MaterialTheme.typography.labelLarge,
            color = if (low) removed else MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRestore) { Text("恢复原文") }
        if (reviewed.last && entry.issues.isNotEmpty()) {
            TextButton(onClick = { onRewrite(entry.issues.joinToString("；")) }) { Text("按问题重写") }
        }
    }
    entry.issues.forEach { Text("· $it", style = MaterialTheme.typography.bodySmall, color = if (low) removed else tones.faint) }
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
                Text("评审对照", style = MaterialTheme.typography.titleMedium)
                ReviewDiff(
                    current,
                    onRestore = {
                        if (!busy) {
                            busy = true
                            scope.launch {
                                try {
                                    val ok = app.chats.restoreReview(chatId, messageId)
                                    android.widget.Toast.makeText(app, if (ok) "已恢复" else "无记录", android.widget.Toast.LENGTH_SHORT).show()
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
    ContentPage(title = "构思原文", onClose = onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val current = entry
            if (current == null) {
                if (!loaded) CircularProgressIndicator() else Text("这一楼没有构思记录：构思关着，或是更新前的楼", color = tones.faint)
            } else {
                Text(current.recallLine(), style = MaterialTheme.typography.bodySmall, color = tones.faint)
                SelectionContainer { Text(current.raw, style = MaterialTheme.typography.bodySmall) }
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
            itemsIndexed(starts) { index, start ->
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
