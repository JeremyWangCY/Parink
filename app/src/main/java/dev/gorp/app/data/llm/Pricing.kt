package dev.gorp.app.data.llm

/**
 * 粗估费用用的公开价表（美元 / 百万 token：输入、缓存命中、输出），按模型名前缀匹配，认不出的不估。
 * 只是估算：中转站加价、各家折扣和价格变动都不算，界面上标「约」。
 */
object Pricing {
    data class Price(val input: Double, val cached: Double, val output: Double)

    private val table = listOf(
        "deepseek-reasoner" to Price(0.55, 0.14, 2.19),
        "deepseek" to Price(0.27, 0.07, 1.10),
        "claude-opus" to Price(15.0, 1.5, 75.0),
        "claude-sonnet" to Price(3.0, 0.3, 15.0),
        "claude-haiku" to Price(1.0, 0.1, 5.0),
        "gpt-4o-mini" to Price(0.15, 0.075, 0.6),
        "gpt-4o" to Price(2.5, 1.25, 10.0),
        "gpt-4.1-mini" to Price(0.4, 0.1, 1.6),
        "gpt-4.1" to Price(2.0, 0.5, 8.0),
        "gemini-2.5-flash" to Price(0.3, 0.075, 2.5),
        "gemini-2.5-pro" to Price(1.25, 0.31, 10.0),
        "glm" to Price(0.6, 0.11, 2.2),
        "kimi" to Price(0.6, 0.15, 2.5),
        "qwen" to Price(0.4, 0.1, 1.2),
    )

    /** 去掉 "vendor/" 前缀后按最长前缀匹配。 */
    fun of(model: String): Price? {
        val name = model.substringAfterLast('/').lowercase()
        return table.filter { name.startsWith(it.first) }.maxByOrNull { it.first.length }?.second
    }

    fun cost(model: String, usage: Usage): Double? = of(model)?.let { price ->
        val fresh = (usage.input - usage.cached).coerceAtLeast(0)
        (fresh * price.input + usage.cached * price.cached + usage.output * price.output) / 1_000_000
    }
}
