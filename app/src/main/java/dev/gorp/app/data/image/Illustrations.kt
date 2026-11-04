package dev.gorp.app.data.image

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 插图库：每张图一个文件（files/illustrations/<对话 id>/<图 id>.png），旁边记一张索引 [Record]。
 * 楼层和图的对应关系不存数据库，记在图名的 floor 字段里；删对话时整目录删掉（[ChatEngine.deleteChat] 调 [delete]）。
 * 同一插图槽位可以有多个版本（重新抽卡 / 改提示词重画）：它们共享一个 [Record.groupId]，
 * 组内恰好一条 [Record.selected] 为 true，正文、导出、小说导出只认这一条；[list] 返回全部版本给图库看。
 */
@Serializable
data class Record(
    val id: String,
    val prompt: String,
    val negative: String = "",
    /** 生成时的配置名，方便回看是谁画的。 */
    val model: String = "",
    /** 关联的楼层序号；null 表示只存了一张图、没挂在正文上。 */
    val floor: Int? = null,
    /** 这一楼里的第几张。 */
    val slot: Int = 0,
    val createdAt: Long = 0,
    val seed: Long? = null,
    /** 分角色提示词（NAI V4 以上的 char_captions）；空表示只有一句 [prompt]。 */
    val characters: List<Caption> = emptyList(),
    /** 来自正文里第几个出图块（[dev.gorp.app.chat.ImageBlocks]），显示在块原来的位置；null 是挂在楼尾的。 */
    val block: Int? = null,
    /** 插图 agent 选的位置：正文里这段话所在那一段后面；null 挂在楼尾。 */
    val anchor: String? = null,
    /** 楼的消息 id，图库「回到那一层」的导航锚点；旧数据为 null 时回退用 [floor]。 */
    val messageId: Long? = null,
    /** 同一插图槽位的版本组；空串表示旧数据或独立图（尚未归组）。 */
    val groupId: String = "",
    /** 组内序号，0 起。 */
    val version: Int = 0,
    /** 该组当前生效的版本；正文渲染 / 导出只认它。 */
    val selected: Boolean = true,
)

/** 一个角色的提示词、负面词和画面中心（0–1，没写就让 NovelAI 自己排位置）。 */
@Serializable
data class Caption(val prompt: String, val uc: String = "", val x: Double? = null, val y: Double? = null)

/** 导出 / 正文只认选中的版本：历史版本只在图库里出现。 */
fun exportable(records: List<Record>): List<Record> = records.filter { it.selected }

