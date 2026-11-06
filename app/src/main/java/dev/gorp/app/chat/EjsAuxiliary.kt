package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.template.TemplateRenderer
import dev.gorp.app.template.TemplateVariables
import kotlinx.coroutines.CancellationException

/**
 * 辅助阶段（构思、评审、填表、总结）和查书工具里的 EJS。
 *
 * 和正文走同一个 [TemplateRenderer] 和 [PromptBuilder.job]：模板只产出文本，
 * [dev.gorp.app.template.TemplateResult.variables] 一律丢弃 —— 沙箱里的 setvar 只改这次任务自己的副本，
 * 不写楼层变量、不写全局变量；下一次辅助阶段仍然从上一楼的变量快照起算。
 * [dev.gorp.app.template.TemplateResult.activated]（activewi）只用来**只读地**把被拉进来的条目给辅助阶段看（[stage]），
 * 不改正文的激活状态。这是有意的降级：辅助阶段只读，不能像正文那样把模板副作用结算下来。
 *
 * 渲染失败（沙箱报错、条目自己报错、输出里还带着 EJS）时按 [plain] 降级，绝不把 `<% ... %>` 源码交给模型；
 * 失败原因由调用方记日志。
 */
object EjsAuxiliary {
    /** 查书工具读到一条降级后什么也不剩的条目时给模型的占位（辅助阶段直接跳过，不注入）。 */
    const val OMITTED = "（模板渲染失败，这段内容暂时无法读取）"

    /** 辅助阶段跑模板时告诉模板的 runType：不是正文生成，也不是显示渲染（不跑 RENDER 钩子）。 */
    const val RUN_TYPE = "preparation"

    /** 人物卡字段在 [stage] 里的编号（条目是 "wi:序号"，activewi 拉进来的是 "act:序号"）。 */
    private const val CARD = "card"

    /**
     * [texts] 的键是调用方自己的编号（辅助阶段是 "wi:序号"），返回同一组编号对应的文本。
     * [failed] 是渲染失败、按 [plain] 降级的编号；[activated] 是模板 activewi 的条目 uid（只读参考）。
     */
    class Rendered(
        val texts: Map<String, String>,
        val errors: List<String>,
        val failed: Set<String> = emptySet(),
        val activated: List<Int> = emptyList(),
    ) {
        /** 查书工具用：降级后什么也不剩的给 [OMITTED] 占位，模板本来就渲染成空的保持空。 */
        fun forTool(): Map<String, String> = texts.mapValues { (id, text) -> if (id in failed && text.isBlank()) OMITTED else text }
    }

    private val TAG = Regex("<%[\\s\\S]*?%>")
    private const val OPEN = "<%"
    /** 控制流：花括号或 JS 的流程关键字。这类标签去掉后剩下的静态文字会把各个分支拼在一起，前后矛盾。 */
    private val FLOW = Regex("[\\{\\}]|\\b(if|else|for|while|do|switch|case|try|catch|finally|function|return)\\b|=>")

    private val OUTPUT = setOf('=', '-', '#')

