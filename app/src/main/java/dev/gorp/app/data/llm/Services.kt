package dev.gorp.app.data.llm

import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.ImageConfig
import dev.gorp.app.data.image.ImageTuning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** 模型的用途。向量和重排给检索用：向量把文字变成向量，重排给候选段落按相关度打分；语音是 TTS。 */
enum class ModelKind(val label: String) { CHAT("对话"), IMAGE("生图"), EMBEDDING("向量"), RERANK("重排"), TTS("语音") }

/**
 * 服务商目录：选一家就带出地址和协议，只需填 Key。[protocol] 为空的不能对话，[image] 为空的不能生图，
 * [embedding] 和 [rerank] 表示有没有向量、重排接口。没列出来的用「自定义」，填任意 OpenAI 兼容地址。
 */
data class Vendor(
    val id: String,
    val label: String,
    val protocol: Provider?,
    val image: ImageApi?,
    val baseUrl: String,
    val suggested: List<String> = emptyList(),
    val needsKey: Boolean = true,
    val embedding: Boolean = false,
    val rerank: Boolean = false,
    val tts: Boolean = false,
) {
    val kinds: List<ModelKind> get() = listOfNotNull(
        ModelKind.CHAT.takeIf { protocol != null },
        ModelKind.IMAGE.takeIf { image != null },
        ModelKind.EMBEDDING.takeIf { embedding },
        ModelKind.RERANK.takeIf { rerank },
        ModelKind.TTS.takeIf { tts },
    )

    companion object {
        val all = listOf(
            Vendor("deepseek", "DeepSeek", Provider.OPENAI, null, "https://api.deepseek.com", listOf("deepseek-chat", "deepseek-reasoner")),
            Vendor("openai", "OpenAI", Provider.OPENAI, ImageApi.OPENAI, "https://api.openai.com/v1", listOf("gpt-image-1", "text-embedding-3-small", "text-embedding-3-large", "gpt-4o-mini-tts"), embedding = true, tts = true),
            Vendor("anthropic", "Anthropic Claude", Provider.CLAUDE, null, "https://api.anthropic.com", listOf("claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5")),
            Vendor("gemini", "Google Gemini", Provider.GEMINI, ImageApi.GEMINI, "https://generativelanguage.googleapis.com/v1beta", listOf("gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-image", "gemini-embedding-001", "gemini-2.5-flash-preview-tts"), embedding = true, tts = true),
            Vendor("openrouter", "OpenRouter", Provider.OPENAI, null, "https://openrouter.ai/api/v1"),
            Vendor("qwen", "通义千问（百炼）", Provider.OPENAI, null, "https://dashscope.aliyuncs.com/compatible-mode/v1", listOf("qwen-max", "qwen-plus", "qwen-turbo", "text-embedding-v4"), embedding = true),
            Vendor("zhipu", "智谱 GLM", Provider.OPENAI, ImageApi.OPENAI, "https://open.bigmodel.cn/api/paas/v4", listOf("glm-4.6", "glm-4-flash", "cogview-4", "embedding-3", "rerank"), embedding = true, rerank = true),
            Vendor("moonshot", "Kimi（月之暗面）", Provider.OPENAI, null, "https://api.moonshot.cn/v1", listOf("kimi-k2-0905-preview")),
            Vendor("ark", "豆包（火山方舟）", Provider.OPENAI, ImageApi.OPENAI, "https://ark.cn-beijing.volces.com/api/v3", listOf("doubao-seed-1-6-250615", "doubao-seedream-4-0-250828", "doubao-embedding-text-240715"), embedding = true),
            Vendor("minimax", "MiniMax", Provider.OPENAI, null, "https://api.minimaxi.com/v1", listOf("MiniMax-M2", "speech-02-hd"), tts = true),
            Vendor("siliconflow", "硅基流动", Provider.OPENAI, ImageApi.OPENAI, "https://api.siliconflow.cn/v1", listOf("Kwai-Kolors/Kolors", "BAAI/bge-m3", "BAAI/bge-reranker-v2-m3", "FunAudioLLM/CosyVoice2-0.5B"), embedding = true, rerank = true, tts = true),
            Vendor("xai", "xAI Grok", Provider.OPENAI, ImageApi.OPENAI, "https://api.x.ai/v1", listOf("grok-4", "grok-2-image")),
            Vendor("mistral", "Mistral", Provider.OPENAI, null, "https://api.mistral.ai/v1", listOf("mistral-large-latest", "mistral-embed"), embedding = true),
            Vendor("groq", "Groq", Provider.OPENAI, null, "https://api.groq.com/openai/v1"),
            Vendor("jina", "Jina AI", null, null, "https://api.jina.ai/v1", listOf("jina-embeddings-v3", "jina-reranker-v2-base-multilingual"), embedding = true, rerank = true),
            Vendor("voyage", "Voyage AI", null, null, "https://api.voyageai.com/v1", listOf("voyage-3.5", "rerank-2.5"), embedding = true, rerank = true),
            Vendor("cohere", "Cohere", null, null, "https://api.cohere.com/v2", listOf("embed-v4.0", "rerank-v3.5"), embedding = true, rerank = true),
            Vendor("ollama", "Ollama（本地）", Provider.OPENAI, null, "http://127.0.0.1:11434/v1", listOf("nomic-embed-text"), needsKey = false, embedding = true),
            Vendor("lmstudio", "LM Studio（本地）", Provider.OPENAI, null, "http://127.0.0.1:1234/v1", needsKey = false, embedding = true),
            Vendor("novelai", "NovelAI", null, ImageApi.NOVELAI, "https://image.novelai.net", listOf("nai-diffusion-5-full", "nai-diffusion-5-curated", "nai-diffusion-4-5-full", "nai-diffusion-4-5-curated")),
            Vendor("sdwebui", "SD WebUI", null, ImageApi.SD_WEBUI, "http://127.0.0.1:7860", needsKey = false),
            Vendor("comfyui", "ComfyUI", null, ImageApi.COMFYUI, "http://127.0.0.1:8188", needsKey = false),
            Vendor(CUSTOM, "自定义（OpenAI 兼容）", Provider.OPENAI, ImageApi.OPENAI, "", embedding = true, rerank = true, tts = true),
        )

        const val CUSTOM = "custom"

        fun of(id: String): Vendor = all.firstOrNull { it.id == id } ?: all.last()

        /** 旧配置只有协议和地址：地址对得上目录里哪家就算哪家，Claude 和 Gemini 认协议，其余算自定义。 */
        fun guess(baseUrl: String, protocol: Provider? = null, image: ImageApi? = null): Vendor {
            val host = host(baseUrl)
            all.firstOrNull { it.baseUrl.isNotEmpty() && host(it.baseUrl) == host && (protocol == null || it.protocol == protocol) && (image == null || it.image == image) }?.let { return it }
            return when {
                protocol == Provider.CLAUDE -> of("anthropic")
                protocol == Provider.GEMINI || image == ImageApi.GEMINI -> of("gemini")
                image == ImageApi.NOVELAI -> of("novelai")
                image == ImageApi.SD_WEBUI -> of("sdwebui")
                image == ImageApi.COMFYUI -> of("comfyui")
                else -> of(CUSTOM)
            }
        }

        private fun host(url: String) = url.substringAfter("://").substringBefore('/').lowercase()
    }
}

