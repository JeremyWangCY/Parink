package dev.gorp.app.data.card

import dev.gorp.app.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import dev.gorp.app.chat.BookEdits
import dev.gorp.app.data.memory.Sheet
import java.io.File

/**
 * 工作台对一张卡的改造结果：各阶段的本卡要求、记录表格的结构、优化过的正则、世界书改动。原卡文件不动，
 * 存在 profiles/<卡 id>.json，卡设置里关掉「用改造结果」就回到原样。
 */
class CardProfiles(private val root: File) {
    @Serializable
    data class Profile(
        /** 通读后的结构分析，后面各步和查看用。 */
        val analysis: String = "",
        val plan: String = "",
        val write: String = "",
        val update: String = "",
        /** 旧版「总结」阶段的本卡要求：总结阶段已取消，读取时并进填表要求（[dev.gorp.app.chat.ChatEngine] 的 updateGuide），不再单独生成或展示。 */
        val summary: String = "",
        /** 按这张卡调整过的记录表；null 用卡设置里选的模板。 */
        val sheets: List<Sheet>? = null,
        /** ST 格式的 regex_scripts，替换卡自带的；null 表示沿用卡的。 */
        val regex: JsonArray? = null,
        val model: String = "",
        val createdAt: Long = 0,
        /** 改造前定下的目标、红线和验收项。 */
        val contract: Contract? = null,
        /** 验收结果，没过的项在卡设置里提示。 */
        val review: List<Check>? = null,
        /** 对合并后世界书的逐条改动；null 表示不改。 */
        val book: List<BookEdits.Edit>? = null,
        /** 初始化之后按用户要求做的改造，从旧到新；每次记下改之前的世界书改动和阶段要求，好撤销。 */
        val customs: List<Custom> = emptyList(),
        /** 改写成统一标签的开场白，按开场白 id（primary / alternate:N）；没有的沿用卡的。 */
        val openings: Map<String, String>? = null,
        /** 初始化时同步过首楼的已有对话：对话 id → 同步前的首楼原文，重置时恢复。 */
        val beforeFloors: Map<String, String>? = null,
        /** 正文评审的本卡要求（[review] 已被验收结果占用）；旧档案没有这一项时为空。 */
        val reviewGuide: String = "",
        /** 初始化对正文预设的优化（开关覆盖和改写，不写回预设文件）；旧档案没有就是 null，照原样用预设。 */
        val tune: dev.gorp.app.chat.PresetTune? = null,
        /** 初始化按这张卡定的每轮字数区间；卡设置里改过就以设置为准。旧档案没有就是 null，不限。 */
        val words: CardSetups.Words? = null,
        /** 插图 agent 的本卡指引（卡设置里「插图」阶段的「本卡要求」）。 */
        val image: String = "",
    ) {
        /** 撤销最近一次改造：五段要求、世界书、开场白恢复成改之前的；旧记录没存的那几段保持现在的。 */
        fun undoLast(): Profile {
            val last = customs.lastOrNull() ?: return this
            return copy(
                book = last.beforeBook,
                plan = last.beforePlan,
                write = last.beforeWrite,
                update = last.beforeUpdate ?: update,
                summary = last.beforeSummary ?: summary,
                reviewGuide = last.beforeReview ?: reviewGuide,
                openings = last.beforeOpenings,
                customs = customs.dropLast(1),
            )
        }

        /**
         * 回到第 [index] 次改造之前：保留前 [index] 条记录，之后历次改造的结果和记录一起丢掉。
         * 逐条退回而不是直接取那条的快照，旧记录里没存全的字段（[Custom.beforeUpdate] 等）才能按原有的兼容口径走。
         */
        fun undoTo(index: Int): Profile {
            require(index in 0..customs.size) { "没有这一版：$index" }
            var state = this
            repeat(customs.size - index) { state = state.undoLast() }
            return state
        }
    }

    @Serializable
    data class Custom(
        val request: String,
        val result: String,
        val at: Long,
        val beforeBook: List<BookEdits.Edit>? = null,
        val beforePlan: String = "",
        val beforeWrite: String = "",
        /** 评审给的分（0~10），和最后仍没解决的问题。 */
        val score: Int? = null,
        val issues: List<String> = emptyList(),
        /** 改之前的改写开场白，和这次同步过首楼的对话的旧首楼（对话 id → 原文），撤销时一起恢复。 */
        val beforeOpenings: Map<String, String>? = null,
        val beforeFloors: Map<String, String>? = null,
        /** 这次改造的用量，按阶段（改造、评审、开场白）。 */
        val spent: Map<String, Spent> = emptyMap(),
        /** 改之前的填表、总结、评审要求；null 是旧版记录（那时改造不动这三段），撤销时保持现值。 */
        val beforeUpdate: String? = null,
        val beforeSummary: String? = null,
        val beforeReview: String? = null,
    )

