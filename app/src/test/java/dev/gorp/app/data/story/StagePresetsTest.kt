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

    @Test
    fun imageStageHasBuiltInPickAndCanBeSwitchedOff() {
        val store = StagePresets(temp.newFolder("skills"))
        assertTrue(StagePresets.IMAGE in StagePresets.STAGES)
        assertTrue(store.isBuiltin(StagePresets.IMAGE, "挑镜头"))
        assertEquals(listOf("挑镜头", "NAI V5 提示词"), store.enabled(StagePresets.IMAGE, CardSetups.Stage()).map { it.name })
        // 关掉内置后没有条目，agent task 回到内置默认文案。
        assertTrue(store.enabled(StagePresets.IMAGE, CardSetups.Stage(off = listOf("挑镜头", "NAI V5 提示词"))).isEmpty())
    }

    @Test
    fun legacyStoryboardBecomesImageSkillOnCardsUsingThatStyleOnce() {
        val root = temp.newFolder("skills")
        val setups = CardSetups(temp.newFolder("setups"))
        setups.put("a", CardSetups.Setup(imageStyle = "写实"))
        setups.put("b", CardSetups.Setup(imageStyle = "别的"))
        setups.put("c", CardSetups.Setup())
        val styles = listOf(
            dev.gorp.app.chat.Illustrator.Style(name = "写实", storyboard = "合成分镜规则 {{count}}"),
            dev.gorp.app.chat.Illustrator.Style(name = "别的"),
        )
        val store = StagePresets(root)
        val cleared = store.migrateStoryboards(styles, setups)
        assertEquals(listOf("写实"), cleared.map { it.name })
        val entry = store.get(StagePresets.IMAGE, "分镜·写实")!!
        assertEquals("合成分镜规则 {{count}}", entry.body)
        assertEquals(listOf("分镜·写实"), setups.get("a").imageStage.skills)
        assertTrue(setups.get("b").imageStage.skills.isEmpty())
        // 没选预设的卡用内置默认，不是「写实」。
        assertTrue(setups.get("c").imageStage.skills.isEmpty())
        // 只跑一次；用户之后改了 / 删了条目不会被复活。
        store.delete(StagePresets.IMAGE, "分镜·写实")
        assertTrue(store.migrateStoryboards(styles, setups).isEmpty())
        assertNull(store.get(StagePresets.IMAGE, "分镜·写实"))
    }

    @Test
    fun oldSetupJsonWithoutImageStageStillLoads() {
        val dir = temp.newFolder("setups")
        File(dir, "old.json").writeText("""{"write":{"model":"m"}}""")
        val setup = CardSetups(dir).get("old")
        assertEquals(CardSetups.Stage(), setup.imageStage)
        assertEquals("m", setup.write.model)
    }

    @Test
    fun switchedOffEntriesAreSkippedInEveryStagePrompt() {
        val store = StagePresets(temp.newFolder("skills"))
        for (stage in StagePresets.STAGES) {
            val builtin = StagePresets.BUILTIN.getValue(stage).first()
            store.save(stage, StagePresets.Entry("自写", body = "合成自写内容$stage"))
            // 默认：内置开、自己写的没勾（不进提示词）。
            val fresh = CardSetups.Stage()
            assertTrue(StagePresets.block(store.enabled(stage, fresh))!!.contains(builtin.body.take(12)))
            assertFalse(StagePresets.block(store.enabled(stage, fresh))!!.contains("合成自写内容"))
            // 关掉内置：拼出的提示词里没有它；重新打开又出现。
            val off = CardSetups.Stage(off = listOf(builtin.name))
            assertFalse(StagePresets.block(store.enabled(stage, off)).orEmpty().contains(builtin.body.take(12)))
            assertTrue(StagePresets.block(store.enabled(stage, off.copy(off = emptyList())))!!.contains(builtin.body.take(12)))
            // 自己写的：勾上出现，取消勾选就没了。
            val on = CardSetups.Stage(skills = listOf("自写"))
            assertTrue(StagePresets.block(store.enabled(stage, on))!!.contains("合成自写内容$stage"))
            assertFalse(StagePresets.block(store.enabled(stage, on.copy(skills = emptyList()))).orEmpty().contains("合成自写内容"))
        }
    }

    @Test
    fun builtinEntriesCannotBeDeletedOrOverwritten() {
        val store = StagePresets(temp.newFolder("skills"))
        for (stage in StagePresets.STAGES) {
            val builtin = StagePresets.BUILTIN.getValue(stage).first()
            assertFalse(store.delete(stage, builtin.name))
            assertTrue(store.isBuiltin(stage, builtin.name))
            assertNotNull(store.get(stage, builtin.name))
            try {
                store.save(stage, StagePresets.Entry(builtin.name, body = "覆盖"))
                org.junit.Assert.fail("内置条目不能被同名保存覆盖")
            } catch (_: IllegalArgumentException) {
            }
            assertTrue(store.get(stage, builtin.name)!!.builtin)
        }
        // 自己写的可以删。
        store.save(StagePresets.PLAN, StagePresets.Entry("临时"))
        assertTrue(store.delete(StagePresets.PLAN, "临时"))
        assertNull(store.get(StagePresets.PLAN, "临时"))
    }

    @Test
    fun oldCardWithoutSwitchFieldsHasEverythingOn() {
        val dir = temp.newFolder("setups")
        File(dir, "old.json").writeText("""{"plan":{"model":"m"},"write":{}}""")
        val setup = CardSetups(dir).get("old")
        assertTrue(setup.plan.off.isEmpty() && setup.plan.skills.isEmpty())
        assertTrue(StagePresets.cardOn(setup.plan))
        val store = StagePresets(temp.newFolder("skills"))
        assertEquals(StagePresets.BUILTIN.getValue(StagePresets.PLAN).map { it.name }, store.enabled(StagePresets.PLAN, setup.plan).map { it.name })
    }

    /** 提示词只能经 enabled() 拿条目：谁绕过开关直接读列表，关掉的条目就会偷偷回到提示词里。 */
    @Test
    fun engineReadsEntriesOnlyThroughEnabled() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val offenders = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.name != "StagePresets.kt" && !it.invariantSeparatorsPath.contains("/ui/") }
            .filter { Regex("""(skillStore|skills)\.(of|get|all)\(""").containsMatchIn(it.readText()) }
            .map { it.name }.toList()
        assertTrue("这些文件绕过了 enabled() 直接读条目：$offenders", offenders.isEmpty())
    }
}
