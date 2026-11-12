package dev.gorp.app.data.image

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 插图库：每张图一个文件（files/illustrations/<对话 id>/<图 id>.png），旁边记一张索引 [Record]。
 * 同一插图槽位可以有多个版本（重新抽卡 / 改提示词重画）：它们共享一个 [Record.slotId]，
 * 版本顺序直接复用 [Record.createdAt]（本来就是列表排序键 / 每日额度依据 / Coil 缓存键），不另设序号。
 * 同一槽位恰好一条 [Record.selected] 为 true；正文渲染、小说导出、按楼查询只认它，[list] 返回全部版本给图库看。
 * 旧数据（没有 slotId）读出来兜底成「slotId = 自己的 id」的独立槽位，天然兼容、幂等。
 */
@Serializable
data class Record(
    val id: String,
    val prompt: String,
    val negative: String = "",
    /** 生成时的配置名，方便回看是谁画的。 */
    val model: String = "",
    /** 关联的楼层序号；旧数据回退锚点，新数据同时写 [messageId]，不做迁移。 */
    val floor: Int? = null,
    /** 这一楼里的第几张。 */
    val slot: Int = 0,
    /** 生成时间：既是列表排序键、每日额度依据、Coil 缓存键，也是同一 [slotId] 内的版本顺序。 */
    val createdAt: Long = 0,
    val seed: Long? = null,
    /** 分角色提示词（NAI V4 以上的 char_captions）；空表示只有一句 [prompt]。 */
    val characters: List<Caption> = emptyList(),
    /** 来自正文里第几个出图块（[dev.gorp.app.chat.ImageBlocks]），显示在块原来的位置；null 是挂在楼尾的。 */
    val block: Int? = null,
    /** 插图 agent 选的位置：正文里这段话所在那一段后面；null 挂在楼尾。 */
    val anchor: String? = null,
    /** 楼的消息 id，图库「回到那一层」的导航锚点；旧数据为 null，靠 [floor] 回退。 */
    val messageId: Long? = null,
    /** 同一插图槽位的版本组 id；空串表示旧数据，[Illustrations.list] 读出来兜底为 [id]。 */
    val slotId: String = "",
    /** 该槽位当前生效的版本；正文渲染 / 导出只认它。 */
    val selected: Boolean = true,
    /** 空是画好了；[PENDING] 是占位（正在画，还没有 PNG），[FAILED] 是没画成、可以重试。 */
    val status: String = "",
    /** 没画成时的错误原文。 */
    val error: String = "",
    /** 没画成时的完整经过（失败环节、试过的地址、等待时间、服务返回摘要），已脱敏、可复制；旧数据为空。 */
    val detail: String = "",
) {
    /** 画好了、有 PNG 的：图库、额度、导出只认这些。 */
    val done get() = status.isEmpty()

    companion object {
        const val PENDING = "pending"
        const val FAILED = "failed"
    }
}

/** 一个角色的提示词、负面词和画面中心（0–1，没写就让 NovelAI 自己排位置）。 */
@Serializable
data class Caption(val prompt: String, val uc: String = "", val x: Double? = null, val y: Double? = null)

/**
 * 纯函数：把插图按「楼的消息 id」归档，只保留 [Record.selected] 的版本。
 * 新数据按 [Record.messageId] 关联（且必须仍活在 [messageIds] 里，regenerate/rewind 后失效的丢弃）；
 * 旧数据 messageId 为 null 时按 [Record.floor] 序号回退到 [messageIds] 对应那一条。
 * 供正文渲染、小说导出共用，也便于 JVM 单测（不依赖 Android / 磁盘）。
 */
/**
 * 某一楼已有的选中版本（G05）：有 [messageId] 时只认 messageId 相同的，外加 messageId 为空、序号正好是 [floor] 的旧数据；
 * 不再单按序号认——删楼 / 回退 / 分支之后序号会挪，按序号会数到别的楼的图（起始槽位算错、没画的块被当成画过）。
 */
