package dev.gorp.app.data.card

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** 种子从布尔开关改成数值，老文件要还能读。 */
class SeedFieldTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private fun setup(raw: String) = json.decodeFromString(CardSetups.Setup.serializer(), raw)

    @Test fun readsOldBooleanAsRandom() {
        // 老语义是「按画面里的人物自动算种子」，没有能对应的数值，读成 0（随机）。
        assertEquals(0L, setup("""{"imageSeed":true}""").imageSeed)
        assertEquals(0L, setup("""{"imageSeed":false}""").imageSeed)
    }

    @Test fun readsAndWritesNumbers() {
        assertEquals(42L, setup("""{"imageSeed":42}""").imageSeed)
        assertEquals(0L, setup("""{}""").imageSeed)
        assertEquals(7L, setup("""{"imageSeed":"7"}""").imageSeed)
        val saved = json.encodeToString(CardSetups.Setup.serializer(), setup("""{"imageSeed":42}"""))
        assertEquals(true, "\"imageSeed\":42" in saved)
    }
}
