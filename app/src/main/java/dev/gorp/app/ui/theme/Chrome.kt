package dev.gorp.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 页眉的起首标记：一小段墨蓝横线，压在标题左上。
 *
 * 全 App 只有这一个纯装饰元素，作用是给每页一个「这是新的一章」的落点。宽度固定 18dp，
 * 不跟着标题走——它是一条印记，不是一个下划线。
 */
@Composable
fun ChapterMark(modifier: Modifier = Modifier, width: Dp = 18.dp, color: Color = MaterialTheme.colorScheme.primary) {
    Box(modifier.width(width).height(3.dp).clip(CircleShape).background(color))
}

/**
 * 页面顶栏：起首标记 + 衬线大标题 + 可选的一行小字，右侧放当前页的操作。
 *
 * 和 Material 默认顶栏的区别：标题靠左、用衬线、字号到 24（顶栏不是标签栏，它承担整页的语气）；
 * 上方压一条 2dp 的墨蓝短线；返回只有一颗箭头，全 App 同一个样子。
 * 高度不写死，靠 heightIn(min = 64) 兜底——有副标题时自然高一点，没有时也不塌。
 */
@Composable
fun PageHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val tones = LocalTones.current
    val inset = if (leading != null || onBack != null) 4.dp else 20.dp
    Column(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = inset, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                leading != null -> leading()
                onBack != null -> IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = LocalContentColor.current)
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = if (leading != null || onBack != null) 6.dp else 0.dp, end = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.headlineSmall.tight(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // 手写批注：赭红、略向上歪，贴在标题后面，不另占一行。
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = Hand, fontSize = 13.sp),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 3.dp).graphicsLayer { rotationZ = -3f },
                        )
                    }
                }
            }
            actions()
        }
    }
}

/**
 * 分节标签：一行疏排小字 + 一条拖到右缘的发丝引线。
 *
 * 引线是参照书籍目录做的：标签不是「标题」，是给下面那一组内容挂的书眉，靠线把视线带过去，
 * 不靠字号或色块压。数字跟在后面，用等宽数字对齐。
 */
@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
    indent: Dp = 20.dp,
    rule: Boolean = true,
) {
    val tones = LocalTones.current
    Row(
        modifier.fillMaxWidth().padding(start = indent, end = 20.dp, top = 22.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall.copy(fontFamily = Hand, fontWeight = FontWeight.Normal, fontSize = 15.sp),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.graphicsLayer { rotationZ = -1f; transformOrigin = TransformOrigin(0f, 0.5f) }.padding(horizontal = 3.dp),
        )
        if (count != null) {
            Text(count.toString(), style = MaterialTheme.typography.labelSmall.tabular(), color = tones.faint)
        }
        if (rule) {
            // 虚线引线：4dp 实 4dp 空。
            val dash = tones.faint.copy(alpha = 0.6f)
            Box(
                Modifier.weight(1f).height(1.dp).drawBehind {
                    drawLine(dash, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
                },
            )
        }
    }
}

/** 一条发丝分隔线。列表里代替卡片之间的空隙，靠线分栏是版面而不是留白。 */
@Composable
fun Hairline(modifier: Modifier = Modifier, start: Dp = 0.dp) {
    Box(modifier.fillMaxWidth().padding(start = start).height(1.dp).background(LocalTones.current.rule))
}

/**
 * 贴着输入框的小图标键（清空、关闭）：热区按 48dp 给，图标只画 [iconSize]。
 *
 * 不给 Icon 直接挂 clickable——18dp 的图标就是 18dp 的命中面，手指按空一半。
 * 也不给 IconButton：它自带 48dp 内边距，塞进 48dp 高的搜索框里会把框撑高。
 * 这里热区是方的 48×48，图标居中，视觉尺寸和原来一样。
 */
@Composable
fun IconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalTones.current.faint,
    iconSize: Dp = 18.dp,
) {
    Box(
        modifier.size(MinTouchTarget).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(iconSize))
    }
}

