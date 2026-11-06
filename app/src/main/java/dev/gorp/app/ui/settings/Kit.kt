package dev.gorp.app.ui.settings

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextAlign
import dev.gorp.app.ui.theme.tabular
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gorp.app.ui.theme.LocalTones
import dev.gorp.app.ui.theme.Radius
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalConfiguration
import dev.gorp.app.chat.TextDiff
import dev.gorp.app.ui.theme.EaseOutStrong
import dev.gorp.app.ui.theme.pressScale

// 设置页和各个底部面板共用的 DeepSeek 式零件：灰底圆角分组、无下划线的填充输入框、胶囊按钮条。

/** 分组：浅灰圆角块，里面的 [GroupRow] 之间用发丝线隔开。 */
@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(Radius.lg).background(LocalTones.current.raised),
        content = content,
    )
}

/** 分组里的一行。[first] 为假时顶上画一条发丝线。 */
@Composable
internal fun GroupRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    first: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    badge: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val tones = LocalTones.current
    if (!first) Box(Modifier.fillMaxWidth().padding(start = if (leading != null) 64.dp else 16.dp).height(1.dp).background(tones.rule))
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 16.dp, end = if (trailing != null) 6.dp else 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.size(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                badge?.invoke()
            }
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke(this)
    }
}

/** 圆形首字标：服务商、插件、Skill 的前导。 */
@Composable
internal fun Monogram(text: String, icon: ImageVector? = null) {
    Box(Modifier.size(36.dp).clip(CircleShape).background(LocalTones.current.tint), contentAlignment = Alignment.Center) {
        if (icon != null) Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        else Text(text.take(1).uppercase(), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

/** 默认项的勾：实心蓝勾是默认，空心圈点一下设为默认。 */
@Composable
internal fun DefaultMark(selected: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        if (selected) Icon(Icons.Filled.CheckCircle, contentDescription = "默认", tint = MaterialTheme.colorScheme.primary)
        else Icon(Icons.Outlined.RadioButtonUnchecked, contentDescription = "设为默认", tint = LocalTones.current.faint)
    }
}

/** 小胶囊标记：内置、未填 Key 之类。 */
@Composable
internal fun Tag(text: String, warn: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = if (warn) scheme.onErrorContainer else scheme.primary,
        maxLines = 1,
        modifier = Modifier.clip(CircleShape).background(if (warn) scheme.errorContainer else LocalTones.current.tint).padding(horizontal = 7.dp, vertical = 1.dp),
    )
}

/** 分组末尾的蓝色加号行。 */
@Composable
internal fun AddRow(label: String, icon: ImageVector = Icons.Filled.Add, enabled: Boolean = true, first: Boolean = false, onClick: () -> Unit) {
    val tones = LocalTones.current
    val color = if (enabled) MaterialTheme.colorScheme.primary else tones.faint
    if (!first) Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(tones.rule))
    Row(Modifier.fillMaxWidth().clickable(enabled, onClick = onClick).padding(16.dp, 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = color, modifier = Modifier.padding(start = 10.dp))
    }
}

/** 面板底部：左边删除，右边取消和保存两颗胶囊。 */
@Composable
internal fun SheetActions(onDismiss: () -> Unit, onSave: () -> Unit, saveEnabled: Boolean = true, saveLabel: String = "保存", onDelete: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onDelete != null) {
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = "删除", tint = MaterialTheme.colorScheme.error) }
        }
        Spacer(Modifier.weight(1f))
        OutlinedButton(onClick = onDismiss, shape = CircleShape) { Text("取消") }
        Button(onClick = onSave, enabled = saveEnabled, shape = CircleShape) { Text(saveLabel) }
    }
}

