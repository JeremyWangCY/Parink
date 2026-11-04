package dev.gorp.app.data.llm

import dev.gorp.app.chat.Agent
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class RetryTest {
    private val waits = mutableListOf<Long>()
    private val sleep: suspend (Long) -> Unit = { waits += it }

    @Test
    fun transientErrorsAreRetriedWithBackoff() = runBlocking {
        var tries = 0
        val result = Retry.run(sleep = sleep) {
            if (++tries < 3) throw LlmException("网关超时", 504)
            "好了"
        }
        assertEquals("好了", result)
        assertEquals(3, tries)
        assertEquals(2, waits.size)
        assertTrue(waits[1] > waits[0])
    }

    @Test
    fun givesUpAfterThreeRetries() = runBlocking {
        var tries = 0
        try {
            Retry.run(sleep = sleep) { tries++; throw LlmException("繁忙", 503) }
            fail()
        } catch (e: LlmException) {
            assertEquals(503, e.code)
        }
        assertEquals(1 + Retry.TIMES, tries)
    }

    @Test
    fun clientErrorsAreNotRetried() = runBlocking {
        var tries = 0
        try {
            Retry.run(sleep = sleep) { tries++; throw LlmException("参数错误", 400) }
            fail()
        } catch (_: LlmException) {
        }
        assertEquals(1, tries)
        assertTrue(waits.isEmpty())
    }

    @Test
    fun rateLimitHonorsRetryAfter() = runBlocking {
        var tries = 0
        Retry.run(sleep = sleep) { if (++tries == 1) throw LlmException("限流", 429, Retry.retryAfter("7")) else Unit }
        assertEquals(listOf(7000L), waits)
        assertEquals(null, Retry.retryAfter("Wed, 21 Oct 2026 07:28:00 GMT"))
    }

    @Test
    fun noRetryOnceOutputWasShown() = runBlocking {
        var tries = 0
        try {
            Retry.run(canRetry = { false }, sleep = sleep) { tries++; throw SocketTimeoutException("timeout") }
            fail()
        } catch (_: SocketTimeoutException) {
        }
        assertEquals(1, tries)
    }

    @Test
    fun classifiesNetworkErrors() {
        assertTrue(Retry.transient(SocketTimeoutException("timeout")))
        assertTrue(Retry.transient(IOException("Connection reset")))
        assertTrue(Retry.transient(LlmException("请求超时", 408)))
        assertTrue(!Retry.transient(UnknownHostException("no host")))
        assertTrue(!Retry.transient(LlmException("没有正文", 0)))
        assertTrue(!Retry.transient(IllegalStateException("解析失败")))
    }

    /** 端到端：网关先回 504（Retry-After: 0，测试不用等），第二次成功；只重发这一次请求。 */
    @Test
    fun clientResendsFailedRequest() = runBlocking {
        var hits = 0
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            hits++
            val ok = hits > 1
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (ok) 200 else 504).message(if (ok) "OK" else "Gateway Timeout")
                .apply { if (!ok) header("Retry-After", "0") }
                .body((if (ok) """{"choices":[{"message":{"content":"答复"},"finish_reason":"stop"}]}""" else "upstream timeout").toResponseBody("application/json".toMediaType()))
                .build()
        }).build()
        val reply = LlmClient(http).complete(ModelConfig(apiKey = "k"), Prompt("sys", listOf(PromptMessage("user", "任务"))), emptyList(), emptyList())
        assertEquals("答复", reply.text)
        assertEquals(2, hits)
    }

    /** 推理模型只写了思考、正文为空就 stop：标成 empty，不当临时错误原样重发（重发多半一样），由调用方带提示再要。 */
    @Test
    fun reasoningOnlyStreamIsMarkedEmpty() = runBlocking {
        var hits = 0
        val sse = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"想了很多\"},\"finish_reason\":null}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            hits++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(sse.toResponseBody("text/event-stream".toMediaType())).build()
        }).build()
        try {
            LlmClient(http).stream(ModelConfig(apiKey = "k"), Prompt("sys", listOf(PromptMessage("user", "任务")))).collect {}
            fail()
        } catch (e: LlmException) {
            assertTrue(e.empty)
            assertTrue(!Retry.transient(e))
        }
        assertEquals(1, hits)
    }

    @Test
    fun emptyReplyRetryLowersThinkingAndRaisesBudgetOnlyWhenExhausted() {
        val config = ModelConfig(apiKey = "k", maxTokens = 16384, reasoning = Reasoning.HIGH)
        val stopped = dev.gorp.app.chat.Workbench.relaxed(config, LlmException("空", emptyFinish = "stop"))
        assertEquals(Reasoning.LOW, stopped.reasoning)
        assertEquals(16384, stopped.maxTokens)
        val exhausted = dev.gorp.app.chat.Workbench.relaxed(config, LlmException("空", emptyFinish = "length"))
        assertEquals(32768, exhausted.maxTokens)
        val defaultThinking = dev.gorp.app.chat.Workbench.relaxed(config.copy(reasoning = null), LlmException("空", emptyFinish = "stop"))
        assertEquals(null, defaultThinking.reasoning)
    }

    @Test
    fun emptyReplyNudgeJoinsLastUserMessage() {
        val prompt = Prompt("sys", listOf(PromptMessage("user", "任务")))
        val nudged = dev.gorp.app.chat.Workbench.nudged(prompt)
        assertEquals(1, nudged.messages.size)
        assertTrue(nudged.messages[0].text.startsWith("任务\n\n"))
        assertTrue(nudged.messages[0].text.length > "任务".length + 2)
    }

    /** 重试也没好的网络错误原样抛出，不当成「产出不合格」去占修正次数，工作台据此不把这步标完成。 */
    @Test
    fun agentRethrowsNetworkErrors() = runBlocking {
        var calls = 0
        val agent = Agent { _, _, _, _, _ -> calls++; throw LlmException("网关超时", 504) }
        try {
            agent.run(ModelConfig(apiKey = "k"), "sys", "任务", emptyList()) { it }
            fail()
        } catch (e: LlmException) {
            assertEquals(504, e.code)
        }
        assertEquals(1, calls)
    }
}
