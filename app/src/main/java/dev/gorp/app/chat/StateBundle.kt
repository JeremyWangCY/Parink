package dev.gorp.app.chat

import dev.gorp.app.data.memory.MemoryStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * 分支 / 导出导入共用的「对话状态打包」。
 *
 * 记录表、纪要、选项、剧本进度按楼层 id 记，伏笔 / 评审按对话 id 分文件，插图按对话 id 分目录。
 * 复制一局对话时楼层 id 会整体重排，光把文件拷过去会对不上，所以统一按「旧楼 id → 新楼 id」
 * 重写。这里把 id 重映射、序列化抽成不依赖数据库和 Android 的纯函数，放进 JVM 单测直接验；
 * 文件读写集中在文件末尾，路径与 MemoryStore / Review.Log / Threads / Illustrations / Branches 保持一致。
 * Branches.fork 与 ChatEngine 的 export/import 都复用本对象，避免两处各写一套。
 */
object StateBundle {
    /** jsonl 首行 chat_metadata 里的 GoRP 私有段。 */
    @Serializable
    data class GorpState(
        /** 导出时按楼层顺序记下的旧楼 id；导入时和新楼 id 一一对应，用来重映射。 */
        val floorIds: List<Long> = emptyList(),
        val memory: MemoryStore.Memory = MemoryStore.Memory(),
        val threads: List<Threads.Thread> = emptyList(),
        val reviews: Map<Long, Review.Log.Entry> = emptyMap(),
        /** 插图 List<Record> 的整体序列化（只带索引元数据，不含 png 二进制），作为「可扩展位置」。
         *  用原始 JsonArray 透传：gallery 分支给 Record 加的 messageId / groupId / version / selected
         *  等字段会随 index.json 原样带过来，这里既不定义也不感知结构，只把带 messageId 的走 id 映射。 */
        val illustrations: JsonArray = JsonArray(emptyList()),
        /** 分支树 branches.json 的原始数组（同样是可扩展位置）。单聊导入无法重建跨对话父子关系，
         *  所以只随私有段导出、不在 restore 时写回，见结果报告的「未做项与取舍」。 */
        val branches: JsonArray = JsonArray(emptyList()),
    )

    private val json = Json { ignoreUnknownKeys = true }

    // —— 纯函数：只做内存里的映射与序列化，单测直接调 ——

    /** 按楼层顺序把旧楼 id 和新楼 id 配成一张映射表；两边长度不等时以短的为准。 */
    fun buildIdMap(oldIds: List<Long>, newIds: List<Long>): Map<Long, Long> =
        oldIds.zip(newIds).toMap()

    /**
     * 把四类长期记忆里的楼层 id 全部换成新 id。指向「不在本次复制范围内」的旧楼（映射不到）的条目
     * 直接丢掉，避免分支 / 导入后留下指向不存在楼层的孤儿，读出来时 clean 过滤也不会误命中。
     */
    fun remapMemory(memory: MemoryStore.Memory, idMap: Map<Long, Long>): MemoryStore.Memory = MemoryStore.Memory(
        summaries = memory.summaries.mapNotNull { summary ->
            val from = idMap[summary.from] ?: return@mapNotNull null
            val to = idMap[summary.to] ?: return@mapNotNull null
            summary.copy(from = from, to = to)
        },
        tables = memory.tables.mapNotNull { tables -> idMap[tables.at]?.let { tables.copy(at = it) } },
        options = memory.options?.let { options -> idMap[options.at]?.let { options.copy(at = it) } },
        script = memory.script.mapNotNull { mark -> idMap[mark.at]?.let { mark.copy(at = it) } },
    )

    /** 评审记录按 messageId 记，复制时同样换成新楼 id，映射不到的丢掉。 */
    fun remapReviews(reviews: Map<Long, Review.Log.Entry>, idMap: Map<Long, Long>): Map<Long, Review.Log.Entry> =
        reviews.mapNotNull { (id, entry) -> idMap[id]?.let { newId -> newId to entry } }.toMap()

    /** 伏笔按楼层序号记；分支只复制到 [floor] 楼，之后埋的线丢掉、之后收的线重新打开。 */
    fun rewindThreads(threads: List<Threads.Thread>, floor: Int): List<Threads.Thread> =
        threads.filter { it.opened <= floor }.map { if ((it.closed ?: 0) > floor) it.copy(closed = null) else it }

    /** 插图记录整体透传，只把带 messageId 的按「旧楼 id → 新楼 id」重写；没有该字段或映射不到就原样保留。
     *  不感知 Record 的结构，gallery 分支新增字段（含 selected）都不会丢。 */
    fun remapIllustrations(illustrations: JsonArray, idMap: Map<Long, Long>): JsonArray =
        JsonArray(illustrations.map { element ->
            val obj = element as? JsonObject ?: return@map element
            val raw = (obj["messageId"] as? JsonPrimitive)?.contentOrNull ?: return@map element
            val old = raw.toLongOrNull() ?: return@map element
            val new = idMap[old] ?: return@map element
            JsonObject(obj.toMap() + ("messageId" to JsonPrimitive(new)))
        })

    fun encode(state: GorpState): JsonObject =
        json.parseToJsonElement(json.encodeToString(GorpState.serializer(), state)) as JsonObject

