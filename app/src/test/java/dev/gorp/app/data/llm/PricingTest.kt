package dev.gorp.app.data.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PricingTest {
    @Test fun matchesLongestPrefixAndCountsCacheCheaper() {
        assertEquals(Pricing.Price(0.55, 0.14, 2.19), Pricing.of("deepseek/deepseek-reasoner"))
        assertNull(Pricing.of("my-local-model"))
        val cost = Pricing.cost("deepseek-chat", Usage(input = 1_000_000, cached = 500_000, output = 0))!!
        assertEquals(0.27 / 2 + 0.07 / 2, cost, 1e-9)
    }

    @Test fun roundCostIsUnknownWhenAnyStageIsUnpriced() {
        val meter = Meter()
        meter.request(Usage(1000, 0, 100), 10, null, "deepseek-chat")
        assertEquals(true, meter.round().cost!! > 0)
        meter.stage = "构思"
        meter.request(Usage(1000, 0, 100), 10, null, "local")
        assertNull(meter.round().cost)
    }
}
