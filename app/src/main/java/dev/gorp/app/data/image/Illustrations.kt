package dev.gorp.app.data.image

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 插图库：每张图一个文件（files/illustrations/<对话 id>/<图 id>.png），旁边记一张索引 [Record]。
 * 楼层和图的对应关系不存数据库，记在图名的 floor 字段里；删对话时整目录删掉（[ChatEngine.deleteChat] 调 [delete]）。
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
)

/** 一个角色的提示词、负面词和画面中心（0–1，没写就让 NovelAI 自己排位置）。 */
@Serializable
data class Caption(val prompt: String, val uc: String = "", val x: Double? = null, val y: Double? = null)

class Illustrations(private val root: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    private fun dir(chatId: String) = File(root, chatId)
    private fun index(chatId: String) = File(dir(chatId), "index.json")

    fun image(chatId: String, id: String) = File(dir(chatId), "$id.png")

    /** 某个对话的全部插图，按生成时间排。 */
    fun list(chatId: String): List<Record> {
        val file = index(chatId)
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<Record>>(file.readText()) }.getOrDefault(emptyList()).sortedBy { it.createdAt }
    }

    /** 某一楼的插图。 */
    fun floor(chatId: String, floor: Int): List<Record> = list(chatId).filter { it.floor == floor }.sortedBy { it.slot }

    /** 存一张新图：写文件、更新索引。 */
    fun put(chatId: String, bytes: ByteArray, record: Record): Record {
        val id = record.id.ifBlank { UUID.randomUUID().toString() }
        val saved = record.copy(id = id)
        dir(chatId).mkdirs()
        image(chatId, id).writeBytes(bytes)
        write(chatId, list(chatId).filterNot { it.id == id } + saved)
        return saved
    }

    fun delete(chatId: String, id: String) {
        image(chatId, id).delete()
        write(chatId, list(chatId).filterNot { it.id == id })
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
