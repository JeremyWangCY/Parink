package dev.gorp.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Android 用 ICU 正则，JVM 单测用 java.util.regex：JVM 能接受的字面量花括号（如 `]}`、`{{user}}`），
 * ICU 会当成语法错误，放在 object 的静态字段里时整个类初始化失败（TableSql 就这样崩过）。
 * Robolectric 下也还是 JVM 正则，测不出来，所以这里静态扫描 src/main 里所有 `Regex(...)` 的字面量：
 * 不属于 `{n}` / `{n,}` / `{n,m}` 量词的 `{` `}`、字符类外面多出来的 `]`，一律要求转义。
 */
class RegexPortabilityTest {
    @Test
    fun checkerFlagsIcuIncompatiblePatterns() {
        assertTrue(problem("""\{\[sql\s+"((?:[^"\\]|\\.)*)"\s*]}""") != null)
        assertTrue(problem("""\{\{user}}""") != null)
        assertTrue(problem("""a{b""") != null)
        assertTrue(problem("""[{}]""") != null)
        assertTrue(problem("""a]""") != null)
        assertEquals(null, problem("""\{\[sql\s+"((?:[^"\\]|\\.)*)"\s*\]\}"""))
        assertEquals(null, problem("""a{2}b{1,}c{0,3}\{\}[\]a\[]"""))
        assertEquals(null, problem("""[]a]\p{L}\x{41}[^]]"""))
    }

    @Test
    fun mainSourceRegexLiteralsArePortableToIcu() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val failures = mutableListOf<String>()
        var checked = 0
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val source = file.readText()
            for (match in CALL.findAll(source)) {
                val literal = literalAt(source, match.range.last + 1) ?: continue
                checked++
                problem(literal)?.let { failures += "${file.relativeTo(root)}:${source.lineAt(match.range.first)} $it  in  $literal" }
            }
        }
        assertTrue("没扫到正则，路径不对？", checked > 50)
        assertTrue("ICU 不接受的正则：\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    private fun String.lineAt(index: Int) = substring(0, index).count { it == '\n' } + 1

    /** `Regex(` 后面紧跟的第一个字符串字面量（原样或普通字符串），模板 `${...}` / `$name` 换成占位字母。 */
    private fun literalAt(source: String, start: Int): String? {
        var i = start
        while (i < source.length && source[i].isWhitespace()) i++
        if (source.startsWith("\"\"\"", i)) {
            val end = source.indexOf("\"\"\"", i + 3).takeIf { it >= 0 } ?: return null
            return templates(source.substring(i + 3, end))
        }
        if (i >= source.length || source[i] != '"') return null
        val out = StringBuilder()
        i++
        while (i < source.length && source[i] != '"') {
            val c = source[i]
            if (c == '\\' && i + 1 < source.length) {
                when (val next = source[i + 1]) {
                    'n' -> out.append('\n'); 't' -> out.append('\t'); 'r' -> out.append('\r')
                    'u' -> { out.append(source.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                    else -> out.append(next)
                }
                i += 2
                continue
            }
            out.append(c)
            i++
        }
        return templates(out.toString())
    }

    private fun templates(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            if (text[i] == '$' && i + 1 < text.length && text[i + 1] == '{') {
                var depth = 0
                var j = i + 1
                while (j < text.length) {
                    if (text[j] == '{') depth++ else if (text[j] == '}' && --depth == 0) break
                    j++
                }
                out.append('x')
                i = j + 1
            } else if (text[i] == '$' && i + 1 < text.length && (text[i + 1].isLetter() || text[i + 1] == '_')) {
                var j = i + 1
                while (j < text.length && (text[j].isLetterOrDigit() || text[j] == '_')) j++
                out.append('x')
                i = j
            } else {
                out.append(text[i])
                i++
            }
        }
        return out.toString()
    }

    /** ICU 会拒绝的地方，没有就是 null。 */
    private fun problem(pattern: String): String? {
        var i = 0
        var depth = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' -> {
                    val next = pattern.getOrNull(i + 1)
                    i += 2
                    // \p{L}、\x{41}、\N{name} 的花括号是语法本身。
                    if (next in BRACED && pattern.getOrNull(i) == '{') i = pattern.indexOf('}', i).let { if (it < 0) return "未闭合的 \\$next{" else it + 1 }
                    continue
                }
                c == '[' -> {
                    depth++
                    i++
                    if (pattern.getOrNull(i) == '^') i++
                    // 紧跟在 [ 或 [^ 后面的 ] 是字面量。
                    if (pattern.getOrNull(i) == ']') i++
                    continue
                }
                c == ']' -> {
                    if (depth == 0) return "第 $i 位的 ] 没转义"
                    depth--
                }
                c == '{' -> {
                    if (depth > 0) return "字符类里第 $i 位的 { 没转义"
                    val quantifier = QUANTIFIER.matchAt(pattern, i) ?: return "第 $i 位的 { 不是量词，要转义"
                    i = quantifier.range.last + 1
                    continue
                }
                c == '}' -> return if (depth > 0) "字符类里第 $i 位的 } 没转义" else "第 $i 位的 } 没转义"
            }
            i++
        }
        return null
    }

    private companion object {
        val CALL = Regex("""(?<![\w.])Regex\(""")
        val QUANTIFIER = Regex("""\{\d+(,\d*)?\}""")
        val BRACED = setOf('p', 'P', 'x', 'N')
    }
}