fun recordsAt(records: List<Record>, messageId: Long?, floor: Int): List<Record> =
    records.filter { it.selected && if (messageId != null && it.messageId != null) it.messageId == messageId else it.floor == floor }.sortedBy { it.slot }

/** 这一楼下一张图的槽位：接在已有的最大槽位后面（删过槽位时按个数算会撞上还在的槽位）。 */
fun nextSlot(existing: List<Record>): Int = (existing.maxOfOrNull { it.slot } ?: -1) + 1

fun associateSelectedByMessage(records: List<Record>, messageIds: List<Long>): Map<Long, List<Record>> {
    val live = java.util.HashSet(messageIds)
    val out = LinkedHashMap<Long, MutableList<Record>>()
    for (r in records) {
        if (!r.selected) continue
        val key = when {
            r.messageId != null -> r.messageId.takeIf { it in live }
            else -> r.floor?.let { messageIds.getOrNull(it) }
        } ?: continue
        out.getOrPut(key) { mutableListOf() }.add(r)
    }
    return out.mapValues { (_, v) -> v.sortedBy { it.slot } }
}

class Illustrations(private val root: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    /** 每次写索引加一：占位、填图、失败都会变，聊天页跟着重读，不用等一轮结束。 */
    private val changes = MutableStateFlow(0L)
    val revision: StateFlow<Long> = changes

    /** 这次进程里正在画的占位；索引里是 [Record.PENDING] 却不在这里的，是上次没画完就退出了，按失败算。 */
    private val drawing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun dir(chatId: String) = File(root, chatId)
    private fun index(chatId: String) = File(dir(chatId), "index.json")

    fun image(chatId: String, id: String) = File(dir(chatId), "$id.png")

    /**
     * 某个对话的全部插图（含所有历史版本），按生成时间排。图库读它。
     * 顺带做幂等的内存旧数据迁移：缺 slotId 的记录兜底成「slotId = 自己的 id」的独立槽位；
     * 只读不改磁盘，写回发生在下一次 put / putVersion / select / delete / prune，天然幂等。
     */
    fun list(chatId: String): List<Record> {
        val file = index(chatId)
        if (!file.exists()) return emptyList()
        // 索引坏了（旧版本写到一半被杀掉）：挪到一边留着，不当成空表——否则下一次写入会把这一局的记录全清掉。
        val raw = runCatching { json.decodeFromString<List<Record>>(file.readText()) }.getOrElse {
            locked(chatId) { if (file.exists()) file.renameTo(File(file.parentFile, "index.broken-${System.currentTimeMillis()}.json")) }
            emptyList()
        }
        return raw.map { if (it.slotId.isEmpty()) it.copy(slotId = it.id) else it }
            .map { if (it.status == Record.PENDING && it.id !in drawing) it.copy(status = Record.FAILED, error = it.error.ifBlank { INTERRUPTED }) else it }
            .sortedBy { it.createdAt }
    }

    /** 先占位：还没有图，正文里对应位置显示「画图中」。返回带 id 的记录，画好用 [fill]，失败用 [fail]。 */
    fun hold(chatId: String, record: Record): Record = locked(chatId) {
        val id = record.id.ifBlank { UUID.randomUUID().toString() }
        val held = record.copy(id = id, status = Record.PENDING, error = "")
        drawing += id
        write(chatId, list(chatId).filterNot { it.id == id } + held)
        return@locked held
    }

    /** 失败的占位重新开始画：状态改回占位，位置和提示词不变。 */
    fun retry(chatId: String, id: String): Record? = locked(chatId) {
        val all = list(chatId)
        val target = all.firstOrNull { it.id == id && it.status == Record.FAILED } ?: return@locked null
        drawing += id
        val held = target.copy(status = Record.PENDING, error = "", detail = "")
        write(chatId, all.map { if (it.id == id) held else it })
        return@locked held
    }

    /** 占位画好了：写 PNG，状态清空。占位已经被删掉（玩家删了、楼层回退）就丢掉这张图。 */
    fun fill(chatId: String, id: String, bytes: ByteArray, update: (Record) -> Record = { it }): Record? = locked(chatId) {
        drawing -= id
        val all = list(chatId)
        val target = all.firstOrNull { it.id == id } ?: return@locked null
        dir(chatId).mkdirs()
        image(chatId, id).writeBytes(bytes)
        val saved = update(target).copy(id = id, status = "", error = "", detail = "", createdAt = System.currentTimeMillis())
        write(chatId, all.map { if (it.id == id) saved else it })
        return@locked saved
    }

    /** 占位没画成：记下错误原文，正文里显示失败和重试。 */
    fun fail(chatId: String, id: String, error: String, detail: String = "") = locked(chatId) {
        drawing -= id
        val all = list(chatId)
        if (all.none { it.id == id }) return@locked
        write(chatId, all.map { if (it.id == id) it.copy(status = Record.FAILED, error = error, detail = detail) else it })
    }

    /** 只认选中版本：正文渲染、小说导出、按楼 / 按楼层查询统一走它。 */
    fun selected(chatId: String): List<Record> = list(chatId).filter { it.selected }

    /** 按楼的消息 id 归档的选中版本（旧数据 floor 回退），供导出 / 渲染 / JVM 单测。 */
    fun selectedByMessage(chatId: String, messageIds: List<Long>): Map<Long, List<Record>> =
        associateSelectedByMessage(list(chatId), messageIds)

    /** 某一楼当前生效的插图（只认 selected），按 slot 排。生成时查「这一楼已画几张」用。 */
    fun floor(chatId: String, floor: Int): List<Record> = list(chatId).filter { it.selected && it.floor == floor }.sortedBy { it.slot }

    /** 某一楼已有的选中版本：按 [messageId] 认（和正文显示同一规则），旧数据没有 messageId 才按 [floor] 序号回退。 */
    fun at(chatId: String, messageId: Long?, floor: Int): List<Record> = recordsAt(list(chatId), messageId, floor)

    /** 某条消息当前生效的插图（只认 selected），按 slot 排。 */
    fun byMessage(chatId: String, messageId: Long): List<Record> = list(chatId).filter { it.selected && it.messageId == messageId }.sortedBy { it.slot }

    /** 一个槽位的全部版本（含历史），按 createdAt 排（版本顺序）；空 slotId 不算有效槽位。 */
    fun slot(chatId: String, slotId: String): List<Record> =
        if (slotId.isEmpty()) emptyList() else list(chatId).filter { it.slotId == slotId }.sortedBy { it.createdAt }

    /** 有索引的所有对话 id，供全局图库枚举。 */
    fun allChatIds(): List<String> = root.listFiles()?.filter { it.isDirectory && File(it, "index.json").exists() }?.map { it.name }?.sorted() ?: emptyList()

    /** 存一张新图：写文件、更新索引。同 id 会覆盖索引项并覆盖 PNG。 */
    fun put(chatId: String, bytes: ByteArray, record: Record): Record = locked(chatId) {
        val id = record.id.ifBlank { UUID.randomUUID().toString() }
        val saved = record.copy(id = id)
        dir(chatId).mkdirs()
        image(chatId, id).writeBytes(bytes)
        write(chatId, list(chatId).filterNot { it.id == id } + saved)
        return@locked saved
    }

    /**
     * 在 [base] 的槽位里新增一个版本（重新抽卡 / 改提示词重画），不覆盖原图。
     * 同槽位原有版本全部置 selected=false，新版本用新 id / 新 PNG / 新 createdAt，selected=true。
     * [base.slotId] 来自 [list]（旧数据已兜底为自身 id），无需预先归组。
     */
    fun putVersion(chatId: String, bytes: ByteArray, base: Record): Record = locked(chatId) {
        val all = list(chatId)
        val sid = base.slotId.ifEmpty { base.id.ifEmpty { UUID.randomUUID().toString() } }
        val prepared = all.map { r -> if (r.slotId == sid) r.copy(selected = false) else r }
        val id = UUID.randomUUID().toString()
        val saved = base.copy(id = id, slotId = sid, selected = true, createdAt = System.currentTimeMillis())
        dir(chatId).mkdirs()
        image(chatId, id).writeBytes(bytes)
        // 历史有上限：一个位置最多留 [MAX_VERSIONS] 版，超出时淘汰最旧的「未选中」版本（生效的那版和新版本永远留着）。
        val withNew = prepared + saved
        val evicted = overflow(withNew.filter { it.slotId == sid })
        evicted.forEach { image(chatId, it.id).delete() }
        write(chatId, withNew.filterNot { r -> evicted.any { it.id == r.id } })
        return@locked saved
    }

    /** 把某条设为所在槽位的生效版本，同槽位其它置未选中。 */
    fun select(chatId: String, id: String) = locked(chatId) {
        val all = list(chatId)
        val target = all.firstOrNull { it.id == id } ?: return@locked
        val sid = target.slotId
        write(chatId, all.map { r -> if (r.slotId == sid) r.copy(selected = r.id == id) else r })
    }

    /**
     * 删一个版本：删 PNG 并从索引移除；删掉的正好是生效版本时，自动选中同槽位 createdAt 最大的另一版。
     * 删到槽位只剩这一版时，整个槽位自然消失。
     */
    fun delete(chatId: String, id: String) = locked(chatId) {
        val all = list(chatId)
        val target = all.firstOrNull { it.id == id } ?: return@locked
        image(chatId, id).delete()
        val remaining = all.filterNot { it.id == id }
        val sid = target.slotId
        val siblings = remaining.filter { it.slotId == sid }
        val next = if (target.selected && siblings.isNotEmpty() && siblings.none { it.selected }) {
            val keeper = siblings.maxByOrNull { it.createdAt }
            remaining.map { r -> if (r.id == keeper?.id) r.copy(selected = true) else r }
        } else remaining
        write(chatId, next)
    }

    /** 删整个槽位的所有版本（含 PNG）。 */
    fun deleteSlot(chatId: String, slotId: String) = locked(chatId) {
        if (slotId.isEmpty()) return@locked
        val all = list(chatId)
        val doomed = all.filter { it.slotId == slotId }
        if (doomed.isEmpty()) return@locked
        doomed.forEach { image(chatId, it.id).delete() }
        val ids = java.util.HashSet(doomed.map { it.id })
        write(chatId, all.filterNot { it.id in ids })
    }

    /**
     * regenerate / rewind 之后清理失效楼层的插图：删掉 messageId 非空且已不在 [liveMessageIds] 的所有版本 PNG + 索引项。
     * messageId 为 null 的旧数据无法判定归属，保守保留。
     */
    fun prune(chatId: String, liveMessageIds: Set<Long>) = locked(chatId) {
        val all = list(chatId)
        val doomed = all.filter { it.messageId != null && it.messageId !in liveMessageIds }
        if (doomed.isEmpty()) return@locked
        doomed.forEach { image(chatId, it.id).delete() }
        val ids = java.util.HashSet(doomed.map { it.id })
        write(chatId, all.filterNot { it.id in ids })
    }

    /** 对话整个删掉。 */
    fun delete(chatId: String) {
        dir(chatId).deleteRecursively()
    }

    /**
     * 插图占多少地方：张数 + 字节数（含视频）。[chatId] 为空就统计全部对话。
     * 只算真文件，索引里挂着的记录不算——清理的时候是按文件走的。
     */
    fun usage(chatId: String? = null): Pair<Int, Long> {
        val dirs = chatId?.let { listOf(dir(it)) } ?: (root.listFiles()?.filter { it.isDirectory } ?: emptyList())
        var count = 0
        var bytes = 0L
        dirs.forEach { folder ->
            folder.listFiles()?.forEach { file ->
                if (file.isFile && file.extension.lowercase() in MEDIA) {
                    count++
                    bytes += file.length()
                }
            }
        }
        return count to bytes
    }

    /**
     * 清理：删掉同槽位里没在用的历史版本、没画成的记录，以及磁盘上已经找不到索引项的孤儿文件。
     * 正在画的占位和当前生效的版本都留着。[chatId] 为空就清理全部对话。返回删掉的条数。
     */
    fun pruneHistory(chatId: String? = null): Int {
        var removed = 0
        (chatId?.let { listOf(it) } ?: allChatIds()).forEach { id -> locked(id) {
            val all = list(id)
            val doomed = all.filter { record ->
                !record.selected || (record.status == Record.FAILED && record.id !in drawing)
            }
            doomed.forEach { image(id, it.id).delete(); removed++ }
            val kept = all - doomed.toSet()
            // 索引里已经没有记录、文件还在的（旧版本删图时漏删的），一并收掉。
            kept.map { it.id }.toSet().let { alive ->
                dir(id).listFiles()?.forEach { file ->
                    if (file.isFile && file.extension.lowercase() in MEDIA && file.nameWithoutExtension !in alive) {
                        file.delete()
                        removed++
                    }
                }
            }
            if (doomed.isNotEmpty()) write(id, kept)
        } }
        return removed
    }

    /** 先写临时文件再改名：写到一半被杀掉时旧索引还在，不会变成半截 JSON。 */
    private fun write(chatId: String, records: List<Record>) {
        dir(chatId).mkdirs()
        val target = index(chatId)
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeText(json.encodeToString(ListSerializer(Record.serializer()), records))
        if (!temp.renameTo(target)) { target.delete(); temp.renameTo(target) }
        changes.value++
    }

    /** 同一局的读-改-写串起来：一楼两张图同时画完、玩家同时点重试时，后写的不会把先写的盖掉。 */
    private val locks = ConcurrentHashMap<String, Any>()

    private inline fun <T> locked(chatId: String, block: () -> T): T = synchronized(locks.computeIfAbsent(chatId) { Any() }) { block() }

    companion object {
        private const val INTERRUPTED = "上次没画完就中断了"
        private val MEDIA = setOf("png", "jpg", "jpeg", "webp", "mp4")

        /** 一个插图位置最多保留的历史版本数。重新生成是反复挑图的用法，但磁盘不能无限长。 */
        const val MAX_VERSIONS = 20

        /** [slotVersions]（同一位置的全部版本）超出上限时该淘汰哪些：最旧的未选中版本，数量刚好让总数回到上限。纯函数，单测直接用。 */
        fun overflow(slotVersions: List<Record>): List<Record> {
            val extra = slotVersions.size - MAX_VERSIONS
            return if (extra <= 0) emptyList() else slotVersions.filter { !it.selected }.sortedBy { it.createdAt }.take(extra)
        }
    }
}

/** 全局图库筛选：索引里一条记录都没有的对话不算一个筛选条目（空对话目录常留空 index.json）。 */
internal fun nonEmptyGallery(map: Map<String, List<Record>>): Map<String, List<Record>> =
    map.filterValues { it.isNotEmpty() }

/**
 * 详情弹层打开时定位到哪一张：优先被点的那张（[initialId] 且必须还在 [versions] 里），
 * 其次当前选中版本，最后第一张。纯函数，不碰磁盘，便于 JVM 单测。
 */
internal fun initialPreviewId(versions: List<Record>, initialId: String?): String? =
    initialId?.takeIf { id -> versions.any { it.id == id } }
        ?: versions.firstOrNull { it.selected }?.id
        ?: versions.firstOrNull()?.id

/** 顶部版本标记：「当前版本」/「历史版本」+ 共几张；只有一版时不显示（返回 null）。 */
internal fun versionBadge(n: Int, selected: Boolean): String? =
    if (n <= 1) null else (if (selected) "当前版本" else "历史版本") + " · 共 $n 张"
