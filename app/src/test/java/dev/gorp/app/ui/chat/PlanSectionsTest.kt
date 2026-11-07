package dev.gorp.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/** 构思原文拆块，合成数据。 */
class PlanSectionsTest {
    @Test
    fun blocksBecomeTitledSectionsAndLeadingPunctuationIsDropped() {
        val raw = "：；<recall>旧事一\n旧事二</recall>\n<plan>；先写雨，再写门。</plan>\n尾巴一句"
        val sections = PlanSections.split(raw)
        assertEquals(
            listOf(
                PlanSections.Section("召回", "旧事一\n旧事二"),
                PlanSections.Section("构思", "先写雨，再写门。"),
                PlanSections.Section(null, "尾巴一句"),
            ),
            sections,
        )
    }

    @Test
    fun unknownBlockKeepsItsNameAndPlainTextStaysOneSection() {
        assertEquals(listOf(PlanSections.Section("beats", "a")), PlanSections.split("<beats>a</beats>"))
        assertEquals(listOf(PlanSections.Section(null, "只有散文")), PlanSections.split("只有散文"))
    }
}
