package dev.gorp.app.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 掷骰的流水：按局分开、最近结果、注记只在没落楼之前算数、超出上限丢最旧的。 */
class DiceLogTest {
    private fun service(seed: Int = 3) = DiceService(DiceLog(), { Random(seed) })

    @Test fun keepsChatsApart() {
        val log = DiceLog()
        val dice = DiceService(log, { Random(1) })
        dice.roll("a", "1d6")
        dice.roll("b", "1d8")
        assertEquals(1, log.recent("a").size)
        assertEquals(1, log.recent("b").size)
        assertEquals(0, log.recent("c").size)
        log.clear("a")
        assertEquals(0, log.recent("a").size)
        assertEquals(1, log.recent("b").size)
    }

    @Test fun recentIsNewestFirstAndFiltersByType() {
        val dice = service()
        dice.roll("c", "1d6")
        dice.check("c", null, Json.parseToJsonElement("""{"targetValue":50}""").jsonObject)
        dice.roll("c", "2d6")
        val all = dice.history("c", 10)
        assertEquals(listOf("roll", "check", "roll"), all.map { it.kind() })
        assertEquals("2d6", (all.first() as DiceLog.Rolled).roll.formula)
        assertEquals(1, dice.history("c", 10, "check").size)
        assertEquals(2, dice.history("c", 10, "roll").size)
        assertEquals(0, dice.history("c", 10, "contest").size)
    }

    @Test fun latestLookupsSurviveOtherEntries() {
        val dice = service()
        dice.check("c", null, Json.parseToJsonElement("""{"targetValue":50}""").jsonObject)
        dice.roll("c", "1d6")
        assertNotNull(dice.latestCheck("c"))
        assertNull(dice.latestContest("c"))
        dice.contest("c", null, Json.parseToJsonElement("""{"left":{"targetValue":50},"right":{"targetValue":50}}""").jsonObject)
        assertNotNull(dice.latestContest("c"))
        assertNotNull("后来的掷骰不会盖掉最近一次检定", dice.latestCheck("c"))
    }

    /** 在 A 局点「清空记录」不能把 B 局里还没进提示词的结果顺手标成已注入。 */
    @Test fun clearingOneChatKeepsOtherChatsPending() {
        val log = DiceLog()
        val dice = DiceService(log, { Random(1) })
        dice.roll("a", "1d6")
        dice.roll("b", "1d8")
        assertEquals(1, dice.pending("a").size)
        assertEquals(1, dice.pending("b").size)
        log.clear("a")
        assertEquals(0, log.recent("a").size)
        assertEquals("B 局没被清", 1, log.recent("b").size)
        assertEquals("B 局的结果还没进过提示词", 1, dice.pending("b").size)
        dice.consume("b")
        assertEquals(0, dice.pending("b").size)
    }

    @Test fun pendingBecomesConsumedOnlyAfterReply() {
        val dice = service()
        dice.roll("c", "1d6")
        assertEquals(1, dice.pending("c").size)
        assertEquals("重试前还是同一批", 1, dice.pending("c").size)
        dice.consume("c")
        assertEquals(0, dice.pending("c").size)
        dice.roll("c", "1d6")
        assertEquals(1, dice.pending("c").size)
    }

    @Test fun oldEntriesAreDroppedSoTheLogStaysBounded() {
        val log = DiceLog(limit = 5)
        val dice = DiceService(log, { Random(1) })
        repeat(8) { dice.roll("c", "1d6") }
        assertEquals(5, log.recent("c", 100).size)
        assertEquals(1, dice.history("c", 1).size)
    }

    @Test fun emptyLogGivesNothing() {
        val dice = service()
        assertTrue(dice.history("c").isEmpty())
        assertNull(dice.latestCheck("c"))
        assertNull(dice.latestContest("c"))
        assertTrue(dice.pending("c").isEmpty())
        dice.consume("c")
        dice.clear("c")
    }

    @Test fun seededServiceIsDeterministic() {
        val first = service(42)
        val second = service(42)
        assertEquals(first.roll("c", "4d6kh3"), second.roll("c", "4d6kh3"))
        assertNotEquals(service(1).roll("c", "4d6kh3").total, 9999)
    }

    @Test fun concurrentRecordsDoNotLoseEntries() {
        val dice = DiceService(DiceLog(), { Random(1) })
        val threads = (1..8).map { index -> Thread { repeat(20) { dice.roll("c$index", "1d6") } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(8 * 20, (1..8).sumOf { dice.history("c$it", 100).size })
    }

    private fun DiceLog.Entry.kind(): String = when (this) {
        is DiceLog.Rolled -> "roll"
        is DiceLog.Checked -> "check"
        is DiceLog.Contested -> "contest"
        is DiceLog.Fixed -> "fixed"
    }
}
