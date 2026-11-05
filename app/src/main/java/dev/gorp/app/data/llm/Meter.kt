package dev.gorp.app.data.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 一轮里所有模型请求的计量：请求次数、工具调用、输入（其中缓存命中）和输出 token、耗时，按阶段分开记。
 * 挂在协程上下文上，[LlmClient] 和 Agent 自己往里记，调用方不用一路传参。
 * 借鉴 ElecKoi 公开课题「Agent 的 Token 消耗与回复速度」：多阶段、多工具的一轮先要量得出来，才知道省在哪。
 */
class Meter : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<Meter>

    data class Stage(
        val name: String,
        val requests: Int = 0,
        val tools: Int = 0,
        /** 查世界书（list_book / read_entries）的次数，不算在 [tools] 里。 */
        val bookReads: Int = 0,
        val input: Int = 0,
        val cached: Int = 0,
        val output: Int = 0,
        val millis: Long = 0,
        /** 这一阶段第一次请求到第一个字的时间；没有流式正文的是 null。 */
        val firstToken: Long? = null,
        /** 按价表估的美元费用；有请求的模型认不出时是 null。 */
        val cost: Double? = 0.0,
    )

    data class Round(val stages: List<Stage>, val millis: Long, val finishedAt: Long) {
        val requests get() = stages.sumOf { it.requests }
        val tools get() = stages.sumOf { it.tools }
        val bookReads get() = stages.sumOf { it.bookReads }
        val input get() = stages.sumOf { it.input }
        val cached get() = stages.sumOf { it.cached }
        val output get() = stages.sumOf { it.output }
        /** 估算费用；有阶段估不出就是 null，不报一个偏低的数。 */
        val cost: Double? get() = stages.map { it.cost }.takeIf { it.none { cost -> cost == null } }?.sumOf { it!! }
        /** 有没有拿到用量：有的服务流式时不报 usage，这时只显示次数和时间。 */
        val counted get() = input + output > 0
    }

    private val started = System.currentTimeMillis()
    private val stages = linkedMapOf<String, Stage>()

    /** 当前阶段，之后的请求和工具调用记在它名下。 */
    @Volatile var stage: String = "正文"

    /** 每记一笔就叫一次（不在锁里），界面用它实时刷新用量。 */
    @Volatile var onChange: (() -> Unit)? = null

    private fun edit(name: String = stage, change: (Stage) -> Stage) {
        synchronized(this) {
            stages[name] = change(stages[name] ?: Stage(name))
        }
        onChange?.invoke()
    }

    /** 某阶段到目前为止的用量。 */
    @Synchronized fun of(name: String): Stage? = stages[name]

    /** [at] 是当前协程的阶段名（[StageName]），并行分支各记各的；没有就用共享的 [stage]。 */
    fun request(usage: Usage?, millis: Long, firstToken: Long?, model: String = "", at: String? = null) = edit(at ?: stage) { current ->
        current.copy(
            requests = current.requests + 1,
            input = current.input + (usage?.input ?: 0),
            cached = current.cached + (usage?.cached ?: 0),
            output = current.output + (usage?.output ?: 0),
            millis = current.millis + millis,
            firstToken = current.firstToken ?: firstToken,
            cost = usage?.let { Pricing.cost(model, it) }?.let { current.cost?.plus(it) },
        )
    }

    fun tool(at: String? = null) = edit(at ?: stage) { it.copy(tools = it.tools + 1) }

    fun bookRead(at: String? = null) = edit(at ?: stage) { it.copy(bookReads = it.bookReads + 1) }

    @Synchronized fun round(): Round = System.currentTimeMillis().let { now -> Round(stages.values.toList(), now - started, now) }
}

data class Usage(val input: Int, val cached: Int, val output: Int)

/**
 * 并行分支自己的阶段名。填表和插图同时跑时，两个分支的用量不能都记到 [Meter.stage] 这个共享字段上，
 * 否则用量面板会把填表的 token 算进插图、或者反过来。挂在协程上下文上，请求发出去时读一次。
 */
class StageName(val name: String) : AbstractCoroutineContextElement(StageName) {
    companion object Key : CoroutineContext.Key<StageName>
}


/**
 * 从流式或整段的响应里读用量。OpenAI 兼容在最后一块（要 stream_options.include_usage）给 usage，
 * DeepSeek 的缓存命中是 prompt_cache_hit_tokens，OpenAI 是 prompt_tokens_details.cached_tokens；
 * Claude 在 message_start 给输入、message_delta 给输出；Gemini 每块都带累计的 usageMetadata。
 */
class UsageReader(private val provider: Provider) {
    private val json = Json { ignoreUnknownKeys = true }
    private var input = 0
    private var cached = 0
    private var output = 0
    private var seen = false

    fun feed(data: String) {
        val obj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return
        when (provider) {
            Provider.OPENAI -> (obj["usage"] as? JsonObject)?.let { usage ->
                input = usage.int("prompt_tokens") ?: input
                output = usage.int("completion_tokens") ?: output
                cached = usage.int("prompt_cache_hit_tokens") ?: (usage["prompt_tokens_details"] as? JsonObject)?.int("cached_tokens") ?: cached
                seen = true
            }
            // 一次性返回时 usage 在顶层，流式在 response.completed 事件的 response 里。
            Provider.RESPONSES -> ((obj["usage"] ?: (obj["response"] as? JsonObject)?.get("usage")) as? JsonObject)?.let { usage ->
                input = usage.int("input_tokens") ?: input
                output = usage.int("output_tokens") ?: output
                cached = (usage["input_tokens_details"] as? JsonObject)?.int("cached_tokens") ?: cached
                seen = true
            }
            Provider.CLAUDE -> {
                val usage = ((obj["message"] as? JsonObject)?.get("usage") ?: obj["usage"]) as? JsonObject ?: return
                usage.int("input_tokens")?.let { input = it + (usage.int("cache_read_input_tokens") ?: 0) + (usage.int("cache_creation_input_tokens") ?: 0) }
                usage.int("cache_read_input_tokens")?.let { cached = it }
                usage.int("output_tokens")?.let { output = it }
                seen = true
            }
            Provider.GEMINI -> (obj["usageMetadata"] as? JsonObject)?.let { usage ->
                input = usage.int("promptTokenCount") ?: input
                cached = usage.int("cachedContentTokenCount") ?: cached
                output = (usage.int("candidatesTokenCount") ?: 0) + (usage.int("thoughtsTokenCount") ?: 0)
                seen = true
            }
        }
    }

    fun result(): Usage? = if (seen) Usage(input, cached, output) else null

    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
}
