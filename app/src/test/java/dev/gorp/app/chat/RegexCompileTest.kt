package dev.gorp.app.chat

import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Android 用的是 ICU 正则，JVM 能编译的写法在真机上可能直接崩（未转义的 { }、字符类里的 [ 和 &）。
 * 2026-11-02 就栽在 `{{…}}` 没转义上，整个 App 起不来。这里把项目里手写的正则逐条按 ICU 的规矩检查。
 */
class RegexCompileTest {
    /** 模拟 ICU：不构成量词的 { 和 } 必须转义，字符类里不能直接写 [ 和 &。 */
    private fun icuSafe(pattern: String) {
        var inClass = false
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' && i + 1 < pattern.length -> { i += 2; continue }
                inClass -> when (c) {
                    ']' -> inClass = false
                    '[', '&' -> throw AssertionError("字符类里要转义 [ 和 &：$pattern")
                }
                c == '[' -> inClass = true
                c == '{' -> {
                    // 只有 {n}、{n,}、{n,m} 是量词，其余必须写成 \\{
                    val m = Regex("""\{\d+(?:,\d*)?\}""").find(pattern, i)
                    if (m == null || m.range.first != i) throw AssertionError("花括号要转义：$pattern")
                    i = m.range.last + 1
                    continue
                }
                c == '}' -> throw AssertionError("花括号要转义：$pattern")
            }
            i++
        }
    }

    @Test fun handWrittenRegexesSurviveIcu() {
        val patterns = listOf(
            Workbench.MACRO.pattern,
            Workbench.MARKER.pattern,
            WorkbenchTools.MACRO.pattern,
            WorkbenchTools.MARKER.pattern,
            "<(?:html|div|style|script|details|table)\\b",
            "^[ \\t]{0,3}(`{3,}|~{3,})(.*)$",
            "^[ \\t]{0,3}(`+|~+)[ \\t]*$",
            "\\{\\d+(?:,\\d*)?\\}",
            "(?:[ \\t]*\\r?\\n){3,}",
        )
        patterns.forEach { pattern ->
            icuSafe(pattern)
            assertNotNull("编译失败：$pattern", Regex(pattern))
        }
    }

    /** 没转义的写法在 ICU 上就是这条崩溃原因，回归测试必须拦住。 */
    @Test(expected = AssertionError::class)
    fun unescapedBracesAreCaught() {
        icuSafe("\\{\\{[^}]*}}")
    }

    @Test fun macroRegexMatchesPlaceholders() {
        val found = Workbench.MACRO.findAll("体力 {{体力}} · 好感 {{角色.艾拉.好感度}} · {{// 注释}}").map { it.value }.toList()
        assert(found.size == 3) { "$found" }
        assert(found[0] == "{{体力}}")
    }
}
