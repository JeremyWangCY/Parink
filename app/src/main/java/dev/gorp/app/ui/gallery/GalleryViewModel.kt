package dev.gorp.app.ui.gallery

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.gorp.app.GoRPApp
import dev.gorp.app.data.image.Record
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 全局图库：按对话分组的全部插图（含历史版本），以及详情弹层的选中组与增删选操作。 */
class GalleryViewModel(application: Application) : AndroidViewModel(application) {
    private val gorp = application as GoRPApp

    /** 最近对话，用来给筛选下拉和格子角标取对话名。 */
    private val recent = gorp.chats.observeRecent().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _all = MutableStateFlow<Map<String, List<Record>>>(emptyMap())
    val all: StateFlow<Map<String, List<Record>>> = _all.asStateFlow()

    /** 当前打开的详情：chatId to groupId。 */
    private val _detail = MutableStateFlow<Pair<String, String>?>(null)
    val detail: StateFlow<Pair<String, String>?> = _detail.asStateFlow()

    fun refresh() = viewModelScope.launch {
        _all.value = withContext(Dispatchers.IO) { gorp.chats.allGallery() }
    }

    init {
        refresh()
        // 重新抽卡 / 重画走 launchSide，结束后（running 变化）自动刷新全局图库。
        viewModelScope.launch {
            gorp.chats.generations.map { m -> m.mapValues { (_, g) -> g.running } }
                .distinctUntilChanged().collect { refresh() }
        }
    }

    fun title(chatId: String): String =
        recent.value.firstOrNull { it.id == chatId }?.title?.takeIf { it.isNotBlank() } ?: "对话"

    fun file(chatId: String, id: String) = gorp.illustrationFile(chatId, id)

    fun openDetail(chatId: String, record: Record) = viewModelScope.launch {
        val gid = gorp.chats.ensureGroup(chatId, record.id) ?: return@launch
        refresh()
        _detail.value = chatId to gid
    }

    fun closeDetail() {
        _detail.value = null
    }

    fun reroll(chatId: String, record: Record) = gorp.chats.reroll(chatId, record)

    fun select(chatId: String, id: String) = viewModelScope.launch {
        withContext(Dispatchers.IO) { gorp.chats.selectIllustration(chatId, id) }
        refresh()
    }

    fun delete(chatId: String, id: String) = viewModelScope.launch {
        withContext(Dispatchers.IO) { gorp.chats.deleteIllustration(chatId, id) }
        refresh()
    }
}
