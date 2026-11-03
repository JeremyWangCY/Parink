package dev.gorp.app.chat

import dev.gorp.app.data.image.ImageFormats
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageBlocksTest {
    private val reply = """
        |门开了，雨还在下。
        |<imgthink>
        |Role: Character
        |</imgthink>
        |
        |【檐下】
        |
        |image###
        |Scene Composition: 1girl, 1boy, 屋檐下, rain;
        |Scene UC: lowres;
        |Character 1 Prompt: Ann, 1girl, red scarf|centers:0.3,0.5;
        |Character 1 UC: extra fingers;
        |Character 2 Prompt: Bo, boy, coat;
        |###
        |她把伞递过去。
    """.trimMargin()

    @Test fun parsesScenesAndCharacters() {
        val block = ImageBlocks.parse(reply).single()
        assertEquals("檐下", block.title)
        assertEquals("1girl, 1boy, 屋檐下, rain", block.scene)
        assertEquals("lowres", block.sceneUc)
        assertEquals(listOf("Ann, girl, red scarf", "Bo, boy, coat"), block.characters.map { it.prompt })
        assertEquals(0.3, block.characters[0].x)
        assertEquals("extra fingers", block.characters[0].uc)
        assertEquals(null, block.characters[1].x)
    }

    @Test fun splitsDisplayAroundBlocksAndHidesUnfinished() {
        val segments = ImageBlocks.split(reply)
        assertEquals(listOf("门开了，雨还在下。", "她把伞递过去。"), segments.filterIsInstance<CardRegex.Segment.Text>().map { it.text.trim() })
        assertEquals(CardRegex.Segment.Image(0, "檐下"), segments[1])
        val streaming = ImageBlocks.split("前文\n<imgthink>Role: Act")
        assertEquals(listOf(CardRegex.Segment.Text("前文\n")), streaming)
        assertTrue(ImageBlocks.split("前文\nimage###\nScene Composition: a").none { it is CardRegex.Segment.Image })
        assertTrue(ImageBlocks.parse("image###\nScene Composition: a").isEmpty())
    }

    @Test fun novelAiV5CarriesCharacterCaptions() {
        val block = ImageBlocks.parse(reply).single()
        val body = ImageFormats.novelAiBody("nai-diffusion-5-full", block.scene, block.sceneUc, 832, 1216, 1, block.characters)
        val parameters = body["parameters"] as JsonObject
        val captions = ((parameters["v4_prompt"] as JsonObject)["caption"] as JsonObject)["char_captions"] as JsonArray
        assertEquals("Ann, girl, red scarf", (captions[0] as JsonObject)["char_caption"]!!.jsonPrimitive.content)
        assertEquals("false", parameters["use_coords"]!!.jsonPrimitive.content)
        assertEquals(2, (parameters["characterPrompts"] as JsonArray).size)
        val old = ImageFormats.novelAiBody("nai-diffusion-3", block.scene, "", 832, 1216, 1, block.characters)
        assertTrue(old["input"]!!.jsonPrimitive.content.endsWith("Bo, boy, coat"))
    }
}
