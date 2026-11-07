package dev.gorp.app.chat

import dev.gorp.app.data.memory.MemoryStore
import dev.gorp.app.data.memory.TableData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 分支 / 导出导入的状态打包：纯函数与往返一致性全部用合成数据验，不依赖数据库、Android，
 * 也不碰用户真实卡 / 模板 / 预设。
 *
 * 合成场景：3 楼（旧 id 10/20/30 → 新 id 101/205/399，故意非连续以抓 off-by-one）、
 * 2 份表、1 条纪要、1 组选项、1 条伏笔，外加剧本 mark、评审记录各一。
 * 另专门验「jsonl 私有段不含插图、导入不写回插图索引」，避免产生裂图的幽灵图。
 */
class StateBundleTest {
    @get:Rule val folder = TemporaryFolder()

    /** 合成一张表：一个值列 v，用文本区分各楼快照（与 MemoryStoreTest 同款）。 */
    private fun table(text: String): TableData =
        mapOf("t" to listOf(mapOf("row_id" to "1", "v" to text)))

    // —— G01：分支按「旧楼 id → 新楼 id」重映射 ——

    @Test fun buildIdMap_zipsOldAndNewIdsInOrder() {
        assertEquals(
            mapOf(10L to 101L, 20L to 205L, 30L to 399L),
            StateBundle.buildIdMap(listOf(10L, 20L, 30L), listOf(101L, 205L, 399L)),
        )
        // 两边长度不等时以短的为准，避免导入被手工改过的 jsonl 时越界。
        assertEquals(mapOf(10L to 101L), StateBundle.buildIdMap(listOf(10L, 20L), listOf(101L)))
    }

    /** 主用例：合成数据 3 楼 / 2 表 / 1 纪要 / 1 选项 / 1 伏笔，断言所有 at/from/to 指向新 id 且不越界。 */
    @Test fun remapMemory_rewritesAllAtFromToToNewIds_withSyntheticG01Data() {
        val oldIds = listOf(10L, 20L, 30L)
        val newIds = listOf(101L, 205L, 399L)
        val idMap = StateBundle.buildIdMap(oldIds, newIds)
        val state = StateBundle.GorpState(
            floorIds = oldIds,
            memory = MemoryStore.Memory(
                summaries = listOf(MemoryStore.Summary(10, 30, "这段的纪要")),      // 1 条纪要
                tables = listOf(                                                     // 2 份表
                    MemoryStore.Tables(10, table("一")),
                    MemoryStore.Tables(30, table("三")),
                ),
                options = MemoryStore.Options(20, listOf("推门", "回头")),           // 1 组选项
                script = listOf(MemoryStore.ScriptMark(30, 120)),
            ),
            threads = listOf(Threads.Thread(1, "神秘人是谁", opened = 1)),           // 1 条伏笔
            reviews = mapOf(20L to Review.Log.Entry("改前原文", score = 7)),
        )

        val memory = StateBundle.remapMemory(state.memory, idMap)
        // 2 份表：at 全指向新 id，内容不变
        assertEquals(listOf(101L, 399L), memory.tables.map { it.at })
        assertEquals(listOf(table("一"), table("三")), memory.tables.map { it.data })
        // 1 条纪要：from/to 全指向新 id，文本不变
        assertEquals(101L, memory.summaries.single().from)
        assertEquals(399L, memory.summaries.single().to)
        assertEquals("这段的纪要", memory.summaries.single().text)
        // 1 组选项：at 指向新 id，条目不变
        assertEquals(205L, memory.options!!.at)
        assertEquals(listOf("推门", "回头"), memory.options!!.items)
        // 剧本 mark 顺带验一下
        assertEquals(listOf(399L), memory.script.map { it.at })

        // 关键断言：映射后所有 at/from/to 都落在 newIds 内（不越界），且没有一个还指向旧 id
        val valid = newIds.toSet()
        val pointers = memory.tables.map { it.at } +
            memory.summaries.flatMap { listOf(it.from, it.to) } +
            listOfNotNull(memory.options?.at) +
            memory.script.map { it.at }
        assertTrue("所有指针都应落在 newIds 内：$pointers", pointers.all { it in valid })
        assertTrue("不能还指向旧 id：$pointers", pointers.none { it in oldIds.toSet() })

        // 评审按 messageId 换 key；伏笔按楼层序号保留（fork 到第 2 楼，opened=1 还在）
        assertEquals(setOf(205L), StateBundle.remapReviews(state.reviews, idMap).keys)
        assertEquals(listOf(1), StateBundle.rewindThreads(state.threads, floor = 2).map { it.id })
    }

