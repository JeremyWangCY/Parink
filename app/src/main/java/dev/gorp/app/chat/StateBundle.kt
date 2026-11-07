package dev.gorp.app.chat

import dev.gorp.app.data.memory.MemoryStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File

/**
 * 分支 / 导出导入共用的「对话状态打包」。
 *
 * 记录表、纪要、选项、剧本进度按楼层 id 记，伏笔 / 评审按对话 id 分文件，插图按对话 id 分目录。
 * 复制一局对话时楼层 id 会整体重排，光把文件拷过去会对不上，所以统一按「旧楼 id → 新楼 id」
 * 重写。这里把 id 重映射、序列化抽成不依赖数据库和 Android 的纯函数，放进 JVM 单测直接验；
 * 文件读写集中在文件末尾，路径与 MemoryStore / Review.Log / Threads / Illustrations / Branches / ChatBooks 保持一致。
 * Branches.fork 与 ChatEngine 的 export/import 都复用本对象，避免两处各写一套。
 *
 * 插图不进 jsonl：Transcript 是 SillyTavern 的纯文本格式，mes 里从来不带图；往私有段塞索引却不带
 * PNG 二进制，只会造出「有 Record、没图片」的幽灵图。插图与抽卡版本链由整库 zip 备份
 * （data/Backup.kt 打包整个 files/，restore 能还原完整版本链）承担；HTML 小说导出只用 selected
 * 版本由 gallery 分支保证。本对象只在 G01 分支时把 illustrations/<chatId>/ 整目录拷贝过去。
 */
