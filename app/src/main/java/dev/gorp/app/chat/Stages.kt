package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.Sheets
import dev.gorp.app.data.memory.TableData
import dev.gorp.app.data.story.StagePresets
import kotlinx.serialization.json.JsonObject

/**
 * 正文前后的辅助阶段：构思、评审、填表、总结。每个阶段可以单独选模型，提示词都按同一个顺序拼（前缀稳定，缓存好命中）：
 * system = 基础提示词 → 阶段预设里开着的条目 → 本卡要求 → 这一阶段固定的规则；
 * 消息 = 人物卡和不含 EJS 的常驻世界书（构思再加世界书目录）【断点】→ 最近的正文【断点】→ 含 EJS 的常驻条目、本轮触发的条目和任务。
 * 原则：稳定的在前，每轮可能变的放在历史之后。
 * ST 预设只归正文，这里不用。
 */
object Stages {
    const val PLAN = """你是长篇互动小说的剧情策划，只做构思，不写正文。
根据人物卡、世界书、前情和最近的正文，为下一段正文列出相关前情并规划走向。
人物保持独立意志，不替玩家做决定；走向要承接现场，推动有意义的变化。"""

    const val UPDATE = """你是互动小说的记录员，负责在每段新正文之后更新记录表。
只依据正文里实际发生的事，用 SQL 修改表格；没有变化的表不写。严格遵守每张表的规则和约束。"""

    const val SUMMARY = """你是互动小说的记录员，负责把一段已经发生的剧情压缩成可供后续写作参考的纪要。
保留事件因果、人物关系和状态的变化、悬而未决的伏笔，以及关键对白的要义；不评价，不推测后续。"""

    /**
     * 阶段的上下文，按稳定程度分段：[stable] 人物卡和不含 EJS 的常驻世界书，整局不变；[history] 最近的正文，只往后长；
     * [dynamic] 含 EJS 的常驻条目（渲染结果随变量每轮可能变，进稳定前缀会让缓存失效）；
     * [triggered] 本轮关键词触发（只有构思带）和模板 activewi 只读拉进来的世界书。后两段放在历史之后。
     */
    data class Context(val stable: String, val history: String? = null, val triggered: String? = null, val conditional: String? = null, val dynamic: String? = null)

    /**
     * [entryTexts] 是已经渲染好的条目文本（见 [EjsAuxiliary]），[cardText] 是渲染好的人物卡字段；
     * 没给的部分按宏展开后按 [EjsAuxiliary.plain] 降级（带控制流的整条跳过），不把源码交给模型。
     */
    fun context(
        card: CharacterCard, macros: Macros, constant: List<WorldEntry>, turns: List<Turn>, userName: String, triggered: List<WorldEntry> = emptyList(),
        conditional: List<WorldEntry> = emptyList(), entryTexts: Map<WorldEntry, String> = emptyMap(), cardText: String? = null,
    ): Context {
        // 给了渲染结果就只认它（渲染成空就是空，不能再拿原文兜底，否则会被 EJS 压掉的内容会漏出来）。
        fun entryText(entry: WorldEntry): String? = if (entryTexts.containsKey(entry)) {
            entryTexts[entry]?.takeIf(String::isNotBlank)
        } else {
            EjsAuxiliary.plain(macros.render(WorldBook.content(entry))).takeIf(String::isNotBlank)
        }
        // 按原文（宏展开后）有没有 EJS 分：没有的整局不变，进稳定前缀；有的挪到历史之后。
        val (dynamicEntries, staticEntries) = constant.partition { EjsAuxiliary.hasEjs(macros.render(WorldBook.content(it))) }
        val constantTexts = staticEntries.mapNotNull(::entryText)
        val dynamicTexts = dynamicEntries.mapNotNull(::entryText)
        val triggeredTexts = triggered.mapNotNull(::entryText)
        val conditionalTexts = conditional.mapNotNull(::entryText)
        val cardBody = cardText ?: EjsAuxiliary.plain(macros.render(listOf(card.description, card.personality, card.scenario).filter(String::isNotBlank).joinToString("\n")))
        return Context(
            buildList {
                add("【人物卡：${card.name}】\n" + cardBody)
                if (constantTexts.isNotEmpty()) add("【常驻世界书】\n" + constantTexts.joinToString("\n\n"))
            }.joinToString("\n\n"),
            turns.takeIf { it.isNotEmpty() }?.let { "【最近的正文】\n" + transcript(it, card.name, userName) },
            triggeredTexts.takeIf { it.isNotEmpty() }?.let { "【本轮世界书】\n" + it.joinToString("\n\n") },
            conditionalTexts.takeIf { it.isNotEmpty() }?.let { "【当前状态相关设定】\n" + it.joinToString("\n\n") },
            dynamicTexts.takeIf { it.isNotEmpty() }?.let { "【常驻世界书（随状态变化）】\n" + it.joinToString("\n\n") },
        )
    }

