package dev.gorp.app.data.llm

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.ImageConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 对话协议：服务商只是预设，真正决定请求格式的是这个，服务里可以单独改，见 [Service.protocol]。 */
enum class Provider(val label: String, val defaultBaseUrl: String, val defaultModel: String) {
    OPENAI("OpenAI Chat Completions", "https://api.deepseek.com", "deepseek-chat"),
    RESPONSES("OpenAI Responses", "https://api.openai.com/v1", "gpt-5"),
    CLAUDE("Anthropic Messages", "https://api.anthropic.com", "claude-sonnet-5-5"),
    GEMINI("Gemini", "https://generativelanguage.googleapis.com", "gemini-2.5-pro"),
}

/**
 * 思考强度，档位和 SillyTavern 一样。OpenAI 两种协议直接传 effort（最低是 minimal，最高也是 high）；
 * Claude 按最大输出的比例给 budget_tokens（至少 1024）；Gemini 给 thinkingBudget。
 */
enum class Reasoning(val label: String, val effort: String, val share: Double, val gemini: Int) {
    MIN("最低", "minimal", 0.0, 128),
    LOW("低", "low", 0.1, 1024),
    MEDIUM("中", "medium", 0.25, 8192),
    HIGH("高", "high", 0.5, 16384),
    MAX("最高", "high", 0.95, 24576),
}

/** 发请求用的模型配置，由 [Service] 里的一个聊天模型展开而来。[keyless] 是本地服务，不填 Key 也能用。 */
data class ModelConfig(
    val provider: Provider = Provider.OPENAI,
    val baseUrl: String = provider.defaultBaseUrl,
    val model: String = provider.defaultModel,
    val apiKey: String = "",
    val temperature: Double? = null,
    val maxTokens: Int = 4096,
    val id: String = "",
    /** 列表里显示的名字，空时用模型名。 */
    val name: String = "",
    val keyless: Boolean = false,
    /** 思考强度，空是「自动」：不传，交给服务端。 */
    val reasoning: Reasoning? = null,
    /** 上下文长度（token），0 不限；超出时从最早的聊天记录删起，留出 [maxTokens] 给回复。 */
    val contextSize: Int = 0,
) {
    val ready get() = baseUrl.isNotBlank() && model.isNotBlank() && (apiKey.isNotBlank() || keyless)
    val label get() = name.ifBlank { model }
}

/**
 * 模型服务：只在这一处填服务商、地址和 Key，下面挂聊天模型和生图模型；别处都从这里展开出的列表里挑。
 * 整份列表存成 JSON 放 SharedPreferences，API Key 用 Android Keystore 的 AES-GCM 加密后再存。{{user}} 的名字也放这里。
 */
class ModelSettings(context: Context) {
    private val prefs = context.getSharedPreferences("model", Context.MODE_PRIVATE)
    private val legacyImages = context.getSharedPreferences("image", Context.MODE_PRIVATE)
    private val all = MutableStateFlow(load())
    private val fallback = MutableStateFlow(prefs.getString(DEFAULT, null))
    private val name = MutableStateFlow(prefs.getString(USER, null).orEmpty())
    private val description = MutableStateFlow(prefs.getString(PERSONA, null).orEmpty())
    private val list = MutableStateFlow(all.value.flatMap { it.text() })
    private val pictures = MutableStateFlow(all.value.flatMap { it.images() })
    private val vectors = MutableStateFlow(all.value.flatMap { it.retrieval(ModelKind.EMBEDDING) })
    private val rankers = MutableStateFlow(all.value.flatMap { it.retrieval(ModelKind.RERANK) })
    private val speakers = MutableStateFlow(all.value.flatMap { it.retrieval(ModelKind.TTS) })
    private val defaultVector = MutableStateFlow(prefs.getString(DEFAULT_EMBEDDING, null))
    private val defaultRanker = MutableStateFlow(prefs.getString(DEFAULT_RERANK, null))
    private val defaultSpeaker = MutableStateFlow(prefs.getString(DEFAULT_TTS, null))

