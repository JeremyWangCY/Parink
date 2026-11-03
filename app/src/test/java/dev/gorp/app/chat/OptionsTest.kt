package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class OptionsTest {
    @Test
    fun readsJsonArrayInsideChatter() {
        val reply = "好的，下面是选项：\n```json\n[\"推门进去\", \"问店主这里是哪\", \"推门进去\"]\n```"
        assertEquals(listOf("推门进去", "问店主这里是哪"), Stages.optionsList(reply))
    }

    @Test
    fun fallsBackToNumberedLines() {
        assertEquals(listOf("拔刀", "转身就跑"), Stages.optionsList("1. 拔刀\n2、转身就跑\n"))
    }
}
