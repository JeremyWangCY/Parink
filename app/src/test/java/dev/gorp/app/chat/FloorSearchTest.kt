package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 正文检索的两个纯逻辑：LIKE 转义（一个 % 不该把整局搜出来）和命中段截取（关键词不能被切掉）。
 * SQL 本身要在真机 / instrumentation 上验，这里只钉不依赖数据库的部分。
 */
class FloorSearchTest {
    @Test fun escapeNeutralizesWildcards() {
        assertEquals("100\\%", FloorSearch.escape("100%"))
        assertEquals("a\\_b", FloorSearch.escape("a_b"))
        assertEquals("\\\\", FloorSearch.escape("\\"))
        // 普通关键词原样返回，不要无故加反斜杠。
        assertEquals("雨停之后", FloorSearch.escape("雨停之后"))
    }

    @Test fun shortPreviewIsShownWhole() {
        val text = "她把手里的伞递过来"
        assertEquals(text, FloorSearch.snippet(text, "伞"))
    }

    @Test fun newlinesAreFlattened() {
        assertEquals("第一行 第二行", FloorSearch.snippet("第一行\n第二行", "第二行"))
    }

    @Test fun longPreviewKeepsTheHit() {
        val body = "前".repeat(400) + "关键词" + "后".repeat(400)
        val cut = FloorSearch.snippet(body, "关键词", size = 120)
        assertTrue(cut.contains("关键词"))
        assertEquals(120 + 2, cut.length) // 两端各一个省略号
        assertTrue(cut.startsWith("…"))
        assertTrue(cut.endsWith("…"))
    }

    @Test fun hitNearTheStartDoesNotLeadWithEllipsis() {
        val body = "关键词" + "后".repeat(400)
        val cut = FloorSearch.snippet(body, "关键词", size = 120)
        assertTrue(cut.contains("关键词"))
        assertFalse(cut.startsWith("…"))
        assertTrue(cut.endsWith("…"))
    }

    @Test fun hiddenBlocksAreNotSearchable() {
        // 思维链整段是隐藏的：搜「世界観」不该命中，否则片段一开头就是 <think>。
        val text = "<think>✿ 世界観チェック</think>\n她把伞收起来。"
        val shown = FloorSearch.visible(text)
        assertFalse(shown.contains("世界観"))
        assertTrue(shown.contains("把伞收起来"))
        assertFalse(shown.contains("<"))
    }

    @Test fun panelMarkupIsNotSearchable() {
        // 面板是 HTML：标签本身不该成为可搜的正文，也不该进片段。
        val text = "<div class=\"panel\"><b>雨</b>停了</div>"
        val shown = FloorSearch.visible(text)
        assertFalse(shown.contains("div"))
        assertTrue(shown.contains("雨"))
    }

    @Test fun sizeIsRespectedForExactPreview() {
        val cut = FloorSearch.snippet("a".repeat(300), "a", size = 60)
        assertEquals(61, cut.length)
    }
}
