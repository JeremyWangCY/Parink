package dev.gorp.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.gorp.app.data.card.CardProfiles
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 按版本回滚要经得住真实文件系统的 JSON 往返：JVM 单测用的是内存对象，这里走一遍写盘再读。 */
@RunWith(AndroidJUnit4::class)
class ProfileRollbackTest {
    @Test
    fun rollbackSurvivesDiskRoundTrip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.filesDir, "rollback-instrumentation").apply { deleteRecursively() }
        val store = CardProfiles(dir)
        val customs = (1..3).map { i ->
            CardProfiles.Custom("r$i", "", i.toLong(), beforePlan = "p${i - 1}", beforeWrite = "w${i - 1}")
        }
        store.put("card", CardProfiles.Profile(plan = "p3", write = "w3", customs = customs))

        val loaded = CardProfiles(dir).get("card") ?: error("档案没读回来")
        assertEquals(3, loaded.customs.size)
        val back = loaded.undoTo(1)
        assertEquals("p1", back.plan)
        assertEquals("w1", back.write)
        assertEquals(1, back.customs.size)

        store.put("card", back)
        val again = CardProfiles(dir).get("card") ?: error("回滚后的档案没读回来")
        assertEquals("p1", again.plan)
        assertEquals("w1", again.write)
        assertEquals(listOf("r1"), again.customs.map { it.request })
        dir.deleteRecursively()
    }
}
