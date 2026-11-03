package dev.gorp.app.data.card

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 可写的世界书，对照酒馆的 worlds/ 目录和 TavernHelper 的世界书接口。
 * 每本存成 worldbooks/<名字>.json：{"name", "entries"}，条目和角色卡 character_book 同一种格式，提示词那边只认一套。
 * 卡的主世界书默认就是卡内置的那本（名字取 character_book.name，空时用卡名），第一次被写时才落盘，之后以文件为准。
 * 卡绑定了哪些世界书记在 bindings/<卡 id>.json。
 */
class Worldbooks(private val root: File) {
    @Serializable
    data class Binding(val primary: String? = null, val additional: List<String> = emptyList())

    @Synchronized
    fun names(): List<String> = books().listFiles().orEmpty()
        .filter { it.isFile && it.name.endsWith(SUFFIX) }
        .map { URLDecoder.decode(it.name.removeSuffix(SUFFIX), "UTF-8") }
        .sorted()

    @Synchronized
    fun exists(name: String) = file(name).exists()

    /** 存着的条目（角色卡格式）；没有这本时为 null。 */
    @Synchronized
    fun read(name: String): JsonArray? = file(name).takeIf { it.exists() }?.let { file ->
        (json.parseToJsonElement(file.readText()) as? JsonObject)?.get("entries") as? JsonArray
    }

    @Synchronized
    fun write(name: String, entries: JsonArray) {
        require(name.isNotBlank()) { "世界书名字不能为空" }
        val file = file(name)
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(JsonObject(mapOf("name" to JsonPrimitive(name), "entries" to entries)).toString())
        if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
    }

    @Synchronized
    fun delete(name: String): Boolean = file(name).delete()

    @Synchronized
    fun binding(cardId: String): Binding = bindingFile(cardId).takeIf { it.exists() }
        ?.let { runCatching { json.decodeFromString<Binding>(it.readText()) }.getOrNull() } ?: Binding()

    @Synchronized
    fun bind(cardId: String, binding: Binding) {
        val file = bindingFile(cardId)
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(Binding.serializer(), binding))
    }

    private fun books() = File(root, "books")
    private fun file(name: String) = File(books(), URLEncoder.encode(name, "UTF-8") + SUFFIX)
    private fun bindingFile(cardId: String) = File(File(root, "bindings"), "$cardId.json")

    private companion object {
        const val SUFFIX = ".json"
        val json = Json { ignoreUnknownKeys = true }
    }
}

/**
 * 角色卡格式条目和 TavernHelper 的 WorldbookEntry 互转（对照 JS-Slash-Runner 的 worldbook 接口）。
 * 写回时以同 uid 的旧条目为底，没映射的酒馆字段原样保留；页面只给了部分字段时其余用默认值。
 */
object HelperEntries {
    private val POSITIONS = listOf(
        "before_character_definition", "after_character_definition", "before_author_note", "after_author_note",
        "at_depth", "before_example_messages", "after_example_messages",
    )
    private val LOGICS = listOf("and_any", "not_all", "not_any", "and_all")
    private val ROLES = listOf("system", "user", "assistant")

    fun toHelper(entries: JsonArray): JsonArray = JsonArray(entries.mapIndexedNotNull { index, item -> (item as? JsonObject)?.let { toHelper(it, index) } })

