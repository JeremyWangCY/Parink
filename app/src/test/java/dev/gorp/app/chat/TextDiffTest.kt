package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class TextDiffTest {
    @Test fun diffsLinesAndKeepsContext() {
        val lines = TextDiff.lines("a\nb\nc\nd\ne", "a\nb\nX\nd\ne")
        assertEquals(listOf("a", "b", "-c", "+X", "d", "e"), lines.map { (if (it.kind == TextDiff.Kind.ADDED) "+" else if (it.kind == TextDiff.Kind.REMOVED) "-" else "") + it.text })
        val hunks = TextDiff.hunks(lines)
        assertEquals(null, hunks.first())
        assertEquals(listOf(null, "b", "c", "X", "d"), hunks.map { it?.text })
    }
}
