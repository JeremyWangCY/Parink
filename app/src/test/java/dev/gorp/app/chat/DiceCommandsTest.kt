package dev.gorp.app.chat

import dev.gorp.app.data.memory.Row
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 检定建议表（表名含「检定建议」）：展示文本 / 骰子命令两列、第 2、3 列兜底，
 * 三种命令（检定 / 对抗 / 无·必成·必败）、非法命令、缺列。
 */
class DiceCommandsTest {
    private fun sheet(label: String, vararg columns: Pair<String, String>) = sheet("t", label, *columns)

    private fun sheet(table: String, label: String, vararg columns: Pair<String, String>) = Sheet(
        label,
        "CREATE TABLE " + table + " ( -- " + label + "\n" +
            (listOf("row_id" to "行号") + columns.toList()).joinToString(",\n") { (name, comment) -> "  " + name + " TEXT -- " + comment } +
            "\n);",
    )

    private fun row(vararg pairs: Pair<String, String>): Row = mapOf(*pairs)

    private val advice = sheet("检定建议表", "text" to "展示文本", "cmd" to "骰子命令")
    private val data: TableData = mapOf(
        "t" to listOf(
            row("row_id" to "1", "text" to "查探酒窖", "cmd" to "检定 艾拉 侦查"),
            row("row_id" to "2", "text" to "和守夜人较量", "cmd" to "对抗 艾拉 力量 vs 守夜人 力量"),
            row("row_id" to "3", "text" to "推门", "cmd" to "必成"),
            row("row_id" to "4", "text" to "已经来不及", "cmd" to "必败"),
            row("row_id" to "5", "text" to "没什么可查", "cmd" to "无"),
        ),
    )

    // ---- 解析 ----

    @Test fun parsesACheckWithCharacterAndAttribute() {
        val command = DiceCommands.parse("检定 艾拉 侦查") as DiceCommand.Check
        assertEquals("艾拉", command.name)
        assertEquals("侦查", command.attribute)
        assertNull(command.difficulty)
    }

    @Test fun parsesACheckWithDifficulty() {
        val command = DiceCommands.parse("检定 艾拉 侦查 难度=困难") as DiceCommand.Check
        assertEquals("艾拉", command.name)
        assertEquals("侦查", command.attribute)
        assertEquals("困难", command.difficulty)
        assertEquals(DiceCommands.Difficulty.HARD, DiceCommands.difficultyOf(command.difficulty))
        assertEquals(37, DiceCommands.difficultyOf(command.difficulty).threshold(75))
    }

    /** RP 里绝大多数只判主角：角色名可省，只给属性名那一格；判文中出现的人时才带姓名。 */
    @Test fun aHeroCheckNeedsNoRoleName() {
        val plain = DiceCommands.parse("检定 力量 难度=困难") as DiceCommand.Check
        assertEquals("", plain.name)
        assertEquals("力量", plain.attribute)
        assertEquals("困难", plain.difficulty)
        // 「检定 力量 困难」这种不带「难度=」的写法也认。
        val bare = DiceCommands.parse("检定 力量 困难") as DiceCommand.Check
        assertEquals("", bare.name)
        assertEquals("力量", bare.attribute)
        assertEquals("困难", bare.difficulty)
        // 只给一段时那一段就是属性名；写错的会在取值时报「属性表里没有这项」，不再当成语法错误。
        val one = DiceCommands.parse("检定 艾拉") as DiceCommand.Check
        assertEquals("", one.name)
        assertEquals("艾拉", one.attribute)
        // 判别人时照旧带姓名，角色名里还能有空格。
        val npc = DiceCommands.parse("检定 白发 的 守夜人 力量 极难") as DiceCommand.Check
        assertEquals("白发 的 守夜人", npc.name)
        assertEquals("力量", npc.attribute)
        assertEquals("极难", npc.difficulty)
    }

