package dev.gorp.app.data.card

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

/**
 * 界面订阅卡设置 / 卡档案的约定：peek 不碰磁盘，observe 先给当前值、改了再给新值，update 读改写一步落盘。
 * 都是合成数据，临时目录里跑完就删。
 */
class CardStoreContractTest {
    private fun <T> temp(block: (java.io.File) -> T): T {
        val dir = Files.createTempDirectory("gorp-store").toFile()
        return try { block(dir) } finally { dir.deleteRecursively() }
    }

    @Test fun setupsPeekObserveUpdate() = temp { dir ->
        // 磁盘上已有一份，但这个实例还没读过：peek 不该去读它。
        CardSetups(dir).put("a", CardSetups.Setup(imageStyle = "水彩"))
        val setups = CardSetups(dir)
        assertNull(setups.peek("a"))
        runBlocking {
            assertEquals("水彩", setups.observe("a").first().imageStyle)
            assertEquals("水彩", setups.peek("a")?.imageStyle)
            val written = setups.update("a") { it.copy(imageStyle = "厚涂") }
            assertEquals("厚涂", written.imageStyle)
            assertEquals("厚涂", setups.observe("a").first().imageStyle)
            assertEquals("厚涂", CardSetups(dir).get("a").imageStyle)
            setups.delete("a")
            assertNull(setups.observe("a").first().imageStyle)
        }
    }

    @Test fun profilesPeekObserveUpdate() = temp { dir ->
        val profiles = CardProfiles(dir)
        assertNull(profiles.peek("x"))
        runBlocking {
            // 没初始化过的卡：observe 给 null，update 什么都不做。
            assertNull(profiles.observe("x").first())
            assertEquals(CardProfiles.Cached(null), profiles.peek("x"))
            assertNull(profiles.update("x") { it.copy(analysis = "不该写进去") })
            assertNull(CardProfiles(dir).get("x"))

            profiles.put("x", CardProfiles.Profile(analysis = "初稿"))
            assertEquals("初稿", profiles.observe("x").first()?.analysis)
            val written = profiles.update("x") { it.copy(analysis = "改过") }
            assertNotNull(written)
            assertEquals("改过", profiles.observe("x").first()?.analysis)
            assertEquals("改过", CardProfiles(dir).get("x")?.analysis)
        }
    }
}
