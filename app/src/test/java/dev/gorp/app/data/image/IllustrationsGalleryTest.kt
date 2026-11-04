package dev.gorp.app.data.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 插图版本库：全合成数据，不碰任何真实卡 / 模板 / 预设 / 用户图片。 */
class IllustrationsGalleryTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var store: Illustrations

    @Before fun setup() {
        root = tmp.newFolder("illustrations")
        store = Illustrations(root)
    }

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1)

    private fun base(
        id: String,
        floor: Int = 3,
        groupId: String = "",
        selected: Boolean = true,
        version: Int = 0,
        messageId: Long? = 77L,
    ) = Record(
        id = id, prompt = "一只猫", negative = "模糊", model = "nai",
        floor = floor, slot = 0, createdAt = 1000L + version,
        seed = 42L, characters = emptyList(), anchor = "结尾一段",
        messageId = messageId, groupId = groupId, version = version, selected = selected,
    )

    /** 直接写一份旧格式的 index.json（不含任何新字段），验证向后兼容。 */
    private fun writeOldIndex(chatId: String, json: String) {
        val dir = File(root, chatId)
        dir.mkdirs()
        File(dir, "index.json").writeText(json)
    }

    @Test fun oldRecordGetsSelectedAndEmptyGroup() {
        writeOldIndex("chatA", """[{"id":"old1","prompt":"一只猫","floor":3,"slot":0,"createdAt":100}]""")
        val r = store.list("chatA").single()
        assertTrue(r.selected)
        assertEquals("", r.groupId)
        assertEquals(0, r.version)
        assertNull(r.messageId)
        assertEquals(1, store.floor("chatA", 3).size)
    }

    @Test fun floorAndByMessageOnlyReturnSelected() {
        store.put("chatA", png, base("a", selected = true, version = 0, groupId = "g"))
        store.put("chatA", png, base("b", selected = false, version = 1, groupId = "g"))
        assertEquals(listOf("a"), store.floor("chatA", 3).map { it.id })
        assertEquals(listOf("a"), store.byMessage("chatA", 77L).map { it.id })
        assertEquals(2, store.list("chatA").size) // 全版本仍在，供图库用
    }

    @Test fun exportableOnlyKeepsSelected() {
        val all = listOf(base("a", selected = true), base("b", selected = false), base("c", selected = true))
        assertEquals(listOf("a", "c"), exportable(all).map { it.id })
    }

    @Test fun putVersionKeepsOriginalAndSingleSelected() {
        val original = store.put("chatA", png, base("v0", groupId = "", selected = true))
        val second = store.putVersion("chatA", png, original.copy(seed = 99L, prompt = "一只猫"))
        val all = store.list("chatA")
        assertEquals(2, all.size)
        assertTrue(all.any { it.id == original.id }) // 原图仍在
        assertEquals(1, all.count { it.selected }) // 组内恰好一条 selected
        assertTrue(second.selected)
        assertEquals(1, second.version)
        assertTrue(second.groupId.isNotBlank())
        // 旧独立图顺手归组，成为 version=0 的历史版本
        val old = all.first { it.id == original.id }
        assertEquals(0, old.version)
        assertFalse(old.selected)
        assertEquals(second.groupId, old.groupId)
    }

    @Test fun selectMovesSelectedToPrevious() {
        val v0 = store.put("chatA", png, base("v0", groupId = "", selected = true))
        val v1 = store.putVersion("chatA", png, v0.copy(seed = 5L))
        store.select("chatA", v0.id) // 切回前一张
        val all = store.list("chatA").associateBy { it.id }
        assertTrue(all[v0.id]!!.selected)
        assertFalse(all[v1.id]!!.selected)
        assertEquals(1, all.values.count { it.selected })
    }

    @Test fun deleteCurrentAutoSelectsAdjacent() {
        val v0 = store.put("chatA", png, base("v0", groupId = "", selected = true))
        val v1 = store.putVersion("chatA", png, v0.copy(seed = 5L))
        store.delete("chatA", v1.id) // 删当前生效版本，应自动选回相邻的 v0
        val all = store.list("chatA")
        assertEquals(1, all.size)
        assertEquals(v0.id, all.single().id)
        assertTrue(all.single().selected)
    }

    @Test fun deleteLastRemovesWholeGroup() {
        val v0 = store.put("chatA", png, base("v0", groupId = "", selected = true))
        val v1 = store.putVersion("chatA", png, v0.copy(seed = 5L))
        val gid = v1.groupId
        store.delete("chatA", v1.id)
        store.delete("chatA", v0.id)
        assertTrue(store.list("chatA").isEmpty())
        assertTrue(store.group("chatA", gid).isEmpty())
        // 独立旧图（无组）删掉即整组消失
        val solo = store.put("chatA", png, base("solo"))
        store.delete("chatA", solo.id)
        assertFalse(store.list("chatA").any { it.id == "solo" })
    }

    @Test fun ensureGroupGivesStableIdAndGroupListsVersions() {
        val v0 = store.put("chatA", png, base("v0", groupId = ""))
        val gid = store.ensureGroup("chatA", "v0")!!
        assertTrue(gid.isNotBlank())
        assertEquals(gid, store.ensureGroup("chatA", "v0")) // 幂等
        store.putVersion("chatA", png, v0.copy(groupId = gid, seed = 7L))
        val g = store.group("chatA", gid)
        assertEquals(2, g.size)
        assertEquals(listOf(0, 1), g.map { it.version })
    }

    @Test fun chatIdsListsOnlyIndexedChats() {
        store.put("chatA", png, base("a"))
        store.put("chatB", png, base("b"))
        assertEquals(listOf("chatA", "chatB"), store.chatIds())
    }
}
