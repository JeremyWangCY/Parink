package dev.gorp.app.ui.settings

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity

import androidx.compose.foundation.layout.heightIn
import dev.gorp.app.ui.theme.GoRPIcons
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextAlign
import dev.gorp.app.ui.theme.ScrollTabs
import dev.gorp.app.ui.theme.tabular
import dev.gorp.app.ui.theme.tracked
import dev.gorp.app.ui.theme.serif
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChipDefaults
import dev.gorp.app.ui.theme.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.alpha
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
import dev.gorp.app.ui.theme.MinTouchTarget
import dev.gorp.app.ui.theme.IconAction
import dev.gorp.app.ui.theme.Radius
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.gorp.app.chat.TextDiff
import dev.gorp.app.ui.theme.EaseOutStrong
import dev.gorp.app.ui.theme.FoldIn
import dev.gorp.app.ui.theme.FoldOut
import dev.gorp.app.ui.theme.Motion
import dev.gorp.app.ui.theme.pressScale
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.focus.onFocusChanged
import dev.gorp.app.ui.theme.softShadow
import dev.gorp.app.ui.theme.accentButton
import dev.gorp.app.ui.theme.ConfirmDialog
import dev.gorp.app.ui.theme.CountBadge
import dev.gorp.app.ui.theme.DiscardDialog

// 设置页和各个底部面板共用的零件。版式只有两种：清单（上下发丝线夹着一列行）和面板（标题 + 内容 + 按钮条）。
//
// 弹层怎么选（全 App 一个规矩，新代码照这个来）：
// - 确认不可撤回的操作 → [Confirm]（或 theme 里的 ConfirmDialog），不手写 AlertDialog。
// - 选一项、短表单（两三个字段）、单条详情、四格工具箱 → [BottomSheet]；有输入要保存的用 [EditSheet]。
// - 长列表、长文本、要读很久或要编辑多行的 → theme 里的 ContentPage；要保存的用 EditPage。
// - 一次性结果（已复制、已保存、导出失败）→ Feedback.show / Feedback.failure，不用 Toast。
// - 不解决就没法用的常驻状态（模型未配置）→ Notice；空列表 → Blank。

/**
 * 分组：不再是灰底圆角盒子，而是上下各一条发丝线夹住的一列行。
 *
 * 灰盒子是「卡片式设置页」的默认做法，十几组叠在一屏上会变成一堆肥皂块；改成通栏 + 分隔线之后，
 * 整页读起来是一张连续的清单，也才有地方把行高压到 52。
 */
@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    // 一张纸：圆角 16、软阴影，行与行之间一条发丝线。上下各 8：两组之间自动隔出 16dp。
    Column(
        modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth()
            .softShadow(Radius.lg)
            .clip(Radius.lg)
            .background(LocalTones.current.raised)
            .padding(horizontal = 14.dp),
        content = content,
    )
}

/** 组内的发丝线。 */
@Composable
private fun Rule() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(LocalTones.current.rule))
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
    // 行内控件比 36dp 高时（步进器要 48dp 热区）由调用方压上下内边距，行高仍是 54。
    verticalPad: Dp = 9.dp,
    // 分隔线缩进：默认从文字起点画（有 leading 时 60dp）；前导只是小圆点之类时按 60dp 会和别的行对不齐，由调用方指定。
    ruleInset: Dp? = null,
    onClick: (() -> Unit)? = null,
    // 关着的条目：文字置灰但仍可见、可再打开（开关在 trailing 里，不受影响）。
    dim: Boolean = false,
) {
    val tones = LocalTones.current
    if (!first) Box(Modifier.fillMaxWidth().padding(start = ruleInset ?: if (leading != null) 60.dp else 0.dp).height(1.dp).background(tones.rule))
    Row(
        modifier.fillMaxWidth().heightIn(min = 54.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 0.dp, end = if (trailing != null) 2.dp else 0.dp, top = verticalPad, bottom = verticalPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.size(14.dp))
        }
        Column(Modifier.weight(1f).then(if (dim) Modifier.alpha(DimAlpha) else Modifier)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                badge?.invoke()
            }
            // 副标题两行：写作页每条 Skill 的说明是一句话，一行装不下就全变成「…」，占着位置又读不出信息。
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.dp))
        }
        trailing?.invoke(this)
    }
}

