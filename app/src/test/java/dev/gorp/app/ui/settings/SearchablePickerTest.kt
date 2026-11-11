package dev.gorp.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchablePickerTest {
    private val options = listOf(
        PickerOption("openai", "OpenAI", "对话 · 生图"),
        PickerOption("gemini", "Gemini", "对话 · 生图 · 语音"),
        PickerOption("zhipu", "智谱 GLM", "对话 · 向量"),
        PickerOption("novelai", "NovelAI", "生图"),
        PickerOption("sd", "SD WebUI", "生图 · 本地"),
        PickerOption("custom", "自定义"),
    )

    private fun keys(query: String) = filterOptions(options, query).map { it.key }

    @Test fun blankQueryKeepsEverythingInOrder() {
        assertEquals(options.map { it.key }, keys(""))
        assertEquals(options.map { it.key }, keys("   "))
    }

    @Test fun matchesNameIgnoringCase() {
        assertEquals(listOf("openai"), keys("openai"))
        assertEquals(listOf("zhipu"), keys("glm"))
        assertEquals(listOf("zhipu"), keys("智谱"))
    }

    @Test fun matchesCapabilityHint() {
        assertEquals(listOf("sd"), keys("本地"))
        assertEquals(listOf("gemini"), keys("语音"))
        assertEquals(listOf("openai", "gemini", "novelai", "sd"), keys("生图"))
    }

    @Test fun multipleWordsMustAllMatch() {
        assertEquals(listOf("sd"), keys("生图 本地"))
        assertEquals(listOf("openai", "gemini"), keys("对话 生图"))
        assertTrue(keys("对话 本地").isEmpty())
    }

    @Test fun noMatchGivesEmptyList() {
        assertTrue(keys("不存在的服务商").isEmpty())
    }

    @Test fun hintlessOptionStillMatchesByName() {
        assertEquals(listOf("custom"), keys("自定义"))
    }

    @Test fun filteredOptionsKeepTheirKeyForTheCallback() {
        // 回调拿到的是选项的 key，不是显示文字：过滤后点第一项，得到的就是那个 key。
        val first = filterOptions(options, "gemini").single()
        assertSame(options[1], first)
        assertEquals("gemini", first.key)
    }

    @Test fun searchOnlyAboveEight() {
        assertFalse(needsSearch(0))
        assertFalse(needsSearch(6))
        assertFalse(needsSearch(8))
        assertTrue(needsSearch(9))
        assertTrue(needsSearch(40))
        assertEquals(8, SEARCH_THRESHOLD)
    }
}
