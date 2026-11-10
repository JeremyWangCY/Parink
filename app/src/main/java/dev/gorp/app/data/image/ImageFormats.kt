package dev.gorp.app.data.image

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.math.ln
import java.util.zip.ZipInputStream

/** 各家插图接口的请求体和返回解析，不碰网络，方便单测。 */
object ImageFormats {
    data class ComfyFile(val name: String, val subfolder: String, val type: String)

    fun size(text: String): Pair<Int, Int> {
        val parts = text.split('x', 'X', '*').mapNotNull { it.trim().toIntOrNull() }
        return (parts.getOrNull(0) ?: 1024) to (parts.getOrNull(1) ?: parts.getOrNull(0) ?: 1024)
    }

    /**
     * 把占位符换进工作流。字符串里的占位符按 JSON 转义；整个值就是 %width% 这类时换成数字。
     * 内置流程会把提示词里的 `<lora:名字:权重>` 拆出来，串成 LoraLoader 节点（CLIPTextEncode 不认这种写法）；
     * 自己的工作流原样收到带 LoRA 写法的 %prompt%（用认这种写法的提示词节点时直接生效）。
     * [tuning] 的步数、CFG、采样器、调度器给内置流程用，自己的工作流可以用 %steps% %cfg% %sampler% %scheduler% 占位；
     * 内置流程另外按 [ImageTuning.vae] / [ImageTuning.clipSkip] 插 VAELoader 和 CLIPSetLastLayer 节点。
     */
    fun workflow(template: String, prompt: String, negative: String, width: Int, height: Int, seed: Long, model: String, tuning: ImageTuning = ImageTuning()): JsonObject {
        val builtIn = template.isBlank()
        val loras = if (builtIn) PromptSyntax.loras(prompt) else emptyList()
        val text0 = if (builtIn) PromptSyntax.stripLoras(prompt) else prompt
        val numbers = mapOf(
            "%width%" to width.toString(), "%height%" to height.toString(), "%seed%" to seed.toString(),
            "%steps%" to (tuning.steps.takeIf { it > 0 } ?: SD_STEPS).toString(),
            "%cfg%" to (tuning.cfg.takeIf { it > 0 } ?: SD_CFG).toString(),
        )
        val strings = mapOf(
            "%prompt%" to text0, "%negative%" to negative, "%model%" to model,
            "%sampler%" to tuning.sampler.ifBlank { "euler_ancestral" },
            "%scheduler%" to tuning.scheduler.ifBlank { "normal" },
        )
        var text = template.ifBlank { DEFAULT_WORKFLOW }
        numbers.forEach { (key, value) -> text = text.replace("\"$key\"", value).replace(key, value) }
        strings.forEach { (key, value) -> text = text.replace(key, JsonPrimitive(value).toString().removeSurrounding("\"")) }
        var graph = Json.parseToJsonElement(text) as? JsonObject ?: throw ImageException("ComfyUI 工作流不是 JSON 对象")
        if (!builtIn) return graph
        if (loras.isNotEmpty()) graph = withLoras(graph, loras)
        tuning.vae.takeIf(String::isNotBlank)?.let { graph = withVae(graph, it) }
        tuning.clipSkip.takeIf { it > 0 }?.let { graph = withClipSkip(graph, it) }
        return graph
    }

    /** 内置流程：checkpoint(4) → LoraLoader 链 → 两个 CLIPTextEncode(6/7) 和 KSampler(3) 改接链尾。 */
    private fun withLoras(graph: JsonObject, loras: List<PromptSyntax.Lora>): JsonObject {
        val nodes = graph.toMutableMap()
        var source = "4"
        loras.forEachIndexed { index, lora ->
            val id = "${LORA_NODE + index}"
            val name = if (Regex("""\.(safetensors|ckpt|pt)$""", RegexOption.IGNORE_CASE).containsMatchIn(lora.name)) lora.name else "${lora.name}.safetensors"
            nodes[id] = buildJsonObject {
                put("class_type", "LoraLoader")
                putJsonObject("inputs") {
                    put("lora_name", name)
                    put("strength_model", lora.weight)
                    put("strength_clip", lora.weight)
                    putJsonArray("model") { add(JsonPrimitive(source)); add(JsonPrimitive(0)) }
                    putJsonArray("clip") { add(JsonPrimitive(source)); add(JsonPrimitive(1)) }
                }
            }
            source = id
        }
        fun rewire(node: String, key: String, output: Int) {
            val current = nodes[node] as? JsonObject ?: return
            val inputs = (current["inputs"] as? JsonObject)?.toMutableMap() ?: return
            inputs[key] = JsonArray(listOf(JsonPrimitive(source), JsonPrimitive(output)))
            nodes[node] = JsonObject(current.toMutableMap().also { it["inputs"] = JsonObject(inputs) })
        }
        rewire("6", "clip", 1)
        rewire("7", "clip", 1)
        rewire("3", "model", 0)
        return JsonObject(nodes)
    }

