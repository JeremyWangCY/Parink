package dev.gorp.app.plugin

import dev.gorp.app.chat.DiceBook
import dev.gorp.app.chat.DiceLog
import dev.gorp.app.chat.DiceService
import dev.gorp.app.data.card.CardSetups
import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Row
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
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
 * 骰子作为内置插件：默认关、面板、提示词注记、掷完之后只注入一次，
 * 以及这一轮新加的：属性从记录表读、检定建议表的按钮、表驱动的行动选项。
 * 表和变量都是合成的，不碰任何真实卡片或模板。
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

    private fun List<PanelNode>.labels(): List<String> = flat().filterIsInstance<PanelNode.Button>().map { it.label }

    // ---- 合成的记录表 ----

    private fun sheet(table: String, label: String, vararg columns: Pair<String, String>) = Sheet(
        label,
        "CREATE TABLE " + table + " ( -- " + label + "\n" +
            (listOf("row_id" to "行号") + columns.toList()).joinToString(",\n") { (name, comment) -> "  " + name + " TEXT -- " + comment } +
            "\n);",
    )

    private fun row(vararg pairs: Pair<String, String>): Row = mapOf(*pairs)

    private val hero = sheet("pc", "主角信息", "name" to "姓名", "base" to "基础属性")
    private val npcs = sheet("npc", "重要角色表", "name" to "名称", "base" to "基础属性", "inter" to "交互选项")
    private val advice = sheet("adv", "检定建议表", "text" to "展示文本", "cmd" to "骰子命令")
    private val choice = sheet("choice", "选项表", "a" to "甲", "b" to "乙")
    private val tables: TableData = mapOf(
        "pc" to listOf(row("row_id" to "1", "name" to "艾拉", "base" to "力量:55; 侦查:80")),
        "npc" to listOf(
            row("row_id" to "1", "name" to "守夜人", "base" to "力量:60; 侦查:45", "inter" to "交谈,施压"),
            row("row_id" to "2", "name" to "艾拉", "base" to "力量:10; 侦查:99", "inter" to ""),
        ),
        "adv" to listOf(
            row("row_id" to "1", "text" to "查探酒窖", "cmd" to "检定 艾拉 侦查"),
            row("row_id" to "2", "text" to "和守夜人掰手腕", "cmd" to "对抗 艾拉 力量 vs 守夜人 力量"),
            row("row_id" to "3", "text" to "推门", "cmd" to "必成"),
            row("row_id" to "4", "text" to "坏掉的一行", "cmd" to "???"),
        ),
        "choice" to listOf(row("row_id" to "1", "a" to "推门进去", "b" to "转身离开")),
    )
    private val sheets = listOf(hero, npcs, advice, choice)

    /** 有记录表、也有 MVU 变量的插件。 */
    private fun withTables(
        dice: DiceService = service(),
        data: TableData = tables,
        body: List<String> = emptyList(),
        filled: MutableList<String> = mutableListOf(),
    ) = DicePlugin(
        dice,
        sheets = { sheets },
        tables = { data },
        bodyOptions = { body },
        input = { _, text -> filled += text },
    )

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
        assertTrue("行动选项要往输入框送字", plugin.manifest.allows(Permission.SEND))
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
        assertTrue(notes, notes.contains("1d100=" + check.die))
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

    // ---- 面板：掷骰 ----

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

    @Test fun panelReportsBadFormulasInsteadOfCrashing() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        val nodes = plugin.panel("roll", values("formula" to "2d"), "c1", turn().ctx)
        assertTrue(nodes.texts().any { it.contains("面数") })
        assertTrue("失败的面板不会有记录", dice.history("c1").isEmpty())
    }

    @Test fun panelOutsideAChatExplainsItself() = runBlocking {
        val nodes = DicePlugin(service()).panel(null, emptyMap(), null, null)
        assertEquals(1, nodes.size)
        assertTrue((nodes.single() as PanelNode.Text).text.contains("对话"))
    }

    @Test fun panelClearsTheHistory() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        dice.roll("c1", "1d6")
        plugin.panel("clear", emptyMap(), "c1", turn().ctx)
        assertTrue(dice.history("c1").isEmpty())
    }

    // ---- A：属性从记录表读 ----

    @Test fun thePanelReadsAttributesFromTheRecordTable() = runBlocking {
        val dice = service()
        val plugin = withTables(dice)
        val nodes = plugin.panel(null, emptyMap(), "c1", turn().ctx)
        val character = nodes.flat().filterIsInstance<PanelNode.Select>().first { it.id == "character" }
        assertEquals(listOf("艾拉", "守夜人", "警卫"), character.options)
        assertTrue("面板要说属性来自哪张表", nodes.texts().any { it.contains("记录表") })

        val checked = plugin.panel("check", values("attribute" to "侦查", "character" to "艾拉"), "c1", turn().ctx)
        val check = dice.latestCheck("c1")
        assertEquals("主角表的 80 压过 MVU 的 70 和 NPC 表的 99", 80, check!!.target)
        assertTrue(checked.texts().any { it.contains("记录表") })
    }

    @Test fun theRecordTableBeatsTheMvuVariable() = runBlocking {
        val dice = service()
        val plugin = withTables(dice)
        plugin.panel("check", values("attribute" to "敏捷", "character" to "艾拉"), "c1", turn().ctx)
        // 记录表里没有「敏捷」，MVU 里有 65：用 MVU 的。
        assertEquals(65, dice.latestCheck("c1")!!.target)
    }

    @Test fun aMissingAttributeSaysWhichTablesAndColumnsItLookedFor() = runBlocking {
        val plugin = withTables()
        val nodes = plugin.panel("check", values("attribute" to "游泳", "character" to "艾拉"), "c1", turn().ctx)
        val texts = nodes.texts().joinToString("\n")
        assertTrue(texts, texts.contains("游泳"))
        assertTrue("要说在找什么表", texts.contains("主角"))
        assertTrue("要说在找什么列", texts.contains("属性"))
    }

    // ---- B：检定建议表 ----

    @Test fun thePanelTurnsEveryAdviceRowIntoAButton() = runBlocking {
        val plugin = withTables()
        val nodes = plugin.panel(null, emptyMap(), "c1", turn().ctx)
        val labels = nodes.labels()
        assertTrue(labels.toString(), labels.contains("查探酒窖"))
        assertTrue(labels.toString(), labels.contains("和守夜人掰手腕"))
        assertTrue(labels.toString(), labels.contains("推门"))
        assertTrue("建议来自记录表的标题", nodes.texts().any { it.contains("检定建议") })
    }

    @Test fun clickingAnAdviceButtonRunsTheCommandAndLogsIt() = runBlocking {
        val dice = service()
        val plugin = withTables(dice)
        val nodes = plugin.panel("suggestion:0", emptyMap(), "c1", turn().ctx)
        val check = dice.latestCheck("c1")
        assertEquals(80, check!!.target)
        assertTrue(nodes.texts().any { it.contains("侦查") })
        assertEquals(1, dice.history("c1").size)
    }

    @Test fun clickingAContestAdviceButtonRunsBothSides() = runBlocking {
        val dice = service()
        val plugin = withTables(dice)
        val nodes = plugin.panel("suggestion:1", emptyMap(), "c1", turn().ctx)
        val contest = dice.latestContest("c1")
        assertEquals(55, contest!!.left.target)
        assertEquals(60, contest.right.target)
        assertTrue(nodes.texts().any { it.contains("对抗") })
    }

    @Test fun aFixedAdviceRowDoesNotRoll() = runBlocking {
        val dice = service()
        val plugin = withTables(dice)
        val nodes = plugin.panel("suggestion:2", emptyMap(), "c1", turn().ctx)
        assertTrue(nodes.texts().any { it.contains("必定成功") })
        // 不掷骰，但结果要进流水（验收 B）：恰好一条 Fixed，没有检定 / 对抗结果。
        val history = dice.history("c1")
        assertEquals(1, history.size)
        assertTrue(history.single() is DiceLog.Fixed)
        assertNull(dice.latestCheck("c1"))
        assertNull(dice.latestContest("c1"))
    }

    @Test fun aBadAdviceRowShowsAnErrorButKeepsThePanelAlive() = runBlocking {
        val plugin = withTables()
        val nodes = plugin.panel(null, emptyMap(), "c1", turn().ctx)
        // 坏的那行没有按钮，只有一行错误；其余三行照样是按钮。
        assertTrue(nodes.texts().any { it.contains("用不了") })
        assertEquals(3, nodes.buttons().count { it.startsWith("suggestion:") })
        assertTrue("面板其余部分都在", nodes.texts().any { it.contains("掷骰") })
    }

    @Test fun clickingAStaleAdviceButtonSaysSoInsteadOfCrashing() = runBlocking {
        val plugin = withTables()
        val nodes = plugin.panel("suggestion:99", emptyMap(), "c1", turn().ctx)
        assertTrue(nodes.texts().any { it.contains("不在表里") })
    }

    // ---- C：选项 → 行动选项 ----

    @Test fun tableOptionsAreSentToTheInput() = runBlocking {
        val filled = mutableListOf<String>()
        val plugin = withTables(filled = filled)
        val nodes = plugin.panel(null, emptyMap(), "c1", turn().ctx)
        val index = nodes.buttons().indexOfFirst { it.startsWith("option:") }
        assertTrue("要有表驱动的选项按钮", index >= 0)
        val id = nodes.buttons()[index]
        val label = nodes.flat().filterIsInstance<PanelNode.Button>().first { it.id == id }.label

        val clicked = plugin.panel(id, emptyMap(), "c1", turn().ctx)
        assertEquals(listOf(label), filled)
        assertTrue(clicked.texts().any { it.contains("填进输入框") })
    }

    @Test fun bodyOptionsComeFirstAndAreKeptApart() = runBlocking {
        val filled = mutableListOf<String>()
        val plugin = withTables(body = listOf("正文给的路"), filled = filled)
        val nodes = plugin.panel(null, emptyMap(), "c1", turn().ctx)
        val bodyId = nodes.buttons().first { it.startsWith("body:") }
        assertEquals("正文的排第一", 0, bodyId.removePrefix("body:").toInt())
        plugin.panel(bodyId, emptyMap(), "c1", turn().ctx)
        assertEquals(listOf("正文给的路"), filled)
        assertTrue("表驱动的还在", nodes.buttons().any { it.startsWith("option:") })
    }

    // ---- D：表没导入也要能用 ----

    @Test fun aPluginWithoutAnyTableStillWorks() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        val nodes = plugin.panel(null, emptyMap(), "c1", turn().ctx)
        assertTrue("面板不能空", nodes.size > 3)
        assertTrue("要有掷骰按钮", "roll" in nodes.buttons())
        assertTrue("没有表时什么建议/选项都不出", nodes.buttons().none { it.startsWith("suggestion:") || it.startsWith("option:") })
        // 属性退回 MVU。
        plugin.panel("check", values("attribute" to "侦查", "character" to "艾拉"), "c1", turn().ctx)
        assertEquals(70, dice.latestCheck("c1")!!.target)
    }

    @Test fun aPluginWithoutTablesOrVariablesStillRolls() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        val empty = BuiltinPlugin.Turn("c1", "card1", card, CardSetups.Setup(), emptyList(), PluginHost.Ctx(JsonObject(emptyMap()), JsonObject(emptyMap())))
        val nodes = plugin.panel("roll", values("formula" to "1d20"), "c1", empty.ctx)
        assertTrue(nodes.texts().any { it.contains("1d20 =") })
        assertEquals(1, dice.history("c1").size)
        assertTrue("没有表要说清楚", nodes.texts().any { it.contains("记录表") })
    }

    @Test fun aSheetSourceThatThrowsDoesNotBreakThePanel() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice, sheets = { error("表存储坏了") }, tables = { error("记忆读不出来") })
        val nodes = plugin.panel(null, emptyMap(), "c1", turn().ctx)
        assertTrue("面板照样画出来", nodes.texts().any { it.contains("掷骰") })
        assertTrue("掷骰照样能用", nodes.buttons().contains("roll"))
    }

    // ---- 面板平局规则（tieRule 下拉 → 引擎的三种映射） ----

    /** 两个角色对同一属性同值、又是同一个种子，两边掷出同样点数 → 真平局，平局规则才生效。 */
    private fun tieTurn(): BuiltinPlugin.Turn {
        val tieStat = Json.parseToJsonElement("""{"角色":{"甲":{"力量":50},"乙":{"力量":50}}}""").jsonObject
        return BuiltinPlugin.Turn(
            "c1", "card1", card, CardSetups.Setup(), emptyList(),
            PluginHost.Ctx(JsonObject(emptyMap()), JsonObject(mapOf("variables" to tieStat))),
        )
    }

    @Test fun tieRuleTieMakesTheContestADraw() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        plugin.panel("contest", values("tieRule" to "平局", "attribute" to "力量"), "c1", tieTurn().ctx)
        val contest = dice.latestContest("c1")!!
        assertEquals("tie", contest.winnerSide)
        assertEquals("tie", contest.tieRule)
        assertNull(contest.winner)
    }

    @Test fun tieRuleInitiatorLoseGoesToTheRightSide() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        plugin.panel("contest", values("tieRule" to "发起方负", "attribute" to "力量"), "c1", tieTurn().ctx)
        val contest = dice.latestContest("c1")!!
        // winnerSide 在平局时是 left / right / tie，规则名记在 tieRule 字段上（引擎口径，不改）。
        assertEquals("initiator_lose", contest.tieRule)
        assertEquals("right", contest.winnerSide)
    }

    // ---- 面板对抗里没第二个角色 ----

    @Test fun contestNeedsTwoCharactersWithTheAttribute() = runBlocking {
        val dice = service()
        val plugin = DicePlugin(dice)
        val nodes = plugin.panel("contest", values("attribute" to "侦查"), "c1", turn().ctx)
        assertNotNull(dice.latestContest("c1"))
        assertTrue(nodes.texts().any { it.contains("对抗") })
    }

    @Test fun contestWithOnlyOneCharacterExplainsWhatIsMissing() = runBlocking {
        val dice = service()
        val solo = Json.parseToJsonElement("""{"角色":{"艾拉":{"侦查":70}}}""").jsonObject
        val plugin = DicePlugin(dice)
        val only = BuiltinPlugin.Turn("c1", "card1", card, CardSetups.Setup(), emptyList(), PluginHost.Ctx(JsonObject(emptyMap()), JsonObject(mapOf("variables" to solo))))
        val nodes = plugin.panel("contest", values("attribute" to "侦查"), "c1", only.ctx)
        assertTrue(nodes.texts().any { it.contains("两个") })
        assertNull(dice.latestContest("c1"))
    }
}
