package dev.gorp.app.data.card

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 角色卡的只读投影。权威数据始终是导入时的原始 JSON（[raw]），这里只取游玩要用的字段；
 * 对应 dsh-tavern card-preparation.js 的 projectedCard。V1 字段平铺在根上，V2/V3 在 data 里。
 */
data class CharacterCard(
    val raw: JsonObject,
    val spec: String,
    val name: String,
    val description: String,
    val personality: String,
    val scenario: String,
    val firstMes: String,
    val mesExample: String,
    val systemPrompt: String,
    val postHistoryInstructions: String,
    val creatorNotes: String,
    val creator: String,
    val characterVersion: String,
    val tags: List<String>,
    val alternateGreetings: List<String>,
    val book: CharacterBook?,
    val extensions: JsonObject,
) {
    /** 开场白选项：主开场白在前，空白的跳过。id 与 dsh-tavern 一致（primary / alternate:N）。 */
    val openings: List<Opening>
        get() = buildList {
            if (firstMes.isNotBlank()) add(Opening("primary", firstMes))
            alternateGreetings.forEachIndexed { index, text -> if (text.isNotBlank()) add(Opening("alternate:$index", text)) }
        }

    /** 按开场白 id 换掉部分开场白（工作台改写成统一标签的版本），没给的不动。 */
    fun withOpenings(texts: Map<String, String>?): CharacterCard = if (texts.isNullOrEmpty()) this else copy(
        firstMes = texts["primary"] ?: firstMes,
        alternateGreetings = alternateGreetings.mapIndexed { index, text -> texts["alternate:$index"] ?: text },
    )

    companion object {
        const val UNNAMED = "未命名角色"

        fun from(raw: JsonObject): CharacterCard {
            val data = (raw["data"] as? JsonObject)?.takeIf { raw["spec"] != null } ?: raw
            val book = (data["character_book"] as? JsonObject) ?: (raw["character_book"] as? JsonObject)
            return CharacterCard(
                raw = raw,
                spec = raw.str("spec"),
                name = data.str("name").trim().ifEmpty { UNNAMED },
                description = data.str("description"),
                personality = data.str("personality"),
                scenario = data.str("scenario"),
                firstMes = data.str("first_mes"),
                mesExample = data.str("mes_example"),
                systemPrompt = data.str("system_prompt"),
                postHistoryInstructions = data.str("post_history_instructions"),
                creatorNotes = data.str("creator_notes"),
                creator = data.str("creator"),
                characterVersion = data.str("character_version"),
                tags = data.strings("tags"),
                alternateGreetings = data.strings("alternate_greetings"),
                book = book?.let(CharacterBook::from),
                extensions = data["extensions"] as? JsonObject ?: JsonObject(emptyMap()),
            )
        }
    }
}

data class Opening(val id: String, val text: String)

/** 角色卡内置世界书（character_book）。字段按 V2 规范，SillyTavern 的扩展字段留在 [WorldEntry.raw]。 */
data class CharacterBook(
    val name: String,
    val entries: List<WorldEntry>,
    val scanDepth: Int = 2,
    /**
     * 触发条目的 token 预算，0 不限。卡没写 token_budget 时不限：SillyTavern 的预算是全局设置（默认上下文的 25%、不封顶）；
     * 原来按 8192 给，常驻条目一多就把所有关键词条目挤出去、永远触发不了；上下文超了由聊天记录的裁剪兜底。
     */
    val tokenBudget: Int = 0,
    val recursive: Boolean = false,
) {
    companion object {
        fun from(book: JsonObject) = CharacterBook(
            name = book.str("name"),
            scanDepth = book.int("scan_depth")?.coerceIn(0, 1000) ?: 2,
            tokenBudget = book.int("token_budget")?.takeIf { it > 0 } ?: 0,
            recursive = book.bool("recursive_scanning") ?: false,
            entries = (book["entries"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(WorldEntry::from) },
        )
    }
}

data class WorldEntry(
    val raw: JsonObject,
    val id: Int?,
    val comment: String,
    val keys: List<String>,
    val secondaryKeys: List<String>,
    val content: String,
    val enabled: Boolean,
    val constant: Boolean,
    val selective: Boolean,
    val insertionOrder: Int,
    val position: String,
) {
    companion object {
        fun from(entry: JsonObject) = WorldEntry(
            raw = entry,
            id = entry.int("id"),
            comment = entry.str("comment").ifEmpty { entry.str("name") },
            keys = entry.strings("keys"),
            secondaryKeys = entry.strings("secondary_keys"),
            content = entry.str("content"),
            enabled = entry.bool("enabled") ?: true,
            constant = entry.bool("constant") ?: false,
            selective = entry.bool("selective") ?: false,
            insertionOrder = entry.int("insertion_order") ?: 100,
            position = entry.str("position"),
        )
    }
}

internal fun JsonObject.str(key: String): String = when (val value = this[key]) {
    is JsonPrimitive -> value.contentOrNull.orEmpty()
    null -> ""
    else -> value.toString()
}

internal fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
