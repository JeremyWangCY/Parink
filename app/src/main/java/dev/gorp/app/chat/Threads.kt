package dev.gorp.app.chat

import dev.gorp.app.chat.Agent.Companion.int
import dev.gorp.app.chat.Agent.Companion.optString
import dev.gorp.app.chat.Agent.Companion.string
import dev.gorp.app.chat.Agent.Companion.tool
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 伏笔表：每个对话一份，记埋下还没收的线（谁埋的、哪一楼、打算怎么收）。构思 agent 用工具埋和收，
 * 没收的线每轮放进构思提示词，免得写着写着忘了；收掉的留着，删楼回滚时按楼层号丢掉超出的记录。
 */
class Threads(private val file: File, private val floor: Int) : AbstractList<Agent.Tool>() {
    @Serializable
    data class Thread(val id: Int, val text: String, val opened: Int, val payoff: String = "", val closed: Int? = null)

    @Volatile var items: List<Thread> = load(file)
        private set

    val open get() = items.filter { it.closed == null }

    private val tools = listOf(
        tool(
            "thread_open", "埋一条伏笔或悬念，记进伏笔表，之后每轮都会提醒你。只记以后要收的线，不记已经结束的事。",
            mapOf("text" to ("string" to "伏笔是什么，一句话"), "payoff" to ("string" to "打算怎么收、大概什么时候，可空")),
            required = listOf("text"),
            describe = { "埋伏笔：${it.optString("text")}" },
            cached = false,
        ) { args ->
            val id = (items.maxOfOrNull { it.id } ?: 0) + 1
            save(items + Thread(id, args.string("text").trim(), floor, args.optString("payoff").orEmpty().trim()))
            "已记为 #$id"
        },
        tool(
            "thread_close", "这一轮把伏笔表里的某条收掉了（揭晓、兑现或放弃），按编号标成已收。",
            mapOf("id" to ("integer" to "伏笔编号")),
            required = listOf("id"),
            describe = { "收伏笔 #${it.int("id")}" },
            cached = false,
        ) { args ->
            val id = args.int("id") ?: throw IllegalArgumentException("缺参数 id")
            val found = open.firstOrNull { it.id == id } ?: throw IllegalArgumentException("没有未收的 #$id")
            save(items.map { if (it === found) it.copy(closed = floor) else it })
            "#$id 已收"
        },
    )

    override val size get() = tools.size
    override fun get(index: Int) = tools[index]

    /** 构思提示词里的一段：没收的线。 */
    fun note(): String? = open.takeIf { it.isNotEmpty() }?.let { list ->
        "【伏笔表（未收）】\n" + list.joinToString("\n") { "#${it.id}（第 ${it.opened} 楼）${it.text}" + if (it.payoff.isNotBlank()) " → ${it.payoff}" else "" } +
            "\n这一轮收掉了哪条就调 thread_close；埋了新的就调 thread_open。"
    }

    @Synchronized private fun save(next: List<Thread>) {
        items = next
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(next))
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun load(file: File): List<Thread> =
            runCatching { json.decodeFromString<List<Thread>>(file.readText()) }.getOrDefault(emptyList())

        /** 删楼或回滚到 [floor] 楼后：之后埋的丢掉，之后收的重新打开。 */
        fun rewind(file: File, floor: Int) {
            if (!file.exists()) return
            val kept = load(file).filter { it.opened <= floor }.map { if ((it.closed ?: 0) > floor) it.copy(closed = null) else it }
            file.writeText(json.encodeToString(kept))
        }
    }
}
