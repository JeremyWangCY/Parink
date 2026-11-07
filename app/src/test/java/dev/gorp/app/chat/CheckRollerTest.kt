package dev.gorp.app.chat

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.em
import dev.gorp.app.chat.CheckRoller.Tier
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.ui.chat.CheckMarks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 本地检定（1d100 ≤ 目标值）：档位、填进输入框的格式、发出去之后结果留在上下文里。合成数据。 */
class CheckRollerTest {
    private val result = CheckRoller.Result(null, "潜行", 43, -20, 55, Tier.SUCCESS)
    private val resultText = "（检定：潜行 d100=43-20 / ≤55 → 成功）"

    @Test
    fun tiers() {
        assertEquals(Tier.CRITICAL_SUCCESS, CheckRoller.tierOf(3, 0, 55))
        assertEquals(Tier.CRITICAL_FAILURE, CheckRoller.tierOf(96, -20, 55))
        assertEquals(Tier.SUCCESS, CheckRoller.tierOf(43, -20, 55))
        assertEquals(Tier.FAILURE, CheckRoller.tierOf(80, 0, 55))
        // 自然极值优先于修正后的判定。
        assertEquals(Tier.CRITICAL_SUCCESS, CheckRoller.tierOf(5, 60, 55))
        assertEquals(Tier.CRITICAL_FAILURE, CheckRoller.tierOf(100, -60, 55))
    }

    @Test
    fun targetAndDifficultyUseTheScriptRule() {
        assertEquals(55, CheckRoller.targetOf(55))
        assertEquals(CheckRoller.DEFAULT_TARGET, CheckRoller.targetOf(null))
        assertEquals(100, CheckRoller.targetOf(200))
        assertEquals(1, CheckRoller.targetOf(0))
        // 内置检定和骰子插件必须用同一张难度修正表，别再各说一套。
        listOf(null, "普通", "简单", "困难", "极难", "玄学").forEach {
            assertEquals(DiceCommands.modifierOf(it), CheckRoller.difficultyModifier(it))
        }
        assertEquals(-20, CheckRoller.difficultyModifier("困难"))
        assertEquals(-40, CheckRoller.difficultyModifier("极难"))
    }

    @Test
    fun textFormat() {
        assertEquals(resultText, result.text)
        assertEquals("（检定：林雪·力量 d100=80 / ≤52 → 失败）", CheckRoller.Result("林雪", "力量", 80, 0, 52, Tier.FAILURE).text)
        assertEquals("翻过围墙 $resultText", CheckRoller.withResult("翻过围墙", result))
        assertTrue(CheckRoller.PATTERN.matches(result.text))
        // 历史楼层里的 d20 格式照样认得出，不能因为换了骰制就当成普通文本。
        val legacy = "（检定：潜行 d20=14+2 / 难度 15 → 成功）"
        assertTrue(CheckRoller.PATTERN.matches(legacy))
    }

    @Test
    fun insertAtCursor() {
        val (text, cursor) = CheckRoller.insert("我屏住呼吸贴着墙走", 5, result)
        assertEquals("我屏住呼吸 $resultText 贴着墙走", text)
        assertEquals(5 + 1 + resultText.length + 1, cursor)
        assertEquals(resultText to resultText.length, CheckRoller.insert("", 0, result))
    }

    @Test
    fun seededRollIsRepeatable() {
        val a = CheckRoller.roll(null, "潜行", 55, "困难", Random(42))
        val b = CheckRoller.roll(null, "潜行", 55, "困难", Random(42))
        assertEquals(a, b)
        assertTrue(a.roll in 1..100)
        assertEquals(55, a.target)
        assertEquals(-20, a.modifier)
        assertEquals(CheckRoller.tierOf(a.roll, a.modifier, a.target), a.tier)
    }

    @Test
    fun suggestionCommandRolls() {
        val hero = CheckRoller.rollCommand("检定 主角 敏捷 难度=困难", null, "小明", Random(1))!!
        assertNull(hero.who)
        assertEquals("敏捷", hero.attribute)
        assertEquals(CheckRoller.DEFAULT_TARGET, hero.target)
        assertEquals(-20, hero.modifier)
        assertEquals("林雪", CheckRoller.rollCommand("检定 林雪 力量", null, "小明", Random(1))!!.who)
        assertNull(CheckRoller.rollCommand("无", null, "小明"))
    }

    @Test
    fun inputShowsResultSmaller() {
        val text = "翻过围墙 $resultText"
        val style = SpanStyle(fontSize = 0.85.em)
        val styled = CheckMarks.styled(AnnotatedString(text), style)
        assertEquals(text, styled.text)
        val span = styled.spanStyles.single()
        assertEquals(text.indexOf("（"), span.start)
        assertEquals(text.length, span.end)
    }

    @Test
    fun resultStaysInTheContextAndTheWriterIsTold() {
        val input = "翻过围墙 $resultText"
        val card = CharacterCard.from(
            Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"合成卡","first_mes":"开场"}}""").jsonObject,
        )
        val prompt = PromptBuilder.build(card, "小明", listOf(Turn("user", input)))
        assertTrue(prompt.messages.any { resultText in it.text })
        // 检定关着也照样告诉正文按结果写（主动检定不受开关影响）；没有结果又关着就不带。
        assertNotNull(Checks.writeNote(input, false))
        assertNull(Checks.writeNote("翻过围墙", false))
        assertTrue("既定事实" in Checks.writeNote("翻过围墙", true)!!)
    }
}
