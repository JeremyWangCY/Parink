package dev.gorp.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import dev.gorp.app.plugin.PluginManifest
import dev.gorp.app.plugin.Plugins
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

/** 插件：开关、删除，从文件或网址安装。装之前把权限和能访问的域名列出来确认。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PluginPanel(app: GoRPApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val plugins by app.plugins.store.all.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<Pair<String, PluginManifest>?>(null) }
    var deleting by remember { mutableStateOf<PluginManifest?>(null) }
    var askingUrl by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }

    fun load(read: suspend () -> String) {
        loading = true
        scope.launch {
            runCatching {
                val source = withContext(Dispatchers.IO) { read() }
                source to Plugins.parse(source)
            }.onSuccess { pending = it }
                .onFailure { android.widget.Toast.makeText(context, "读取失败：${it.message}", android.widget.Toast.LENGTH_LONG).show() }
            loading = false
        }
    }

    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        load {
            // readNBytes 是 API 33 才有的，minSdk 26 上会 NoSuchMethodError；自己按块读，读到上限就停。
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > Plugins.MAX_SOURCE) break
                }
                out.toByteArray()
            } ?: throw IllegalStateException("打不开这个文件")
            require(bytes.size <= Plugins.MAX_SOURCE) { "插件太大（上限 1MB）" }
            bytes.toString(Charsets.UTF_8)
        }
    }

    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item {
            Group {
                // 全是内置时每行都挂「内置」没有信息量；装了外部插件才用它把两类分开。外部插件挂版本号。
                val mixed = plugins.any { !it.manifest.builtin }
                plugins.forEachIndexed { index, item ->
                    val manifest = item.manifest
                    GroupRow(
                        manifest.name,
                        first = index == 0,
                        subtitle = manifest.description.ifBlank { manifest.permissions.joinToString(" · ") { it.label } },
                        leading = { Monogram(manifest.name) },
                        badge = if (!manifest.builtin || mixed) ({ Tag(manifest.version) }) else null,
                        trailing = {
                            if (!manifest.builtin) RowMenu(listOf(MenuItem("删除", danger = true) { deleting = manifest }))
                            GorpSwitch(
                                checked = item.enabled, onChange = { app.plugins.store.setEnabled(manifest.id, it) },
                                modifier = Modifier.padding(start = if (manifest.builtin) 16.dp else 0.dp, end = 10.dp),
                            )
                        },
                    )
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                AddRow("从文件安装", Icons.Outlined.FileUpload, enabled = !loading, first = plugins.isEmpty() && !loading) { opener.launch(arrayOf("*/*")) }
                AddRow("从网址安装", Icons.Outlined.Link, enabled = !loading) { askingUrl = true }
            }
        }
    }

    if (askingUrl) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { askingUrl = false },
            text = { FilledField(url, { url = it.trim() }, singleLine = true, placeholder = { Text("https://…/plugin.js") }) },
            confirmButton = {
                TextButton(onClick = { askingUrl = false; load { download(url) } }, enabled = url.isNotBlank()) { Text("读取") }
            },
            dismissButton = { TextButton(onClick = { askingUrl = false }) { Text("取消") } },
        )
    }

    pending?.let { (source, manifest) ->
        val existing = plugins.any { it.manifest.id == manifest.id }
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("${if (existing) "更新" else "安装"}「${manifest.name}」${manifest.version}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (manifest.description.isNotBlank()) Text(manifest.description, style = MaterialTheme.typography.bodyMedium)
                    if (manifest.permissions.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            manifest.permissions.forEach { Tag(it.label, warn = it.key == "net" || it.key == "model") }
                        }
                    }
                    if (manifest.hosts.isNotEmpty()) Text("网站：${manifest.hosts.joinToString("、")}", style = MaterialTheme.typography.bodyMedium)
                    if (manifest.tools.isNotEmpty()) Text("工具：${manifest.tools.joinToString("、") { it.name }}", style = MaterialTheme.typography.bodyMedium)
                    if (manifest.permissions.isEmpty()) Text("不需要任何权限", style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { app.plugins.store.install(source) }
                        .onFailure { android.widget.Toast.makeText(context, "安装失败：${it.message}", android.widget.Toast.LENGTH_LONG).show() }
                    pending = null
                }) { Text(if (existing) "更新" else "安装") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } },
        )
    }

    deleting?.let { manifest ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            text = { Text("删除插件「${manifest.name}」和它保存的数据？") },
            confirmButton = { TextButton(onClick = { app.plugins.store.uninstall(manifest.id); deleting = null }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

private val downloader by lazy { OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build() }

/** 下载插件：https，或本机调试用的 http://localhost、127.0.0.1；上限 1MB。 */
private fun download(url: String): String {
    val uri = runCatching { URI(url) }.getOrNull()
    val host = uri?.host?.lowercase()
    val loopback = host == "localhost" || host == "127.0.0.1"
    require(uri != null && host != null && (uri.scheme == "https" || (uri.scheme == "http" && loopback))) { "只支持 https 网址" }
    downloader.newCall(Request.Builder().url(url).build()).execute().use { response ->
        require(response.isSuccessful) { "HTTP ${response.code}" }
        val source = response.body?.source() ?: error("没有内容")
        source.request(Plugins.MAX_SOURCE + 1L)
        require(source.buffer.size <= Plugins.MAX_SOURCE) { "插件太大（上限 1MB）" }
        return source.buffer.readUtf8()
    }
}
