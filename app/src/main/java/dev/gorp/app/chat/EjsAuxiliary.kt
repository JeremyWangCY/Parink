package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.template.TemplateRenderer
import dev.gorp.app.template.TemplateVariables
import kotlinx.coroutines.CancellationException

/**
 * 辅助阶段（构思、评审、填表、总结）和查书工具里的 EJS。
 *
 * 和正文走同一个 [TemplateRenderer] 和 [PromptBuilder.job]：模板只产出文本，
 * [dev.gorp.app.template.TemplateResult.variables] 和 [dev.gorp.app.template.TemplateResult.activated]
 * 一律丢弃 —— 沙箱里的 setvar / activewi 只改这次任务自己的副本，不写楼层变量、不写全局变量，
 * 也不改变本轮的条目激活；下一次辅助阶段仍然从上一楼的变量快照起算。这是有意的降级：
 * 辅助阶段只读，不能像正文那样把模板副作用结算下来。
 *
 * 渲染失败（沙箱报错、条目自己报错、输出里还带着 EJS）时降级成去掉 EJS 的静态文字，
 * 绝不把 `<% ... %>` 源码交给模型；失败原因由调用方记日志。
 */
object EjsAuxiliary {
    /** 整条只剩模板、降级后什么也不剩时给模型的占位。 */
    const val OMITTED = "（模板渲染失败，这段内容暂时无法读取）"

    /** 辅助阶段跑模板时告诉模板的 runType：不是正文生成，也不是显示渲染（不跑 RENDER 钩子）。 */
    const val RUN_TYPE = "preparation"

    /** [texts] 的键是调用方自己的编号（辅助阶段是 "wi:序号"），返回同一组编号对应的文本。 */
    class Rendered(val texts: Map<String, String>, val errors: List<String>)

    private val TAG = Regex("<%[\\s\\S]*?%>")
    private const val OPEN = "<%"

    /**
     * 批量渲染一组文本：[texts] 里没有 EJS 的直接原样返回，一个模板都没有时不碰沙箱。
     * [history] 是模板能看到的正文（和这一阶段提示词里的正文一致），[variables] 是当前变量快照。
     */
    suspend fun render(
        card: CharacterCard,
        userName: String,
        history: List<Turn>,
        variables: TemplateVariables,
        chatId: String,
        templates: TemplateRenderer?,
        texts: Map<String, String>,
    ): Rendered {
        if (texts.isEmpty()) return Rendered(texts, emptyList())
        val pending = texts.filterValues { it.contains(OPEN) }
        if (pending.isEmpty()) return Rendered(texts, emptyList())
        if (templates == null) return degrade(texts, pending.keys.map { "$it：没有模板沙箱，按静态文字降级" })
        val job = PromptBuilder.job(card, userName, history, variables, pending, chatId, runType = RUN_TYPE)
        val result = try {
            templates.render(job)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return degrade(texts, listOf("模板沙箱出错：${e.message ?: e.javaClass.simpleName}"))
        }
        val errors = result.errors.toMutableList()
        val rendered = LinkedHashMap<String, String>()
        for ((id, text) in texts) {
            // 没交给沙箱的（本来就不含 EJS）原样留着，不能要求它也有渲染结果。
            if (id !in pending) { rendered[id] = text; continue }
            val out = result.outputs[id]
            rendered[id] = when {
                out == null -> {
                    errors += "$id：没有渲染结果"
                    plain(text)
                }
                // 条目自己报错时运行时会把原文（含 EJS）当结果交回来，这里必须再兜一层。
                out.contains(OPEN) -> {
                    errors += "$id：渲染失败，按静态文字降级"
                    plain(out)
                }
                else -> out
            }
        }
        return Rendered(rendered, errors)
    }

    /** 只渲染一条（查书工具用），渲染不了就降级，绝不返回原始 EJS；失败原因交给 [onErrors] 记日志。 */
    suspend fun renderOne(
        card: CharacterCard,
        userName: String,
        history: List<Turn>,
        variables: TemplateVariables,
        chatId: String,
        templates: TemplateRenderer?,
        id: String,
        text: String,
        onErrors: (List<String>) -> Unit = {},
    ): String {
        val result = render(card, userName, history, variables, chatId, templates, mapOf(id to text))
        onErrors(result.errors)
        return result.texts[id] ?: plain(text)
    }

    private fun degrade(texts: Map<String, String>, errors: List<String>): Rendered =
        Rendered(texts.mapValues { (_, text) -> plain(text) }, errors)

    /** 去掉 EJS 片段；未闭合的从 `<%` 起整段去掉。宁可少一段设定，也不把源码交给模型。 */
    fun plain(text: String): String {
        if (!text.contains(OPEN)) return text
        var out = TAG.replace(text, "")
        val open = out.indexOf(OPEN)
        if (open >= 0) out = out.substring(0, open)
        return out.trim().ifBlank { OMITTED }
    }
}
