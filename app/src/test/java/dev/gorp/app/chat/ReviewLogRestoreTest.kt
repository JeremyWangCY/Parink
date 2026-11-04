package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * G10：评审记录里存了改前原文，恢复原文后要能按楼清掉那一条记录，别的楼不受影响。
 * 全部用合成文本，不依赖用户真实卡 / 模板 / 预设。
 */
class ReviewLogRestoreTest {
    @get:Rule val folder = TemporaryFolder()

    private fun log() = Review.Log(File(folder.root, "reviews"))

    @Test fun originalIsKeptAndRemoveOnlyDropsThatFloor() {
        val log = log()
        val original = "改前：他捡起剑。"
        log.put("c", 1L, Review.Log.Entry(original, score = 5, applied = 2))
        log.put("c", 2L, Review.Log.Entry("另一楼的原文", score = 8))

        // 数据层有改前原文，恢复原文才有得可写（ChatEngine.restoreReview 用 entry.original）。
        assertEquals(original, log.get("c", 1L)?.original)

        // 恢复第 1 楼后清掉它的评审记录，第 2 楼原样留着。
        log.remove("c", 1L)
        assertNull(log.get("c", 1L))
        assertEquals("另一楼的原文", log.get("c", 2L)?.original)
        assertEquals(setOf(2L), log.all("c").keys)
    }

    @Test fun removeOnMissingFileIsNoOp() {
        val log = log()
        // 还没建文件就恢复，不该抛异常，也不该凭空造出记录。
        log.remove("c", 99L)
        assertNull(log.get("c", 99L))
        assertEquals(emptyMap<Long, Review.Log.Entry>(), log.all("c"))
    }
}
