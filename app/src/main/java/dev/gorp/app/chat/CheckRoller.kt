package dev.gorp.app.chat

import kotlin.random.Random

/**
 * 本地检定：程序掷 1d100，不让 AI 掷。默认记录表的属性是 [5,95] / [0,100] 的成功概率，
 * 所以和脚本层 [Dice.check] 的 COC 规则同一套。
 *
 * 难度不是加在骰点上的修正，而是**这件事要做到什么程度**的门槛：
 * 普通 ≤ 目标值、困难 ≤ 目标值/2、极难 ≤ 目标值/5（侦查 75 → ≤75 / ≤37 / ≤15）。
 * 难度由候选行动的填表模型按动作本身选（见 [Checks.note]），主动检定面板由玩家选。
 * 掷点落在哪一档另算成功等级，写进结果里，正文照结果写剧情。
 *
 * 独立成一个小模块、随机源可注入，方便测试。
 */
object CheckRoller {
    /** 骰面：默认表格属性顶格 100，掷百分骰。 */
    const val SIDES = 100

    /** 查不到属性时的目标值：默认表标尺里 42-59 是平均，取中间。主动检定手填属性用它。 */
    const val DEFAULT_TARGET = 50

    /** COC 口径，和 [Dice.check] 一致：小点大成功、大点大失败。 */
    const val CRITICAL_SUCCESS_MAX = 5
    const val CRITICAL_FAILURE_MIN = 96

    enum class Tier(val label: String) { CRITICAL_SUCCESS("大成功"), SUCCESS("成功"), FAILURE("失败"), CRITICAL_FAILURE("大失败") }

    /**
     * [target] 是属性目标值，[difficulty] 决定这次动作的门槛，[modifier] 是掷点上的其它奖惩修正。
     * [total] 拿去和 [threshold] 比决定成败，拿去和 [target] 比决定成功等级。
     */
    data class Result(
        val who: String?,
        val attribute: String,
        val roll: Int,
        val modifier: Int,
        val target: Int,
        val difficulty: DiceCommands.Difficulty,
        val tier: Tier,
    ) {
        val total: Int get() = roll + modifier

        /** 这次动作要求掷到多少以内。 */
        val threshold: Int get() = difficulty.threshold(target)

        /** 成功等级：按掷点落在原始目标值的哪一档算；失败不写评级。 */
        val grading: DiceCommands.Difficulty? get() =
            if (tier == Tier.SUCCESS) DiceCommands.gradingOf(total, target) else null

        /** 填进输入框的那一段。[who] 为空（主角）时不写名字。 */
        val text: String get() {
            val name = who?.trim()?.takeIf(String::isNotEmpty)?.let { "${safe(it)}·" }.orEmpty()
            val mod = when {
                modifier > 0 -> "+$modifier"
                modifier < 0 -> "$modifier"
                else -> ""
            }
            val grade = grading?.let { " · " + when (it) {
                DiceCommands.Difficulty.REGULAR -> "普通成功"
                DiceCommands.Difficulty.HARD -> "困难成功"
                DiceCommands.Difficulty.EXTREME -> "极难成功"
            } }.orEmpty()
            // 角色名 / 属性名里的括号、换行会顶掉 PATTERN 的边界，写出来就不是「既定事实」了。
            return "$OPEN$name${safe(attribute)} d$SIDES=$roll$mod / ${difficulty.label} ≤$threshold$grade → ${tier.label}$CLOSE"
        }
    }

    private const val OPEN = "（检定："
    private const val CLOSE = "）"
    private val UNSAFE = Regex("[（）()\\r\\n]")

    /** 结果文本里只留一行、不带括号的名字，保证 [PATTERN] 一定认得出自己写出来的东西。 */
    fun safe(text: String): String = UNSAFE.replace(text, " ").trim()

    /** 输入框和消息里认检定结果用；只认「→ 档位」的结尾，旧 d20 格式的历史楼层也照样认。 */
    val PATTERN = Regex("""（检定：[^（）\n]*→\s*(?:大成功|成功|失败|大失败)）""")

    /** 属性值就是目标值，收敛到骰面范围；查不到用 [DEFAULT_TARGET]，不再折算成别的骰制加值。 */
    fun targetOf(value: Int?): Int = (value ?: DEFAULT_TARGET).coerceIn(1, SIDES)

    /** 档位判定：自然 1-5 / 96-100 优先，再看掷点加修正有没有达到这次动作要求的门槛。 */
    fun tierOf(roll: Int, modifier: Int, target: Int, difficulty: DiceCommands.Difficulty): Tier {
        val total = roll + modifier
        return when {
            roll <= CRITICAL_SUCCESS_MAX -> Tier.CRITICAL_SUCCESS
            roll >= CRITICAL_FAILURE_MIN -> Tier.CRITICAL_FAILURE
            total <= difficulty.threshold(target) -> Tier.SUCCESS
            else -> Tier.FAILURE
        }
    }

    fun roll(
        who: String?,
        attribute: String,
        value: Int?,
        difficulty: String?,
        modifier: Int = 0,
        random: Random = Random.Default,
    ): Result {
        val die = random.nextInt(1, SIDES + 1)
        val level = DiceCommands.difficultyOf(difficulty)
        val target = targetOf(value)
        return Result(who, attribute.trim(), die, modifier, target, level, tierOf(die, modifier, target, level))
    }

    /**
     * 建议表里一行的命令（「检定 <角色> <属性> 难度=<难度>」）直接掷；不是检定命令给 null。
     * [hero] 是主角名：对象是主角时结果里不写名字。查不到属性也返回 null——不拿默认目标值假掷一次，
     * 和脚本层 [DiceService.command] 一样明确失败。
     */
    fun rollCommand(command: String, book: DiceBook?, hero: String?, random: Random = Random.Default): Result? {
        val check = runCatching { DiceCommands.parse(command) }.getOrNull() as? DiceCommand.Check ?: return null
        val who = check.name.trim()
        val isHero = isHero(who, hero)
        val value = if (book == null) null else heroNames(book, hero, who)
            .firstNotNullOfOrNull { book.value(it, check.attribute) } ?: return null
        return roll(who.takeUnless { isHero }, check.attribute, value, check.difficulty, random = random)
    }

    /** 主角那一行在表里可能叫「主角」「玩家」「{{user}}」，也可能直接叫主角本名，逐个试。 */
    private fun heroNames(book: DiceBook, hero: String?, who: String): List<String> = buildList {
        add(who)
        hero?.takeIf(String::isNotBlank)?.let(::add)
        addAll(HERO_WORDS)
        addAll(book.roster().filter { name -> HERO_WORDS.any { it.equals(name, ignoreCase = true) } })
    }.distinct()

    private val HERO_WORDS = listOf("主角", "玩家", "{{user}}", "<user>", "我", "user")

    /** 「主角」「玩家」或主角本名都算主角。 */
    fun isHero(who: String?, hero: String?): Boolean = who.isNullOrBlank() || who.trim() in HERO_WORDS || who.trim() == hero?.trim()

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
