package dev.gorp.app.chat

import kotlin.random.Random

/**
 * 本地检定：程序掷 d20，不让 AI 掷。结果写成一小段「（检定：潜行 d20=14+2 / 难度 15 → 成功）」填进输入框，
 * 发出去之后它就是这一轮的既定事实（正文按 [Checks.writeNote] 照着写）。
 *
 * 独立成一个小模块、随机源可注入，方便测试；骰子插件以后要自定义骰式、加动画，从这里扩展。
 */
object CheckRoller {
    /** 骰面。 */
    const val SIDES = 20

    /** 没给难度时的目标值。 */
    const val DEFAULT_DIFFICULTY = 12

    /** 超过难度这么多算大成功，差这么多算大失败；掷出 20 / 1 也直接算大成功 / 大失败。 */
    const val CRITICAL_MARGIN = 10

    /** 属性值不超过这个按 d20 体系（10 为常人，每 2 点 +1），超过的按百分制（50 为常人，每 10 点 +1）。 */
    const val D20_SCALE_MAX = 30

    enum class Tier(val label: String) { CRITICAL_SUCCESS("大成功"), SUCCESS("成功"), FAILURE("失败"), CRITICAL_FAILURE("大失败") }

    data class Result(val who: String?, val attribute: String, val roll: Int, val bonus: Int, val difficulty: Int, val tier: Tier) {
        val total: Int get() = roll + bonus

        /** 填进输入框的那一段。[who] 为空（主角）时不写名字。 */
        val text: String get() {
            val name = who?.trim()?.takeIf(String::isNotEmpty)?.let { "$it·" }.orEmpty()
            val mod = when {
                bonus > 0 -> "+$bonus"
                bonus < 0 -> "$bonus"
                else -> ""
            }
            return "$OPEN$name$attribute d$SIDES=$roll$mod / 难度 $difficulty → ${tier.label}$CLOSE"
        }
    }

    private const val OPEN = "（检定："
    private const val CLOSE = "）"

    /** 输入框和消息里认检定结果用。 */
    val PATTERN = Regex("""（检定：[^（）\n]*→\s*(?:大成功|成功|失败|大失败)）""")

    /** 属性值换成加值。 */
    fun bonusOf(value: Int?): Int = when {
        value == null -> 0
        value <= D20_SCALE_MAX -> Math.floorDiv(value - 10, 2)
        else -> Math.floorDiv(value - 50, 10)
    }

    /** 难度：数字直接用，难度词按表换算，认不出或没给用 [DEFAULT_DIFFICULTY]。 */
    fun difficultyOf(raw: String?): Int {
        val text = raw?.trim().orEmpty()
        text.toIntOrNull()?.let { return it.coerceIn(1, 40) }
        return when (text.lowercase()) {
            "简单", "容易", "easy" -> 8
            "普通", "常规", "normal" -> DEFAULT_DIFFICULTY
            "困难", "hard" -> 16
            "极难", "极限", "extreme", "very hard" -> 20
            else -> DEFAULT_DIFFICULTY
        }
    }

    /** 档位判定：自然 20 / 1 优先，再看超出或差了多少。 */
    fun tierOf(roll: Int, bonus: Int, difficulty: Int): Tier {
        val total = roll + bonus
        return when {
            roll == SIDES || total >= difficulty + CRITICAL_MARGIN -> Tier.CRITICAL_SUCCESS
            roll == 1 || total <= difficulty - CRITICAL_MARGIN -> Tier.CRITICAL_FAILURE
            total >= difficulty -> Tier.SUCCESS
            else -> Tier.FAILURE
        }
    }

    fun roll(who: String?, attribute: String, value: Int?, difficulty: String?, random: Random = Random.Default): Result {
        val roll = random.nextInt(1, SIDES + 1)
        val bonus = bonusOf(value)
        val dc = difficultyOf(difficulty)
        return Result(who, attribute.trim(), roll, bonus, dc, tierOf(roll, bonus, dc))
    }

    /**
     * 建议表里一行的命令（「检定 <角色> <属性> 难度=<难度>」）直接掷；不是检定命令给 null。
     * [hero] 是主角名：对象是主角时结果里不写名字。
     */
    fun rollCommand(command: String, book: DiceBook?, hero: String?, random: Random = Random.Default): Result? {
        val check = runCatching { DiceCommands.parse(command) }.getOrNull() as? DiceCommand.Check ?: return null
        val who = check.name.trim()
        val isHero = isHero(who, hero)
        val lookup = if (isHero) hero?.takeIf(String::isNotBlank) ?: who else who
        val value = book?.value(lookup, check.attribute) ?: book?.value(who, check.attribute)
        return roll(who.takeUnless { isHero }, check.attribute, value, check.difficulty, random)
    }

    /** 「主角」「玩家」或主角本名都算主角。 */
    fun isHero(who: String?, hero: String?): Boolean = who.isNullOrBlank() || who.trim() in HERO_WORDS || who.trim() == hero?.trim()

    private val HERO_WORDS = setOf("主角", "玩家", "{{user}}", "<user>", "我")

    /** 候选行动和检定结果一起填进输入框：行动在前，结果小字跟在后面。 */
    fun withResult(option: String, result: Result): String = option.trim() + " " + result.text

    /** 在 [at] 处插入一段检定结果，前后补空格；返回新文本和插入后的光标位置。 */
    fun insert(text: String, at: Int, result: Result): Pair<String, Int> {
        val cut = at.coerceIn(0, text.length)
        val before = text.substring(0, cut)
        val after = text.substring(cut)
        val left = if (before.isEmpty() || before.last().isWhitespace()) "" else " "
        val right = if (after.isEmpty() || after.first().isWhitespace()) "" else " "
        val piece = left + result.text + right
        return before + piece + after to cut + piece.length
    }
}
