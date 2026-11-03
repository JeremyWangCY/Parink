package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.template.TemplateRenderer
import dev.gorp.app.template.TemplateVariables

/**
 * 显示渲染，对照 ST-Prompt-Template 的 render 阶段：楼层里的模板在显示前执行，
 * 前后拼上 [RENDER:BEFORE/AFTER] 条目的输出。变量只读：这里写的变量不保存（相当于上游的 dry run）。
 */
object MessageRenderer {
    /** 只渲染最近这么多楼，和上游 depth_limit 一个意思，免得长对话每次都跑一遍。 */
    const val DEPTH = 20

    fun needed(card: CharacterCard, text: String) = "<%" in text || WorldBook.hasRenderHooks(card.book)

    suspend fun render(
        card: CharacterCard,
        userName: String,
        history: List<Turn>,
        index: Int,
        templates: TemplateRenderer,
        variables: TemplateVariables,
        chatId: String = "",
    ): String? {
        val job = PromptBuilder.job(card, userName, history, variables, mapOf(ID to history[index].text), chatId, "render", index)
        return templates.render(job).outputs[ID]
    }

    private const val ID = "message"
}
