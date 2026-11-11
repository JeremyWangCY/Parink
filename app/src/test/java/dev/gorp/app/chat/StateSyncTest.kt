package dev.gorp.app.chat

import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.memory.Sheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // —— G24：纪要超过 MAX_SUMMARIES 被截断时，windowStart 前移补发原文 ——

    private fun summaries(count: Int) = (1..count).map { k -> MemoryStore.Summary(k.toLong(), (k + 5).toLong(), "s$k") }

    @Test fun windowStartMovesBackWhenSummariesWouldBeTruncated() {
        val ids = (1L..40L).toList()
        val userIndices = ids.indices.filter { it % 2 == 1 }   // 20 个玩家楼
        val max = Stages.MAX_SUMMARIES
        // 纪要没超过上限：按 window(4) 算起点。
        val few = ChatEngine.recallWindowStart(userIndices, ids, 4, summaries(30), max)
        // 35 条纪要会被 Stages.memory 的 takeLast(max) 截断：起点前移，发更多原文补漏。
        val many = ChatEngine.recallWindowStart(userIndices, ids, 4, summaries(35), max)
        assertTrue(many < few)
        // 前移后窗口前的纪要恰好不超过 max 条，注入不会被静默截断。
        val older = ChatEngine.olderSummaries(ids, many, summaries(35))
        assertTrue(older.size <= max)
    }

    @Test fun windowStartStillFillsSummaryGaps() {
        val ids = (1L..40L).toList()
        val userIndices = ids.indices.filter { it % 2 == 1 }
        // 纪要只覆盖到 id=10（index 9），窗口起点远在其后：断档时补到 covered+1=10。
        assertEquals(10, ChatEngine.recallWindowStart(userIndices, ids, 4, listOf(MemoryStore.Summary(1, 10, "开局")), Stages.MAX_SUMMARIES))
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

    // —— G14 / G09：老卡升级迁成「档案生效」换首楼时，首楼变量快照跟着换，只有首楼的对话不残留旧表 ——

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
