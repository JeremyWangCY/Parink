package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterBook
import dev.gorp.app.data.card.WorldEntry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 世界书激活，对照 dsh-tavern 的 worldbook-activation：
 * 常驻条目进固定前缀；其余按关键词扫描最近 scanDepth 楼（含本轮输入，不含开场白），支持次要关键词逻辑、正则键、递归。
 * MVU 更新规则只给后台结算；ST-Prompt-Template 的特殊条目（初始变量、注入、生成/渲染钩子）不进正文。
 * 模板里 activewi 强制激活的条目由 [forced] 传入，不看关键词也不占预算。
 */
object WorldBook {
    /** [overflow] 是关键词命中了但预算放不下的条目，开了工具时列进目录让 agent 必读（对照 ElecKoi 设定库的“命中即必读”）。 */
    /**
     * 三类按优先级去重：[constant] 常驻（进稳定前缀）> [conditional] 条件满足（稳定前缀之后、历史之前，变量变了才变）> [triggered] 关键词（历史之后）。
     * [unmet] 是条件没满足的条目，只进目录。
     */
    class Activation(
        val constant: List<WorldEntry>,
        val triggered: List<WorldEntry>,
        val overflow: List<WorldEntry> = emptyList(),
        val conditional: List<WorldEntry> = emptyList(),
        val unmet: List<WorldEntry> = emptyList(),
    ) {
        /** 进提示词的全部条目，按 常驻、条件、关键词 排。 */
        val all: List<WorldEntry> get() = constant + conditional + triggered
    }

    /**
     * [recent] 从新到旧：本轮输入在最前。[forced] 是 [uid]。
     * [conditions] 打开时有变量条件（[WorldCond]）的条目只看 [state]：满足就进 [Activation.conditional]，不看常驻和关键词；不满足就不进提示词。
     * 关着时和以前一样。
     */
    fun activate(book: CharacterBook?, recent: List<String>, forced: Set<Int> = emptySet(), state: JsonObject? = null, conditions: Boolean = false): Activation {
        if (book == null) return Activation(emptyList(), emptyList())
        val eligible = book.entries.filter { content(it).isNotBlank() && !isMvuUpdate(it) && !isSpecial(it) }
        val gated = if (conditions) eligible.mapNotNull { entry -> WorldCond.of(entry)?.let { entry to it } }.toMap() else emptyMap()
        val usable = priorityOrder(eligible.filter { it.enabled && it !in gated })
        val met = priorityOrder(gated.filter { (entry, cond) -> entry.enabled && cond.test(state) }.keys.toList())
        val unmet = gated.keys.filter { it.enabled && it !in met }
        val constant = usable.filter { it.constant || "@@activate" in decorators(it) }
        val selected = mutableListOf<WorldEntry>()
        val overflow = mutableListOf<WorldEntry>()
        // tokenBudget 为 0 是不限。
        var budget = if (book.tokenBudget <= 0) Int.MAX_VALUE
        else book.tokenBudget - (constant + met).filter { it.ext("ignore_budget")?.booleanOrNull != true }.sumOf { estimateTokens(it.content) }
        val candidates = usable.filterNot { it in constant || "@@dont_activate" in decorators(it) }.toMutableList()
        var recursion = emptyList<String>()
        while (true) {
            val hits = candidates.filter { entry ->
                val depth = entry.ext("scan_depth")?.intOrNull ?: entry.raw.int("scan_depth") ?: book.scanDepth
                if (depth == 0) return@filter false
                matches(entry, recent.take(depth) + recursion)
            }
            if (hits.isEmpty()) break
            val admitted = mutableListOf<WorldEntry>()
            for (entry in hits) {
                candidates -= entry
                // 酒馆的 ignoreBudget：不占也不看预算。
                val cost = if (entry.ext("ignore_budget")?.booleanOrNull == true) 0 else estimateTokens(entry.content)
                if (cost > budget) {
                    overflow += entry
                    continue
                }
                budget -= cost
                admitted += entry
            }
            selected += admitted
            if (!book.recursive) break
            recursion = admitted.filter { it.ext("prevent_recursion")?.booleanOrNull != true }.map { it.content }
            if (recursion.isEmpty()) break
        }
        // activewi 能激活被禁用的条目（上游会把 disable 改成 false）。
        selected += eligible.filter { uid(book, it) in forced && it !in constant && it !in met && it !in selected }
        return Activation(promptOrder(constant), promptOrder(selected), overflow.filter { it !in selected }, promptOrder(met), unmet.filter { it !in selected })
    }

    /** 模板运行时认的条目编号：卡里的 id，没有就用下标。 */
    fun uid(book: CharacterBook, entry: WorldEntry): Int = entry.id ?: book.entries.indexOfFirst { it === entry }

    /** 内容开头的 @@ 装饰器行（@@@ 是转义，不算）。 */
    fun decorators(entry: WorldEntry): List<String> = splitDecorators(entry.content).first

    /** 去掉装饰器后真正发给模型的内容。 */
    fun content(entry: WorldEntry): String = splitDecorators(entry.content).second

