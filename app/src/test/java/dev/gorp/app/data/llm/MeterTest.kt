package dev.gorp.app.data.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** 并行分支（填表 / 插图）的用量各记各的，不会串到对方的阶段名下。 */
class MeterTest {
    @Test
    fun parallelBranchesKeepTheirOwnStage() {
        val meter = Meter()
        meter.stage = "填表"
        meter.request(Usage(100, 0, 10), 5, null, "m", at = "填表")
        meter.request(Usage(200, 0, 20), 5, null, "m", at = "插图")
        assertEquals(1, meter.of("填表")!!.requests)
        assertEquals(100, meter.of("填表")!!.input)
        assertEquals(200, meter.of("插图")!!.input)
        assertEquals(20, meter.of("插图")!!.output)
    }

    @Test
    fun withoutAStageNameTheSharedOneIsUsed() {
        val meter = Meter()
        meter.stage = "正文"
        meter.request(Usage(50, 0, 5), 5, null, "m")
        assertEquals(50, meter.of("正文")!!.input)
    }

    @Test
    fun toolCallsAlsoGoToTheBranchThatMadeThem() {
        val meter = Meter()
        meter.stage = "正文"
        meter.tool(at = "插图")
        assertEquals(0, meter.of("正文")?.tools ?: 0)
        assertNotNull(meter.of("插图"))
        assertEquals(1, meter.of("插图")!!.tools)
    }
}