    /** 映射不到新楼 id 的条目直接丢掉，避免留下指向不存在楼层的孤儿（也保证「不越界」）。 */
    @Test fun remapMemory_dropsEntriesOutsideIdMap_soNoOrphanPointers() {
        val idMap = StateBundle.buildIdMap(listOf(10L, 20L, 30L), listOf(101L, 205L, 399L))
        val memory = MemoryStore.Memory(
            tables = listOf(MemoryStore.Tables(999, table("指向已删楼"))),
            summaries = listOf(MemoryStore.Summary(10, 999, "跨到已删楼")),
            options = MemoryStore.Options(999, listOf("孤儿选项")),
            script = listOf(MemoryStore.ScriptMark(999, 1)),
        )
        val remapped = StateBundle.remapMemory(memory, idMap)
        assertTrue(remapped.tables.isEmpty())
        assertTrue(remapped.summaries.isEmpty())
        assertNull(remapped.options)
        assertTrue(remapped.script.isEmpty())
    }

    /** 伏笔按楼层序号记账：分支之后埋的线丢掉，分支之后才收的线重新打开。 */
    @Test fun rewindThreads_reopensLinesClosedAfterForkFloor() {
        val threads = listOf(
            Threads.Thread(1, "一直没收的线", opened = 0),
            Threads.Thread(2, "第 3 楼才收的线", opened = 1, closed = 3),
            Threads.Thread(3, "第 5 楼才埋的线", opened = 5),
        )
        val kept = StateBundle.rewindThreads(threads, floor = 2)
        assertEquals(listOf(1, 2), kept.map { it.id })
        assertNull("超过分支点收的线要重新打开", kept[1].closed)
        assertTrue(kept[0].closed == null)
    }

    @Test fun remapReviews_rewritesKeysAndDropsUnmapped() {
        val idMap = StateBundle.buildIdMap(listOf(10L, 20L), listOf(101L, 205L))
        val reviews = mapOf(
            10L to Review.Log.Entry("甲"),
            20L to Review.Log.Entry("乙"),
            999L to Review.Log.Entry("孤儿"),
        )
        val remapped = StateBundle.remapReviews(reviews, idMap)
        assertEquals(setOf(101L, 205L), remapped.keys)
        assertEquals("甲", remapped[101L]!!.original)
        assertEquals("乙", remapped[205L]!!.original)
    }

    // —— G02：jsonl 私有段导出 → 导入往返 ——

