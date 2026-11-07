package dev.gorp.app.chat

import kotlin.random.Random

/** 骰子表达式或检定参数有问题；消息直接给玩家看。 */
class DiceException(message: String) : IllegalArgumentException(message)

/**
 * 掷骰与检定：纯 Kotlin，不碰 Android、不联网。随机源可注入（[Random]），同一个种子结果完全一样，测试靠这个。
 *
 * 表达式：`2d6+1d4+3`、`3d6*5`、`d%`（d100）、`dF`（命运骰 -1/0/+1）、`4d6kh3`、`4d6kl3`、`4d6dh1`、`4d6dl1`、`(1d4+1)*2`。
 * 检定：COC（1d100 ≤ 目标）与 DND（1d20 ≥ DC），另有对抗检定（比成功等级，再比余量，平局按规则判）。
 *
 * 从上游 AcuDice 的**行为**（文档与类型）重写，没有搬它的代码：AFPL 的产物不能进这个仓库。
 */
object Dice {
    /**
     * 一次掷骰。[dice] 是掷出的所有骰面（按掷的顺序），[kept] 是保留的部分，
     * [sides] 与 [dice] 一一对应（命运骰记 -1），判断天然 20 / 天然 1 要用。
     */
    data class Roll(
        val total: Int,
        val formula: String,
        val breakdown: String,
        val dice: List<Int>,
        val kept: List<Int>,
        val sides: List<Int> = emptyList(),
        val tags: List<String> = emptyList(),
    ) {
        /** 只掷了一个 d20 时是它的点数，否则 null。 */
        val natural: Int? get() = dice.singleOrNull()?.takeIf { sides.singleOrNull() == 20 }

        /** 只掷了一个 d100 时是它的点数；COC 的大成功 / 大失败看这个。 */
        val natural100: Int? get() = dice.singleOrNull()?.takeIf { sides.singleOrNull() == 100 }
    }

    /**
     * 一次检定。[die] 是骰面（多骰是它们的和，不含修正），[total] 是骰面加修正。
     * [margin] 按判定方向给符号：成功为正。COC 的大成功 / 大失败看骰面（见 [check] 的说明）。
     */
    data class Check(
        val success: Boolean,
        val die: Int,
        val total: Int,
        val target: Int,
        val margin: Int,
        val criticalSuccess: Boolean,
        val criticalFailure: Boolean,
        val rating: String,
        val outcomeId: String,
        val rule: String,
        val diceType: String,
        val attribute: String?,
        val message: String,
        val roll: Roll,
        /** 这次动作要求的门槛：难度收紧后的目标值；没给难度时等于 [target]。 */
        val required: Int = target,
    )

    /** 对抗检定的一方。 */
    data class Side(val name: String?, val attribute: String?, val target: Int, val check: Check)

    /** 对抗检定。[winner] 平局时为 null，[winnerSide] 取 left / right / tie。 */
    data class Contest(
        val left: Side,
        val right: Side,
        val winner: String?,
        val winnerSide: String,
        val tieRule: String,
        val message: String,
    )

    /** 一次最多掷几个骰子、几面，防止 `999999d1000` 把内存吃光。 */
    const val MAX_DICE = 200
    const val MAX_SIDES = 1000

    private const val MAX_TEXT = 120
    private const val LIMIT = 1_000_000_000L

    /** 命运骰的记号；[Roll.sides] 里记 -1。 */
    private const val FUDGE = -1

    /**
     * 掷一次。
     * @throws DiceException 表达式看不懂、骰子太多、结果太大。
     */
    fun roll(formula: String, random: Random = Random.Default): Roll {
        val text = formula.trim()
        if (text.isEmpty()) throw DiceException("骰子表达式是空的")
        if (text.length > MAX_TEXT) throw DiceException("表达式太长（最多 $MAX_TEXT 个字符）")
        val parser = Parser(text, random)
        val result = parser.parse()
        return Roll(
            total = result.value.toInt(),
            formula = text,
            // 和上游文档一样是 `2d6+3 = 8` 这种写法；每个骰子的点数在 [Roll.dice] / [Roll.kept] 里，要细看由面板展开。
            breakdown = "$text = ${result.value}",
            dice = parser.dice.toList(),
            kept = parser.kept.toList(),
            sides = parser.sides.toList(),
        )
    }

