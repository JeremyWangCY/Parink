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
        Glyph.entries.forEach { glyph -> glyph.paths.forEach { assertTrue("${glyph.key} 的路径有非法字符：$it", allowed.matches(it.replace(Regex("^(f:|[sh]:[a-z]+:)"), ""))) } }
    }

    @Test fun importAndExportAreNotDownward() {
        // 导入 / 导出的箭头是横向的：路径里不出现「向下」的箭头头（V 向下的斜线对）。
        val download = Glyph.Download.paths.joinToString()
        assertTrue(download.contains("l4 4 4-4"))
        listOf(Glyph.Import, Glyph.Export).forEach { assertTrue("${it.key} 不该画向下箭头", !it.paths.joinToString().contains("l4 4 4-4")) }
    }

    // —— 图标色板（第二色）——

    private fun saturation(c: androidx.compose.ui.graphics.Color): Float {
        val max = maxOf(c.red, c.green, c.blue)
        val min = minOf(c.red, c.green, c.blue)
        return if (max == 0f) 0f else (max - min) / max
    }

    @Test fun paletteIsExactlySixCalmWarmColours() {
        val hues = LightCraft.icons
        assertEquals(6, hues.all.size)
        assertEquals("六个颜色不许重复", 6, hues.all.toSet().size)
        assertEquals(IconHue.entries.map { it.key }.toSet(), setOf("red", "sage", "peach", "sky", "butter", "gray"))
        // 低到中饱和度：不许有霓虹色。
        hues.all.forEach { assertTrue("饱和度太高：$it", saturation(it) <= 0.6f) }
        // 每个色名都能取到色值。
        IconHue.entries.forEach { hues.of(it.key) }
    }

    @Test fun everyIconColourIsOneOfThePalette() {
        val known = IconHue.entries.map { it.key }.toSet()
        Glyph.entries.forEach { glyph ->
            glyph.paths.mapNotNull(Glyph::hueOf).forEach { assertTrue("${glyph.key} 用了色板外的颜色 $it", it in known) }
        }
    }

    @Test fun secondColourIsASmallAccentNotAWholeFill() {
        // 每个图标要么没有第二色、要么保留墨线（墨线 + 第二色），不许整张图只剩一块填色——
        // 例外：「添加 / 选中 / 脉搏」这类本来只有一两笔的图标，笔画本身就是第二色。
        val strokeOnlyHue = setOf("add", "check", "pulse")
        Glyph.entries.forEach { glyph ->
            val hueFills = glyph.paths.count { it.startsWith("h:") }
            val ink = glyph.paths.count { Glyph.isInk(it) }
            if (glyph.key !in strokeOnlyHue) assertTrue("${glyph.key} 没有墨线", ink > 0 || hueFills == 0)
        }
        // 至少一半以上的图标有性格（第二色），但也留一批中性的（导航箭头、关闭、减号……）。
        val colored = Glyph.entries.count { g -> g.paths.any { !Glyph.isInk(it) } }
        assertTrue("有第二色的图标太少：$colored", colored >= Glyph.entries.size / 2)
        assertTrue("没有留中性图标", colored < Glyph.entries.size)
        listOf(Glyph.Back, Glyph.Close, Glyph.Minus, Glyph.ChevronRight).forEach { assertTrue("${it.key} 应保持中性", it.paths.all(Glyph::isInk)) }
    }

    @Test fun semanticColoursAreConsistent() {
        fun hues(g: Glyph) = g.paths.mapNotNull(Glyph::hueOf).toSet()
        // 删除类用赭红，添加 / 选中 / 完成用鼠尾草绿，设置 / 更多用暖灰，导入天蓝、导出蜜桃、下载鼠尾草。
        assertTrue("red" in hues(Glyph.Trash) && "red" in hues(Glyph.AlertCircle) && "red" in hues(Glyph.Stop))
        assertEquals(setOf("sage"), hues(Glyph.Add))
        assertEquals(setOf("sage"), hues(Glyph.Check))
        assertTrue("sage" in hues(Glyph.CheckCircle))
        assertTrue("gray" in hues(Glyph.Settings) && "gray" in hues(Glyph.More))
        assertTrue("sky" in hues(Glyph.Import) && "peach" in hues(Glyph.Export) && "sage" in hues(Glyph.Download))
        assertTrue("butter" in hues(Glyph.Search))
        assertTrue("red" in hues(Glyph.Book))
    }
}
