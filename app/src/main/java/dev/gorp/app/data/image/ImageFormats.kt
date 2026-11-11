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
    fun naiQuality(model: String): String = when (ImageOptions.naiGen(model)) {
        // 按代际判断：nai-diffusion-furry-3 不含「diffusion-3」，按字符串判断会落到 V4.5 的那组。
        ImageOptions.NaiGen.V3 -> "best quality, amazing quality, very aesthetic, absurdres"
        ImageOptions.NaiGen.V4 -> "no text, best quality, very aesthetic, absurdres"
        ImageOptions.NaiGen.V45, ImageOptions.NaiGen.V5 -> "very aesthetic, masterpiece, no text"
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
     * 角色都写了中心坐标才 use_coords，否则让 NovelAI 自己排位置。更早的模型、或预设关了「分角色」时拼成一句。
     * 噪点表照预设发，留空时 V3~V4.5 用 karras、V5 不发。[edit] 不为空是图生图（带遮罩就是局部重绘，换 inpainting 模型）。
     * 参考图：vibe 的字节由调用方准备（V4 以后是编码过的）；角色参考和 vibe 不能同时用，有角色参考时只发它的第一张。
     */
    fun novelAiBody(
        model: String,
        prompt0: String,
        negative0: String,
        width: Int,
        height: Int,
        seed: Long,
        characters0: List<Caption> = emptyList(),
        tuning: ImageTuning = ImageTuning(),
        refs: List<RefImage> = emptyList(),
        edit: NaiEdit? = null,
    ): JsonObject = buildJsonObject {
        val gen = ImageOptions.naiGen(model)
        val v4 = gen != ImageOptions.NaiGen.V3
        val v5 = gen == ImageOptions.NaiGen.V5
        // 关了分角色：人物和各自的负面并进整句，后面按没有角色栏处理。
        val characters = if (tuning.characters) characters0 else emptyList()
        val merged = if (tuning.characters) prompt0 else (listOf(prompt0) + characters0.map { it.prompt }).filter(String::isNotBlank).joinToString(", ")
        val negativeMerged = if (tuning.characters) negative0 else (listOf(negative0) + characters0.map { it.uc }).filter(String::isNotBlank).joinToString(", ")
        val coords = characters.isNotEmpty() && characters.all { it.x != null && it.y != null }
        // 质量词和负面预设：官网也是客户端拼好再发，ucPreset / qualityToggle 只是记录。
        val quality = if (tuning.quality) listOf(merged, naiQuality(model)).filter(String::isNotBlank).joinToString(", ") else merged
        // fur dataset 必须排在最前面：NovelAI 靠这个标签切到 Furry 数据集，夹在后面的权重会低很多。
        val prompt = if (tuning.furry) listOf("fur dataset", quality).filter(String::isNotBlank).joinToString(", ") else quality
        val negative = listOf(naiUc(tuning.uc), negativeMerged).filter(String::isNotBlank).joinToString(", ")
        put("input", if (v4) prompt else (listOf(prompt) + characters.map { it.prompt }).filter(String::isNotBlank).joinToString(", "))
        val infill = edit?.mask64 != null
        put("model", if (infill) naiInpaintModel(model) else model)
        put("action", when { edit == null -> "generate"; infill -> "infill"; else -> "img2img" })
        putJsonObject("parameters") {
            if (edit != null) {
                put("image", edit.image64)
                put("strength", edit.strength.coerceIn(0.01, 0.99))
                put("noise", edit.noise.coerceIn(0.0, 0.99))
                put("extra_noise_seed", seed)
                edit.mask64?.let { put("mask", it); put("add_original_image", true) }
            }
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
            val people = refs.filter(RefImage::character).take(1)
            refs.filterNot { it.character }.takeIf { it.isNotEmpty() && people.isEmpty() }?.let { vibes ->
                putJsonArray("reference_image_multiple") { vibes.forEach { add(JsonPrimitive(base64(it.bytes))) } }
                putJsonArray("reference_information_extracted_multiple") { vibes.forEach { add(JsonPrimitive(it.info.coerceIn(0.0, 1.0))) } }
                putJsonArray("reference_strength_multiple") { vibes.forEach { add(JsonPrimitive(it.strength.coerceIn(0.0, 1.0))) } }
                put("normalize_reference_strength_multiple", false)
            }
            if (people.isNotEmpty()) {
                putJsonArray("director_reference_images") { people.forEach { add(JsonPrimitive(base64(it.bytes))) } }
                putJsonArray("director_reference_descriptions") {
                    people.forEach { ref ->
                        addJsonObject {
                            putJsonObject("caption") {
                                put("base_caption", ref.mode.caption)
                                putJsonArray("char_captions") {}
                            }
                            put("legacy_uc", false)
                        }
                    }
                }
                putJsonArray("director_reference_strength_values") { people.forEach { add(JsonPrimitive(it.strength.coerceIn(0.0, 1.0))) } }
                // 保真度越高越贴原图；接口收的 secondary strength 是反过来的。
                putJsonArray("director_reference_secondary_strength_values") { people.forEach { add(JsonPrimitive((1 - it.fidelity).coerceIn(0.0, 1.0))) } }
                putJsonArray("director_reference_information_extracted") { people.forEach { add(JsonPrimitive(it.info.coerceIn(0.0, 1.0))) } }
            }
            ImageOptions.naiNoise(model, tuning.noise)?.let { put("noise_schedule", it) }
            if (v4) {
                put("params_version", if (v5) 4 else 3)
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

    /** NovelAI 图生图 / 局部重绘：底图和遮罩都是 base64。 */
    class NaiEdit(val image64: String, val mask64: String? = null, val strength: Double = 0.55, val noise: Double = 0.0)

    /** 局部重绘要用对应的 inpainting 模型。 */
    fun naiInpaintModel(model: String): String = if (model.endsWith("-inpainting")) model else "$model-inpainting"

    /** /ai/encode-vibe 的请求体：把一张图编码成 V4 以后能用的 vibe。 */
    fun encodeVibeBody(image64: String, extracted: Double, model: String): JsonObject = buildJsonObject {
        put("image", image64)
        put("information_extracted", extracted.coerceIn(0.0, 1.0))
        put("model", model)
    }

    /** 角色参考图要垫到 NovelAI 认的三种画布之一：按宽高比就近取竖、横、方。 */
    fun characterCanvas(width: Int, height: Int): Pair<Int, Int> {
        val ratio = width.toDouble() / height.coerceAtLeast(1)
        return CHARACTER_CANVASES.minBy { (w, h) -> abs(ln(w.toDouble() / h) - ln(ratio)) }
    }

    /** 读图片的宽高（PNG、JPEG、WebP），读不出返回 null。图生图时宽高要跟底图一致，不用解码整张图。 */
    fun dimensions(bytes: ByteArray): Pair<Int, Int>? {
        fun u8(i: Int) = bytes[i].toInt() and 0xFF
        fun be16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        fun be32(i: Int) = (be16(i) shl 16) or be16(i + 2)
        fun le16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        fun le24(i: Int) = u8(i) or (u8(i + 1) shl 8) or (u8(i + 2) shl 16)
        fun tag(at: Int) = String(bytes, at, 4, Charsets.US_ASCII)
        return runCatching {
            when {
                bytes.size >= 24 && u8(0) == 0x89 && bytes[1] == 'P'.code.toByte() -> be32(16) to be32(20)
                bytes.size >= 4 && u8(0) == 0xFF && u8(1) == 0xD8 -> {
                    var i = 2
                    var found: Pair<Int, Int>? = null
                    while (i + 9 < bytes.size && found == null) {
                        if (u8(i) != 0xFF) { i++; continue }
                        val marker = u8(i + 1)
                        if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) found = be16(i + 7) to be16(i + 5)
                        else i += 2 + be16(i + 2)
                    }
                    found
                }
                bytes.size >= 30 && tag(0) == "RIFF" && tag(8) == "WEBP" -> when (tag(12)) {
                    "VP8 " -> (le16(26) and 0x3FFF) to (le16(28) and 0x3FFF)
                    "VP8L" -> {
                        val bits = u8(21) or (u8(22) shl 8) or (u8(23) shl 16) or (u8(24) shl 24)
                        ((bits and 0x3FFF) + 1) to (((bits shr 14) and 0x3FFF) + 1)
                    }
                    "VP8X" -> (le24(24) + 1) to (le24(27) + 1)
                    else -> null
                }
                else -> null
            }
        }.getOrNull()?.takeIf { (w, h) -> w > 0 && h > 0 }
    }

    /**
     * SD WebUI 的 img2img 请求体：整张图生图，带 [mask64] 就是局部重绘（白的地方重画，其余保留）。
     * 采样参数和 txt2img 共用 [sdTuning]；宽高跟底图。
     */
    fun webuiEditBody(config: ImageConfig, prompt: String, negative: String, width: Int, height: Int, seed: Long?, image64: String, mask64: String?, strength: Double): JsonObject = buildJsonObject {
        put("prompt", prompt)
        put("negative_prompt", negative)
        put("width", width)
        put("height", height)
        putJsonArray("init_images") { add(JsonPrimitive(image64)) }
        put("denoising_strength", strength.coerceIn(0.05, 1.0))
        if (mask64 != null) {
            put("mask", mask64)
            put("mask_blur", 8)
            put("inpainting_fill", 1)
            put("inpaint_full_res", true)
            put("inpaint_full_res_padding", 32)
        }
        sdTuning(config.tuning, config.model).forEach { (key, value) -> put(key, value) }
        seed?.let { put("seed", it) }
    }

    /** 各后端支不支持图生图（ComfyUI 要自己的工作流，还没接）。 */
    fun canImg2img(api: ImageApi) = api != ImageApi.COMFYUI

    /** 支不支持局部重绘：Gemini 没有遮罩参数；OpenAI 只有 gpt-image 和 DALL·E 2 的编辑接口收遮罩。 */
    fun canInpaint(api: ImageApi, model: String) = when (api) {
        ImageApi.NOVELAI, ImageApi.SD_WEBUI -> true
        ImageApi.OPENAI -> model.lowercase().let { it.startsWith("gpt-image") || it.startsWith("dall-e-2") }
        else -> false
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

    /** NovelAI 返回体的识别结果：图、网页（路由没匹配，该换下一个地址）、或能读出原因的失败。 */
    sealed interface NaiReply {
        class Image(val bytes: ByteArray) : NaiReply
        object Html : NaiReply
        class Failure(val message: String) : NaiReply
    }

    private val naiJson = Json { ignoreUnknownKeys = true }
    private val BASE64_TEXT = Regex("^[A-Za-z0-9+/=_\\s-]+$")

    /**
     * 放宽的返回体识别，依次：网页 → 图片二进制 → zip 二进制 → 文本 base64（zip 或图）→ data:image URI → JSON（images[0] / image，
     * 或 error / message / detail 当作错误原因）→ 纯 base64。认不出的给一句带前几个字符的说明，不再统一说「压缩包里没有图片」。
     */
    fun decodeNaiReply(bytes: ByteArray, contentType: String? = null, depth: Int = 0): NaiReply {
        if (bytes.isEmpty()) return NaiReply.Failure("接口返回了空内容")
        val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8).trimStart()
        val htmlType = contentType?.contains("text/html", ignoreCase = true) == true
        if (htmlType || head.startsWith("<!doctype html", ignoreCase = true) || head.startsWith("<html", ignoreCase = true)) return NaiReply.Html
        if (isImage(bytes)) return NaiReply.Image(bytes)
        if (bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            return unzipImage(bytes)?.let { NaiReply.Image(it) } ?: NaiReply.Failure("返回的压缩包里没有图片")
        }
        val text = String(bytes, Charsets.UTF_8).trim()
        if (depth < 2) {
            if (text.startsWith("data:image", ignoreCase = true) && ',' in text) return fromBase64(text.substringAfter(','), depth)
            if (text.startsWith("{") || text.startsWith("[")) return fromJson(text, depth)
            if (text.length > 100 && BASE64_TEXT.matches(text)) return fromBase64(text, depth)
        }
        return NaiReply.Failure("无法识别接口返回的内容：" + text.replace(Regex("\\s+"), " ").take(120))
    }

    private fun fromBase64(text: String, depth: Int): NaiReply {
        val raw = runCatching { java.util.Base64.getMimeDecoder().decode(text.replace('-', '+').replace('_', '/')) }.getOrNull()
            ?: return NaiReply.Failure("返回的 base64 解不开")
        return decodeNaiReply(raw, null, depth + 1)
    }

    private fun fromJson(text: String, depth: Int): NaiReply {
        val root = runCatching { naiJson.parseToJsonElement(text) }.getOrNull() ?: return NaiReply.Failure("返回的 JSON 解析失败：" + text.take(120))
        val obj = (root as? JsonObject) ?: (root as? JsonArray)?.firstOrNull() as? JsonObject
        fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val image = str((obj?.get("images") as? JsonArray)?.firstOrNull()) ?: str(obj?.get("image"))
            ?: str(((obj?.get("data") as? JsonArray)?.firstOrNull() as? JsonObject)?.let { it["b64_json"] ?: it["image"] })
        if (image != null) return fromBase64(image.substringAfter(',', image), depth)
        val reason = listOf("error", "message", "detail").firstNotNullOfOrNull { key ->
            val v = obj?.get(key)
            str(v) ?: ((v as? JsonObject)?.get("message"))?.let(::str)
        }
        return NaiReply.Failure(reason ?: "返回的 JSON 里没有图片：" + text.take(120))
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
    private val CHARACTER_CANVASES = listOf(1024 to 1536, 1536 to 1024, 1472 to 1472)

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
