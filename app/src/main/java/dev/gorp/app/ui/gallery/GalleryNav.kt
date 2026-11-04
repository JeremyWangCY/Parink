package dev.gorp.app.ui.gallery

import dev.gorp.app.data.image.Record
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 从图库「回到那一层」的目标：对话 id + 楼的消息 id（旧数据没有 messageId 时带 floor 回退）。 */
data class NavFocus(val chatId: String, val messageId: Long?, val floor: Int?)

/**
 * 进程级的一次性导航请求。图库先 [toRecord] 记下目标楼，再打开（或回到）对话；
 * ChatScreen 收集 [focus]，命中后把列表滚到那一楼并 [consume] 掉。
 * 放在共享对象里而不是某个 ViewModel，避免对话已打开、ViewModel 被缓存时 init 不再触发而丢失导航。
 */
object GalleryNav {
    private val _focus = MutableStateFlow<NavFocus?>(null)
    val focus: StateFlow<NavFocus?> = _focus.asStateFlow()

    fun toRecord(chatId: String, record: Record) {
        _focus.value = NavFocus(chatId, record.messageId, record.floor)
    }

    fun consume() {
        _focus.value = null
    }
}