/** 删除之类不可撤回的操作前确认。 */
@Composable
internal fun Confirm(text: String, action: String = "删除", onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text, style = MaterialTheme.typography.bodyLarge) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(action, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 填充式输入框：浅灰底、无下划线，参数和 OutlinedTextField 对齐。 */
@Composable
internal fun FilledField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    enabled: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val tones = LocalTones.current
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        label = label,
        placeholder = placeholder,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        textStyle = textStyle,
        enabled = enabled,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        trailingIcon = trailingIcon,
        shape = Radius.md,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = tones.raised,
            unfocusedContainerColor = tones.raised,
            disabledContainerColor = tones.raised,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            unfocusedLabelColor = tones.faint,
        ),
    )
}

/** 胶囊搜索框。 */
@Composable
internal fun SearchBox(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    val tones = LocalTones.current
    Row(
        modifier.fillMaxWidth().clip(CircleShape).background(tones.raised).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Search, contentDescription = null, tint = tones.faint, modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f).padding(start = 10.dp)) {
            if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyMedium, color = tones.faint)
            BasicTextField(
                value, onChange, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) Icon(Icons.Outlined.Close, contentDescription = "清空", tint = tones.faint, modifier = Modifier.size(18.dp).clip(CircleShape).clickable { onChange("") })
    }
}

/** 面板内容的标准内边距。 */
internal val SheetPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)

/** 灰色小字，不带说明性文案，只用于数值和状态。 */
@Composable
internal fun Faint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = LocalTones.current.faint, modifier = modifier)
}

/** 开着的胶囊：浅蓝底、蓝字，关着无底只描边。灰底分组里默认的选中色看不出来。 */
@Composable
fun onChip() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = LocalTones.current.tint,
    selectedLabelColor = MaterialTheme.colorScheme.primary,
    selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
)

/** 灰底分组里的次要按钮：浅蓝底、蓝字。 */
@Composable
fun onTonal() = ButtonDefaults.filledTonalButtonColors(
    containerColor = LocalTones.current.tint,
    contentColor = MaterialTheme.colorScheme.primary,
)

/** 值在右边的一行：灰字当前值加 ›，点开菜单选，选中项带勾。长名字不挤标题。 */
@Composable
internal fun <T> ValueRow(
    title: String,
    selected: T,
    options: List<Pair<T, String>>,
    first: Boolean = false,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val tones = LocalTones.current
    val value = options.firstOrNull { it.first == selected }?.second ?: options.firstOrNull()?.second.orEmpty()
    Box {
        GroupRow(
            title, first = first, leading = leading,
            onClick = if (enabled) ({ open = true }) else null,
            trailing = {
                Text(value, style = MaterialTheme.typography.bodyMedium, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = if (enabled) tones.faint else tones.rule, modifier = Modifier.padding(start = 2.dp, end = 6.dp))
            },
        )
        Box(Modifier.align(Alignment.TopEnd).padding(end = 16.dp)) {
            DropdownMenu(open, { open = false }) {
                options.forEach { (key, text) ->
                    DropdownMenuItem(
                        text = { Text(text, style = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.sp)) },
                        trailingIcon = if (key == selected) ({ Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) else null,
                        onClick = { onSelect(key); open = false },
                    )
                }
            }
        }
    }
}

/** 开关行：整行可点。 */
@Composable
internal fun SwitchRow(title: String, checked: Boolean, first: Boolean = false, enabled: Boolean = true, leading: (@Composable () -> Unit)? = null, onChange: (Boolean) -> Unit) {
    GroupRow(
        title, first = first, leading = leading,
        onClick = if (enabled) ({ onChange(!checked) }) else null,
        // 整行都能点，开关本身不用再撑 48dp 触控区，行高和其他行一致。
        trailing = {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                Switch(checked, onChange, enabled = enabled, modifier = Modifier.padding(end = 10.dp))
            }
        },
    )
}