/** Android 最小触控热区。图标键、步进器、发送键都按它兜底。 */
val MinTouchTarget = 48.dp

/**
 * 横向滚动的标签条：切换同一层的内容（记录表、产出阶段）。
 *
 * 这类切换以前一律用 FilterChip。但 chip 的语气是「从一堆里筛出一些」，而这些标签不改变任何值，
 * 只表示「现在看的是哪一页」。这里按书页边的标签做：字变色、底下压一小段墨蓝短线，
 * 选中项不铺底块，横排时不会被读成一排按钮。
 */
@Composable
fun ScrollTabs(items: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val tones = LocalTones.current
    val state = rememberLazyListState()
    // 选中项自动滚进来：从别处切过来时（例如回看某一阶段产出）不用自己横向找。
    LaunchedEffect(selected) {
        if (selected in items.indices) state.animateScrollToItem((selected - 1).coerceAtLeast(0))
    }
    Column(modifier.fillMaxWidth()) {
        LazyRow(Modifier.fillMaxWidth(), state = state, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(items, key = { index, label -> "$index:$label" }) { index, label ->
                val on = index == selected
                // 热区撑到 48dp：标签条是斜着划过来点的，40dp 高的字框经常按空。下划线仍压在下缘贴着分隔线。
                Column(
                    Modifier.clip(Radius.sm).clickable { onSelect(index) }
                        .heightIn(min = MinTouchTarget).padding(horizontal = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (on) MaterialTheme.colorScheme.primary else tones.faint,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 10.dp, bottom = 8.dp),
                    )
                    Box(
                        Modifier.width(18.dp).height(3.dp).clip(CircleShape)
                            .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent),
                    )
                }
            }
        }
        Hairline()
    }
}

/**
 * 空状态：一条起首线、一句标题、可选一行补充、一个出口。
 *
 * 原来各处都是屏幕正中一行灰字（「还没有对话」），读得懂但没法往下走——空状态的重点不是解释为什么空，
 * 是给出第一步。标题沿用页眉的衬线，出口用轮廓胶囊：它是这一页唯一的动作，但不该抢主按钮的语气。
 */
