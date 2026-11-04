package dev.gorp.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 卡片页面的 AcuDice.* 转给宿主：页面里只做参数校验和转发（见 assets/frame/acu-dice.js），
 * 掷骰、检定、对抗、查属性都在这里落到 [DiceService] 和 [Dice] 上，规则只有一份。
 *
 * 属性走 [DiceTables.World] 里的属性书：记录表优先、MVU 变量补充。
 * 显式给 targetValue 的调用不查表也能用。
 * 方法名和返回字段照 AcuDice 的 API 文档；查不到的属性返回 null（文档口径），
 * 掷骰表达式非法、目标值缺失这类用法错误抛异常，页面那边包成 rejected Promise。
 */
class DiceCalls(private val dice: DiceService) {
    /** 只有 MVU 变量（测试和老调用用）：包成没有记录表的一局。 */
    fun call(chatId: String, method: String, args: JsonObject, stat: JsonObject?): JsonElement =
        call(chatId, method, args, DiceTables.world(emptyList(), emptyMap(), stat))

    fun call(chatId: String, method: String, args: JsonObject, world: DiceTables.World): JsonElement {
        val book = world.book
        return when (method) {
            "info" -> buildJsonObject {
                put("version", DiceWire.VERSION)
                put("characters", JsonArray(dice.characters(book).map(::JsonPrimitive)))
                put("mvu", book.hasMvu)
                put("tables", JsonArray(book.tableNames.map(::JsonPrimitive)))
                put("suggestions", JsonPrimitive(world.suggestions.size))
                put("options", JsonPrimitive(world.options.size))
            }
            "roll" -> DiceWire.roll(dice.roll(chatId, args.text("formula")?.trim().orEmpty()))
            "check" -> DiceWire.check(dice.check(chatId, book, args))
            "contest" -> DiceWire.contest(dice.contest(chatId, book, args))
            "getLatestCheck" -> dice.latestCheck(chatId)?.let { DiceWire.check(it) } ?: JsonNull
            "getLatestContest" -> dice.latestContest(chatId)?.let { DiceWire.contest(it) } ?: JsonNull
            "getHistory" -> DiceWire.entries(dice.history(chatId, args.int("limit") ?: DiceLog.DEFAULT_LIMIT, args.text("type")))
            "listCharacters" -> JsonArray(dice.characters(book).map(::JsonPrimitive))
            "getCharacterAttributes" -> DiceWire.attributes(dice.attributes(book, args.text("name")))
            "getAttributeValue" -> {
                val name = args.text("name")
                val attribute = args.text("attribute").orEmpty()
                // 上游 API 口径：查不到返回 null。多角色同属性又不给角色名时，DiceStats 会抛
                // DiceException 要求指定角色，这在脚本层同样算"查不到"，收敛成 JsonNull；其它异常照常抛。
                // check 仍走原来的抛错路径（缺目标值是用法错误，该报）。
                val found = runCatching { dice.value(book, name, attribute) }
                    .getOrElse { if (it is DiceException) null else throw it }
                found?.let(::JsonPrimitive) ?: JsonNull
            }
            // 记录表里给的检定建议和行动选项：卡的脚本也能读，不用照抄面板。
            "getCheckSuggestions" -> JsonArray(
                world.suggestions.map { item ->
                    buildJsonObject { put("text", item.label); put("command", item.command) }
                },
            )
            "getSheetOptions" -> JsonArray(world.options.map(::JsonPrimitive))
            "runCommand" -> JsonPrimitive(dice.command(chatId, book, args.text("command").orEmpty()).text)
            "clear" -> {
                dice.clear(chatId)
                JsonPrimitive(true)
            }
            else -> error("不支持的骰子接口：$method")
        }
    }

    companion object {
        /** 认得的方法名（AcuDice. 之后的部分）。 */
        val METHODS = setOf(
            "info", "roll", "check", "contest", "getLatestCheck", "getLatestContest", "getHistory",
            "listCharacters", "getCharacterAttributes", "getAttributeValue",
            "getCheckSuggestions", "getSheetOptions", "runCommand", "clear",
        )

        /** 页面传来的方法名是 AcuDice.roll 这种，去掉前缀。 */
        fun methodOf(raw: String): String = raw.removePrefix("AcuDice.").removePrefix("acudice.")
    }
}
