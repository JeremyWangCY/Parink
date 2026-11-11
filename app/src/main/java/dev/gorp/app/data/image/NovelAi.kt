package dev.gorp.app.data.image

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.util.concurrent.ConcurrentHashMap

/** NovelAI 回了 429：[retryAfterMs] 是 Retry-After 头换成的毫秒，没给就是 null。只在排队里用，不会直接落到占位上。 */
class NaiRateLimited(val retryAfterMs: Long?) : ImageException("NovelAI 请求太频繁（429）")

/** NovelAI 账户相关的纯函数：错误提示、Anlas 解析、账户接口地址、镜像站的地址候选和请求体。 */
object NovelAi {
    const val DEFAULT_INTERVAL = 3
    const val MAX_INTERVAL = 60

    /** 429 后至少等这么久再重试一次。 */
    private const val MIN_BACKOFF_MS = 10_000L
    private const val MAX_BACKOFF_MS = 60_000L

    const val RATE_LIMITED = "NovelAI 请求太频繁（429），排队重试一次后仍被限流：稍后再点重试，或在服务设置里调大出图间隔"
    const val NO_KEY = "先填 API Key"
    const val BAD_KEY = "NovelAI API Key 无效（401），到服务设置里检查 Key"
    const val NO_ANLAS = "Anlas 不足（402）：NovelAI 账户余额不够画这张图，充值后再试，或换小尺寸、少步数"

    private val json = Json { ignoreUnknownKeys = true }

    /** 出图失败时写在占位上的话。429 由排队处理，这里只管排队之后还剩的。 */
    fun error(code: Int, text: String): String = when (code) {
        401 -> BAD_KEY
        402 -> NO_ANLAS
        429 -> RATE_LIMITED
        else -> "HTTP $code：" + text.replace(Regex("\\s+"), " ").take(300)
    }

    /** 官方域名（novelai.net 及子域）：请求体和请求头保持官方写法；其余当镜像 / 反代站。 */
    fun isOfficial(baseUrl: String): Boolean {
        val host = baseUrl.trim().substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
        return host == "novelai.net" || host.endsWith(".novelai.net")
    }

    /**
     * 出图地址的候选，按尝试顺序。已经写到 generate-image 的只用原样；
     * 否则先「根地址 + /ai/generate-image」，再「原样地址」（有些镜像站把整条路径当地址填）。纯函数，不读缓存。
     */
    fun candidateUrls(baseUrl: String): List<String> {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return emptyList()
        if (base.contains("generate-image", ignoreCase = true)) return listOf(base)
        return listOf("$base/ai/generate-image", base)
    }

    private val worked = ConcurrentHashMap<String, String>()

    private fun cacheKey(baseUrl: String) = baseUrl.trim().trimEnd('/')

    /**
     * 这次实际要试的地址：官方域名只用标准路径（行为不变）；镜像站把上次成功的候选排最前。
     */
    fun urlsToTry(baseUrl: String): List<String> {
        val all = candidateUrls(baseUrl)
        if (isOfficial(baseUrl)) return all.take(1)
        val hit = worked[cacheKey(baseUrl)]?.takeIf { it in all } ?: return all
        return listOf(hit) + all.filterNot { it == hit }
    }

    fun remember(baseUrl: String, url: String) { worked[cacheKey(baseUrl)] = url }

    fun forget(baseUrl: String) { worked.remove(cacheKey(baseUrl)) }

    /** 镜像站的请求体：顶层补 use_new_shared_trial；官方域名原样。 */
    fun shapeBody(baseUrl: String, body: JsonObject): JsonObject =
        if (isOfficial(baseUrl)) body else JsonObject(body + ("use_new_shared_trial" to JsonPrimitive(true)))

    /** 两张图之间留多少毫秒：设置里填的秒数，0 / 负数用默认，封顶 [MAX_INTERVAL]。 */
    fun gapMs(seconds: Int): Long = (if (seconds <= 0) DEFAULT_INTERVAL else seconds.coerceAtMost(MAX_INTERVAL)) * 1000L

    /** 429 之后等多久：服务器给了 Retry-After 就听它的，否则按间隔的两倍，至少 10 秒，最多 60 秒。 */
    fun backoffMs(gapMs: Long, retryAfterMs: Long?): Long =
        maxOf(retryAfterMs ?: 0L, gapMs * 2, MIN_BACKOFF_MS).coerceAtMost(MAX_BACKOFF_MS)

    /** Retry-After 头：只认秒数写法。 */
    fun retryAfter(header: String?): Long? = header?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(1000)

    /**
     * 查余额用的地址：官方出图域名 image.novelai.net 不管账户，换成 api.novelai.net；
     * 填的是别的地址（反代）就照用。
     */
    fun accountBase(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        val host = base.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
        return if (host == "novelai.net" || host.endsWith(".novelai.net")) "https://api.novelai.net" else base
    }

    /** /user/subscription 的返回里取剩余 Anlas：trainingStepsLeft 的固定额度加购买额度。没有这个字段返回 null。 */
    fun anlas(text: String): Int? {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        val left = root["trainingStepsLeft"] as? JsonObject ?: return null
        val parts = listOf("fixedTrainingStepsLeft", "purchasedTrainingSteps").map { (left[it] as? JsonPrimitive)?.doubleOrNull }
        if (parts.all { it == null }) return null
        return parts.sumOf { it ?: 0.0 }.toInt()
    }

    /** 同一个账户的排队键：地址加 Key 的摘要，不把 Key 原文留在内存表里。 */
    fun laneKey(baseUrl: String, apiKey: String): String = accountBase(baseUrl) + "#" + apiKey.trim().hashCode().toString(16)
}

/**
 * NovelAI 防 429 排队：同一个账户（[NovelAi.laneKey]）的出图一张接一张发，上一张结束后至少隔 gap 再发下一张；
 * 遇到 429 退避后在锁里重试一次，还被限流就抛 [NovelAi.RATE_LIMITED]。不同账户互不等待。
 * [now] [sleep] 可换，测试不用真等。
 */
class NaiQueue(
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private class Lane {
        val mutex = Mutex()
        var last = 0L
    }

    private val lanes = ConcurrentHashMap<String, Lane>()

    suspend fun <T> run(key: String, gapMs: Long, block: suspend () -> T): T {
        val lane = lanes.computeIfAbsent(key) { Lane() }
        return lane.mutex.withLock {
            try {
                pause(lane, gapMs)
                try {
                    block()
                } catch (limited: NaiRateLimited) {
                    sleep(NovelAi.backoffMs(gapMs, limited.retryAfterMs))
                    try {
                        block()
                    } catch (_: NaiRateLimited) {
                        throw ImageException(NovelAi.RATE_LIMITED)
                    }
                }
            } finally {
                lane.last = now()
            }
        }
    }

    private suspend fun pause(lane: Lane, gapMs: Long) {
        if (lane.last == 0L) return
        val wait = lane.last + gapMs - now()
        if (wait > 0) sleep(wait)
    }

    companion object {
        /** 整个进程共用一份：聊天出图、重画、预览都走它。 */
        val shared = NaiQueue()
    }
}
