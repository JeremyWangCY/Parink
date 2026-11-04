package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.Sheets
import dev.gorp.app.data.memory.TableData
import dev.gorp.app.data.story.WritingSkills

/**
 * 正文前后的辅助阶段：构思、填表、总结。每个阶段可以单独选模型和预设：
 * 选了预设就用预设组好的请求（去掉末尾的 assistant 预填）再接一条任务消息；没选就用内置系统提示加一段上下文。
 * 本卡的要求（工作台写的 [CardProfiles.Profile]）附在任务里。
 */
object Stages {
    private const val PLAN = """你是长篇互动小说的剧情策划，只做构思，不写正文。
根据人物卡、世界书、前情和最近的正文，为下一段正文列出相关前情并规划走向。
人物保持独立意志，不替玩家做决定；走向要承接现场，推动有意义的变化。"""

    private const val UPDATE = """你是互动小说的记录员，负责在每段新正文之后更新记录表。
只依据正文里实际发生的事，用 SQL 修改表格；没有变化的表不写。严格遵守每张表的规则和约束。"""

    private const val OPTIONS = """你是互动小说的玩家助手，只负责给玩家出主意，不写正文。
候选行动要符合玩家角色此刻的处境和已知信息，不能凭空获得能力或情报。"""

    private const val SUMMARY = """你是互动小说的记录员，负责把一段已经发生的剧情压缩成可供后续写作参考的纪要。
保留事件因果、人物关系和状态的变化、悬而未决的伏笔，以及关键对白的要义；不评价，不推测后续。"""

    /** 内置提示词用的上下文：人物卡、本轮世界书、最近原文。 */
    fun context(card: CharacterCard, macros: Macros, entries: List<WorldEntry>, turns: List<Turn>, userName: String): String = buildList {
        add("【人物卡：${card.name}】\n" + macros.render(listOf(card.description, card.personality, card.scenario).filter(String::isNotBlank).joinToString("\n")))
        if (entries.isNotEmpty()) add("【世界书】\n" + entries.joinToString("\n\n") { macros.render(WorldBook.content(it)) })
        if (turns.isNotEmpty()) add("【最近的正文】\n" + transcript(turns, card.name, userName))
    }.joinToString("\n\n")

    fun transcript(turns: List<Turn>, charName: String, userName: String): String = turns.joinToString("\n\n") { turn ->
        (if (turn.role == "user") "【${userName.ifBlank { "玩家" }}】" else "【${charName}】") + "\n" + if (turn.role == "user") turn.text.trim() else Tags.content(turn.text)
    }

    fun plan(base: Prompt?, context: String, memory: String?, input: String, guidance: String?, tools: Boolean = false, catalog: String? = null): Prompt = stage(
        base, PLAN, context,
        buildString {
            memory?.let { append(it).append("\n\n") }
            append("【任务：构思下一段正文】\n玩家本轮输入：\n").append(input.trim())
            if (tools) append("\n\n上面没有的资料（世界书条目全文、变量、记录表、更早的剧情原文）可以调工具查，够用了就停。")
            catalog?.let { append("\n\n").append(it) }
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
        },
        guidance?.let { "【本卡的构思要求】\n" + it.trim() },
    )

    fun update(base: Prompt?, context: String, sheets: List<Sheet>, data: TableData, story: String, guidance: String?, feedback: String?): Prompt = stage(
        base, UPDATE, context,
        buildString {
            append("【任务：根据新正文更新记录表】\n\n【表格规则】\n").append(Sheets.rules(sheets))
            append("\n\n【当前表格】\n").append(Sheets.forUpdate(sheets, data))
            append("\n\n【新正文】\n").append(story.trim())
            feedback?.let { append("\n\n【上一次提交有误】\n").append(it).append("\n只重新提交出错的语句（已成功的不要重复）。") }
            append("\n\n只输出 SQL（INSERT / UPDATE / DELETE / INSERT OR REPLACE），每条以分号结尾，放在 <tableEdit></tableEdit> 里；没有需要改的就输出空的 <tableEdit></tableEdit>。")
        },
        guidance?.let { "【本卡的填表要求】\n" + it.trim() },
    )

    fun summary(
        base: Prompt?,
        context: String,
        previous: String?,
        story: String,
        sheets: List<Sheet>,
        data: TableData,
        guidance: String?,
    ): Prompt = stage(
        base, SUMMARY, context,
        buildString {
            append("【任务：总结这一段剧情】\n")
            previous?.let { append("\n【上一段纪要】\n").append(it.trim()).append("\n") }
            append("\n【要总结的正文】\n").append(story.trim())
            append("\n\n输出 <summary>300-800 字的纪要</summary>。")
            if (sheets.isNotEmpty()) {
                append("\n\n同时按规则更新下面这些表，SQL 放在 <tableEdit></tableEdit> 里：\n").append(Sheets.rules(sheets))
                append("\n\n【当前表格】\n").append(Sheets.forUpdate(sheets, data))
            }
        },
        guidance?.let { "【本卡的总结要求】\n" + it.trim() },
    )

    /** 正文请求附带的记忆：较早的总结和记录表。 */
    fun memory(summaries: List<MemoryStore.Summary>, sheets: List<Sheet>, data: TableData, recent: String): String? = listOfNotNull(
        summaries.takeLast(MAX_SUMMARIES).takeIf { it.isNotEmpty() }?.joinToString("\n\n") { it.text.trim() }?.let { "【前情纪要】\n$it" },
        Sheets.forStory(sheets, data, recent)?.let { "【记录表】\n$it" },
    ).joinToString("\n\n").ifBlank { null }

