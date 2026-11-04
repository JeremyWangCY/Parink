package dev.gorp.app.ui.settings

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.fillMaxWidth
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

/** 通用：外观、整库备份和恢复。 */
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
            toast(result.fold({ "已备份" }, { "备份失败：${it.message}" }))
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoring = uri }

    val tones = LocalTones.current
    var reading by remember { mutableStateOf(false) }
    val readingStyle by app.appearance.reading.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(top = 4.dp)) {
        DefaultModels(app)
        // 外观：三块可选卡片，选中的蓝框浅蓝底。
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Appearance.Mode.entries.forEach { item ->
                val selected = mode == item
                val press = remember { MutableInteractionSource() }
                Column(
                    Modifier
                        .weight(1f)
                        .pressScale(press)
                        .clip(Radius.lg)
                        .background(if (selected) tones.chipOn else tones.raised)
                        .border(1.5.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, Radius.lg)
                        .clickable(interactionSource = press, indication = LocalIndication.current) { app.appearance.setMode(item) }
                        .padding(vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        when (item) {
                            Appearance.Mode.SYSTEM -> Icons.Outlined.BrightnessAuto
                            Appearance.Mode.LIGHT -> Icons.Outlined.LightMode
                            Appearance.Mode.DARK -> Icons.Outlined.DarkMode
                        },
                        contentDescription = null,
                        tint = if (selected) MaterialTheme.colorScheme.primary else tones.faint,
                    )
                    Text(item.label, style = MaterialTheme.typography.labelLarge, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Group {
                GroupRow(
                    "壁纸取色",
                    first = true,
                    leading = { Monogram("", Icons.Outlined.Palette) },
                    trailing = { Switch(checked = dynamic, onCheckedChange = app.appearance::setDynamic, modifier = Modifier.padding(end = 10.dp)) },
                    onClick = { app.appearance.setDynamic(!dynamic) },
                )
            }
        }
        Group {
            GroupRow(
                "阅读排版",
                first = true,
                subtitle = "正文字号、行距、字体",
                leading = { Monogram("", Icons.Outlined.FormatSize) },
                trailing = { Text(readingSummary(readingStyle), style = MaterialTheme.typography.bodyMedium, color = tones.faint) },
                onClick = { reading = true },
            )
        }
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
    }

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
