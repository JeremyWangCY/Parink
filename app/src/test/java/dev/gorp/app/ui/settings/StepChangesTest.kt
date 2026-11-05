package dev.gorp.app.ui.settings

import dev.gorp.app.chat.BookEdits
import dev.gorp.app.chat.Workbench
import dev.gorp.app.data.card.Opening
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.memory.Sheet
import dev.gorp.app.ui.settings.StepChanges.Mark
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepChangesTest {
    private fun obj(vararg pairs: Pair<String, Any>) = JsonObject(pairs.associate { (k, v) ->
        k to when (v) {
            is Boolean -> JsonPrimitive(v)
            is List<*> -> JsonArray(v.map { JsonPrimitive(it as String) })
            else -> JsonPrimitive(v.toString())
        }
    })

    private val entries = listOf(
        WorldEntry.from(obj("comment" to "地点", "content" to "旧内容\n第二行", "keys" to listOf("地点"), "constant" to false, "enabled" to true)),
        WorldEntry.from(obj("comment" to "规则", "content" to "规则内容", "keys" to listOf("规则"), "constant" to true, "enabled" to true)),
    )

    @Test fun bookListsAddEditDropWithChangedFieldsOnly() {
        val edits = listOf(
            BookEdits.Edit("edit", 0, "地点", fields = obj("content" to "新内容\n第二行", "keys" to listOf("地点"), "constant" to true), reason = "补细节"),
            BookEdits.Edit("drop", 1, "规则"),
            BookEdits.Edit("add", fields = obj("comment" to "人物", "content" to "合成人物", "keys" to listOf("人物"))),
        )
        val changes = StepChanges.book(entries, edits)
        assertEquals(listOf(Mark.EDIT, Mark.DROP, Mark.ADD), changes.map { it.mark })
        // 触发词没变，不列。
        assertEquals(listOf("常驻", "内容"), changes[0].fields.map { it.label })
        assertEquals("否" to "是", changes[0].fields[0].before to changes[0].fields[0].after)
        assertTrue(changes[0].fields[1].long)
        assertEquals("关闭", changes[1].word)
        assertEquals("+1 ~1 −1", StepChanges.count(changes))
    }

    @Test fun regexMatchesByIdAndShowsFindAndReplace() {
        val original = JsonArray(listOf(
            obj("id" to "a", "scriptName" to "甲", "findRegex" to "x", "replaceString" to "y"),
            obj("id" to "b", "scriptName" to "乙", "findRegex" to "p", "replaceString" to "q"),
            obj("id" to "c", "scriptName" to "丙", "findRegex" to "m", "replaceString" to "n"),
        ))
        val result = JsonArray(listOf(
            original[0],
            obj("id" to "b", "scriptName" to "乙", "findRegex" to "p2", "replaceString" to "q"),
            obj("id" to "d", "scriptName" to "丁", "findRegex" to "z", "replaceString" to "w"),
        ))
        val changes = StepChanges.regex(original, result)
        assertEquals(listOf(Mark.KEEP, Mark.EDIT, Mark.DROP, Mark.ADD), changes.map { it.mark })
        assertEquals(listOf("查找"), changes[1].fields.map { it.label })
        assertEquals("p" to "p2", changes[1].fields[0].before to changes[1].fields[0].after)
        assertEquals("+1 ~1 −1", StepChanges.count(changes))
    }

    @Test fun sheetsShowColumnDeltaAndNote() {
        val ddl = { cols: String -> "CREATE TABLE t ( -- 表\n  row_id INTEGER PRIMARY KEY, -- 行号\n$cols\n);" }
        val template = listOf(Sheet("人物", ddl("  name TEXT, -- 姓名\n  age TEXT -- 年龄"), note = "旧备注"), Sheet("旧表", ddl("  a TEXT -- 甲")))
        val result = listOf(Sheet("人物", ddl("  name TEXT, -- 姓名\n  mood TEXT -- 心情"), note = "新备注"), Sheet("新表", ddl("  b TEXT -- 乙")))
        val plan = listOf(Workbench.SheetPlan("人物", "edit"), Workbench.SheetPlan("旧表", "drop"), Workbench.SheetPlan("新表", "new"))
        val changes = StepChanges.sheets(plan, template, result)
        assertEquals(listOf(Mark.EDIT, Mark.DROP, Mark.ADD), changes.map { it.mark })
        assertEquals("−年龄" to "+心情", changes[0].fields[0].before to changes[0].fields[0].after)
        assertEquals("备注", changes[0].fields[1].label)
        assertEquals("+1 ~1 −1", StepChanges.count(changes))
    }

    @Test fun openingsAndSummary() {
        val changes = StepChanges.openings(listOf(Opening("primary", "原文"), Opening("alternate:0", "原文二")), mapOf("alternate:0" to "改写"))
        assertEquals("开场白 2", changes.single().title)
        assertEquals("原文二", changes.single().fields.single().before)
        assertEquals("世界书 +1 · 开场白 ~1", StepChanges.summary(listOf("世界书" to listOf(StepChanges.Change(Mark.ADD, "新增", "x")), "正则" to emptyList(), "开场白" to changes)))
    }

    @Test fun roundsExplainTriedFixedAndDiscarded() {
        val fixes = listOf(
            Workbench.Fix(3, 2, "改了开场白", kept = true, failed = listOf("甲：还缺", "乙：没改")),
            Workbench.Fix(2, 1, "改了世界书", kept = true, failed = listOf("乙：还是没改")),
            Workbench.Fix(1, 1, "回修产出没过校验：建表语句不合法", kept = false, failed = listOf("乙")),
        )
        val rounds = StepChanges.rounds(fixes)
        assertNull(rounds[0].tried)
        assertEquals(listOf("甲", "乙"), rounds[1].tried)
        assertEquals(listOf("甲"), rounds[1].fixed)
        assertEquals("建表语句不合法", rounds[2].discarded)
        assertEquals(emptyList<String>(), rounds[2].fixed)
    }

    @Test fun snapshotsAndFixRecordsWin() {
        val edits = listOf(BookEdits.Edit("edit", 0, "地点", fields = obj("content" to "新内容")))
        // 现在的卡已经被改过，快照里才是原样。
        val changes = StepChanges.book(entries, edits, mapOf(0 to obj("comment" to "地点", "content" to "快照原文")))
        assertEquals("快照原文", changes.single().fields.single().before)
        val opening = StepChanges.openings(listOf(Opening("primary", "现在")), mapOf("primary" to "改写"), mapOf("primary" to "原来"))
        assertEquals("原来", opening.single().fields.single().before)
        val fix = Workbench.Fix(
            2, 1, "改了", kept = true, failed = listOf("乙：还缺"), targets = listOf("甲：缺", "乙：缺"),
            tries = listOf(Workbench.FixTry(listOf("世界书 条目 1"), listOf(Workbench.Rejected("记录表", "人物", "列名重复")))),
            rejected = listOf(Workbench.Rejected("记录表", "人物", "列名重复")),
        )
        val round = StepChanges.rounds(listOf(fix)).single()
        assertEquals(listOf("甲", "乙"), round.tried)
        assertEquals(listOf("甲"), round.fixed)
        assertEquals(listOf("记录表 人物：列名重复"), round.dropped)
        assertEquals(listOf("世界书 条目 1") to listOf("记录表 人物：列名重复"), round.tries.single())
    }
}
