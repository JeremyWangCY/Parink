package dev.gorp.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlin.random.Random

/**
 * 掷骰的入口：解析面板 / 脚本层交来的参数，查属性，调 [Dice] 算结果，再把结果记进 [DiceLog]。
 * 插件（[dev.gorp.app.plugin.DicePlugin]）和卡片脚本的桥（AcuDice.*）都只走这里，规则只有一份。
 *
 * 属性查 [DiceBook]：**记录表优先，MVU 变量补充**。本类不碰 Android、不碰数据库，好测；
 * 只认 MVU 的老调用（[check] 直接收 stat）还在，内部包成只有 MVU 的属性书。
 * [random] 可注入：给定种子的 [Random] 时结果完全确定。
 */
class DiceService(private val log: DiceLog = DiceLog(), private val random: () -> Random = { Random.Default }) {
    /** 掷一次。表达式非法时抛 [DiceException]。 */
    fun roll(chatId: String, formula: String): Dice.Roll {
        val result = Dice.roll(formula, random())
        log.record(chatId, result)
        return result
    }

    /** 检定，属性从这一楼的 MVU 变量查（脚本层没有记录表时的老路子）。 */
    fun check(chatId: String, stat: JsonObject?, options: JsonObject): Dice.Check = check(chatId, DiceBook.of(stat), options)

    /**
     * 检定。参数照 AcuDice 的 check(options)：
     * attribute / skill（属性名，值从属性书查）、targetValue（直接给目标，不查表也能用）、name（角色名）、
     * diceType、successCriteria（lte / gte）、modifier、rule（coc / dnd）。
     */
    fun check(chatId: String, book: DiceBook, options: JsonObject): Dice.Check = resolve(book, options).also { log.record(chatId, it) }

    /** 算一次检定但不记流水（对抗检定里的两方走这里，只有最后的对抗结果进历史）。 */
    private fun resolve(book: DiceBook, options: JsonObject): Dice.Check {
        val wanted = options.text("attribute")?.ifBlank { null } ?: options.text("skill")?.ifBlank { null }
        val name = options.text("name")?.ifBlank { null } ?: options.text("character")?.ifBlank { null }
        val explicit = options.int("targetValue") ?: options.int("target") ?: options.int("dc")
        val target = explicit ?: wanted?.let { book.value(name.orEmpty(), it) }
            ?: throw DiceException(
                if (wanted == null) "检定要给 targetValue，或者给 attribute 让系统从记录表 / 变量里查"
                else book.missing(name.orEmpty(), wanted),
            )
        val rule = options.text("rule")
        val criteria = options.text("successCriteria")
        val diceType = options.text("diceType")?.ifBlank { null } ?: if (rule.normalized() == "dnd") "1d20" else "1d100"
        return Dice.check(
            diceType = diceType,
            target = target,
            modifier = options.int("modifier") ?: 0,
            criteria = criteria,
            rule = rule,
            attribute = wanted,
            random = random(),
        )
    }

    /** 对抗检定，属性从这一楼的 MVU 变量查。 */
    fun contest(chatId: String, stat: JsonObject?, options: JsonObject): Dice.Contest = contest(chatId, DiceBook.of(stat), options)

    /**
     * 对抗检定。left / right 各是一个带 name、attribute 或 targetValue 的对象，
     * rule 是平局规则（initiator_win / initiator_lose / tie）。
     */
    fun contest(chatId: String, book: DiceBook, options: JsonObject): Dice.Contest {
        val left = options["left"] as? JsonObject ?: options["attacker"] as? JsonObject ?: throw DiceException("对抗检定要有 left")
        val right = options["right"] as? JsonObject ?: options["defender"] as? JsonObject ?: throw DiceException("对抗检定要有 right")
        val tie = options.text("rule")?.ifBlank { null } ?: "initiator_win"
        val result = Dice.contest(
            left = resolve(book, left),
            right = resolve(book, right),
            leftName = left.text("name"),
            rightName = right.text("name"),
            tieRule = tie,
        )
        log.record(chatId, result)
        return result
    }

