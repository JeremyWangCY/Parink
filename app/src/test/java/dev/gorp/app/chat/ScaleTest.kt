package dev.gorp.app.chat

import dev.gorp.app.data.db.MessageEntity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长对话（几千楼 / 几十上百万字）的规模测试。全部合成数据，不依赖真实卡和模型。
 *
 * 这里只测纯逻辑：缓存有没有重复转换、预算裁剪的边界、卡片页面数据有没有标出被截断的楼层。
 * 真正的帧率和内存要在真机上测，但这些规则一旦退化成平方级，真机就会几秒一卡。
 */
class ScaleTest {
    private fun floor(id: Long, role: String, text: String, vars: String? = null) = MessageEntity(
        id = id, chatId = "c", seq = id.toInt(), role = role, content = text, createdAt = 0, variables = vars,
    )

    /** 3000 楼、每楼约 2000 字，接近"几十万字"的量级。 */
    private fun longChat(floors: Int, chars: Int = 2000): List<MessageEntity> = (0 until floors).map { i ->
        floor(i + 1L, if (i % 2 == 0) "user" else "assistant", "第${i}楼".padEnd(chars, '剧'))
    }

    @Test fun turnCacheConvertsEachFloorExactlyOnce() {
        val history = longChat(3000)
        var calls = 0
        val cache = TurnCache(build = { message -> calls++; ChatEngine.turn(message) })
        val first = cache.of(history)
        assertEquals(3000, first.size)
        assertEquals("每楼只转一次", 3000, calls)
        val second = cache.of(history)
        assertEquals("第二次是纯查表，不该再跑正则", 3000, calls)
        assertSame("命中缓存要复用同一个对象", first[0], second[0])
    }

    @Test fun turnCacheRebuildsOnlyTheChangedFloor() {
        val history = longChat(50).toMutableList()
        var calls = 0
        val cache = TurnCache(build = { message -> calls++; ChatEngine.turn(message) })
        cache.of(history)
        assertEquals(50, calls)
        history[7] = history[7].copy(content = "改过的一楼")
        val again = cache.of(history)
        assertEquals("只有改过的那一楼重算", 51, calls)
        assertTrue(again[7].text.contains("改过的一楼"))
    }

    @Test fun turnCacheStaysBounded() {
        val cache = TurnCache(capacity = 64, build = { ChatEngine.turn(it) })
        cache.of(longChat(500))
        assertTrue("缓存不能跟着楼层数一直涨", cache.size <= 64)
    }

    @Test fun fitBudgetUnderBudgetKeepsEverything() {
        val turns = List(4) { Turn("user", "字".repeat(100)) }
        val (kept, dropped) = Stages.fitBudget(turns, budget = 1000)
        assertEquals(4, kept.size)
        assertEquals(0, dropped)
        assertSame("没超预算就不该复制", turns, kept)
    }

    @Test fun fitBudgetDropsOldestFirst() {
        val turns = List(10) { Turn("user", "字".repeat(100)) }
        val (kept, dropped) = Stages.fitBudget(turns, budget = 250)
        assertEquals(8, dropped)
        assertEquals(2, kept.size)
        assertSame(turns.last(), kept.last())
    }

    @Test fun fitBudgetNeverDropsTheLastTurn() {
        // 单轮就超预算：宁可变长一次，也不能把本轮指引裁掉（否则模型不知道该写什么）。
        val turns = listOf(Turn("assistant", "旧".repeat(100)), Turn("user", "本轮指引"))
        val (kept, dropped) = Stages.fitBudget(turns, budget = 10)
        assertEquals(1, kept.size)
        assertEquals(1, dropped)
        assertEquals("本轮指引", kept.single().text)
    }

    @Test fun frameDataMarksTruncatedFloors() {
        val cut = CardFrames.data(emptyList(), JsonObject(emptyMap()), JsonObject(emptyMap()), "我", "卡", "c", truncatedBefore = 2800)
        assertEquals(2800, cut["truncatedBefore"]!!.jsonPrimitive.int)
        val whole = CardFrames.data(emptyList(), JsonObject(emptyMap()), JsonObject(emptyMap()), "我", "卡", "c")
        assertTrue("没截断时不该多出字段", whole["truncatedBefore"] == null)
    }

    @Test fun longChatKeepsLinearCost() {
        val history = longChat(3000)
        val start = System.nanoTime()
        val turns = TurnCache(build = { ChatEngine.turn(it) }).of(history)
        val millis = (System.nanoTime() - start) / 1_000_000
        val chars = turns.sumOf { it.text.length }
        // 数字写进 test-results 的 system-out，供发布审计引用；断言只挡平方级退化，不卡机器快慢。
        println("SCALE 3000 floors: ${millis}ms, $chars chars")
        assertEquals(3000, turns.size)
        assertTrue("3000 楼转换退化成平方级了：${millis}ms", millis < 10_000)
    }
}
