package dev.gorp.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

/** 崩溃兜底与日志：脱敏、环形缓冲、崩溃记录、导出。全是合成的假 Key。 */
class CrashLogTest {
    @get:Rule val temp = TemporaryFolder()

    private val fakeKeys = listOf(
        "sk-synthetic0000aaaa1111bbbb",
        "sk-ant-synthetic-2222cccc",
        "pst-synthetic3333dddd4444",
        "AIzaSyntheticKey5555eeee6666ffff",
        "plainsecretvalue7777",
    )

    @Test fun redactRemovesKeys() {
        val text = """
            Authorization: Bearer ${fakeKeys[0]}
            {"apiKey":"${fakeKeys[4]}","model":"gpt"}
            x-api-key: ${fakeKeys[1]}
            GET https://example.test/v1beta/models/m:generateContent?key=${fakeKeys[3]}&alt=sse
            novelai token ${fakeKeys[2]} failed
            api_key=${fakeKeys[4]}
            &quot;apiKey&quot;:&quot;${fakeKeys[4]}&quot;
        """.trimIndent()
        val out = CrashLog.redact(text)
        fakeKeys.forEach { key -> assertFalse("$key 没抹掉：\n$out", out.contains(key)) }
        // 抹掉的是值，字段名和其他内容还在，看得出是哪一项。
        assertTrue(out.contains("Authorization: ***"))
        assertTrue(out.contains("\"apiKey\":\"***\""))
        assertTrue(out.contains("\"model\":\"gpt\""))
        assertTrue(out.contains("alt=sse"))
        // 普通单词不误伤。
        assertEquals("task-1234 risk-free max_tokens: 4096", CrashLog.redact("task-1234 risk-free max_tokens: 4096"))
    }

    @Test fun ringBufferKeepsLatest() {
        val log = CrashLog(temp.newFolder("crash"), capacity = 3, now = { 0L })
        (1..5).forEach { log.note("t", "第 $it 条") }
        assertEquals(3, log.recent().size)
        assertTrue(log.recent().first().endsWith("第 3 条"))
        log.note("net", "Authorization: Bearer ${fakeKeys[0]}")
        assertFalse(log.recent().last().contains(fakeKeys[0]))
    }

    @Test fun crashIsRecordedRedactedAndExported() {
        val dir = File(temp.root, "crash")
        var clock = 1_000L
        val log = CrashLog(dir, now = { clock })
        assertFalse(log.pending())
        log.note("chat", "请求头 Authorization: Bearer ${fakeKeys[0]}")

        // 装成默认处理：记下来后交回原来的处理。
        var handedBack: Throwable? = null
        val handler = log.handler({ "1.0.0 (10000)" }) { _, e -> handedBack = e }
        val boom = IllegalStateException("测试崩溃：key=${fakeKeys[2]}")
        handler.uncaughtException(Thread.currentThread(), boom)
        assertEquals(boom, handedBack)

        assertTrue(log.pending())
        val file = log.crashes().single()
        val text = file.readText()
        assertTrue(text.contains("1.0.0 (10000)"))
        assertTrue(text.contains("IllegalStateException"))
        assertTrue(text.contains("CrashLogTest"))
        fakeKeys.forEach { assertFalse(text.contains(it)) }

        val out = ByteArrayOutputStream()
        log.export(out, "GoRP 日志\n版本：1.0.0", extra = "logcat line with ${fakeKeys[3]}")
        val exported = out.toString(Charsets.UTF_8.name())
        assertTrue(exported.contains("IllegalStateException"))
        assertTrue(exported.contains("崩溃记录 1 份"))
        assertTrue(exported.contains("logcat line with"))
        fakeKeys.forEach { assertFalse("$it 漏进导出", exported.contains(it)) }

        log.acknowledge()
        assertFalse(log.pending())
    }

    @Test fun keepsOnlyRecentCrashes() {
        var clock = 0L
        val log = CrashLog(temp.newFolder("crash"), now = { clock })
        repeat(14) { clock += 1000; log.record("main", RuntimeException("第 $it 次"), "v") }
        val list = log.crashes()
        assertEquals(10, list.size)
        assertTrue(list.first().readText().contains("第 13 次"))
    }
}
