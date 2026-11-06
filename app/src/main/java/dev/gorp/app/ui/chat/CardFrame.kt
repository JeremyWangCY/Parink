package dev.gorp.app.ui.chat

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import android.widget.FrameLayout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.gorp.app.chat.CardFrames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** 卡片页面能请求的宿主动作。 */
sealed interface FrameAction {
    data class Send(val text: String, val trigger: Boolean) : FrameAction
    data class Input(val text: String) : FrameAction
    data object Trigger : FrameAction
    data class SetMessage(val index: Int, val text: String?, val swipe: Int?) : FrameAction

    /** 要回结果的调用；[reply] 传值或错误信息，在主线程回到发起的页面。 */
    class Call(val method: String, val args: JsonObject, val reply: (JsonElement?, String?) -> Unit) : FrameAction

    /** 脚本挂上去的可点区域（页面坐标），宿主原生层按它决定触摸是否放行。 */
    data class Hit(val rects: List<Rect>) : FrameAction
    /** 卡里的脚本按钮。 */
    data class Buttons(val list: List<Pair<String, String>>) : FrameAction
}

/** 页面坐标下的矩形。 */
data class Rect(val x: Float, val y: Float, val w: Float, val h: Float)

/**
 * 一段卡片 HTML：独立 WebView，高度跟随内容。不能读本地文件；链接交给系统浏览器。
 * 宿主桥用 WebMessageListener，只接受 [CardFrames.ORIGIN] 的页面（卡片里嵌的外站 iframe 拿不到）；
 * 系统 WebView 太旧时退回只能上报高度的接口。
 */
@Composable
fun CardFrame(html: String, data: String, onAction: (FrameAction) -> Unit, modifier: Modifier = Modifier) {
    var height by remember { mutableIntStateOf(MIN_HEIGHT) }
    val action by rememberUpdatedState(onAction)
    AndroidView(
        factory = { context ->
            // 页面（尤其带触摸监听的）会要求父级别拦截触摸，列表就滑不动了；高度跟随内容，页面本身不用竖向滚动，这个请求直接吞掉。
            val container = object : FrameLayout(context) {
                override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit
            }
            container.addView(WebView(context).apply {
                // 页面在列表里可能比屏幕还高，不预先栅格化的话滚出可见区的部分是空白。
                if (WebViewFeature.isFeatureSupported(WebViewFeature.OFF_SCREEN_PRERASTER)) WebSettingsCompat.setOffscreenPreRaster(settings, true)
                frame(onResize = { height = it.coerceIn(MIN_HEIGHT, MAX_HEIGHT) }) { action(it) }
                loadDataWithBaseURL(CardFrames.ORIGIN + "/", CardFrames.document(html, data, FrameScripts.load(context)), "text/html", "utf-8", null)
                tag = data
            })
            container
        },
        update = { container -> (container.getChildAt(0) as WebView).push(data) },
        onRelease = { (it.getChildAt(0) as WebView).destroy() },
        modifier = modifier.fillMaxWidth().height(height.dp),
    )
}

/** 页面数据变了才推给页面（[WebView.getTag] 记着上次推的）。 */
internal fun WebView.push(data: String) {
    if (tag == data) return
    tag = data
    evaluateJavascript("window.__gorpUpdate&&window.__gorpUpdate($data)", null)
}

/**
 * 卡片页面通用的设置和宿主桥：透明背景、不读本地文件、外链交给系统浏览器，页面消息转成 [FrameAction]。
 * [onResize] 收页面报的内容高度。
 */
