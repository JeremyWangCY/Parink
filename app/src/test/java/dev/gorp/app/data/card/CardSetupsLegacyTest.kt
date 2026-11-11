package dev.gorp.app.data.card

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 「改造版」开关已删：旧设置里的 profile 字段读取时忽略（不崩），开关关着的老卡能被找出来迁成「档案生效」，
 * 迁完重写后不再带这个字段。数据全是合成的。
 */
class CardSetupsLegacyTest {
    @get:Rule val folder = TemporaryFolder()

    private fun setups(vararg files: Pair<String, String>): CardSetups {
        val dir = folder.newFolder("setups")
        files.forEach { (name, text) -> java.io.File(dir, "$name.json").writeText(text) }
        return CardSetups(dir)
    }

    @Test fun oldProfileFieldIsIgnoredNotACrash() {
        val store = setups("a" to """{"window":5,"profile":false}""", "b" to """{"window":7,"profile":true}""")
        assertEquals(5, store.get("a").window)
        assertEquals(7, store.get("b").window)
    }

    @Test fun onlyCardsWithTheSwitchOffAreListed() {
        val store = setups("off" to """{"profile":false}""", "on" to """{"profile":true}""", "none" to """{"window":4}""", "bad" to "not json")
        assertEquals(listOf("off"), store.legacyProfileOff())
    }

    @Test fun rewriteDropsTheLegacyField() {
        val store = setups("off" to """{"window":6,"profile":false}""")
        store.dropLegacyProfile("off")
        val text = java.io.File(folder.root, "setups/off.json").readText()
        assertFalse(text.contains("profile"))
        assertTrue(store.legacyProfileOff().isEmpty())
        assertEquals(6, store.get("off").window)
    }
}
