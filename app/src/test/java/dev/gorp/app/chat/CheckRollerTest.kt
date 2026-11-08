package dev.gorp.app.chat

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.em
import dev.gorp.app.chat.CheckRoller.Tier
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import dev.gorp.app.ui.chat.CheckMarks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 本地检定（1d100 + 难度门槛）：档位、成功等级、填进输入框的格式、发出去之后结果留在上下文里。合成数据。 */
class CheckRollerTest {
    private val hard = DiceCommands.Difficulty.HARD
    private val regular = DiceCommands.Difficulty.REGULAR
    private val extreme = DiceCommands.Difficulty.EXTREME
    private val result = CheckRoller.Result(null, "侦查", 28, 0, 75, hard, Tier.SUCCESS)
    private val resultText = "（检定：侦查 d100=28 / 困难 ≤37 → 困难成功）"

    private fun sheet(table: String, label: String) = Sheet(
        label,
        "CREATE TABLE $table ( -- $label\n  row_id TEXT -- 行号,\n  name TEXT -- 姓名,\n  base TEXT -- 基础属性\n);",
    )

    /** 主角那一行叫「主角」，主角本名是「小明」：别名解析要能查到。 */
    private val book: DiceBook = DiceBook.of(
        listOf(sheet("pc", "主角信息"), sheet("npc", "重要角色表")),
        mapOf<String, List<Map<String, String>>>(
            "pc" to listOf(mapOf("row_id" to "1", "name" to "主角", "base" to "侦查:75; 力量:55")),
            "npc" to listOf(mapOf("row_id" to "1", "name" to "林雪", "base" to "力量:52")),
        ) as TableData,
        null,
    )

    @Test
    fun tiers() {
        assertEquals(Tier.CRITICAL_SUCCESS, CheckRoller.tierOf(3, 0, 75, hard))
        assertEquals(Tier.CRITICAL_FAILURE, CheckRoller.tierOf(96, -40, 75, hard))
        // 28 ≤ 37：达到困难门槛；50 ≤ 75 但 > 37：普通门槛够、困难不够。
        assertEquals(Tier.SUCCESS, CheckRoller.tierOf(28, 0, 75, hard))
        assertEquals(Tier.FAILURE, CheckRoller.tierOf(50, 0, 75, hard))
        assertEquals(Tier.SUCCESS, CheckRoller.tierOf(50, 0, 75, regular))
        assertEquals(Tier.FAILURE, CheckRoller.tierOf(20, 0, 75, extreme))
        // 自然极值优先于门槛。
        assertEquals(Tier.CRITICAL_SUCCESS, CheckRoller.tierOf(5, 60, 75, extreme))
        assertEquals(Tier.CRITICAL_FAILURE, CheckRoller.tierOf(100, -60, 75, regular))
    }

    /** 用户给的例子：侦查 75 → 普通 ≤75、困难 ≤37、极难 ≤15。 */
    @Test
    fun difficultyThresholdsMatchTheCocTable() {
        assertEquals(75, regular.threshold(75))
        assertEquals(37, hard.threshold(75))
        assertEquals(15, extreme.threshold(75))
        assertEquals(DiceCommands.Difficulty.EXTREME, DiceCommands.difficultyOf("极难"))
        assertEquals(DiceCommands.Difficulty.HARD, DiceCommands.difficultyOf("hard"))
        assertEquals(DiceCommands.Difficulty.REGULAR, DiceCommands.difficultyOf("玄学"))
        assertEquals(DiceCommands.Difficulty.REGULAR, DiceCommands.difficultyOf(null))
        // 掷点落在哪一档另算成功等级，和脚本层 Dice.check 同一张表。
        assertEquals(DiceCommands.Difficulty.EXTREME, DiceCommands.gradingOf(15, 75))
        assertEquals(DiceCommands.Difficulty.HARD, DiceCommands.gradingOf(28, 75))
        assertEquals(DiceCommands.Difficulty.REGULAR, DiceCommands.gradingOf(60, 75))
        assertNull(DiceCommands.gradingOf(90, 75))
    }

    @Test
    fun targetUsesThePercentScale() {
        assertEquals(75, CheckRoller.targetOf(75))
        assertEquals(CheckRoller.DEFAULT_TARGET, CheckRoller.targetOf(null))
        assertEquals(100, CheckRoller.targetOf(200))
        assertEquals(1, CheckRoller.targetOf(0))
    }

    @Test
    fun textFormat() {
        assertEquals(resultText, result.text)
        assertEquals(DiceCommands.Difficulty.HARD, result.grading)
        assertEquals("（检定：林雪·力量 d100=80 / 普通 ≤52 → 失败）", CheckRoller.Result("林雪", "力量", 80, 0, 52, regular, Tier.FAILURE).text)
        assertEquals("（检定：侦查 d100=10 / 极难 ≤15 → 极难成功）", CheckRoller.Result(null, "侦查", 10, 0, 75, extreme, Tier.SUCCESS).text)
        // 普通成功也写明等级：以前写成「→ 成功」，和「困难成功」并排看不出差别。
        assertEquals("（检定：侦查 d100=60 / 普通 ≤75 → 普通成功）", CheckRoller.Result(null, "侦查", 60, 0, 75, regular, Tier.SUCCESS).text)
        assertEquals("翻过围墙 $resultText", CheckRoller.withResult("翻过围墙", result))
        assertTrue(CheckRoller.PATTERN.matches(result.text))
        // 角色名 / 属性名里的全角括号会顶掉 PATTERN 的边界；写出来必须仍是「既定事实」。
        val bracketed = CheckRoller.Result("林雪（玩家）", "侦查\n（暗处）", 28, 0, 75, hard, Tier.SUCCESS)
        assertTrue(CheckRoller.PATTERN.matches(bracketed.text))
        assertNotNull(Checks.writeNote("行动 " + bracketed.text, false))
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
        val a = CheckRoller.roll(null, "侦查", 75, "困难", random = Random(42))
        val b = CheckRoller.roll(null, "侦查", 75, "困难", random = Random(42))
        assertEquals(a, b)
        assertTrue(a.roll in 1..100)
        assertEquals(75, a.target)
        assertEquals(37, a.threshold)
        assertEquals(0, a.modifier)
        assertEquals(CheckRoller.tierOf(a.roll, a.modifier, a.target, a.difficulty), a.tier)
    }

