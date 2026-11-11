package dev.gorp.app.data.image

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** NovelAI 镜像 / 反代站兼容：地址候选、回退、返回体识别、请求体差异。全部合成数据，不连任何真实站点。 */
class NovelAiMirrorTest {
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()) + ByteArray(120) { (it % 7 + 1).toByte() }
    private val zip = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { it.putNextEntry(ZipEntry("image_0.png")); it.write(png); it.closeEntry() }
    }.toByteArray()

    private fun b64(bytes: ByteArray) = java.util.Base64.getEncoder().encodeToString(bytes)

    @Before fun clean() { NovelAi.forget("https://mirror.test") }

    // ---- 地址候选 ----
    @Test fun candidatesForRootVersionedFullAndTrailingSlash() {
        assertEquals(listOf("https://m.test/ai/generate-image", "https://m.test"), NovelAi.candidateUrls("https://m.test"))
        assertEquals(listOf("https://m.test/ai/generate-image", "https://m.test"), NovelAi.candidateUrls(" https://m.test/ "))
        assertEquals(listOf("https://m.test/v1/ai/generate-image", "https://m.test/v1"), NovelAi.candidateUrls("https://m.test/v1"))
        assertEquals(listOf("https://m.test/ai/generate-image"), NovelAi.candidateUrls("https://m.test/ai/generate-image"))
        assertEquals(listOf("https://m.test/api/generate-image"), NovelAi.candidateUrls("https://m.test/api/generate-image/"))
        assertTrue(NovelAi.candidateUrls("  ").isEmpty())
    }

    @Test fun officialHostOnlyTriesStandardPath() {
        assertEquals(listOf("https://image.novelai.net/ai/generate-image"), NovelAi.urlsToTry("https://image.novelai.net"))
        assertTrue(NovelAi.isOfficial("https://image.novelai.net"))
        assertFalse(NovelAi.isOfficial("https://novelai.net.evil.test"))
        assertEquals("https://api.novelai.net", NovelAi.accountBase("https://image.novelai.net"))
        assertEquals("https://mirror.test", NovelAi.accountBase("https://mirror.test/"))
    }

    // ---- 返回体识别 ----
    private fun image(bytes: ByteArray, type: String? = null): ByteArray? =
        (ImageFormats.decodeNaiReply(bytes, type) as? ImageFormats.NaiReply.Image)?.bytes

    @Test fun decodesEveryReplyShape() {
        assertArrayEquals(png, image(zip))
        assertArrayEquals(png, image(png))
        assertTrue(b64(zip).startsWith("UEsDB"))
        assertArrayEquals(png, image(b64(zip).toByteArray()))
        assertArrayEquals(png, image(b64(png).toByteArray()))
        assertArrayEquals(png, image("data:image/png;base64,${b64(png)}".toByteArray()))
        assertArrayEquals(png, image("""{"images":["${b64(png)}"]}""".toByteArray()))
        assertArrayEquals(png, image("""{"image":"data:image/png;base64,${b64(png)}"}""".toByteArray()))
        assertArrayEquals(png, image("""{"images":["${b64(zip)}"]}""".toByteArray()))
    }

    @Test fun htmlAndJsonErrorsAreNotImages() {
        assertTrue(ImageFormats.decodeNaiReply("<!DOCTYPE html><html>x</html>".toByteArray(), "text/html; charset=utf-8") === ImageFormats.NaiReply.Html)
        assertTrue(ImageFormats.decodeNaiReply("<html><body>404</body></html>".toByteArray(), null) === ImageFormats.NaiReply.Html)
        assertTrue(ImageFormats.decodeNaiReply("anything".toByteArray(), "text/html") === ImageFormats.NaiReply.Html)
        val cases = listOf(
            """{"message":"额度不足"}""" to "额度不足",
            """{"error":"bad key"}""" to "bad key",
            """{"detail":"no access"}""" to "no access",
            """{"error":{"message":"nested reason"}}""" to "nested reason",
        )
        for ((json, reason) in cases) {
            val reply = ImageFormats.decodeNaiReply(json.toByteArray(), "application/json") as ImageFormats.NaiReply.Failure
            assertEquals(reason, reply.message)
        }
        val unknown = ImageFormats.decodeNaiReply("hello world".toByteArray()) as ImageFormats.NaiReply.Failure
        assertTrue(unknown.message.contains("hello world"))
        assertFalse(unknown.message.contains("压缩包"))
    }

    // ---- 客户端：回退与缓存 ----
    private class Fake(val answer: (String) -> Triple<Int, String, ByteArray>) : Interceptor {
        val urls = mutableListOf<String>()
        val bodies = mutableListOf<String>()
        val accepts = mutableListOf<String?>()
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val url = request.url.toString()
            urls += url
            accepts += request.header("Accept")
            bodies += okio.Buffer().also { request.body?.writeTo(it) }.readUtf8()
            val (code, type, body) = answer(url)
            if (code < 0) throw IOException("连不上")
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .body(body.toResponseBody(type.toMediaType())).build()
        }
    }

    private fun client(fake: Fake) = ImageClient(OkHttpClient.Builder().addInterceptor(fake).build(), NaiQueue(sleep = {}))
    private fun config(url: String) = ImageConfig(api = ImageApi.NOVELAI, baseUrl = url, apiKey = "synthetic-key", model = "nai-diffusion-4-5-full")
    private fun draw(client: ImageClient, url: String) = runBlocking { client.generate(config(url), "1girl", seed = 1L) }
    private fun standard(url: String) = url.endsWith("/ai/generate-image")

    @Test fun fallsBackAfter404AndRemembersWorkingUrl() {
        val fake = Fake { url -> if (standard(url)) Triple(404, "text/plain", "no".toByteArray()) else Triple(200, "application/zip", zip) }
        val client = client(fake)
        assertArrayEquals(png, draw(client, "https://mirror.test"))
        assertEquals(listOf("https://mirror.test/ai/generate-image", "https://mirror.test/"), fake.urls)
        // 下一次直接用上次成功的那个。
        fake.urls.clear()
        assertArrayEquals(png, draw(client, "https://mirror.test"))
        assertEquals(listOf("https://mirror.test/"), fake.urls)
    }

    @Test fun htmlOn200AndNetworkErrorFallBack() {
        val html = Fake { url -> if (standard(url)) Triple(200, "text/html", "<html></html>".toByteArray()) else Triple(200, "image/png", png) }
        assertArrayEquals(png, draw(client(html), "https://mirror.test"))
        assertEquals(2, html.urls.size)
        NovelAi.forget("https://mirror.test")
        val broken = Fake { url -> if (standard(url)) Triple(-1, "", ByteArray(0)) else Triple(200, "image/png", png) }
        assertArrayEquals(png, draw(client(broken), "https://mirror.test"))
    }

    @Test fun failureClearsCacheAndListsTriedUrlsWithoutKey() {
        NovelAi.remember("https://mirror.test", "https://mirror.test")
        val fake = Fake { Triple(502, "text/plain", "bad gateway".toByteArray()) }
        try {
            draw(client(fake), "https://mirror.test")
            fail()
        } catch (e: ImageException) {
            val message = e.message.orEmpty()
            assertTrue(message.contains("https://mirror.test/ai/generate-image"))
            assertTrue(message.contains("HTTP 502"))
            assertFalse(message.contains("synthetic-key"))
        }
        // 缓存已清：下一次又从标准路径开始。
        val next = Fake { Triple(200, "image/png", png) }
        draw(client(next), "https://mirror.test")
        assertEquals("https://mirror.test/ai/generate-image", next.urls.first())
    }

    @Test fun badKeyIsReportedClearlyWhenAllCandidatesFail() {
        val fake = Fake { Triple(401, "application/json", """{"error":"x"}""".toByteArray()) }
        try {
            draw(client(fake), "https://mirror.test")
            fail()
        } catch (e: ImageException) {
            assertTrue(e.message.orEmpty().contains("401"))
        }
    }

    @Test fun jsonErrorOn200IsSurfacedWithoutFurtherFallback() {
        val fake = Fake { Triple(200, "application/json", """{"message":"镜像额度用完"}""".toByteArray()) }
        try {
            draw(client(fake), "https://mirror.test")
            fail()
        } catch (e: ImageException) {
            assertTrue(e.message.orEmpty().contains("镜像额度用完"))
        }
        assertEquals(1, fake.urls.size)
    }

    // ---- 响应头回来后读返回内容超时 ----
    /** 响应头正常（200），读返回内容时抛 SocketTimeoutException；[stall] 为 true 的地址才这样。 */
    private class Stalling(val stall: (String) -> Boolean, val ok: ByteArray) : Interceptor {
        val urls = mutableListOf<String>()
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val url = request.url.toString()
            urls += url
            val body: ResponseBody = if (stall(url)) object : ResponseBody() {
                override fun contentType() = "application/zip".toMediaType()
                override fun contentLength() = -1L
                override fun source(): BufferedSource = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long = throw SocketTimeoutException("timeout")
                    override fun timeout() = Timeout.NONE
                    override fun close() {}
                }.buffer()
            } else ok.toResponseBody("application/zip".toMediaType())
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("m").body(body).build()
        }
    }

    private fun client(stalling: Stalling) = ImageClient(OkHttpClient.Builder().addInterceptor(stalling).build(), NaiQueue(sleep = {}))

    @Test fun bodyReadTimeoutOnFirstUrlFallsBackToNext() {
        val fake = Stalling(stall = { standard(it) }, ok = zip)
        assertArrayEquals(png, draw(client(fake), "https://mirror.test"))
        assertEquals(listOf("https://mirror.test/ai/generate-image", "https://mirror.test/"), fake.urls)
    }

    @Test fun bodyReadTimeoutOnEveryUrlListsTriedUrlsInsteadOfRawTimeout() {
        val fake = Stalling(stall = { true }, ok = zip)
        try {
            draw(client(fake), "https://mirror.test")
            fail()
        } catch (e: ImageException) {
            val message = e.message.orEmpty()
            assertTrue(message.contains("https://mirror.test/ai/generate-image"))
            assertTrue(message.contains("读取返回内容出错"))
            assertFalse(message.contains("synthetic-key"))
        }
    }

    // ---- 请求体与请求头 ----
    @Test fun mirrorGetsSharedTrialAndAcceptHeaderOfficialDoesNot() {
        val mirror = Fake { Triple(200, "image/png", png) }
        draw(client(mirror), "https://mirror.test")
        assertTrue(mirror.bodies.single().contains("\"use_new_shared_trial\":true"))
        assertEquals("*/*", mirror.accepts.single())
        val official = Fake { Triple(200, "application/zip", zip) }
        draw(client(official), "https://image.novelai.net")
        assertFalse(official.bodies.single().contains("use_new_shared_trial"))
        assertEquals(listOf("https://image.novelai.net/ai/generate-image"), official.urls)
        assertNull(official.accepts.single())
    }
}
