package dev.gorp.app.data.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsageReaderTest {
    @Test fun readsOpenAiAndDeepSeekUsage() {
        val reader = UsageReader(Provider.OPENAI)
        reader.feed("""{"choices":[{"delta":{"content":"嗯"}}]}""")
        assertNull(reader.result())
        reader.feed("""{"choices":[],"usage":{"prompt_tokens":1200,"completion_tokens":80,"prompt_cache_hit_tokens":1000}}""")
        assertEquals(Usage(1200, 1000, 80), reader.result())
        val openAi = UsageReader(Provider.OPENAI)
        openAi.feed("""{"usage":{"prompt_tokens":50,"completion_tokens":5,"prompt_tokens_details":{"cached_tokens":32}}}""")
        assertEquals(Usage(50, 32, 5), openAi.result())
    }

    @Test fun readsClaudeStartAndDelta() {
        val reader = UsageReader(Provider.CLAUDE)
        reader.feed("""{"type":"message_start","message":{"usage":{"input_tokens":20,"cache_read_input_tokens":300,"output_tokens":1}}}""")
        reader.feed("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":42}}""")
        assertEquals(Usage(320, 300, 42), reader.result())
    }

    @Test fun readsGeminiCumulativeMetadata() {
        val reader = UsageReader(Provider.GEMINI)
        reader.feed("""{"usageMetadata":{"promptTokenCount":90,"candidatesTokenCount":3}}""")
        reader.feed("""{"usageMetadata":{"promptTokenCount":90,"candidatesTokenCount":30,"thoughtsTokenCount":10,"cachedContentTokenCount":64}}""")
        assertEquals(Usage(90, 64, 40), reader.result())
    }
}
