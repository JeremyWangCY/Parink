package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 掷骰引擎：表达式、保留丢弃、非法输入、种子确定性、COC 五档、DND 天然 20 / 1、对抗平局。
 * 随机源一律给定种子（或固定骰面），结果可复现；只用合成数据。
 */
class DiceTest {
    // ---- 表达式 ----

    @Test fun rollsSingleDie() {
        repeat(50) { seed ->
            val result = Dice.roll("1d6", Random(seed))
            assertTrue("1d6 掷出了 ${result.total}", result.total in 1..6)
            assertEquals(listOf(result.total), result.dice)
            assertEquals(listOf(result.total), result.kept)
            assertEquals("1d6", result.formula)
            assertTrue(result.breakdown, result.breakdown.endsWith("= ${result.total}"))
        }
    }

    @Test fun countsDiceAndAddsModifier() {
        repeat(30) { seed ->
            val result = Dice.roll("2d6+3", Random(seed))
            assertEquals(result.dice.sum() + 3, result.total)
            assertTrue(result.total in 5..15)
            assertEquals(2, result.dice.size)
        }
        val minus = Dice.roll("1d20-2", Random(7))
        assertEquals(minus.dice.sum() - 2, minus.total)
    }

    @Test fun supportsShortPercentAndFudge() {
        assertTrue(Dice.roll("d6", Random(3)).total in 1..6)
        repeat(20) { seed ->
            val percent = Dice.roll("d%", Random(seed))
            assertTrue("d% 掷出了 ${percent.total}", percent.total in 1..100)
        }
        repeat(30) { seed ->
            val fate = Dice.roll("4dF", Random(seed))
            assertTrue("4dF 掷出了 ${fate.total}", fate.total in -4..4)
            assertTrue(fate.dice.all { it in -1..1 })
        }
    }

    @Test fun combinesSeveralDiceAndMultiplication() {
        val result = Dice.roll("2d6+1d4+3", Random(11))
        assertEquals(3, result.dice.size)
        assertEquals(result.dice.sum() + 3, result.total)
        assertTrue(result.total in 6..19)

        val multiplied = Dice.roll("3d6*5", Random(5))
        assertEquals(multiplied.dice.sum() * 5, multiplied.total)
        assertTrue(multiplied.total in 15..90)
    }

    @Test fun respectsParenthesesAndPrecedence() {
        val plain = Dice.roll("1d4+2*3", Random(2))
        assertEquals(plain.dice.sum() + 6, plain.total)
        val grouped = Dice.roll("(1d4+2)*3", Random(2))
        assertEquals((grouped.dice.sum() + 2) * 3, grouped.total)
    }

    // ---- 保留 / 丢弃 ----

    @Test fun keepsHighestAndLowest() {
        repeat(40) { seed ->
            val high = Dice.roll("4d6kh3", Random(seed))
            assertEquals(4, high.dice.size)
            assertEquals(3, high.kept.size)
            assertEquals(high.dice.sortedDescending().take(3), high.kept)
            assertEquals(high.kept.sum(), high.total)
            assertTrue(high.total in 3..18)

            val low = Dice.roll("4d6kl3", Random(seed))
            assertEquals(4, low.dice.size)
            assertEquals(low.dice.sorted().take(3), low.kept)
            assertEquals(low.kept.sum(), low.total)
        }
    }

    @Test fun dropsHighestAndLowest() {
        repeat(40) { seed ->
            val dropHigh = Dice.roll("4d6dh1", Random(seed))
            assertEquals(3, dropHigh.kept.size)
            assertEquals(dropHigh.dice.sorted().take(3), dropHigh.kept)
            assertEquals(dropHigh.kept.sum(), dropHigh.total)

            val dropLow = Dice.roll("4d6dl1", Random(seed))
            assertEquals(dropLow.dice.sortedDescending().take(3), dropLow.kept)
            assertEquals(dropLow.kept.sum(), dropLow.total)
        }
    }

    @Test fun keepDefaultsToOneAndCanBeCombined() {
        val single = Dice.roll("2d20kh", Random(9))
        assertEquals(1, single.kept.size)
        assertEquals(single.dice.max(), single.kept.single())

        // `kept` 是整个表达式保留的骰面：第一组留 1 个，d4 全留，所以是 2 个。
        val combined = Dice.roll("2d6kh1+1d4", Random(9))
        assertEquals(3, combined.dice.size)
        assertEquals(2, combined.kept.size)
        assertEquals(combined.kept.sum(), combined.total)
    }

    // ---- 非法输入 ----

