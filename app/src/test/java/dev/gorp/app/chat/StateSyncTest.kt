package dev.gorp.app.chat

import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.memory.Sheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 长线玩 / 重写 / 回退时的状态同步纯规则单测。全部用合成数据，不依赖用户真实卡 / 模板 / 预设。
 */
class StateSyncTest {
    @get:Rule val folder = TemporaryFolder()

    // —— G23：工作台交 0 张表不能吞掉默认模板 ——

    private fun sheet(name: String) = Sheet(name, "CREATE TABLE $name (row_id INTEGER);")

    @Test fun emptyProfileSheetsFallsBackToTemplate() {
        val template = listOf(sheet("状态"), sheet("人物"))
        // 关键：非 null 的空列表也要回退到模板（?: 的 Elvis 不会触发的坑）。
        assertEquals(template, ChatEngine.resolveSheets(emptyList(), template))
        assertEquals(template, ChatEngine.resolveSheets(null, template))
        assertTrue(ChatEngine.resolveSheets(emptyList(), null).isEmpty())
    }

    @Test fun nonEmptyProfileSheetsWinOverTemplate() {
        val profileSheets = listOf(sheet("改造表"))
        assertEquals(profileSheets, ChatEngine.resolveSheets(profileSheets, listOf(sheet("默认表"))))
    }

    // —— G25：跨窗口纪要不能整段丢 ——

    @Test fun olderSummariesKeepsCrossWindowSummary() {
        val ids = (1L..20L).toList()
        val start = 12
        val before = MemoryStore.Summary(1, 3, "第1-3楼")
        val cross = MemoryStore.Summary(4, 15, "第4-15楼")   // from < start <= to：跨窗口
        val inside = MemoryStore.Summary(16, 20, "第16-20楼")
        // 只看 to 的老判定：to=15 >= start，cross 被当成「已在窗口内」整段丢掉。
        val byTo = listOf(before, cross, inside).filter { ids.indexOf(it.to) < start }
        assertEquals(listOf(before), byTo)
        // 按 from 判定：起点在窗口之前的都注入，跨窗口那条不再两头落空。
        assertEquals(listOf(before, cross), ChatEngine.olderSummaries(ids, start, listOf(before, cross, inside)))
    }

    // —— 总结阶段取消后：原文窗口只看轮数，旧纪要只读不再决定窗口 ——

    @Test fun windowStartIsJustTheLastWindowOfUserTurns() {
        val userIndices = (0 until 40).filter { it % 2 == 1 }   // 20 个玩家楼
        // 最近 4 轮：completed=19，起点是 userIndices[15]。
        assertEquals(userIndices[15], ChatEngine.recallWindowStart(userIndices, 4))
        // 轮数不够窗口：从头发。
        assertEquals(0, ChatEngine.recallWindowStart(userIndices.take(3), 4))
    }

    @Test fun legacySummariesStillInjectButNoLongerStretchTheWindow() {
        val ids = (1L..40L).toList()
        val userIndices = ids.indices.filter { it % 2 == 1 }
        val legacy = listOf(MemoryStore.Summary(1, 10, "旧版开局纪要"))
        val start = ChatEngine.recallWindowStart(userIndices, 4)
        // 旧纪要覆盖到第 10 楼，窗口起点远在其后：以前会为补断档把起点拉回第 10 楼，现在不会（断档由纪要表承担）。
        assertEquals(userIndices[15], start)
        // 旧纪要仍然被读出来、作为前情纪要注入。
        val older = ChatEngine.olderSummaries(ids, start, legacy)
        assertEquals(legacy, older)
        assertTrue(Stages.memory(older, emptyList(), "")!!.contains("旧版开局纪要"))
    }

    // —— 定期更新的表（纪要）并入填表：到期规则 ——

    @Test fun periodicDueEveryWindowRounds() {
        assertFalse(ChatEngine.periodicDue(round = 1, window = 4, empty = true))
        assertFalse(ChatEngine.periodicDue(round = 3, window = 4, empty = false))
        assertTrue(ChatEngine.periodicDue(round = 4, window = 4, empty = false))
        assertFalse(ChatEngine.periodicDue(round = 5, window = 4, empty = false))
        assertTrue(ChatEngine.periodicDue(round = 8, window = 4, empty = false))
    }

    @Test fun periodicDueCatchesUpWhenTablesAreStillEmpty() {
        // 第 4 轮那次填表失败了：第 5 轮表还是空的，补一次，不用干等到第 8 轮。
        assertTrue(ChatEngine.periodicDue(round = 5, window = 4, empty = true))
        assertFalse(ChatEngine.periodicDue(round = 3, window = 4, empty = true))
        // window 异常（0 或负数）按 1 轮处理，不除零。
        assertTrue(ChatEngine.periodicDue(round = 2, window = 0, empty = false))
    }

