package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldBookBudgetTest {
    private fun card(budget: String) = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"预算","character_book":{$budget"entries":[
            {"comment":"大常驻","constant":true,"content":"${"设".repeat(15000)}"},{"comment":"龙族","keys":["龙王"],"content":"龙族的设定"}]}}}""",
        ).jsonObject,
    )

    @Test
    fun unlimitedWithoutTokenBudget() {
        // 卡没写 token_budget：常驻再长，关键词条目也照样触发。
        val open = card("")
        assertEquals(0, open.book!!.tokenBudget)
        assertTrue(WorldBook.activate(open.book, listOf("龙王来了")).triggered.any { it.comment == "龙族" })
    }

    @Test
    fun explicitBudgetOverflowShownByTestBook() {
        val tight = card("\"token_budget\":8192,")
        val activation = WorldBook.activate(tight.book, listOf("龙王来了"))
        assertTrue(activation.triggered.isEmpty())
        assertEquals("龙族", activation.overflow.single().comment)
        val tools = WorkbenchTools(tight, Workbench.material(tight), null, { null })
        val shown = runBlocking { tools.testBook.run(JsonObject(mapOf("sample" to JsonPrimitive("龙王来了")))) }
        assertTrue("龙族" in shown.substringAfter("超预算未注入"))
    }
}
