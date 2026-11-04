package dev.gorp.app.data.llm

import dev.gorp.app.chat.WorldBook
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** 按 [ModelConfig.reasoning] 往请求里加思考参数，各协议的写法见 [Reasoning]。 */
object Thinking {
    /** 返回这次是否开了 Claude 的思考（开了就不能再传温度、top_p、top_k）。Gemini 的在 generationConfig 里，见 [gemini]。 */
    fun apply(body: JsonObjectBuilder, config: ModelConfig, maxTokens: Int): Boolean {
        val level = config.reasoning ?: return false
        when (config.provider) {
            Provider.OPENAI -> body.put("reasoning_effort", level.effort)
            Provider.RESPONSES -> body.putJsonObject("reasoning") { put("effort", level.effort) }
            Provider.CLAUDE -> claudeBudget(level, maxTokens)?.let { budget ->
                body.putJsonObject("thinking") { put("type", "enabled"); put("budget_tokens", budget) }
                return true
            }
            Provider.GEMINI -> Unit
        }
        return false
    }

    fun gemini(generation: JsonObjectBuilder, config: ModelConfig) {
        val level = config.reasoning ?: return
        if (config.provider == Provider.GEMINI) generation.putJsonObject("thinkingConfig") { put("thinkingBudget", level.gemini) }
    }

    /** Claude 的思考预算至少 1024，且必须小于 max_tokens；最大输出太小时不开。 */
    fun claudeBudget(level: Reasoning, maxTokens: Int): Int? = (maxTokens * level.share).toInt().coerceAtLeast(1024).takeIf { it < maxTokens }
}

/** 上下文长度：和 SillyTavern 一样，超出（上下文 − 最大输出）时从最早的聊天记录删起；系统条目和最后两条不删。 */
object ContextWindow {
    fun fit(prompt: Prompt, config: ModelConfig, maxTokens: Int): Prompt {
        if (config.contextSize <= 0) return prompt
        val budget = config.contextSize - maxTokens
        val messages = prompt.messages.toMutableList()
        var total = WorldBook.estimateTokens(prompt.system) + messages.sumOf { WorldBook.estimateTokens(it.text) }
        while (total > budget) {
            val index = messages.indices.firstOrNull { it < messages.size - 2 && messages[it].role != "system" } ?: break
            total -= WorldBook.estimateTokens(messages.removeAt(index).text)
        }
        return if (messages.size == prompt.messages.size) prompt else prompt.copy(messages = messages)
    }

    /**
     * 没填上下文长度时按模型名猜常见值（取各系列偏小的那档），猜不出返回 0。只用来决定「放不放得下」，不拿它裁聊天记录。
     * 名字可能带中转站前缀或日期后缀（如 deepseek-v4.1-flash-1017），按包含匹配。
     */
    fun guess(model: String): Int {
        val name = model.lowercase()
        return GUESSES.firstOrNull { (keys, _) -> keys.any { it in name } }?.second ?: 0
    }

    private val GUESSES = listOf(
        listOf("gemini") to 1_000_000,
        listOf("claude") to 200_000,
        listOf("gpt-5", "gpt-4.1") to 200_000,
        listOf("gpt-4o", "deepseek", "qwen", "glm", "kimi", "moonshot", "grok", "mistral", "llama-3", "llama3", "mimo", "doubao") to 128_000,
    )
}