    /** 主用例：encode → Transcript.export → readState / parse → buildIdMap → remapMemory，
     *  断言表 / 纪要 / 选项内容一致且 at/from/to 指向新楼 id。 */
    @Test fun exportImportRoundTrip_keepsTablesSummariesOptionsAndPointsAtNewIds() {
        val oldIds = listOf(11L, 22L, 33L)
        val memory = MemoryStore.Memory(
            summaries = listOf(MemoryStore.Summary(11, 33, "开场到收尾的纪要")),
            tables = listOf(MemoryStore.Tables(11, table("初始")), MemoryStore.Tables(33, table("更新"))),
            options = MemoryStore.Options(22, listOf("A", "B")),
            script = listOf(MemoryStore.ScriptMark(33, 50)),
        )
        val state = StateBundle.GorpState(
            floorIds = oldIds,
            memory = memory,
            threads = listOf(Threads.Thread(1, "伏笔", opened = 0)),
            reviews = mapOf(22L to Review.Log.Entry("改前原文", score = 7)),
        )

        // 导出：私有段 → chat_metadata.gorp_state → jsonl 首行
        val gorp = StateBundle.encode(state)
        val floors = oldIds.map { Transcript.Floor("assistant", "第 $it 楼") }
        val jsonl = Transcript.export("你", "卡", floors, 1_700_000_000_000L, gorp)

        // 老路径照常解析楼层；私有段单独读回
        assertEquals(3, Transcript.parse(jsonl).size)
        val decoded = StateBundle.readState(jsonl) ?: error("首行应含 gorp_state 私有段")
        assertEquals(oldIds, decoded.floorIds)
        assertEquals(memory, decoded.memory)          // 表 / 纪要 / 选项 / 剧本内容一致
        assertEquals(state.threads, decoded.threads)
        assertEquals(state.reviews, decoded.reviews)

        // 导入：新楼 id 与旧楼 id 一一对应，重映射写回
        val newIds = listOf(501L, 502L, 503L)
        val idMap = StateBundle.buildIdMap(decoded.floorIds, newIds)
        val remapped = StateBundle.remapMemory(decoded.memory, idMap)
        assertEquals(listOf(501L, 503L), remapped.tables.map { it.at })
        assertEquals(501L, remapped.summaries.single().from)
        assertEquals(503L, remapped.summaries.single().to)
        assertEquals(502L, remapped.options!!.at)
        assertEquals("开场到收尾的纪要", remapped.summaries.single().text)
        assertEquals(listOf(table("初始"), table("更新")), remapped.tables.map { it.data })
        assertEquals(listOf("A", "B"), remapped.options!!.items)
        val valid = newIds.toSet()
        val pointers = remapped.tables.map { it.at } +
            remapped.summaries.flatMap { listOf(it.from, it.to) } +
            listOfNotNull(remapped.options?.at) +
            remapped.script.map { it.at }
        assertTrue("往返后所有 at/from/to 指向新楼 id：$pointers", pointers.all { it in valid })
    }

    /** 老 jsonl 没有 gorp_state：readState 返回 null（不报错），Transcript.parse 仍按原逻辑导入。 */
    @Test fun readState_returnsNullForLegacyJsonl_andParseStillWorks() {
        val legacy = """
            {"user_name":"u","character_name":"c","chat_metadata":{}}
            {"name":"c","is_user":false,"mes":"开场"}
            {"name":"u","is_user":true,"mes":"嗨"}
        """.trimIndent()
        assertNull(StateBundle.readState(legacy))
        assertEquals(2, Transcript.parse(legacy).size)
        // 不带私有段重新导出，同样读不到状态、但楼层照常解析
        val reExported = Transcript.export("u", "c", Transcript.parse(legacy), 0)
        assertNull(StateBundle.readState(reExported))
        assertEquals(2, Transcript.parse(reExported).size)
    }

    /** 私有段只承载按楼层 id 记账的状态，绝不含插图；mes 保持 SillyTavern 纯文本。 */
    @Test fun privateSegment_neverCarriesIllustrations_andMesStaysPlainText() {
        val state = StateBundle.GorpState(
            floorIds = listOf(11L, 22L),
            memory = MemoryStore.Memory(
                tables = listOf(MemoryStore.Tables(11, table("表"))),
                summaries = listOf(MemoryStore.Summary(11, 22, "纪要")),
                options = MemoryStore.Options(22, listOf("选项")),
                script = listOf(MemoryStore.ScriptMark(22, 3)),
            ),
            threads = listOf(Threads.Thread(1, "伏笔", opened = 0)),
            reviews = mapOf(22L to Review.Log.Entry("原文")),
        )
        val gorp = StateBundle.encode(state)
        // 只可能是这几类状态（branches 是可扩展位，version 是格式版本），绝不会出现 illustrations
        val allowed = setOf("floorIds", "memory", "threads", "reviews", "branches", "version")
        assertTrue("私有段只能含状态类：${gorp.keys}", gorp.keys.all { it in allowed })
        assertTrue("私有段不能含 illustrations 键", !gorp.containsKey("illustrations"))

        val jsonl = Transcript.export("你", "卡", listOf(Transcript.Floor("assistant", "纯文本正文")), 0L, gorp)
        val head = jsonl.lineSequence().map(String::trim).first { it.isNotEmpty() }
        assertTrue("jsonl 首行不能出现 illustrations 字段", "illustrations" !in head)
        assertTrue("jsonl 首行不能出现插图书签", listOf("selected", "messageId", "png", "slotId").none { it in head })
        // mes 仍是纯文本，私有段照常读回
        assertEquals("纯文本正文", Transcript.parse(jsonl).single().text)
        assertEquals(state.floorIds, StateBundle.readState(jsonl)!!.floorIds)
    }

