package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.HelperEntries
import dev.gorp.app.data.card.Worldbooks
import dev.gorp.app.data.llm.LlmClient
import dev.gorp.app.data.llm.ModelSettings
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import dev.gorp.app.template.FloorVariables
import dev.gorp.app.template.GlobalVariables
import dev.gorp.app.template.TemplateRenderer
import dev.gorp.app.template.TemplateVariables
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * 卡片脚本 `AcuDice.*` 的闸门：骰子插件关着时明确回 `{"error": ...}`，页面（`assets/frame/acu-dice.js`）把它包成
 * rejected Promise——关掉之后不能真掷出骰子，也不会抛未捕获异常；开着才落到 [DiceCalls]。
 *
 * 单独一个类是为了能在 JVM 单测里直接测这条路由：[FrameCalls] 要 [ChatEngine]，单测里造不出来。
 */
class DiceBridge(private val dice: DiceService, private val enabled: () -> Boolean = { true }) {
    /** 方法名是不是骰子的（前缀大小写不敏感，和旧口径一致）。 */
    fun handles(method: String): Boolean = method.startsWith(PREFIX, ignoreCase = true)

    /**
     * 处理一次卡片脚本的骰子调用。[world] 只在开着时读（关着时不碰记录表、不掷骰、不写流水）。
     * 关着时返回 `{"error":"骰子插件未启用…"}`，这是页面唯一会当成"宿主拒绝"的对象。
     */
    suspend fun call(chatId: String, method: String, args: JsonObject, world: suspend () -> DiceTables.World): JsonElement {
        if (!enabled()) return buildJsonObject { put("error", DISABLED) }
        return DiceCalls(dice).call(chatId, DiceCalls.methodOf(method), args, world())
    }

    companion object {
        const val PREFIX = "AcuDice."

        /** 插件关着时页面收到的错误原文。 */
        const val DISABLED = "骰子插件未启用，请先在设置 → 插件里打开"
    }
}

/**
 * 卡片页面向宿主发起的异步调用（TavernHelper 的 generate / generateRaw、变量和世界书读写），对照 JS-Slash-Runner。
 * 生成只返回文本，不落楼层；世界书写入立即生效，下一轮提示词就用新的条目。
 * `AcuDice` 前缀的是骰子家的接口（`assets/frame/acu-dice.js` 转发过来）：参数和结果都在这里换成宿主的样子，
 * 掷骰规则全在 [Dice]，页面里不掷骰；插件关着时由 [DiceBridge] 拒绝，见 [diceEnabled]。
 */