    /** 换了 VAE：加一个 VAELoader，把内置流程的 VAEDecode 接到它上面。 */
    private fun withVae(graph: JsonObject, vae: String): JsonObject {
        val nodes = graph.toMutableMap()
        nodes[VAE_NODE.toString()] = buildJsonObject {
            put("class_type", "VAELoader")
            putJsonObject("inputs") { put("vae_name", vae) }
        }
        val decode = nodes["8"] as? JsonObject ?: return graph
        val inputs = (decode["inputs"] as? JsonObject)?.toMutableMap() ?: return graph
        inputs["vae"] = JsonArray(listOf(JsonPrimitive(VAE_NODE.toString()), JsonPrimitive(0)))
        nodes["8"] = JsonObject(decode.toMutableMap().also { it["inputs"] = JsonObject(inputs) })
        return JsonObject(nodes)
    }

    /** CLIP Skip：在正负提示的 clip 前面插一层 CLIPSetLastLayer，跳过几层用负数表示。 */
    private fun withClipSkip(graph: JsonObject, skip: Int): JsonObject {
        val nodes = graph.toMutableMap()
        val positive = (nodes["6"] as? JsonObject)?.get("inputs") as? JsonObject ?: return graph
        val clip = positive["clip"] ?: return graph
        nodes[CLIP_NODE.toString()] = buildJsonObject {
            put("class_type", "CLIPSetLastLayer")
            putJsonObject("inputs") {
                put("stop_at_clip_layer", -skip.coerceIn(1, 12))
                put("clip", clip)
            }
        }
        fun rewire(node: String) {
            val current = nodes[node] as? JsonObject ?: return
            val inputs = (current["inputs"] as? JsonObject)?.toMutableMap() ?: return
            inputs["clip"] = JsonArray(listOf(JsonPrimitive(CLIP_NODE.toString()), JsonPrimitive(0)))
            nodes[node] = JsonObject(current.toMutableMap().also { it["inputs"] = JsonObject(inputs) })
        }
        rewire("6")
        rewire("7")
        return JsonObject(nodes)
    }

    /** OpenAI 兼容接口的尺寸：官方模型只收固定几档，按宽高比就近取；第三方模型原样发。 */
    fun openAiSize(model: String, size: String): String {
        val name = model.lowercase()
        val options = when {
            name.startsWith("gpt-image") -> listOf("1024x1024", "1536x1024", "1024x1536")
            name.startsWith("dall-e-3") -> listOf("1024x1024", "1792x1024", "1024x1792")
            name.startsWith("dall-e-2") -> listOf("1024x1024")
            else -> return size
        }
        val (width, height) = size(size)
        val ratio = width.toDouble() / height
        return options.minBy { option -> size(option).let { (w, h) -> abs(ln(w.toDouble() / h) - ln(ratio)) } }
    }

    /** gpt-image 系列不收 response_format（总是返回 b64_json），其余要显式要 b64_json。 */
    fun openAiWantsFormat(model: String) = !model.lowercase().startsWith("gpt-image")

    /** Gemini 生图的宽高比：取最接近 [size] 的一档。 */
    fun geminiAspect(size: String): String {
        val (width, height) = size(size)
        val ratio = width.toDouble() / height
        return GEMINI_RATIOS.minBy { option -> option.split(':').let { (w, h) -> abs(ln(w.toDouble() / h.toDouble()) - ln(ratio)) } }
    }

    /** OpenAI 兼容接口因内容被拒（400 且带内容审核的错误码或字样）。 */
    fun openAiRefused(code: Int, body: String): Boolean =
        code == 400 && Regex("content_policy_violation|moderation_blocked|safety_violation|safety system|content policy", RegexOption.IGNORE_CASE).containsMatchIn(body)