    val services: StateFlow<List<Service>> = all
    /** 所有服务里的向量模型和重排模型，给检索用。 */
    val embeddings: StateFlow<List<RetrievalConfig>> = vectors
    val rerankers: StateFlow<List<RetrievalConfig>> = rankers
    val voices: StateFlow<List<RetrievalConfig>> = speakers
    val defaultEmbeddingId: StateFlow<String?> = defaultVector
    val defaultRerankId: StateFlow<String?> = defaultRanker
    val defaultVoiceId: StateFlow<String?> = defaultSpeaker

    /** 默认向量模型、重排模型；没有时为空，检索就退回关键词。 */
    fun embedding(id: String? = null): RetrievalConfig? = pick(vectors.value, id ?: defaultVector.value)
    fun reranker(id: String? = null): RetrievalConfig? = pick(rankers.value, id ?: defaultRanker.value)
    fun voice(id: String? = null): RetrievalConfig? = pick(speakers.value, id ?: defaultSpeaker.value)

    private fun pick(list: List<RetrievalConfig>, id: String?) = list.firstOrNull { it.id == id } ?: list.firstOrNull()

    fun setDefaultEmbedding(id: String?) {
        prefs.edit().putString(DEFAULT_EMBEDDING, id).apply()
        defaultVector.value = id
    }

    fun setDefaultRerank(id: String?) {
        prefs.edit().putString(DEFAULT_RERANK, id).apply()
        defaultRanker.value = id
    }

    fun setDefaultVoice(id: String?) {
        prefs.edit().putString(DEFAULT_TTS, id).apply()
        defaultSpeaker.value = id
    }

    /** 所有服务里的聊天模型。 */
    val profiles: StateFlow<List<ModelConfig>> = list
    /** 所有服务里的生图模型，[dev.gorp.app.data.image.ImageSettings] 从这里取。 */
    val imageProfiles: StateFlow<List<ImageConfig>> = pictures
    val defaultId: StateFlow<String?> = fallback
    /** {{user}} 的名字。 */
    val userName: StateFlow<String> = name
    val persona: StateFlow<String> = description

    /** 默认模型；一个都没有时是空配置（ready 为 false）。 */
    val config: ModelConfig get() = byId(fallback.value) ?: list.value.firstOrNull() ?: ModelConfig()

    /** [id] 对应的模型，找不到（没指定或已删）时用默认。 */
    fun resolve(id: String?): ModelConfig = byId(id) ?: config

    private fun byId(id: String?) = id?.let { wanted -> list.value.firstOrNull { it.id == wanted } }

    /** 新增或覆盖一个服务。还没有默认聊天模型时取第一个。 */
    fun save(service: Service) {
        val saved = service.copy(
            name = service.name.trim(),
            baseUrl = service.baseUrl.trim().trimEnd('/'),
            apiKey = service.apiKey.trim(),
            models = service.models.map { it.copy(model = it.model.trim()) }.filter { it.model.isNotEmpty() }.distinctBy { it.model to it.kind },
        )
        val current = all.value
        persist(if (current.any { it.id == saved.id }) current.map { if (it.id == saved.id) saved else it } else current + saved)
        if (byId(fallback.value) == null) setDefault(list.value.firstOrNull()?.id)
    }

    fun delete(id: String) {
        persist(all.value.filterNot { it.id == id })
        if (byId(fallback.value) == null) setDefault(list.value.firstOrNull()?.id)
    }

    /**
     * 存一个模型：挂到 [connection] 下（连同对连接的修改），[extra] 是一起加进去的其他模型。
     * 原来挂在别的连接下就从那边移走，那边空了连接也删掉。
     */
    fun saveModel(connection: Service, model: ServiceModel, extra: List<ServiceModel> = emptyList()) {
        val stored = all.value.firstOrNull { it.id == connection.id }?.models ?: connection.models
        persist(without(model.id, keep = connection.id))
        save(connection.copy(models = stored.filterNot { it.id == model.id } + model + extra))
    }

