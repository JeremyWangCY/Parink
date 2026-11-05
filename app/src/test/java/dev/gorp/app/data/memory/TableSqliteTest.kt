package dev.gorp.app.data.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 记录表改走真正的 SQLite 之后的行为（合成数据，仿 TavernDB 模板的写法）。 */
class TableSqliteTest {
    private val places = Sheet(
        "地点",
        """CREATE TABLE places ( -- 地点
  row_id INTEGER PRIMARY KEY, -- 行号
  name TEXT NOT NULL UNIQUE, -- 地点名
  importance TEXT NOT NULL CHECK(importance IN ('核心', '重要', '普通')), -- 重要度
  description TEXT NOT NULL CHECK(LENGTH(description) BETWEEN 1 AND 10), -- 描述
  visits INTEGER NOT NULL DEFAULT 0 CHECK(visits >= 0) -- 到访次数
);""",
    )
    private val hero = Sheet(
        "主角",
        """CREATE TABLE hero ( -- 主角
  row_id INTEGER PRIMARY KEY CHECK(row_id = 1), -- 行号，只能为 1
  name TEXT NOT NULL, -- 姓名
  base_attributes TEXT NOT NULL, -- 基础属性
  special_attributes TEXT, -- 特殊属性
  cur_time TEXT NOT NULL CHECK(cur_time GLOB '????-??-?? ??:??') -- 当前时间
);""",
    )
    private val npcs = Sheet(
        "人物",
        """CREATE TABLE npcs ( -- 人物
  row_id INTEGER PRIMARY KEY, -- 行号
  name TEXT NOT NULL UNIQUE, -- 姓名
  base_attributes TEXT NOT NULL, -- 基础属性
  special_attributes TEXT, -- 特殊属性
  presence TEXT NOT NULL CHECK(presence IN ('在场', '离场')), -- 在场状态
  progress TEXT CHECK(progress IS NULL OR (CAST(REPLACE(progress, '%', '') AS INTEGER) BETWEEN 0 AND 100 AND CAST(CAST(REPLACE(progress, '%', '') AS INTEGER) AS TEXT) || '%' = progress)), -- 好感进度
  tags TEXT CHECK(tags IS NULL OR INSTR(SUBSTR(tags, 2), ',') = 0) -- 标签
);""",
    )
    private val checks = Sheet(
        "检定建议",
        """CREATE TABLE checks ( -- 检定建议
  row_id INTEGER PRIMARY KEY CHECK(row_id BETWEEN 1 AND 5), -- 行号
  display_text TEXT NOT NULL, -- 展示文本
  dice_command TEXT NOT NULL -- 骰子命令
);""",
        note = """每轮给 5 条行动。
【角色属性清单】
{[sql "SELECT 姓名, 基础属性, 特殊属性, 状态 FROM (SELECT 0 AS sort_order, name AS 姓名, base_attributes AS 基础属性, COALESCE(special_attributes, '') AS 特殊属性, '主角' AS 状态 FROM hero UNION ALL SELECT CASE WHEN presence='在场' THEN 1 ELSE 2 END AS sort_order, name AS 姓名, base_attributes AS 基础属性, COALESCE(special_attributes, '') AS 特殊属性, presence AS 状态 FROM npcs) ORDER BY sort_order, 姓名"]}
检定只用上面出现过的属性。""",
    )
    private val all = listOf(places, hero, npcs, checks)

    private fun seeded(): TableData = TableSql.apply(
        all,
        emptyMap(),
        """
        INSERT INTO hero (name, base_attributes, cur_time) VALUES ('林', '力量 12，敏捷 14', '2024-05-01 08:30');
        INSERT INTO npcs (name, base_attributes, special_attributes, presence) VALUES ('甲', '力量 8', '潜行 3', '离场'), ('乙', '智力 15', NULL, '在场');
        INSERT INTO places (name, importance, description) VALUES ('东市', '重要', '热闹'), ('西郊', '普通', '荒凉'), ('皇城', '核心', '戒备森严');
        """,
    ).also { assertEquals(emptyList<String>(), it.failures) }.data

    @Test
    fun enumCheckRejectsOnlyTheBadStatement() {
        val applied = TableSql.apply(
            all,
            seeded(),
            """
            INSERT INTO places (name, importance, description) VALUES ('南门', '非常重要', '城门');
            UPDATE places SET visits = 3 WHERE name = '东市';
            INSERT INTO places (name, importance, description) VALUES ('北山', '普通', '树多');
            """,
        )
        assertEquals(1, applied.failures.size)
        assertTrue(applied.failures.single(), applied.failures.single().contains("CHECK constraint failed"))
        assertEquals(2, applied.changed)
        val names = applied.data["places"]!!.map { it["name"] }
        assertTrue("北山" in names && "南门" !in names)
        assertEquals("3", applied.data["places"]!!.first { it["name"] == "东市" }["visits"])
    }

