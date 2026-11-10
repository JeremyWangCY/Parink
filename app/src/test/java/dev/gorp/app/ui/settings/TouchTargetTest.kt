package dev.gorp.app.ui.settings

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 触控热区门禁：Android 最小可点面积 48×48dp，相邻两颗钮至少让出 8dp。
 *
 * 这几个数字不是审美偏好——18dp 的「清空」图标按空一半，40dp 的发送键连按三次才成两次，
 * 挤在一起的骰子 / 工具 / 发送会连着按到隔壁。所以写成扫描源码的硬约束，改动时不靠记性。
 *
 * 判定只看同一行：本仓库的按钮都是一行写完 modifier，多行链式写法在这里是少数派，
 * 真要写多行时把 [MinTouchTarget] 用上即可（常量本身就在规则里）。
 */
class TouchTargetTest {

    private val root: File = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
    private val sources: List<File> = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test
    fun iconButtonsAreAtLeast48Dp() {
        // IconButton 自带最小热区，但一旦用 size() 压过，压到多少就是多少。
        // 只看按钮自己的 modifier：正文 lambda 里的 Icon 常带 size(18.dp)，那是图标大小，不是热区。
        val bad = mutableListOf<String>()
        val button = Regex("""(IconButton|IconToggleButton)\((.*?)modifier\s*=\s*Modifier[^)]*?size\((\d+)\.dp\)""")
        sources.forEach { file ->
            file.readText().lines().forEachIndexed { i, line ->
                val head = line.substringBefore("{")
                val m = button.find(head) ?: return@forEachIndexed
                if (m.groupValues[3].toInt() < 48) bad += "${file.relativeTo(root).path}:${i + 1}  ${line.trim()}"
            }
        }
        assertTrue("图标键热区小于 48dp：\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun noClickableSmallerThan48Dp() {
        // 给 Icon 直接挂 clickable 是最常见的写法，也是最小命中面：图标多大，热区就多大。
        val bad = mutableListOf<String>()
        val size = Regex("""size\((\d+)\.dp\)""")
        sources.forEach { file ->
            file.readText().lines().forEachIndexed { i, line ->
                if (!line.contains("clickable") && !line.contains("toggleable")) return@forEachIndexed
                val m = size.find(line) ?: return@forEachIndexed
                if (m.groupValues[1].toInt() < 48) bad += "${file.relativeTo(root).path}:${i + 1}  ${line.trim()}"
            }
        }
        assertTrue("可点节点小于 48dp：\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun theSmallCloseAndStepperKeysGoThroughTheSharedHelper() {
        fun text(path: String) = File(root, path).readText()
        val kit = text("dev/gorp/app/ui/settings/Kit.kt")
        // 搜索框的清空键走 IconAction（48 热区、18 图标），不再自己拼 size + clickable。
        assertTrue(kit.contains("IconAction(Icons.Outlined.Close"))
        // 步进器两端 48×48，胶囊视觉仍是 36，行高靠 verticalPad 收回来。
        assertTrue(kit.contains("verticalPad = 3.dp"))
        assertTrue(kit.contains("width(MinTouchTarget).fillMaxHeight()"))
        assertTrue(text("dev/gorp/app/ui/chat/ChatSearchSheet.kt").contains("IconAction("))
        // 对话框底的发送键：热区 48 包着 40 的视觉方块（第 2 包拆文件后在 Composer.kt）。
        val chat = text("dev/gorp/app/ui/chat/Composer.kt")
        assertTrue(chat.contains(".size(MinTouchTarget)"))
        assertTrue(chat.contains(".pressScale(sendPress"))
        assertTrue(!chat.contains(".size(40.dp).pressScale(sendPress"))
    }
}
