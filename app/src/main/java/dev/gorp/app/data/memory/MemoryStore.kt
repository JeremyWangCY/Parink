package dev.gorp.app.data.memory

import android.content.Context
import dev.gorp.app.data.db.ChatStateEntity
import dev.gorp.app.data.db.GoRPDatabase
import dev.gorp.app.data.store.JsonFileStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class Memory(
    /** 按时间正序的记忆条目（stAt 楼序；不是按影响算法手改长度，只记状态）。 */
    val entries: List<Entry> = emptyList(),
    /** 每次楼层回填的完整变量快照（at 楼序）。与记忆互相独立，互不覆盖。 */
    val tables: List<TableSnapshot> = emptyList(),
) {
    @Serializable
    data class Entry(
        val id: String,
        val text: String,
        /** 关键词（英文小写匹配；中文按子串）。空 = 恒命中。 */
        val keys: List<String> = emptyList(),
        /** 影响（强度），决定资源预算优先级；也可 = 常态身份层。 */
        val impact: Int = 0,
        val layer: String = "常态",
        /** 生效楼序（含）；在此之前的楼层不注入。 */
        val stAt: Int = 0,
        val dur: Int? = null,
        /** 模型新增条目已影响后续楼层时置 true（用于展示微标，不参与算法）。 */
        val used: Boolean = false,
    )

    @Serializable
    data class TableSnapshot(val at: Int, val data: String)
}

/** 一卡一档；同一进程内串行，启动时读一次，写入走安全 JSON 存储。 */
class MemoryStore(context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val root = File(context.filesDir, "memory").apply { mkdirs() }
    private val file = File(root, "root.json")
    private val store = JsonFileStore(file, Memory.serializer(), json) { Memory() }

    private var initialized = false
    private var memory = Memory()

    @Synchronized
    private fun load(): Memory {
        if (!initialized) {
            memory = store.read()
            initialized = true
        }
        return memory
    }

    @Synchronized
    private fun persist() {
        store.write(memory)
    }

    @Synchronized
    fun get(): Memory = load()

    /** 记忆条目 upsert；text 为空 = 删除。 */
    @Synchronized
    fun putEntry(entry: Memory.Entry) {
        load()
        memory = memory.copy(
            entries = if (entry.text.isBlank()) memory.entries.filterNot { it.id == entry.id }
            else memory.entries.filterNot { it.id == entry.id } + entry,
        )
        persist()
    }

    @Synchronized
    fun forget(id: String) {
        load()
        memory = memory.copy(entries = memory.entries.filterNot { it.id == id })
        persist()
    }

    /** 一层一份完整变量快照；回到更早已有快照则覆盖，其后更晚的丢弃（重算语义）。 */
    @Synchronized
    fun putTables(tables: Memory.TableSnapshot) {
        load()
        memory = memory.copy(
            tables = (memory.tables.filter { it.at < tables.at } + tables).takeLast(KEEP_TABLES),
        )
        persist()
    }

    /** 取当前楼之前最近一份表。 */
    @Synchronized
    fun tablesAt(at: Int): Memory.TableSnapshot? = load().tables.lastOrNull { it.at <= at }

    /** 兼容旧房间：无快照时从 Room 最新楼层状态重建。 */
    @Synchronized
    fun ensureTables(db: GoRPDatabase, chatId: String) {
        load()
        if (memory.tables.isNotEmpty()) return
        val latest = db.chats().get(chatId)?.floor ?: return
        val state = db.states().get(chatId, latest) ?: return
        putTables(Memory.TableSnapshot(latest, state.variablesJson))
    }

    /** 条目是否在某楼生效。 */
    fun activeAt(entry: Memory.Entry, floor: Int): Boolean {
        if (floor < entry.stAt) return false
        val dur = entry.dur ?: return true
        return floor < entry.stAt + dur
    }

    /** 某条新写入记忆会影响多少旧楼（按 dur 截断）。 */
    fun impactEnd(entry: Memory.Entry, latestFloor: Int): Int =
        if (entry.dur == null) latestFloor else minOf(latestFloor, entry.stAt + entry.dur - 1)

    companion object {
        private const val KEEP_TABLES = 120
    }
}
