package dev.gorp.app.chat

import dev.gorp.app.data.memory.Row
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 属性从记录表读：表名 / 列名按关键词包含判断、属性串的容错解析、主角表压过 NPC 表、
 * 基础属性压过特有属性、查不到要明确说在找什么。
 *
 * 全部用**合成**的表，不碰用户的真实模板。
 */
class DiceTablesTest {
    // ---- 合成的表 ----

    /** 主角表：DDL 注释里是中文表名「主角信息」，导入名故意叫 "hero"，验证两个名字都试。 */
    private val hero = Sheet(
        "hero",
        """CREATE TABLE pc ( -- 主角信息
  row_id INTEGER PRIMARY KEY CHECK(row_id = 1), -- 行号
  name TEXT NOT NULL, -- 姓名
  base TEXT, -- 基础属性
  special TEXT, -- 特有属性
  spot TEXT -- 所在地点
);""",
    )

    /** NPC 表：表名含「重要角色表」，名称列叫「名称」而不是「姓名」。 */
    private val npcs = Sheet(
        "重要角色表",
        """CREATE TABLE npc ( -- 重要角色表
  row_id INTEGER PRIMARY KEY, -- 行号
  name TEXT NOT NULL UNIQUE, -- 名称
  base TEXT, -- 基础属性
  extra TEXT -- 特别属性
);""",
    )

    /** 选项表：除 row_id 外每个非空单元格都是候选。 */
    private val choices = Sheet(
        "选项表",
        """CREATE TABLE choice ( -- 选项表
  row_id INTEGER PRIMARY KEY CHECK(row_id = 1), -- 行号
  a TEXT, -- 甲
  b TEXT -- 乙
);""",
    )

    /** 检定建议表：展示文本 + 骰子命令。 */
    private val advice = Sheet(
        "检定建议表",
        """CREATE TABLE advise ( -- 检定建议
  row_id INTEGER PRIMARY KEY, -- 行号
  text TEXT, -- 展示文本
  cmd TEXT -- 骰子命令
);""",
    )

    /** 只有交互列的表（表名不带「选项」，靠列名认）。 */
    private val places = Sheet(
        "地点表",
        """CREATE TABLE place ( -- 地点表
  row_id INTEGER PRIMARY KEY, -- 行号
  name TEXT, -- 名称
  act TEXT -- 交互选项
);""",
    )

    private fun sheet(name: String, label: String, columns: List<Pair<String, String>>): Sheet {
        val body = (listOf("row_id" to "行号") + columns).joinToString(",\n") { (column, comment) ->
            "  " + column + " TEXT -- " + comment
        }
        return Sheet(name, "CREATE TABLE t ( -- " + label + "\n" + body + "\n);")
    }

    private fun row(vararg pairs: Pair<String, String>): Row = mapOf(*pairs)

    private val data: TableData = mapOf(
        "pc" to listOf(row("row_id" to "1", "name" to "艾拉", "base" to "力量:55; 敏捷:40; 侦查:70", "special" to "闪避:30; 侦查:99", "spot" to "长安")),
        "npc" to listOf(
            row("row_id" to "1", "name" to "艾拉", "base" to "力量:10; 敏捷:99", "extra" to "医术:20"),
            row("row_id" to "2", "name" to "守夜人", "base" to "力量：60，侦查:45", "extra" to "恐吓:15"),
            row("row_id" to "3", "name" to "路人", "base" to "", "extra" to ""),
        ),
        "choice" to listOf(row("row_id" to "1", "a" to "推门进去", "b" to "转身离开")),
        "place" to listOf(row("row_id" to "1", "name" to "客栈", "act" to "交谈,观察,离开")),
        "advise" to listOf(row("row_id" to "1", "text" to "查探酒窖", "cmd" to "检定 艾拉 侦查")),
    )

    private val all = listOf(hero, npcs, choices, advice, places)

    // ---- 表名识别 ----

