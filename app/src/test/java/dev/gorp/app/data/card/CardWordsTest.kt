package dev.gorp.app.data.card

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 每轮正文的字数区间：范围校验、写进提示词的一句、设置文件的读写兼容。 */
class CardWordsTest {
    @Test
    fun validatesRange() {
        assertTrue(CardSetups.Words.valid(1500, 2000))
        assertTrue(CardSetups.Words.valid(300, 6000))
        // 上下限互换算不出来，等于没设。
        assertFalse(CardSetups.Words.valid(2000, 1500))
        assertFalse(CardSetups.Words.valid(1500, 1500))
        // 范围外：300 以下是两三句话，6000 以上单轮就吃满上下文。
        assertFalse(CardSetups.Words.valid(299, 2000))
        assertFalse(CardSetups.Words.valid(1500, 6001))
    }

    @Test
    fun ofNeedsBothEnds() {
        assertEquals(CardSetups.Words(1500, 2000), CardSetups.Words.of(1500, 2000))
        assertNull(CardSetups.Words.of(null, 2000))
        assertNull(CardSetups.Words.of(1500, null))
        assertNull(CardSetups.Words.of(2000, 1500))
    }

    @Test
    fun noteCarriesTheRange() {
        val note = CardSetups.Words(1500, 2000).note
        assertTrue(note.contains("1500–2000"))
        assertTrue(note.contains("不含变量块"))
        assertEquals("1500–2000 字", CardSetups.Words(1500, 2000).label)
    }

    @Test
    fun setupRoundTrip() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        val setup = CardSetups.Setup(window = 6, words = CardSetups.Words(1200, 1800))
        val text = json.encodeToString(CardSetups.Setup.serializer(), setup)
        assertEquals(setup, json.decodeFromString<CardSetups.Setup>(text))
    }

    /** 老设置文件没有 words：解码成 null（不限），不会被当成坏档。 */
    @Test
    fun oldSetupHasNoWords() {
        val setup = Json { ignoreUnknownKeys = true }.decodeFromString<CardSetups.Setup>("""{"window":4}""")
        assertNull(setup.words)
        assertEquals(4, setup.window)
    }
}
