package dev.gorp.app.data.story

import dev.gorp.app.data.card.CardSetups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 阶段预设按阶段分目录：读写、两次迁移、跨阶段同名、开关。全部是合成数据。 */
class StagePresetsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun eachStageHasItsOwnDirectory() {
        val root = temp.newFolder("skills")
        val store = StagePresets(root)
        store.save(StagePresets.PLAN, StagePresets.Entry("伏笔", "构思用", "先埋后收"))
        assertTrue(File(root, "plan/伏笔.json").exists())
        assertNotNull(store.get(StagePresets.PLAN, "伏笔"))
        assertNull(store.get(StagePresets.WRITE, "伏笔"))
        // 重新读目录也在。
        assertNotNull(StagePresets(root).get(StagePresets.PLAN, "伏笔"))
        // 每个阶段一条内置核心条目；文风不再内置。
        assertTrue(store.isBuiltin(StagePresets.WRITE, "输出格式"))
        assertTrue(store.isBuiltin(StagePresets.REVIEW, "评审范围"))
        assertTrue(store.isBuiltin(StagePresets.UPDATE, "填表只记确凿"))
        assertTrue("纪要的写法并进填表", store.isBuiltin(StagePresets.UPDATE, "纪要保留因果和伏笔"))
        assertFalse("没有总结阶段了", "summary" in StagePresets.STAGES)
        assertTrue(store.isBuiltin(StagePresets.PLAN, "构思结构"))
        assertFalse(store.isBuiltin(StagePresets.WRITE, "文风·克制"))
    }

    @Test
    fun sameNameInTwoStagesDoesNotCollide() {
        val store = StagePresets(temp.newFolder("skills"))
        store.save(StagePresets.WRITE, StagePresets.Entry("节奏", body = "正文版"))
        store.save(StagePresets.PLAN, StagePresets.Entry("节奏", body = "构思版"))
        assertEquals("正文版", store.get(StagePresets.WRITE, "节奏")!!.body)
        assertEquals("构思版", store.get(StagePresets.PLAN, "节奏")!!.body)
        store.delete(StagePresets.WRITE, "节奏")
        assertNull(store.get(StagePresets.WRITE, "节奏"))
        assertEquals("构思版", store.get(StagePresets.PLAN, "节奏")!!.body)
    }

    @Test
    fun migrationMovesRootSkillsIntoWriteAndPrunesCards() {
        val root = temp.newFolder("skills")
        File(root, "老写法.json").writeText("""{"name":"老写法","body":"旧的"}""")
        val setups = CardSetups(temp.newFolder("setups"))
        setups.put(
            "card", CardSetups.Setup(
                write = CardSetups.Stage(skills = listOf("老写法", "文风·克制")),
                plan = CardSetups.Stage(skills = listOf("老写法")),
            ),
        )
        val store = StagePresets(root)
        store.migrate(setups)
        assertFalse(File(root, "老写法.json").exists())
        assertTrue(File(root, "write/老写法.json").exists())
        val setup = CardSetups(File(temp.root, "setups")).get("card")
        assertEquals(listOf("老写法", "文风·克制"), setup.write.skills)
        // 构思目录里没有这条：从构思的名单里去掉。
        assertEquals(emptyList<String>(), setup.plan.skills)
        // 再跑一次不出错、不改东西。
        store.migrate(setups)
        StagePresets(root).migrate(setups)
        assertEquals(listOf("老写法", "文风·克制"), CardSetups(File(temp.root, "setups")).get("card").write.skills)
        assertNotNull(StagePresets(root).get(StagePresets.WRITE, "老写法"))
    }

    @Test
    fun oldStyleSkillsKeepTheirSwitchOrGoToBak() {
        val root = temp.newFolder("skills")
        val setups = CardSetups(temp.newFolder("setups"))
        // 这张卡开过「文风·克制」，没人开过「收尾留钩」和「评审只改硬伤」；评审还选过一份 ST 预设。
        setups.put("card", CardSetups.Setup(write = CardSetups.Stage(skills = listOf("文风·克制")), review = CardSetups.Stage(preset = "某预设")))
        val store = StagePresets(root)
        store.migrate(setups)
        val kept = store.get(StagePresets.WRITE, "文风·克制")
        assertNotNull(kept)
        assertFalse(kept!!.builtin)
        assertTrue(File(root, "write/文风·克制.json").exists())
        assertNull(store.get(StagePresets.WRITE, "收尾留钩"))
        assertTrue(File(root, "write/收尾留钩.json.bak").exists())
        assertTrue(File(root, "review/评审只改硬伤.json.bak").exists())
        val setup = CardSetups(File(temp.root, "setups")).get("card")
        assertEquals("开关照旧", listOf("文风·克制"), setup.write.skills)
        assertNull("ST 预设只归正文", setup.review.preset)
        // 用户条目默认关、内置默认开，本卡要求默认开；关掉的记在 off 里。
        assertEquals(listOf("输出格式", "文风·克制"), store.enabled(StagePresets.WRITE, setup.write).map { it.name })
        assertTrue(StagePresets.cardOn(setup.write))
        val off = setup.write.copy(off = listOf("输出格式", StagePresets.CARD))
        assertEquals(listOf("文风·克制"), store.enabled(StagePresets.WRITE, off).map { it.name })
        assertFalse(StagePresets.cardOn(off))
        // 第二次不再动：删掉 .bak 也不会重新生成。
        File(root, "write/收尾留钩.json.bak").delete()
        StagePresets(root).migrate(setups)
        assertFalse(File(root, "write/收尾留钩.json.bak").exists())
    }
}
