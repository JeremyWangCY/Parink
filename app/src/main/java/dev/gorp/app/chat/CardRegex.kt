package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 人物卡正则（extensions.regex_scripts），对照 dsh-tavern 的 tavern-regex-engine：
 * placement 1 是玩家输入、2 是模型输出；markdownOnly 只改显示，promptOnly 只改发给模型的文本，两者都不勾时两边都改（原文不动）。
 * minDepth/maxDepth 按楼层深度（最后一楼为 0）筛选。
 */
object CardRegex {
    data class Script(
        val name: String,
        val find: String,
        val replace: String,
        val trims: List<String>,
        val placement: Set<Int>,
        val markdownOnly: Boolean,
        val promptOnly: Boolean,
        val minDepth: Int?,
        val maxDepth: Int?,
        /** 只有 [parse] 带 keepDisabled 时才会是 false（预设优化要知道原本关着的正则）。 */
        val enabled: Boolean = true,
    )

    /** 文本片段：普通正文，或要放进 WebView 的 HTML。 */
    sealed interface Segment {
        data class Text(val text: String) : Segment
        data class Html(val html: String) : Segment
        /** 正文里第 [index] 个出图块的位置（[ImageBlocks]）。 */
        data class Image(val index: Int, val title: String) : Segment
    }

    fun scripts(card: CharacterCard): List<Script> = parse(card.extensions["regex_scripts"] as? JsonArray)

    /** 预设和人物卡一起用时，预设的在前（ST 先跑全局和预设正则，再跑角色正则）。 */
    fun scripts(card: CharacterCard, preset: Preset?): List<Script> = preset?.regex.orEmpty() + scripts(card)