    /** Gemini 返回里内容被拒的原因（promptFeedback.blockReason 或候选的安全类 finishReason）；没被拒返回 null。 */
    fun geminiRefusal(response: JsonElement): String? {
        val root = response as? JsonObject ?: return null
        ((root["promptFeedback"] as? JsonObject)?.get("blockReason") as? JsonPrimitive)?.contentOrNull?.let { return it }
        return (root["candidates"] as? JsonArray).orEmpty().firstNotNullOfOrNull { candidate ->
            ((candidate as? JsonObject)?.get("finishReason") as? JsonPrimitive)?.contentOrNull?.takeIf { it in GEMINI_BLOCKED }
        }
    }

    /** NovelAI 各代的质量词（官网「添加质量标签」拼在正向末尾的那组）。 */
    fun naiQuality(model: String): String = when {
        model.contains("diffusion-3") -> "best quality, amazing quality, very aesthetic, absurdres"
        model.contains("diffusion-4-full") || model.contains("diffusion-4-curated") -> "no text, best quality, very aesthetic, absurdres"
        else -> "very aesthetic, masterpiece, no text"
    }

    /** 负面预设对应的词，拼在负面词前面。 */
    fun naiUc(preset: NaiUc): String = when (preset) {
        NaiUc.HEAVY -> NAI_UC_BASE + ", chromatic aberration, halftone, multiple views, logo, too many watermarks, blank page"
        NaiUc.LIGHT -> "lowres, worst quality, bad quality, jpeg artifacts, very displeasing, blank page"
        NaiUc.HUMAN -> NAI_UC_BASE + ", multiple views, blank page, bad anatomy, bad hands, extra digits, fewer digits, mismatched pupils"
        NaiUc.NONE -> ""
    }

