package dev.gorp.app.data.memory

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 对话的长期记忆：每攒够几轮写一段总结，每轮更新一次记录表格。都按楼层 id 记账：
 * 回退、重新生成删掉的楼层，对应的总结和表格快照读出来时自动作废，状态回到那一楼之前。
 * 存在 memory/<对话 id>.json。
 */
class MemoryStore(private val root: File) {
    /** 覆盖 [from]..[to] 这些楼层（id 闭区间）的总结。 */
    @Serializable
    data class Summary(val from: Long, val to: Long, val text: String)

    /** 第 [at] 楼（回复）填表后的全部表格。 */
    @Serializable
    data class Tables(
        val at: Long,
        val data: TableData,
        /** 这次填表覆盖了哪些表（[Sheet.name]，没改行也算）；旧快照没有，见 [dev.gorp.app.chat.TableSchedule.lastFilled]。 */
        val filled: List<String> = emptyList(),
    )

    /** 第 [at] 楼（回复）之后给玩家的候选行动。 */
    @Serializable
    data class Options(val at: Long, val items: List<String>)

    /** 第 [at] 楼（回复）之后剧本读到的位置（字数）。 */
    @Serializable
    data class ScriptMark(val at: Long, val offset: Int)

    @Serializable
    data class Memory(
        val summaries: List<Summary> = emptyList(),
        val tables: List<Tables> = emptyList(),
        val options: Options? = null,
        val script: List<ScriptMark> = emptyList(),
    ) {
        /** 剧本当前读到哪：最后一个还在的标记，没有就从头。 */
        val scriptOffset: Int get() = script.lastOrNull()?.offset ?: 0

        val latestTables: TableData get() = tables.lastOrNull()?.data.orEmpty()

        /** 第 [before] 楼之前最近一次填表的结果，重做那一楼时从这里算起。 */
        fun tablesBefore(before: Long): TableData = tables.lastOrNull { it.at < before }?.data.orEmpty()
    }

    /** 只留 [alive] 里楼层还在的部分。 */
    @Synchronized
    fun load(chatId: String, alive: Set<Long>): Memory {
        val stored = read(chatId)
        return Memory(
            stored.summaries.filter { it.from in alive && it.to in alive },
            stored.tables.filter { it.at in alive },
            stored.options?.takeIf { it.at in alive },
            stored.script.filter { it.at in alive },
        )
    }

    @Synchronized
    fun addSummary(chatId: String, alive: Set<Long>, summary: Summary) {
        val memory = load(chatId, alive)
        write(chatId, memory.copy(summaries = memory.summaries.filter { it.to < summary.from } + summary))
    }

    /**
     * 玩家手改一段纪要：按 [from]（楼层 id 区间起点）定位，只换文字，区间和其它条不动；
     * 没有这一条时补一条（按 from 排好序）。给状态面板「编辑纪要」用。
     */
    @Synchronized
    fun putSummary(chatId: String, alive: Set<Long>, from: Long, to: Long, text: String) {
        val memory = load(chatId, alive)
        val found = memory.summaries.any { it.from == from }
        val next = memory.summaries.map { if (it.from == from) it.copy(to = to, text = text) else it }
            .let { if (found) it else (it + Summary(from, to, text)).sortedBy { summary -> summary.from } }
        write(chatId, memory.copy(summaries = next))
    }

    /** 删掉从 [from] 开始的那一段纪要（玩家点「删除」）。 */
    @Synchronized
    fun removeSummary(chatId: String, alive: Set<Long>, from: Long) {
        val memory = load(chatId, alive)
        write(chatId, memory.copy(summaries = memory.summaries.filter { it.from != from }))
    }

    @Synchronized
    fun putTables(chatId: String, alive: Set<Long>, tables: Tables) {
        val memory = load(chatId, alive)
        write(chatId, memory.copy(tables = (memory.tables.filter { it.at < tables.at } + tables).takeLast(KEEP_TABLES)))
    }

    /**
     * 清空几张表：每份保留的快照里都去掉这些表的数据（[tables] 是 SQL 表名），并把它们从「已填」记录里去掉
     * （[sheets] 是 [Sheet.name]），这样它们回到「从没填过」。只动选中的表，别的表和选项原样。
     */
    @Synchronized
    fun clearSheets(chatId: String, alive: Set<Long>, tables: Set<String>, sheets: Set<String>) {
        val memory = load(chatId, alive)
        write(chatId, memory.copy(tables = memory.tables.map { it.copy(data = it.data - tables, filled = it.filled - sheets) }))
    }