    fun parse(array: JsonArray?, keepDisabled: Boolean = false): List<Script> = array.orEmpty().mapNotNull { item ->
        val raw = item as? JsonObject ?: return@mapNotNull null
        val off = raw.bool("disabled") == true || raw.bool("enabled") == false
        if (off && !keepDisabled) return@mapNotNull null
        Script(
            name = raw.str("scriptName") ?: raw.str("name") ?: raw.str("id").orEmpty(),
            find = raw.str("findRegex") ?: return@mapNotNull null,
            replace = raw.str("replaceString").orEmpty(),
            trims = (raw["trimStrings"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty) },
            placement = (raw["placement"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.intOrNull }.toSet(),
            markdownOnly = raw.bool("markdownOnly") == true,
            promptOnly = raw.bool("promptOnly") == true,
            minDepth = (raw["minDepth"] as? JsonPrimitive)?.intOrNull,
            maxDepth = (raw["maxDepth"] as? JsonPrimitive)?.intOrNull,
            enabled = !off,
        )
    }

    /** [display] 为真是显示，否则是发给模型。[macros] 用来展开替换文本里的 {{user}} 一类宏。 */
    fun apply(text: String, scripts: List<Script>, user: Boolean, depth: Int, display: Boolean, macros: Macros? = null): String {
        var result = text
        val placement = if (user) 1 else 2
        for (script in scripts) {
            if (placement !in script.placement) continue
            if (display && script.promptOnly && !script.markdownOnly) continue
            if (!display && script.markdownOnly && !script.promptOnly) continue
            if (script.minDepth != null && script.minDepth >= 0 && depth < script.minDepth) continue
            if (script.maxDepth != null && script.maxDepth >= 0 && depth > script.maxDepth) continue
            val compiled = cached(script.find) ?: continue
            val template = macros?.render(script.replace) ?: script.replace
            val input = result
            val replace = { match: MatchResult -> substitute(template, match, script.trims).let { if (display) ownLines(it, input, match.range) else it } }
            result = runCatching { compiled.replace(result, replace) }.getOrDefault(result)
        }
        return result
    }

    /**
     * 显示侧唯一的清洗顺序：先跑卡正则（它可能把变量协议块换成可见面板），再去掉没被处理的协议块，
     * 最后按统一标签表拆包 / 隐藏。楼层、兜底渲染、工作台预览、开场白大预览、搜索索引都从这里走。
     *
     * 以前工作台是「先 strip 再 apply」，协议块在脚本看到之前就没了，预览和验收会和真实楼层不一致。
     * [scripts] 给空表就是「正则还没跑到」的那条路径（原文兜底）。
     */
    fun shown(
        text: String,
        scripts: List<Script> = emptyList(),
        user: Boolean = false,
        depth: Int = 0,
        macros: Macros? = null,
    ): String = Tags.display(Mvu.strip(apply(text, scripts, user, depth, display = true, macros)))

    /**
     * 显示链最后一环：拆段 + 出图块占位。HTML 面板会把正文切成好几个 [Segment.Text]，
     * 每段各自调 [ImageBlocks.split] 会让图片序号都从 0 开始、和 [ImageBlocks.parse] 对不上，
     * 所以序号在这里跨段累计。楼层和兜底渲染都走这里。
     */
    fun displaySegments(shown: String): List<Segment> {
        var offset = 0
        return segments(shown).flatMap { segment ->
            if (segment !is Segment.Text) return@flatMap listOf(segment)
            val parts = ImageBlocks.split(segment.text)
            val shifted = parts.map { if (it is Segment.Image) it.copy(index = it.index + offset) else it }
            offset += parts.count { it is Segment.Image }
            shifted
        }
    }

    /** 编译好的查找式。[literals] 是每个分支都必须出现的字面量之一，文本里一个都没有就不可能匹配。 */
    private class Compiled(val regex: Regex, val global: Boolean, val literals: List<String>?, val ignoreCase: Boolean) {
        private fun possible(text: String, from: Int) = literals == null || literals.any { text.indexOf(it, from, ignoreCase) >= 0 }

        /**
         * 卡里常见 `.*?</think>`、`([\s\S]*)</tag>` 这种写法，每个起点都要扫到文末：V8 很快，Android 的 ICU 在长楼层上要几十秒。
         * 剩下的文本里已经没有任何必需字面量时就停，结果和整段替换一样。
         */
        fun replace(text: String, transform: (MatchResult) -> CharSequence): String {
            if (!possible(text, 0)) return text
            if (!global) return regex.find(text)?.let { text.replaceRange(it.range, transform(it)) } ?: text
            if (literals == null) return regex.replace(text, transform)
            val out = StringBuilder()
            var last = 0
            var start = 0
            while (start <= text.length && possible(text, start)) {
                val match = regex.find(text, start) ?: break
                out.append(text, last, match.range.first).append(transform(match))
                last = match.range.last + 1
                start = if (match.range.isEmpty()) match.range.first + 1 else last
            }
            return out.append(text, last, text.length).toString()
        }
    }

    private val compiledCache = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<Compiled>>()

    private fun cached(source: String): Compiled? = compiledCache.getOrPut(source) {
        java.util.Optional.ofNullable(
            compile(source)?.let { (regex, global) ->
                val pattern = Regex("^/(.+)/[a-z]*$", RegexOption.DOT_MATCHES_ALL).find(source)?.groupValues?.get(1) ?: source
                Compiled(regex, global, requiredLiterals(pattern), RegexOption.IGNORE_CASE in regex.options)
            },
        )
    }.orElse(null)

    /**
     * 每个顶层分支里挑一段必须出现的字面量（至少 3 个字符）；有分支挑不出来就返回 null（不做预判）。
     * 只认最简单的情形：分支整个包在一对括号里时拆开，分支里的分组、字符类、量词都当断点。
     */
    fun requiredLiterals(pattern: String): List<String>? {
        val literals = mutableListOf<String>()
        for (branch in split(pattern) ?: return null) {
            val inner = unwrap(branch)
            val nested = split(inner) ?: return null
            if (nested.size > 1) {
                nested.forEach { literals += literal(it) ?: return null }
            } else {
                literals += literal(inner) ?: return null
            }
        }
        return literals.distinct()
    }

    /** 按顶层的 | 拆分支；括号或字符类没配平时返回 null。 */
    private fun split(pattern: String): List<String>? {
        val parts = mutableListOf<String>()
        var depth = 0
        var inClass = false
        var start = 0
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' -> i++
                inClass -> if (c == ']') inClass = false
                c == '[' -> inClass = true
                c == '(' -> depth++
                c == ')' -> if (--depth < 0) return null
                c == '|' && depth == 0 -> { parts += pattern.substring(start, i); start = i + 1 }
            }
            i++
        }
        if (depth != 0 || inClass) return null
        return parts + pattern.substring(start)
    }

    /** 整个分支是一个捕获或 (?: ) 分组、后面没有量词时，去掉外层括号。 */
    private fun unwrap(branch: String): String {
        if (!branch.startsWith("(") || !branch.endsWith(")") || branch.startsWith("(?=") || branch.startsWith("(?!") || branch.startsWith("(?<")) return branch
        var depth = 0
        var inClass = false
        var i = 0
        while (i < branch.length) {
            val c = branch[i]
            when {
                c == '\\' -> i++
                inClass -> if (c == ']') inClass = false
                c == '[' -> inClass = true
                c == '(' -> depth++
                c == ')' -> if (--depth == 0 && i != branch.lastIndex) return branch
            }
            i++
        }
        return if (branch.startsWith("(?:")) branch.substring(3, branch.length - 1) else branch.substring(1, branch.length - 1)
    }

    /** 分支里最长的一段必需字面量。 */
    private fun literal(branch: String): String? {
        var best = ""
        val run = StringBuilder()
        fun cut() {
            if (run.length > best.length) best = run.toString()
            run.clear()
        }
        var depth = 0
        var i = 0
        while (i < branch.length) {
            val c = branch[i]
            val next = branch.getOrNull(i + 1)
            if (depth > 0) {
                when (c) {
                    '\\' -> i++
                    '(' -> depth++
                    ')' -> depth--
                }
                i++
                continue
            }
            when {
                c == '(' -> { cut(); depth = 1 }
                c == '[' -> {
                    cut()
                    i++
                    while (i < branch.length && branch[i] != ']') { if (branch[i] == '\\') i++; i++ }
                }
                c == '\\' && next != null && !next.isLetterOrDigit() -> {
                    val after = branch.getOrNull(i + 2)
                    if (after == '?' || after == '*' || after == '{') cut() else { run.append(next); if (after == '+') cut() }
                    i += 2
                    continue
                }
                c == '\\' -> {
                    // \d \s \1 一 \x41 \p{L} \k<n> 都不是字面量，连同后面的参数一起跳过。
                    cut()
                    i += 2
                    when (next) {
                        'u' -> i += if (branch.getOrNull(i) == '{') branch.indexOf('}', i).let { if (it < 0) branch.length else it + 1 } - i else 4
                        'x' -> i += 2
                        'c' -> i += 1
                        'p', 'P' -> if (branch.getOrNull(i) == '{') i = branch.indexOf('}', i).let { if (it < 0) branch.length else it + 1 }
                        'k' -> if (branch.getOrNull(i) == '<') i = branch.indexOf('>', i).let { if (it < 0) branch.length else it + 1 }
                        else -> while (next?.isDigit() == true && branch.getOrNull(i)?.isDigit() == true) i++
                    }
                    continue
                }
                c in ".^$|)?*+" -> cut()
                c == '{' -> { cut(); while (i < branch.length && branch[i] != '}') i++ }
                // 后面跟 ? * {} 的字符可以不出现，不算必需；跟 + 的至少出现一次。
                next == '?' || next == '*' || next == '{' -> cut()
                else -> { run.append(c); if (next == '+') cut() }
            }
            i++
        }
        cut()
        return best.takeIf { it.length >= 3 }
    }

    /** /pattern/flags 或纯文本模式。JS 的 g 决定替换全部还是第一个。 */
    fun compile(source: String): Pair<Regex, Boolean>? {
        val match = Regex("^/(.+)/([a-z]*)$", RegexOption.DOT_MATCHES_ALL).find(source)
        val pattern = match?.groupValues?.get(1) ?: source
        val flags = match?.groupValues?.get(2).orEmpty()
        val options = buildSet {
            if ('i' in flags) add(RegexOption.IGNORE_CASE)
            if ('m' in flags) add(RegexOption.MULTILINE)
            if ('s' in flags) add(RegexOption.DOT_MATCHES_ALL)
        }
        return runCatching { Regex(jsPattern(pattern), options) to (match == null || 'g' in flags) }.getOrNull()
    }

    /**
     * JS 正则转成 Android（ICU）能编译的写法。JVM 上都能过，真机上 ICU 会拒绝：
     * 不构成量词的 { 和 }、空字符类 [] 与 [^]、字符类里的 [ 和 &（ICU 当成集合运算）。
     */
    fun jsPattern(pattern: String): String {
        val out = StringBuilder()
        var inClass = false
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' && i + 1 < pattern.length -> { out.append(c).append(pattern[i + 1]); i += 2; continue }
                inClass -> when (c) {
                    ']' -> { inClass = false; out.append(c) }
                    '[', '&' -> out.append('\\').append(c)
                    else -> out.append(c)
                }
                c == '[' -> when {
                    pattern.startsWith("[]", i) -> { out.append("(?!)"); i += 2; continue }
                    pattern.startsWith("[^]", i) -> { out.append("[\\s\\S]"); i += 3; continue }
                    else -> {
                        val head = if (pattern.startsWith("[^", i)) "[^" else "["
                        inClass = true
                        out.append(head)
                        i += head.length
                        continue
                    }
                }
                c == '{' -> {
                    val quantifier = QUANTIFIER.find(pattern, i)?.takeIf { it.range.first == i }
                    if (quantifier != null) { out.append(quantifier.value); i += quantifier.value.length; continue }
                    out.append("\\{")
                }
                c == '}' -> out.append("\\}")
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    /**
     * 替换出的是代码围栏块（状态栏正则常把整页 HTML 包在 ```html … ``` 里）时，前后各补一个换行：
     * 模型常把占位标签和别的字写在同一行（`……</content><StatusPlaceHolderImpl/>`），围栏不在行首、
     * 收尾的 ``` 后面还跟着字，[segments] 就认不出这一块，整页 HTML 当成正文显示出来。只在前后紧挨着别的字时补。
     */
    private fun ownLines(text: String, input: String, range: IntRange): String {
        if (!FENCE_BLOCK.matches(text.trim())) return text
        val before = if (range.first > 0 && input[range.first - 1] != '\n') "\n" else ""
        val after = if (range.last + 1 < input.length && input[range.last + 1].let { it != '\n' && it != '\r' }) "\n" else ""
        return before + text + after
    }

    /** $0..$n、$<name>、{{match}}；捕获内容先去掉 trimStrings。 */
    private fun substitute(template: String, match: MatchResult, trims: List<String>): String {
        fun trimmed(value: String?) = trims.fold(value.orEmpty()) { text, trim -> text.replace(trim, "") }
        return TOKEN.replace(template.replace(MATCH_MACRO, "\\$0")) { token ->
            val digits = token.groupValues[1]
            if (digits.isNotEmpty()) trimmed(match.groupValues.getOrNull(digits.toInt()))
            else trimmed(runCatching { match.groups[token.groupValues[2]]?.value }.getOrNull())
        }
    }

    /**
     * 把显示文本拆成正文和 HTML（对照 dsh 的 html-fenced-segments）：
     * 标了 html 的代码块、或内容是完整文档（<html>/<head>/<body>）的代码块进 WebView，其余原样保留。
     */
    fun segments(text: String): List<Segment> {
        val segments = mutableListOf<Segment>()
        val plain = StringBuilder()
        var fence: Pair<Char, Int>? = null
        var info = ""
        val fenced = StringBuilder()
        val content = StringBuilder()
        // 正文里直接写的 HTML 块（正则替换出的 <div> 面板、<style>）：按标签配平收集，相邻的几块并进同一个页面。
        var block: String? = null
        var depth = 0
        val inline = StringBuilder()
        var merged = -1
        fun flush() {
            // 正文段里不该再有块级标签：配平的 HTML 块已经整段进了 Segment.Html，剩下的开/闭标签都是被正则吃掉一半的残渣
            // （例如面板收尾的 </details>），留着就会被当成字读出来。
            if (plain.isNotBlank()) {
                val text = BLANK_RUNS.replace(BLOCK_LEFTOVER.replace(plain.toString(), ""), "\n\n").trim('\n')
                if (text.isNotBlank()) segments += Segment.Text(text)
            }
            plain.clear()
        }
        fun emitInline() {
            if (plain.isBlank() && merged == segments.lastIndex && merged >= 0) {
                segments[merged] = Segment.Html((segments[merged] as Segment.Html).html + "\n" + inline)
            } else {
                flush()
                segments += Segment.Html(inline.toString())
            }
            plain.clear()
            merged = segments.lastIndex
            inline.clear()
            block = null
        }
        // 酒馆里 HTML 注释不显示，卡常拿它藏页脚（<!-- Technical Footer … -->）。
        // CRLF 先归一成 LF：卡多是在 Windows 上写的，按 '\n' 切开后每行末尾留个 \r，
        // 行首行尾的判定（落单闭合标签、代码围栏）都会差一个字符。
        val source = text.replace(COMMENT, "").replace("\r\n", "\n")
        // 整段就是一个 HTML 文档（正则直接替换出来的面板）。
        if (DOCUMENT.containsMatchIn(source)) return listOf(Segment.Html(source.trim()))
        for (line in source.split('\n')) {
            val tag = block
            if (tag != null) {
                inline.append(line).append('\n')
                // 脚本按 </script> 收尾：代码里的字符串常带 <div，不能按标签配平。
                if (tag == "script") {
                    if (SCRIPT_CLOSE.containsMatchIn(line)) emitInline()
                } else {
                    depth += balance(line)
                    if (depth <= 0) emitInline()
                }
                continue
            }
            val open = fence
            if (open == null) {
                // 单独一行的块级闭合标签：这一块的开头被正则替换吃掉了，剩下这个会原样显示给玩家。
                if (ORPHAN_CLOSE.matches(line)) continue
                val start = HTML_BLOCK.find(line)
                if (start != null) {
                    val name = start.groupValues[1].lowercase()
                    inline.clear().append(line).append('\n')
                    if (name in VOID_TAGS) {
                        emitInline()
                    } else if (name == "script") {
                        if (SCRIPT_CLOSE.containsMatchIn(line)) emitInline() else block = name
                    } else {
                        block = name
                        depth = balance(line)
                        if (depth <= 0) emitInline()
                    }
                    continue
                }
                val opening = Regex("^[ \\t]{0,3}(`{3,}|~{3,})(.*)$").find(line)
                if (opening != null && !(opening.groupValues[1][0] == '`' && '`' in opening.groupValues[2])) {
                    fence = opening.groupValues[1][0] to opening.groupValues[1].length
                    info = opening.groupValues[2]
                    fenced.clear().append(line).append('\n')
                    content.clear()
                } else {
                    // 没被正则美化的自定义标签（<tucao>、<danmu>…）浏览器不显示标签本身，只显示内容。
                    val bare = line.replace(CUSTOM_TAG) { if (it.groupValues[1].lowercase() in INLINE_TAGS) it.value else "" }
                    if (bare.isNotBlank() || line.isBlank()) plain.append(bare).append('\n')
                }
                continue
            }
            fenced.append(line).append('\n')
            val closing = Regex("^[ \\t]{0,3}(`+|~+)[ \\t]*$").find(line)
            if (closing != null && closing.groupValues[1][0] == open.first && closing.groupValues[1].length >= open.second) {
                if (isHtml(content.toString(), info)) {
                    flush()
                    segments += Segment.Html(content.toString())
                } else {
                    plain.append(fenced)
                }
                fence = null
                continue
            }
            content.append(line).append('\n')
        }
        if (fence != null) plain.append(fenced)
        if (block != null) emitInline()
        flush()
        return segments
    }

    /** 这一行让块级标签多开了几层（开标签减闭标签）。各种块级标签一起算：美化正则常把 `<style>…</style><div>` 写在同一行。 */
    private fun balance(line: String) = BLOCK_OPEN.findAll(line).count() - BLOCK_CLOSE.findAll(line).count()

    private fun isHtml(content: String, info: String): Boolean {
        val language = info.trim().substringBefore(' ').lowercase()
        if (language == "text") {
            return Regex("^\\s*(?:<!doctype\\s+html\\s*>\\s*)?<html(?:\\s[^<>]*?)?>[\\s\\S]*</html>\\s*$", RegexOption.IGNORE_CASE).containsMatchIn(content) ||
                (Regex("^\\s*<body(?:\\s[^<>]*?)?>[\\s\\S]*</body>\\s*$", RegexOption.IGNORE_CASE).containsMatchIn(content) &&
                    Regex("<(?:script|iframe|object|embed)\\b", RegexOption.IGNORE_CASE).containsMatchIn(content))
        }
        if (language.isNotEmpty()) return language == "html" || language == "htm"
        return Regex("html>|<head>|<body", RegexOption.IGNORE_CASE).containsMatchIn(content)
    }

    private val HTML_BLOCK = Regex("^[ \\t]{0,3}<(div|details|section|article|aside|table|style|script|center|figure|svg|img|link|hr)(?=[\\s>/])", RegexOption.IGNORE_CASE)
    /** 落单的块级闭合标签。成对的 HTML 块在 [segments] 里按配平整段收走，走不到正文这条路。 */
    private val ORPHAN_CLOSE = Regex(
        // 行尾的 \r 要算进去：卡是 CRLF 存的，按 '\n' 切开后每行都带着它，少认一个字符就会漏。
        "^[ \\t]{0,3}</(?:div|details|summary|section|article|aside|table|style|script|center|figure|svg|ul|ol|li|h[1-6])\\s*>[ \\t\\r]*$",
        RegexOption.IGNORE_CASE,
    )
    /** 正文段里剩下的块级标签：成对的已经整段走 Html，走到这里的都是残渣。 */
    private val BLOCK_LEFTOVER = Regex("</?(?:div|details|summary|section|article|aside|table|ul|ol|li|h[1-6])\\s*>", RegexOption.IGNORE_CASE)
    private val BLANK_RUNS = Regex("\\n{3,}")
    /** 整段是一个围栏代码块：开头 ``` / ~~~，结尾同样的围栏。 */
    private val FENCE_BLOCK = Regex("^(`{3,}|~{3,})[^\\n]*\\n[\\s\\S]*\\n[ \\t]{0,3}\\1[`~]*$")

    private val VOID_TAGS = setOf("img", "link", "hr")
    private val SCRIPT_CLOSE = Regex("</script\\s*>", RegexOption.IGNORE_CASE)
    private val COMMENT = Regex("<!--[\\s\\S]*?-->")
    private val CUSTOM_TAG = Regex("</?([A-Za-z][\\w:-]*)(?:\\s[^<>]*)?/?>")
    private val INLINE_TAGS = setOf("b", "i", "u", "s", "em", "strong", "small", "big", "sub", "sup", "del", "ins", "mark", "span", "font", "a", "br", "code", "q", "ruby", "rt", "rp", "p")
    private const val BLOCK_TAGS = "div|details|section|article|aside|table|style|center|figure|svg"
    private val BLOCK_OPEN = Regex("<(?:$BLOCK_TAGS)(?=[\\s>])", RegexOption.IGNORE_CASE)
    private val BLOCK_CLOSE = Regex("</(?:$BLOCK_TAGS)\\s*>", RegexOption.IGNORE_CASE)
    private val QUANTIFIER =Regex("\\{\\d+(?:,\\d*)?\\}")
    private val TOKEN = Regex("\\$(\\d+)|\\$<([^>]+)>")
    private val MATCH_MACRO = Regex("\\{\\{match\\}\\}", RegexOption.IGNORE_CASE)
    private val DOCUMENT =Regex("^\\s*(?:<!doctype\\s+html[^>]*>\\s*)?<html[\\s>][\\s\\S]*</html>\\s*$", RegexOption.IGNORE_CASE)

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull
}