    private fun splitDecorators(text: String): Pair<List<String>, String> {
        if (!text.startsWith("@@")) return emptyList<String>() to text
        val names = mutableListOf<String>()
        var start = 0
        while (start < text.length && text.startsWith("@@", start) && !text.startsWith("@@@", start)) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            names += text.substring(start, end).trim().substringBefore(' ')
            start = end + 1
        }
        return names to text.substring(minOf(start, text.length))
    }

    /** 对照 ST-Prompt-Template 的 isSpecialEntry：这些条目由模板运行时自己处理。 */
    fun isSpecial(entry: WorldEntry): Boolean {
        val names = decorators(entry)
        val comment = entry.comment
        return "@@initial_variables" in names || "[InitialVariables]" in comment || "@INJECT" in comment ||
            "@@only_preload" in names || "[GENERATE:" in comment || "[RENDER:" in comment ||
            names.any { it in HOOKS }
    }

    /** 卡里有没有 [RENDER:BEFORE/AFTER] 或 @@render_before/after 条目（有的话每楼显示都要过一遍模板）。 */
    fun hasRenderHooks(book: CharacterBook?): Boolean = book?.entries.orEmpty().any { entry ->
        val names = decorators(entry)
        val hook = "@@render_before" in names || "@@render_after" in names || entry.comment.startsWith("[RENDER:")
        hook && (!entry.enabled || "@@always_enabled" in names)
    }

    /** 初始变量条目；和上游一样，打开“旧设定兼容模式”时禁用的反而算启用。 */
    fun isInitialVariables(entry: WorldEntry): Boolean =
        ("@@initial_variables" in decorators(entry) || entry.comment.startsWith("[InitialVariables]")) &&
            (!entry.enabled || "@@always_enabled" in decorators(entry))

    fun matches(entry: WorldEntry, sources: List<String>): Boolean {
        val text = sources.joinToString("\n")
        if (text.isBlank()) return false
        val primary = entry.keys.map(String::trim).filter(String::isNotEmpty)
        if (primary.none { keyMatch(text, it, entry) }) return false
        val secondary = entry.secondaryKeys.map(String::trim).filter(String::isNotEmpty)
        if (!entry.selective || secondary.isEmpty()) return true
        val hit = secondary.count { keyMatch(text, it, entry) }
        return when (entry.ext("selectiveLogic")?.intOrNull ?: 0) {
            1 -> hit != secondary.size
            2 -> hit == 0
            3 -> hit == secondary.size
            else -> hit > 0
        }
    }

    fun keyMatch(text: String, key: String, entry: WorldEntry): Boolean {
        regexKey(key)?.let { return it.containsMatchIn(text) }
        val sensitive = entry.ext("case_sensitive")?.booleanOrNull ?: entry.raw.bool("case_sensitive") ?: false
        val source = if (sensitive) text else text.lowercase()
        val needle = if (sensitive) key else key.lowercase()
        // 单个汉字的别名必须独立出现，否则几乎每段中文都会命中。
        if (needle.length == 1 && Character.UnicodeScript.of(needle[0].code) == Character.UnicodeScript.HAN) {
            return Regex("(?:^|[^\\p{L}\\p{N}\\p{M}_])" + Regex.escape(needle) + "(?=$|[^\\p{L}\\p{N}\\p{M}_])").containsMatchIn(source)
        }
        val whole = entry.ext("match_whole_words")?.booleanOrNull ?: false
        if (!whole || needle.contains(Regex("\\s"))) return source.contains(needle)
        return Regex("(?:^|\\W)" + Regex.escape(needle) + "(?:$|\\W)").containsMatchIn(source)
    }

    /** 选择优先级：insertion_order 大的先占预算。 */
    private fun priorityOrder(entries: List<WorldEntry>) = entries.sortedByDescending { it.insertionOrder }

    /** 提示词顺序：先按位置分桶，桶内 insertion_order 小的在前。 */
    fun promptOrder(entries: List<WorldEntry>): List<WorldEntry> =
        entries.withIndex().sortedWith(compareBy<IndexedValue<WorldEntry>>({ placement(it.value) }, { it.value.insertionOrder }, { it.index })).map { it.value }

    /** ST 的 position：0/1 角色定义前后，2/3 作者注释前后，4 按深度插进聊天记录，5/6 示例对话前后。 */
    fun placement(entry: WorldEntry): Int = when (entry.position) {
        "before_char" -> 0
        "after_char" -> 1
        else -> entry.ext("position")?.intOrNull ?: 0
    }

    /** position 4 的插入深度和角色。 */
    fun depth(entry: WorldEntry): Int = entry.ext("depth")?.intOrNull ?: entry.raw.int("depth") ?: 4

    fun role(entry: WorldEntry): String = when (entry.ext("role")?.intOrNull ?: entry.raw.int("role")) {
        1 -> "user"
        2 -> "assistant"
        else -> "system"
    }

    fun isMvuUpdate(entry: WorldEntry) = MVU_UPDATE.containsMatchIn(entry.comment)

    /** 本地估算，不是计费用量：ASCII 约 4 字符一个 token，CJK 约 0.6。 */
    fun estimateTokens(text: String): Int {
        var ascii = 0
        var other = 0
        text.forEach { if (it.code < 128) ascii++ else other++ }
        return Math.ceil(ascii / 4.0 + other * 0.6).toInt()
    }

    private fun regexKey(key: String): Regex? {
        val match = Regex("^/(.*)/([dgimsuvy]*)$").find(key) ?: return null
        val options = buildSet {
            if ('i' in match.groupValues[2]) add(RegexOption.IGNORE_CASE)
            if ('m' in match.groupValues[2]) add(RegexOption.MULTILINE)
            if ('s' in match.groupValues[2]) add(RegexOption.DOT_MATCHES_ALL)
        }
        return runCatching { Regex(CardRegex.jsPattern(match.groupValues[1]), options) }.getOrNull()
    }

    private fun WorldEntry.ext(key: String) = (raw["extensions"] as? JsonObject)?.get(key) as? JsonPrimitive
    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull

    private val MVU_UPDATE = Regex("^\\s*(?:\\d+[a-z]?[_\\s.-]*)?\\[mvu_update\\]", RegexOption.IGNORE_CASE)
    private val HOOKS = setOf("@@generate_before", "@@generate_after", "@@render_before", "@@render_after")}
