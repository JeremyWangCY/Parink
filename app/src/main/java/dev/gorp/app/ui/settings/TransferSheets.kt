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
import androidx.compose.material3.TriStateCheckbox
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
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.Backup
import dev.gorp.app.data.transfer.Catalog
import dev.gorp.app.data.transfer.Category
import dev.gorp.app.data.transfer.ConflictPolicy
import dev.gorp.app.data.transfer.ImportReport
import dev.gorp.app.data.transfer.Item
import dev.gorp.app.data.transfer.LegacyBackupException
import dev.gorp.app.data.transfer.Opened
import dev.gorp.app.data.transfer.Plan
import dev.gorp.app.data.transfer.Selection
import dev.gorp.app.data.transfer.SelectiveExport
import dev.gorp.app.data.transfer.SelectiveImport
import dev.gorp.app.data.transfer.Transfer
import dev.gorp.app.data.transfer.TransferEnv
import dev.gorp.app.data.transfer.Tri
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

/** 一类展开后最多画这么多行，再多用搜索缩小范围。 */
private const val MAX_ROWS = 300

/** 勾选树里的一行：导出页来自 [Item]，导入页来自清单里的条目。 */
internal class PickRow(val id: String, val label: String, val group: String, val bytes: Long)

/** 一个类别的复选状态：全选 / 半选 / 没选。 */
internal fun triState(selected: Int, total: Int): Tri = when {
    selected <= 0 -> Tri.NONE
    selected >= total -> Tri.ALL
    else -> Tri.SOME
}

/** 在 [rows] 里按名称和分组搜索（多个词都要命中，不分大小写）。 */
internal fun searchRows(rows: List<PickRow>, query: String): List<PickRow> {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return rows
    return rows.filter { row -> words.all { (row.label + " " + row.group).contains(it, ignoreCase = true) } }
}

/**
 * 两层勾选：类别行带三态复选框（全选 / 半选 / 没选）和「已选 x/y」，点行展开下面的条目；
 * 条目多了（超过 [SEARCH_THRESHOLD]）顶上给搜索框；有分组的条目（按角色卡、按服务商）在组名下排。
 * 类别复选框 = 全选 / 清空其下所有条目。
 */
@Composable
internal fun SelectionTree(
    categories: List<Category>,
    rows: (Category) -> List<PickRow>,
    selected: Map<Category, Set<String>>,
    onChange: (Category, Set<String>) -> Unit,
    enabled: Boolean = true,
) {
    var open by remember { mutableStateOf(setOf<Category>()) }
    var queries by remember { mutableStateOf(mapOf<Category, String>()) }
    categories.forEach { category ->
        val all = rows(category)
        val chosen = selected[category].orEmpty()
        val count = all.count { it.id in chosen }
        val state = triState(count, all.size)
        val expanded = category in open
        Group {
            GroupRow(
                category.label,
                first = true,
                subtitle = "已选 $count/${all.size} · ${sizeText(all.filter { it.id in chosen }.sumOf { it.bytes })}" + (category.hint.takeIf { it.isNotBlank() }?.let { "  $it" }.orEmpty()),
                onClick = { open = if (expanded) open - category else open + category },
                trailing = {
                    TriStateCheckbox(
                        state = when (state) { Tri.ALL -> ToggleableState.On; Tri.SOME -> ToggleableState.Indeterminate; Tri.NONE -> ToggleableState.Off },
                        onClick = { if (enabled) onChange(category, if (state == Tri.ALL) emptySet() else all.map { it.id }.toSet()) },
                        enabled = enabled && all.isNotEmpty(),
                    )
                },
            )
            if (expanded) {
                val query = queries[category].orEmpty()
                if (all.size > SEARCH_THRESHOLD) {
                    SearchBox(query, { queries = queries + (category to it) }, "在 ${all.size} 项里搜索", Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp))
                }
                val shown = searchRows(all, query)
                if (shown.isEmpty()) Faint(if (all.isEmpty()) "这一类里没有内容" else "没有匹配的", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                var lastGroup: String? = null
                shown.take(MAX_ROWS).forEach { row ->
                    if (row.group.isNotBlank() && row.group != lastGroup) Faint(row.group, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
                    lastGroup = row.group
                    GroupRow(
                        row.label,
                        subtitle = sizeText(row.bytes),
                        onClick = { if (enabled) onChange(category, if (row.id in chosen) chosen - row.id else chosen + row.id) },
                        trailing = {
                            TriStateCheckbox(
                                state = if (row.id in chosen) ToggleableState.On else ToggleableState.Off,
                                onClick = { if (enabled) onChange(category, if (row.id in chosen) chosen - row.id else chosen + row.id) },
                                enabled = enabled,
                            )
                        },
                    )
                }
                if (shown.size > MAX_ROWS) Faint("只显示前 $MAX_ROWS 项，用搜索缩小范围", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                if (shown.isNotEmpty()) {
                    Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onChange(category, chosen + shown.map { it.id }) }, enabled = enabled) { Text(if (query.isBlank()) "全选这一类" else "全选搜索结果") }
                        TextButton(onClick = { onChange(category, chosen - shown.map { it.id }.toSet()) }, enabled = enabled) { Text("清空") }
                    }
                }
            }
        }
    }
}

