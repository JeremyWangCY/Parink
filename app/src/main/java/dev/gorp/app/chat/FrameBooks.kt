package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterBook
import dev.gorp.app.data.card.HelperEntries
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * 卡片脚本（TavernHelper 的 getWorldbook / replaceWorldbook）看到和写的世界书：卡绑定的书在这个对话里的样子。
 * 写只落在对话世界书（[ChatBooks]，写时复制）：改了的条目存副本，新增的分新号，删掉的存一条关掉的「已删」副本（[ChatBook.removed]）；
 * 全局世界书只能由用户在世界书页手动编辑。
 * 卡绑定了几本书时合成一本，[mine] 判断某个条目号是不是页面要的那本书的。
 */
object FrameBooks {
    /** 对话里这本书的条目（角色卡格式，id 写成书里的条目号，页面的 uid 就是它）。[chat] 是套过对话改动的书。 */
    fun view(chat: CharacterBook?, mine: (Int) -> Boolean): JsonArray {
        val book = chat ?: return JsonArray(emptyList())
        return JsonArray(
            book.entries.mapNotNull { entry ->
                val uid = WorldBook.uid(book, entry)
                if (mine(uid) && !ChatBook.isRemoved(entry.raw)) JsonObject(entry.raw + ("id" to JsonPrimitive(uid))) else null
            },
        )
    }

    /**
     * 页面把这本书整本换成 [helper]（WorldbookEntry 列表）。[base] 是没套对话改动的书（卡书 + 初始化改动）。
     * 和对话里现在的样子比：变了的写副本，原书里有、页面里没了的写「已删」副本，对话里新增后又删掉的直接撤销。
     * 返回写完后页面看到的这本书。
     */
    fun write(store: ChatBooks, chatId: String, base: CharacterBook?, mine: (Int) -> Boolean, helper: JsonArray): JsonArray {
        val overrides = store.overrides(chatId)
        val chat = ChatBook.apply(base, overrides)
        val previous = view(chat, mine)
        val before = previous.associate { (it as JsonObject).uid() to it }
        val baseUids = base?.let { b -> b.entries.map { WorldBook.uid(b, it) } }.orEmpty().toSet()
        // 别的书、已删的副本占着的号都不能给新条目用。
        val taken = (baseUids + overrides.keys + chat?.let { b -> b.entries.map { WorldBook.uid(b, it) } }.orEmpty()).toMutableSet()
        var next = (taken.maxOrNull() ?: -1) + 1
        val after = HelperEntries.fromHelper(helper, previous).map { item ->
            val entry = item as JsonObject
            val uid = entry.uid()
            if (uid in before || uid !in taken) { taken += uid; entry }
            else JsonObject(entry + ("id" to JsonPrimitive(next))).also { taken += next; next++ }
        }
        val kept = after.map { it.uid() }.toSet()
        // 写回会补默认字段，所以拿旧条目原样走一遍「转给页面再写回」再比：页面原样传回的条目不算改，不复制。
        after.forEach { entry ->
            val old = before[entry.uid()] as? JsonObject
            val same = old != null && HelperEntries.fromHelper(JsonArray(listOf(HelperEntries.toHelper(old, 0))), JsonArray(listOf(old))).singleOrNull() == entry
            if (!same) store.put(chatId, entry.uid(), entry)
        }
        before.forEach { (uid, entry) ->
            if (uid in kept) return@forEach
            if (uid in baseUids) store.put(chatId, uid, ChatBook.removed(entry as JsonObject)) else store.revert(chatId, uid)
        }
        return view(ChatBook.apply(base, store.overrides(chatId)), mine)
    }

    private fun JsonObject.uid() = (this["id"] as? JsonPrimitive)?.intOrNull ?: -1
}
