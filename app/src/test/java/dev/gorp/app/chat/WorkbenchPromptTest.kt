package dev.gorp.app.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 联网关掉时提示词里不能出现联网工具的名字：模型看见名字就会去调，
 * 而这次根本没给这两个工具，只会白跑一轮再报错。
 */
class WorkbenchPromptTest {
    @Test fun toolLineHidesWebWhenOff() {
        val off = Workbench.toolLine(web = false)
        assertFalse(off, off.contains("web_search"))
        assertFalse(off, off.contains("fetch_url"))
        assertTrue(off, off.contains("search_card"))
    }

    @Test fun toolLineShowsWebWhenOn() {
        val on = Workbench.toolLine(web = true)
        assertTrue(on, on.contains("web_search"))
        assertTrue(on, on.contains("fetch_url"))
        assertTrue(on, on.contains("search_card"))
    }
}