/** 步进行：右边 − 值 +，数字等宽不跳。 */
@Composable
internal fun StepperRow(title: String, value: String, canMinus: Boolean, canPlus: Boolean, first: Boolean = false, onMinus: () -> Unit, onPlus: () -> Unit) {
    val tones = LocalTones.current
    GroupRow(
        title, first = first,
        trailing = {
            Row(Modifier.clip(CircleShape).background(tones.page), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onMinus, enabled = canMinus, modifier = Modifier.size(36.dp)) { Icon(Icons.Filled.Remove, contentDescription = "减少", modifier = Modifier.size(18.dp)) }
                Text(value, style = MaterialTheme.typography.bodyMedium.tabular(), modifier = Modifier.widthIn(min = 52.dp), textAlign = TextAlign.Center)
                IconButton(onClick = onPlus, enabled = canPlus, modifier = Modifier.size(36.dp)) { Icon(Icons.Filled.Add, contentDescription = "增加", modifier = Modifier.size(18.dp)) }
            }
            Spacer(Modifier.width(10.dp))
        },
    )
}

/** 进下一层的行：右边灰字摘要加 ›。 */
@Composable
internal fun NavRow(title: String, value: String? = null, first: Boolean = false, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val tones = LocalTones.current
    GroupRow(
        title, first = first, leading = leading, onClick = onClick,
        trailing = {
            if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = tones.faint, modifier = Modifier.padding(start = 2.dp, end = 6.dp))
        },
    )
}

// —— 多步任务：进度段、状态格子、限高面板、底部操作栏、产出弹层、改动对照 ——
// 统一改风格时只动这一段。

/** 一步的状态。 */
internal enum class Progress { IDLE, ACTIVE, DONE, FAILED }

@Composable
private fun progressColor(state: Progress): Color {
    val scheme = MaterialTheme.colorScheme
    return when (state) {
        Progress.DONE -> scheme.primary
        Progress.FAILED -> scheme.error
        Progress.ACTIVE -> scheme.primary.copy(alpha = 0.4f)
        Progress.IDLE -> LocalTones.current.rule
    }
}

/** 进度条：每步一段，颜色随状态渐变。 */
@Composable
internal fun SegmentBar(states: List<Progress>, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        states.forEach { state ->
            val color by animateColorAsState(progressColor(state), tween(200, easing = EaseOutStrong), label = "segment")
            Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(color))
        }
    }
}

/**
 * 一步的小格子：状态图标、名字、[detail] 跟在名字后面，[note] 小字在下一行。
 * [expanded] 的格子占满一行、[note] 最多三行，失败时标红。
 */
@Composable
internal fun StatusTile(
    title: String, state: Progress, detail: String?, note: String?, expanded: Boolean, enabled: Boolean,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    val press = remember { MutableInteractionSource() }
    Column(
        modifier.pressScale(press).clip(Radius.sm)
            .background(if (state == Progress.FAILED) scheme.errorContainer.copy(alpha = 0.35f) else tones.raised)
            .clickable(interactionSource = press, indication = LocalIndication.current, enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                when (state) {
                    Progress.ACTIVE -> CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                    Progress.FAILED -> Icon(Icons.Filled.ErrorOutline, contentDescription = "失败", tint = scheme.error, modifier = Modifier.size(16.dp))
                    Progress.DONE -> Icon(Icons.Filled.CheckCircle, contentDescription = "完成", tint = scheme.primary, modifier = Modifier.size(16.dp))
                    Progress.IDLE -> Icon(Icons.Outlined.Circle, contentDescription = null, tint = tones.rule, modifier = Modifier.size(12.dp))
                }
            }
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
            detail?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp)) }
        }
        note?.let {
            Text(
                it, style = MaterialTheme.typography.labelSmall.tabular(), color = if (expanded && state == Progress.FAILED) scheme.error else tones.faint,
                maxLines = if (expanded) 3 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 22.dp),
            )
        }
    }
}

