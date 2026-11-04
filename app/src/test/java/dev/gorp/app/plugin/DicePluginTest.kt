package dev.gorp.app.plugin

import dev.gorp.app.chat.DiceLog
import dev.gorp.app.chat.DiceService
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 骰子作为内置插件：默认关、面板、提示词注记、掷完之后只注入一次。
 * 属性来自这一楼的 MVU 变量，用合成的 stat_data，不碰任何真实卡片。
 */
class DicePluginTest {
    private val card = CharacterCard.from(Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"测试角色"}}""").jsonObject)

    private val stat = Json.parseToJsonElement(
        """{"角色":{"艾拉":{"敏捷":65,"侦查":70},"警卫":{"敏捷":45,"侦查":35}}}""",
    ).jsonObject

    private fun service(seed: Int = 7) = DiceService(DiceLog(), { Random(seed) })

    private fun turn(chatId: String = "c1") = BuiltinPlugin.Turn(
        chatId,
        "card1",
        card,
        CardSetups.Setup(),
        emptyList(),
        PluginHost.Ctx(JsonObject(emptyMap()), JsonObject(mapOf("variables" to stat))),
    )

    private fun values(vararg pairs: Pair<String, String>): Map<String, JsonElement> = pairs.associate { it.first to JsonPrimitive(it.second) }

    /** 面板是棵树（row / column 里套着按钮），断言要看整棵树。 */
    private fun List<PanelNode>.flat(): List<PanelNode> = flatMap { node ->
        when (node) {
            is PanelNode.Row -> listOf(node) + node.children.flat()
            is PanelNode.Column -> listOf(node) + node.children.flat()
            else -> listOf(node)
        }
    }

    private fun List<PanelNode>.texts(): List<String> = flat().filterIsInstance<PanelNode.Text>().map { it.text }

    private fun List<PanelNode>.buttons(): List<String> = flat().filterIsInstance<PanelNode.Button>().map { it.id }

    // ---- 清单与默认开关 ----

    @Test fun manifestIsABuiltinNamedDice() = runBlocking {
        val plugin = DicePlugin(service())
        assertEquals("dice", plugin.manifest.id)
        assertTrue(plugin.manifest.builtin)
        assertTrue("dice" in Builtins.ALL.map { it.id })
        assertTrue("dice" in Builtins.IDS)
        assertTrue("dice" in Builtins.DEFAULT_OFF)
        assertTrue(plugin.manifest.allows(Permission.UI))
        assertTrue(plugin.manifest.allows(Permission.PROMPT))
        assertTrue(plugin.manifest.allows(Permission.CHAT))
    }

    @Test fun diceIsOffByDefaultButTheOtherBuiltinsStayOn() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("dice-store").toFile()
        val store = PluginStore(dir, Builtins.ALL)
        val enabled = store.enabled().map { it.id }
        assertFalse("骰子默认关", "dice" in enabled)
        assertTrue(enabled.containsAll(listOf("script", "options", "image")))

        store.setEnabled("dice", true)
        assertTrue(store.isEnabled("dice"))
        // 重开仓库也记得：开关记在 enabled.json，和其他内置插件的 disabled.json 不打架。
        assertTrue(PluginStore(dir, Builtins.ALL).isEnabled("dice"))
        // 再关掉，其余内置插件不受影响。
        store.setEnabled("dice", false)
        assertFalse(PluginStore(dir, Builtins.ALL).isEnabled("dice"))
        assertTrue(PluginStore(dir, Builtins.ALL).isEnabled("script"))
        val disabled = java.io.File(dir, "disabled.json")
        assertFalse(disabled.exists() && disabled.readText().contains("\"dice\""))
    }

    // ---- 提示词注记 ----

    @Test fun promptIsNullWithoutRolls() = runBlocking {
        val plugin = DicePlugin(service())
        assertNull(plugin.prompt(turn()))
    }

    @Test fun promptNotesTheRollsOfThisTurn() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        dice.roll("c1", "2d6+3")
        val notes = plugin.prompt(turn())
        assertNotNull(notes)
        assertTrue(notes!!, notes.contains("2d6+3"))
        assertTrue(notes, notes.contains("掷骰"))
        // 另一局的记录不会串进来。
        assertNull(plugin.prompt(turn("c2")))
    }

    @Test fun promptNotesChecksWithAttributeAndResult() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        val check = dice.check("c1", stat, Json.parseToJsonElement("""{"attribute":"侦查","name":"艾拉"}""").jsonObject)
        val notes = plugin.prompt(turn())!!
        assertTrue(notes, notes.contains("侦查"))
        assertTrue(notes, notes.contains("1d100=${check.die}"))
        assertTrue(notes, notes.contains(check.rating))
    }

    @Test fun notesAreInjectedOnceThenConsumedAfterReply() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        dice.roll("c1", "1d20")
        assertNotNull(plugin.prompt(turn()))
        // 重试：还没落楼，同一批结果还在（不会因为重试就丢掉）。
        assertNotNull(plugin.prompt(turn()))
        plugin.afterReply(turn())
        assertNull("落楼之后不再重复注入", plugin.prompt(turn()))
        // 下一次掷骰重新有注记。
        dice.roll("c1", "1d6")
        assertTrue(plugin.prompt(turn())!!.contains("1d6"))
    }

    @Test fun notesAreCappedSoLongSessionsDoNotFloodThePrompt() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        repeat(12) { dice.roll("c1", "1d6") }
        val notes = plugin.prompt(turn())!!
        assertEquals(6, notes.lines().count { it.startsWith("- ") && !it.contains("另有") })
        assertTrue(notes, notes.contains("另有 6 条"))
    }

    // ---- 面板 ----

    @Test fun panelShowsFormulaInputAndHistory() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        val first = plugin.panel(null, emptyMap(), "c1", turn().ctx)
        assertTrue("要有掷骰的输入框", first.filterIsInstance<PanelNode.Input>().any { it.id == "formula" })
        assertTrue("要有掷骰按钮", "roll" in first.buttons())
        assertTrue("要有检定按钮", "check" in first.buttons())
        assertTrue("空记录要有说明", first.texts().any { it.contains("还没有掷过") })

        val rolled = plugin.panel("roll", values("formula" to "2d6+3"), "c1", turn().ctx)
        assertTrue(rolled.texts().any { it.contains("2d6+3 =") })
        assertTrue(rolled.texts().any { it.contains("最近结果") })
        assertEquals(1, dice.history("c1").size)
    }

    @Test fun panelChecksAgainstTheMvuAttribute() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        val nodes = plugin.panel("check", values("formula" to "1d100", "attribute" to "侦查"), "c1", turn().ctx)
        val check = dice.latestCheck("c1")
        assertNotNull(check)
        assertEquals(70, check!!.target)
        assertEquals("侦查", check.attribute)
        assertTrue(nodes.texts().any { it.contains("侦查") })
    }

    @Test fun panelReportsBadFormulasInsteadOfCrashing() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        val nodes = plugin.panel("roll", values("formula" to "2d"), "c1", turn().ctx)
        assertTrue(nodes.texts().any { it.contains("面数") })
        assertTrue("失败的面板不会有记录", dice.history("c1").isEmpty())
    }

    @Test fun panelWithoutVariablesSaysSo() = runBlocking {
        val plugin = DicePlugin(service())
        val empty = BuiltinPlugin.Turn("c1", "card1", card, CardSetups.Setup(), emptyList(), PluginHost.Ctx(JsonObject(emptyMap()), JsonObject(emptyMap())))
        val nodes = plugin.panel(null, emptyMap(), "c1", empty.ctx)
        assertTrue(nodes.texts().any { it.contains("MVU") })
    }

    @Test fun panelOutsideAChatExplainsItself() = runBlocking {
        val nodes = DicePlugin(service()).panel(null, emptyMap(), null, null)
        assertEquals(1, nodes.size)
        assertTrue((nodes.single() as PanelNode.Text).text.contains("对话"))
    }

    @Test fun panelContestNeedsTwoCharactersWithTheAttribute() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        val nodes = plugin.panel("contest", values("attribute" to "侦查"), "c1", turn().ctx)
        val contest = dice.latestContest("c1")
        assertNotNull(contest)
        // 只有最后的对抗结果进历史，两方各自的掷骰不算两条。
        assertEquals(1, dice.history("c1").size)
        assertEquals("contest", dice.history("c1").single().let { if (it is dev.gorp.app.chat.DiceLog.Contested) "contest" else "other" })
        assertNotNull("对抗的结果里两方都有属性值", contest!!.left.target)
        assertTrue(nodes.texts().any { it.contains("对抗") })
    }

    @Test fun panelClearsTheHistory() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        dice.roll("c1", "1d6")
        plugin.panel("clear", emptyMap(), "c1", turn().ctx)
        assertTrue(dice.history("c1").isEmpty())
    }
}