    @Test fun recognisesTablesByNameKeywordsNotEquality() {
        assertEquals(DiceTables.Kind.HERO, DiceTables.kindOf(hero))
        assertEquals(DiceTables.Kind.NPC, DiceTables.kindOf(npcs))
        assertEquals(DiceTables.Kind.OPTION, DiceTables.kindOf(choices))
        assertEquals(DiceTables.Kind.CHECK, DiceTables.kindOf(advice))
        assertEquals(DiceTables.Kind.OTHER, DiceTables.kindOf(places))
    }

    @Test fun triesBothTheFileNameAndTheDdlLabel() {
        // 导入名 "hero" 不含关键词，中文名「主角信息」含，所以靠 label 认出来。
        assertEquals(listOf("hero", "主角信息"), DiceTables.names(hero))
        assertTrue(DiceTables.HERO_WORDS.none { "hero".contains(it, ignoreCase = true) })
    }

    @Test fun checksTheDesignatedKeywordsFromTheDocs() {
        listOf("主角信息", "我的主角", "玩家", "角色信息", "user", "<user>").forEach {
            assertEquals(it, DiceTables.Kind.HERO, DiceTables.kindOf(listOf(it)))
        }
        listOf("重要角色表", "重要人物表", "NPC表", "人物", "角色", "伙伴", "队友").forEach {
            assertEquals(it, DiceTables.Kind.NPC, DiceTables.kindOf(listOf(it)))
        }
        assertEquals("检定建议优先于角色", DiceTables.Kind.CHECK, DiceTables.kindOf(listOf("角色检定建议")))
        assertEquals("选项优先于角色", DiceTables.Kind.OPTION, DiceTables.kindOf(listOf("角色选项")))
    }

    // ---- 属性串解析 ----

    @Test fun parsesAttributesWithMixedSeparators() {
        assertEquals(mapOf("力量" to 55, "敏捷" to 40, "侦查" to 70), DiceTables.parseAttributes("力量:55; 敏捷:40; 侦查:70"))
        assertEquals(mapOf("力量" to 55, "敏捷" to 40), DiceTables.parseAttributes("力量：55，敏捷:40"))
        assertEquals(mapOf("力量" to 55, "敏捷" to 40), DiceTables.parseAttributes("力量:55\n敏捷:40"))
        assertEquals(mapOf("力量" to 55), DiceTables.parseAttributes("  力量 :  55  "))
        assertEquals(mapOf("力量" to 55), DiceTables.parseAttributes("力量:55;"))
    }

    @Test fun skipsBadEntriesWithoutFailingTheWholeCell() {
        val parsed = DiceTables.parseAttributes("力量:55; 敏捷:很高; 没有冒号; :30; 侦查:70; 神秘:; 体质:1d6")
        assertEquals(mapOf("力量" to 55, "侦查" to 70), parsed)
        assertTrue(DiceTables.parseAttributes("").isEmpty())
        assertTrue(DiceTables.parseAttributes("   ").isEmpty())
    }

    @Test fun keepsTheFirstOccurrenceOfADuplicate() {
        assertEquals(mapOf("力量" to 55), DiceTables.parseAttributes("力量:55; 力量:99"))
    }

    // ---- 属性书 ----

    @Test fun readsCharactersFromTheHeroAndNpcTables() {
        val book = DiceTables.book(all, data)
        assertEquals(listOf("艾拉", "守夜人"), book.roster())
        assertEquals(70, book.value("艾拉", "侦查"))
        assertEquals(60, book.value("守夜人", "力量"))
        assertEquals(45, book.value("守夜人", "侦查"))
    }

    @Test fun theHeroTableBeatsTheNpcTable() {
        val book = DiceTables.book(all, data)
        assertEquals("主角表的力量", 55, book.value("艾拉", "力量"))
        assertEquals("主角表的敏捷", 40, book.value("艾拉", "敏捷"))
        assertEquals("主角表没有的才用 NPC 表", 20, book.value("艾拉", "医术"))
    }

