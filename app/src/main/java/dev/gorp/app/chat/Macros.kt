package dev.gorp.app.chat

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/**
 * SillyTavern 宏的常用子集，对照 dsh-tavern 的 tavern-macro-engine：
 * {{user}} {{char}} {{// 注释}}、局部/全局变量存取、{{if}}…{{else}}…{{/if}}、{{random}}、{{roll}}、{{newline}}、{{trim}}。
 * [values] 是宿主给的其余宏（人物卡字段、lastUserMessage 之类），名字不分大小写。
 * 不认识的宏原样保留；有的卡故意转义一层宏，所以最多解析三遍。
 */
class Macros(
    userName: String,
    private val charName: String,
    val local: MutableMap<String, String> = mutableMapOf(),
    val global: MutableMap<String, String> = mutableMapOf(),
    private val random: Random = Random.Default,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    values: Map<String, String> = emptyMap(),
) {
    private val values = values.mapKeys { it.key.lowercase() }
    private val userName = userName.ifBlank { "你" }

    fun render(text: String): String {
        if (!text.contains("{{") && !LEGACY.containsMatchIn(text)) return text
        var out = LEGACY.replace(text) { if (it.groupValues[1].equals("user", true)) userName else charName }
        repeat(3) {
            val next = pass(out)
            if (next == out) return finish(out)
            out = next
        }
        return finish(out)
    }

    private fun finish(text: String) = text.replace(TRIM, "")

    private fun pass(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val start = text.indexOf("{{", i)
            if (start < 0) { out.append(text, i, text.length); break }
            out.append(text, i, start)
            val end = closeOf(text, start)
            if (end < 0) { out.append(text, start, text.length); break }
            val body = text.substring(start + 2, end)
            val head = body.trim()
            if (isIfOpen(head) && !head.contains("::")) {
                val block = ifBlock(text, end + 2)
                if (block == null) { out.append(text, start, end + 2); i = end + 2; continue }
                val (thenBranch, elseBranch) = splitElse(block.inner)
                val branch = if (truthy(head.substring(2).trim())) thenBranch else elseBranch
                out.append(branch?.let { pass(it).trim('\n', '\r') }.orEmpty())
                i = block.after
            } else {
                out.append(evaluate(body) ?: text.substring(start, end + 2))
                i = end + 2
            }
        }
        return out.toString()
    }

    private fun evaluate(raw: String): String? {
        val body = if (raw.contains("{{")) pass(raw) else raw
        val trimmed = body.trim()
        if (trimmed.startsWith("//")) return ""
        val parts = if (trimmed.contains("::")) trimmed.split("::") else trimmed.split(Regex("\\s+"), limit = 2)
        val name = parts.first().trim().lowercase()
        val args = parts.drop(1)
        val arg = { index: Int -> args.getOrNull(index)?.trim().orEmpty() }
        return when (name) {
            "user" -> userName
            "char" -> charName
            "newline" -> "\n"
            "noop", "else", "/if" -> ""
            "trim" -> TRIM_MARK
            "time" -> now().format(DateTimeFormatter.ofPattern("HH:mm"))
            "date" -> now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
            "random" -> {
                val choices = if (args.size == 1) args[0].split(',') else args
                choices.takeIf { it.isNotEmpty() }?.let { it[random.nextInt(it.size)].trim() }.orEmpty()
            }
            "if" -> if (truthy(arg(0))) arg(1) else arg(2)
            "roll" -> roll(args.firstOrNull() ?: parts.getOrNull(1).orEmpty())
            in values -> values.getValue(name)
            else -> variable(name, arg(0), args.getOrNull(1)?.trim())
        }
    }

    /** {{roll 1d20}}、{{roll::2d6+1}}、{{roll 20}}。 */
    private fun roll(spec: String): String? {
        val match = DICE.matchEntire(spec.trim().replace(" ", "")) ?: return null
        val count = match.groupValues[1].toIntOrNull() ?: 1
        val sides = match.groupValues[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val bonus = match.groupValues[3].toLongOrNull() ?: 0
        return ((1..count.coerceIn(1, 100)).sumOf { random.nextLong(sides) + 1 } + bonus).toString()
    }

    private fun variable(name: String, key: String, value: String?): String? {
        val store = when {
            name.endsWith("globalvar") -> global
            name.endsWith("var") -> local
            else -> return null
        }
        return when (name.removeSuffix("globalvar").removeSuffix("var")) {
            "get" -> store[key].orEmpty()
            "set" -> { store[key] = value.orEmpty(); "" }
            "add" -> {
                val left = store[key]?.toDoubleOrNull()
                val right = value?.toDoubleOrNull()
                store[key] = if (store[key] != null && left != null && right != null) number(left + right) else store[key].orEmpty() + value.orEmpty()
                ""
            }
            "inc" -> number((store[key]?.toDoubleOrNull() ?: 0.0) + 1).also { store[key] = it }
            "dec" -> number((store[key]?.toDoubleOrNull() ?: 0.0) - 1).also { store[key] = it }
            "has" -> (key in store).toString()
            "delete" -> { store.remove(key); "" }
            else -> null
        }
    }

    private fun truthy(rawCondition: String): Boolean {
        var condition = rawCondition.trim()
        val inverted = condition.startsWith("!")
        if (inverted) condition = condition.removePrefix("!").trim()
        val value = when {
            condition.startsWith(".") -> local[condition.substring(1)].orEmpty()
            condition.startsWith("$") -> global[condition.substring(1)].orEmpty()
            condition.lowercase() in setOf("user", "char") -> evaluate(condition).orEmpty()
            else -> pass(condition)
        }.trim()
        val falsy = value.isEmpty() || value.lowercase() in setOf("off", "false", "0")
        return falsy == inverted
    }

    private class Block(val inner: String, val after: Int)

    /** 从 [from] 开始找与之配对的 {{/if}}。 */
    private fun ifBlock(text: String, from: Int): Block? {
        var depth = 0
        forEachMacro(text, from) { start, end, head ->
            if (isIfOpen(head) && !head.contains("::")) depth++
            else if (head == "/if") {
                if (depth == 0) return Block(text.substring(from, start), end + 2)
                depth--
            }
        }
        return null
    }

    private fun splitElse(inner: String): Pair<String, String?> {
        var depth = 0
        forEachMacro(inner, 0) { start, end, head ->
            when {
                isIfOpen(head) && !head.contains("::") -> depth++
                head == "/if" -> depth--
                head == "else" && depth == 0 -> return inner.substring(0, start) to inner.substring(end + 2)
            }
        }
        return inner to null
    }

    private inline fun forEachMacro(text: String, from: Int, visit: (start: Int, end: Int, head: String) -> Unit) {
        var i = from
        while (true) {
            val start = text.indexOf("{{", i)
            if (start < 0) return
            val end = closeOf(text, start)
            if (end < 0) return
            visit(start, end, text.substring(start + 2, end).trim().lowercase())
            i = end + 2
        }
    }

    private fun isIfOpen(head: String) = head.length > 2 && head.startsWith("if", ignoreCase = true) && (head[2].isWhitespace() || head[2] == ':')

    companion object {
        private val LEGACY = Regex("<(user|bot|char)>", RegexOption.IGNORE_CASE)
        private val DICE = Regex("""(?:(\d*)d)?(\d+)([+-]\d+)?""", RegexOption.IGNORE_CASE)
        private const val TRIM_MARK = "\u0000trim\u0000"
        private val TRIM = Regex("\\s*\u0000trim\u0000\\s*")

        /** [start] 处的 "{{" 对应的 "}}" 下标，允许嵌套；没有返回 -1。 */
        internal fun closeOf(text: String, start: Int): Int {
            var depth = 0
            var i = start + 2
            while (i < text.length - 1) {
                if (text[i] == '{' && text[i + 1] == '{') { depth++; i += 2; continue }
                if (text[i] == '}' && text[i + 1] == '}') {
                    if (depth == 0) return i
                    depth--; i += 2; continue
                }
                i++
            }
            return -1
        }

        private fun number(value: Double) = if (value == Math.floor(value) && !value.isInfinite()) value.toLong().toString() else value.toString()
    }
}
