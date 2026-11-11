package dev.gorp.app.data.image

import dev.gorp.app.chat.Illustrator
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** 出图失败的白话说明、详情、脱敏和超时配置。全部合成数据，不连网。 */
class ImageFailureTest {
    @Before fun clean() { NovelAi.forget("https://mirror.test") }

    // ---- 脱敏 ----
    @Test fun redactsKeysAuthorizationAndQueryTokens() {
        val raw = "Authorization: Bearer pst-abc123_XYZ\nBearer pst-other-1 and key pst-9 plus https://x.test/a?api_key=secret123&b=1 token=synthetic-secret"
        val out = ImageFailures.redact(raw, listOf("synthetic-secret"))
        assertFalse(out.contains("abc123"))
        assertFalse(out.contains("pst-other"))
        assertFalse(out.contains("secret123"))
        assertFalse(out.contains("synthetic-secret"))
        assertTrue(out.contains("pst-***"))
        assertTrue(out.contains("b=1"))
    }

    @Test fun serverSummaryIsCutAndRedacted() {
        val long = "x".repeat(500) + " pst-leak"
        val summary = ImageFailures.summary(long)
        assertTrue(summary.length <= ImageFailures.SERVER_CHARS)
        assertEquals(ImageFailures.SERVER_CHARS, ImageFailures.summary("a".repeat(300)).length)
        assertFalse(ImageFailures.summary("bad pst-leak123 key").contains("leak123"))
    }

    // ---- 文案 ----
    @Test fun headlinesSayWhatHappenedAndWhatToDo() {
        val timeout = ImageFailures.headline(FailKind.TIMEOUT, 180, tried = 2)
        assertTrue(timeout.contains("等了 180 秒没有回应"))
        assertTrue(timeout.contains("2 个地址"))
        assertTrue(timeout.contains("等待时间"))
        assertTrue(timeout.contains("换个地址"))
        assertFalse(timeout.contains("网络慢，或服务"))
        assertTrue(ImageFailures.headline(FailKind.KEY, 180, code = 403).contains("Key 被拒（HTTP 403）"))
        assertTrue(ImageFailures.headline(FailKind.LIMITED, 180, code = 429).contains("太频繁"))
        assertTrue(ImageFailures.headline(FailKind.HTML, 180).contains("网页"))
        assertTrue(ImageFailures.headline(FailKind.HTTP, 180, code = 502, note = "bad gateway").contains("HTTP 502：bad gateway"))
        assertTrue(ImageFailures.headline(FailKind.CONNECT, 180).contains("连不上"))
    }

    @Test fun detailListsEveryAttemptWithTimingAndWait() {
        val detail = ImageFailures.detail(
            FailKind.TIMEOUT, 120,
            listOf(ImageAttempt("https://m.test/ai/generate-image", "超时（120 秒没有回应）", 120.04), ImageAttempt("https://m.test", "HTTP 404", 0.42)),
            server = "no route pst-leak1", secrets = listOf("synthetic-key"),
        )
        assertTrue(detail.contains("失败环节：等响应超时"))
        assertTrue(detail.contains("等待时间设置：120 秒"))
        assertTrue(detail.contains("1. https://m.test/ai/generate-image → 超时（120 秒没有回应）（120.0 秒）"))
        assertTrue(detail.contains("2. https://m.test → HTTP 404（0.4 秒）"))
        assertTrue(detail.contains("服务返回：no route pst-***"))
        assertFalse(detail.contains("leak1"))
    }

    @Test fun describeClassifiesOtherBackendsToo() {
        assertEquals(FailKind.TIMEOUT, ImageFailures.kindOf(SocketTimeoutException("t")))
        assertEquals(FailKind.CONNECT, ImageFailures.kindOf(UnknownHostException("h")))
        val (timeout, timeoutDetail) = ImageFailures.describe(SocketTimeoutException("read timed out"), 300)
        assertTrue(timeout.contains("等了 300 秒"))
        assertTrue(timeoutDetail.contains("等待时间设置：300 秒"))
        assertTrue(ImageFailures.describe(ImageException("HTTP 401：bad"), 180).first.contains("Key 被拒"))
        assertTrue(ImageFailures.describe(ImageException("HTTP 429：slow"), 180).first.contains("太频繁"))
        assertTrue(ImageFailures.describe(ImageRefused("内容被拒：x"), 180).first.contains("拦"))
        assertTrue(ImageFailures.describe(IllegalStateException("先配好"), 180).first.contains("先配好"))
    }

