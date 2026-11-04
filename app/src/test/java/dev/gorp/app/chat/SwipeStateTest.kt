package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 切 swipe 版本时记录表 / 选项跟着版本走：纯函数单测 + 旧数据反序列化兼容。
 * 全部用合成数据，不依赖数据库 / 模型 / 真实卡 / 模板 / 预设。
 */
class SwipeStateTest {
    private fun table(text: String): dev.gorp.app.data.memory.TableData =
        mapOf("t" to listOf(mapOf("row_id" to "1", "v" to text)))

    private val tablesA: dev.gorp.app.data.memory.TableData = table("A 版的表")
    private val tablesB: dev.gorp.app.data.memory.TableData = table("B 版的表")
    private val optionsA = listOf("A 选项一", "A 选项二")
    private val optionsB = listOf("B 选项一", "B 选项二", "B 选项三")

    /** 完整切换流：当前在 B，切到 A，再切回 B；表 / 选项各归各版，切回 B 时选项不为空。 */
    @Test fun switchingVersionsKeepsTablesAndOptionsPerVersion() {
        // 初始：A 版存过自己的表/选项；B 版是当前显示版，快照还在 memory 里、没收进版本列表。
        val versions = listOf(
            Swipes.Version("A 正文", null, tablesA, optionsA),
            Swipes.Version("B 正文", null, null, null),
        )
        // 切到 A（step -1）：先把 memory 里当前楼这份 B 快照收进版本列表，再从 A 取回。
        val captured = SwipeState.capture(versions, 1, tablesB, optionsB)
        assertEquals(tablesB, captured[1].tables)
        assertEquals(optionsB, captured[1].options)

        val (tablesOnA, optionsOnA) = SwipeState.restore(captured[0], emptyMap())
        assertEquals(tablesA, tablesOnA)
        assertEquals(optionsA, optionsOnA)

        // 切回 B（step +1）：B 的快照已被 capture 收进版本列表，取回即可，选项不能为空。
        val (tablesOnB, optionsOnB) = SwipeState.restore(captured[1], emptyMap())
        assertEquals(tablesB, tablesOnB)
        assertEquals(optionsB, optionsOnB)
        assertTrue("切回 B 版后选项不能为空", optionsOnB!!.isNotEmpty())
    }

    /** 目标版没有独立表快照：用该楼之前的中性基线兜底，选项照目标版原样（没有就不显示）。 */
    @Test fun versionWithoutOwnSnapshotFallsBackToNeutralBase() {
        val base: dev.gorp.app.data.memory.TableData = table("该楼之前的中性基线")
        val target = Swipes.Version("没存过表的版本", null, null, null)
        val (tables, options) = SwipeState.restore(target, base)
        assertEquals(base, tables)
        assertNull(options)
    }

    /** 目标版连基线都没有：不显示这一楼的表，避免把上一版正文算出的错版数据留在界面上。 */
    @Test fun noSnapshotAndNoBaseShowsNoTable() {
        val (tables, _) = SwipeState.restore(Swipes.Version("空版本", null, null, null), emptyMap())
        assertNull(tables)
    }

    /** capture 只刷新当前版，别的版本快照原样保留。 */
    @Test fun captureOnlyTouchesTheCurrentVersion() {
        val versions = listOf(
            Swipes.Version("A", null, tablesA, optionsA),
            Swipes.Version("B", null, tablesB, optionsB),
        )
        val fresh: dev.gorp.app.data.memory.TableData = table("刷新后的当前版表")
        val freshOptions = listOf("刷新后的选项")
        val captured = SwipeState.capture(versions, 0, fresh, freshOptions)
        // 当前版（index 0）被刷新成传入的快照。
        assertEquals(fresh, captured[0].tables)
        assertEquals(freshOptions, captured[0].options)
        // 别的版本（index 1）原样保留，不受影响。
        assertEquals(tablesB, captured[1].tables)
        assertEquals(optionsB, captured[1].options)
    }

    /** 旧数据反序列化兼容：只有 content/variables 的旧 JSON，新增字段给默认 null。 */
    @Test fun oldVersionJsonDecodesWithDefaultNullStateFields() {
        val old = """[{"content":"旧版正文","variables":null},{"content":"第二版","variables":null}]"""
        val versions = Swipes.decode(old)
        assertEquals(2, versions.size)
        assertEquals("旧版正文", versions[0].content)
        assertNull(versions[0].tables)
        assertNull(versions[0].options)
        assertNull(versions[1].tables)
        assertNull(versions[1].options)
    }

    /** 新字段能随版本列表编码再解码原样带回（切版本写回的就是这种 JSON）。 */
    @Test fun newStateFieldsSurviveEncodeDecodeRoundTrip() {
        val encoded = Swipes.encode(listOf(Swipes.Version("A", null, tablesA, optionsA), Swipes.Version("B", null, null, null)))!!
        val round = Swipes.decode(encoded)
        assertEquals(tablesA, round[0].tables)
        assertEquals(optionsA, round[0].options)
        assertNull(round[1].tables)
        assertNull(round[1].options)
    }
}