    @Test fun updateGuideFoldsLegacySummaryGuideIntoFill() {
        assertEquals("填表要求

旧总结要求", ChatEngine.updateGuide("填表要求", "旧总结要求"))
        assertEquals("填表要求", ChatEngine.updateGuide("填表要求", ""))
        assertEquals("旧总结要求", ChatEngine.updateGuide("", "旧总结要求"))
        assertNull(ChatEngine.updateGuide(null, null))
    }

    // —— G26：导入对话的自定义开场白不被工作台同步覆盖 ——

    @Test fun importedChatOpeningIsNotOverwritten() {
        val texts = listOf("开场白一", "开场白二")
        assertTrue(ChatEngine.skipOpeningSync(ChatEngine.IMPORTED_OPENING, "我自己导入的开场白", texts, false))
        // 老的 openingId="" 且首楼对不上，也跳过（兼容旧数据）。
        assertTrue(ChatEngine.skipOpeningSync("", "自定义", texts, false))
        // 正常对话（真实 openingId）不跳过。
        assertFalse(ChatEngine.skipOpeningSync("primary", "开场白一", texts, false))
        // openingId 为空但首楼恰好就是卡里的开场白：正常同步。
        assertFalse(ChatEngine.skipOpeningSync("", "开场白一", texts, false))
        // 撤销改造按原文恢复，不受跳过限制。
        assertFalse(ChatEngine.skipOpeningSync(ChatEngine.IMPORTED_OPENING, "自定义", texts, true))
    }

    @Test fun importedOpeningNeverFallsBackToFirstOpening() {
        val texts = listOf("开场白一", "开场白二")
        // 导入的首楼恰好是卡里第 2 个开场白：哨兵匹配不到任何 id，往下会 fallback 到
        // card.openings.firstOrNull()（第 1 个开场白）把第 2 个覆盖掉 —— 必须无条件跳过。
        assertTrue(ChatEngine.skipOpeningSync(ChatEngine.IMPORTED_OPENING, "开场白二", texts, false))
        // 即使恰好等于第 1 个也应跳过：它是导入对话，不该由工作台改写。
        assertTrue(ChatEngine.skipOpeningSync(ChatEngine.IMPORTED_OPENING, "开场白一", texts, false))
        // 撤销改造按原文恢复的语义保持不变。
        assertFalse(ChatEngine.skipOpeningSync(ChatEngine.IMPORTED_OPENING, "自定义", texts, true))
    }

    // —— G27：删楼后评审孤儿记录按存活 id 清理 ——

    @Test fun reviewLogRetainDropsOrphanEntries() {
        val log = Review.Log(folder.newFolder("reviews"))
        log.put("c", 1L, Review.Log.Entry("一楼原文"))
        log.put("c", 2L, Review.Log.Entry("二楼原文"))
        log.put("c", 3L, Review.Log.Entry("三楼原文"))
        // 回退删掉 2、3 楼：只留存活的 1 楼。
        log.retain("c", setOf(1L))
        assertEquals(setOf(1L), log.all("c").keys)
        assertEquals("一楼原文", log.get("c", 1L)!!.original)
    }

    // —— G14 / G09：拨「改造版」开关换首楼时，首楼变量快照跟着换，只有首楼的对话不残留旧表 ——

    private fun mvuCard(book: String = "") = dev.gorp.app.data.card.CharacterCard.from(
        kotlinx.serialization.json.Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"合成",
            "first_mes":"雨夜。<initvar>{\"体力\":10}</initvar>",
            "alternate_greetings":["清晨。<initvar>{\"体力\":3}</initvar>"],
            "character_book":{"entries":[$book]}}}""",
        ) as kotlinx.serialization.json.JsonObject,
    )

    private fun stat(encoded: String?) = dev.gorp.app.template.FloorVariables.decode(encoded).message[Mvu.STAT].toString()

    @Test fun openingSwapRecomputesMvuSnapshot() {
        val card = mvuCard()
        val old = dev.gorp.app.template.FloorVariables(
            local = kotlinx.serialization.json.buildJsonObject { put("天气", kotlinx.serialization.json.JsonPrimitive("雨")) },
            message = kotlinx.serialization.json.buildJsonObject { put(Mvu.STAT, kotlinx.serialization.json.buildJsonObject { put("体力", kotlinx.serialization.json.JsonPrimitive(10)) }) },
        ).encode()
        val next = ChatEngine.openingVariables(card, "清晨。<initvar>{\"体力\":3}</initvar>", old)
        assertEquals("""{"体力":3}""", stat(next))
        // local 原样保留。
        assertEquals("雨", (dev.gorp.app.template.FloorVariables.decode(next).local["天气"] as kotlinx.serialization.json.JsonPrimitive).content)
        // 换回去：初值也回去。
        assertEquals("""{"体力":10}""", stat(ChatEngine.openingVariables(card, "雨夜。<initvar>{\"体力\":10}</initvar>", next)))
    }

    @Test fun openingSwapWithoutInitvarFallsBackToBookOrEmpty() {
        // 恢复原文时首楼文本已去掉 <initvar>：退到卡里的 [initvar] 条目。
        val withBook = mvuCard("""{"id":1,"comment":"[initvar]初值","content":"{\"体力\":7}"}""")
        assertEquals("""{"体力":7}""", stat(ChatEngine.openingVariables(withBook, "雨夜。", null)))
        // 也没有初值条目：空对象，不留旧开场白的值。
        assertEquals("{}", stat(ChatEngine.openingVariables(mvuCard(), "雨夜。", null)))
    }

    @Test fun openingSwapLeavesNonMvuCardSnapshotAlone() {
        val plain = dev.gorp.app.data.card.CharacterCard.from(
            kotlinx.serialization.json.Json.parseToJsonElement("""{"spec":"chara_card_v2","data":{"name":"合成","first_mes":"雨夜。"}}""") as kotlinx.serialization.json.JsonObject,
        )
        assertEquals(null, ChatEngine.openingVariables(plain, "清晨。", null))
    }

    @Test fun onlyFirstFloorChatDropsOpeningTables() {
        val store = MemoryStore(folder.newFolder("memory"))
        store.putTables("c", setOf(1L), MemoryStore.Tables(1L, mapOf("人物" to listOf(mapOf("row_id" to "1", "name" to "旧开场白里的人")))))
        store.putOptions("c", setOf(1L), MemoryStore.Options(1L, listOf("旧开场白的候选")))
        store.clearAt("c", setOf(1L), 1L)
        val left = store.load("c", setOf(1L))
        assertTrue(left.tables.isEmpty())
        assertEquals(null, left.options)
    }
}