    fun decode(obj: JsonObject): GorpState? =
        runCatching { json.decodeFromJsonElement(GorpState.serializer(), obj) }.getOrNull()

    /** 从 jsonl 首行的 chat_metadata.gorp_state 读私有段；老格式没有就返回 null（调用方按原逻辑导入，不报错）。 */
    fun readState(jsonl: String): GorpState? {
        val head = jsonl.lineSequence().map(String::trim).firstOrNull { it.isNotEmpty() } ?: return null
        val root = runCatching { json.parseToJsonElement(head) as? JsonObject }.getOrNull() ?: return null
        val metadata = root["chat_metadata"] as? JsonObject ?: return null
        val state = metadata["gorp_state"] as? JsonObject ?: return null
        return decode(state)
    }

    // —— 文件读写：路径与 MemoryStore / Review.Log / Threads / Illustrations / Branches 保持一致 ——

    private fun memoryFile(files: File, chatId: String) = File(files, "memory/$chatId.json")
    private fun threadsFile(files: File, chatId: String) = File(files, "notes/threads/$chatId.json")
    private fun reviewsFile(files: File, chatId: String) = File(files, "notes/reviews/$chatId.json")
    private fun illustrationsDir(files: File, chatId: String) = File(files, "illustrations/$chatId")
    private fun illustrationsIndex(files: File, chatId: String) = File(illustrationsDir(files, chatId), "index.json")
    private fun branchesFile(files: File) = File(files, "branches.json")

    private fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(text)
        if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
    }

    private fun readMemory(file: File): MemoryStore.Memory = file.takeIf(File::exists)?.let {
        runCatching { json.decodeFromString(MemoryStore.Memory.serializer(), it.readText()) }.getOrNull()
    } ?: MemoryStore.Memory()

    private fun readThreads(file: File): List<Threads.Thread> = file.takeIf(File::exists)?.let {
        runCatching { json.decodeFromString<List<Threads.Thread>>(it.readText()) }.getOrNull()
    } ?: emptyList()

    private fun readReviews(file: File): Map<Long, Review.Log.Entry> = file.takeIf(File::exists)?.let {
        runCatching { json.decodeFromString<Map<Long, Review.Log.Entry>>(it.readText()) }.getOrNull()
    } ?: emptyMap()

    /** 直接读 index.json / branches.json 的原始数组，等价于 illustrations.list(chatId) 的序列化结果，
     *  但完全不依赖 Record 的 Kotlin 结构（gallery 分支改字段也不会造成共享文件 Conflicting import）。 */
    private fun readArray(file: File): JsonArray = file.takeIf(File::exists)?.let {
        runCatching { json.parseToJsonElement(it.readText()) as? JsonArray }.getOrNull()
    } ?: JsonArray(emptyList())

    /** 导出 / 分支前收集这一局的全部状态。 */
    fun collect(files: File, chatId: String, floorIds: List<Long>): GorpState = GorpState(
        floorIds = floorIds,
        memory = readMemory(memoryFile(files, chatId)),
        threads = readThreads(threadsFile(files, chatId)),
        reviews = readReviews(reviewsFile(files, chatId)),
        illustrations = readArray(illustrationsIndex(files, chatId)),
        branches = readArray(branchesFile(files)),
    )

    /** 导入：按新楼 id 重映射后写回各 Store 的数据文件。
     *  插图只写回索引元数据（png 二进制不进 jsonl），带 messageId 的走 id 映射；
     *  branches.json 故意不写回 —— 单聊导入重建不了跨对话的父子树，见结果报告的取舍。 */
    fun restore(files: File, chatId: String, state: GorpState, idMap: Map<Long, Long>) {
        write(memoryFile(files, chatId), json.encodeToString(remapMemory(state.memory, idMap)))
        write(threadsFile(files, chatId), json.encodeToString(state.threads))
        write(reviewsFile(files, chatId), json.encodeToString(remapReviews(state.reviews, idMap)))
        if (state.illustrations.isNotEmpty()) {
            write(illustrationsIndex(files, chatId), remapIllustrations(state.illustrations, idMap).toString())
        }
    }

    /** 分支：复制 memory / 评审 / 伏笔（各自按楼 id 或楼层序号重写），插图整目录复制并把索引里的 messageId 换成新楼 id。 */
    fun forkState(files: File, oldChatId: String, newChatId: String, idMap: Map<Long, Long>, floor: Int) {
        write(memoryFile(files, newChatId), json.encodeToString(remapMemory(readMemory(memoryFile(files, oldChatId)), idMap)))
        write(reviewsFile(files, newChatId), json.encodeToString(remapReviews(readReviews(reviewsFile(files, oldChatId)), idMap)))
        write(threadsFile(files, newChatId), json.encodeToString(rewindThreads(readThreads(threadsFile(files, oldChatId)), floor)))
        val src = illustrationsDir(files, oldChatId)
        if (src.exists()) {
            val dst = illustrationsDir(files, newChatId)
            dst.deleteRecursively()
            src.copyRecursively(dst, overwrite = true)
            // index.json 随目录一起拷过来了；按新楼 id 重写带 messageId 的记录（gallery 字段）。
            val index = illustrationsIndex(files, newChatId)
            if (index.exists()) write(index, remapIllustrations(readArray(index), idMap).toString())
        }
    }
}
