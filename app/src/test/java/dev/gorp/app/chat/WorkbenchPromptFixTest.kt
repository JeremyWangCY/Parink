package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.memory.Sheet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 阶段要求逐项校验、没有模板时五张核心表、建议表规则由程序写。合成数据。 */
class WorkbenchPromptFixTest {
    private fun ddl(table: String, vararg columns: String, rows: Int? = null) =
        "CREATE TABLE $table (\n  row_id INTEGER PRIMARY KEY" + (rows?.let { " CHECK(row_id BETWEEN 1 AND $it)" } ?: "") + ", -- 行号\n" +
            columns.joinToString(",\n") { "  $it TEXT -- $it" } + "\n);"

    private fun item(name: String, ddl: String, periodic: Boolean = false) =
        """{"name":"$name","action":"new","why":"合成","sheet":{"name":"$name","ddl":${Json.encodeToString(kotlinx.serialization.serializer<String>(), ddl)},"note":"按需填","periodic":$periodic}}"""

    private val core = listOf(
        item("主角信息表", ddl("hero", "name")),
        item("重要角色表", ddl("npc", "name", "relation")),
        item("全局数据表", ddl("world", "time", rows = 1)),
        item("纪要表", ddl("recap", "text"), periodic = true),
        item("检定建议表", ddl("suggest", "text", "dice", rows = 5)),
    )

    @Test fun noTemplateNeedsAllFiveCoreSheets() {
        val error = assertThrows(IllegalArgumentException::class.java) { Workbench.design(Workbench.parseJson("[" + core.drop(1).joinToString(",") + "]"), emptyList()) }.message!!
        assertTrue(error, "缺：主角信息表" in error)
        val (_, sheets) = Workbench.design(Workbench.parseJson("[" + core.joinToString(",") + "]"), emptyList())
        val suggest = sheets.first { it.name == "检定建议表" }
        assertEquals("行数上限由程序改成 4", 4, suggest.schema.maxRows)
        assertTrue(suggest.note.startsWith(Checks.RULES_HEAD) && suggest.note.endsWith("按需填"))
    }

    @Test fun templateSuggestionSheetIsUpgradedSoTheDiffShowsIt() {
        val template = listOf(Sheet("检定建议表", ddl("suggest", "text", "dice", rows = 5), note = "玩家自己的口吻"))
        val (plan, sheets) = Workbench.design(Workbench.parseJson("""[{"name":"检定建议表","action":"keep","why":"沿用"}]"""), template)
        assertEquals("keep", plan.single().action)
        assertEquals(4, sheets.single().schema.maxRows)
        assertTrue(sheets.single().note.endsWith("玩家自己的口吻"))
        // 改动对比拿模板当改前：两边不一样才显示得出来。
        assertTrue(sheets.single() != template.single())
    }

    @Test fun guidanceIsCheckedItemByItem() {
        fun parse(json: String) = Workbench.guidance(Workbench.parseJson(json))
        val ok = parse("""{"plan":"盯主线","write":"人称用{{person}}，正文包在 <content> 里","update":"记好感","summary":"记伏笔","review":"别写崩口癖"}""")
        assertEquals("别写崩口癖", ok.review)
        assertEquals("", ok.summary) // 总结段已取消，旧 JSON 里的 summary 被忽略
        val missing = assertThrows(IllegalArgumentException::class.java) { parse("""{"plan":"盯主线","write":"<content>"}""") }.message!!
        assertTrue(missing, "缺 update" in missing && "缺 review" in missing)
        val long = assertThrows(IllegalArgumentException::class.java) {
            parse("""{"plan":"p","write":"w","update":"${"字".repeat(500)}","summary":"s","review":"r"}""")
        }.message!!
        assertTrue(long, "update 500 字" in long)
        // plan、write 能写到 600 字。
        parse("""{"plan":"${"字".repeat(600)}","write":"w","update":"u","summary":"s","review":"r"}""")
        val person = assertThrows(IllegalArgumentException::class.java) {
            parse("""{"plan":"p","write":"用第二人称写","update":"u","summary":"s","review":"r"}""")
        }.message!!
        assertTrue(person, PresetTune.PERSON_MACRO in person)
    }

    @Test fun guideTaskTellsTheNewLimitsAndPerson() {
        val card = CharacterCard.from(Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"合成","first_mes":"开场"}}""").jsonObject)
        val task = Workbench.guideTask(card, null, listOf(Checks.prepare(Sheet("检定建议表", ddl("suggest", "text", "dice", rows = 6)))), checks = true)
        assertTrue(task, "plan、write 各 80-600 字" in task && "update、review 各 80-300 字" in task)
        assertTrue(task, PresetTune.PERSON_MACRO in task && "文风已经由预设调整选好" in task)
        assertTrue(task, Checks.RULES_HEAD in task)
    }
}
