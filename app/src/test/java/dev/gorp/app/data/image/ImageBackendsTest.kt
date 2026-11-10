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

    @Test fun webuiBodyCarriesHiresVaeClipSkipAndAdetailer() {
        val tuning = ImageTuning(
            steps = 30, cfg = 6.0, sampler = "DPM++ 2M", scheduler = "karras", vae = "vae.pt", clipSkip = 2,
            hires = true, hiresScale = 2.0, hiresUpscaler = "R-ESRGAN 4x+", hiresSteps = 12, hiresDenoise = 0.4, adetailer = true,
        )
        val body = ImageFormats.webuiBody(ImageConfig(api = ImageApi.SD_WEBUI, model = "m", tuning = tuning), "1girl", "bad", 832, 1216, 7)
        assertEquals(JsonPrimitive(true), body["enable_hr"])
        assertEquals(JsonPrimitive(2.0), body["hr_scale"])
        assertEquals(JsonPrimitive("R-ESRGAN 4x+"), body["hr_upscaler"])
        assertEquals(JsonPrimitive(12), body["hr_second_pass_steps"])
        assertEquals(JsonPrimitive(0.4), body["denoising_strength"])
        assertEquals(JsonPrimitive("karras"), body["scheduler"])
        assertEquals(JsonPrimitive(7), body["seed"])
        val override = body["override_settings"] as JsonObject
        assertEquals(JsonPrimitive("m"), override["sd_model_checkpoint"])
        assertEquals(JsonPrimitive("vae.pt"), override["sd_vae"])
        assertEquals(JsonPrimitive(2), override["CLIP_stop_at_last_layers"])
        val adetailer = ((body["alwayson_scripts"] as JsonObject)["ADetailer"] as JsonObject)["args"] as JsonArray
        assertEquals(JsonPrimitive("face_yolov8n.pt"), ((adetailer[0] as JsonObject)["ad_model"]))
    }

    @Test fun webuiBodyLeavesOptionalFieldsOutByDefault() {
        val body = ImageFormats.webuiBody(ImageConfig(api = ImageApi.SD_WEBUI, model = "m"), "1girl", "bad", 1024, 1024, null)
        assertNull(body["enable_hr"])
        assertFalse(body.containsKey("alwayson_scripts"))
        assertFalse(body.containsKey("seed"))
        val override = body["override_settings"] as JsonObject
        assertFalse(override.containsKey("sd_vae"))
        assertFalse(override.containsKey("CLIP_stop_at_last_layers"))
    }

    @Test fun novelAiBodyCarriesRescaleAlphaAndReferences() {
        val tuning = ImageTuning(cfgRescale = 0.7, transparent = true)
        val refs = listOf(RefImage(byteArrayOf(1, 2, 3), 0.5, 0.9, false), RefImage(byteArrayOf(4), 0.6, 0.8, true))
        val body = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 1, emptyList(), tuning, refs)
        val parameters = body["parameters"] as JsonObject
        assertEquals(JsonPrimitive(0.7), parameters["cfg_rescale"])
        assertEquals(JsonPrimitive(true), parameters["straight_alpha"])
        // 角色参考和 vibe 不能同时用：有角色参考时只发它。
        assertNull(parameters["reference_image_multiple"])
        assertEquals(1, (parameters["director_reference_images"] as JsonArray).size)
        assertEquals(JsonPrimitive(0.8), (parameters["director_reference_information_extracted"] as JsonArray)[0])
        val vibesOnly = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 1, emptyList(), tuning, refs.filterNot { it.character })["parameters"] as JsonObject
        val vibes = vibesOnly["reference_image_multiple"] as JsonArray
        assertEquals(1, vibes.size)
        assertEquals(JsonPrimitive("AQID"), vibes[0])
        assertEquals(JsonPrimitive(0.5), (vibesOnly["reference_strength_multiple"] as JsonArray)[0])
    }

    @Test fun builtInWorkflowAppliesVaeClipSkipAndScheduler() {
        val graph = ImageFormats.workflow("", "1girl", "bad", 1024, 1024, 1, "m", ImageTuning(vae = "vae.pt", clipSkip = 2, scheduler = "karras"))
        fun inputs(node: String) = (graph[node] as JsonObject)["inputs"] as JsonObject
        assertEquals(JsonPrimitive("VAELoader"), (graph["120"] as JsonObject)["class_type"])
        assertEquals(JsonPrimitive("vae.pt"), inputs("120")["vae_name"])
        assertEquals(JsonArray(listOf(JsonPrimitive("120"), JsonPrimitive(0))), inputs("8")["vae"])
        assertEquals(JsonPrimitive("CLIPSetLastLayer"), (graph["121"] as JsonObject)["class_type"])
        assertEquals(JsonPrimitive(-2), inputs("121")["stop_at_clip_layer"])
        assertEquals(JsonArray(listOf(JsonPrimitive("121"), JsonPrimitive(0))), inputs("6")["clip"])
        assertEquals(JsonPrimitive("karras"), inputs("3")["scheduler"])
    }

    @Test fun novelAiFurryDatasetLeadsThePrompt() {
        val tuning = ImageTuning(furry = true, quality = false)
        val old = ImageFormats.novelAiBody("nai-diffusion-3", "1girl, smile", "", 832, 1216, 1, emptyList(), tuning)
        assertEquals("fur dataset, 1girl, smile", (old["input"] as JsonPrimitive).content)
        val v4 = ImageFormats.novelAiBody("nai-diffusion-4-5-full", "1girl", "", 832, 1216, 1, emptyList(), tuning)
        val caption = ((v4["parameters"] as JsonObject)["v4_prompt"] as JsonObject)["caption"] as JsonObject
        assertEquals("fur dataset, 1girl", (caption["base_caption"] as JsonPrimitive).content)
        val plain = ImageFormats.novelAiBody("nai-diffusion-3", "1girl", "", 832, 1216, 1, emptyList(), ImageTuning(quality = false))
        assertEquals("1girl", (plain["input"] as JsonPrimitive).content)
    }
}
