package dev.gorp.app.data.llm

import dev.gorp.app.data.image.ImageApi
import dev.gorp.app.data.image.ImageConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServicesTest {
    @Test fun migrationMergesSameEndpointAndKeepsIds() {
        val text = listOf(
            ModelConfig(Provider.OPENAI, "https://relay.example/v1", "chat-a", "k1", id = "a"),
            ModelConfig(Provider.OPENAI, "https://relay.example/v1/", "chat-b", "k1", id = "b", temperature = 0.7),
            ModelConfig(Provider.CLAUDE, "https://api.anthropic.com", "claude-x", "k2", id = "c"),
        )
        val images = listOf(ImageConfig(ImageApi.OPENAI, "https://relay.example/v1", "img-1", "k1", id = "i", size = "832x1216"))
        val services = Service.migrate(text, images)
        assertEquals(2, services.size)
        val relay = services.first()
        assertEquals(Vendor.CUSTOM, relay.vendor)
        assertEquals(listOf("a", "b", "i"), relay.models.map { it.id })
        assertEquals(listOf("a", "b"), relay.text().map { it.id })
        assertEquals(0.7, relay.text()[1].temperature)
        assertEquals("832x1216", relay.images().single().size)
        assertEquals("anthropic", services[1].vendor)
        assertEquals(Provider.CLAUDE, services[1].text().single().provider)
    }

    @Test fun guessesVendorFromHost() {
        assertEquals("deepseek", Vendor.guess("https://api.deepseek.com/v1", Provider.OPENAI).id)
        assertEquals("gemini", Vendor.guess("https://generativelanguage.googleapis.com", Provider.GEMINI).id)
        assertEquals("sdwebui", Vendor.guess("http://192.168.1.5:7860", image = ImageApi.SD_WEBUI).id)
    }

    @Test fun localVendorsWorkWithoutKey() {
        val local = Service(vendor = "ollama", models = listOf(ServiceModel(model = "qwen3")))
        assertFalse(local.missingKey)
        assertTrue(local.text().single().ready)
    }

    @Test fun parsesModelListsPerVendor() {
        assertEquals(listOf("a", "b"), ModelCatalog.parse(Vendor.of("deepseek"), """{"data":[{"id":"b"},{"id":"a"}]}"""))
        assertEquals(listOf("gemini-x"), ModelCatalog.parse(Vendor.of("gemini"), """{"models":[{"name":"models/gemini-x"}]}"""))
        assertEquals(listOf("xl"), ModelCatalog.parse(Vendor.of("sdwebui"), """[{"title":"xl [abc]","model_name":"xl"}]"""))
        assertEquals(
            listOf("a.safetensors"),
            ModelCatalog.parse(Vendor.of("comfyui"), """{"CheckpointLoaderSimple":{"input":{"required":{"ckpt_name":[["a.safetensors"]]}}}}"""),
        )
    }

    @Test fun guessesKindAndFallsBackToWhatVendorSupports() {
        val custom = Vendor.of(Vendor.CUSTOM)
        assertEquals(ModelKind.IMAGE, Service.guessKind("doubao-seedream-4-0", custom))
        assertEquals(ModelKind.EMBEDDING, Service.guessKind("text-embedding-3-small", custom))
        assertEquals(ModelKind.RERANK, Service.guessKind("bge-reranker-v2-m3", custom))
        assertEquals(ModelKind.TTS, Service.guessKind("gpt-4o-mini-tts", custom))
        assertEquals(ModelKind.CHAT, Service.guessKind("deepseek-chat", custom))
        // DeepSeek 只能对话，名字像生图也算对话；Jina 不能对话，退回向量。
        assertEquals(ModelKind.CHAT, Service.guessKind("some-image-model", Vendor.of("deepseek")))
        assertEquals(ModelKind.EMBEDDING, Service.guessKind("jina-clip", Vendor.of("jina")))
    }

    @Test fun protocolOverridesVendorPreset() {
        val relay = Service(vendor = Vendor.CUSTOM, baseUrl = "https://relay.example/v1", apiKey = "k", models = listOf(ServiceModel(model = "m")), protocol = Provider.RESPONSES)
        assertEquals(Provider.RESPONSES, relay.text().single().provider)
        assertEquals(Provider.OPENAI, relay.copy(protocol = null).text().single().provider)
    }

    @Test fun retrievalAndVoiceModelsComeOutPerKind() {
        val service = Service(
            vendor = "siliconflow",
            apiKey = "k",
            models = listOf(
                ServiceModel(model = "BAAI/bge-m3", kind = ModelKind.EMBEDDING),
                ServiceModel(model = "BAAI/bge-reranker-v2-m3", kind = ModelKind.RERANK),
                ServiceModel(model = "FunAudioLLM/CosyVoice2-0.5B", kind = ModelKind.TTS, voice = "alex"),
            ),
        )
        assertEquals(listOf("BAAI/bge-m3"), service.retrieval(ModelKind.EMBEDDING).map { it.model })
        assertEquals(listOf("BAAI/bge-reranker-v2-m3"), service.retrieval(ModelKind.RERANK).map { it.model })
        assertEquals("alex", service.retrieval(ModelKind.TTS).single().voice)
        assertTrue(service.text().isEmpty())
        // DeepSeek 没有向量接口，挂了也不出来。
        assertTrue(service.copy(vendor = "deepseek").retrieval(ModelKind.EMBEDDING).isEmpty())
    }
}

