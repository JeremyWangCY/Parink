package dev.gorp.app.chat

import dev.gorp.app.data.card.WorldEntry
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 世界书条目的变量条件：满足时条目生效，放在稳定前缀之后、历史之前（变量变了才变，不像关键词每轮都变）。
 * 写法 `变量路径 运算符 值`，多条用「且」「或」连（且先于或），例：`好感≥30`、`章节=2 且 地点=学校`。
 * 条件存在条目的 extensions.gorp_condition 里，是单独的字段；界面上把它写成标题前缀「〔条件〕标题」给人看，
 * 发给模型的条目内容里没有这个前缀，目录里条件也单列一栏。
 * 没写条件时程序从整条包在一个 `<% if (…) { %>` 里的 EJS 推出来（推不出就不算条件条目，行为和以前一样）；
 * gorp_condition 写成空串表示明确不要条件（连推断也不做）。
 */
object WorldCond {
    enum class Op(val symbol: String) { GE("≥"), LE("≤"), NE("≠"), EQ("="), GT(">"), LT("<") }

    data class Clause(val path: String, val op: Op, val value: String)

    /** 或连起来的若干组，每组里的条件用且连。 */
    data class Cond(val any: List<List<Clause>>) {
        fun format(): String = any.joinToString(" 或 ") { group -> group.joinToString(" 且 ") { "${it.path}${it.op.symbol}${it.value}" } }

        /** [state] 是楼层变量（局部变量和本楼变量合在一起，MVU 的 stat_data 在里面）。 */
        fun test(state: JsonObject?): Boolean = any.any { group -> group.all { clause -> check(clause, state) } }

        val paths: List<String> get() = any.flatten().map { it.path }.distinct()
    }

    const val FIELD = "gorp_condition"

    /** 条目的条件：明写的优先，空串是明确不要；没写就从 EJS 推。 */
    fun of(entry: WorldEntry): Cond? {
        explicit(entry)?.let { return if (it.isBlank()) null else parse(it) }
        return fromEjs(entry.content)
    }

    /** 明写在条目里的条件原文；没写是 null。 */
    fun explicit(entry: WorldEntry): String? = ((entry.raw["extensions"] as? JsonObject)?.get(FIELD) as? JsonPrimitive)?.contentOrNull

    /** 给人看的标题：有条件时加「〔条件〕」前缀。 */
    fun title(entry: WorldEntry): String = of(entry)?.let { "〔${it.format()}〕" + entry.comment } ?: entry.comment

    /** 界面上改的标题：带「〔…〕」前缀且解析得出时拆成 条件 + 标题；解析不出就整串当标题、不标条件。 */
    fun splitTitle(text: String): Pair<Cond?, String> {
        val match = PREFIX.find(text.trim()) ?: return null to text.trim()
        val cond = parse(match.groupValues[1]) ?: return null to text.trim()
        return cond to match.groupValues[2].trim()
    }

    /** 写进条目：[cond] 为 null 时写空串（明确不要条件）。 */
    fun withCond(raw: JsonObject, cond: Cond?): JsonObject {
        val extensions = (raw["extensions"] as? JsonObject).orEmpty()
        return JsonObject(raw + ("extensions" to JsonObject(extensions + (FIELD to JsonPrimitive(cond?.format().orEmpty())))))
    }

    /** 解析条件原文；任何一段认不出就整体返回 null。 */
    fun parse(text: String): Cond? {
        val source = text.trim().ifEmpty { return null }
        val groups = source.split(OR).map { group ->
            group.split(AND).map { part -> clause(part.trim()) ?: return null }
        }
        return Cond(groups)
    }

    private fun clause(text: String): Clause? {
        val match = CLAUSE.matchEntire(text) ?: return null
        val path = match.groupValues[1].trim().removePrefix("stat_data.").ifEmpty { return null }
        val op = when (match.groupValues[2]) {
            "≥", ">=" -> Op.GE
            "≤", "<=" -> Op.LE
            "≠", "!=", "!==" -> Op.NE
            "=", "==", "===" -> Op.EQ
            ">" -> Op.GT
            "<" -> Op.LT
            else -> return null
        }
        val value = match.groupValues[3].trim().removeSurrounding("\"").removeSurrounding("'").ifEmpty { return null }
        return Clause(path, op, value)
    }