    fun transcript(turns: List<Turn>, charName: String, userName: String): String = turns.joinToString("\n\n") { turn ->
        (if (turn.role == "user") "【${userName.ifBlank { "玩家" }}】" else "【${charName}】") + "\n" + if (turn.role == "user") turn.text.trim() else Tags.content(turn.text)
    }

    /**
     * 构思。唯一能查资料的阶段：[catalog] 是世界书目录（放在断点前，整局不变），[tools] 为 true 时提示可以调工具。
     * [guide] 是本卡的构思要求（每轮一样，进 system）；[notes] 是本轮才有的提示（续接线索、重写要求、插件），跟任务一起放最后。
     */
    fun plan(
        context: Context, memory: String?, input: String, guide: String?, tools: Boolean = false,
        catalog: String? = null, entries: List<StagePresets.Entry> = emptyList(), notes: String? = null, recall: Boolean = false,
    ): Prompt = stage(
        PLAN, entries, guide?.let { "【本卡的构思要求】\n" + it.trim() }, null, context, catalog,
        buildString {
            memory?.let { append(it).append("\n\n") }
            notes?.takeIf(String::isNotBlank)?.let { append(it.trim()).append("\n\n") }
            append("【任务：构思下一段正文】\n玩家本轮输入：\n").append(input.trim())
            if (tools) append("\n\n上面没有的资料（世界书条目全文、变量、记录表、更早的剧情原文）可以调工具查，够用了就停。")
            append(
                """

先从前情、表格和世界书里找出和本轮相关的内容，再规划本轮走向。不写正文。按格式输出：
<plan>
相关前情：
- （人物、地点、物品、伏笔、未完成事件，各一行）
本轮走向：
- （3-6 条要点：发生什么、谁有什么反应、在哪里收住）
注意：
- （需要避免的重复、矛盾或越权）
</plan>""",
            )
            if (recall) append(
                """
<recall>编码索引（理由）, 编码索引（理由）; 名字（理由）, 名字</recall>

<plan> 和 <recall> 两块都要写，<recall> 放在 </plan> 后面，程序只认这个标签。
记忆召回：先看纪要索引和人物等表格的索引，判断本轮牵涉哪些过往事件和人物，写进 <recall>。分号前写纪要的编码索引，分号后写人物、地点、物品等表格行的名字或别名（就是表格索引里那一列的写法），每项括号里写一句为什么相关。
【记录表】里已经给出全文的行，本轮用得上也照样写进来；只写本轮真用得上的，几条都行，确实没有就写空的 <recall></recall>。召回的条目程序会把全文交给正文，「相关前情」里写条目名和要点就行，不用抄全文。""",
            )
        },
    )

    /**
     * [checks] 是卡设置的检定开关：有建议表时按它注入候选行动的条数和检定分配（[Checks.rules]），开关一改下一轮就变。
     * [round] 是开场白之后的第几轮（0 表示不知道）：表规则里「首轮」「开局」这类按轮次的要求靠它才知道这一轮该不该照做。
     * [stat] 是这一楼结算后的变量快照，MVU 卡才给：填表和结算看同一份状态，表里的数和变量不会是两套。
     */
    fun update(
        context: Context, sheets: List<Sheet>, data: TableData, story: String, guide: String?, feedback: String?,
        entries: List<StagePresets.Entry> = emptyList(), checks: Boolean = false, round: Int = 0,
        stat: JsonObject? = null,
    ): Prompt = stage(
        UPDATE, entries, guide?.let { "【本卡的填表要求】\n" + it.trim() },
        buildString {
            append("【表格规则】\n").append(Sheets.rules(sheets, data))
            sheets.firstOrNull { DiceTables.kindOf(it) == DiceTables.Kind.CHECK }?.let { append("\n\n").append(Checks.rules(it, checks)) }
            append("\n\n只输出 SQL（INSERT / UPDATE / DELETE / INSERT OR REPLACE），每条以分号结尾，放在 <tableEdit></tableEdit> 里；没有需要改的就输出空的 <tableEdit></tableEdit>。")
        },
        context, null,
        buildString {
            append("【任务：根据新正文更新记录表】\n")
            roundNote(round)?.let { append(it).append('\n') }
            append("\n【当前表格】\n").append(Sheets.forUpdate(sheets, data))
            // 变量和记录表常常是同一份状态的两份投影（体力既在变量里又在状态表里）：不看变量就只能从表里猜，两边容易对不上。
            stat?.takeIf { it.isNotEmpty() }?.let { append("\n\n【当前变量】\n").append(Mvu.withoutMeta(it)) }
            append("\n\n【新正文】\n").append(story.trim())
            feedback?.let { append("\n\n【上一次提交有误】\n").append(it).append("\n只重新提交出错的语句（已成功的不要重复）。") }
        },
    )

