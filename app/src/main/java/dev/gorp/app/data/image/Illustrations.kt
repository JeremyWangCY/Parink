package dev.gorp.app.data.image

import android.content.Context
import dev.gorp.app.data.store.JsonFileStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** 每对话一个目录：chatId/images/{id}.png + index.json。
 *  图片按楼层归属，[[IMAGE:n]] 按 n 从 0 取该楼第 n 张。
 */
class Illustrations(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class Record(
        val id: String,
        val messageId: String = "",
        val file: String,
        val prompt: String = "",
        val params: String = "{}",
        val createdAt: Long = System.currentTimeMillis(),
    )

    private fun dir(chatId: String) = File(File(context.filesDir, "images"), chatId).apply { mkdirs() }
    private fun index(chatId: String) = File(dir(chatId), "index.json")
    private fun store(chatId: String) = JsonFileStore(
        file = index(chatId),
        serializer = ListSerializer(Record.serializer()),
        json = json,
        defaultValue = { emptyList() },
    )

    fun list(chatId: String): List<Record> = store(chatId).read()

    /** 正文引用：[messageId] → 该楼图片（0 槽未选则按历史顺序全部）。 */
    fun forMessage(chatId: String, messageId: String): List<Record> =
        list(chatId).filter { it.messageId == messageId }

    /** 图库：全部记录，新→旧。 */
    fun gallery(chatId: String): List<Record> = list(chatId).sortedByDescending { it.createdAt }

    fun put(chatId: String, messageId: String, png: ByteArray, prompt: String, params: String = "{}"): Record {
        val rec = Record(UUID.randomUUID().toString(), messageId, "", prompt, params)
        val file = File(dir(chatId), "${rec.id}.png")
        file.writeBytes(png)
        val saved = rec.copy(file = file.name)
        return store(chatId).update { current ->
            current.filter { it.file != file.name } + saved
        }.last()
    }

    /** 0 槽选择：同一 messageId 下被取消的旧图退回图库（messageId 置空）。 */
    fun select(chatId: String, messageId: String, id: String) {
        store(chatId).update { current ->
            if (current.none { it.id == id }) return@update current
            current.map {
                when {
                    it.id == id -> it.copy(messageId = messageId)
                    it.messageId == messageId -> it.copy(messageId = "")
                    else -> it
                }
            }
        }
    }

    fun delete(chatId: String, id: String) {
        val removed = list(chatId).filter { it.id == id }
        if (removed.isEmpty()) return
        store(chatId).update { current -> current.filterNot { it.id == id } }
        removed.forEach { File(dir(chatId), it.file).delete() }
    }

    fun file(chatId: String, rec: Record) = File(dir(chatId), rec.file)

    fun deleteChat(chatId: String) { dir(chatId).deleteRecursively() }
}
