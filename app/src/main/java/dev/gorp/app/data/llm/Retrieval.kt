package dev.gorp.app.data.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 向量和重排的请求格式。大多数家（OpenAI、Jina、硅基流动、智谱、百炼、Ollama…）是 OpenAI 的 /embeddings
 * 和 Jina 式的 /rerank；Gemini、Cohere v2、Voyage 各有一点不同，这里按服务商分开拼。
 */
object RetrievalWire {
    private val json = Json { ignoreUnknownKeys = true }
    private val JSON_TYPE = "application/json".toMediaType()

    fun embedRequest(config: RetrievalConfig, texts: List<String>): Request {
        val base = config.baseUrl.trimEnd('/')
        val builder = Request.Builder()
        val body = when (config.vendor) {
            "gemini" -> {
                val root = if (Regex("/v\\d+(beta|alpha)?$").containsMatchIn(base)) base else "$base/v1beta"
                builder.url("$root/models/${config.model}:batchEmbedContents").header("x-goog-api-key", config.apiKey)
                buildJsonObject {
                    putJsonArray("requests") {
                        texts.forEach { text ->
                            addJsonObject {
                                put("model", "models/${config.model}")
                                putJsonObject("content") { putJsonArray("parts") { addJsonObject { put("text", text) } } }
                            }
                        }
                    }
                }
            }
            "cohere" -> {
                builder.url("$base/embed").bearer(config)
                buildJsonObject {
                    put("model", config.model)
                    put("input_type", "search_document")
                    putJsonArray("embedding_types") { add(JsonPrimitive("float")) }
                    putJsonArray("texts") { texts.forEach { add(JsonPrimitive(it)) } }
                }
            }
            else -> {
                builder.url("$base/embeddings").bearer(config)
                buildJsonObject {
                    put("model", config.model)
                    putJsonArray("input") { texts.forEach { add(JsonPrimitive(it)) } }
                }
            }
        }
        return builder.post(body.toString().toRequestBody(JSON_TYPE)).build()
    }

    fun parseEmbeddings(config: RetrievalConfig, text: String): List<FloatArray> {
        val root = json.parseToJsonElement(text) as? JsonObject ?: throw IOException("返回的不是 JSON")
        fun vector(element: JsonElement?) = (element as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.floatOrNull }?.toFloatArray()
        return when (config.vendor) {
            "gemini" -> (root["embeddings"] as? JsonArray).orEmpty().mapNotNull { vector((it as? JsonObject)?.get("values")) }
            "cohere" -> ((root["embeddings"] as? JsonObject)?.get("float") as? JsonArray).orEmpty().mapNotNull(::vector)
            else -> (root["data"] as? JsonArray).orEmpty()
                .mapNotNull { it as? JsonObject }
                .sortedBy { (it["index"] as? JsonPrimitive)?.intOrNull ?: 0 }
                .mapNotNull { vector(it["embedding"]) }
        }
    }

    fun rerankRequest(config: RetrievalConfig, query: String, documents: List<String>, top: Int): Request {
        val body = buildJsonObject {
            put("model", config.model)
            put("query", query)
            putJsonArray("documents") { documents.forEach { add(JsonPrimitive(it)) } }
            put(if (config.vendor == "voyage") "top_k" else "top_n", top)
        }
        return Request.Builder().url("${config.baseUrl.trimEnd('/')}/rerank").bearer(config).post(body.toString().toRequestBody(JSON_TYPE)).build()
    }

    /** 返回（原下标, 相关度），按相关度从高到低。Voyage 放在 data 里，其余放在 results 里。 */
    fun parseRerank(text: String): List<Pair<Int, Double>> {
        val root = json.parseToJsonElement(text) as? JsonObject ?: throw IOException("返回的不是 JSON")
        val items = (root["results"] ?: root["data"]) as? JsonArray ?: throw IOException("返回里没有排序结果")
        return items.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val index = (item["index"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val score = (item["relevance_score"] as? JsonPrimitive)?.doubleOrNull ?: (item["score"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
            index to score
        }.sortedByDescending { it.second }
    }

}

/** 检索、语音共用：空 Key 不写 Authorization 头。两个 Wire 以前各复制了一份，改口径容易漏一处。 */
internal fun Request.Builder.bearer(config: RetrievalConfig) = apply {
    if (config.apiKey.isNotBlank()) header("Authorization", "Bearer ${config.apiKey}")
}

/** 调向量和重排模型。 */
class Retrieval(private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build()) {
    suspend fun embed(config: RetrievalConfig, texts: List<String>): List<FloatArray> = withContext(Dispatchers.IO) {
        if (texts.isEmpty()) return@withContext emptyList()
        RetrievalWire.parseEmbeddings(config, call(RetrievalWire.embedRequest(config, texts)))
    }

    suspend fun rerank(config: RetrievalConfig, query: String, documents: List<String>, top: Int = documents.size): List<Pair<Int, Double>> = withContext(Dispatchers.IO) {
        if (documents.isEmpty()) return@withContext emptyList()
        RetrievalWire.parseRerank(call(RetrievalWire.rerankRequest(config, query, documents, top)))
    }

    private fun call(request: Request): String = http.newCall(request).execute().use { response ->
        val text = response.body?.string().orEmpty()
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}：${text.take(200)}")
        text
    }
}
