package dev.gorp.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.gorp.app.ui.chat.RichText
import dev.gorp.app.ui.theme.Appearance
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.Reading

/** 设置页和对话里共用的一句摘要。 */
internal fun readingSummary(reading: Reading): String = buildString {
    append("${reading.size} sp")
    append(" · ${reading.leading.label}")
    if (reading.serif) append(" · 宋体")
}

/**
 * 阅读排版面板：字号、行距、字族，改完全局立刻生效（[Appearance] 是同一个 StateFlow）。
 * 预览用真正的 [RichText] 渲染，跟正文走同一条路径，不会出现「设置里好看、读的时候不是这样」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReadingSheet(appearance: Appearance, onDismiss: () -> Unit) {
    val reading by appearance.reading.collectAsStateWithLifecycle()
    val tones = LocalTones.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
        ) {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text("阅读排版", style = MaterialTheme.typography.titleLarge)
                Text(
                    "只影响显示，发给模型的内容不变；长篇读久了眼睛累就调大字号或换宋体。",
                    style = MaterialTheme.typography.labelSmall,
                    color = tones.faint,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            // 预览：真正文渲染，长句、对白、斜体动作各来一点。
            Column(
                Modifier
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .fillMaxWidth()
                    .clip(Radius.lg)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                RichText(
                    "雨停之后，走廊尽头的灯闪了两下。\n\n" +
                        "「你终于来了。」她把手里的伞递过来，*袖口还在滴水*。\n\n" +
                        "> 墙上的钟停在三点十七分。",
                )
            }
            Group {
                StepperRow(
                    "字号", "${reading.size} sp",
                    canMinus = reading.size > Reading.MIN, canPlus = reading.size < Reading.MAX,
                    first = true,
                    onMinus = { appearance.setReading(reading.copy(size = reading.size - 1)) },
                    onPlus = { appearance.setReading(reading.copy(size = reading.size + 1)) },
                )
            }
            Group {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Reading.Leading.entries.forEach { item ->
                        FilterChip(
                            selected = reading.leading == item,
                            onClick = { appearance.setReading(reading.copy(leading = item)) },
                            label = { Text(item.label) },
                            shape = CircleShape,
                            colors = onChip(),
                        )
                    }
                }
            }
            Group {
                SwitchRow(
                    "宋体正文", reading.serif, first = true,
                    onChange = { appearance.setReading(reading.copy(serif = it)) },
                )
            }
            TextButton(
                onClick = { appearance.setReading(Reading()) },
                modifier = Modifier.padding(start = 8.dp),
            ) { Text("恢复默认", color = tones.faint) }
        }
    }
}