/** 关着的条目文字的透明度。 */
private const val DimAlpha = 0.45f

/** 首字标：服务商、插件、Skill 的前导。不用色块，就是一枚墨蓝线稿或一个衬线首字。 */
@Composable
internal fun Monogram(text: String, icon: ImageVector? = null) {
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        if (icon != null) Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
        else Text(text.take(1), style = MaterialTheme.typography.titleSmall.serif(), color = MaterialTheme.colorScheme.primary)
    }
}

/** 默认项的勾：实心勾是默认，空心圈点一下设为默认。 */
@Composable
internal fun DefaultMark(selected: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        if (selected) Icon(GoRPIcons.CheckCircle, contentDescription = "默认", tint = MaterialTheme.colorScheme.primary)
        else Icon(GoRPIcons.Circle, contentDescription = "设为默认", tint = LocalTones.current.faint)
    }
}

/** 小方标：内置、未填 Key 之类。方角是为了和胶囊按钮区分开，一眼看出它不是可点的。 */
@Composable
internal fun Tag(text: String, warn: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text,
        style = MaterialTheme.typography.labelSmall.tracked(0.06f),
        color = if (warn) scheme.onErrorContainer else scheme.primary,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (warn) scheme.errorContainer else LocalTones.current.tint)
            .padding(horizontal = 8.dp, vertical = 1.dp),
    )
}

/**
 * 行内分段控件：几个互斥选项压成一小条，塞在某一行的右端。
 *
 * 三个并排的大卡片要 76dp，还要自己一块底色；同样的事用一条 26dp 的控件就能表达，
 * 而且和左边的标题在同一行，读起来是「这个设置现在是哪个值」，不是「这里有三张卡」。
 */
@Composable
internal fun <T> InlineSegments(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fill: Boolean = false,
) {
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.clip(Radius.md).background(tones.page).border(1.dp, tones.rule, Radius.md).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { (value, label) ->
            val on = value == selected
            // 选中块淡进去而不是「啪」地换位置：两个值之间来回点时能看出墨迹是从哪一块挪到哪一块的。
            val block by animateColorAsState(if (on) scheme.primary else Color.Transparent, tween(Motion.Small, easing = EaseOutStrong), label = "segment-block")
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = when {
                    !enabled -> tones.faint.copy(alpha = 0.6f)
                    on -> scheme.onPrimary
                    else -> tones.faint
                },
                maxLines = 1,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .then(if (fill) Modifier.weight(1f) else Modifier)
                    .clip(RoundedCornerShape(9.dp))
                    // 选中块在禁用时也留着：整条变灰已经说明改不了，再抹掉底块就看不出当前是哪个值。
                    .background(block)
                    // selectable + Tab：读屏能读出哪一段是选中的（原来只是可点的字）。
                    .selectable(selected = on, enabled = enabled, role = Role.Tab) { onSelect(value) }
                    // 均分整行时分段只分到四分之一宽，内边距跟着收窄，否则四字标签会被裁掉末尾。
                    .padding(horizontal = if (fill) 6.dp else 9.dp, vertical = 5.dp),
            )
        }
    }
}

/**
 * 分段行：互斥、选项少、标签短的值。
 *
 * 这类值原来是下拉菜单——点一下打开、再点一下选，换一次要两次点击，而且看不到「还有别的什么」。
 * 2–3 项能塞进行右端就塞进去，一次点到、当前值有底块标出来；塞不下（4 项以上或标签长）
 * 就把分段换到标题下方占满整行，免得把标题挤成省略号。调用方只写一次，形状由控件自己定。
 */
