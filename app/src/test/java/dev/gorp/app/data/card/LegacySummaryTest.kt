package dev.gorp.app.data.card

import dev.gorp.app.chat.ChatEngine
import dev.gorp.app.data.memory.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 取消「总结」阶段后，旧数据（卡设置、工作台档案、已存纪要）读取不崩、不丢用户内容。全部合成数据。 */
class LegacySummaryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun oldSetupWithSummaryStageStillLoads() {
        val dir = folder.newFolder("setups")
        File(dir, "a.json").writeText(
            """{"plan":{"model":"p"},"summary":{"model":"m","enabled":false,"skills":["x"]},"window":7,"image":true}""",
        )
        val setup = CardSetups(dir).get("a")
        // 总结阶段的字段被忽略，其余设置原样保留，没有退回默认值。
        assertEquals(7, setup.window)
        assertEquals("p", setup.plan.model)
        assertTrue(setup.image)
    }

    @Test fun oldProfileKeepsItsSummaryGuideAndFoldsItIntoFill() {
        val dir = folder.newFolder("profiles")
        File(dir, "a.json").writeText(
            """{"analysis":"分析","plan":"构","write":"正","update":"填","summary":"纪要要留伏笔","reviewGuide":"评"}""",
        )
        val profile = CardProfiles(dir).get("a")
        assertNotNull(profile)
        assertEquals("纪要要留伏笔", profile!!.summary)
        // 旧的总结要求并进填表要求，纪要由填表写时仍照着它写。
        assertEquals("填\n\n纪要要留伏笔", ChatEngine.updateGuide(profile.update, profile.summary))
    }

    @Test fun storedSummariesAreStillReadableAndEditable() {
        val store = MemoryStore(folder.newFolder("memory"))
        store.addSummary("c", setOf(1, 2, 3), MemoryStore.Summary(1, 3, "旧纪要"))
        store.putTables("c", setOf(1, 2, 3, 4), MemoryStore.Tables(4, mapOf("纪要表" to listOf(mapOf("summary" to "新纪要")))))
        val memory = store.load("c", setOf(1, 2, 3, 4))
        // 旧纪要文字还在，新写的纪要表也在；两者并存、互不覆盖。
        assertEquals(listOf("旧纪要"), memory.summaries.map { it.text })
        assertEquals("新纪要", memory.latestTables["纪要表"]!!.single()["summary"])
    }
}
