package dev.gorp.app.chat

import dev.gorp.app.data.db.ChatDao
import dev.gorp.app.data.db.ChatEntity
import dev.gorp.app.data.db.MessageDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 分支：从某一楼复制出一局新对话接着玩，原对话不动。父子关系记在 branches.json 里（不改数据库表），
 * 对话页按它画成一棵树。记录表、纪要按楼层 id 记，复制后 id 变了，所以分支从那一楼起重新积累。
 */
class Branches(private val file: File, private val chats: ChatDao, private val messages: MessageDao) {
    @Serializable
    data class Link(val child: String, val parent: String, val floor: Int, val at: Long)

    /** 树上的一个节点：[depth] 从 0 起。 */
    data class Node(val chatId: String, val title: String, val depth: Int, val floor: Int?, val current: Boolean)

    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized fun links(): List<Link> = runCatching { json.decodeFromString<List<Link>>(file.readText()) }.getOrDefault(emptyList())

    @Synchronized private fun save(links: List<Link>) {
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(links))
    }

    /** 复制第 0..[floor] 楼到新对话，返回新对话 id。 */
    suspend fun fork(chatId: String, floor: Int): String = withContext(Dispatchers.IO) {
        val chat = chats.get(chatId) ?: throw IllegalArgumentException("对话不存在")
        val history = messages.all(chatId)
        require(floor in history.indices) { "楼层越界" }
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val siblings = links().count { it.parent == chatId } + 1
        chats.insert(ChatEntity(id, chat.cardId, "${chat.title} · 分支 $siblings", chat.openingId, now, now))
        history.take(floor + 1).forEach { messages.insert(it.copy(id = 0, chatId = id)) }
        save(links() + Link(id, chatId, floor, now))
        id
    }

    /** 删对话时把它从树上摘掉，孩子挂到它的父亲下面。 */
    fun forget(chatId: String) {
        val all = links()
        val parent = all.firstOrNull { it.child == chatId }
        save(all.filter { it.child != chatId }.map { if (it.parent == chatId && parent != null) it.copy(parent = parent.parent) else it }.filter { it.parent != chatId })
    }

    suspend fun tree(chatId: String): List<Node> = withContext(Dispatchers.IO) {
        val all = links()
        val titles = (all.flatMap { listOf(it.child, it.parent) } + chatId).distinct().associateWith { chats.get(it)?.title }
        tree(all, chatId) { titles[it] }
    }

    companion object {
        /** 找到 [chatId] 所在的整棵树，先序排开。[title] 返回 null 的（已删的）跳过。 */
        fun tree(links: List<Link>, chatId: String, title: (String) -> String?): List<Node> {
            val parentOf = links.associate { it.child to it }
            var root = chatId
            val seen = mutableSetOf(root)
            while (true) root = parentOf[root]?.parent?.takeIf(seen::add) ?: break
            val children = links.groupBy { it.parent }
            val out = mutableListOf<Node>()
            fun walk(id: String, depth: Int, floor: Int?) {
                val name = title(id) ?: return
                out += Node(id, name, depth, floor, id == chatId)
                children[id].orEmpty().sortedBy { it.at }.forEach { walk(it.child, depth + 1, it.floor) }
            }
            walk(root, 0, null)
            return out
        }
    }
}
