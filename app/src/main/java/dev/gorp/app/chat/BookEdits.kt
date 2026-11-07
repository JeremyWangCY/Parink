package dev.gorp.app.chat

import dev.gorp.app.data.card.CharacterBook
import dev.gorp.app.data.card.WorldEntry
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 工作台对世界书的改动，套在合并后的世界书上，原书不动。
 * 按条目序号对应，同时记下原条目的名字和内容指纹：书后来被改过、对不上的那条就不套。
 * drop 只是关掉（序号不变，提示词检查器里还能看到），add 追加在最后。
 */
object BookEdits {
    @Serializable
    data class Edit(
        /** edit / drop / add。 */
        val action: String,
        val index: Int? = null,
        val comment: String = "",
        val hash: Int = 0,
        /** edit 只含要改的字段，add 是整条；都是 character_book 条目的字段名。 */
        val fields: JsonObject = JsonObject(emptyMap()),
        val reason: String = "",
    )

    /** condition 是 GoRP 自己的字段（[WorldCond]），套用时写进 extensions.gorp_condition。 */
    val FIELDS = setOf("comment", "content", "keys", "secondary_keys", "constant", "enabled", "selective", "insertion_order", "position", "condition")

    fun apply(book: CharacterBook?, edits: List<Edit>?): CharacterBook? {
        if (edits.isNullOrEmpty()) return book
        val entries = book?.entries.orEmpty().toMutableList()
        edits.forEach { edit ->
            when (edit.action) {
                "add" -> entries += WorldEntry.from(withCondition(added(entries, edit.fields)))
                else -> {
                    val index = edit.index ?: return@forEach
                    val entry = entries.getOrNull(index)?.takeIf { it.comment == edit.comment && it.content.hashCode() == edit.hash } ?: return@forEach
                    val change = if (edit.action == "drop") mapOf("enabled" to JsonPrimitive(false)) else edit.fields
                    entries[index] = WorldEntry.from(withCondition(JsonObject(entry.raw + change)))
                }
            }
        }
        return (book ?: CharacterBook("", emptyList())).copy(entries = entries)
    }

