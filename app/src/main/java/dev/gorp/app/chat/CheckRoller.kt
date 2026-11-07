package dev.gorp.app.chat

import kotlin.random.Random

/**
 * 本地检定：程序掷 1d100，不让 AI 掷。默认记录表的属性是 [5,95] / [0,100] 的成功概率，
 * 所以和脚本层 [Dice.check] 的 COC 规则同一套：掷点 + 难度修正 ≤ 属性目标值算成功，
 * 1-5 大成功、96-100 大失败。结果写成一小段「（检定：潜行 d100=43-20 / ≤55 → 成功）」填进输入框，
 * 发出去之后它就是这一轮的既定事实（正文按 [Checks.writeNote] 照着写）。
 *
 * 以前这里掷 d20、把百分制属性折成加值、难度当 DC，和记录表 / 骰子插件各说一套话；
 * 现在难度修正直接取 [DiceCommands.modifierOf]，两条路径不会再给出相反结论。
 *
 * 独立成一个小模块、随机源可注入，方便测试。
 */
object CheckRoller {
    /** 骰面：默认表格属性顶格 100，掷百分骰。 */
    const val SIDES = 100

    /** 查不到属性时的目标值：默认表标尺里 42-59 是平均，取中间。 */
    const val DEFAULT_TARGET = 50

    /** COC 口径，和 [Dice.check] 一致：小点大成功、大点大失败。 */
    const val CRITICAL_SUCCESS_MAX = 5
    const val CRITICAL_FAILURE_MIN = 96

    enum class Tier(val label: String) { CRITICAL_SUCCESS("大成功"), SUCCESS("成功"), FAILURE("失败"), CRITICAL_FAILURE("大失败") }

    /** [target] 是属性目标值，[modifier] 是加在掷点上的难度修正；[total] 才是拿来和 [target] 比的数。 */
    data class Result(val who: String?, val attribute: String, val roll: Int, val modifier: Int, val target: Int, val tier: Tier) {
        val total: Int get() = roll + modifier

        /** 填进输入框的那一段。[who] 为空（主角）时不写名字。 */
        val text: String get() {
            val name = who?.trim()?.takeIf(String::isNotEmpty)?.let { "$it·" }.orEmpty()
            val mod = when {
                modifier > 0 -> "+$modifier"
                modifier < 0 -> "$modifier"
                else -> ""
            }
            return "$OPEN$name$attribute d$SIDES=$roll$mod / ≤$target → ${tier.label}$CLOSE"
        }
    }

    private const val OPEN = "（检定："
    private const val CLOSE = "）"

    /** 输入框和消息里认检定结果用；只认「→ 档位」的结尾，旧 d20 格式的历史楼层也照样认。 */
    val PATTERN = Regex("""（检定：[^（）\n]*→\s*(?:大成功|成功|失败|大失败)）""")

    /** 属性值就是目标值，收敛到骰面范围；查不到用 [DEFAULT_TARGET]，不再折算成别的骰制加值。 */
    fun targetOf(value: Int?): Int = (value ?: DEFAULT_TARGET).coerceIn(1, SIDES)

    /** 难度修正：和脚本层共用的同一张表（普通 / 简单 0、困难 -20、极难 -40，认不出按 0）。 */
    fun difficultyModifier(raw: String?): Int = DiceCommands.modifierOf(raw)

    /** 档位判定：自然 1-5 / 96-100 优先，再看掷点加修正有没有落在目标值以内。 */
    fun tierOf(roll: Int, modifier: Int, target: Int): Tier {
        val total = roll + modifier
        return when {
            roll <= CRITICAL_SUCCESS_MAX -> Tier.CRITICAL_SUCCESS
            roll >= CRITICAL_FAILURE_MIN -> Tier.CRITICAL_FAILURE
            total <= target -> Tier.SUCCESS
            else -> Tier.FAILURE
        }
    }

    fun roll(who: String?, attribute: String, value: Int?, difficulty: String?, random: Random = Random.Default): Result {
        val die = random.nextInt(1, SIDES + 1)
        val modifier = difficultyModifier(difficulty)
        val target = targetOf(value)
        return Result(who, attribute.trim(), die, modifier, target, tierOf(die, modifier, target))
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