/** 两列一行排开；[wide] 的一项单独占满一行。 */
@Composable
internal fun <T> PairGrid(items: List<T>, wide: (T) -> Boolean, cell: @Composable (item: T, wide: Boolean, modifier: Modifier) -> Unit) {
    val rows = mutableListOf<List<T>>()
    var half = mutableListOf<T>()
    items.forEach { item ->
        if (wide(item)) {
            if (half.isNotEmpty()) rows += half
            half = mutableListOf()
            rows += listOf(item)
        } else {
            half += item
            if (half.size == 2) { rows += half; half = mutableListOf() }
        }
    }
    if (half.isNotEmpty()) rows += half
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { row ->
            if (row.size == 1 && wide(row[0])) cell(row[0], true, Modifier.fillMaxWidth())
            else Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { cell(it, false, Modifier.weight(1f)) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/**
 * 限高的底部面板：整个面板（拖动条和导航栏也算在内）最高 2/3 屏（[rememberSheetCap]）。[header] 固定在顶上，
 * [bar] 是固定在底部的一行操作，中间的 [content] 超出时在面板内滚动，内容短就矮。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CappedSheet(
    onDismiss: () -> Unit,
    header: (@Composable ColumnScope.() -> Unit)? = null,
    bar: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val max = rememberSheetCap()
    ModalBottomSheet(
        onDismissRequest = onDismiss, modifier = Modifier.heightIn(max = max),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = LocalTones.current.page,
    ) {
        Column(Modifier.weight(1f, fill = false).padding(horizontal = 16.dp)) {
            header?.invoke(this)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
            ActionBar(content = bar)
        }
    }
}

/** 面板底部固定的一行操作，主按钮放最右。 */
@Composable
internal fun ActionBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/** 底部操作栏的主按钮：胶囊。 */
@Composable
internal fun PrimaryAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, shape = CircleShape) { Text(text) }
}

/** 底部操作栏的次要按钮：文字。 */
@Composable
internal fun SecondaryAction(text: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Text(text, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified)
    }
}

/** 菜单里的一项；[danger] 的标红。 */
internal data class MenuItem(val label: String, val danger: Boolean = false, val onClick: () -> Unit)

/** 面板标题行：左边标题，右边小字（合计用量之类）和「更多」菜单。点标题行触发 [onClick]。 */
@Composable
internal fun SheetTitle(title: String, aside: String?, menu: List<MenuItem>, onClick: (() -> Unit)? = null) {
    val tones = LocalTones.current
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(Radius.sm).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        aside?.let { Text(it, style = MaterialTheme.typography.labelSmall.tabular(), color = tones.faint, maxLines = 1, modifier = Modifier.padding(start = 8.dp)) }
        if (menu.isNotEmpty()) Box {
            IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "更多", tint = tones.faint) }
            DropdownMenu(open, { open = false }) {
                menu.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(item.label, color = if (item.danger) MaterialTheme.colorScheme.error else Color.Unspecified) },
                        onClick = { open = false; item.onClick() },
                    )
                }
            }
        }
    }
}

/** 一行转圈加灰字：正在做什么。 */
@Composable
internal fun Working(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        Text(text, style = MaterialTheme.typography.labelMedium, color = LocalTones.current.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp))
    }
}

