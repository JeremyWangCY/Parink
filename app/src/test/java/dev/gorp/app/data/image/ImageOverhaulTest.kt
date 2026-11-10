package dev.gorp.app.data.image

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** 插图大修第 1 批：NAI 完整参数、按工具的选项、种子范围、插图索引的原子写和加锁。全部合成数据。 */
class ImageOverhaulTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun parameters(body: JsonObject) = body["parameters"] as JsonObject

    @Test fun naiGenerationsAreDetected() {
        assertEquals(ImageOptions.NaiGen.V3, ImageOptions.naiGen("nai-diffusion-3"))
        assertEquals(ImageOptions.NaiGen.V3, ImageOptions.naiGen("nai-diffusion-furry-3"))
        assertEquals(ImageOptions.NaiGen.V4, ImageOptions.naiGen("nai-diffusion-4-curated-preview"))
        assertEquals(ImageOptions.NaiGen.V45, ImageOptions.naiGen("nai-diffusion-4-5-full"))
        assertEquals(ImageOptions.NaiGen.V5, ImageOptions.naiGen("nai-diffusion-5-full"))
        // Furry V3 原来落到 V4.5 的质量词。
        assertEquals("best quality, amazing quality, very aesthetic, absurdres", ImageFormats.naiQuality("nai-diffusion-furry-3"))
    }

    @Test fun noiseScheduleAndRescaleFollowSettings() {
        val v3 = parameters(ImageFormats.novelAiBody("nai-diffusion-3", "1girl", "", 832, 1216, 1))
        assertEquals(JsonPrimitive("karras"), v3["noise_schedule"])
        val chosen = parameters(ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 1, tuning = ImageTuning(noise = "exponential", cfgRescale = 0.4)))
        assertEquals(JsonPrimitive("exponential"), chosen["noise_schedule"])
        assertEquals(0.4, chosen["cfg_rescale"]!!.jsonPrimitive.content.toDouble(), 1e-9)
        val v5 = parameters(ImageFormats.novelAiBody("nai-diffusion-5-full", "1girl", "", 832, 1216, 1, tuning = ImageTuning(noise = "native", cfgRescale = 3.0)))
        assertEquals(JsonPrimitive("native"), v5["noise_schedule"])
        assertEquals("rescale 封顶 1", 1.0, v5["cfg_rescale"]!!.jsonPrimitive.content.toDouble(), 1e-9)
    }

    @Test fun characterColumnsCanBeTurnedOff() {
        val people = listOf(Caption("girl, silver hair", "crying", 0.3, 0.5), Caption("boy, black hair", "", 0.7, 0.5))
        val split = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "2people, rooftop", "hat", 832, 1216, 1, people, ImageTuning(quality = false, uc = NaiUc.NONE))
        assertEquals("2people, rooftop", split["input"]!!.jsonPrimitive.content)
        assertEquals(2, (parameters(split)["characterPrompts"] as JsonArray).size)

        val merged = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "2people, rooftop", "hat", 832, 1216, 1, people, ImageTuning(quality = false, uc = NaiUc.NONE, characters = false))
        assertEquals("2people, rooftop, girl, silver hair, boy, black hair", merged["input"]!!.jsonPrimitive.content)
        assertEquals("hat, crying", parameters(merged)["negative_prompt"]!!.jsonPrimitive.content)
        assertEquals(0, (parameters(merged)["characterPrompts"] as JsonArray).size)
        assertEquals(JsonPrimitive(false), parameters(merged)["use_coords"])
    }

    @Test fun seedsStayInNovelAiRange() {
        val random = Random(42)
        repeat(2000) { assertTrue(ImageOptions.seed(random) in 0..ImageOptions.MAX_SEED) }
    }

    @Test fun optionsFollowTheTool() {
        assertEquals(listOf("1024x1024"), ImageOptions.sizes(ImageApi.OPENAI, "dall-e-2").map { it.value })
        assertEquals(listOf("", "hd"), ImageOptions.grades(ImageApi.OPENAI, "dall-e-3").map { it.value })
        assertTrue(ImageOptions.grades(ImageApi.NOVELAI, "nai-diffusion-4-5-full").isEmpty())
        assertTrue(ImageOptions.grades(ImageApi.OPENAI, "some-proxy-model").isEmpty())
        assertFalse(ImageOptions.naiCostsAnlas("832x1216"))
        assertTrue(ImageOptions.naiCostsAnlas("1024x1536"))
        assertNull(ImageOptions.naiNoise("nai-diffusion-5-full", ""))
    }

    @Test fun tuningRoundTripsAndToleratesMissingFields() {
        val json = Json { ignoreUnknownKeys = true }
        val tuning = ImageTuning(steps = 30, noise = "karras", cfgRescale = 0.2, characters = false, grade = "hd", uc = NaiUc.LIGHT)
        val text = json.encodeToString(ImageTuning.serializer(), tuning)
        assertEquals(tuning, json.decodeFromString(ImageTuning.serializer(), text))
        // 旧数据只有几个字段、还可能带不认识的字段：其余用默认值。
        val old = json.decodeFromString(ImageTuning.serializer(), """{"steps":20,"future":1}""")
        assertEquals(20, old.steps)
        assertTrue(old.characters)
        assertEquals(NovelAi.DEFAULT_INTERVAL, old.interval)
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
        assertFalse(File(tmp.root, "img/c/index.json.tmp").exists())
    }
}