@Composable
internal fun <T> SegmentRow(
    title: String,
    selected: T,
    options: List<Pair<T, String>>,
    first: Boolean = false,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    // 12sp 中文按 12dp 一字估宽，再加每项 18dp 内边距；超过行右端能给的 168dp 就换行。
    val inline = options.size <= 3 && options.sumOf { it.second.length * 12 + 18 } <= 168
    if (inline) {
        GroupRow(
            title, first = first,
            trailing = {
                InlineSegments(options, selected, onSelect, enabled = enabled, modifier = Modifier.padding(end = 12.dp))
            },
        )
    } else {
        Column {
            GroupRow(title, first = first, onClick = null)
            InlineSegments(
                options, selected, onSelect, enabled = enabled, fill = true,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
        }
    }
}

/**
 * 全 App 的开关。
 *
 * M3 默认「关」状态的轨道是 surfaceContainerHighest，在纸色页面上几乎和背景同色，
 * 一列关着的开关看起来像几块空白。这里改成发丝线色加一圈淡边，关着也看得出是个开关。
 */
@Composable
internal fun GorpSwitch(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val tones = LocalTones.current
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        enabled = enabled,
        colors = androidx.compose.material3.SwitchDefaults.colors(
            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
            checkedTrackColor = MaterialTheme.colorScheme.primary,
            uncheckedThumbColor = Color.White,
            uncheckedTrackColor = tones.rule,
            uncheckedBorderColor = tones.faint.copy(alpha = 0.55f),
            disabledUncheckedTrackColor = tones.rule.copy(alpha = 0.6f),
        ),
        modifier = modifier,
    )
}

/**
 * 展开行：点一下在下方露出只读原文或一段可选输入。
 *
 * 这种「可开可关、但关着不代表某个值为假」的入口原来用 FilterChip 表示，
 * 在表单里会被读成筛选项。改用一行标题加箭头：箭头朝下是收起，朝上是展开。
 */
@Composable
internal fun RevealRow(
    title: String,
    open: Boolean,
    first: Boolean = false,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    val tones = LocalTones.current
    GroupRow(
        title, first = first,
        leading = icon?.let { { Monogram("", it) } },
        trailing = {
            Icon(
                if (open) GoRPIcons.ChevronUp else GoRPIcons.ChevronDown,
                contentDescription = null, tint = tones.faint,
                modifier = Modifier.padding(end = 12.dp).size(20.dp),
            )
        },
        onClick = onClick,
    )
}

/** 分组末尾的加号行。 */
@Composable
internal fun AddRow(label: String, icon: ImageVector = GoRPIcons.Add, enabled: Boolean = true, first: Boolean = false, onClick: () -> Unit) {
    val tones = LocalTones.current
    val color = if (enabled) MaterialTheme.colorScheme.primary else tones.faint
    if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(tones.rule))
    Row(Modifier.fillMaxWidth().clickable(enabled, onClick = onClick).padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        // 图标装在 28dp 的格子里，和上面 GroupRow 的 Monogram 同宽——不然加号比上面那列的图标偏左 10dp。
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        }
        Text(label, style = MaterialTheme.typography.labelLarge, color = color, modifier = Modifier.padding(start = 14.dp))
    }
}

/** 面板底部：左边删除，右边取消和保存两颗胶囊。 */
@Composable
internal fun SheetActions(
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    saveEnabled: Boolean = true,
    saveLabel: String = "保存",
    onDelete: (() -> Unit)? = null,
    // 事情已经办完时（比如导出成功）「取消」不再准确，调用方可以改成「完成」；默认还是「取消」，别的弹层不受影响。
    dismissLabel: String = "取消",
) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onDelete != null) {
            IconButton(onClick = onDelete) { Icon(GoRPIcons.Trash, contentDescription = "删除", tint = MaterialTheme.colorScheme.error) }
        }
        Spacer(Modifier.weight(1f))
        OutlinedButton(onClick = onDismiss, shape = Radius.md) { Text(dismissLabel) }
        Button(onClick = onSave, enabled = saveEnabled, shape = Radius.md, colors = accentButton()) { Text(saveLabel) }
    }
}

/**
 * 删除之类不可撤回的操作前确认。[note] 是一行后果说明（「连同所有对话一并删除」），没有就不写；
 * 不是破坏性的确认（「恢复原文？」）把 [destructive] 设成 false。实现在 [ConfirmDialog]。
 */
@Composable
internal fun Confirm(
    text: String,
    action: String = "删除",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    note: String? = null,
    destructive: Boolean = true,
) {
    ConfirmDialog(text, action, onConfirm, onDismiss, note = note, destructive = destructive)
}

