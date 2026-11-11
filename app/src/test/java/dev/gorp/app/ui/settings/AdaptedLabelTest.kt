package dev.gorp.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptedLabelTest {
    @Test fun shortNameIsKept() = assertEquals("《怪谈社》适配版", adaptedLabel("怪谈社"))

    @Test fun longNameIsTruncatedWithEllipsis() = assertEquals("《一二三四五六…》适配版", adaptedLabel("一二三四五六七八九十"))

    @Test fun blankNameFallsBack() = assertEquals("适配版", adaptedLabel("  "))
}
