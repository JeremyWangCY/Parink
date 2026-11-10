package dev.gorp.app.data.image

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 把一张插图的提示词交给视频模型，出一段几秒钟的片段。
 * Gemini 走 Veo（predictLongRunning 起了任务再轮询），OpenAI 兼容接口走 /videos（提交后轮询状态，完成再取内容）。
 * 两家的模型名不一样，预设里留空就用各自的默认；返回 mp4 字节，存哪儿由上层决定。
 */
class VideoClient(
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(15, TimeUnit.MINUTES).build(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonType = "application/json".toMediaType()

    suspend fun animate(config: ImageConfig, prompt: String, model: String = "", seconds: Int = 6): ByteArray = withContext(Dispatchers.IO) {
        if (!config.ready) throw ImageException("先在设置里填好插图服务和 API Key")
        when (config.api) {
            ImageApi.GEMINI -> veo(config, prompt, model.ifBlank { "veo-3.0-fast-generate-preview" }, seconds)
            ImageApi.OPENAI -> sora(config, prompt, model.ifBlank { "sora-2" }, seconds)
            else -> throw ImageException("${config.api.label} 没有视频接口：视频只有 Gemini（Veo）和 OpenAI 兼容（Sora）能用")
        }
    }

    /** Veo：起一个长任务，轮询到 done，再从返回里取视频地址下载。 */
    private fun veo(config: ImageConfig, prompt: String, model: String, seconds: Int): ByteArray {
        val base = config.baseUrl.trimEnd('/')
        val body = buildJsonObject {
            putJsonArray("instances") { addJsonObject { put("prompt", prompt) } }
            putJsonObject("parameters") {
                put("aspectRatio", "16:9")
                put("durationSeconds", seconds)
            }
        }
        val started = fetchText(request("$base/models/$model:predictLongRunning", config.apiKey, body.toString().toRequestBody(jsonType)))
        val name = (parse(started)["name"] as? JsonPrimitive)?.contentOrNull
            ?: throw ImageException("Veo 没有返回任务名：${started.take(200)}")
        val deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10)
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(5000)
            val text = fetchText(request("$base/$name", config.apiKey, null))
            val root = parse(text)
            (root["error"] as? JsonObject)?.let { throw ImageException("Veo 出错：${it.toString().take(200)}") }
            val done = (root["done"] as? JsonPrimitive)?.booleanOrNull == true || (root["done"] as? JsonPrimitive)?.contentOrNull == "true"
            if (done) {
                val uri = VIDEO_URI.find(text)?.groupValues?.get(1)
                    ?: throw ImageException("Veo 完成了但没有给视频地址")
                return fetchBytes(request(uri, config.apiKey, null))
            }
        }
        throw ImageException("Veo 超过 10 分钟没出视频")
    }

    /** Sora（OpenAI 兼容）：表单提交，轮询 /videos/{id} 到 completed，再取 /content。 */
    private fun sora(config: ImageConfig, prompt: String, model: String, seconds: Int): ByteArray {
        val base = config.baseUrl.trimEnd('/')
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("prompt", prompt)
            .addFormDataPart("seconds", seconds.toString())
            .addFormDataPart("size", "1280x720")
            .build()
        val submitted = fetchText(request("$base/videos", config.apiKey, form))
        val id = (parse(submitted)["id"] as? JsonPrimitive)?.contentOrNull
            ?: throw ImageException("视频接口没有返回任务 id：${submitted.take(200)}")
        val deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10)
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(5000)
            val text = fetchText(request("$base/videos/$id", config.apiKey, null))
            when ((parse(text)["status"] as? JsonPrimitive)?.contentOrNull) {
                "completed" -> return fetchBytes(request("$base/videos/$id/content", config.apiKey, null))
                "failed", "cancelled" -> throw ImageException("视频生成失败：${text.take(200)}")
            }
        }
        throw ImageException("视频超过 10 分钟没生成完")
    }

    private fun request(url: String, apiKey: String, body: RequestBody?): Request.Builder =
        Request.Builder().url(url).apply {
            if (body == null) get() else post(body)
            when {
                // Gemini 用 x-goog-api-key，OpenAI 兼容用 Bearer。
                url.contains("generativelanguage.googleapis.com") -> header("x-goog-api-key", apiKey)
                else -> header("Authorization", "Bearer $apiKey")
            }
        }

    private fun response(request: Request.Builder): okhttp3.Response = http.newCall(request.build()).execute()

    private fun fetchText(request: Request.Builder): String = response(request).use { response ->
        val body = response.body?.string().orEmpty()
        if (!response.isSuccessful) throw ImageException("HTTP ${response.code}：${body.replace(Regex("\\s+"), " ").take(300)}")
        body
    }

    private fun fetchBytes(request: Request.Builder): ByteArray = response(request).use { response ->
        if (!response.isSuccessful) {
            val body = response.body?.string().orEmpty()
            throw ImageException("下载视频失败（HTTP ${response.code}）：${body.replace(Regex("\\s+"), " ").take(200)}")
        }
        response.body?.bytes() ?: throw ImageException("下载视频失败：没有内容")
    }

    private fun parse(text: String): JsonObject = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

    private companion object {
        val VIDEO_URI = Regex(""""uri"\s*:\s*"([^"]+)"""")
    }
}
