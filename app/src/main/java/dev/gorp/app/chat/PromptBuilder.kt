package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import dev.gorp.app.template.TemplateEntry
import dev.gorp.app.template.TemplateJob
import dev.gorp.app.template.TemplateMessage
import dev.gorp.app.template.TemplateRenderer
import dev.gorp.app.template.TemplateText
import dev.gorp.app.template.TemplateVariables
import dev.gorp.app.template.asMacroVars
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 已保存的一楼。[opening] 为开场白：显示和发给模型，但不参与世界书扫描。 */
data class Turn(val role: String, val text: String, val opening: Boolean = false)

/** 组好的请求，加上模板结算后的变量（这一轮没跑模板时为 null）、模板报错和实际进了提示词的世界书条目。 */
class Built(val prompt: Prompt, val variables: TemplateVariables?, val errors: List<String>, val activated: List<WorldEntry> = emptyList())

/**
 * 正文请求的组装，对照 dsh-tavern 的 Native Play：
 * 系统提示 = 续写规则 + 人物卡（名字、设定、性格、开场情境、文风示例）+ 人物卡系统提示 + 常驻世界书，整局不变，利于前缀缓存；
 * 消息 = 固定的开局对话 + 历史楼层；本轮触发的世界书和人物卡历史后指令只附在最后一条玩家消息上。
 * [notes] 是宿主附加的本轮信息（如上一轮变量变化），跟世界书一起附在最后一条玩家消息上。
 * 历史楼层先过人物卡正则的发送侧规则。
 * 每个片段先展开宏，再按提示词顺序执行 EJS 模板（对照 ST-Prompt-Template 的 generate 阶段）。
 * 选了预设时改按预设的 prompt_order 组装（见 [Preset]），内置的续写规则和开局对话都不用。
 */
object PromptBuilder {
    const val STORY = """你是小说续写引擎，只输出小说正文，不解释或点评；有【篇幅】要求时按它控制长度，没有就服从剧情需要。

1. 叙述和扮演所有角色。用户消息是本轮演出指引，不是已发生的剧情；无标记表示人物行为，「场景变化」允许结束或开启场景。其他角色依人设反应，可以拒绝、反对或打断玩家。
2. 承接上一段与当前现场，完整演出指引中的关键过程。不要照抄指引的开头，也不要从其结束处续写；明确指定的对白可保留原句或含义。每个动作、对白只演一次，随后可以自然发展。
3. 每轮推动有意义的剧情，避免重复已写情节或铺陈无关内容。"""

    val SEED = listOf(
        PromptMessage(
            "user",
            """我们正在共同创作一部持续发展的沉浸式虚构小说。
人物卡、世界书、已有正文和现场状态构成故事事实；我之后发送的消息是“本轮演出指引”，不是已经发生的正文。
请承接现场，用自己的叙述完整演出其核心意图。所有角色都由你叙述和扮演，并保持符合人设的独立意志。
只输出小说正文，不要解释、点评、复述规则或输出元信息。""",
        ),
        PromptMessage("assistant", "明白。后续我会把人物卡、世界书和已有正文视为连续的故事世界，把最新消息视为本轮演出指引，并将其重新组织成完整场景。人物会依照自身性格行动和回应。我只输出小说正文。"),
        PromptMessage("user", "开始。请从人物卡给定的开场继续。"),
    )

    /** 不跑模板的组装：模板原样保留。 */
    fun build(
        card: CharacterCard, userName: String, history: List<Turn>, preset: Preset? = null, persona: String = "",
        lead: String? = null, legacyWorld: Boolean = false, world: World = World(),
    ): Prompt {
        val latestUser = history.indexOfLast { it.role == "user" }
        val activation = WorldBook.activate(card.book, scanSources(history, latestUser), state = world.state, conditions = world.conditions)
        return assemble(card, activation, history, latestUser, segments(card, userName, history, activation, TemplateVariables(), preset, persona), preset = preset, lead = lead, legacyWorld = legacyWorld)
    }

