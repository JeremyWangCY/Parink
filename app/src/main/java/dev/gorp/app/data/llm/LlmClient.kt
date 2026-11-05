package dev.gorp.app.data.llm

import dev.gorp.app.chat.Sampling
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 发给模型的一条消息；role 是 user / assistant，按预设组装时还会有夹在中间的 system。
 * [cache]：这条之前（含这条）每轮都一样，Claude 在这里打缓存断点；别家靠前缀稳定自然命中，不看这个字段。
 */
data class PromptMessage(val role: String, val text: String, val cache: Boolean = false)

/** [sampling] 来自预设，覆盖模型设置里的温度；最大输出取两者中小的。 */
data class Prompt(val system: String, val messages: List<PromptMessage>, val sampling: Sampling? = null)

/**
 * 接口报错；[code] 是 HTTP 状态码（不是 HTTP 错误时为 0），[retryAfter] 是 429/503 带的 Retry-After（毫秒）。
 * [emptyFinish]：请求正常结束但一个正文字都没有时的结束原因（推理模型把输出全写进了思考）；原样重发多半一样，由调用方调整后再要。
 */
class LlmException(message: String, val code: Int = 0, val retryAfter: Long? = null, val emptyFinish: String? = null) : IOException(message) {
    val empty get() = emptyFinish != null
    /** 空正文是因为输出额度被思考用完（OpenAI length、Claude max_tokens、Gemini MAX_TOKENS）。 */
    val outOfTokens get() = emptyFinish?.lowercase() in setOf("length", "max_tokens")
}

/**
 * 临时错误重试：408、429、5xx、超时、连接被重置这类过一会儿多半就好的错，按 1s、2s、4s（带抖动）退避重发，最多 [TIMES] 次；
 * 429/503 带了 Retry-After 就照它等（最多 [MAX_WAIT]）。只重发失败的这一次请求，调用方（agent 的轮次、聊天的上下文）不受影响。
 */
object Retry {
    const val TIMES = 3
    private const val MAX_WAIT = 60_000L

    fun transient(e: Throwable): Boolean = when (e) {
        is LlmException -> e.code == 408 || e.code == 429 || e.code >= 500
        is java.net.SocketTimeoutException, is java.net.SocketException, is java.io.InterruptedIOException, is java.io.EOFException -> true
        is java.net.UnknownHostException -> false
        is IOException -> e.message?.let { "reset" in it.lowercase() || "unexpected end of stream" in it.lowercase() } == true
        else -> false
    }

    /** 第 [attempt] 次重试前等多久（attempt 从 0 起）。 */
    fun wait(attempt: Int, e: Throwable, jitter: Double = Math.random()): Long =
        (e as? LlmException)?.retryAfter?.coerceIn(0, MAX_WAIT) ?: ((1000L shl attempt) * (0.75 + jitter * 0.5)).toLong()

    /** Retry-After 是秒数（HTTP 日期格式不认，按退避算）。 */
    fun retryAfter(header: String?): Long? = header?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(1000)

    /** [canRetry] 为假时不重试（流式已经吐出过正文，再发一次会重复）。 */
    suspend fun <T> run(canRetry: () -> Boolean = { true }, sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }, block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt >= TIMES || !transient(e) || !canRetry()) throw e
                sleep(wait(attempt, e))
                attempt++
            }
        }
    }
}

private fun httpFailure(response: Response) = LlmException(
    LlmWire.httpError(response.code, response.body?.string().orEmpty()), response.code, Retry.retryAfter(response.header("Retry-After")),
)