    /** 难度重复写了两遍时全部剥掉、第一个算数，剩下那截不能被当成属性名。 */
    @Test fun repeatedDifficultyDoesNotBecomeTheAttribute() {
        val twice = DiceCommands.parse("检定 力量 难度=困难 难度=极难") as DiceCommand.Check
        assertEquals("力量", twice.attribute)
        assertEquals("困难", twice.difficulty)
        assertEquals("", twice.name)
        // 带角色名的写法同样只留属性。
        val npc = DiceCommands.parse("检定 艾拉 侦查 难度=困难 难度=困难") as DiceCommand.Check
        assertEquals("艾拉", npc.name)
        assertEquals("侦查", npc.attribute)
        assertEquals("困难", npc.difficulty)
    }

    /** 老卡表里写过的「奖惩=奖励1」不能把属性名吃掉；剥掉后仍按三档门槛判定。 */
    @Test fun legacyBonusTailDoesNotEatTheAttribute() {
        listOf(
            "检定 主角 侦查 难度=困难 奖惩=奖励1",
            "检定 主角 侦查 奖惩=奖励1 难度=困难",
        ).forEach { raw ->
            val command = DiceCommands.parse(raw) as DiceCommand.Check
            assertEquals("主角", command.name)
            assertEquals("侦查", command.attribute)
            assertEquals("困难", command.difficulty)
        }
        // 难度词后面的标点不算进难度名，否则会悄悄退回普通。
        assertEquals("困难", (DiceCommands.parse("检定 主角 侦查 难度=困难，") as DiceCommand.Check).difficulty)
        val result = DiceService(DiceLog(), { Random(21) })
            .command("c1", DiceBook.of(listOf(hero, npc), tables, null), "检定 艾拉 侦查 奖惩=奖励1")
        assertEquals(70, result.check!!.target)
        assertEquals(70, result.check!!.required)
    }

    @Test fun characterNamesMayContainSpaces() {
        val command = DiceCommands.parse("检定 白发 的 艾拉 侦查") as DiceCommand.Check
        assertEquals("白发 的 艾拉", command.name)
        assertEquals("侦查", command.attribute)
    }

    @Test fun parsesAContest() {
        val command = DiceCommands.parse("对抗 艾拉 力量 vs 守夜人 力量") as DiceCommand.Contest
        assertEquals("艾拉", command.leftName)
        assertEquals("力量", command.leftAttribute)
        assertEquals("守夜人", command.rightName)
        assertEquals("力量", command.rightAttribute)
        assertEquals("守夜人", (DiceCommands.parse("对抗 艾拉 力量 VS 守夜人 力量") as DiceCommand.Contest).rightName)
    }

    @Test fun parsesTheFixedCommands() {
        assertEquals(DiceCommand.SUCCESS, (DiceCommands.parse("必成") as DiceCommand.Fixed).outcome)
        assertEquals(DiceCommand.FAILURE, (DiceCommands.parse("必败") as DiceCommand.Fixed).outcome)
        assertEquals(DiceCommand.NONE, (DiceCommands.parse("无") as DiceCommand.Fixed).outcome)
        assertEquals(DiceCommand.SUCCESS, DiceCommand.fixed(" 必成 "))
        assertNull(DiceCommand.fixed("检定 艾拉 侦查"))
    }

    @Test fun rejectsCommandsItCannotUnderstand() {
        listOf("", "   ", "掷骰 3d6", "检定", "检定 难度=困难", "对抗 艾拉 力量", "对抗 艾拉 力量 vs 守夜人").forEach { raw ->
            val error = runCatching { DiceCommands.parse(raw) }.exceptionOrNull()
            assertNotNull("「" + raw + "」应该报错", error)
            assertTrue("「" + raw + "」要说明原因", error is DiceException && !error.message.isNullOrBlank())
        }
    }

    @Test fun unknownDifficultyFallsBackToRegularAndIsFlagged() {
        assertEquals(DiceCommands.Difficulty.REGULAR, DiceCommands.difficultyOf("玄学"))
        assertTrue(DiceCommands.knows("困难"))
        assertTrue(DiceCommands.knows(null))
        assertTrue(DiceCommands.knows("玄学").not())
    }

    // ---- 从表里取 ----

