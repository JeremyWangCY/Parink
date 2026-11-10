package dev.gorp.app.ui.theme

import android.view.ViewParent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.setValue
import androidx.compose.ui.composed
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 全 App 共用的「内容型整页」：提示词检查器、正文检索、评审对照、变量与表格、用量明细等
 * 需要读很多行 / 滚很久的面板统一走这里，不再各自开一个带拖动小横条的底部弹层。
 *
 * 与底部弹层的分工（设计门禁 P0：内容不被误关、返回路径唯一）：
 * - 内容型（长列表、长文本、要编辑）→ [ContentPage]，全屏、有标题栏和返回箭头、没有下滑关闭手势。
 * - 轻量操作型（确认、四格工具箱、单条详情、短表单）→ ModalBottomSheet，保留。
 *
 * [content] 交给调用方自己决定滚动方式：里面可以是 verticalScroll 的 Column，也可以是 LazyColumn，
 * 壳层不额外套一层滚动，避免嵌套滚动冲突。
 *
 * [dirty] 为 true 时，返回键和左上角箭头先问「放弃未保存的改动？」；要编辑长文本的页用 [EditPage]。
 * 一次性提示（[Feedback]）在这一页开着时画在页内底部。
 */
@Composable
fun ContentPage(
    title: String,
    onClose: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    dirty: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tones = LocalTones.current
    val page = tones.page
    var asking by remember { mutableStateOf(false) }
    val requestClose = { if (dirty) asking = true else onClose() }
    if (asking) DiscardDialog(onDiscard = onClose, onKeep = { asking = false })
    Dialog(
        onDismissRequest = requestClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        FullScreenDialogWindow(page)
        Surface(color = page, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().fullScreenNavigationPadding()) {
                Row(
                    Modifier.fillMaxWidth().fullScreenStatusPadding().heightIn(min = 56.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = requestClose, modifier = Modifier.semantics { contentDescription = "返回" }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    )
                    actions()
                }
                HorizontalDivider(color = tones.rule)
                Column(Modifier.weight(1f).fillMaxWidth(), content = content)
            }
            FeedbackHost(Modifier.align(Alignment.BottomCenter).fullScreenNavigationPadding())
            }
        }
    }
}

/**
 * 编辑长文本、多字段表单的整页：[ContentPage] 加右上角「保存」，没保存就关先问一句。
 *
 * 用法：调用方自己记草稿，`dirty = draft != saved`；[onSave] 里写回并关页（壳不替你关，保存失败时可以留在页上）。
 * 短表单（两三个字段）用 [dev.gorp.app.ui.settings.EditSheet]。
 */
@Composable
fun EditPage(
    title: String,
    dirty: Boolean,
    onClose: () -> Unit,
    onSave: () -> Unit,
    saveEnabled: Boolean = dirty,
    saveLabel: String = "保存",
    content: @Composable ColumnScope.() -> Unit,
) {
    ContentPage(
        title = title,
        onClose = onClose,
        dirty = dirty,
        actions = { TextButton(onClick = onSave, enabled = saveEnabled) { Text(saveLabel) } },
        content = content,
    )
}

/**
 * 全屏 Dialog 的窗口设置：铺满整屏（含状态栏、导航栏下面）、去掉遮罩、状态栏图标明暗跟 [background] 走，关闭时还原。
 * [ContentPage] 和插图查看器共用。调用方用 [fullScreenStatusPadding] / [fullScreenNavigationPadding] 让开系统栏
 * （不要用 statusBarsPadding / navigationBarsPadding：这种窗口里 Compose 读到的 insets 可能是 0，复查时按钮就压在了手势条上）。
 */
