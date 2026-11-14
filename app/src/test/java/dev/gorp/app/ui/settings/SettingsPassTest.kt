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

    /**
     * 模型编辑：删除 / 取消 / 保存栏平时在滚动区外面，固定在弹层底部（走查 A2）；
     * 只有面板被键盘挤得很矮时（[CompactSheetScope] 给的 compact）才放进滚动区最后一项跟着滚，不然滚动区被压没。
     */
    @Test fun modelEditorPinsItsActionBar() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val source = File(dir, "ServiceList.kt").readText()
        val editor = source.substringAfter("private fun ModelEditor(").substringBefore("\n}\n")
        val scroll = editor.indexOf("verticalScroll(")
        val pinned = editor.indexOf("if (!imeOpen) actions(false)")
        val folded = editor.indexOf("if (imeOpen) actions(true)")
        assertTrue(scroll >= 0 && editor.contains("SheetActions("))
        // 平时：固定的那一处在滚动区后面；紧凑时：滚动区里最后一项（在固定那处之前、滚动区收口之前）。
        assertTrue(pinned > scroll)
        assertTrue(folded in (scroll + 1) until pinned)
        // 滚动区是 weight(1f, fill = false) 的那一列。
        assertTrue(editor.substring(0, scroll).contains("weight(1f, fill = false)"))
    }

    /**
     * 模型编辑里「选服务商」的面板和删除确认转屏后要还开着：状态要用 rememberSaveable，
     * 否则转屏后面板直接关掉，选择器里的搜索词也跟着没了。API Key 的「显示」故意不存。
     */
    @Test fun modelEditorKeepsPickerAndDeleteConfirmAcrossRotation() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val source = File(dir, "ServiceList.kt").readText()
        val editor = source.substringAfter("private fun ModelEditor(").substringBefore("\n}\n")
        assertTrue(editor.contains("var switching by rememberSaveable { mutableStateOf(false) }"))
        assertTrue(editor.contains("var deleting by rememberSaveable { mutableStateOf(false) }"))
        assertTrue(editor.contains("var showKey by remember { mutableStateOf(false) }"))
    }

    /**
     * 分享导出文件的意图要带文件名：只有 EXTRA_STREAM 时系统分享面板拿不到名字，预览显示成文档 Uri 末段的一个数字（「16」）。
     * 所以 shareIntent 要同时设 ClipData（面板优先取它）、EXTRA_TITLE，并且导出面板里的分享按钮只能走它，不能再手搓意图。
     */
    @Test fun exportShareIntentCarriesTheFileName() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val source = File(dir, "TransferSheets.kt").readText()
        val builder = source.substringAfter("internal fun shareIntent(").substringBefore("\n}\n")
        assertTrue(builder.contains("setClipData(android.content.ClipData.newUri("))
        assertTrue(builder.contains("Intent.EXTRA_TITLE"))
        assertTrue(builder.contains("displayName(context, uri)"))
        assertTrue(source.contains("Intent.createChooser(shareIntent(context, uri)"))
        assertTrue(!source.contains("Intent(Intent.ACTION_SEND).setType"))
    }

    /**
     * 导出成功后底部两个按钮要换字：「取消」改「完成」（办完了就不是取消），「导出」改「再导出一份」。
     * 共享的 SheetActions 加了 dismissLabel，默认还是「取消」，别的弹层不受影响。
     */
    @Test fun exportSheetButtonsReflectFinishedState() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val kit = File(dir, "Kit.kt").readText()
        assertTrue(kit.contains("dismissLabel: String = \"取消\""))
        assertTrue(kit.contains("Text(dismissLabel)"))
        val sheets = File(dir, "TransferSheets.kt").readText()
        assertTrue(sheets.contains("dismissLabel = if (finished != null) \"完成\" else \"取消\""))
        assertTrue(sheets.contains("saveLabel = if (finished != null) \"再导出一份\" else \"导出\""))
    }

    /**
     * 导入页的三处细节：取消选择器要清掉旧的错误提示（否则没选新文件还留着上次的红字）；
     * 「同名内容」那段长说明只在所选类别含角色卡 / 对话 / 世界书等时才显示；
     * 合计行写明单位（按文件和数据行计），免得和每类的「N 项」对不上。
     */
    @Test fun importSheetKeepsMessagesHonest() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val source = File(dir, "TransferSheets.kt").readText()
        assertTrue(source.contains("if (uri != null) load(uri) else problem = null"))
        assertTrue(source.contains("if (selected.any { (category, ids) -> ids.isNotEmpty() && (category == Category.CARDS || category == Category.CHATS || category == Category.TEXTS) }) Faint("))
        assertTrue(source.contains("按文件和数据行计"))
    }

    /**
     * 带 danger 的次要按钮禁用时不能再盖红色：文字颜色写死成 error 会盖过 TextButton 自带的禁用灰，
     * 「清空」在 0 行的表上被禁用了还是红的，点了没反应也看不出为什么。
     */
    @Test fun disabledDangerActionDoesNotForceErrorColor() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val source = File(dir, "Kit.kt").readText()
        val action = source.substringAfter("internal fun SecondaryAction(").substringBefore("\n}\n")
        assertTrue(action.contains("if (danger && enabled) MaterialTheme.colorScheme.error else Color.Unspecified"))
        assertTrue(!action.contains("if (danger) MaterialTheme.colorScheme.error"))
    }

    /**
     * 选对话、对话世界书两个弹层的标题和下面的内容（卡片、搜索框、筛选行）同一条左边线：都是 16dp。
     * 标题曾经写成 24dp，比内容多缩进 8dp，在截图里一眼能看出没对齐。
     */
    @Test fun chatBookSheetTitlesAlignWithTheirContent() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/cards"), File("app/src/main/java/dev/gorp/app/ui/cards")).first { it.isDirectory }
        val source = File(dir, "ChatBookSheet.kt").readText()
        assertTrue(!source.contains("padding(start = 24.dp, bottom = 8.dp)"))
        assertTrue(source.contains("Text(\"选一个对话\", style = MaterialTheme.typography.titleMedium.tight(), modifier = Modifier.padding(start = 16.dp, bottom = 8.dp))"))
    }
}
