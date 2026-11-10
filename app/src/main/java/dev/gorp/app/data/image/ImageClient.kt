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
    /** 参考图库：vibe 和角色参考的图从这里取，编码过的 vibe 也缓存在这里；null 时出图参数里的参考图不生效。 */
    private val references: ImageReferences? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 生成一张图，返回 PNG/JPEG 字节。[characters] 只有 NovelAI V4 以上分开传，其余接口拼进正向描述。
     * 发出去之前按后端换算权重和 LoRA 写法（[PromptSyntax]）；自然语言接口没有负面词参数，负面词写成一句 Avoid 接在后面。
     * [edit] 不为空时是图生图（带蒙版就是局部重绘），宽高跟底图走；后端不支持时抛 [ImageException]，界面先看 [ImageFormats.canImg2img]。
     */
    suspend fun generate(config: ImageConfig, prompt: String, negative: String = "", characters: List<Caption> = emptyList(), seed: Long? = null, edit: ImageEdit? = null): ByteArray = withContext(Dispatchers.IO) {
        if (!config.ready) throw ImageException("先在设置里填好插图服务和 API Key")
        if (edit != null) {
            if (!ImageFormats.canImg2img(config.api)) throw ImageException("${config.api.label} 还不支持图生图")
            if (edit.mask != null && !ImageFormats.canInpaint(config.api, config.model)) throw ImageException("${config.label} 不支持局部重绘")
        }
        val request = adapt(config.api, prompt, negative, characters)
        when (config.api) {
            ImageApi.OPENAI -> if (edit != null) openAiEdit(config, request.flat, edit) else openAi(config, request.flat)
            ImageApi.SD_WEBUI -> webui(config, request.flat, request.negative, seed, edit)
            ImageApi.COMFYUI -> comfy(config, request.flat, request.negative, seed)
            ImageApi.NOVELAI -> novelAi(config, request.prompt, request.negative, request.characters, seed, edit)
            ImageApi.GEMINI -> gemini(config, request.flat, edit)
        }
    }

    /** 图生图的宽高：跟底图一致（按 64 取整，NovelAI 和 SD 都要求），读不出就用设置里的尺寸。 */
    private fun editSize(config: ImageConfig, edit: ImageEdit?): Pair<Int, Int> =
        edit?.let { ImageFormats.dimensions(it.image) }?.let { (w, h) -> (w / 64 * 64).coerceAtLeast(64) to (h / 64 * 64).coerceAtLeast(64) }
            ?: ImageFormats.size(config.size)

    private fun b64(bytes: ByteArray): String = java.util.Base64.getEncoder().encodeToString(bytes)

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
        return openAiResult(request)
    }

    /** gpt-image / DALL·E 2 的编辑接口：multipart 传底图和蒙版（透明处重画），返回格式和生成一样。 */
    private fun openAiEdit(config: ImageConfig, prompt: String, edit: ImageEdit): ByteArray {
        val (width, height) = ImageFormats.dimensions(edit.image) ?: ImageFormats.size(config.size)
        val png = "image/png".toMediaType()
        val form = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("model", config.model)
            .addFormDataPart("prompt", prompt)
            .addFormDataPart("n", "1")
            .addFormDataPart("size", ImageFormats.openAiSize(config.model, "${width}x$height"))
            .addFormDataPart("image", "image.png", edit.image.toRequestBody(mime(edit.image).toMediaType()))
            .apply {
                edit.mask?.let { addFormDataPart("mask", "mask.png", ImagePad.openAiMask(it, width, height).toRequestBody(png)) }
                if (ImageFormats.openAiWantsFormat(config.model)) addFormDataPart("response_format", "b64_json")
            }
            .build()
        val request = Request.Builder()
            .url("${config.baseUrl}/images/edits")
            .header("Authorization", "Bearer ${config.apiKey}")
            .post(form)
            .build()
        return openAiResult(request)
    }

    private fun openAiResult(request: Request): ByteArray {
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

    private fun webui(config: ImageConfig, prompt: String, negative: String, seed: Long?, edit: ImageEdit?): ByteArray {
        val (width, height) = editSize(config, edit)
        val (path, body) = ImageFormats.webuiRequest(
            config.model, prompt, negative, width, height, seed, config.tuning,
            image64 = edit?.image?.let(::b64), mask64 = edit?.mask?.let(::b64), strength = edit?.strength ?: 0.7,
        )
        val request = Request.Builder()
            .url("${config.baseUrl.trimEnd('/')}$path")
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
    private suspend fun novelAi(config: ImageConfig, prompt: String, negative: String, characters: List<Caption>, seed: Long?, edit: ImageEdit?): ByteArray {
        val (width, height) = editSize(config, edit)
        val naiEdit = edit?.let { ImageFormats.NaiEdit(b64(it.image), it.mask?.let(::b64), it.strength, it.noise) }
        val characterRefs = characterRefs(config)
        val vibes = if (characterRefs.isEmpty()) vibes(config) else emptyList()
        val body = ImageFormats.novelAiBody(config.model, prompt, negative, width, height, seed ?: ImageOptions.seed(), characters, config.tuning, naiEdit, vibes, characterRefs)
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

    /** 出图参数里开着的角色 / 风格参考（只取第一张），图垫成 NovelAI 认的画布。V4.5 以前的模型不支持，直接报错，不悄悄忽略。 */
    private fun characterRefs(config: ImageConfig): List<ImageFormats.NaiCharacterRef> {
        val ref = config.tuning.characterRefs.firstOrNull { it.enabled } ?: return emptyList()
        val gen = ImageOptions.naiGen(config.model)
        if (gen == ImageOptions.NaiGen.V3 || gen == ImageOptions.NaiGen.V4) throw ImageException("角色 / 风格参考要 V4.5 以上的模型")
        val bytes = references?.bytes(ref.id) ?: throw ImageException("参考图不见了，到插图页重新选一张")
        val (w, h) = ImageFormats.dimensions(bytes) ?: (1024 to 1024)
        val (cw, ch) = ImageFormats.characterCanvas(w, h)
        return listOf(ImageFormats.NaiCharacterRef(b64(ImagePad.pad(bytes, cw, ch)), ref.mode, ref.strength, ref.fidelity))
    }

    /**
     * 出图参数里开着的 vibe。V3 直接发原图；V4 以后要先编码（/ai/encode-vibe，扣 Anlas），编码结果缓存在参考图库，
     * 同一张图、同一个模型、同一个提取强度只编码一次。编码也走同一个账户的排队。
     */
    private suspend fun vibes(config: ImageConfig): List<ImageFormats.NaiVibe> {
        val store = references ?: return emptyList()
        val v3 = ImageOptions.naiGen(config.model) == ImageOptions.NaiGen.V3
        return config.tuning.vibes.filter { it.enabled }.mapNotNull { vibe ->
            val image = store.bytes(vibe.id) ?: return@mapNotNull null
            val data = if (v3) image else store.vibe(vibe.id, config.model, vibe.extracted) ?: encodeVibe(config, image, vibe.extracted).also { store.putVibe(vibe.id, config.model, vibe.extracted, it) }
            ImageFormats.NaiVibe(b64(data), vibe.extracted, vibe.strength)
        }
    }

    private suspend fun encodeVibe(config: ImageConfig, image: ByteArray, extracted: Double): ByteArray {
        val apiKey = config.apiKey.trim()
        val request = Request.Builder()
            .url("${config.baseUrl.trimEnd('/')}/ai/encode-vibe")
            .header("Authorization", "Bearer $apiKey")
            .post(ImageFormats.encodeVibeBody(b64(image), extracted, config.model).toString().toRequestBody(JSON_TYPE))
            .build()
        return naiQueue.run(NovelAi.laneKey(config.baseUrl, apiKey), NovelAi.gapMs(config.tuning.interval)) {
            http.newCall(request).execute().use { response ->
                val bytes = response.body?.bytes() ?: ByteArray(0)
                if (response.code == 429) throw NaiRateLimited(NovelAi.retryAfter(response.header("Retry-After")))
                if (!response.isSuccessful) throw ImageException("vibe 编码失败：" + NovelAi.error(response.code, String(bytes)))
                bytes.takeIf { it.isNotEmpty() } ?: throw ImageException("vibe 编码没有返回数据")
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

    /** Gemini 生图；[edit] 不为空时把底图作为一段 inlineData 放在文字前面（没有蒙版参数，局部重绘在入口就拦下了）。 */
    private fun gemini(config: ImageConfig, prompt: String, edit: ImageEdit? = null): ByteArray {
        val parts = buildList {
            edit?.let { add(buildJsonObject { putJsonObject("inlineData") { put("mimeType", mime(it.image)); put("data", b64(it.image)) } }) }
            add(buildJsonObject { put("text", prompt) })
        }
        val body = buildJsonObject {
            put("contents", JsonArray(listOf(buildJsonObject { put("parts", JsonArray(parts)) })))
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

    private fun mime(bytes: ByteArray): String = when {
        bytes.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
        bytes.size > 4 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "image/webp"
        else -> "image/png"
    }

    private fun httpError(code: Int, text: String): String {
        val brief = text.replace(Regex("\\s+"), " ").take(300)
        return "HTTP $code：$brief"
    }

}
