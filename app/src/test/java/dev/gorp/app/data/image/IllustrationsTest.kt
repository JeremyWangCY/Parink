package dev.gorp.app.data.image

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 插图库基础读写：全合成数据（TemporaryFolder + 合成 Record / index.json），不碰真实卡 / 模板 / 预设 / 用户图片。 */
class IllustrationsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var store: Illustrations

    @Before fun setup() {
        root = tmp.newFolder("illustrations")
        store = Illustrations(root)
    }

    private val pngA = byteArrayOf(1, 2, 3, 4)
    private val pngB = byteArrayOf(9, 8, 7, 6)

    private fun rec(id: String, slot: Int = 0, selected: Boolean = true) = Record(
        id = id, prompt = "一只猫", negative = "模糊", model = "nai",
        floor = 3, slot = slot, createdAt = 1000L + slot,
        messageId = 77L, slotId = "s", selected = selected,
    )

    private fun writeIndex(chatId: String, json: String) {
        File(root, chatId).mkdirs()
        File(File(root, chatId), "index.json").writeText(json)
    }

    @Test fun oldIndexMissingFieldsFallsBackToIndependentSlot() {
        writeIndex("c", """[{"id":"old1","prompt":"一只猫","floor":3,"slot":0,"createdAt":100}]""")
        val r = store.list("c").single()
        assertEquals("old1", r.slotId)          // 缺 slotId 兜底为 id
        assertTrue(r.selected)                    // 缺 selected 视为 true
        assertNull(r.messageId)
        assertEquals(3, r.floor)
        assertEquals(1, store.floor("c", 3).size)
        assertEquals(1, store.selected("c").size)
        // 幂等：再读一次仍是同一个稳定槽位
        assertEquals("old1", store.list("c").single().slotId)
    }

    @Test fun badJsonDegradesToEmptyList() {
        writeIndex("c", "{ not json ")
        assertTrue(store.list("c").isEmpty())
        assertTrue(store.selected("c").isEmpty())
        assertTrue(store.selectedByMessage("c", listOf(77L)).isEmpty())
    }

    @Test fun putSameIdOverwritesIndexAndPng() {
        store.put("c", pngA, rec("x"))
        store.put("c", pngB, rec("x").copy(prompt = "两只猫"))
        val all = store.list("c")
        assertEquals(1, all.size)
        assertEquals("两只猫", all.single().prompt)
        assertArrayEquals(pngB, store.image("c", "x").readBytes())
    }

    @Test fun deleteRemovesPngAndIndex() {
        store.put("c", pngA, rec("x"))
        store.delete("c", "x")
        assertFalse(store.image("c", "x").exists())
        assertTrue(store.list("c").isEmpty())
    }

    @Test fun allChatIdsOnlyIndexedChats() {
        store.put("cA", pngA, rec("a"))
        store.put("cB", pngA, rec("b"))
        File(root, "emptyDir").mkdirs()   // 无 index.json 不算
        assertEquals(listOf("cA", "cB"), store.allChatIds())
    }

    @Test fun floorAndByMessageOnlySelected() {
        store.put("c", pngA, rec("a", slot = 0, selected = true))
        store.put("c", pngA, rec("b", slot = 1, selected = false))
        assertEquals(listOf("a"), store.floor("c", 3).map { it.id })
        assertEquals(listOf("a"), store.byMessage("c", 77L).map { it.id })
        assertEquals(2, store.list("c").size)  // 全版本仍在，图库用
    }

    /** 旧数据 slotId 为空时，putVersion 必须落到 base 自己的 id 上，不能另开槽位留下两个 selected。 */
    @Test fun putVersion_fallsBackToBaseIdWhenSlotIdBlank() {
        store.put("c", pngA, rec("base").copy(slotId = ""))
        // put 原样写入，不改写 slotId：磁盘上仍是空串（list() 只是读时兜底）
        assertTrue(File(File(root, "c"), "index.json").readText().replace(" ", "").contains("\"slotId\":\"\""))
        val base = rec("base").copy(slotId = "")
        val saved = store.putVersion("c", pngB, base)
        val all = store.list("c")
        // ① 新旧两条 slotId 相同，且等于 base.id
        assertEquals("base", saved.slotId)
        assertEquals(setOf("base"), all.map { it.slotId }.toSet())
        // ② 只有一条 selected
        assertEquals(1, all.count { it.selected })
        assertEquals(saved.id, all.single { it.selected }.id)
        // ③ slot() 能查到两条
        assertEquals(setOf("base", saved.id), store.slot("c", "base").map { it.id }.toSet())
        assertEquals(2, store.slot("c", "base").size)
    }

    @Test fun selectedOnlyReturnsSelected() {
        store.put("c", pngA, rec("a", slot = 0, selected = true))
        store.put("c", pngA, rec("b", slot = 1, selected = false))
        store.put("c", pngA, rec("c2", slot = 2, selected = true).copy(slotId = "t"))
        assertEquals(setOf("a", "c2"), store.selected("c").map { it.id }.toSet())
        val byMsg = store.selectedByMessage("c", listOf(77L))
        assertEquals(setOf("a", "c2"), byMsg[77L]?.map { it.id }?.toSet())
    }
}
