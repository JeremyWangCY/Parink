package dev.gorp.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 底部面板要贴着屏幕底。material3 1.3.x 的 ModalBottomSheet 用面板自己收到的约束高度当整屏高算锚点：
 * 展开位置 = 约束高 − 面板高，而面板在全屏容器里是顶对齐的。限高修饰加在 sheet 的 `modifier` 上，
 * 约束就被压成上限，面板底边停在上限处——初始化面板「浮在半空」就是这样来的。
 */
class SheetAnchorTest {
    /** 照 material3 1.3.1 `ModalBottomSheetContent` 里的锚点算式：展开时面板底边离屏幕顶多远。 */
    private fun expandedBottom(anchorSpacePx: Int, sheetPx: Int): Int = maxOf(0, anchorSpacePx - sheetPx) + sheetPx

    @Test
    fun capOnTheSheetModifierLeavesAGapUnderTheSheet() {
        val screen = 2400
        val cap = sheetCapPx(screen, statusBarPx = 63, gapPx = 147)
        // 内容 900px：约束被压成上限时，底边停在上限处，下面空出一截。
        assertEquals(cap, expandedBottom(anchorSpacePx = cap, sheetPx = 900))
        assertTrue(screen - cap > 0)
        // 限高放进内容里，锚点按整屏算，不管内容多高，底边都在屏幕底。
        for (sheet in listOf(200, 900, cap)) assertEquals(screen, expandedBottom(anchorSpacePx = screen, sheetPx = sheet))
    }

    @Test
    fun noModalBottomSheetConstrainsItsOwnHeight() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val failures = mutableListOf<String>()
        var checked = 0
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val source = file.readText()
            for (match in CALL.findAll(source)) {
                val args = argsAt(source, match.range.last) ?: continue
                checked++
                val modifier = modifierArg(args) ?: continue
                if (HEIGHT.containsMatchIn(modifier)) failures += "${file.relativeTo(root)}:${source.lineAt(match.range.first)}  $modifier"
            }
        }
        assertTrue("没扫到 ModalBottomSheet，路径不对？", checked > 10)
        assertTrue("限高要放进面板内容里，不能加在 sheet 的 modifier 上：\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun cappedSheetCapsItsContentAndPadsTheNavigationBarItself() {
        val dir = listOf(File("src/main/java/dev/gorp/app/ui/settings"), File("app/src/main/java/dev/gorp/app/ui/settings")).first { it.isDirectory }
        val kit = File(dir, "Kit.kt").readText()
        val body = kit.substringAfter("internal fun CappedSheet(").substringBefore("\n}\n")
        assertTrue(body.contains("contentWindowInsets = { WindowInsets(0) }"))
        val column = body.substringAfter("Column(").substringBefore(") {")
        // 上限在导航栏内边距外面：导航栏算进上限，底色铺到导航栏后面。
        assertTrue(column.indexOf("heightIn(max = max)") in 0 until column.indexOf("navigationBarsPadding()"))
        assertTrue(column.contains("animateContentSize("))
    }

    @Test
    fun scannerSeesTheModifierArgumentOnly() {
        val bad = """ModalBottomSheet(onDismissRequest = {}, modifier = Modifier.heightIn(max = 10.dp)) { Text("x") }"""
        val good = """ModalBottomSheet(onDismissRequest = {}) { Column(Modifier.heightIn(max = 10.dp)) {} }"""
        val nested = """ModalBottomSheet(onDismissRequest = {}, dragHandle = { Box(modifier = Modifier.height(4.dp)) }) {}"""
        assertTrue(HEIGHT.containsMatchIn(modifierArg(argsAt(bad, bad.indexOf('('))!!)!!))
        assertEquals(null, modifierArg(argsAt(good, good.indexOf('('))!!))
        assertEquals(null, modifierArg(argsAt(nested, nested.indexOf('('))!!))
    }

    private companion object {
        val CALL = Regex("""\bModalBottomSheet\(""")
        val MODIFIER_ARG = Regex("""^\s*modifier\s*=""")
        val HEIGHT = Regex("""\b(heightIn|height|requiredHeight|requiredHeightIn|sizeIn|fillMaxHeight|fillMaxSize)\(""")

        /** [open] 处的 `(` 到配对 `)` 之间的顶层参数，按顶层逗号切开。 */
        fun argsAt(source: String, open: Int): List<String>? {
            if (source.getOrNull(open) != '(') return null
            var depth = 0
            val args = mutableListOf<String>()
            val cur = StringBuilder()
            for (i in open until source.length) {
                val c = source[i]
                when (c) {
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> depth--
                }
                if (depth == 0) return args + cur.toString()
                if (i == open) continue
                if (c == ',' && depth == 1) { args += cur.toString(); cur.clear() } else cur.append(c)
            }
            return null
        }

        /** 顶层的 `modifier = …` 参数；嵌套在别的参数里的不算。 */
        fun modifierArg(args: List<String>): String? = args.firstOrNull { MODIFIER_ARG.containsMatchIn(it) }?.trim()

        fun String.lineAt(index: Int) = substring(0, index).count { it == '\n' } + 1
    }
}