/** 三家接口的流式调用：OpenAI 兼容（含 DeepSeek）、Claude Messages、Gemini streamGenerateContent。 */
class LlmClient(
    private val http: OkHttpClient = OkHttpClient.Builder().readTimeout(5, TimeUnit.MINUTES).build(),
) {
    /** 逐段吐出正文增量；收集方取消时请求随之取消。一个正文字都没有时报错，带上结束原因。还没吐出正文前遇到临时错误会重发（[Retry]）。 */
    fun stream(config: ModelConfig, prompt: Prompt): Flow<String> = flow {
        var emitted = false
        Retry.run({ !emitted }) { streamOnce(config, prompt).collect { emitted = true; emit(it) } }
    }

    private fun streamOnce(config: ModelConfig, prompt: Prompt): Flow<String> = callbackFlow {
        val meter = coroutineContext[Meter]
        // 并行分支（填表 / 插图）各带各的阶段名；没有就用共享的那个。
        val at = coroutineContext[StageName]?.name
        val sent = System.currentTimeMillis()
        val call = http.newCall(LlmWire.request(config, prompt))
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                close(if (call.isCanceled()) null else e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        if (!response.isSuccessful) throw httpFailure(response)
                        val source = response.body!!.source()
                        var empty = true
                        var finish: String? = null
                        val usage = UsageReader(config.provider)
                        var first: Long? = null
                        while (true) {
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data == "[DONE]") break
                            LlmWire.finishReason(config.provider, data)?.let { finish = it }
                            usage.feed(data)
                            val delta = LlmWire.delta(config.provider, data) ?: continue
                            if (delta.isNotEmpty()) {
                                if (first == null) first = System.currentTimeMillis() - sent
                                empty = false
                                trySendBlocking(delta)
                            }
                        }
                        meter?.request(usage.result(), System.currentTimeMillis() - sent, first, config.model, at)
                        if (empty) throw LlmException("模型没有返回正文（${finish?.let { "结束原因：$it" } ?: "连接在结束前断开"}）", emptyFinish = finish)
                        close()
                    } catch (e: IOException) {
                        close(if (call.isCanceled()) null else e)
                    }
                }
            }
        })
        awaitClose { call.cancel() }
    }

    /**
     * 带工具的一次请求，取消协程时请求随之取消。[base] 是组好的打底对话，[turns] 接在后面。
     * 给了 [onText] 就流式请求，正文增量边到边交给它（在网络线程上调用）；否则一次性取回。
     */
    suspend fun complete(config: ModelConfig, base: Prompt, turns: List<Turn>, tools: List<ToolSpec>, onText: ((String) -> Unit)? = null): ToolReply {
        // 临时错误只重发这一次请求（agent 已有的轮次不动）；流式已经吐出正文就不重发，免得界面上重复。
        val emitted = java.util.concurrent.atomic.AtomicBoolean(false)
        val text = onText?.let { show -> { delta: String -> if (delta.isNotEmpty()) emitted.set(true); show(delta) } }
        return Retry.run({ !emitted.get() }) { completeOnce(config, base, turns, tools, text) }
    }

    private suspend fun completeOnce(config: ModelConfig, base: Prompt, turns: List<Turn>, tools: List<ToolSpec>, onText: ((String) -> Unit)?): ToolReply {
        val meter = kotlin.coroutines.coroutineContext[Meter]
        val at = kotlin.coroutines.coroutineContext[StageName]?.name
        val sent = System.currentTimeMillis()
        return suspendCancellableCoroutine { cont ->
            val call = http.newCall(ToolWire.request(config, base, turns, tools, stream = onText != null))
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        val result = runCatching {
                            if (!response.isSuccessful) throw httpFailure(response)
                            val usage = UsageReader(config.provider)
                            if (onText == null) {
                                val body = response.body?.string().orEmpty()
                                usage.feed(body)
                                meter?.request(usage.result(), System.currentTimeMillis() - sent, null, config.model, at)
                                return@runCatching ToolWire.reply(config.provider, body)
                            }
                            val stream = ToolStream(config.provider)
                            val source = response.body!!.source()
                            var first: Long? = null
                            while (true) {
                                val line = source.readUtf8Line() ?: break
                                if (!line.startsWith("data:")) continue
                                val data = line.removePrefix("data:").trim()
                                if (data == "[DONE]") break
                                usage.feed(data)
                                stream.feed(data)?.let { delta ->
                                    if (first == null && delta.isNotEmpty()) first = System.currentTimeMillis() - sent
                                    onText(delta)
                                }
                            }
                            meter?.request(usage.result(), System.currentTimeMillis() - sent, first, config.model, at)
                            stream.finish()
                        }
                        if (cont.isActive) result.fold(cont::resume, cont::resumeWithException)
                    }
                }
            })
        }
    }
}