class RetrievalWireTest {
    private fun config(vendor: String, base: String) = RetrievalConfig(ModelKind.EMBEDDING, vendor, base, "m", "k", "id", "")
    private fun body(request: okhttp3.Request) = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject

    @Test fun embedRequestsPerVendor() {
        val openAi = RetrievalWire.embedRequest(config("siliconflow", "https://x/v1/"), listOf("a", "b"))
        assertEquals("https://x/v1/embeddings", openAi.url.toString())
        assertEquals(2, body(openAi)["input"]!!.jsonArray.size)
        val gemini = RetrievalWire.embedRequest(config("gemini", "https://g.example"), listOf("a"))
        assertEquals("https://g.example/v1beta/models/m:batchEmbedContents", gemini.url.toString())
        assertEquals("k", gemini.header("x-goog-api-key"))
        val cohere = RetrievalWire.embedRequest(config("cohere", "https://c/v2"), listOf("a"))
        assertEquals("https://c/v2/embed", cohere.url.toString())
        assertEquals("float", body(cohere)["embedding_types"]!!.jsonArray.single().jsonPrimitive.content)
    }

    @Test fun parsesEmbeddingsInIndexOrder() {
        val vectors = RetrievalWire.parseEmbeddings(config("openai", ""), """{"data":[{"index":1,"embedding":[3,4]},{"index":0,"embedding":[1,2]}]}""")
        assertEquals(listOf(1f, 3f), vectors.map { it[0] })
        assertEquals(2, RetrievalWire.parseEmbeddings(config("gemini", ""), """{"embeddings":[{"values":[1,2]},{"values":[3]}]}""").size)
        assertEquals(1, RetrievalWire.parseEmbeddings(config("cohere", ""), """{"embeddings":{"float":[[1,2]]}}""").size)
    }

    @Test fun rerankUsesTopKForVoyageAndSortsByScore() {
        assertTrue(body(RetrievalWire.rerankRequest(config("voyage", "https://v/v1"), "q", listOf("a"), 1)).containsKey("top_k"))
        assertTrue(body(RetrievalWire.rerankRequest(config("jina", "https://j/v1"), "q", listOf("a"), 1)).containsKey("top_n"))
        assertEquals(listOf(1 to 0.9, 0 to 0.2), RetrievalWire.parseRerank("""{"results":[{"index":0,"relevance_score":0.2},{"index":1,"relevance_score":0.9}]}"""))
        assertEquals(listOf(0 to 0.5), RetrievalWire.parseRerank("""{"data":[{"index":0,"relevance_score":0.5}]}"""))
    }

    @Test fun speechRequestsPerVendor() {
        val voice = RetrievalConfig(ModelKind.TTS, "openai", "https://o/v1", "tts", "k", "id", "", voice = "nova")
        val openAi = SpeechWire.request(voice, "hi")
        assertEquals("https://o/v1/audio/speech", openAi.url.toString())
        assertEquals("nova", body(openAi)["voice"]!!.jsonPrimitive.content)
        assertEquals("https://m/v1/t2a_v2", SpeechWire.request(voice.copy(vendor = "minimax", baseUrl = "https://m/v1"), "hi").url.toString())
        val audio = SpeechWire.parse(voice.copy(vendor = "minimax"), """{"data":{"audio":"4944"}}""".toByteArray())
        assertEquals("ID", audio.bytes.decodeToString())
    }
}

