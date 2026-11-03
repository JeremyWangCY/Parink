package dev.gorp.app.data.card

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorldbooksTest {
    @get:Rule val temp = TemporaryFolder()

    private val card = Json.parseToJsonElement(
        """[{"id":3,"comment":"深渊","keys":["深渊"],"secondary_keys":[],"content":"泰拉深渊","enabled":true,"constant":false,
            "insertion_order":50,"position":"after_char","custom":"留着",
            "extensions":{"position":1,"depth":2,"role":0,"selectiveLogic":3,"probability":100,"useProbability":false,"match_whole_words":true}}]""",
    ).jsonArray

    @Test fun toHelperMapsTavernFields() {
        val entry = HelperEntries.toHelper(card)[0].jsonObject
        assertEquals(3, entry["uid"]!!.jsonPrimitive.int)
        assertEquals("深渊", entry["name"]!!.jsonPrimitive.content)
        assertEquals("selective", entry.obj("strategy")["type"]!!.jsonPrimitive.content)
        assertEquals("and_all", entry.obj("strategy").obj("keys_secondary")["logic"]!!.jsonPrimitive.content)
        assertEquals("after_character_definition", entry.obj("position")["type"]!!.jsonPrimitive.content)
        assertEquals(50, entry.obj("position")["order"]!!.jsonPrimitive.int)
    }

    @Test fun roundTripKeepsUnmappedFieldsAndAppliesEdits() {
        val helper = HelperEntries.toHelper(card)[0].jsonObject
        val edited = JsonObject(helper + ("enabled" to kotlinx.serialization.json.JsonPrimitive(false)))
        val fresh = Json.parseToJsonElement("""{"name":"新条目","content":"新","strategy":{"type":"constant","keys":[]},"position":{"type":"at_depth","depth":0}}""")
        val back = HelperEntries.fromHelper(JsonArray(listOf(edited, fresh)), card)
        val old = back[0].jsonObject
        assertEquals("留着", old["custom"]!!.jsonPrimitive.content)
        assertEquals("false", old["enabled"]!!.jsonPrimitive.content)
        assertEquals("after_char", old["position"]!!.jsonPrimitive.content)
        assertEquals("true", old.obj("extensions")["match_whole_words"]!!.jsonPrimitive.content)
        val added = back[1].jsonObject
        assertEquals(4, added["id"]!!.jsonPrimitive.int)
        assertEquals("true", added["constant"]!!.jsonPrimitive.content)
        assertEquals(4, added.obj("extensions")["position"]!!.jsonPrimitive.int)
        assertEquals(0, added.obj("extensions")["depth"]!!.jsonPrimitive.int)
    }

    @Test fun storesBooksAndBindings() {
        val books = Worldbooks(temp.root)
        assertNull(books.read("角色/世界"))
        books.write("角色/世界", card)
        assertTrue(books.exists("角色/世界"))
        assertEquals(listOf("角色/世界"), books.names())
        assertEquals(card, books.read("角色/世界"))
        books.bind("card1", Worldbooks.Binding("角色/世界", listOf("附加")))
        assertEquals(listOf("附加"), books.binding("card1").additional)
        assertTrue(books.delete("角色/世界"))
        assertFalse(books.exists("角色/世界"))
    }

    private fun JsonObject.obj(key: String) = this[key]!!.jsonObject
}
