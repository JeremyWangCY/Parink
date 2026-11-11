package dev.gorp.app.ui.chat

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.gorp.app.chat.CheckRoller
import dev.gorp.app.GoRPApp
import dev.gorp.app.chat.CardFrames
import dev.gorp.app.chat.CardRegex
import dev.gorp.app.chat.Macros
import dev.gorp.app.chat.MessageRenderer
import dev.gorp.app.chat.Mvu
import dev.gorp.app.data.db.MessageEntity
import dev.gorp.app.template.FloorVariables
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.gorp.app.plugin.Builtins
import dev.gorp.app.plugin.Permission
import dev.gorp.app.ui.theme.Feedback
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Objects

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(application: Application, val chatId: String) : AndroidViewModel(application) {
    private val app = application as GoRPApp
    private val engine = app.chats

    /**
     * 这个对话现在是不是看得见（页面在前台、没被设置页盖住）。全局的插件效果只交给看得见的对话（[ChatLayout.acceptsEffect]）。
     * 由界面按生命周期写。
     */
    @Volatile var visible = false

    /** 卡 id：加载完对话才知道。卡设置的派生值都从它订阅，不再在界面里 remember(revision) { get(id) }。 */
    private val cardId = MutableStateFlow<String?>(null)
    private val cardSetup = cardId.flatMapLatest { id -> id?.let { app.setups.observe(it) } ?: flowOf(null) }

    /** 这张卡绑了剧本：菜单里给「剧本进度」。 */
    val scripted: StateFlow<Boolean> = cardSetup.map { it?.script != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** 联网开关：联网插件开着、卡开了查资料才有（非 null）；没拨过的局沿用卡设置的「联网」。 */
    val webOn: StateFlow<Boolean?> = combine(cardSetup, app.plugins.store.all, app.webSearch.chats) { setup, installed, _ ->
        setup?.takeIf { installed.any { it.manifest.id == Builtins.WEB.id && it.enabled } }?.takeIf { it.tools }?.let { app.webSearch.on(chatId, it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 骰子插件开着才给输入区的检定按钮（审计 B16）。 */
    val diceOn: StateFlow<Boolean> = app.plugins.store.all.map { list -> list.any { it.manifest.id == Builtins.DICE.id && it.enabled } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** 有界面的插件：顶栏「插件」入口和插件面板用。 */
    val panels = app.plugins.store.all.map { list -> list.filter { it.enabled && it.manifest.allows(Permission.UI) }.map { it.manifest } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 至少配好了一个模型；没有时顶栏下挂「模型未配置」。 */
    val modelReady: StateFlow<Boolean> = app.settings.profiles.map { app.settings.config.ready }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), app.settings.config.ready)

    /**
     * 弹层里的编辑草稿（编辑这一楼、重写要求、重填记录表、改提示词重画）：放在这里，旋转重建后还在（审计 A6）。
     * [key] 标明是哪个弹层的哪一楼 / 哪张图；换了弹层就按新的初值重来。
     */
    class Draft(val key: String, text: String) {
        var text by mutableStateOf(text)
        var recompute by mutableStateOf(false)
    }

    private var editing: Draft? = null

    fun draft(key: String, initial: () -> String): Draft = editing?.takeIf { it.key == key } ?: Draft(key, initial()).also { editing = it }

    fun clearDraft() {
        editing = null
    }

    /** 分支树：打开「分支」时读一次；null 是还没读到。 */
    val branches = MutableStateFlow<List<dev.gorp.app.chat.Branches.Node>?>(null)

    fun loadBranches() = viewModelScope.launch {
        branches.value = null
        branches.value = runCatching { app.branches.tree(chatId) }.getOrDefault(emptyList())
    }

    /** 只订阅最近这些楼；更早的等上滑再取。 */
    private val tail = engine.observeTail(chatId, ChatPaging.TAIL)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 上滑翻出来的旧页，按 seq 正序。 */
    private val older = MutableStateFlow<List<MessageEntity>>(emptyList())

    /** 跳到很早的楼层时窗口不连着最新楼：这时只显示这一段，底部给「回到最新」。 */
    private val peek = MutableStateFlow<List<MessageEntity>?>(null)

    /**
     * 界面上真正在内存里的楼：最近一屏 + 用户上滑翻出来的几页，或者从图库跳过去的那一段。
     * 几千楼的对话不再整表读进来、也不再逐楼排版（[shown] 只覆盖这些楼）。
     * 注意这只影响显示：发给模型的上下文由引擎自己按窗口和纪要组装。
     */
    val messages: StateFlow<List<MessageEntity>> =
        combine(peek, older, tail) { detached, pages, end -> detached ?: ChatPaging.merge(pages, end) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 当前窗口是不是贴着最新楼；从图库跳到很早的一楼时为 false。 */
    val atLatest: StateFlow<Boolean> = combine(peek, tail) { detached, end -> detached == null || end.isEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** 右手边楼层导航：整局都在，但只带每楼开头几十个字，不受分页影响。 */
    val rail = engine.observeUserFloors(chatId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var paging = false

    /** 上滑到头：往前再取一页。返回 false 表示没有更早的了。 */
    suspend fun loadOlder(): Boolean {
        if (paging) return false
        val window = messages.value
        val first = window.firstOrNull() ?: return false
        if (first.seq <= 0) return false
        paging = true
        return try {
            val page = withContext(Dispatchers.IO) { engine.messagesBefore(chatId, first.seq, ChatPaging.PAGE) }
            if (page.isEmpty()) return false
            val jumped = peek.value
            if (jumped != null) {
                val next = page + jumped
                peek.value = next
                reloadFor(next)
            } else {
                val next = page + older.value
                older.value = next
                reloadFor(ChatPaging.merge(next, tail.value))
            }
            true
        } finally {
            paging = false
        }
    }

    /** 跳到某一楼（可能不在内存里）：把窗口换成以它结尾的一页，保留它上面的前文。返回新的窗口。 */
    suspend fun reveal(messageId: Long): List<MessageEntity>? {
        messages.value.takeIf { list -> list.any { it.id == messageId } }?.let { return it }
        val seq = withContext(Dispatchers.IO) { engine.floorOf(messageId) } ?: return null
        val page = withContext(Dispatchers.IO) { engine.messagesBefore(chatId, seq + 1, ChatPaging.PAGE) }
        if (page.isEmpty()) return null
        peek.value = page
        reloadFor(page)
        return page
    }

    /** 回到最新：丢掉跳转窗口，恢复尾巴。 */
    fun jumpToLatest() {
        peek.value = null
    }

    /** 正文检索（整局，不受界面窗口限制）。 */
    suspend fun search(text: String) = engine.searchFloors(chatId, text)

    val generation = engine.generations.map { it[chatId] }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    /** 最近一轮的计量（请求、token、耗时），生成结束后显示在最新一楼下面。 */
    val round = engine.lastRounds.map { it[chatId] }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    /** 最近一轮构思召回的记忆，在用量明细里列出来。 */
    val recalled = engine.lastRecalls.map { it[chatId].orEmpty() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    var title by mutableStateOf("")
        private set
    /** 这个对话的卡 id 和它是否用 MVU，卡设置面板要用；加载完之前为 null。 */
    var setup by mutableStateOf<Pair<String, Boolean>?>(null)
        private set
    /**
     * 输入框草稿：长篇一句话就能写几百字，切后台被系统杀掉再回来不能白写。
     * 每次改动先只更新内存，停手 600ms 才落盘（apply 是异步写，不会卡输入）。
     */
    private val drafts = app.getSharedPreferences("drafts", android.content.Context.MODE_PRIVATE)
    private var draft by mutableStateOf(drafts.getString(chatId, "").orEmpty())
    private var saving: Job? = null

    var input: String
        get() = draft
        set(value) {
            draft = value
            saving?.cancel()
            saving = viewModelScope.launch {
                delay(600)
                drafts.edit().putString(chatId, value).apply()
            }
        }

    /** 每楼的显示：模板渲染、显示侧正则之后拆成正文和 HTML。不在这里的楼层显示原文。 */
    val shown = mutableStateMapOf<Long, List<CardRegex.Segment>>()

    /** 每楼当前生效的插图，按楼的消息 id 归档（旧数据 floor 回退）。生成完一轮会变，界面订阅它。 */
    val illustrations = MutableStateFlow<Map<Long, List<dev.gorp.app.data.image.Record>>>(emptyMap())
    /** 文件已经在盘上的插图 id：正文里的图据此决定画不画，不在组合期逐张 File.exists()（审计 B7）。 */
    val present = MutableStateFlow<Set<String>>(emptySet())
    /** 本对话全部插图（含历史版本），供单对话图库 / 详情弹层用。 */
    val gallery = MutableStateFlow<List<dev.gorp.app.data.image.Record>>(emptyList())
    /** 打开的详情弹层对应的槽位 id；null 为关闭。 */
    val detailSlotId = MutableStateFlow<String?>(null)
    /** 打开详情时被点的那张图 id，弹层据此定位到历史版本；null 时回退到选中版本。 */
    val detailRecordId = MutableStateFlow<String?>(null)
    /** 全屏查看页：被点的那张所在的槽位 id（转屏重建后还在）。 */
    val viewerSlotId = MutableStateFlow<String?>(null)

    /** 最后一楼的候选行动；空就不显示。 */
    var options by mutableStateOf<List<String>>(emptyList())

    /** [options] 里要检定的那几条，按钮带骰子标记。 */
    var checked by mutableStateOf<Set<String>>(emptySet())
        private set

    /**
     * 只对这一次关掉的候选选项：按楼 id 记。下一轮落新楼时 id 变了，选项自然重新出现，
     * 不用改 `ChatEngine.swipe` 和 `MemoryStore.options`（另一分支在改那两处）。
     */
    var hiddenOptions by mutableStateOf<Set<Long>>(emptySet())
        private set
    /** 当前这组件选项属于哪一楼；点「×」时按这个 id 记。 */
    private var optionsAt: Long? = null

    fun dismissOptions() {
        optionsAt?.let { hiddenOptions = hiddenOptions + it }
        options = emptyList()
    }

    /** 这张卡的酒馆助手脚本，在对话的脚本层（[ScriptOverlay]）里跑；卡加载完之前为空。 */
    var scripts by mutableStateOf<List<dev.gorp.app.chat.ScriptLayer.Script>>(emptyList())
        private set

    /** 脚本按钮（脚本名 → 按钮名），画在输入框上方；脚本层报上来才有。 */
    var scriptButtons by mutableStateOf<Map<String, List<String>>>(emptyMap())
        private set

    /** 卡片 HTML 页面和脚本层共享的聊天和变量；两者都没有时不算。 */
    var frameData by mutableStateOf<JsonObject?>(null)
        private set

    /** 发给脚本层执行的 JS：按钮点击、生成事件。 */
    val scriptCommands = MutableSharedFlow<String>(extraBufferCapacity = 32)

    /** 脚本层的页面数据：当前楼层是最后一楼。 */
    fun scriptData(): String? = frameData?.let { CardFrames.forMessage(it, messages.value.lastIndex) }

    private val templated = mutableMapOf<Long, Pair<Int, String?>>()

    /**
     * 每楼分段结果对应的输入指纹（正文、深度、规则、变量、用户名）。分段结果本身留在 [shown] 里，
     * 这里只留一个 Int，避免再存一份正文（几千楼的对话一份就是几十 MB）。
     */
    private val renderedAt = java.util.concurrent.ConcurrentHashMap<Long, Int>()

    /** 出过 HTML 的楼层：决定还要不要给卡片页面备数据。 */
    private val htmlFloors: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** 提示词面板；null 为关闭。 */
    var inspector by mutableStateOf<Inspector?>(null)
        private set

    fun openInspector() {
        viewModelScope.launch {
            val all = withContext(Dispatchers.IO) { engine.allMessages(chatId) }
            inspector = loadInspector(engine, chatId, all)
        }
    }

    fun closeInspector() {
        inspector = null
    }

    /** 世界书条目改动整本写回，然后刷新面板；[entry] 为 null 是删除。 */
    fun saveEntry(book: String, uid: Int, entry: JsonObject?) {
        val current = inspector?.books?.firstOrNull { it.name == book } ?: return
        viewModelScope.launch {
            try {
                app.frameCalls.call(chatId, "replaceWorldbook", JsonObject(mapOf("name" to JsonPrimitive(book), "entries" to replaced(current, uid, entry))))
                if (inspector != null) {
                    val all = withContext(Dispatchers.IO) { engine.allMessages(chatId) }
                    inspector = loadInspector(engine, chatId, all)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("GoRP", "世界书写入失败", e)
            }
        }
    }

    init {
        // 换预设、改卡设置也要重算显示：预设带着自己的美化正则。
        viewModelScope.launch {
            combine(messages, app.presets.active, app.presets.revision, app.setups.revision, app.profiles.revision) { list, _, _, _, _ -> list }.collectLatest(::renderDisplay)
        }
        // 插图跟着楼层走：楼层数变化（首次加载完成、落新楼、回退）或一轮结束都重读一次索引。
        // 只跟 size 不跟内容，避免流式输出期间每帧读盘。
        viewModelScope.launch {
            combine(
                messages.map { it.size }.distinctUntilChanged(),
                generation.map { it?.running == true }.distinctUntilChanged(),
            ) { size, running -> size to running }
                .collectLatest { (_, running) -> if (!running) reload() }
        }
        // 插图占位、填图、失败随时会写索引：跟着重读，画好一张就显示一张，不等一轮结束。
        viewModelScope.launch {
            engine.illustrationRevision.drop(1).collectLatest { reload() }
        }
        // 候选行动：楼层变了、一轮结束、或记录表被重填/手改时重读；生成中、或者从图库跳到了旧楼层时不显示。
        // 表也要跟着版本走：候选行动可能直接来自记录表（检定建议表那五行），表变了它就是旧的了。
        viewModelScope.launch {
            combine(
                messages,
                generation.map { it?.running == true }.distinctUntilChanged(),
                atLatest,
                engine.tableRevision,
            ) { list, running, latest, tables -> Triple(list.lastOrNull()?.id, running || !latest, tables) }
                .distinctUntilChanged().collectLatest { (lastId, busy, _) ->
                    optionsAt = lastId
                    options = if (busy || lastId == null || lastId in hiddenOptions) emptyList() else engine.options(chatId)
                    checked = if (options.isEmpty()) emptySet() else engine.checkedOptions(chatId)
                }
        }
        // 脚本层的生成事件（对照酒馆的 tavern_events）。
        viewModelScope.launch {
            var was = false
            generation.map { it?.running == true }.distinctUntilChanged().collect { running ->
                if (scripts.isEmpty()) return@collect
                if (running) scriptEvent("generation_started")
                else if (was) {
                    val id = messages.value.lastIndex
                    listOf("message_received", "character_message_rendered", "generation_ended").forEach { scriptEvent(it, id) }
                }
                was = running
            }
        }
        // 插件的效果：提示、填输入框、发送。只收这个对话的和全局的。
        viewModelScope.launch {
            app.plugins.effects.collect { notice ->
                if (!ChatLayout.acceptsEffect(notice.chatId, chatId, visible)) return@collect
                when (val effect = notice.effect) {
                    is dev.gorp.app.plugin.PluginEffect.Toast -> Feedback.show("${notice.plugin}：${effect.text}")
                    is dev.gorp.app.plugin.PluginEffect.Input -> input = effect.text
                    is dev.gorp.app.plugin.PluginEffect.Send -> if (generation.value?.running != true) engine.send(chatId, effect.text)
                }
            }
        }
        viewModelScope.launch {
            val chat = engine.chat(chatId) ?: return@launch
            title = app.database.cards().get(chat.cardId)?.name ?: chat.title
            setup = chat.cardId to Mvu.enabled(engine.card(chat.cardId))
            cardId.value = chat.cardId
            scripts = engine.scriptLayer(chat.cardId)
            if (scripts.isNotEmpty() && frameData == null) frameData = engine.frameData(chatId, messages.value)
        }
    }

    private suspend fun renderDisplay(list: List<MessageEntity>) {
        val chat = engine.chat(chatId) ?: return
        val card = engine.card(chat.cardId)
        val scripts = CardRegex.scripts(card, engine.writePreset(chat.cardId, engine.profile(chat.cardId)))
        val n = list.size
        val name = app.settings.userName.value
        // 每楼生效的变量快照：从头带一位算一遍就够。原来每楼都要 list.take(index + 1) 再回扫，
        // 几千楼时是平方级的分配和扫描，几万楼直接卡死。
        val vars = arrayOfNulls<String>(n)
        var carry: String? = null
        for (i in 0 until n) {
            list[i].variables?.let { carry = it }
            vars[i] = carry
        }
        // 模板只跑最近 DEPTH 楼，和上游的 depth_limit 一个意思；更早的楼层沿用上次的结果。
        val first = (n - MessageRenderer.DEPTH).coerceAtLeast(0)
        for (i in first until n) {
            val message = list[i]
            val source = Objects.hash(message.content, vars[i])
            if (templated[message.id]?.first == source) continue
            templated[message.id] = source to engine.display(chatId, list, i)
        }
        // 显示侧正则的 depth 要按"离最后一楼多远"算：窗口只装了尾巴时两者一样，
        // 但从图库跳到很早的一楼时，窗口末楼并不是最新楼，按窗口长度算会把旧楼当成新楼。
        val newest = withContext(Dispatchers.IO) { engine.lastFloor(chatId) }
        val ids = HashSet<Long>(n * 2)
        for (message in list) ids += message.id
        // 宏按楼取变量快照，用到了才建（几千楼全建一遍也是一笔开销）。
        val macros = arrayOfNulls<Macros>(n)
        fun macrosAt(index: Int): Macros = macros[index] ?: Macros(
            name, card.name,
            values = Mvu.macroValues(FloorVariables.decode(vars[index]).message[Mvu.STAT] as? JsonObject),
        ).also { macros[index] = it }
        // 只有指纹变了的楼层才重跑正则；[shown] 的写入留在主线程，快照状态别在后台改。
        val dirty = withContext(Dispatchers.Default) {
            val out = ArrayList<Pair<Long, List<CardRegex.Segment>>>(16)
            for (i in 0 until n) {
                val message = list[i]
                val text = templated[message.id]?.second ?: message.content
                val depth = (newest - message.seq).coerceAtLeast(0)
                val key = Objects.hash(text, message.role, depth, scripts, vars[i], name)
                if (renderedAt[message.id] == key) continue
                // 卡正则 → 去协议块 → 统一标签的顺序只在 CardRegex.shown 一处定义，别在这里另写一遍。
                val segments = CardRegex.displaySegments(CardRegex.shown(text, scripts, message.role == "user", depth, macrosAt(i)))
                renderedAt[message.id] = key
                if (segments.any { it is CardRegex.Segment.Html }) htmlFloors += message.id else htmlFloors -= message.id
                out += message.id to segments
            }
            out
        }
        frameData = if (htmlFloors.isNotEmpty() || this.scripts.isNotEmpty()) engine.frameData(chatId, list) else null
        shown.keys.retainAll(ids)
        renderedAt.keys.retainAll(ids)
        htmlFloors.retainAll(ids)
        dirty.forEach { (id, segments) -> if (shown[id] != segments) shown[id] = segments }
    }

    /** 卡片页面发来的动作（对照 triggerSlash 的 /send、/setinput、/trigger）。 */
    fun frameAction(action: FrameAction) {
        when (action) {
            is FrameAction.Send -> if (action.trigger) engine.send(chatId, action.text) else input = action.text
            is FrameAction.Input -> input = action.text
            FrameAction.Trigger -> engine.retry(chatId)
            is FrameAction.Call -> viewModelScope.launch {
                try {
                    action.reply(app.frameCalls.call(chatId, action.method, action.args), null)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    action.reply(null, e.message ?: e.javaClass.simpleName)
                }
            }
            is FrameAction.SetMessage -> viewModelScope.launch { engine.setMessage(chatId, action.index, action.text, action.swipe) }
            // 酒馆助手脚本层报的按钮清单；可点区域（Hit）由脚本层自己收。
            is FrameAction.Buttons -> scriptButtons = action.list.groupBy({ it.first }, { it.second })
            is FrameAction.Hit -> Unit
        }
    }

    /** 点脚本按钮：脚本层发出以按钮名为名的事件。 */
    fun clickScriptButton(script: String, name: String) {
        scriptCommands.tryEmit("window.__gorpButton&&__gorpButton(${JsonPrimitive(script)},${JsonPrimitive(name)})")
    }

    private fun scriptEvent(name: String, vararg args: Int) {
        scriptCommands.tryEmit("window.__gorpScriptEvent&&__gorpScriptEvent(" + (listOf(JsonPrimitive(name).toString()) + args.map(Int::toString)).joinToString(",") + ")")
    }

    /** 离开对话时把还没落盘的草稿补上：防抖期间被返回键带走，写了一半的内容不能丢。 */
    override fun onCleared() {
        saving?.cancel()
        drafts.edit().putString(chatId, draft).apply()
        super.onCleared()
    }

    /** 点候选行动：要检定的先在本地掷骰，行动和结果一起填进输入框，不直接发。 */
    fun pickOption(text: String) {
        viewModelScope.launch {
            val needsCheck = text.trim() in checked
            val result = if (needsCheck) runCatching { engine.rollOption(chatId, text) }.getOrNull() else null
            input = result?.let { CheckRoller.withResult(text, it) } ?: text
            // 查不到属性时不拿默认目标值假掷；给一句极短提示，别让玩家以为按钮没反应。
            if (needsCheck && result == null) Feedback.show("属性表里没有这项")
        }
    }

    /** 主动检定掷出的结果，等输入框插到光标处后清空。 */
    var pendingCheck by mutableStateOf<CheckRoller.Result?>(null)

    /** 主动检定面板：属性书和主角名。 */
    suspend fun checkBook() = engine.checkBook(chatId)

    fun send() {
        val text = input.trim()
        if (text.isEmpty()) return
        // 正在翻旧楼层时发消息，先回到最新：不然新楼落在看不见的地方。
        peek.value = null
        engine.send(chatId, text)
        input = ""
    }

    fun stop() = engine.stop(chatId)
    fun retry() = engine.retry(chatId)
    fun regenerate(feedback: String? = null) = engine.regenerate(chatId, feedback)
    /** AI 重填某一楼的记录表；guidance 是「上次哪里填错了」。 */
    fun refillTables(replyId: Long, guidance: String? = null) = viewModelScope.launch { engine.refillTables(chatId, replyId, guidance) }
    /** 只重算纪要类周期表，不重复加摘要文字。 */
    fun refillPeriodic() = viewModelScope.launch { engine.refillPeriodic(chatId) }
    fun swipe(message: MessageEntity, step: Int) = viewModelScope.launch {
        // 切版本不改最后一楼 id，options 收集器按 (lastId, running) 去重不会重读；切成功后主动刷新一次。
        if (engine.swipe(chatId, message.id, step)) {
            options = engine.options(chatId)
            checked = engine.checkedOptions(chatId)
        }
        else if (step > 0) engine.regenerate(chatId)
    }
    fun illustrate(message: MessageEntity) = engine.illustrateFloor(chatId, message.id)
    fun redraw(record: dev.gorp.app.data.image.Record, prompt: String? = null) = engine.redraw(chatId, record, prompt)
    /** 重新抽卡：同提示词换 seed，新增一个版本，不覆盖原图。 */
    fun reroll(record: dev.gorp.app.data.image.Record) = engine.reroll(chatId, record)

    /** 局部重绘 / 图生图：原图上涂过的区域（没涂就是整张）按提示词重画，结果作为新版本进同一个槽位。 */
    fun inpaint(record: dev.gorp.app.data.image.Record, mask: ByteArray?, prompt: String?, strength: Double) =
        engine.inpaint(chatId, record, mask, prompt, strength)

    /** 没画成的插图占位再画一次。 */
    fun retryIllustration(record: dev.gorp.app.data.image.Record) = engine.retryIllustration(chatId, record)
    /** 切换生效版本（上一张 / 下一张）。 */
    fun selectIllustration(record: dev.gorp.app.data.image.Record) = viewModelScope.launch {
        engine.selectIllustration(chatId, record.id)
        reload()
    }
    /** 打开详情：记录来自 list()（旧独立图的 slotId 已兜底为自身 id），记下槽位 id 和被点的那张图 id。 */
    fun openDetail(record: dev.gorp.app.data.image.Record) {
        reload()
        detailSlotId.value = record.slotId
        detailRecordId.value = record.id
    }
    /** 打开全屏查看页（同一楼的多张左右滑、下面四个操作）。 */
    fun openViewer(record: dev.gorp.app.data.image.Record) {
        reload()
        viewerSlotId.value = record.slotId.ifEmpty { record.id }
    }
    fun closeViewer() { viewerSlotId.value = null }

    /** 查看页的删除：删掉这张图（整个槽位），查看页自己停在相邻的一张或关闭。 */
    fun deleteIllustrationSlot(record: dev.gorp.app.data.image.Record) = viewModelScope.launch {
        engine.deleteSlot(chatId, record.slotId.ifEmpty { record.id })
        reload()
    }
    fun closeDetail() {
        detailSlotId.value = null
        detailRecordId.value = null
    }

    fun deleteIllustration(record: dev.gorp.app.data.image.Record) = viewModelScope.launch {
        engine.deleteIllustration(chatId, record.id)
        reload()
    }

    /** 删整个槽位（详情弹层「删除整个槽位共 N 版」）。 */
    fun deleteSlot(record: dev.gorp.app.data.image.Record) = viewModelScope.launch {
        engine.deleteSlot(chatId, record.slotId)
        detailSlotId.value = null
        detailRecordId.value = null
        reload()
    }

    /** 从磁盘重读：正文只认选中版本并按 message.id 归档（旧数据 floor 回退），图库保留全部版本。 */
    fun reload() = reloadFor(messages.value)

    /** 只给已经在内存里的楼读插图；翻页后拿新窗口调一次，别按整局读。 */
    private fun reloadFor(list: List<MessageEntity>) {
        val selected = engine.selectedByMessage(chatId, list.map { it.id })
        present.value = selected.values.flatten().filter { app.illustrationFile(chatId, it.id).exists() }.map { it.id }.toSet()
        illustrations.value = selected
        gallery.value = engine.gallery(chatId)
    }

    /** 插图存进系统相册（Pictures/GoRP）。 */
    fun saveToGallery(record: dev.gorp.app.data.image.Record) = viewModelScope.launch {
        val file = app.illustrationFile(chatId, record.id)
        val ok = withContext(Dispatchers.IO) { runCatching { Gallery.save(app, file, "GoRP_${record.id.take(8)}.png") }.isSuccess }
        Feedback.show(if (ok) "已存到相册" else "保存失败")
    }
    fun dismissError() = engine.dismissError(chatId)

    /** 待写的导出临时文件；用户确认保存位置后拷进 Uri，然后删掉。 */
    private var pendingExport: java.io.File? = null

    /** 导出的是不是小说 EPUB（决定写完后的提示文案）。 */
    private var pendingNovel = false

    /** 上次取消保存留下的 export-*.tmp 先清掉，免得堆垃圾。 */
    private fun clearExportTemps() {
        app.cacheDir.listFiles { f -> f.name.startsWith("export-") && f.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    /** 先备好 jsonl 和文件名，名字交给系统的「另存为」；正文落临时文件，不留在堆上。 */
    fun prepareExport(onName: (String) -> Unit) = viewModelScope.launch {
        clearExportTemps()
        // jsonl 是纯文本叙事格式，只写对话正文，不带插图文件，也不含任何图片数据。
        val (name, text) = engine.exportChat(chatId) { Feedback.show("状态段写入失败") }
        val file = java.io.File(app.cacheDir, "export-${System.nanoTime()}.tmp")
        val packed = runCatching { withContext(Dispatchers.IO) { file.writeText(text) } }
        if (packed.isFailure) {
            file.delete()
            Feedback.show(packed.exceptionOrNull()?.let { dev.gorp.app.chat.Failures.of("导出失败", it) } ?: "导出失败：写不进缓存目录")
            return@launch
        }
        pendingExport = file
        pendingNovel = false
        onName(name.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
    }

    /**
     * 导出用的纯文字：走和楼层同一条显示链（卡正则 → 去协议块 → 去标签），HTML 面板整段不进正文。
     * 直接拿 [MessageEntity.content] 的话，电子书里会冒出 `<avra_status>` 这类卡内标签和面板原文。
     */
    private fun plainText(message: MessageEntity, scripts: List<dev.gorp.app.chat.CardRegex.Script>): String =
        dev.gorp.app.chat.CardRegex.displaySegments(
            dev.gorp.app.chat.CardRegex.shown(message.content, scripts, message.role == "user", 0),
        ).filterIsInstance<dev.gorp.app.chat.CardRegex.Segment.Text>()
            .joinToString("\n\n") { it.text.trim() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

    /** 导出成 EPUB 小说：去掉变量块，只把选中版本的插图按 messageId 关联、按锚点插回原处。 */
    fun prepareNovel(onName: (String) -> Unit) = viewModelScope.launch {
        clearExportTemps()
        // EPUB 只带每楼选中的那一版插图；记录表、纪要、其它抽卡版本都不在里面。
        val chat = engine.chat(chatId) ?: return@launch
        val card = engine.card(chat.cardId)
        // 导出要整本小说，不能只导界面窗口里那几十楼。
        val list = withContext(Dispatchers.IO) { engine.allMessages(chatId) }
        val file = java.io.File(app.cacheDir, "export-${System.nanoTime()}.tmp")
        Feedback.show("正在打包 EPUB（只含正文和选中版本插图）…")
        val packed = runCatching {
            withContext(Dispatchers.IO) {
                val records = engine.selectedByMessage(chatId, list.map { it.id })
                val cardScripts = dev.gorp.app.chat.CardRegex.scripts(card, engine.writePreset(chat.cardId, engine.profile(chat.cardId)))
                val floors = list.map { message ->
                    // 图片只带文件引用，写 zip 时才按需读单张，避免上百张插图同时驻留内存。
                    val pictures = records[message.id].orEmpty().sortedBy { it.slot }.mapNotNull { record ->
                        app.illustrationFile(chatId, record.id).takeIf { it.exists() }?.let { dev.gorp.app.chat.NovelExport.Picture(record.anchor, file = it) }
                    }
                    dev.gorp.app.chat.NovelExport.Floor(message.role == "user", plainText(message, cardScripts), pictures)
                }
                java.io.FileOutputStream(file).use { dev.gorp.app.chat.NovelExport.writeEpub(it, chat.title.ifBlank { card.name }, app.settings.userName.value, floors) }
            }
        }
        if (packed.isFailure) {
            file.delete()
            Feedback.show(packed.exceptionOrNull()?.let { dev.gorp.app.chat.Failures.of("导出失败", it) } ?: "导出失败：写不进缓存目录")
            return@launch
        }
        pendingExport = file
        pendingNovel = true
        onName((chat.title.ifBlank { card.name } + ".epub").replace(Regex("[\\\\/:*?\"<>|]"), "_"))
    }

    fun writeExport(uri: android.net.Uri) = viewModelScope.launch {
        val src = pendingExport ?: return@launch
        val novel = pendingNovel
        pendingExport = null
        pendingNovel = false
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                app.contentResolver.openOutputStream(uri)?.use { out -> src.inputStream().use { it.copyTo(out) } } ?: error("写不进去")
            }.also { src.delete() }.isSuccess
        }
        Feedback.show(if (ok) { if (novel) "已导出 EPUB（含选中版本插图）" else "已导出" } else "导出失败")
    }

    /** 从这一楼分出一局新对话，打开它。 */
    fun fork(message: MessageEntity, onOpen: (String) -> Unit) = viewModelScope.launch {
        // 楼号从库里查：界面窗口只装了最近几十楼，下标不等于楼号。
        val floor = withContext(Dispatchers.IO) { engine.floorOf(message.id) } ?: return@launch
        runCatching { app.branches.fork(chatId, floor) }
            .onSuccess(onOpen)
            .onFailure { Feedback.failure("分支失败", it) }
    }


    fun rewind(message: MessageEntity) = viewModelScope.launch {
        engine.rewind(chatId, message.id)?.let { if (input.isBlank()) input = it }
    }

    fun edit(message: MessageEntity, text: String, recompute: Boolean = false) = viewModelScope.launch {
        engine.edit(message.id, text)
        if (recompute) engine.recomputeAfterEdit(chatId, message.id)
    }

    companion object {
        /** 对话 id 从创建参数（[ChatRoute.ARG_ID]）里取：导航返回栈条目和 [ChatOwner] 都这样给，界面不再手动 key。 */
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val application = checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY])
                val id = checkNotNull(this[DEFAULT_ARGS_KEY]?.getString(ChatRoute.ARG_ID)) { "缺对话 id" }
                ChatViewModel(application, id)
            }
        }
    }
}
