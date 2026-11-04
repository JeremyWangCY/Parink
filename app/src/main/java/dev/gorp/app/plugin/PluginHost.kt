package dev.gorp.app.plugin

import android.content.Context
import android.util.Log
import androidx.concurrent.futures.await
import dev.gorp.app.chat.Agent
import dev.gorp.app.data.llm.LlmClient
import dev.gorp.app.data.llm.ModelSettings
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import dev.gorp.app.template.JsSandbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Headers.Companion.toHeaders
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 跑插件：每次事件新开一个隔离环境，载入运行时和插件原文，调 `__gorpStart`。
 * 插件要联网或调模型时运行时会把请求交回来，这里按权限办完再 `__gorpResume`，直到处理函数结束。
 * 插件出错不影响游玩：轮次钩子失败只记日志并弹一条提示。
 * 内置插件（[BuiltinPlugin]）在 App 启动时 [bind] 进来，和外部插件走同一套开关和钩子：先内置、后外部。
 */
class PluginHost(
    context: Context,
    val store: PluginStore,
    private val client: LlmClient,
    private val settings: ModelSettings,
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).followRedirects(false).build(),
) {
    private val context = context.applicationContext
    private val runtime by lazy { this.context.assets.open("plugin/runtime.js").bufferedReader().use { it.readText() } }

    /** 一条给对话界面的效果，[chatId] 为 null 时是全局的（比如设置页里试跑）。 */
    data class Notice(val chatId: String?, val plugin: String, val effect: PluginEffect)

    private val notices = MutableSharedFlow<Notice>(extraBufferCapacity = 32)
    val effects: SharedFlow<Notice> = notices

    /**
     * 内置插件往对话界面发一条效果（填输入框、弹提示）。
     * 和外部插件的 effects 走同一条流，界面那边只有一份处理。
     */
    fun notify(chatId: String?, plugin: String, effect: PluginEffect) {
        notices.tryEmit(Notice(chatId, plugin, effect))
    }

    /** 交给插件的上下文：[full] 多了最近几楼和变量，只给有 chat 权限的插件。 */
    class Ctx(val base: JsonObject, val full: JsonObject) {
        fun of(manifest: PluginManifest) = if (manifest.allows(Permission.CHAT)) full else base
    }

    class PluginException(message: String) : Exception(message)

    private val bound = java.util.concurrent.ConcurrentHashMap<String, BuiltinPlugin>()

    fun bind(vararg plugins: BuiltinPlugin) = plugins.forEach { bound[it.manifest.id] = it }

    /** 开着的内置插件，按 [Builtins.ALL] 的顺序。 */
    private fun builtins() = store.enabled().filter { it.builtin }.mapNotNull { bound[it.id] }

    private fun external() = store.enabled().filterNot { it.builtin }

    /** 正文之前：内置插件的注记在前，外部插件的在后（各带插件名）。要跑外部插件时先调 [onExternal]（界面切到“插件”阶段）。 */
    suspend fun promptNotes(turn: BuiltinPlugin.Turn, onExternal: () -> Unit = {}): String? {
        val own = builtins().mapNotNull { plugin -> builtin(plugin) { plugin.prompt(turn) }?.trim()?.ifBlank { null } }
        val others = if (external().any { "prompt" in it.hooks }) { onExternal(); promptNotes(turn.chatId, turn.ctx) } else null
        return (own + listOfNotNull(others)).joinToString("\n\n").ifBlank { null }
    }

    /** 构思和正文的工具：内置插件的在前；名字重了前面的优先。 */
    fun tools(turn: BuiltinPlugin.Turn): List<Agent.Tool> {
        val own = builtins().flatMap { plugin -> runCatching { plugin.tools(turn) }.onFailure { Log.w(TAG, "${plugin.manifest.id} 出错：${it.message}") }.getOrDefault(emptyList()) }
        val names = own.map { it.spec.name }.toSet()
        return own + tools(turn.chatId, turn.ctx).filter { it.spec.name !in names }
    }

    /** 落楼之后：先内置（剧本、候选选项、插图），再外部。 */
    suspend fun afterReply(turn: BuiltinPlugin.Turn) {
        builtins().forEach { plugin -> builtin(plugin) { plugin.afterReply(turn) } }
        if (external().none { "reply" in it.hooks }) return
        turn.phase("插件")
        afterReply(turn.chatId, turn.ctx)
    }

    private suspend fun <T> builtin(plugin: BuiltinPlugin, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "${plugin.manifest.id} 出错：${e.message}")
        null
    }

    /** 正文之前：有 prompt 钩子的外部插件各给一段要加进提示词的话。 */
    private suspend fun promptNotes(chatId: String, ctx: Ctx): String? = external().filter { "prompt" in it.hooks }.mapNotNull { manifest ->
        val result = guarded(chatId, manifest) { run(manifest, "prompt", ctx.of(manifest), chatId) } ?: return@mapNotNull null
        val notes = (result as? JsonPrimitive)?.contentOrNull ?: ((result as? JsonObject)?.get("notes") as? JsonPrimitive)?.contentOrNull
        notes?.trim()?.take(NOTES_LIMIT)?.ifBlank { null }?.let { "【插件 · ${manifest.name}】\n$it" }
    }.joinToString("\n\n").ifBlank { null }

    private suspend fun afterReply(chatId: String, ctx: Ctx) {
        external().filter { "reply" in it.hooks }.forEach { manifest ->
            guarded(chatId, manifest) { run(manifest, "reply", ctx.of(manifest), chatId) }
        }
    }

    private fun tools(chatId: String, ctx: Ctx): List<Agent.Tool> {
        val seen = mutableSetOf<String>()
        return external().filter { it.allows(Permission.TOOLS) }.flatMap { manifest ->
            manifest.tools.filter { seen.add(it.name) }.map { spec ->
                Agent.Tool(spec, describe = { "${manifest.name} · ${spec.name}" }) { args ->
                    val payload = buildJsonObject { put("args", args); put("ctx", ctx.of(manifest)) }
                    when (val result = run(manifest, "tool:${spec.name}", payload, chatId)) {
                        null, JsonNull -> "（没有结果）"
                        is JsonPrimitive -> result.content
                        else -> result.toString()
                    }
                }
            }
        }
    }

    /** 插件面板：[action] 为 null 是打开时的首屏，否则是点了哪个按钮，[values] 是面板上各输入的值。 */
    suspend fun panel(chatId: String?, manifest: PluginManifest, ctx: Ctx?, action: String?, values: Map<String, JsonElement>): List<PanelNode> {
        if (manifest.builtin) return bound[manifest.id]?.panel(action, values, chatId, ctx).orEmpty()
        if (!manifest.allows(Permission.UI)) throw PluginException("这个插件没有界面")
        val payload = buildJsonObject {
            ctx?.of(manifest)?.forEach { (key, value) -> put(key, value) }
            put("action", action?.let(::JsonPrimitive) ?: JsonNull)
            put("values", JsonObject(values))
        }
        return Plugins.panel(run(manifest, "panel", payload, chatId))
    }

    private suspend fun guarded(chatId: String, manifest: PluginManifest, block: suspend () -> JsonElement?): JsonElement? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "${manifest.id} 出错：${e.message}")
        notices.tryEmit(Notice(chatId, manifest.name, PluginEffect.Toast("出错：${e.message ?: e.javaClass.simpleName}")))
        null
    }

    /** 跑一次事件，返回处理函数的返回值（没有这个处理函数就是 null）。 */
    suspend fun run(manifest: PluginManifest, event: String, payload: JsonObject, chatId: String?): JsonElement? {
        val source = withContext(Dispatchers.IO) { store.source(manifest.id) } ?: throw PluginException("插件文件不见了")
        val storage = withContext(Dispatchers.IO) { store.storage(manifest.id) }
        val box = JsSandbox.connect(context)
        val done: JsonObject = try {
            JsSandbox.isolate(box, MAX_HEAP).use { isolate ->
                withTimeout<JsonObject>(TOTAL_MS) {
                    isolate.evaluateJavaScriptAsync(runtime).await()
                    isolate.evaluateJavaScriptAsync("$source\n;0").await()
                    var reply = isolate.evaluateJavaScriptAsync("__gorpStart(${q(event)},${q(payload.toString())},${q(storage)})").await()
                    var rounds = 0
                    val budget = Budget()
                    while (true) {
                        val step = Json.parseToJsonElement(reply) as JsonObject
                        if ((step["done"] as? JsonPrimitive)?.booleanOrNull == true) break
                        if (++rounds > MAX_ROUNDS) throw PluginException("请求次数太多")
                        val requests = (step["requests"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                        val responses = coroutineScope { requests.map { async { answer(manifest, it, budget) } }.awaitAll() }
                        reply = isolate.evaluateJavaScriptAsync("__gorpResume(${q(JsonArray(responses).toString())})").await()
                    }
                    Json.parseToJsonElement(reply) as JsonObject
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw PluginException("运行超时")
        } catch (e: CancellationException) {
            throw e
        } catch (e: PluginException) {
            throw e
        } catch (e: Exception) {
            // 插件自己的语法错、运行错会以 EvaluationFailedException 抛出；沙箱进程死了下次重连。
            if (e !is androidx.javascriptengine.EvaluationFailedException) JsSandbox.reset()
            throw PluginException(e.message ?: e.javaClass.simpleName)
        }
        (done["logs"] as? JsonArray)?.forEach { Log.i(TAG, "${manifest.id}: ${(it as? JsonPrimitive)?.contentOrNull}") }
        Plugins.effects(done["effects"]).forEach { effect ->
            if (effect is PluginEffect.Toast || manifest.allows(Permission.SEND)) notices.tryEmit(Notice(chatId, manifest.name, effect))
        }
        if (manifest.allows(Permission.STORAGE)) {
            val next = done["storage"]?.toString() ?: "{}"
            if (next != storage) withContext(Dispatchers.IO) { store.saveStorage(manifest.id, next) }
        }
        if ((done["ok"] as? JsonPrimitive)?.booleanOrNull != true) {
            throw PluginException((done["error"] as? JsonPrimitive)?.contentOrNull ?: "插件出错")
        }
        return done["result"]?.takeUnless { it is JsonNull }
    }

    private class Budget(var asks: Int = 0, var fetches: Int = 0)

    /** 办一个请求，返回 {id, value} 或 {id, error}。 */
    private suspend fun answer(manifest: PluginManifest, request: JsonObject, budget: Budget): JsonObject {
        val id = request["id"] ?: JsonNull
        fun string(key: String) = (request[key] as? JsonPrimitive)?.contentOrNull
        return try {
            val value: JsonElement = when (string("kind")) {
                "fetch" -> {
                    val url = string("url").orEmpty()
                    if (!Plugins.hostAllowed(manifest, url)) throw PluginException("没有权限访问 $url")
                    if (++budget.fetches > MAX_FETCHES) throw PluginException("联网次数太多")
                    fetch(url, string("method") ?: "GET", request["headers"] as? JsonObject, string("body"))
                }
                "ask" -> {
                    if (!manifest.allows(Permission.MODEL)) throw PluginException("没有调用模型的权限")
                    if (++budget.asks > MAX_ASKS) throw PluginException("调用模型次数太多")
                    JsonPrimitive(ask(request["messages"] as? JsonArray, string("system")))
                }
                else -> throw PluginException("不认识的请求")
            }
            buildJsonObject { put("id", id); put("value", value) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            buildJsonObject { put("id", id); put("error", e.message ?: e.javaClass.simpleName) }
        }
    }

    private suspend fun fetch(url: String, method: String, headers: JsonObject?, body: String?): JsonObject = withContext(Dispatchers.IO) {
        val headerMap = headers.orEmpty().mapNotNull { (key, value) -> (value as? JsonPrimitive)?.contentOrNull?.let { key to it } }.toMap()
        val type = headerMap.entries.firstOrNull { it.key.equals("content-type", ignoreCase = true) }?.value ?: "text/plain; charset=utf-8"
        val requestBody = body?.takeIf { method !in setOf("GET", "HEAD") }?.toRequestBody(type.toMediaTypeOrNull())
        val request = Request.Builder().url(url).headers(headerMap.toHeaders()).method(method, requestBody).build()
        http.newCall(request).execute().use { response ->
            val source = response.body?.source()
            source?.request(MAX_BODY + 1L)
            val bytes = source?.buffer?.let { buffer -> buffer.readByteArray(minOf(buffer.size, MAX_BODY.toLong())) } ?: ByteArray(0)
            buildJsonObject {
                put("status", response.code)
                put("headers", JsonObject(response.headers.toMultimap().mapValues { JsonPrimitive(it.value.joinToString(", ")) }))
                put("body", bytes.toString(Charsets.UTF_8))
            }
        }
    }

    private suspend fun ask(messages: JsonArray?, system: String?): String {
        val config = settings.resolve(null)
        if (!config.ready) throw PluginException("还没有配置模型")
        val turns = messages.orEmpty().mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val role = (obj["role"] as? JsonPrimitive)?.contentOrNull?.takeIf { it == "user" || it == "assistant" } ?: "user"
            val content = (obj["content"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            PromptMessage(role, content.take(ASK_LIMIT))
        }
        if (turns.isEmpty()) throw PluginException("ask 没有内容")
        return client.complete(config, Prompt(system.orEmpty(), turns), emptyList(), emptyList()).text
    }

    private fun q(text: String) = JsonPrimitive(text).toString()

    private companion object {
        const val TAG = "GoRPPlugin"
        const val MAX_HEAP = 64L shl 20
        const val TOTAL_MS = 60_000L
        const val MAX_ROUNDS = 40
        const val MAX_FETCHES = 20
        const val MAX_ASKS = 5
        const val MAX_BODY = 1 shl 20
        const val ASK_LIMIT = 20_000
        const val NOTES_LIMIT = 4000
    }
}
