package dev.gorp.app.chat

import dev.gorp.app.data.db.MessageEntity

/**
 * 每楼 [Turn] 的缓存。
 *
 * 一楼几万字时 [Mvu.forPrompt] 要跑一遍整段正则；几千楼的对话每次显示渲染都会把整段历史重新转一遍，
 * 叠加起来就是平方级的开销（真机上直接几秒的卡顿）。这里按消息 id 缓存转换结果，键里带内容哈希，
 * 正文改过才重算；[capacity] 是上限，几万楼也不会一直涨。
 *
 * 只做纯内存查表，不碰数据库和 Android，方便单测。
 */
internal class TurnCache(
    private val capacity: Int = 4096,
    private val build: (MessageEntity) -> Turn = { ChatEngine.turn(it) },
) {
    private val map = object : LinkedHashMap<Long, Pair<Int, Turn>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Pair<Int, Turn>>?) = size > capacity
    }

    /** 当前缓存条数（单测用）。 */
    val size: Int get() = synchronized(map) { map.size }

    /** 整段历史转 [Turn]；同一楼内容没变时不再调用 [build]。 */
    fun of(history: List<MessageEntity>): List<Turn> {
        if (history.isEmpty()) return emptyList()
        val out = ArrayList<Turn>(history.size)
        synchronized(map) {
            for (message in history) {
                val tag = message.content.hashCode()
                val hit = map[message.id]
                if (hit != null && hit.first == tag) out += hit.second
                else build(message).also { map[message.id] = tag to it }.let(out::add)
            }
        }
        return out
    }

    fun clear() = synchronized(map) { map.clear() }
}