    /** 填表时告诉模型这是第几轮；第一轮额外点明表规则里写给首轮 / 开局的要求这一轮要照做。 */
    fun roundNote(round: Int): String? = when {
        round <= 0 -> null
        round == 1 -> "【本轮】开场白之后的第 1 轮（首轮）：表格规则里写给「首轮」「开局」「第一轮」的要求，这一轮要照做。"
        else -> "【本轮】开场白之后的第 $round 轮。"
    }

    fun summary(
        context: Context,
        previous: String?,
        story: String,
        sheets: List<Sheet>,
        data: TableData,
        guide: String?,
        entries: List<StagePresets.Entry> = emptyList(),
    ): Prompt = stage(
        SUMMARY, entries, guide?.let { "【本卡的总结要求】\n" + it.trim() },
        buildString {
            append("输出 <summary>300-800 字的纪要</summary>。")
            if (sheets.isNotEmpty()) append("\n\n同时按规则更新下面这些表，SQL 放在 <tableEdit></tableEdit> 里：\n").append(Sheets.rules(sheets, data))
        },
        context, null,
        buildString {
            append("【任务：总结这一段剧情】\n")
            previous?.let { append("\n【上一段纪要】\n").append(it.trim()).append("\n") }
            append("\n【要总结的正文】\n").append(story.trim())
            if (sheets.isNotEmpty()) append("\n\n【当前表格】\n").append(Sheets.forUpdate(sheets, data))
        },
    )

    /**
     * 构思和正文附带的记忆：较早的总结和记录表（[TableLights]）。表格的蓝灯全给，绿灯只给关键词出现在 [scan] 里的；
     * [recalled] 是构思召回、另起一段注入的行（[Recall.note]），这里跳过，免得同一行出现两次。
     * 放在历史之后（本轮信息里）：表格每轮都可能被填表改，进稳定前缀会让缓存每轮失效。
     */
    fun memory(summaries: List<MemoryStore.Summary>, tables: List<TableLights.Entry>, scan: String, recalled: Set<String> = emptySet()): String? = listOfNotNull(
        summaries.takeLast(MAX_SUMMARIES).takeIf { it.isNotEmpty() }?.joinToString("\n\n") { it.text.trim() }?.let { "【前情纪要】\n$it" },
        TableLights.render(TableLights.active(tables, scan).filter { it.id !in recalled })?.let { "【记录表】\n$it" },
    ).joinToString("\n\n").ifBlank { null }

    /** 构思的结果：[text] 是给正文看的构思（去掉了 `<recall>`），[recall] 是 `<recall>` 里的原文，[raw] 是构思回复原文（落盘给楼层菜单看）。 */
    data class Planned(val text: String, val recall: String?, val raw: String = "")

    fun planned(reply: String): Planned? = planText(reply)?.let { text -> Recall.strip(text).ifBlank { null }?.let { Planned(it, Recall.tag(reply), reply) } }

    fun planText(reply: String): String? =
        (Regex("""<plan>([\s\S]*?)(?:</plan>|$)""").find(reply)?.groupValues?.get(1) ?: reply).trim().ifBlank { null }

    fun summaryText(reply: String): String? =
        Regex("""<summary>([\s\S]*?)(?:</summary>|$)""").find(reply)?.groupValues?.get(1)?.trim()?.ifBlank { null }
            ?: reply.replace(Regex("""<tableEdit>[\s\S]*?</tableEdit>"""), "").trim().ifBlank { null }

