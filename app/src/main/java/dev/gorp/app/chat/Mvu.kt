package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterCard
import dev.gorp.app.data.llm.Prompt
import dev.gorp.app.data.llm.PromptMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/**
 * MVU 变量结算，对照 dsh-tavern 的 mvu-background-settlement：
 * 开场白里的 <initvar> 是初值；每轮回复落楼后，后台按 [mvu_update] 规则读正文，用 MVU 的 JSON Patch 方言提交变化。
 * 回复里自带 <UpdateVariable>（老式 MVU 卡让前台模型输出）时直接执行，不再请求后台。
 * 变量存在楼层快照 message 变量的 stat_data 下，模板里 getvar('stat_data.x') 读得到。
 */
object Mvu {
    const val STAT = "stat_data"
    /** MVU 每次结算后追加到回复末尾的状态栏占位，卡片的正则把它换成状态栏；发给模型前去掉。 */
    const val PLACEHOLDER = "<StatusPlaceHolderImpl/>"

    data class Op(val op: String, val path: String, val value: JsonElement? = null, val from: String? = null)

    class Applied(val stat: JsonObject, val failures: List<String>)

    fun enabled(card: CharacterCard): Boolean =
        card.book?.entries.orEmpty().any { WorldBook.isMvuUpdate(it) || isInitvarEntry(it.comment) } ||
            card.openings.any { INITVAR.containsMatchIn(it.text) }

    /** 卡里的 [mvu_update] 更新规则（只给后台）。 */
    fun rules(card: CharacterCard): List<String> =
        card.book?.entries.orEmpty().filter { it.enabled && WorldBook.isMvuUpdate(it) }.map { WorldBook.content(it).trim() }.filter(String::isNotEmpty)

    /** 开场初值：开场白里的 <initvar>，没有就用 [initvar] 条目兜底。 */
    fun initial(card: CharacterCard, opening: String): JsonObject? {
        INITVAR.find(opening)?.let { match -> parseObject(match.groupValues[1])?.let { return it } }
        return card.book?.entries.orEmpty().firstOrNull { isInitvarEntry(it.comment) }?.let { parseObject(WorldBook.content(it)) }
    }

    /** 去掉变量协议块：发给模型和显示时都不要。 */
    fun strip(text: String): String {
        if (!text.contains('<')) return text
        val stripped = text.replace(INITVAR, "").replace(UPDATE, "").replace(PLACEHOLDER, "")
        return if (stripped == text) text else stripped.replace(Regex("(?:[ \\t]*\\r?\\n){3,}"), "\n\n").trim()
    }

    fun withPlaceholder(text: String) = if (text.contains(PLACEHOLDER)) text else "$text\n\n$PLACEHOLDER"

    fun forPrompt(text: String) = strip(text.replace(PLACEHOLDER, "")).trimEnd()

    /** 回复里自带的 <UpdateVariable> / <update>：JSONPatch 块或 _.set 一类命令。没有返回 null。 */
    fun inlineOperations(text: String): List<Op>? {
        val blocks = UPDATE.findAll(text).map { it.value }.toList()
        if (blocks.isEmpty()) return null
        return blocks.flatMap { block -> patch(block) ?: commands(block) }
    }

    /** 后台结算请求：规则和变量快照在前，正文在后。 */
    fun request(rules: List<String>, stat: JsonObject, story: String, feedback: String? = null): Prompt {
        val context = buildList {
            if (rules.isNotEmpty()) add("【人物卡变量更新规则】\n" + rules.joinToString("\n\n"))
            add("【当前变量快照】\n" + withoutMeta(stat))
            add("【正文】\n" + story)
            feedback?.let { add("【上一次提交未通过】\n$it\n请修正后重新输出完整的 JSONPatch。") }
        }.joinToString("\n\n")
        return Prompt(SETTLE, listOf(PromptMessage("user", context)))
    }