    fun deleteModel(id: String) {
        persist(without(id))
        if (byId(fallback.value) == null) setDefault(list.value.firstOrNull()?.id)
    }

    private fun without(model: String, keep: String? = null) = all.value.mapNotNull { service ->
        if (service.id == keep || service.models.none { it.id == model }) service
        else service.copy(models = service.models.filterNot { it.id == model }).takeIf { it.models.isNotEmpty() }
    }

    fun setDefault(id: String?) {
        prefs.edit().putString(DEFAULT, id).apply()
        fallback.value = id
    }

    fun setUserName(value: String) {
        prefs.edit().putString(USER, value.trim()).apply()
        name.value = value.trim()
    }

    /** 玩家人设，对应 SillyTavern 的 Persona Description：预设里的 personaDescription 位置和 {{persona}} 宏用它。 */
    fun setPersona(value: String) {
        prefs.edit().putString(PERSONA, value).apply()
        description.value = value
    }

    private fun persist(services: List<Service>) {
        write(services)
        all.value = services
        list.value = services.flatMap { it.text() }
        pictures.value = services.flatMap { it.images() }
        vectors.value = services.flatMap { it.retrieval(ModelKind.EMBEDDING) }
        rankers.value = services.flatMap { it.retrieval(ModelKind.RERANK) }
        speakers.value = services.flatMap { it.retrieval(ModelKind.TTS) }
    }

    /** 服务列表的 JSON；[key] 决定 Key 怎么写（存盘时是 Keystore 密文，导出 API 配置时是空串）。 */
    private fun toJson(services: List<Service>, key: (String) -> String): JsonArray =
        JsonArray(
            services.map { service ->
                buildJsonObject {
                    put("id", service.id)
                    put("vendor", service.vendor)
                    service.protocol?.let { put("protocol", it.name) }
                    put("name", service.name)
                    put("baseUrl", service.baseUrl)
                    put("apiKey", if (service.apiKey.isEmpty()) "" else key(service.apiKey))
                    put(
                        "models",
                        JsonArray(
                            service.models.map { model ->
                                buildJsonObject {
                                    put("id", model.id)
                                    put("model", model.model)
                                    put("kind", model.kind.name)
                                    model.temperature?.let { put("temperature", it) }
                                    put("maxTokens", model.maxTokens)
                                    put("size", model.size)
                                    put("style", model.style)
                                    put("workflow", model.workflow)
                                    if (model.kind == ModelKind.IMAGE) {
                                        put("steps", model.tuning.steps)
                                        put("cfg", model.tuning.cfg)
                                        put("sampler", model.tuning.sampler)
                                        put("quality", model.tuning.quality)
                                        put("uc", model.tuning.uc.name)
                                        put("interval", model.tuning.interval)
                                    }
                                    model.reasoning?.let { put("reasoning", it.name) }
                                    put("contextSize", model.contextSize)
                                    put("voice", model.voice)
                                }
                            },
                        ),
                    )
                }
            },
        )

    private fun write(services: List<Service>) {
        prefs.edit().putString(SERVICES, toJson(services) { encrypt(it) }.toString()).apply()
    }

    /** 导出用：服务、模型、地址、参数和默认模型选择（聊天 / 向量 / 重排 / 语音），一个 Key 都不带。 */
    fun exportJson(): String {
        val defaults = JsonObject(
            buildMap {
                fallback.value?.let { put("chat", JsonPrimitive(it)) }
                defaultVector.value?.let { put("embedding", JsonPrimitive(it)) }
                defaultRanker.value?.let { put("rerank", JsonPrimitive(it)) }
                defaultSpeaker.value?.let { put("tts", JsonPrimitive(it)) }
            },
        )
        return JsonObject(mapOf("services" to toJson(all.value) { "" }, "defaults" to defaults)).toString()
    }

    /** 玩家名字（{{user}}）和人设。 */
    fun profileJson(): String = JsonObject(mapOf("userName" to JsonPrimitive(name.value), "persona" to JsonPrimitive(description.value))).toString()

