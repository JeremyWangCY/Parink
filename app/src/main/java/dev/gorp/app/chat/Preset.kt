package dev.gorp.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** 采样参数；null 表示不发，交给模型设置或服务端默认。 */
data class Sampling(
    val temperature: Double? = null,
    val topP: Double? = null,
    val topK: Int? = null,
    val frequencyPenalty: Double? = null,
    val presencePenalty: Double? = null,
    val maxTokens: Int? = null,
)

/**
 * SillyTavern 的对话补全预设（OpenAI 预设 JSON），对照 ST 的 PromptManager：
 * prompts 是条目库，prompt_order 决定实际顺序和开关；marker 条目是占位，组装时换成人物卡字段、世界书或聊天记录。
 * injection_position 1 的条目不按顺序放，而是插进聊天记录里距末尾 injection_depth 楼的位置。
 */
data class Preset(
    val name: String,
    /** 按 prompt_order 排好的全部条目（含关闭的），界面列出来让人开关。 */
    val prompts: List<Item>,
    val sampling: Sampling,
    val wiFormat: String,
    val scenarioFormat: String,
    val personalityFormat: String,
    val newChatPrompt: String,
    val newExampleChatPrompt: String,
    val squash: Boolean,
    val regex: List<CardRegex.Script>,
    /** 全部正则，含原本关着的（[regex] 只有开着的）；预设优化切换互斥组时用。 */
    val scripts: List<CardRegex.Script> = regex,
) {
    data class Item(
        val identifier: String,
        val name: String,
        val role: String,
        val content: String,
        val marker: Boolean,
        val enabled: Boolean,
        /** 0 按顺序放，1 插进聊天记录。 */
        val position: Int,
        val depth: Int,
        val order: Int,
    )

    val enabled get() = prompts.filter { it.enabled }

    companion object {
        /** ST 给“所有角色共用”那份顺序的 character_id。 */
        private const val GLOBAL_ORDER = 100001

        fun parse(name: String, raw: JsonObject): Preset {
            val library = (raw["prompts"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .associateBy { it.str("identifier").orEmpty() }
            val orders = (raw["prompt_order"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val order = (orders.firstOrNull { it.int("character_id") == GLOBAL_ORDER } ?: orders.maxByOrNull { (it["order"] as? JsonArray)?.size ?: 0 })
                ?.let { (it["order"] as? JsonArray).orEmpty().mapNotNull { entry -> entry as? JsonObject } }
            // 没有顺序表的旧预设：按条目库原顺序，用条目自己的 enabled。
            val listed = order?.mapNotNull { entry ->
                val id = entry.str("identifier") ?: return@mapNotNull null
                library[id]?.let { it to (entry.bool("enabled") ?: true) }
            } ?: library.values.map { it to (it.bool("enabled") ?: true) }
            val prompts = listed.map { (prompt, enabled) ->
                Item(
                    identifier = prompt.str("identifier").orEmpty(),
                    name = prompt.str("name") ?: prompt.str("identifier").orEmpty(),
                    role = prompt.str("role")?.takeIf { it in ROLES } ?: "system",
                    content = prompt.str("content").orEmpty(),
                    marker = prompt.bool("marker") == true,
                    enabled = enabled,
                    position = prompt.int("injection_position") ?: 0,
                    depth = prompt.int("injection_depth") ?: 4,
                    order = prompt.int("injection_order") ?: 100,
                )
            }
            val extensions = raw["extensions"] as? JsonObject
            return Preset(
                name = name,
                prompts = prompts,
                sampling = Sampling(
                    temperature = raw.double("temperature"),
                    topP = raw.double("top_p")?.takeIf { it < 1.0 },
                    topK = raw.int("top_k")?.takeIf { it > 0 },
                    frequencyPenalty = raw.double("frequency_penalty")?.takeIf { it != 0.0 },
                    presencePenalty = raw.double("presence_penalty")?.takeIf { it != 0.0 },
                    maxTokens = raw.int("openai_max_tokens")?.takeIf { it > 0 },
                ),
                wiFormat = raw.str("wi_format") ?: "{0}",
                scenarioFormat = raw.str("scenario_format") ?: "{{scenario}}",
                personalityFormat = raw.str("personality_format") ?: "{{personality}}",
                newChatPrompt = raw.str("new_chat_prompt").orEmpty(),
                newExampleChatPrompt = raw.str("new_example_chat_prompt").orEmpty(),
                squash = raw.bool("squash_system_messages") == true,
                regex = CardRegex.parse(extensions?.get("regex_scripts") as? JsonArray),
                scripts = CardRegex.parse(extensions?.get("regex_scripts") as? JsonArray, keepDisabled = true),
            )
        }

        private val ROLES = setOf("system", "user", "assistant")
        private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
        private fun JsonObject.double(key: String) = (this[key] as? JsonPrimitive)?.doubleOrNull
        private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull
    }
}
