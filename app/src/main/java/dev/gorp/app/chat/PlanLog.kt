package dev.gorp.app.chat

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 每楼的构思原文：构思（planner）这一轮回了什么、`<recall>` 写了什么、程序认出了哪些、哪些没认出。
 * 楼层菜单「构思原文」里看；召回没生效时靠它判断是构思没写、写空了，还是写了但对不上表格行。
 * 和评审记录一样按对话一个文件、只留最近 [KEEP] 楼，删楼时按存活楼清掉。
 */
class PlanLog(private val root: File) {
    @Serializable
    data class Entry(
        val raw: String,
        /** `<recall>` 里的原文；构思没写这个块是 null，写了空块是 ""。 */
        val recall: String? = null,
        val picked: List<String> = emptyList(),
        val unknown: List<String> = emptyList(),
        val at: Long = 0,
    ) {
        /**
         * 构思原文页「召回」一段的正文：召回写没写；写了就一项一行列出来，再写认出了什么、认不出什么。
         * 存的是 `<recall>` 原文（旧楼也是，如 `; 名字, 名字`），显示时现拆，所以旧楼一样能正确显示。
         */
        fun recallLine(): String = when {
            recall == null -> "构思没写"
            recall.isBlank() || Recall.parse(recall).isEmpty() -> "写了空的"
            else -> Recall.lines(recall) + "\n认出：" + picked.joinToString("、").ifEmpty { "（无）" } +
                unknown.takeIf { it.isNotEmpty() }?.joinToString("、", "\n认不出：").orEmpty()
        }
    }

    private val json = Json { ignoreUnknownKeys = true }

    private fun file(chatId: String) = File(root, "$chatId.json")

    @Synchronized fun all(chatId: String): Map<Long, Entry> =
        runCatching { json.decodeFromString<Map<Long, Entry>>(file(chatId).readText()) }.getOrDefault(emptyMap())

    fun get(chatId: String, messageId: Long): Entry? = all(chatId)[messageId]

    @Synchronized fun put(chatId: String, messageId: Long, entry: Entry) {
        root.mkdirs()
        val next = (all(chatId) + (messageId to entry)).entries.sortedBy { it.key }.takeLast(KEEP).associate { it.key to it.value }
        file(chatId).writeText(json.encodeToString(next))
    }

    @Synchronized fun retain(chatId: String, alive: Set<Long>) {
        val target = file(chatId)
        if (!target.exists()) return
        target.writeText(json.encodeToString(all(chatId).filterKeys { it in alive }))
    }

    fun delete(chatId: String) { file(chatId).delete() }

    private companion object {
        /** 与评审记录对齐。 */
        const val KEEP = 200
    }
}