/** 服务里的一个模型。温度和最大输出只对对话模型有用，尺寸、风格、工作流只对生图模型有用。 */
data class ServiceModel(
    val id: String = UUID.randomUUID().toString(),
    val model: String,
    val kind: ModelKind = ModelKind.CHAT,
    val temperature: Double? = null,
    val maxTokens: Int = 4096,
    val size: String = "1024x1024",
    val style: String = "",
    val workflow: String = "",
    val reasoning: Reasoning? = null,
    val contextSize: Int = 0,
    /** 语音模型的音色。 */
    val voice: String = "",
    /** 生图模型按后端的出图参数。 */
    val tuning: ImageTuning = ImageTuning(),
)

/** 向量或重排模型的调用配置，见 [Retrieval]。 */
data class RetrievalConfig(
    val kind: ModelKind,
    val vendor: String,
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val id: String,
    val name: String,
    val keyless: Boolean = false,
    val voice: String = "",
) {
    val ready get() = baseUrl.isNotBlank() && model.isNotBlank() && (apiKey.isNotBlank() || keyless)
    val label get() = name.ifBlank { model }
}

/** 一个服务：一家服务商 + 地址 + Key，下面挂多个模型。各处选模型都是从这里挑。 */
data class Service(
    val id: String = UUID.randomUUID().toString(),
    val vendor: String = "deepseek",
    val name: String = "",
    val baseUrl: String = Vendor.of(vendor).baseUrl,
    val apiKey: String = "",
    val models: List<ServiceModel> = emptyList(),
    /** 对话协议；为空时用服务商预设的。中转站常常几种协议都给，在这里改。 */
    val protocol: Provider? = null,
) {
    val kind get() = Vendor.of(vendor)
    val chat: Provider? get() = protocol ?: kind.protocol
    val label get() = name.ifBlank { kind.label }
    val missingKey get() = apiKey.isBlank() && kind.needsKey

    fun text(): List<ModelConfig> = chat?.let { protocol ->
        models.filter { it.kind == ModelKind.CHAT }.map { model ->
            ModelConfig(
                provider = protocol,
                baseUrl = baseUrl,
                model = model.model,
                apiKey = apiKey,
                temperature = model.temperature,
                maxTokens = model.maxTokens,
                reasoning = model.reasoning,
                contextSize = model.contextSize,
                id = model.id,
                name = "$label · ${model.model}",
                keyless = !kind.needsKey,
            )
        }
    }.orEmpty()

    fun images(): List<ImageConfig> = kind.image?.let { api ->
        models.filter { it.kind == ModelKind.IMAGE }.map { model ->
            ImageConfig(
                api = api,
                baseUrl = baseUrl.trimEnd('/'),
                model = model.model,
                apiKey = apiKey.trim(),
                size = model.size,
                style = model.style,
                workflow = model.workflow,
                id = model.id,
                name = "$label · ${model.model}",
                tuning = model.tuning,
            )
        }
    }.orEmpty()

    /** 向量、重排或语音模型；服务商不支持这一类时为空。 */
    fun retrieval(type: ModelKind): List<RetrievalConfig> =
        if (type !in kind.kinds) emptyList()
        else models.filter { it.kind == type }.map { model ->
            RetrievalConfig(type, kind.id, baseUrl.trimEnd('/'), model.model, apiKey, model.id, "$label · ${model.model}", !kind.needsKey, model.voice)
        }

    companion object {
        /**
         * 旧版的模型列表和插图列表搬成服务：同一家、同地址、同 Key 的并成一个服务。
         * 模型沿用旧 id，卡设置里选过的模型不会丢。
         */
        fun migrate(text: List<ModelConfig>, images: List<ImageConfig>): List<Service> {
            val merged = LinkedHashMap<Triple<String, String, String>, Service>()
            fun add(vendor: Vendor, name: String, baseUrl: String, apiKey: String, model: ServiceModel) {
                val key = Triple(vendor.id, baseUrl.trim().trimEnd('/'), apiKey.trim())
                val service = merged[key] ?: Service(vendor = vendor.id, name = name.substringBefore(" · ").takeIf { it.isNotBlank() && it != model.model }.orEmpty(), baseUrl = key.second, apiKey = key.third)
                merged[key] = service.copy(models = service.models + model)
            }
            text.forEach { config ->
                add(Vendor.guess(config.baseUrl, protocol = config.provider), config.name, config.baseUrl, config.apiKey, ServiceModel(config.id, config.model, temperature = config.temperature, maxTokens = config.maxTokens))
            }
            images.forEach { config ->
                add(Vendor.guess(config.baseUrl, image = config.api), config.name, config.baseUrl, config.apiKey, ServiceModel(config.id, config.model, kind = ModelKind.IMAGE, size = config.size, style = config.style, workflow = config.workflow))
            }
            return merged.values.toList()
        }

        /** 按名字猜模型用途；猜出来的这一类服务商不支持时，退回它支持的第一类。 */
        fun guessKind(model: String, vendor: Vendor): ModelKind {
            val guess = when {
                RERANK_HINT.containsMatchIn(model) -> ModelKind.RERANK
                TTS_HINT.containsMatchIn(model) -> ModelKind.TTS
                EMBED_HINT.containsMatchIn(model) -> ModelKind.EMBEDDING
                IMAGE_HINT.containsMatchIn(model) -> ModelKind.IMAGE
                else -> ModelKind.CHAT
            }
            return if (guess in vendor.kinds) guess else vendor.kinds.firstOrNull() ?: ModelKind.CHAT
        }

        private val TTS_HINT = Regex("tts|speech|cosyvoice|voice", RegexOption.IGNORE_CASE)
        private val RERANK_HINT = Regex("rerank", RegexOption.IGNORE_CASE)
        private val EMBED_HINT = Regex("embed|bge-|\\be5-|gte-|^voyage-", RegexOption.IGNORE_CASE)
        private val IMAGE_HINT = Regex("image|imagen|dall-e|seedream|cogview|kolors|flux|stable-diffusion|sdxl|wanx|imagine|banana|diffusion|midjourney", RegexOption.IGNORE_CASE)
    }
}