    /**
     * 一次检定。
     *
     * [criteria] 是 lte（掷出 ≤ 目标算成功，COC）或 gte（掷出 ≥ 目标算成功，DND）；不给就按 [rule] 或骰型推。
     * [rule] 不给时：1d20 或 gte 按 dnd，其余按 coc。COC 的大成功 1-5、大失败 96-100 恒成立（上游与验收的口径，
     * 比 COC 7e 按技能值分档的细则简单）；DND 的天然 20 / 天然 1 只看那一颗 d20。
     * 修正加在掷骰结果上（[Check.total]），不是改目标值。
     */
    fun check(
        diceType: String = "1d100",
        target: Int,
        modifier: Int = 0,
        criteria: String? = null,
        rule: String? = null,
        attribute: String? = null,
        /** 难度收紧后的门槛；成功等级仍按原始 [target] 算（≤ target/5、≤ target/2、≤ target）。 */
        requiredTarget: Int? = null,
        random: Random = Random.Default,
    ): Check {
        val type = diceType.trim().ifEmpty { "1d100" }
        val needed = requiredTarget ?: target
        if (target < -100_000 || target > 100_000) throw DiceException("目标值不合理：$target")
        if (needed < -100_000 || needed > 100_000) throw DiceException("难度门槛不合理：$needed")
        if (modifier < -10_000 || modifier > 10_000) throw DiceException("修正值不合理：$modifier")
        val compare = criteria?.trim()?.let(::criteriaOf) ?: run {
            val kind = rule?.trim()?.let(::ruleOf)
            when {
                kind == "dnd" -> "gte"
                kind == "coc" -> "lte"
                type.equals("1d20", ignoreCase = true) -> "gte"
                else -> "lte"
            }
        }
        val kind = rule?.trim()?.let(::ruleOf) ?: if (compare == "gte") "dnd" else "coc"
        val result = roll(type, random)
        val die = result.total
        val total = die + modifier
        val criticalSuccess = if (kind == "dnd") result.natural == 20 else result.natural100?.let { it in 1..5 } == true
        val criticalFailure = if (kind == "dnd") result.natural == 1 else result.natural100?.let { it >= 96 } == true
        val success = when {
            criticalSuccess -> true
            criticalFailure -> false
            compare == "gte" -> total >= needed
            else -> total <= needed
        }
        val (outcomeId, rating) = when (kind) {
            "dnd" -> when {
                criticalSuccess -> "critical" to "大成功"
                criticalFailure -> "fumble" to "大失败"
                success -> "success" to "成功"
                else -> "failure" to "失败"
            }
            else -> when {
                criticalSuccess -> "critical" to "大成功"
                criticalFailure -> "fumble" to "大失败"
                !success -> "failure" to "失败"
                total <= target / 5 -> "extreme" to "极难成功"
                total <= target / 2 -> "hard" to "困难成功"
                else -> "regular" to "成功"
            }
        }
        val margin = if (compare == "gte") total - needed else needed - total
        val label = attribute?.trim()?.takeIf(String::isNotEmpty)?.let { "$it：" }.orEmpty()
        val mod = if (modifier == 0) "" else if (modifier > 0) "+$modifier" else "$modifier"
        val sign = if (compare == "gte") "≥" else "≤"
        val targetText = if (kind == "dnd" && compare == "gte") "DC $needed" else "$needed"
        return Check(
            success = success, die = die, total = total, target = target, margin = margin,
            criticalSuccess = criticalSuccess, criticalFailure = criticalFailure, rating = rating, outcomeId = outcomeId,
            rule = kind, diceType = type, attribute = attribute?.trim()?.ifEmpty { null }, message = "$label$type=$die$mod $sign $targetText，$rating",
            roll = result, required = needed,
        )
    }

