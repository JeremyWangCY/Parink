package dev.gorp.app.chat

/**
 * EJS 脚本块的括号配对检查（JVM 侧没有 V8，编译前先挡住最常见的坏法）。
 *
 * 把所有 `<% … %>`（含 `<%_ <%- <%=`，不含注释 `<%#` 和字面量 `<%%`）里的代码按顺序拼起来，跳过字符串、模板字符串和注释，
 * 数 `{}` `()` `[]` 配不配对。改写时删掉一段 `<% if (…) { %> … <% } %>` 却多删或少删了一个 `<% } %>`，
 * ejs 编译时外面那层 `try { … } catch` 就对不上，V8 报「Unexpected token 'catch'」，整条降级成静态文字。
 */
object EjsCheck {
    private val TAG = Regex("<%([_=\\-#%]?)([\\s\\S]*?)[_\\-]?%>")
    private val PAIRS = mapOf('}' to '{', ')' to '(', ']' to '[')

    /** 脚本块里的代码（按出现顺序，用换行隔开）；没有 EJS 时为空串。 */
    fun code(text: String): String = TAG.findAll(text)
        .filter { it.groupValues[1] != "#" && it.groupValues[1] != "%" }
        .joinToString("\n") { it.groupValues[2] }

    /** 括号不配对时说哪里不对（给模型看的一句话），配对或没有 EJS 时为 null。 */
    fun problem(text: String): String? {
        if ("<%" !in text) return null
        val stack = ArrayDeque<Char>()
        val code = code(text)
        var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                c == '/' && code.getOrNull(i + 1) == '/' -> { while (i < code.length && code[i] != '\n') i++; continue }
                c == '/' && code.getOrNull(i + 1) == '*' -> { val end = code.indexOf("*/", i + 2); i = if (end < 0) code.length else end + 2; continue }
                c == '\'' || c == '"' || c == '`' -> { i = skipString(code, i); continue }
                c in "{([" -> stack.addLast(c)
                c in "})]" -> {
                    val open = stack.removeLastOrNull()
                    if (open != PAIRS[c]) return if (open == null) "多了一个 `$c`（脚本块里的 `<% } %>` 比 `{` 多）" else "`$open` 和 `$c` 对不上"
                }
            }
            i++
        }
        if (stack.isEmpty()) return null
        val braces = stack.count { it == '{' }
        return if (braces > 0) "少了 $braces 个 `}`（删段落时连带删掉了 `<% } %>`？）" else "`${stack.last()}` 没有闭合"
    }

    /** 从引号处跳到字符串结尾之后；模板字符串里的 `${…}` 一并跳过。 */
    private fun skipString(code: String, start: Int): Int {
        val quote = code[start]
        var i = start + 1
        while (i < code.length) {
            val c = code[i]
            when {
                c == '\\' -> i++
                c == quote -> return i + 1
                quote != '`' && c == '\n' -> return i + 1
            }
            i++
        }
        return i
    }
}
