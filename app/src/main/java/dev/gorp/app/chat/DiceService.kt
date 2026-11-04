package dev.gorp.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.random.Random

/**
 * 掷骰的入口：解析面板 / 脚本层交来的参数，查属性，调 [Dice] 算结果，再把结果记进 [DiceLog]。
 * 插件（[dev.gorp.app.plugin.DicePlugin]）和卡片脚本的桥（`AcuDice.*`）都只走这里，规则只有一份。
 *
 * [stat] 由调用方给（当前楼的 MVU `stat_data`）——本类不碰 Android、不碰数据库，好测。
 * [random] 可注入：给定种子的 [Random] 时结果完全确定。
 */
class DiceService(private val log: DiceLog = DiceLog(), private val random: () -> Random = { Random.Default }) {
    /** 掷一次。表达式非法时抛 [DiceException]。 */
    fun roll(chatId: String, formula: String): Dice.Roll {
        val result = Dice.roll(formula, random())
        log.record(chatId, result)
        return result
    }

    /**
     * 检定。参数照 AcuDice 的 `check(options)`：
     * `attribute` / `skill`（属性名，值从变量查）、`targetValue`（直接给目标）、`name`（角色名）、
     * `diceType`、`successCriteria`（lte / gte）、`modifier`、`rule`（coc / dnd）。
     */
    fun check(chatId: String, stat: JsonObject?, options: JsonObject): Dice.Check = resolve(stat, options).also { log.record(chatId, it) }

    /** 算一次检定但不记流水（对抗检定里的两方走这里，只有最后的对抗结果进历史）。 */
    private fun resolve(stat: JsonObject?, options: JsonObject): Dice.Check {
        val wanted = options.text("attribute")?.ifBlank { null } ?: options.text("skill")?.ifBlank { null }
        val name = options.text("name")?.ifBlank { null } ?: options.text("character")?.ifBlank { null }
        val explicit = options.int("targetValue") ?: options.int("target") ?: options.int("dc")
        val target = explicit ?: wanted?.let { attributeValue(stat, name, it) }
            ?: throw DiceException(if (wanted == null) "检定要给 targetValue，或者给 attribute 让系统从变量里查" else "变量里没有「${name ?: DiceStats.GROUP}」的「$wanted」，先让这一楼结算出属性再检定")
        val rule = options.text("rule")
        val criteria = options.text("successCriteria")
        val diceType = options.text("diceType")?.ifBlank { null } ?: if (rule.normalized() == "dnd") "1d20" else "1d100"
        val result = Dice.check(
            diceType = diceType,
            target = target,
            modifier = options.int("modifier") ?: 0,
            criteria = criteria,
            rule = rule,
            attribute = wanted,
            random = random(),
        )
        return result
    }

    /**
     * 对抗检定。`left` / `right` 各是一个带 `name`、`attribute` 或 `targetValue` 的对象，
     * `rule` 是平局规则（initiator_win / initiator_lose / tie）。
     */
    fun contest(chatId: String, stat: JsonObject?, options: JsonObject): Dice.Contest {
        val left = options["left"] as? JsonObject ?: options["attacker"] as? JsonObject ?: throw DiceException("对抗检定要有 left")
        val right = options["right"] as? JsonObject ?: options["defender"] as? JsonObject ?: throw DiceException("对抗检定要有 right")
        val tie = options.text("rule")?.ifBlank { null } ?: "initiator_win"
        val result = Dice.contest(
            left = resolve(stat, left),
            right = resolve(stat, right),
            leftName = left.text("name"),
            rightName = right.text("name"),
            tieRule = tie,
        )
        log.record(chatId, result)
        return result
    }

    /** 任意角色的属性值；查不到返回 null（脚本层要 null，面板和提示词要报错，各自处理）。 */
    fun value(stat: JsonObject?, name: String?, attribute: String): Int? = DiceStats.book(stat).value(name ?: DiceStats.GROUP, attribute)

    fun characters(stat: JsonObject?): List<String> = DiceStats.book(stat).roster()

    fun attributes(stat: JsonObject?, name: String?): Map<String, Int> = DiceStats.book(stat).attributes(name ?: DiceStats.GROUP)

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
        /** 属性名查不到时的说法，面板和脚本层共用一句。 */
        fun missing(name: String?, attribute: String) = "变量里没有「${name ?: DiceStats.GROUP}」的「$attribute」"

        private fun attributeValue(stat: JsonObject?, name: String?, attribute: String): Int =
            DiceStats.book(stat).value(name ?: DiceStats.GROUP, attribute) ?: throw DiceException(missing(name, attribute))
    }
}

/** JSON 里取整数：数字、数字字符串、`[值, "说明"]` 都认。 */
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