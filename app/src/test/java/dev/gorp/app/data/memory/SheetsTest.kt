package dev.gorp.app.data.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class SheetsTest {
    private val state = Sheet(
        "状态",
        """CREATE TABLE state ( -- 状态
  row_id INTEGER PRIMARY KEY CHECK(row_id = 1), -- 行号
  place TEXT NOT NULL, -- 地点
  time TEXT -- 时间
);""",
    )
    private val people = Sheet(
        "人物",
        """CREATE TABLE people ( -- 人物
  row_id INTEGER PRIMARY KEY, -- 行号
  name TEXT NOT NULL UNIQUE, -- 姓名
  intro TEXT NOT NULL, -- 简介
  age INTEGER -- 年龄
);""",
        keyed = true,
        index = listOf("姓名", "简介"),
    )
    private val picks = Sheet(
        "建议",
        """CREATE TABLE picks (
  row_id INTEGER PRIMARY KEY CHECK(row_id BETWEEN 1 AND 2), -- 行号
  text TEXT NOT NULL -- 文本
);""",
    )
    private val all = listOf(state, people, picks)

    @Test
    fun parsesSchema() {
        assertEquals("people", people.schema.table)
        assertEquals(listOf("行号", "姓名", "简介", "年龄"), people.schema.columns.map { it.label })
        assertTrue(people.schema.columns[1].unique && people.schema.columns[1].notNull)
        assertEquals(1, state.schema.maxRows)
        assertEquals(2, picks.schema.maxRows)
        assertEquals("name", people.schema.key?.name)
    }

    @Test
    fun insertsUpdatesDeletes() {
        val sql = """
            INSERT INTO state (place, time) VALUES ('长安; 东市', '辰时');
            INSERT INTO people (name, intro, age) VALUES ('曹操', '魏王''s 相', 40), ('刘备', '皇叔', NULL);
            UPDATE people SET age = 41 WHERE name = '曹操';
            DELETE FROM people WHERE name IN ('刘备');
        """
        val applied = TableSql.apply(all, emptyMap(), sql)
        assertEquals(emptyList<String>(), applied.failures)
        assertEquals(mapOf("row_id" to "1", "place" to "长安; 东市", "time" to "辰时"), applied.data["state"]!!.single())
        val cao = applied.data["people"]!!.single()
        assertEquals("魏王's 相", cao["intro"])
        assertEquals("41", cao["age"])
    }

    @Test
    fun enforcesConstraintsPerStatement() {
        val first = TableSql.apply(all, emptyMap(), "INSERT INTO people (name, intro) VALUES ('曹操', '相');")
        val applied = TableSql.apply(
            all,
            first.data,
            """
            INSERT INTO people (name, intro) VALUES ('曹操', '重复');
            INSERT INTO people (name) VALUES ('孙权');
            UPDATE people SET intro = '丞相' WHERE name = '袁绍';
            INSERT INTO state (row_id, place) VALUES (2, '洛阳');
            UPDATE people SET nickname = '孟德' WHERE row_id = 1;
            UPDATE people SET intro = '丞相' WHERE row_id = 1;
            """,
        )
        assertEquals(5, applied.failures.size)
        assertEquals(1, applied.changed)
        assertEquals("丞相", applied.data["people"]!!.single()["intro"])
    }

    @Test
    fun replaceRewritesFixedRows() {
        val sql = "INSERT OR REPLACE INTO picks (row_id, text) VALUES (1, '甲'), (2, '乙');"
        val once = TableSql.apply(all, emptyMap(), sql)
        val twice = TableSql.apply(all, once.data, "INSERT OR REPLACE INTO picks (row_id, text) VALUES (1, '丙'), (2, '丁');")
        assertEquals(emptyList<String>(), twice.failures)
        assertEquals(listOf("丙", "丁"), twice.data["picks"]!!.map { it["text"] })
        val over = TableSql.apply(all, twice.data, "INSERT INTO picks (text) VALUES ('戊');")
        assertEquals(1, over.failures.size)
    }

    @Test
    fun keyedSheetShowsIndexUntilMentioned() {
        val data = TableSql.apply(all, emptyMap(), "INSERT INTO people (name, intro, age) VALUES ('曹操', '相', 40), ('刘备', '皇叔', 30);").data
        val quiet = Sheets.forStory(all, data, "天色渐晚。")!!
        assertTrue(quiet.contains("曹操 | 相"))
        assertTrue(!quiet.contains("本轮相关"))
        val hit = Sheets.forStory(all, data, "刘备拱手道")!!
        assertTrue(hit.contains("本轮相关") && hit.contains("刘备 | 皇叔 | 30"))
        assertNull(Sheets.forStory(all, emptyMap(), ""))
    }

    @Test
    fun extractsEditBlocks() {
        assertEquals("\nUPDATE a SET b=1;\n", Sheets.extract("想法……<tableEdit>\nUPDATE a SET b=1;\n</tableEdit>"))
        assertEquals("DELETE FROM a WHERE b=1;\n", Sheets.extract("```sql\nDELETE FROM a WHERE b=1;\n```"))
        assertNull(Sheets.extract("没有改动"))
    }

    // —— 中文表头 ↔ ddl 列名 ——

    @Test
    fun parsesChineseNamesUntypedColumnsAndMultilineChecks() {
        val sheet = Sheet(
            "物品",
            """CREATE TABLE IF NOT EXISTS "物品" ( -- 物品表
  row_id INTEGER PRIMARY KEY, -- 行号
  名称 TEXT NOT NULL UNIQUE, -- 物品名称，最多 12 字
  "品 质" VARCHAR(8) DEFAULT '普通', -- 品质
  备注, -- 备注
  数量 BIGINT CHECK(
    数量 IS NOT NULL OR
    数量 >= 0
  ), -- 数量
  flag BOOLEAN, -- 标记, 可空
  CHECK (row_id BETWEEN 1 AND 3),
  UNIQUE (flag)
);""",
        )
        val schema = sheet.schema
        assertEquals("物品", schema.table)
        assertEquals("物品表", schema.label)
        assertEquals(listOf("row_id", "名称", "品 质", "备注", "数量", "flag"), schema.columns.map { it.name })
        assertEquals(listOf("行号", "物品名称", "品质", "备注", "数量", "标记"), schema.columns.map { it.label })
        assertEquals(3, schema.maxRows)
        val byName = schema.columns.associateBy { it.name }
        assertTrue(byName.getValue("名称").notNull && byName.getValue("名称").unique)
        // CHECK 里的 IS NOT NULL 不算列约束；表级 UNIQUE(flag) 算。
        assertFalse(byName.getValue("数量").notNull)
        assertTrue(byName.getValue("数量").integer)
        assertTrue(byName.getValue("flag").unique)
        assertEquals("名称", schema.key?.name)
        // 中文列名照样能用 SQL 读写。
        val applied = TableSql.apply(listOf(sheet), emptyMap(), "INSERT INTO 物品 (名称, 数量) VALUES ('剑', 1); UPDATE 物品 SET \"品 质\" = '稀有' WHERE 名称 = '剑';")
        assertEquals(emptyList<String>(), applied.failures)
        assertEquals(mapOf("row_id" to "1", "名称" to "剑", "品 质" to "稀有", "数量" to "1"), applied.data["物品"]!!.single())
        assertTrue(Sheets.forUpdate(listOf(sheet), applied.data).contains("名称 | 品 质"))
        assertTrue(Sheets.rows(sheet, applied.data["物品"]!!).startsWith("物品名称 | 品质 | 备注 | 数量 | 标记\n剑 | 稀有 | NULL | 1 | NULL"))
    }

    @Test
    fun commaWrittenAfterTheCommentStillSeparatesColumns() {
        // 逗号写在注释后面会被 SQL 当成注释的一部分；解析和建表都按挪回去处理，最后一列行尾的逗号不动。
        val sheet = Sheet("备忘", "CREATE TABLE memo ( -- 备忘\n  row_id INTEGER PRIMARY KEY -- 行号,\n  text TEXT NOT NULL -- 内容,\n  note TEXT -- 备注,\n);")
        assertEquals(listOf("行号", "内容", "备注"), sheet.schema.columns.map { it.label })
        val applied = TableSql.apply(listOf(sheet), emptyMap(), "INSERT INTO memo (text) VALUES ('a'); INSERT INTO memo (note) VALUES ('b');")
        assertEquals(emptyList<String>(), applied.warnings)
        assertEquals(1, applied.failures.size)
        assertEquals("a", applied.data["memo"]!!.single()["text"])
    }

    @Test
    fun templateHeadersOverrideDdlComments() {
        val template = """
        {"sheet_a": {"name": "人物表", "orderNo": 1,
          "sourceData": {"ddl": "CREATE TABLE npc ( -- 人物\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT NOT NULL UNIQUE, -- 名字\n  attrs TEXT -- attrs\n);", "note": "规则"},
          "content": [[null, "姓名", "基础属性"]],
          "exportConfig": {"enabled": "true", "splitByRow": "true", "extraIndexEnabled": "true", "extraIndexColumns": ["基础属性"]}},
         "sheet_b": {"name": "地点", "orderNo": 2,
          "sourceData": {"ddl": "CREATE TABLE place (\n  row_id INTEGER PRIMARY KEY,\n  name TEXT -- 地名\n);"},
          "content": [["row_id", "地名", "多出来的一列"]]},
         "sheet_c": {"name": "状态", "orderNo": 3,
          "sourceData": {"ddl": "CREATE TABLE state (\n  row_id INTEGER PRIMARY KEY CHECK(row_id = 1), -- 行号\n  place TEXT -- 地点\n);"},
          "content": [["row_id", "地点"], ["1", "长安"]]}}
        """
        val (npc, place, state) = Sheets.importTemplate(template)
        assertEquals(listOf("行号", "姓名", "基础属性"), npc.schema.columns.map { it.label })
        assertEquals(listOf("row_id", "name", "attrs"), npc.schema.columns.map { it.name })
        assertEquals("attrs", npc.schema.columnByLabel("基础属性")?.name)
        // 索引列按中文表头认得出来。
        val data = mapOf("npc" to listOf(mapOf("row_id" to "1", "name" to "甲", "attrs" to "力量 8")))
        assertTrue(Sheets.forStory(listOf(npc), data, "")!!.contains("基础属性\n力量 8"))
        // 表头列数对不上：不用表头，退回注释。
        assertEquals(emptyList<String>(), place.headers)
        assertEquals(listOf("row_id", "地名"), place.schema.columns.map { it.label })
        // 表头和注释一致：不额外存表头。
        assertEquals(emptyList<String>(), state.headers)
        assertEquals(1, state.schema.maxRows)
    }

    /** 本机有用户的 TavernDB 模板时顺带验证能导入（不进仓库）。 */
    @Test
    fun importsLocalTemplate() {
        val path = System.getenv("GORP_TDB_TEMPLATE")
        assumeTrue(path != null && File(path).exists())
        val sheets = Sheets.importTemplate(File(path!!).readText())
        assertTrue(sheets.size >= 5)
        sheets.forEach { assertTrue(it.name, it.schema.columns.size > 1) }
        println(sheets.joinToString("\n") { "${it.name} ${it.schema.table} periodic=${it.periodic} keyed=${it.keyed} max=${it.schema.maxRows} ${it.schema.columns.map { c -> c.label }}" })
    }
}