    @Test fun rejectsBadExpressions() {
        listOf(
            "", "   ", "abc", "2d", "d", "1d0", "1d-3", "2x6", "1d6+", "+", "((1d6)", "1d6)", "1d6**2",
            "0d6", "1d6kh9", "1d6kl0", "1d2000", "999d6", "4d6kk3", "1d6 2",
        ).forEach { formula ->
            val error = runCatching { Dice.roll(formula, Random(1)) }.exceptionOrNull()
            assertNotNull("「$formula」应该报错", error)
            assertTrue("「$formula」要报人话：${error?.message}", error is DiceException && !error.message.isNullOrBlank())
        }
    }

    @Test fun errorsAreReadable() {
        val faces = runCatching { Dice.roll("2d", Random(1)) }.exceptionOrNull()?.message.orEmpty()
        assertTrue(faces, faces.contains("面数"))
        val keep = runCatching { Dice.roll("2d6kh5", Random(1)) }.exceptionOrNull()?.message.orEmpty()
        assertTrue(keep, keep.contains("保留或丢弃"))
    }

    @Test fun hugeExpressionsAreRefusedInsteadOfHanging() {
        assertTrue(runCatching { Dice.roll("200d1000", Random(1)) }.isSuccess)
        assertTrue(runCatching { Dice.roll("201d6", Random(1)) }.isFailure)
        assertTrue(runCatching { Dice.roll("1d6".repeat(60), Random(1)) }.isFailure)
    }

    /** 骰子个数装不进 Int（3000000000d6）不能静默降级成 1 个骰子，要像 201d6 一样报"太多"。 */
    @Test fun overflowingDiceCountIsRefusedNotSilentlyDowngraded() {
        listOf("3000000000d6", "2000000001d6", "99999999999d6").forEach { formula ->
            val error = runCatching { Dice.roll(formula, Random(1)) }.exceptionOrNull()
            assertNotNull("「$formula」应该报错", error)
            assertTrue("「$formula」要报人话：${error?.message}", error is DiceException)
            val text = error?.message.orEmpty()
            assertTrue("「$formula」不能退回 1 个骰子：$text", text.contains("太多") || text.contains("个数") || text.contains("个骰子"))
            assertFalse("「$formula」不该掷出结果", error == null)
        }
    }

    // ---- 种子确定性 ----

    @Test fun sameSeedSameResult() {
        listOf("1d20", "2d6+1d4+3", "4d6kh3", "3d6*5", "d%", "4dF").forEach { formula ->
            assertEquals(formula, Dice.roll(formula, Random(2024)), Dice.roll(formula, Random(2024)))
        }
    }

    @Test fun differentSeedsDiffer() {
        val results = (1..25).map { Dice.roll("3d6", Random(it)).total }.toSet()
        assertTrue("25 个种子只掷出 ${results.size} 种结果：$results", results.size > 3)
    }

    // ---- COC ----

    /** 目标 60：大成功 1-5、极难 ≤ 12、困难 ≤ 30、普通 ≤ 60、失败 61-95、大失败 96-100。 */
    private fun coc(die: Int) = Dice.check(target = 60, random = Fixed(die))

    @Test fun cocGradesFiveOutcomes() {
        coc(3).let { assertEquals("大成功", it.rating); assertTrue(it.success); assertTrue(it.criticalSuccess); assertEquals("critical", it.outcomeId) }
        coc(5).let { assertEquals("大成功", it.rating); assertTrue(it.success) }
        coc(6).let { assertEquals("极难成功", it.rating); assertTrue(it.success); assertFalse(it.criticalSuccess); assertEquals("extreme", it.outcomeId) }
        coc(12).let { assertEquals("极难成功", it.rating); assertTrue(it.success) }
        coc(13).let { assertEquals("困难成功", it.rating); assertTrue(it.success); assertEquals("hard", it.outcomeId) }
        coc(30).let { assertEquals("困难成功", it.rating); assertTrue(it.success) }
        coc(31).let { assertEquals("成功", it.rating); assertTrue(it.success); assertEquals("regular", it.outcomeId) }
        coc(60).let { assertEquals("成功", it.rating); assertTrue(it.success) }
        coc(61).let { assertEquals("失败", it.rating); assertFalse(it.success); assertEquals("failure", it.outcomeId) }
        coc(95).let { assertEquals("失败", it.rating); assertFalse(it.success); assertFalse(it.criticalFailure) }
        coc(96).let { assertEquals("大失败", it.rating); assertFalse(it.success); assertTrue(it.criticalFailure); assertEquals("fumble", it.outcomeId) }
        coc(100).let { assertEquals("大失败", it.rating); assertFalse(it.success) }
    }

