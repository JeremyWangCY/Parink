package dev.gorp.app.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 配色的硬约束：全应用就那几支颜色，且每一对「文字 / 底」都得看得清。
 * 颜色是手调的十六进制，改一个数很难在真机上发现它掉到 4.5 以下，所以把对比度钉在测试里。
 */
class PaletteTest {
    private fun channel(value: Float): Double {
        val c = value.toDouble()
        return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
    }

    private fun luminance(color: Color): Double =
        0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)

    /** WCAG 对比度，1:1 到 21:1。 */
    private fun contrast(a: Color, b: Color): Double {
        val first = luminance(a)
        val second = luminance(b)
        return (maxOf(first, second) + 0.05) / (minOf(first, second) + 0.05)
    }

    private fun assertReadable(fg: Color, bg: Color, atLeast: Double, what: String) {
        val ratio = contrast(fg, bg)
        assertTrue("$what 只有 ${"%.2f".format(ratio)}:1，低于 $atLeast", ratio >= atLeast)
    }

    @Test fun darkTextIsReadableOnEverySurface() {
        listOf(LightTones to "浅色", DarkTones to "深色").forEach { (tones, name) ->
            // 正文与次要文字要在页面、浮起面、浅蓝底上都过 AA——这三处是长文阅读的全部背景。
            val ink = if (name == "浅色") LightScheme.onSurface else DarkScheme.onSurface
            listOf(tones.page, tones.raised, tones.tint).forEach { bg ->
                assertReadable(ink, bg, 4.5, "$name 正文")
                assertReadable(tones.faint, bg, 4.5, "$name 次要文字")
            }
        }
    }

    @Test fun accentIsReadableAsTextAndAsFill() {
        listOf(LightScheme to "浅色", DarkScheme to "深色").forEach { (scheme, name) ->
            assertReadable(scheme.primary, scheme.surface, 4.5, "$name 蓝字在白底")
            assertReadable(scheme.primary, scheme.primaryContainer, 4.5, "$name 蓝字在浅蓝胶囊上")
            // 反过来的用法：实心蓝按钮上的字。
            assertReadable(scheme.onPrimary, scheme.primary, 4.5, "$name 蓝色按钮上的字")
        }
    }

    @Test fun positiveAndNegativeColorsAreReadable() {
        listOf(Triple(LightTones, LightScheme, "浅色"), Triple(DarkTones, DarkScheme, "深色")).forEach { (tones, scheme, name) ->
            assertReadable(tones.good, tones.page, 4.5, "$name 绿字")
            assertReadable(tones.good, tones.raised, 4.5, "$name 绿字在卡片上")
            assertReadable(scheme.error, tones.page, 4.5, "$name 红字")
            assertReadable(scheme.onErrorContainer, scheme.errorContainer, 4.5, "$name 警示胶囊")
        }
    }

    @Test fun chartHuesStandOutOnPage() {
        // 图表分色是图元，按 3:1 算；太浅的颜色在条形里会糊成一片。
        listOf(Triple(LightTones, LightScheme, "浅色"), Triple(DarkTones, DarkScheme, "深色")).forEach { (tones, scheme, name) ->
            assertReadable(scheme.primary, tones.page, 3.0, "$name 图表第一支")
            assertReadable(tones.good, tones.page, 3.0, "$name 图表第二支")
            assertReadable(tones.warm, tones.page, 3.0, "$name 图表第三支")
            assertReadable(tones.faint, tones.page, 3.0, "$name 图表第四支")
        }
    }

    @Test fun accentButtonIsReadable() {
        listOf(LightTones to "浅色", DarkTones to "深色").forEach { (tones, name) ->
            assertReadable(tones.onAccent, tones.accent, 4.5, "$name 强调色按钮上的字")
            assertReadable(tones.accent, tones.raised, 3.0, "$name 强调色按钮在纸上")
        }
    }

    @Test fun hairlineIsVisibleButQuiet() {
        listOf(LightTones to "浅色", DarkTones to "深色").forEach { (tones, name) ->
            val ratio = contrast(tones.rule, tones.page)
            assertTrue("$name 描边几乎看不见", ratio > 1.05)
            assertTrue("$name 描边抢了正文的戏", ratio < 2.0)
        }
    }
}
