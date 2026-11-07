package dev.gorp.app

import org.junit.Assert.assertEquals
import org.junit.Test

/** token / 字数缩写的唯一口径；整数倍不带小数，接近 100 万时不能写成 1000k。 */
class FormatTest {
    @Test fun compactsWithoutSpuriousDecimals() {
        assertEquals("0", Format.number(0))
        assertEquals("999", Format.number(999))
        assertEquals("1.2k", Format.number(1234))
        assertEquals("12k", Format.number(12_000))
        assertEquals("1M", Format.number(1_000_000))
        assertEquals("1.5M", Format.number(1_500_000))
    }

    @Test fun roundingNearOneMillionSwitchesUnit() {
        assertEquals("1M", Format.number(999_999))
        assertEquals("1M", Format.number(999_950))
        assertEquals("999.9k", Format.number(999_900))
    }
}