/** 请求与响应的线格式，纯函数，单测直接测这里。 */
object LlmWire {
    private val json = Json { ignoreUnknownKeys = true }
    private val JSON_TYPE = "application/json".toMediaType()

    fun request(config: ModelConfig, whole: Prompt): Request {
        val base = config.baseUrl.trim().trimEnd('/')
        val builder = Request.Builder().header("Accept", "text/event-stream")
        val sampling = whole.sampling ?: Sampling()
        val maxTokens = sampling.maxTokens?.coerceAtMost(config.maxTokens) ?: config.maxTokens
        val prompt = ContextWindow.fit(whole, config, maxTokens)
        val temperature = sampling.temperature ?: config.temperature
        // Claude 和 Gemini 只有一个系统提示：开头连续的 system 并进去，中间的 system 当 user 发（ST 也这么转）。
        val lead = prompt.messages.takeWhile { it.role == "system" }
        val system = (listOf(prompt.system) + lead.map { it.text }).filter(String::isNotBlank).joinToString("\n\n")
        val rest = prompt.messages.drop(lead.size).map { if (it.role == "system") it.copy(role = "user") else it }
        val body = when (config.provider) {
            Provider.OPENAI -> {
                builder.url("$base/chat/completions")
                builder.header("Authorization", "Bearer ${config.apiKey}")
                buildJsonObject {
                    put("model", config.model)
                    put("stream", true)
                    putJsonObject("stream_options") { put("include_usage", true) }
                    put("max_tokens", maxTokens)
                    Thinking.apply(this, config, maxTokens)
                    temperature?.let { put("temperature", it) }
                    sampling.topP?.let { put("top_p", it) }
                    sampling.frequencyPenalty?.let { put("frequency_penalty", it) }
                    sampling.presencePenalty?.let { put("presence_penalty", it) }
                    putJsonArray("messages") {
                        if (prompt.system.isNotBlank()) addJsonObject { put("role", "system"); put("content", prompt.system) }
                        prompt.messages.forEach { message -> addJsonObject { put("role", message.role); put("content", message.text) } }
                    }
                }
            }
            Provider.RESPONSES -> {
                builder.url("$base/responses")
                builder.header("Authorization", "Bearer ${config.apiKey}")
                buildJsonObject {
                    put("model", config.model)
                    put("stream", true)
                    put("store", false)
                    put("max_output_tokens", maxTokens)
                    Thinking.apply(this, config, maxTokens)
                    if (config.reasoning == null) temperature?.let { put("temperature", it) }
                    if (config.reasoning == null) sampling.topP?.let { put("top_p", it) }
                    if (prompt.system.isNotBlank()) put("instructions", prompt.system)
                    putJsonArray("input") {
                        prompt.messages.forEach { message -> addJsonObject { put("role", message.role); put("content", message.text) } }
                    }
                }
            }
            Provider.CLAUDE -> {
                builder.url(if (base.endsWith("/v1")) "$base/messages" else "$base/v1/messages")
                builder.header("x-api-key", config.apiKey).header("anthropic-version", "2023-06-01")
                buildJsonObject {
                    put("model", config.model)
                    put("stream", true)
                    put("max_tokens", maxTokens)
                    val thinking = Thinking.apply(this, config, maxTokens)
                    if (!thinking) temperature?.let { put("temperature", it) }
                    if (!thinking) sampling.topP?.let { put("top_p", it) }
                    if (!thinking) sampling.topK?.let { put("top_k", it) }
                    val marked = rest.any { it.cache }
                    if (system.isNotBlank()) {
                        if (marked) putJsonArray("system") { addJsonObject { put("type", "text"); put("text", system); put("cache_control", EPHEMERAL) } }
                        else put("system", system)
                    }
                    put("messages", if (marked) claudeMessages(rest) else JsonArray(alternating(rest).map { message -> buildJsonObject { put("role", message.role); put("content", message.text) } }))
                }
            }
            Provider.GEMINI -> {
                val root = if (Regex("/v\\d+(beta|alpha)?$").containsMatchIn(base)) base else "$base/v1beta"
                builder.url("$root/models/${config.model}:streamGenerateContent?alt=sse")
                builder.header("x-goog-api-key", config.apiKey)
                buildJsonObject {
                    if (system.isNotBlank()) putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", system) } } }
                    putJsonArray("contents") {
                        alternating(rest).forEach { message ->
                            addJsonObject {
                                put("role", if (message.role == "assistant") "model" else "user")
                                putJsonArray("parts") { addJsonObject { put("text", message.text) } }
                            }
                        }
                    }
                    putJsonObject("generationConfig") {
                        put("maxOutputTokens", maxTokens)
                        Thinking.gemini(this, config)
                        temperature?.let { put("temperature", it) }
                        sampling.topP?.let { put("topP", it) }
                        sampling.topK?.let { put("topK", it) }
                    }
                }
            }
        }
        return builder.post(body.toString().toRequestBody(JSON_TYPE)).build()
    }

