package dev.gorp.app.chat

import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.PromptFamily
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
        assertEquals(Illustrator.Styles.builtIn.first(), Illustrator.Styles.resolve(null))
        assertEquals(Illustrator.Styles.builtIn.first(), Illustrator.Styles.resolve("不存在的风格"))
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

        val nai = Illustrator.compose(shot, style, ImageApi.NOVELAI)
        assertFalse(nai.positive.contains("masterpiece"))
        assertTrue(nai.positive.contains("2girls, doorway, night"))
        assertFalse(nai.positive.contains("black hair"))
        assertFalse(nai.positive.contains("{{"))
        assertEquals(listOf("black hair", "blonde, maid"), nai.captions.map { it.prompt })

        val sd = Illustrator.compose(shot, style, ImageApi.SD_WEBUI)
        assertTrue(sd.positive.contains("black hair"))
        assertTrue(sd.captions.isEmpty())

        val natural = Illustrator.compose(shot.copy(scene = "Two girls stand in a doorway at night."), style, ImageApi.OPENAI)
        assertTrue(natural.positive.startsWith("An image in this style: illustration"))
        assertTrue(natural.positive.contains("Two girls stand in a doorway at night."))
        assertFalse(natural.positive.contains("masterpiece"))
        assertFalse(natural.positive.contains("{{"))
    }

    @Test fun stylesHaveAVariantPerFamily() {
        val tags = Illustrator.Style("测试", "masterpiece, best quality, ink sketch, {{characters}}, {{action}}", "lowres")
        assertEquals("ink sketch, {{characters}}, {{action}}", tags.variant(PromptFamily.NOVELAI).positive)
        assertEquals("An image in this style: ink sketch. {{scene}} {{characters}}", tags.variant(PromptFamily.NATURAL).positive)
        assertEquals(Illustrator.Style.NATURAL_NEGATIVE, tags.variant(PromptFamily.NATURAL).negative)

        val mine = tags.withVariant(PromptFamily.NATURAL, Illustrator.Variant("A rough ink sketch. {{scene}}", "color"))
        assertEquals("A rough ink sketch. {{scene}}", mine.variant(PromptFamily.NATURAL).positive)
        assertEquals("lowres", mine.withVariant(PromptFamily.TAGS, Illustrator.Variant("x", "lowres")).negative)
        Illustrator.Styles.builtIn.forEach { built ->
            PromptFamily.entries.forEach { family -> assertTrue(built.name, built.variant(family).positive.isNotBlank()) }
        }
    }

    @Test fun naturalComposeUsesTheStyleSentenceAndNamesPeople() {
        val sketch = Illustrator.Style("测试", variants = mapOf(PromptFamily.NATURAL.name to Illustrator.Variant("A rough ink sketch. {{scene}} {{characters}}", "color")))
        val shot = Illustrator.Shot(1, "A girl waits at a bus stop in the rain.", listOf(Illustrator.Figure("甲", "short black hair, yellow raincoat")))
        val composed = Illustrator.compose(shot, sketch, ImageApi.GEMINI)
        assertEquals("A rough ink sketch. A girl waits at a bus stop in the rain. 甲: short black hair, yellow raincoat.", composed.positive)
        assertEquals("color", composed.negative)
        assertTrue(composed.captions.isEmpty())
    }

    @Test fun guideDiffersPerFamily() {
        assertTrue(Illustrator.guide(ImageApi.NOVELAI).contains("source#"))
        assertTrue(Illustrator.guide(ImageApi.SD_WEBUI).contains("<lora:"))
        assertTrue(Illustrator.guide(ImageApi.COMFYUI).contains("ComfyUI："))
        assertFalse(Illustrator.guide(ImageApi.OPENAI).contains("danbooru"))
        assertTrue(Illustrator.guide(ImageApi.GEMINI).contains("Gemini："))
        assertTrue(Illustrator.rewriteTask("x", ImageApi.OPENAI, "blocked").contains("【原提示词】\nx"))
    }

    @Test fun composePutsTheSceneBetweenPrefixAndSuffix() {
        val style = Illustrator.Style("测试", "masterpiece, ink sketch", suffix = "paper texture")
        val shot = Illustrator.Shot(1, "2girls, doorway, night", listOf(Illustrator.Figure("甲", "black hair")))
        assertEquals(
            "masterpiece, ink sketch, black hair, 2girls, doorway, night, paper texture",
            Illustrator.compose(shot, style, ImageApi.SD_WEBUI).positive,
        )
        val natural = Illustrator.Style(
            "测试", "x", suffix = "y",
            variants = mapOf(PromptFamily.NATURAL.name to Illustrator.Variant("An ink sketch.", Illustrator.Style.NATURAL_NEGATIVE, "Soft paper texture.")),
        )
        assertEquals(
            "An ink sketch. A girl waits. 甲: black hair. Soft paper texture.",
            Illustrator.compose(shot.copy(scene = "A girl waits."), natural, ImageApi.GEMINI).positive,
        )
    }

    /** 自己排过版（写了占位符）的模板不再自动补画面，前置和后置之间只剩玩家写的位置。 */
    @Test fun placeholderKeepsThePlayersOwnLayout() {
        val style = Illustrator.Style("测试", "{{characters}}, ink sketch, {{scene}}", suffix = "paper texture")
        val shot = Illustrator.Shot(1, "2girls, doorway", listOf(Illustrator.Figure("甲", "black hair")))
        assertEquals(
            "black hair, ink sketch, 2girls, doorway, paper texture",
            Illustrator.compose(shot, style, ImageApi.SD_WEBUI).positive,
        )
    }

    /** 预设绑了生图模型就记在字段上，卡片设置只选预设。 */
    @Test fun presetCanPinAnImageModel() {
        val style = Illustrator.Style("我的", "masterpiece", configId = "img-1")
        val saved = kotlinx.serialization.json.Json.encodeToString(Illustrator.Style.serializer(), style)
        assertEquals("img-1", kotlinx.serialization.json.Json.decodeFromString(Illustrator.Style.serializer(), saved).configId)
        // 老文件里没有这个字段，读出来是 null（跟随默认）。
        assertEquals(null, kotlinx.serialization.json.Json.decodeFromString(Illustrator.Style.serializer(), """{"name":"旧"}""").configId)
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

    @Test fun composeAppliesReplaceRulesAndCleaning() {
        val styled = Illustrator.Style(replace = "rooftop => rooftop, night", clean = true)
        val composed = Illustrator.compose(Illustrator.Shot(1, "1girl, rooftop, rooftop, smile, ,"), styled, ImageApi.SD_WEBUI)
        assertTrue(composed.positive.contains("rooftop, night"))
        assertFalse(composed.positive.contains("rooftop, rooftop"))
        assertFalse(composed.positive.contains(", ,"))
    }

    @Test fun composeKeepsBracedTagsWhenCleaning() {
        val styled = Illustrator.Style(clean = true)
        val composed = Illustrator.compose(Illustrator.Shot(1, "{smile}, 1.2::red eyes::, smile"), styled, ImageApi.NOVELAI)
        // 带花括号 / :: 的写法整条不动，只把重复的那条去掉。
        assertTrue(composed.positive.contains("{smile}"))
        assertTrue(composed.positive.contains("1.2::red eyes::"))
    }

    @Test fun agentTaskFallsBackToBuiltInPickWhenNoSkillIsOn() {
        val task = Illustrator.agentTask("卡", "设定", listOf("正文"), "玩家", ImageApi.SD_WEBUI, Illustrator.Style(shots = 3))
        assertTrue(task.contains("1~3 个瞬间"))
        assertFalse(task.contains("【插图 Skill】"))
        assertFalse(task.contains("【本卡指引】"))
    }

    @Test fun agentTaskCarriesImageStageSkillsAndGuide() {
        val skill = dev.gorp.app.data.story.StagePresets.Entry("合成镜头", body = "最多 {{count}} 张，只画关键帧。")
        val task = Illustrator.agentTask(
            "卡", "设定", listOf("正文"), "玩家", ImageApi.SD_WEBUI, Illustrator.Style(shots = 4),
            entries = listOf(skill), guidance = "本卡主角总是戴红围巾。",
        )
        assertTrue(task.contains("【插图 Skill】"))
        assertTrue(task.contains("【合成镜头】\n最多 4 张，只画关键帧。"))
        assertTrue(task.contains("【本卡指引】\n本卡主角总是戴红围巾。"))
        // 挑镜头交给 Skill：内置默认那句不再出现。
        assertFalse(task.contains("1~4 个瞬间"))
        // draw_image 的参数说明（after / characters）始终在。
        assertTrue(task.contains("after 是图插在第几段之后"))
    }

    @Test fun backendSpecificSkillOnlyAppliesToItsBackend() {
        val nai = dev.gorp.app.data.story.StagePresets.Entry("NAI V5 提示词", body = "合成NAI写法")
        val named = dev.gorp.app.data.story.StagePresets.Entry("我的 nai 分镜", body = "合成改名写法")
        val onNai = Illustrator.agentTask("卡", "设定", listOf("正文"), "玩家", ImageApi.NOVELAI, Illustrator.Style(), entries = listOf(nai, named))
        assertTrue(onNai.contains("合成NAI写法") && onNai.contains("合成改名写法"))
        for (api in listOf(ImageApi.SD_WEBUI, ImageApi.COMFYUI, ImageApi.OPENAI, ImageApi.GEMINI)) {
            val task = Illustrator.agentTask("卡", "设定", listOf("正文"), "玩家", api, Illustrator.Style(), entries = listOf(nai, named))
            assertFalse(task.contains("合成NAI写法"))
            assertFalse(task.contains("合成改名写法"))
            // 全被过滤掉就回到内置默认。
            assertTrue(task.contains("个瞬间"))
        }
    }

    @Test fun legacyStoryboardFieldIsNoLongerReadByTheTask() {
        @Suppress("DEPRECATION")
        val task = Illustrator.agentTask("卡", "设定", listOf("正文"), "玩家", ImageApi.SD_WEBUI, Illustrator.Style(shots = 2, storyboard = "老分镜指令独一无二"))
        assertFalse(task.contains("老分镜指令独一无二"))
    }
}
