package dev.gorp.app.chat

import dev.gorp.app.Format
import android.util.Log
import dev.gorp.app.data.card.CardLibrary
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.data.card.CardProfiles
import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.SheetStore
import dev.gorp.app.data.memory.TableData
import dev.gorp.app.data.memory.Sheets
import dev.gorp.app.data.memory.TableSql
import dev.gorp.app.data.memory.TableRefill
import dev.gorp.app.data.llm.Meter
import dev.gorp.app.data.llm.StageName
import dev.gorp.app.data.llm.ModelConfig
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.Opening
import dev.gorp.app.data.card.CharacterBook
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.card.Worldbooks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import dev.gorp.app.data.db.ChatDao
import dev.gorp.app.data.db.ChatEntity
import dev.gorp.app.data.db.MessageDao
import dev.gorp.app.data.db.MessageEntity
import dev.gorp.app.data.llm.LlmClient
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import dev.gorp.app.data.llm.ModelSettings
import dev.gorp.app.data.preset.PresetStore
import dev.gorp.app.data.web.Web
import dev.gorp.app.data.image.Illustrations
import dev.gorp.app.data.story.StoryScripts
import dev.gorp.app.data.story.StagePresets
import dev.gorp.app.plugin.BuiltinPlugin
import dev.gorp.app.plugin.ImagePlugin
import dev.gorp.app.plugin.PluginHost
import dev.gorp.app.data.image.Record
import dev.gorp.app.template.EMPTY
import dev.gorp.app.template.FloorVariables
import dev.gorp.app.template.GlobalVariables
import dev.gorp.app.template.TemplateRenderer
import dev.gorp.app.template.TemplateVariables
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.util.UUID

/**
 * 正在进行的一轮：流式正文，或失败原因（保留玩家输入，可原样重试）。
 * [settlement] 表示正文已落楼、在结算（或结算失败待重试）MVU 变量。
 * [draft] 是评审开着时还没评审的草稿：不当正文显示，只在「看草稿」里给玩家看。
 */
data class Generation(
    val text: String = "", val error: String? = null, val settlement: Boolean = false, val phase: String? = null, val side: Boolean = false,
    val draft: String = "",
) {
    val running get() = error == null

    companion object {
        /**
         * 正文写到一半的状态。评审开着（[hidden]）时草稿会被评审改掉，先给玩家看了再整段换掉很难受：
         * 正文不推给界面，只报进度（写了多少字），草稿另放在 [draft]；评审关着照常边写边显示。
         */
        fun writing(text: String, hidden: Boolean): Generation =
            if (hidden) Generation(phase = "正文 · " + size(text), draft = text) else Generation(text)

        /** 「1.2k 字」这样的字数，不算空白；缩写走 [Format.number]，别另写一套。 */
        fun size(text: String): String = Format.number(text.count { !it.isWhitespace() }) + " 字"
    }
}

/**
 * 前台回合。生成跑在应用级作用域里，离开聊天页不会中断。
 * 失败不写楼层，玩家消息留着等重试（Failed Turn Replay）；重新生成只替换最后一轮的回复，玩家输入不变（Last Round Replacement）。
 */
