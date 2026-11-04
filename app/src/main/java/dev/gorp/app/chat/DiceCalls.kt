package dev.gorp.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 卡片页面的 `AcuDice.*` 转给宿主：页面里只做参数校验和转发（见 `assets/frame/acu-dice.js`），
 * 掷骰、检定、对抗、查属性都在这里落到 [DiceService] 和 [Dice] 上，规则只有一份。
 *
 * 方法名和返回字段照 AcuDice 的 API 文档；查不到的属性返回 null（文档口径），
 * 掷骰表达式非法、目标值缺失这类用法错误抛异常，页面那边包成 rejected Promise。
 */
class DiceCalls(private val dice: DiceService) {
    fun call(chatId: String, method: String, args: JsonObject, stat: JsonObject?): JsonElement = when (method) {
        "info" -> buildJsonObject {
            put("version", DiceWire.VERSION)
            put("characters", JsonArray(dice.characters(stat).map(::JsonPrimitive)))
            put("mvu", stat != null)
        }
        "roll" -> DiceWire.roll(dice.roll(chatId, args.text("formula")?.trim().orEmpty()))
        "check" -> DiceWire.check(dice.check(chatId, stat, args))
        "contest" -> DiceWire.contest(dice.contest(chatId, stat, args))
        "getLatestCheck" -> dice.latestCheck(chatId)?.let { DiceWire.check(it) } ?: JsonNull
        "getLatestContest" -> dice.latestContest(chatId)?.let { DiceWire.contest(it) } ?: JsonNull
        "getHistory" -> DiceWire.entries(dice.history(chatId, args.int("limit") ?: DiceLog.DEFAULT_LIMIT, args.text("type")))
        "listCharacters" -> JsonArray(dice.characters(stat).map(::JsonPrimitive))
        "getCharacterAttributes" -> DiceWire.attributes(dice.attributes(stat, args.text("name")))
        "getAttributeValue" -> {
            val name = args.text("name")
            val attribute = args.text("attribute").orEmpty()
            dice.value(stat, name, attribute)?.let(::JsonPrimitive) ?: JsonNull
        }
        "clear" -> {
            dice.clear(chatId)
            JsonPrimitive(true)
        }
        else -> error("不支持的骰子接口：$method")
    }

    companion object {
        /** 认得的方法名（`AcuDice.` 之后的部分）。 */
        val METHODS = setOf(
            "info", "roll", "check", "contest", "getLatestCheck", "getLatestContest", "getHistory",
            "listCharacters", "getCharacterAttributes", "getAttributeValue", "clear",
        )

        /** 页面传来的方法名是 `AcuDice.roll` 这种，去掉前缀。 */
        fun methodOf(raw: String): String = raw.removePrefix("AcuDice.").removePrefix("acudice.")
    }
}