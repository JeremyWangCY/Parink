package dev.gorp.app.chat

import dev.gorp.app.data.llm.LlmClient
import dev.gorp.app.data.llm.ModelConfig
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import dev.gorp.app.data.llm.ToolCall
import dev.gorp.app.data.llm.ToolReply
import dev.gorp.app.data.llm.ToolSpec
import dev.gorp.app.data.llm.Turn
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * 带工具的 agent 循环：模型调工具就执行、把结果交回去，直到给出不调工具的答复；
 * 答复交给 parse 校验，不过就把原因交回去改。工具次数用完后不再给工具，要它直接答。
 * 打底可以是一条任务（工作台），也可以是预设组好的整段对话（构思、正文）；给了 onText 就流式，边写边显示。
 */
class Agent(private val complete: suspend (ModelConfig, Prompt, List<Turn>, List<ToolSpec>, ((String) -> Unit)?) -> ToolReply) {
    constructor(client: LlmClient) : this({ config, base, turns, tools, onText -> client.complete(config, base, turns, tools, onText) })

    /** 一个工具：[describe] 是给界面看的一行（“搜索：龙族”），[run] 的返回交给模型，出错就把错误当结果。 */
    /** [cached]：只读、同样参数结果不变的工具；同一次运行里重复调用直接给上次的结果（插件工具可能有副作用，不缓存）。 */
    /** [book]：查世界书的工具（list_book / read_entries），不占 maxCalls，单独记进 [dev.gorp.app.data.llm.Meter] 的 bookReads；只防失控，最多 [BOOK_CALLS] 次。 */
    /** [local]：查本地资料的工具（世界书、记录表、变量、历史），传了 localCalls 时合计不超过那个数；联网和插件工具不算。查书工具默认就是本地的。 */
    class Tool(val spec: ToolSpec, val describe: (JsonObject) -> String, val cached: Boolean = false, val book: Boolean = false, val local: Boolean = book, val run: suspend (JsonObject) -> String)

    suspend fun <T> run(
        config: ModelConfig,
        system: String,
        task: String,
        tools: List<Tool>,
        onCall: (String) -> Unit = {},
        maxCalls: Int = MAX_CALLS,
        stop: () -> Boolean = { false },
        localCalls: Int? = null,
        /** 不为 null 就走流式；工作台传空回调，只为让中转网关一直有数据、不因长时间没响应掐断（504）。 */
        onText: ((String) -> Unit)? = null,
        onRetry: (String) -> Unit = {},
        parse: (String) -> T,
    ): T = run(config, Prompt(system, listOf(PromptMessage("user", task))), tools, onCall, onText, maxCalls, stop, localCalls, onRetry, parse)