object StateBundle {
    /** jsonl 首行 chat_metadata 里的 GoRP 私有段：只承载按楼层 id 记账的状态，绝不含插图。 */
    @Serializable
    data class GorpState(
        /** 导出时按楼层顺序记下的旧楼 id；导入时和新楼 id 一一对应，用来重映射。 */
        val floorIds: List<Long> = emptyList(),
        val memory: MemoryStore.Memory = MemoryStore.Memory(),
        val threads: List<Threads.Thread> = emptyList(),
        val reviews: Map<Long, Review.Log.Entry> = emptyMap(),
        /** 分支树 branches.json 的原始数组（可扩展位）。单聊导入无法重建跨对话父子关系，
         *  所以只随私有段导出、不在 restore 时写回，见结果报告的「未做项与取舍」。 */
        val branches: JsonArray = JsonArray(emptyList()),
        /** 对话世界书（chats/<id>/book/）里改过、新增、删掉的条目，条目号 → 整条；记录表生成的条目不落盘，不在这里。 */
        val book: Map<Int, JsonObject> = emptyMap(),
        /** 私有段格式版本：字段只加不改名；旧文件没这一项时按 1 版读。 */
        val version: Int = 1,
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

    fun encode(state: GorpState): JsonObject {
        val obj = (json.parseToJsonElement(json.encodeToString(GorpState.serializer(), state)) as JsonObject).toMutableMap()
        // encodeDefaults = false 时带默认值的字段不写出；版本号必须显式带上，否则私有段还是没有版本。
        obj["version"] = JsonPrimitive(state.version)
        return JsonObject(obj)
    }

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
    private fun branchesFile(files: File) = File(files, "branches.json")
    /** 与 ChatEngine 的对话世界书同一个目录：<files>/chats/<对话 id>/book/。 */
    private fun chatBooks(files: File) = ChatBooks(File(files, "chats"))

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

    /** 读 branches.json 的原始数组作可扩展位；不感知 Link 结构。 */
    private fun readArray(file: File): JsonArray = file.takeIf(File::exists)?.let {
        runCatching { json.parseToJsonElement(it.readText()) as? JsonArray }.getOrNull()
    } ?: JsonArray(emptyList())

    /** 导出 / 分支前收集这一局的全部状态（不含插图）。 */
    fun collect(files: File, chatId: String, floorIds: List<Long>): GorpState = GorpState(
        floorIds = floorIds,
        memory = readMemory(memoryFile(files, chatId)),
        threads = readThreads(threadsFile(files, chatId)),
        reviews = readReviews(reviewsFile(files, chatId)),
        branches = readArray(branchesFile(files)),
        book = chatBooks(files).overrides(chatId),
    )

    /** 导入：按新楼 id 重映射后写回各 Store 的数据文件。
     *  不写 illustrations/<chatId>/index.json —— jsonl 不带 PNG，只写索引会造出裂图的幽灵图；
     *  branches.json 也故意不写回 —— 单聊导入重建不了跨对话的父子树，见结果报告的取舍。 */
    fun restore(files: File, chatId: String, state: GorpState, idMap: Map<Long, Long>) {
        write(memoryFile(files, chatId), json.encodeToString(remapMemory(state.memory, idMap)))
        write(threadsFile(files, chatId), json.encodeToString(state.threads))
        write(reviewsFile(files, chatId), json.encodeToString(remapReviews(state.reviews, idMap)))
        // 对话世界书：先清掉再按条目号写回（目录 index.json 下次打开对话世界书页时重建）。
        val books = chatBooks(files)
        books.delete(chatId)
        state.book.forEach { (uid, raw) -> books.put(chatId, uid, raw) }
    }

    /**
     * 分支时重写插图索引（G05）：messageId 按「旧楼 id → 新楼 id」换掉；分支点之后的楼（不在 [idMap] 里）的图丢掉。
     * 没有 messageId 的旧数据靠楼层序号对楼，分支只带走前 idMap.size 楼，序号之外的也丢掉。
     * 只动这两个字段，其余字段（由 gallery 分支定义）原样保留。返回新索引和被丢掉的记录 id（调用方删 PNG）。
     */
    fun remapIllustrations(index: JsonArray, idMap: Map<Long, Long>): Pair<JsonArray, List<String>> {
        val dropped = mutableListOf<String>()
        val kept = index.mapNotNull { element ->
            val record = element as? JsonObject ?: return@mapNotNull element
            val id = (record["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val messageId = (record["messageId"] as? JsonPrimitive)?.longOrNull
            val floor = (record["floor"] as? JsonPrimitive)?.intOrNull
            when {
                messageId != null -> idMap[messageId]?.let { JsonObject(record + ("messageId" to JsonPrimitive(it))) }
                floor != null -> record.takeIf { floor < idMap.size }
                else -> record
            } ?: run { dropped += id; null }
        }
        return JsonArray(kept) to dropped
    }

    /** 分支：复制 memory / 评审 / 伏笔（各自按楼 id 或楼层序号重写）；插图整目录复制后按 [remapIllustrations] 重写索引。 */
    fun forkState(files: File, oldChatId: String, newChatId: String, idMap: Map<Long, Long>, floor: Int) {
        write(memoryFile(files, newChatId), json.encodeToString(remapMemory(readMemory(memoryFile(files, oldChatId)), idMap)))
        write(reviewsFile(files, newChatId), json.encodeToString(remapReviews(readReviews(reviewsFile(files, oldChatId)), idMap)))
        write(threadsFile(files, newChatId), json.encodeToString(rewindThreads(readThreads(threadsFile(files, oldChatId)), floor)))
        chatBooks(files).copy(oldChatId, newChatId)
        val src = illustrationsDir(files, oldChatId)
        if (src.exists()) {
            val dst = illustrationsDir(files, newChatId)
            dst.deleteRecursively()
            src.copyRecursively(dst, overwrite = true)
            // 原样拷过去的索引还挂着旧对话的楼 id：分支里的图对不上楼，配图时还会把没画的块当成画过。
            val index = File(dst, "index.json")
            val old = if (index.exists()) runCatching { json.parseToJsonElement(index.readText()) as? JsonArray }.getOrNull() else null
            if (old != null) {
                val (next, dropped) = remapIllustrations(old, idMap)
                write(index, next.toString())
                dropped.filter { it.isNotEmpty() }.forEach { File(dst, "$it.png").delete() }
            }
        }
    }
}