    private val EPHEMERAL = buildJsonObject { put("type", "ephemeral") }

    /** Claude 最多 4 个断点：系统提示占一个，消息里留最后 [MESSAGE_BREAKPOINTS] 个。 */
    const val MESSAGE_BREAKPOINTS = 3

    /**
     * 带缓存断点的 Claude 消息：相邻同角色合并时每条原消息保留成一个文本块，标了 [PromptMessage.cache] 的块打 cache_control
     * （只留最后 [limit] 个）。开头是 assistant 时补一条 user。
     */
    fun claudeMessages(messages: List<PromptMessage>, limit: Int = MESSAGE_BREAKPOINTS): JsonArray {
        val keep = messages.withIndex().filter { it.value.cache && it.value.text.isNotEmpty() }.takeLast(limit).map { it.index }.toSet()
        val groups = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        messages.forEachIndexed { index, message ->
            if (message.text.isEmpty()) return@forEachIndexed
            val block = buildJsonObject {
                put("type", "text"); put("text", message.text)
                if (index in keep) put("cache_control", EPHEMERAL)
            }
            if (groups.lastOrNull()?.first == message.role) groups.last().second += block else groups += message.role to mutableListOf(block)
        }
        if (groups.firstOrNull()?.first == "assistant") groups.add(0, "user" to mutableListOf(buildJsonObject { put("type", "text"); put("text", "开始。") }))
        return JsonArray(groups.map { (role, blocks) -> buildJsonObject { put("role", role); put("content", JsonArray(blocks)) } })
    }

    /** Claude 和 Gemini 要求 user / assistant 交替且以 user 开头：相邻同角色合并，开头补一条 user。 */
    fun alternating(messages: List<PromptMessage>): List<PromptMessage> {
        val merged = mutableListOf<PromptMessage>()
        for (message in messages) {
            val last = merged.lastOrNull()
            if (last != null && last.role == message.role) merged[merged.lastIndex] = last.copy(text = last.text + "\n\n" + message.text)
            else merged += message
        }
        if (merged.firstOrNull()?.role == "assistant") merged.add(0, PromptMessage("user", "开始。"))
        return merged
    }

