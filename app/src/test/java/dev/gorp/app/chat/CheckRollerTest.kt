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

/** 本地检定：档位、填进输入框的格式、发出去之后结果留在上下文里。合成数据。 */
class CheckRollerTest {
    @Test
    fun tiers() {
        assertEquals(Tier.CRITICAL_SUCCESS, CheckRoller.tierOf(20, -5, 30))
        assertEquals(Tier.CRITICAL_FAILURE, CheckRoller.tierOf(1, 10, 5))
        assertEquals(Tier.SUCCESS, CheckRoller.tierOf(13, 2, 15))
        assertEquals(Tier.FAILURE, CheckRoller.tierOf(12, 2, 15))
        assertEquals(Tier.CRITICAL_SUCCESS, CheckRoller.tierOf(17, 8, 15))
        assertEquals(Tier.CRITICAL_FAILURE, CheckRoller.tierOf(3, 2, 15))
    }

    @Test
    fun bonusAndDifficulty() {
        assertEquals(2, CheckRoller.bonusOf(14))
        assertEquals(-1, CheckRoller.bonusOf(9))
        assertEquals(2, CheckRoller.bonusOf(70))
        assertEquals(0, CheckRoller.bonusOf(null))
        assertEquals(15, CheckRoller.difficultyOf("15"))
        assertEquals(16, CheckRoller.difficultyOf("困难"))
        assertEquals(CheckRoller.DEFAULT_DIFFICULTY, CheckRoller.difficultyOf(null))
    }

    @Test
    fun textFormat() {
        val result = CheckRoller.Result(null, "潜行", 14, 2, 15, Tier.SUCCESS)
        assertEquals("（检定：潜行 d20=14+2 / 难度 15 → 成功）", result.text)
        assertEquals("（检定：林雪·力量 d20=5-1 / 难度 12 → 失败）", CheckRoller.Result("林雪", "力量", 5, -1, 12, Tier.FAILURE).text)
        assertEquals("翻过围墙 （检定：潜行 d20=14+2 / 难度 15 → 成功）", CheckRoller.withResult("翻过围墙", result))
        assertTrue(CheckRoller.PATTERN.matches(result.text))
    }

    @Test
    fun insertAtCursor() {
        val result = CheckRoller.Result(null, "潜行", 14, 2, 15, Tier.SUCCESS)
        val (text, cursor) = CheckRoller.insert("我屏住呼吸贴着墙走", 5, result)
        assertEquals("我屏住呼吸 ${result.text} 贴着墙走", text)
        assertEquals(5 + 1 + result.text.length + 1, cursor)
        assertEquals(result.text to result.text.length, CheckRoller.insert("", 0, result))
    }

    @Test
    fun seededRollIsRepeatable() {
        val a = CheckRoller.roll(null, "潜行", 14, "15", Random(42))
        val b = CheckRoller.roll(null, "潜行", 14, "15", Random(42))
        assertEquals(a, b)
        assertTrue(a.roll in 1..20)
        assertEquals(CheckRoller.tierOf(a.roll, 2, 15), a.tier)
    }

    @Test
    fun suggestionCommandRolls() {
        val hero = CheckRoller.rollCommand("检定 主角 敏捷 难度=困难", null, "小明", Random(1))!!
        assertNull(hero.who)
        assertEquals("敏捷", hero.attribute)
        assertEquals(16, hero.difficulty)
        assertEquals("林雪", CheckRoller.rollCommand("检定 林雪 力量", null, "小明", Random(1))!!.who)
        assertNull(CheckRoller.rollCommand("无", null, "小明"))
    }

    @Test
    fun inputShowsResultSmaller() {
        val text = "翻过围墙 （检定：潜行 d20=14+2 / 难度 15 → 成功）"
        val style = SpanStyle(fontSize = 0.85.em)
        val styled = CheckMarks.styled(AnnotatedString(text), style)
        assertEquals(text, styled.text)
        val span = styled.spanStyles.single()
        assertEquals(text.indexOf("（"), span.start)
        assertEquals(text.length, span.end)
    }

    @Test
    fun resultStaysInTheContextAndTheWriterIsTold() {
        val input = "翻过围墙 （检定：潜行 d20=14+2 / 难度 15 → 成功）"
        val card = CharacterCard.from(
            Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"合成卡","first_mes":"开场"}}""").jsonObject,
        )
        val prompt = PromptBuilder.build(card, "小明", listOf(Turn("user", input)))
        assertTrue(prompt.messages.any { "（检定：潜行 d20=14+2 / 难度 15 → 成功）" in it.text })
        // 检定关着也照样告诉正文按结果写（主动检定不受开关影响）；没有结果又关着就不带。
        assertNotNull(Checks.writeNote(input, false))
        assertNull(Checks.writeNote("翻过围墙", false))
        assertTrue("既定事实" in Checks.writeNote("翻过围墙", true)!!)
    }
}