/** 拉某个服务的可用模型列表：各家 /models 的返回格式不一样，这里统一成模型名。 */
object ModelCatalog {
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun list(service: Service): List<String> = withContext(Dispatchers.IO) {
        val request = request(service) ?: return@withContext service.kind.suggested
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}：${text.take(200)}")
            parse(service.kind, text)
        }
    }

    fun request(service: Service): Request? {
        val base = service.baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return null
        val builder = Request.Builder()
        val kind = service.kind
        return when {
            kind.image == ImageApi.SD_WEBUI -> builder.url("$base/sdapi/v1/sd-models")
            kind.image == ImageApi.COMFYUI -> builder.url("$base/object_info/CheckpointLoaderSimple")
            kind.image == ImageApi.NOVELAI -> return null
            // Voyage 没有列模型的接口；Cohere 的在 v1 下面。
            kind.id == "voyage" -> return null
            kind.id == "cohere" -> builder.url(base.replace(Regex("/v2$"), "/v1") + "/models?page_size=200").header("Authorization", "Bearer ${service.apiKey}")
            service.chat == Provider.CLAUDE -> builder.url(if (base.endsWith("/v1")) "$base/models?limit=100" else "$base/v1/models?limit=100")
                .header("x-api-key", service.apiKey).header("anthropic-version", "2023-06-01")
            service.chat == Provider.GEMINI -> builder.url((if (Regex("/v\\d+(beta|alpha)?$").containsMatchIn(base)) base else "$base/v1beta") + "/models?pageSize=200")
                .header("x-goog-api-key", service.apiKey)
            else -> builder.url("$base/models").apply { if (service.apiKey.isNotBlank()) header("Authorization", "Bearer ${service.apiKey}") }
        }.build()
    }

    fun parse(kind: Vendor, body: String): List<String> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
        fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        val names = when {
            kind.image == ImageApi.SD_WEBUI -> (root as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { item -> item.text("model_name") ?: item.text("title") } }
            kind.image == ImageApi.COMFYUI -> {
                // {"CheckpointLoaderSimple":{"input":{"required":{"ckpt_name":[["a.safetensors",...]]}}}}
                val node = (root as? JsonObject)?.get("CheckpointLoaderSimple") as? JsonObject
                val required = ((node?.get("input") as? JsonObject)?.get("required") as? JsonObject)?.get("ckpt_name") as? JsonArray
                (required?.firstOrNull() as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            }
            // 改了协议的服务（比如中转站走 Gemini 协议）返回格式跟着协议走，所以两种都认。
            else -> ((root as? JsonObject)?.get("data") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.text("id") }
                ?: ((root as? JsonObject)?.get("models") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.text("name")?.removePrefix("models/") }
        }
        return names.orEmpty().distinct().sorted()
    }
}