    /**
     * 对抗检定：先比成功失败，再比成功等级（大成功 > 极难 > 困难 > 成功 > 失败 > 大失败），最后比余量。
     * 完全打平时按 [tieRule]：initiator_win（发起方胜）、initiator_lose（发起方负）、tie（平局）。
     */
    fun contest(left: Check, right: Check, leftName: String? = null, rightName: String? = null, tieRule: String = "initiator_win"): Contest {
        val rule = tieOf(tieRule)
        val leftNameClean = leftName?.trim()?.ifEmpty { null }
        val rightNameClean = rightName?.trim()?.ifEmpty { null }
        val leftLabel = leftNameClean ?: "左方"
        val rightLabel = rightNameClean ?: "右方"
        val better = better(left, right)
        val winnerSide = when {
            better > 0 -> "left"
            better < 0 -> "right"
            rule == "initiator_lose" -> "right"
            rule == "tie" -> "tie"
            else -> "left"
        }
        val winner = when (winnerSide) {
            "left" -> leftLabel
            "right" -> rightLabel
            else -> null
        }
        val outcome = when (winnerSide) {
            "tie" -> "平局"
            else -> "$winner 胜出"
        }
        return Contest(
            left = Side(leftNameClean, left.attribute, left.target, left),
            right = Side(rightNameClean, right.attribute, right.target, right),
            winner = winner,
            winnerSide = winnerSide,
            tieRule = rule,
            message = "对抗检定：$leftLabel ${left.diceType}=${left.die}（${left.rating}） vs $rightLabel ${right.diceType}=${right.die}（${right.rating}）→ $outcome",
        )
    }

    /** 成功等级的高低，数字大的好。 */
    fun rank(check: Check): Int = when (check.outcomeId) {
        "critical" -> 4
        "extreme" -> 3
        "hard" -> 2
        "regular", "success" -> 1
        "failure" -> 0
        "fumble" -> -1
        else -> 0
    }

    private fun better(a: Check, b: Check): Int {
        if (a.success != b.success) return if (a.success) 1 else -1
        val rank = rank(a).compareTo(rank(b))
        return if (rank != 0) rank else a.margin.compareTo(b.margin)
    }

    private fun tieOf(rule: String): String = when (rule.trim().lowercase()) {
        "initiator_win", "win", "发起方胜" -> "initiator_win"
        "initiator_lose", "lose", "发起方负" -> "initiator_lose"
        "tie", "draw", "平局" -> "tie"
        else -> throw DiceException("平局规则只能是 initiator_win、initiator_lose 或 tie")
    }

    private fun criteriaOf(text: String): String = when (text.trim().lowercase()) {
        "lte", "<=", "≤", "小于等于" -> "lte"
        "gte", ">=", "≥", "大于等于" -> "gte"
        else -> throw DiceException("successCriteria 只能是 lte 或 gte")
    }

    private fun ruleOf(text: String): String = when (text.trim().lowercase()) {
        "coc" -> "coc"
        "dnd" -> "dnd"
        else -> throw DiceException("rule 只能是 coc 或 dnd")
    }

    // ---- 表达式 ----

    private data class Eval(val value: Long, val text: String)

    /** 递归下降：expr = term {(+|-) term}，term = factor {* factor}，factor = (expr) | NdM[kh/kl/dh/dl N] | 数字。 */
    private class Parser(private val src: String, private val random: Random) {
        private var at = 0
        val dice = mutableListOf<Int>()
        val kept = mutableListOf<Int>()
        val sides = mutableListOf<Int>()

        fun parse(): Eval {
            val result = expr()
            skip()
            if (at < src.length) throw DiceException("「${src.substring(at).take(8)}」看不懂：表达式只能有数字、d、+ - * ( ) 和 kh/kl/dh/dl")
            return result
        }

        private fun expr(): Eval {
            skip()
            var sign = 1
            val lead = peek()
            if (lead == '-' || lead == '+') {
                at++
                if (lead == '-') sign = -1
            }
            val items = mutableListOf<Pair<Int, Eval>>()
            items += sign to term()
            while (true) {
                skip()
                val c = peek() ?: break
                if (c != '+' && c != '-') break
                at++
                items += (if (c == '-') -1 else 1) to term()
            }
            var total = 0L
            items.forEach { (itemSign, item) -> total += itemSign * item.value }
            guard(total)
            val text = items.mapIndexed { index, (itemSign, item) ->
                when {
                    index == 0 && itemSign < 0 -> "-${item.text}"
                    index == 0 -> item.text
                    itemSign < 0 -> "- ${item.text}"
                    else -> "+ ${item.text}"
                }
            }.joinToString(" ")
            return Eval(total, text)
        }

        private fun term(): Eval {
            val items = mutableListOf<Eval>()
            items += factor()
            while (true) {
                skip()
                if (peek() != '*') break
                at++
                items += factor()
            }
            if (items.size == 1) return items[0]
            var total = 1L
            items.forEach { total *= it.value }
            guard(total)
            return Eval(total, items.joinToString(" × ") { if (it.value < 0) "(${it.text})" else it.text })
        }