    fun toHelper(entry: JsonObject, index: Int): JsonObject {
        val ext = entry["extensions"] as? JsonObject ?: JsonObject(emptyMap())
        val position = ext.int("position") ?: if (entry.str("position") == "after_char") 1 else 0
        return buildJsonObject {
            put("uid", entry.int("id") ?: index)
            put("name", entry.str("comment") ?: entry.str("name").orEmpty())
            put("enabled", entry.bool("enabled") ?: true)
            put("strategy", buildJsonObject {
                put("type", when {
                    entry.bool("constant") == true -> "constant"
                    ext.bool("vectorized") == true -> "vectorized"
                    else -> "selective"
                })
                put("keys", entry["keys"] as? JsonArray ?: JsonArray(emptyList()))
                put("keys_secondary", buildJsonObject {
                    put("logic", LOGICS.getOrElse(ext.int("selectiveLogic") ?: 0) { LOGICS[0] })
                    put("keys", entry["secondary_keys"] as? JsonArray ?: JsonArray(emptyList()))
                })
                put("scan_depth", ext.int("scan_depth")?.let(::JsonPrimitive) ?: JsonPrimitive("same_as_global"))
            })
            put("position", buildJsonObject {
                put("type", POSITIONS.getOrElse(position) { POSITIONS[0] })
                put("role", ROLES.getOrElse(ext.int("role") ?: 0) { ROLES[0] })
                put("depth", ext.int("depth") ?: 4)
                put("order", entry.int("insertion_order") ?: 100)
            })
            put("content", entry.str("content").orEmpty())
            put("probability", if (ext.bool("useProbability") == false) 100 else ext.int("probability") ?: 100)
            put("recursion", buildJsonObject {
                put("prevent_incoming", ext.bool("exclude_recursion") ?: false)
                put("prevent_outgoing", ext.bool("prevent_recursion") ?: false)
                val delay = ext["delay_until_recursion"] as? JsonPrimitive
                put("delay_until", delay?.intOrNull?.let(::JsonPrimitive) ?: if (delay?.booleanOrNull == true) JsonPrimitive(1) else JsonNull)
            })
            put("effect", buildJsonObject {
                listOf("sticky", "cooldown", "delay").forEach { key -> put(key, ext.int(key)?.takeIf { it > 0 }?.let(::JsonPrimitive) ?: JsonNull) }
            })
            put("extra", entry["extra"] as? JsonObject ?: JsonObject(emptyMap()))
        }
    }

    /** [entries] 是页面给的 WorldbookEntry 列表，[previous] 是写之前的条目（角色卡格式）。 */
    fun fromHelper(entries: JsonArray, previous: JsonArray): JsonArray {
        val old = previous.mapIndexedNotNull { index, item -> (item as? JsonObject)?.let { (it.int("id") ?: index) to it } }.toMap()
        var next = (old.keys.maxOrNull() ?: -1) + 1
        val used = mutableSetOf<Int>()
        return JsonArray(
            entries.mapNotNull { item ->
                val entry = item as? JsonObject ?: return@mapNotNull null
                val uid = entry.int("uid")?.takeIf { it >= 0 && it !in used } ?: generateSequence(next) { it + 1 }.first { it !in used && it !in old.keys }
                used += uid
                next = maxOf(next, uid + 1)
                fromHelper(entry, uid, old[uid])
            },
        )
    }

    private fun fromHelper(entry: JsonObject, uid: Int, previous: JsonObject?): JsonObject {
        val base = previous ?: JsonObject(emptyMap())
        val baseExt = base["extensions"] as? JsonObject ?: JsonObject(emptyMap())
        val strategy = entry["strategy"] as? JsonObject ?: JsonObject(emptyMap())
        val secondary = strategy["keys_secondary"] as? JsonObject ?: JsonObject(emptyMap())
        val position = entry["position"] as? JsonObject ?: JsonObject(emptyMap())
        val recursion = entry["recursion"] as? JsonObject ?: JsonObject(emptyMap())
        val effect = entry["effect"] as? JsonObject ?: JsonObject(emptyMap())
        val type = strategy.str("type") ?: if (base.bool("constant") == true) "constant" else if (baseExt.bool("vectorized") == true) "vectorized" else "selective"
        val positionIndex = position.str("type")?.let(POSITIONS::indexOf)?.takeIf { it >= 0 } ?: baseExt.int("position") ?: 0
        val probability = (entry["probability"] as? JsonPrimitive)?.doubleOrNull?.toInt() ?: baseExt.int("probability") ?: 100
        val ext = baseExt + buildJsonObject {
            put("position", positionIndex)
            put("depth", position.int("depth") ?: baseExt.int("depth") ?: 4)
            put("role", position.str("role")?.let(ROLES::indexOf)?.takeIf { it >= 0 } ?: baseExt.int("role") ?: 0)
            put("selectiveLogic", secondary.str("logic")?.let(LOGICS::indexOf)?.takeIf { it >= 0 } ?: baseExt.int("selectiveLogic") ?: 0)
            put("vectorized", type == "vectorized")
            put("probability", probability)
            put("useProbability", probability < 100)
            put("exclude_recursion", recursion.bool("prevent_incoming") ?: baseExt.bool("exclude_recursion") ?: false)
            put("prevent_recursion", recursion.bool("prevent_outgoing") ?: baseExt.bool("prevent_recursion") ?: false)
            if ("delay_until" in recursion) put("delay_until_recursion", recursion.int("delay_until") ?: 0)
            when (val depth = strategy["scan_depth"]) {
                null -> {}
                is JsonPrimitive -> put("scan_depth", depth.intOrNull?.let(::JsonPrimitive) ?: JsonNull)
                else -> put("scan_depth", JsonNull)
            }
            listOf("sticky", "cooldown", "delay").forEach { key -> if (key in effect) put(key, effect.int(key) ?: 0) }
        }
        return JsonObject(
            base + buildJsonObject {
                put("id", uid)
                put("comment", entry.str("name") ?: base.str("comment").orEmpty())
                put("content", entry.str("content") ?: base.str("content").orEmpty())
                put("enabled", entry.bool("enabled") ?: base.bool("enabled") ?: true)
                put("constant", type == "constant")
                put("selective", true)
                put("keys", keys(strategy["keys"]) ?: base["keys"] ?: JsonArray(emptyList()))
                put("secondary_keys", keys(secondary["keys"]) ?: base["secondary_keys"] ?: JsonArray(emptyList()))
                put("insertion_order", position.int("order") ?: base.int("insertion_order") ?: 100)
                put("position", if (positionIndex == 1) "after_char" else "before_char")
                put("extensions", JsonObject(ext))
                (entry["extra"] as? JsonObject)?.let { put("extra", it) }
            },
        )
    }

