package dev.gorp.app.plugin

import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.web.Web
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 联网搜索插件：默认关、每局开关、沿用卡上原来的「联网」。不发任何网络请求，只看给不给工具。 */
class WebPluginTest {
    @get:Rule val temp = TemporaryFolder()

    private val card = CharacterCard.from(Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"测试角色"}}""").jsonObject)

    private fun turn(chatId: String, setup: CardSetups.Setup) =
        BuiltinPlugin.Turn(chatId, "card1", card, setup, emptyList(), PluginHost.Ctx(JsonObject(emptyMap()), JsonObject(emptyMap())))

    private fun plugin(file: File = File(temp.root, "plugins/web-chats.json")) = WebPlugin(Web(), file)

    private fun names(plugin: WebPlugin, chatId: String, setup: CardSetups.Setup) = plugin.tools(turn(chatId, setup)).map { it.spec.name }

    @Test fun defaultOffAndOptIn() {
        val store = PluginStore(File(temp.root, "plugins"), Builtins.ALL)
        assertTrue("web" in Builtins.DEFAULT_OFF)
        assertFalse(store.isEnabled("web"))
        store.setEnabled("web", true)
        assertTrue(PluginStore(File(temp.root, "plugins"), Builtins.ALL).isEnabled("web"))
        // 外部插件不能占这个 id，也不能自己声明 web_search / fetch_url。
        assertTrue(Builtins.WEB.id in Builtins.IDS)
        assertTrue("web_search" in Plugins.RESERVED_TOOLS && "fetch_url" in Plugins.RESERVED_TOOLS)
    }

    @Test fun oldCardSettingStillCounts() {
        val web = plugin()
        assertEquals(listOf("web_search", "fetch_url"), names(web, "c1", CardSetups.Setup(web = true)))
        assertEquals(emptyList<String>(), names(web, "c1", CardSetups.Setup(web = false)))
    }

    @Test fun perChatSwitchOverridesAndPersists() {
        val file = File(temp.root, "plugins/web-chats.json")
        val web = plugin(file)
        web.set("c1", false)
        web.set("c2", true)
        val again = plugin(file)
        assertEquals(emptyList<String>(), names(again, "c1", CardSetups.Setup(web = true)))
        assertEquals(listOf("web_search", "fetch_url"), names(again, "c2", CardSetups.Setup(web = false)))
        // 没拨过的局不受影响。
        assertEquals(emptyList<String>(), names(again, "c3", CardSetups.Setup(web = false)))
        assertEquals(mapOf("c1" to false, "c2" to true), again.chats.value)
    }

    @Test fun brokenFileFallsBackToCard() {
        val file = File(temp.root, "web-chats.json").apply { writeText("{坏") }
        assertEquals(listOf("web_search", "fetch_url"), names(plugin(file), "c1", CardSetups.Setup(web = true)))
    }
}