        private fun factor(): Eval {
            skip()
            val c = peek() ?: throw DiceException("表达式没写完")
            if (c == '(') {
                at++
                val inner = expr()
                skip()
                if (peek() != ')') throw DiceException("括号没关上")
                at++
                return Eval(inner.value, "(${inner.text})")
            }
            if (c.isDigit() || c == 'd' || c == 'D') return diceOrNumber()
            throw DiceException("「$c」不能出现在这里")
        }

        private fun diceOrNumber(): Eval {
            val start = at
            val countText = digits()
            val mark = peek() ?: run {
                if (countText == null) throw DiceException("表达式没写完")
                val value = countText.toLongOrNull() ?: throw DiceException("数字太大")
                guard(value)
                return Eval(value, countText)
            }
            if (mark != 'd' && mark != 'D') {
                if (countText == null) throw DiceException("「$mark」不能出现在这里")
                val value = countText.toLongOrNull() ?: throw DiceException("数字太大")
                guard(value)
                return Eval(value, countText)
            }
            at++ // d
            val face = when (val next = peek()) {
                '%' -> { at++; 100 }
                'F', 'f' -> { at++; FUDGE }
                null -> throw DiceException("「d」后面要写骰子面数，例如 d6、d%")
                else -> {
                    val text = digits() ?: throw DiceException("「d」后面要写骰子面数，例如 d6、d%")
                    text.toIntOrNull() ?: throw DiceException("骰子面数太大")
                }
            }
            val token = src.substring(start, at)
            // 省掉个数的 d6 是 1 个；写了数字却装不进 Int（比如 3000000000d6）是"太大了"，不能当成 1 个骰子静默降级。
            val count = countText?.let { it.toIntOrNull() ?: throw DiceException("骰子个数太大") } ?: 1
            if (count < 1) throw DiceException("骰子个数至少 1 个")
            if (count > MAX_DICE) throw DiceException("一次最多掷 $MAX_DICE 个骰子")
            if (face != FUDGE && (face < 1 || face > MAX_SIDES)) throw DiceException("骰子面数要在 1 到 $MAX_SIDES 之间")
            val keep = keepMode()
            if (keep != null && (keep.second < 1 || keep.second > count)) throw DiceException("$token 只有 $count 个骰子，不能保留或丢弃 ${keep.second} 个")
            val faces = List(count) { if (face == FUDGE) random.nextInt(-1, 2) else random.nextInt(1, face + 1) }
            dice += faces
            sides += List(count) { if (face == FUDGE) FUDGE else face }
            val used = when (keep?.first) {
                null -> faces
                "kh" -> faces.sortedDescending().take(keep.second)
                "kl" -> faces.sorted().take(keep.second)
                "dh" -> faces.sorted().take(count - keep.second)
                "dl" -> faces.sortedDescending().take(count - keep.second)
                else -> faces
            }
            kept += used
            val sum = used.sumOf { it.toLong() }
            guard(sum)
            val text = if (used.size == faces.size) "$token[${faces.joinToString(", ")}]"
            else "$token[${faces.joinToString(", ")}] 留[${used.joinToString(", ")}]"
            return Eval(sum, text)
        }

        /** kh / kl / dh / dl，后面可以不写数字（默认 1）。 */
        private fun keepMode(): Pair<String, Int>? {
            if (at + 1 >= src.length) return null
            val pair = src.substring(at, at + 2).lowercase()
            if (pair != "kh" && pair != "kl" && pair != "dh" && pair != "dl") return null
            at += 2
            val text = digits() ?: return pair to 1
            return pair to (text.toIntOrNull() ?: throw DiceException("保留/丢弃个数太大"))
        }

        private fun digits(): String? {
            skip()
            val start = at
            while (at < src.length && src[at].isDigit()) at++
            return if (at == start) null else src.substring(start, at)
        }

        private fun skip() {
            while (at < src.length && src[at].isWhitespace()) at++
        }

        private fun peek(): Char? = if (at < src.length) src[at] else null

        private fun guard(value: Long) {
            if (value > LIMIT || value < -LIMIT) throw DiceException("结果太大，掷不出来")
        }
    }
}
