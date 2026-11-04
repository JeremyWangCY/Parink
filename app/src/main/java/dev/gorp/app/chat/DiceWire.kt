package dev.gorp.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 掷骰结果转成卡片脚本看到的样子。字段名照 AcuDice 的 API 文档（roll / check / contest 的返回值），
 * 另外多给几个同义字段（outcomeText、outcomeName、attrName），因为卡的脚本习惯从不同名字上取值。
 * 只拼 JSON，不做规则判断——规则在 [Dice] 里。
 */
object DiceWire {
    /** 脚本层和面板共用的 API 版本号。 */
    const val VERSION = "1.3.0"

    fun roll(result: Dice.Roll): JsonObject = buildJsonObject {
        put("total", result.total)
        put("formula", result.formula)
        put("breakdown", result.breakdown)
        put("rawDice", JsonArray(result.dice.map(::JsonPrimitive)))
        put("keptDice", JsonArray(result.kept.map(::JsonPrimitive)))
        put("tags", JsonArray(result.tags.map(::JsonPrimitive)))
    }

    fun check(result: Dice.Check, at: Long = System.currentTimeMillis()): JsonObject = buildJsonObject {
        put("success", result.success)
        put("roll", result.total)
        put("total", result.total)
        put("die", result.die)
        put("target", result.target)
        put("margin", result.margin)
        put("criticalSuccess", result.criticalSuccess)
        put("criticalFailure", result.criticalFailure)
        put("message", result.message)
        put("outcomeText", result.rating)
        put("outcomeName", result.rating)
        put("outcomeId", result.outcomeId)
        put("rating", result.rating)
        put("diceType", result.diceType)
        put("rule", result.rule)
        put("attribute", result.attribute ?: "")
        put("attrName", result.attribute ?: "")
        put("timestamp", at)
        put("dice", roll(result.roll))
    }

    fun contest(result: Dice.Contest, at: Long = System.currentTimeMillis()): JsonObject = buildJsonObject {
        put("left", side(result.left))
        put("right", side(result.right))
        put("winner", result.winner ?: "")
        put("winnerSide", result.winnerSide)
        put("tieRule", result.tieRule)
        put("tie", result.winnerSide == "tie")
        put("message", result.message)
        put("timestamp", at)
    }

    /** 历史里的一条：几种类型混在一起，historyType 区分（和文档一致）。 */
    fun entry(entry: DiceLog.Entry): JsonObject = when (entry) {
        is DiceLog.Rolled -> buildJsonObject {
            put("historyType", "roll")
            put("timestamp", entry.at)
            put("summary", entry.line)
            put("dice", roll(entry.roll))
        }
        is DiceLog.Checked -> JsonObject(check(entry.check, entry.at) + mapOf("historyType" to JsonPrimitive("check"), "summary" to JsonPrimitive(entry.line)))
        is DiceLog.Contested -> JsonObject(contest(entry.contest, entry.at) + mapOf("historyType" to JsonPrimitive("contest"), "summary" to JsonPrimitive(entry.line)))
        is DiceLog.Fixed -> buildJsonObject {
            put("historyType", "fixed")
            put("timestamp", entry.at)
            put("summary", entry.line)
            put("text", entry.text)
            put("outcome", entry.outcome)
        }
    }

    fun entries(list: List<DiceLog.Entry>): JsonArray = JsonArray(list.map(::entry))

    fun attributes(table: Map<String, Int>): JsonArray = JsonArray(table.map { (name, value) -> buildJsonObject { put("name", name); put("value", value) } })

    private fun side(side: Dice.Side): JsonObject = JsonObject(
        check(side.check) + mapOf(
            "name" to JsonPrimitive(side.name ?: ""),
            "attribute" to JsonPrimitive(side.attribute ?: ""),
        ),
    )
}
