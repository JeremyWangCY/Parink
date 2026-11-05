package dev.gorp.app.data.llm

import dev.gorp.app.chat.Sampling
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** 给模型的一个工具；[parameters] 是 JSON Schema。 */
data class ToolSpec(val name: String, val description: String, val parameters: JsonObject)

data class ToolCall(val id: String, val name: String, val arguments: JsonObject)

/** 工具对话的一轮。助手轮带着接口原样返回的消息 [Turn.Assistant.raw]，原样发回去（推理内容、签名都在里面）。 */
sealed interface Turn {
    data class User(val text: String) : Turn
    data class Assistant(val text: String, val calls: List<ToolCall>, val raw: JsonElement?) : Turn
    data class Results(val results: List<Pair<ToolCall, String>>, val note: String? = null) : Turn
}

data class ToolReply(val text: String, val calls: List<ToolCall>, val raw: JsonElement?, val finish: String?)

/**
 * 带工具的请求和回复解析，三家各一套。请求以一份组好的 [Prompt] 打底（正文用预设组好的整段对话），
 * 后面接工具循环的 [Turn]；可以流式（[ToolStream] 逐行解析）也可以一次性（[reply]）。
 */
object ToolWire {
    private val json = Json { ignoreUnknownKeys = true }
    private val JSON_TYPE = "application/json".toMediaType()

    fun request(config: ModelConfig, system: String, turns: List<Turn>, tools: List<ToolSpec>): Request =
        request(config, Prompt(system, emptyList()), turns, tools)

