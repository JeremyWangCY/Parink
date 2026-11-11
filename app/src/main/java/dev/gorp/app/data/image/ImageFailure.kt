package dev.gorp.app.data.image

import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** 失败属于哪一类：决定失败卡片上那句白话和详情里的「失败环节」。 */
enum class FailKind(val stage: String) {
    CONNECT("连接失败"),
    TIMEOUT("等响应超时"),
    HTTP("服务返回错误状态码"),
    KEY("Key 被拒"),
    LIMITED("请求太频繁 / 额度不足"),
    HTML("返回了网页"),
    UNKNOWN("返回内容不认"),
    BLOCKED("内容被拦"),
}

/** 一次出图尝试：请求了哪个地址、结果一句话、耗时秒数。 */
data class ImageAttempt(val url: String, val result: String, val seconds: Double)

/** 等待时间（读超时）的取值：设置里可选的几档和默认值。 */
object ImageWait {
    const val DEFAULT = 180
    const val CONNECT_SECONDS = 15L
    /** 写请求体的超时：OkHttp 默认 10 秒，上传参考图 / 底图时太紧。 */
    const val WRITE_SECONDS = 60L
    val CHOICES = listOf(60, 120, 180, 300)

    fun clamp(seconds: Int): Int = if (seconds <= 0) DEFAULT else seconds.coerceIn(10, 600)
}

/**
 * 出图失败，带可展开、可复制的详情。[headline] 是失败卡片上的白话说明，[detail] 是已经脱敏的完整经过。
 * 异常消息是两者拼起来的（日志和旧的只看 message 的地方不丢信息）。
 */
class ImageFailure(val kind: FailKind, val headline: String, val detail: String) : ImageException(headline + "\n" + detail)

/** 失败说明的生成和脱敏。纯函数，不碰网络和界面。 */
object ImageFailures {
    private val KEY_LIKE = Regex("""pst-[A-Za-z0-9_\-]+""", RegexOption.IGNORE_CASE)
    private val BEARER = Regex("""(Bearer\s+)\S+""", RegexOption.IGNORE_CASE)
    private val AUTH_LINE = Regex("""(Authorization\s*[:=]\s*)[^\r\n]+""", RegexOption.IGNORE_CASE)
    private val QUERY_KEY = Regex("""([?&](?:api[_-]?key|key|token|access_token)=)[^&\s]+""", RegexOption.IGNORE_CASE)
    private val CODE = Regex("""HTTP\s*(\d{3})""")

    /** 服务返回的摘要最多留这么多字。 */
    const val SERVER_CHARS = 200

    /**
     * 去掉 Authorization、Bearer、pst- 开头的串、地址里的 key 参数，以及传进来的 [secrets]（当前配置的 Key 原文）。
     * 详情会被复制出去发给别人，宁可多抹。
     */
    fun redact(text: String, secrets: List<String> = emptyList()): String {
        var out = text
        secrets.map(String::trim).filter { it.length >= 4 }.forEach { out = out.replace(it, "***") }
        return out.replace(AUTH_LINE, "$1***").replace(BEARER, "$1***").replace(KEY_LIKE, "pst-***").replace(QUERY_KEY, "$1***")
    }

    /** 服务返回的原文压成一行、截前 [SERVER_CHARS] 字再脱敏。 */
    fun summary(text: String, secrets: List<String> = emptyList()): String =
        redact(text.replace(Regex("""\s+"""), " ").trim().take(SERVER_CHARS), secrets)

    /** 失败卡片上那一句白话：说清怎么了、接下来怎么办。[code] 是 HTTP 状态码，[tried] 是试过几个地址，[note] 是补充（服务返回的话）。 */
    fun headline(kind: FailKind, wait: Int, code: Int? = null, tried: Int = 1, note: String = ""): String = when (kind) {
        FailKind.TIMEOUT -> "等了 $wait 秒没有回应" + (if (tried > 1) "（试了 $tried 个地址）" else "") +
            "。可以换个地址、把设置里的「等待时间」调大，或稍后重试"
        FailKind.CONNECT -> "连不上服务：检查地址、网络或代理" + note.takeIf(String::isNotBlank)?.let { "（$it）" }.orEmpty()
        FailKind.KEY -> "Key 被拒（HTTP ${code ?: 401}）：检查 Key 是不是这个站发的、有没有过期"
        FailKind.LIMITED -> "请求太频繁或额度不足（HTTP ${code ?: 429}）：稍后再试，或检查账户额度"
        FailKind.HTML -> "接口返回了网页，不是图片：检查地址和路径"
        FailKind.HTTP -> "服务返回 HTTP ${code ?: 0}" + note.takeIf(String::isNotBlank)?.let { "：$it" }.orEmpty()
        FailKind.BLOCKED -> "内容被服务拦下了" + note.takeIf(String::isNotBlank)?.let { "：$it" }.orEmpty()
        FailKind.UNKNOWN -> "返回的内容不认" + note.takeIf(String::isNotBlank)?.let { "：$it" }.orEmpty()
    }