    /** 真实写回路径：restore 按新楼 id 写盘，collect 能从同样的 Store 路径读回来；且不产生幽灵图索引。 */
    @Test fun collectRestore_writesRemappedStateFilesReadableByCollect() {
        val files = folder.root
        val oldIds = listOf(7L, 8L, 9L)
        val state = StateBundle.GorpState(
            floorIds = oldIds,
            memory = MemoryStore.Memory(
                tables = listOf(MemoryStore.Tables(7, table("旧表")), MemoryStore.Tables(9, table("新表"))),
                summaries = listOf(MemoryStore.Summary(7, 9, "旧纪要")),
                options = MemoryStore.Options(8, listOf("选项")),
            ),
            threads = listOf(Threads.Thread(1, "伏笔", opened = 0)),
            reviews = mapOf(8L to Review.Log.Entry("原文")),
        )
        val newIds = listOf(70L, 80L, 90L)
        StateBundle.restore(files, "new", state, StateBundle.buildIdMap(oldIds, newIds))

        val read = StateBundle.collect(files, "new", newIds)
        assertEquals(listOf(70L, 90L), read.memory.tables.map { it.at })
        assertEquals(70L, read.memory.summaries.single().from)
        assertEquals(90L, read.memory.summaries.single().to)
        assertEquals(80L, read.memory.options!!.at)
        assertEquals(listOf("选项"), read.memory.options!!.items)
        assertEquals(listOf(1), read.threads.map { it.id })
        assertEquals(setOf(80L), read.reviews.keys)
        // 关键：导入绝不写 illustrations/<chatId>/index.json，避免「有 Record 没 PNG」的幽灵图。
        assertTrue(!java.io.File(files, "illustrations/new/index.json").exists())
    }

    // —— 对话世界书：chats/<id>/book/ 的改动随状态导出导入、随分支复制；记录表生成的条目不落盘也不打包 ——

    private fun entry(text: String) = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject

    @Test fun chatBook_roundTripsThroughExportImport() {
        val files = folder.newFolder("files")
        val store = ChatBooks(java.io.File(files, "chats"))
        store.put("old", 1, entry("""{"id":1,"comment":"改过的学院","content":"合成改动"}"""))
        store.put("old", 7, entry("""{"id":7,"comment":"新线索","content":"合成新增","extensions":{"group":"线索"}}"""))
        store.writeIndex("old", listOf(ChatBook.Item("表格/甲", "表格/甲", "甲", null, "表格·常驻", 3, ChatBook.Source.TABLE)))

        val state = StateBundle.collect(files, "old", listOf(10L))
        assertEquals(setOf(1, 7), state.book.keys)
        // 经 jsonl 私有段走一圈。
        val decoded = StateBundle.decode(StateBundle.encode(state))!!
        assertEquals(state.book, decoded.book)
        // 记录表生成的只读条目不在包里。
        assertTrue(decoded.book.values.none { it.toString().contains("表格") })

        StateBundle.restore(files, "new", decoded, mapOf(10L to 11L))
        val restored = store.overrides("new")
        assertEquals(setOf(1, 7), restored.keys)
        assertEquals(store.overrides("old"), restored)
    }

    @Test fun chatBook_legacyStateWithoutBookStillDecodes() {
        val legacy = entry("""{"floorIds":[1]}""")
        assertEquals(emptyMap<Int, Any>(), StateBundle.decode(legacy)!!.book)
    }

    @Test fun chatBook_followsFork() {
        val files = folder.newFolder("fork")
        val store = ChatBooks(java.io.File(files, "chats"))
        store.put("old", 3, entry("""{"id":3,"comment":"合成","content":"x"}"""))
        StateBundle.forkState(files, "old", "new", emptyMap(), 0)
        assertEquals(store.overrides("old"), store.overrides("new"))
    }

    @Test fun stateVersion_isWrittenAndLegacyStillDecodes() {
        val encoded = StateBundle.encode(StateBundle.GorpState())
        assertEquals("1", encoded["version"].toString())
        // 老格式没有 version：ignoreUnknownKeys + 默认值，照样读得进来。
        val legacy = entry("""{"floorIds":[1]}""")
        assertEquals(1, StateBundle.decode(legacy)!!.version)
    }
}
