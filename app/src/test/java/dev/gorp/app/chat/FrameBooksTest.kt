package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterBook
import dev.gorp.app.data.card.HelperEntries
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.card.Worldbooks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** 卡片脚本写世界书（replaceWorldbook）只写进当前对话的世界书，全局世界书不动。全部是合成数据。 */
class FrameBooksTest {
    private val raw = Json.parseToJsonElement(
        """[{"id":0,"comment":"常驻","constant":true,"content":"合成常驻"},
            {"id":1,"comment":"学院","keys":["学院"],"content":"合成学院"}]""",
    ).jsonArray
    private val book = CharacterBook("合成书", raw.map { WorldEntry.from(it.jsonObject) })

    private fun setup(): Triple<Worldbooks, ChatBooks, String> {
        val root = Files.createTempDirectory("framebooks").toFile()
        val global = Worldbooks(root).also { it.write("合成书", raw) }
        return Triple(global, ChatBooks(java.io.File(root, "chats")), global.read("合成书").toString())
    }

    private fun names(list: JsonArray) = list.map { it.jsonObject["name"]!!.jsonPrimitive.contentOrNull }

    @Test fun addedEntryLandsInChatCopyOnly() {
        val (global, store, before) = setup()
        val view = FrameBooks.view(ChatBook.apply(book, store.overrides("对话甲")), { true })
        val helper = HelperEntries.toHelper(view)
        val added = Json.parseToJsonElement("""{"name":"新线索","content":"合成新条目","strategy":{"type":"selective","keys":["钥匙"]}}""")
        val result = FrameBooks.write(store, "对话甲", book, { true }, JsonArray(helper + added))

        assertEquals(before, global.read("合成书").toString())
        val chat = ChatBook.apply(book, store.overrides("对话甲"))!!
        assertEquals(listOf("常驻", "学院", "新线索"), chat.entries.map { it.comment })
        assertEquals(listOf("常驻", "学院", "新线索"), names(HelperEntries.toHelper(result)))
        // 别的对话看不到。
        assertEquals(listOf("常驻", "学院"), ChatBook.apply(book, store.overrides("对话乙"))!!.entries.map { it.comment })
        // 没改的条目不复制。
        assertEquals(setOf(2), store.overrides("对话甲").keys)
    }

    @Test fun editAndRemoveStayInChat() {
        val (global, store, before) = setup()
        val helper = HelperEntries.toHelper(FrameBooks.view(book, { true }))
        val edited = JsonObject(helper[1].jsonObject + ("content" to JsonPrimitive("改过的学院")))
        FrameBooks.write(store, "对话甲", book, { true }, JsonArray(listOf(edited)))

        assertEquals(before, global.read("合成书").toString())
        val chat = ChatBook.apply(book, store.overrides("对话甲"))!!
        // 删掉的原书条目在对话里关掉（提示词不用、页面看不到），对话世界书页还能撤销。
        assertEquals(listOf("学院"), chat.entries.filter { it.enabled }.map { it.comment })
        assertTrue(ChatBook.isRemoved(chat.entries.first { it.comment == "常驻" }.raw))
        assertEquals("改过的学院", chat.entries.single { it.enabled }.content)
        assertEquals(listOf("学院"), names(HelperEntries.toHelper(FrameBooks.view(chat, { true }))))
        // 撤销删除的副本就回到原书。
        assertTrue(store.revert("对话甲", 0))
        assertEquals(listOf("常驻", "学院"), ChatBook.apply(book, store.overrides("对话甲"))!!.entries.map { it.comment })
    }

    @Test fun otherBooksEntriesUntouchedAndNewUidsDoNotCollide() {
        val (_, store, _) = setup()
        // uid 0 属于这本，uid 1 属于另一本绑定的书：页面只看到、只写这本的。
        val mine = { uid: Int -> uid == 0 }
        val helper = HelperEntries.toHelper(FrameBooks.view(book, mine))
        assertEquals(listOf("常驻"), names(helper))
        val added = Json.parseToJsonElement("""{"name":"新条目","content":"合成"}""")
        FrameBooks.write(store, "对话甲", book, mine, JsonArray(helper + added))
        val chat = ChatBook.apply(book, store.overrides("对话甲"))!!
        assertEquals(listOf("常驻", "学院", "新条目"), chat.entries.map { it.comment })
        assertEquals(listOf(0, 1, 2), chat.entries.map { WorldBook.uid(chat, it) })
        assertFalse(store.overrides("对话甲").containsKey(1))
        assertEquals(2, store.overrides("对话甲").keys.single())
        assertEquals(2, store.overrides("对话甲")[2]!!["id"]!!.jsonPrimitive.int)
    }
}