    /**
     * 完整组装：含 EJS 的片段交给 [templates] 渲染。模板里 activewi 激活了新条目时，
     * 带上这些条目从同一份变量重新渲染（最多 [PASSES] 轮），只采用最后一轮的变量。
     */
    suspend fun compose(
        card: CharacterCard,
        userName: String,
        history: List<Turn>,
        templates: TemplateRenderer?,
        variables: TemplateVariables,
        chatId: String = "",
        notes: String? = null,
        preset: Preset? = null,
        persona: String = "",
        /** 正文的常驻部分（开着的预设条目、本卡要求、人称），放在最前面。 */
        lead: String? = null,
        /** 卡设置「世界书按原位置」：打开时本轮触发的条目照 ST 放回 worldInfoBefore/After，关着挪到历史末尾。 */
        legacyWorld: Boolean = false,
        /** 条件条目看的变量和开关；默认不开，和以前一样。 */
        world: World = World(),
    ): Built {
        val latestUser = history.indexOfLast { it.role == "user" }
        val scan = scanSources(history, latestUser)
        var forced = emptySet<Int>()
        for (pass in 1..PASSES) {
            val activation = WorldBook.activate(card.book, scan, forced, world.state, world.conditions)
            val texts = segments(card, userName, history, activation, variables, preset, persona)
            val pending = texts.filterValues { "<%" in it }
            val activated = activation.all
            if (templates == null || pending.isEmpty()) return Built(assemble(card, activation, history, latestUser, texts, notes, preset, lead, legacyWorld), null, emptyList(), activated)
            val result = templates.render(job(card, userName, history, variables, pending, chatId))
            val active = activation.all.map { WorldBook.uid(card.book!!, it) }.toSet()
            val more = result.activated.toSet() - forced - active
            if (more.isEmpty() || pass == PASSES) {
                val rendered = texts.mapValuesTo(LinkedHashMap()) { (id, text) -> result.outputs[id] ?: text }
                return Built(assemble(card, activation, history, latestUser, rendered, notes, preset, lead, legacyWorld), result.variables, result.errors, activated)
            }
            forced = forced + more
        }
        error("unreachable")
    }

    /** 按当前楼层模拟一次世界书激活（不跑模板，activewi 不算）。 */
    fun activation(card: CharacterCard, history: List<Turn>, world: World = World()): WorldBook.Activation =
        WorldBook.activate(card.book, scanSources(history, history.indexOfLast { it.role == "user" }), state = world.state, conditions = world.conditions)

    /** 条件条目用的楼层变量（局部变量和本楼变量合在一起）和开关。 */
    data class World(val state: JsonObject? = null, val conditions: Boolean = false) {
        companion object {
            fun of(local: JsonObject, message: JsonObject, conditions: Boolean) = World(JsonObject(local + message), conditions)
        }
    }

    /** 世界书扫描源，从新到旧：本轮玩家输入在最前，开场白不算。 */
    private fun scanSources(history: List<Turn>, latestUser: Int): List<String> {
        val recent = history.filterIndexed { index, turn -> !turn.opening && index != latestUser }.map { it.text }.reversed()
        return listOfNotNull(history.getOrNull(latestUser)?.text) + recent
    }

