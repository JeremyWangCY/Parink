package dev.gorp.app.chat

import dev.gorp.app.data.db.ChatEntity
import dev.gorp.app.data.db.ChatStateEntity
import dev.gorp.app.data.db.GoRPDatabase
import dev.gorp.app.data.db.MessageEntity
import dev.gorp.app.data.image.Illustrations
import dev.gorp.app.data.llm.LlmClient
import dev.gorp.app.data.llm.LlmMessage
import dev.gorp.app.data.llm.ModelSettings
import dev.gorp.app.data.llm.RouteConfig
import dev.gorp.app.data.memory.Memory
import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.vault.Card
import dev.gorp.app.data.vault.CharacterCard
import dev.gorp.app.data.vault.Worldbooks
import dev.gorp.app.data.worldbook.*
import dev.gorp.app.ui.theme.AuditMode
import dev.gorp.app.ui.theme.LlmTheme
import dev.gorp.app.template.CardAdapter
import dev.gorp.app.template.MessageRenderer
import dev.gorp.app.template.Presets
import dev.gorp.app.template.ScriptData
import dev.gorp.app.template.Setups
import dev.gorp.app.template.Stage
import dev.gorp.app.template.StageDebug
import dev.gorp.app.template.StageEntry
import dev.gorp.app.template.Stages
import dev.gorp.app.template.TemplatePreset
import dev.gorp.app.template.PresetRevision
import dev.gorp.app.script.ScriptContext
import dev.gorp.app.script.ScriptJs
import dev.gorp.app.script.ScriptLibrary
import dev.gorp.app.script.ScriptEngine
import dev.gorp.app.plugin.PluginHost
import dev.gorp.app.plugin.Plugins
import dev.gorp.app.chat.Workbench
import dev.gorp.app.template.Scripting
import dev.gorp.app.ui.settings.GlobalVariables
import dev.gorp.app.ui.settings.Profiles
import dev.gorp.app.ui.settings.Personas
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.Collections

/** 生成阶段（阶段条：需求分析 → 装配提示词 → 请求模型 → 生成中 → 写回/结算）。 */
enum class TurnPhase(val label: String) {
    ANALYZE("需求分析"),
    ASSEMBLE("装配提示词"),
    REQUEST("请求模型"),
    GENERATE("生成中"),
    SETTLE("写回/结算"),
}

data class Generation(
    val text: String = "",
    val phase: TurnPhase = TurnPhase.ANALYZE,
    val error: String? = null,
    val settlement: Boolean = false,
) {
    val running get() = error == null
}

data class SendMode(
    val text: String = "",
    val regenerate: Boolean = false,
    val swipe: MessageEntity? = null,
)