    private fun keys(value: JsonElement?): JsonArray? = (value as? JsonArray)?.let { list ->
        JsonArray(list.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::JsonPrimitive) })
    }

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull
}

/**
 * 酒馆世界书文件（worlds 目录下的 json：{"entries": {"0": {uid, key, keysecondary, …}}}）转成角色卡格式条目；
 * 本来就是角色卡格式（entries 是数组）的原样收下。没映射的酒馆字段放进 extensions 保留。
 */
object TavernWorld {
    private val TOP = mapOf("uid" to "id", "key" to "keys", "keysecondary" to "secondary_keys", "comment" to "comment", "content" to "content", "constant" to "constant", "order" to "insertion_order")
    private val EXT = mapOf(
        "position" to "position", "depth" to "depth", "role" to "role", "selectiveLogic" to "selectiveLogic", "excludeRecursion" to "exclude_recursion",
        "preventRecursion" to "prevent_recursion", "delayUntilRecursion" to "delay_until_recursion", "scanDepth" to "scan_depth", "caseSensitive" to "case_sensitive",
        "matchWholeWords" to "match_whole_words", "ignoreBudget" to "ignore_budget", "probability" to "probability", "useProbability" to "useProbability",
        "sticky" to "sticky", "cooldown" to "cooldown", "delay" to "delay", "vectorized" to "vectorized", "group" to "group",
    )

    /** 返回 (书名, 条目)；认不出格式时抛 IllegalArgumentException。 */
    fun parse(text: String, fallbackName: String): Pair<String, JsonArray> {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("不是世界书 JSON")
        val book = (root["data"] as? JsonObject)?.get("character_book") as? JsonObject ?: root
        val name = ((book["name"] ?: root["name"]) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: fallbackName
        return when (val entries = book["entries"]) {
            is JsonArray -> name to entries
            is JsonObject -> name to JsonArray(entries.values.mapNotNull { (it as? JsonObject)?.let(::entry) }
                .sortedBy { (it["id"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE })
            else -> throw IllegalArgumentException("没有 entries")
        }
    }

    private fun entry(source: JsonObject): JsonObject {
        val extensions = (source["extensions"] as? JsonObject).orEmpty().toMutableMap()
        source.forEach { (key, value) -> EXT[key]?.let { extensions[it] = value } }
        val top = linkedMapOf<String, JsonElement>()
        source.forEach { (key, value) -> TOP[key]?.let { top[it] = value } }
        val disabled = (source["disable"] as? JsonPrimitive)?.booleanOrNull == true
        top["enabled"] = JsonPrimitive(!disabled)
        top["selective"] = JsonPrimitive((source["selective"] as? JsonPrimitive)?.booleanOrNull ?: true)
        val position = (source["position"] as? JsonPrimitive)?.intOrNull
        top["position"] = JsonPrimitive(if (position == 1) "after_char" else "before_char")
        top["extensions"] = JsonObject(extensions)
        return JsonObject(top)
    }
}
