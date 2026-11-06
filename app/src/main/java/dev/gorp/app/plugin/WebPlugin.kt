package dev.gorp.app.plugin

import dev.gorp.app.chat.Agent
import dev.gorp.app.chat.WebTools
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.data.web.Web
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.File

/**
 * 联网搜索：给构思和正文 web_search / fetch_url 两个工具。默认关（见 [Builtins.DEFAULT_OFF]），
 * 插件关着时宿主不会调 [tools]，输入框旁也没有开关。
 *
 * 每局一个开关，记在 [file]（chatId → 开没开）；没拨过的局沿用卡设置里原来的「联网」（[CardSetups.Setup.web]），
 * 所以老用户升级后卡上的设置还在，打开插件就照旧生效。工具只在卡开了「查资料」时才会给到模型。
 */
class WebPlugin(private val web: Web, private val file: File) : BuiltinPlugin {
    override val manifest = Builtins.WEB

    private val state = MutableStateFlow(load())
    val chats: StateFlow<Map<String, Boolean>> = state

    fun on(chatId: String, setup: CardSetups.Setup): Boolean = state.value[chatId] ?: setup.web

    @Synchronized
    fun set(chatId: String, on: Boolean) {
        val next = state.value + (chatId to on)
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(JsonObject(next.mapValues { JsonPrimitive(it.value) }).toString())
        if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
        state.value = next
    }

    override fun tools(turn: BuiltinPlugin.Turn): List<Agent.Tool> = if (on(turn.chatId, turn.setup)) WebTools.of(web) else emptyList()

    private fun load(): Map<String, Boolean> = runCatching {
        (Json.parseToJsonElement(file.readText()) as JsonObject).mapNotNull { (id, value) -> (value as? JsonPrimitive)?.booleanOrNull?.let { id to it } }.toMap()
    }.getOrDefault(emptyMap())
}
