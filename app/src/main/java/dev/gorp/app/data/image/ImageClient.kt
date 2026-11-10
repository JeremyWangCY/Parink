package dev.gorp.app.data.image

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 生成一张插图的请求：[prompt] 是最终的正向描述，[negative] 只在 SD 系接口用。 */
open class ImageException(message: String) : IOException(message)

/** 生图服务以内容原因拒绝了这次请求（OpenAI 的内容审核、Gemini 的安全拦截），可以改写提示词再试。 */
class ImageRefused(message: String) : ImageException(message)

/**
 * 插图生成：OpenAI 兼容接口走 /images/generations 拿 b64_json；SD WebUI 走 /sdapi/v1/txt2img 拿 base64；
 * ComfyUI 提交工作流后轮询 /history 再从 /view 取图；NovelAI 返回 zip；Gemini 从 inlineData 取 base64。
 * 只返回图片字节，存哪儿、怎么显示由上层决定。
 */
class ImageClient(
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(3, TimeUnit.MINUTES).build(),
    private val naiQueue: NaiQueue = NaiQueue.shared,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 生成一张图，返回 PNG/JPEG 字节。[characters] 只有 NovelAI V4 以上分开传，其余接口拼进正向描述。
     * 发出去之前按后端换算权重和 LoRA 写法（[PromptSyntax]）；自然语言接口没有负面词参数，负面词写成一句 Avoid 接在后面。
     */
    suspend fun generate(config: ImageConfig, prompt: String, negative: String = "", characters: List<Caption> = emptyList(), seed: Long? = null): ByteArray = withContext(Dispatchers.IO) {
        if (!config.ready) throw ImageException("先在设置里填好插图服务和 API Key")
        val request = adapt(config.api, prompt, negative, characters)
        when (config.api) {
            ImageApi.OPENAI -> openAi(config, request.flat)
            ImageApi.SD_WEBUI -> webui(config, request.flat, request.negative, seed)
            ImageApi.COMFYUI -> comfy(config, request.flat, request.negative, seed)
            ImageApi.NOVELAI -> novelAi(config, request.prompt, request.negative, request.characters, seed)
            ImageApi.GEMINI -> gemini(config, request.flat)
        }
    }

    /** 换算好、要发给某个后端的提示词：[flat] 是人物并进正向后的整句（不分角色的接口用）。 */
    data class Adapted(val prompt: String, val negative: String, val characters: List<Caption>, val flat: String)

    companion object {
        private val JSON_TYPE = "application/json".toMediaType()

        fun adapt(api: ImageApi, prompt: String, negative: String, characters: List<Caption>): Adapted {
            val positive = PromptSyntax.forApi(prompt, api)
            val people = characters.map { it.copy(prompt = PromptSyntax.forApi(it.prompt, api), uc = PromptSyntax.forApi(it.uc, api)) }
            val uc = PromptSyntax.forApi(negative, api)
            return when (api.family) {
                PromptFamily.NATURAL -> {
                    val text = (listOf(positive) + people.map { it.prompt }).filter(String::isNotBlank).joinToString(" ")
                    val avoid = (listOf(uc) + people.map { it.uc }).filter(String::isNotBlank).joinToString(", ")
                    val flat = if (avoid.isBlank()) text else "$text\nAvoid: $avoid."
                    Adapted(flat, "", emptyList(), flat)
                }
                else -> Adapted(positive, uc, people, (listOf(positive) + people.map { it.prompt }).filter(String::isNotBlank).joinToString(", "))
            }
        }
    }

    private fun openAi(config: ImageConfig, prompt: String): ByteArray {
        val body = buildJsonObject {
            put("model", config.model)
            put("prompt", prompt)
            put("n", 1)
            put("size", ImageFormats.openAiSize(config.model, config.size))
            if (ImageFormats.openAiWantsFormat(config.model)) put("response_format", "b64_json")
            config.style.takeIf(String::isNotBlank)?.let { put("style", it) }
            config.tuning.grade.takeIf { it.isNotBlank() && ImageOptions.grades(config.api, config.model).any { option -> option.value == it } }?.let { put("quality", it) }
        }
        val request = Request.Builder()
            .url("${config.baseUrl}/images/generations")
            .header("Authorization", "Bearer ${config.apiKey}")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        return http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (ImageFormats.openAiRefused(response.code, text)) throw ImageRefused("内容被拒：${httpError(response.code, text)}")
            if (!response.isSuccessful) throw ImageException(httpError(response.code, text))
            val parsed = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            // 大多数返回 data[0].b64_json；智谱、硅基流动之类只给 url（硅基流动放在 images 里），再去下载。
            val item = ((parsed?.get("data") ?: parsed?.get("images")) as? JsonArray)?.firstOrNull() as? JsonObject
            val encoded = (item?.get("b64_json") as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            val url = (item?.get("url") as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            when {
                encoded != null -> android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                url != null -> http.newCall(Request.Builder().url(url).build()).execute().use { image ->
                    if (!image.isSuccessful) throw ImageException("图片下载失败：HTTP ${image.code}")
                    image.body?.bytes() ?: throw ImageException("图片下载失败")
                }
                else -> throw ImageException("接口没有返回图片数据")
            }
        }
    }

    private fun webui(config: ImageConfig, prompt: String, negative: String, seed: Long?): ByteArray {
        val (width, height) = ImageFormats.size(config.size)
        val body = buildJsonObject {
            put("prompt", prompt)
            put("negative_prompt", negative)
            put("width", width)
            put("height", height)
            put("steps", config.tuning.steps.takeIf { it > 0 } ?: 28)
            put("cfg_scale", config.tuning.cfg.takeIf { it > 0 } ?: 7.0)
            config.tuning.sampler.takeIf(String::isNotBlank)?.let { put("sampler_name", it) }
            seed?.let { put("seed", it) }
            putJsonObject("override_settings") { put("sd_model_checkpoint", config.model) }
        }
        val request = Request.Builder()
            .url("${config.baseUrl}/sdapi/v1/txt2img")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        return http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw ImageException(httpError(response.code, text))
            val parsed = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            val encoded = ((parsed?.get("images") as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.substringAfter("base64,")
                ?: throw ImageException("接口没有返回图片数据（images）")
            android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        }
    }

    private fun comfy(config: ImageConfig, prompt: String, negative: String, seed: Long?): ByteArray {
        val (width, height) = ImageFormats.size(config.size)
        val graph = ImageFormats.workflow(config.workflow, prompt, negative, width, height, seed ?: ImageOptions.seed(), config.model, config.tuning)
        val body = buildJsonObject { put("prompt", graph) }
        val id = call(comfyRequest(config, "/prompt").post(body.toString().toRequestBody(JSON_TYPE))) { text ->
            ((json.parseToJsonElement(text) as? JsonObject)?.get("prompt_id") as? JsonPrimitive)?.contentOrNull
                ?: throw ImageException("ComfyUI 没有返回 prompt_id：${text.take(200)}")
        }
        val deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(5)
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(1500)
            val file = call(comfyRequest(config, "/history/$id")) { ImageFormats.comfyOutput(json.parseToJsonElement(it), id) }
            if (file != null) {
                val url = "/view?filename=${enc(file.name)}&subfolder=${enc(file.subfolder)}&type=${enc(file.type)}"
                return comfyRequest(config, url).build().let { http.newCall(it).execute() }.use { response ->
                    if (!response.isSuccessful) throw ImageException(httpError(response.code, response.body?.string().orEmpty()))
                    response.body?.bytes() ?: throw ImageException("ComfyUI 没有返回图片")
                }
            }
        }
        throw ImageException("ComfyUI 超过 5 分钟没出图")
    }

    private fun comfyRequest(config: ImageConfig, path: String) = Request.Builder().url(config.baseUrl.trimEnd('/') + path).apply {
        if (config.apiKey.isNotBlank()) header("Authorization", "Bearer ${config.apiKey}")
    }

    /** 同一个账户的出图排队发（[NaiQueue]）：两张之间隔设置里的秒数，429 退避后重试一次。 */
    private suspend fun novelAi(config: ImageConfig, prompt: String, negative: String, characters: List<Caption>, seed: Long?): ByteArray {
        val (width, height) = ImageFormats.size(config.size)
        val body = ImageFormats.novelAiBody(config.model, prompt, negative, width, height, seed ?: ImageOptions.seed(), characters, config.tuning)
        val apiKey = config.apiKey.trim()
        val request = Request.Builder()
            .url("${config.baseUrl.trimEnd('/')}/ai/generate-image")
            .header("Authorization", "Bearer $apiKey")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        return naiQueue.run(NovelAi.laneKey(config.baseUrl, apiKey), NovelAi.gapMs(config.tuning.interval)) {
            http.newCall(request).execute().use { response ->
                val bytes = response.body?.bytes() ?: ByteArray(0)
                if (response.code == 429) throw NaiRateLimited(NovelAi.retryAfter(response.header("Retry-After")))
                if (!response.isSuccessful) throw ImageException(NovelAi.error(response.code, String(bytes)))
                ImageFormats.unzipImage(bytes) ?: throw ImageException("NovelAI 返回的压缩包里没有图片")
            }
        }
    }

    /**
     * NovelAI 账户剩余 Anlas（官方 GET /user/subscription，固定额度加购买额度）。
     * Key 为空、401 给简短的话；官方出图域名会换成 api.novelai.net 去查，反代地址照用。
     */
    suspend fun novelAiAnlas(baseUrl: String, apiKey: String): Int = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) throw ImageException(NovelAi.NO_KEY)
        val request = Request.Builder()
            .url(NovelAi.accountBase(baseUrl) + "/user/subscription")
            .header("Authorization", "Bearer $key")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            when {
                response.code == 401 -> throw ImageException("API Key 无效（401）")
                !response.isSuccessful -> throw ImageException(httpError(response.code, text).take(120))
                else -> NovelAi.anlas(text) ?: throw ImageException("返回里没有 Anlas")
            }
        }
    }

    private fun gemini(config: ImageConfig, prompt: String): ByteArray {
        val body = buildJsonObject {
            put("contents", JsonArray(listOf(buildJsonObject { put("parts", JsonArray(listOf(buildJsonObject { put("text", prompt) }))) })))
            putJsonObject("generationConfig") {
                put("responseModalities", JsonArray(listOf(JsonPrimitive("IMAGE"))))
                putJsonObject("imageConfig") {
                    put("aspectRatio", ImageFormats.geminiAspect(config.size))
                    config.tuning.grade.takeIf(String::isNotBlank)?.let { put("imageSize", it) }
                }
            }
        }
        val request = Request.Builder()
            .url("${config.baseUrl.trimEnd('/')}/models/${config.model}:generateContent")
            .header("x-goog-api-key", config.apiKey)
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        return call(request) { text ->
            val parsed = json.parseToJsonElement(text)
            val encoded = ImageFormats.geminiImage(parsed)
                ?: ImageFormats.geminiRefusal(parsed)?.let { throw ImageRefused("内容被拒：$it") }
                ?: throw ImageException("Gemini 没有返回图片：${text.replace(Regex("\\s+"), " ").take(200)}")
            android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        }
    }

    private fun <T> call(builder: Request.Builder, read: (String) -> T): T = call(builder.build(), read)

    private fun <T> call(request: Request, read: (String) -> T): T = http.newCall(request).execute().use { response ->
        val text = response.body?.string().orEmpty()
        if (!response.isSuccessful) throw ImageException(httpError(response.code, text))
        read(text)
    }

    private fun enc(text: String) = java.net.URLEncoder.encode(text, "UTF-8")

    private fun httpError(code: Int, text: String): String {
        val brief = text.replace(Regex("\\s+"), " ").take(300)
        return "HTTP $code：$brief"
    }

}
