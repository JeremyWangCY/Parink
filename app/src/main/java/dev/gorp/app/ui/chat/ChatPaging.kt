package dev.gorp.app.ui.chat

import dev.gorp.app.data.db.MessageEntity

/**
 * 对话列表的分页窗口。界面上只留"最近一屏 + 用户上滑翻出来的几页"，
 * 更早的楼存在库里但不进内存——几千楼时这一条才是内存和帧率的命门。
 *
 * 注意：这里只影响**显示**。发给模型的上下文由 [dev.gorp.app.chat.ChatEngine] 自己按窗口和纪要组装，
 * 用户在界面上翻得再早，也不会改变 AI 看到的输入。
 */
object ChatPaging {
    /** 进对话时先只读最近这么多楼。 */
    const val TAIL = 60

    /** 每次上滑多读这么多楼。 */
    const val PAGE = 40

    /**
     * 把翻出来的旧页接在尾巴前面。[older] 里可能还留着已经被回退删掉的楼（seq 在尾巴之后），
     * 也可能和尾巴之间断了档（跳转、重新载入），这些都不能接——列表断一节比少几楼更糟。
     * 只保留紧挨着尾巴、且楼号连续的那一段。尾巴为空时只认旧页（首次加载还没回来）。
     */
    fun merge(older: List<MessageEntity>, tail: List<MessageEntity>): List<MessageEntity> {
        if (older.isEmpty()) return tail
        if (tail.isEmpty()) return older
        val edge = tail.first().seq
        val kept = ArrayList<MessageEntity>()
        var expected = edge - 1
        for (item in older.asReversed()) {
            // 尾巴已经覆盖到的楼（回退后重新读到的）先跳过。
            if (item.seq >= edge) continue
            if (item.seq != expected) break
            kept.add(0, item)
            expected--
        }
        return if (kept.isEmpty()) tail else kept + tail
    }

    /** 还有更早的楼可翻：窗口不是从 0 楼开始。 */
    fun hasOlder(window: List<MessageEntity>): Boolean = (window.firstOrNull()?.seq ?: 0) > 0
}
