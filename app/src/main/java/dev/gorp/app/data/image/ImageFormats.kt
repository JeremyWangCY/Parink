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
import java.util.zip.ZipInputStream

/** 各家插图接口的请求体和返回解析，不碰网络，方便单测。 */
object ImageFormats {
    data class ComfyFile(val name: String, val subfolder: String, val type: String)

    fun size(text: String): Pair<Int, Int> {
        val parts = text.split('x', 'X', '*').mapNotNull { it.trim().toIntOrNull() }
        return (parts.getOrNull(0) ?: 1024) to (parts.getOrNull(1) ?: parts.getOrNull(0) ?: 1024)
    }

    /** 把占位符换进工作流。字符串里的占位符按 JSON 转义；整个值就是 %width% 这类时换成数字。 */
    fun workflow(template: String, prompt: String, negative: String, width: Int, height: Int, seed: Long, model: String): JsonObject {
        val numbers = mapOf("%width%" to width.toString(), "%height%" to height.toString(), "%seed%" to seed.toString())
        val strings = mapOf("%prompt%" to prompt, "%negative%" to negative, "%model%" to model)
        var text = template.ifBlank { DEFAULT_WORKFLOW }
        numbers.forEach { (key, value) -> text = text.replace("\"$key\"", value).replace(key, value) }
        strings.forEach { (key, value) -> text = text.replace(key, JsonPrimitive(value).toString().removeSurrounding("\"")) }
        return Json.parseToJsonElement(text) as? JsonObject ?: throw ImageException("ComfyUI 工作流不是 JSON 对象")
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
     * 角色都写了中心坐标才 use_coords，否则让 NovelAI 自己排位置。更早的模型拼成一句。
     */
    fun novelAiBody(model: String, prompt: String, negative: String, width: Int, height: Int, seed: Long, characters: List<Caption> = emptyList()): JsonObject = buildJsonObject {
        val v4 = Regex("""diffusion-([4-9]|\d{2})""").containsMatchIn(model)
        val coords = characters.isNotEmpty() && characters.all { it.x != null && it.y != null }
        put("input", if (v4) prompt else (listOf(prompt) + characters.map { it.prompt }).filter(String::isNotBlank).joinToString(", "))
        put("model", model)
        put("action", "generate")
        putJsonObject("parameters") {
            put("width", width / 64 * 64)
            put("height", height / 64 * 64)
            put("scale", 5)
            put("sampler", "k_euler_ancestral")
            put("steps", 28)
            put("n_samples", 1)
            put("ucPreset", 0)
            put("qualityToggle", true)
            put("seed", seed)
            put("negative_prompt", negative)
            if (v4) {
                if (model.contains("diffusion-5")) put("params_version", 4)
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
  "3": {"class_type": "KSampler", "inputs": {"seed": "%seed%", "steps": 28, "cfg": 7, "sampler_name": "euler_ancestral", "scheduler": "normal", "denoise": 1, "model": ["4", 0], "positive": ["6", 0], "negative": ["7", 0], "latent_image": ["5", 0]}},
  "8": {"class_type": "VAEDecode", "inputs": {"samples": ["3", 0], "vae": ["4", 2]}},
  "9": {"class_type": "SaveImage", "inputs": {"filename_prefix": "GoRP", "images": ["8", 0]}}
}"""
}