/** 历史记录一行：标题、灰色小字，右边可放一个图标按钮。 */
@Composable
internal fun HistoryRow(title: String, subtitle: String, onClick: () -> Unit, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().clip(Radius.sm).clickable(onClick = onClick).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = LocalTones.current.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

/** 红字错误。 */
@Composable
internal fun ErrorLine(text: String, maxLines: Int = 3) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/**
 * 产出弹层：顶上一排标签切换（选中的自动滚进来），[summary] 一行汇总，中间滚动，
 * 底部左边小字 [footnote]、右边 [actions]。和初始化面板一样最高 2/3 屏，内容短就矮。
 */
@Composable
internal fun <T> OutputSheet(
    tabs: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, tabsEnabled: Boolean,
    summary: String?, footnote: String, onDismiss: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.(T) -> Unit,
) {
    val tones = LocalTones.current
    val chips = rememberLazyListState()
    LaunchedEffect(selected) { tabs.indexOf(selected).takeIf { it >= 0 }?.let { chips.animateScrollToItem((it - 1).coerceAtLeast(0)) } }
    CappedSheet(
        onDismiss,
        header = {
            LazyRow(Modifier.fillMaxWidth(), state = chips, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(tabs) { tab -> FilterChip(selected = tab == selected, onClick = { onSelect(tab) }, label = { Text(label(tab)) }, enabled = tabsEnabled || tab == selected, colors = onChip()) }
            }
            summary?.takeIf(String::isNotEmpty)?.let {
                Text(it, style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.primary, maxLines = 2, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
            }
        },
        bar = {
            Text(footnote, style = MaterialTheme.typography.labelSmall.tabular(), color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            actions()
        },
    ) {
        Crossfade(selected, animationSpec = tween(180, easing = EaseOutStrong), label = "output") { shown ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { content(shown) }
        }
    }
}

/** 可选中复制的正文。 */
@Composable
internal fun BodyText(text: String) {
    SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall) }
}

/** 改动标记的颜色：增绿、删红、改蓝、保留灰。 */
@Composable
private fun markColor(mark: StepChanges.Mark): Color = when (mark) {
    StepChanges.Mark.ADD -> LocalTones.current.good
    StepChanges.Mark.DROP -> MaterialTheme.colorScheme.error
    StepChanges.Mark.EDIT -> MaterialTheme.colorScheme.primary
    StepChanges.Mark.KEEP -> LocalTones.current.faint
}

/** 一条改动：标记、动作、名字，理由小字；短字段写「前 → 后」，长字段按行对照。 */
@Composable
internal fun ChangeItem(change: StepChanges.Change) {
    val tones = LocalTones.current
    Block {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(change.mark.sign + " " + change.word, style = MaterialTheme.typography.labelMedium, color = markColor(change.mark))
            Text(change.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
        }
        change.reason.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = tones.faint) }
        change.fields.forEach { field ->
            if (field.long) {
                if (field.label.isNotEmpty()) Text(field.label, style = MaterialTheme.typography.labelSmall, color = tones.faint, modifier = Modifier.padding(top = 2.dp))
                Diff(field.before, field.after)
            } else Row {
                Text(field.label, style = MaterialTheme.typography.labelSmall, color = tones.faint, modifier = Modifier.padding(end = 6.dp))
                SelectionContainer {
                    Text(if (field.before.isEmpty()) field.after else "${field.before} → ${field.after}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** 两段文字按行对照：加的绿、删的红、没变的灰，中间省略处给「…」。原来是空的就整段当新增。 */
@Composable
internal fun Diff(before: String, after: String, context: Int = 1) {
    val lines = remember(before, after) {
        if (before.isEmpty()) after.lines().map { TextDiff.Line(TextDiff.Kind.ADDED, it) }
        else TextDiff.hunks(TextDiff.lines(before, after), context)
    }
    DiffLines(lines)
}

@Composable
internal fun DiffLines(lines: List<TextDiff.Line?>) {
    val tones = LocalTones.current
    val removed = MaterialTheme.colorScheme.error
    SelectionContainer {
        Column {
            lines.forEach { line ->
                val style = MaterialTheme.typography.bodySmall
                when (line?.kind) {
                    null -> Text("…", style = style, color = tones.faint)
                    TextDiff.Kind.SAME -> Text("  " + line.text, style = style, color = tones.faint)
                    TextDiff.Kind.ADDED -> Text("+ " + line.text, style = style, color = tones.good)
                    TextDiff.Kind.REMOVED -> Text("− " + line.text, style = style, color = removed)
                }
            }
        }
    }
}

/** 一项检查：没过的红叉加原因，过了的灰勾；[advice] 是灰色建议：灰横线，原因也是淡色。 */
@Composable
internal fun CheckItem(pass: Boolean, title: String, note: String, advice: Boolean = false) {
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth()) {
        Icon(
            when {
                advice -> Icons.Filled.Remove
                pass -> Icons.Filled.Check
                else -> Icons.Outlined.Close
            },
            contentDescription = when {
                advice -> "建议"
                pass -> "通过"
                else -> "未过"
            },
            tint = if (pass || advice) tones.faint else scheme.error, modifier = Modifier.padding(top = 2.dp).size(14.dp),
        )
        Column(Modifier.padding(start = 6.dp)) {
            Text(if (advice) "建议：$title" else title, style = MaterialTheme.typography.bodySmall, color = if (pass && !advice) tones.faint else scheme.onSurface)
            if (advice && note.isNotBlank()) Text(note, style = MaterialTheme.typography.labelSmall, color = tones.faint)
            else if (!pass && note.isNotBlank()) Text(note, style = MaterialTheme.typography.labelSmall, color = scheme.error)
        }
    }
}

/** 弹层里的一块：灰底圆角；[title] 是第一行小标题。 */
@Composable
internal fun Block(title: String? = null, titleColor: Color = Color.Unspecified, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(Radius.sm).background(LocalTones.current.raised).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        title?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = titleColor) }
        content()
    }
}

/** 对话框标题、按钮和内边距的高度：正文限高时从弹层上限里扣掉。 */
private val DIALOG_CHROME = 200.dp

/** 对话框正文：竖排，[scroll] 时限高可滚（整个对话框不超过 2/3 屏）。 */
@Composable
internal fun DialogBody(scroll: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val max = minOf(480.dp, rememberSheetCap() - DIALOG_CHROME)
    Column(
        if (scroll) Modifier.heightIn(max = max).verticalScroll(rememberScrollState()) else Modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
    )
}
/** 分组里展开的正文、行下面的状态字的内边距，和行文字左边对齐。 */
internal val RowTextPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)

