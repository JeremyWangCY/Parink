package dev.gorp.app.data.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/** 合成出来的音频。[format] 是 mp3，或 Gemini 的 pcm（24kHz 16 位单声道）。 */
class Audio(val bytes: ByteArray, val format: String)

/**
 * 语音（TTS）的请求格式。大多数家（OpenAI、硅基流动、自定义中转）是 OpenAI 的 /audio/speech，直接回音频；
 * Gemini 走 generateContent 要 AUDIO 输出，回 base64 的 PCM；MiniMax 是 /t2a_v2，回十六进制的音频。
 */
object SpeechWire {
    private val json = Json { ignoreUnknownKeys = true }
    private val JSON_TYPE = "application/json".toMediaType()

    fun request(config: RetrievalConfig, text: String): Request {
        val base = config.baseUrl.trimEnd('/')
        val builder = Request.Builder()
        val body = when (config.vendor) {
            "gemini" -> {
                val root = if (Regex("/v\\d+(beta|alpha)?$").containsMatchIn(base)) base else "$base/v1beta"
                builder.url("$root/models/${config.model}:generateContent").header("x-goog-api-key", config.apiKey)
                buildJsonObject {
                    putJsonArray("contents") { addJsonObject { putJsonArray("parts") { addJsonObject { put("text", text) } } } }
                    putJsonObject("generationConfig") {
                        putJsonArray("responseModalities") { add(JsonPrimitive("AUDIO")) }
                        putJsonObject("speechConfig") {
                            putJsonObject("voiceConfig") { putJsonObject("prebuiltVoiceConfig") { put("voiceName", config.voice.ifBlank { "Kore" }) } }
                        }
                    }
                }
            }
            "minimax" -> {
                builder.url("$base/t2a_v2").bearer(config)
                buildJsonObject {
                    put("model", config.model)
                    put("text", text)
                    put("stream", false)
                    putJsonObject("voice_setting") { put("voice_id", config.voice.ifBlank { "female-shaonv" }) }
                    putJsonObject("audio_setting") { put("format", "mp3") }
                }
            }
            else -> {
                builder.url("$base/audio/speech").bearer(config)
                buildJsonObject {
                    put("model", config.model)
                    put("input", text)
                    put("voice", config.voice.ifBlank { "alloy" })
                    put("response_format", "mp3")
                }
            }
        }
        return builder.post(body.toString().toRequestBody(JSON_TYPE)).build()
    }

    fun parse(config: RetrievalConfig, bytes: ByteArray): Audio = when (config.vendor) {
        "gemini" -> {
            val root = json.parseToJsonElement(bytes.decodeToString()) as? JsonObject ?: throw IOException("返回的不是 JSON")
            val candidate = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
            val parts = ((candidate?.get("content") as? JsonObject)?.get("parts") as? JsonArray).orEmpty()
            val data = parts.firstNotNullOfOrNull { ((it as? JsonObject)?.get("inlineData") as? JsonObject)?.get("data") as? JsonPrimitive }?.contentOrNull
                ?: throw IOException("返回里没有音频")
            Audio(Base64.getDecoder().decode(data), "pcm")
        }
        "minimax" -> {
            val root = json.parseToJsonElement(bytes.decodeToString()) as? JsonObject ?: throw IOException("返回的不是 JSON")
            val hex = ((root["data"] as? JsonObject)?.get("audio") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                ?: throw IOException(((root["base_resp"] as? JsonObject)?.get("status_msg") as? JsonPrimitive)?.contentOrNull ?: "返回里没有音频")
            Audio(ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, "mp3")
        }
        else -> Audio(bytes, "mp3")
    }

    private fun Request.Builder.bearer(config: RetrievalConfig) = apply { if (config.apiKey.isNotBlank()) header("Authorization", "Bearer ${config.apiKey}") }
}

/** 调语音模型。 */
class Speech(private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(90, TimeUnit.SECONDS).build()) {
    suspend fun speak(config: RetrievalConfig, text: String): Audio = withContext(Dispatchers.IO) {
        http.newCall(SpeechWire.request(config, text)).execute().use { response ->
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}：${bytes.decodeToString().take(200)}")
            SpeechWire.parse(config, bytes)
        }
    }
}