    fun hasEjs(text: String) = text.contains(OPEN)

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
        val pending = texts.filterValues(::hasEjs)
        if (pending.isEmpty()) return Rendered(texts, emptyList())
        if (templates == null) return degrade(texts, pending.keys, pending.keys.map { "$it：没有模板沙箱，按静态文字降级" })
        val job = PromptBuilder.job(card, userName, history, variables, pending, chatId, runType = RUN_TYPE)
        val result = try {
            templates.render(job)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return degrade(texts, pending.keys, listOf("模板沙箱出错：${e.message ?: e.javaClass.simpleName}"))
        }
        val errors = result.errors.toMutableList()
        val failed = mutableSetOf<String>()
        val rendered = LinkedHashMap<String, String>()
        for ((id, text) in texts) {
            // 没交给沙箱的（本来就不含 EJS）原样留着，不能要求它也有渲染结果。
            if (id !in pending) { rendered[id] = text; continue }
            val out = result.outputs[id]
            rendered[id] = when {
                out == null -> {
                    errors += "$id：没有渲染结果"
                    failed += id
                    plain(text)
                }
                // 条目自己报错时运行时会把原文（含 EJS）当结果交回来，这里必须再兜一层。
                hasEjs(out) -> {
                    errors += "$id：渲染失败，按静态文字降级"
                    failed += id
                    plain(out)
                }
                else -> out
            }
        }
        return Rendered(rendered, errors, failed, result.activated)
    }

    /** 辅助阶段的上下文文本：[cardText] 人物卡字段，[entryTexts] 条目（含 [activated]），[activated] 是 activewi 只读拉进来的条目。 */
    class Staged(val cardText: String, val entryTexts: Map<WorldEntry, String>, val activated: List<WorldEntry>, val errors: List<String>)

    /**
     * 渲染辅助阶段要用的人物卡字段和 [entries]。模板 activewi 了不在 [entries] 里的条目时，再渲染一次那些条目、
     * 追加进 [Staged.activated]（交给 [Stages.context] 放进「本轮世界书」）——只读：不改正文激活，不回写变量；
     * 只追一层，被拉进来的条目自己再 activewi 的不管。没有激活就不多跑沙箱。
     */
    suspend fun stage(
        card: CharacterCard,
        userName: String,
        history: List<Turn>,
        variables: TemplateVariables,
        chatId: String,
        templates: TemplateRenderer?,
        macros: Macros,
        entries: List<WorldEntry>,
    ): Staged {
        val texts = LinkedHashMap<String, String>()
        texts[CARD] = macros.render(listOf(card.description, card.personality, card.scenario).filter(String::isNotBlank).joinToString("\n"))
        entries.forEachIndexed { index, entry -> texts["wi:$index"] = macros.render(WorldBook.content(entry)) }
        val first = render(card, userName, history, variables, chatId, templates, texts)
        val errors = first.errors.toMutableList()
        // 渲染成空串的条目也要留在表里：Stages 看到它就不会拿原文兜底（否则 EJS 压掉的内容会漏出来）。
        val entryTexts = LinkedHashMap<WorldEntry, String>()
        entries.forEachIndexed { index, entry -> first.texts["wi:$index"]?.let { entryTexts[entry] = it } }
        val book = card.book
        val present = book?.let { current -> entries.map { WorldBook.uid(current, it) }.toSet() }.orEmpty()
        val extra = if (book == null || first.activated.isEmpty()) emptyList() else first.activated.distinct().filter { it !in present }.mapNotNull { uid ->
            book.entries.firstOrNull { it.enabled && WorldBook.uid(book, it) == uid }
        }
        if (extra.isNotEmpty()) {
            val more = render(
                card, userName, history, variables, chatId, templates,
                extra.withIndex().associate { (index, entry) -> "act:$index" to macros.render(WorldBook.content(entry)) },
            )
            errors += more.errors
            extra.forEachIndexed { index, entry -> more.texts["act:$index"]?.let { entryTexts[entry] = it } }
        }
        return Staged(first.texts[CARD].orEmpty(), entryTexts, extra, errors)
    }

    private fun degrade(texts: Map<String, String>, pending: Set<String>, errors: List<String>): Rendered =
        Rendered(texts.mapValues { (_, text) -> plain(text) }, errors, pending)

    /**
     * 渲染不了时的静态降级，宁可少一段设定，也不把源码交给模型，也不给前后矛盾的内容：
     * - 只有输出标签（`<%= %>` / `<%- %>`）和注释（`<%# %>`）时，去掉标签、保留静态文字；
     * - 带控制流（标签里有花括号、if / for 等）或有未闭合标签时，各分支的静态文字拼在一起会自相矛盾，整条返回空串（不注入）。
     */
    fun plain(text: String): String {
        if (!hasEjs(text)) return text
        val stripped = TAG.replace(text, "")
        if (hasEjs(stripped)) return ""
        // 输出标签（= / -）和注释（#）只是一个值，去掉不影响前后文；其余都是脚本，带控制流就整条不要。
        val flow = TAG.findAll(text).any { tag ->
            val body = tag.value.removePrefix(OPEN).removeSuffix("%>").removePrefix("_")
            body.firstOrNull() !in OUTPUT && FLOW.containsMatchIn(body)
        }
        if (flow) return ""
        return stripped.trim()
    }
}
