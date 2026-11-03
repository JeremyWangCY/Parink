package dev.gorp.app.template

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 一次模板任务，交给 assets/template/runtime.js 执行。沙箱不能回调宿主，所以任务要自带全部数据：
 * 卡、世界书条目（ST 形状）、聊天记录、变量和要渲染的文本；结果带回渲染后的文本、变量和 activewi 激活的条目。
 */
@Serializable
data class TemplateJob(
    val userName: String,
    val charName: String,
    val card: JsonObject,
    val entries: List<TemplateEntry>,
    val messages: List<TemplateMessage>,
    val variables: TemplateVariables,
    val templates: List<TemplateText>,
    val world: String = "",
    val chatId: String = "",
    val model: String = "",
    val runType: String = "generate",
    /** 当前楼层下标；null 表示最后一楼（生成时）。 */
    val messageId: Int? = null,
)

@Serializable
data class TemplateEntry(
    val uid: Int,
    val comment: String,
    val content: String,
    val key: List<String>,
    val keysecondary: List<String>,
    val constant: Boolean,
    val disable: Boolean,
)

@Serializable
data class TemplateMessage(val role: String, val text: String, val name: String = "")

@Serializable
data class TemplateText(val id: String, val text: String)

@Serializable
data class TemplateVariables(
    val global: JsonObject = EMPTY,
    val local: JsonObject = EMPTY,
    val message: JsonObject = EMPTY,
)

@Serializable
data class TemplateResult(
    val outputs: Map<String, String?> = emptyMap(),
    val errors: List<String> = emptyList(),
    val logs: List<String> = emptyList(),
    val activated: List<Int> = emptyList(),
    val variables: TemplateVariables = TemplateVariables(),
)

/** 一楼结算后的变量快照，存在 MessageEntity.variables。全局变量不跟楼层走，另存。 */
@Serializable
data class FloorVariables(val local: JsonObject = EMPTY, val message: JsonObject = EMPTY) {
    fun encode(): String = TemplateJson.encodeToString(serializer(), this)

    companion object {
        fun decode(text: String?): FloorVariables =
            text?.let { runCatching { TemplateJson.decodeFromString(serializer(), it) }.getOrNull() } ?: FloorVariables()
    }
}

/** 执行模板的地方：真机上是 JavaScriptSandbox，单元测试里是 Node。 */
fun interface TemplateRenderer {
    suspend fun render(job: TemplateJob): TemplateResult
}

class TemplateException(message: String, cause: Throwable? = null) : Exception(message, cause)

val EMPTY = JsonObject(emptyMap())

val TemplateJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

/** 给 {{getvar}} 一类宏用：顶层值转字符串。 */
fun JsonObject.asMacroVars(): MutableMap<String, String> =
    mapValuesTo(mutableMapOf()) { (_, value) -> (value as? JsonPrimitive)?.contentOrNull ?: value.toString() }