    fun hasProfile(): Boolean = name.value.isNotBlank() || description.value.isNotBlank()

    /** 覆盖：直接换成导入的（导入的是空的不动本机）；跳过 / 保留两份：只给本机还空着的项补上。 */
    fun importProfile(text: String, policy: dev.gorp.app.data.transfer.ConflictPolicy) {
        val obj = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
        val incomingName = (obj["userName"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val incomingPersona = (obj["persona"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val overwrite = policy == dev.gorp.app.data.transfer.ConflictPolicy.OVERWRITE
        if (incomingName.isNotBlank() && (overwrite || name.value.isBlank())) setUserName(incomingName)
        if (incomingPersona.isNotBlank() && (overwrite || description.value.isBlank())) setPersona(incomingPersona)
    }

    /** 明文 Key（服务 id → Key），只读 [ids] 里的服务：用户勾了哪些模型，就只读它们所属服务的 Key，其余的一个都不碰。 */
    fun serviceKeys(ids: Set<String>): Map<String, String> = all.value.filter { it.id in ids && it.apiKey.isNotEmpty() }.associate { it.id to it.apiKey }

    /**
     * 导入导出的服务列表。同 id 的按 [policy]：覆盖（本机的 Key 保留，除非带了新 Key）、跳过（只给没有 Key 的补上）、
     * 保留两份（换新 id 另存一份）。返回处理了几个服务。
     */
    fun localServiceIds(): Set<String> = all.value.map { it.id }.toSet()

    fun importJson(text: String, policy: dev.gorp.app.data.transfer.ConflictPolicy, keys: Map<String, String>): dev.gorp.app.data.transfer.ApiResult {
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull()
        // 新格式是 {services, defaults}；只有服务数组的也认。
        val array = (root as? JsonArray) ?: ((root as? JsonObject)?.get("services") as? JsonArray) ?: return dev.gorp.app.data.transfer.ApiResult()
        val defaults = (root as? JsonObject)?.get("defaults") as? JsonObject
        val results = mutableListOf<dev.gorp.app.data.transfer.ApiServiceResult>()
        for (incoming in parse(array)) {
            val local = all.value.firstOrNull { it.id == incoming.id }
            // 空 Key 永远不覆盖本机已有的 Key：导入的 Key 为空就保留本机的。
            val key = keys[incoming.id].orEmpty().trim()
            val action = dev.gorp.app.data.transfer.Transfer.serviceAction(local != null, policy)
            val names = incoming.models.map { it.model }
            val saved: Service = when (action) {
                dev.gorp.app.data.transfer.Action.ADD -> incoming.copy(apiKey = key).also { save(it) }
                // 跳过：服务和模型不动，只在本机还没有 Key、导入带了 Key 时补上。
                dev.gorp.app.data.transfer.Action.SKIP -> {
                    val current = local!!
                    if (key.isNotEmpty() && current.apiKey.isEmpty()) current.copy(apiKey = key).also { save(it) } else current
                }
                // 保留两份：换新 id 另存一份「(导入)」；没带 Key 就沿用本机同一服务的 Key。
                dev.gorp.app.data.transfer.Action.KEEP_BOTH -> incoming.copy(
                    id = java.util.UUID.randomUUID().toString(), name = incoming.name + " (导入)", apiKey = key.ifEmpty { local!!.apiKey },
                    models = incoming.models.map { it.copy(id = java.util.UUID.randomUUID().toString()) },
                ).also { save(it) }
                // 覆盖：同 id 的模型换成导入的，本机有而导入里没有的模型留着（只导入了服务下的一部分模型时不能把其余的删了）。
                dev.gorp.app.data.transfer.Action.OVERWRITE -> {
                    val current = local!!
                    incoming.copy(apiKey = key.ifEmpty { current.apiKey }, models = current.models.filter { m -> incoming.models.none { it.id == m.id } } + incoming.models).also { save(it) }
                }
            }
            results += dev.gorp.app.data.transfer.ApiServiceResult(incoming.id, incoming.label, action, names, missingKey = saved.missingKey)
        }
        // 默认模型选择：引用的模型在本机存在才设（保留两份时模型 id 换过了，不设）；覆盖直接换，其余只补空着的。
        if (defaults != null && policy != dev.gorp.app.data.transfer.ConflictPolicy.KEEP_BOTH) {
            val overwrite = policy == dev.gorp.app.data.transfer.ConflictPolicy.OVERWRITE
            fun wanted(key: String) = (defaults[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            wanted("chat")?.takeIf { id -> list.value.any { it.id == id } && (overwrite || byId(fallback.value) == null) }?.let { setDefault(it) }
            wanted("embedding")?.takeIf { id -> vectors.value.any { it.id == id } && (overwrite || defaultVector.value == null) }?.let { setDefaultEmbedding(it) }
            wanted("rerank")?.takeIf { id -> rankers.value.any { it.id == id } && (overwrite || defaultRanker.value == null) }?.let { setDefaultRerank(it) }
            wanted("tts")?.takeIf { id -> speakers.value.any { it.id == id } && (overwrite || defaultSpeaker.value == null) }?.let { setDefaultVoice(it) }
        }
        return dev.gorp.app.data.transfer.ApiResult(results)
    }

    private fun load(): List<Service> {
        val stored = prefs.getString(SERVICES, null) ?: return migrate()
        val array = runCatching { Json.parseToJsonElement(stored) as? JsonArray }.getOrNull() ?: return emptyList()
        return parse(array)
    }

    private fun parse(array: JsonArray): List<Service> {
        return array.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val vendor = item.text("vendor") ?: Vendor.CUSTOM
            Service(
                id = item.text("id") ?: return@mapNotNull null,
                vendor = vendor,
                protocol = Provider.entries.firstOrNull { it.name == item.text("protocol") },
                name = item.text("name").orEmpty(),
                baseUrl = item.text("baseUrl") ?: Vendor.of(vendor).baseUrl,
                apiKey = item.text("apiKey")?.takeIf { it.isNotEmpty() }?.let { runCatching { decrypt(it) }.getOrDefault("") }.orEmpty(),
                models = (item["models"] as? JsonArray).orEmpty().mapNotNull { entry ->
                    val model = entry as? JsonObject ?: return@mapNotNull null
                    ServiceModel(
                        id = model.text("id") ?: return@mapNotNull null,
                        model = model.text("model") ?: return@mapNotNull null,
                        // 早期版本只存了 image 布尔值。
                        kind = ModelKind.entries.firstOrNull { it.name == model.text("kind") } ?: if ((model["image"] as? JsonPrimitive)?.booleanOrNull == true) ModelKind.IMAGE else ModelKind.CHAT,
                        temperature = (model["temperature"] as? JsonPrimitive)?.doubleOrNull,
                        maxTokens = (model["maxTokens"] as? JsonPrimitive)?.intOrNull ?: 4096,
                        size = model.text("size") ?: "1024x1024",
                        style = model.text("style").orEmpty(),
                        workflow = model.text("workflow").orEmpty(),
                        reasoning = Reasoning.entries.firstOrNull { it.name == model.text("reasoning") },
                        contextSize = (model["contextSize"] as? JsonPrimitive)?.intOrNull ?: 0,
                        voice = model.text("voice").orEmpty(),
                        tuning = dev.gorp.app.data.image.ImageTuning(
                            steps = (model["steps"] as? JsonPrimitive)?.intOrNull ?: 0,
                            cfg = (model["cfg"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                            sampler = model.text("sampler").orEmpty(),
                            quality = (model["quality"] as? JsonPrimitive)?.booleanOrNull ?: true,
                            uc = dev.gorp.app.data.image.NaiUc.of(model.text("uc")),
                            interval = (model["interval"] as? JsonPrimitive)?.intOrNull ?: dev.gorp.app.data.image.NovelAi.DEFAULT_INTERVAL,
                        ),
                    )
                },
            )
        }
    }

    /** 第一次用新版：把旧的模型列表和插图列表并成服务存下来，旧数据留着不删。 */
    private fun migrate(): List<Service> {
        val services = Service.migrate(oldText(), oldImages())
        if (services.isNotEmpty()) write(services)
        return services
    }

    private fun oldText(): List<ModelConfig> {
        val stored = prefs.getString(PROFILES, null) ?: return legacy()
        val array = runCatching { Json.parseToJsonElement(stored) as? JsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val provider = Provider.entries.firstOrNull { it.name == item.text("provider") } ?: Provider.OPENAI
            ModelConfig(
                provider = provider,
                baseUrl = item.text("baseUrl") ?: provider.defaultBaseUrl,
                model = item.text("model") ?: provider.defaultModel,
                apiKey = item.text("apiKey")?.takeIf { it.isNotEmpty() }?.let { runCatching { decrypt(it) }.getOrDefault("") }.orEmpty(),
                temperature = (item["temperature"] as? JsonPrimitive)?.doubleOrNull,
                maxTokens = (item["maxTokens"] as? JsonPrimitive)?.intOrNull ?: 4096,
                id = item.text("id") ?: return@mapNotNull null,
                name = item.text("name").orEmpty(),
            )
        }
    }

    private fun oldImages(): List<ImageConfig> {
        val stored = legacyImages.getString(PROFILES, null) ?: return emptyList()
        val array = runCatching { Json.parseToJsonElement(stored) as? JsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val api = ImageApi.entries.firstOrNull { it.name == item.text("api") } ?: ImageApi.OPENAI
            ImageConfig(
                api = api,
                baseUrl = item.text("baseUrl") ?: api.defaultBaseUrl,
                model = item.text("model") ?: api.defaultModel,
                apiKey = item.text("apiKey")?.takeIf { it.isNotEmpty() }?.let { runCatching { decrypt(it, IMAGE_ALIAS) }.getOrDefault("") }.orEmpty(),
                size = item.text("size") ?: "1024x1024",
                style = item.text("style").orEmpty(),
                workflow = item.text("workflow").orEmpty(),
                id = item.text("id") ?: return@mapNotNull null,
                name = item.text("name").orEmpty(),
            )
        }
    }

    /** 更早的版本只存一个模型的平铺字段。 */
    private fun legacy(): List<ModelConfig> {
        val model = prefs.getString("model", null) ?: return emptyList()
        val provider = prefs.getString("provider", null)?.let { name -> Provider.entries.firstOrNull { it.name == name } } ?: Provider.OPENAI
        val config = ModelConfig(
            provider = provider,
            baseUrl = prefs.getString("baseUrl", null) ?: provider.defaultBaseUrl,
            model = model,
            apiKey = prefs.getString("apiKey", null)?.takeIf { it.isNotEmpty() }?.let { runCatching { decrypt(it) }.getOrDefault("") }.orEmpty(),
            temperature = prefs.getString("temperature", null)?.toDoubleOrNull(),
            maxTokens = prefs.getInt("maxTokens", 4096),
            id = UUID.randomUUID().toString(),
        )
        prefs.edit().putString(DEFAULT, config.id).apply()
        return listOf(config)
    }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun key(alias: String = ALIAS): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(stored: String, alias: String = ALIAS): String {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key(alias), GCMParameterSpec(128, bytes, 0, IV)) }
        return String(cipher.doFinal(bytes, IV, bytes.size - IV))
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "gorp-api-key"
        const val IMAGE_ALIAS = "gorp-image-key"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV = 12
        const val PROFILES = "profiles"
        const val SERVICES = "services"
        const val DEFAULT = "default"
        const val DEFAULT_EMBEDDING = "defaultEmbedding"
        const val DEFAULT_RERANK = "defaultRerank"
        const val DEFAULT_TTS = "defaultTts"
        const val USER = "userName"
        const val PERSONA = "persona"
    }
}