    fun planText(reply: String): String? =
        (Regex("""<plan>([\s\S]*?)(?:</plan>|$)""").find(reply)?.groupValues?.get(1) ?: reply).trim().ifBlank { null }

    fun summaryText(reply: String): String? =
        Regex("""<summary>([\s\S]*?)(?:</summary>|$)""").find(reply)?.groupValues?.get(1)?.trim()?.ifBlank { null }
            ?: reply.replace(Regex("""<tableEdit>[\s\S]*?</tableEdit>"""), "").trim().ifBlank { null }

    /** 候选选项：替玩家想几条接下来可以做的事，点一下填进输入框。 */
    fun options(base: Prompt?, context: String, userName: String, script: String? = null): Prompt = stage(
        base, OPTIONS, context,
        (script?.let { "【剧本接下来的原文】\n$it\n\n第一条候选按剧本接下来的情节走（换成玩家角色的行动），其余照常。\n\n" } ?: "") +
            "【任务：给${userName.ifBlank { "玩家" }}列出下一步的候选行动】\n" +
            "给出 4 条方向明显不同的行动，承接最新一段正文里正在发生的事：至少一条推进主线、一条和在场人物互动、一条出人意料。" +
            "每条用玩家的口吻写成一句可以直接发送的话或动作，不超过 30 字，不替其他人物做决定。\n" +
            "只输出 JSON 字符串数组，例如 [\"……\", \"……\"]。",
    )

    fun optionsList(reply: String): List<String> {
        val body = Regex("""\[[\s\S]*]""").find(reply)?.value
        val parsed = body?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as? kotlinx.serialization.json.JsonArray }.getOrNull() }
        val items = parsed?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            ?: reply.lines().map { it.trim().removePrefix("-").replace(Regex("""^\d+[.、)]\s*"""), "").trim() }
        return items.map { it.trim() }.filter { it.isNotEmpty() && it.length <= 120 }.distinct().take(6)
    }

    /** 正文和构思看到的剧本片段。 */
    fun script(name: String, excerpt: String, percent: Int) = "【剧本：$name（进度 $percent%）】\n" +
        "下面是剧本当前进度附近的原文。本轮沿着它把接下来的情节自然地演出来，不照抄原文，不一次演完；" +
        "玩家偏离剧本时尊重玩家的选择，不硬拉回主线，等合适的时机再靠拢。\n<script>\n$excerpt\n</script>"

    /** 写作 Skill：有工具时只给目录，按场景用 read_skill 读全文；没工具时直接给全文。 */
    fun skills(skills: List<WritingSkills.Skill>, tools: Boolean): String? {
        if (skills.isEmpty()) return null
        return if (tools) {
            "【写作 Skills】下面是可用的写作方法简介。本轮场景用得上哪个，就先调 read_skill 读全文再写；用不上就不读。正文里不要提到 Skill。\n" +
                skills.joinToString("\n") { "- ${it.name}：${it.description}" }
        } else {
            "【写作 Skills】按本轮场景取用适合的写作方法，用不上的忽略；正文里不要提到 Skill。\n\n" +
                skills.joinToString("\n\n") { "## ${it.name}\n适用：${it.description}\n${it.body}" }
        }
    }

    fun readSkill(skills: List<WritingSkills.Skill>): Agent.Tool = Agent.tool(
        "read_skill", "读一个写作 Skill 的全文（名字见提示词里的写作 Skills 简介）。",
        mapOf("name" to ("string" to "Skill 名字")),
        describe = { "读 Skill：${(it["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()}" },
    ) { args ->
        val name = (args["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        val skill = skills.firstOrNull { it.name == name } ?: throw IllegalArgumentException("没有这个 Skill，可用的：${skills.joinToString { it.name }}")
        skill.body
    }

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

    fun distilled(reply: String): WritingSkills.Skill {
        val obj = Workbench.parseJson(reply) as? kotlinx.serialization.json.JsonObject ?: throw IllegalArgumentException("要一个 JSON 对象")
        fun text(key: String) = (obj[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
        val skill = WritingSkills.Skill(text("name"), text("description"), text("body"))
        require(skill.name.isNotBlank() && skill.body.isNotBlank()) { "name 和 body 不能为空" }
        return skill
    }

    private const val DISTILL = """你是写作教练，负责从样文里提炼可执行的写作方法，整理成给小说写手看的写作 Skill。
只总结样文里确实体现出来的手法，不自行发明；不评价好坏，不复述剧情。"""

    /**
     * 拼阶段提示词。[fixed] 是每轮都一样的本卡要求：没有预设时放进 system（前缀不变，缓存能命中），
     * 每轮都变的上下文和任务放在最后；有预设时跟任务一起追加在末尾。
     */
    private fun stage(base: Prompt?, system: String, context: String, task: String, fixed: String? = null): Prompt {
        val rules = fixed?.takeIf(String::isNotBlank)
        if (base == null) return Prompt(rules?.let { "$system\n\n$it" } ?: system, listOf(PromptMessage("user", "$context\n\n$task")))
        val messages = base.messages.dropLastWhile { it.role == "assistant" }
        return base.copy(messages = messages + PromptMessage("user", rules?.let { "$it\n\n$task" } ?: task))
    }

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
