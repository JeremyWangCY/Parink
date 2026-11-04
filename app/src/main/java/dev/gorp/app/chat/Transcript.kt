package dev.gorp.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * SillyTavern 的聊天记录（.jsonl）：第一行是头（user_name / character_name / chat_metadata），之后每行一楼。
 * 楼层的 MVU 变量放在 variables[swipe_id]，和 ST 的 MVU 扩展一致；GoRP 只认当前那一份。
 */
object Transcript {
    /** [swipes] 是这一楼所有版本（含当前），[swipeId] 指当前那版；只有一版时为空。 */
    data class Floor(
        val role: String,
        val text: String,
        val variables: JsonObject? = null,
        val at: Long = 0,
        val swipes: List<Pair<String, JsonObject?>> = emptyList(),
        val swipeId: Int = 0,
    )

    /** 导出：[floors] 的 role 取 user / assistant / opening；[gorpState] 写进首行 chat_metadata 的 GoRP 私有段。 */
    fun export(userName: String, charName: String, floors: List<Floor>, createdAt: Long, gorpState: kotlinx.serialization.json.JsonObject? = null): String = buildString {
        // 私有段作为 JSON 对象放进头；不传（老格式或写入失败）时仍是一个空的 chat_metadata，导入照旧。
        val meta: Map<String, kotlinx.serialization.json.JsonElement> =
            gorpState?.let { mapOf("gorp_state" to it) } ?: emptyMap()
        val head = buildJsonObject {
            put("user_name", userName)
            put("character_name", charName)
            put("create_date", date(createdAt))
        }.toMap() + ("chat_metadata" to kotlinx.serialization.json.JsonObject(meta))
        appendLine(kotlinx.serialization.json.JsonObject(head).toString())
        floors.forEach { floor ->
            val user = floor.role == "user"
            appendLine(
                buildJsonObject {
                    put("name", if (user) userName else charName)
                    put("is_user", user)
                    put("is_system", false)
                    put("send_date", date(floor.at))
                    put("mes", floor.text)
                    putJsonObject("extra") {}
                    val versions = floor.swipes.ifEmpty { listOf(floor.text to floor.variables) }
                    put("swipe_id", if (floor.swipes.isEmpty()) 0 else floor.swipeId)
                    putJsonArray("swipes") { versions.forEach { add(JsonPrimitive(it.first)) } }
                    if (versions.any { it.second != null }) putJsonArray("variables") { versions.forEach { add(it.second ?: JsonObject(emptyMap())) } }
                }.toString(),
            )
        }
    }

    /** 导入：跳过头和系统楼层；第一个玩家楼层之前的 AI 楼层当开场白。 */
    fun parse(text: String): List<Floor> {
        var seenUser = false
        return text.lineSequence().map(String::trim).filter(String::isNotEmpty).mapNotNull { line ->
            val item = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            val mes = (item["mes"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            if ((item["is_system"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
            val user = (item["is_user"] as? JsonPrimitive)?.booleanOrNull == true
            val swipe = (item["swipe_id"] as? JsonPrimitive)?.intOrNull ?: 0
            val variableList = item["variables"] as? JsonArray
            val variables = variableList?.let { it.getOrNull(swipe) ?: it.firstOrNull() } as? JsonObject
            val texts = (item["swipes"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val swipes = if (user || texts.size < 2) emptyList()
                else texts.mapIndexed { index, text -> text to (variableList?.getOrNull(index) as? JsonObject)?.takeIf { it.isNotEmpty() } }
            val role = when {
                user -> "user"
                !seenUser -> "opening"
                else -> "assistant"
            }
            if (user) seenUser = true
            Floor(role, mes, variables?.takeIf { it.isNotEmpty() }, swipes = swipes, swipeId = swipe.coerceIn(0, (swipes.size - 1).coerceAtLeast(0)))
        }.toList().let { floors ->
            // 只有第一楼算开场白，后面连着的 AI 楼层是普通回复。
            floors.mapIndexed { index, floor -> if (floor.role == "opening" && index > 0) floor.copy(role = "assistant") else floor }
        }
    }

    private fun date(at: Long) = SimpleDateFormat("MMMM d, yyyy h:mma", Locale.US).format(Date(if (at > 0) at else System.currentTimeMillis()))
}
