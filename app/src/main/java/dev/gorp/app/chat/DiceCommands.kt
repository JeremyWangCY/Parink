package dev.gorp.app.chat

/**
 * 检定建议表的一行：面板上按 [display] 列成一个按钮，点了按 [command] 执行。
 *
 * [display] 为空时用命令原文当按钮文字。
 */
data class CheckSuggestion(val display: String, val command: String) {
    /** 按钮上的字。 */
    val label: String get() = display.trim().ifEmpty { command.trim() }

    /** 「无」「必成」「必败」这类不掷骰、直接给结果的命令。 */
    val fixed: String? get() = DiceCommand.fixed(command)

    /** 按钮下面那行小字（命令原文）。 */
    val caption: String get() = command.trim()
}

/** 一条解析好的骰子命令。 */
sealed interface DiceCommand {
    /** 检定 [角色] <属性> [难度=<难度>]；[name] 为空表示主角。 */
    data class Check(val name: String, val attribute: String, val difficulty: String? = null) : DiceCommand

    /** 对抗 <角色A> <属性A> vs <角色B> <属性B>。 */
    data class Contest(val leftName: String, val leftAttribute: String, val rightName: String, val rightAttribute: String) : DiceCommand

    /** 无 / 必成 / 必败：不掷骰，直接给结果。[outcome] 是 success / failure / none。 */
    data class Fixed(val outcome: String, val text: String) : DiceCommand

    companion object {
        const val SUCCESS = "success"
        const val FAILURE = "failure"
        const val NONE = "none"

        /** 无 / 必成 / 必败 的判定；不是这些就给 null。 */
        fun fixed(raw: String): String? = when (raw.trim()) {
            "必成", "必定成功", "成功" -> SUCCESS
            "必败", "必定失败", "失败" -> FAILURE
            "无", "不需要", "跳过" -> NONE
            else -> null
        }
    }
}

/**
 * 解析 骰子命令 列。语法照上游「表格模板兼容说明」：
 *
 * - 检定 <属性> [难度=<难度>]（角色名可省，省了就是主角；RP 里绝大多数只判主角）
 * - 检定 <角色> <属性> [难度=<难度>]（判文中出现的人时带上记录表那一行的姓名）
 * - 对抗 <角色A> <属性A> vs <角色B> <属性B>
 * - 无 / 必成 / 必败（不掷骰，直接给结果）
 *
 * 只给一段时那一段就是属性名，不再要求先写角色；难度词单独占一段（「检定 力量 困难」）也认。
 * 老卡建议表里写过的「奖惩=奖励1」这类尾巴会被剥掉（当前规则只有三档门槛、没有奖惩骰），
 * 免得它被当成属性名、整条命令点了不掷骰；「对抗」保留给骰子面板，不进候选行动的建议表格式。
 *
 * 认不出来的命令抛 [DiceException]，消息直接给玩家看——面板上把这一行显示成错误，
 * 不让整张面板打不开（[dev.gorp.app.plugin.DicePlugin] 逐行兜住）。
 */
object DiceCommands {
    /** 命令字和后面的部分之间的分隔：空格、冒号、制表符。 */
    private val SPLIT = Regex("""[\s:：]+""")

    /** 对抗里的 vs 写法。 */
    private val VERSUS = Regex("""\s*(?:vs\.?|VS|Vs|对|对抗)\s*""")

    /** 难度：难度=困难 / 难度:困难；词尾的中英文标点不算进难度名。 */
    private val DIFFICULTY = Regex("""(?:难度|dc)\s*[=＝:：]\s*([^\s,，;；、]+)""", RegexOption.IGNORE_CASE)

    /**
     * 老卡表里写过的「奖惩=奖励1/惩罚1」。当前规则只有三档门槛、没有奖惩骰，
     * 所以解析时剥掉、按门槛判定；不剥的话它会被当成属性名，按钮点了不掷骰还报「属性表里没有这项」。
     */
    private val LEGACY_BONUS = Regex("""(?:奖惩|修正|bonus|modifier)\s*[=＝:：]\s*\S+""", RegexOption.IGNORE_CASE)

    /** 「检定 力量 困难」：难度词没写「难度=」，单独占一段时从尾巴上摘下来。 */
    private val BARE_DIFFICULTY = Regex("""^(?:普通|常规|困难|极难|极限|简单|容易|normal|hard|extreme|easy)$""", RegexOption.IGNORE_CASE)