/** 行尾开关：行本身点开详情、开关单独管启用时用。不撑 48dp 触控区，行高和其他行一致。 */
@Composable
internal fun TrailingSwitch(checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Switch(checked, onChange, enabled = enabled, modifier = Modifier.padding(end = 10.dp))
    }
}

/** 占位块（内容还没出来、或没做成）的高度：和一张插图的常见高度差不多，换成图时不会大跳。 */
internal val PlaceholderHeight = 160.dp

/** 内容还没出来时的占位：浅灰圆角块，中间小转圈加一行灰字。 */
@Composable
internal fun PendingBlock(label: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().height(PlaceholderHeight).clip(Radius.lg).background(LocalTones.current.raised),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
        Faint(label, Modifier.padding(start = 8.dp))
    }
}

/** 没做成的占位：同样大小，标题、错误原文，右下角「重试」（可选「删除」）。 */
@Composable
internal fun FailedBlock(title: String, error: String, onRetry: () -> Unit, modifier: Modifier = Modifier, onDelete: (() -> Unit)? = null) {
    val ink = MaterialTheme.colorScheme.onErrorContainer
    Column(
        modifier.fillMaxWidth().heightIn(min = PlaceholderHeight).clip(Radius.lg).background(MaterialTheme.colorScheme.errorContainer).padding(RowTextPadding),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = ink)
        if (error.isNotBlank()) Text(error, style = MaterialTheme.typography.bodySmall, color = ink, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Row(Modifier.align(Alignment.End)) {
            if (onDelete != null) TextButton(onClick = onDelete) { Text("删除") }
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}

/**
 * 默认收起的只读内容：[header] 那一行末尾放 [label] 开关，点开在下面展开，
 * 最多占屏幕 2/3 高、内部滚动。[available] 为 false 时只显示 [header]（开关先藏着，行的位置不变）。
 */
@Composable
internal fun Collapsible(
    label: String,
    modifier: Modifier = Modifier,
    available: Boolean = true,
    header: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 2 / 3).dp
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            header()
            if (available) TextButton(onClick = { open = !open }) { Text(if (open) "收起" else label) }
        }
        if (available && open) {
            Column(
                Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .heightIn(max = max)
                    .clip(Radius.md)
                    .background(LocalTones.current.raised)
                    .verticalScroll(androidx.compose.foundation.rememberScrollState())
                    .padding(RowTextPadding),
                content = content,
            )
        }
    }
}


/** 世界书条目的灯：[blue] 为真是蓝灯（常驻），否则绿灯（关键词触发）。条目行和表格条目共用。 */
@Composable
internal fun Lamp(blue: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).clip(CircleShape).background(if (blue) MaterialTheme.colorScheme.primary else LocalTones.current.good))
}
