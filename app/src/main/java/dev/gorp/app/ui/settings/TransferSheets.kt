package dev.gorp.app.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.Backup
import dev.gorp.app.data.transfer.Category
import dev.gorp.app.data.transfer.ConflictPolicy
import dev.gorp.app.data.transfer.Estimate
import dev.gorp.app.data.transfer.LegacyBackupException
import dev.gorp.app.data.transfer.Opened
import dev.gorp.app.data.transfer.Plan
import dev.gorp.app.data.transfer.SelectiveExport
import dev.gorp.app.data.transfer.SelectiveImport
import dev.gorp.app.data.transfer.TransferEnv
import dev.gorp.app.data.transfer.WrongPasswordException
import dev.gorp.app.ui.theme.Feedback
import dev.gorp.app.ui.theme.GoRPIcons
import dev.gorp.app.ui.theme.LocalTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** 估算大小的显示：KB / MB。 */
internal fun sizeText(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "%.1f MB".format(Locale.US, bytes / 1024.0 / 1024.0)
}

/**
 * 分享导出文件的意图。只带 EXTRA_STREAM 时，系统分享面板拿不到可读名字，预览退化成文档 Uri 的末段（一个数字，比如「16」），
 * 用户看不出分享的是哪个文件。这里补上 ClipData（面板优先从它取名字和预览）和 EXTRA_TITLE，都写成文件名。
 */
internal fun shareIntent(context: android.content.Context, uri: Uri): Intent {
    val name = runCatching { displayName(context, uri) }.getOrNull()?.takeIf { it.isNotBlank() } ?: "GoRP 导出文件.zip"
    return Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, name)
        putExtra(Intent.EXTRA_SUBJECT, name)
        // setClipData 没有返回值，不能接在链式调用里。
        setClipData(android.content.ClipData.newUri(context.contentResolver, name, uri))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** 密码至少这么长才许导出 Key：太短的密码等于没加密。 */
internal const val MIN_PASSWORD = 6

/**
 * 选择性导出：按类别勾选，每类显示条目数和估算大小；图片文件默认不选；「包含 API Key」默认不勾，勾了要设密码。
 * 密码和 Key 只在内存里：不进 rememberSaveable（会被存进状态包）、不写日志、不进预览。
 */
@Composable
internal fun ExportSheet(app: GoRPApp, onDismiss: () -> Unit) {
    val env = remember { TransferEnv(app) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val tones = LocalTones.current
    var selected by remember { mutableStateOf(Category.entries.filter { it.defaultOn }.toSet()) }
    var estimates by remember { mutableStateOf<Map<Category, Estimate>>(emptyMap()) }
    var withKeys by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var phase by remember { mutableStateOf<String?>(null) }
    var finished by remember { mutableStateOf<Uri?>(null) }
    val cancel = remember { AtomicBoolean(false) }

    LaunchedEffect(Unit) {
        estimates = withContext(Dispatchers.IO) { runCatching { SelectiveExport.estimate(env.layout, env.db, env.api) }.getOrDefault(emptyMap()) }
    }
    val keysOn = withKeys && Category.API in selected
    val passwordOk = !keysOn || (password.length >= MIN_PASSWORD && password == again)
    val running = phase != null

    fun start(uri: Uri) {
        cancel.set(false)
        phase = "准备"
        finished = null
        scope.launch {
            val chars = if (keysOn) password.toCharArray() else null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    try {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            SelectiveExport.write(
                                env.layout, env.db, env.api, selected, out, env.appVersion, env.dbVersion, chars,
                                cancelled = { cancel.get() }, progress = { phase = it },
                            )
                        } ?: error("写不进去")
                    } finally {
                        chars?.fill('\u0000')
                    }
                }
            }
            phase = null
            password = ""
            again = ""
            result.onSuccess { finished = uri; Feedback.show("已导出") }.onFailure { error ->
                if (error is CancellationException) {
                    // 取消时已经写出去的半截文件删掉，免得留一个打不开的包。
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                    Feedback.show("已取消导出")
                } else {
                    Feedback.failure("导出失败", error)
                }
            }
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> if (uri != null) start(uri) }

    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text("选择性导出", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selected = Category.entries.toSet() }, enabled = !running) { Text("全选") }
                TextButton(onClick = { selected = emptySet(); withKeys = false }, enabled = !running) { Text("全不选") }
            }
            Group {
                Category.entries.forEachIndexed { index, category ->
                    val estimate = estimates[category]
                    GroupRow(
                        category.label,
                        first = index == 0,
                        subtitle = listOfNotNull(estimate?.let { "${it.count} 项 · ${sizeText(it.bytes)}" }, category.hint).joinToString("  "),
                        onClick = if (running) null else ({ selected = if (category in selected) selected - category else selected + category }),
                        trailing = {
                            TrailingSwitch(category in selected, enabled = !running) { on ->
                                selected = if (on) selected + category else selected - category
                                if (!on && category == Category.API) withKeys = false
                            }
                        },
                    )
                }
            }
            val total = selected.sumOf { estimates[it]?.bytes ?: 0L }
            Faint("已选约 ${sizeText(total)}（估算，压缩后会更小）", Modifier.padding(horizontal = 16.dp))
            Group {
                SwitchRow("包含 API Key", keysOn, first = true, enabled = Category.API in selected && !running) { withKeys = it }
                if (keysOn) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledField(
                            password, { password = it }, label = { Text("导出密码（至少 $MIN_PASSWORD 位）") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            enabled = !running,
                        )
                        FilledField(
                            again, { again = it }, label = { Text("再输一次") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            enabled = !running,
                        )
                        Faint(
                            if (password.isNotEmpty() && again.isNotEmpty() && password != again) "两次密码不一致"
                            else "Key 用这个密码加密后才写进文件，不会明文保存；密码丢了就解不开。",
                        )
                    }
                }
            }
            if (!keysOn) Faint("不勾的话 Key 不会导出，换设备后要重新填。", Modifier.padding(horizontal = 16.dp))
            phase?.let { current ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("正在导出：$current", style = MaterialTheme.typography.bodySmall, color = tones.faint)
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    TextButton(onClick = { cancel.set(true) }) { Text("取消") }
                }
            }
            finished?.let { uri ->
                Group {
                    GroupRow(
                        "分享导出文件",
                        first = true,
                        leading = { Monogram("", GoRPIcons.Export) },
                        onClick = {
                            runCatching { context.startActivity(Intent.createChooser(shareIntent(context, uri), "分享导出文件")) }
                        },
                    )
                }
            }
            SheetActions(
                onDismiss = onDismiss,
                saveEnabled = !running && selected.isNotEmpty() && passwordOk,
                saveLabel = if (finished != null) "再导出一份" else "导出",
                // 导出成功后这个按钮关的是「已经办完的面板」，写「完成」；还没导出时才是「取消」。
                dismissLabel = if (finished != null) "完成" else "取消",
                onSave = { launcher.launch("GoRP-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".zip") },
            )
        }
    }
}