    @Test fun basicAttributesBeatSpecialOnes() {
        val book = DiceTables.book(all, data)
        assertEquals("侦查在基础属性里是 70，特有属性里写 99", 70, book.value("艾拉", "侦查"))
        assertEquals("只在特有属性里的照样能查到", 30, book.value("艾拉", "闪避"))
    }

    @Test fun specialAndExtraColumnsAreBothRecognised() {
        val book = DiceTables.book(all, data)
        assertEquals(20, book.value("艾拉", "医术"))
        assertEquals(15, book.value("守夜人", "恐吓"))
    }

    @Test fun rowsWithoutAttributesAreNotCharacters() {
        val book = DiceTables.book(all, data)
        assertEquals("路人一个属性都没填，不进名单", null, book.value("路人", "力量"))
        assertTrue("路人" !in book.roster())
    }

    @Test fun missingTableOrColumnIsReportedNotGuessed() {
        // 有表但没填过：空数据。
        val empty = DiceTables.book(all, emptyMap())
        assertTrue(empty.isEmpty)
        assertNull(empty.value("艾拉", "侦查"))
        assertEquals(all.size, empty.tableNames.size)

        // 没有属性列的表：说清楚缺哪一列。
        val noAttribute = Sheet("主角信息", "CREATE TABLE t ( -- 主角信息\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT -- 姓名\n);")
        val read = DiceTables.book(listOf(noAttribute), mapOf("t" to listOf(row("row_id" to "1", "name" to "艾拉"))))
        assertTrue(read.isEmpty)
        assertTrue(read.describe(), read.describe().contains("属性"))

        // 没有名称列的表：同样说清楚。
        val noName = Sheet("主角信息", "CREATE TABLE t ( -- 主角信息\n  row_id INTEGER PRIMARY KEY, -- 行号\n  base TEXT -- 基础属性\n);")
        val read2 = DiceTables.book(listOf(noName), mapOf("t" to listOf(row("row_id" to "1", "base" to "力量:55"))))
        assertTrue(read2.isEmpty)
        assertTrue(read2.describe(), read2.describe().contains("姓名"))
    }

    @Test fun readsTablesKeyedByTheSheetNameToo() {
        // 表数据按建表名存（pc），不是导入名（hero）。
        assertEquals(70, DiceTables.book(listOf(hero), data).value("艾拉", "侦查"))
        // 万一按导入名存，也认。
        val byName = mapOf("hero" to data["pc"].orEmpty())
        assertEquals(70, DiceTables.book(listOf(hero), byName).value("艾拉", "侦查"))
    }

    @Test fun theNameColumnCanBeCalledNameOrNameInChinese() {
        val english = Sheet("主角", "CREATE TABLE t ( -- 主角\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT, -- 名字\n  attr TEXT -- 属性\n);")
        val book = DiceTables.book(listOf(english), mapOf("t" to listOf(row("row_id" to "1", "name" to "卡尔", "attr" to "力量:44"))))
        assertEquals(44, book.value("卡尔", "力量"))
    }

    // ---- 属性书（记录表 + MVU） ----

    private val mvu = Json.parseToJsonElement("""{"角色":{"莉娜":{"敏捷":80}}}""").jsonObject

    @Test fun theSheetBeatsTheMvuVariable() {
        val book = DiceBook.of(all, data, mvu)
        assertEquals("记录表的 40 压过 MVU 的 99", 40, book.value("艾拉", "敏捷"))
        assertEquals("记录表没有的角色才用 MVU", 80, book.value("莉娜", "敏捷"))
        assertEquals(listOf("艾拉", "守夜人", "莉娜"), book.roster())
        assertEquals("记录表", book.source("艾拉", "敏捷"))
        assertEquals("MVU 变量", book.source("莉娜", "敏捷"))
        assertEquals("无", book.source("莉娜", "力量"))
    }

    @Test fun withoutTablesTheBookFallsBackToMvu() {
        val book = DiceBook.of(emptyList(), emptyMap(), mvu)
        assertTrue(book.hasSheet.not())
        assertEquals(80, book.value("莉娜", "敏捷"))
        assertEquals("MVU 变量", book.source("莉娜", "敏捷"))
    }

