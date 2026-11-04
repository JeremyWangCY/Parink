package dev.gorp.app.chat

import dev.gorp.app.data.image.Record
import dev.gorp.app.data.image.nonEmptyGallery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 全局图库筛选：只有空索引的对话不进下拉，有记录的对话保留。全部合成数据。 */
class GalleryFilterTest {

    @Test
    fun emptyChatIsDroppedAndNonEmptyKept() {
        val map = mapOf(
            "empty" to emptyList(),
            "has" to listOf(Record(id = "r1", prompt = "雨夜")),
        )
        val filtered = nonEmptyGallery(map)

        assertFalse(filtered.containsKey("empty"))
        assertTrue(filtered.containsKey("has"))
        assertEquals(listOf("r1"), filtered.getValue("has").map { it.id })
    }
}