class Illustrations(private val root: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    private fun dir(chatId: String) = File(root, chatId)
    private fun index(chatId: String) = File(dir(chatId), "index.json")

    fun image(chatId: String, id: String) = File(dir(chatId), "$id.png")

    /** 某个对话的全部插图（含所有历史版本），按生成时间排。图库读它。 */
    fun list(chatId: String): List<Record> {
        val file = index(chatId)
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<Record>>(file.readText()) }.getOrDefault(emptyList()).sortedBy { it.createdAt }
    }

    /** 某一楼当前生效的插图（只认 selected），按 slot 排。 */
    fun floor(chatId: String, floor: Int): List<Record> = list(chatId).filter { it.selected && it.floor == floor }.sortedBy { it.slot }

    /** 某条消息当前生效的插图（只认 selected），按 slot 排。 */
    fun byMessage(chatId: String, messageId: Long): List<Record> = list(chatId).filter { it.selected && it.messageId == messageId }.sortedBy { it.slot }

    /** 一个版本组的全部版本（含历史），按 version 排；空 groupId 不算一个组，返回空。 */
    fun group(chatId: String, groupId: String): List<Record> =
        if (groupId.isBlank()) emptyList() else list(chatId).filter { it.groupId == groupId }.sortedBy { it.version }

    /** 有索引的所有对话 id，供全局图库枚举。 */
    fun chatIds(): List<String> = root.listFiles()?.filter { it.isDirectory && File(it, "index.json").exists() }?.map { it.name }?.sorted() ?: emptyList()

    /** 把某张旧图（groupId 为空）归到一个新组，返回组 id；已有组则原样返回。归组后版本切换才稳定。 */
    fun ensureGroup(chatId: String, id: String): String? {
        val all = list(chatId)
        val target = all.firstOrNull { it.id == id } ?: return null
        if (target.groupId.isNotBlank()) return target.groupId
        val gid = UUID.randomUUID().toString()
        write(chatId, all.map { if (it.id == id) it.copy(groupId = gid, version = 0, selected = true) else it })
        return gid
    }

    /** 存一张新图：写文件、更新索引。同 id 会覆盖索引项并覆盖 PNG。 */
    fun put(chatId: String, bytes: ByteArray, record: Record): Record {
        val id = record.id.ifBlank { UUID.randomUUID().toString() }
        val saved = record.copy(id = id)
        dir(chatId).mkdirs()
        image(chatId, id).writeBytes(bytes)
        write(chatId, list(chatId).filterNot { it.id == id } + saved)
        return saved
    }

    /**
     * 在 [base] 的版本组里新增一个版本（重新抽卡 / 改提示词重画用），不覆盖原图。
     * 同组原有版本全部置为未选中，新版本 selected=true、version=max+1；[base] 里带上新 seed / 新 prompt。
     * 旧数据（groupId 为空）会在这一步顺手归组，原图变成该组 version=0 的历史版本。
     */
    fun putVersion(chatId: String, bytes: ByteArray, base: Record): Record {
        val all = list(chatId)
        val gid = base.groupId.ifBlank { UUID.randomUUID().toString() }
        val prepared = all.map { r ->
            when {
                r.id == base.id && base.groupId.isBlank() -> r.copy(groupId = gid, version = 0, selected = false)
                r.groupId == gid -> r.copy(selected = false)
                else -> r
            }
        }
        val nextVersion = (prepared.filter { it.groupId == gid }.maxOfOrNull { it.version } ?: -1) + 1
        val id = UUID.randomUUID().toString()
        val saved = base.copy(id = id, groupId = gid, version = nextVersion, selected = true, createdAt = System.currentTimeMillis())
        dir(chatId).mkdirs()
        image(chatId, id).writeBytes(bytes)
        write(chatId, prepared + saved)
        return saved
    }

    /** 把组内某一条设为生效版本，同组其它置未选中。 */
    fun select(chatId: String, id: String) {
        val all = list(chatId)
        val target = all.firstOrNull { it.id == id } ?: return
        val gid = target.groupId
        write(chatId, all.map { r ->
            when {
                gid.isNotBlank() && r.groupId == gid -> r.copy(selected = r.id == id)
                gid.isBlank() && r.id == id -> r.copy(selected = true)
                else -> r
            }
        })
    }

    /**
     * 删一个版本：删文件并从索引移除。若同组还有其它版本、且被删的正好是生效版本，
     * 自动选中 version 最大的一张；删到组内只剩一张时整组自然消失（没有剩余版本可留）。
     */
    fun delete(chatId: String, id: String) {
        val all = list(chatId)
        val target = all.firstOrNull { it.id == id } ?: return
        image(chatId, id).delete()
        val remaining = all.filterNot { it.id == id }
        val gid = target.groupId
        val next = if (gid.isNotBlank()) {
            val siblings = remaining.filter { it.groupId == gid }
            if (siblings.isNotEmpty() && siblings.none { it.selected }) {
                val keeper = siblings.maxByOrNull { it.version }
                remaining.map { r -> if (r.id == keeper?.id) r.copy(selected = true) else r }
            } else remaining
        } else remaining
        write(chatId, next)
    }

    /** 对话整个删掉。 */
    fun delete(chatId: String) {
        dir(chatId).deleteRecursively()
    }

    private fun write(chatId: String, records: List<Record>) {
        dir(chatId).mkdirs()
        index(chatId).writeText(json.encodeToString(ListSerializer(Record.serializer()), records))
    }
}
