package dev.gorp.app.ui.chat

import dev.gorp.app.Format
import dev.gorp.app.ui.settings.BottomSheet
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.gorp.app.chat.Recall
import dev.gorp.app.data.llm.Meter
import dev.gorp.app.ui.settings.Faint
import dev.gorp.app.ui.settings.Group
import dev.gorp.app.ui.settings.GroupRow
import dev.gorp.app.ui.settings.Lamp
import dev.gorp.app.ui.settings.RowTextPadding
import dev.gorp.app.ui.settings.rememberSheetBodyCap
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.chartHues
import java.util.Locale

/** 最新一楼下面的一行：请求次数、输入（命中多少）、输出、总耗时。点开看各阶段。 */
@Composable
internal fun RoundPill(round: Meter.Round, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tones = LocalTones.current
    val parts = buildList {
        add("${round.requests} 次请求")
        if (round.tools > 0) add("${round.tools} 次查询")
        if (round.bookReads > 0) add("查书 ${round.bookReads} 次")
        if (round.counted) {
            add("入 ${tokens(round.input)}" + if (round.cached > 0) "（命中 ${percent(round.cached, round.input)}）" else "")
            add("出 ${tokens(round.output)}")
        }
        add(seconds(round.millis))
    }
    Row(
        modifier.clip(CircleShape).clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Speed, contentDescription = null, tint = tones.faint, modifier = Modifier.size(14.dp))
        // 一行放完：窄屏折成两行时像一段工程日志；放不下就省略，明细在点开的面板里。
        Text(parts.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp).weight(1f, fill = false))
        // 「›」：这行灰字能点开，不加箭头看不出来。
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "用量明细", tint = tones.faint, modifier = Modifier.size(16.dp))
    }
}

/** 各阶段明细：顶上一条按输入 token 分色的占比条，下面每阶段一行。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoundSheet(round: Meter.Round, recalled: List<Recall.Item> = emptyList(), title: String = "本轮用量", onDismiss: () -> Unit) {
    val tones = LocalTones.current
    val palette = chartHues()
    val weight: (Meter.Stage) -> Float = { stage -> (if (round.counted) stage.input + stage.output else stage.millis.toInt()).toFloat() }
    val total = round.stages.sumOf { weight(it).toDouble() }.toFloat().coerceAtLeast(1f)
    BottomSheet(onDismiss = onDismiss) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Figure(round.requests.toString(), "请求", Modifier.weight(1f))
                Figure(if (round.counted) tokens(round.input) else "—", "输入", Modifier.weight(1f))
                Figure(if (round.counted) tokens(round.output) else "—", "输出", Modifier.weight(1f))
                Figure(if (round.counted && round.input > 0) percent(round.cached, round.input) else "—", "缓存命中", Modifier.weight(1f))
                Figure(seconds(round.millis), "总耗时", Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(tones.raised)) {
                round.stages.forEachIndexed { index, stage ->
                    val share = weight(stage) / total
                    if (share > 0f) Box(Modifier.weight(share).height(10.dp).background(palette[index % palette.size]))
                }
            }
            Column {
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    listOf("阶段", "请求", "查询", "输入", "输出", "首字", "耗时").forEachIndexed { index, title ->
                        Text(title, style = MaterialTheme.typography.labelSmall, color = tones.faint, textAlign = if (index == 0) TextAlign.Start else TextAlign.End, modifier = Modifier.weight(if (index == 0) 1.6f else if (index == 3) 1.5f else 1f))
                    }
                }
                HorizontalDivider(color = tones.rule)
                round.stages.forEachIndexed { index, stage ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1.6f), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(palette[index % palette.size]))
                            Text(stage.name, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp))
                        }
                        listOf(
                            stage.requests.toString(),
                            listOfNotNull(stage.tools.takeIf { it > 0 }?.toString(), stage.bookReads.takeIf { it > 0 }?.let { "书 $it" }).joinToString("\n").ifEmpty { "—" },
                            if (round.counted) tokens(stage.input) + if (stage.cached > 0) "\n命中 ${percent(stage.cached, stage.input)}" else "" else "—",
                            if (round.counted) tokens(stage.output) else "—",
                            stage.firstToken?.let(::seconds) ?: "—",
                            seconds(stage.millis),
                        ).forEachIndexed { column, value ->
                            Text(value, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End, modifier = Modifier.weight(if (column == 2) 1.5f else 1f))
                        }
                    }
                    HorizontalDivider(color = tones.rule)
                }
            }
            if (recalled.isNotEmpty()) RecallList(recalled)
        }
    }
}

/** 构思召回的记忆：每条一行（名字和理由），点开看全文。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecallList(recalled: List<Recall.Item>) {
    var open by remember { mutableStateOf<Recall.Item?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Faint("构思召回的记忆 · ${recalled.size}")
        Group(Modifier) {
            recalled.forEachIndexed { index, item ->
                key(item.entry.sheet, item.entry.title) {
                GroupRow(
                    "${item.entry.sheet} · ${item.entry.title}",
                    subtitle = listOfNotNull(
                        if (item.entry.light == dev.gorp.app.chat.TableLights.Light.BLUE) "蓝灯·常驻" else "绿灯·触发",
                        item.why.takeIf(String::isNotBlank),
                    ).joinToString(" · ").ifBlank { null },
                    first = index == 0,
                    leading = { Lamp(item.entry.light == dev.gorp.app.chat.TableLights.Light.BLUE) },
                    // 前导只是一盏小灯：分隔线统一从行首画（复查时第一条和后面几条的线起点对不上）。
                    ruleInset = 0.dp,
                    onClick = { open = item },
                )
                }
            }
        }
    }
    open?.let { item ->
        BottomSheet(onDismiss = { open = null }) {
            Text(item.entry.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
            item.why.takeIf(String::isNotBlank)?.let { Faint("召回理由：$it", Modifier.padding(start = 24.dp, bottom = 8.dp)) }
            Group(Modifier.padding(bottom = 24.dp)) {
                Text(
                    item.entry.text, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.heightIn(max = rememberSheetBodyCap()).verticalScroll(rememberScrollState()).padding(RowTextPadding),
                )
            }
        }
    }
}

@Composable
private fun Figure(value: String, label: String, modifier: Modifier) {
    val tones = LocalTones.current
    Column(modifier.clip(MaterialTheme.shapes.medium).background(tones.raised).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(label, style = MaterialTheme.typography.labelSmall, color = tones.faint)
    }
}

private fun tokens(count: Int): String = Format.number(count)

private fun percent(part: Int, whole: Int): String = if (whole <= 0) "0%" else "${(part * 100f / whole).toInt()}%"

private fun seconds(millis: Long): String = if (millis < 10_000) String.format(Locale.US, "%.1f 秒", millis / 1000f) else "${millis / 1000} 秒"
