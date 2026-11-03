package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class IllustratorBudgetTest {
    @Test fun budgetCountsOnlyToday() {
        val utc = TimeZone.getTimeZone("UTC")
        val now = 10L * 24 * 3600 * 1000 + 3600_000
        val yesterday = now - 24L * 3600 * 1000
        assertEquals(Illustrator.MAX_PER_FLOOR, Illustrator.budgetLeft(listOf(now), 0, now, utc))
        assertEquals(2, Illustrator.budgetLeft(listOf(now, yesterday, yesterday), 3, now, utc))
        assertEquals(0, Illustrator.budgetLeft(listOf(now, now, now, now), 3, now, utc))
    }

    @Test fun seedIsStablePerCast() {
        val a = Illustrator.seed(listOf(Illustrator.Figure("白鸟", "x"), Illustrator.Figure("路明非", "y")))
        val b = Illustrator.seed(listOf(Illustrator.Figure("路明非", "z"), Illustrator.Figure("白鸟", "w")))
        assertEquals(a, b)
        assertNull(Illustrator.seed(emptyList()))
    }
}