    /** 模型逐条的决定：只列要改的条目，没列的原样保留。 */
    fun parse(element: JsonElement, entries: List<WorldEntry>): List<Edit> {
        val items = element as? JsonArray ?: throw IllegalArgumentException("应是 JSON 数组")
        val errors = mutableListOf<String>()
        val edits = items.mapNotNull { item ->
            val obj = item as? JsonObject ?: run { errors += "每项应是对象"; return@mapNotNull null }
            val action = (obj["action"] as? JsonPrimitive)?.contentOrNull
            val reason = (obj["reason"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val fields = JsonObject(obj.filterKeys { it in FIELDS })
            fieldErrors(fields).forEach { errors += it }
            when (action) {
                "keep" -> null
                "add" -> {
                    if ((fields["content"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) errors += "新增条目缺 content"
                    if ((fields["comment"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) errors += "新增条目缺 comment"
                    if (needsKeys(fields, null)) errors += "新增条目「${(fields["comment"] as? JsonPrimitive)?.contentOrNull}」不是常驻，要给 keys"
                    (fields["content"] as? JsonPrimitive)?.contentOrNull?.let(EjsCheck::problem)?.let {
                        errors += "新增条目「${(fields["comment"] as? JsonPrimitive)?.contentOrNull}」的 EJS 编译不过：$it"
                    }
                    Edit("add", fields = fields, reason = reason)
                }
                "edit", "drop" -> {
                    val index = (obj["index"] as? JsonPrimitive)?.intOrNull
                    val entry = index?.let(entries::getOrNull) ?: run { errors += "条目序号 $index 不存在（0-${entries.lastIndex}）"; return@mapNotNull null }
                    val name = "条目 $index「${entry.comment}」"
                    if (action == "drop" && special(entry.comment)) errors += "$name 是变量规则，不能关"
                    if (action == "edit") {
                        if (fields.isEmpty()) errors += "$name 没给要改的字段"
                        val comment = (fields["comment"] as? JsonPrimitive)?.contentOrNull
                        if (special(entry.comment) && (fields["enabled"] as? JsonPrimitive)?.booleanOrNull == false) errors += "$name 是变量规则，不能关"
                        if (comment != null && special(entry.comment) && prefix(entry.comment) != prefix(comment)) errors += "$name 名字里的 ${prefix(entry.comment)} 前缀不能去掉"
                        if (needsKeys(fields, entry)) errors += "$name 改完不是常驻却没有 keys"
                        // 原文能编译、改完括号对不上：多半是删段落时把 `<% } %>` 一起删了，运行时会整条降级成静态文字。
                        val content = (fields["content"] as? JsonPrimitive)?.contentOrNull
                        val broken = content?.let(EjsCheck::problem)
                        if (broken != null && EjsCheck.problem(entry.content) == null) errors += "$name 改后的 EJS 编译不过：$broken。对照原文把 `<% if (…) { %>` 和 `<% } %>` 配齐"
                    }
                    Edit(action, index, entry.comment, entry.content.hashCode(), if (action == "drop") JsonObject(emptyMap()) else fields, reason)
                }
                else -> { errors += "action 只能是 keep/edit/drop/add：$action"; null }
            }
        }
        edits.filter { it.index != null }.groupingBy { it.index }.eachCount().filterValues { it > 1 }.keys.forEach { errors += "条目 $it 出现了两次" }
        if (errors.isNotEmpty()) throw IllegalArgumentException(errors.distinct().joinToString("；"))
        return edits
    }

    /**
     * 回修时在已有改动上再改：[fix] 的序号按改后的书算，小于原书条数的是原条目，往后依次是已新增的条目。
     * 同一条的字段合并，drop 新增的条目就是不加了；合并完按 [parse] 整体再校验一遍。
     */
    fun merge(previous: List<Edit>, fix: JsonElement, entries: List<WorldEntry>): List<Edit> {
        val items = fix as? JsonArray ?: throw IllegalArgumentException("book 应是 JSON 数组")
        fun decision(edit: Edit) = JsonObject(edit.fields + listOfNotNull("action" to JsonPrimitive(edit.action), edit.index?.let { "index" to JsonPrimitive(it) }, "reason" to JsonPrimitive(edit.reason)))
        val byIndex = previous.filter { it.index != null }.associate { it.index!! to decision(it) }.toMutableMap()
        val adds = previous.filter { it.action == "add" }.map<Edit, JsonObject?>(::decision).toMutableList()
        val errors = mutableListOf<String>()
        items.forEach { item ->
            val obj = item as? JsonObject ?: run { errors += "每项应是对象"; return@forEach }
            val action = (obj["action"] as? JsonPrimitive)?.contentOrNull
            val index = (obj["index"] as? JsonPrimitive)?.intOrNull
            if (action == "add") { adds += obj; return@forEach }
            if (action != "edit" && action != "drop") return@forEach
            when {
                index == null || index < 0 || index >= entries.size + adds.size -> errors += "条目序号 $index 不存在（0-${entries.size + adds.size - 1}）"
                index >= entries.size -> {
                    val added = adds[index - entries.size] ?: run { errors += "条目 $index 已经去掉了"; return@forEach }
                    adds[index - entries.size] = if (action == "drop") null else JsonObject(added + obj.filterKeys { it in FIELDS || it == "reason" })
                }
                else -> {
                    val old = byIndex[index]
                    val merged = if (action == "edit" && (old?.get("action") as? JsonPrimitive)?.contentOrNull == "edit") JsonObject(old!! + obj) else obj
                    byIndex[index] = merged
                }
            }
        }
        if (errors.isNotEmpty()) throw IllegalArgumentException(errors.joinToString("；"))
        return parse(JsonArray(byIndex.toSortedMap().values.toList() + adds.filterNotNull()), entries)
    }

    fun describe(edits: List<Edit>): String = edits.joinToString("\n") { edit ->
        val changed = edit.fields.keys.joinToString("、")
        when (edit.action) {
            "add" -> "+ 新增「${(edit.fields["comment"] as? JsonPrimitive)?.contentOrNull}」"
            "drop" -> "- 关闭 ${edit.index}「${edit.comment}」"
            else -> "~ 改 ${edit.index}「${edit.comment}」：$changed"
        } + edit.reason.takeIf(String::isNotBlank)?.let { "\n   $it" }.orEmpty()
    }

    /** 把 condition 字段挪进 extensions。 */
    private fun withCondition(raw: JsonObject): JsonObject {
        val condition = (raw["condition"] as? JsonPrimitive)?.contentOrNull ?: return raw
        val rest = JsonObject(raw - "condition")
        return JsonObject(rest + ("extensions" to JsonObject((rest["extensions"] as? JsonObject).orEmpty() + (WorldCond.FIELD to JsonPrimitive(condition.trim())))))
    }

    private fun added(entries: List<WorldEntry>, fields: JsonObject): JsonObject {
        val id = (entries.mapNotNull { it.id }.maxOrNull() ?: entries.size) + 1
        val defaults = mapOf(
            "id" to JsonPrimitive(id), "keys" to JsonArray(emptyList()), "enabled" to JsonPrimitive(true),
            "constant" to JsonPrimitive(false), "insertion_order" to JsonPrimitive(100), "position" to JsonPrimitive("before_char"),
        )
        return JsonObject(defaults + fields)
    }

    private fun fieldErrors(fields: JsonObject): List<String> = fields.mapNotNull { (key, value) ->
        when (key) {
            "keys", "secondary_keys" -> "$key 应是字符串数组".takeIf { (value as? JsonArray)?.all { (it as? JsonPrimitive)?.isString == true } != true }
            "constant", "enabled", "selective" -> "$key 应是 true/false".takeIf { (value as? JsonPrimitive)?.booleanOrNull == null }
            "insertion_order" -> "$key 应是整数".takeIf { (value as? JsonPrimitive)?.intOrNull == null }
            "condition" -> (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { text ->
                "condition「$text」认不出：写成「变量路径 运算符 值」，运算符用 ≥ ≤ = ≠ > <，多条用「且」「或」".takeIf { text.isNotBlank() && WorldCond.parse(text) == null }
            } ?: "$key 应是字符串".takeIf { (value as? JsonPrimitive)?.isString != true }
            else -> "$key 应是字符串".takeIf { (value as? JsonPrimitive)?.isString != true }
        }
    }

    /** 改完是开着、非常驻、没有关键词也没有条件的条目：永远不会触发。 */
    private fun needsKeys(fields: JsonObject, entry: WorldEntry?): Boolean {
        val condition = (fields["condition"] as? JsonPrimitive)?.contentOrNull ?: entry?.let { WorldCond.of(it)?.format() }
        if (!condition.isNullOrBlank()) return false
        val constant = (fields["constant"] as? JsonPrimitive)?.booleanOrNull ?: entry?.constant ?: false
        val enabled = (fields["enabled"] as? JsonPrimitive)?.booleanOrNull ?: entry?.enabled ?: true
        val keys = (fields["keys"] as? JsonArray)?.let { it.isNotEmpty() } ?: entry?.keys?.isNotEmpty() ?: false
        return enabled && !constant && !keys
    }

    private fun special(comment: String) = prefix(comment) != null

    private fun prefix(comment: String) = SPECIAL.find(comment)?.groupValues?.get(1)?.lowercase()

    private val SPECIAL = Regex("^\\s*(?:\\d+[a-z]?[_\\s.-]*)?\\[(mvu_update|initvar)\\]", RegexOption.IGNORE_CASE)
}
