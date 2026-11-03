package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ReviewTest {
    @Test fun parsesVerdictAndSkipsBadFixes() {
        val verdict = Review.parse("好的：{\"score\":\"7.5\",\"issues\":[\"节奏拖\",\" \"],\"fixes\":[{\"find\":\"他笑了\",\"replace\":\"她笑了\"},{\"find\":\"\"},{\"find\":\"多余\"}]}")
        assertEquals(7, verdict.score)
        assertEquals(listOf("节奏拖"), verdict.issues)
        assertEquals(listOf(Review.Fix("他笑了", "她笑了"), Review.Fix("多余", "")), verdict.fixes)
        assertNull(Review.parse("{\"fixes\":[]}").score)
        assertEquals(10, Review.parse("{\"score\":42}").score)
        assertThrows(IllegalArgumentException::class.java) { Review.parse("没问题") }
    }

    @Test fun appliesOnlyFoundFixesOnce() {
        val (text, applied) = Review.apply("他笑了。他笑了。", listOf(Review.Fix("他笑了", "她笑了"), Review.Fix("不存在", "x")))
        assertEquals("她笑了。他笑了。", text)
        assertEquals(1, applied)
    }

    @Test fun leavesProtectedBlocksAndTagsAlone() {
        val text = "<status>他笑了</status>\n他笑了。\n<UpdateVariable>_.set('好感', 1)</UpdateVariable>\nimage###他笑了###"
        val (out, applied) = Review.apply(text, listOf(
            Review.Fix("他笑了", "她笑了"),
            Review.Fix("好感", "敌意"),
            Review.Fix("</status>", ""),
            Review.Fix("。", "<b>。</b>"),
        ))
        assertEquals("<status>他笑了</status>\n她笑了。\n<UpdateVariable>_.set('好感', 1)</UpdateVariable>\nimage###他笑了###", out)
        assertEquals(1, applied)
    }

    @Test fun deletionCollapsesBlankLines() {
        val (out, _) = Review.apply("甲。\n\n总之，这是难忘的一天。\n\n乙。", listOf(Review.Fix("总之，这是难忘的一天。", "")))
        assertEquals("甲。\n\n乙。", out)
    }

    @Test fun retagsOldTags() {
        assertEquals("<content a=\"1\">正文</content>", Review.retag("<game a=\"1\">正文</game>"))
    }
}