/**
 * 选择性导出：每个类别能展开逐项勾选（卡按张、对话按局、世界书按条、API 按模型……）；
 * 图片文件默认不选；「包含 API Key」默认不勾，勾了要设密码，而且只带已勾选模型所属服务的 Key。
 * 密码和 Key 只在内存里：不进 rememberSaveable（会被存进状态包）、不写日志、不进预览。
 */
@Composable
internal fun ExportSheet(app: GoRPApp, onDismiss: () -> Unit) {
    val env = remember { TransferEnv(app) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val tones = LocalTones.current
    var catalog by remember { mutableStateOf<Map<Category, List<Item>>>(emptyMap()) }
    var selected by remember { mutableStateOf<Map<Category, Set<String>>>(emptyMap()) }
    var withKeys by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var phase by remember { mutableStateOf<String?>(null) }
    var finished by remember { mutableStateOf<Uri?>(null) }
    val cancel = remember { AtomicBoolean(false) }

    LaunchedEffect(Unit) {
        val built = withContext(Dispatchers.IO) { runCatching { Catalog.build(env.layout, env.db, env.api) }.getOrDefault(emptyMap()) }
        catalog = built
        // 默认：默认开的类别全选其下条目；图片文件一项不选。
        selected = Category.entries.associateWith { c -> if (c.defaultOn) built[c].orEmpty().map { it.id }.toSet() else emptySet() }
    }
    val apiSelected = catalog[Category.API].orEmpty().filter { it.id in selected[Category.API].orEmpty() }
    val services = apiSelected.mapNotNull { it.api?.substringBefore('|') }.toSet()
    val keysOn = withKeys && apiSelected.isNotEmpty()
    val passwordOk = !keysOn || (password.length >= MIN_PASSWORD && password == again)
    val running = phase != null
    val anySelected = selected.values.any { it.isNotEmpty() }
    val total = catalog.entries.sumOf { (c, items) -> items.filter { it.id in selected[c].orEmpty() }.sumOf { it.bytes } }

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
                                env.layout, env.db, env.api, Selection(selected), out, env.appVersion, env.dbVersion, chars,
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
                TextButton(onClick = { selected = catalog.mapValues { (_, items) -> items.map { it.id }.toSet() } }, enabled = !running) { Text("全选") }
                TextButton(onClick = { selected = emptyMap(); withKeys = false }, enabled = !running) { Text("全不选") }
            }
            SelectionTree(
                categories = Category.entries,
                rows = { c -> catalog[c].orEmpty().map { PickRow(it.id, it.label, it.group, it.bytes) } },
                selected = selected,
                onChange = { category, ids -> selected = selected + (category to ids) },
                enabled = !running,
            )
            Faint("已选约 ${sizeText(total)}（估算，压缩后会更小）；点类别展开可以逐项选。", Modifier.padding(horizontal = 16.dp))
            Group {
                SwitchRow("包含 API Key", keysOn, first = true, enabled = apiSelected.isNotEmpty() && !running) { withKeys = it }
                if (keysOn) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Faint("只带已勾选模型所属的 ${services.size} 个服务的 Key，没勾的服务的 Key 一个都不会读。")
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
                saveEnabled = !running && anySelected && passwordOk,
                saveLabel = if (finished != null) "再导出一份" else "导出",
                // 导出成功后这个按钮关的是「已经办完的面板」，写「完成」；还没导出时才是「取消」。
                dismissLabel = if (finished != null) "完成" else "取消",
                onSave = { launcher.launch("GoRP-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".zip") },
            )
        }
    }
}

