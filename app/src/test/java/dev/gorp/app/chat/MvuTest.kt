package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MvuTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private val card = CharacterCard.from(
        json(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","first_mes":"夜深了。\n\n<initvar>\n{\"${'$'}meta\":{\"strictSet\":false},\"状态\":{\"体力\":62,\"心情\":[\"平静\",\"当前心情\"]},\"线索\":[]}\n</initvar>\n\n<mvu-status/>",
            "character_book":{"entries":[
              {"comment":"[mvu_update]状态更新规则","constant":true,"content":"体力随劳累下降。"},
              {"comment":"[initvar]状态初值","enabled":false,"content":"{\"状态\":{\"体力\":100}}"}
            ]}}}""",
        ),
    )

    @Test fun readsInitialVariablesAndRules() {
        assertTrue(Mvu.enabled(card))
        val stat = Mvu.initial(card, card.firstMes)!!
        assertEquals("62", stat["状态"]!!.jsonObject["体力"].toString())
        assertEquals(json("""{"状态":{"体力":100}}"""), Mvu.initial(card, "没有初值"))
        assertEquals(listOf("体力随劳累下降。"), Mvu.rules(card))
        assertEquals("夜深了。\n\n<mvu-status/>", Mvu.strip(card.firstMes))
        // 更新规则只给后台，不进前台世界书。
        assertTrue(WorldBook.activate(card.book, listOf("体力")).constant.isEmpty())
    }

    @Test fun appliesJsonPatchDialect() {
        val stat = Mvu.initial(card, card.firstMes)!!
        val ops = Mvu.parseReply(
            """好的
            <JSONPatch>
            [{"op":"delta","path":"/状态/体力","value":-12},
             {"op":"replace","path":"/stat_data/状态/心情","value":"紧张"},
             {"op":"insert","path":"/线索/-","value":"钥匙"},
             {"op":"insert","path":"/地点/名称","valueJson":"\"码头\""},
             {"op":"remove","path":"/不存在"}]
            </JSONPatch>""",
        )
        val applied = Mvu.apply(stat, ops)
        assertEquals(json("""{"${'$'}meta":{"strictSet":false},"状态":{"体力":50,"心情":["紧张","当前心情"]},"线索":["钥匙"],"地点":{"名称":"码头"}}"""), applied.stat)
        assertEquals(1, applied.failures.size)
        assertTrue(applied.failures[0].startsWith("remove /不存在"))
    }

    @Test fun strictSetReplacesWholeValue() {
        val stat = json("""{"${'$'}meta":{"strictSet":true},"心情":["平静","说明"]}""")
        val applied = Mvu.apply(stat, listOf(Mvu.Op("replace", "/心情", Json.parseToJsonElement("\"紧张\""))))
        assertEquals("\"紧张\"", applied.stat["心情"].toString())
    }

    @Test fun runsInlineUpdateCommands() {
        val reply = """她点了点头。
<UpdateVariable>
_.set('状态.体力', 62, 70);//休息
_.add('状态.体力', -5);
_.insert('线索', '旧信');
_.set('状态.心情', "愉快");
</UpdateVariable>"""
        val ops = Mvu.inlineOperations(reply)!!
        val applied = Mvu.apply(Mvu.initial(card, card.firstMes)!!, ops)
        assertTrue(applied.failures.toString(), applied.failures.isEmpty())
        assertEquals("65", applied.stat["状态"]!!.jsonObject["体力"].toString())
        assertEquals("[\"愉快\",\"当前心情\"]", applied.stat["状态"]!!.jsonObject["心情"].toString())
        assertEquals("[\"旧信\"]", applied.stat["线索"].toString())
        assertEquals("她点了点头。", Mvu.strip(reply))
        val shown = Mvu.withPlaceholder(reply)
        assertEquals(shown, Mvu.withPlaceholder(shown))
        assertTrue(shown.endsWith("\n\n<StatusPlaceHolderImpl/>"))
        assertEquals("她点了点头。", Mvu.forPrompt(shown))
        assertNull(Mvu.inlineOperations("没有变量"))
        val modern = "正文。\n<update>\n<update_analysis>\n- 无\n</update_analysis>\n<json_patch>\n[{ \"op\": \"add\", \"path\": \"/线索/-\", \"value\": \"新线索\" }]\n</json_patch>\n</update>"
        assertEquals(listOf(Mvu.Op("add", "/线索/-", JsonPrimitive("新线索"))), Mvu.inlineOperations(modern))
        assertEquals("正文。", Mvu.strip(modern))
    }

    @Test fun summarizesChangesAndBuildsRequest() {
        val before = json("""{"${'$'}meta":{"strictSet":true},"状态":{"体力":62,"心情":"平静"},"临时":1}""")
        val after = json("""{"${'$'}meta":{"strictSet":true},"状态":{"体力":50,"心情":"平静"}}""")
        val changes = Mvu.changes(before, after)!!
        assertTrue(changes, changes.contains("/状态/体力 = 50"))
        assertTrue(changes.contains("/临时 = （已删除）"))
        assertFalse(changes.contains("心情"))
        assertNull(Mvu.changes(after, after))

        val request = Mvu.request(listOf("规则"), before, "正文", "失败原因")
        val text = request.messages.single().text
        assertFalse(text.contains("\$meta"))
        assertTrue(text.contains("【正文】\n正文") && text.contains("失败原因"))
    }

    @Test fun promptGetsChangesNote() {
        val plain = CharacterCard.from(json("""{"name":"艾拉","description":"骑士"}"""))
        val history = listOf(Turn("assistant", "你好", opening = true), Turn("user", "走"))
        val prompt = kotlinx.coroutines.runBlocking { PromptBuilder.compose(plain, "小明", history, null, dev.gorp.app.template.TemplateVariables(), notes = "【上一轮变量变化】x") }.prompt
        assertTrue(prompt.messages.last().text.startsWith("【上一轮变量变化】x\n\n【本轮演出指引】\n走"))
        assertEquals(JsonObject::class, Mvu.withoutMeta(JsonObject(emptyMap()))::class)
    }

    @Test fun guardsReplaceTypes() {
        val stat = Mvu.initial(card, card.firstMes)!!
        val ops = Mvu.parseReply(
            """[{"op":"replace","path":"/状态/体力","value":"55"},
               {"op":"replace","path":"/状态/心情","value":{"value":"开心","description":"x"}},
               {"op":"replace","path":"/状态","value":3},
               {"op":"replace","path":"/状态/体力","value":"很累"}]""",
        )
        val applied = Mvu.apply(stat, ops)
        // 能读懂的数字文字转回数字；包装对象、整组覆盖、读不懂的文字都拒绝，状态不动。
        assertEquals("55", applied.stat["状态"]!!.jsonObject["体力"].toString())
        assertEquals("[\"平静\",\"当前心情\"]", applied.stat["状态"]!!.jsonObject["心情"].toString())
        assertEquals(3, applied.failures.size)
    }
}
