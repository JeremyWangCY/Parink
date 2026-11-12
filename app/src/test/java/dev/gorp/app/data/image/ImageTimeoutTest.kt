package dev.gorp.app.data.image

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 生图超时和取消：本地 MockWebServer 模拟 NovelAI 画完才回响应头、body 慢、429 排队、慢到超时，延迟都是真的（不是 0）。
 * 不连任何真实站点、不用真实 Key。
 */
class ImageTimeoutTest {
    private val server = MockWebServer()
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()) + ByteArray(2048) { (it % 13).toByte() }
    private val zip = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { it.putNextEntry(ZipEntry("image_0.png")); it.write(png); it.closeEntry() }
    }.toByteArray()

    @Before fun start() { server.start() }
    // 被取消的请求在服务端还卡着延迟，关闭时可能等不及：不影响结论。
    @After fun stop() { runCatching { server.shutdown() } }

    private val base get() = server.url("/").toString().trimEnd('/')
    private fun zipReply() = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/x-zip-compressed").setBody(Buffer().write(zip))
    private fun config() = ImageConfig(api = ImageApi.NOVELAI, baseUrl = base, apiKey = "synthetic-test-key", model = "nai-diffusion-4-5-full")

    /** 和 App 里一样的超时组合（连接 15 秒 / 读 [wait] 秒 / 写 60 秒 / 整次 wait+30），只是 [wait] 取小一点让测试快。 */
    private fun client(wait: Int) = ImageClient(ImageClient.withWait(OkHttpClient(), wait), NaiQueue(sleep = {}), null, wait)

    private fun only(path: String, reply: () -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = if (request.path == path) reply() else MockResponse().setResponseCode(404)
        }
    }

    @Test fun defaultTimeoutsFitNovelAiTiming() {
        val tuned = ImageClient.withWait(OkHttpClient(), ImageWait.DEFAULT)
        assertEquals(15_000, tuned.connectTimeoutMillis)
        assertEquals(180_000, tuned.readTimeoutMillis)
        assertEquals(60_000, tuned.writeTimeoutMillis)
        assertEquals(210_000, tuned.callTimeoutMillis)
        // OkHttp 自己的默认读超时是 10 秒：NovelAI 正常 10~50 秒才回响应头，用默认值就会被误杀。
        assertEquals(10_000, OkHttpClient().readTimeoutMillis)
    }

    /** 响应头 12 秒才回（比 OkHttp 默认 10 秒读超时长）：按等待时间 20 秒能出图。 */
    @Test fun slowHeadersBeyondOkHttpDefaultStillSucceed() {
        only("/ai/generate-image") { zipReply().setHeadersDelay(12, TimeUnit.SECONDS) }
        val started = System.nanoTime()
        val bytes = runBlocking { client(20).generate(config(), "1girl", seed = 1L) }
        assertArrayEquals(png, bytes)
        assertTrue((System.nanoTime() - started) / 1e9 >= 11.5)
    }

    /** 响应头很快、body 慢慢流（总共约 3 秒，每次读之间不超过读超时 2 秒）：不算超时。 */
    @Test fun fastHeadersSlowBodySucceeds() {
        only("/ai/generate-image") { zipReply().throttleBody(512, 400, TimeUnit.MILLISECONDS) }
        val bytes = runBlocking { client(2).generate(config(), "1girl", seed = 1L) }
        assertArrayEquals(png, bytes)
    }

    /**
     * 接近真实的慢：响应头 35 秒才回（NovelAI 队列里 30~50 秒很常见），等待时间 60 秒：照样出图。
     * 同一个设置下，OkHttp 默认 10 秒读超时必然失败，这里不会。
     */
    @Test fun thirtyFiveSecondQueueStillSucceedsWithDefaultishWait() {
        only("/ai/generate-image") { zipReply().setHeadersDelay(35, TimeUnit.SECONDS) }
        val started = System.nanoTime()
        val bytes = runBlocking { client(60).generate(config(), "1girl", seed = 1L) }
        assertArrayEquals(png, bytes)
        assertTrue((System.nanoTime() - started) / 1e9 >= 34.5)
    }

    /** 比等待时间还慢：两个候选地址都超时，失败说明写清等了几秒、试过哪些地址。 */
    @Test fun slowerThanWaitFailsWithAccurateDetail() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = zipReply().setHeadersDelay(5, TimeUnit.SECONDS)
        }
        try {
            runBlocking { client(1).generate(config(), "1girl", seed = 1L) }
            fail("应该超时")
        } catch (e: ImageFailure) {
            assertEquals(FailKind.TIMEOUT, e.kind)
            assertTrue(e.headline.contains("等了 1 秒没有回应"))
            assertTrue(e.detail.contains("$base/ai/generate-image"))
            assertTrue(e.detail.contains("超时"))
        }
    }

    /** 先回 429（排队），退避后重试成功。 */
    @Test fun rateLimitedThenRetriedSucceeds() {
        var calls = 0
        only("/ai/generate-image") { if (calls++ == 0) MockResponse().setResponseCode(429).setHeadersDelay(300, TimeUnit.MILLISECONDS) else zipReply().setHeadersDelay(1, TimeUnit.SECONDS) }
        val bytes = runBlocking { client(10).generate(config(), "1girl", seed = 1L) }
        assertArrayEquals(png, bytes)
        assertEquals(2, calls)
    }

    /** 停止（协程取消）要马上掐断正在等的请求，并放开 NovelAI 的排队锁，下一张不用干等。 */
    @Test fun cancelAbortsWaitingCallAndReleasesQueue() {
        var calls = 0
        only("/ai/generate-image") { if (calls++ == 0) zipReply().setHeadersDelay(8, TimeUnit.SECONDS) else zipReply() }
        val image = client(60)
        runBlocking {
            val slow = async(Dispatchers.Default) { image.generate(config(), "1girl", seed = 1L) }
            delay(800)
            val started = System.nanoTime()
            slow.cancel()
            withTimeout(5_000) { slow.join() }
            assertTrue((System.nanoTime() - started) / 1e9 < 5)
            // 同一个账户的下一张：排队锁已经放开，很快就能出图。
            val next = withTimeout(10_000) { image.generate(config(), "1girl", seed = 2L) }
            assertArrayEquals(png, next)
        }
    }
}