    @Synchronized
    fun putOptions(chatId: String, alive: Set<Long>, options: Options?) {
        write(chatId, load(chatId, alive).copy(options = options))
    }

    /**
     * 清掉第 [at] 楼自己那份表 / 选项快照（编辑正文「改完重算状态」前用）：
     * 填表的幂等保护才不会跳过、也不会把编辑前的错版选项留在界面上。只动这一楼，别的楼保留。
     */
    @Synchronized
    fun clearAt(chatId: String, alive: Set<Long>, at: Long) {
        val memory = load(chatId, alive)
        write(chatId, memory.copy(
            tables = memory.tables.filter { it.at != at },
            options = memory.options?.takeIf { it.at != at },
        ))
    }

    /**
     * 切 swipe 版本时把第 [at] 楼的表 / 选项快照换成目标版本的值；只替换这一楼，
     * 不删后面楼的表（不像 putTables 那样把 at 之后的快照一起丢掉）。
     * [tables] / [options] 为 null 表示目标版没有独立快照：表就不显示这一楼的（避免错版数据），
     * 选项就不显示。表按 at 排序后再裁到 KEEP_TABLES，保证 tablesBefore 的「最近一份」语义成立。
     */
    @Synchronized
    fun putVersionState(chatId: String, alive: Set<Long>, at: Long, tables: TableData?, options: List<String>?) {
        val memory = load(chatId, alive)
        val kept = memory.tables.filter { it.at != at }
        val nextTables = (if (tables != null) kept + Tables(at, tables) else kept)
            .sortedBy { it.at }.takeLast(KEEP_TABLES)
        val nextOptions = options?.let { Options(at, it) } ?: memory.options?.takeIf { it.at != at }
        write(chatId, memory.copy(tables = nextTables, options = nextOptions))
    }

    /** 记下第 [mark].at 楼之后剧本读到的位置；同一楼再记就覆盖。 */
    @Synchronized
    fun putScript(chatId: String, alive: Set<Long>, mark: ScriptMark) {
        val memory = load(chatId, alive)
        write(chatId, memory.copy(script = (memory.script.filter { it.at < mark.at } + mark).takeLast(KEEP_TABLES * 4)))
    }

    @Synchronized
    fun delete(chatId: String) {
        file(chatId).delete()
    }

    private fun read(chatId: String): Memory =
        file(chatId).takeIf { it.exists() }?.let { runCatching { json.decodeFromString<Memory>(it.readText()) }.getOrNull() } ?: Memory()

    private fun write(chatId: String, memory: Memory) {
        val file = file(chatId)
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(json.encodeToString(Memory.serializer(), memory))
        if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
    }

    private fun file(chatId: String) = File(root, "$chatId.json")

    private companion object {
        /** 表格快照保留量：与 Review.Log.KEEP 对齐，长线玩回退到几十楼前仍能取回当时的快照。 */
        const val KEEP_TABLES = 200
        val json = Json { ignoreUnknownKeys = true }
    }
}

/**
 * 重填某一楼记录表的计划，抽成不依赖数据库和模型的纯函数，方便单测。
 * [Plan.base] 是重填起点（[Plan.at] 楼之前最近一次填表结果，绝不含该楼自己的旧数据），
 * [Plan.at] 是写到哪一楼，[Plan.allowed] 表示能不能重填（只有最后一楼可以）。
 */
object TableRefill {
    data class Plan(val base: TableData, val at: Long, val allowed: Boolean, val reason: String?)

    /**
     * [alive] 是当前存活楼层 id（按先后顺序），[remembered] 是按 [alive] 过滤后的记忆。
     * 重填中间楼会让后面每一楼的表都对不上，所以明确拒绝，提示玩家先回退。
     */
    fun plan(alive: List<Long>, replyId: Long, remembered: MemoryStore.Memory): Plan {
        val index = alive.indexOf(replyId)
        val allowed = index >= 0 && index == alive.lastIndex
        val reason = when {
            index < 0 -> "这一楼已不存在，无法重填。"
            !allowed -> "只能重填最后一楼的记录表；这一楼后面还有 ${alive.lastIndex - index} 楼，请先「从这里删除」回退到这一楼再重填。"
            else -> null
        }
        // base 取该楼之前最近一次填表结果：该楼自己的旧快照（at == replyId）天然被排除，
        // 所以重填绝不会拿上一轮填错的数据当起点累加。
        return Plan(base = remembered.tablesBefore(replyId), at = replyId, allowed = allowed, reason = reason)
    }
}