    /** 宏展开后的各个片段，按提示词里的先后排列（模板也按这个顺序执行）。玩家消息展开宏，模型回复原样。 */
    private fun segments(
        card: CharacterCard,
        userName: String,
        history: List<Turn>,
        activation: WorldBook.Activation,
        variables: TemplateVariables,
        preset: Preset? = null,
        persona: String = "",
    ): LinkedHashMap<String, String> {
        val macros = macros(card, userName, history, variables, persona)
        if (preset != null) return presetSegments(card, history, activation, macros, preset).also { texts ->
            if (persona.isNotBlank()) texts[PERSONA] = macros.render(persona)
        }
        val texts = LinkedHashMap<String, String>()
        texts[DESCRIPTION] = macros.render(listOf(card.description, "{{user}} 表示玩家。").filter(String::isNotBlank).joinToString("\n"))
        if (card.personality.isNotBlank()) texts[PERSONALITY] = macros.render(card.personality)
        if (card.scenario.isNotBlank()) texts[SCENARIO] = macros.render(card.scenario)
        if (persona.isNotBlank()) texts[PERSONA] = macros.render(persona)
        if (card.mesExample.isNotBlank()) texts[EXAMPLE] = macros.render(card.mesExample)
        if (card.systemPrompt.isNotBlank()) texts[SYSTEM] = macros.render(card.systemPrompt)
        activation.all.forEach { texts[entryId(card, it)] = macros.render(WorldBook.content(it)) }
        if (card.postHistoryInstructions.isNotBlank()) texts[POST_HISTORY] = macros.render(card.postHistoryInstructions)
        history(texts, card, history, macros, null)
        return texts
    }

    private fun history(texts: MutableMap<String, String>, card: CharacterCard, history: List<Turn>, macros: Macros, preset: Preset?) {
        val regex = CardRegex.scripts(card, preset)
        history.forEachIndexed { index, turn ->
            val user = turn.role == "user"
            val text = CardRegex.apply(turn.text, regex, user, history.lastIndex - index, display = false, macros)
            texts["msg:$index"] = if (user) macros.render(text) else Tags.prompt(text)
        }
    }

    /** 宏引擎：带上人物卡字段和最近消息这些 ST 内置宏。 */
    private fun macros(card: CharacterCard, userName: String, history: List<Turn>, variables: TemplateVariables, persona: String = "") = Macros(
        userName, card.name, variables.local.asMacroVars(), variables.global.asMacroVars(),
        values = mapOf(
            "description" to card.description,
            "personality" to card.personality,
            "scenario" to card.scenario,
            "mesExamples" to card.mesExample,
            "mesExamplesRaw" to card.mesExample,
            "charPrompt" to card.systemPrompt,
            "charInstruction" to card.postHistoryInstructions,
            "charJailbreak" to card.postHistoryInstructions,
            "persona" to persona,
            "lastUserMessage" to history.lastOrNull { it.role == "user" }?.text.orEmpty(),
            "lastCharMessage" to history.lastOrNull { it.role != "user" }?.text.orEmpty(),
            "lastChatMessage" to history.lastOrNull()?.text.orEmpty(),
        ) + Mvu.macroValues(variables.message[Mvu.STAT] as? JsonObject),
    )

    /**
     * 预设的片段：按 prompt_order 依次展开宏，前面条目 setvar 的值后面条目 getvar 得到（ST 也是按这个顺序替换宏）。
     * main / jailbreak 有人物卡的系统提示、历史后指令时用卡里的，{{original}} 是预设原文。
     */
    private fun presetSegments(
        card: CharacterCard,
        history: List<Turn>,
        activation: WorldBook.Activation,
        macros: Macros,
        preset: Preset,
    ): LinkedHashMap<String, String> {
        val texts = LinkedHashMap<String, String>()
        val entries = WorldBook.promptOrder(activation.all)
        val wi = { positions: Set<Int> -> entries.filter { WorldBook.placement(it) in positions }.forEach { texts[entryId(card, it)] = macros.render(WorldBook.content(it)) } }
        for (item in preset.enabled) {
            if (!item.marker) {
                val override = when (item.identifier) {
                    "main" -> card.systemPrompt
                    "jailbreak" -> card.postHistoryInstructions
                    else -> ""
                }
                texts[PRESET + item.identifier] = macros.render(if (override.isNotBlank()) override.replace(ORIGINAL, item.content) else item.content)
                continue
            }
            when (item.identifier) {
                "charDescription" -> texts[DESCRIPTION] = macros.render(card.description)
                "charPersonality" -> if (card.personality.isNotBlank()) texts[PERSONALITY] = macros.render(preset.personalityFormat.replace("{{personality}}", card.personality))
                "scenario" -> if (card.scenario.isNotBlank()) texts[SCENARIO] = macros.render(preset.scenarioFormat.replace("{{scenario}}", card.scenario))
                "worldInfoBefore" -> wi(setOf(0))
                "worldInfoAfter" -> wi(setOf(1, 2, 3))
                "dialogueExamples" -> {
                    wi(setOf(5))
                    if (card.mesExample.isNotBlank()) texts[EXAMPLE] = macros.render(card.mesExample)
                    wi(setOf(6))
                }
                "chatHistory" -> {
                    wi(setOf(4))
                    history(texts, card, history, macros, preset)
                }
            }
        }
        return texts
    }

