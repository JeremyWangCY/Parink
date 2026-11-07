package dev.gorp.app.chat

import kotlinx.serialization.json.JsonObject

/**
 * 生成中卡片页面写的变量（replaceVariables / Mvu.replaceMvuData）先排在这里，落楼后再按顺序写。
 * 同一对话里同一目标（类型 + 楼层）只留最后一次：脚本常常一轮写好几遍，中间值写了也会被盖掉。
 * 纯数据结构，线程安全，JVM 单测直接验。
 */
class VariableQueue {
    data class Write(val type: String, val index: Int?, val value: JsonObject)

    private val pending = mutableMapOf<String, LinkedHashMap<String, Write>>()

    /** 排进去；返回 true 表示这个对话原来没有排队的（调用方这时起一个等落楼的协程）。 */
    @Synchronized
    fun put(chatId: String, write: Write): Boolean {
        val queue = pending.getOrPut(chatId) { LinkedHashMap() }
        val fresh = queue.isEmpty()
        val key = "${write.type}:${write.index}"
        queue.remove(key)
        queue[key] = write
        return fresh
    }

    /** 取走这个对话排着的全部写入（按最后一次写的先后）。 */
    @Synchronized
    fun drain(chatId: String): List<Write> = pending.remove(chatId)?.values?.toList().orEmpty()
}