    /** 可复制的完整详情（已脱敏）：失败环节、等待时间、试过的每个地址、服务返回的摘要。 */
    fun detail(kind: FailKind, wait: Int, attempts: List<ImageAttempt> = emptyList(), server: String = "", error: String = "", secrets: List<String> = emptyList()): String =
        buildString {
            append("失败环节：").append(kind.stage).append('\n')
            append("等待时间设置：").append(wait).append(" 秒（连接 ").append(ImageWait.CONNECT_SECONDS).append(" 秒）").append('\n')
            if (attempts.isNotEmpty()) {
                append("试过的地址：\n")
                attempts.forEachIndexed { index, a ->
                    append(index + 1).append(". ").append(redact(a.url, secrets)).append(" → ").append(redact(a.result, secrets))
                        .append("（").append("%.1f".format(java.util.Locale.ROOT, a.seconds)).append(" 秒）\n")
                }
            }
            if (error.isNotBlank()) append("错误：").append(summary(error, secrets)).append('\n')
            if (server.isNotBlank()) append("服务返回：").append(summary(server, secrets)).append('\n')
        }.trimEnd()

    /** 构造带详情的失败。 */
    fun failure(kind: FailKind, wait: Int, attempts: List<ImageAttempt>, code: Int? = null, server: String = "", secrets: List<String> = emptyList()): ImageFailure =
        ImageFailure(kind, headline(kind, wait, code, attempts.size.coerceAtLeast(1), summary(server, secrets).takeIf { kind == FailKind.HTTP || kind == FailKind.UNKNOWN || kind == FailKind.BLOCKED }.orEmpty()),
            detail(kind, wait, attempts, server, secrets = secrets))

    /** 网络层异常归到哪一类：读 / 调用超时，还是连不上。 */
    fun kindOf(error: Throwable): FailKind = when (error) {
        is SocketTimeoutException -> FailKind.TIMEOUT
        is UnknownHostException, is ConnectException, is SSLException -> FailKind.CONNECT
        is InterruptedIOException -> FailKind.TIMEOUT
        else -> FailKind.CONNECT
    }

    /**
     * 任意一次出图异常 → 失败卡片的（白话, 详情）。已经是 [ImageFailure] 的原样用；
     * 网络异常按类型分；服务方的 "HTTP 4xx：…" 按状态码分（401 / 403 是 Key 被拒，429 / 402 是限流或额度）；内容被拒（[ImageRefused]）单列。
     */
    fun describe(error: Throwable, wait: Int, secrets: List<String> = emptyList()): Pair<String, String> {
        if (error is ImageFailure) return redact(error.headline, secrets) to redact(error.detail, secrets)
        val message = error.message.orEmpty()
        val code = CODE.find(message)?.groupValues?.get(1)?.toIntOrNull()
        val kind = when {
            error is ImageRefused -> FailKind.BLOCKED
            error is java.io.IOException && error !is ImageException -> kindOf(error)
            code == 401 || code == 403 -> FailKind.KEY
            code == 429 || code == 402 -> FailKind.LIMITED
            code != null -> FailKind.HTTP
            "网页" in message -> FailKind.HTML
            else -> FailKind.UNKNOWN
        }
        val note = if (error is java.io.IOException && error !is ImageException) error.message.orEmpty() else message
        val headline = headline(kind, wait, code, 1, summary(note, secrets))
        val shown = if (kind == FailKind.UNKNOWN && message.isNotBlank()) summary(message, secrets) else headline
        return shown to detail(kind, wait, error = "${error.javaClass.simpleName.ifBlank { "Error" }}: $message", secrets = secrets)
    }
}
