package dev.gorp.app.chat

import android.content.Context
import androidx.room.withTransaction
import dev.gorp.app.data.db.BranchEntity
import dev.gorp.app.data.db.ChatEntity
import dev.gorp.app.data.db.GoRPDatabase
import dev.gorp.app.data.db.MessageEntity
import dev.gorp.app.data.db.StateDao
import dev.gorp.app.data.db.copyTo
import dev.gorp.app.data.store.JsonFileStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class BranchLink(val parent: String, val fromFloor: Int, val label: String = "")

@Serializable
data class BranchNode(val id: String, val title: String, val link: BranchLink? = null)

/** 树形分支：fork 快照复制 + 边关系；promote 仅重指楼层入口。 */
class Branches(
    private val context: Context,
    private val db: GoRPDatabase,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private fun dir(cardId: String) = File(File(context.filesDir, "branches"), cardId).apply { mkdirs() }
    private fun store(cardId: String) = JsonFileStore(
        file = File(dir(cardId), "tree.json"),
        serializer = BranchLink.serializer(),
        json = json,
        defaultValue = { BranchLink(parent = "", fromFloor = 0) },
    )

    /** 记录根节点。根链接无 parent。 */
    fun buildTree(root: ChatEntity) {
        store(root.id).write(BranchLink(parent = "", fromFloor = 0, label = root.title))
    }

    fun links(chatId: String): BranchLink? =
        runCatching { store(chatId).read() }.getOrNull()?.takeIf { it.parent.isNotEmpty() }

    fun link(child: String, parent: String, fromFloor: Int, label: String) {
        store(child).write(BranchLink(parent, fromFloor, label))
    }

    fun detach(chatId: String) {
        store(chatId).write(BranchLink(parent = "", fromFloor = 0))
    }

    /** 从指定楼之前复制全部楼层/状态/聊天元数据到新对话；调用方负责取消当前生成。 */
    suspend fun fork(src: ChatEntity, toFloor: Int, label: String = "分支"): ChatEntity {
        val id = UUID.randomUUID().toString()
        val title = "${src.title} · $label"
        return db.withTransaction {
            val chat = src.copy(
                id = id,
                title = title,
                floor = toFloor,
                updatedAt = System.currentTimeMillis(),
            )
            db.chats().insert(chat)
            db.messages().forChat(src.id).filter { it.seq <= toFloor }.forEach { message ->
                db.messages().insert(message.copyTo(chatId = id))
                db.states().get(src.id, message.seq)?.let { state ->
                    db.states().insert(state.copy(chatId = id))
                }
            }
            chat
        }.also { link(id, src.id, toFloor, label) }
    }

    /** 主对话重指到某分支的最新楼。 */
    suspend fun promote(target: ChatEntity, branch: ChatEntity) {
        db.chats().update(
            target.copy(
                floor = branch.floor,
                updatedAt = System.currentTimeMillis(),
                cardId = branch.cardId,
            ),
        )
        detach(branch.id)
    }

    private fun MessageEntity.copyTo(chatId: String) =
        MessageEntity(
            id = UUID.randomUUID().toString(),
            chatId = chatId,
            seq = seq,
            role = role,
            content = content,
            variablesJson = variablesJson,
            swipes = swipes,
            createdAt = createdAt,
            imageMeta = imageMeta,
        )
}
