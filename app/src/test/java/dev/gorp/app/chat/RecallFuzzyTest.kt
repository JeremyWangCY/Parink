package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 召回名字不全时按子串认：唯一命中才算。合成数据。 */
class RecallFuzzyTest {
    private fun row(id: String, sheet: String, title: String, vararg keys: String) =
        TableLights.Entry(id, sheet, title, TableLights.Light.GREEN, listOf(title) + keys, title, row = id)

    private val entries = listOf(
        row("map-1", "地图元素表", "散落的招新传单"),
        row("map-2", "地图元素表", "中庭老槐树下"),
        row("map-3", "地图元素表", "社团活动室的旧钢琴"),
        row("map-4", "地图元素表", "音乐教室的旧钢琴"),
        row("people-1", "重要角色表", "白川绮罗香", "绮罗香"),
        row("people-2", "重要角色表", "林", "小林"),
    )

    @Test fun partialNameMatchesTheOnlyRowThatContainsIt() {
        assertEquals("map-1", TableLights.find(entries, "招新传单")?.id)
        // 反过来写长了也认：表里的名字是写的名字的一部分。
        assertEquals("map-2", TableLights.find(entries, "中庭老槐树下的长椅")?.id)
        assertEquals("people-1", TableLights.find(entries, "白川")?.id)
    }

    @Test fun ambiguousOrMissingStaysUnknown() {
        // 两行都含「旧钢琴」：不猜。
        assertNull(TableLights.find(entries, "旧钢琴"))
        assertNull(TableLights.find(entries, "青行灯"))
        // 单字不做子串匹配，整名才认。
        assertNull(TableLights.find(entries, "川"))
        assertEquals("people-2", TableLights.find(entries, "林")?.id)
    }

    @Test fun exactNameStillWinsOverSubstring() {
        val more = entries + row("map-5", "地图元素表", "招新传单")
        assertEquals("map-5", TableLights.find(more, "招新传单")?.id)
    }

    @Test fun recallResolvesThePartialNameInsteadOfLoggingItUnknown() {
        val result = Recall.of(Stages.Planned("", "; 白川绮罗香, 中庭老槐树下, 招新传单, 青行灯"), entries)
        assertEquals(listOf("people-1", "map-2", "map-1"), result.items.map { it.entry.id })
        assertEquals(listOf("青行灯"), result.unknown)
    }
}