    @Test fun cocUsesD100AndPutsModifierOnTheRoll() {
        val result = Dice.check(target = 50, modifier = 10, random = Fixed(45))
        assertEquals(45, result.die)
        assertEquals(55, result.total)
        assertFalse("45+10=55 > 50，应该失败", result.success)
        assertEquals(-5, result.margin)
        assertEquals("coc", result.rule)
        assertEquals("1d100", result.diceType)
        assertTrue(result.message, result.message.contains("≤ 50"))
        assertEquals(15, Dice.check(target = 50, random = Fixed(35)).margin)
    }

    // ---- DND ----

    @Test fun dndNaturalTwentyAndOne() {
        val nat20 = Dice.check(diceType = "1d20", target = 25, random = Fixed(20))
        assertTrue(nat20.success)
        assertTrue(nat20.criticalSuccess)
        assertEquals("大成功", nat20.rating)
        assertEquals("dnd", nat20.rule)
        assertEquals(20, nat20.roll.natural)

        val nat1 = Dice.check(diceType = "1d20", target = 1, random = Fixed(1))
        assertFalse("天然 1 即使够 DC 也算失败", nat1.success)
        assertTrue(nat1.criticalFailure)
        assertEquals("大失败", nat1.rating)

        val normal = Dice.check(diceType = "1d20", target = 15, modifier = 3, random = Fixed(12))
        assertTrue(normal.success)
        assertEquals(15, normal.total)
        assertEquals(0, normal.margin)
        assertFalse(normal.criticalSuccess)
    }

    @Test fun dndInferredFromD20OrCriteria() {
        assertEquals("dnd", Dice.check(diceType = "1d20", target = 10, random = Fixed(11)).rule)
        assertEquals("dnd", Dice.check(target = 40, criteria = "gte", random = Fixed(60)).rule)
        val coc = Dice.check(target = 40, criteria = "lte", random = Fixed(60))
        assertEquals("coc", coc.rule)
        assertFalse(coc.success)
    }

    // ---- 对抗 ----

    private fun at(die: Int, target: Int) = Dice.check(target = target, random = Fixed(die))

    @Test fun contestComparesOutcomeRank() {
        // 左边困难成功（20 / 60），右边普通成功（45 / 60）：等级高的赢。
        val result = Dice.contest(at(20, 60), at(45, 60), "艾拉", "警卫")
        assertEquals("left", result.winnerSide)
        assertEquals("艾拉", result.winner)
        assertTrue(result.message, result.message.contains("艾拉"))
    }

    @Test fun contestBreaksTiesByRule() {
        // 两边都掷 40 / 100：同为普通成功、余量相同，完全打平。
        val left = at(40, 100)
        val right = at(40, 100)
        assertEquals("left", Dice.contest(left, right, "甲", "乙", "initiator_win").winnerSide)
        assertEquals("right", Dice.contest(left, right, "甲", "乙", "initiator_lose").winnerSide)
        val tie = Dice.contest(left, right, "甲", "乙", "tie")
        assertEquals("tie", tie.winnerSide)
        assertNull(tie.winner)
        assertTrue(tie.message, tie.message.contains("平局"))
    }

    @Test fun contestComparesMarginWhenRankIsEqual() {
        assertEquals("left", Dice.contest(at(10, 100), at(40, 100), "甲", "乙").winnerSide)
        assertEquals("right", Dice.contest(at(40, 100), at(10, 100), "甲", "乙").winnerSide)
    }

    @Test fun contestSuccessBeatsHigherRoll() {
        // 两边都失败（90 和 95 都 > 50）：按余量比，左边好，不能因为点数大就赢。
        assertEquals("left", Dice.contest(at(90, 50), at(95, 50), "甲", "乙").winnerSide)
    }

    @Test fun contestRejectsUnknownTieRule() {
        assertTrue(runCatching { Dice.contest(at(40, 100), at(40, 100), tieRule = "coin") }.exceptionOrNull() is DiceException)
    }

    @Test fun checkRejectsBadCriteriaAndRule() {
        assertTrue(runCatching { Dice.check(target = 50, criteria = "lt", random = Fixed(1)) }.exceptionOrNull() is DiceException)
        assertTrue(runCatching { Dice.check(target = 50, rule = "gurps", random = Fixed(1)) }.exceptionOrNull() is DiceException)
        assertTrue(runCatching { Dice.check(target = 1_000_000, random = Fixed(1)) }.exceptionOrNull() is DiceException)
    }

    /** 固定骰面的随机源：每次 nextInt 都在合法区间里给 [value]。 */
    private class Fixed(private val value: Int) : Random() {
        override fun nextBits(bitCount: Int): Int = 0
        override fun nextInt(from: Int, until: Int): Int = value.coerceIn(from, until - 1)
    }
}
