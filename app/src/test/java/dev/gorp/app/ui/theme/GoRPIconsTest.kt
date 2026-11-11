package dev.gorp.app.ui.theme

import dev.gorp.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 图标集的硬约束：每个图标都有 contentDescription 字符串资源、key 和路径都不重复定义、路径只用线稿命令（不夹色号）。
 */
class GoRPIconsTest {
    private val strings: String = listOf(File("src/main/res/values/strings.xml"), File("app/src/main/res/values/strings.xml"))
        .first { it.isFile }.readText()

    @Test fun everyGlyphHasADescriptionString() {
        Glyph.entries.forEach { glyph ->
            val match = Regex("""<string name="icon_${glyph.key}">([^<]+)</string>""").find(strings)
            assertTrue("${glyph.key} 缺 contentDescription 字符串 icon_${glyph.key}", match != null && match.groupValues[1].isNotBlank())
            // 资源 id 对得上（Glyph 里引用的就是这一条）。
            assertEquals(R.string::class.java.getField("icon_${glyph.key}").getInt(null), glyph.desc)
        }
    }

    @Test fun noDuplicateDefinitions() {
        val keys = Glyph.entries.map { it.key }
        assertEquals("key 重复：" + keys.groupBy { it }.filterValues { it.size > 1 }.keys, keys.size, keys.toSet().size)
        val shapes = Glyph.entries.map { it.paths.joinToString("|") }
        assertEquals("有两个图标画得一模一样", shapes.size, shapes.toSet().size)
        // 描述也不许重名：读屏里两个不同图标不能念成同一个词。
        val labels = Glyph.entries.map { Regex("""<string name="icon_${it.key}">([^<]+)</string>""").find(strings)!!.groupValues[1] }
        assertEquals("contentDescription 重名：" + labels.groupBy { it }.filterValues { it.size > 1 }.keys, labels.size, labels.toSet().size)
    }

    @Test fun pathsAreStrokeOnlyCommands() {
        val allowed = Regex("""^[MmLlHhVvCcSsQqTtAaZz0-9eE.,\s-]+$""")
        Glyph.entries.forEach { glyph -> glyph.paths.forEach { assertTrue("${glyph.key} 的路径有非法字符：$it", allowed.matches(it.removePrefix("f:"))) } }
    }

    @Test fun importAndExportAreNotDownward() {
        // 导入 / 导出的箭头是横向的：路径里不出现「向下」的箭头头（V 向下的斜线对）。
        val download = Glyph.Download.paths.joinToString()
        assertTrue(download.contains("l4 4 4-4"))
        listOf(Glyph.Import, Glyph.Export).forEach { assertTrue("${it.key} 不该画向下箭头", !it.paths.joinToString().contains("l4 4 4-4")) }
    }
}
