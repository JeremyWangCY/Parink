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

/** 全局图库：按对话分组的全部插图（含历史版本），以及详情弹层的槽位与增删选操作。 */
class GalleryViewModel(application: Application) : AndroidViewModel(application) {
    private val gorp = application as GoRPApp

    /** 最近对话，用来给筛选下拉和格子角标取对话名（标题来自 ChatEntity.title）。 */
    private val recent = gorp.chats.observeRecent().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _all = MutableStateFlow<Map<String, List<Record>>>(emptyMap())
    val all: StateFlow<Map<String, List<Record>>> = _all.asStateFlow()

    /** 当前打开的详情：chatId to slotId。 */
    private val _detail = MutableStateFlow<Pair<String, String>?>(null)
    val detail: StateFlow<Pair<String, String>?> = _detail.asStateFlow()

    /** 打开详情时被点的那张图 id（[detail] 只记槽位），弹层据此定位到历史版本；null 时回退到选中版本。 */
    private val _detailRecordId = MutableStateFlow<String?>(null)
    val detailRecordId: StateFlow<String?> = _detailRecordId.asStateFlow()

    /** 图库占用：张数与字节数。 */
    private val _usage = MutableStateFlow(0 to 0L)
    val usage: StateFlow<Pair<Int, Long>> = _usage.asStateFlow()

    fun refresh() = viewModelScope.launch {
        _all.value = withContext(Dispatchers.IO) { gorp.chats.allGallery() }
        _usage.value = withContext(Dispatchers.IO) { gorp.chats.galleryUsage() }
    }

    /** 插图占多少地方：张数 + 字节数，统计全部对话。 */
    fun refreshUsage() = viewModelScope.launch {
        _usage.value = withContext(Dispatchers.IO) { gorp.chats.galleryUsage() }
    }

    /** 清理历史版本、没画成的记录和孤儿文件；当前生效的图留着。 */
    fun prune() = viewModelScope.launch {
        withContext(Dispatchers.IO) { gorp.chats.pruneGallery() }
        _detail.value = null
        _detailRecordId.value = null
        refresh()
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

    /** 记录来自 list()（旧独立图的 slotId 已兜底为自身 id），记下槽位 id 和被点的那张图 id。 */
    fun openDetail(chatId: String, record: Record) {
        refresh()
        _detail.value = chatId to record.slotId
        _detailRecordId.value = record.id
    }

    fun closeDetail() {
        _detail.value = null
        _detailRecordId.value = null
    }

    fun reroll(chatId: String, record: Record) = gorp.chats.reroll(chatId, record)

    /** 做成视频：产物放在图旁边的 mp4。 */
    fun animate(chatId: String, record: Record) = gorp.chats.animate(chatId, record)

    /** 局部重绘：涂过的区域按提示词重画，结果作为新版本进同一个槽位。 */
    fun inpaint(chatId: String, record: Record, mask: ByteArray, prompt: String?, strength: Double) =
        gorp.chats.inpaint(chatId, record, mask, prompt, strength)

    fun select(chatId: String, id: String) = viewModelScope.launch {
        withContext(Dispatchers.IO) { gorp.chats.selectIllustration(chatId, id) }
        refresh()
    }

    fun delete(chatId: String, id: String) = viewModelScope.launch {
        withContext(Dispatchers.IO) { gorp.chats.deleteIllustration(chatId, id) }
        refresh()
    }

    fun deleteSlot(chatId: String, slotId: String) = viewModelScope.launch {
        withContext(Dispatchers.IO) { gorp.chats.deleteSlot(chatId, slotId) }
        _detail.value = null
        _detailRecordId.value = null
        refresh()
    }
}
