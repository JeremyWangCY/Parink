package dev.gorp.app.data.image

import dev.gorp.app.chat.Illustrator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/**
 * 从 claude/image-overhaul 移植过来的修复和能力：种子范围、NAI 代际 / 噪点表 / 分角色、角色参考的模式和保真度、
 * 图生图和局部重绘、参考图库、插图索引的原子写和加锁。全部合成数据，不发网络请求。
 */
class ImagePortTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun parameters(body: JsonObject) = body["parameters"] as JsonObject

    @Test fun seedsStayInNovelAiRange() {
        val random = Random(42)
        repeat(2000) { assertTrue(ImageOptions.seed(random) in 0..ImageOptions.MAX_SEED) }
    }

    @Test fun naiGenerationDrivesQualityAndNoise() {
        assertEquals(ImageOptions.NaiGen.V3, ImageOptions.naiGen("nai-diffusion-furry-3"))
        assertEquals(ImageOptions.NaiGen.V45, ImageOptions.naiGen("nai-diffusion-4-5-curated"))
        assertEquals(ImageOptions.NaiGen.V5, ImageOptions.naiGen("nai-diffusion-5-full"))
        // Furry V3 原来落到 V4.5 的质量词。
        assertEquals("best quality, amazing quality, very aesthetic, absurdres", ImageFormats.naiQuality("nai-diffusion-furry-3"))

        assertEquals(JsonPrimitive("karras"), parameters(ImageFormats.novelAiBody("nai-diffusion-3", "1girl", "", 832, 1216, 1))["noise_schedule"])
        val chosen = parameters(ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 1, tuning = ImageTuning(noise = "exponential")))
        assertEquals(JsonPrimitive("exponential"), chosen["noise_schedule"])
        val v5 = parameters(ImageFormats.novelAiBody("nai-diffusion-5-full", "1girl", "", 832, 1216, 1, tuning = ImageTuning(noise = "native")))
        assertEquals(JsonPrimitive("native"), v5["noise_schedule"])
        assertNull(ImageOptions.naiNoise("nai-diffusion-5-full", ""))
        assertFalse(ImageOptions.naiCostsAnlas("832x1216"))
        assertTrue(ImageOptions.naiCostsAnlas("1024x1536"))
    }

    @Test fun characterColumnsCanBeTurnedOff() {
        val people = listOf(Caption("girl, silver hair", "crying", 0.3, 0.5), Caption("boy, black hair", "", 0.7, 0.5))
        val tuning = ImageTuning(quality = false, uc = NaiUc.NONE, characters = false)
        val body = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "2people, rooftop", "hat", 832, 1216, 1, people, tuning)
        assertEquals("2people, rooftop, girl, silver hair, boy, black hair", body["input"]!!.jsonPrimitive.content)
        assertEquals("hat, crying", parameters(body)["negative_prompt"]!!.jsonPrimitive.content)
        assertEquals(0, (parameters(body)["characterPrompts"] as JsonArray).size)
        assertEquals(JsonPrimitive(false), parameters(body)["use_coords"])
    }

    @Test fun characterReferenceUsesModeAndFidelity() {
        val refs = listOf(
            RefImage(byteArrayOf(1), 0.9, 1.0, character = true, mode = RefMode.STYLE, fidelity = 0.75),
            RefImage(byteArrayOf(2), 0.5, 1.0, character = true),
        )
        val p = parameters(ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 1, refs = refs))
        assertEquals("只发第一张", 1, (p["director_reference_images"] as JsonArray).size)
        val caption = ((p["director_reference_descriptions"] as JsonArray)[0].jsonObject["caption"] as JsonObject)["base_caption"]
        assertEquals(JsonPrimitive("style"), caption)
        assertEquals(0.25, (p["director_reference_secondary_strength_values"] as JsonArray)[0].jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals(1024 to 1536, ImageFormats.characterCanvas(600, 900))
        assertEquals(1536 to 1024, ImageFormats.characterCanvas(1920, 1080))
        assertEquals(1472 to 1472, ImageFormats.characterCanvas(800, 820))
    }

    @Test fun img2imgAndInfillBodies() {
        val img = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 7, edit = ImageFormats.NaiEdit("AAAA", strength = 0.5))
        assertEquals("img2img", img["action"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive("AAAA"), parameters(img)["image"])
        assertEquals(JsonPrimitive(7L), parameters(img)["extra_noise_seed"])
        val infill = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 7, edit = ImageFormats.NaiEdit("AAAA", "MMMM", strength = 1.5))
        assertEquals("infill", infill["action"]!!.jsonPrimitive.content)
        assertEquals("nai-diffusion-4-5-full-inpainting", infill["model"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive("MMMM"), parameters(infill)["mask"])
        assertEquals(0.99, parameters(infill)["strength"]!!.jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals("generate", ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 7)["action"]!!.jsonPrimitive.content)

        val config = ImageConfig(api = ImageApi.SD_WEBUI, model = "m")
        val whole = ImageFormats.webuiEditBody(config, "p", "n", 832, 1216, null, "AAAA", null, 0.4)
        assertEquals(JsonArray(listOf(JsonPrimitive("AAAA"))), whole["init_images"])
        assertNull("整张图生图不带遮罩", whole["mask"])
        assertEquals(0.4, whole["denoising_strength"]!!.jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals(JsonPrimitive("MMMM"), ImageFormats.webuiEditBody(config, "p", "n", 832, 1216, 1, "AAAA", "MMMM", 0.4)["mask"])

        val vibe = ImageFormats.encodeVibeBody("IMG", 1.4, "nai-diffusion-4-5-full")
        assertEquals(1.0, vibe["information_extracted"]!!.jsonPrimitive.content.toDouble(), 1e-9)
    }

    @Test fun editSupportPerBackend() {
        assertTrue(ImageFormats.canImg2img(ImageApi.NOVELAI))
        assertTrue(ImageFormats.canImg2img(ImageApi.GEMINI))
        assertFalse(ImageFormats.canImg2img(ImageApi.COMFYUI))
        assertTrue(ImageFormats.canInpaint(ImageApi.NOVELAI, "nai-diffusion-4-5-full"))
        assertTrue(ImageFormats.canInpaint(ImageApi.OPENAI, "gpt-image-1"))
        assertFalse(ImageFormats.canInpaint(ImageApi.OPENAI, "dall-e-3"))
        assertFalse(ImageFormats.canInpaint(ImageApi.GEMINI, "gemini-2.5-flash-image"))
    }

    @Test fun readsImageDimensionsFromHeaders() {
        // 合成的文件头：只够读宽高，不是完整图片。
        val png = ByteArray(24).also {
            byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()).copyInto(it)
            byteArrayOf(0, 0, 0x03, 0x40, 0, 0, 0x04, 0xC0.toByte()).copyInto(it, 16)
        }
        assertEquals(832 to 1216, ImageFormats.dimensions(png))
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE0.toByte(), 0, 4, 0, 0,
            0xFF.toByte(), 0xC0.toByte(), 0, 11, 8, 0x04, 0xC0.toByte(), 0x03, 0x40, 3, 0, 0, 0,
        )
        assertEquals(832 to 1216, ImageFormats.dimensions(jpeg))
        val webp = ByteArray(30).also {
            "RIFF".toByteArray().copyInto(it)
            "WEBPVP8X".toByteArray().copyInto(it, 8)
            byteArrayOf(0x3F, 0x03, 0, 0xBF.toByte(), 0x04, 0).copyInto(it, 24)
        }
        assertEquals(832 to 1216, ImageFormats.dimensions(webp))
        assertNull(ImageFormats.dimensions(byteArrayOf(1, 2, 3)))
    }

    @Test fun referenceLibraryKeepsImagesAndCachesVibesByContent() {
        val root = tmp.newFolder("refs")
        val library = ImageReferences(root)
        val item = library.put(byteArrayOf(9, 8, 7), " 参考 ")
        assertEquals("参考", item.name)
        assertArrayEquals(byteArrayOf(9, 8, 7), library.bytes(item.id))
        library.putVibe(byteArrayOf(9, 8, 7), "nai-diffusion-4-5-full", 1.0, byteArrayOf(5))
        assertArrayEquals("同一张图换个地方引用也命中", byteArrayOf(5), library.vibe(byteArrayOf(9, 8, 7), "nai-diffusion-4-5-full", 1.0))
        assertNull("换了提取强度要重新编码", library.vibe(byteArrayOf(9, 8, 7), "nai-diffusion-4-5-full", 0.5))
        assertNull("换了模型要重新编码", library.vibe(byteArrayOf(9, 8, 7), "nai-diffusion-4-full", 1.0))
        assertNull("换了图要重新编码", library.vibe(byteArrayOf(1), "nai-diffusion-4-5-full", 1.0))
        assertEquals(listOf(item.id), ImageReferences(root).all.value.map { it.id })
        library.delete(item.id)
        assertNull(library.bytes(item.id))
        assertTrue(ImageReferences(root).all.value.isEmpty())
    }

    @Test fun presetCarriesNewFieldsAndOldDataStillReads() {
        val json = Json { ignoreUnknownKeys = true }
        val style = Illustrator.Style(
            name = "合成", naiModel = "nai-diffusion-5-full", noise = "karras", characters = false,
            refs = listOf(Ref(path = "/x.png", id = "abc", character = true, mode = RefMode.CHARACTER, fidelity = 0.5)),
        )
        assertEquals(style, json.decodeFromString(Illustrator.Style.serializer(), json.encodeToString(Illustrator.Style.serializer(), style)))
        val old = json.decodeFromString(Ref.serializer(), """{"path":"/old.png","strength":0.4}""")
        assertEquals("", old.id)
        assertEquals(RefMode.BOTH, old.mode)
        assertEquals(1.0, old.fidelity, 1e-9)
    }

    private fun rec(slot: Int) = Record(id = "", prompt = "合成$slot", floor = 1, slot = slot, createdAt = 1000L + slot, messageId = 5L, slotId = "s$slot")

    @Test fun brokenIndexIsKeptAsideInsteadOfWiped() {
        val root = tmp.newFolder("img")
        val store = Illustrations(root)
        store.hold("c", rec(0))
        File(root, "c/index.json").writeText("[{\"id\":\"half")
        assertTrue(store.list("c").isEmpty())
        assertTrue("坏索引留着", File(root, "c").listFiles()!!.any { it.name.startsWith("index.broken-") })
        store.hold("c", rec(1))
        assertEquals(1, store.list("c").size)
    }

    @Test fun concurrentWritesDoNotLoseRecords() {
        val store = Illustrations(tmp.newFolder("img"))
        val held = (0 until 16).map { store.hold("c", rec(it)) }
        val threads = held.map { record -> Thread { store.fill("c", record.id, byteArrayOf(1)) } }
        threads.forEach(Thread::start)
        threads.forEach(Thread::join)
        val all = store.list("c")
        assertEquals(16, all.size)
        assertTrue("每张都画好了，没有被后写的盖回占位", all.all { it.done })
    }
}
