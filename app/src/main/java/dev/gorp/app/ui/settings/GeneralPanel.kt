package dev.gorp.app.ui.settings

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import dev.gorp.app.chat.Failures
import dev.gorp.app.ui.theme.pressScale
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Description
import androidx.compose.foundation.layout.fillMaxSize
import dev.gorp.app.ui.theme.fullScreenNavigationPadding
import dev.gorp.app.ui.theme.fullScreenStatusPadding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.produceState
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.Backup
import dev.gorp.app.ui.theme.Appearance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val LICENSES = "licenses.txt"
private const val PRIVACY = "privacy.txt"

/** 整页显示一份 assets 文本：许可清单和隐私说明共用；读不到就是空白页，不报错。 */
@Composable
private fun AssetPage(title: String, asset: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val text by produceState("") { value = withContext(Dispatchers.IO) { runCatching { context.assets.open(asset).bufferedReader().use { it.readText() } }.getOrDefault("") } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(color = LocalTones.current.page, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().fullScreenStatusPadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "关闭") }
                    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 4.dp))
                }
                SelectionContainer(Modifier.weight(1f)) {
                    Text(
                        text,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()).fullScreenNavigationPadding().padding(16.dp),
                    )
                }
            }
        }
    }
}

/** 通用：外观、整库备份和恢复、日志、开源许可。 */
@Composable
internal fun GeneralPanel(app: GoRPApp) {
    val mode by app.appearance.mode.collectAsStateWithLifecycle()
    val dynamic by app.appearance.dynamic.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<android.net.Uri?>(null) }
    val toast = { text: String -> Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { Backup.export(app, it) } ?: error("写不进去") }
            }
            busy = false
            toast(result.fold({ "已备份" }, { Failures.of("备份失败", it) }))
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoring = uri }
    val logExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { app.exportLog(it) } ?: error("写不进去") }
            }
            toast(result.fold({ "已导出日志" }, { Failures.of("导出失败", it) }))
        }
    }
    // 两份文本放在 assets 里；缺哪个就不显示对应那一行，避免点了打开空白页。
    val assets = remember { runCatching { context.assets.list("").orEmpty().toSet() }.getOrDefault(emptySet()) }
    val hasLicenses = LICENSES in assets
    val hasPrivacy = PRIVACY in assets
    var licenses by remember { mutableStateOf(false) }
    var privacy by remember { mutableStateOf(false) }

    val tones = LocalTones.current
    var reading by remember { mutableStateOf(false) }
    val readingStyle by app.appearance.reading.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(top = 4.dp)) {
        // 三段：默认模型（会随配置出现几行）、外观、数据。组之间留 14–18dp，
        // 组内靠发丝线分项——层与层之间靠空隙分开，同一层内部靠线分开，两种线不能混用。
        DefaultModels(app)
        Group {
            GroupRow(
                "外观",
                first = true,
                leading = { Monogram("", Icons.Outlined.Palette) },
                trailing = {
                    InlineSegments(
                        Appearance.Mode.entries.map { it to it.label },
                        mode,
                        app.appearance::setMode,
                        Modifier.padding(end = 8.dp),
                    )
                },
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                GroupRow(
                    "壁纸取色",
                    leading = { Monogram("", Icons.Outlined.BrightnessAuto) },
                    trailing = { GorpSwitch(checked = dynamic, onChange = app.appearance::setDynamic, modifier = Modifier.padding(end = 10.dp)) },
                    onClick = { app.appearance.setDynamic(!dynamic) },
                )
            }
            GroupRow(
                "阅读排版",
                leading = { Monogram("", Icons.Outlined.FormatSize) },
                trailing = {
                    Text(
                        readingSummary(readingStyle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tones.faint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 10.dp),
                    )
                },
                onClick = { reading = true },
            )
        }
        Spacer(Modifier.height(4.dp))
        Group {
            GroupRow(
                "备份全部数据",
                first = true,
                leading = { Monogram("", Icons.Outlined.Backup) },
                onClick = { if (!busy) exporter.launch("GoRP-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".zip") },
            )
            GroupRow(
                "从备份恢复",
                leading = { Monogram("", Icons.Outlined.Restore) },
                onClick = { if (!busy) importer.launch(arrayOf("application/zip", "application/octet-stream")) },
            )
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Group {
            GroupRow(
                "导出日志",
                first = true,
                leading = { Monogram("", Icons.Outlined.BugReport) },
                onClick = { logExporter.launch("GoRP-log-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".txt") },
            )
            if (hasLicenses) {
                GroupRow(
                    "开源许可",
                    leading = { Monogram("", Icons.Outlined.Description) },
                    onClick = { licenses = true },
                )
            }
            if (hasPrivacy) {
                GroupRow(
                    "隐私",
                    leading = { Monogram("", Icons.Outlined.Lock) },
                    onClick = { privacy = true },
                )
            }
        }
    }

    if (licenses) AssetPage("开源许可", LICENSES) { licenses = false }
    if (privacy) AssetPage("隐私", PRIVACY) { privacy = false }

    if (reading) ReadingSheet(app.appearance) { reading = false }

    restoring?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Text("用备份替换现有的全部数据？", style = MaterialTheme.typography.titleMedium) },
            confirmButton = {
                TextButton(onClick = {
                    restoring = null
                    busy = true
                    scope.launch {
                        val error = withContext(Dispatchers.IO) {
                            runCatching { context.contentResolver.openInputStream(uri)?.use { Backup.restore(app, it) } ?: error("读不出来") }.exceptionOrNull()
                        }
                        busy = false
                        error?.let { toast("恢复失败：${it.message}") }
                    }
                }) { Text("恢复并重启") }
            },
            dismissButton = { TextButton(onClick = { restoring = null }) { Text("取消") } },
        )
    }
}
