package dev.gorp.app.ui.chat

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import dev.gorp.app.chat.CardFrames

/**
 * 酒馆助手脚本层：每个对话一个透明的全屏 WebView，卡里的脚本只在这里跑一份。
 * 它不在 Compose 树里，而是加在 Activity 的内容层上、盖在聊天界面之上：页面报上来的矩形（脚本挂的界面）里的触摸归它，
 * 其余在按下时就返回 false，FrameLayout 接着派给下面的 Compose，聊天照常滑、照常点。
 * 宿主的命令（按钮点击、生成事件）走 [ChatViewModel.scriptCommands]，执行前先把最新的页面数据推过去。
 */
@Composable
fun ScriptOverlay(model: ChatViewModel, initial: String, visible: Boolean = true, composerHeight: Int = 0) {
    val context = LocalContext.current
    val host = LocalView.current
    val layer = remember(model.scripts) {
        ScriptLayerView(context).apply {
            frame { action -> if (action is FrameAction.Hit) rects = action.rects else model.frameAction(action) }
            loadDataWithBaseURL(
                CardFrames.ORIGIN + "/",
                CardFrames.document("", initial, FrameScripts.load(context), model.scripts, FrameScripts.layer(context), FrameScripts.zod(context)),
                "text/html", "utf-8", null,
            )
            tag = initial
        }
    }
    // 脚本层从顶栏下沿铺到输入区上沿（酒馆的 #sheld 也不含 #send_form）。
    // 只让开导航栏的话，脚本挂在底部的状态条会正好压在输入框上，占位提示被挡得看不见。
    val density = LocalDensity.current
    val top = WindowInsets.statusBars.getTop(density) + with(density) { TOP_BAR.roundToPx() }
    // 优先用对话页量出来的输入区高度（含导航栏内边距）；量不到时退回估算值。
    val bottom = composerHeight.takeIf { it > 0 }
        ?: (WindowInsets.navigationBars.getBottom(density) + with(density) { COMPOSER.roundToPx() })
    // 横向跟着对话这一栏：平板三栏时不盖到左右两栏上。
    var column by remember { mutableStateOf(0 to ViewGroup.LayoutParams.MATCH_PARENT) }
    androidx.compose.foundation.layout.Spacer(
        androidx.compose.ui.Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
            column = coordinates.positionInWindow().x.toInt() to coordinates.size.width
        },
    )
    SideEffect {
        // 设置页盖在对话上时脚本层也要让开（它在 Compose 之上，不藏会挡住设置页）。
        layer.visibility = if (visible) android.view.View.VISIBLE else android.view.View.GONE
        val params = layer.layoutParams as? FrameLayout.LayoutParams ?: return@SideEffect
        if (params.topMargin != top || params.bottomMargin != bottom || params.leftMargin != column.first || params.width != column.second) {
            params.topMargin = top
            params.bottomMargin = bottom
            params.leftMargin = column.first
            params.width = column.second
            layer.layoutParams = params
        }
    }
    DisposableEffect(layer) {
        val content = host.rootView.findViewById<ViewGroup>(android.R.id.content)
        content.addView(layer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = top; bottomMargin = bottom })
        onDispose {
            content.removeView(layer)
            layer.destroy()
        }
    }
    LaunchedEffect(layer) {
        snapshotFlow { model.scriptData() }.collect { data -> data?.let(layer::push) }
    }
    LaunchedEffect(layer) {
        model.scriptCommands.collect { command ->
            model.scriptData()?.let(layer::push)
            layer.evaluateJavascript(command, null)
        }
    }
}

/** Material 顶栏的高度。 */
private val TOP_BAR = 64.dp

/** 输入区（输入框 + 工具行 + 内外边距）的近似高度。多行输入时略高，脚本层会让不出的那几像素落在正文上。 */
private val COMPOSER = 124.dp

/** 只接脚本界面区域里的触摸；[rects] 是页面坐标（CSS 像素）。 */
@SuppressLint("ViewConstructor")
private class ScriptLayerView(context: Context) : WebView(context) {
    var rects: List<Rect> = emptyList()
    /** 页面视口尺寸（CSS 像素）。脚本层 WebView 可能只占屏幕一部分，页面坐标要按它换算成屏幕坐标。 */
    var viewport: Pair<Float, Float>? = null

    /** 页面坐标 → 本 View 的坐标（CSS 像素 → 设备像素）。[WebView] 的 jQuery/脚本层用的视口原点就是 WebView 左上角。 */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val scale = resources.displayMetrics.density
            val x = event.x / scale
            val y = event.y / scale
            // 视口比 WebView 还小时，页面内容贴左上角起算；这里只做一次 bounds 校验，越界一律放行给下层。
            val inside = rects.any { x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h }
            if (!inside) return false
        }
        return super.dispatchTouchEvent(event)
    }
}
