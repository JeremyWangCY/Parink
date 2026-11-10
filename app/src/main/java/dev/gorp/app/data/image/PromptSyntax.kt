package dev.gorp.app.data.image

import java.util.Locale
import kotlin.math.pow

/**
 * 提示词写法按后端换算：
 * - SD WebUI / ComfyUI：`(tag:1.2)` 加权，`<lora:名字:权重>` 原样保留（WebUI 自己认；ComfyUI 内置流程会拆成 LoraLoader 节点）；
 * - NovelAI：`{tag}` / `[tag]` 每层 ×1.05 / ÷1.05，V4 起还认 `1.2::tag::`；不认 LoRA，去掉；
 * - 自然语言（OpenAI / Gemini）：不认任何权重语法，去掉括号只留词。
 * 模型写哪种都行，发出去之前换成目标后端认的那种。
 */
object PromptSyntax {
    data class Lora(val name: String, val weight: Double)

    private const val STEP = 1.05

    private val LORA = Regex("""<lora:([^:>]+):([-\d.]+)(?::[-\d.]+)*>""", RegexOption.IGNORE_CASE)
    private val NAI_NUMERIC = Regex("""(-?\d+(?:\.\d+)?)::([^:]+?)::""")
    private val BRACES = Regex("""(\{+)([^\{\}]+?)(\}+)""")
    private val BRACKETS = Regex("""(\[+)([^\[\]:|]+?)(\]+)""")
    private val SD_WEIGHT = Regex("""\(([^():]+):(-?\d+(?:\.\d+)?)\)""")
    /** 只认放在开头或逗号后面的 `(tag)`，免得把 `ych (character)` 这种标签自带的括号当成加权。 */
    private val SD_PLAIN = Regex("""(^|,\s*)\(([^():]+)\)""")

    fun forApi(text: String, api: ImageApi): String = when (api.family) {
        PromptFamily.TAGS -> toSd(text)
        PromptFamily.NOVELAI -> toNai(stripLoras(text))
        PromptFamily.NATURAL -> plain(stripLoras(text))
    }

    fun loras(text: String): List<Lora> = LORA.findAll(text).mapNotNull { match ->
        val weight = match.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
        Lora(match.groupValues[1].trim(), weight)
    }.toList()

    fun stripLoras(text: String): String = tidy(LORA.replace(text, ""))

    /** NovelAI 写法换成 SD 的 `(tag:w)`。 */
    fun toSd(text: String): String {
        var out = NAI_NUMERIC.replace(text) { "(${it.groupValues[2].trim()}:${it.groupValues[1]})" }
        out = BRACES.replace(out) { match ->
            val depth = minOf(match.groupValues[1].length, match.groupValues[3].length)
            "(${match.groupValues[2].trim()}:${weight(STEP.pow(depth))})"
        }
        out = BRACKETS.replace(out) { match ->
            val depth = minOf(match.groupValues[1].length, match.groupValues[3].length)
            "(${match.groupValues[2].trim()}:${weight(1 / STEP.pow(depth))})"
        }
        return out
    }

    /** SD 的 `(tag:w)` 换成 NovelAI V4 的 `w::tag::`，`(tag)` 换成 `{tag}`。 */
    fun toNai(text: String): String {
        var out = SD_WEIGHT.replace(text) { "${it.groupValues[2]}::${it.groupValues[1].trim()}::" }
        out = SD_PLAIN.replace(out) { "${it.groupValues[1]}{${it.groupValues[2].trim()}}" }
        return out
    }

    /** 去掉所有权重语法，只留词（自然语言模型用）。 */
    fun plain(text: String): String {
        var out = NAI_NUMERIC.replace(text) { it.groupValues[2].trim() }
        out = SD_WEIGHT.replace(out) { it.groupValues[1].trim() }
        out = BRACES.replace(out) { it.groupValues[2].trim() }
        out = BRACKETS.replace(out) { it.groupValues[2].trim() }
        out = SD_PLAIN.replace(out) { it.groupValues[1] + it.groupValues[2].trim() }
        return out
    }

    /**
     * 逗号分隔的标签去重（忽略大小写，保留第一次出现的那个），顺手抹掉多余逗号和首尾标点。
     * 带花括号 / 方括号 / `::` 的写法整条跳过——`{a, b}`、`1.2::x, y::` 里的逗号不是分隔符，拆了就坏了。
     */
    fun dedupe(text: String): String {
        if (text.any { it == '{' || it == '}' || it == '[' || it == ']' } || text.contains("::")) return tidy(text)
        val seen = HashSet<String>()
        val kept = text.split(',').map(String::trim).filter(String::isNotEmpty).filter { seen.add(it.lowercase(Locale.ROOT)) }
        return tidy(kept.joinToString(", "))
    }

    /**
     * 替换规则：一行一条「原 => 新」（也认 → 和 ＝），按行的先后全部替换；新写法留空就是删掉。
     * 用字面量而不是正则：玩家写 `(best quality:1.2)` 这种带括号的规则不用转义。
     */
    fun replace(text: String, rules: String): String {
        if (rules.isBlank() || text.isEmpty()) return text
        var out = text
        rules.lineSequence().forEach { line ->
            val parts = line.split("=>", "→", "＝>").map(String::trim)
            if (parts.size < 2 || parts[0].isEmpty()) return@forEach
            out = out.replace(parts[0], parts.drop(1).joinToString("=>").trim())
        }
        return tidy(out)
    }

    private fun weight(value: Double) = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')

    private fun tidy(text: String) = text.replace(Regex("""\s*,\s*(,\s*)+"""), ", ").replace(Regex(""" {2,}"""), " ").trim().trim(',').trim()
}
