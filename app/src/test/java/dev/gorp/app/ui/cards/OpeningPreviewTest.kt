package dev.gorp.app.ui.cards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 开场白预览文本生成，全部用合成数据，不引入任何真实卡 / 模板 / 预设。 */
class OpeningPreviewTest {

    /** 长文本截断：正文前 LIMIT 字 + 「…」，并标出全文 N 字。 */
    @Test
    fun longTextIsTruncatedAndMarkedAsSummary() {
        // 合成数据：5000 字长开场白，包在 <content> 里，外面挂 think / options 干扰块。
        val body = "雨".repeat(5000)
        val raw = "<think>内部思考不该出现</think><content>$body</content><options>出门\n留下</options>"
        val result = OpeningPreview.build(raw)

        assertTrue(result.truncated)
        assertTrue(result.long)
        assertEquals(5000, result.fullLength)
        assertEquals(OpeningPreview.LIMIT + 1, result.text.length) // 前 N 字 + 「…」
        assertTrue(result.text.startsWith("雨"))
        assertTrue(result.text.endsWith("…"))
        assertEquals("预览 · 全文 5000 字", result.badge)
    }

    /** 去掉统一标签：think / options / recap 等块不进预览，正文原样保留。 */
    @Test
    fun unifiedTagsAreStrippedWhileBodyIsKept() {
        val raw = "<think>先想清楚</think>\n<content>门开了，风灌进来。<div>木牌<br>写着字</div></content>\n" +
            "<options>\n1. 出门\n2. 留下\n</options>\n<recap>门开了</recap>\n<disclaimer>略</disclaimer>"
        val result = OpeningPreview.build(raw)

        assertFalse(result.truncated)
        assertFalse(result.long)
        assertNull(result.badge)
        // 正文保留，HTML 标签清成空白，统一标签块（思考 / 选项 / 小总结 / 防截断）都不出现。
        assertTrue(result.text.contains("门开了，风灌进来"))
        assertTrue(result.text.contains("木牌"))
        assertTrue(result.text.contains("写着字"))
        assertFalse(result.text.contains("先想清楚"))
        assertFalse(result.text.contains("出门"))
        assertFalse(result.text.contains("<"))
        assertFalse(result.text.contains(">"))
    }

    /** 没有 <content> 块时，Tags.content 去掉其它统一标签块，纯正文照常保留。 */
    @Test
    fun noContentBlockStillKeepsPlainBody() {
        val raw = "<think>思考</think>她抬起头。<options>离开</options>"
        assertEquals("她抬起头。", OpeningPreview.build(raw).text)
        assertEquals("她抬起头。", OpeningPreview.plain(raw))
    }

    /** 前端 HTML 开场白：标签被清成空白、多余空白折叠，只留可读正文。 */
    @Test
    fun htmlTagsBecomeSpacesAndBodySurvives() {
        val raw = "<div class=\"greeting\"><p>欢迎来到<strong>旅店</strong>。</p><p>请坐。</p></div>"
        val result = OpeningPreview.build(raw)
        assertEquals("欢迎来到旅店。请坐。", result.text.replace(" ", ""))
        assertTrue(result.text.contains("欢迎来到"))
        assertTrue(result.text.contains("请坐"))
        assertFalse(result.text.contains("<div"))
    }

    /** 大预览的渲染源：传了宏渲染就先展开 {{user}}，不传则保持原样（既有行为不变）。 */
    @Test
    fun renderSourceExpandsMacrosOnlyWhenRenderGiven() {
        val raw = "<content>{{user}}制服的第二颗扣子</content>"
        val rendered = OpeningPreview.renderSource(raw, emptyList()) { it.replace("{{user}}", "阿青") }
        assertTrue(rendered.contains("阿青"))
        assertFalse(rendered.contains("{{user}}"))
        // 不传 render：不展开，字面量照旧保留，保证既有调用方 / 单测不动。
        assertEquals("{{user}}制服的第二颗扣子", OpeningPreview.renderSource(raw, emptyList()))
    }

    /**
     * 卡详情对话列表的一行预览（走查 A3）：楼层存的是 &lt;think&gt; 转义标签、正文里留着模型照抄的 {{person}}。
     * 和正文同一套：解实体、展开宏、去标签；没认出的宏不显示。
     */
    @Test
    fun chatLineDecodesEntitiesRendersMacrosAndDropsLeftovers() {
        val raw = "&lt;think&gt;先想想&lt;/think&gt;\n&lt;content&gt;{{user}}沿着{{person}}的视线看去，A &amp;amp; B。&lt;/content&gt;"
        val line = OpeningPreview.line(raw) { it.replace("{{user}}", "阿青") }
        assertEquals("阿青沿着的视线看去，A &amp; B。", line)
        assertFalse(line, "think" in line || "content" in line || "{{" in line || "&lt;" in line)
        assertEquals("<b>", OpeningPreview.unescape("&LT;b&gt;"))
    }

    /** 复查新问题 2：解不出来的宏不删，指玩家的换成用户名，其余换成卡名；函数宏照旧去掉。 */
    @Test
    fun leftoverMacrosBecomeNames() {
        val raw = "绮罗香的眼睛先沿着{{person}}的视线转向窗户，{{narrator}}没说话。{{getvar::hp}}"
        assertEquals("绮罗香的眼睛先沿着阿青的视线转向窗户，怪谈社没说话。", OpeningPreview.line(raw, user = "阿青", char = "怪谈社"))
        assertEquals("你好，阿青", OpeningPreview.line("你好，{{Player}}", user = "阿青", char = "怪谈社"))
    }

    /** 复查新问题 1：最近一楼只有思考 / 前端标签时，往前找第一条有正文的楼层。 */
    @Test
    fun chatLineSkipsTagOnlyFloors() {
        fun floor(seq: Int, text: String) = "$seq${OpeningPreview.SEQ_SEP}$text"
        // 查询拼出来的顺序不保证，按楼号排。
        val joined = listOf(
            floor(3, "&lt;think&gt;只是思考&lt;/think&gt;"),
            floor(1, "第一楼的正文"),
            floor(2, "<content>第二楼：{{user}}推开门</content>"),
            floor(4, "<StatusBlock></StatusBlock>"),
        ).joinToString(OpeningPreview.FLOOR_SEP.toString())
        assertEquals("第二楼：阿青推开门", OpeningPreview.chatLine(joined, { it.replace("{{user}}", "阿青") }))
        // 全是标签：退回最近一楼的标签名。
        assertEquals("<StatusBlock>", OpeningPreview.chatLine(listOf(floor(1, "<think>x</think>"), floor(2, "<StatusBlock></StatusBlock>")).joinToString(OpeningPreview.FLOOR_SEP.toString())))
        assertEquals("…", OpeningPreview.chatLine(""))
        // 没有楼号的老格式（单楼）也认。
        assertEquals("单楼", OpeningPreview.chatLine("单楼"))
    }
}