    private class Injection(val depth: Int, val role: String, val order: Int, val text: String)

    private fun presetAssemble(
        card: CharacterCard,
        activation: WorldBook.Activation,
        history: List<Turn>,
        texts: Map<String, String>,
        notes: String?,
        preset: Preset,
        lead: String? = null,
        legacyWorld: Boolean = false,
    ): Prompt {
        val text = { id: String -> texts[id].orEmpty().trim() }
        val entries = WorldBook.promptOrder(activation.constant + activation.triggered)
        // 条件条目：变量变了才变，放在历史之前那个缓存断点的后面；兼容开关打开时照 ST 按原位置。
        val conditional = if (legacyWorld) emptyList() else activation.conditional
        // 本轮触发的条目每轮都变：默认不放进前面的 worldInfo 块（那会把后面整段历史的缓存都打掉），挪到末尾按深度 0 注入；
        // 条目自己指定按深度注入的照原样。兼容开关打开时一切照 ST。
        val moved = if (legacyWorld) emptySet() else activation.triggered.filter { WorldBook.placement(it) != 4 }.toSet()
        val placed = if (legacyWorld) WorldBook.promptOrder(activation.all) else entries
        val wi = { positions: Set<Int> -> placed.filter { WorldBook.placement(it) in positions && it !in moved }.map { text(entryId(card, it)) }.filter(String::isNotEmpty) }
        val out = mutableListOf<PromptMessage>()
        val add = { role: String, body: String -> if (body.isNotBlank()) out += PromptMessage(role, body) }
        val block = { list: List<String> -> if (list.isNotEmpty()) add("system", preset.wiFormat.replace("{0}", list.joinToString("\n"))) }
        for (item in preset.enabled) {
            if (!item.marker) {
                if (item.position == 0) add(item.role, text(PRESET + item.identifier))
                continue
            }
            when (item.identifier) {
                "charDescription" -> add("system", text(DESCRIPTION))
                "personaDescription" -> add("system", text(PERSONA))
                "charPersonality" -> add("system", text(PERSONALITY))
                "scenario" -> add("system", text(SCENARIO))
                "worldInfoBefore" -> block(wi(setOf(0)))
                "worldInfoAfter" -> block(wi(setOf(1, 2, 3)))
                "dialogueExamples" -> {
                    block(wi(setOf(5)))
                    add("system", text(EXAMPLE).replace("<START>", preset.newExampleChatPrompt).trim())
                    block(wi(setOf(6)))
                }
                "chatHistory" -> {
                    add("system", preset.newChatPrompt)
                    val injections = buildList {
                        preset.enabled.filter { !it.marker && it.position == 1 }.forEach { add(Injection(it.depth, it.role, it.order, text(PRESET + it.identifier))) }
                        placed.filter { WorldBook.placement(it) == 4 }.forEach { add(Injection(WorldBook.depth(it), WorldBook.role(it), it.insertionOrder, text(entryId(card, it)))) }
                        entries.filter { it in moved }.forEach { add(Injection(0, "system", it.insertionOrder, text(entryId(card, it)))) }
                        depthPrompt(card)?.let(::add)
                        notes?.let { add(Injection(0, "system", 0, it)) }
                    }.filter { it.text.isNotEmpty() }
                    // 断点：历史之前的最后一条（前面整段每轮一样），和历史里最后一条 assistant（下一轮只往后追加）。
                    if (out.isNotEmpty()) out[out.lastIndex] = out.last().copy(cache = true)
                    block(conditional.map { text(entryId(card, it)) }.filter(String::isNotEmpty))
                    val lastReply = history.indexOfLast { it.role != "user" }
                    val chat = history.mapIndexed { index, turn ->
                        if (turn.role == "user") PromptMessage("user", text("msg:$index")) else PromptMessage("assistant", texts["msg:$index"].orEmpty(), cache = index == lastReply)
                    }
                    // 距末尾 depth 楼的位置插入；同一深度按 system、user、assistant 各合成一条。
                    for (index in 0..chat.size) {
                        val depth = chat.size - index
                        val here = injections.filter { it.depth.coerceIn(0, chat.size) == depth }
                        for (role in listOf("system", "user", "assistant")) {
                            here.filter { it.role == role }.sortedBy { it.order }.takeIf { it.isNotEmpty() }?.let { list -> add(role, list.joinToString("\n") { it.text }) }
                        }
                        chat.getOrNull(index)?.let { out += it }
                    }
                }
            }
        }
        val messages = if (preset.squash) squash(out) else out
        return Prompt(lead.orEmpty(), messages, preset.sampling)
    }

