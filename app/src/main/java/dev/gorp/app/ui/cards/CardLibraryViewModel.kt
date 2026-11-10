package dev.gorp.app.ui.cards

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.card.CardFormatException
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.card.Opening
import dev.gorp.app.data.db.CardEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import dev.gorp.app.ui.theme.Feedback
import dev.gorp.app.ui.theme.UiMessage
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CardLibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val library = (application as GoRPApp).cards
    private val engine = (application as GoRPApp).chats

    /** 卡列表；第一次查回来之前是 null，好和「真的没有卡」分开。 */
    val cards = library.observe().stateIn<List<CardEntity>?>(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 打开的卡：id 与解析结果；解析失败时 card 为 null。 */
    val opened = MutableStateFlow<Pair<String, CharacterCard?>?>(null)

    /** 打开的卡的对话列表。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    val chats = opened.map { it?.first }.distinctUntilChanged().flatMapLatest { id -> id?.let(engine::observeChats) ?: flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 所有卡的最近对话，对话页按时间分组。 */
    val recent = engine.observeRecent().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * 封面文件确实在的卡 id。在 IO 线程查一次文件，界面只读这个集合：
     * 组合期不再 `File.exists()`，也不会出现「标了有封面、文件却不在」时先空一块再换首字的跳动。
     */
    val covers = cards.map { list ->
        withContext(Dispatchers.IO) { list.orEmpty().filter { it.hasCover && library.coverFile(it.id).isFile }.map { it.id }.toSet() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** 做过初始化（有工作台档案）的卡 id：档案变了重算，读档案在 IO 线程，不在组合期逐张 get。 */
    val initialized = combine(cards, (application as GoRPApp).profiles.revision) { list, _ -> list.orEmpty() }
        .map { list -> withContext(Dispatchers.IO) { list.filter { (getApplication<Application>() as GoRPApp).profiles.get(it.id) != null }.map { it.id }.toSet() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** 全局世界书：名字和条目数。 */
    val books = MutableStateFlow<List<Pair<String, Int>>>(emptyList())

    /** 绑了这本世界书（附加）的卡 id。 */
    val bookCards = MutableStateFlow<Set<String>>(emptySet())

    fun loadBooks() = viewModelScope.launch {
        val store = (getApplication<Application>() as GoRPApp).books
        books.value = withContext(Dispatchers.IO) { store.names().map { it to (store.read(it)?.size ?: 0) } }
    }

    fun importBooks(uris: List<Uri>) = viewModelScope.launch {
        val store = (getApplication<Application>() as GoRPApp).books
        val resolver = getApplication<Application>().contentResolver
        val names = mutableListOf<String>()
        for (uri in uris) {
            try {
                names += withContext(Dispatchers.IO) {
                    val text = resolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: throw IllegalArgumentException("读不到文件")
                    val file = uri.lastPathSegment.orEmpty().substringAfterLast('/').substringBeforeLast('.').ifBlank { "世界书" }
                    val (name, entries) = dev.gorp.app.data.card.TavernWorld.parse(text, file)
                    store.write(name, entries)
                    "$name（${entries.size} 条）"
                }
            } catch (error: Exception) {
                Feedback.failure("导入失败", error)
            }
        }
        if (names.isNotEmpty()) Feedback.show("已导入：${names.joinToString("、")}")
        loadBooks()
    }

    fun deleteBook(name: String) = viewModelScope.launch {
        withContext(Dispatchers.IO) { (getApplication<Application>() as GoRPApp).books.delete(name) }
        loadBooks()
    }

    fun loadBookCards(name: String) = viewModelScope.launch {
        val store = (getApplication<Application>() as GoRPApp).books
        bookCards.value = withContext(Dispatchers.IO) { cards.value.orEmpty().filter { name in store.binding(it.id).additional }.map { it.id }.toSet() }
    }

    /** 把世界书作为附加世界书挂到卡上或取下。 */
    fun toggleBook(name: String, cardId: String) = viewModelScope.launch {
        val store = (getApplication<Application>() as GoRPApp).books
        withContext(Dispatchers.IO) {
            val binding = store.binding(cardId)
            val additional = if (name in binding.additional) binding.additional - name else binding.additional + name
            engine.bindBooks(cardId, binding.copy(additional = additional))
        }
        loadBookCards(name)
    }

    /** 打开的对话世界书：对话 id 和内容（读回来之前内容是 null）。 */
    val chatBook = MutableStateFlow<Pair<String, dev.gorp.app.chat.ChatEngine.ChatBookView?>?>(null)

    fun openChatBook(chatId: String?) {
        chatBook.value = chatId?.let { it to null }
        if (chatId != null) reloadChatBook(chatId)
    }

    private fun reloadChatBook(chatId: String) = viewModelScope.launch {
        val view = runCatching { engine.chatBook(chatId) }.onFailure { Feedback.failure("读不了对话世界书", it) }.getOrNull()
        if (chatBook.value?.first == chatId) chatBook.value = chatId to view
    }

    /** 改或新增（[uid] 为 null）对话里的一条，只落在这个对话里。 */
    fun saveChatEntry(chatId: String, uid: Int?, raw: kotlinx.serialization.json.JsonObject) = viewModelScope.launch {
        runCatching { engine.putChatEntry(chatId, uid, raw) }.onFailure { Feedback.failure("没存上", it) }
        reloadChatBook(chatId)
    }

    fun revertChatEntry(chatId: String, uid: Int) = viewModelScope.launch {
        engine.revertChatEntry(chatId, uid)
        reloadChatBook(chatId)
    }

    fun coverFile(id: String) = library.coverFile(id)

    fun import(uris: List<Uri>) = viewModelScope.launch {
        val resolver = getApplication<Application>().contentResolver
        val added = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        for (uri in uris) {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    resolver.openInputStream(uri)?.use { input ->
                        val data = input.readBytes()
                        if (data.size > MAX_BYTES) throw CardFormatException("文件超过 ${MAX_BYTES / 1024 / 1024}MB")
                        data
                    } ?: throw CardFormatException("读不到文件")
                }
                val result = library.import(bytes)
                if (result.duplicate) skipped += result.card.name else added += result.card.name
            } catch (error: CardFormatException) {
                Feedback.show(UiMessage("导入失败：${error.message}", long = true))
            } catch (error: Exception) {
                Feedback.failure("导入失败", error)
            }
        }
        // 同一张卡再导入一次不会覆盖，「已导入」会让人以为库里的旧卡被换掉了。
        if (added.isNotEmpty()) Feedback.show("已导入：${added.joinToString("、")}")
        if (skipped.isNotEmpty()) Feedback.show("库里已有，没有覆盖：${skipped.joinToString("、")}")
    }

    fun open(id: String) = viewModelScope.launch {
        opened.value = id to null
        opened.value = id to runCatching { library.load(id) }.getOrNull()
    }

    fun newChat(cardId: String, opening: Opening?, onCreated: (String) -> Unit) = viewModelScope.launch {
        try {
            val id = engine.create(cardId, opening)
            close()
            onCreated(id)
        } catch (error: Exception) {
            Feedback.failure("新建对话失败", error)
        }
    }

    private var pendingCard: ByteArray? = null

    /** 卡导出：合并了世界书和改造结果的那份，PNG 带封面（没有封面就画一张纯色的）。 */
    fun prepareCardExport(cardId: String, png: Boolean, onName: (String) -> Unit) = viewModelScope.launch {
        try {
            val card = engine.card(cardId)
            pendingCard = withContext(Dispatchers.IO) {
                if (!png) dev.gorp.app.data.card.CardExport.json(card).toByteArray()
                else dev.gorp.app.data.card.CardExport.png(card, pngCover(library.coverFile(cardId)))
            }
            onName(card.name.replace(Regex("[\\\\/:*?\"<>|]"), "_") + if (png) ".png" else ".json")
        } catch (error: Exception) {
            Feedback.failure("导出失败", error)
        }
    }

    fun writeCardExport(uri: android.net.Uri) = viewModelScope.launch {
        val bytes = pendingCard ?: return@launch
        pendingCard = null
        withContext(Dispatchers.IO) {
            runCatching { getApplication<Application>().contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("写不进去") }
        }.fold({ Feedback.show("已导出") }, { Feedback.failure("导出失败", it) })
    }

    private fun pngCover(file: java.io.File): ByteArray {
        val bytes = file.takeIf { it.exists() }?.readBytes()
        if (bytes != null && dev.gorp.app.data.card.CardFiles.isPng(bytes)) return bytes
        val bitmap = bytes?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
            ?: android.graphics.Bitmap.createBitmap(400, 600, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3D4A6B.toInt()) }
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** ST 导出的 .jsonl 导成这张卡的新对话。 */
    fun importChat(cardId: String, uri: android.net.Uri, onCreated: (String) -> Unit) = viewModelScope.launch {
        try {
            val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: error("读不出来")
            }
            val id = engine.importChat(cardId, text)
            close()
            onCreated(id)
        } catch (error: Exception) {
            Feedback.failure("导入对话失败", error)
        }
    }

    fun deleteChat(id: String) = viewModelScope.launch { engine.deleteChat(id) }

    fun close() {
        opened.value = null
    }

    fun delete(id: String) = viewModelScope.launch {
        close()
        // 对话会跟着卡在库里级联删掉，可每一局自己的纪要、记忆、分支、插图是按对话 id 存的文件，
        // 不跟着走。先按对话删一遍，再删卡，否则这些文件就没人认领了。
        runCatching { engine.chatIds(id).forEach { engine.deleteChat(it) } }
        library.delete(id)
        withContext(Dispatchers.IO) {
            val app = getApplication<GoRPApp>()
            // 卡的设置、工作台档案（记录表状态、自定义表、回滚快照）都按卡 id 存在别处，
            // 只删卡文件和设置会留下孤儿档案——重新导入同一张卡还会把旧状态带回来。
            runCatching { app.profiles.delete(id) }
            app.setups.delete(id)
            runCatching { app.workbench.forget(id) }
        }
    }

    private companion object {
        const val MAX_BYTES = 64 * 1024 * 1024
    }
}
