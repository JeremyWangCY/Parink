package dev.gorp.app.data.memory

import org.junit.Assert.assertEquals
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
