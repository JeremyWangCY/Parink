package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class BranchesTest {
    @Test fun buildsWholeTreeFromAnyNode() {
        val links = listOf(
            Branches.Link("b", "a", 3, 1),
            Branches.Link("c", "a", 5, 2),
            Branches.Link("d", "b", 7, 3),
        )
        val tree = Branches.tree(links, "d") { it.uppercase() }
        assertEquals(listOf("A" to 0, "B" to 1, "D" to 2, "C" to 1), tree.map { it.title to it.depth })
        assertEquals(listOf(false, false, true, false), tree.map { it.current })
        assertEquals(listOf("A", "C"), Branches.tree(links, "a") { if (it == "b") null else it.uppercase() }.map { it.title })
    }
}
