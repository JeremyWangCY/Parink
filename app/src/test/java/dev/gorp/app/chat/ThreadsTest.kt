package dev.gorp.app.chat

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ThreadsTest {
    private fun file() = File.createTempFile("threads", ".json").also { it.delete(); it.deleteOnExit() }

    @Test fun opensClosesAndRewinds() = runBlocking {
        val file = file()
        val first = Threads(file, floor = 3)
        first.first { it.spec.name == "thread_open" }.run(buildJsonObject { put("text", JsonPrimitive("铜钥匙的来历")) })
        assertTrue(first.note()!!.contains("#1（第 3 楼）铜钥匙的来历"))

        val later = Threads(file, floor = 7)
        later.first { it.spec.name == "thread_close" }.run(buildJsonObject { put("id", JsonPrimitive(1)) })
        assertNull(later.note())

        Threads.rewind(file, 5)
        assertEquals(1, Threads(file, 5).open.size)
        Threads.rewind(file, 2)
        assertTrue(Threads.load(file).isEmpty())
    }

    @Test fun recallRanksFloorsByKeywordsAndSearchesSummaries() {
        val floors = listOf(
            StoryTools.Floor(1, "玩家", "我在码头遇见了老船长。"),
            StoryTools.Floor(2, "艾拉", "老船长给了你一把铜钥匙。"),
            StoryTools.Floor(3, "艾拉", "雨停了。"),
        )
        val tools = StoryTools(null, Macros("你", "艾拉"), floors, null, emptyList(), emptyMap(), null, listOf(StoryTools.Summary(1, 2, "码头与船长的约定")))
        val out = tools.recall("老船长 铜钥匙", null, 0)
        assertTrue(out.indexOf("第 2 楼") < out.indexOf("第 1 楼"))
        assertTrue(!out.contains("第 3 楼"))
        assertTrue(tools.recall("船长", null, 0).startsWith("纪要（第 1-2 楼）"))
        assertEquals(listOf("a", "b"), tools.keywords("a，b  a"))
    }
}