/**
 * 选择性导入：选文件 → 看里面有哪些类别（只能勾存在的）→ 选冲突策略 → 预览新增 / 覆盖 / 跳过 → 二次确认 → 执行（失败回滚）。
 * 老的整库备份文件也认：转去走整库恢复。导入会改设置和数据，成功后重启 App 让所有缓存重新读盘。
 */
@Composable
internal fun ImportSheet(app: GoRPApp, onDismiss: () -> Unit) {
    val env = remember { TransferEnv(app) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val tones = LocalTones.current
    var opened by remember { mutableStateOf<Opened?>(null) }
    var legacy by remember { mutableStateOf<Uri?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(emptySet<Category>()) }
    var policy by remember { mutableStateOf(ConflictPolicy.SKIP) }
    var withKeys by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<Plan?>(null) }
    var confirming by remember { mutableStateOf(false) }
    var restoringLegacy by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var phase by remember { mutableStateOf<String?>(null) }
    val cancel = remember { AtomicBoolean(false) }

    fun load(uri: Uri) {
        busy = true
        problem = null
        legacy = null
        opened?.discard()
        opened = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { SelectiveImport.open(it, env.layout.cache) } ?: error("读不出来") }
            }
            busy = false
            result.onSuccess { file ->
                opened = file
                selected = file.categories.filter { it.defaultOn }.toSet()
                withKeys = false
            }.onFailure { e ->
                if (e is LegacyBackupException) legacy = uri else problem = e.message ?: "文件读不出来"
            }
        }
    }

    // 取消选择器也清掉上一次的错误提示：没选新文件，页面上还留着旧的红字，会让人以为刚才又出错了。
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) load(uri) else problem = null }

    val file = opened
    LaunchedEffect(file, selected, policy) {
        plan = if (file == null) null else withContext(Dispatchers.IO) {
            runCatching { SelectiveImport.plan(file, selected, policy, env.layout, env.db, env.api) }.getOrNull()
        }
    }

    BottomSheet(onDismiss = { opened?.discard(); onDismiss() }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text("选择性导入", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            Group {
                GroupRow(
                    if (file == null) "选择导出文件" else "换一个文件",
                    first = true,
                    leading = { Monogram("", GoRPIcons.Import) },
                    onClick = { if (!busy) picker.launch(arrayOf("application/zip", "application/octet-stream")) },
                )
            }
            if (busy && phase == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            if (legacy != null) {
                Faint("这是整库备份文件，只能整体恢复（会替换现有的全部数据）。", Modifier.padding(horizontal = 16.dp))
                Group { GroupRow("按整库备份恢复…", first = true, leading = { Monogram("", GoRPIcons.Restore) }, onClick = { restoringLegacy = true }) }
            }
            if (file != null) {
                val manifest = file.manifest
                Faint(
                    "导出于 " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(manifest.createdAt)) +
                        (if (manifest.appVersion.isNotBlank()) " · GoRP ${manifest.appVersion}" else ""),
                    Modifier.padding(horizontal = 16.dp),
                )
                Group {
                    file.categories.forEachIndexed { index, category ->
                        val entry = manifest.categories.getValue(category.id)
                        GroupRow(
                            category.label,
                            first = index == 0,
                            subtitle = "${entry.count} 项 · ${sizeText(entry.bytes)}",
                            onClick = { selected = if (category in selected) selected - category else selected + category },
                            trailing = { TrailingSwitch(category in selected) { on -> selected = if (on) selected + category else selected - category } },
                        )
                    }
                }
                Group {
                    ValueRow("同名内容", policy, ConflictPolicy.entries.map { it to it.label }, first = true) { policy = it }
                }
                // 这段说明只和角色卡、对话、世界书等「按 id / 名字认」的类别有关：只导入设置或 API 配置时不显示，免得读着像在说别的东西。
                if (selected.any { it == Category.CARDS || it == Category.CHATS || it == Category.TEXTS }) Faint(
                    "角色卡和对话按 id 认：同 id 的只有「覆盖同名」才会动，「保留两份」对它们等同跳过；世界书、Skill、剧本等按名字存放的可以另存一份。",
                    Modifier.padding(horizontal = 16.dp),
                )
                if (manifest.keys.present) {
                    Group {
                        SwitchRow("导入 API Key", withKeys, first = true, enabled = Category.API in selected) { withKeys = it }
                        if (withKeys && Category.API in selected) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                FilledField(
                                    password, { password = it }, label = { Text("导出时设的密码") }, singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                )
                            }
                        }
                    }
                }
                plan?.let { shown ->
                    Group {
                        shown.lines.forEachIndexed { index, line ->
                            GroupRow(
                                line.category.label,
                                first = index == 0,
                                subtitle = "新增 ${line.add} · 覆盖 ${line.overwrite} · 跳过 ${line.skip}" + (if (line.note.isNotBlank()) "  ${line.note}" else ""),
                            )
                        }
                    }
                    // 上面每类的「1 项」是条目数，这里按文件 / 数据行数：一个类别常由好几个文件组成，两个数不一样，写明单位免得对不上。
                    Faint("合计：新增 ${shown.add}，覆盖 ${shown.overwrite}，跳过 ${shown.skip}（按文件和数据行计，不是上面的「项」）", Modifier.padding(horizontal = 16.dp))
                }
                phase?.let { current ->
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text("正在导入：$current", style = MaterialTheme.typography.bodySmall, color = tones.faint)
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                        TextButton(onClick = { cancel.set(true) }) { Text("取消") }
                    }
                }
                SheetActions(
                    onDismiss = { opened?.discard(); onDismiss() },
                    saveEnabled = !busy && selected.isNotEmpty() && (!withKeys || password.isNotEmpty()),
                    saveLabel = "导入…",
                    onSave = { confirming = true },
                )
            }
        }
    }

    if (confirming && file != null) {
        Confirm(
            "导入所选内容？",
            action = "导入并重启",
            note = (plan?.let { "新增 ${it.add}，覆盖 ${it.overwrite}，跳过 ${it.skip}。" }.orEmpty()) + "失败会退回原样；成功后 App 会重启。",
            destructive = policy == ConflictPolicy.OVERWRITE,
            onConfirm = {
                confirming = false
                busy = true
                cancel.set(false)
                phase = "准备"
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        runCatching {
                            // 密码不对只丢掉 Key，其余类别照常导入。
                            var keysNote: String? = null
                            val keys = if (withKeys && Category.API in selected) {
                                try {
                                    SelectiveImport.keys(file, password.toCharArray())
                                } catch (e: WrongPasswordException) {
                                    keysNote = "密码不对，API Key 没有导入，其余内容已导入"
                                    emptyMap()
                                }
                            } else emptyMap()
                            SelectiveImport.apply(file, selected, policy, env.layout, env.db, env.api, keys, cancelled = { cancel.get() }, step = { phase = it })
                            keysNote
                        }
                    }
                    busy = false
                    phase = null
                    password = ""
                    outcome.onSuccess { note ->
                        opened = null
                        if (note != null) Feedback.show(note)
                        Backup.restart(app)
                    }.onFailure { e ->
                        if (e is CancellationException) Feedback.show("已取消导入，原来的数据没动") else Feedback.failure("导入失败", e)
                    }
                }
            },
            onDismiss = { confirming = false },
        )
    }
    if (restoringLegacy) {
        val uri = legacy
        Confirm(
            "用备份替换现有的全部数据？",
            action = "恢复并重启",
            onConfirm = {
                restoringLegacy = false
                busy = true
                scope.launch {
                    val failure = withContext(Dispatchers.IO) {
                        runCatching { uri?.let { context.contentResolver.openInputStream(it)?.use { input -> Backup.restore(app, input) } } ?: error("读不出来") }.exceptionOrNull()
                    }
                    busy = false
                    failure?.let { Feedback.failure("恢复失败", it) }
                }
            },
            onDismiss = { restoringLegacy = false },
        )
    }
}
