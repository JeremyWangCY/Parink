package dev.gorp.app.data.image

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

/** 插图大修第 2 批：vibe、角色 / 风格参考、图生图、局部重绘的请求体，参考图库。全部合成数据，不发网络请求。 */
class ImageEditTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun parameters(body: JsonObject) = body["parameters"] as JsonObject

    @Test fun img2imgAndInfillBodies() {
        val img = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 7, edit = ImageFormats.NaiEdit("AAAA", strength = 0.5, noise = 0.1))
        assertEquals("img2img", img["action"]!!.jsonPrimitive.content)
        assertEquals("nai-diffusion-4-5-full", img["model"]!!.jsonPrimitive.content)
        val p = parameters(img)
        assertEquals(JsonPrimitive("AAAA"), p["image"])
        assertEquals(0.5, p["strength"]!!.jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals(JsonPrimitive(7L), p["extra_noise_seed"])
        assertNull(p["mask"])

        val infill = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 7, edit = ImageFormats.NaiEdit("AAAA", "MMMM", strength = 1.5))
        assertEquals("infill", infill["action"]!!.jsonPrimitive.content)
        assertEquals("nai-diffusion-4-5-full-inpainting", infill["model"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive("MMMM"), parameters(infill)["mask"])
        assertEquals(JsonPrimitive(true), parameters(infill)["add_original_image"])
        assertEquals("强度封顶", 0.99, parameters(infill)["strength"]!!.jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals("nai-diffusion-3-inpainting", ImageFormats.naiInpaintModel("nai-diffusion-3-inpainting"))

        val plain = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 7)
        assertEquals("generate", plain["action"]!!.jsonPrimitive.content)
        assertNull(parameters(plain)["image"])
    }

    @Test fun vibesAreSentAndYieldToCharacterReference() {
        val vibes = listOf(ImageFormats.NaiVibe("V1", 1.0, 0.6), ImageFormats.NaiVibe("V2", 0.5, 0.3))
        val withVibes = parameters(ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 1, vibes = vibes))
        assertEquals(JsonArray(listOf(JsonPrimitive("V1"), JsonPrimitive("V2"))), withVibes["reference_image_multiple"])
        assertEquals(2, (withVibes["reference_strength_multiple"] as JsonArray).size)
        assertEquals(JsonPrimitive(true), withVibes["normalize_reference_strength_multiple"])
        val v3 = parameters(ImageFormats.novelAiBody("nai-diffusion-3", "1girl", "", 832, 1216, 1, vibes = vibes))
        assertNull("V3 不发 normalize", v3["normalize_reference_strength_multiple"])

        val ref = ImageFormats.NaiCharacterRef("C1", RefMode.STYLE, strength = 0.8, fidelity = 0.75)
        val both = parameters(ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 1, vibes = vibes, characterRefs = listOf(ref)))
        assertNull("有角色参考时不发 vibe", both["reference_image_multiple"])
        assertEquals(JsonArray(listOf(JsonPrimitive("C1"))), both["director_reference_images"])
        val caption = ((both["director_reference_descriptions"] as JsonArray)[0].jsonObject["caption"] as JsonObject)["base_caption"]
        assertEquals(JsonPrimitive("style"), caption)
        assertEquals(0.25, (both["director_reference_secondary_strength_values"] as JsonArray)[0].jsonPrimitive.content.toDouble(), 1e-9)
    }

    @Test fun encodeVibeAndCanvas() {
        val body = ImageFormats.encodeVibeBody("IMG", 1.4, "nai-diffusion-4-5-full")
        assertEquals("IMG", body["image"]!!.jsonPrimitive.content)
        assertEquals(1.0, body["information_extracted"]!!.jsonPrimitive.content.toDouble(), 1e-9)
        assertEquals(1024 to 1536, ImageFormats.characterCanvas(600, 900))
        assertEquals(1536 to 1024, ImageFormats.characterCanvas(1920, 1080))
        assertEquals(1472 to 1472, ImageFormats.characterCanvas(800, 820))
    }

    @Test fun webuiSwitchesToImg2img() {
        val (txt, _) = ImageFormats.webuiRequest("m", "p", "n", 1024, 1024, 1, ImageTuning())
        assertEquals("/sdapi/v1/txt2img", txt)
        val (path, body) = ImageFormats.webuiRequest("m", "p", "n", 832, 1216, null, ImageTuning(), image64 = "AAAA", mask64 = "MMMM", strength = 0.4)
        assertEquals("/sdapi/v1/img2img", path)
        assertEquals(JsonArray(listOf(JsonPrimitive("AAAA"))), body["init_images"])
        assertEquals(JsonPrimitive("MMMM"), body["mask"])
        assertEquals(0.4, body["denoising_strength"]!!.jsonPrimitive.content.toDouble(), 1e-9)
        assertNull(body["seed"])
    }

    @Test fun editSupportPerBackend() {
        assertTrue(ImageFormats.canImg2img(ImageApi.NOVELAI))
        assertFalse(ImageFormats.canImg2img(ImageApi.COMFYUI))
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

    @Test fun referenceStoreKeepsImagesAndVibeCache() {
        val root = tmp.newFolder("refs")
        val store = ImageReferences(root)
        val ref = store.put(byteArrayOf(9, 8, 7), " 参考 ")
        assertEquals("参考", ref.name)
        assertArrayEquals(byteArrayOf(9, 8, 7), store.bytes(ref.id))
        store.putVibe(ref.id, "nai-diffusion-4-5-full", 1.0, byteArrayOf(5))
        assertArrayEquals(byteArrayOf(5), store.vibe(ref.id, "nai-diffusion-4-5-full", 1.0))
        assertNull("换了提取强度要重新编码", store.vibe(ref.id, "nai-diffusion-4-5-full", 0.5))
        assertNull("换了模型要重新编码", store.vibe(ref.id, "nai-diffusion-4-full", 1.0))
        assertEquals(listOf(ref.id), ImageReferences(root).all.value.map { it.id })
        store.delete(ref.id)
        assertNull(store.bytes(ref.id))
        assertNull(store.vibe(ref.id, "nai-diffusion-4-5-full", 1.0))
        assertTrue(ImageReferences(root).all.value.isEmpty())
    }

    @Test fun referencesRoundTripInTuning() {
        val json = Json { ignoreUnknownKeys = true }
        val tuning = ImageTuning(vibes = listOf(VibeRef("a", 0.4, 0.8)), characterRefs = listOf(CharacterRef("b", RefMode.CHARACTER, fidelity = 0.5)))
        assertEquals(tuning, json.decodeFromString(ImageTuning.serializer(), json.encodeToString(ImageTuning.serializer(), tuning)))
    }
}