    /** 后台回复里的操作：<JSONPatch> 块、```json 代码块，或第一个 JSON 数组。 */
    fun parseReply(text: String): List<Op> {
        patch(text)?.let { return it }
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start >= 0 && end > start) operations(text.substring(start, end + 1))?.let { return it }
        throw IllegalArgumentException("没有找到 JSONPatch")
    }

    /** 逐条执行；失败的跳过并记下原因，其余照常生效。 */
    fun apply(stat: JsonObject, ops: List<Op>): Applied {
        val strict = ((stat["\$meta"] as? JsonObject)?.get("strictSet") as? JsonPrimitive)?.booleanOrNull == true
        var root: JsonElement = stat
        val failures = mutableListOf<String>()
        for (op in ops) {
            try {
                root = when (op.op) {
                    "replace" -> edit(root, segments(op.path)) { current, path -> keepDescription(current, typed(current, op.value!!, path), strict) }
                    "add", "insert" -> insert(root, segments(op.path), op.value!!)
                    "delta" -> edit(root, segments(op.path)) { current, path -> delta(current, op.value!!, path) }
                    "remove" -> remove(root, segments(op.path)).first
                    "move" -> {
                        val (rest, moved) = remove(root, segments(op.from!!))
                        insert(rest, segments(op.path), moved)
                    }
                    else -> throw IllegalArgumentException("不支持的 op")
                }
            } catch (e: Exception) {
                failures += "${op.op} ${op.path}：${e.message}"
            }
        }
        return Applied(root.jsonObject, failures)
    }

    /** 上一轮结算改了哪些变量，给下一轮前台（对照 dsh 的 lastRoundVariableChanges）。 */
    fun changes(before: JsonObject?, after: JsonObject?): String? {
        if (before == null || after == null) return null
        val lines = mutableListOf<String>()
        fun walk(old: JsonObject?, new: JsonObject, path: String) {
            for (key in (old?.keys.orEmpty() + new.keys)) {
                if (key.startsWith("$") || key.startsWith("__")) continue
                val next = new[key]
                val previous = old?.get(key)
                val pointer = path + "/" + key.replace("~", "~0").replace("/", "~1")
                if (next is JsonObject && previous is JsonObject) walk(previous, next, pointer)
                else if (next != previous) lines += pointer + " = " + (next?.toString()?.let { if (it.length > VALUE_LIMIT) it.take(VALUE_LIMIT) + "…（已截断）" else it } ?: "（已删除）")
            }
        }
        walk(before, after, "")
        if (lines.isEmpty()) return null
        var size = 0
        val kept = lines.takeWhile { size += it.length; size <= CHANGES_LIMIT }
        return (listOf("【上一轮变量变化】上一轮结算后发生变化的变量及最新值（路径相对于 stat_data），其余变量未变。写本轮正文时以此为准。") + kept).joinToString("\n")
    }

    fun withoutMeta(stat: JsonObject): JsonObject = JsonObject(stat.filterKeys { it != "\$meta" }.mapValues { (_, value) -> stripMeta(value) })

    /**
     * 宏能用的变量名，给显示时的 {{体力}} 这类用：stat_data 的顶层键，带说明的 [值, "说明"] 取 值，
     * 嵌套对象展开成 角色.艾拉.好感度 这样的点路径。$ 开头的元数据不给。
     */
    fun macroValues(stat: JsonObject?): Map<String, String> = buildMap {
        fun walk(path: String, value: JsonElement) {
            when (value) {
                is JsonObject -> value.forEach { (key, child) -> if (!key.startsWith("$")) walk(if (path.isEmpty()) key else "$path.$key", child) }
                is JsonArray -> if (described(value)) put(path, (value[0] as? JsonPrimitive)?.contentOrNull ?: value[0].toString()) else put(path, value.toString())
                is JsonPrimitive -> put(path, value.content)
                else -> Unit
            }
        }
        stat?.forEach { (key, value) -> if (!key.startsWith("$")) walk(key, value) }
    }.filterKeys(String::isNotEmpty)

    private fun stripMeta(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> withoutMeta(value)
        is JsonArray -> JsonArray(value.map(::stripMeta))
        else -> value
    }

    private fun isInitvarEntry(comment: String) = comment.trimStart().startsWith("[initvar]", ignoreCase = true)

    private fun parseObject(text: String): JsonObject? = runCatching { LENIENT.parseToJsonElement(text.trim()) as? JsonObject }.getOrNull()

    // ---- 解析 ----

    private fun patch(text: String): List<Op>? {
        val block = PATCH.find(text) ?: FENCE.find(text) ?: return null
        return operations(block.groupValues[1].trim())
    }

    private fun operations(text: String): List<Op>? {
        val array = runCatching { LENIENT.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return null
        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val op = (obj["op"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: return@mapNotNull null
            val path = (obj["path"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val value = obj["value"] ?: (obj["valueJson"] as? JsonPrimitive)?.contentOrNull?.let { raw ->
                runCatching { LENIENT.parseToJsonElement(raw) }.getOrElse { JsonPrimitive(raw) }
            }
            Op(op, path, value, (obj["from"] as? JsonPrimitive)?.contentOrNull)
        }
    }

    /** 老式命令：_.set('路径', 旧值, 新值)、_.add('路径', 增量)、_.insert/_.assign('路径', 值)、_.remove/_.unset('路径')。 */
    private fun commands(text: String): List<Op> = COMMAND.findAll(text).mapNotNull { match ->
        val args = arguments(match.groupValues[2])
        val path = (args.firstOrNull() as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        val pointer = dotted(path)
        when (match.groupValues[1]) {
            "set" -> args.lastOrNull()?.takeIf { args.size >= 2 }?.let { Op("replace", pointer, it) }
            "add" -> args.getOrNull(1)?.let { value ->
                if (value is JsonPrimitive && !value.isString && value.doubleOrNull != null) Op("delta", pointer, value) else Op("insert", "$pointer/-", value)
            }
            "insert", "assign" -> when (args.size) {
                2 -> Op("insert", "$pointer/-", args[1])
                3 -> Op("insert", pointer + "/" + ((args[1] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null), args[2])
                else -> null
            }
            "remove", "unset", "delete" -> Op("remove", pointer)
            else -> null
        }
    }.toList()

    /** 命令参数：顶层逗号分隔，单引号字符串转成 JSON。 */
    private fun arguments(text: String): List<JsonElement> {
        val parts = mutableListOf<String>()
        var depth = 0
        var quote: Char? = null
        val current = StringBuilder()
        var index = 0
        while (index < text.length) {
            val c = text[index]
            when {
                quote != null -> {
                    current.append(c)
                    if (c == '\\' && index + 1 < text.length) current.append(text[++index])
                    else if (c == quote) quote = null
                }
                c == '\'' || c == '"' || c == '`' -> { quote = c; current.append(c) }
                c == '[' || c == '{' || c == '(' -> { depth++; current.append(c) }
                c == ']' || c == '}' || c == ')' -> { depth--; current.append(c) }
                c == ',' && depth == 0 -> { parts += current.toString(); current.clear() }
                else -> current.append(c)
            }
            index++
        }
        if (current.isNotBlank()) parts += current.toString()
        return parts.map { raw ->
            val arg = raw.trim()
            if (arg.length >= 2 && (arg[0] == '\'' || arg[0] == '`') && arg.last() == arg[0]) JsonPrimitive(arg.substring(1, arg.length - 1).replace("\\" + arg[0], arg[0].toString()))
            else runCatching { LENIENT.parseToJsonElement(arg.replace('\'', '"')) }.getOrElse { JsonPrimitive(arg) }
        }
    }

    /** a.b[0]['c'] → /a/b/0/c */
    private fun dotted(path: String): String {
        val normalized = path.trim().replace(Regex("\\[\\s*['\"]([^'\"]*)['\"]\\s*\\]"), ".$1").replace(Regex("\\[(\\d+)\\]"), ".$1")
        return "/" + normalized.split('.').filter(String::isNotEmpty).joinToString("/") { it.replace("~", "~0").replace("/", "~1") }
    }

    // ---- 执行 ----

    /** 路径相对于 stat_data；带 /stat_data 前缀的也认。 */
    private fun segments(pointer: String): List<String> {
        val parts = pointer.trim().removePrefix("/").split('/').map { it.replace("~1", "/").replace("~0", "~") }
        require(pointer.trim().startsWith("/") && parts.none(String::isEmpty)) { "路径无效" }
        val rest = if (parts.firstOrNull() == STAT) parts.drop(1) else parts
        require(rest.isNotEmpty()) { "不能整体替换 stat_data" }
        require(rest.none { it == "\$meta" || it == "__proto__" }) { "不能修改元数据" }
        return rest
    }

    private fun edit(root: JsonElement, path: List<String>, change: (JsonElement, String) -> JsonElement): JsonElement {
        val key = path.first()
        return when (root) {
            is JsonObject -> {
                if (path.size == 1) {
                    val current = root[key] ?: throw IllegalArgumentException("不存在")
                    JsonObject(root + (key to change(current, key)))
                } else JsonObject(root + (key to edit(root[key] ?: throw IllegalArgumentException("不存在"), path.drop(1), change)))
            }
            is JsonArray -> {
                val index = key.toIntOrNull()?.takeIf { it in root.indices } ?: throw IllegalArgumentException("下标越界")
                JsonArray(root.toMutableList().also { it[index] = if (path.size == 1) change(root[index], key) else edit(root[index], path.drop(1), change) })
            }
            else -> throw IllegalArgumentException("不存在")
        }
    }

    private fun insert(root: JsonElement, path: List<String>, value: JsonElement): JsonElement {
        val key = path.first()
        if (path.size > 1) {
            return when (root) {
                is JsonObject -> JsonObject(root + (key to insert(root[key] ?: JsonObject(emptyMap()), path.drop(1), value)))
                is JsonArray -> edit(root, listOf(key)) { child, _ -> insert(child, path.drop(1), value) }
                else -> throw IllegalArgumentException("父级不是对象或数组")
            }
        }
        return when (root) {
            is JsonObject -> JsonObject(root + (key to value))
            is JsonArray -> {
                val list = root.toMutableList()
                val index = if (key == "-") list.size else key.toIntOrNull()?.takeIf { it in 0..list.size } ?: throw IllegalArgumentException("下标越界")
                list.add(index, value)
                JsonArray(list)
            }
            else -> throw IllegalArgumentException("父级不是对象或数组")
        }
    }

    private fun remove(root: JsonElement, path: List<String>): Pair<JsonElement, JsonElement> {
        val key = path.first()
        return when (root) {
            is JsonObject -> {
                val child = root[key] ?: throw IllegalArgumentException("不存在")
                if (path.size == 1) JsonObject(root - key) to child
                else remove(child, path.drop(1)).let { (rest, removed) -> JsonObject(root + (key to rest)) to removed }
            }
            is JsonArray -> {
                val index = key.toIntOrNull()?.takeIf { it in root.indices } ?: throw IllegalArgumentException("下标越界")
                if (path.size == 1) JsonArray(root.toMutableList().also { it.removeAt(index) }) to root[index]
                else remove(root[index], path.drop(1)).let { (rest, removed) -> JsonArray(root.toMutableList().also { it[index] = rest }) to removed }
            }
            else -> throw IllegalArgumentException("不存在")
        }
    }

    /**
     * 替换前的类型把关（借鉴 ElecKoi：校验不过状态不变，原因交回模型重交）。
     * 模型常把简单值包成 {value, min, max, description} 一类的对象，或者把数字、开关写成文字；
     * 数字写成 "12" 这种能读懂的直接转回数字，读不懂的拒绝，变量组不能被一个简单值整个盖掉。
     */
    private fun typed(current: JsonElement, value: JsonElement, key: String): JsonElement {
        val old = if (described(current)) (current as JsonArray)[0] else current
        val new = if (value is JsonArray && described(value) && old !is JsonArray) value[0] else value
        if (old is JsonPrimitive && old != JsonNull && new is JsonObject && new.keys.any { it in WRAPPERS }) {
            throw IllegalArgumentException("$key 是简单值，直接写新值，不要包成 {value, min, max…}")
        }
        if (old is JsonObject && new !is JsonObject) throw IllegalArgumentException("$key 是一组变量，不能整个换成一个值；改里面的项")
        if (old !is JsonPrimitive || old == JsonNull || new !is JsonPrimitive || new == JsonNull) return value
        val oldNumber = !old.isString && old.doubleOrNull != null
        val oldFlag = !old.isString && old.booleanOrNull != null
        return when {
            oldNumber && new.isString -> new.content.trim().toLongOrNull()?.let(::JsonPrimitive)
                ?: new.content.trim().toDoubleOrNull()?.let(::JsonPrimitive)
                ?: throw IllegalArgumentException("$key 是数字，「${new.content}」不是数字")
            oldFlag && new.isString -> new.content.trim().toBooleanStrictOrNull()?.let(::JsonPrimitive)
                ?: throw IllegalArgumentException("$key 是 true/false，「${new.content}」不是")
            else -> value
        }
    }

    /** MVU 的“带说明的值” [值, "说明"]：非 strictSet 时只换值，保留说明。 */
    private fun keepDescription(current: JsonElement, value: JsonElement, strict: Boolean): JsonElement =
        if (!strict && value !is JsonArray && described(current)) JsonArray(listOf(value, (current as JsonArray)[1])) else value

    private fun described(value: JsonElement) = value is JsonArray && value.size == 2 && (value[1] as? JsonPrimitive)?.isString == true

    private fun delta(current: JsonElement, amount: JsonElement, key: String): JsonElement {
        val step = (amount as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: throw IllegalArgumentException("增量不是数字")
        if (described(current)) return JsonArray(listOf(delta((current as JsonArray)[0], amount, key), current[1]))
        val base = (current as? JsonPrimitive)?.takeIf { !it.isString && it != JsonNull }?.doubleOrNull ?: throw IllegalArgumentException("$key 不是数字")
        val sum = base + step
        return if (sum == Math.floor(sum) && !sum.isInfinite() && Math.abs(sum) < 1e15) JsonPrimitive(sum.toLong()) else JsonPrimitive(sum)
    }

    private val WRAPPERS = setOf("value", "min", "max", "description", "update_rule", "current", "default")
    private val LENIENT = Json { isLenient = true }
    private val INITVAR = Regex("<initvar>([\\s\\S]*?)</initvar>", RegexOption.IGNORE_CASE)
    // 新版 MVU 也认 <update> / <variableupdate> 和 <json_patch>；<update_analysis> 不算。
    private val UPDATE = Regex("<(UpdateVariable(?:variable)?|update|variableupdate)\\b[^>]*>[\\s\\S]*?</\\1\\s*>", RegexOption.IGNORE_CASE)
    private val PATCH = Regex("<(?:JSONPatch|json_patch)>([\\s\\S]*?)</(?:JSONPatch|json_patch)>", RegexOption.IGNORE_CASE)
    private val FENCE = Regex("```(?:json)?\\s*\\n([\\s\\S]*?)```")
    private val COMMAND = Regex("_\\.(set|add|insert|assign|remove|unset|delete)\\s*\\(([\\s\\S]*?)\\)\\s*;")
    private const val VALUE_LIMIT = 100
    private const val CHANGES_LIMIT = 6000

    private val SETTLE = """你是变量结算器。只根据【正文】中已经确认发生的事实更新变量，不得推断玩家意图，不得根据旧轮剧情、候选项或未发生的事件更新。
遵守人物卡的变量更新规则。数值不确定时合理即可。
只输出一个 <JSONPatch> 块，内容是 JSON 数组，不要输出其他文字：
<JSONPatch>
[{"op":"replace","path":"/角色/好感度","value":12},{"op":"delta","path":"/状态/体力","value":-5},{"op":"insert","path":"/线索/-","value":"钥匙"},{"op":"remove","path":"/临时"}]
</JSONPatch>
path 相对于当前变量快照（JSON Pointer）。op 取 replace（覆盖）、delta（数字增减）、insert（数组追加用 /-，或新增对象键）、remove、move（另带 from）。
写入的值保持原有类型；没有变化时输出空数组 []。"""
}
