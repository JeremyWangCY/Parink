package dev.gorp.app.data.card

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class TavernWorldTest {
    @Test fun convertsTavernWorldFile() {
        val text = """{"entries": {
            "1": {"uid": 1, "key": ["雨"], "keysecondary": [], "comment": "二", "content": "b", "constant": false, "disable": true, "order": 50, "position": 4, "depth": 2, "ignoreBudget": true},
            "0": {"uid": 0, "key": [], "comment": "一", "content": "a", "constant": true, "disable": false, "order": 100, "position": 1}
        }}"""
        val (name, entries) = TavernWorld.parse(text, "样例")
        assertEquals("样例", name)
        val first = entries[0] as JsonObject
        val second = entries[1] as JsonObject
        assertEquals("一", first["comment"]!!.jsonPrimitive.content)
        assertEquals("after_char", first["position"]!!.jsonPrimitive.content)
        assertEquals("false", second["enabled"]!!.jsonPrimitive.content)
        val ext = second["extensions"] as JsonObject
        assertEquals("4", ext["position"]!!.jsonPrimitive.content)
        assertEquals("true", ext["ignore_budget"]!!.jsonPrimitive.content)
        val entry = WorldEntry.from(second)
        assertEquals(50, entry.insertionOrder)
        assertEquals(listOf("雨"), entry.keys)
    }
}