    /**
     * 从 EJS 推条件：整条内容是 `<% if (条件) { %> … <% } %>`，条件只由 getvar('路径') / stat_data.路径 和字面量的比较、&&、|| 组成。
     * 内容中间还有别的 if/else、条件里有函数调用或括号嵌套的一律不推。
     */
    fun fromEjs(content: String): Cond? {
        val match = WRAPPED.matchEntire(content.trim()) ?: return null
        val body = match.groupValues[2]
        if ("<%" in body) return null
        val expression = match.groupValues[1].trim().let { if (it.startsWith("(") && it.endsWith(")") && it.count { c -> c == '(' } == 1) it.substring(1, it.length - 1) else it }
        val groups = expression.split("||").map { group ->
            group.split("&&").map { part -> ejsClause(part.trim()) ?: return null }
        }
        return Cond(groups)
    }

    private fun ejsClause(text: String): Clause? {
        val match = EJS_CLAUSE.matchEntire(text) ?: return null
        val path = (match.groupValues[1].ifEmpty { match.groupValues[2] }).removePrefix("stat_data.").ifEmpty { return null }
        return clause(path + match.groupValues[3] + match.groupValues[4])
    }

    private fun check(clause: Clause, state: JsonObject?): Boolean {
        val actual = lookup(state ?: return false, clause.path) ?: return false
        val number = actual.toDoubleOrNull()
        val expected = clause.value.toDoubleOrNull()
        if (number != null && expected != null) return when (clause.op) {
            Op.GE -> number >= expected
            Op.LE -> number <= expected
            Op.NE -> number != expected
            Op.EQ -> number == expected
            Op.GT -> number > expected
            Op.LT -> number < expected
        }
        return when (clause.op) {
            Op.EQ -> actual == clause.value
            Op.NE -> actual != clause.value
            else -> false
        }
    }

    /** 按点分路径取值：先从根上找，找不到再到 stat_data 下找；MVU 的 [值, 说明] 取第一个。 */
    fun lookup(state: JsonObject, path: String): String? {
        val keys = path.split('.').map(String::trim).filter(String::isNotEmpty).ifEmpty { return null }
        val roots = listOfNotNull(state, state["stat_data"] as? JsonObject)
        for (root in roots) {
            var node: JsonElement? = root
            for (key in keys) node = when (val current = node) {
                is JsonObject -> current[key]
                is JsonArray -> key.toIntOrNull()?.let(current::getOrNull)
                else -> null
            }
            val value = node ?: continue
            return scalar(value)
        }
        return null
    }

    private fun scalar(value: JsonElement): String? = when (value) {
        is JsonPrimitive -> value.contentOrNull
        is JsonArray -> value.firstOrNull()?.let(::scalar)
        else -> null
    }

    private val OR = Regex("\\s*(?:或|\\|\\||\\bor\\b)\\s*", RegexOption.IGNORE_CASE)
    private val AND = Regex("\\s*(?:且|&&|\\band\\b)\\s*", RegexOption.IGNORE_CASE)
    private val CLAUSE = Regex("""([^≥≤≠=<>!]+?)\s*(>=|<=|!==|!=|===|==|≥|≤|≠|=|>|<)\s*(.+)""")
    private val PREFIX = Regex("""^〔([^〕]+)〕(.*)$""", RegexOption.DOT_MATCHES_ALL)
    private val WRAPPED = Regex("""<%[-_]?\s*if\s*\((.+?)\)\s*\{\s*[-_]?%>([\s\S]*)<%[-_]?\s*\}\s*[-_]?%>""")
    private val EJS_CLAUSE = Regex("""(?:getvar\(\s*['"]([^'"]+)['"]\s*\)|(stat_data\.[\p{L}\p{N}_.]+))\s*(>=|<=|!==|!=|===|==|>|<)\s*(['"][^'"]*['"]|-?\d+(?:\.\d+)?|true|false)""")
}
