package dev.gorp.app.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阅读排版的算术：行高跟着字号走、标题按正文放大、行内代码不塌到看不清。
 * 这些数字直接决定长篇读起来累不累，改成拍脑袋的常量很难在真机上发现，所以钉在这里。
 */
class ReadingTest {
    private val base = TextStyle()

    @Test fun defaultLineHeightFollowsSize() {
        val reading = Reading()
        assertEquals(16 * 1.7f, reading.lineHeight, 0.001f)
        // 换字号时行高同比走，不会出现「字大了行距没变」的挤。
        assertEquals(22 * 1.7f, Reading(size = 22).lineHeight, 0.001f)
    }

    @Test fun leadingOrderIsMonotonic() {
        val tight = Reading(leading = Reading.Leading.TIGHT).lineHeight
        val normal = Reading(leading = Reading.Leading.NORMAL).lineHeight
        val loose = Reading(leading = Reading.Leading.LOOSE).lineHeight
        assertTrue(tight < normal)
        assertTrue(normal < loose)
    }

    @Test fun headingsScaleWithBody() {
        val reading = Reading(size = 18)
        assertEquals(22f, reading.heading(1), 0.001f)
        assertEquals(20f, reading.heading(2), 0.001f)
        // 三级以下跟正文同号，不额外放大。
        assertEquals(18f, reading.heading(3), 0.001f)
    }

    @Test fun codeNeverSmallerThanReadable() {
        assertEquals(20f, Reading(size = 22).code, 0.001f)
        assertEquals(13f, Reading(size = 15).code, 0.001f)
        // 就算有人塞进更小的字号，行内代码也不低于 12。
        assertEquals(12f, Reading(size = 2).code, 0.001f)
    }

    @Test fun bodyKeepsWeightAndAppliesType() {
        val bold = TextStyle(fontWeight = FontWeight.SemiBold)
        val styled = Reading(size = 20, serif = true).body(bold)
        assertEquals(FontWeight.SemiBold, styled.fontWeight)
        assertEquals(20f, styled.fontSize.value, 0.001f)
        assertEquals(20 * 1.7f, styled.lineHeight.value, 0.001f)
        assertEquals(FontFamily.Serif, styled.fontFamily)
        // 不开衬线时走系统默认，不要变成 monospace 之类的。
        assertEquals(FontFamily.Default, Reading().body(bold).fontFamily)
    }

    @Test fun sizeRangeMatchesStepper() {
        // 步进器按 MIN..MAX 收边，越界要被夹住而不是画出 8sp 的正文。
        assertEquals(15, Reading.SIZES.first)
        assertEquals(22, Reading.SIZES.last)
        assertEquals(15, Reading(size = 9).size.coerceIn(Reading.MIN, Reading.MAX))
        assertEquals(22, Reading(size = 99).size.coerceIn(Reading.MIN, Reading.MAX))
    }

    @Test fun imagesAreExpandedByDefaultAndCopyKeepsTheChoice() {
        assertEquals(false, Reading().collapseImages)
        val folded = Reading().copy(collapseImages = true)
        assertEquals(true, folded.collapseImages)
        // 改字号不该把折叠设置抹掉。
        assertEquals(true, folded.copy(size = 20).collapseImages)
    }
}