    /**
     * 按属性书跑一条检定建议表里的命令（检定 / 对抗 / 无 / 必成 / 必败）。
     * 解析失败、查不到属性都抛 [DiceException]，消息直接给玩家看。
     * 无 / 必成 / 必败 不掷骰：返回 null 和一句结论，不写进流水（它们不是掷骰结果）。
     */
    fun command(chatId: String, book: DiceBook, raw: String): CommandResult {
        val parsed = DiceCommands.parse(raw)
        return when (parsed) {
            is DiceCommand.Check -> {
                val target = book.value(parsed.name, parsed.attribute)
                    ?: throw DiceException(book.missing(parsed.name, parsed.attribute))
                val check = check(
                    chatId, book,
                    buildJsonObject {
                        put("attribute", parsed.attribute)
                        put("name", parsed.name)
                        put("targetValue", target)
                        put("modifier", DiceCommands.modifierOf(parsed.difficulty))
                    },
                )
                CommandResult(check.message + "\n目标值 " + target + "（" + book.source(parsed.name, parsed.attribute) + "）", check, null)
            }
            is DiceCommand.Contest -> {
                val leftTarget = book.value(parsed.leftName, parsed.leftAttribute)
                    ?: throw DiceException(book.missing(parsed.leftName, parsed.leftAttribute))
                val rightTarget = book.value(parsed.rightName, parsed.rightAttribute)
                    ?: throw DiceException(book.missing(parsed.rightName, parsed.rightAttribute))
                val contest = contest(
                    chatId, book,
                    buildJsonObject {
                        put("left", buildJsonObject { put("name", parsed.leftName); put("attribute", parsed.leftAttribute); put("targetValue", leftTarget) })
                        put("right", buildJsonObject { put("name", parsed.rightName); put("attribute", parsed.rightAttribute); put("targetValue", rightTarget) })
                        put("rule", "initiator_win")
                    },
                )
                CommandResult(contest.message, null, contest)
            }
            is DiceCommand.Fixed -> CommandResult(
                when (parsed.outcome) {
                    DiceCommand.SUCCESS -> "「" + parsed.text + "」：必定成功，不用掷骰。"
                    DiceCommand.FAILURE -> "「" + parsed.text + "」：必定失败，不用掷骰。"
                    else -> "「" + parsed.text + "」：这一条不掷骰。"
                },
                null, null,
            )
        }
    }

    /** 一次命令的结果：一句话，加一条检定或对抗（有的话）。 */
    data class CommandResult(val text: String, val check: Dice.Check? = null, val contest: Dice.Contest? = null)

    /** 任意角色的属性值（记录表优先，MVU 补充）；查不到返回 null（脚本层要 null，面板和提示词要报错，各自处理）。 */
    fun value(stat: JsonObject?, name: String?, attribute: String): Int? = value(DiceBook.of(stat), name, attribute)

    fun value(book: DiceBook, name: String?, attribute: String): Int? = book.value(name.orEmpty(), attribute)

    fun characters(stat: JsonObject?): List<String> = DiceBook.of(stat).roster()

    fun characters(book: DiceBook): List<String> = book.roster()

    fun attributes(stat: JsonObject?, name: String?): Map<String, Int> = DiceBook.of(stat).attributes(name.orEmpty())

    fun attributes(book: DiceBook, name: String?): Map<String, Int> = book.attributes(name.orEmpty())

    fun history(chatId: String, limit: Int = DiceLog.DEFAULT_LIMIT, type: String? = null): List<DiceLog.Entry> = log.recent(chatId, limit, type)

    fun latestCheck(chatId: String): Dice.Check? = log.latestCheck(chatId)

    fun latestContest(chatId: String): Dice.Contest? = log.latestContest(chatId)

    /** 这一局还没进过提示词的结果（[dev.gorp.app.plugin.DicePlugin.prompt] 用）。 */
    fun pending(chatId: String): List<DiceLog.Entry> = log.pending(chatId)

    /** 这批结果进过提示词了（落楼后调用，重试不会再注入一遍）。 */
    fun consume(chatId: String) = log.consume(chatId)

    /** 清空这一局的记录。 */
    fun clear(chatId: String) = log.clear(chatId)

    companion object {
        /** 只有 MVU 变量时属性名查不到的说法（脚本层和旧调用共用）。 */
        fun missing(name: String?, attribute: String) = "变量里没有「" + (name ?: DiceStats.GROUP) + "」的「" + attribute + "」"
    }
}

/** JSON 里取整数：数字、数字字符串、[值, "说明"] 都认。 */
internal fun JsonObject.int(key: String): Int? {
    val value = this[key] ?: return null
    if (value is JsonArray && value.size == 2) return DiceStats.number(value)
    val primitive = value as? JsonPrimitive ?: return null
    if (!primitive.isString) return primitive.intOrNull
    return primitive.contentOrNull?.trim()?.toIntOrNull()
}

/** 只认字符串字段，数字和布尔不算。 */
internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun String?.normalized(): String? = this?.trim()?.lowercase()?.ifBlank { null }