/** 发送、重新生成、工具调用后的续写、停止后的部分保留。 */
class ChatEngine(
    private val db: GoRPDatabase,
    private val vault: CharacterCard,
    private val worldbooks: Worldbooks,
    private val setups: Setups,
    private val memory: MemoryStore,
    private val plugins: Plugins,
    private val models: ModelSettings,
    private val presets: Presets,
    private val globals: GlobalVariables,
    private val profiles: Profiles,
    private val personas: Personas,
    private val scripts: ScriptLibrary,
    private val adapters: CardAdapter,
    private val workbench: Workbench,
    private val illustrations: Illustrations,
    private val scope: CoroutineScope,
) {
    private val repository = ChatRepository(db)
    private val state = MutableStateFlow<Map<String, Generation>>(emptyMap())
    private val jobs = mutableMapOf<String, Job>()
    private val settled = Collections.synchronizedSet(mutableSetOf<String>())
    private val loaded = mutableMapOf<String, List<MessageEntity>>()
    private val prompts = mutableMapOf<String, String>()
    private val turns = mutableMapOf<String, Turn>()
    private val rounds = mutableMapOf<String, Int>()
    private val raws = mutableMapOf<String, JsonObject>()
    private val scriptCache = mutableMapOf<String, Scripts>()
    private val meters = mutableMapOf<String, dev.gorp.app.data.llm.Meter>()
    private val turnCache = TurnCache()

    data class Scripts(
        val cardId: String,
        val revision: Long,
        val presetId: String,
        val presetRevision: Long,
        val items: List<ScriptLibrary.Item>,
        val data: Map<String, JsonObject>,
    )

    /** 最近一次发送或当前滑动的执行入口。 */
    fun generation(chatId: String): Flow<Generation?> = state.map { it[chatId] }
        .distinctUntilChanged()

    fun running(chatId: String): Boolean = jobs[chatId]?.isActive == true

    fun recent(chatId: String): List<MessageEntity> = loaded[chatId].orEmpty()

    /** 前端分页先从最近楼加载；旧楼通过 Room 按游标补齐。 */
    suspend fun recent(chatId: String, limit: Int = 80): List<MessageEntity> =
        withContext(Dispatchers.IO) {
            loaded.getOrPut(chatId) { db.messages().tail(chatId, limit) }
        }

    suspend fun before(chatId: String, beforeSeq: Int, limit: Int = 80): List<MessageEntity> =
        withContext(Dispatchers.IO) { db.messages().before(chatId, beforeSeq, limit) }

    suspend fun lastFloor(chatId: String): Int = withContext(Dispatchers.IO) {
        db.messages().lastSeq(chatId)
    }

    suspend fun message(chatId: String, seq: Int): MessageEntity? = withContext(Dispatchers.IO) {
        db.messages().at(chatId, seq)
    }

    fun promptDebug(chatId: String): String = prompts[chatId].orEmpty()

    fun selectedByMessage(chatId: String): Map<String, Illustrations.Record> =
        illustrations.list(chatId).filter { it.messageId.isNotEmpty() }
            .groupBy { it.messageId }.mapValues { (_, rows) -> rows.last() }

    fun gallery(chatId: String): List<Illustrations.Record> = illustrations.gallery(chatId)

    fun illustrationFile(chatId: String, record: Illustrations.Record) = illustrations.file(chatId, record)

    fun selectIllustration(chatId: String, messageId: String, id: String) {
        illustrations.select(chatId, messageId, id)
    }

    fun deleteIllustration(chatId: String, id: String) {
        illustrations.delete(chatId, id)
    }

    fun drop(chatId: String) {
        jobs[chatId]?.cancel()
        jobs.remove(chatId)
        loaded.remove(chatId)
        state.update { it - chatId }
        prompts.remove(chatId)
        turns.remove(chatId)
        rounds.remove(chatId)
        scriptCache.remove(chatId)
        meters.remove(chatId)
        raws.remove(chatId)
    }

    suspend fun create(cardId: String, title: String, opening: String): ChatEntity {
        val chat = repository.create(cardId, title, opening)
        loaded[chat.id] = if (opening.isBlank()) emptyList() else recent(chat.id)
        return chat
    }

    suspend fun deleteChat(chatId: String) {
        jobs.remove(chatId)?.cancelAndJoin()
        db.chats().delete(chatId) // 外键级联 messages / states / branches
        illustrations.deleteChat(chatId)
        loaded.remove(chatId)
        prompts.remove(chatId)
        turns.remove(chatId)
        state.update { it - chatId }
    }

    /** 卡片多开场：只对未产生用户输入的对话切换开场，不改已有历史。 */
    suspend fun syncOpenings(cardId: String, openings: List<String>) {
        val chats = db.chats().forCard(cardId)
        for (chat in chats) {
            if (running(chat.id) || db.messages().hasUser(chat.id)) continue
            val text = openings.getOrElse(chat.opening) { openings.firstOrNull().orEmpty() }
            if (text.isBlank()) {
                db.messages().truncateFrom(chat.id, 1)
                db.states().truncateFrom(chat.id, 1)
                db.chats().update(chat.copy(floor = 0))
                continue
            }
            val first = db.messages().at(chat.id, 1)
            if (first == null) {
                append(chat.id, "assistant", text)
                db.chats().update(chat.copy(floor = 1))
            } else {
                db.messages().update(first.copy(role = "assistant", content = text))
            }
            val vars = TemplateExpander.expand(
                beforeVariables(chat.id, 1, first),
                "{}").toString()
            setVariables(chat.id, 1, vars)
        }
        loaded.keys.filter { key -> chats.any { it.id == key } }.forEach { loaded.remove(it) }
    }

    fun send(chatId: String, text: String) {
        if (text.isBlank() || running(chatId)) return
        start(chatId, SendMode(text = text))
    }

    fun regenerate(chatId: String) {
        if (running(chatId)) return
        start(chatId, SendMode(regenerate = true))
    }

    fun stop(chatId: String) {
        jobs[chatId]?.cancel()
    }

    fun retry(chatId: String) {
        val current = state.value[chatId] ?: return
        if (current.running) return
        start(chatId, SendMode(regenerate = true))
    }

    /** 用于最近楼向前生成另一版本；保留原版本的文字快照。 */
    fun swipe(chatId: String, direction: Int) {
        if (running(chatId)) return
        val last = recentBlocking(chatId).lastOrNull() ?: return
        if (last.role != "assistant") return
        val versions = Swipes.decode(last.swipes)
        if (direction < 0 && versions.isNotEmpty()) {
            val previous = versions.last()
            val next = versions.dropLast(1) + last.content
            scope.launch {
                repository.truncateFrom(chatId, last.seq)
                append(chatId, "assistant", previous, last.variablesJson)
                db.messages().update(
                    db.messages().at(chatId, last.seq)!!.copy(swipes = Swipes.encode(next)),
                )
                afterReply(chatId, last.seq)
            }
        } else if (direction > 0) {
            start(chatId, SendMode(swipe = last))
        }
    }

    private fun start(chatId: String, mode: SendMode) {
        jobs[chatId]?.cancel()
        val job = scope.launch {
            try {
                launchTurn(chatId, mode)
            } finally {
                jobs.remove(chatId, coroutineContext[Job])
            }
        }
        jobs[chatId] = job
    }

    private suspend fun launchTurn(chatId: String, mode: SendMode) {
        state.update { it + (chatId to Generation(phase = TurnPhase.ANALYZE)) }
        val turn = prepare(chatId, mode)
        val seq = turn.seq
        val card = card(chatId)
        val preset = presets.active()
        val theme = LlmTheme(preset)
        val client = clientFor(chatId)
        val plugins = plugins.enabled(card.id)
        val builder = StringBuilder()
        var lastPublish = 0L

        fun publish(force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastPublish < GENERATION_PUBLISH_MS) return
            lastPublish = now
            val snapshot = builder.toString()
            state.update {
                it + (chatId to Generation(snapshot, TurnPhase.GENERATE))
            }
        }

        try {
            state.update { it + (chatId to Generation(phase = TurnPhase.ASSEMBLE)) }
            val messages = prompt(chatId, mode.text, turn, card, preset)
            state.update { it + (chatId to Generation(phase = TurnPhase.REQUEST)) }
            val reply = if (plugins.isEmpty()) {
                client.stream(messages).collect { delta ->
                    builder.append(delta)
                    publish()
                }
                builder.toString()
            } else {
                val host = PluginHost(plugins)
                val tools = host.tools()
                var text = client.stream(messages, tools).collect { delta ->
                    builder.append(delta)
                    publish()
                }
                builder.toString()
                var calls = client.lastToolCalls()
                var steps = 0
                val variables = {
                    FloorVariables.decode(recent(chatId).lastOrNull()?.variablesJson ?: "{}")
                }
                while (calls.isNotEmpty() && steps++ < 6) {
                    val results = host.call(calls, variables)
                    val follow = messages + LlmMessage("assistant", text, calls) + results
                    text = client.stream(follow, tools).collect { delta ->
                        builder.append(delta)
                        publish()
                    }
                    builder.toString()
                    calls = client.lastToolCalls()
                }
                text
            }
            if (reply.isBlank()) error("模型没有返回正文")
            val entity = repository.commitGenerated(chatId, seq, turn.replace, reply)
            if (turn.replace != null) {
                settled.remove(seq)
                turns.remove(chatId)
            }
            afterReply(chatId, entity.seq)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                if (builder.isNotEmpty()) {
                    repository.commitGenerated(chatId, seq, turn.replace, builder.toString())
                    if (turn.replace != null) turns.remove(chatId)
                }
                state.update { it - chatId }
            }
            throw e
        } catch (e: Exception) {
            state.update {
                it + (chatId to Generation(
                    builder.toString(), TurnPhase.GENERATE,
                    e.message ?: "生成失败",
                ))
            }
        }
    }

    private data class Turn(
        val base: Int,
        val seq: Int,
        val replace: MessageEntity? = null,
    )

    /** 重新生成与新 swipe 不再提前删除旧回复；只有提交成功后才替换当前槽。 */
    private suspend fun prepare(chatId: String, mode: SendMode): Turn {
        val last = recent(chatId).lastOrNull()
        return when {
            mode.swipe != null && last?.role == "assistant" ->
                Turn(last.userSeq(recent(chatId)), last.seq, replace = last)
            mode.regenerate && last?.role == "assistant" ->
                Turn(last.userSeq(recent(chatId)), last.seq, replace = last)
            mode.regenerate && last?.role == "user" -> Turn(last.seq, 0)
            else -> Turn(0, 0).also {
                if (mode.text.isNotBlank()) append(chatId, "user", mode.text)
            }
        }
    }

    private fun MessageEntity.userSeq(history: List<MessageEntity>): Int =
        history.lastOrNull { it.role == "user" }?.seq ?: seq

    /** 组装真正的请求，不再拼接整段全量楼层文本。 */
    private suspend fun prompt(
        chatId: String,
        input: String,
        turn: Turn,
        card: Card,
        preset: TemplatePreset,
    ): List<LlmMessage> {
        val history = recent(chatId)
        val vars = beforeVariables(chatId, turn.base, history.lastOrNull())
        val entries = worldbookEntries(card, history, input)
        val memoryItems = memoryEntries(chatId, history, input)
        val user = personas.activeName().ifBlank { models.userName }
        val data = ScriptData(
            scripts = scriptsFor(card, preset).items,
            content = history.joinToString("\n") { it.content } + "\n" + input,
            history = history,
            variables = vars,
        )
        val scripts = withContext(Dispatchers.Default) {
            ScriptEngine.collect(card, preset, data, user)
        }
        val prompts = scripts.systemPrompt + "\n" + preset.systemPrompt
        val rule = RuleBinding.bind(card, preset, vars)
        val base = mutableListOf<LlmMessage>()
        if (prompts.isNotBlank()) base += LlmMessage("system", prompts)
        val persona = personas.activeText()
        if (persona.isNotBlank()) base += LlmMessage("system", "用户设定：$persona")
        if (card.system.isNotBlank()) base += LlmMessage("system", card.system)
        if (card.personality.isNotBlank()) base += LlmMessage("system", card.personality)
        if (card.scenario.isNotBlank()) base += LlmMessage("system", card.scenario)
        if (card.mesExample.isNotBlank()) base += LlmMessage("system", card.mesExample)
        base += LlmMessage("system", rule.text)
        base += LlmMessage("system", MemoryText.build(memoryItems))
        base += LlmMessage("system", WorldbookText.build(entries))
        base += LlmMessage("system", PostHistory.text(card, preset, history))
        val floor = if (turn.seq > 0) turn.seq - 1 else turn.base
        base += LlmMessage("system", CardFrames.text(
            card, history, floor, vars, user,
            "{{user}}", "{{char}}",
        ))
        if (scripts.userPrompt.isNotBlank()) base += LlmMessage("system", scripts.userPrompt)

        val chosen = windowStart(history)
        val recent = if (turn.replace != null) history.dropLast(1) else history
        val start = chosen.coerceAtMost(recent.size)
        val older = recent.take(start)
        val window = recent.drop(start)
        val summaries = olderSummaries(chatId, older)
        if (summaries.isNotBlank()) base += LlmMessage("system", summaries)
        base += window.map { LlmMessage(it.role, MessageRenderer.render(it.content, vars)) }
        if (input.isNotBlank() && window.lastOrNull()?.role != "user") {
            base += LlmMessage("user", input)
        }
        val fitted = Stages.fitBudget(base, preset.maxContext, models.params(chatId).maxTokens)
        promptsDebug(chatId, fitted)
        return fitted
    }

    private fun windowStart(history: List<MessageEntity>): Int {
        val configured = models.params("").historyMessages
        val count = when {
            configured > 0 -> configured
            else -> 24
        }
        return (history.size - count).coerceAtLeast(0)
    }

    private suspend fun olderSummaries(chatId: String, older: List<MessageEntity>): String {
        if (older.isEmpty()) return ""
        val latest = db.states().latest(chatId)?.variablesJson ?: "{}"
        val notes = memory.get().entries.filter { it.impact >= 3 }.joinToString("\n") { it.text }
        return buildString {
            append("较早历史已压缩。保留以下状态与长期记忆，必要时用 history.query 查询原文：\n")
            if (notes.isNotBlank()) append(notes).append('\n')
            append("变量：").append(latest)
        }
    }

    private suspend fun worldbookEntries(
        card: Card,
        history: List<MessageEntity>,
        input: String,
    ): List<WorldEntry> {
        val text = history.takeLast(8).joinToString("\n") { it.content } + "\n" + input
        return worldbooks.active(card.worldbook).flatMap { book ->
            book.entries.filter { entry ->
                entry.enabled && (entry.constant || entry.keys.any { text.contains(it, true) })
            }
        }
    }

    private fun memoryEntries(
        chatId: String,
        history: List<MessageEntity>,
        input: String,
    ): List<Memory.Entry> {
        val floor = history.lastOrNull()?.seq ?: 0
        val text = history.takeLast(4).joinToString("\n") { it.content } + "\n" + input
        return memory.get().entries.filter {
            memory.activeAt(it, floor) && (it.keys.isEmpty() || it.keys.any(text::contains))
        }.sortedByDescending { it.impact }.take(16)
    }

    private fun promptsDebug(chatId: String, messages: List<LlmMessage>) {
        prompts[chatId] = messages.joinToString("\n\n") { "[${it.role}]\n${it.content}" }
    }

    private suspend fun afterReply(chatId: String, seq: Int) {
        if (seq in settled) return
        val lastFloor = db.messages().lastFloor(chatId)
        if (lastFloor > seq) return
        val message = db.messages().at(chatId, seq) ?: return
        val history = recent(chatId)
        val card = card(chatId)
        val preset = presets.active()
        val vars = FloorVariables.decode(message.variablesJson)
        val state = stateFor(chatId, seq)
        val fill = shouldFillTables(card, message.content, vars)
        if (fill) fillTables(chatId, seq, message, card, preset)
        if (card.mvu) {
            val next = settle(chatId, seq, message, card, preset, vars)
            if (next != null) setVariables(chatId, seq, next)
        }
        val data = db.states().get(chatId, seq)?.variablesJson
        if (fill && data != null) {
            memory.putTables(Memory.TableSnapshot(seq, data))
        }
        state.update { it + (chatId to Generation(phase = TurnPhase.SETTLE, settlement = true)) }
        coroutineScope {
            if (memory.entries.isNotEmpty()) launch(Dispatchers.IO) {
                summarize(chatId, seq, history, card, preset)
            }
            launch(Dispatchers.IO) { runPlugins(chatId, message, card, vars) }
            if (preset.illustrations) launch(Dispatchers.IO) {
                illustrate(chatId, message, card, preset)
            }
        }
        settled.add(seq)
        state.update { it - chatId }
        turns.remove(chatId)
    }

    private suspend fun settle(
        chatId: String,
        seq: Int,
        message: MessageEntity,
        card: Card,
        preset: TemplatePreset,
        vars: JsonObject,
    ): String? {
        val inline = Mvu.extract(message.content)
        val rules = card.updateRules
        if (inline == null && rules.isEmpty()) return null
        val client = clientFor(chatId)
        val user = models.userName
        var current = vars
        repeat(SETTLE_ATTEMPTS) { attempt ->
            try {
                if (inline != null) {
                    current = Mvu.apply(current, inline, card, rules)
                }
                if (rules.isNotEmpty()) {
                    val prompt = SettlementPrompt(current, message.content, rules, user)
                    val answer = client.ask(listOf(LlmMessage("system", prompt)))
                    current = Mvu.apply(current, answer, card, rules)
                }
                return Json.encodeToString(current)
            } catch (_: Exception) {
                if (attempt == SETTLE_ATTEMPTS - 1) throw IllegalStateException("变量结算失败")
            }
        }
        return null
    }

    private suspend fun fillTables(
        chatId: String,
        seq: Int,
        message: MessageEntity,
        card: Card,
        preset: TemplatePreset,
    ) {
        val previous = memory.tablesAt(seq - 1)?.data ?: "{}"
        val instruction = TableSql.request(card, preset, previous, message.content)
        if (instruction.isBlank()) return
        val client = clientFor(chatId)
        var data = previous
        var failures = 0
        repeat(SETTLE_ATTEMPTS) { attempt ->
            try {
                val answer = client.ask(listOf(LlmMessage("system", instruction + "\n当前表：" + data)))
                data = TableSql.apply(data, answer)
                return@repeat
            } catch (_: Exception) {
                failures++
            }
        }
        if (failures == SETTLE_ATTEMPTS) {
            state.update { it + (chatId to Generation("记录表更新失败", TurnPhase.SETTLE, "记录表更新失败")) }
        }
        setVariables(chatId, seq, data)
    }

    private fun shouldFillTables(card: Card, content: String, vars: JsonObject): Boolean =
        card.tables || content.contains("<table", true) || vars.isNotEmpty()

    private suspend fun summarize(
        chatId: String,
        seq: Int,
        history: List<MessageEntity>,
        card: Card,
        preset: TemplatePreset,
    ) {
        val previous = memory.get().entries
        val source = history.takeLast(12).joinToString("\n") { "${it.role}: ${it.content}" }
        if (source.isBlank()) return
        val prompt = SummaryPrompt(source, previous, card, preset)
        val answer = clientFor(chatId).ask(listOf(LlmMessage("system", prompt)))
        SummaryCodec.parse(answer).forEach {
            memory.putEntry(it.copy(stAt = if (it.stAt == 0) seq else it.stAt))
        }
    }

    private suspend fun runPlugins(
        chatId: String,
        message: MessageEntity,
        card: Card,
        vars: JsonObject,
    ) {
        val enabled = plugins.enabled(card.id)
        if (enabled.isEmpty()) return
        PluginHost(enabled).afterReply(message, vars)
    }

    private suspend fun illustrate(
        chatId: String,
        message: MessageEntity,
        card: Card,
        preset: TemplatePreset,
    ) {
        val prompt = IllustrationPrompt(card, message.content)
        if (prompt.isBlank()) return
        val bytes = ImageClient(models).generate(prompt, preset.imageParams)
        illustrations.put(chatId, message.id, bytes, prompt, preset.imageParams)
    }

    private suspend fun setVariables(chatId: String, seq: Int, vars: String) {
        val message = db.messages().at(chatId, seq) ?: return
        db.messages().update(message.copy(variablesJson = vars))
        db.states().insert(ChatStateEntity(chatId, seq, vars))
        loaded.remove(chatId)
    }

    private suspend fun stateFor(chatId: String, seq: Int): ChatStateEntity =
        db.states().get(chatId, seq) ?: ChatStateEntity(chatId, seq)

    private suspend fun beforeVariables(
        chatId: String,
        at: Int,
        last: MessageEntity?,
    ): JsonObject {
        val saved = db.states().get(chatId, at)?.variablesJson
            ?: last?.variablesJson
            ?: memory.tablesAt(at)?.data
            ?: "{}"
        return FloorVariables.decode(saved)
    }

    private suspend fun card(chatId: String): Card {
        val chat = db.chats().get(chatId) ?: error("对话不存在")
        return vault.card(chat.cardId)
    }

    private fun clientFor(chatId: String): LlmClient {
        val route = models.route(chatId)
        val meter = meters.getOrPut(chatId) { dev.gorp.app.data.llm.Meter() }
        return LlmClient(route, models.json, meter)
    }

    private fun scriptsFor(card: Card, preset: TemplatePreset): Scripts {
        val revision = presets.revision(card.id)
        val key = "${card.id}:${preset.id}:$revision"
        return scriptCache.getOrPut(key) {
            Scripts(card.id, revision, preset.id, preset.revision, scripts.enabled(card.id), emptyMap())
        }
    }

    private suspend fun recentBlocking(chatId: String): List<MessageEntity> = recent(chatId)

    private suspend fun rawCard(chatId: String): JsonObject = raws.getOrPut(chatId) {
        val card = card(chatId)
        adapters.raw(card)
    }

    private fun messagesForTools(history: List<MessageEntity>): List<ToolMessage> =
        history.map { ToolMessage(it.seq, it.role, it.content) }

    fun display(
        chatId: String,
        message: MessageEntity,
        history: List<MessageEntity>,
        card: Card,
        preset: TemplatePreset,
        user: String,
        globals: JsonObject,
    ): String {
        val index = history.indexOfFirst { it.id == message.id }.coerceAtLeast(0)
        val vars = FloorVariables.decode(history.take(index + 1).lastOrNull()?.variablesJson ?: "{}")
        val scripts = scriptsFor(card, preset)
        return MessageRenderer.render(
            message.content, vars, user, globals, card, preset, scripts.items, index,
        )
    }

    suspend fun baseCard(chatId: String): Card = withContext(Dispatchers.IO) { card(chatId) }

    suspend fun setMessage(chatId: String, message: MessageEntity, content: String) {
        db.messages().update(message.copy(content = content))
        loaded.remove(chatId)
    }

    suspend fun setOpening(chatId: String, index: Int) {
        val chat = db.chats().get(chatId) ?: return
        db.chats().update(chat.copy(opening = index))
        syncOpenings(chat.cardId, vault.card(chat.cardId).openings)
        loaded.remove(chatId)
    }

    suspend fun importChat(chat: ChatEntity, floors: List<Pair<String, String>>) {
        repository.importChat(chat, floors)
        loaded.remove(chat.id)
    }

    suspend fun append(
        chatId: String,
        role: String,
        content: String,
        variablesJson: String = "{}",
    ): MessageEntity {
        val message = repository.append(chatId, role, content, variablesJson)
        loaded[chatId] = recent(chatId) + message
        return message
    }

    fun forgetCards() {
        loaded.clear()
        raws.clear()
        scriptCache.clear()
    }

    private companion object {
        const val SETTLE_ATTEMPTS = 3
        const val GENERATION_PUBLISH_MS = 70L
    }
}
