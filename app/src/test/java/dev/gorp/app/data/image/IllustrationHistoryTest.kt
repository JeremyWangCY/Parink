package dev.gorp.app.data.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 同一个插图位置的历史版本：重新生成不覆盖、设为当前、删除版本、数量上限（合成数据，临时目录）。
 */
class IllustrationHistoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: Illustrations
    private val png = byteArrayOf(1, 2, 3)

    @Before fun setup() {
        store = Illustrations(tmp.newFolder("illustrations"))
    }

    private fun first(): Record = store.put("c", png, Record(id = "v0", prompt = "一只猫", model = "nai", floor = 3, slot = 0, createdAt = 1000L, messageId = 77L, slotId = "s", selected = true))

    /** 模拟重新生成：同一槽位新增一个版本（时间递增）。 */
    private fun regenerate(base: Record, n: Int): Record {
        // putVersion 用当前时间当版本时间：隔开一毫秒，新旧顺序才分得清。
        Thread.sleep(2)
        return store.putVersion("c", png, base.copy(seed = n.toLong()))
    }

    @Test fun regenerateKeepsEveryOlderVersionAndTheNewestIsCurrent() {
        val base = first()
        val v1 = regenerate(base, 1)
        val v2 = regenerate(base, 2)
        val versions = store.slot("c", "s")
        assertEquals(3, versions.size)
        // 旧的都还在、PNG 也在；只有最新的是生效版本。
        versions.forEach { assertTrue(store.image("c", it.id).exists()) }
        assertEquals(listOf(v2.id), versions.filter { it.selected }.map { it.id })
        // 每版自己的参数（种子）各自保留。
        assertEquals(setOf<Long?>(null, 1L, 2L), versions.map { it.seed }.toSet())
        assertEquals(v1.slotId, v2.slotId)
    }

    @Test fun setAsCurrentSwitchesWhichVersionTheTextUsesAndNothingElse() {
        val base = first()
        val v1 = regenerate(base, 1)
        regenerate(base, 2)
        store.select("c", v1.id)
        val versions = store.slot("c", "s")
        assertEquals(3, versions.size)
        assertEquals(listOf(v1.id), versions.filter { it.selected }.map { it.id })
        // 正文只认被选中的那一张。
        assertEquals(listOf(v1.id), store.selected("c").map { it.id })
    }

    @Test fun deletingOneVersionKeepsTheOthersAndRepicksTheNewestWhenTheCurrentOneGoes() {
        val base = first()
        val v1 = regenerate(base, 1)
        val v2 = regenerate(base, 2)
        // 删的正是生效的最新一版：自动选中剩下里最新的。
        store.delete("c", v2.id)
        val left = store.slot("c", "s")
        assertEquals(2, left.size)
        assertFalse(store.image("c", v2.id).exists())
        assertEquals(1, left.count { it.selected })
        assertEquals(v1.id, left.single { it.selected }.id)
        // 删非当前的一版：当前不变。
        val current = left.single { it.selected }
        val other = left.first { !it.selected }
        store.delete("c", other.id)
        assertEquals(listOf(current.id), store.slot("c", "s").map { it.id })
    }

    @Test fun deletingTheLastVersionEmptiesThePosition() {
        val base = first()
        store.delete("c", base.id)
        assertTrue(store.slot("c", "s").isEmpty())
        assertFalse(store.image("c", base.id).exists())
        assertTrue(store.list("c").isEmpty())
    }

    @Test fun oldSingleImageIsOneVersionAndRegeneratingAddsToIt() {
        File(tmp.root, "illustrations/c").mkdirs()
        File(tmp.root, "illustrations/c/index.json").writeText("""[{"id":"old","prompt":"一只猫","floor":3,"slot":0,"createdAt":100}]""")
        File(tmp.root, "illustrations/c/old.png").writeBytes(png)
        val only = store.list("c").single()
        assertEquals("old", only.slotId)
        regenerate(only, 1)
        val versions = store.slot("c", "old")
        assertEquals(2, versions.size)
        assertEquals(1, versions.count { it.selected })
    }

    @Test fun historyIsCappedByEvictingTheOldestUnselectedVersions() {
        val base = first()
        repeat(Illustrations.MAX_VERSIONS + 5) { regenerate(base, it + 1) }
        val versions = store.slot("c", "s")
        assertEquals(Illustrations.MAX_VERSIONS, versions.size)
        // 生效的（最新的）一定留着，被淘汰的是最旧的，PNG 一并删掉。
        assertEquals(1, versions.count { it.selected })
        assertEquals(versions.maxOf { it.createdAt }, versions.single { it.selected }.createdAt)
        assertFalse(store.image("c", "v0").exists())
        assertEquals(Illustrations.MAX_VERSIONS, File(tmp.root, "illustrations/c").listFiles { f -> f.extension == "png" }!!.size)
    }

    @Test fun evictionNeverTouchesTheSelectedVersionEvenWhenItIsTheOldest() {
        val base = first()
        repeat(Illustrations.MAX_VERSIONS) { regenerate(base, it + 1) }
        // 把最旧的 v0 设为当前，再生成一版：新版本成为当前，v0 不再是当前所以才会被淘汰；
        // 反过来，只要它还是当前，就不在候选里。
        val versions = store.slot("c", "s")
        val oldest = versions.minBy { it.createdAt }
        store.select("c", oldest.id)
        val overflow = Illustrations.overflow(store.slot("c", "s") + Record(id = "extra", prompt = "p", slotId = "s", selected = false, createdAt = 9_999L))
        assertTrue(overflow.none { it.id == oldest.id })
        assertEquals(1, overflow.size)
    }
}
