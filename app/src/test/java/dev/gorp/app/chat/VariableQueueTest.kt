package dev.gorp.app.chat

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 生成中卡片写变量排队到落楼后再写：同一目标只留最后一次，按先后取走，各对话互不影响。合成数据。 */
class VariableQueueTest {
    private fun value(n: Int) = JsonObject(mapOf("体力" to JsonPrimitive(n)))

    @Test fun keepsLastWritePerTargetInOrder() {
        val queue = VariableQueue()
        assertTrue("第一次排队要起等落楼的协程", queue.put("c", VariableQueue.Write("message", 3, value(1))))
        assertFalse(queue.put("c", VariableQueue.Write("chat", null, value(2))))
        assertFalse(queue.put("c", VariableQueue.Write("message", 3, value(5))))
        val writes = queue.drain("c")
        assertEquals(listOf("chat", "message"), writes.map { it.type })
        assertEquals(value(5), writes.last().value)
        assertTrue("取走后清空", queue.drain("c").isEmpty())
        assertTrue("清空后再排又要起协程", queue.put("c", VariableQueue.Write("global", null, value(1))))
    }

    @Test fun chatsAreSeparate() {
        val queue = VariableQueue()
        queue.put("a", VariableQueue.Write("message", 1, value(1)))
        assertTrue(queue.put("b", VariableQueue.Write("message", 1, value(2))))
        assertEquals(value(1), queue.drain("a").single().value)
        assertEquals(value(2), queue.drain("b").single().value)
    }
}
