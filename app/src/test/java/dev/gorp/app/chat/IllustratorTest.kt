package dev.gorp.app.chat

import dev.gorp.app.data.image.ImageApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IllustratorTest {
    private val style = Illustrator.Style()

    private fun args(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun stylesAreResolvable() {
        assertEquals(Illustrator.Style(), Illustrator.Styles.resolve(null))
        assertEquals(Illustrator.Style(), Illustrator.Styles.resolve("不存在的风格"))
        assertEquals("水彩", Illustrator.Styles.resolve("水彩").name)
        val mine = Illustrator.Style("水彩", "my watercolor")
        assertEquals("my watercolor", Illustrator.Styles.resolve("水彩", listOf(mine)).positive)
        assertEquals(1, Illustrator.Styles.all(listOf(mine)).count { it.name == "水彩" })
    }

    @Test fun markersAreTakenOutOfTheStory() {
        val (marks, story) = Illustrator.markers("她推开门。\n<image>少女在门口回头</image>\n\n\n风灌进来。")
        assertEquals(listOf("少女在门口回头"), marks)
        assertEquals("她推开门。\n\n风灌进来。", story)
    }

    @Test fun parsesShotArguments() {
        val shot = Illustrator.shot(
            args("""{"after": 2, "scene": "1girl, rain, night", "characters": "白鸟|silver hair, red eyes|hat|0.3,0.5\n|\n路明非|hoodie", "title": "回头"}"""),
            total = 3,
        )
        assertEquals(2, shot.after)
        assertEquals(2, shot.figures.size)
        assertEquals(0.3, shot.figures[0].x)
        assertEquals("hat", shot.figures[0].uc)
        assertEquals("hoodie", shot.figures[1].prompt)
        assertThrows(IllegalArgumentException::class.java) { Illustrator.shot(args("""{"after": 9, "scene": "x"}"""), total = 3) }
        assertThrows(IllegalArgumentException::class.java) { Illustrator.shot(args("""{"after": 1}"""), total = 3) }
    }

    @Test fun composeAdaptsToImageModel() {
        val shot = Illustrator.Shot(1, "2girls, doorway, night", listOf(Illustrator.Figure("白鸟", "black hair"), Illustrator.Figure("新人", "blonde, maid")))
        val library = mapOf("白鸟" to "silver hair, red eyes")

        val nai = Illustrator.compose(shot, style, ImageApi.NOVELAI, library)
        assertTrue(nai.positive.startsWith("masterpiece"))
        assertTrue(nai.positive.contains("2girls, doorway, night"))
        assertFalse(nai.positive.contains("silver hair"))
        assertFalse(nai.positive.contains("{{"))
        assertEquals(listOf("silver hair, red eyes", "blonde, maid"), nai.captions.map { it.prompt })
        assertEquals(mapOf("新人" to "blonde, maid"), nai.learned)

        val sd = Illustrator.compose(shot, style, ImageApi.SD_WEBUI, library)
        assertTrue(sd.positive.contains("silver hair, red eyes"))
        assertTrue(sd.captions.isEmpty())

        val natural = Illustrator.compose(shot.copy(scene = "Two girls stand in a doorway at night."), style, ImageApi.OPENAI, library)
        assertTrue(natural.positive.startsWith("Two girls"))
        assertFalse(natural.positive.contains("masterpiece"))
    }

    @Test fun weavesImagesAfterAnchoredParagraph() {
        val story = "她推开门。\n风灌进来，吹乱了她的银发。\n她回头看你。"
        val anchor = Illustrator.anchor(Illustrator.paragraphs(story)[1])
        val (pieces, loose) = Illustrator.weave(
            listOf(CardRegex.Segment.Text(story)),
            listOf(anchor to "图1", "找不到的锚点" to "图2"),
        )
        assertEquals(listOf("图2"), loose)
        assertEquals(3, pieces.size)
        assertEquals("她推开门。\n风灌进来，吹乱了她的银发。", ((pieces[0] as Illustrator.Piece.Part).segment as CardRegex.Segment.Text).text)
        assertEquals("图1", (pieces[1] as Illustrator.Piece.Picture).image)
        assertEquals("她回头看你。", ((pieces[2] as Illustrator.Piece.Part).segment as CardRegex.Segment.Text).text)
    }
}