    /** /history/{id} 里第一张输出图；还没跑完返回 null。 */
    fun comfyOutput(history: JsonElement, id: String): ComfyFile? {
        val outputs = ((history as? JsonObject)?.get(id) as? JsonObject)?.get("outputs") as? JsonObject ?: return null
        return outputs.values.asSequence()
            .mapNotNull { ((it as? JsonObject)?.get("images") as? JsonArray)?.firstOrNull() as? JsonObject }
            .map { image ->
                fun text(key: String) = (image[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
                ComfyFile(text("filename"), text("subfolder"), text("type").ifBlank { "output" })
            }
            .firstOrNull { it.name.isNotBlank() }
    }

    /**
     * SD WebUI 的 txt2img 请求体：步数 / CFG 没填就用 28 / 7，采样器、调度器留空交给后端。
     * 高清修复、ADetailer 只在开了的时候才发（没装 ADetailer 插件就别开）。
     */
    fun webuiBody(config: ImageConfig, prompt: String, negative: String, width: Int, height: Int, seed: Long?): JsonObject = buildJsonObject {
        put("prompt", prompt)
        put("negative_prompt", negative)
        put("width", width)
        put("height", height)
        sdTuning(config.tuning, config.model).forEach { (key, value) -> put(key, value) }
        seed?.let { put("seed", it) }
        val t = config.tuning
        if (t.hires) {
            put("enable_hr", true)
            put("hr_scale", t.hiresScale.takeIf { it > 1.0 } ?: 1.5)
            t.hiresUpscaler.takeIf(String::isNotBlank)?.let { put("hr_upscaler", it) }
            if (t.hiresSteps > 0) put("hr_second_pass_steps", t.hiresSteps)
            put("denoising_strength", t.hiresDenoise.takeIf { it > 0 } ?: 0.5)
        }
    }

    /** WebUI 的采样参数，txt2img 和 img2img（局部重绘）共用一份。 */
    fun sdTuning(t: ImageTuning, model: String): Map<String, JsonElement> = buildMap {
        put("steps", JsonPrimitive(t.steps.takeIf { it > 0 } ?: SD_STEPS))
        put("cfg_scale", JsonPrimitive(t.cfg.takeIf { it > 0 } ?: SD_CFG))
        t.sampler.takeIf(String::isNotBlank)?.let { put("sampler_name", JsonPrimitive(it)) }
        t.scheduler.takeIf(String::isNotBlank)?.let { put("scheduler", JsonPrimitive(it)) }
        put("override_settings", buildJsonObject {
            put("sd_model_checkpoint", model)
            t.vae.takeIf(String::isNotBlank)?.let { put("sd_vae", it) }
            if (t.clipSkip > 0) put("CLIP_stop_at_last_layers", t.clipSkip)
        })
        if (t.adetailer) put("alwayson_scripts", buildJsonObject {
            putJsonObject("ADetailer") { putJsonArray("args") { addJsonObject { put("ad_model", "face_yolov8n.pt") } } }
        })
    }

    /**
     * V4 起（4.5、V5）走 v4_prompt：场景进 base_caption，角色进 char_captions 和 characterPrompts（对照 st-chatu8 的分角色模式）；
     * 角色都写了中心坐标才 use_coords，否则让 NovelAI 自己排位置。更早的模型拼成一句。
     */
    fun novelAiBody(
        model: String,
        prompt0: String,
        negative0: String,
        width: Int,
        height: Int,
        seed: Long,
        characters: List<Caption> = emptyList(),
        tuning: ImageTuning = ImageTuning(),
        refs: List<RefImage> = emptyList(),
    ): JsonObject = buildJsonObject {
        val v4 = Regex("""diffusion-([4-9]|\d{2})""").containsMatchIn(model)
        val v5 = model.contains("diffusion-5")
        val coords = characters.isNotEmpty() && characters.all { it.x != null && it.y != null }
        // 质量词和负面预设：官网也是客户端拼好再发，ucPreset / qualityToggle 只是记录。
        val quality = if (tuning.quality) listOf(prompt0, naiQuality(model)).filter(String::isNotBlank).joinToString(", ") else prompt0
        // fur dataset 必须排在最前面：NovelAI 靠这个标签切到 Furry 数据集，夹在后面的权重会低很多。
        val prompt = if (tuning.furry) listOf("fur dataset", quality).filter(String::isNotBlank).joinToString(", ") else quality
        val negative = listOf(naiUc(tuning.uc), negative0).filter(String::isNotBlank).joinToString(", ")
        put("input", if (v4) prompt else (listOf(prompt) + characters.map { it.prompt }).filter(String::isNotBlank).joinToString(", "))
        put("model", model)
        put("action", "generate")
        putJsonObject("parameters") {
            put("width", (width / 64 * 64).coerceAtLeast(64))
            put("height", (height / 64 * 64).coerceAtLeast(64))
            put("scale", tuning.cfg.takeIf { it > 0 } ?: NAI_SCALE)
            put("sampler", tuning.sampler.ifBlank { "k_euler_ancestral" })
            put("steps", (tuning.steps.takeIf { it > 0 } ?: NAI_STEPS).coerceAtMost(NAI_MAX_STEPS))
            put("n_samples", 1)
            put("ucPreset", tuning.uc.index)
            put("qualityToggle", tuning.quality)
            put("seed", seed)
            put("negative_prompt", negative)
            put("cfg_rescale", tuning.cfgRescale.coerceIn(0.0, 1.0))
            put("legacy", false)
            if (tuning.transparent) put("straight_alpha", true)
            // 参考图：Vibe Transfer 管画风，Character Reference 管人物长相，两组字段不同。
            refs.filterNot { it.character }.takeIf { it.isNotEmpty() }?.let { vibes ->
                putJsonArray("reference_image_multiple") { vibes.forEach { add(JsonPrimitive(base64(it.bytes))) } }
                putJsonArray("reference_information_extracted_multiple") { vibes.forEach { add(JsonPrimitive(it.info.coerceIn(0.0, 1.0))) } }
                putJsonArray("reference_strength_multiple") { vibes.forEach { add(JsonPrimitive(it.strength.coerceIn(0.0, 1.0))) } }
                put("normalize_reference_strength_multiple", false)
            }
            refs.filter(RefImage::character).takeIf { it.isNotEmpty() }?.let { people ->
                putJsonArray("director_reference_images") { people.forEach { add(JsonPrimitive(base64(it.bytes))) } }
                putJsonArray("director_reference_descriptions") {
                    people.forEach { _ ->
                        addJsonObject {
                            putJsonObject("caption") {
                                put("base_caption", "")
                                putJsonArray("char_captions") {}
                            }
                            put("legacy_uc", false)
                        }
                    }
                }
                putJsonArray("director_reference_strength_values") { people.forEach { add(JsonPrimitive(it.strength.coerceIn(0.0, 1.0))) } }
                putJsonArray("director_reference_secondary_strength_values") { people.forEach { add(JsonPrimitive(1.0)) } }
                putJsonArray("director_reference_information_extracted") { people.forEach { add(JsonPrimitive(it.info.coerceIn(0.0, 1.0))) } }
            }
            if (v4) {
                put("params_version", if (v5) 4 else 3)
                if (!v5) put("noise_schedule", "karras")
                put("use_coords", coords)
                fun JsonObjectBuilder.center(caption: Caption) = putJsonObject("center") { put("x", caption.x ?: 0.5); put("y", caption.y ?: 0.5) }
                fun JsonArrayBuilder.captions(text: (Caption) -> String) = characters.forEach { caption ->
                    addJsonObject {
                        put("char_caption", text(caption))
                        putJsonArray("centers") { addJsonObject { put("x", caption.x ?: 0.5); put("y", caption.y ?: 0.5) } }
                    }
                }
                putJsonObject("v4_prompt") {
                    putJsonObject("caption") { put("base_caption", prompt); putJsonArray("char_captions") { captions { it.prompt } } }
                    put("use_coords", coords)
                    put("use_order", true)
                }
                putJsonObject("v4_negative_prompt") {
                    putJsonObject("caption") { put("base_caption", negative); putJsonArray("char_captions") { captions { it.uc } } }
                    put("legacy_uc", false)
                }
                putJsonArray("characterPrompts") {
                    characters.forEach { caption -> addJsonObject { put("prompt", caption.prompt); put("uc", caption.uc); center(caption); put("enabled", true) } }
                }
            }
        }
    }

    /** NovelAI 返回 zip，取第一张图；直接返回图片的也认。 */
    fun unzipImage(bytes: ByteArray): ByteArray? {
        if (isImage(bytes)) return bytes
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return null
                if (!entry.isDirectory) zip.readBytes().takeIf(::isImage)?.let { return it }
            }
        }
    }