class FrameCalls(
    private val engine: ChatEngine,
    private val books: Worldbooks,
    private val settings: ModelSettings,
    private val client: LlmClient,
    private val templates: TemplateRenderer,
    private val globals: GlobalVariables,
    private val dice: DiceService = DiceService(),
    /** 骰子插件开没开（[dev.gorp.app.plugin.PluginStore.isEnabled]）；默认开着是给老调用和测试用的。 */
    private val diceEnabled: () -> Boolean = { true },
) {
    /** 卡片脚本的骰子入口：关着时只回一行错误，不读表、不掷骰。 */
    private val diceBridge = DiceBridge(dice, diceEnabled)

    suspend fun call(chatId: String, method: String, args: JsonObject): JsonElement {
        val chat = engine.chat(chatId) ?: error("对话不存在")
        // 卡片里的 `AcuDice.xxx()`（由 assets/frame/acu-dice.js 转发过来）在宿主算，规则都在 [Dice] 里。
        if (diceBridge.handles(method)) {
            return diceBridge.call(chatId, method, args) { diceWorld(chatId, chat.cardId) }
        }
        val cardId = chat.cardId
        return when (method) {
            "generate" -> JsonPrimitive(generate(chatId, cardId, args["config"] as? JsonObject ?: JsonObject(emptyMap()), raw = false))
            "generateRaw" -> JsonPrimitive(generate(chatId, cardId, args["config"] as? JsonObject ?: JsonObject(emptyMap()), raw = true))
            "replaceVariables" -> {
                val value = args["value"] as? JsonObject ?: JsonObject(emptyMap())
                engine.setVariables(chatId, args.text("type") ?: "chat", (args["message_id"] as? JsonPrimitive)?.intOrNull, value)
                JsonNull
            }
            "getWorldbook" -> HelperEntries.toHelper(entries(cardId, args.name()) ?: error("世界书「${args.name()}」不存在"))
            "replaceWorldbook" -> {
                val name = args.name()
                val previous = entries(cardId, name) ?: error("世界书「$name」不存在")
                write(name, HelperEntries.fromHelper(args["entries"] as? JsonArray ?: JsonArray(emptyList()), previous))
            }
            "createWorldbook" -> {
                val name = args.name()
                if (entries(cardId, name) != null) JsonPrimitive(false)
                else { write(name, HelperEntries.fromHelper(args["entries"] as? JsonArray ?: JsonArray(emptyList()), JsonArray(emptyList()))); JsonPrimitive(true) }
            }
            "deleteWorldbook" -> JsonPrimitive(withContext(Dispatchers.IO) { books.delete(args.name()) }.also { engine.forgetCards() })
            "rebindCharWorldbooks" -> {
                val primary = (args["primary"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                val additional = (args["additional"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.ifBlank { null } }
                withContext(Dispatchers.IO) { books.bind(cardId, Worldbooks.Binding(primary, additional.distinct())) }
                engine.forgetCards()
                JsonNull
            }
            // 只读：卡由工作台改造，脚本（如创意工坊）只能看，写卡、写正则、写脚本库的接口在页面里直接拒绝。
            "getCharacter" -> engine.rawCard(cardId).raw
            "getTavernRegexes" -> JsonArray(
                (engine.card(cardId).extensions["regex_scripts"] as? JsonArray).orEmpty().mapIndexedNotNull { index, item -> (item as? JsonObject)?.let { helperRegex(it, index) } },
            )
            "getScriptTrees" -> engine.rawCard(cardId).extensions["tavern_helper"].let { helper ->
                ((helper as? JsonObject)?.get("scripts") as? JsonArray) ?: JsonArray(emptyList())
            }
            "loadWorldInfo" -> {
                val list = entries(cardId, args.name()) ?: return JsonNull
                JsonObject(mapOf("entries" to JsonObject(list.mapIndexed { index, entry -> ((entry as? JsonObject)?.get("uid")?.let { (it as? JsonPrimitive)?.contentOrNull } ?: index.toString()) to entry }.toMap())))
            }
            else -> error("不支持的接口：$method")
        }
    }

    /**
     * 卡片脚本看到的一局：这局最新的记录表（和正文填表同一份）+ 这一楼的 MVU 变量。
     * 骰子的属性、检定建议和行动选项都从这份里读，脚本层不另找数据源。
     */
    private suspend fun diceWorld(chatId: String, cardId: String): DiceTables.World {
        val stat = runCatching { stat(chatId) }.getOrNull()
        return runCatching {
            withContext(Dispatchers.IO) { DiceTables.world(engine.sheets(cardId), engine.latestTables(chatId), stat) }
        }.getOrElse { DiceTables.world(emptyList(), emptyMap(), stat) }
    }

    /** 这一楼的 MVU 变量（stat_data）；没有变量时是 null，查属性会明确失败。 */
    private suspend fun stat(chatId: String): JsonObject? = runCatching {
        val history = engine.history(chatId)
        FloorVariables.decode(history.lastOrNull { it.variables != null }?.variables).message[Mvu.STAT] as? JsonObject
    }.getOrNull()

    private suspend fun entries(cardId: String, name: String) = engine.bookEntries(cardId, engine.rawCard(cardId), name)

    private suspend fun write(name: String, entries: JsonArray): JsonElement {
        withContext(Dispatchers.IO) { books.write(name, entries) }
        engine.forgetCards()
        return HelperEntries.toHelper(entries)
    }

    /**
     * generate 走正文的组装（人物卡、世界书、历史楼层、EJS），本轮输入是 user_input；
     * generateRaw 按 ordered_prompts 逐段拼，内置段可被 overrides 替换。两者都认 max_chat_history 和 injects。
     */
    private suspend fun generate(chatId: String, cardId: String, config: JsonObject, raw: Boolean): String {
        val model = engine.writer(cardId)
        check(model.ready) { "先在设置里填好模型和 API Key" }
        val card = engine.chatCard(chatId, cardId)
        val history = engine.history(chatId)
        val turns = history.map(ChatEngine::turn).let { all ->
            when (val limit = (config["max_chat_history"] as? JsonPrimitive)?.intOrNull) {
                null -> all
                else -> all.takeLast(limit.coerceAtLeast(0))
            }
        }
        val input = config.text("user_input")
        val prompt = if (raw) {
            rawPrompt(card, settings.userName.value, turns, input, config)
        } else {
            val floor = FloorVariables.decode(history.lastOrNull { it.variables != null }?.variables)
            val all = if (input.isNullOrBlank()) turns else turns + Turn("user", input)
            withContext(Dispatchers.Default) {
                PromptBuilder.compose(card, settings.userName.value, all, templates, TemplateVariables(globals.load(), floor.local, floor.message), chatId, preset = engine.preset(cardId), persona = settings.persona.value).prompt
            }
        }
        val reply = StringBuilder()
        client.stream(model, inject(prompt, config["injects"] as? JsonArray)).collect { reply.append(it) }
        return reply.toString()
    }

    private fun rawPrompt(card: CharacterCard, userName: String, turns: List<Turn>, input: String?, config: JsonObject): Prompt {
        val macros = Macros(userName, card.name)
        val overrides = config["overrides"] as? JsonObject ?: JsonObject(emptyMap())
        val activation = WorldBook.activate(card.book, listOfNotNull(input) + turns.filterNot { it.opening }.map { it.text }.reversed())
        val world = WorldBook.promptOrder(activation.constant + activation.triggered)
        val (after, before) = world.partition { it.position == "after_char" }
        fun builtin(key: String, default: () -> String): String = overrides.text(key) ?: default()
        val messages = mutableListOf<PromptMessage>()
        val ordered = (config["ordered_prompts"] as? JsonArray)?.toList() ?: DEFAULT_ORDER.map(::JsonPrimitive)
        for (item in ordered) {
            val text = when (val key = (item as? JsonPrimitive)?.contentOrNull) {
                null -> {
                    val custom = item as? JsonObject ?: continue
                    messages += PromptMessage(custom.text("role") ?: "system", macros.render(custom.text("content").orEmpty()))
                    continue
                }
                "world_info_before" -> builtin(key) { before.joinToString("\n") { WorldBook.content(it) } }
                "world_info_after" -> builtin(key) { after.joinToString("\n") { WorldBook.content(it) } }
                "persona_description" -> builtin(key) { settings.persona.value }
                "char_description" -> builtin(key) { card.description }
                "char_personality" -> builtin(key) { card.personality }
                "scenario" -> builtin(key) { card.scenario }
                "dialogue_examples" -> builtin(key) { card.mesExample }
                "chat_history" -> {
                    if (overrides["chat_history"] == null) turns.forEach { messages += PromptMessage(it.role, it.text) }
                    continue
                }
                "user_input" -> {
                    if (!input.isNullOrBlank()) messages += PromptMessage("user", macros.render(input))
                    continue
                }
                else -> continue
            }
            if (text.isNotBlank()) messages += PromptMessage("system", macros.render(text))
        }
        // 开头连续的 system 段并成系统提示，中间的当成 user（Claude / Gemini 不收中间的 system）。
        val lead = messages.takeWhile { it.role == "system" }
        val rest = messages.drop(lead.size).map { if (it.role == "system") it.copy(role = "user") else it }
        val system = lead.joinToString("\n\n") { it.text }
        return if (rest.isEmpty()) Prompt("", listOf(PromptMessage("user", system.ifBlank { "开始。" }))) else Prompt(system, rest)
    }

    /** injects 里 position 为 in_chat 的按 depth 插进消息（0 是最后一条之后）。 */
    private fun inject(prompt: Prompt, injects: JsonArray?): Prompt {
        val list = injects.orEmpty().mapNotNull { it as? JsonObject }.filter { (it.text("position") ?: "in_chat") == "in_chat" }
        if (list.isEmpty()) return prompt
        val messages = prompt.messages.toMutableList()
        list.forEach { item ->
            val depth = ((item["depth"] as? JsonPrimitive)?.intOrNull ?: 0).coerceIn(0, messages.size)
            val role = item.text("role")?.takeIf { it == "assistant" } ?: "user"
            messages.add(messages.size - depth, PromptMessage(role, item.text("content").orEmpty()))
        }
        return prompt.copy(messages = messages)
    }

    /** ST 的 regex_scripts 一条转成酒馆助手 TavernRegex 的样子（placement 1 用户、2 AI、3 斜杠命令、5 世界书）。 */
    private fun helperRegex(raw: JsonObject, index: Int): JsonObject {
        val placement = (raw["placement"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.intOrNull }.toSet()
        val markdown = (raw["markdownOnly"] as? JsonPrimitive)?.contentOrNull == "true"
        val prompt = (raw["promptOnly"] as? JsonPrimitive)?.contentOrNull == "true"
        return buildJsonObject {
            put("id", raw.text("id") ?: "regex-$index")
            put("script_name", raw.text("scriptName").orEmpty())
            put("enabled", (raw["disabled"] as? JsonPrimitive)?.contentOrNull != "true")
            put("run_on_edit", (raw["runOnEdit"] as? JsonPrimitive)?.contentOrNull == "true")
            put("scope", "character")
            put("find_regex", raw.text("findRegex").orEmpty())
            put("replace_string", raw.text("replaceString").orEmpty())
            put("source", buildJsonObject { put("user_input", 1 in placement); put("ai_output", 2 in placement); put("slash_command", 3 in placement); put("world_info", 5 in placement) })
            put("destination", buildJsonObject { put("display", markdown || !prompt); put("prompt", prompt || !markdown) })
            put("min_depth", (raw["minDepth"] as? JsonPrimitive)?.intOrNull)
            put("max_depth", (raw["maxDepth"] as? JsonPrimitive)?.intOrNull)
        }
    }

    private fun JsonObject.name() = text("name")?.takeIf { it.isNotBlank() } ?: error("缺少世界书名字")
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private companion object {
        val DEFAULT_ORDER = listOf(
            "world_info_before", "persona_description", "char_description", "char_personality", "scenario",
            "world_info_after", "dialogue_examples", "chat_history", "user_input",
        )
    }
}