    @Test fun readsTheDisplayAndCommandColumns() {
        val list = DiceTables.suggestions(listOf(advice), data)
        assertEquals(5, list.size)
        assertEquals("查探酒窖", list.first().display)
        assertEquals("检定 艾拉 侦查", list.first().command)
        assertEquals("查探酒窖", list.first().label)
    }

    @Test fun fallsBackToTheSecondAndThirdColumns() {
        // 建表语句的列：row_id（第 1 列）、a（第 2 列）、b（第 3 列）、c（第 4 列）。
        // 没有「展示文本」「骰子命令」时按文档用第 2、3 列。
        val unnamed = sheet("检定建议", "a" to "随便", "b" to "也说不好", "c" to "多余")
        val rows = mapOf("t" to listOf(row("row_id" to "1", "a" to "甲", "b" to "检定 艾拉 侦查", "c" to "第 4 列不该被用")))
        val list = DiceTables.suggestions(listOf(unnamed), rows)
        assertEquals(1, list.size)
        assertEquals("第 2 列当展示文本", "甲", list.single().display)
        assertEquals("第 3 列当命令", "检定 艾拉 侦查", list.single().command)
    }

    @Test fun aTableWithoutTheColumnsStillWorksOrIsSkipped() {
        // 只有第 1 列（name 以外的只有一列）：没有第 2、3 列，读出来是空的，不炸。
        val one = Sheet("检定建议", "CREATE TABLE t ( -- 检定建议\n  row_id INTEGER PRIMARY KEY, -- 行号\n  only TEXT -- 只有一列\n);")
        val list = DiceTables.suggestions(listOf(one), mapOf("t" to listOf(row("row_id" to "1", "only" to "检定 艾拉 侦查"))))
        assertEquals(1, list.size)
        assertEquals("检定 艾拉 侦查", list.single().display)
        assertEquals("", list.single().command)
    }

    @Test fun ignoresTablesThatAreNotCheckSuggestions() {
        val other = sheet("物品表", "text" to "展示文本", "cmd" to "骰子命令")
        assertTrue(DiceTables.suggestions(listOf(other), mapOf("t" to listOf(row("row_id" to "1", "text" to "甲", "cmd" to "无")))).isEmpty())
        assertTrue(DiceTables.suggestions(emptyList(), emptyMap()).isEmpty())
    }

    // ---- 执行 ----

    private val hero = sheet("pc", "主角信息", "name" to "姓名", "base" to "基础属性")
    private val npc = sheet("npc", "重要角色表", "name" to "名称", "base" to "基础属性")
    private val tables: TableData = mapOf(
        "pc" to listOf(row("row_id" to "1", "name" to "艾拉", "base" to "力量:55; 侦查:70")),
        "npc" to listOf(
            row("row_id" to "1", "name" to "守夜人", "base" to "力量:60; 侦查:45"),
            row("row_id" to "2", "name" to "艾拉", "base" to "力量:10; 侦查:99"),
        ),
    )

    private fun service(seed: Int = 21) = DiceService(DiceLog(), { Random(seed) })

    @Test fun runsACheckCommandAgainstTheTable() {
        val dice = service()
        val book = DiceBook.of(listOf(hero, npc), tables, null)
        val result = dice.command("c1", book, "检定 艾拉 侦查")
        assertEquals(70, result.check!!.target)
        assertEquals("侦查", result.check!!.attribute)
        assertTrue(result.text, result.text.contains("侦查"))
        assertEquals("只有一条流水", 1, dice.history("c1").size)
    }

    /** 不写角色名时落到常驻主角表那一行：脚本层和本地掷骰取的是同一个数值。 */
    @Test fun aCommandWithoutRoleUsesTheAlwaysOnHeroRow() {
        val dice = service()
        val result = dice.command("c1", DiceBook.of(listOf(hero, npc), tables, null), "检定 侦查 难度=困难")
        assertEquals(70, result.check!!.target)
        assertEquals(35, result.check!!.required)
        assertTrue(result.text, "记录表" in result.text)
        assertEquals(1, dice.history("c1").size)
    }

