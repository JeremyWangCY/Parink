package dev.gorp.app.data.image

import dev.gorp.app.chat.Illustrator
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 绘画预设文件的读写：换设备导进来还得是同一套画法，参考图也不能丢。 */
class PresetArchiveTest {
    @Test fun roundTripKeepsParametersAndRefBytes() {
        val style = Illustrator.Style(name = "旅途", steps = 23, cfg = 6.5, furry = true, refs = listOf(Ref("/tmp/a.png")))
        val text = PresetArchive.encode(listOf(style), mapOf("/tmp/a.png" to "AQID"))
        val back = PresetArchive.decode(text)
        assertEquals(1, back.styles.size)
        assertEquals("旅途", back.styles[0].name)
        assertEquals(23, back.styles[0].steps)
        assertEquals(6.5, back.styles[0].cfg, 0.0001)
        assertTrue(back.styles[0].furry)
        assertEquals("/tmp/a.png", back.styles[0].refs.single().path)
        assertEquals("AQID", back.refBytes["/tmp/a.png"])
    }

    @Test fun acceptsBareArrayAndSingleObject() {
        val style = Illustrator.Style(name = "手写", steps = 30)
        val bare = Json.encodeToString(ListSerializer(Illustrator.Style.serializer()), listOf(style))
        assertEquals("手写", PresetArchive.decode(bare).styles.single().name)
        val single = """{"name":"单套","steps":12}"""
        assertEquals(12, PresetArchive.decode(single).styles.single().steps)
    }

    @Test fun uniqueNameNeverOverwritesAnExistingPreset() {
        assertEquals("水彩", PresetArchive.uniqueName("水彩", setOf("默认")))
        assertEquals("水彩 (导入)", PresetArchive.uniqueName("水彩", setOf("默认", "水彩")))
        assertEquals("水彩 (导入2)", PresetArchive.uniqueName("水彩", setOf("水彩", "水彩 (导入)")))
        assertEquals("未命名", PresetArchive.uniqueName("  ", emptySet()))
    }
}
