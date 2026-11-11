package dev.gorp.app.ui.chat

import dev.gorp.app.ui.settings.PickerOption
import dev.gorp.app.ui.settings.SearchablePicker
import dev.gorp.app.ui.settings.needsSearch
import androidx.compose.material3.BottomSheetDefaults
import dev.gorp.app.ui.settings.BottomSheet
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gorp.app.GoRPApp
import dev.gorp.app.plugin.PanelNode
import dev.gorp.app.plugin.PluginManifest
import dev.gorp.app.ui.settings.GorpSwitch
import dev.gorp.app.ui.settings.InlineSegments
import dev.gorp.app.ui.theme.LocalTones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** 对话里的插件面板：上面切插件，下面照插件返回的节点画；按钮把面板上各项的值一起交回插件。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginSheet(app: GoRPApp, chatId: String, plugins: List<PluginManifest>, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val tones = LocalTones.current
    var current by remember { mutableStateOf(plugins.first()) }
    var nodes by remember { mutableStateOf<List<PanelNode>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val values = remember { mutableStateMapOf<String, JsonElement>() }

    fun call(action: String?) {
        busy = true
        scope.launch {
            try {
                val ctx = app.chats.pluginContext(chatId)
                nodes = app.plugins.panel(chatId, current, ctx, action, values.toMap())
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            busy = false
        }
    }

    LaunchedEffect(current.id) {
        values.clear()
        nodes = emptyList()
        call(null)
    }

    @Composable
    fun Node(node: PanelNode) {
        when (node) {
            is PanelNode.Text -> Text(
                node.text,
                style = when (node.style) {
                    "title" -> MaterialTheme.typography.titleMedium
                    "caption" -> MaterialTheme.typography.labelSmall
                    else -> MaterialTheme.typography.bodyMedium
                },
                color = if (node.style == "caption") tones.faint else MaterialTheme.colorScheme.onSurface,
            )
            is PanelNode.Button -> FilledTonalButton(onClick = { call(node.id) }, enabled = !busy) { Text(node.label) }
            is PanelNode.Input -> {
                val value = (values[node.id] as? JsonPrimitive)?.content ?: node.value
                OutlinedTextField(
                    value, { values[node.id] = JsonPrimitive(it) },
                    label = node.label.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                    singleLine = node.lines == 1, minLines = node.lines,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            is PanelNode.Toggle -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(node.label, modifier = Modifier.weight(1f))
                GorpSwitch((values[node.id] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: node.value, { values[node.id] = JsonPrimitive(it) })
            }
            is PanelNode.Select -> {
                var open by remember { mutableStateOf(false) }
                val value = (values[node.id] as? JsonPrimitive)?.content ?: node.value
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (node.label.isNotBlank()) Text(node.label, modifier = Modifier.padding(end = 12.dp))
                    OutlinedButton(onClick = { open = true }) { Text(value.ifBlank { "—" }) }
                    // 选项多了换成带搜索的面板；少的仍是下拉菜单。
                    if (open && needsSearch(node.options.size)) SearchablePicker(
                        options = node.options.map { PickerOption(it, it) },
                        selected = value,
                        onSelect = { values[node.id] = JsonPrimitive(it); open = false },
                        onDismiss = { open = false },
                        hint = "搜索${node.label.ifBlank { "选项" }}",
                    )
                    DropdownMenu(open && !needsSearch(node.options.size), { open = false }) {
                        node.options.forEach { option -> DropdownMenuItem(text = { Text(option) }, onClick = { values[node.id] = JsonPrimitive(option); open = false }) }
                    }
                }
            }
            is PanelNode.Row -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.horizontalScroll(rememberScrollState())) {
                node.children.forEach { Node(it) }
            }
            is PanelNode.Column -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { node.children.forEach { Node(it) } }
            PanelNode.Divider -> HorizontalDivider(color = tones.rule)
        }
    }

    BottomSheet(onDismiss = onDismiss, containerColor = BottomSheetDefaults.ContainerColor) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            // 多个插件之间选一个来看：互斥切换，不是筛选，也不用 chip。
            if (plugins.size > 1) {
                InlineSegments(
                    options = plugins.map { it.id to it.name },
                    selected = current.id,
                    onSelect = { id -> plugins.firstOrNull { it.id == id }?.let { current = it } },
                    fill = true,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                )
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
            Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                nodes.forEach { Node(it) }
            }
        }
    }
}
