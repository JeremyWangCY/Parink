package dev.gorp.app.data.image

import dev.gorp.app.data.llm.ModelKind
import dev.gorp.app.data.llm.Service
import dev.gorp.app.data.llm.ServiceModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** NovelAI 防 429 排队、错误提示、Anlas 解析。全是合成数据，假时钟，不真等。 */
class NovelAiTest {
    /** 假时钟：sleep 只把时间往前拨，记下每次等了多久。 */
    private class Clock {
        var time = 1_000_000L
        val slept = mutableListOf<Long>()
        fun queue() = NaiQueue(now = { time }, sleep = { ms -> slept += ms; time += ms; yield() })
    }

    @Test fun sameAccountIsSerialWithGap() = runBlocking {
        val clock = Clock()
        val queue = clock.queue()
        val log = mutableListOf<String>()
        var running = 0
        val jobs = (1..3).map { n ->
            async {
                queue.run("lane-a", 3_000) {
                    running++
                    assertEquals("同一账户同时只发一张", 1, running)
                    log += "start$n@${clock.time}"
                    yield()
                    clock.time += 500 // 出一张图花 0.5 秒
                    running--
                    n
                }
            }
        }
        assertEquals(listOf(1, 2, 3), jobs.awaitAll())
        // 第一张不用等；之后每张都在上一张结束后 3 秒才发。
        assertEquals(listOf(3_000L, 3_000L), clock.slept)
        assertEquals(listOf("start1@1000000", "start2@1003500", "start3@1007000"), log)
    }

    @Test fun differentAccountsDoNotWait() = runBlocking {
        val clock = Clock()
        val queue = clock.queue()
        queue.run("lane-a", 3_000) { clock.time += 100 }
        queue.run("lane-b", 3_000) { clock.time += 100 }
        assertTrue(clock.slept.isEmpty())
        queue.run("lane-a", 3_000) { }
        assertEquals(listOf(2_900L), clock.slept)
    }

    @Test fun rateLimitedRetriesOnceAfterBackoff() = runBlocking {
        val clock = Clock()
        val queue = clock.queue()
        var calls = 0
        val result = queue.run("lane-a", 3_000) {
            calls++
            if (calls == 1) throw NaiRateLimited(retryAfterMs = null) else "图"
        }
        assertEquals("图", result)
        assertEquals(2, calls)
        assertEquals(listOf(10_000L), clock.slept) // 没有 Retry-After：至少 10 秒

        // 第二次还是 429：给出明确提示，不再重试。
        var again = 0
        val error = assertThrows(ImageException::class.java) {
            runBlocking { queue.run("lane-a", 3_000) { again++; throw NaiRateLimited(retryAfterMs = 20_000) } }
        }
        assertEquals(2, again)
        assertEquals(NovelAi.RATE_LIMITED, error.message)
        assertTrue(error !is NaiRateLimited)
        assertEquals(20_000L, clock.slept.last()) // 听 Retry-After 的
    }

    @Test fun otherErrorsAreNotRetried() = runBlocking {
        val queue = Clock().queue()
        var calls = 0
        val error = assertThrows(ImageException::class.java) {
            runBlocking { queue.run("lane-a", 3_000) { calls++; throw ImageException(NovelAi.error(402, "{\"statusCode\":402}")) } }
        }
        assertEquals(1, calls)
        assertTrue(error.message!!.startsWith("Anlas 不足"))
    }

    @Test fun errorTextsAndTiming() {
        assertTrue(NovelAi.error(402, "").contains("Anlas 不足"))
        assertTrue(NovelAi.error(401, "").contains("401"))
        assertEquals("HTTP 500：oops wrong", NovelAi.error(500, "oops\n  wrong"))
        assertEquals(3_000L, NovelAi.gapMs(0))
        assertEquals(5_000L, NovelAi.gapMs(5))
        assertEquals(60_000L, NovelAi.gapMs(999))
        assertEquals(10_000L, NovelAi.backoffMs(3_000, null))
        assertEquals(16_000L, NovelAi.backoffMs(8_000, 2_000))
        assertEquals(60_000L, NovelAi.backoffMs(3_000, 600_000))
        assertEquals(7_000L, NovelAi.retryAfter(" 7 "))
        assertNull(NovelAi.retryAfter("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertNull(NovelAi.retryAfter(null))
    }

    @Test fun anlasParsing() {
        val body = """{"tier":3,"active":true,"trainingStepsLeft":{"fixedTrainingStepsLeft":8250,"purchasedTrainingSteps":1200},"perks":{"maxPriorityActions":1000}}"""
        assertEquals(9450, NovelAi.anlas(body))
        assertEquals(42, NovelAi.anlas("""{"trainingStepsLeft":{"fixedTrainingStepsLeft":42}}"""))
        assertNull(NovelAi.anlas("""{"statusCode":401,"message":"Access Token is incorrect."}"""))
        assertNull(NovelAi.anlas("不是 JSON"))
    }

    @Test fun accountBaseAndLaneKey() {
        assertEquals("https://api.novelai.net", NovelAi.accountBase("https://image.novelai.net/"))
        assertEquals("https://api.novelai.net", NovelAi.accountBase("https://api.novelai.net"))
        assertEquals("https://nai.example.test/proxy", NovelAi.accountBase(" https://nai.example.test/proxy/ "))
        assertEquals("https://evil-novelai.net.example.test", NovelAi.accountBase("https://evil-novelai.net.example.test"))
        val key = "pst-synthetic-key-0001"
        assertEquals(NovelAi.laneKey("https://image.novelai.net", key), NovelAi.laneKey("https://image.novelai.net/", " $key\n"))
        assertTrue(NovelAi.laneKey("https://image.novelai.net", key) != NovelAi.laneKey("https://image.novelai.net", "pst-synthetic-key-0002"))
        assertTrue(key !in NovelAi.laneKey("https://image.novelai.net", key))
    }

    @Test fun imageConfigKeyIsTrimmed() {
        val service = Service(vendor = "novelai", baseUrl = "https://image.novelai.net", apiKey = "  pst-synthetic-key-0001\n", models = listOf(ServiceModel(model = "nai-diffusion-4-5-full", kind = ModelKind.IMAGE)))
        val configs = service.images()
        assertEquals(1, configs.size)
        assertEquals("pst-synthetic-key-0001", configs.single().apiKey)
        assertEquals(NovelAi.DEFAULT_INTERVAL, configs.single().tuning.interval)
    }
}
