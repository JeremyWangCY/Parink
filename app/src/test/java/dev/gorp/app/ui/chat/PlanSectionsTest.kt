package dev.gorp.app.ui.chat

import dev.gorp.app.chat.PlanLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 构思原文拆块，合成数据。 */
class PlanSectionsTest {
    @Test
    fun blocksBecomeTitledSectionsAndLeadingPunctuationIsDropped() {
        val raw = "：；<recall>旧事一\n旧事二</recall>\n<plan>；先写雨，再写门。</plan>\n尾巴一句"
        val sections = PlanSections.split(raw)
        assertEquals(
            listOf(
                PlanSections.Section("召回", "· 旧事一\n· 旧事二"),
                PlanSections.Section("构思", "先写雨，再写门。"),
                PlanSections.Section(null, "尾巴一句"),
            ),
            sections,
        )
    }

    @Test
    fun recallSectionListsItemsForOldFloors() {
        // 旧楼存的就是这个格式：没有编码，分号开头，后面是名字。
        val entry = PlanLog.Entry(
            raw = "<recall>：; 白川绮罗香, 中庭老槐树下、招新传单（她手里拿着）</recall>\n<plan>先写社团教室。</plan>",
            recall = "：; 白川绮罗香, 中庭老槐树下、招新传单（她手里拿着）",
            picked = listOf("白川绮罗香", "中庭老槐树下"),
            unknown = listOf("招新传单"),
        )
        assertEquals(
            listOf(
                PlanSections.Section("召回", "· 白川绮罗香\n· 中庭老槐树下\n· 招新传单（她手里拿着）\n认出：白川绮罗香、中庭老槐树下\n认不出：招新传单"),
                PlanSections.Section("构思", "先写社团教室。"),
            ),
            PlanSections.of(entry),
        )
        // 没闭合的 <recall> 也不会原样漏进正文；构思没写召回时召回段照样在最前。
        assertEquals(listOf("召回"), PlanSections.of(PlanLog.Entry("<recall>; 甲", "; 甲", listOf("甲"))).map { it.title })
        assertEquals(PlanSections.Section("召回", "构思没写"), PlanSections.of(PlanLog.Entry("<plan>x</plan>")).first())
        assertTrue(PlanSections.of(entry).none { "<recall>" in it.text || it.text.startsWith("：") })
    }

    @Test
    fun unknownBlockKeepsItsNameAndPlainTextStaysOneSection() {
        assertEquals(listOf(PlanSections.Section("beats", "a")), PlanSections.split("<beats>a</beats>"))
        assertEquals(listOf(PlanSections.Section(null, "只有散文")), PlanSections.split("只有散文"))
    }
}