/**
 * 选择性导入：选文件 → 按文件里的条目逐项勾选（只能勾存在的）→ 选冲突策略 → 预览新增 / 覆盖 / 跳过 → 二次确认 → 执行（失败回滚）。
 * 老的整库备份文件也认：转去走整库恢复；第一版导出（没有条目列表）按整类显示。
 * 导入会改设置和数据，成功后重启 App 让所有缓存重新读盘。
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
    var selected by remember { mutableStateOf<Map<Category, Set<String>>>(emptyMap()) }
    var policy by remember { mutableStateOf(ConflictPolicy.SKIP) }
    var withKeys by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<Plan?>(null) }
    var confirming by remember { mutableStateOf(false) }
    var restoringLegacy by remember { mutableStateOf(false) }
    // Key 密码在点「导入…」时就校验：错了当场在密码框下面提示，不进确认；校验过的 Key 只留在内存里直到导入完成。
    var keyError by remember { mutableStateOf<String?>(null) }
    var verified by remember { mutableStateOf<Map<String, String>?>(null) }
    var report by remember { mutableStateOf<ImportReport?>(null) }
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
                selected = file.categories.associateWith { c -> if (c.defaultOn) file.items(c).map { it.id }.toSet() else emptySet() }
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
            runCatching { SelectiveImport.plan(file, Selection(selected), policy, env.layout, env.db, env.api) }.getOrNull()
        }
    }
    val keyServices = file?.items(Category.API).orEmpty().filter { it.id in selected[Category.API].orEmpty() || Transfer.WHOLE in selected[Category.API].orEmpty() }
    val anySelected = selected.values.any { it.isNotEmpty() }

    BottomSheet(onDismiss = { if (report != null) Backup.restart(app) else { opened?.discard(); onDismiss() } }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            val done = report
            if (done != null) {
                // 结果页：每类实际新增 / 另存 / 覆盖 / 跳过多少，哪些模型没有 Key。导入改了设置和数据，要重启才生效。
                Text("导入完成", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                Group {
                    done.lines.forEachIndexed { index, line -> GroupRow(line.category.label, first = index == 0, subtitle = line.text + (if (line.note.isNotBlank()) "  ${line.note}" else "")) }
                }
                val missing = done.missingKeyModels
                if (missing.isNotEmpty()) {
                    Text(
                        "${missing.size} 个模型没有 Key，需要手动填写：" + missing.take(8).joinToString("、") + (if (missing.size > 8) " 等" else ""),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                } else if (done.api != null) {
                    Faint("API 配置里的服务都有 Key。", Modifier.padding(horizontal = 16.dp))
                }
                Faint("本机已有的服务的 Key 不会被覆盖成空。重启后导入的内容才生效。", Modifier.padding(horizontal = 16.dp))
                TextButton(onClick = { Backup.restart(app) }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("重启 App") }
                return@Column
            }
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
                SelectionTree(
                    categories = file.categories,
                    rows = { c -> file.items(c).map { PickRow(it.id, it.label, it.group, it.bytes) } },
                    selected = selected,
                    onChange = { category, ids -> selected = selected + (category to ids) },
                    enabled = !busy,
                )
                Group {
                    ValueRow("同名内容", policy, ConflictPolicy.entries.map { it to it.label }, first = true) { policy = it }
                }
                // 这段说明只和角色卡、对话、世界书等「按 id / 名字认」的类别有关：只导入设置或 API 配置时不显示，免得读着像在说别的东西。
                if (selected.any { (category, ids) -> ids.isNotEmpty() && (category == Category.CARDS || category == Category.CHATS || category == Category.TEXTS) }) Faint(
                    "角色卡和对话按 id 认：同 id 的只有「覆盖同名」才会动，「保留两份」对它们等同跳过；世界书、Skill、剧本等按名字存放的可以另存一份。",
                    Modifier.padding(horizontal = 16.dp),
                )
                if (manifest.keys.present) {
                    Group {
                        SwitchRow("导入 API Key", withKeys, first = true, enabled = keyServices.isNotEmpty()) { withKeys = it; keyError = null; verified = null }
                        if (withKeys && keyServices.isNotEmpty()) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                FilledField(
                                    password, { password = it; keyError = null; verified = null }, label = { Text("导出时设的密码") }, singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                )
                                keyError?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
                                    Faint("可以改正密码重试，或关掉上面的「导入 API Key」继续导入其他内容。")
                                }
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
                                subtitle = line.text + (if (line.note.isNotBlank()) "  ${line.note}" else ""),
                            )
                        }
                    }
                    // 上面每类的「1 项」是条目数，这里按文件 / 数据行数：一个类别常由好几个文件组成，两个数不一样，写明单位免得对不上。
                    Faint("合计：新增 ${shown.add}，另存 ${shown.saved}，覆盖 ${shown.overwrite}，跳过 ${shown.skip}（按文件和数据行计，不是上面的「项」）", Modifier.padding(horizontal = 16.dp))
                    if (Category.API in shown.lines.map { it.category } && !(withKeys && keyServices.isNotEmpty())) {
                        Faint("没有导入 Key：本机已有的服务保留原来的 Key；新增的服务导入后会标「未填 Key」，要手动填。", Modifier.padding(horizontal = 16.dp))
                    }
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
                    saveEnabled = !busy && anySelected && (!withKeys || keyServices.isEmpty() || password.isNotEmpty()),
                    saveLabel = "导入…",
                    onSave = {
                        if (withKeys && keyServices.isNotEmpty()) {
                            // 进确认之前先用密码解一遍：GCM 认证失败就是密码不对（或文件坏了），当场提示，不往下走。
                            busy = true
                            scope.launch {
                                val result = withContext(Dispatchers.IO) { runCatching { SelectiveImport.keys(file, password.toCharArray()) } }
                                busy = false
                                result.onSuccess { verified = it; keyError = null; confirming = true }
                                    .onFailure { e -> keyError = if (e is WrongPasswordException) "密码不对（或 Key 文件已损坏）" else (e.message ?: "Key 文件不可用") }
                            }
                        } else {
                            verified = emptyMap()
                            confirming = true
                        }
                    },
                )
            }
        }
    }

    if (confirming && file != null) {
        Confirm(
            "导入所选内容？",
            action = "导入并重启",
            note = (plan?.let { "新增 ${it.add}，另存 ${it.saved}，覆盖 ${it.overwrite}，跳过 ${it.skip}。" }.orEmpty()) + "失败会退回原样；成功后在结果页重启 App。",
            destructive = policy == ConflictPolicy.OVERWRITE,
            onConfirm = {
                confirming = false
                busy = true
                cancel.set(false)
                phase = "准备"
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        runCatching {
                            // Key 在点「导入…」时已经校验过；这里只用校验过的，没校验就不带 Key（空 Key 不会覆盖本机已有的）。
                            SelectiveImport.apply(file, Selection(selected), policy, env.layout, env.db, env.api, verified.orEmpty(), cancelled = { cancel.get() }, step = { phase = it })
                        }
                    }
                    busy = false
                    phase = null
                    password = ""
                    verified = null
                    outcome.onSuccess { result ->
                        opened = null
                        report = result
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