    /** [onText] 收到的是这一轮到目前为止的全文；这一轮转去调工具时收到空串。[stop] 为真（例如用量到了预算）时同工具次数用完：不再给工具。 */
    suspend fun <T> run(
        config: ModelConfig,
        base: Prompt,
        tools: List<Tool>,
        onCall: (String) -> Unit = {},
        onText: ((String) -> Unit)? = null,
        maxCalls: Int = MAX_CALLS,
        stop: () -> Boolean = { false },
        /** 本地查资料工具（[Tool.local]）这次运行合计最多调几次；null 不单独限（只受 [maxCalls] / [BOOK_CALLS] 管）。用完不算失败，只是不再给本地工具。 */
        localCalls: Int? = null,
        /** 产出没过 [parse] 或空着、要交回去重来时，带着原因调一次（工作台记重试次数）。 */
        onRetry: (String) -> Unit = {},
        parse: (String) -> T,
    ): T {
        val byName = tools.associateBy { it.spec.name }
        val turns = mutableListOf<Turn>()
        var calls = 0
        var reads = 0
        var locals = 0
        var failures = 0
        // 借鉴 ElecKoi 的“同一轮不要重复相同搜索”：重复调用不再执行，也不再把整段结果塞进上下文。
        val seen = mutableSetOf<String>()
        var feedback: String? = null
        while (true) {
            // 一般工具次数用完后只留查书的工具；查书的也到了上限就都不给；本地查询次数用完就只留联网和插件这类工具。
            val localLeft = localCalls == null || locals < localCalls
            fun open(tool: Tool) = (if (tool.book) reads < BOOK_CALLS else calls < maxCalls) && (!tool.local || localCalls == null || locals < localCalls)
            val offer = if (stop()) emptyList() else tools.filter(::open).map { it.spec }
            val shown = StringBuilder()
            val stream = onText?.let { show -> { delta: String -> shown.append(delta); show(shown.toString()) } }
            val reply = try {
                complete(config, base, turns, offer, stream)
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                // 网络和接口错误：临时的 LlmClient 已经退避重试过，到这里就是重试也没好；原样抛出，
                // 不占「产出不合格」的修正次数，调用方也能分清是连不上还是结果不对。
                throw e
            } catch (e: Exception) {
                feedback = e.message ?: e.javaClass.simpleName
                if (++failures >= ATTEMPTS) throw IllegalStateException(feedback)
                continue
            }
            if (reply.calls.isNotEmpty() && offer.isNotEmpty()) {
                if (shown.isNotEmpty()) onText?.invoke("")
                turns += Turn.Assistant(reply.text, reply.calls, reply.raw)
                val results = reply.calls.map { call ->
                    val tool = byName[call.name]
                    val key = call.name + call.arguments.toString()
                    // 同一批里一次叫了好几个本地工具，也只执行到上限为止，多出来的不执行。
                    if (tool?.local == true && localCalls != null && locals >= localCalls) return@map call to LOCAL_SPENT
                    if (tool?.book == true) reads++ else calls++
                    if (tool?.local == true) locals++
                    call to if (tool?.cached == true && key in seen) "（同样的参数前面已经查过，结果见上文，不再重复）"
                    else execute(tool, call, onCall).also { seen += key }
                }
                val note = when {
                    stop() || tools.none(::open) -> "工具次数用完了，根据已有的资料直接给出最终结果。"
                    localLeft && localCalls != null && locals >= localCalls -> LOCAL_SPENT
                    calls >= maxCalls -> "其他工具次数用完了，还可以查世界书；查完直接给出最终结果。"
                    else -> null
                }
                turns += Turn.Results(results, note)
                continue
            }
            if (reply.text.isBlank()) {
                feedback = "没有输出（结束原因：${reply.finish ?: "未知"}）"
                if (++failures >= ATTEMPTS) throw IllegalStateException(feedback)
                onRetry(feedback!!)
                nudge(turns, "上次没有输出就停了。直接给出最终结果。")
                continue
            }
            try {
                return parse(reply.text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                feedback = e.message ?: e.javaClass.simpleName
                if (++failures >= ATTEMPTS) throw IllegalStateException(feedback)
                onRetry(feedback!!)
                turns += Turn.Assistant(reply.text, emptyList(), null)
                turns += Turn.User("上面的结果有问题：$feedback\n请修正后重新输出完整结果。")
            }
        }
    }

    private suspend fun execute(tool: Tool?, call: ToolCall, onCall: (String) -> Unit): String {
        if (tool == null) return "错误：没有工具 ${call.name}"
        val context = kotlin.coroutines.coroutineContext
        context[dev.gorp.app.data.llm.Meter]?.let { meter -> if (tool.book) meter.bookRead(context[dev.gorp.app.data.llm.StageName]?.name) else meter.tool(context[dev.gorp.app.data.llm.StageName]?.name) }
        onCall(runCatching { tool.describe(call.arguments) }.getOrDefault(call.name))
        return try {
            tool.run(call.arguments).take(RESULT_LIMIT)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "错误：${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** 最后一轮是用户或工具结果时把提示并进去，保持轮次交替。 */
    private fun nudge(turns: MutableList<Turn>, text: String) {
        when (val last = turns.lastOrNull() ?: return run { turns += Turn.User(text) }) {
            is Turn.User -> turns[turns.lastIndex] = Turn.User(last.text + "\n\n" + text)
            is Turn.Results -> turns[turns.lastIndex] = last.copy(note = listOfNotNull(last.note, text).joinToString("\n"))
            is Turn.Assistant -> turns += Turn.User(text)
        }
    }

    companion object {
        const val MAX_CALLS = 24
        private const val ATTEMPTS = 3
        const val RESULT_LIMIT = 8000
        /** 查书工具的安全阀：只防模型死循环，正常用不满（用户要求不限查询次数）。 */
        const val BOOK_CALLS = 64
        /** 构思、正文里联网、插件这类不计入 [LOCAL_CALLS] 的工具的安全阀，只防死循环。 */
        const val SAFETY_CALLS = 64
        /** 构思、正文每轮各自查本地资料（世界书、记录表、变量、历史）的上限。 */
        const val LOCAL_CALLS = 20
        /** 本地查询次数用完时给模型的话（也作为多出来的调用的结果）。 */
        const val LOCAL_SPENT = "本地查询次数已用完，直接用已有资料继续。"

        /** 拼一个工具；[params] 是 名字 → (类型, 说明)，[required] 是必填的名字。 */
        fun tool(
            name: String,
            description: String,
            params: Map<String, Pair<String, String>>,
            required: List<String> = params.keys.toList(),
            describe: (JsonObject) -> String,
            /** 有副作用的工具（例如出图）传 false。 */
            cached: Boolean = true,
            book: Boolean = false,
            local: Boolean = book,
            run: suspend (JsonObject) -> String,
        ) = Tool(
            ToolSpec(
                name, description,
                buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") {
                        params.forEach { (key, value) -> putJsonObject(key) { put("type", value.first); put("description", value.second) } }
                    }
                    putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
                },
            ),
            describe, cached = cached, book = book, local = local, run = run,
        )

        fun JsonObject.string(key: String): String =
            (this[key] as? JsonPrimitive)?.contentOrNull ?: throw IllegalArgumentException("缺参数 $key")

        fun JsonObject.optString(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

        fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
    }
}
