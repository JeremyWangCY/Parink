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