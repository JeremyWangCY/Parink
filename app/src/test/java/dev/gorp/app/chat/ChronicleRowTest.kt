package dev.gorp.app.chat

import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.data.memory.TableSql
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纪要表四列的功能是定式，程序补行时只能照着填，不能改列、不能编字凑数。 */
class ChronicleRowTest {
    private val ddl = """CREATE TABLE chronicle (
  row_id INTEGER PRIMARY KEY,
  code_index TEXT NOT NULL UNIQUE CHECK(code_index GLOB 'AM[0-9][0-9][0-9][0-9]'), -- 编码索引
  time_span TEXT NOT NULL CHECK(time_span GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9] [0-9][0-9]:[0-9][0-9] ~ [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9] [0-9][0-9]:[0-9][0-9]'), -- 时间跨度
  summary TEXT NOT NULL CHECK(LENGTH(summary) BETWEEN 1 AND 30), -- 概览
  chronicle_text TEXT NOT NULL CHECK(LENGTH(chronicle_text) BETWEEN 100 AND 500) -- 纪要
);"""
    private val sheet = Sheet("纪要表", ddl, periodic = true)
    private val body = "雨夜的酒馆里，玩家把封蜡信封递了出去。" + "守夜人问起铃声，阿芙拉只抬了抬眼。".repeat(12)

    private fun global(time: String = "2024-10-17 21:12") = mapOf(
        "global_state" to listOf(mapOf("cur_time" to time)),
    )

    @Test
    fun rowFollowsTheFourColumnContract() {
        val sql = ChatEngine.ChronicleRow.sql(sheet, global(), body)!!
        assertTrue(sql.contains("INSERT INTO chronicle"))
        assertTrue(sql.contains("'AM0001'"))
        assertTrue(sql.contains("'2024-10-17 21:12 ~ 2024-10-17 21:12'"))
        // 这条 SQL 要能真的通过模板自带的 CHECK，而不是绕过它另写一份数据。
        val applied = TableSql.apply(listOf(sheet), global(), sql)
        assertTrue(applied.failures.joinToString("；"), applied.failures.isEmpty())
        val row = applied.data["chronicle"]!!.single()
        assertEquals("AM0001", row["code_index"])
        assertTrue(row["summary"]!!.length <= 30)
        assertTrue(row["chronicle_text"]!!.length in 100..500)
    }

    @Test
    fun summaryStopsAtAClauseNotHalfAWord() {
        val text = "暴雨夜，玩家进了金麦穗酒馆。阿芙拉以封桶蜡、封城、雨水漫过旧渠等轶事挡回追问。" +
            "守夜人问起铃声，阿芙拉只抬了抬眼。".repeat(12)
        val sql = ChatEngine.ChronicleRow.sql(sheet, global(), text)!!
        val row = TableSql.apply(listOf(sheet), global(), sql).data["chronicle"]!!.single()
        val summary = row["summary"]!!
        assertTrue("概览超长：$summary", summary.length <= 30)
        assertTrue("概览断在半句话：$summary", "旧" !in summary.takeLast(2))
        assertFalse(summary.endsWith('，') || summary.endsWith('、'))
    }

    @Test
    fun codeContinuesAndSpanStartsAtPreviousEnd() {
        val data = global() + mapOf(
            "chronicle" to listOf(
                mapOf("code_index" to "AM0001", "time_span" to "2024-10-17 20:00 ~ 2024-10-17 21:00", "summary" to "旧", "chronicle_text" to body),
                mapOf("code_index" to "AM0007", "time_span" to "2024-10-17 21:00 ~ 2024-10-17 21:10", "summary" to "旧", "chronicle_text" to body),
            ),
        )
        val sql = ChatEngine.ChronicleRow.sql(sheet, data, body)!!
        assertTrue("'AM0008'" in sql)
        assertTrue("'2024-10-17 21:10 ~ 2024-10-17 21:12'" in sql)
    }

    @Test
    fun missingClockOrTooShortSummaryIsSkipped() {
        assertNull(ChatEngine.ChronicleRow.sql(sheet, emptyMap(), body))
        assertNull(ChatEngine.ChronicleRow.sql(sheet, global("昨天"), body))
        assertNull(ChatEngine.ChronicleRow.sql(sheet, global(), "太短"))
        // 超过 500 字按句末截，不硬切半个字，也仍满足列的 CHECK。
        val long = body.repeat(6)
        val sql = ChatEngine.ChronicleRow.sql(sheet, global(), long)!!
        val applied = TableSql.apply(listOf(sheet), global(), sql)
        assertTrue(applied.failures.joinToString("；"), applied.failures.isEmpty())
        assertTrue(applied.data["chronicle"]!!.single()["chronicle_text"]!!.length <= 500)
    }

    @Test
    fun otherTablesAreNotTouched() {
        val other = Sheet("任务表", "CREATE TABLE quests (\n  row_id INTEGER PRIMARY KEY, -- 行号\n  name TEXT NOT NULL -- 任务名称\n);")
        assertNull(ChatEngine.ChronicleRow.sql(other, global(), body))
        assertFalse(body.isBlank())
    }
}