    /** 难度是门槛不是修正：侦查 70 的困难动作要掷 ≤35，成功等级仍按原始 70 算。 */
    @Test fun aHardCommandUsesHalfTheTargetAsTheRequiredThreshold() {
        val dice = service()
        val result = dice.command("c1", DiceBook.of(listOf(hero, npc), tables, null), "检定 艾拉 侦查 难度=困难")
        assertEquals(70, result.check!!.target)
        assertEquals(35, result.check!!.required)
        assertTrue(result.text, result.text.contains("困难"))
        assertTrue(result.text, result.text.contains("门槛 35"))
        val normal = dice.command("c1", DiceBook.of(listOf(hero, npc), tables, null), "检定 艾拉 侦查")
        assertEquals(70, normal.check!!.required)
    }

    @Test fun runsAContestCommandBetweenTwoRowsOfTheTable() {
        val dice = service()
        val book = DiceBook.of(listOf(hero, npc), tables, null)
        val result = dice.command("c1", book, "对抗 艾拉 力量 vs 守夜人 力量")
        assertNotNull(result.contest)
        assertEquals("主角表的 55 压过 NPC 表的 10", 55, result.contest!!.left.target)
        assertEquals(60, result.contest!!.right.target)
        assertEquals(1, dice.history("c1").size)
    }

    @Test fun fixedCommandsDoNotRollAnything() {
        val dice = service()
        val book = DiceBook.of(emptyList(), emptyMap(), null)
        assertTrue(dice.command("c1", book, "必成").text.contains("必定成功"))
        assertTrue(dice.command("c1", book, "必败").text.contains("必定失败"))
        assertTrue(dice.command("c1", book, "无").text.contains("不掷骰"))
        // 不掷骰，但每条都写进流水：验收 B 要求结果进流水，prompt 注记和面板「最近结果」才看得到。
        val history = dice.history("c1")
        assertEquals(3, history.size)
        assertTrue(history.all { it is DiceLog.Fixed })
        assertEquals(
            listOf(DiceCommand.SUCCESS, DiceCommand.FAILURE, DiceCommand.NONE),
            history.reversed().map { (it as DiceLog.Fixed).outcome },
        )
        assertTrue(history.all { it.line.contains("不掷骰") || it.line.contains("不用掷骰") })
        assertEquals(0, history.count { it is DiceLog.Rolled || it is DiceLog.Checked || it is DiceLog.Contested })
    }

    @Test fun anUnparsableCommandFailsWithoutTouchingTheLog() {
        val dice = service()
        val book = DiceBook.of(listOf(hero, npc), tables, null)
        val error = runCatching { dice.command("c1", book, "掷骰 3d6") }.exceptionOrNull()
        assertTrue(error is DiceException)
        assertTrue(dice.history("c1").isEmpty())
    }

    @Test fun aCommandForAnUnknownAttributeSaysWhatIsMissing() {
        val dice = service()
        val book = DiceBook.of(listOf(hero, npc), tables, null)
        val error = runCatching { dice.command("c1", book, "检定 艾拉 游泳") }.exceptionOrNull()
        assertTrue(error is DiceException)
        assertTrue(error!!.message!!.contains("游泳"))
        assertTrue(dice.history("c1").isEmpty())
    }

    /** 一行命令坏了不能让整张面板打不开：别的行照样读得出来。 */
    @Test fun oneBadRowDoesNotBreakTheOthers() {
        val rows = mapOf(
            "t" to listOf(
                row("row_id" to "1", "text" to "好的", "cmd" to "检定 艾拉 侦查"),
                row("row_id" to "2", "text" to "坏的", "cmd" to "???"),
                row("row_id" to "3", "text" to "也是好的", "cmd" to "必成"),
            ),
        )
        val list = DiceTables.suggestions(listOf(advice), rows)
        assertEquals(3, list.size)
        assertNotNull(DiceCommands.parse(list[0].command))
        assertTrue(runCatching { DiceCommands.parse(list[1].command) }.isFailure)
        assertNotNull(DiceCommands.parse(list[2].command))
    }
}