    /**
     * MVU 卡（没有记录表）的主角属性多半直接写在 `stat_data` 顶层，不是 `角色.主角` 下面：
     * 写了「主角」或玩家本名，要和完全不写名字走同一条路，否则按钮点了查不到属性。
     */
    @Test fun heroAliasFallsBackToTheMvuView() {
        val flat = Json.parseToJsonElement("""{"力量":55,"角色":{"莉娜":{"敏捷":80}}}""").jsonObject
        val book = DiceBook.of(emptyList(), emptyMap(), flat, "小明")
        assertEquals("不写名字", 55, book.value("", "力量"))
        assertEquals("写「主角」", 55, book.value("主角", "力量"))
        assertEquals("写本名", 55, book.value("小明", "力量"))
        assertEquals("不分角色视图里只有一个角色带敏捷", 80, book.value("主角", "敏捷"))
        assertEquals("MVU 变量", book.source("主角", "力量"))
        // NPC 名字不做这个回退：查不到就是查不到，不拿别人的数据顶上。
        assertNull(book.value("守夜人", "力量"))
    }

    /** 查不到属性时的报错写玩家的名字，不写表里那一行的「主角」。 */
    @Test fun missingUsesTheHeroNameInsteadOfTheRowLabel() {
        val sheet = Sheet(
            "主角信息",
            """CREATE TABLE pc ( -- 主角信息
  row_id INTEGER PRIMARY KEY CHECK(row_id = 1), -- 行号
  name TEXT, -- 姓名
  base TEXT -- 基础属性
);""",
        )
        val rows: TableData = mapOf("pc" to listOf(row("row_id" to "1", "name" to "主角", "base" to "力量:55")))
        val book = DiceBook.of(listOf(sheet), rows, null, "小明")
        assertEquals("属性还是从那一行读", 55, book.value("", "力量"))
        val message = book.missing("", "游泳")
        assertTrue(message, message.contains("小明"))
        assertTrue(message, message.contains("游泳"))
    }

    @Test fun withoutAnythingTheBookIsEmptyButUsable() {
        val book = DiceBook.of(emptyList(), emptyMap(), null)
        assertTrue(book.roster().isEmpty())
        assertNull(book.value("艾拉", "敏捷"))
        assertTrue(DiceBook.EMPTY.roster().isEmpty())
    }

    @Test fun missingSaysWhatItLookedFor() {
        val book = DiceBook.of(listOf(hero, npcs), data, null)
        val message = book.missing("艾拉", "游泳")
        assertTrue(message, message.contains("游泳"))
        assertTrue("要说在找哪些表名", message.contains("主角"))
        assertTrue("要说在找哪些列名", message.contains("姓名"))
        assertTrue("要说在找哪些列名", message.contains("属性"))
        assertTrue("要列出这局导入的表", message.contains("hero"))
        assertTrue("要列出记录表里的角色", message.contains("艾拉"))
    }

    @Test fun missingWithoutTablesSaysThereAreNoTables() {
        val message = DiceBook.of(emptyList(), emptyMap(), null).missing("艾拉", "侦查")
        assertTrue(message, message.contains("没有记录表"))
        assertTrue(message, message.contains("侦查"))
    }

    // ---- D 条：不能被表绑死 ----

    @Test fun explicitTargetWorksWithoutAnyTable() {
        val service = DiceService(DiceLog(), { kotlin.random.Random(11) })
        val check = service.check("c1", DiceBook.EMPTY, Json.parseToJsonElement("""{"attribute":"侦查","targetValue":50}""").jsonObject)
        assertEquals(50, check.target)
        assertEquals("侦查", check.attribute)
        assertNotNull(check.message)
    }

    @Test fun rollWorksWithoutAnyTable() {
        val service = DiceService(DiceLog(), { kotlin.random.Random(12) })
        val roll = service.roll("c1", "2d6+3")
        assertTrue(roll.total in 5..15)
        assertEquals(1, service.history("c1").size)
    }
}