    fun parse(raw: String): DiceCommand {
        val text = raw.trim()
        if (text.isEmpty()) throw DiceException("骰子命令是空的")
        DiceCommand.fixed(text)?.let { return DiceCommand.Fixed(it, text) }
        val head = SPLIT.split(text, 2)
        val verb = head.getOrNull(0).orEmpty()
        val rest = head.getOrNull(1).orEmpty().trim()
        return when (verb) {
            "检定", "check", "检查" -> check(rest)
            "对抗", "contest" -> contest(rest)
            else -> throw DiceException("看不懂的骰子命令「" + text.take(30) + "」：只认 检定 / 对抗 / 无 / 必成 / 必败")
        }
    }

    private fun check(rest: String): DiceCommand.Check {
        if (rest.isEmpty()) throw DiceException("检定命令少了属性：写成 检定 <属性> [难度=难度]，判别人时写 检定 <角色> <属性>")
        var body = LEGACY_BONUS.replace(rest, " ").trim()
        var difficulty: String? = null
        // 难度写了两遍（模型顺手补一个、老卡残留）时全部剥掉，第一个算数；
        // 只删第一处的话，剩下那截「难度=极难」会被当成属性名，点了就查不到属性。
        val marks = DIFFICULTY.findAll(body).toList()
        if (marks.isNotEmpty()) {
            difficulty = marks.first().groupValues[1].trim().ifEmpty { null }
            body = marks.foldRight(body) { match, acc -> acc.removeRange(match.range) }.trim()
        }
        var parts = body.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (difficulty == null && parts.size >= 2 && BARE_DIFFICULTY.matches(parts.last())) {
            difficulty = parts.last()
            parts = parts.dropLast(1)
        }
        if (parts.isEmpty()) throw DiceException("检定命令少了属性：写成 检定 <属性> [难度=难度]，现在是「" + rest + "」")
        // 角色名可选：只给一段就是主角 + 属性；两段以上，最后一段是属性，前面是角色名（可以有空格）。
        val attribute = parts.last()
        val name = parts.dropLast(1).joinToString(" ")
        return DiceCommand.Check(name, attribute, difficulty)
    }

    private fun contest(rest: String): DiceCommand.Contest {
        if (rest.isEmpty()) throw DiceException("对抗命令少了双方：写成 对抗 角色A 属性A vs 角色B 属性B")
        val sides = VERSUS.split(rest).filter { it.isNotBlank() }
        if (sides.size != 2) {
            throw DiceException("对抗命令要有 vs 两边：写成 对抗 角色A 属性A vs 角色B 属性B，现在是「" + rest + "」")
        }
        val left = side(sides[0], "左边")
        val right = side(sides[1], "右边")
        return DiceCommand.Contest(left.first, left.second, right.first, right.second)
    }

    /** 一方：角色 属性，从后往前切（角色名可以有空格）。 */
    private fun side(text: String, which: String): Pair<String, String> {
        val parts = text.trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (parts.size < 2) throw DiceException(which + "少了属性：写成 角色 属性，现在是「" + text.trim() + "」")
        return parts.dropLast(1).joinToString(" ") to parts.last()
    }

    /**
     * 难度等级（COC）：难度不改掷点，而是收紧「这件事要做到什么程度」的门槛。
     * 侦查 75：普通 ≤75、困难 ≤37（75/2）、极难 ≤15（75/5）。
     * 掷点落在哪一档另算成功等级 [gradingOf]，两条路径共用这张表，别再各写一套修正值。
     */
    enum class Difficulty(val label: String, val divisor: Int) {
        REGULAR("普通", 1), HARD("困难", 2), EXTREME("极难", 5);

        fun threshold(target: Int): Int = Math.floorDiv(target, divisor).coerceAtLeast(1)
    }

    /** 难度词认成等级；认不出的按普通算，不猜一个惩罚值。 */
    fun difficultyOf(raw: String?): Difficulty = when (raw?.trim()?.lowercase()) {
        null, "", "简单", "容易", "easy", "普通", "常规", "normal" -> Difficulty.REGULAR
        "困难", "hard" -> Difficulty.HARD
        "极难", "极限", "extreme", "very hard" -> Difficulty.EXTREME
        else -> Difficulty.REGULAR
    }

    /** 成功等级：按掷点落在目标值的哪一档算，与要求的难度无关。 */
    fun gradingOf(total: Int, target: Int): Difficulty? = when {
        total <= Math.floorDiv(target, 5) -> Difficulty.EXTREME
        total <= Math.floorDiv(target, 2) -> Difficulty.HARD
        total <= target -> Difficulty.REGULAR
        else -> null
    }

    /** 难度认不认得（面板要提示「这个难度看不懂，按普通算」）。 */
    fun knows(difficulty: String?): Boolean = when (difficulty?.trim()?.lowercase()) {
        null, "" -> true
        "简单", "容易", "easy", "普通", "常规", "normal", "困难", "hard", "极难", "极限", "extreme", "very hard" -> true
        else -> false
    }
}