    /** 建议表里的难度是填表模型按动作选的，掷点要按那一档的门槛判。 */
    @Test
    fun suggestionCommandRollsWithItsOwnDifficulty() {
        val hero = CheckRoller.rollCommand("检定 主角 侦查 难度=困难", book, "小明", Random(1))!!
        assertNull(hero.who)
        assertEquals("侦查", hero.attribute)
        assertEquals(75, hero.target)
        assertEquals(37, hero.threshold)
        assertEquals(hard, hero.difficulty)
        val easy = CheckRoller.rollCommand("检定 主角 侦查", book, "小明", Random(1))!!
        assertEquals(75, easy.threshold)
        // 主角本名和表里的「主角」是同一行，别退化成默认目标值。
        assertEquals(75, CheckRoller.rollCommand("检定 小明 侦查", book, "小明", Random(1))!!.target)
        assertEquals("林雪", CheckRoller.rollCommand("检定 林雪 力量", book, "小明", Random(1))!!.who)
        assertNull(CheckRoller.rollCommand("无", book, "小明"))
        // 表里没有这项属性：不拿默认 50 假掷一次。
        assertNull(CheckRoller.rollCommand("检定 主角 游泳", book, "小明", Random(1)))
    }

    /** RP 里绝大多数只判主角：命令不写角色名，直接取常驻主角表那一行的数值算门槛。 */
    @Test
    fun commandWithoutRoleUsesTheAlwaysOnHeroRow() {
        assertEquals("主角", book.resolve(""))
        val rolled = CheckRoller.rollCommand("检定 力量 难度=困难", book, "小明", Random(1))!!
        assertNull(rolled.who)
        assertEquals("力量", rolled.attribute)
        assertEquals(55, rolled.target)
        assertEquals(27, rolled.threshold)
        assertEquals(hard, rolled.difficulty)
        assertEquals(55, CheckRoller.rollCommand("检定 力量 困难", book, "小明", Random(1))!!.target)
        assertEquals(75, CheckRoller.rollCommand("检定 侦查", book, "小明", Random(1))!!.target)
        // 判文中出现的人时照旧带姓名，别把主角数值顶上去。
        val npc = CheckRoller.rollCommand("检定 林雪 力量", book, "小明", Random(1))!!
        assertEquals("林雪", npc.who)
        assertEquals(52, npc.target)
        // 没有记录表时，不写角色名仍按「不分角色」读 MVU 变量，不退化成默认 50。
        val statOnly = DiceBook.of(Json.parseToJsonElement("""{"体力":40}""").jsonObject)
        assertEquals(40, statOnly.value("", "体力"))
    }

    /**
     * 主角信息表整表蓝灯常驻、行名固定叫「主角」：本名和通用别名都认回那一行，
     * 面板和判定层不再各写一套别名，也不会拿 NPC 的属性顶上。
     */
    @Test
    fun alwaysOnHeroRowIsResolvedFromTheHeroName() {
        val rows: TableData = mapOf(
            "pc" to listOf(mapOf("row_id" to "1", "name" to "主角", "base" to "侦查:75")),
            "npc" to listOf(
                mapOf("row_id" to "1", "name" to "林雪", "base" to "力量:52"),
                mapOf("row_id" to "2", "name" to "我", "base" to "力量:99"),
            ),
        )
        val withHero = DiceBook.of(listOf(sheet("pc", "主角信息"), sheet("npc", "重要角色表")), rows, null, "小明")
        assertEquals("主角", withHero.resolve("小明"))
        assertEquals("主角", withHero.resolve("玩家"))
        assertEquals("主角", withHero.resolve("{{user}}"))
        assertEquals("我", withHero.resolve("我")) // 表里真有叫「我」的 NPC，不能被认成主角
        assertEquals("林雪", withHero.resolve("林雪"))
        assertEquals(75, withHero.value("小明", "侦查"))
        assertEquals(99, withHero.value("我", "力量"))
        assertNull(withHero.value("我", "侦查"))
        // 主动检定面板用主角本名也能列出常驻表里那几个属性，不再退化成手填 + 默认 50。
        assertEquals(setOf("侦查"), withHero.attributes("小明").keys)
        val byName = CheckRoller.rollCommand("检定 小明 侦查", withHero, "小明", Random(1))!!
        assertNull(byName.who)
        assertEquals(75, byName.target)
        assertNull(CheckRoller.rollCommand("检定 小明 游泳", withHero, "小明", Random(1)))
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
        assertTrue("困难成功" in Checks.writeNote("翻过围墙", true)!!)
    }
}