@Composable
fun FullScreenDialogWindow(background: androidx.compose.ui.graphics.Color) {
    // Compose Dialog 用独立 window，系统状态栏默认是一条深灰，浅色主题下和页面底色断开。
    // 向上遍历 parent 链找 DialogWindowProvider（它通常不在第一层），把状态栏染成页面底色，
    // 图标明暗跟着底色走，关闭时把原值还回去。
    val view = LocalView.current
    DisposableEffect(background) {
        var parent: ViewParent? = view.parent
        while (parent != null && parent !is DialogWindowProvider) parent = parent.parent
        val window = (parent as? DialogWindowProvider)?.window
        // 控制器必须挂在 decorView 上：挂内容 view 改不到状态栏图标，白底上会变成「白图标看不见」。
        val controller = window?.let { WindowInsetsControllerCompat(it, it.decorView) }
        val oldColor = window?.statusBarColor
        val oldDim = window?.attributes?.dimAmount
        val oldLight = controller?.isAppearanceLightStatusBars
        // Dialog 默认给整屏盖一层 dim，状态栏也被压成深灰，单独改 statusBarColor 没用
        //（实测设完读回仍是 transparent）。去掉遮罩，页面自己铺到状态栏下，图标明暗跟着底色走。
        // Dialog 的 window 默认按 insets 缩进（实测 frame 从状态栏下方 128px 才开始），
        // 状态栏那一条其实还是底层 Activity 的内容，图标明暗按哪一层都说不清。
        // 让它铺满整屏、自己画到状态栏下面，图标明暗才和页面底色一致。
        window?.let { w ->
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            // 有挖孔的屏幕上，窗口默认不进挖孔那一条：浅色下顶上会露出一道底层页面的浅色缝。
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                w.attributes = w.attributes.apply {
                    layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            w.navigationBarColor = android.graphics.Color.TRANSPARENT
            w.setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        window?.setDimAmount(0f)
        window?.statusBarColor = android.graphics.Color.TRANSPARENT
        controller?.isAppearanceLightStatusBars = background.luminance() > 0.5f
        onDispose {
            if (window != null && oldColor != null) window.statusBarColor = oldColor
            if (window != null && oldDim != null) window.setDimAmount(oldDim)
            if (controller != null && oldLight != null) controller.isAppearanceLightStatusBars = oldLight
        }
    }
}

/**
 * 宿主 Activity 窗口的系统栏 insets。全屏 Dialog 的窗口加了 FLAG_LAYOUT_NO_LIMITS，系统不一定给它分发 insets，
 * Compose 的 WindowInsets.navigationBars 读到 0；Activity 那边的值是准的，拿来兜底。
 */
@Composable
private fun hostBars(): androidx.compose.foundation.layout.WindowInsets {
    val context = androidx.compose.ui.platform.LocalContext.current
    val view = remember(context) { context.findActivity()?.window?.decorView }
    val bars = view?.let { androidx.core.view.ViewCompat.getRootWindowInsets(it) }
        ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
    return androidx.compose.foundation.layout.WindowInsets(left = bars?.left ?: 0, top = bars?.top ?: 0, right = bars?.right ?: 0, bottom = bars?.bottom ?: 0)
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * 宿主 Activity 窗口的系统栏 insets（含挖孔）。由 [ProvideHostInsets] 在 Activity 的组合里取一次传下来：
 * 它是 Compose 的 WindowInsets，值随旋转、导航栏切换实时更新，在全屏 Dialog 的窗口里读也是宿主的值。
 */
val LocalHostInsets = staticCompositionLocalOf<WindowInsets?> { null }

@Composable
fun ProvideHostInsets(content: @Composable () -> Unit) {
    val bars = WindowInsets.systemBars
    val cutout = WindowInsets.displayCutout
    val host = remember(bars, cutout) { bars.union(cutout) }
    CompositionLocalProvider(LocalHostInsets provides host, content = content)
}

/** 全屏页让开底部导航栏 / 手势条：取本窗口和宿主 Activity 两边 insets 的较大值。 */
@Composable
fun Modifier.fullScreenNavigationPadding(): Modifier {
    val host = LocalHostInsets.current ?: hostBars()
    return windowInsetsPadding(WindowInsets.navigationBars.union(host.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)))
}

/** 全屏页让开顶部状态栏（含挖孔）：同 [fullScreenNavigationPadding]。 */
@Composable
fun Modifier.fullScreenStatusPadding(): Modifier {
    val host = LocalHostInsets.current ?: hostBars()
    return windowInsetsPadding(
        WindowInsets.statusBars
            .union(WindowInsets.displayCutout.only(WindowInsetsSides.Top))
            .union(host.only(WindowInsetsSides.Top)),
    )
}

/** 旧的空状态，转调 [Blank]（compact）。新代码直接用 [Blank]；剩下的调用方改完后删掉这个函数。 */
@Deprecated("空状态统一用 Blank", ReplaceWith("Blank(text, modifier, compact = true)"))
@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
    Blank(text, modifier, compact = true)
}
