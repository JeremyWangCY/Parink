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

/** Skill 按阶段分目录：读写、旧目录迁移、跨阶段同名。全部是合成数据。 */
class WritingSkillsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun eachStageHasItsOwnDirectory() {
        val root = temp.newFolder("skills")
        val store = WritingSkills(root)
        store.save(WritingSkills.PLAN, WritingSkills.Skill("伏笔", "构思用", "先埋后收"))
        assertTrue(File(root, "plan/伏笔.json").exists())
        assertNotNull(store.get(WritingSkills.PLAN, "伏笔"))
        assertNull(store.get(WritingSkills.WRITE, "伏笔"))
        // 重新读目录也在。
        assertNotNull(WritingSkills(root).get(WritingSkills.PLAN, "伏笔"))
        // 内置归属：文风·克制在正文，评审只改硬伤在评审。
        assertTrue(store.isBuiltin(WritingSkills.WRITE, "文风·克制"))
        assertTrue(store.isBuiltin(WritingSkills.REVIEW, "评审只改硬伤"))
        assertTrue(store.isBuiltin(WritingSkills.UPDATE, "填表只记确凿"))
        assertFalse(store.isBuiltin(WritingSkills.PLAN, "文风·克制"))
    }

    @Test
    fun sameNameInTwoStagesDoesNotCollide() {
        val store = WritingSkills(temp.newFolder("skills"))
        store.save(WritingSkills.WRITE, WritingSkills.Skill("节奏", body = "正文版"))
        store.save(WritingSkills.SUMMARY, WritingSkills.Skill("节奏", body = "总结版"))
        assertEquals("正文版", store.get(WritingSkills.WRITE, "节奏")!!.body)
        assertEquals("总结版", store.get(WritingSkills.SUMMARY, "节奏")!!.body)
        store.delete(WritingSkills.WRITE, "节奏")
        assertNull(store.get(WritingSkills.WRITE, "节奏"))
        assertEquals("总结版", store.get(WritingSkills.SUMMARY, "节奏")!!.body)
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
        val store = WritingSkills(root)
        store.migrate(setups::pruneSkills)
        assertFalse(File(root, "老写法.json").exists())
        assertTrue(File(root, "write/老写法.json").exists())
        val setup = CardSetups(File(temp.root, "setups")).get("card")
        assertEquals(listOf("老写法", "文风·克制"), setup.write.skills)
        // 构思目录里没有这条：从构思的名单里去掉。
        assertEquals(emptyList<String>(), setup.plan.skills)
        // 再跑一次不出错、不改东西。
        store.migrate(setups::pruneSkills)
        WritingSkills(root).migrate(setups::pruneSkills)
        assertEquals(listOf("老写法", "文风·克制"), CardSetups(File(temp.root, "setups")).get("card").write.skills)
        assertNotNull(WritingSkills(root).get(WritingSkills.WRITE, "老写法"))
    }
}