    @Test
    fun lengthCheckRejected() {
        val applied = TableSql.apply(all, seeded(), "UPDATE places SET description = '一二三四五六七八九十十一' WHERE name = '西郊';")
        assertEquals(1, applied.failures.size)
        assertEquals("荒凉", applied.data["places"]!!.first { it["name"] == "西郊" }["description"])
    }

    @Test
    fun defaultsAndTemplateFunctionsWork() {
        val data = seeded()
        assertEquals("0", data["places"]!!.first()["visits"])
        val applied = TableSql.apply(
            all,
            data,
            """
            UPDATE npcs SET progress = '40%', tags = 'a' WHERE name = '甲';
            UPDATE npcs SET progress = '40' WHERE name = '乙';
            UPDATE hero SET cur_time = '下午三点' WHERE row_id = 1;
            """,
        )
        assertEquals(2, applied.failures.size)
        assertEquals("40%", applied.data["npcs"]!!.first { it["name"] == "甲" }["progress"])
    }

    @Test
    fun whereSupportsOrLikeAndComparison() {
        val data = TableSql.apply(all, seeded(), "UPDATE places SET visits = row_id * 2;").data
        val applied = TableSql.apply(
            all,
            data,
            """
            UPDATE places SET importance = '核心' WHERE name LIKE '东%' OR name = '皇城';
            DELETE FROM places WHERE visits < 6 AND importance <> '普通';
            UPDATE places SET visits = visits + 1 WHERE row_id IN (SELECT row_id FROM places WHERE name LIKE '%城');
            """,
        )
        assertEquals(emptyList<String>(), applied.failures)
        val rows = applied.data["places"]!!
        assertEquals(listOf("西郊", "皇城"), rows.map { it["name"] })
        assertEquals("普通", rows[0]["importance"])
        assertEquals("核心", rows[1]["importance"])
        assertEquals("7", rows[1]["visits"])
    }

    @Test
    fun insertWithoutRowIdNumbersAutomatically() {
        val data = seeded()
        assertEquals(listOf("1", "2", "3"), data["places"]!!.map { it[ROW_ID] })
        val applied = TableSql.apply(all, data, "DELETE FROM places WHERE row_id = 2; INSERT INTO places (name, importance, description) VALUES ('北山', '普通', '树多');")
        assertEquals(emptyList<String>(), applied.failures)
        assertEquals(listOf("1", "3", "4"), applied.data["places"]!!.map { it[ROW_ID] })
    }

    @Test
    fun rowIdFilledEvenWithoutIntegerPrimaryKey() {
        val loose = Sheet("便签", "CREATE TABLE memo ( -- 便签\n  row_id INTEGER, -- 行号\n  text TEXT NOT NULL -- 内容\n);")
        val applied = TableSql.apply(listOf(loose), emptyMap(), "INSERT INTO memo (text) VALUES ('a'); INSERT INTO memo (text) VALUES ('b');")
        assertEquals(emptyList<String>(), applied.failures)
        assertEquals(listOf("1", "2"), applied.data["memo"]!!.map { it[ROW_ID] })
    }

    @Test
    fun singleRowTableRejectsSecondInsert() {
        val applied = TableSql.apply(all, seeded(), "INSERT INTO hero (name, base_attributes, cur_time) VALUES ('二号', '无', '2024-05-01 09:00');")
        assertEquals(1, applied.failures.size)
        assertEquals("林", applied.data["hero"]!!.single()["name"])
    }

    @Test
    fun insertOrReplaceRewritesRows() {
        val sql = "INSERT OR REPLACE INTO checks (row_id, display_text, dice_command) VALUES (1, '甲', '无'), (2, '乙', '检定 力量');"
        val once = TableSql.apply(all, emptyMap(), sql)
        val twice = TableSql.apply(all, once.data, "INSERT OR REPLACE INTO checks (row_id, display_text, dice_command) VALUES (1, '丙', '无');")
        assertEquals(emptyList<String>(), twice.failures)
        assertEquals(listOf("丙", "乙"), twice.data["checks"]!!.map { it["display_text"] })
        val six = TableSql.apply(all, twice.data, "INSERT OR REPLACE INTO checks (row_id, display_text, dice_command) VALUES (6, '戊', '无');")
        assertEquals(1, six.failures.size)
    }