class ChatEngine(
    private val chats: ChatDao,
    private val messages: MessageDao,
    private val cards: CardLibrary,
    private val books: Worldbooks,
    private val settings: ModelSettings,
    private val presets: PresetStore,
    private val setups: CardSetups,
    private val profiles: CardProfiles,
    private val sheetStore: SheetStore,
    private val memory: MemoryStore,
    private val client: LlmClient,
    private val templates: TemplateRenderer,
    private val globals: GlobalVariables,
    private val web: Web,
    private val pictures: ImagePlugin,
    private val illustrator: Illustrations,
    private val scriptStore: StoryScripts,
    private val skillStore: StagePresets,
    private val scope: CoroutineScope,
    private val plugins: PluginHost? = null,
    /** 伏笔表和评审记录的目录；null 时这两样都不存。 */
    private val notes: java.io.File? = null,
    private val branches: Branches? = null,
    /** App 的 filesDir：导出导入时读写 memory / notes / illustrations 用；拿不到时降级成老格式。 */
    private val files: java.io.File? = null,
) {
    private val agent = Agent(client)
    private val reviews = notes?.let { Review.Log(java.io.File(it, "reviews")) }
    /** 每楼的构思原文（楼层菜单「构思原文」）。 */
    private val plans = notes?.let { PlanLog(java.io.File(it, "plans")) }
    private fun threadsFile(chatId: String) = notes?.let { java.io.File(it, "threads/$chatId.json") }
    /** 对话自己的世界书（写时复制）：chats/<对话 id>/book/。 */
    private val chatBooks = (files ?: notes?.parentFile)?.let { ChatBooks(java.io.File(it, "chats")) }
    private val state = MutableStateFlow<Map<String, Generation>>(emptyMap())
    val generations: StateFlow<Map<String, Generation>> = state
    private val jobs = mutableMapOf<String, Job>()
    private val variableQueue = VariableQueue()
    private val loaded = mutableMapOf<String, CharacterCard>()
    private val prompts = java.util.concurrent.ConcurrentHashMap<String, PromptRecord>()
    private val meters = java.util.concurrent.ConcurrentHashMap<String, Meter>()
    private val rounds = MutableStateFlow<Map<String, Meter.Round>>(emptyMap())
    /** 每个对话最近一轮的计量（只在内存里，重开 App 就没了）。 */
    val lastRounds: StateFlow<Map<String, Meter.Round>> = rounds
    private val recalls = MutableStateFlow<Map<String, List<Recall.Item>>>(emptyMap())
    /** 每个对话最近一轮构思召回的记忆（认出来的，带理由和全文）。 */
    val lastRecalls: StateFlow<Map<String, List<Recall.Item>>> = recalls
    /** 记录表被重填 / 手改后自增：状态面板据此重新读表（手改不改消息，靠它刷新）。 */
    private val tableEdits = MutableStateFlow(0L)
    val tableRevision: StateFlow<Long> = tableEdits
    private fun bumpTables() { tableEdits.update { it + 1 } }
    private val raws = mutableMapOf<String, CharacterCard>()
    /** 已经结算过 MVU 变量的回复，重试后续步骤时不再结算一次。 */
    private val settled = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    /** 重新生成前那一楼的各版本，等新回复落楼后挂上去；生成失败时留着给重试用。 */
    private val keptSwipes = java.util.concurrent.ConcurrentHashMap<String, List<Swipes.Version>>()

    private val scriptCache = java.util.concurrent.ConcurrentHashMap<String, List<ScriptLayer.Script>>()

    /** 每楼 [Turn] 的缓存：几千楼的对话不再对每一楼重跑一遍 [Mvu.forPrompt]。 */
    private val turnCache = TurnCache(TURN_CACHE)

    /** 整段历史转 [Turn]，命中缓存的不再跑正则；传进来的是同一份列表时是纯查表。 */
    fun turns(history: List<MessageEntity>): List<Turn> = turnCache.of(history)

    fun observeChats(cardId: String) = chats.observeForCard(cardId)
    fun observeRecent() = chats.observeRecent()

    /** 这张卡的对话 id。删卡要先按对话删各自的纪要、记忆、分支，光靠外层级联只会留下没人认领的文件。 */
    suspend fun chatIds(cardId: String): List<String> = withContext(Dispatchers.IO) { chats.forCard(cardId).map { it.id } }
    fun observeMessages(chatId: String) = messages.observe(chatId)

    /** 状态面板用的楼号索引：楼 id 按楼号排，不读正文。 */
    fun observeFloorIds(chatId: String) = messages.observeIds(chatId)

    /** 状态面板用的最新变量快照（楼号 + 原文）；几千楼的对话不用为了最后一份变量把整局读进来。 */
    fun observeLatestVariables(chatId: String) = messages.observeLatestVariables(chatId)

    /** 界面只订阅尾巴：几千楼不再整表进内存。 */
    fun observeTail(chatId: String, limit: Int) = messages.observeTail(chatId, limit)

    /** 上滑翻页：取 [beforeSeq] 之前的一页。 */
    suspend fun messagesBefore(chatId: String, beforeSeq: Int, limit: Int) = messages.before(chatId, beforeSeq, limit)

    /** 楼号（seq 连续，等于下标）；跳转和分支要用。 */
    suspend fun floorOf(messageId: Long): Int? = messages.seqOf(messageId)

    /** 全文读一遍只给导出、提示词面板这类一次性任务，界面列表不走这里。 */
    suspend fun allMessages(chatId: String) = messages.all(chatId)

    /**
     * 正文检索：只回命中楼的 id、楼号和一小段预览，点进去再按需把那一楼读进来。
     * 全表扫，所以由调用方防抖；空关键词直接返回，别拿整局去换一次全量匹配。
     *
     * SQL 只能在原文上匹配，而原文里有思维链、有面板标签——那样搜出来的片段一开头就是 `<think>`。
     * 所以先把候选楼读出来收敛成屏幕上那段文字（[FloorSearch.visible]），命中才算数，片段也从这段文字里切。
     * 隐藏内容多的对话会筛掉一部分候选，多要一倍再截到 [limit]。
     */
    suspend fun searchFloors(chatId: String, query: String, limit: Int = FloorSearch.LIMIT): List<dev.gorp.app.data.db.FloorHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) {
            messages.search(chatId, q, FloorSearch.escape(q), limit * 2).mapNotNull { hit ->
                val content = messages.get(hit.id)?.content ?: return@mapNotNull null
                val text = FloorSearch.visible(content)
                val at = text.indexOf(q, ignoreCase = true)
                if (at < 0) return@mapNotNull null
                hit.copy(preview = text.substring((at - 24).coerceAtLeast(0), (at + 136).coerceAtMost(text.length)))
            }.take(limit)
        }
    }

    /** 这一局最后一楼的 seq；显示层的 depth 要按它算，不能按窗口长度算。 */
    suspend fun lastFloor(chatId: String) = messages.lastSeq(chatId)

    /** 楼层导航的轻量索引：整局都在，但每楼只带开头几十个字。 */
    fun observeUserFloors(chatId: String) = messages.observeUserFloors(chatId)

    suspend fun chat(id: String) = chats.get(id)

    /** 这张卡写正文用的预设：卡自己选的，否则默认。 */
    fun preset(cardId: String) = presets.resolve(setups.get(cardId).write.preset)

    /** 写正文实际用的预设：套上初始化的优化（[PresetTune]）和卡设置选的人称。 */
    fun writePreset(cardId: String, profile: CardProfiles.Profile?): Preset? = preset(cardId)?.let { preset ->
        PresetTune.apply(preset, profile?.tune, setups.get(cardId).person)
    }

    /** 这张卡写正文的模型。 */
    fun writer(cardId: String) = settings.resolve(setups.get(cardId).write.model)

    /** 辅助阶段的模型，没单独选时和正文同一个。 */
    private fun model(setup: CardSetups.Setup, stage: CardSetups.Stage) = settings.resolve(stage.model ?: setup.write.model)

    /** 一个阶段开着的预设条目（内置没关的 + 用户勾了的），只从这个阶段自己的目录里找（[key] 是 [StagePresets.STAGES] 里的名字）。 */
    private fun stageSkills(key: String, stage: CardSetups.Stage): List<StagePresets.Entry> = skillStore.enabled(key, stage)

    /** 本卡要求：卡设置里这一阶段关了就不注入。初始化写的要求里有 `{{person}}`，换成这张卡的人称。 */
    private fun guide(stage: CardSetups.Stage, text: String?, who: CardSetups.Person?): String? =
        text?.takeIf { it.isNotBlank() && StagePresets.cardOn(stage) }?.let { PresetTune.withPerson(it, who) }

    /** 这张卡的人称：卡设置选的，其次初始化时定的，都没有就按开场白判断。 */
    private fun personOf(setup: CardSetups.Setup, profile: CardProfiles.Profile?, card: CharacterCard): CardSetups.Person =
        setup.person ?: profile?.tune?.person ?: PresetTune.detectPerson(card)

    /** 正文的常驻部分：开着的条目、本卡要求、篇幅、人称。放在提示词最前面（没预设时进 system，有预设时作为 system 打头）。 */
    private fun writeLead(setup: CardSetups.Setup, profile: CardProfiles.Profile?, card: CharacterCard): String? = listOfNotNull(
        StagePresets.block(stageSkills(StagePresets.WRITE, setup.write)),
        guide(setup.write, profile?.write, personOf(setup, profile, card))?.let { "【本卡要求】\n" + it.trim() },
        // 篇幅放在本卡要求之后：老卡的要求里可能写死了字数，这里的设置要压过它。
        (setup.words ?: profile?.words)?.note,
        PresetTune.personNote(setup.person ?: profile?.tune?.person),
    ).joinToString("\n\n").ifBlank { null }

    /** 这张卡的候选行动带不带检定：卡设置选过就按选的，没选过按卡和正文预设里有没有检定机制。 */
    fun checksOn(cardId: String, card: CharacterCard): Boolean = setups.get(cardId).checks ?: Checks.detect(card, preset(cardId))

    suspend fun checksOn(cardId: String): Boolean = checksOn(cardId, baseCard(cardId))

    /** 这张卡的工作台适配档案：有就一律生效。 */
    fun profile(cardId: String): CardProfiles.Profile? = profiles.get(cardId)

    /** 这张卡填的记录表：卡设置选了「不填表」就没有，否则适配档案里的优先，再是选的模板。 */
    fun sheets(cardId: String): List<Sheet> {
        val setup = setups.get(cardId)
        if (setup.sheets == "") return emptyList()
        // 工作台交 0 张表也算没产出，不能被空列表吞掉默认模板（见 resolveSheets）。
        return resolveSheets(profile(cardId)?.sheets, sheetStore.resolve(setup.sheets))
    }

    /** 合并了世界书的卡；工作台改造过时套上改过的正则和世界书。 */
    suspend fun card(cardId: String): CharacterCard {
        val profile = profile(cardId) ?: return baseCard(cardId)
        val card = baseCard(cardId).withOpenings(profile.openings)
        val book =if (profile.book.isNullOrEmpty()) card.book else BookEdits.apply(card.book, profile.book)
        val regex = profile.regex ?: return card.copy(book = book)
        return card.copy(book = book, extensions = JsonObject(card.extensions + ("regex_scripts" to regex)))
    }

    /** 对话用的卡：在 [card] 上套这个对话自己改过的世界书条目（没改过就是原书）。 */
    suspend fun chatCard(chatId: String, cardId: String): CharacterCard {
        val card = card(cardId)
        val overrides = chatOverrides(chatId)
        return if (overrides.isEmpty()) card else card.copy(book = ChatBook.apply(card.book, overrides))
    }

    private suspend fun chatOverrides(chatId: String): Map<Int, JsonObject> = withContext(Dispatchers.IO) { chatBooks?.overrides(chatId).orEmpty() }

    /** 条件条目看的变量：[history] 里最后一楼结算后的快照。 */
    private fun worldOf(setup: CardSetups.Setup, history: List<MessageEntity>): PromptBuilder.World {
        val floor = FloorVariables.decode(history.lastOrNull { it.variables != null }?.variables)
        return PromptBuilder.World.of(floor.local, floor.message, setup.worldConditions)
    }

    /**
     * 对话世界书页：原书、改动、新增的条目和记录表，带本轮状态（按当前楼层和变量模拟激活，不跑模板）。
     * 条目的原文给编辑用；表格只能看。
     */
    class ChatBookView(val items: List<ChatBook.Item>, val entries: Map<String, JsonObject>, val texts: Map<String, String>, val active: Set<String>, val originals: Map<String, JsonObject>)

    suspend fun chatBook(chatId: String): ChatBookView? {
        val chat = chats.get(chatId) ?: return null
        val setup = setups.get(chat.cardId)
        val original = card(chat.cardId)
        val overrides = chatOverrides(chatId)
        val book = ChatBook.apply(original.book, overrides) ?: CharacterBook(original.name, emptyList())
        val history = messages.all(chatId)
        val activation = withContext(Dispatchers.Default) { PromptBuilder.activation(original.copy(book = book), history.map(::turn), worldOf(setup, history)) }
        val active = activation.all.map { WorldBook.uid(book, it).toString() }.toSet()
        val remembered = withContext(Dispatchers.IO) { memory.load(chatId, history.map { it.id }.toSet()) }
        val originalCount = original.book?.entries?.size ?: 0
        val world = book.entries.map { ChatBook.item(book, it, overrides.keys, originalCount, setup.worldConditions) to it }
        val tables = ChatBook.tables(sheets(chat.cardId), remembered.latestTables)
        val originals = original.book?.let { b -> b.entries.associate { WorldBook.uid(b, it).toString() to it.raw } }.orEmpty()
        val items = world.map { it.first } + tables.map { it.first }
        val view = ChatBookView(items, world.associate { it.first.id to it.second.raw }, tables.associate { it.first.id to it.second }, active, originals)
        withContext(Dispatchers.IO) { chatBooks?.writeIndex(chatId, items.filter { it.source != ChatBook.Source.TABLE }) }
        return view
    }

    /** 改对话里的一条（[uid] 为 null 是新增），只落在这个对话里；返回条目号。 */
    suspend fun putChatEntry(chatId: String, uid: Int?, raw: JsonObject): Int {
        val chat = chats.get(chatId) ?: error("对话不存在")
        val store = chatBooks ?: error("存不了对话世界书")
        val overrides = chatOverrides(chatId)
        val id = uid ?: ChatBook.nextUid(card(chat.cardId).book, overrides)
        withContext(Dispatchers.IO) { store.put(chatId, id, if (uid == null) JsonObject(raw + ("id" to JsonPrimitive(id))) else raw) }
        return id
    }

    /**
     * 卡片脚本 getWorldbook 看到的书：卡绑定的书在这个对话里的样子（套上对话改动）；不是这张卡绑定的书返回 null，
     * 由调用方去读全局世界书（只读）。
     */
    suspend fun frameBook(chatId: String, cardId: String, name: String): JsonArray? {
        val mine = frameBookOwner(cardId, name) ?: return null
        return FrameBooks.view(chatCard(chatId, cardId).book, mine)
    }

    /** 卡片脚本 replaceWorldbook：只写进这个对话的世界书（写时复制），全局世界书不动。不是这张卡绑定的书返回 null。 */
    suspend fun writeFrameBook(chatId: String, cardId: String, name: String, helper: JsonArray): JsonArray? {
        val mine = frameBookOwner(cardId, name) ?: return null
        val store = chatBooks ?: error("存不了对话世界书")
        val base = card(cardId).book
        return withContext(Dispatchers.IO) { FrameBooks.write(store, chatId, base, mine, helper) }
    }

    /** 合成书里哪些条目号属于 [name] 这本：按 [bookSpans] 的顺序切；对话里新增、哪本都不属于的算主世界书的。 */
    private suspend fun frameBookOwner(cardId: String, name: String): ((Int) -> Boolean)? {
        val names = charBooks(cardId)
        if (name !in names) return null
        val spans = bookSpans(cardId)
        if (spans.isEmpty()) return { true }
        val book = baseCard(cardId).book ?: return { name == names.first() }
        val owners = mutableMapOf<Int, String>()
        var start = 0
        spans.forEach { (owner, count) ->
            book.entries.drop(start).take(count).forEach { owners.putIfAbsent(WorldBook.uid(book, it), owner) }
            start += count
        }
        return { uid -> owners[uid]?.let { it == name } ?: (name == names.first()) }
    }

    /** 撤销对话里的改动，回到原书（新增的就是删掉）。 */
    suspend fun revertChatEntry(chatId: String, uid: Int) = withContext(Dispatchers.IO) { chatBooks?.revert(chatId, uid) ?: false }

    /** 合并了世界书、没套改造结果的卡（工作台读这个）。 */
    suspend fun baseCard(cardId: String): CharacterCard = loaded.getOrPut(cardId) { withBooks(cardId, rawCard(cardId)) }

    /** 卡文件里的原样，不合并落盘的世界书。 */
    suspend fun rawCard(cardId: String): CharacterCard = raws.getOrPut(cardId) { cards.load(cardId) }

    suspend fun history(chatId: String) = messages.all(chatId)

    /** 世界书改了：下次取卡时重新合并。 */
    fun forgetCards() { loaded.clear(); scriptCache.clear() }

    /** 卡的主世界书名：卡内置世界书的名字，空时用卡名。 */
    fun primaryBook(card: CharacterCard) = card.book?.name?.ifBlank { null } ?: card.name

    /** 主世界书和附加世界书的条目（角色卡格式）。主世界书没落盘时用卡内置的那本。 */
    suspend fun bookEntries(cardId: String, card: CharacterCard, name: String): JsonArray? = withContext(Dispatchers.IO) {
        books.read(name) ?: if (name == (books.binding(cardId).primary ?: primaryBook(card))) JsonArray(card.book?.entries.orEmpty().map { it.raw }) else null
    }

    /** 页面同步读取的世界书名单（getWorldbookNames / getCharWorldbookNames）。 */
    private suspend fun worldbooks(cardId: String): JsonObject = withContext(Dispatchers.IO) {
        val binding = books.binding(cardId)
        val primary = binding.primary ?: primaryBook(rawCard(cardId))
        val names = (books.names() + primary + binding.additional).distinct()
        JsonObject(
            mapOf(
                "names" to JsonArray(names.map(::JsonPrimitive)),
                "char" to JsonObject(mapOf("primary" to JsonPrimitive(primary), "additional" to JsonArray(binding.additional.map(::JsonPrimitive)))),
            ),
        )
    }

    /** 提示词用的世界书：绑定的主世界书加附加世界书合成一本，扫描设置沿用卡内置的。 */
    /** 卡绑定的世界书：主世界书在前。 */
    suspend fun charBooks(cardId: String): List<String> = withContext(Dispatchers.IO) {
        val binding = books.binding(cardId)
        (listOf(binding.primary ?: primaryBook(rawCard(cardId))) + binding.additional).distinct()
    }

    /** 卡设置里可勾的世界书（除了卡自己的主世界书）和当前绑定。 */
    suspend fun bookChoices(cardId: String): Pair<List<String>, Worldbooks.Binding> {
        val binding = books.binding(cardId)
        val primary = binding.primary ?: primaryBook(rawCard(cardId))
        return books.names().filterNot { it == primary } to binding
    }

    fun bindBooks(cardId: String, binding: Worldbooks.Binding) {
        books.bind(cardId, binding)
        forgetCards()
    }

    /** 这个对话最近一次正文请求实际发出的提示词；进程内保存，重启后要再发一轮才有。 */
    fun lastPrompt(chatId: String): PromptRecord? = prompts[chatId]

    /** 没有真实记录时按当前楼层预估（模板原样、不跑 EJS）。 */
    suspend fun estimatePrompt(chatId: String): PromptRecord? {
        val chat = chats.get(chatId) ?: return null
        val card = chatCard(chatId, chat.cardId)
        val all = messages.all(chatId)
        val history = all.map(::turn)
        val world = worldOf(setups.get(chat.cardId), all)
        return withContext(Dispatchers.Default) {
            val activation = PromptBuilder.activation(card, history, world)
            PromptRecord(PromptBuilder.build(card, settings.userName.value, history, writePreset(chat.cardId, profile(chat.cardId)), settings.persona.value, writeLead(setups.get(chat.cardId), profile(chat.cardId), card), setups.get(chat.cardId).worldLegacy, world), activation.all.map { it.raw }.toSet(), 0L)
        }
    }

    private suspend fun withBooks(cardId: String, card: CharacterCard): CharacterCard = withContext(Dispatchers.IO) {
        val binding = books.binding(cardId)
        val names = listOf(binding.primary ?: primaryBook(card)) + binding.additional
        if (names.size == 1 && binding.primary == null && !books.exists(names[0])) return@withContext card
        val entries = names.distinct().flatMap { name ->
            bookEntries(cardId, card, name).orEmpty().mapNotNull { (it as? JsonObject)?.let(WorldEntry::from) }
        }
        card.copy(book = (card.book ?: CharacterBook(names[0], emptyList())).copy(name = names[0], entries = entries))
    }

    /** [baseCard] 合并世界书的顺序：每本书的名字和条目数（工作台目录标所属书用）；只有卡内置一本时返回空表。 */
    suspend fun bookSpans(cardId: String): List<Pair<String, Int>> = withContext(Dispatchers.IO) {
        val card = rawCard(cardId)
        val binding = books.binding(cardId)
        val names = listOf(binding.primary ?: primaryBook(card)) + binding.additional
        if (names.size == 1 && binding.primary == null && !books.exists(names[0])) return@withContext emptyList()
        names.distinct().map { name -> name to bookEntries(cardId, card, name).orEmpty().count { it is JsonObject } }
    }

    suspend fun create(cardId: String, opening: Opening?): String {
        val card = card(cardId)
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val index = card.openings.indexOfFirst { it.id == opening?.id }
        chats.insert(ChatEntity(id, cardId, if (index > 0) "开场白 ${index + 1}" else card.name, opening?.id.orEmpty(), now, now))
        // 按 id 取开场白：卡开着改造结果时用工作台改写过的版本。
        (card.openings.firstOrNull { it.id == opening?.id } ?: opening)?.let {
            val text = Macros(settings.userName.value, card.name).render(it.text).trim()
            // MVU 初值存进开场楼层的快照，<initvar> 本身不留在正文里。
            val stat = if (Mvu.enabled(card)) Mvu.initial(card, text) ?: EMPTY else null
            val variables = stat?.let { FloorVariables(message = JsonObject(mapOf(Mvu.STAT to it))).encode() }
            messages.insert(MessageEntity(chatId = id, seq = 0, role = OPENING, content = Mvu.strip(text), createdAt = now, variables = variables))
        }
        return id
    }

    /**
     * 工作台改写了开场白、或老卡升级后第一次迁成「档案生效」之后，把这张卡已有对话的首楼换成当前生效的开场白；
     * 给了 [restore]（对话 id → 原文）就只把这些对话的首楼恢复成原文，[except] 里的对话不动。
     * 首楼的 MVU 初值快照跟着新首楼重算（[openingVariables]）；只有首楼的对话顺手清掉首楼挂的记录表 / 选项，
     * 免得残留按旧开场白填的内容。返回改过的对话 id → 改之前的首楼。
     */
    suspend fun syncOpenings(cardId: String, restore: Map<String, String>? = null, except: Set<String> = emptySet()): Map<String, String> {
        val card = card(cardId)
        val macros = Macros(settings.userName.value, card.name)
        // 卡里各开场白渲染后的全文（带 <initvar>，算初值用）和去掉变量块后的正文（用来认首楼是不是其中之一）。
        val rendered = card.openings.map { macros.render(it.text).trim() }
        val openingTexts = rendered.map { Mvu.strip(it) }
        val before = mutableMapOf<String, String>()
        for (chat in chats.forCard(cardId)) {
            if (chat.id in except) continue
            if (jobs[chat.id]?.isActive == true) continue
            val all = messages.all(chat.id)
            val first = all.firstOrNull()?.takeIf { it.seq == 0 && it.role == OPENING } ?: continue
            // 导入对话带哨兵 openingId、首楼是自带的自定义开场白；首楼文本对不上卡里任何开场白时
            // 跳过，绝不用第一个开场白把它覆盖掉（撤销改造按原文恢复，不受此限）。
            if (skipOpeningSync(chat.openingId, first.content, openingTexts, restore != null)) continue
            val raw = if (restore != null) restore[chat.id]?.let { text -> rendered.getOrNull(openingTexts.indexOf(text)) ?: text } ?: continue
            else rendered.getOrNull(card.openings.indexOfFirst { it.id == chat.openingId }.coerceAtLeast(0)) ?: continue
            val text = if (restore != null) restore.getValue(chat.id) else Mvu.strip(raw)
            if (text == first.content) continue
            messages.updateContent(first.id, text)
            openingVariables(card, raw, first.variables)?.let { messages.updateVariables(first.id, it) }
            if (all.size == 1) withContext(Dispatchers.IO) { memory.clearAt(chat.id, setOf(first.id), first.id) }
            before[chat.id] = first.content
        }
        return before
    }

    /** 整段对话导出成 ST 的 jsonl：楼层原文、每楼的 MVU 变量，外加首行 gorp_state 私有段（状态写不进时降级成老格式）。 */
    suspend fun exportChat(chatId: String, onStateMissing: (() -> Unit)? = null): Pair<String, String> {
        val chat = chats.get(chatId) ?: error("对话不存在")
        val card = chatCard(chat.id, chat.cardId)
        fun vars(text: String?) = text?.let { FloorVariables.decode(it).message.takeIf { vars -> vars.isNotEmpty() } }
        val all = messages.all(chatId)
        val floors = all.map { message ->
            val versions = Swipes.of(message).takeIf { it.size > 1 }.orEmpty()
            Transcript.Floor(message.role, message.content, vars(message.variables), message.createdAt, versions.map { it.content to vars(it.variables) }, message.swipeId)
        }
        val root = files ?: notes?.parentFile
        val state = if (root == null) null else withContext(Dispatchers.IO) {
            runCatching { StateBundle.collect(root, chatId, all.map { it.id }) }.getOrNull()
        }
        val gorpState = state?.let { runCatching { StateBundle.encode(it) }.getOrNull() }
        if (gorpState == null) onStateMissing?.invoke()
        val name = if (chat.title == card.name) card.name else "${card.name} - ${chat.title}"
        return "$name.jsonl" to Transcript.export(settings.userName.value.ifBlank { "你" }, card.name, floors, chat.createdAt, gorpState)
    }

    /** 把 ST 的 jsonl 导成这张卡的一段新对话，返回对话 id。带 gorp_state 私有段时按新楼 id 重映射写回各 Store。 */
    suspend fun importChat(cardId: String, text: String): String {
        val floors = Transcript.parse(text)
        check(floors.isNotEmpty()) { "没有可导入的楼层" }
        val state = StateBundle.readState(text)
        val card = card(cardId)
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        chats.insert(ChatEntity(id, cardId, "导入 · ${card.name}", IMPORTED_OPENING, now, now))
        val newIds = floors.mapIndexed { index, floor ->
            val variables = floor.variables?.let { FloorVariables(message = it).encode() }
            val swipes = Swipes.encode(floor.swipes.map { (text, vars) -> Swipes.Version(text, vars?.let { FloorVariables(message = it).encode() }) })
            messages.insert(MessageEntity(chatId = id, seq = index, role = floor.role, content = floor.text, createdAt = now, variables = variables, swipes = swipes, swipeId = floor.swipeId))
        }
        if (state != null) {
            val root = files ?: notes?.parentFile
            if (root != null) {
                val idMap = StateBundle.buildIdMap(state.floorIds, newIds)
                withContext(Dispatchers.IO) { runCatching { StateBundle.restore(root, id, state, idMap) } }
            }
        }
        return id
    }

    suspend fun deleteChat(id: String) {
        jobs[id]?.cancelAndJoin()
        chats.delete(id)
        withContext(Dispatchers.IO) {
            memory.delete(id); illustrator.delete(id)
            reviews?.delete(id); plans?.delete(id); threadsFile(id)?.delete(); branches?.forget(id); chatBooks?.delete(id)
        }
        state.update { it - id }
    }

    fun send(chatId: String, text: String) {
        if (jobs[chatId]?.isActive == true || text.isBlank()) return
        launchTurn(chatId) {
            keptSwipes.remove(chatId)
            append(chatId, "user", text.trim())
        }
    }

    /** 失败后原样重试；或在最后一楼是玩家消息时继续生成。变量结算失败时只重做结算。 */
    fun retry(chatId: String) {
        val current = state.value[chatId]
        if (current?.side == true) return dismissError(chatId)
        if (current?.settlement == true) launchSettlement(chatId) else launchTurn(chatId) {}
    }

    /** 一楼的构思原文；构思关着、或是有这功能之前的楼时 null。 */
    suspend fun planLog(chatId: String, messageId: Long): PlanLog.Entry? = withContext(Dispatchers.IO) { plans?.get(chatId, messageId) }

    /** 一楼的评审记录和现在的楼层原文；[last] 时才能按问题重写。 */
    data class Reviewed(val entry: Review.Log.Entry, val current: String, val last: Boolean)

    suspend fun reviewed(chatId: String, messageId: Long): Reviewed? = withContext(Dispatchers.IO) {
        val entry = reviews?.get(chatId, messageId) ?: return@withContext null
        val all = messages.all(chatId)
        val message = all.firstOrNull { it.id == messageId } ?: return@withContext null
        Reviewed(entry, message.content, all.last().id == messageId)
    }

    /**
     * 评审改坏了正文：用 [Review.Log.Entry.original] 把这一楼退回改前原文，并清掉这一楼的评审记录。
     * 返回是否真的恢复过（没有记录时 false）。只看文字，不重算变量/表格/纪要——见 G03 缺口。
     */
    suspend fun restoreReview(chatId: String, messageId: Long): Boolean {
        val entry = withContext(Dispatchers.IO) { reviews?.get(chatId, messageId) } ?: return false
        edit(messageId, entry.original)
        withContext(Dispatchers.IO) { reviews?.remove(chatId, messageId) }
        return true
    }

    /** 删掉最后一轮的回复，用同一条玩家输入重新生成；[feedback] 是玩家对这次重写的要求。 */
    fun regenerate(chatId: String, feedback: String? = null) = launchTurn(chatId, feedback?.trim()?.ifBlank { null }) {
        val all = messages.all(chatId)
        val lastUser = all.indexOfLast { it.role == "user" }
        if (lastUser >= 0 && lastUser < all.lastIndex) {
            all[lastUser + 1].takeIf { it.role == "assistant" }?.let { keptSwipes[chatId] = Swipes.of(it) }
            truncateFrom(chatId, all[lastUser + 1].seq)
        }
    }

    /**
     * 切到这一楼的上一版 / 下一版（[step] 为 -1 / 1）：正文、变量快照，以及这一版对应的记录表 / 候选选项一起换。
     * 切换前把当前楼这份（当前显示版）的表 / 选项收进当前版（切走不丢、切回也回得来），再从目标版取回写进 memory；
     * 目标版没有独立表快照时用该楼之前的中性基线兜底，至少不显示上一版正文算出的错版数据。
     * 超出范围返回 false，界面在最后一版再往右时改成重新生成。
     */
    suspend fun swipe(chatId: String, messageId: Long, step: Int): Boolean {
        if (jobs[chatId]?.isActive == true) return false
        val message = messages.get(messageId) ?: return false
        val versions = Swipes.of(message)
        val current = message.swipeId.coerceIn(versions.indices)
        val target = current + step
        val version = versions.getOrNull(target) ?: return false
        val alive = withContext(Dispatchers.IO) { messages.ids(chatId).toSet() }
        val currentMemory = withContext(Dispatchers.IO) { memory.load(chatId, alive) }
        // 切换前：把当前楼这份（当前显示版）的表 / 选项收进当前版，避免切走就丢。
        val currentTables = currentMemory.tables.lastOrNull { it.at == message.id }?.data
        val currentOptions = currentMemory.options?.takeIf { it.at == message.id }?.items
        val captured = SwipeState.capture(versions, current, currentTables, currentOptions)
        // 切换后：从目标版取回表 / 选项；目标版没存过表就用该楼之前的中性基线兜底。
        val tableBase = currentMemory.tablesBefore(message.id)
        val (nextTables, nextOptions) = SwipeState.restore(captured[target], tableBase)
        // 先把目标版状态写进 memory，再 updateSwipe 触发楼层刷新，保证界面重读 options 时已是新值。
        withContext(Dispatchers.IO) { memory.putVersionState(chatId, alive, message.id, nextTables, nextOptions) }
        messages.updateSwipe(message.id, version.content, version.variables, Swipes.encode(captured), target)
        bumpTables()
        dismissError(chatId)
        return true
    }

    fun stop(chatId: String) {
        jobs[chatId]?.cancel()
    }

    fun dismissError(chatId: String) = state.update { it - chatId }

    /** 从这一楼起全部删除。删的是玩家消息时返回它的文字，好放回输入框。 */
    suspend fun rewind(chatId: String, messageId: Long): String? {
        jobs[chatId]?.cancelAndJoin()
        val message = messages.get(messageId) ?: return null
        keptSwipes.remove(chatId)
        truncateFrom(chatId, message.seq)
        chats.touch(chatId, System.currentTimeMillis())
        dismissError(chatId)
        return message.content.takeIf { message.role == "user" }
    }

    /**
     * 删楼的统一入口（重写 / 回退共用）：按 [fromSeq] 截断楼层，再按存活楼回滚伏笔表、
     * 清掉评审孤儿记录和删掉楼层的插图。两条路都走这里，免得各写一套、漏掉某一类状态。
     */
    private suspend fun truncateFrom(chatId: String, fromSeq: Int) {
        messages.truncate(chatId, fromSeq)
        val alive = messages.all(chatId)
        withContext(Dispatchers.IO) {
            // 伏笔按楼层序号记账：存活楼数就是该保留到的最大楼号。
            threadsFile(chatId)?.let { Threads.rewind(it, alive.size) }
            reviews?.retain(chatId, alive.map { it.id }.toSet())
            plans?.retain(chatId, alive.map { it.id }.toSet())
        }
        // 删掉的楼带着插图一起清，图库不留没主的图和 PNG。
        pruneIllustrations(chatId)
    }

    suspend fun edit(messageId: Long, text: String) = messages.updateContent(messageId, text)

    /**
     * 编辑正文「改完重算状态」：把 [replyId] 传进精简版 [afterReply]（只跑填表 / 变量结算，
     * 跳过正文生成与插件里的插图重画、选项建议）。只允许最后一楼，中间楼由纯函数明确拒绝并提示。
     * 重算前先清该楼旧的表 / 选项快照，并把变量快照退回前一楼，避免拿编辑前算错的结果当起点累加。
     */
    suspend fun recomputeAfterEdit(chatId: String, replyId: Long) {
        launchTableTask(chatId, "重算状态") {
            val chat = chats.get(chatId) ?: return@launchTableTask
            val history = messages.all(chatId)
            val alive = history.map { it.id }
            val remembered = withContext(Dispatchers.IO) { memory.load(chatId, alive.toSet()) }
            val plan = EditRecompute.plan(alive, replyId, remembered)
            if (!plan.allowed) throw IllegalStateException(plan.reason ?: "这一楼不能重算状态")
            val index = history.indexOfFirst { it.id == replyId }
            val aliveSet = alive.toSet()
            // 清掉这一楼旧的表 / 选项：填表的幂等保护才不会跳过、也不会显示编辑前的错版选项。
            withContext(Dispatchers.IO) { memory.clearAt(chatId, aliveSet, replyId) }
            // 变量退回前一楼快照：settle 从正确基线算起，不会拿本楼旧快照继续累加。
            val baseVariables = history.take(index).lastOrNull { it.variables != null }?.variables
            messages.updateVariables(replyId, baseVariables)
            settled.remove(replyId)
            afterReply(chatId, chat.cardId, chatCard(chat.id, chat.cardId), replyId, withPlugins = false, tableBase = plan.tableBase)
            bumpTables()
        }.join()
    }

    /**
     * 卡片页面改某一楼（TavernHelper 的 setChatMessage）。开场楼层带 [swipe] 时换成那个开场白，
     * 像酒馆里左右滑开场白一样：正文、MVU 初值、对话标题一起换。
     */
    suspend fun setMessage(chatId: String, index: Int, text: String?, swipe: Int?) {
        if (jobs[chatId]?.isActive == true) return
        val chat = chats.get(chatId) ?: return
        val message = messages.all(chatId).getOrNull(index) ?: return
        val card = chatCard(chat.id, chat.cardId)
        val opening = swipe?.let { card.openings.getOrNull(it) }
        if (message.role == OPENING && opening != null) {
            val rendered = Macros(settings.userName.value, card.name).render(opening.text).trim()
            messages.updateContent(message.id, Mvu.strip(rendered))
            if (Mvu.enabled(card)) {
                val stat = Mvu.initial(card, rendered) ?: EMPTY
                messages.updateVariables(message.id, FloorVariables(message = JsonObject(mapOf(Mvu.STAT to stat))).encode())
            }
            chats.setOpening(chatId, opening.id, if (swipe > 0) "开场白 ${swipe + 1}" else card.name)
        } else if (text != null) {
            messages.updateContent(message.id, text)
        }
        chats.touch(chatId, System.currentTimeMillis())
    }

    /**
     * 卡片页面写变量（replaceVariables / Mvu.replaceMvuData）：message 换掉第 [index] 楼的 message 变量，
     * chat 换掉最新快照的 local，global 换掉全局变量。
     * 生成中不直接写（免得和结算抢同一楼），排进 [variableQueue]，这一轮的任务结束（落楼、结算完）后再写；
     * 不再报错，卡片那边也就不会出「变量没存上」。没给楼层的 message 写入在排队时就定下是哪一楼。
     * [queue] 为 false 时（状态面板里玩家手改）生成中照旧明确拒绝，免得提示「已保存」其实还没写。
     */
    suspend fun setVariables(chatId: String, type: String, index: Int?, value: JsonObject, queue: Boolean = true) {
        if (jobs[chatId]?.isActive == true) {
            check(queue) { "正在生成，稍后再写变量" }
            val at = if (type == "message") index ?: messages.all(chatId).lastIndex else index
            if (variableQueue.put(chatId, VariableQueue.Write(type, at, value))) scope.launch { flushVariables(chatId) }
            return
        }
        writeVariables(chatId, type, index, value)
    }

    /** 等这一轮的任务（连着起的也等）都结束，把排着的变量按顺序写进去。 */
    private suspend fun flushVariables(chatId: String) {
        while (true) {
            val job = jobs[chatId]?.takeIf { it.isActive } ?: break
            job.join()
        }
        for (write in variableQueue.drain(chatId)) {
            try {
                writeVariables(chatId, write.type, write.index, write.value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "排队的变量没写进去：${e.message}")
            }
        }
    }

    private suspend fun writeVariables(chatId: String, type: String, index: Int?, value: JsonObject) {
        val history = messages.all(chatId)
        fun floorAt(i: Int) = FloorVariables.decode(history.take(i + 1).lastOrNull { it.variables != null }?.variables)
        when (type) {
            "global" -> globals.save(value)
            "message" -> {
                val at = index ?: history.lastIndex
                val message = history.getOrNull(at) ?: error("第 $at 楼不存在")
                messages.updateVariables(message.id, FloorVariables(floorAt(at).local, value).encode())
            }
            "chat" -> {
                val message = history.lastOrNull() ?: error("对话是空的")
                messages.updateVariables(message.id, FloorVariables(value, floorAt(history.lastIndex).message).encode())
            }
            else -> error("不支持的变量类型：$type")
        }
    }

    /** 第 [index] 楼的显示文本：用这一楼及之前最近的变量快照渲染。不需要渲染或渲染失败时返回 null（显示原文）。 */
    suspend fun display(chatId: String, history: List<MessageEntity>, index: Int): String? {
        val chat = chats.get(chatId) ?: return null
        val card = chatCard(chat.id, chat.cardId)
        if (!MessageRenderer.needed(card, history[index].content)) return null
        val floor = FloorVariables.decode(history.take(index + 1).lastOrNull { it.variables != null }?.variables)
        return try {
            withContext(Dispatchers.Default) {
                val variables = TemplateVariables(globals.load(), floor.local, floor.message)
                // 显示用原文：变量块和状态栏占位留给卡片正则处理。
                // Turn 走缓存：原来每渲染一楼都要把整段历史重新过一遍正则，几千楼时是平方级的开销。
                val list = turns(history).toMutableList()
                list[index] = list[index].copy(text = history[index].content)
                MessageRenderer.render(card, settings.userName.value, list, index, templates, variables, chatId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "显示渲染失败：${e.message}")
            null
        }
    }

    /** 卡片 HTML 页面看到的聊天和变量。 */
    suspend fun frameData(chatId: String, history: List<MessageEntity>): JsonObject? {
        val chat = chats.get(chatId) ?: return null
        val card = chatCard(chat.id, chat.cardId)
        val user = settings.userName.value.ifBlank { "你" }
        val macros = Macros(settings.userName.value, card.name)
        // 几千楼的对话整段塞进 JSON 会有好几 MB，光序列化就要几百毫秒、还整份驻留内存；
        // 卡片页面只看最近这一屏，超过这个数的旧楼只留角色和变量，正文留空。
        val firstText = (history.size - FRAME_TEXT_FLOORS).coerceAtLeast(0)
        val frames = history.mapIndexed { index, message ->
            val floor = message.variables?.let(FloorVariables::decode)
            val opening = message.seq == 0 && message.role == OPENING && card.openings.size > 1
            CardFrames.FrameMessage(
                if (message.role == "user") "user" else "assistant",
                if (message.role == "user") user else card.name,
                if (index >= firstText) message.content else "",
                floor?.message,
                swipes = if (opening) card.openings.map { Mvu.strip(macros.render(it.text).trim()) } else null,
                swipeId = if (opening) card.openings.indexOfFirst { it.id == chat.openingId }.coerceAtLeast(0) else 0,
            )
        }
        val local = FloorVariables.decode(history.lastOrNull { it.variables != null }?.variables).local
        return CardFrames.data(frames, local, globals.load(), user, card.name, chatId, worldbooks(chat.cardId), truncatedBefore = firstText)
    }

    private fun launchTurn(chatId: String, feedback: String? = null, prepare: suspend () -> Unit) {
        if (jobs[chatId]?.isActive == true) return
        state.update { it + (chatId to Generation()) }
        val meter = Meter().also { meters[chatId] = it }
        jobs[chatId] = scope.launch(meter) {
            var text = ""
            var snapshot: String? = null
            var replied: Long? = null
            try {
                prepare()
                val chat = chats.get(chatId) ?: return@launch
                val setup = setups.get(chat.cardId)
                val config = writer(chat.cardId)
                if (!config.ready) throw IllegalStateException("先在设置里填好模型和 API Key")
                val history = messages.all(chatId)
                val latest = history.lastOrNull()
                if (latest?.role != "user") { state.update { it - chatId }; return@launch }
                // 变量从上一楼的快照算起：重试、重新生成都基于同一份状态，不会重复累加。
                val base = FloorVariables.decode(history.dropLast(1).lastOrNull { it.variables != null }?.variables)
                val card = chatCard(chat.id, chat.cardId)
                val profile = profile(chat.cardId)
                // 只发最近几轮原文，更早的由记录表（含纪要表）代替；旧版遗留的总结文字照旧作为前情纪要。
                val remembered = withContext(Dispatchers.IO) { memory.load(chatId, history.map { it.id }.toSet()) }
                val start = windowStart(history, setup.window)
                // 窗口按轮算、轮可以很长：再按字符预算裁一次，免得一次请求顶爆上下文。
                // Turn 走缓存，几千楼时这里不再对每一楼重跑一遍正则。
                val allTurns = turns(history)
                val (turns, dropped) = Stages.fitBudget(allTurns.subList(start, allTurns.size))
                val older = olderSummaries(history.map { it.id }, start + dropped, remembered.summaries)
                // 表格条目：蓝灯常驻，绿灯扫玩家这轮输入 + 最近 scanDepth 楼（构思之后再加上构思）。
                val lights = TableLights.entries(sheets(chat.cardId), remembered.latestTables)
                val scan = turns.takeLast((card.book?.scanDepth ?: DEFAULT_SCAN) + 1).joinToString("\n") { it.text }
                val recall = Stages.memory(older, lights, scan)
                val threads = threadsFile(chatId)?.let { Threads(it, history.size + 1) }
                val world = PromptBuilder.World.of(base.local, base.message, setup.worldConditions)
                val tools = if (setup.tools) storyTools(chatId, card, setup, history, base, remembered, sheets(chat.cardId), threads) else null
                if (tools != null) withContext(Dispatchers.Default) { PromptBuilder.activation(card, turns, world) }.let { activation ->
                    tools.inPrompt = activation.all.map { it.raw }.toSet()
                    tools.overflow = activation.overflow.map { it.raw }.toSet()
                    tools.tablesInPrompt = TableLights.active(lights, scan).map { it.id }.toSet()
                }
                val rewrite = feedback?.let { "【重写要求】玩家对上一版回复不满意，这一版要做到：$it" }
                // 只有构思查资料；构思关着时正文自己查。
                val writeTools = tools.takeUnless { setup.plan.enabled }
                val checkNote = Checks.writeNote(latest.content, sheets(chat.cardId).any { DiceTables.kindOf(it) == DiceTables.Kind.CHECK } && checksOn(chat.cardId, card))
                val pluginTurn = plugins?.let { BuiltinPlugin.Turn(chatId, chat.cardId, card, setup, history, pluginContext(chatId, card, history), memory = remembered) }
                val pluginNotes = if (plugins != null && pluginTurn != null) plugins.promptNotes(pluginTurn) {
                    state.update { it + (chatId to Generation(phase = "插件")) }
                    stage(chatId, "插件")
                } else null
                val pluginTools = if (tools != null && plugins != null && pluginTurn != null) plugins.tools(pluginTurn) else emptyList()
                // 有按行进世界书的表格行才要构思写 <recall>。
                val recallOn = lights.any { it.row != null }
                val planned = if (setup.plan.enabled) plan(chatId, card, setup, turns, history, recall, guide(setup.plan, profile?.plan, personOf(setup, profile, card)), listOfNotNull(threads?.note(), rewrite, pluginNotes).joinToString("\n\n").ifBlank { null }, tools, pluginTools, world, recallOn = recallOn) else null
                val plan = planned?.text
                // 构思召回的行和本轮扫到的绿灯合并：召回的另起一段（既定事实），表格那段跳过它们，同一行只给一次。
                val recalled = Recall.of(planned, lights)
                if (recalled.unknown.isNotEmpty()) Log.w(TAG, "构思召回里认不出：${recalled.unknown.joinToString("、")}")
                // 召回没写、写了空的、认出几条：每轮都打一行，召回栏没出现时才分得清是哪种。
                planned?.let { Recall.report(recallOn, it.recall, recalled) }?.let { Log.i(TAG, it) }
                recalls.update { it + (chatId to recalled.items) }
                val writeMemory = if (planned == null) recall else Stages.memory(older, lights, scan + "\n" + planned.text, recalled.ids)
                // 评审开着：正文照样流式请求（不会撞上网关超时，停了也留得住已写的），但只在后台拼，界面只看进度。
                val hidden = setup.review.enabled
                state.update { it + (chatId to Generation.writing("", hidden)) }
                stage(chatId, "正文")
                val notes = listOfNotNull(
                    writeMemory,
                    Recall.note(recalled),
                    plan?.let { "【本轮构思（参考，不要照抄或复述）】\n$it" },
                    if (Mvu.enabled(card)) lastChanges(history) else null,
                    checkNote,
                    rewrite,
                    pluginNotes,
                    writeTools?.let { listOfNotNull(WRITE_TOOLS, it.mustReadNote()).joinToString("\n\n") },
                ).joinToString("\n\n").ifBlank { null }
                val built = withContext(Dispatchers.Default) {
                    PromptBuilder.compose(card, settings.userName.value, turns, templates, TemplateVariables(globals.load(), base.local, base.message), chatId, notes, writePreset(chat.cardId, profile), settings.persona.value,
                        // 世界书目录整局不变，跟着正文的常驻部分放在最前面。
                        lead = listOfNotNull(writeLead(setup, profile, card), writeTools?.catalog()).joinToString("\n\n").ifBlank { null }, legacyWorld = setup.worldLegacy, world = world,
                    )
                }
                built.errors.forEach { Log.w(TAG, "模板：$it") }
                prompts[chatId] = PromptRecord(built.prompt, built.activated.map { it.raw }.toSet(), System.currentTimeMillis())
                built.variables?.let {
                    messages.updateVariables(latest.id, FloorVariables(it.local, it.message).encode())
                    globals.save(it.global)
                }
                snapshot = built.variables?.let { FloorVariables(it.local, it.message).encode() }
                if (writeTools != null) {
                    writeTools.inPrompt = built.activated.map { it.raw }.toSet()
                    text = agent.run(
                        config, built.prompt, writeTools.all + pluginTools,
                        onCall = { label -> state.update { it + (chatId to Generation(phase = "查资料 · $label")) } },
                        onText = { delta -> text = delta; state.update { it + (chatId to Generation.writing(delta, hidden)) } },
                        maxCalls = WRITE_CALLS,
                        localCalls = WRITE_LOCAL_CALLS,
                    ) { it }
                } else {
                    client.stream(config, built.prompt).collect { delta ->
                        text += delta
                        state.update { it + (chatId to Generation.writing(text, hidden)) }
                    }
                }
                if (text.isBlank()) throw IllegalStateException("模型没有返回正文")
                val reviewed = if (setup.review.enabled) review(chatId, card, setup, turns, plan, guide(setup.write, profile?.write, personOf(setup, profile, card)), guide(setup.review, profile?.reviewGuide, personOf(setup, profile, card)), text, retag = profile != null, world = world,
                    variables = built.variables ?: TemplateVariables(globals.load(), base.local, base.message), books = tools?.reading.orEmpty(),
                ) else null
                reviewed?.let { text = it.text }
                val story = Illustrator.markers(text.trim()).second
                val reply = if (Mvu.enabled(card)) Mvu.withPlaceholder(story) else story
                replied = withContext(NonCancellable) { append(chatId, "assistant", reply, snapshot).also { keepSwipes(chatId, it, reply, snapshot) } }
                planned?.let { p ->
                    withContext(Dispatchers.IO) { plans?.put(chatId, replied, PlanLog.Entry(p.raw, p.recall, recalled.items.map { it.key }, recalled.unknown, System.currentTimeMillis())) }
                }
                reviewed?.takeIf { it.verdict != null }?.let { outcome ->
                    withContext(Dispatchers.IO) { reviews?.put(chatId, replied, Review.Log.Entry(outcome.original, outcome.verdict?.score, outcome.verdict?.issues.orEmpty(), outcome.applied, System.currentTimeMillis())) }
                }
                afterReply(chatId, chat.cardId, card, replied)
                state.update { it - chatId }
                // 一轮的正文、变量、表、插图都齐了再自动验收：报告不弹给人看，查出不一致就自己重做。
                // 另起一个兄弟任务等主任务收尾——修复要占用同一个对话任务槽，在还活着的主任务里跑会 join 自己。
                val self = currentCoroutineContext()[Job]
                scope.launch {
                    self?.join()
                    autoAudit(chatId, replied)
                }
            } catch (e: CancellationException) {
                // 停止：已经写出来的部分照样落楼（不结算变量，下一轮沿用之前的状态）。
                withContext(NonCancellable) {
                    val story = Illustrator.markers(text.trim()).second
                    if (replied == null && story.isNotBlank()) runCatching { append(chatId, "assistant", story, snapshot).also { keepSwipes(chatId, it, story, snapshot) } }
                }
                state.update { it - chatId }
            } catch (e: Exception) {
                Log.w(TAG, "生成失败", e)
                val message = Failures.of("生成失败", e)
                state.update { it + (chatId to if (replied != null) Generation(error = Failures.of("${state.value[chatId]?.phase ?: "结算"}失败", e), settlement = true) else Generation(error = message)) }
            } finally {
                if (meters[chatId] === meter) meters.remove(chatId)
                meter.round().takeIf { it.requests > 0 }?.let { round -> rounds.update { it + (chatId to round) } }
            }
        }
    }

    /** 新回复接在重新生成前的各版本后面，成为最后一版。 */
    private suspend fun keepSwipes(chatId: String, id: Long, content: String, variables: String?) {
        val old = keptSwipes.remove(chatId) ?: return
        val versions = old + Swipes.Version(content, variables)
        messages.updateSwipe(id, content, variables, Swipes.encode(versions), versions.lastIndex)
    }

    /** 从哪一楼起发原文：最近 [window] 轮；更早的由纪要表和其它记录表代替。 */
    private fun windowStart(history: List<MessageEntity>, window: Int): Int =
        recallWindowStart(history.indices.filter { history[it].role == "user" }, window)

    /**
     * 正文评审：打分，就地改掉硬伤、语病和 AI 味（只输出改动），卡适配过就顺手统一标签。失败就用原文，不挡落楼。
     * 返回的正文就是楼层原文；改前原文和分数落楼后记进评审记录。
     */
    private suspend fun review(
        chatId: String, card: CharacterCard, setup: CardSetups.Setup, turns: List<Turn>, plan: String?, rules: String?, guidance: String?, text: String, retag: Boolean,
        world: PromptBuilder.World = PromptBuilder.World(), variables: TemplateVariables? = null, books: List<Agent.Tool> = emptyList(),
    ): Review.Outcome {
        val tagged = if (retag) Review.retag(text) else text
        val config = model(setup, setup.review)
        if (!config.ready || text.length < REVIEW_MIN) return Review.Outcome(tagged, text, null, 0)
        state.update { it + (chatId to Generation(phase = "评审", draft = text)) }
        stage(chatId, "评审")
        return try {
            val previous = turns.dropLast(1).takeLast(REVIEW_TURNS).joinToString("\n\n") { it.text }.ifBlank { null }
            val prompt = Review.prompt(context(chatId, card, staged(card, turns, world), turns, emptyList(), variables = variables).copy(history = previous), plan, rules, tagged, stageSkills(StagePresets.REVIEW, setup.review), guidance)
            val verdict = agent.run(config, prompt, books, onCall = { label -> state.update { it + (chatId to Generation(phase = "评审 · $label", draft = text)) } }, onText = {}, maxCalls = 0, localCalls = STAGE_LOCAL_CALLS) { Review.parse(it) }
            val (fixed, applied) = Review.apply(tagged, verdict.fixes)
            Review.Outcome(fixed, text, verdict, applied)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "评审失败：${e.message}")
            Review.Outcome(tagged, text, null, 0)
        }
    }

    /** 构思阶段：列出相关前情，规划本轮走向。失败不挡正文。 */
    private suspend fun plan(
        chatId: String, card: CharacterCard, setup: CardSetups.Setup, turns: List<Turn>, history: List<MessageEntity>, recall: String?, guidance: String?, notes: String?, tools: StoryTools?, extra: List<Agent.Tool>,
        world: PromptBuilder.World = PromptBuilder.World(), recallOn: Boolean = false,
    ): Stages.Planned? {
        val config = model(setup, setup.plan)
        if (!config.ready) return null
        state.update { it + (chatId to Generation(phase = "构思")) }
        stage(chatId, "构思")
        return try {
            val activation = withContext(Dispatchers.Default) { PromptBuilder.activation(card, turns, world) }
            tools?.inPrompt = activation.all.map { it.raw }.toSet()
            tools?.overflow = activation.overflow.map { it.raw }.toSet()
            val prompt = withContext(Dispatchers.Default) {
                Stages.plan(
                    context(chatId, card, activation, turns, turns, history, triggered = true), recall, turns.last().text, guidance, tools != null, tools?.catalog(),
                    stageSkills(StagePresets.PLAN, setup.plan), listOfNotNull(notes, tools?.mustReadNote()).joinToString("\n\n").ifBlank { null }, recall = recallOn,
                )
            }
            if (tools == null) return Stages.planned(ask(config, prompt))
            agent.run(config, prompt, tools.all + extra, onCall = { label -> state.update { it + (chatId to Generation(phase = "构思 · $label")) } }, maxCalls = PLAN_CALLS, localCalls = PLAN_LOCAL_CALLS) {
                Stages.planned(it) ?: throw IllegalStateException("构思是空的")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "构思失败：${e.message}")
            null
        }
    }

    /**
     * 正文落楼之后：结算 MVU 变量、填表（攒够轮数时顺带写定期更新的纪要表）、插件（插图等）。
     * [withPlugins] 为 false 时是「编辑重算状态」的精简版：只跑前三步，跳过插件（不重画插图），
     * 也不重新生成正文；[tableBase] 非空时作为重填记录表的起点（编辑重算传纯函数算出的中性基线）。
     *
     * 变量结算先做：插件拿到的 ctx 是结算后的快照。之后填表和插件**并行**：
     * 两边都不改正文，读的是同一份楼层内容，差别只在提示词，插图的图和填表的表也写在不同地方。
     * 插图那一步要等生图接口返回，串着跑就是白等它。
     */
    private suspend fun afterReply(
        chatId: String,
        cardId: String,
        card: CharacterCard,
        replyId: Long,
        withPlugins: Boolean = true,
        tableBase: dev.gorp.app.data.memory.TableData? = null,
    ) {
        val setup = setups.get(cardId)
        val sheets = sheets(cardId)
        val profile = profile(cardId)
        var history = messages.all(chatId)
        var index = history.indexOfFirst { it.id == replyId }
        if (index < 0) return
        val alive = history.map { it.id }.toSet()
        val remembered = withContext(Dispatchers.IO) { memory.load(chatId, alive) }
        // 填表落在哪一层：默认就是这条回复；开了「最新层不填表」就落在上一条回复（重 roll 最新楼层不白填）。
        // 编辑重算（tableBase 非空）是明确要重做这一楼，不受影响。
        val fillIndex = if (setup.skipLatest && tableBase == null) (index - 1 downTo 0).firstOrNull { history[it].role == "assistant" } else index
        val aliveList = history.map { it.id }
        // 每张表按自己的频率到期才填（纪要默认每 5 层、其余每层），到期的一起交给填表。
        val targets = if (fillIndex == null) emptyList() else TableSchedule.due(sheets, setup.frequencies, setup.fillEvery, fillIndex + 1) { TableSchedule.lastFilled(aliveList, remembered.tables, it) }
        val recap = targets.filter { TableSchedule.frequency(it, setup.frequencies, setup.fillEvery) > 1 }
        val fill = fillIndex != null && setup.update.enabled && targets.isNotEmpty() && remembered.tables.none { it.at == history[fillIndex].id }
        if (Mvu.enabled(card) && replyId !in settled) {
            phase(chatId, "变量结算")
            settle(chatId, cardId, card, replyId)
            settled += replyId
            // 结算改的是这一楼的消息变量：重新读一遍。填表的模板、提示词都要看结算后的状态，
            // 拿结算前的列表填空表，等于表按旧变量写、变量按新正文算，两边对不上。
            val fresh = messages.all(chatId)
            val at = fresh.indexOfFirst { it.id == replyId }
            if (at >= 0) {
                history = fresh
                index = at
            }
        }
        coroutineScope {
            // 阶段名挂在协程上：并行时两边的 token 各记各的，用量面板不会把填表的算进插图。
            val tables = async {
                if (fill) withContext(StageName("填表")) {
                    val books = books(chatId, card, setup, history.subList(0, fillIndex!! + 1), sheets)
                    phase(chatId, "填表")
                    val spanFrom = recap.minOfOrNull { TableSchedule.lastFilled(aliveList, remembered.tables, it) }
                    fillTables(chatId, card, setup, targets, history, fillIndex!!, alive, updateGuide(profile?.update, profile?.summary), base = tableBase, books = books, recap = recap, recapFrom = spanFrom)
                }
            }
            val others = async {
                if (!withPlugins) return@async
                val host = plugins ?: return@async
                // 重新读一次：变量结算改过这一楼，插件看到的是结算后的。
                val latest = messages.all(chatId)
                val at = latest.indexOfFirst { it.id == replyId }
                if (at < 0) return@async
                host.afterReply(BuiltinPlugin.Turn(chatId, cardId, card, setup, latest.subList(0, at + 1), pluginContext(chatId, card, latest), replyId = replyId, phase = { phase(chatId, it) }))
            }
            tables.await()
            others.await()
        }
    }

    /** 交给插件的这一局：卡名、玩家名、最新输入；有 chat 权限的再给最近几楼和变量。 */
    fun pluginContext(chatId: String, card: CharacterCard, history: List<MessageEntity>): PluginHost.Ctx {
        val user = settings.userName.value
        val base = JsonObject(
            mapOf(
                "chatId" to JsonPrimitive(chatId),
                "card" to JsonPrimitive(card.name),
                "user" to JsonPrimitive(user),
                "input" to JsonPrimitive(history.lastOrNull { it.role == "user" }?.content.orEmpty()),
                "floor" to JsonPrimitive(history.size),
            ),
        )
        val stat = FloorVariables.decode(history.lastOrNull { it.variables != null }?.variables).message[Mvu.STAT] as? JsonObject
        val recent = history.takeLast(PLUGIN_FLOORS).map { message ->
            val player = message.role == "user"
            JsonObject(
                mapOf(
                    "role" to JsonPrimitive(if (player) "user" else "assistant"),
                    "name" to JsonPrimitive(if (player) user else card.name),
                    "text" to JsonPrimitive(Mvu.forPrompt(message.content).take(PLUGIN_TEXT)),
                ),
            )
        }
        val full = JsonObject(base + mapOf("history" to JsonArray(recent), "variables" to (stat?.let(Mvu::withoutMeta) ?: kotlinx.serialization.json.JsonNull)))
        return PluginHost.Ctx(base, full)
    }

    /** 打开对话里的插件面板时用的上下文。 */
    suspend fun pluginContext(chatId: String): PluginHost.Ctx? {
        val chat = chats.get(chatId) ?: return null
        return pluginContext(chatId, chatCard(chat.id, chat.cardId), messages.all(chatId))
    }

    private fun phase(chatId: String, label: String) {
        stage(chatId, label)
        state.update { it + (chatId to Generation(settlement = true, phase = label)) }
    }

    /** 之后的模型请求记在哪个阶段名下（只给前台回合计量）。 */
    private fun stage(chatId: String, label: String) {
        meters[chatId]?.stage = label
    }

    /**
     * AI 重填某一楼的记录表：以该楼之前最近一次填表结果（tablesBefore）为起点重跑填表并覆盖该楼，
     * 绝不拿上一轮填错的数据当起点累加。只允许重填最后一楼，中间楼明确拒绝并提示先回退。
     * [guidance] 是「上次哪里填错了」，复用 [Stages.update] 的 guidance 参数；挂 [Meter] 计用量、切 [phase]。
     */
    suspend fun refillTables(chatId: String, replyId: Long, guidance: String? = null) {
        if (jobs[chatId]?.isActive == true) return
        launchTableTask(chatId, "重填表") {
            val chat = chats.get(chatId) ?: return@launchTableTask
            val card = chatCard(chat.id, chat.cardId)
            val setup = setups.get(chat.cardId)
            val history = messages.all(chatId)
            val index = history.indexOfFirst { it.id == replyId }
            val alive = history.map { it.id }
            val remembered = withContext(Dispatchers.IO) { memory.load(chatId, alive.toSet()) }
            val plan = TableRefill.plan(alive, replyId, remembered)
            if (!plan.allowed) throw IllegalStateException(plan.reason ?: "这一楼不能重填")
            val regular = sheets(chat.cardId).filterNot { it.periodic }
            if (regular.isEmpty()) throw IllegalStateException("这张卡没有可重填的记录表")
            if (!model(setup, setup.update).ready) throw IllegalStateException("先在设置里填好模型和 API Key")
            phase(chatId, "重填表")
            fillTables(chatId, card, setup, regular, history, index, alive.toSet(), guidance, base = plan.base, books = books(chatId, card, setup, history.subList(0, index + 1), sheets(chat.cardId)))
            bumpTables()
        }.join()
    }

    /**
     * 手改某一楼的记录表：先过一遍 [TableSql.validate] 的约束校验，合法就存成该楼的
     * `Tables(at = replyId)`。手改不改消息，存完自增 [tableRevision] 让状态面板重新读表；
     * 正在生成时不动，免得冲掉流式状态。
     */
    fun editTables(chatId: String, replyId: Long, data: TableData) {
        if (jobs[chatId]?.isActive == true) return
        scope.launch {
            val cardId = chats.get(chatId)?.cardId ?: return@launch
            val failures = TableSql.validate(sheets(cardId), data)
            if (failures.isNotEmpty()) {
                state.update { it + (chatId to Generation(error = "手改没保存：${failures.joinToString("；")}", side = true)) }
                return@launch
            }
            val alive = messages.ids(chatId).toSet()
            withContext(Dispatchers.IO) { memory.putTables(chatId, alive, MemoryStore.Tables(replyId, data)) }
            bumpTables()
        }
    }

    private suspend fun fillTables(
        chatId: String,
        card: CharacterCard,
        setup: CardSetups.Setup,
        sheets: List<Sheet>,
        history: List<MessageEntity>,
        index: Int,
        alive: Set<Long>,
        guidance: String?,
        base: TableData? = null,
        books: List<Agent.Tool> = emptyList(),
        recap: List<Sheet> = emptyList(),
        /** 定期表要看的剧情从第几条消息起（含）；null 取最近 [setup.window] 轮。最多回看 [RECAP_FLOORS] 层。 */
        recapFrom: Int? = null,
    ) {
        val span = recap.takeIf { it.isNotEmpty() }?.let {
            val from = (recapFrom ?: index + 1 - setup.window.coerceAtLeast(1) * 2).coerceIn(maxOf(0, index + 1 - RECAP_FLOORS), index)
            Stages.transcript(history.subList(from, index + 1).map(::turn), card.name, settings.userName.value)
        }
        val data = runFill(chatId, card, setup, sheets, history, index, alive, guidance, base, books, recap, span)
        withContext(Dispatchers.IO) { memory.putTables(chatId, alive, MemoryStore.Tables(history[index].id, data, sheets.map { it.name })) }
    }

    /** 跑填表请求（含失败重试）并返回写完的表，不落盘。[storyText] 非空时用它代替这一楼的正文（手动填表多层合并）。 */
    private suspend fun runFill(
        chatId: String,
        card: CharacterCard,
        setup: CardSetups.Setup,
        sheets: List<Sheet>,
        history: List<MessageEntity>,
        index: Int,
        alive: Set<Long>,
        guidance: String?,
        base: TableData?,
        books: List<Agent.Tool>,
        recap: List<Sheet>,
        recapSpan: String?,
        storyText: String? = null,
    ): TableData {
        val replyId = history[index].id
        val config = model(setup, setup.update)
        val story = storyText ?: Tags.content(Mvu.forPrompt(history[index].content))
        // 结算已经先跑过，这里的快照是这一楼结算后的变量：填表和结算对同一份状态，表里的数和变量才不会是两套。
        val stat = if (Mvu.enabled(card)) {
            FloorVariables.decode(history.take(index + 1).lastOrNull { it.variables != null }?.variables).message[Mvu.STAT] as? JsonObject
        } else {
            null
        }
        val recent = history.take(index + 1).takeLast(STAGE_TURNS).map(::turn)
        val context = context(chatId, card, staged(card, recent, worldOf(setup, history.take(index + 1))), recent, recent.dropLast(1), history.take(index + 1))
        // 重填时显式传 plan.base；正常落楼则用 load 之后的 tablesBefore（两者都不含该楼旧数据）。
        var data = base ?: withContext(Dispatchers.IO) { memory.load(chatId, alive) }.tablesBefore(replyId)
        var feedback: String? = null
        var reply = ""
        val checks = chats.get(chatId)?.cardId?.let { checksOn(it, card) } ?: false
        // 第几轮：到这一楼为止玩家发过几次话（开场白不算）。
        val round = history.take(index + 1).count { it.role == "user" }
        for (attempt in 1..SETTLE_ATTEMPTS) {
            val prompt = Stages.update(context, sheets, data, story, guidance, feedback, stageSkills(StagePresets.UPDATE, setup.update), checks, round, stat, recap, recapSpan)
            reply = stageAsk(chatId, "填表", config, prompt, books)
            // 回复里除了 SQL 还有候选行动：解析前先把 <options> 切掉，免得那几行被当成语句去执行。
            val applied = TableSql.apply(sheets, data, Sheets.extract(Tags.withoutOptions(reply)).orEmpty())
            applied.warnings.forEach { Log.w(TAG, "填表建表：$it") }
            data = applied.data
            if (applied.failures.isEmpty()) {
                // 候选行动条数或检定条数不对：交回去只重写建议表（截断补不出缺的检定条，也分不清该留哪几条）。最后一次还不对就照用。
                feedback = Checks.problem(sheets, data, checks) ?: break
                Log.w(TAG, "填表：$feedback")
                continue
            }
            feedback = applied.failures.joinToString("\n")
            applied.failures.forEach { Log.w(TAG, "填表：$it") }
        }
        return data
    }

    /**
     * 最近一次验收报告（按楼记）：一轮结束后自动验收会写进来，手动打开面板先看它，不再白烧一次请求。
     * 只留最后一楼：更早的报告跟不上后来的重填 / 重算，看了反而误导。
     */
    @Volatile
    private var lastAudit: Pair<Long, Audit.Report>? = null

    fun cachedAudit(messageId: Long): Audit.Report? = lastAudit?.takeIf { it.first == messageId }?.second

    /**
     * 验收：这一楼的正文、变量、记录表、插图都产出之后，单独读一遍，看四样对不对得上。
     * 只读，不给写工具；报告交给 [autoAudit] 自动执行，面板只是回看。用评审那套模型：同一双眼睛，不再多开一个阶段设置。
     */
    suspend fun audit(chatId: String, messageId: Long): Audit.Report {
        val chat = chats.get(chatId) ?: throw IllegalStateException("对话不存在")
        val card = chatCard(chat.id, chat.cardId)
        val setup = setups.get(chat.cardId)
        val config = model(setup, setup.review)
        check(config.ready) { "先在设置里填好模型和 API Key" }
        val history = messages.all(chatId)
        val index = history.indexOfFirst { it.id == messageId }
        check(index >= 0) { "这一楼已经删了" }
        val story = Tags.content(Mvu.forPrompt(history[index].content))
        val floor = FloorVariables.decode(history.take(index + 1).lastOrNull { it.variables != null }?.variables)
        val stat = if (Mvu.enabled(card)) floor.message[Mvu.STAT] as? JsonObject else null
        val remembered = withContext(Dispatchers.IO) { memory.load(chatId, history.map { it.id }.toSet()) }
        // 这一楼填过表就用它的结果；没填过（填表关着，或这一楼没跑成）就看填之前那份。
        val data = remembered.tables.lastOrNull { it.at <= messageId }?.data ?: remembered.tablesBefore(messageId)
        val images = imagesAt(chatId, messageId).filter { it.done }
            .map { "锚在「${it.anchor.orEmpty().take(30)}」：${it.prompt.take(160)}" }
        val report = Audit.parse(ask(config, Audit.prompt(story, stat, Sheets.forUpdate(sheets(chat.cardId), data), images)))
        lastAudit = messageId to report
        return report
    }

    /**
     * 一轮结束后的自动验收：不弹面板、不给人看，读完报告就按里面的动作自己重做。
     * 只做一轮、不再验第二次——来回修容易越改越偏；失败只记日志，正文和已落楼的表都不动。
     * 重跑的是已经验证过的 [refillTables] / [recomputeAfterEdit] / [redraw]，不让验收模型直接握写工具。
     */
    private suspend fun autoAudit(chatId: String, replyId: Long) {
        try {
            // 插图是异步画的：等它落定再读，最多等 45 秒；等不到就按「没有图」跳过这一段。
            for (i in 0 until 15) {
                if (imagesAt(chatId, replyId).none { it.status == Record.PENDING }) break
                delay(3000)
            }
            val report = audit(chatId, replyId)
            val fixes = report.actions.mapNotNull { it.fix }.toSet()
            Log.i(TAG, "自动验收：${report.score} 分，${report.issues.size} 处，重做 $fixes")
            if (fixes.isEmpty()) return
            val last = messages.all(chatId).lastOrNull()?.id == replyId
            // 重画先提交：后面的重填 / 重算会占用对话任务槽，之后再调 redraw 会被 launchSide 挡掉。
            if (Audit.Fix.Image in fixes) imagesAt(chatId, replyId).filter { it.done }.forEach { redraw(chatId, it, null) }
            // 重算状态会连带重填表，别再单独重填一次；两者都只允许最后一楼（中间楼会被明确拒绝）。
            if (last && Audit.Fix.Variables in fixes) recomputeAfterEdit(chatId, replyId)
            else if (last && Audit.Fix.Tables in fixes) {
                refillTables(chatId, replyId, report.issues.take(3).joinToString("；").ifBlank { null })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "自动验收失败", e)
        }
    }

    /**
     * 重算纪要类定期表（填得不准时让 AI 重新看一遍）：在最后一楼按「到期」的方式重填一次记录表，
     * 定期表和常规表一起重写。起点是最后一楼之前的表，结果覆盖最后一楼的快照。挂 [Meter] 计用量、切 [phase]。
     */
    fun refillPeriodic(chatId: String) {
        launchTableTask(chatId, "重算纪要表") {
            val chat = chats.get(chatId) ?: return@launchTableTask
            val card = chatCard(chat.id, chat.cardId)
            val setup = setups.get(chat.cardId)
            val history = messages.all(chatId)
            val alive = history.map { it.id }
            val target = alive.lastOrNull() ?: return@launchTableTask
            val remembered = withContext(Dispatchers.IO) { memory.load(chatId, alive.toSet()) }
            val all = sheets(chat.cardId)
            val periodic = all.filter { TableSchedule.frequency(it, setup.frequencies, setup.fillEvery) > 1 }
            if (periodic.isEmpty()) throw IllegalStateException("这张卡没有定期更新的表")
            val plan = TableRefill.plan(alive, target, remembered)
            if (!plan.allowed) throw IllegalStateException(plan.reason ?: "这一楼不能重算")
            if (!model(setup, setup.update).ready) throw IllegalStateException("先在设置里填好模型和 API Key")
            phase(chatId, "重算纪要表")
            fillTables(
                chatId, card, setup, all, history, history.lastIndex, alive.toSet(), profile(chat.cardId).let { updateGuide(it?.update, it?.summary) },
                base = plan.base, books = books(chatId, card, setup, history, all), recap = periodic,
                recapFrom = history.size - periodic.maxOf { TableSchedule.frequency(it, setup.frequencies, setup.fillEvery) },
            )
            bumpTables()
        }
    }

    /** 一张表在「填表管理」里的状态：频率、未记录楼数（落后几层）、现有行数。 */
    data class TableStatus(val sheet: Sheet, val frequency: Int, val behind: Int, val rows: Int)

    /** 每张表的频率和落后层数。层数按当前最后一层算（最新层不自动填表时，最新一层本来就还没填）。 */
    suspend fun tableStatus(chatId: String): List<TableStatus> {
        val chat = chats.get(chatId) ?: return emptyList()
        val setup = setups.get(chat.cardId)
        val ids = messages.ids(chatId)
        val remembered = withContext(Dispatchers.IO) { memory.load(chatId, ids.toSet()) }
        return sheets(chat.cardId).map { sheet ->
            TableStatus(
                sheet,
                TableSchedule.frequency(sheet, setup.frequencies, setup.fillEvery),
                TableSchedule.behind(ids.size, TableSchedule.lastFilled(ids, remembered.tables, sheet)),
                remembered.latestTables[sheet.schema.table].orEmpty().size,
            )
        }
    }

    /**
     * 清空选中的几张表（所有保留的快照里都去掉它们的数据，并回到「从没填过」）。只动选中的表；
     * 生成中不动，免得和正在写的填表打架。清空后可以用 [manualFill] 重新跑一遍。
     */
    fun clearTables(chatId: String, sheetNames: Set<String>) {
        if (jobs[chatId]?.isActive == true || sheetNames.isEmpty()) return
        scope.launch {
            val chat = chats.get(chatId) ?: return@launch
            val picked = sheets(chat.cardId).filter { it.name in sheetNames }
            val alive = messages.ids(chatId).toSet()
            withContext(Dispatchers.IO) { memory.clearSheets(chatId, alive, picked.map { it.schema.table }.toSet(), picked.map { it.name }.toSet()) }
            bumpTables()
        }
    }

    /**
     * 手动填表：到最后一条回复为止的最近 [floors] 层，每 [batch] 层并成一次填表请求，只重填 [sheetNames] 选中的表
     * （别的表原样），[extra] 是只用于这一次的附加要求。起点是范围之前最近一份快照里选中表的状态，
     * 所以先 [clearTables] 再跑就是「从头按每 [batch] 层重新写」。每一批写成那一批最后一层的快照；
     * 范围内别的楼层里选中表的旧快照不改（以最新一层为准）。
     */
    fun manualFill(chatId: String, sheetNames: Set<String>, floors: Int, batch: Int, extra: String?) {
        if (jobs[chatId]?.isActive == true) return
        launchTableTask(chatId, "手动填表") {
            val chat = chats.get(chatId) ?: return@launchTableTask
            val card = chatCard(chat.id, chat.cardId)
            val setup = setups.get(chat.cardId)
            val all = sheets(chat.cardId)
            val picked = all.filter { it.name in sheetNames }
            if (picked.isEmpty()) throw IllegalStateException("先选要填的表")
            if (!model(setup, setup.update).ready) throw IllegalStateException("先在设置里填好模型和 API Key")
            val history = messages.all(chatId)
            val indices = TableSchedule.range(history.indexOfLast { it.role == "assistant" }, floors)
            if (indices.isEmpty()) throw IllegalStateException("还没有可填的回复")
            val alive = history.map { it.id }.toSet()
            val before = withContext(Dispatchers.IO) { memory.load(chatId, alive) }
            val names = picked.map { it.name }.toSet()
            val tables = picked.map { it.schema.table }.toSet()
            val guide = listOfNotNull(updateGuide(profile(chat.cardId)?.update, profile(chat.cardId)?.summary), extra?.trim()?.takeIf(String::isNotEmpty)?.let { "【本次填表附加要求】\n$it" })
                .joinToString("\n\n").ifBlank { null }
            var running: TableData = before.tablesBefore(history[indices.first()].id).filterKeys { it in tables }
            val groups = TableSchedule.chunks(indices, batch)
            groups.forEachIndexed { i, group ->
                val end = group.last()
                phase(chatId, "手动填表 ${i + 1}/${groups.size}")
                val story = Stages.transcript(group.map { turn(history[it]) }, card.name, settings.userName.value)
                running = runFill(
                    chatId, card, setup, picked, history, end, alive, guide, running,
                    books(chatId, card, setup, history.subList(0, end + 1), all), emptyList(), null, story,
                ).filterKeys { it in tables }
                // 别的表取原来那一层的快照（一开始读好的，写盘会截掉后面的快照）；选中的表换成这一批的结果。
                val endId = history[end].id
                val existing = before.tables.lastOrNull { it.at <= endId }
                val merged = (existing?.data ?: before.tablesBefore(endId)) - tables + running
                val filled = (existing?.filled?.ifEmpty { all.filterNot { it.periodic }.map { it.name } }.orEmpty() + names).distinct()
                withContext(Dispatchers.IO) { memory.putTables(chatId, alive, MemoryStore.Tables(endId, merged, filled)) }
            }
            bumpTables()
        }
    }

    /** 剧本进度面板：剧本名、全文和当前位置。 */
    data class ScriptState(val name: String, val text: String, val offset: Int, val step: Int)

    suspend fun scriptState(chatId: String): ScriptState? = withContext(Dispatchers.IO) {
        val chat = chats.get(chatId) ?: return@withContext null
        val setup = setups.get(chat.cardId)
        val name = setup.script ?: return@withContext null
        val text = scriptStore.text(name) ?: return@withContext null
        val all = messages.all(chatId)
        ScriptState(name, text, memory.load(chatId, all.map { it.id }.toSet()).scriptOffset, setup.scriptStep)
    }

    /** 「从这里继续」：下一轮从 [offset] 读剧本。记在最后一楼上，回退到更早时自动失效。 */
    suspend fun seekScript(chatId: String, offset: Int) = withContext(Dispatchers.IO) {
        val all = messages.all(chatId)
        val last = all.lastOrNull() ?: return@withContext
        memory.putScript(chatId, all.map { it.id }.toSet(), MemoryStore.ScriptMark(last.id, offset))
    }

    /** 文风提炼：用默认模型读样文，整理成写作 Skill（还没保存，交给玩家改）。 */
    suspend fun distillSkill(sample: String, request: String?): StagePresets.Entry {
        val config = settings.config
        check(config.ready) { "先在设置里填好模型和 API Key" }
        return agent.run(config, Stages.distill(sample.take(DISTILL_LIMIT), request), emptyList(), maxCalls = 0) { Stages.distilled(it) }
    }

    /** 这一局的对话用哪张卡的表（骰子面板按 chatId 取表用）；对话不在了就是空。 */
    suspend fun sheetList(chatId: String): List<Sheet> = withContext(Dispatchers.IO) {
        val chat = chats.get(chatId) ?: return@withContext emptyList()
        sheets(chat.cardId)
    }

    /** 这一局最新的填表结果（骰子的属性从这里读，和正文、工具看到的是同一份）。 */
    suspend fun latestTables(chatId: String): TableData = withContext(Dispatchers.IO) {
        memory.load(chatId, messages.ids(chatId).toSet()).latestTables
    }

    /**
     * 当前可用的候选行动：只认最后一楼的，全部从已经写好的东西里取，不额外调模型。
     *
     * 三处来源合并成一种显示：填表那一趟顺手写在 `<options>` 里的、正文自带的 `<options>`、
     * 以及记录表里的检定建议表和「交互」列。去重后按这个顺序排。
     */
    /**
     * 当前可用的候选行动：只认最后一楼的。
     *
     * 来源是这一楼填表写进记录表的那几行（检定建议表的展示文本、选项表与「交互」列）——表的规则本来就是
     * 照着「下一步能做什么」写的，同一件事不必再跑一次模型。表里有就只用表（[DiceTables.pick]）；表里没有时才用正文自带的 `<options>`。
     * 只读尾巴和楼号：几千楼时不必把整表正文读进来。
     */
    suspend fun options(chatId: String): List<String> = withContext(Dispatchers.IO) {
        val last = messages.tail(chatId, 1).lastOrNull() ?: return@withContext emptyList()
        val remembered = memory.load(chatId, messages.ids(chatId).toSet())
        val own = if (last.role == "user") emptyList() else Tags.options(last.content)
        val fromTables = chats.get(chatId)?.cardId?.let { cardId ->
            val sheets = sheets(cardId)
            if (sheets.isEmpty()) emptyList() else DiceTables.chips(sheets, remembered.latestTables)
        }.orEmpty()
        DiceTables.pick(own, fromTables, OPTION_MAX)
    }

    /** 当前候选行动里要检定的那几条（按钮文字），界面给它们加骰子标记。 */
    suspend fun checkedOptions(chatId: String): Set<String> = withContext(Dispatchers.IO) {
        val cardId = chats.get(chatId)?.cardId ?: return@withContext emptySet()
        val sheets = sheets(cardId)
        if (sheets.isEmpty()) return@withContext emptySet()
        Checks.checked(sheets, memory.load(chatId, messages.ids(chatId).toSet()).latestTables)
    }

    /** 玩家点的候选行动 [text] 要检定时给出建议表那一行（属性和难度在命令里），不要检定给 null。骰子插件以后也从这里接。 */
    suspend fun optionCheck(chatId: String, text: String): CheckSuggestion? = withContext(Dispatchers.IO) {
        val cardId = chats.get(chatId)?.cardId ?: return@withContext null
        val sheets = sheets(cardId)
        DiceTables.suggestions(sheets, memory.load(chatId, messages.ids(chatId).toSet()).latestTables)
            .firstOrNull { it.label.trim() == text.trim() }?.takeIf(Checks::needsCheck)
    }

    /** 主动检定面板要的：属性书（记录表 + MVU 变量）和主角名。 */
    suspend fun checkBook(chatId: String): Pair<DiceBook, String> = withContext(Dispatchers.IO) {
        val chat = chats.get(chatId)
        val history = messages.all(chatId)
        val data = memory.load(chatId, history.map { it.id }.toSet()).latestTables
        val stat = FloorVariables.decode(history.lastOrNull { it.variables != null }?.variables).message[Mvu.STAT] as? JsonObject
        val hero = settings.userName.value
        DiceBook.of(chat?.cardId?.let(::sheets).orEmpty(), data, stat, hero) to hero
    }

    /** 点了带检定的候选行动：在本地按建议表的属性和难度掷一次。不要检定的给 null。 */
    suspend fun rollOption(chatId: String, text: String): CheckRoller.Result? {
        val suggestion = optionCheck(chatId, text) ?: return null
        val (book, hero) = checkBook(chatId)
        return CheckRoller.rollCommand(suggestion.command, book, hero)
    }

    /** 构思和正文 agent 的只读工具：全部楼层原文、上一楼结算后的变量、最新的记录表。 */
    private suspend fun storyTools(chatId: String, card: CharacterCard, setup: CardSetups.Setup, history: List<MessageEntity>, base: FloorVariables, remembered: MemoryStore.Memory, sheets: List<Sheet>, threads: Threads?): StoryTools {
        val user = settings.userName.value.ifBlank { "玩家" }
        val floors = history.dropLast(1).mapIndexed { index, message ->
            StoryTools.Floor(index + 1, if (message.role == "user") user else card.name, Mvu.forPrompt(message.content))
        }
        val stat = if (Mvu.enabled(card)) base.message[Mvu.STAT] as? JsonObject else null
        // 纪要按楼层 id 记，换成楼层号给回忆检索当索引。
        val summaries = remembered.summaries.mapNotNull { summary ->
            val from = history.indexOfFirst { it.id == summary.from }.takeIf { it >= 0 } ?: return@mapNotNull null
            val to = history.indexOfFirst { it.id == summary.to }.takeIf { it >= 0 } ?: return@mapNotNull null
            StoryTools.Summary(from + 1, to + 1, summary.text)
        }
        val cardId = chats.get(chatId)?.cardId
        // 查书工具看到的条目正文也要过模板：只取渲染文本，变量和 activewi 丢弃（和辅助阶段一致）。
        val ejsVariables = TemplateVariables(globals.load(), base.local, base.message)
        // 工具里的模板只看最近几楼：整段历史塞进任务会让沙箱数据过大（长对话尤其明显）。
        val ejsHistory = turns(history).takeLast(STAGE_TURNS * 4)
        return StoryTools(
            card.book, Macros(settings.userName.value, card.name), floors, stat, sheets, remembered.latestTables, null, summaries, threads,
            edited = chatOverrides(chatId).keys, originalCount = cardId?.let { card(it).book?.entries?.size } ?: card.book?.entries?.size ?: 0, conditions = setup.worldConditions,
            // 一次批量：所有含 EJS 的条目放进同一个沙箱任务（每个任务都要新建 isolate、重载脚本）。
            ejs = { texts ->
                EjsAuxiliary.render(card, settings.userName.value, ejsHistory, ejsVariables, chatId, templates, texts)
                    .also { rendered -> rendered.errors.forEach { Log.w(TAG, "查书模板：$it") } }
                    .forTool()
            },
        )
    }

    /**
     * 阶段的上下文：常驻进稳定部分，条件满足的跟在后面，[triggered] 时再带本轮关键词触发的（只有构思带）。
     * 人物卡字段和条目里的 EJS 交给 [EjsAuxiliary] 渲染后只取文本：变量快照来自 [history] 的最后一楼，
     * 模板的 setvar / activewi 一律丢弃，不写回楼层或全局变量，也不改本轮激活。
     * [turns] 是模板能看到的正文，[shown] 是阶段提示词里展示的正文。
     */
    private suspend fun context(
        chatId: String, card: CharacterCard, activation: WorldBook.Activation, turns: List<Turn>, shown: List<Turn>,
        history: List<MessageEntity>? = null, triggered: Boolean = false, variables: TemplateVariables? = null,
    ): Stages.Context {
        val macros = Macros(settings.userName.value, card.name)
        val snapshot = variables ?: history?.lastOrNull { it.variables != null }?.let { FloorVariables.decode(it.variables) }
            ?.let { TemplateVariables(globals.load(), it.local, it.message) } ?: TemplateVariables(globals.load())
        val entries = activation.constant + activation.conditional + if (triggered) activation.triggered else emptyList()
        // 模板 activewi 拉进来的条目只读地追加进「本轮世界书」，不改正文激活、不回写变量。
        val staged = EjsAuxiliary.stage(card, settings.userName.value, turns, snapshot, chatId, templates, macros, entries)
        staged.errors.forEach { Log.w(TAG, "辅助阶段模板：$it") }
        return Stages.context(
            card, macros, activation.constant, shown, settings.userName.value,
            (if (triggered) activation.triggered else emptyList()) + staged.activated, activation.conditional, staged.entryTexts, staged.cardText,
        )
    }

    /** 常驻世界书（整局不变，进阶段提示词的稳定部分）。 */
    private fun staged(card: CharacterCard, turns: List<Turn>, world: PromptBuilder.World): WorldBook.Activation = PromptBuilder.activation(card, turns, world)

    /**
     * 评审、填表、总结用的只读查书工具（[StoryTools.reading]）：设置里关了工具、或没有世界书和记录表时为空。
     * [history] 截到这一楼为止；变量和记录表都取这一楼之前的，和阶段提示词看到的同一份。
     */
    private suspend fun books(chatId: String, card: CharacterCard, setup: CardSetups.Setup, history: List<MessageEntity>, sheets: List<Sheet>): List<Agent.Tool> {
        if (!setup.tools) return emptyList()
        if (card.book?.entries.isNullOrEmpty() && sheets.isEmpty()) return emptyList()
        return try {
            val base = FloorVariables.decode(history.lastOrNull { it.variables != null }?.variables)
            val remembered = withContext(Dispatchers.IO) { memory.load(chatId, history.map { it.id }.toSet()) }
            storyTools(chatId, card, setup, history, base, remembered, sheets, null).reading
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "查书工具没建起来：${e.message}")
            emptyList()
        }
    }

    /**
     * 辅助阶段问一次模型：没有工具就和以前一样直接流式请求；有查书工具就走 agent，
     * 只给查书（maxCalls = 0，只受查书和本地次数上限管），提示词原样不动，稳定前缀和缓存命中不受影响。
     */
    private suspend fun stageAsk(chatId: String, label: String, config: ModelConfig, prompt: Prompt, books: List<Agent.Tool>): String {
        if (books.isEmpty()) return ask(config, prompt)
        return agent.run(config, prompt, books, onCall = { call -> state.update { it + (chatId to Generation(settlement = true, phase = "$label · $call")) } }, onText = {}, maxCalls = 0, localCalls = STAGE_LOCAL_CALLS) { it }
    }

    private suspend fun ask(config: ModelConfig, prompt: Prompt): String {
        val reply = StringBuilder()
        client.stream(config, prompt).collect { reply.append(it) }
        return reply.toString()
    }

    private fun launchSettlement(chatId: String) {
        if (jobs[chatId]?.isActive == true) return
        state.update { it + (chatId to Generation(settlement = true)) }
        jobs[chatId] = scope.launch {
            try {
                val chat = chats.get(chatId)
                val last = messages.all(chatId).lastOrNull()?.takeIf { it.role == "assistant" }
                if (chat != null && last != null) afterReply(chatId, chat.cardId, chatCard(chat.id, chat.cardId), last.id)
                state.update { it - chatId }
            } catch (e: CancellationException) {
                state.update { it - chatId }
            } catch (e: Exception) {
                state.update { it + (chatId to Generation(error = Failures.of("${state.value[chatId]?.phase ?: "结算"}失败", e), settlement = true)) }
            }
        }
    }

    /**
     * 结算第 [messageId] 楼的 MVU 变量：回复自带 <UpdateVariable> 就直接执行，否则按 [mvu_update] 规则请求后台，
     * 提交有误时把失败原因交回去再试一次。结果写进这一楼的快照。
     */
    private suspend fun settle(chatId: String, cardId: String, card: CharacterCard, messageId: Long) {
        val history = messages.all(chatId)
        val index = history.indexOfFirst { it.id == messageId }
        if (index < 0) return
        val message = history[index]
        val floor = FloorVariables.decode(history.take(index + 1).lastOrNull { it.variables != null }?.variables)
        val stat = floor.message[Mvu.STAT] as? JsonObject ?: EMPTY
        val inline = Mvu.inlineOperations(message.content)
        val applied = if (inline != null) {
            Mvu.apply(stat, inline)
        } else {
            val setup = setups.get(cardId)
            val config = model(setup, setup.update)
            val macros = Macros(settings.userName.value, card.name)
            val rules = Mvu.rules(card).map(macros::render)
            if (rules.isEmpty()) return
            // 结算也要能查书：这一楼提到了谁、该动哪个变量、动多少，卡里常写在世界书或记录表里，[mvu_update] 规则未必写全。
            // 查不到就还是照规则结算，和以前一样。
            val books = books(chatId, card, setup, history.subList(0, index + 1), sheets(cardId))
            var feedback: String? = null
            var result: Mvu.Applied? = null
            for (attempt in 1..SETTLE_ATTEMPTS) {
                val reply = stageAsk(chatId, "变量结算", config, Mvu.request(rules, stat, Tags.content(Mvu.forPrompt(message.content)), feedback), books)
                val ops = try {
                    Mvu.parseReply(reply)
                } catch (e: IllegalArgumentException) {
                    feedback = "回复里没有可解析的 <JSONPatch> JSON 数组。"
                    continue
                }
                result = Mvu.apply(stat, ops)
                if (result.failures.isEmpty()) break
                feedback = "以下操作执行失败，整批没有保存，请修正后重新提交全部操作：\n" + result.failures.joinToString("\n")
            }
            result ?: throw IllegalStateException(feedback ?: "后台没有返回变量操作")
        }
        applied.failures.forEach { Log.w(TAG, "MVU：$it") }
        messages.updateVariables(messageId, FloorVariables(floor.local, JsonObject(floor.message + (Mvu.STAT to applied.stat))).encode())
    }

    /** 这张卡的酒馆助手脚本，给卡片页面用（解析一次就缓存，卡换了才重算）。 */
    suspend fun scriptLayer(cardId: String): List<ScriptLayer.Script> = scriptCache[cardId]
        ?: runCatching { ScriptLayer.parse(baseCard(cardId)) }.getOrDefault(emptyList()).also { scriptCache[cardId] = it }

    /** 已经解析好的脚本（没有就返回空，由调用方先 [scriptLayer] 预热）。 */
    fun cachedScripts(cardId: String): List<ScriptLayer.Script> = scriptCache[cardId].orEmpty()

    /** 当前生效的插图（只认 selected）：正文渲染、小说导出按它，历史版本不进正文。 */
    fun illustrations(chatId: String): List<Record> = illustrator.selected(chatId)

    /** 一个对话的全部插图（含历史版本），供单对话图库用。 */
    fun gallery(chatId: String): List<Record> = illustrator.list(chatId).filter { it.done }

    /** 全局图库：按对话分组的全部插图（含历史版本）；索引为空的对话不进筛选。 */
    fun allGallery(): Map<String, List<Record>> = dev.gorp.app.data.image.nonEmptyGallery(
        illustrator.allChatIds().associateWith { id -> illustrator.list(id).filter { it.done } },
    )

    /** 按楼的消息 id 归档的选中插图（旧数据 floor 回退）：正文渲染 / 小说导出共用，且不依赖 Android，便于 JVM 单测。 */
    fun selectedByMessage(chatId: String, messageIds: List<Long>): Map<Long, List<Record>> =
        dev.gorp.app.data.image.associateSelectedByMessage(illustrator.list(chatId), messageIds)

    /** 某一楼当前生效的插图（只认选中版本）：验收读它、一键重画也读它，两边看到的是同一批图。 */
    suspend fun imagesAt(chatId: String, messageId: Long): List<Record> {
        val ids = messages.all(chatId).map { it.id }
        return dev.gorp.app.data.image.recordsAt(illustrator.list(chatId), messageId, ids.indexOf(messageId))
    }

    /**
     * 手动「配图 / 重画」也要过插件页总开关：这两条路直接调 [ImagePlugin]，本来绕过了
     * `PluginHost.builtins()` 的总开关。关掉时直接提示，别让关了总开关的玩家还被烧一次生图额度。
     * `plugins` 为 null（单测造引擎）时按开着处理。
     */
    private fun imageBlocked(chatId: String): Boolean {
        if (plugins?.store?.isEnabled("image") != false) return false
        plugins?.notify(chatId, "image", dev.gorp.app.plugin.PluginEffect.Toast("插图插件已关闭，先到设置 → 插件里打开"))
        return true
    }

    /**
     * 这一局还有任务在跑（正文、落楼后的自动插图、别的重画）：手动配图 / 重画 / 重试会被 [launchSide] 静默丢掉，
     * 玩家点了没反应就以为重试坏了。这里先说一句再返回。
     */
    private fun imageBusy(chatId: String): Boolean {
        if (jobs[chatId]?.isActive != true) return false
        plugins?.notify(chatId, "image", dev.gorp.app.plugin.PluginEffect.Toast("这一局还在生成或画图，等它结束再点"))
        return true
    }

    /** 玩家点某一楼「配图」：不在生成时才画，失败显示在对话底部。 */
    fun illustrateFloor(chatId: String, messageId: Long) {
        if (imageBlocked(chatId) || imageBusy(chatId)) return
        launchSide(chatId, "插图") {
            val chat = chats.get(chatId) ?: return@launchSide
            val history = messages.all(chatId)
            val index = history.indexOfFirst { it.id == messageId }.takeIf { it >= 0 } ?: return@launchSide
            val card = chatCard(chat.id, chat.cardId)
            pictures.draw(BuiltinPlugin.Turn(chatId, chat.cardId, card, setups.get(chat.cardId), history, pluginContext(chatId, card, history), replyId = messageId, phase = { phase(chatId, it) }), index)
        }
    }

    /** 改提示词重画：走 putVersion 新增版本，不覆盖原图，位置不变。插件关着时直接不画。 */
    fun redraw(chatId: String, record: Record, prompt: String?) {
        if (imageBlocked(chatId) || imageBusy(chatId)) return
        launchSide(chatId, "重画") {
            val chat = chats.get(chatId) ?: return@launchSide
            pictures.redraw(chatId, setups.get(chat.cardId), record, prompt)
        }
    }

    /** 没画成的占位再画一次，位置和提示词不变。 */
    fun retryIllustration(chatId: String, record: Record) {
        if (imageBlocked(chatId) || imageBusy(chatId)) return
        launchSide(chatId, "重画插图") {
            val chat = chats.get(chatId) ?: return@launchSide
            pictures.retry(chatId, setups.get(chat.cardId), record)
        }
    }

    /** 插图索引每写一次就变：占位、填图、失败都会让聊天页重读。 */
    val illustrationRevision get() = illustrator.revision

    fun reroll(chatId: String, record: Record) = launchSide(chatId, "重新抽卡") {
        val chat = chats.get(chatId) ?: return@launchSide
        pictures.reroll(chatId, setups.get(chat.cardId), record)
    }

    /** 以原图为底重画：没有遮罩是整张图生图，有遮罩是局部重绘；结果作为新版本进同一槽位，原图留着。 */
    fun inpaint(chatId: String, record: Record, mask: ByteArray?, prompt: String?, strength: Double) {
        if (imageBlocked(chatId)) return
        launchSide(chatId, if (mask == null) "图生图" else "局部重绘") {
            val chat = chats.get(chatId) ?: return@launchSide
            pictures.inpaint(chatId, setups.get(chat.cardId), record, mask, prompt, strength)
        }
    }

    /** 插图占多少地方：张数 + 字节数（[chatId] 为空算全部对话）。 */
    fun galleryUsage(chatId: String? = null): Pair<Int, Long> = illustrator.usage(chatId)

    /** 清理历史版本、没画成的记录和孤儿文件，返回删掉的条数。 */
    suspend fun pruneGallery(chatId: String? = null): Int = withContext(Dispatchers.IO) { illustrator.pruneHistory(chatId) }

    /** 把组内某一条设为生效版本（切换前一张 / 下一张）。 */
    suspend fun selectIllustration(chatId: String, id: String) = withContext(Dispatchers.IO) { illustrator.select(chatId, id) }

    /** 删一个版本；删掉生效版本时数据层会自动选中相邻版本。 */
    suspend fun deleteIllustration(chatId: String, id: String) = withContext(Dispatchers.IO) { illustrator.delete(chatId, id) }

    /** 删整个槽位的全部版本（详情弹层「删除整个槽位共 N 版」）。 */
    suspend fun deleteSlot(chatId: String, slotId: String) = withContext(Dispatchers.IO) { illustrator.deleteSlot(chatId, slotId) }

    /** regenerate / rewind 的 truncate 之后清理失效楼层的插图（含该楼所有版本的 PNG）。旧数据 messageId 为 null 保守保留。 */
    private suspend fun pruneIllustrations(chatId: String) = withContext(Dispatchers.IO) {
        val live = messages.ids(chatId).toSet()
        illustrator.prune(chatId, live)
    }

    /** 生成之外的单件事（配图、重画）：占用对话的任务槽，能停止；出错显示在底部，重试只是关掉。 */
    private fun launchSide(chatId: String, label: String, block: suspend () -> Unit) {
        if (jobs[chatId]?.isActive == true) return
        state.update { it + (chatId to Generation(settlement = true, phase = label)) }
        jobs[chatId] = scope.launch {
            try {
                block()
                state.update { it - chatId }
            } catch (e: CancellationException) {
                state.update { it - chatId }
            } catch (e: Exception) {
                state.update { it + (chatId to Generation(error = Failures.of("${label}失败", e), side = true)) }
            }
        }
    }

    /**
     * 重填 / 重算记录表这类后台任务：挂 [Meter] 计用量、切 [phase]、占用对话任务槽，
     * 出错（含中间楼被明确拒绝）显示在对话底部。返回 Job，需要等待的入口可以 join。
     */
    private fun launchTableTask(chatId: String, label: String, block: suspend () -> Unit): Job {
        jobs[chatId]?.takeIf { it.isActive }?.let { return it }
        val meter = Meter().also { meters[chatId] = it }
        state.update { it + (chatId to Generation(settlement = true, phase = label)) }
        val job = scope.launch(meter) {
            try {
                block()
                state.update { it - chatId }
            } catch (e: CancellationException) {
                state.update { it - chatId }
            } catch (e: Exception) {
                // 原来这里没有前缀，失败原因直接顶在对话底部，看不出是哪一步断的。
                state.update { it + (chatId to Generation(error = Failures.of("${label}失败", e), side = true)) }
            } finally {
                if (meters[chatId] === meter) meters.remove(chatId)
                meter.round().takeIf { it.requests > 0 }?.let { round -> rounds.update { it + (chatId to round) } }
            }
        }
        jobs[chatId] = job
        return job
    }

    /** 最近两次结算之间的变量变化，交给下一轮前台。 */
    private fun lastChanges(history: List<MessageEntity>): String? {
        val settled = history.filter { it.role != "user" }.mapNotNull { FloorVariables.decode(it.variables).message[Mvu.STAT] as? JsonObject }
        if (settled.size < 2) return null
        return Mvu.changes(settled[settled.size - 2], settled.last())
    }

    /** [variables] 是这一楼的变量快照：回复沿用本轮玩家楼层结算后的状态。 */
    private suspend fun append(chatId: String, role: String, text: String, variables: String? = null): Long {
        val now = System.currentTimeMillis()
        val id = messages.insert(MessageEntity(chatId = chatId, seq = messages.lastSeq(chatId) + 1, role = role, content = text, createdAt = now, variables = variables))
        chats.touch(chatId, now)
        return id
    }

    /** [activated] 是进了提示词的世界书条目原始 JSON；[at] 为 0 表示预估。 */
    class PromptRecord(val prompt: Prompt, val activated: Set<JsonObject>, val at: Long)

    companion object {
        /** 开场白楼层的 role：模型侧当 assistant，世界书不扫描。 */
        const val OPENING = "opening"
        /** 导入对话的哨兵 openingId：首楼是 jsonl 自带的开场白，不对应卡里任何一条，工作台同步时跳过。 */
        const val IMPORTED_OPENING = "__imported__"
        private const val TAG = "GoRP"
        private const val SETTLE_ATTEMPTS = 2
        /** 每楼 Turn 缓存的上限（几十楼的窗口够用，几万楼也不会一直涨）。 */
        private const val TURN_CACHE = 4096
        /** 卡片页面带最近这么多楼的正文；再往前的只留角色，正文留空。 */
        private const val FRAME_TEXT_FLOORS = 300
        /** 填表顺手给的候选行动最多留几条。 */
        private const val OPTION_MAX = 8
        /** 按行触发的表在最近几楼里找主键。 */
        private const val DEFAULT_SCAN = 2
        private const val PLUGIN_FLOORS = 10
        private const val PLUGIN_TEXT = 6000
        /** 构思和正文各自每轮查本地资料最多 [Agent.LOCAL_CALLS] 次；联网和插件工具不计入，只受防死循环的安全阀管。 */
        internal const val PLAN_CALLS = Agent.SAFETY_CALLS
        internal const val WRITE_CALLS = Agent.SAFETY_CALLS
        internal const val PLAN_LOCAL_CALLS = Agent.LOCAL_CALLS
        internal const val WRITE_LOCAL_CALLS = Agent.LOCAL_CALLS
        /** 评审、填表、总结每次最多查几回书：它们只是对照设定，用不着构思那么多。 */
        internal const val STAGE_LOCAL_CALLS = 8
        /** 一楼最多照块画几张（对照 z插图 这类写法的 1–4 张）。 */
        /** 文风提炼最多读这么多字样文。 */
        private const val DISTILL_LIMIT = 20_000
        private const val WRITE_TOOLS = "【工具】缺资料时可以先调工具查世界书条目全文、变量、记录表或更早的剧情原文；上面已经给了的不要重复查。查完直接写正文，不要解释查了什么。"

        /** 填表时带的最近楼数。 */
        private const val STAGE_TURNS = 3
        private const val RECAP_FLOORS = 60
        /** 评审时带的前文楼数。 */
        private const val REVIEW_TURNS = 2
        /** 短于这么多字的正文不值得再评一遍。 */
        private const val REVIEW_MIN = 200

        fun turn(message: MessageEntity) = Turn(
            role = if (message.role == "user") "user" else "assistant",
            text = Mvu.forPrompt(message.content),
            opening = message.role == OPENING,
        )

        // —— 状态同步的几条纯规则：抽出来方便单测，不依赖数据库和模型 ——

        /** 选填表用的记录表：工作台产出的表优先，但 0 张表视为没产出，不能被空列表吞掉默认模板。 */
        fun resolveSheets(profileSheets: List<Sheet>?, template: List<Sheet>?): List<Sheet> =
            profileSheets?.takeIf { it.isNotEmpty() } ?: template.orEmpty()

        /**
         * 该注入哪些较早纪要：纪要起点在原文窗口之前就算。只看终点会把跨窗口的纪要
         * （from < start <= to）整段丢掉，窗口里没发的前半段剧情就两头落空。
         */
        fun olderSummaries(historyIds: List<Long>, start: Int, summaries: List<MemoryStore.Summary>): List<MemoryStore.Summary> =
            summaries.filter { historyIds.indexOf(it.from) < start }

        /**
         * 从哪一楼起发原文：最近 [window] 轮。更早的楼层不再补发：长期记忆靠纪要表（和其它记录表）、
         * 旧版遗留的 `<summary>` 纪要只作为「前情纪要」注入，不再决定窗口起点。
         */
        fun recallWindowStart(userIndices: List<Int>, window: Int): Int {
            val completed = userIndices.size - 1
            if (completed <= window) return 0
            return userIndices[completed - window]
        }

        /** 填表阶段的本卡要求：工作台的「填表」段，加上旧版「总结」段（纪要现在归填表写，旧的要求并进来，不丢）。 */
        fun updateGuide(update: String?, legacySummary: String?): String? =
            listOfNotNull(update, legacySummary).filter(String::isNotBlank).joinToString("\n\n").ifBlank { null }


        /**
         * 工作台同步开场白时哪些对话该跳过：导入对话一律跳过（[IMPORTED_OPENING] 哨兵指向的自带首楼
         * 可能恰好是卡里第 N 个开场白，往下 fallback 到 firstOrNull() 会被换成第 1 个，不能靠文本
         * 是否命中来判断）；旧数据 openingId 为空时保守处理——首楼文本对不上卡里任何开场白才跳过。
         * [restoring] 是撤销改造按原文恢复，不受此限。
         */
        /**
         * 首楼换成 [raw]（渲染后、还带 <initvar> 的开场白全文）之后的变量快照：MVU 卡按它重算 stat_data
         * （开场白里没有 <initvar> 就用卡里的初值条目，都没有就是空对象），和新开对话时一样；
         * local 原样保留。不是 MVU 卡返回 null，快照不动。
         */
        fun openingVariables(card: CharacterCard, raw: String, current: String?): String? {
            if (!Mvu.enabled(card)) return null
            val stat = Mvu.initial(card, raw) ?: EMPTY
            return FloorVariables.decode(current).copy(message = JsonObject(mapOf(Mvu.STAT to stat))).encode()
        }

        fun skipOpeningSync(openingId: String, firstContent: String, openingTexts: List<String>, restoring: Boolean): Boolean =
            !restoring && (openingId == IMPORTED_OPENING ||
                (openingId.isEmpty() && firstContent !in openingTexts))
    }
}