class ProtocolWireTest {
    private fun body(request: okhttp3.Request) = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
    private val prompt = Prompt("sys", listOf(PromptMessage("user", "hi")))

    @Test fun responsesRequestAndStream() {
        val config = ModelConfig(Provider.RESPONSES, "https://o/v1", "gpt", "k", reasoning = Reasoning.HIGH, temperature = 0.5)
        val request = LlmWire.request(config, prompt)
        assertEquals("https://o/v1/responses", request.url.toString())
        val json = body(request)
        assertEquals("sys", json["instructions"]!!.jsonPrimitive.content)
        assertEquals("high", json["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
        assertNull(json["temperature"])
        assertEquals("你", LlmWire.delta(Provider.RESPONSES, """{"type":"response.output_text.delta","delta":"你"}"""))
        assertEquals("stop", LlmWire.finishReason(Provider.RESPONSES, """{"type":"response.completed","response":{"status":"completed"}}"""))
        assertEquals("max_output_tokens", LlmWire.finishReason(Provider.RESPONSES, """{"type":"response.incomplete","response":{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"}}}"""))
    }

    @Test fun responsesToolCallsRoundTrip() {
        val stream = ToolStream(Provider.RESPONSES)
        stream.feed("""{"type":"response.output_text.delta","delta":"好"}""")
        stream.feed("""{"type":"response.output_item.done","item":{"type":"function_call","call_id":"c1","name":"search","arguments":"{\"q\":\"x\"}"}}""")
        stream.feed("""{"type":"response.completed","response":{"status":"completed"}}""")
        val reply = stream.finish()
        assertEquals("好", reply.text)
        assertEquals("x", reply.calls.single().arguments["q"]!!.jsonPrimitive.content)
        val config = ModelConfig(Provider.RESPONSES, "https://o/v1", "gpt", "k")
        val turns = listOf(Turn.Assistant(reply.text, reply.calls, reply.raw), Turn.Results(listOf(reply.calls.single() to "结果")))
        val input = body(ToolWire.request(config, prompt, turns, emptyList()))["input"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(null, null, "function_call", "function_call_output"), input.map { it["type"]?.jsonPrimitive?.content })
        assertEquals("c1", input.last()["call_id"]!!.jsonPrimitive.content)
    }

    @Test fun reasoningPerProtocol() {
        fun json(provider: Provider, level: Reasoning, max: Int = 8000) = body(LlmWire.request(ModelConfig(provider, "https://x", "m", "k", maxTokens = max, reasoning = level, temperature = 0.7), prompt))
        assertEquals("minimal", json(Provider.OPENAI, Reasoning.MIN)["reasoning_effort"]!!.jsonPrimitive.content)
        val claude = json(Provider.CLAUDE, Reasoning.MEDIUM)
        assertEquals("2000", claude["thinking"]!!.jsonObject["budget_tokens"]!!.jsonPrimitive.content)
        assertNull(claude["temperature"])
        // 最大输出太小，Claude 不开思考，温度照传。
        assertNull(json(Provider.CLAUDE, Reasoning.LOW, max = 1024)["thinking"])
        val gemini = json(Provider.GEMINI, Reasoning.LOW)["generationConfig"]!!.jsonObject
        assertEquals("1024", (gemini["thinkingConfig"] as JsonObject)["thinkingBudget"]!!.jsonPrimitive.content)
    }

    @Test fun contextWindowDropsOldestHistory() {
        val long = "字".repeat(400)
        val whole = Prompt("sys", listOf(PromptMessage("system", "规则"), PromptMessage("user", long), PromptMessage("assistant", long), PromptMessage("user", long), PromptMessage("assistant", "末")))
        val config = ModelConfig(maxTokens = 100, contextSize = 100 + dev.gorp.app.chat.WorldBook.estimateTokens(long) + 50)
        val fitted = ContextWindow.fit(whole, config, 100)
        assertEquals(listOf("system", "user", "assistant"), fitted.messages.map { it.role })
        assertEquals("末", fitted.messages.last().text)
        assertEquals(whole, ContextWindow.fit(whole, config.copy(contextSize = 0), 100))
    }
}
