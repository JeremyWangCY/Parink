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
     * [tuning] 的步数、CFG、采样器给内置流程用，自己的工作流可以用 %steps% %cfg% %sampler% 占位。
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
        val strings = mapOf("%prompt%" to text0, "%negative%" to negative, "%model%" to model, "%sampler%" to tuning.sampler.ifBlank { "euler_ancestral" })
        var text = template.ifBlank { DEFAULT_WORKFLOW }
        numbers.forEach { (key, value) -> text = text.replace("\"$key\"", value).replace(key, value) }
        strings.forEach { (key, value) -> text = text.replace(key, JsonPrimitive(value).toString().removeSurrounding("\"")) }
        val graph = Json.parseToJsonElement(text) as? JsonObject ?: throw ImageException("ComfyUI 工作流不是 JSON 对象")
        return if (loras.isEmpty()) graph else withLoras(graph, loras)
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
     * V4 起（4.5、V5）走 v4_prompt：场景进 base_caption，角色进 char_captions 和 characterPrompts（对照 st-chatu8 的分角色模式）；
     * 角色都写了中心坐标才 use_coords，否则让 NovelAI 自己排位置。更早的模型、或设置里关了「分角色」时拼成一句。
     * 噪点表、cfg rescale 照设置发；噪点表留空时 V3~V4.5 用 karras，V5 不发。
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
    ): JsonObject = buildJsonObject {
        val gen = ImageOptions.naiGen(model)
        val v4 = gen != ImageOptions.NaiGen.V3
        val v5 = gen == ImageOptions.NaiGen.V5
        // 关了分角色：人物和各自的负面并进整句，后面按没有角色栏处理。
        val separate = tuning.characters
        val characters = if (separate) characters0 else emptyList()
        val merged = if (separate) prompt0 else (listOf(prompt0) + characters0.map { it.prompt }).filter(String::isNotBlank).joinToString(", ")
        val negativeMerged = if (separate) negative0 else (listOf(negative0) + characters0.map { it.uc }).filter(String::isNotBlank).joinToString(", ")
        val coords = characters.isNotEmpty() && characters.all { it.x != null && it.y != null }
        // 质量词和负面预设：官网也是客户端拼好再发，ucPreset / qualityToggle 只是记录。
        val prompt = if (tuning.quality) listOf(merged, naiQuality(model)).filter(String::isNotBlank).joinToString(", ") else merged
        val negative = listOf(naiUc(tuning.uc), negativeMerged).filter(String::isNotBlank).joinToString(", ")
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
    private const val NAI_UC_BASE = "lowres, artistic error, film grain, scan artifacts, worst quality, bad quality, jpeg artifacts, very displeasing"
    private val GEMINI_RATIOS = listOf("1:1", "2:3", "3:2", "3:4", "4:3", "4:5", "5:4", "9:16", "16:9", "21:9")
    private val GEMINI_BLOCKED = setOf("SAFETY", "IMAGE_SAFETY", "PROHIBITED_CONTENT", "IMAGE_PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "RECITATION", "IMAGE_RECITATION")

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
  "3": {"class_type": "KSampler", "inputs": {"seed": "%seed%", "steps": "%steps%", "cfg": "%cfg%", "sampler_name": "%sampler%", "scheduler": "normal", "denoise": 1, "model": ["4", 0], "positive": ["6", 0], "negative": ["7", 0], "latent_image": ["5", 0]}},
  "8": {"class_type": "VAEDecode", "inputs": {"samples": ["3", 0], "vae": ["4", 2]}},
  "9": {"class_type": "SaveImage", "inputs": {"filename_prefix": "GoRP", "images": ["8", 0]}}
}"""
}
