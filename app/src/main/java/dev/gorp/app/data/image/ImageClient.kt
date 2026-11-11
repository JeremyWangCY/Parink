package dev.gorp.app.data.image

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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
import okhttp3.Response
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
    private val http: OkHttpClient = withWait(OkHttpClient.Builder().build(), ImageWait.DEFAULT),
    private val naiQueue: NaiQueue = NaiQueue.shared,
    /** 参考图库：编码过的 vibe 缓存在这里；null 时每次都重新编码。 */
    private val references: ImageReferences? = null,
    /** 等服务回应的秒数（读超时），失败说明里写的就是它；换一个等待时间用 [waiting]。 */
    private val wait: Int = ImageWait.DEFAULT,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** 按设置里的「等待时间」换一个客户端：共用连接池和拦截器，只改超时（连接 15 秒，读 [seconds] 秒）。 */
    fun waiting(seconds: Int): ImageClient {
        val value = ImageWait.clamp(seconds)
        return if (value == wait) this else ImageClient(withWait(http, value), naiQueue, references, value)
    }

    /**
     * 发一次请求并在 IO 线程读完返回：协程被取消（玩家点停止、这一轮被打断）时同时取消这次 HTTP 调用。
     * 以前直接 execute()，取消协程挡不住阻塞中的请求，要等满读超时才放手；NovelAI 的排队锁也跟着被占住，
     * 停止之后点重试 / 下一张会干等好几分钟。
     */
    private suspend fun <T> send(request: Request, read: (Response) -> T): T = coroutineScope {
        val call = http.newCall(request)
        val work = async(Dispatchers.IO) { call.execute().use(read) }
        try {
            work.await()
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
    }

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
        /**
         * 连接 15 秒；读 [wait] 秒（NovelAI 画完才回响应头，正常 10~50 秒，排队时更久）；
         * 写 60 秒（OkHttp 默认 10 秒，手机上传 vibe / 底图这类几 MB 的请求体会被掐）；整次调用比读多留 30 秒。
         */
        fun withWait(base: OkHttpClient, wait: Int): OkHttpClient = base.newBuilder()
            .connectTimeout(ImageWait.CONNECT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(wait.toLong(), TimeUnit.SECONDS)
            .writeTimeout(ImageWait.WRITE_SECONDS, TimeUnit.SECONDS)
            .callTimeout(wait + 30L, TimeUnit.SECONDS)
            .build()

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

    private suspend fun openAi(config: ImageConfig, prompt: String): ByteArray {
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
        return send(request) { response ->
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

    private suspend fun webui(config: ImageConfig, prompt: String, negative: String, seed: Long?, edit: ImageEdit? = null): ByteArray {
        val (width, height) = editSize(config, edit)
        val body = if (edit == null) ImageFormats.webuiBody(config, prompt, negative, width, height, seed)
        else ImageFormats.webuiEditBody(config, prompt, negative, width, height, seed, b64(edit.image), edit.mask?.let(::b64), edit.strength)
        val request = Request.Builder()
            .url("${config.baseUrl}/sdapi/v1/${if (edit == null) "txt2img" else "img2img"}")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        return send(request) { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw ImageException(httpError(response.code, text))
            val parsed = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            val encoded = ((parsed?.get("images") as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.substringAfter("base64,")
                ?: throw ImageException("接口没有返回图片数据（images）")
            android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        }
    }

    private suspend fun comfy(config: ImageConfig, prompt: String, negative: String, seed: Long?): ByteArray {
        val (width, height) = ImageFormats.size(config.size)
        val graph = ImageFormats.workflow(config.workflow, prompt, negative, width, height, seed ?: ImageOptions.seed(), config.model, config.tuning)
        val body = buildJsonObject { put("prompt", graph) }
        val id = call(comfyRequest(config, "/prompt").post(body.toString().toRequestBody(JSON_TYPE))) { text ->
            ((json.parseToJsonElement(text) as? JsonObject)?.get("prompt_id") as? JsonPrimitive)?.contentOrNull
                ?: throw ImageException("ComfyUI 没有返回 prompt_id：${text.take(200)}")
        }
        // 轮询的总时长至少 5 分钟，等待时间设得更长就按等待时间（以前固定 5 分钟，且 Thread.sleep 停不下来）。
        val deadline = System.currentTimeMillis() + maxOf(TimeUnit.MINUTES.toMillis(5), wait * 1000L)
        while (System.currentTimeMillis() < deadline) {
            delay(1500)
            val file = call(comfyRequest(config, "/history/$id")) { ImageFormats.comfyOutput(json.parseToJsonElement(it), id) }
            if (file != null) {
                val url = "/view?filename=${enc(file.name)}&subfolder=${enc(file.subfolder)}&type=${enc(file.type)}"
                return send(comfyRequest(config, url).build()) { response ->
                    if (!response.isSuccessful) throw ImageException(httpError(response.code, response.body?.string().orEmpty()))
                    response.body?.bytes() ?: throw ImageException("ComfyUI 没有返回图片")
                }
            }
        }
        throw ImageException("ComfyUI 超过 ${maxOf(300, wait)} 秒没出图")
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
            val secrets = listOf(apiKey)
            val attempts = mutableListOf<ImageAttempt>()
            val failures = mutableListOf<NaiTry.Next>()
            for (url in NovelAi.urlsToTry(config.baseUrl)) {
                val started = System.nanoTime()
                val result = naiAttempt(url, shaped, apiKey, NovelAi.isOfficial(config.baseUrl))
                val seconds = (System.nanoTime() - started) / 1e9
                when (result) {
                    is NaiTry.Ok -> { NovelAi.remember(config.baseUrl, url); return@run result.bytes }
                    is NaiTry.Next -> { attempts += ImageAttempt(url, result.note, seconds); failures += result }
                    // 路由是对的、服务端明确拒绝：不再换地址，但同样带上这一次的经过。
                    is NaiTry.Stop -> {
                        attempts += ImageAttempt(url, result.note, seconds)
                        throw ImageFailures.failure(result.kind, wait, attempts, result.code, result.server, secrets)
                    }
                }
            }
            NovelAi.forget(config.baseUrl)
            // 全部失败：有 Key 被拒的先报它，其次限流 / 额度，否则报最后一个。
            val order = listOf(FailKind.KEY, FailKind.LIMITED)
            val main = order.firstNotNullOfOrNull { kind -> failures.lastOrNull { it.kind == kind } } ?: failures.last()
            throw ImageFailures.failure(main.kind, wait, attempts, main.code, main.server, secrets)
        }
    }

    private sealed interface NaiTry {
        class Ok(val bytes: ByteArray) : NaiTry
        /** 这个地址不行，换下一个；[note] 是一句话结果（进详情），[server] 是服务返回的原文。 */
        class Next(val kind: FailKind, val note: String, val code: Int? = null, val server: String = "") : NaiTry
        /** 路由对了、服务端明确拒绝（200 里带错误原因）：到此为止。 */
        class Stop(val kind: FailKind, val note: String, val code: Int? = null, val server: String = "") : NaiTry
    }

    /**
     * 向一个候选地址发一次。网络错误（连接 / 超时）、非 2xx、200 却是网页都算「换下一个」；429 交给排队处理；
     * 200 的 JSON 里带了错误原因（路由是对的、服务端拒绝）直接停。
     */
    private suspend fun naiAttempt(url: String, body: JsonObject, apiKey: String, official: Boolean): NaiTry {
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer $apiKey")
            .apply { if (!official) header("Accept", "*/*") }
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        return try {
            send(request) {
                // 响应头回来后读返回内容也会超时 / 断开：同样算「换下一个」，不能直接抛出去。
                val bytes = try { it.body?.bytes() ?: ByteArray(0) } catch (e: IOException) { return@send netFailure(e, "读返回内容时") }
                val text = String(bytes)
                when {
                    it.code == 429 -> throw NaiRateLimited(NovelAi.retryAfter(it.header("Retry-After")))
                    !it.isSuccessful -> {
                        val kind = when (it.code) { 401, 403 -> FailKind.KEY; 402 -> FailKind.LIMITED; else -> FailKind.HTTP }
                        NaiTry.Next(kind, "HTTP ${it.code}", it.code, text)
                    }
                    else -> when (val reply = ImageFormats.decodeNaiReply(bytes, it.header("Content-Type"))) {
                        is ImageFormats.NaiReply.Image -> NaiTry.Ok(reply.bytes)
                        ImageFormats.NaiReply.Html -> NaiTry.Next(FailKind.HTML, "HTTP ${it.code}：返回了网页", it.code, text)
                        is ImageFormats.NaiReply.Failure -> NaiTry.Stop(FailKind.UNKNOWN, "HTTP ${it.code}：" + reply.message.take(80), it.code, reply.message)
                    }
                }
            }
        } catch (e: ImageException) {
            throw e
        } catch (e: IOException) {
            netFailure(e, "")
        }
    }

    /** 网络层失败（连不上 / 超时）归类，并记下一句结果。 */
    private fun netFailure(e: IOException, phase: String): NaiTry.Next {
        val kind = ImageFailures.kindOf(e)
        val what = if (kind == FailKind.TIMEOUT) "超时（${wait} 秒没有回应）" else "网络错误：${e.message ?: e.javaClass.simpleName}"
        return NaiTry.Next(kind, phase + what)
    }

    /** gpt-image / DALL·E 2 的编辑接口：multipart 传底图，带遮罩时只改透明处（遮罩由 [openAiMask] 翻成 OpenAI 的约定）。 */
    private suspend fun openAiEdit(config: ImageConfig, prompt: String, edit: ImageEdit): ByteArray {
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
        return send(request) { response ->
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
            send(request) { response ->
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
        send(request) { response ->
            val text = response.body?.string().orEmpty()
            when {
                response.code == 401 -> throw ImageException("API Key 无效（401）")
                !response.isSuccessful -> throw ImageException(httpError(response.code, text).take(120))
                else -> NovelAi.anlas(text) ?: throw ImageException("返回里没有 Anlas")
            }
        }
    }

    /** Gemini 生图；[edit] 不为空时底图作为一段 inlineData 放在文字前面（没有遮罩参数，局部重绘在入口拦下了）。 */
    private suspend fun gemini(config: ImageConfig, prompt: String, edit: ImageEdit? = null): ByteArray {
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

    private suspend fun <T> call(builder: Request.Builder, read: (String) -> T): T = call(builder.build(), read)

    private suspend fun <T> call(request: Request, read: (String) -> T): T = send(request) { response ->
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
