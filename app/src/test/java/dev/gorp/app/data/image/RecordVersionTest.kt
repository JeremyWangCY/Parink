package dev.gorp.app.data.image

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 插图版本链（slotId / selected / createdAt / prune）：全合成数据。 */
class RecordVersionTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: Illustrations
    private val png = byteArrayOf(1, 2, 3)
    private val png2 = byteArrayOf(4, 5, 6)

    @Before fun setup() { store = Illustrations(tmp.newFolder("illustrations")) }

    private fun rec(id: String, at: Long, selected: Boolean, slotId: String = "s", messageId: Long? = 1L) = Record(
        id = id, prompt = "猫", floor = 0, slot = 0, createdAt = at,
        messageId = messageId, slotId = slotId, selected = selected,
    )

    @Test fun putVersionKeepsOriginalPngAndSingleSelected() {
        val v0 = store.put("c", png, rec("v0", 1000, true))
        val v1 = store.putVersion("c", png2, v0.copy(seed = 99L))
        val all = store.list("c")
        assertEquals(2, all.size)
        assertArrayEquals(png, store.image("c", v0.id).readBytes())   // 旧 PNG 未被覆盖
        assertTrue(store.image("c", v1.id).exists())                   // 新 PNG 另存
        assertFalse(v0.id == v1.id)
        assertEquals(v0.slotId, v1.slotId)
        assertEquals(1, all.count { it.selected })
        assertTrue(all.first { it.id == v1.id }.selected)
        assertFalse(all.first { it.id == v0.id }.selected)
    }

    @Test fun selectKeepsSingleSelected() {
        store.put("c", png, rec("v0", 1000, true))
        store.put("c", png, rec("v1", 2000, false))
        store.select("c", "v0")
        val all = store.list("c").associateBy { it.id }
        assertTrue(all["v0"]!!.selected)
        assertFalse(all["v1"]!!.selected)
        assertEquals(1, all.values.count { it.selected })
        store.select("c", "v1")
        assertEquals(setOf("v1"), store.list("c").filter { it.selected }.map { it.id }.toSet())
    }

    @Test fun deleteCurrentAutoSelectsNewestSibling() {
        store.put("c", png, rec("v0", 1000, false))
        store.put("c", png, rec("v1", 2000, false))
        store.put("c", png, rec("v2", 3000, true))
        store.delete("c", "v2")   // 删生效版本，应自动选 createdAt 最大的 v1
        val all = store.list("c")
        assertEquals(2, all.size)
        assertEquals(setOf("v1"), all.filter { it.selected }.map { it.id }.toSet())
    }

    @Test fun deleteLastSlotDisappears() {
        store.put("c", png, rec("v0", 1000, false))
        store.put("c", png, rec("v1", 2000, true))
        store.delete("c", "v1")
        store.delete("c", "v0")
        assertTrue(store.list("c").isEmpty())
        assertTrue(store.slot("c", "s").isEmpty())
        assertFalse(store.image("c", "v0").exists())
        assertFalse(store.image("c", "v1").exists())
    }

    @Test fun slotOrderedByCreatedAt() {
        store.put("c", png, rec("v2", 2000, false))
        store.put("c", png, rec("v1", 1000, false))
        store.put("c", png, rec("v3", 3000, true))
        assertEquals(listOf("v1", "v2", "v3"), store.slot("c", "s").map { it.id })
    }

    @Test fun deleteSlotRemovesAllVersions() {
        store.put("c", png, rec("v0", 1000, false, slotId = "s1"))
        store.put("c", png, rec("v1", 2000, true, slotId = "s1"))
        store.put("c", png, rec("keep", 3000, true, slotId = "s2"))
        store.deleteSlot("c", "s1")
        assertEquals(listOf("keep"), store.list("c").map { it.id })
        assertFalse(store.image("c", "v0").exists())
        assertFalse(store.image("c", "v1").exists())
    }

    @Test fun pruneDropsDeadFloorsAllVersions() {
        store.put("c", png, rec("alive0", 1000, true, messageId = 10L))
        store.put("c", png, rec("dead0", 2000, false, messageId = 99L))
        store.put("c", png, rec("dead1", 3000, true, messageId = 99L))
        store.put("c", png, rec("legacy", 4000, true, messageId = null))  // 旧数据 messageId=null 保守保留
        store.prune("c", setOf(10L))
        val ids = store.list("c").map { it.id }.toSet()
        assertEquals(setOf("alive0", "legacy"), ids)
        assertFalse(store.image("c", "dead0").exists())
        assertFalse(store.image("c", "dead1").exists())
    }

    @Test fun associateOnlySelectedAndLiveFallsBackToFloor() {
        val ids = listOf(10L, 20L)
        val a = rec("a", 1, true, slotId = "s", messageId = 10L)
        val b = rec("b", 2, false, slotId = "s", messageId = 10L)
        val dead = rec("d", 3, true, slotId = "t", messageId = 99L)   // messageId 不在存活 ids
        val old = Record(id = "o", prompt = "猫", floor = 1, slot = 0, createdAt = 4, slotId = "u", selected = true)
        val map = associateSelectedByMessage(listOf(a, b, dead, old), ids)
        assertEquals(listOf("a"), map[10L]?.map { it.id })
        assertEquals(listOf("o"), map[20L]?.map { it.id })             // 旧数据 floor=1 → ids[1]=20
        assertFalse(map.containsKey(99L))                              // 失效楼层的选中版也丢弃
    }
}
