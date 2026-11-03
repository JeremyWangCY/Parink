package dev.gorp.app.chat

import dev.gorp.app.data.db.MessageEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 一楼回复的各个版本（酒馆的 swipes）。列表包含当前显示的那版，但当前版以楼层的 content / variables 为准，
 * 切换前先把当前内容写回列表，所以编辑过的正文和结算过的变量都不会丢。
 */
object Swipes {
    @Serializable
    data class Version(val content: String, val variables: String? = null)

    private val json = Json { ignoreUnknownKeys = true }

    fun decode(text: String?): List<Version> =
        text?.let { runCatching { json.decodeFromString<List<Version>>(it) }.getOrNull() }.orEmpty()

    fun encode(versions: List<Version>): String? = versions.takeIf { it.size > 1 }?.let { json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Version.serializer()), it) }

    /** 这一楼的所有版本，当前版换成楼层里的最新内容。 */
    fun of(message: MessageEntity): List<Version> {
        val current = Version(message.content, message.variables)
        val list = decode(message.swipes)
        if (list.isEmpty()) return listOf(current)
        return list.mapIndexed { index, version -> if (index == message.swipeId.coerceIn(list.indices)) current else version }
    }
}