    /** generateContent 返回里第一段 inlineData 的 base64。 */
    fun geminiImage(response: JsonElement): String? =
        ((response as? JsonObject)?.get("candidates") as? JsonArray).orEmpty().asSequence()
            .flatMap { (((it as? JsonObject)?.get("content") as? JsonObject)?.get("parts") as? JsonArray).orEmpty() }
            .mapNotNull { part ->
                val data = (part as? JsonObject)?.let { it["inlineData"] ?: it["inline_data"] } as? JsonObject
                (data?.get("data") as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            }
            .firstOrNull()

    private const val SD_STEPS = 28
    private const val SD_CFG = 7.0
    private const val NAI_STEPS = 28
    /** 订阅里不额外扣点数的步数上限。 */
    private const val NAI_MAX_STEPS = 50
    private const val NAI_SCALE = 5.0
    private const val LORA_NODE = 100
    private const val VAE_NODE = 120
    private const val CLIP_NODE = 121
    private const val NAI_UC_BASE = "lowres, artistic error, film grain, scan artifacts, worst quality, bad quality, jpeg artifacts, very displeasing"
    private val GEMINI_RATIOS = listOf("1:1", "2:3", "3:2", "3:4", "4:3", "4:5", "5:4", "9:16", "16:9", "21:9")
    private val GEMINI_BLOCKED = setOf("SAFETY", "IMAGE_SAFETY", "PROHIBITED_CONTENT", "IMAGE_PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "RECITATION", "IMAGE_RECITATION")

    /** 参考图发出去要 base64；java.util 的实现从 API 26 起可用，正好是本应用的 minSdk。 */
    private fun base64(bytes: ByteArray): String = java.util.Base64.getEncoder().encodeToString(bytes)

    private fun isImage(bytes: ByteArray) = bytes.size > 4 && (
            (bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte()) ||
            (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) ||
            (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte())
        )

    /** 内置文生图流程：checkpoint → 正负提示 → 空 latent → KSampler → VAE 解码 → 保存。 */
    const val DEFAULT_WORKFLOW = """{
  "4": {"class_type": "CheckpointLoaderSimple", "inputs": {"ckpt_name": "%model%"}},
  "6": {"class_type": "CLIPTextEncode", "inputs": {"text": "%prompt%", "clip": ["4", 1]}},
  "7": {"class_type": "CLIPTextEncode", "inputs": {"text": "%negative%", "clip": ["4", 1]}},
  "5": {"class_type": "EmptyLatentImage", "inputs": {"width": "%width%", "height": "%height%", "batch_size": 1}},
  "3": {"class_type": "KSampler", "inputs": {"seed": "%seed%", "steps": "%steps%", "cfg": "%cfg%", "sampler_name": "%sampler%", "scheduler": "%scheduler%", "denoise": 1, "model": ["4", 0], "positive": ["6", 0], "negative": ["7", 0], "latent_image": ["5", 0]}},
  "8": {"class_type": "VAEDecode", "inputs": {"samples": ["3", 0], "vae": ["4", 2]}},
  "9": {"class_type": "SaveImage", "inputs": {"filename_prefix": "GoRP", "images": ["8", 0]}}
}"""
}