    /** 一行 SSE data 里的正文增量；不是正文的事件返回 null，错误事件抛出。 */
    fun delta(provider: Provider, data: String): String? {
        val obj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return null
        (obj["error"] as? JsonObject)?.let { throw LlmException(errorMessage(it)) }
        return when (provider) {
            Provider.OPENAI -> {
                val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
                ((choice["delta"] as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull
            }
            Provider.RESPONSES -> {
                responsesError(obj)?.let { throw LlmException(it) }
                if (obj.type() == "response.output_text.delta") (obj["delta"] as? JsonPrimitive)?.contentOrNull else null
            }
            Provider.CLAUDE -> when ((obj["type"] as? JsonPrimitive)?.contentOrNull) {
                "content_block_delta" -> (obj["delta"] as? JsonObject)?.let { delta ->
                    if ((delta["type"] as? JsonPrimitive)?.contentOrNull == "text_delta") (delta["text"] as? JsonPrimitive)?.contentOrNull else null
                }
                else -> null
            }
            Provider.GEMINI -> {
                val candidate = (obj["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
                val parts = ((candidate["content"] as? JsonObject)?.get("parts") as? JsonArray).orEmpty()
                parts.mapNotNull { part ->
                    val p = part as? JsonObject ?: return@mapNotNull null
                    if ((p["thought"] as? JsonPrimitive)?.contentOrNull == "true") null else (p["text"] as? JsonPrimitive)?.contentOrNull
                }.joinToString("")
            }
        }
    }

    /** 这一行 SSE 带的结束原因（finish_reason / stop_reason / finishReason），没有返回 null。 */
    fun finishReason(provider: Provider, data: String): String? {
        val obj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return null
        val reason = when (provider) {
            Provider.OPENAI -> ((obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("finish_reason")
            Provider.RESPONSES -> responsesFinish(obj)?.let(::JsonPrimitive)
            Provider.CLAUDE -> (obj["delta"] as? JsonObject)?.get("stop_reason")
            Provider.GEMINI -> ((obj["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("finishReason")
        }
        return (reason as? JsonPrimitive)?.contentOrNull
    }

    fun httpError(code: Int, body: String): String {
        val obj = runCatching { json.parseToJsonElement(body) }.getOrNull()
        val error = when (obj) {
            is JsonObject -> obj["error"] as? JsonObject
            is JsonArray -> (obj.firstOrNull() as? JsonObject)?.get("error") as? JsonObject
            else -> null
        }
        val detail = error?.let(::errorMessage) ?: body.take(300).ifBlank { "无响应内容" }
        return "HTTP $code：$detail"
    }

    /** Responses 的流里出错是 type=error 或 response.failed 事件，不是顶层的 error 对象。 */
    internal fun responsesError(obj: JsonObject): String? = when (obj.type()) {
        "error" -> (obj["message"] as? JsonPrimitive)?.contentOrNull ?: obj.toString().take(300)
        "response.failed" -> (((obj["response"] as? JsonObject)?.get("error") as? JsonObject)?.let(::errorMessage)) ?: "请求失败"
        else -> null
    }

    /** Responses 没有 finish_reason：完成算 stop，没写完的取 incomplete_details.reason（比如 max_output_tokens）。 */
    internal fun responsesFinish(obj: JsonObject): String? {
        val response = (obj["response"] as? JsonObject) ?: obj.takeIf { it.containsKey("status") } ?: return null
        return when ((response["status"] as? JsonPrimitive)?.contentOrNull) {
            "completed" -> "stop"
            "incomplete" -> ((response["incomplete_details"] as? JsonObject)?.get("reason") as? JsonPrimitive)?.contentOrNull ?: "incomplete"
            else -> null
        }
    }

    private fun JsonObject.type() = (this["type"] as? JsonPrimitive)?.contentOrNull

    private fun errorMessage(error: JsonObject): String =
        (error["message"] as? JsonPrimitive)?.contentOrNull ?: error.toString().take(300)
}
