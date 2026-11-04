package dev.gorp.app.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 卡片脚本那一侧的 `AcuDice.*`：页面把方法名和参数交给宿主，宿主在这里算。
 * 这一层测的是"参数怎么变成结果"，也就是 `assets/frame/acu-dice.js` 转发过来的那些调用。
 */
class DiceCallsTest {
    private val stat = Json.parseToJsonElement(
        """{"角色":{"艾拉":{"敏捷":65,"侦查":70},"警卫":{"敏捷":45}}}""",
    ).jsonObject

    private fun calls(seed: Int = 5) = DiceCalls(DiceService(DiceLog(), { Random(seed) }))

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    @Test fun methodNamesDropThePrefix() {
        assertEquals("roll", DiceCalls.methodOf("AcuDice.roll"))
        assertEquals("getLatestCheck", DiceCalls.methodOf("AcuDice.getLatestCheck"))
        assertEquals("roll", DiceCalls.methodOf("roll"))
        assertTrue("roll" in DiceCalls.METHODS)
        assertTrue("contest" in DiceCalls.METHODS)
    }

    @Test fun infoReportsTheVersionAndCharacters() {
        val info = calls().call("c1", "info", JsonObject(emptyMap()), stat).jsonObject
        assertEquals(DiceWire.VERSION, info.str("version"))
        assertEquals(listOf("艾拉", "警卫"), info["characters"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(true, info.bool("mvu"))
        assertEquals(false, calls().call("c1", "info", JsonObject(emptyMap()), null).jsonObject.bool("mvu"))
    }

    @Test fun rollReturnsTheDocumentedFields() {
        val result = calls().call("c1", "roll", args("""{"formula":"2d6+3"}"""), stat).jsonObject
        assertTrue(result["total"]!!.jsonPrimitive.content.toInt() in 5..15)
        assertEquals("2d6+3", result.str("formula"))
        assertTrue(result.str("breakdown")!!.contains("2d6+3"))
        assertEquals(2, result["rawDice"]!!.jsonArray.size)
        assertEquals(2, result["keptDice"]!!.jsonArray.size)
    }

    @Test fun checkUsesTheAttributeFromVariables() {
        val result = calls().call("c1", "check", args("""{"attribute":"侦查","name":"艾拉"}"""), stat).jsonObject
        assertEquals(70, result.int("target"))
        assertTrue(result.bool("success") != null)
        assertEquals("coc", result.str("rule"))
        assertEquals("侦查", result.str("attrName"))
        assertTrue(result.str("message")!!.contains("侦查"))
        assertTrue(result["timestamp"]!!.jsonPrimitive.content.toLong() > 0)
    }

    @Test fun missingAttributeIsAnErrorNotAGuess() {
        val error = runCatching { calls().call("c1", "check", args("""{"attribute":"闪避","name":"艾拉"}"""), stat) }.exceptionOrNull()
        assertTrue(error is DiceException)
        assertTrue(error!!.message!!.contains("闪避"))
    }

    @Test fun getAttributeValueReturnsNullWhenMissing() {
        assertEquals(65, calls().call("c1", "getAttributeValue", args("""{"name":"艾拉","attribute":"敏捷"}"""), stat).jsonPrimitive.content.toInt())
        assertEquals(JsonNull, calls().call("c1", "getAttributeValue", args("""{"name":"艾拉","attribute":"闪避"}"""), stat))
        assertEquals(JsonNull, calls().call("c1", "getAttributeValue", args("""{"name":"路人","attribute":"敏捷"}"""), stat))
    }

    /** 多角色同属性 + 不给角色名：查不到按上游口径返回 null，check 仍当用法错误抛。 */
    @Test fun ambiguousAttributeWithoutANameReturnsNullButCheckStillErrors() {
        val calls = calls()
        // 「敏捷」在艾拉(65)和警卫(45)上都有；不给名字时 DiceStats 抛 DiceException（要求指定角色）。
        assertEquals(JsonNull, calls.call("c1", "getAttributeValue", args("""{"attribute":"敏捷"}"""), stat))
        assertEquals(JsonNull, calls.call("c1", "getAttributeValue", args("""{"name":"","attribute":"敏捷"}"""), stat))
        // 给了名字照常能查到，行为不变。
        assertEquals(65, calls.call("c1", "getAttributeValue", args("""{"name":"艾拉","attribute":"敏捷"}"""), stat).jsonPrimitive.content.toInt())
        // check 仍然把"多个角色、没指定"当用法错误抛出去，不静默挑第一个。
        val error = runCatching { calls.call("c1", "check", args("""{"attribute":"敏捷"}"""), stat) }.exceptionOrNull()
        assertTrue(error is DiceException)
        assertTrue(error!!.message!!.contains("敏捷"))
    }

    @Test fun listsCharactersAndTheirAttributes() {
        val list = calls().call("c1", "listCharacters", JsonObject(emptyMap()), stat).jsonArray
        assertEquals(2, list.size)
        val table = calls().call("c1", "getCharacterAttributes", args("""{"name":"艾拉"}"""), stat).jsonArray
        val map = table.associate { it.jsonObject.str("name")!! to it.jsonObject.int("value")!! }
        assertEquals(65, map["敏捷"])
        assertEquals(70, map["侦查"])
    }

    @Test fun latestAndHistoryFollowTheLog() {
        val calls = calls()
        assertEquals(JsonNull, calls.call("c1", "getLatestCheck", JsonObject(emptyMap()), stat))
        assertEquals(JsonNull, calls.call("c1", "getLatestContest", JsonObject(emptyMap()), stat))

        calls.call("c1", "check", args("""{"attribute":"敏捷","name":"艾拉"}"""), stat)
        calls.call("c1", "roll", args("""{"formula":"1d20"}"""), stat)
        calls.call("c1", "contest", args("""{"left":{"name":"艾拉","attribute":"敏捷"},"right":{"name":"警卫","attribute":"敏捷"}}"""), stat)

        assertEquals("敏捷", calls.call("c1", "getLatestCheck", JsonObject(emptyMap()), stat).jsonObject.str("attrName"))
        assertEquals("警卫", calls.call("c1", "getLatestContest", JsonObject(emptyMap()), stat).jsonObject["right"]!!.jsonObject.str("name"))

        val history = calls.call("c1", "getHistory", args("""{"limit":10}"""), stat).jsonArray
        assertEquals(3, history.size)
        assertEquals(listOf("contest", "roll", "check"), history.map { it.jsonObject.str("historyType") })
        val checks = calls.call("c1", "getHistory", args("""{"type":"check"}"""), stat).jsonArray
        assertEquals(1, checks.size)
        assertEquals("check", checks.single().jsonObject.str("historyType"))
    }

    @Test fun historyIsPerChat() {
        val calls = calls()
        calls.call("c1", "roll", args("""{"formula":"1d6"}"""), stat)
        assertEquals(0, calls.call("c2", "getHistory", JsonObject(emptyMap()), stat).jsonArray.size)
        assertEquals(1, calls.call("c1", "getHistory", JsonObject(emptyMap()), stat).jsonArray.size)
    }

    @Test fun clearEmptiesTheHistory() {
        val calls = calls()
        calls.call("c1", "roll", args("""{"formula":"1d6"}"""), stat)
        assertEquals(true, calls.call("c1", "clear", JsonObject(emptyMap()), stat).jsonPrimitive.booleanOrNull)
        assertEquals(0, calls.call("c1", "getHistory", JsonObject(emptyMap()), stat).jsonArray.size)
        assertEquals(JsonNull, calls.call("c1", "getLatestCheck", JsonObject(emptyMap()), stat))
    }

    // ---- 记录表给的东西（A / B / C 三条在脚本层的出口） ----

    private fun sheet(table: String, label: String, vararg columns: Pair<String, String>) = dev.gorp.app.data.memory.Sheet(
        label,
        "CREATE TABLE " + table + " ( -- " + label + "\n" +
            (listOf("row_id" to "行号") + columns.toList()).joinToString(",\n") { (name, comment) -> "  " + name + " TEXT -- " + comment } +
            "\n);",
    )

    private fun row(vararg pairs: Pair<String, String>) = mapOf(*pairs)

    private val hero = sheet("pc", "主角信息", "name" to "姓名", "base" to "基础属性")
    private val adv = sheet("adv", "检定建议表", "text" to "展示文本", "cmd" to "骰子命令")
    private val choice = sheet("choice", "选项表", "a" to "甲", "b" to "乙")
    private val tableData = mapOf(
        "pc" to listOf(row("row_id" to "1", "name" to "艾拉", "base" to "力量:55; 侦查:80")),
        "adv" to listOf(row("row_id" to "1", "text" to "查探酒窖", "cmd" to "检定 艾拉 侦查")),
        "choice" to listOf(row("row_id" to "1", "a" to "推门进去", "b" to "转身离开")),
    )

    @Test fun theScriptLayerSeesTheRecordTableFirst() {
        val calls = calls()
        val world = DiceTables.world(listOf(hero), tableData, stat)
        // MVU 里「艾拉.侦查」是 70，记录表里是 80：记录表优先。
        val checked = calls.call("c1", "check", args("""{"attribute":"侦查","name":"艾拉"}"""), world).jsonObject
        assertEquals(80, checked.int("target"))
        assertEquals(80, calls.call("c1", "getAttributeValue", args("""{"name":"艾拉","attribute":"侦查"}"""), world).jsonPrimitive.content.toInt())
        assertEquals(55, calls.call("c1", "getAttributeValue", args("""{"name":"艾拉","attribute":"力量"}"""), world).jsonPrimitive.content.toInt())
        // 记录表没有的才用 MVU。
        assertEquals(65, calls.call("c1", "getAttributeValue", args("""{"name":"艾拉","attribute":"敏捷"}"""), world).jsonPrimitive.content.toInt())
    }

    @Test fun theScriptLayerCanReadSuggestionsAndOptions() {
        val calls = calls()
        val world = DiceTables.world(listOf(hero, adv, choice), tableData, stat)
        val suggestions = calls.call("c1", "getCheckSuggestions", JsonObject(emptyMap()), world).jsonArray
        assertEquals(1, suggestions.size)
        assertEquals("查探酒窖", suggestions.single().jsonObject.str("text"))
        assertEquals("检定 艾拉 侦查", suggestions.single().jsonObject.str("command"))

        val options = calls.call("c1", "getSheetOptions", JsonObject(emptyMap()), world).jsonArray
        assertEquals(listOf("推门进去", "转身离开"), options.map { it.jsonPrimitive.content })

        val info = calls.call("c1", "info", JsonObject(emptyMap()), world).jsonObject
        assertEquals(1, info.int("suggestions"))
        assertEquals("选项表两个格子就是两条", 2, info.int("options"))
    }

    @Test fun theScriptLayerCanRunACommand() {
        val calls = calls()
        val world = DiceTables.world(listOf(hero, adv), tableData, stat)
        val text = calls.call("c1", "runCommand", args("""{"command":"检定 艾拉 侦查"}"""), world).jsonPrimitive.content
        assertTrue(text, text.contains("侦查"))
        assertEquals(80, calls.call("c1", "getLatestCheck", JsonObject(emptyMap()), world).jsonObject.int("target"))
    }

    @Test fun withoutTablesTheScriptLayerStillWorks() {
        val calls = calls()
        // 没有记录表的旧口径：只有 MVU。
        val empty = DiceTables.world(emptyList(), emptyMap(), null)
        assertEquals("[]", calls.call("c1", "getCheckSuggestions", JsonObject(emptyMap()), empty).toString())
        assertEquals("[]", calls.call("c1", "getSheetOptions", JsonObject(emptyMap()), empty).toString())
        val explicit = calls.call("c1", "check", args("""{"attribute":"侦查","targetValue":50}"""), empty).jsonObject
        assertEquals(50, explicit.int("target"))
    }

    @Test fun unknownMethodsFail() {
        assertTrue(runCatching { calls().call("c1", "summon", JsonObject(emptyMap()), stat) }.isFailure)
    }

    @Test fun missingArgumentsAreHandled() {
        val calls = calls()
        // 空表达式给的是"表达式是空的"，不是崩溃。
        val error = runCatching { calls.call("c1", "roll", JsonObject(emptyMap()), stat) }.exceptionOrNull()
        assertTrue(error is DiceException)
        // 没有变量时 listCharacters 是空的，不抛。
        assertEquals(0, calls.call("c1", "listCharacters", JsonObject(emptyMap()), null).jsonArray.size)
        assertEquals(0, calls.call("c1", "getCharacterAttributes", JsonObject(emptyMap()), null).jsonArray.size)
        assertEquals("查不到就是 null", JsonNull, calls.call("c1", "getAttributeValue", JsonObject(emptyMap()), null))
    }
}