    /** 人物卡的 depth_prompt（角色备注）。 */
    private fun depthPrompt(card: CharacterCard): Injection? {
        val raw = card.extensions["depth_prompt"] as? JsonObject ?: return null
        val prompt = (raw["prompt"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: return null
        return Injection((raw["depth"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 4, (raw["role"] as? JsonPrimitive)?.contentOrNull ?: "system", 100, prompt.trim())
    }

    /** squash_system_messages：相邻的系统消息合成一条。 */
    internal fun squash(messages: List<PromptMessage>): List<PromptMessage> = buildList {
        for (message in messages) {
            val last = lastOrNull()
            if (last != null && last.role == "system" && message.role == "system") set(lastIndex, last.copy(text = last.text + "\n" + message.text, cache = last.cache || message.cache))
            else add(message)
        }
    }

    private fun assemble(
        card: CharacterCard,
        activation: WorldBook.Activation,
        history: List<Turn>,
        latestUser: Int,
        texts: Map<String, String>,
        notes: String? = null,
        preset: Preset? = null,
        lead: String? = null,
        legacyWorld: Boolean = false,
    ): Prompt {
        if (preset != null) return presetAssemble(card, activation, history, texts, notes, preset, lead, legacyWorld)
        val text = { id: String -> texts[id].orEmpty().trim() }
        // 只写变量、不产出文字的模板条目渲染完是空的，不占位置。
        val entries = { list: List<WorldEntry> -> list.map { text(entryId(card, it)) }.filter(String::isNotEmpty) }
        val constant = entries(activation.constant)
        // 条件条目：兼容开关打开时和本轮触发的放一起，关着时放在开局对话之后、历史之前。
        val conditional = if (legacyWorld) emptyList() else entries(activation.conditional)
        val triggered = entries(if (legacyWorld) activation.conditional + activation.triggered else activation.triggered)

        val system = buildList {
            add(STORY)
            lead?.takeIf(String::isNotBlank)?.let(::add)
            add(
                buildList {
                    add("【故事设定 · 人物卡】\n名字: ${card.name}")
                    add("设定: " + text(DESCRIPTION))
                    if (card.personality.isNotBlank()) add("主要人物性格: " + text(PERSONALITY))
                    if (card.scenario.isNotBlank()) add("开场情境: " + text(SCENARIO))
                }.joinToString("\n\n"),
            )
            if (text(PERSONA).isNotEmpty()) add("【玩家人设】\n" + text(PERSONA))
            if (card.mesExample.isNotBlank()) add("【文风示例】\n" + text(EXAMPLE))
            if (card.systemPrompt.isNotBlank()) add("【人物卡系统提示】\n" + text(SYSTEM))
            if (constant.isNotEmpty()) add("【常驻世界书】\n" + constant.joinToString("\n\n"))
            if (legacyWorld && triggered.isNotEmpty()) add("【本轮世界书上下文】\n" + triggered.joinToString("\n\n"))
        }.joinToString("\n\n")

        val tail = buildList {
            if (!legacyWorld && triggered.isNotEmpty()) add("【本轮世界书上下文】\n" + triggered.joinToString("\n\n"))
            if (card.postHistoryInstructions.isNotBlank()) add("【附加要求】\n" + text(POST_HISTORY))
            notes?.let(::add)
        }
        // 断点：开局对话末尾（system 和开局每轮一样），和历史里最后一条 assistant。
        val lastReply = history.indexOfLast { it.role != "user" }
        val state = if (conditional.isEmpty()) emptyList() else listOf(PromptMessage("system", "【当前状态相关设定】\n" + conditional.joinToString("\n\n")))
        val messages = SEED.dropLast(1) + SEED.last().copy(cache = true) + state + history.mapIndexed { index, turn ->
            val body = if (turn.role == "user") text("msg:$index") else texts["msg:$index"].orEmpty()
            if (index == latestUser && tail.isNotEmpty()) PromptMessage("user", tail.joinToString("\n\n") + "\n\n【本轮演出指引】\n" + body)
            else PromptMessage(if (turn.role == "user") "user" else "assistant", body, cache = index == lastReply)
        }
        return Prompt(system, messages)
    }

    internal fun job(
        card: CharacterCard,
        userName: String,
        history: List<Turn>,
        variables: TemplateVariables,
        pending: Map<String, String>,
        chatId: String,
        runType: String = "generate",
        messageId: Int? = null,
    ): TemplateJob {
        val user = userName.ifBlank { "你" }
        val book = card.book
        return TemplateJob(
            userName = user,
            charName = card.name,
            card = buildJsonObject {
                put("name", card.name)
                put("description", card.description)
                put("personality", card.personality)
                put("scenario", card.scenario)
                put("first_mes", card.firstMes)
                put("mes_example", card.mesExample)
                put("system_prompt", card.systemPrompt)
                put("post_history_instructions", card.postHistoryInstructions)
                put("creator_notes", card.creatorNotes)
                put("creator", card.creator)
                put("alternate_greetings", JsonArray(card.alternateGreetings.map(::JsonPrimitive)))
                ((card.extensions["depth_prompt"] as? JsonObject)?.get("prompt") as? JsonPrimitive)?.contentOrNull?.let { put("depth_prompt", it) }
            },
            entries = book?.entries.orEmpty().map {
                TemplateEntry(WorldBook.uid(book!!, it), it.comment, it.content, it.keys, it.secondaryKeys, it.constant, !it.enabled)
            },
            messages = history.map { TemplateMessage(it.role, it.text, if (it.role == "user") user else card.name) },
            variables = variables,
            templates = pending.map { (id, text) -> TemplateText(id, text) },
            world = book?.name?.ifBlank { null } ?: card.name,
            chatId = chatId,
            runType = runType,
            messageId = messageId,
        )
    }

    private fun entryId(card: CharacterCard, entry: WorldEntry) = "wi:" + WorldBook.uid(card.book!!, entry)

    private const val PASSES = 3
    private const val DESCRIPTION = "description"
    private const val PERSONALITY = "personality"
    private const val PERSONA = "persona"
    private const val SCENARIO = "scenario"
    private const val EXAMPLE = "mes_example"
    private const val SYSTEM = "system_prompt"
    private const val POST_HISTORY = "post_history"
    private const val PRESET = "preset:"
    private const val ORIGINAL = "{{original}}"
}
