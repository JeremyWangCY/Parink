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
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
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
    /** 参考图库：编码过的 vibe 缓存在这里；null 时每次都重新编码。 */
    private val references: ImageReferences? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * NovelAI 出图专用：读超时放宽到和整次调用的上限一样（3 分钟）。镜像站排队时响应头迟迟不回，
     * OkHttp 默认的 10 秒读超时会把正常排队的请求掐掉。共用同一个连接池和拦截器。
     */
    private val naiHttp: OkHttpClient by lazy { http.newBuilder().readTimeout(3, TimeUnit.MINUTES).build() }

    /**
     * 生成一张图，返回 PNG/JPEG 字节。[characters] 只有 NovelAI V4 以上分开传，其余接口拼进正向描述。
     * [refs] 是 NovelAI 的参考图（Vibe / Character Reference），别的后端用不上。
     * [edit] 不为空是图生图（带遮罩就是局部重绘），宽高跟底图；后端不支持时直接说清楚。
     * 发出去之前按后端换算权重和 LoRA 写法（[PromptSyntax]）；自然语言接口没有负面词参数，负面词写成一句 Avoid 接在后面。
     */
    suspend fun generate(
        config: ImageConfig,
        prompt: String,
        negative: String = "",
        characters: List<Caption> = emptyList(),
        seed: Long? = null,
        refs: List<RefImage> = emptyList(),
        edit: ImageEdit? = null,
    ): ByteArray = withContext(Dispatchers.IO) {
        if (!config.ready) throw ImageException("先在设置里填好插图服务和 API Key")
        if (edit != null) {
            if (!ImageFormats.canImg2img(config.api)) throw ImageException("${config.api.label} 还不支持图生图")
            if (edit.mask != null && !ImageFormats.canInpaint(config.api, config.model)) throw ImageException("${config.label} 不支持局部重绘：换成 NovelAI、SD WebUI 或 gpt-image")
        }
        val request = adapt(config.api, prompt, negative, characters)
        when (config.api) {
            ImageApi.OPENAI -> if (edit != null) openAiEdit(config, request.flat, edit) else openAi(config, request.flat)
            ImageApi.SD_WEBUI -> webui(config, request.flat, request.negative, seed, edit)
            ImageApi.COMFYUI -> comfy(config, request.flat, request.negative, seed)
            ImageApi.NOVELAI -> novelAi(config, request.prompt, request.negative, request.characters, seed, refs, edit)
            ImageApi.GEMINI -> gemini(config, request.flat, edit)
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

    private fun webui(config: ImageConfig, prompt: String, negative: String, seed: Long?, edit: ImageEdit? = null): ByteArray {
        val (width, height) = editSize(config, edit)
        val body = if (edit == null) ImageFormats.webuiBody(config, prompt, negative, width, height, seed)
        else ImageFormats.webuiEditBody(config, prompt, negative, width, height, seed, b64(edit.image), edit.mask?.let(::b64), edit.strength)
        val request = Request.Builder()
            .url("${config.baseUrl}/sdapi/v1/${if (edit == null) "txt2img" else "img2img"}")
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
    private suspend fun novelAi(config: ImageConfig, prompt: String, negative: String, characters: List<Caption>, seed: Long?, refs: List<RefImage> = emptyList(), edit: ImageEdit? = null): ByteArray {
        val (width, height) = editSize(config, edit)
        val naiEdit = edit?.let { ImageFormats.NaiEdit(b64(it.image), it.mask?.let(::b64), it.strength, it.noise) }
        val prepared = if (refs.isEmpty()) refs else naiRefs(config, refs)
        val body = ImageFormats.novelAiBody(config.model, prompt, negative, width, height, seed ?: ImageOptions.seed(), characters, config.tuning, prepared, naiEdit)
        val apiKey = config.apiKey.trim()
        val shaped = NovelAi.shapeBody(config.baseUrl, body)
        return naiQueue.run(NovelAi.laneKey(config.baseUrl, apiKey), NovelAi.gapMs(config.tuning.interval)) {
            val tried = mutableListOf<String>()
            var last = ""
            var keyError: String? = null
            for (url in NovelAi.urlsToTry(config.baseUrl)) {
                tried += url
                when (val result = naiAttempt(url, shaped, apiKey, NovelAi.isOfficial(config.baseUrl))) {
                    is NaiTry.Ok -> { NovelAi.remember(config.baseUrl, url); return@run result.bytes }
                    is NaiTry.Next -> { last = result.note; result.keyError?.let { keyError = it } }
                }
            }
            NovelAi.forget(config.baseUrl)
            val detail = "试过的地址：\n" + tried.joinToString("\n") + "\n最后一次：$last"
            throw ImageException((keyError ?: "NovelAI 出图失败") + "\n" + detail)
        }
    }

    private sealed interface NaiTry {
        class Ok(val bytes: ByteArray) : NaiTry
        /** 这个地址不行，换下一个；[keyError] 是 401 / 402 这类带明确原因的，全部失败时优先报它。 */
        class Next(val note: String, val keyError: String? = null) : NaiTry
    }

    /**
     * 向一个候选地址发一次。网络错误、非 2xx、200 却是网页都算「换下一个」；429 交给排队处理；
     * 200 的 JSON 里带了错误原因（路由是对的、服务端拒绝）直接报错，不再换地址。
     */
    private fun naiAttempt(url: String, body: JsonObject, apiKey: String, official: Boolean): NaiTry {
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer $apiKey")
            .apply { if (!official) header("Accept", "*/*") }
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        val response = try { naiHttp.newCall(request).execute() } catch (e: IOException) { return NaiTry.Next("网络错误：${e.message ?: e.javaClass.simpleName}") }
        return response.use {
            // 响应头回来后读返回内容也会超时 / 断开：同样算「换下一个」，不能直接抛出去（界面上就只剩一句笼统的「等太久没有回应」，看不到试过哪些地址）。
            val bytes = try { it.body?.bytes() ?: ByteArray(0) } catch (e: IOException) {
                return@use NaiTry.Next("读取返回内容出错：${e.message ?: e.javaClass.simpleName}")
            }
            when {
                it.code == 429 -> throw NaiRateLimited(NovelAi.retryAfter(it.header("Retry-After")))
                !it.isSuccessful -> {
                    val note = NovelAi.error(it.code, String(bytes))
                    NaiTry.Next(note.take(200), note.takeIf { _ -> it.code == 401 || it.code == 402 }?.take(200))
                }
                else -> when (val reply = ImageFormats.decodeNaiReply(bytes, it.header("Content-Type"))) {
                    is ImageFormats.NaiReply.Image -> NaiTry.Ok(reply.bytes)
                    ImageFormats.NaiReply.Html -> NaiTry.Next("HTTP ${it.code}：接口返回了网页，检查地址 / 路径")
                    is ImageFormats.NaiReply.Failure -> throw ImageException("NovelAI：" + reply.message)
                }
            }
        }
    }

    /** gpt-image / DALL·E 2 的编辑接口：multipart 传底图，带遮罩时只改透明处（遮罩由 [openAiMask] 翻成 OpenAI 的约定）。 */
    private fun openAiEdit(config: ImageConfig, prompt: String, edit: ImageEdit): ByteArray {
        val (width, height) = ImageFormats.dimensions(edit.image) ?: ImageFormats.size(config.size)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", config.model)
            .addFormDataPart("prompt", prompt)
            .addFormDataPart("n", "1")
            .addFormDataPart("size", ImageFormats.openAiSize(config.model, "${width}x$height"))
            .addFormDataPart("image", "image.${mime(edit.image).substringAfter('/')}", edit.image.toRequestBody(mime(edit.image).toMediaType()))
            .apply { edit.mask?.let { addFormDataPart("mask", "mask.png", openAiMask(it).toRequestBody("image/png".toMediaType())) } }
            .build()
        val request = Request.Builder()
            .url("${config.baseUrl}/images/edits")
            .header("Authorization", "Bearer ${config.apiKey}")
            .post(body)
            .build()
        return http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (ImageFormats.openAiRefused(response.code, text)) throw ImageRefused("内容被拒：${httpError(response.code, text)}")
            if (!response.isSuccessful) throw ImageException(httpError(response.code, text))
            val item = (((runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull())?.get("data")) as? JsonArray)?.firstOrNull() as? JsonObject
            val encoded = (item?.get("b64_json") as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
                ?: throw ImageException("接口没有返回图片数据")
            android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        }
    }

    /** 图生图的宽高：跟底图一致（按 64 取整，NovelAI 和 SD 都要求），读不出就用设置里的尺寸。 */
    private fun editSize(config: ImageConfig, edit: ImageEdit?): Pair<Int, Int> =
        edit?.let { ImageFormats.dimensions(it.image) }?.let { (w, h) -> (w / 64 * 64).coerceAtLeast(64) to (h / 64 * 64).coerceAtLeast(64) }
            ?: ImageFormats.size(config.size)

    private fun b64(bytes: ByteArray): String = java.util.Base64.getEncoder().encodeToString(bytes)

    private fun mime(bytes: ByteArray): String = when {
        bytes.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
        bytes.size > 4 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "image/webp"
        else -> "image/png"
    }

    /**
     * 发给 NovelAI 之前准备参考图：角色参考只取第一张、垫成官方画布，V4.5 以前的模型直接报错（不悄悄忽略）；
     * 有角色参考就不发 vibe（两者不能同时用）。V4 以后的 vibe 要先编码，编码结果在参考图库里按内容缓存。
     */
    private suspend fun naiRefs(config: ImageConfig, refs: List<RefImage>): List<RefImage> {
        val person = refs.firstOrNull { it.character }
        val gen = ImageOptions.naiGen(config.model)
        if (person != null) {
            if (gen == ImageOptions.NaiGen.V3 || gen == ImageOptions.NaiGen.V4) throw ImageException("角色参考要 V4.5 以上的模型")
            val (w, h) = ImageFormats.dimensions(person.bytes) ?: (1024 to 1024)
            val (cw, ch) = ImageFormats.characterCanvas(w, h)
            return listOf(person.copy(bytes = ImagePad.pad(person.bytes, cw, ch)))
        }
        if (gen == ImageOptions.NaiGen.V3) return refs
        return refs.map { vibe ->
            val cached = references?.vibe(vibe.bytes, config.model, vibe.info)
            val encoded = cached ?: encodeVibe(config, vibe.bytes, vibe.info).also { references?.putVibe(vibe.bytes, config.model, vibe.info, it) }
            vibe.copy(bytes = encoded)
        }
    }

    /** /ai/encode-vibe：返回编码后的 vibe 数据（二进制）。也走同一个账户的排队。 */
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
     * OpenAI 的遮罩约定是「透明的地方重绘」，WebUI 是「白的地方重绘」，这里按亮度翻成前者：
     * 涂过的地方变全透明，没涂的地方变不透明黑。
     */
    private fun openAiMask(mask: ByteArray): ByteArray {
        val src = android.graphics.BitmapFactory.decodeByteArray(mask, 0, mask.size) ?: return mask
        val out = android.graphics.Bitmap.createBitmap(src.width, src.height, android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                val pixel = src.getPixel(x, y)
                val bright = (android.graphics.Color.red(pixel) + android.graphics.Color.green(pixel) + android.graphics.Color.blue(pixel)) / 3
                out.setPixel(x, y, if (bright > 127) android.graphics.Color.TRANSPARENT else android.graphics.Color.BLACK)
            }
        }
        return java.io.ByteArrayOutputStream().use { stream ->
            out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            stream.toByteArray()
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

    /** Gemini 生图；[edit] 不为空时底图作为一段 inlineData 放在文字前面（没有遮罩参数，局部重绘在入口拦下了）。 */
    private fun gemini(config: ImageConfig, prompt: String, edit: ImageEdit? = null): ByteArray {
        val parts = buildList {
            edit?.let { add(buildJsonObject { putJsonObject("inlineData") { put("mimeType", mime(it.image)); put("data", b64(it.image)) } }) }
            add(buildJsonObject { put("text", prompt) })
        }
        val body = buildJsonObject {
            put("contents", JsonArray(listOf(buildJsonObject { put("parts", JsonArray(parts)) })))
            putJsonObject("generationConfig") {
                put("responseModalities", JsonArray(listOf(JsonPrimitive("IMAGE"))))
                putJsonObject("imageConfig") { put("aspectRatio", ImageFormats.geminiAspect(config.size)) }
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
