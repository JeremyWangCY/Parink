package dev.gorp.app.ui.settings

import dev.gorp.app.ui.cards.isRegex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 设置页走查（2026-11-07）改动里的纯函数和源码约定。全合成数据。 */
class SettingsPassTest {

    @Test fun sharedLeadOnlyWhenEveryNoteOpensTheSameWay() {
        assertEquals("每轮按剧情更新。", sharedLead(listOf("每轮按剧情更新。记主角。", "每轮按剧情更新。记地点。")))
        assertNull(sharedLead(listOf("每轮按剧情更新。记主角。")))
        assertNull(sharedLead(listOf("每轮按剧情更新。记主角。", "只在开场写。记地点。")))
        assertNull(sharedLead(listOf("没有句号", "没有句号")))
    }

    @Test fun shortModelDropsTheVendor() {
        assertEquals("model-a", shortModel("vendor · model-a"))
        assertEquals("model-a", shortModel("model-a"))
    }

    @Test fun regexKeysAreRecognized() {
        assertTrue(isRegex("关键词：/猫|狗/i"))
        assertTrue(isRegex("关键词：雨伞,/走廊.*/"))
        assertFalse(isRegex("关键词：雨伞,走廊"))
        assertFalse(isRegex("常驻"))
        assertFalse(isRegex("关键词：a/b"))
    }

    /** 开关只用 Kit 里的 GorpSwitch：裸 Switch 关闭态的轨道和拇指同色（走查 A1）。 */
    @Test fun noBareSwitchOutsideKit() {
        val root = listOf(File("src/main/java/dev/gorp/app/ui"), File("app/src/main/java/dev/gorp/app/ui")).first { it.isDirectory }
        val bare = Regex("""(?<![\w.])Switch\(""")
        val offenders = root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "Kit.kt" }
            .filter { file -> file.readLines().any { line -> !line.trimStart().startsWith("//") && bare.containsMatchIn(line) } }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), offenders)
    }

    /** 模型编辑：删除 / 取消 / 保存栏在滚动区外面，固定在弹层底部（走查 A2）。 */
    @Test fun modelEditorPinsItsActionBar() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val source = File(dir, "ServiceList.kt").readText()
        val editor = source.substringAfter("private fun ModelEditor(").substringBefore("\n}\n")
        val scroll = editor.indexOf("verticalScroll(")
        val actions = editor.indexOf("SheetActions(")
        assertTrue(scroll >= 0 && actions > scroll)
        // 滚动区是 weight(1f, fill = false) 的那一列，SheetActions 不在它里面：它前面那一列已经收口。
        assertTrue(editor.substring(scroll, actions).contains("weight(1f, fill = false)") || editor.substring(0, scroll).contains("weight(1f, fill = false)"))
    }
}