    /** 工作台一步花掉的：请求、工具调用、输入/输出 token、耗时（毫秒）。 */
    @Serializable
    data class Spent(val requests: Int = 0, val tools: Int = 0, val input: Int = 0, val output: Int = 0, val millis: Long = 0, val cached: Int = 0) {
        operator fun plus(other: Spent) = Spent(requests + other.requests, tools + other.tools, input + other.input, output + other.output, millis + other.millis, cached + other.cached)

        /** 输入里缓存命中的比例（0–100）；没拿到输入用量时 null。 */
        val hitRate: Int? get() = if (input > 0) cached * 100 / input else null

        /** 耗时，单独拿出来：标题右边只放得下这一项，其余数字留给详情。 */
        fun time(): String = if (millis >= 60_000) "${millis / 60_000}m${millis / 1000 % 60}s" else "${millis / 1000}s"

        /**
         * 「输入 12.3k tok · 输出 1.2k tok · 缓存命中 80% · 用时 45s」。
         * 原来写作「12.3k/1.2k · 命中 80% · 45s」——数字没有主语也没有单位，读的人只能猜哪个是输入。
         */
        fun brief(): String {
            val usage = if (input + output > 0) {
                "输入 ${Format.number(input)} tok · 输出 ${Format.number(output)} tok · 缓存命中 $hitRate%"
            } else "$requests 次请求"
            return "$usage · 用时 ${time()}"
        }

        companion object {
            fun of(stage: dev.gorp.app.data.llm.Meter.Stage) = Spent(stage.requests, stage.tools, stage.input, stage.output, stage.millis, stage.cached)

            /** 把这次运行的计量按阶段名累加到之前的上。 */
            fun merge(base: Map<String, Spent>, round: dev.gorp.app.data.llm.Meter.Round): Map<String, Spent> =
                round.stages.fold(base) { acc, stage -> acc + (stage.name to (acc[stage.name] ?: Spent()) + of(stage)) }
        }
    }

    @Serializable
    data class Contract(val goal: String = "", val keep: List<String> = emptyList(), val accept: List<String> = emptyList())

    /** 一项验收；[advice] 是没给出证据、降成灰色建议的不过项：算通过，不触发回修。 */
    @Serializable
    data class Check(val item: String, val pass: Boolean, val note: String = "", val advice: Boolean = false)

    private val cache = mutableMapOf<String, Profile?>()
    private val changes = MutableStateFlow(0)
    val revision: StateFlow<Int> = changes

    @Synchronized
    fun get(cardId: String): Profile? = cache.getOrPut(cardId) {
        file(cardId).takeIf { it.exists() }?.let { runCatching { json.decodeFromString<Profile>(it.readText()) }.getOrNull() }
    }

    @Synchronized
    fun put(cardId: String, profile: Profile) {
        val file = file(cardId)
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(Profile.serializer(), profile))
        cache[cardId] = profile
        changes.value++
    }

    /**
     * 只看内存里已经读过的，不碰磁盘。外层 null 是还没读过，内层 null 是读过、这张卡没有档案。
     * 给 [observe] 当初值：`store.peek(id)?.value`。
     */
    @Synchronized
    fun peek(cardId: String): Cached? = if (cache.containsKey(cardId)) Cached(cache[cardId]) else null

    /** [peek] 的结果：区分「没读过」和「读过、没有档案」。 */
    data class Cached(val value: Profile?)

    /**
     * 订阅一张卡的档案（没初始化过是 null）：先发当前值，之后任意档案改动都重读一次，值没变就不发。读文件在 IO 线程。
     *
     * 界面写法：`val profile by store.observe(id).collectAsStateWithLifecycle(store.peek(id)?.value)`，
     * 代替 `remember(revision) { store.get(id) }`。
     */
    fun observe(cardId: String): Flow<Profile?> = changes.map { get(cardId) }.distinctUntilChanged().flowOn(Dispatchers.IO)

    /**
     * 读改写一步做完：在 IO 线程、持锁执行 [transform] 再落盘，返回写入后的值；这张卡还没有档案时什么都不做，返回 null。
     * 界面的点击回调用它代替 `put(id, profile.copy(...))`。
     */
    suspend fun update(cardId: String, transform: (Profile) -> Profile): Profile? = withContext(Dispatchers.IO) {
        synchronized(this@CardProfiles) { get(cardId)?.let(transform)?.also { put(cardId, it) } }
    }

    @Synchronized
    fun delete(cardId: String) {
        file(cardId).delete()
        cache.remove(cardId)
        changes.value++
    }

    private fun file(cardId: String) = File(root, "$cardId.json")

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