@SuppressLint("SetJavaScriptEnabled")
internal fun WebView.frame(onResize: (Int) -> Unit = {}, action: (FrameAction) -> Unit) {
    setBackgroundColor(Color.TRANSPARENT)
    isVerticalScrollBarEnabled = false
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.isForMainFrame && request.url.scheme in setOf("http", "https")) {
                runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            return true
        }
    }
    val receive = { text: String, trusted: Boolean ->
        val message = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        when (message?.str("type")) {
            "resize" -> message.int("height")?.let(onResize)
            "send" -> if (trusted) action(FrameAction.Send(message.str("text").orEmpty(), message.bool("trigger") == true))
            "input" -> if (trusted) action(FrameAction.Input(message.str("text").orEmpty()))
            "trigger" -> if (trusted) action(FrameAction.Trigger)
            "call" -> if (trusted) message.int("id")?.let { id ->
                action(
                    FrameAction.Call(message.str("method").orEmpty(), message["args"] as? JsonObject ?: JsonObject(emptyMap())) { value, error ->
                        val ok = error == null
                        val payload = if (ok) (value ?: JsonNull).toString() else JsonPrimitive(error).toString()
                        post { evaluateJavascript("window.__gorpReply&&window.__gorpReply($id,$ok,$payload)", null) }
                    },
                )
            }
            "setMessage" -> if (trusted) message.int("id")?.let { action(FrameAction.SetMessage(it, message.str("text"), message.int("swipe"))) }
            // 酒馆助手脚本层：脚本挂的界面区域、按钮。
            "hit" -> if (trusted) (message["rects"] as? JsonArray)?.let { rects -> action(FrameAction.Hit(rects.mapNotNull { (it as? JsonObject)?.let(::rect) })) }
            // toastr：系统提示，同一句 2 秒内不重复弹。
            "toast" -> if (trusted) message.str("text")?.take(200)?.let { text ->
                val now = System.currentTimeMillis()
                if (text != lastToast.first || now - lastToast.second > 2000) {
                    lastToast = text to now
                    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                }
            }
            "buttons" -> if (trusted) action(FrameAction.Buttons((message["list"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let { item -> item.str("script")?.let { script -> script to item.str("name").orEmpty() } } }))
        }
    }
    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
        WebViewCompat.addWebMessageListener(this, "GoRPHost", setOf(CardFrames.ORIGIN)) { _, message, _, isMainFrame, _ ->
            if (isMainFrame) message.data?.let { receive(it, true) }
        }
    } else {
        val main = Handler(Looper.getMainLooper())
        addJavascriptInterface(object {
            @JavascriptInterface
            fun postMessage(text: String) = main.post { receive(text, false) }.let { }
        }, "GoRPHost")
    }
}

internal object FrameScripts {
    private var scripts: List<String>? = null
    private var layer: String? = null
    private var zod: String? = null

    /** 酒馆助手脚本层（assets/frame/scripts.js）。 */
    fun layer(context: Context): String = layer ?: context.assets.open("frame/scripts.js").bufferedReader().use { it.readText() }.also { layer = it }

    /** 打包进 assets 的 zod（frame/zod.js，MIT，见 frame/zod.LICENSE.txt），卡的脚本用到 zod 时放进脚本层页面。 */
    fun zod(context: Context): String = zod ?: context.assets.open("frame/zod.js").bufferedReader().use { it.readText() }.also { zod = it }

    /** 卡片页面的运行时：lodash、jQuery、宿主桥，最后是骰子对卡片脚本的 `AcuDice`（只转发，规则在宿主）。 */
    fun load(context: Context): List<String> = scripts ?: listOf("template/lodash.min.js", "frame/jquery.min.js", "frame/helper.js", "frame/acu-dice.js")
        .map { path -> context.assets.open(path).bufferedReader().use { it.readText() } }
        .also { scripts = it }
}

private var lastToast = "" to 0L

private const val MIN_HEIGHT = 24
private const val MAX_HEIGHT = 4000

private fun rect(item: JsonObject) = Rect(
    (item["x"] as? JsonPrimitive)?.let { it.contentOrNull?.toFloatOrNull() } ?: 0f,
    (item["y"] as? JsonPrimitive)?.let { it.contentOrNull?.toFloatOrNull() } ?: 0f,
    (item["w"] as? JsonPrimitive)?.let { it.contentOrNull?.toFloatOrNull() } ?: 0f,
    (item["h"] as? JsonPrimitive)?.let { it.contentOrNull?.toFloatOrNull() } ?: 0f,
)

private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull
