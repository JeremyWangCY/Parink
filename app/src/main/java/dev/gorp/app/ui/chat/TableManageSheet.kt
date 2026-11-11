package dev.gorp.app.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.ChatEngine
import dev.gorp.app.chat.TableSchedule
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.ui.settings.BottomSheet
import dev.gorp.app.ui.settings.Confirm
import dev.gorp.app.ui.settings.FilledField
import dev.gorp.app.ui.settings.Group
import dev.gorp.app.ui.settings.GroupRow
import dev.gorp.app.ui.settings.PrimaryAction
import dev.gorp.app.ui.settings.SecondaryAction
import dev.gorp.app.ui.settings.StepperRow
import dev.gorp.app.ui.settings.SwitchRow
import dev.gorp.app.ui.theme.Feedback
import dev.gorp.app.ui.theme.LocalTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 填表管理：每张表的更新频率和落后层数、单独清空一张表、手动填表（选表 → 取最近几层 → 每几层并一次请求），
 * 以及自动更新的两个开关（填表间隔、最新层不填表）。填表用哪个模型沿用卡设置里「填表」阶段的选择。
 */
@Composable
internal fun TableManageSheet(chatId: String, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as GoRPApp
    val scope = rememberCoroutineScope()
    val revision by app.chats.tableRevision.collectAsStateWithLifecycle()
    val busy by remember(chatId) { app.chats.generations.map { it[chatId] != null }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    var cardId by remember(chatId) { mutableStateOf<String?>(null) }
    var status by remember(chatId) { mutableStateOf<List<ChatEngine.TableStatus>>(emptyList()) }
    LaunchedEffect(chatId) { cardId = withContext(Dispatchers.IO) { app.chats.chat(chatId)?.cardId } }
    val id = cardId
    val setup by remember(id) { if (id != null) app.setups.observe(id) else flowOf(CardSetups.Setup()) }
        .collectAsStateWithLifecycle(id?.let { app.setups.peek(it) } ?: CardSetups.Setup())
    LaunchedEffect(chatId, revision, setup, busy) { status = app.chats.tableStatus(chatId) }

    var clearing by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var floors by remember { mutableStateOf(100) }
    var batch by remember { mutableStateOf(5) }
    var extra by remember { mutableStateOf("") }
    fun save(change: (CardSetups.Setup) -> CardSetups.Setup) { id?.let { scope.launch { app.setups.update(it, change) } } }
    fun setFrequency(name: String, value: Int) = save { s -> s.copy(frequencies = s.frequencies + (name to value.coerceIn(TableSchedule.RANGE))) }
    val tones = LocalTones.current

    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("各表状态", style = MaterialTheme.typography.labelMedium, color = tones.faint)
            Group {
                if (status.isEmpty()) GroupRow("这张卡没有记录表", first = true)
                status.forEachIndexed { i, row ->
                    GroupRow(
                        row.sheet.name, first = i == 0,
                        subtitle = "每 ${row.frequency} 层 · 未记录 ${row.behind} 层 · ${row.rows} 行",
                        trailing = {
                            TextButton(onClick = { setFrequency(row.sheet.name, row.frequency - 1) }, enabled = row.frequency > TableSchedule.RANGE.first) { Text("−") }
                            TextButton(onClick = { setFrequency(row.sheet.name, row.frequency + 1) }, enabled = row.frequency < TableSchedule.RANGE.last) { Text("+") }
                            SecondaryAction("清空", enabled = !busy && row.rows > 0, danger = true) { clearing = row.sheet.name }
                        },
                    )
                }
            }

            Text("手动填表", style = MaterialTheme.typography.labelMedium, color = tones.faint, modifier = Modifier.padding(top = 8.dp))
            Group {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("已选 ${picked.size}/${status.size}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    SecondaryAction("全选") { picked = status.map { it.sheet.name }.toSet() }
                    SecondaryAction("全不选") { picked = emptySet() }
                }
                status.forEach { row ->
                    val on = row.sheet.name in picked
                    Row(
                        Modifier.fillMaxWidth().clickable { picked = if (on) picked - row.sheet.name else picked + row.sheet.name },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(on, { picked = if (it) picked + row.sheet.name else picked - row.sheet.name })
                        Text(row.sheet.name, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                StepperRow(
                    "取最近", "$floors 层", canMinus = floors > 5, canPlus = floors < 500,
                    onMinus = { floors = maxOf(5, floors - 10) }, onPlus = { floors = minOf(500, floors + 10) },
                )
                StepperRow(
                    "每几层合并为一次请求", "$batch 层", canMinus = batch > 1, canPlus = batch < 50,
                    onMinus = { batch -= 1 }, onPlus = { batch += 1 },
                )
            }
            FilledField(extra, { extra = it }, placeholder = { Text("本次填表附加要求（只用这一次，可不填）") }, minLines = 2, maxLines = 6)
            Text(
                "约 ${(floors + batch - 1) / batch} 次请求；只重写选中的表，别的表不动。想从头重写某张表，先清空再跑。",
                style = MaterialTheme.typography.labelSmall, color = tones.faint,
            )
            PrimaryAction("开始填表", enabled = picked.isNotEmpty() && !busy) {
                app.chats.manualFill(chatId, picked, floors, batch, extra)
                Feedback.show("已开始手动填表，进度见对话底部")
                onDismiss()
            }

            Text("自动更新", style = MaterialTheme.typography.labelMedium, color = tones.faint, modifier = Modifier.padding(top = 8.dp))
            Group {
                GroupRow(
                    "填表模型", first = true, subtitle = "在卡设置 → 模型里改",
                    trailing = { Text(app.settings.resolve(setup.update.model).label.substringAfter(" · "), style = MaterialTheme.typography.bodyMedium, color = tones.faint, modifier = Modifier.padding(end = 12.dp)) },
                )
                StepperRow(
                    "自动填表间隔", "每 ${setup.fillEvery} 层", canMinus = setup.fillEvery > 1, canPlus = setup.fillEvery < TableSchedule.RANGE.last,
                    onMinus = { save { it.copy(fillEvery = (it.fillEvery - 1).coerceAtLeast(1)) } },
                    onPlus = { save { it.copy(fillEvery = (it.fillEvery + 1).coerceAtMost(TableSchedule.RANGE.last)) } },
                )
                SwitchRow("最新层不填表", setup.skipLatest) { on -> save { it.copy(skipLatest = on) } }
            }
            Text("开着时填表落在上一条回复上，重 roll 最新楼层不会白填一次。", style = MaterialTheme.typography.labelSmall, color = tones.faint)
        }
    }

    clearing?.let { name ->
        Confirm(
            "清空「$name」？", action = "清空",
            note = "只清这一张表，别的表和对话不动；清空后可以用手动填表重新生成。",
            onConfirm = { app.chats.clearTables(chatId, setOf(name)); clearing = null },
            onDismiss = { clearing = null },
        )
    }
}
