package dev.gorp.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 卡片 HTML 的页面：在卡片自己的 <head> 最前面放入数据和运行时（lodash、jQuery、assets/frame/helper.js），
 * 卡片脚本按 TavernHelper 的接口读聊天和变量。页面跑在 WebView 里，来源固定为 [ORIGIN]，宿主桥只对这个来源开放。
 */
object CardFrames {
    const val ORIGIN = "https://gorp.local"

    /** 一楼给页面看的样子。[variables] 是这一楼的变量快照（message 变量），没有快照为 null。 */
    /** [swipes] 只有开场楼层有：卡的全部开场白，[swipeId] 是当前用的那个。 */
    data class FrameMessage(
        val role: String,
        val name: String,
        val text: String,
        val variables: JsonObject?,
        val swipes: List<String>? = null,
        val swipeId: Int = 0,
    )

    fun data(
        messages: List<FrameMessage>,
        chat: JsonObject,
        global: JsonObject,
        userName: String,
        charName: String,
        chatId: String,
        worldbooks: JsonObject = JsonObject(emptyMap()),
        /** 大于 0 表示这之前的楼层正文没带过来（长对话只带尾部），页面可以据此提示只读尾部。 */
        truncatedBefore: Int = 0,
    ): JsonObject =
        buildJsonObject {
            put(
                "messages",
                JsonArray(
                    messages.map { message ->
                        buildJsonObject {
                            put("role", message.role)
                            put("name", message.name)
                            put("message", message.text)
                            message.variables?.let { put("data", it) }
                            message.swipes?.let { swipes ->
                                put("swipes", JsonArray(swipes.map(::JsonPrimitive)))
                                put("swipe_id", message.swipeId)
                            }
                        }
                    },
                ),
            )
            put("chat", chat)
            put("global", global)
            put("userName", userName)
            put("charName", charName)
            put("chatId", chatId)
            put("worldbooks", worldbooks)
            if (truncatedBefore > 0) put("truncatedBefore", truncatedBefore)
        }

    /** 某一楼的页面数据：共享数据加上当前楼层号。 */
    fun forMessage(data: JsonObject, messageId: Int): String = JsonObject(data + ("messageId" to JsonPrimitive(messageId))).toString()

    /**
     * [layer] 不为空时是酒馆助手脚本层（assets/frame/scripts.js），[helpers] 是卡里的脚本，装好层之后依次跑。
     * [zod] 是打包进 assets 的 frame/zod.js（跑完 window.z 就是 zod），卡里的脚本用到 zod 才放进页面；运行时不从网上拉代码。
     */
    fun document(html: String, data: String, scripts: List<String>, helpers: List<ScriptLayer.Script> = emptyList(), layer: String = "", zod: String = ""): String {
        val head = buildString {
            append("<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
            // 酒馆页面全局带 Font Awesome，卡片的面板直接写 fa- 图标类名；异步加载，网络不通时不挡渲染。
            append("<link rel=\"stylesheet\" href=\"$FONT_AWESOME\" media=\"print\" onload=\"this.media='all'\">")
            // body 建 BFC：卡片面板常带上下 margin，body 不建 BFC 时这些外边距会和 body 折叠，
            // 既量不进 scrollHeight（底部被裁一截），也不会真的留出上间距。
            append("<style>html,body{margin:0;background:transparent}body{display:flow-root}</style>")
            append("<script>window.__gorp=").append(scriptSafe(data)).append(";</script>")
            scripts.forEach { append("<script>").append(scriptSafe(it)).append("</script>") }
        }
        // 酒馆助手脚本层：整页就是这一层，放在 <body> 开头（骨架要挂到 body 上），装好骨架和桥再依次跑卡里的脚本。
        if (layer.isNotEmpty()) {
            val body = buildString {
                append("<script>").append(scriptSafe(layer)).append("</script>")
                if (zod.isNotEmpty() && helpers.any { ScriptLayer.ZOD.containsMatchIn(it.code) }) append("<script>").append(scriptSafe(zod)).append("</script>")
                helpers.forEach { script ->
                    // 先告诉脚本层接下来是哪个脚本、带哪些按钮（replaceScriptButtons 之类按「当前脚本」算）。
                    val buttons = JsonArray(script.buttons.map(::JsonPrimitive))
                    append("<script>window.__gorpScriptBegin&&__gorpScriptBegin(").append(scriptSafe(JsonPrimitive(script.name).toString())).append(',').append(scriptSafe(buttons.toString())).append(");</script>")
                    append("<script>").append(scriptSafe(script.code)).append("</script>")
                }
            }
            return "<!doctype html><html><head>$head</head><body>$body</body></html>"
        }
        Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(html)?.let { return html.replaceRange(it.range.last + 1, it.range.last + 1, head) }
        Regex("<html(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(html)?.let { return html.replaceRange(it.range.last + 1, it.range.last + 1, "<head>$head</head>") }
        return "<!doctype html><html><head>$head</head><body>$html</body></html>"
    }

    private const val FONT_AWESOME = "https://cdnjs.cloudflare.com/ajax/libs/font-awesome/6.5.1/css/all.min.css"

    /** 内联脚本里出现 </script 会提前结束标签。 */
    private fun scriptSafe(code: String) = code.replace("</script", "<\\/script", ignoreCase = true)
}