    /** 正文和构思看到的剧本片段。 */
    fun script(name: String, excerpt: String, percent: Int) = "【剧本：$name（进度 $percent%）】\n" +
        "下面是剧本当前进度附近的原文。本轮沿着它把接下来的情节自然地演出来，不照抄原文，不一次演完；" +
        "玩家偏离剧本时尊重玩家的选择，不硬拉回主线，等合适的时机再靠拢。\n<script>\n$excerpt\n</script>"

    /** 文风提炼：读样文，整理成一份写作 Skill。 */
    fun distill(sample: String, request: String?) = Prompt(
        DISTILL,
        listOf(
            PromptMessage(
                "user",
                buildString {
                    request?.takeIf(String::isNotBlank)?.let { append("【要求】\n").append(it.trim()).append("\n\n") }
                    append("【样文】\n").append(sample.trim())
                    append(
                        "\n\n只输出 JSON：{\"name\":\"简短的名字\",\"description\":\"什么场景用、什么场景不用（一两句）\",\"body\":\"完整的写作方法\"}。" +
                            "body 写清适用场景、不适用场景、具体的写法规则（句式、节奏、视角、描写重点、对白处理、用词倾向）和一两个短例子；例子自己写，不要整段照抄样文。",
                    )
                },
            ),
        ),
    )

    fun distilled(reply: String): StagePresets.Entry {
        val obj = Workbench.parseJson(reply) as? kotlinx.serialization.json.JsonObject ?: throw IllegalArgumentException("要一个 JSON 对象")
        fun text(key: String) = (obj[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
        val skill = StagePresets.Entry(text("name"), text("description"), text("body"))
        require(skill.name.isNotBlank() && skill.body.isNotBlank()) { "name 和 body 不能为空" }
        return skill
    }

    private const val DISTILL = """你是写作教练，负责从样文里提炼可执行的写作方法，整理成给小说写手看的写作 Skill。
只总结样文里确实体现出来的手法，不自行发明；不评价好坏，不复述剧情。"""

    /**
     * 拼阶段提示词：system = [system] + 开着的条目 + [guide]（本卡要求）+ [rules]（这一阶段每轮一样的规则）；
     * 消息依次是稳定部分（加 [catalog]）、历史、含 EJS 的常驻条目、本轮触发的条目和任务。前两条打缓存断点。
     */
    fun stage(system: String, entries: List<StagePresets.Entry>, guide: String?, rules: String?, context: Context, catalog: String?, task: String): Prompt = Prompt(
        listOfNotNull(system, StagePresets.block(entries), guide?.takeIf(String::isNotBlank), rules?.takeIf(String::isNotBlank)).joinToString("\n\n"),
        listOfNotNull(
            PromptMessage("user", listOfNotNull(context.stable, catalog?.takeIf(String::isNotBlank)).joinToString("\n\n"), cache = true),
            // 条件条目变量变了才变：在稳定部分之后、历史之前。
            context.conditional?.let { PromptMessage("user", it) },
            context.history?.let { PromptMessage("user", it, cache = true) },
            PromptMessage("user", listOfNotNull(context.dynamic, context.triggered, task).joinToString("\n\n")),
        ),
    )

    const val MAX_SUMMARIES = 30

    /**
     * 一轮最多带这么多字符的原文（约两万多汉字）。窗口按「轮」算，而一轮可以写很长：
     * 长跑的对话里单轮上万字很常见，只按轮数裁的话一次请求就可能几十万字符，
     * 既顶爆上下文（直接 400），又白烧钱。超了就从最早那轮开始丢，至少留最后一轮；
     * 丢掉的部分由前情纪要和记录表补。
     */
    const val PROMPT_CHARS = 48_000

    /** 从最早处裁到 [budget] 字符以内，返回留下的轮次和丢掉的前缀轮数。 */
    fun fitBudget(turns: List<Turn>, budget: Int = PROMPT_CHARS): Pair<List<Turn>, Int> {
        var total = 0
        for (turn in turns) total += turn.text.length
        if (total <= budget) return turns to 0
        var drop = 0
        while (drop < turns.size - 1 && total > budget) {
            total -= turns[drop].text.length
            drop++
        }
        return turns.drop(drop) to drop
    }
}
