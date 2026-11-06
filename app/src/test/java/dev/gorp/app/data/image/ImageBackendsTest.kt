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
import org.junit.Test

class ImageBackendsTest {
    @Test fun openAiSizesSnapToOfficialOptions() {
        assertEquals("1024x1536", ImageFormats.openAiSize("gpt-image-1", "832x1216"))
        assertEquals("1792x1024", ImageFormats.openAiSize("dall-e-3", "1216x832"))
        assertEquals("1024x1024", ImageFormats.openAiSize("dall-e-2", "832x1216"))
        assertEquals("832x1216", ImageFormats.openAiSize("some-other-model", "832x1216"))
        assertFalse(ImageFormats.openAiWantsFormat("gpt-image-1"))
        assertTrue(ImageFormats.openAiWantsFormat("dall-e-3"))
    }

    @Test fun geminiAspectIsNearestRatio() {
        assertEquals("2:3", ImageFormats.geminiAspect("832x1216"))
        assertEquals("1:1", ImageFormats.geminiAspect("1024x1024"))
        assertEquals("16:9", ImageFormats.geminiAspect("1344x768"))
    }

    @Test fun recognisesContentRefusals() {
        assertTrue(ImageFormats.openAiRefused(400, """{"error":{"code":"moderation_blocked","message":"x"}}"""))
        assertFalse(ImageFormats.openAiRefused(400, """{"error":{"message":"invalid size"}}"""))
        assertFalse(ImageFormats.openAiRefused(500, "content_policy_violation"))
        assertEquals("SAFETY", ImageFormats.geminiRefusal(Json.parseToJsonElement("""{"promptFeedback":{"blockReason":"SAFETY"}}""")))
        assertEquals("IMAGE_SAFETY", ImageFormats.geminiRefusal(Json.parseToJsonElement("""{"candidates":[{"finishReason":"IMAGE_SAFETY"}]}""")))
        assertNull(ImageFormats.geminiRefusal(Json.parseToJsonElement("""{"candidates":[{"finishReason":"STOP"}]}""")))
    }

    @Test fun novelAiAddsQualityAndUcByVersion() {
        val body = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl, rooftop", "hat", 832, 1216, 1)
        val parameters = body["parameters"] as JsonObject
        assertEquals("1girl, rooftop, very aesthetic, masterpiece, no text", body["input"]!!.jsonPrimitive.content)
        val negative = parameters["negative_prompt"]!!.jsonPrimitive.content
        assertTrue(negative.startsWith("lowres"))
        assertTrue(negative.endsWith(", hat"))
        assertEquals(JsonPrimitive(3), parameters["params_version"])
        assertEquals(JsonPrimitive("karras"), parameters["noise_schedule"])
        assertEquals(JsonPrimitive(28), parameters["steps"])
        assertEquals(JsonPrimitive(0), parameters["ucPreset"])

        val v3 = ImageFormats.novelAiBody("nai-diffusion-3", "1girl", "", 1024, 1024, 1)
        assertTrue(v3["input"]!!.jsonPrimitive.content.endsWith("best quality, amazing quality, very aesthetic, absurdres"))
    }

    @Test fun novelAiTuningIsHonoured() {
        val tuning = ImageTuning(steps = 80, cfg = 6.5, sampler = "k_dpmpp_2m", quality = false, uc = NaiUc.NONE)
        val body = ImageFormats.novelAiBody("nai-diffusion-5-full", "1girl, rooftop", "hat", 830, 1216, 1, tuning = tuning)
        val parameters = body["parameters"] as JsonObject
        assertEquals("1girl, rooftop", body["input"]!!.jsonPrimitive.content)
        assertEquals("hat", parameters["negative_prompt"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(4), parameters["params_version"])
        assertNull(parameters["noise_schedule"])
        assertEquals(JsonPrimitive(50), parameters["steps"])
        assertEquals(JsonPrimitive(6.5), parameters["scale"])
        assertEquals(JsonPrimitive("k_dpmpp_2m"), parameters["sampler"])
        assertEquals(JsonPrimitive(768), parameters["width"])
        assertEquals(JsonPrimitive(3), parameters["ucPreset"])
    }

    @Test fun builtInComfyWorkflowChainsLoras() {
        val graph = ImageFormats.workflow("", "<lora:detail:0.6>, 1girl", "bad", 1024, 1024, 1, "m", ImageTuning(steps = 20, cfg = 5.5, sampler = "dpmpp_2m"))
        fun inputs(node: String) = (graph[node] as JsonObject)["inputs"] as JsonObject
        assertEquals(JsonPrimitive("1girl"), inputs("6")["text"])
        assertEquals(JsonPrimitive("LoraLoader"), (graph["100"] as JsonObject)["class_type"])
        assertEquals(JsonPrimitive("detail.safetensors"), inputs("100")["lora_name"])
        assertEquals(JsonPrimitive(0.6), inputs("100")["strength_model"])
        assertEquals(JsonArray(listOf(JsonPrimitive("4"), JsonPrimitive(1))), inputs("100")["clip"])
        assertEquals(JsonArray(listOf(JsonPrimitive("100"), JsonPrimitive(1))), inputs("6")["clip"])
        assertEquals(JsonArray(listOf(JsonPrimitive("100"), JsonPrimitive(1))), inputs("7")["clip"])
        assertEquals(JsonArray(listOf(JsonPrimitive("100"), JsonPrimitive(0))), inputs("3")["model"])
        assertEquals(JsonPrimitive(20), inputs("3")["steps"])
        assertEquals(JsonPrimitive(5.5), inputs("3")["cfg"])
        assertEquals(JsonPrimitive("dpmpp_2m"), inputs("3")["sampler_name"])
    }

    @Test fun customComfyWorkflowKeepsLoraTextAndDefaults() {
        val graph = ImageFormats.workflow("""{"1":{"inputs":{"text":"%prompt%","steps":"%steps%"}}}""", "<lora:a:1>, x", "", 512, 512, 1, "m")
        val inputs = (graph["1"] as JsonObject)["inputs"] as JsonObject
        assertEquals(JsonPrimitive("<lora:a:1>, x"), inputs["text"])
        assertEquals(JsonPrimitive(28), inputs["steps"])
    }

    @Test fun naturalBackendsFoldNegativesIntoAvoid() {
        val adapted = ImageClient.adapt(ImageApi.OPENAI, "A girl on a rooftop.", "(text:1.2), watermark", listOf(Caption("She has {silver} hair.", "hat")))
        assertEquals("A girl on a rooftop. She has silver hair.\nAvoid: text, watermark, hat.", adapted.flat)
        assertEquals("", adapted.negative)
        assertTrue(adapted.characters.isEmpty())

        val nai = ImageClient.adapt(ImageApi.NOVELAI, "1girl, (smile:1.2)", "bad", listOf(Caption("girl, <lora:x:1>, red eyes")))
        assertEquals("1girl, 1.2::smile::", nai.prompt)
        assertEquals("girl, red eyes", nai.characters.single().prompt)
        assertEquals("bad", nai.negative)
    }
}
