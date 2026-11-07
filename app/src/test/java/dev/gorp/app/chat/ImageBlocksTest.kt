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

    /** 夹一个没写场景的块：配图侧会丢掉它，显示侧不能还给它留序号，否则后面的图全挂错块。 */
    @Test fun invalidBlocksDoNotShiftImageIndexes() {
        val text = listOf(
            "image###\nScene Composition: first;\n###",
            "image###\nCharacter 1 Prompt: no scene;\n###",
            "image###\nScene Composition: second;\n###",
        ).joinToString("\n")
        assertEquals(2, ImageBlocks.parse(text).size)
        assertEquals(
            listOf(CardRegex.Segment.Image(0, ""), CardRegex.Segment.Image(1, "")),
            ImageBlocks.split(text).filterIsInstance<CardRegex.Segment.Image>(),
        )
        assertTrue("没写场景的块原文不能凭空消失", ImageBlocks.split(text).filterIsInstance<CardRegex.Segment.Text>().any { "no scene" in it.text })
    }

    /** 配图侧和显示侧必须吃同一份文本：藏在 <think> 里的块不该被画出来却没地方挂。 */
    @Test fun hiddenThinkBlockDoesNotCreateAnOrphanImage() {
        val raw = "<think>image###\nScene Composition: 藏在思考里;\n###</think>她把伞递过来。"
        val shown = CardRegex.shown(raw)
        assertTrue(ImageBlocks.parse(shown).isEmpty())
        val segments = CardRegex.displaySegments(shown)
        assertTrue(segments.none { it is CardRegex.Segment.Image })
        assertEquals("配图数量要和显示占位一致", ImageBlocks.parse(shown).size, segments.count { it is CardRegex.Segment.Image })
    }

    /** HTML 面板把正文切成好几段时，图片序号要跨段累计，不能每段都从 0 开始。 */
    @Test fun imageIndexesContinueAcrossHtmlPanels() {
        fun block(scene: String) = "image###\nScene Composition: $scene;\n###"
        val raw = block("first") + "\n```html\n<div>状态栏</div>\n```\n" + block("second")
        val shown = CardRegex.shown(raw)
        val segments = CardRegex.displaySegments(shown)
        assertEquals(listOf(0, 1), segments.filterIsInstance<CardRegex.Segment.Image>().map { it.index })
        assertEquals(2, ImageBlocks.parse(shown).size)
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