    @Test
    fun legacyRowsBreakingChecksStillLoad() {
        // 旧快照是 CHECK 不生效时写的：载入不丢行，别的语句照常。
        val legacy: TableData = mapOf("places" to listOf(mapOf(ROW_ID to "1", "name" to "旧地", "importance" to "随便", "description" to "旧", "visits" to "0")))
        val applied = TableSql.apply(all, legacy, "INSERT INTO places (name, importance, description) VALUES ('新地', '普通', '新');")
        assertEquals(emptyList<String>(), applied.failures)
        assertEquals(listOf("旧地", "新地"), applied.data["places"]!!.map { it["name"] })
        assertEquals("随便", applied.data["places"]!![0]["importance"])
        assertTrue(TableSql.validate(all, legacy).isNotEmpty())
    }

    @Test
    fun untouchedTablesKeepTheirSnapshot() {
        val data = seeded() + ("other" to listOf(mapOf(ROW_ID to "1", "x" to "y")))
        val applied = TableSql.apply(listOf(places), data, "UPDATE places SET visits = 1 WHERE row_id = 1;")
        assertEquals(data["hero"], applied.data["hero"])
        assertEquals(data["other"], applied.data["other"])
        val nope = TableSql.apply(listOf(places), data, "DROP TABLE places; SELECT 1; INSERT INTO hero (name) VALUES ('x');")
        assertEquals(3, nope.failures.size)
        assertEquals(data, nope.data)
    }

    @Test
    fun unsupportedCheckDegradesWithWarning() {
        val odd = Sheet(
            "怪表",
            """CREATE TABLE odd ( -- 怪表
  row_id INTEGER PRIMARY KEY, -- 行号
  name TEXT NOT NULL CHECK(name IN (SELECT 1)), -- 名字
  level INTEGER CHECK(level BETWEEN 1 AND 3), -- 等级
  CHECK (level IS NULL OR name <> '')
);""",
        )
        val applied = TableSql.apply(listOf(odd), emptyMap(), "INSERT INTO odd (name, level) VALUES ('a', 2); INSERT INTO odd (name, level) VALUES ('b', 9);")
        assertEquals(1, applied.warnings.size)
        assertTrue(applied.warnings.single(), applied.warnings.single().contains("name IN (SELECT 1)"))
        // 不认的那条去掉了，其余 CHECK 照样生效。
        assertEquals(1, applied.failures.size)
        assertEquals(listOf("a"), applied.data["odd"]!!.map { it["name"] })
        assertTrue(TableSql.check(listOf(odd)).isNotEmpty())
        assertEquals(emptyList<String>(), TableSql.check(all))
    }

    @Test
    fun macroExpandsProtagonistAndNpcAttributes() {
        val rules = Sheets.rules(all, seeded())
        assertTrue(rules, rules.contains("姓名 | 基础属性 | 特殊属性 | 状态\n林 | 力量 12，敏捷 14 |  | 主角\n乙 | 智力 15 |  | 在场\n甲 | 力量 8 | 潜行 3 | 离场"))
        assertFalse(rules.contains("{[sql"))
        // 不给数据时原样输出宏（工作台要看到宏本身）。
        assertTrue(Sheets.rules(all).contains("{[sql \"SELECT"))
        // 只给了部分表（如总结阶段只给周期表），其余表也能从数据里查到（按行里出现过的列）。
        val partial = TableSql.expand("""{[sql "SELECT name, special_attributes FROM npcs ORDER BY row_id"]}""", listOf(checks), seeded())
        assertEquals("name | special_attributes\n甲 | 潜行 3\n乙 | ", partial)
        val empty = TableSql.expand(checks.note, all, emptyMap())
        assertTrue(empty, empty.contains("姓名 | 基础属性 | 特殊属性 | 状态\n（无结果）"))
    }

    @Test
    fun macroRejectsWritesAndReportsErrors() {
        val data = seeded()
        val text = """
            a {[sql "DELETE FROM npcs"]}
            b {[sql "WITH x AS (SELECT 1) DELETE FROM npcs"]}
            c {[sql "SELECT nope FROM npcs"]}
            d {[sql "SELECT 1; DELETE FROM npcs"]}
            e {[sql "WITH x AS (SELECT name FROM npcs) SELECT COUNT(*) AS n FROM x"]}
            f {[sql "SELECT \"name\" FROM hero"]}
        """.trimIndent()
        val out = TableSql.expand(text, all, data).lines()
        assertTrue(out[0], out[0].startsWith("a （查询失败：") && out[0].contains("DELETE"))
        assertTrue(out[1], out[1].startsWith("b （查询失败："))
        assertTrue(out[2], out[2].startsWith("c （查询失败：") && out[2].contains("nope"))
        assertTrue(out[3], out[3].startsWith("d （查询失败："))
        assertEquals(listOf("e n", "2"), out.subList(4, 6))
        assertEquals(listOf("f name", "林"), out.subList(6, 8))
    }
}