/**
 * 带输入、要保存的底部面板：[dirty] 为 true 时下滑、点遮罩、返回键都先问「放弃未保存的改动？」。
 *
 * 草稿由调用方自己记（`dirty = draft != saved`），面板底部照旧放 [SheetActions]；保存后调用方关面板。
 * 长文本、多行编辑用 theme 里的 EditPage。
 */
@Composable
internal fun EditSheet(
    dirty: Boolean,
    onDismiss: () -> Unit,
    containerColor: Color = LocalTones.current.page,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 转屏、进程重建后确认框要还在：草稿靠调用方保存，问话状态也得跟着存。
    var asking by rememberSaveable { mutableStateOf(false) }
    val latest by rememberUpdatedState(dirty)
    BottomSheet(
        onDismiss = onDismiss,
        containerColor = containerColor,
        confirmDismiss = { if (latest) { asking = true; false } else true },
        content = content,
    )
    if (asking) DiscardDialog(onDiscard = onDismiss, onKeep = { asking = false })
}

/**
 * 浮在内容上的小胶囊：「回到最新」「退出阅读」「回到底部」这类一次性出口。
 * 给了 [text] 是带字的胶囊；没给是 40dp 的圆钮，[badge] 大于 0 时右上角挂个数。
 */
@Composable
internal fun FloatingPill(
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    contentDescription: String? = text,
    badge: Int = 0,
) {
    val colors = MaterialTheme.colorScheme
    val elevation = FloatingActionButtonDefaults.elevation(4.dp, 4.dp, 4.dp, 4.dp)
    if (text != null) {
        ExtendedFloatingActionButton(
            onClick = onClick,
            containerColor = colors.surface,
            contentColor = colors.onSurface,
            elevation = elevation,
            modifier = modifier,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 8.dp))
        }
    } else {
        Box(modifier) {
            SmallFloatingActionButton(
                onClick = onClick,
                shape = CircleShape,
                containerColor = colors.surface,
                contentColor = colors.onSurface,
                elevation = elevation,
            ) { Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(18.dp)) }
            CountBadge(badge, Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-6).dp))
        }
    }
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
        shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
        colors = TextFieldDefaults.colors(
            // 带点褐的半透明底，落在纸上、卡片上都看得出；聚焦时换成强调淡底，下划线变强调色。
            focusedContainerColor = tones.tint,
            unfocusedContainerColor = tones.faint.copy(alpha = 0.10f),
            disabledContainerColor = tones.faint.copy(alpha = 0.06f),
            focusedIndicatorColor = MaterialTheme.colorScheme.primary,
            unfocusedIndicatorColor = tones.faint,
            disabledIndicatorColor = Color.Transparent,
            unfocusedLabelColor = tones.faint,
        ),
    )
}

/** 胶囊搜索框。 */
@Composable
internal fun SearchBox(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    val tones = LocalTones.current
    var focused by remember { mutableStateOf(false) }
    val edge by animateColorAsState(if (focused) tones.faint else tones.rule, tween(Motion.Small, easing = EaseOutStrong), label = "search-edge")
    val box = RoundedCornerShape(14.dp)
    Row(
        // 尾端的清空键自己带 48dp 热区，所以右侧只留 4dp：框高仍由 heightIn 兜在 48，不会被撑高。
        // 聚焦：只是边线变深，没有光晕。
        modifier.fillMaxWidth()
            .heightIn(min = MinTouchTarget).clip(box).background(tones.raised).border(1.dp, edge, box).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(GoRPIcons.Search, contentDescription = null, tint = tones.faint, modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f).padding(start = 10.dp)) {
            if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyMedium, color = tones.faint)
            BasicTextField(
                value, onChange, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
            )
        }
        if (value.isNotEmpty()) IconAction(GoRPIcons.Close, "清空", { onChange("") }, tint = tones.faint)
    }
}