    // ---- 客户端：超时与各路径带详情 ----
    private class Fake(val answer: (String) -> Triple<Int, String, ByteArray>) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val (code, type, body) = answer(chain.request().url.toString())
            if (code == -1) throw SocketTimeoutException("timeout")
            return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .body(body.toResponseBody(type.toMediaType())).build()
        }
    }

    private fun client(wait: Int = ImageWait.DEFAULT, answer: (String) -> Triple<Int, String, ByteArray>) =
        ImageClient(OkHttpClient.Builder().addInterceptor(Fake(answer)).build(), NaiQueue(sleep = {}), null, wait)

    private fun config(url: String) = ImageConfig(api = ImageApi.NOVELAI, baseUrl = url, apiKey = "pst-synthetic-key", model = "nai-diffusion-4-5-full")

    private fun fails(client: ImageClient, url: String = "https://mirror.test"): ImageFailure = try {
        runBlocking { client.generate(config(url), "1girl", seed = 1L) }
        fail("应该失败"); throw AssertionError()
    } catch (e: ImageFailure) { e }

    @Test fun timeoutOnEveryAddressSaysHowLongAndWhatToTry() {
        val failure = fails(client(wait = 60) { Triple(-1, "", ByteArray(0)) })
        assertEquals(FailKind.TIMEOUT, failure.kind)
        assertTrue(failure.headline.contains("等了 60 秒没有回应"))
        assertTrue(failure.detail.contains("https://mirror.test/ai/generate-image"))
        assertTrue(failure.detail.contains("等待时间设置：60 秒"))
        assertFalse(failure.detail.contains("pst-synthetic-key"))
        assertFalse(failure.message.orEmpty().contains("pst-synthetic-key"))
    }

    @Test fun keyRefusedHtmlAndJsonErrorEachGetTheirOwnKind() {
        assertEquals(FailKind.KEY, fails(client { Triple(403, "application/json", """{"error":"no"}""".toByteArray()) }).kind)
        assertEquals(FailKind.KEY, fails(client { Triple(401, "text/plain", ByteArray(0)) }).kind)
        assertEquals(FailKind.HTML, fails(client { Triple(200, "text/html", "<html></html>".toByteArray()) }).kind)
        val json = fails(client { Triple(200, "application/json", """{"message":"镜像额度用完 pst-leak9"}""".toByteArray()) })
        assertTrue(json.headline.contains("镜像额度用完"))
        assertFalse(json.headline.contains("leak9"))
        assertFalse(json.detail.contains("leak9"))
        assertEquals(FailKind.HTTP, fails(client { Triple(502, "text/plain", "bad gateway".toByteArray()) }).kind)
        assertTrue(fails(client { Triple(502, "text/plain", "bad gateway".toByteArray()) }).detail.contains("服务返回：bad gateway"))
    }

    @Test fun rateLimitStaysAQueueMatterButGetsPlainWording() {
        val (headline, detail) = ImageFailures.describe(ImageException(NovelAi.RATE_LIMITED), 180)
        assertTrue(headline.contains("太频繁") || headline.contains("429"))
        assertTrue(detail.contains("失败环节"))
    }

    @Test fun waitTimeConfigDrivesHttpTimeouts() {
        val tuned = ImageClient.withWait(OkHttpClient.Builder().build(), 300)
        assertEquals(15_000, tuned.connectTimeoutMillis)
        assertEquals(300_000, tuned.readTimeoutMillis)
        assertEquals(330_000, tuned.callTimeoutMillis)
        assertEquals(listOf(60, 120, 180, 300), ImageWait.CHOICES)
        assertEquals(180, ImageWait.DEFAULT)
        assertEquals(180, Illustrator.Style().wait)
        assertEquals(180, ImageWait.clamp(0))
        assertEquals(600, ImageWait.clamp(5000))
        assertEquals(10, ImageWait.clamp(1))
        // 换等待时间返回的是新客户端，失败说明里的秒数跟着变。
        val base = client { Triple(-1, "", ByteArray(0)) }
        assertTrue(fails(base.waiting(120)).headline.contains("等了 120 秒"))
        assertTrue(fails(base).headline.contains("等了 180 秒"))
    }
}