    fun request(config: ModelConfig, whole: Prompt, turns: List<Turn>, tools: List<ToolSpec>, stream: Boolean = false): Request {
        val base = config.baseUrl.trim().trimEnd('/')
        val builder = Request.Builder()
        if (stream) builder.header("Accept", "text/event-stream")
        val sampling = whole.sampling ?: Sampling()
        val maxTokens = sampling.maxTokens?.coerceAtMost(config.maxTokens) ?: config.maxTokens
        val prompt = ContextWindow.fit(whole, config, maxTokens)
        val temperature = sampling.temperature ?: config.temperature
        // 工具循环里续接时，打底对话末尾的 assistant 预填只对第一轮有意义，去掉免得两个 assistant 连着。
        val messages = if (turns.isEmpty()) prompt.messages else prompt.messages.dropLastWhile { it.role == "assistant" }
        val lead = messages.takeWhile { it.role == "system" }
        val system = (listOf(prompt.system) + lead.map { it.text }).filter(String::isNotBlank).joinToString("\n\n")
        val rest = LlmWire.alternating(messages.drop(lead.size).map { if (it.role == "system") it.copy(role = "user") else it })
        val body = when (config.provider) {
            Provider.OPENAI -> {
                builder.url("$base/chat/completions").header("Authorization", "Bearer ${config.apiKey}")
                buildJsonObject {
                    put("model", config.model)
                    if (stream) {
                        put("stream", true)
                        putJsonObject("stream_options") { put("include_usage", true) }
                    }
                    put("max_tokens", maxTokens)
                    Thinking.apply(this, config, maxTokens)
                    temperature?.let { put("temperature", it) }
                    sampling.topP?.let { put("top_p", it) }
                    sampling.frequencyPenalty?.let { put("frequency_penalty", it) }
                    sampling.presencePenalty?.let { put("presence_penalty", it) }
                    putJsonArray("messages") {
                        if (prompt.system.isNotBlank()) addJsonObject { put("role", "system"); put("content", prompt.system) }
                        messages.forEach { message -> addJsonObject { put("role", message.role); put("content", message.text) } }
                        turns.forEach { turn ->
                            when (turn) {
                                is Turn.User -> addJsonObject { put("role", "user"); put("content", turn.text) }
                                is Turn.Assistant -> add(openAiAssistant(turn))
                                is Turn.Results -> {
                                    turn.results.forEach { (call, content) ->
                                        addJsonObject { put("role", "tool"); put("tool_call_id", call.id); put("content", content) }
                                    }
                                    turn.note?.let { note -> addJsonObject { put("role", "user"); put("content", note) } }
                                }
                            }
                        }
                    }
                    if (tools.isNotEmpty()) putJsonArray("tools") {
                        tools.forEach { tool ->
                            addJsonObject {
                                put("type", "function")
                                putJsonObject("function") { put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters) }
                            }
                        }
                    }
                }
            }
            Provider.RESPONSES -> {
                builder.url("$base/responses").header("Authorization", "Bearer ${config.apiKey}")
                buildJsonObject {
                    put("model", config.model)
                    if (stream) put("stream", true)
                    put("store", false)
                    put("max_output_tokens", maxTokens)
                    Thinking.apply(this, config, maxTokens)
                    if (config.reasoning == null) temperature?.let { put("temperature", it) }
                    if (config.reasoning == null) sampling.topP?.let { put("top_p", it) }
                    if (prompt.system.isNotBlank()) put("instructions", prompt.system)
                    putJsonArray("input") {
                        messages.forEach { message -> addJsonObject { put("role", message.role); put("content", message.text) } }
                        turns.forEach { turn ->
                            when (turn) {
                                is Turn.User -> addJsonObject { put("role", "user"); put("content", turn.text) }
                                // 不存服务端（store=false），回传时按正文和调用重建，不带服务端的条目 id。
                                is Turn.Assistant -> {
                                    if (turn.text.isNotEmpty()) addJsonObject { put("role", "assistant"); put("content", turn.text) }
                                    turn.calls.forEach { call ->
                                        addJsonObject { put("type", "function_call"); put("call_id", call.id); put("name", call.name); put("arguments", call.arguments.toString()) }
                                    }
                                }
                                is Turn.Results -> {
                                    turn.results.forEach { (call, content) ->
                                        addJsonObject { put("type", "function_call_output"); put("call_id", call.id); put("output", content) }
                                    }
                                    turn.note?.let { note -> addJsonObject { put("role", "user"); put("content", note) } }
                                }
                            }
                        }
                    }
                    if (tools.isNotEmpty()) putJsonArray("tools") {
                        tools.forEach { tool ->
                            addJsonObject { put("type", "function"); put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters) }
                        }
                    }
                }
            }
            Provider.CLAUDE -> {
                builder.url(if (base.endsWith("/v1")) "$base/messages" else "$base/v1/messages")
                builder.header("x-api-key", config.apiKey).header("anthropic-version", "2023-06-01")
                // 标了断点的打底消息保留成带 cache_control 的块（系统提示和末尾各占一个，这里最多两个）。
                val list = (if (rest.any { it.cache }) LlmWire.claudeMessages(messages.drop(lead.size).map { if (it.role == "system") it.copy(role = "user") else it }, 2).map { it as JsonObject }
                else rest.map { buildJsonObject { put("role", it.role); put("content", it.text) } }) + turns.map { turn ->
                    when (turn) {
                        is Turn.User -> buildJsonObject { put("role", "user"); put("content", turn.text) }
                        is Turn.Assistant -> buildJsonObject {
                            put("role", "assistant")
                            put("content", turn.raw ?: JsonArray(listOf(buildJsonObject { put("type", "text"); put("text", turn.text.ifEmpty { "…" }) })))
                        }
                        is Turn.Results -> buildJsonObject {
                            put("role", "user")
                            putJsonArray("content") {
                                turn.results.forEach { (call, content) ->
                                    addJsonObject { put("type", "tool_result"); put("tool_use_id", call.id); put("content", content) }
                                }
                                turn.note?.let { note -> addJsonObject { put("type", "text"); put("text", note) } }
                            }
                        }
                    }
                }
                buildJsonObject {
                    put("model", config.model)
                    if (stream) put("stream", true)
                    put("max_tokens", maxTokens)
                    val thinking = Thinking.apply(this, config, maxTokens)
                    if (!thinking) temperature?.let { put("temperature", it) }
                    if (!thinking) sampling.topP?.let { put("top_p", it) }
                    if (!thinking) sampling.topK?.let { put("top_k", it) }
                    // Claude 的提示词缓存要显式打断点：系统提示一个（连同前面的工具一起缓存，工作台各步共用），
                    // 最后一条消息一个（工具循环每轮只在末尾追加，上一轮整段都能命中）。不到起步长度时服务端自己忽略。
                    if (system.isNotBlank()) putJsonArray("system") { addJsonObject { put("type", "text"); put("text", system); put("cache_control", EPHEMERAL) } }
                    put("messages", JsonArray(cacheLast(merge(list, "content", ::claudeBlocks))))
                    if (tools.isNotEmpty()) putJsonArray("tools") {
                        tools.forEach { tool -> addJsonObject { put("name", tool.name); put("description", tool.description); put("input_schema", tool.parameters) } }
                    }
                }
            }
            Provider.GEMINI -> {
                val root = if (Regex("/v\\d+(beta|alpha)?$").containsMatchIn(base)) base else "$base/v1beta"
                builder.url(if (stream) "$root/models/${config.model}:streamGenerateContent?alt=sse" else "$root/models/${config.model}:generateContent")
                builder.header("x-goog-api-key", config.apiKey)
                fun text(role: String, text: String) = buildJsonObject { put("role", role); putJsonArray("parts") { addJsonObject { put("text", text) } } }
                val list = rest.map { text(if (it.role == "assistant") "model" else "user", it.text) } + turns.map { turn ->
                    when (turn) {
                        is Turn.User -> text("user", turn.text)
                        is Turn.Assistant -> turn.raw as? JsonObject ?: text("model", turn.text.ifEmpty { "…" })
                        is Turn.Results -> buildJsonObject {
                            put("role", "user")
                            putJsonArray("parts") {
                                turn.results.forEach { (call, content) ->
                                    addJsonObject { putJsonObject("functionResponse") { put("name", call.name); putJsonObject("response") { put("content", content) } } }
                                }
                                turn.note?.let { note -> addJsonObject { put("text", note) } }
                            }
                        }
                    }
                }
                buildJsonObject {
                    if (system.isNotBlank()) putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", system) } } }
                    put("contents", JsonArray(merge(list, "parts") { it as? JsonArray ?: JsonArray(emptyList()) }))
                    if (tools.isNotEmpty()) putJsonArray("tools") {
                        addJsonObject {
                            putJsonArray("functionDeclarations") {
                                tools.forEach { tool -> addJsonObject { put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters) } }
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

    /** Claude 和 Gemini 要求角色交替：相邻同角色的消息并成一条；两段都是纯文本时用空行接起来。 */
    private fun merge(list: List<JsonObject>, key: String, blocks: (JsonElement) -> JsonArray): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        for (item in list) {
            val last = out.lastOrNull()
            if (last == null || last["role"] != item["role"]) { out += item; continue }
            val a = last[key]
            val b = item[key]
            val joined = if (a is JsonPrimitive && b is JsonPrimitive) JsonPrimitive(a.content + "\n\n" + b.content) else JsonArray(blocks(a!!) + blocks(b!!))
            out[out.lastIndex] = JsonObject(last + (key to joined))
        }
        return out
    }

    private val EPHEMERAL = buildJsonObject { put("type", "ephemeral") }

    /** 给最后一条消息的最后一块打上缓存断点。 */
    private fun cacheLast(messages: List<JsonObject>): List<JsonObject> {
        val last = messages.lastOrNull() ?: return messages
        val blocks = claudeBlocks(last["content"] ?: return messages)
        val tail = blocks.lastOrNull() as? JsonObject ?: return messages
        // 思维块不能打断点。
        if ((tail["type"] as? JsonPrimitive)?.content?.endsWith("thinking") == true) return messages
        val marked = JsonArray(blocks.dropLast(1) + JsonObject(tail + ("cache_control" to EPHEMERAL)))
        return messages.dropLast(1) + JsonObject(last + ("content" to marked))
    }

    private fun claudeBlocks(content: JsonElement): JsonArray = when (content) {
        is JsonArray -> content
        is JsonPrimitive -> JsonArray(listOf(buildJsonObject { put("type", "text"); put("text", content.content) }))
        else -> JsonArray(emptyList())
    }

    /** OpenAI 兼容的助手消息：只回传标准字段和 reasoning_content（DeepSeek 推理模型在工具循环里要它）。 */
    private fun openAiAssistant(turn: Turn.Assistant): JsonObject {
        val raw = turn.raw as? JsonObject
        return buildJsonObject {
            put("role", "assistant")
            put("content", turn.text)
            raw?.get("reasoning_content")?.takeIf { it is JsonPrimitive }?.let { put("reasoning_content", it) }
            raw?.get("tool_calls")?.takeIf { it is JsonArray && it.isNotEmpty() }?.let { put("tool_calls", it) }
        }
    }

    fun reply(provider: Provider, body: String): ToolReply {
        val obj = json.parseToJsonElement(body) as? JsonObject ?: throw LlmException("回复不是 JSON 对象")
        (obj["error"] as? JsonObject)?.let { throw LlmException((it["message"] as? JsonPrimitive)?.contentOrNull ?: it.toString().take(300)) }
        return when (provider) {
            Provider.OPENAI -> {
                val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: throw LlmException("回复里没有 choices")
                val message = choice["message"] as? JsonObject ?: throw LlmException("回复里没有 message")
                val calls = (message["tool_calls"] as? JsonArray).orEmpty().mapNotNull { item ->
                    val call = item as? JsonObject ?: return@mapNotNull null
                    val function = call["function"] as? JsonObject ?: return@mapNotNull null
                    ToolCall(call.str("id") ?: "", function.str("name") ?: return@mapNotNull null, arguments(function["arguments"]))
                }
                ToolReply(message.str("content").orEmpty(), calls, message, choice.str("finish_reason"))
            }
            Provider.RESPONSES -> responsesReply((obj["output"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }, LlmWire.responsesFinish(obj))
            Provider.CLAUDE -> claudeReply(obj["content"] as? JsonArray ?: JsonArray(emptyList()), obj.str("stop_reason"))
            Provider.GEMINI -> {
                val candidate = (obj["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject ?: throw LlmException("回复里没有 candidates")
                geminiReply(candidate["content"] as? JsonObject, candidate.str("finishReason"))
            }
        }
    }

    internal fun claudeReply(content: JsonArray, finish: String?): ToolReply {
        val blocks = content.mapNotNull { it as? JsonObject }
        val text = blocks.filter { it.str("type") == "text" }.joinToString("") { it.str("text").orEmpty() }
        val calls = blocks.filter { it.str("type") == "tool_use" }.map { ToolCall(it.str("id").orEmpty(), it.str("name").orEmpty(), it["input"] as? JsonObject ?: JsonObject(emptyMap())) }
        return ToolReply(text, calls, content, finish)
    }

    /** Responses 的 output 条目：message 里的 output_text 是正文，function_call 是工具调用（arguments 是 JSON 字符串）。 */
    internal fun responsesReply(items: List<JsonObject>, finish: String?): ToolReply {
        val text = items.filter { it.str("type") == "message" }
            .flatMap { (it["content"] as? JsonArray).orEmpty().mapNotNull { part -> part as? JsonObject } }
            .filter { it.str("type") == "output_text" }
            .joinToString("") { it.str("text").orEmpty() }
        val calls = items.filter { it.str("type") == "function_call" }.map { ToolCall(it.str("call_id").orEmpty(), it.str("name").orEmpty(), arguments(it["arguments"])) }
        return ToolReply(text, calls, JsonArray(items), finish)
    }

    internal fun geminiReply(content: JsonObject?, finish: String?): ToolReply {
        val parts = (content?.get("parts") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val text = parts.filter { (it["thought"] as? JsonPrimitive)?.booleanOrNull != true }.mapNotNull { it.str("text") }.joinToString("")
        val calls = parts.mapIndexedNotNull { index, part ->
            val call = part["functionCall"] as? JsonObject ?: return@mapIndexedNotNull null
            ToolCall("call_$index", call.str("name").orEmpty(), call["args"] as? JsonObject ?: JsonObject(emptyMap()))
        }
        return ToolReply(text, calls, content, finish)
    }

    /** OpenAI 的 arguments 是 JSON 字符串；解析不了时整段放进 _raw，交给工具报错。 */
    internal fun arguments(element: JsonElement?): JsonObject = when (element) {
        is JsonObject -> element
        is JsonPrimitive -> runCatching { json.parseToJsonElement(element.content.ifBlank { "{}" }) as? JsonObject }.getOrNull()
            ?: JsonObject(mapOf("_raw" to element))
        else -> JsonObject(emptyMap())
    }

    internal fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
}

/**
 * 流式工具回复的拼装：逐行喂 SSE 的 data，[feed] 返回可以马上显示的正文增量，[finish] 拼出和非流式一样的 [ToolReply]。
 * OpenAI 的工具调用按 index 分片、arguments 逐段拼；Claude 按内容块（文本、工具、思考和签名）；Gemini 每块带完整的 parts。
 */
class ToolStream(private val provider: Provider) {
    private val json = Json { ignoreUnknownKeys = true }
    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private var finish: String? = null

    private class Call(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())
    private val calls = sortedMapOf<Int, Call>()

    private class Block(val start: JsonObject) {
        val text = StringBuilder()
        val input = StringBuilder()
        val signature = StringBuilder()
    }
    private val blocks = sortedMapOf<Int, Block>()

    private val parts = mutableListOf<JsonObject>()

    fun feed(data: String): String? {
        val obj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return null
        (obj["error"] as? JsonObject)?.let { throw LlmException((it["message"] as? JsonPrimitive)?.contentOrNull ?: it.toString().take(300)) }
        return when (provider) {
            Provider.OPENAI -> openAi(obj)
            Provider.RESPONSES -> responses(obj)
            Provider.CLAUDE -> claude(obj)
            Provider.GEMINI -> gemini(obj)
        }?.also { text.append(it) }
    }

    private fun openAi(obj: JsonObject): String? {
        val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { finish = it }
        val delta = choice["delta"] as? JsonObject ?: return null
        (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull?.let { reasoning.append(it) }
        (delta["tool_calls"] as? JsonArray).orEmpty().forEachIndexed { position, item ->
            val part = item as? JsonObject ?: return@forEachIndexed
            val call = calls.getOrPut((part["index"] as? JsonPrimitive)?.intOrNull ?: position) { Call() }
            (part["id"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)?.let { call.id = it }
            val function = part["function"] as? JsonObject ?: return@forEachIndexed
            (function["name"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)?.let { call.name = it }
            (function["arguments"] as? JsonPrimitive)?.contentOrNull?.let { call.args.append(it) }
        }
        return (delta["content"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)
    }

    private val items = mutableListOf<JsonObject>()

    private fun responses(obj: JsonObject): String? {
        LlmWire.responsesError(obj)?.let { throw LlmException(it) }
        LlmWire.responsesFinish(obj)?.let { finish = it }
        return when (obj.type()) {
            "response.output_text.delta" -> (obj["delta"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)
            "response.output_item.done" -> { (obj["item"] as? JsonObject)?.takeIf { it.type() == "function_call" }?.let(items::add); null }
            else -> null
        }
    }

    private fun claude(obj: JsonObject): String? {
        val index = (obj["index"] as? JsonPrimitive)?.intOrNull
        when ((obj["type"] as? JsonPrimitive)?.contentOrNull) {
            "content_block_start" -> {
                val start = obj["content_block"] as? JsonObject ?: return null
                blocks[index ?: blocks.size] = Block(start)
                return (start["text"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() && start.type() == "text" }
                    ?.also { blocks[index ?: (blocks.size - 1)]!!.text.append(it) }
            }
            "content_block_delta" -> {
                val block = blocks[index ?: return null] ?: return null
                val delta = obj["delta"] as? JsonObject ?: return null
                fun field(key: String) = (delta[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
                when (delta.type()) {
                    "text_delta" -> return field("text").also { block.text.append(it) }.ifEmpty { null }
                    "input_json_delta" -> block.input.append(field("partial_json"))
                    "thinking_delta" -> block.text.append(field("thinking"))
                    "signature_delta" -> block.signature.append(field("signature"))
                }
            }
            "message_delta" -> ((obj["delta"] as? JsonObject)?.get("stop_reason") as? JsonPrimitive)?.contentOrNull?.let { finish = it }
        }
        return null
    }

    private fun gemini(obj: JsonObject): String? {
        val candidate = (obj["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        (candidate["finishReason"] as? JsonPrimitive)?.contentOrNull?.let { finish = it }
        val incoming = ((candidate["content"] as? JsonObject)?.get("parts") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        parts += incoming
        return incoming.filter { (it["thought"] as? JsonPrimitive)?.booleanOrNull != true }.mapNotNull { (it["text"] as? JsonPrimitive)?.contentOrNull }
            .joinToString("").ifEmpty { null }
    }

    fun finish(): ToolReply = when (provider) {
        Provider.OPENAI -> {
            val list = calls.values.filter { it.name.isNotEmpty() }
            val raw = buildJsonObject {
                put("role", "assistant")
                put("content", text.toString())
                if (reasoning.isNotEmpty()) put("reasoning_content", reasoning.toString())
                if (list.isNotEmpty()) putJsonArray("tool_calls") {
                    list.forEach { call ->
                        addJsonObject {
                            put("id", call.id); put("type", "function")
                            putJsonObject("function") { put("name", call.name); put("arguments", call.args.toString()) }
                        }
                    }
                }
            }
            ToolReply(text.toString(), list.map { ToolCall(it.id, it.name, ToolWire.arguments(JsonPrimitive(it.args.toString()))) }, raw, finish)
        }
        Provider.RESPONSES -> ToolWire.responsesReply(items, finish).copy(text = text.toString())
        Provider.CLAUDE -> ToolWire.claudeReply(
            JsonArray(
                blocks.values.mapNotNull { block ->
                    when (block.start.type()) {
                        "text" -> block.text.toString().takeIf(String::isNotEmpty)?.let { buildJsonObject { put("type", "text"); put("text", it) } }
                        "tool_use" -> JsonObject(block.start + ("input" to ToolWire.arguments(JsonPrimitive(block.input.toString()))))
                        "thinking" -> buildJsonObject { put("type", "thinking"); put("thinking", block.text.toString()); put("signature", block.signature.toString()) }
                        else -> block.start
                    }
                },
            ),
            finish,
        )
        Provider.GEMINI -> ToolWire.geminiReply(buildJsonObject { put("role", "model"); put("parts", JsonArray(parts)) }, finish)
    }

    private fun JsonObject.type() = (this["type"] as? JsonPrimitive)?.contentOrNull
}
