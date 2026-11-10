package dev.gorp.app.ui.settings

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 确认框和一次性提示只许越来越统一，不许倒退。
 *
 * 新代码一律用 Confirm / ConfirmDialog 和 Feedback.show（见 Kit.kt 顶上的弹层规矩）。
 * 存量的手写 AlertDialog 和 Toast 记在下面的上限表里：只查「不超过」，改掉几处不用回来改表，
 * 新文件里出现、或者某个文件比表里多，就不过。全部迁完后把表清空，这里就成了硬禁令。
 */
class FeedbackGuardTest {

    private val root: File = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
    private val ui = File(root, "dev/gorp/app/ui")

    private fun counts(token: String): Map<String, Int> =
        ui.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(ui).invariantSeparatorsPath to it.readText().split(token).size - 1 }
            .filterValues { it > 0 }

    private fun check(token: String, ceiling: Map<String, Int>, what: String) {
        val over = counts(token).filter { (file, n) -> n > (ceiling[file] ?: 0) }
        assertTrue(
            "$what 比上限多（改用 Kit.kt 顶上说的统一组件）：\n" + over.entries.joinToString("\n") { (f, n) -> "$f  $n > ${ceiling[f] ?: 0}" },
            over.isEmpty(),
        )
    }

    @Test
    fun handWrittenDialogsDoNotGrow() = check(
        "AlertDialog(",
        mapOf(
            // 唯一的实现：ConfirmDialog。
            "theme/Chrome.kt" to 1,
            // 存量，待各包迁走。
            "cards/CardLibraryScreen.kt" to 3,
            "chat/ChatScreen.kt" to 8,
            "chat/IllustrationDetail.kt" to 2,
            "chat/PromptInspector.kt" to 2,
            "chat/StatePanel.kt" to 3,
            "chat/StorySheets.kt" to 1,
            "settings/CardSetupSheet.kt" to 1,
            "settings/GeneralPanel.kt" to 1,
            "settings/PluginPanel.kt" to 3,
            "settings/WorkbenchSheet.kt" to 2,
        ),
        "手写 AlertDialog",
    )

    @Test
    fun toastsDoNotGrow() = check(
        "Toast.makeText",
        mapOf(
            "chat/CardFrame.kt" to 1,
            "chat/ChatScreen.kt" to 2,
            "chat/ChatViewModel.kt" to 10,
            "chat/IllustrationDetail.kt" to 1,
            "chat/MaskCanvas.kt" to 2,
            "chat/StatePanel.kt" to 2,
            "chat/StorySheets.kt" to 2,
            "settings/GeneralPanel.kt" to 1,
            "settings/ImageList.kt" to 4,
            "settings/PluginPanel.kt" to 2,
            "settings/PresetList.kt" to 1,
            "settings/SheetList.kt" to 2,
            "settings/WritingPanel.kt" to 1,
        ),
        "Toast",
    )

    @Test
    fun emptyStateIsBlank() {
        // EmptyState 只剩一个转调 Blank 的过渡壳；不许有新的调用方。
        val callers = counts("EmptyState(").keys - "theme/ContentPage.kt"
        assertTrue("新代码请用 Blank：$callers", callers.all { it == "chat/StatePanel.kt" })
    }
}