/** 面板内容的标准内边距。 */
// 顶部留 10dp：面板第一个控件若是色块分段（模型类型、激活方式），贴着 sheet 圆角会被裁掉上沿。
internal val SheetPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp)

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
    var open by rememberSaveable { mutableStateOf(false) }
    val tones = LocalTones.current
    val value = options.firstOrNull { it.first == selected }?.second ?: options.firstOrNull()?.second.orEmpty()
    // 选项多了换成带搜索的面板；少的仍是下拉菜单。
    if (open && needsSearch(options.size)) SearchablePicker(
        options = options.map { PickerOption(it.first, it.second) },
        selected = selected,
        onSelect = { onSelect(it); open = false },
        onDismiss = { open = false },
        hint = "搜索$title",
    )
    Box {
        GroupRow(
            title, first = first, leading = leading,
            onClick = if (enabled) ({ open = true }) else null,
            trailing = {
                Text(value, style = MaterialTheme.typography.bodyMedium, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
                Icon(GoRPIcons.ChevronRight, contentDescription = null, tint = if (enabled) tones.faint else tones.rule, modifier = Modifier.padding(start = 2.dp, end = 6.dp))
            },
        )
        Box(Modifier.align(Alignment.TopEnd).padding(end = 6.dp)) {
            DropdownMenu(open && !needsSearch(options.size), { open = false }) {
                options.forEach { (key, text) ->
                    DropdownMenuItem(
                        text = { Text(text, style = MaterialTheme.typography.bodyLarge) },
                        trailingIcon = if (key == selected) ({ Icon(GoRPIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }) else null,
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
                GorpSwitch(checked, onChange, enabled = enabled, modifier = Modifier.padding(end = 10.dp))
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
        // 热区 48，胶囊只画 36：上下各留 6dp 透明带，行高和别的行一样是 54。
        verticalPad = 3.dp,
        trailing = {
            Box(Modifier.width(MinTouchTarget * 2 + 52.dp).height(MinTouchTarget)) {
                Box(
                    Modifier.align(Alignment.Center).fillMaxWidth().height(36.dp)
                        .clip(RoundedCornerShape(6.dp)).background(tones.rule.copy(alpha = 0.45f)),
                )
                Row(Modifier.matchParentSize(), verticalAlignment = Alignment.CenterVertically) {
                    StepKey(GoRPIcons.Minus, "减少", canMinus, onMinus)
                    Text(value, style = MaterialTheme.typography.bodyMedium.tabular(), modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                    StepKey(GoRPIcons.Add, "增加", canPlus, onPlus)
                }
            }
            Spacer(Modifier.width(10.dp))
        },
    )
}

/** 步进器的一端：48dp 见方的热区，图标 18dp。 */
@Composable
private fun StepKey(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.width(MinTouchTarget).fillMaxHeight().clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = LocalContentColor.current.copy(alpha = if (enabled) 1f else 0.38f),
            modifier = Modifier.size(18.dp),
        )
    }
}

/** 进下一层的行：右边灰字摘要加 ›。 */
@Composable
internal fun NavRow(title: String, value: String? = null, first: Boolean = false, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val tones = LocalTones.current
    GroupRow(
        title, first = first, leading = leading, onClick = onClick,
        trailing = {
            if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
            Icon(GoRPIcons.ChevronRight, contentDescription = null, tint = tones.faint, modifier = Modifier.padding(start = 2.dp, end = 6.dp))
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
            val color by animateColorAsState(progressColor(state), tween(Motion.Small, easing = EaseOutStrong), label = "segment")
            Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(color))
        }
    }
}

/**
 * 一步的小格子：状态图标、名字、[detail] 跟在名字后面，[note] 小字在下一行。
 * [note] 收起时最多两行（一行时用量和问题数常被截掉一半），[expanded] 的格子占满一行、[note] 最多三行，失败时标红。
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
                    Progress.FAILED -> Icon(GoRPIcons.AlertCircle, contentDescription = "失败", tint = scheme.error, modifier = Modifier.size(16.dp))
                    Progress.DONE -> Icon(GoRPIcons.CheckCircle, contentDescription = "完成", tint = scheme.primary, modifier = Modifier.size(16.dp))
                    Progress.IDLE -> Icon(GoRPIcons.Circle, contentDescription = null, tint = tones.rule, modifier = Modifier.size(12.dp))
                }
            }
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
            detail?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp)) }
        }
        note?.let {
            Text(
                it, style = MaterialTheme.typography.labelSmall.tabular(), color = if (expanded && state == Progress.FAILED) scheme.error else tones.faint,
                maxLines = if (expanded) 3 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 22.dp),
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
 * 限高的底部面板：内容短就矮、贴底；内容长就往上长到状态栏下留一截遮罩（[rememberSheetCap]，导航栏也算在内）。[header] 固定在顶上，
 * [bar] 是固定在底部的一行操作，中间的 [content] 超出时在面板内滚动，内容短就矮。高度和滑动规则见 [BottomSheet]。
 */
@Composable
internal fun CappedSheet(
    onDismiss: () -> Unit,
    header: (@Composable ColumnScope.() -> Unit)? = null,
    bar: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    BottomSheet(onDismiss) {
        CompactSheetScope { compact ->
            Column(Modifier.padding(horizontal = 16.dp)) {
                header?.invoke(this)
                // 紧凑（横屏加键盘）：底栏进滚动区跟着滚，滚动区拿全部剩余高度；标题行（header）始终固定在顶上。
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    content()
                    if (compact) ActionBar(content = bar)
                }
                if (!compact) ActionBar(content = bar)
            }
        }
    }
}

/** 面板里能用的高度低于这个数，就算「紧凑」：固定底栏改放进滚动区（见 [CompactSheetScope]）。 */
internal val CompactSheetHeight = 300.dp

/**
 * 面板高度太小（横屏加软键盘时只剩一条缝）时，[content] 收到 true。固定在底部的操作栏照旧占高，中间的滚动区就被压到几乎没有，
 * 输入框和下拉都看不见，只剩底栏；紧凑时调用方把底栏放进滚动区跟着滚，滚动区拿全部剩余高度，标题行仍钉在顶上。
 *
 * 判断同时看两个数：面板自己拿到的高度（面板已按键盘缩短时）、和 [WindowInsets.ime] 扣掉之后剩的高度
 * （面板没缩、只由内容自己让键盘时），任一低于 [CompactSheetHeight] 就是紧凑。竖屏键盘开着剩得多，不受影响。
 */
@Composable
internal fun CompactSheetScope(content: @Composable (compact: Boolean) -> Unit) {
    val ime = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        content(maxHeight < CompactSheetHeight || (ime > 0.dp && maxHeight - ime < CompactSheetHeight))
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
    Button(onClick = onClick, enabled = enabled, shape = Radius.md, colors = accentButton()) { Text(text) }
}

/** 底部操作栏的次要按钮：文字。 */
@Composable
internal fun SecondaryAction(text: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp)) {
        // 禁用时不盖颜色：TextButton 自己会把文字变灰。显式写红色会盖过它，禁用的「清空」仍是红的，点了没反应也看不出为什么。
        Text(text, color = if (danger && enabled) MaterialTheme.colorScheme.error else Color.Unspecified)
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
            IconButton(onClick = { open = true }) { Icon(GoRPIcons.More, contentDescription = "更多", tint = tones.faint) }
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

/**
 * 行尾的「更多」：删除这类破坏性操作收在这里、标红，不和单选圈、开关挨着摆在行上。
 */
@Composable
internal fun RowMenu(items: List<MenuItem>, description: String = "更多") {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(GoRPIcons.More, contentDescription = description, tint = LocalTones.current.faint) }
        DropdownMenu(open, { open = false }) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = { Text(item.label, color = if (item.danger) MaterialTheme.colorScheme.error else Color.Unspecified) },
                    onClick = { open = false; item.onClick() },
                )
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
 * 底部左边小字 [footnote]、右边 [actions]。和初始化面板一样用 [CappedSheet] 的高度规则，内容短就矮。
 */
@Composable
internal fun <T> OutputSheet(
    tabs: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, tabsEnabled: Boolean,
    summary: String?, footnote: String, onDismiss: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.(T) -> Unit,
) {
    val tones = LocalTones.current
    CappedSheet(
        onDismiss,
        header = {
            ScrollTabs(
                items = tabs.map(label),
                selected = tabs.indexOf(selected).coerceAtLeast(0),
                // 生成中只允许看当前阶段，和原来 chip 的 enabled 规则一致。
                onSelect = { index -> tabs.getOrNull(index)?.takeIf { tabsEnabled || it == selected }?.let(onSelect) },
            )
            summary?.takeIf(String::isNotEmpty)?.let {
                Text(it, style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.primary, maxLines = 2, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
            }
        },
        bar = {
            Text(footnote, style = MaterialTheme.typography.labelSmall.tabular(), color = tones.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            actions()
        },
    ) {
        Crossfade(selected, animationSpec = tween(Motion.Small, easing = EaseOutStrong), label = "output") { shown ->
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
                advice -> GoRPIcons.Minus
                pass -> GoRPIcons.Check
                else -> GoRPIcons.Close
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

/**
 * 对话框正文的上限：对话框是拿主意用的，正文过了约 480dp 就该挪进底部面板，所以不跟着弹层放宽；
 * 矮窗口（横屏、分屏）里再按弹层上限扣掉标题和按钮，整个对话框不顶到状态栏。
 */
private val DIALOG_BODY_MAX = 480.dp

/** 对话框正文：竖排，[scroll] 时限高可滚（见 [DIALOG_BODY_MAX]）。 */
@Composable
internal fun DialogBody(scroll: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val max = minOf(DIALOG_BODY_MAX, rememberSheetCap() - DIALOG_CHROME)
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
        GorpSwitch(checked, onChange, enabled = enabled, modifier = Modifier.padding(end = 10.dp))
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
internal fun FailedBlock(title: String, error: String, onRetry: () -> Unit, modifier: Modifier = Modifier, onDelete: (() -> Unit)? = null, detail: String = "") {
    val ink = MaterialTheme.colorScheme.onErrorContainer
    var open by rememberSaveable { mutableStateOf(false) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    Column(
        modifier.fillMaxWidth().heightIn(min = PlaceholderHeight).clip(Radius.lg).background(MaterialTheme.colorScheme.errorContainer).padding(RowTextPadding),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = ink)
        if (error.isNotBlank()) Text(error, style = MaterialTheme.typography.bodySmall, color = ink, maxLines = if (open) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
        // 详情：失败环节、试过的每个地址和结果、等待时间、服务返回摘要；已脱敏，可一键复制。
        if (open && detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = ink, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.align(Alignment.End)) {
            if (detail.isNotBlank()) {
                if (open) TextButton(onClick = {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(detail))
                    dev.gorp.app.ui.theme.Feedback.show("已复制")
                }) { Text("复制") }
                TextButton(onClick = { open = !open }) { Text(if (open) "收起" else "详情") }
            }
            if (onDelete != null) TextButton(onClick = onDelete) { Text("删除") }
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}

/**
 * 默认收起的只读内容：[header] 那一行末尾放 [label] 开关，点开在下面展开，
 * 最多半屏高、内部滚动（它常嵌在会滚的面板里，再高外层就难滚了）。[available] 为 false 时只显示 [header]（开关先藏着，行的位置不变）。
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
    val max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp / 2).dp
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            header()
            if (available) TextButton(onClick = { open = !open }) { Text(if (open) "收起" else label) }
        }
        AnimatedVisibility(available && open, enter = FoldIn, exit = FoldOut) {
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


/** 世界书条目的灯：[blue] 为真是蓝灯（常驻），否则绿灯（关键词触发），[enabled] 为假时是空心圈（关闭）。
 *  条目行和表格条目共用。颜色之外补一条读屏语义（P0：不能只靠颜色表达状态），可见文字由列表副标题承担。 */
@Composable
internal fun Lamp(blue: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val tones = LocalTones.current
    val label = when {
        !enabled -> "已关闭"
        blue -> "蓝灯，常驻条目"
        else -> "绿灯，关键词触发"
    }
    val fill = when {
        !enabled -> Modifier.border(1.dp, tones.faint, CircleShape)
        blue -> Modifier.background(MaterialTheme.colorScheme.primary)
        else -> Modifier.background(tones.good)
    }
    // 形状也分：常驻是圆、触发是方，色弱分不清蓝绿时靠形状认。
    Box(modifier.size(8.dp).clip(if (blue) CircleShape else RoundedCornerShape(1.5.dp)).then(fill).semantics { contentDescription = label })
}
