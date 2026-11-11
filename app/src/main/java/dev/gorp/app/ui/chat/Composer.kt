package dev.gorp.app.ui.chat

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.gorp.app.chat.CheckRoller
import dev.gorp.app.ui.settings.BottomSheet
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.MinTouchTarget
import dev.gorp.app.ui.theme.Radius
import dev.gorp.app.ui.theme.softShadow
import dev.gorp.app.ui.theme.pressScale

/** 工具箱里的一格。 */
@Immutable
class Tool(val label: String, val icon: ImageVector, val onClick: () -> Unit)

/**
 * DeepSeek 式输入框：浅灰大圆角盒子，上面是文字，右下是工具箱和圆形发送键（生成中变停止键）。
 * 构思、配图这些开关都在卡片设置里；联网插件开着时左下多一个联网开关，按这一局记。
 * [onDice] 为 null（骰子插件关着）时不给检定按钮。
 */
@Composable
internal fun Composer(
    text: String,
    onText: (String) -> Unit,
    running: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    tools: List<Tool>,
    onTools: () -> Unit,
    onDice: (() -> Unit)?,
    web: Boolean?,
    onWeb: (Boolean) -> Unit,
    pending: CheckRoller.Result?,
    onInserted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tones = LocalTones.current
    val colors = MaterialTheme.colorScheme
    // 光标位置要自己记：主动检定的结果插在光标处。外面改了文字（点候选行动、发送清空）就把光标放到末尾。
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    // 外面改了文字才同步：放在副作用里，不在组合期给状态赋值（审计 B2）。
    LaunchedEffect(text) {
        if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    }
    LaunchedEffect(pending) {
        val result = pending ?: return@LaunchedEffect
        val (next, cursor) = CheckRoller.insert(field.text, field.selection.end, result)
        field = TextFieldValue(next, TextRange(cursor))
        onText(next)
        onInserted()
    }
    val checkStyle = SpanStyle(fontSize = 0.85.em, color = tones.faint)
    Column(
        modifier
            .padding(16.dp, 6.dp, 16.dp, 10.dp)
            .fillMaxWidth()
            .softShadow(Radius.lg)
            .clip(Radius.lg)
            .background(tones.raised)
            .border(1.dp, tones.rule, Radius.lg)
            .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
    ) {
        Box(Modifier.fillMaxWidth().padding(end = 6.dp, bottom = 8.dp)) {
            if (field.text.isEmpty()) Text("说点什么，或者描述你的行动", style = MaterialTheme.typography.bodyLarge, color = tones.faint)
            BasicTextField(
                value = field,
                onValueChange = { field = it; if (it.text != text) onText(it.text) },
                visualTransformation = { CheckMarks.transform(it, checkStyle) },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (web != null) IconToggleButton(checked = web, onCheckedChange = onWeb, modifier = Modifier.size(MinTouchTarget)) {
                Icon(Icons.Outlined.Language, contentDescription = if (web) "联网：开" else "联网：关", tint = if (web) colors.primary else tones.faint)
            }
            Spacer(Modifier.weight(1f))
            // 底栏这三颗钮挨得最近，一律 48dp 热区、彼此留 8dp：挤在一起时手指会连带按到隔壁。
            if (onDice != null) IconButton(onClick = onDice, modifier = Modifier.size(MinTouchTarget)) {
                Icon(Icons.Outlined.Casino, contentDescription = "检定", tint = colors.onSurfaceVariant)
            }
            // 只有一个工具就直接放它的图标，省一次弹层；两个以上才收进工具箱（图标用「更多」格子，不用 ⊕——那读作「添加」）。
            when (tools.size) {
                0 -> {}
                1 -> IconButton(onClick = tools[0].onClick, modifier = Modifier.padding(start = 8.dp).size(MinTouchTarget)) {
                    Icon(tools[0].icon, contentDescription = tools[0].label, tint = colors.onSurfaceVariant)
                }
                else -> IconButton(onClick = onTools, modifier = Modifier.padding(start = 8.dp).size(MinTouchTarget)) {
                    Icon(Icons.Outlined.GridView, contentDescription = "工具箱", tint = colors.onSurfaceVariant)
                }
            }
            val enabled = running || text.isNotBlank()
            // 发送键是全 App 按得最多的一颗钮：热区 48，视觉仍是 40，按下要立刻缩一下，不然会怀疑是不是点空了。
            val sendPress = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .padding(start = 8.dp)
                    .size(MinTouchTarget)
                    .pressScale(sendPress, depth = 0.94f)
                    .clip(CircleShape)
                    .clickable(interactionSource = sendPress, indication = LocalIndication.current, enabled = enabled, onClick = if (running) onStop else onSend),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        // 禁用态：不填底色、只留一圈描边和箭头轮廓，读作「还不能发」，而不是一块空白。
                        .background(if (enabled) colors.primary else Color.Transparent)
                        .then(if (enabled) Modifier else Modifier.border(1.dp, tones.rule, CircleShape)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (running) Icons.Filled.Stop else Icons.Filled.ArrowUpward,
                        contentDescription = if (running) "停止" else "发送",
                        tint = if (enabled) colors.onPrimary else tones.faint.copy(alpha = 0.6f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** 工具箱：底部弹出的四列图标格。 */
@Composable
internal fun Toolbox(tools: List<Tool>, onDismiss: () -> Unit) {
    val tones = LocalTones.current
    BottomSheet(onDismiss = onDismiss) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(tools, key = { it.label }) { tool ->
                val toolPress = remember { MutableInteractionSource() }
                Column(
                    Modifier.clip(Radius.md).pressScale(toolPress).clickable(interactionSource = toolPress, indication = null) { onDismiss(); tool.onClick() }.padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(52.dp).clip(Radius.md).background(tones.raised), contentAlignment = Alignment.Center) {
                        Icon(tool.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
                    }
                    Text(tool.label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}