@Composable
fun Blank(
    title: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    secondAction: String? = null,
    onSecondAction: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    val tones = LocalTones.current
    Column(
        // compact：面板里某一页签空着（表格无记录）时用，不画起首线、上下留白减半，不把一整屏撑开。
        modifier.fillMaxWidth().padding(horizontal = if (compact) 24.dp else 40.dp, vertical = if (compact) 24.dp else 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!compact) {
            ChapterMark()
            Spacer(Modifier.height(10.dp))
        }
        Text(title, style = MaterialTheme.typography.bodyLarge.serif().copy(fontSize = 18.sp, lineHeight = 26.sp), textAlign = TextAlign.Center)
        if (!note.isNullOrBlank()) {
            Text(
                note,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = Hand),
                color = tones.faint,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (action != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = onAction,
                shape = Radius.md,
                contentPadding = PaddingValues(horizontal = 18.dp),
                modifier = Modifier.heightIn(min = 40.dp),
            ) { Text(action, style = MaterialTheme.typography.labelLarge) }
        }
        if (secondAction != null && onSecondAction != null) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onSecondAction,
                shape = Radius.md,
                contentPadding = PaddingValues(horizontal = 18.dp),
                modifier = Modifier.heightIn(min = 40.dp),
            ) { Text(secondAction, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/**
 * 页内常驻提示：竖线起头的一行字，右边一个动作。
 *
 * 和 Snackbar 分工：一次性的「已复制」走 Snackbar，一两秒后消失；这里放「不解决就没法用」的状态，
 * 例如模型还没配好——它不该闪一下就没了，得一直待在那儿，直到用户点了右边的出口。
 */
@Composable
fun Notice(
    text: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    warn: Boolean = false,
) {
    val tones = LocalTones.current
    val tint = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Row(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(2.dp).height(14.dp).background(tint))
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 10.dp),
        )
        if (action != null && onAction != null) {
            Text(
                action,
                style = MaterialTheme.typography.labelLarge,
                color = tint,
                maxLines = 1,
                modifier = Modifier.clip(Radius.sm).clickable(onClick = onAction).padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
    Hairline()
}

/**
 * 数字角标：贴在图标或按钮的角上，表示「离开期间又多了几条」。
 *
 * 只做数字，不做小红点：这一页是可数的楼，给出条数比只给存在感有用。
 */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier) {
    if (count <= 0) return
    Text(
        if (count > 99) "99+" else count.toString(),
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
        color = MaterialTheme.colorScheme.onPrimary,
        maxLines = 1,
        modifier = modifier
            .heightIn(min = 16.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

/** 底栏的一项。 */
data class NavItem(val label: String, val icon: ImageVector)

/**
 * 底栏：整页最下面一条固定导航，做成书页下缘的书签。
 *
 * 不用 M3 的 NavigationBar：它 80dp 高、选中态是一块胶囊，跟这套纸墨版面接不上。这里 60dp，
 * 选中项的标记是压在项上方的一小段墨蓝短线（像贴在页边的书签），图标和字跟着变色，没有色块。
 */
@Composable
fun NavBar(
    items: List<NavItem>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tones = LocalTones.current
    Column(modifier.fillMaxWidth().background(tones.raised)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(tones.rule))
        Row(
            Modifier.fillMaxWidth().height(62.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, item ->
                val on = index == selected
                val tint = if (on) MaterialTheme.colorScheme.primary else tones.faint
                val pill by animateColorAsState(if (on) tones.tint else Color.Transparent, tween(Motion.Small, easing = EaseOutStrong), label = "nav-pill")
                val press = remember { MutableInteractionSource() }
                Column(
                    Modifier
                        .weight(1f)
                        .clip(Radius.md)
                        .pressScale(press)
                        .clickable(interactionSource = press, indication = null) { onSelect(index) }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // 选中项的图标后面垫一枚 40x26 的淡赭胶囊。
                    Box(Modifier.width(40.dp).height(26.dp).clip(CircleShape).background(pill), contentAlignment = Alignment.Center) {
                        Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                    }
                    Text(
                        item.label,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal),
                        color = tint,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

/**
 * 确认框：全 App 唯一的一个。删除、清除、放弃改动这类不可撤回的操作先过它。
 *
 * [text] 是问句（「删除「某某」？」），[note] 是可选的一行后果（「连同所有对话一并删除」），
 * [destructive] 时确认键用错误色。确认后自动关闭，调用方不用在 [onConfirm] 里再关一次。
 * 设置页里用的 [dev.gorp.app.ui.settings.Confirm] 转调这里。
 */
@Composable
fun ConfirmDialog(
    text: String,
    action: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    note: String? = null,
    destructive: Boolean = true,
) {
    val tones = LocalTones.current
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        containerColor = tones.raised,
        tonalElevation = 0.dp,
        title = { Text(text, style = MaterialTheme.typography.titleMedium) },
        text = note?.let { { Text(it, style = MaterialTheme.typography.bodyMedium, color = tones.faint) } },
        confirmButton = {
            Button(
                onClick = { onConfirm(); onDismiss() },
                shape = Radius.md,
                colors = if (destructive) ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError) else ButtonDefaults.buttonColors(),
            ) { Text(action) }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss, shape = Radius.md, border = BorderStroke(1.dp, tones.rule)) {
                Text("取消", color = scheme.onSurface)
            }
        },
    )
}

/** 表单没保存就要关时问一句。[dev.gorp.app.ui.settings.EditSheet] 和 [EditPage] 共用，文案只此一份。 */
@Composable
fun DiscardDialog(onDiscard: () -> Unit, onKeep: () -> Unit) {
    ConfirmDialog(DISCARD_TEXT, DISCARD_ACTION, onConfirm = onDiscard, onDismiss = onKeep)
}

const val DISCARD_TEXT = "放弃未保存的改动？"
const val DISCARD_ACTION = "放弃"
