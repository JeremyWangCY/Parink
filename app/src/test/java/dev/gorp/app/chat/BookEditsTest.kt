package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BookEditsTest {
    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","character_book":{"entries":[
            {"id":1,"comment":"学院","keys":["学院"],"content":"卡塞尔学院"},
            {"id":2,"comment":"[mvu_update]规则","constant":true,"content":"体力在战斗后减少"},
            {"id":3,"comment":"天气","keys":["的"],"content":"今天下雨，体力 80"}]}}}""",
        ).jsonObject,
    )
    private val entries = card.book!!.entries

    @Test
    fun appliesEditsDropsAndAdds() {
        val edits = BookEdits.parse(
            Workbench.parseJson(
                """[{"index":0,"action":"keep"},{"index":1,"action":"edit","content":"体力在战斗后减少，最低为 0"},{"index":2,"action":"drop","reason":"状态交给表"},
                {"action":"add","comment":"龙族","content":"龙王四大君主","keys":["龙王"]}]""",
            ),
            entries,
        )
        assertEquals(listOf("edit", "drop", "add"), edits.map { it.action })
        val book = BookEdits.apply(card.book, edits)!!
        assertEquals("体力在战斗后减少，最低为 0", book.entries[1].content)
        assertFalse(book.entries[2].enabled)
        assertEquals(4, book.entries[3].id)
        assertEquals(listOf("龙王"), book.entries[3].keys)
        assertTrue(WorldBook.activate(book, listOf("龙王来了")).triggered.any { it.comment == "龙族" })
        assertEquals(1, Mvu.rules(card.copy(book = book)).size)
        val tools = WorkbenchTools(card, Workbench.material(card), null, { null }, { edits })
        val scan = kotlinx.coroutines.runBlocking { tools.testBook.run(kotlinx.serialization.json.JsonObject(mapOf("sample" to kotlinx.serialization.json.JsonPrimitive("龙王")))) }
        assertTrue(scan.contains("3「龙族」") && scan.contains("变量规则") && scan.contains("1「[mvu_update]规则」"))
    }

    @Test
    fun skipsEditWhenEntryChangedSince() {
        val edits = BookEdits.parse(Workbench.parseJson("""[{"index":0,"action":"edit","keys":["学校"]}]"""), entries)
        val changed = card.book!!.copy(entries = listOf(entries[0].copy(content = "用户改过")) + entries.drop(1))
        assertEquals(listOf("学院"), BookEdits.apply(changed, edits)!!.entries[0].keys)
        assertNull(BookEdits.apply(null, null))
    }

    @Test
    fun fixMergesOntoEarlierWork() {
        val book = BookEdits.parse(
            Workbench.parseJson("""[{"index":0,"action":"edit","keys":["学校"]},{"action":"add","comment":"艾拉","content":"白发","keys":["艾拉"]}]"""),
            entries,
        )
        val regex = Json.parseToJsonElement("""[{"scriptName":"状态","findRegex":"/<s>/g","replaceString":"{{体力}}"}]""") as kotlinx.serialization.json.JsonArray
        val run = Workbench.Run("m", guidance = Workbench.Guidance("p", "w", "u", "s"), book = book, regex = regex)
        val patch = Workbench.fix(
            Workbench.parseJson(
                """{"guidance":{"write":"新的正文要求"},
                "book":[{"index":0,"action":"edit","content":"卡塞尔学院在芝加哥"},{"index":3,"action":"edit","constant":true},{"index":2,"action":"drop"}],
                "regex":[{"index":0,"action":"edit","replaceString":"体力 {{stat_data.体力.0}}"}],"note":"修状态栏"}""",
            ),
            run, entries, null,
        )
        val fixed = patch.run
        assertEquals("新的正文要求", fixed.guidance!!.write)
        assertEquals("p", fixed.guidance!!.plan)
        assertEquals("修状态栏", patch.note)
        assertTrue(patch.rejected.isEmpty())
        val applied = BookEdits.apply(card.book, fixed.book)!!.entries
        assertEquals(listOf("学校"), applied[0].keys)
        assertEquals("卡塞尔学院在芝加哥", applied[0].content)
        assertFalse(applied[2].enabled)
        assertTrue(applied[3].constant && applied[3].comment == "艾拉")
        assertTrue(fixed.regex.toString().contains("stat_data.体力.0") && fixed.regex.toString().contains("/<s>/g"))
        assertTrue(Workbench.fix(Workbench.parseJson("""{"note":"开场白改不了"}"""), run, entries, null).changes.isEmpty())
        // 坏的一条只丢它自己，记下哪条、为什么。
        val bad = Workbench.fix(Workbench.parseJson("""{"book":[{"index":9,"action":"drop"}]}"""), run, entries, null)
        assertEquals("世界书", bad.rejected.single().part)
        assertTrue(bad.rejected.single().error, "序号 9" in bad.rejected.single().error)
        assertSame(run.book, bad.run.book)
        val removed = Workbench.fix(Workbench.parseJson("""{"book":[{"index":3,"action":"drop"}]}"""), run, entries, null).run
        assertEquals(3, BookEdits.apply(card.book, removed.book)!!.entries.size)
    }

    @Test
    fun rejectsBrokenDecisions() {
        fun bad(text: String) = assertThrows(IllegalArgumentException::class.java) { BookEdits.parse(Workbench.parseJson(text), entries) }
        bad("""[{"index":1,"action":"drop"}]""")
        bad("""[{"index":1,"action":"edit","comment":"规则"}]""")
        bad("""[{"index":1,"action":"edit","enabled":false}]""")
        bad("""[{"index":0,"action":"edit","keys":[]}]""")
        bad("""[{"index":9,"action":"drop"}]""")
        bad("""[{"action":"add","comment":"无关键词","content":"x"}]""")
        bad("""[{"index":0,"action":"edit","keys":"学院"}]""")
        bad("""[{"index":0,"action":"drop"},{"index":0,"action":"edit","content":"y"}]""")
        assertEquals(1, BookEdits.parse(Workbench.parseJson("""[{"index":1,"action":"edit","comment":"[mvu_update]体力规则"}]"""), entries).size)
    }
}
