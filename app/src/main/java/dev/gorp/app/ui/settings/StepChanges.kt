package dev.gorp.app.ui.settings

import dev.gorp.app.chat.BookEdits
import dev.gorp.app.chat.TableSchedule
import dev.gorp.app.chat.Workbench
import dev.gorp.app.data.card.Opening
import dev.gorp.app.data.card.WorldEntry
import dev.gorp.app.data.memory.Sheet
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** 初始化各步「改了什么」：和原卡、原模板逐条对照，界面和复制都用它。 */
internal object StepChanges {
    enum class Mark(val sign: String) { ADD("+"), EDIT("~"), DROP("−"), KEEP("=") }

    /** 一个字段改前改后；[long] 的按行比较，其余写成「前 → 后」。 */
    data class Field(val label: String, val before: String, val after: String, val long: Boolean = false)

    data class Change(val mark: Mark, val word: String, val title: String, val reason: String = "", val fields: List<Field> = emptyList())

    /** [snapshot] 是初始化时存下的原条目（序号 → 条目），有就以它为准，没有再拿现在的卡对照。 */
    fun book(entries: List<WorldEntry>, edits: List<BookEdits.Edit>?, snapshot: Map<Int, JsonObject> = emptyMap()): List<Change> = edits.orEmpty().map { edit ->
        val entry = edit.index?.let { index -> snapshot[index]?.let(WorldEntry::from) ?: entries.getOrNull(index) }
        val title = (edit.index?.let { "$it " }.orEmpty()) + edit.comment.ifBlank { str(edit.fields, "comment") }
        when (edit.action) {
            "add" -> Change(Mark.ADD, "新增", str(edit.fields, "comment"), edit.reason, bookFields(null, edit.fields))
            "drop" -> Change(Mark.DROP, "关闭", title, edit.reason)
            else -> Change(Mark.EDIT, "修改", title, edit.reason, bookFields(entry, edit.fields))
        }
    }

    /** 标题、触发词、常驻、开关、内容；只列这条改动里出现、且真变了的字段。 */
    private fun bookFields(entry: WorldEntry?, fields: JsonObject): List<Field> = buildList {
        fun add(key: String, label: String, before: String, long: Boolean = false) {
            val value = fields[key] ?: return
            val after = text(value)
            if (after != before || entry == null) add(Field(label, before, after, long))
        }
        add("comment", "标题", entry?.comment.orEmpty())
        add("keys", "触发词", entry?.keys.orEmpty().joinToString("、"))
        add("secondary_keys", "次要触发词", entry?.secondaryKeys.orEmpty().joinToString("、"))
        add("constant", "常驻", entry?.let { yes(it.constant) }.orEmpty())
        add("enabled", "启用", entry?.let { yes(it.enabled) }.orEmpty())
        add("content", "内容", entry?.content.orEmpty(), long = true)
        fields.keys.filter { it !in SHOWN_BOOK }.forEach { key -> add(key, key, entry?.raw?.get(key)?.let(::text).orEmpty()) }
    }

    /** 按 id（没有就按名字）对照原正则：改了的列查找式和替换式，删了的、新增的各列出来，没动的算保留。 */
    fun regex(original: JsonArray?, result: JsonArray?): List<Change> {
        if (result == null) return emptyList()
        val before = original.orEmpty().mapNotNull { it as? JsonObject }
        val after = result.mapNotNull { it as? JsonObject }
        fun key(obj: JsonObject) = str(obj, "id").ifEmpty { str(obj, "scriptName") }
        val afterByKey = after.associateBy(::key)
        val beforeKeys = before.map(::key).toSet()
        val changes = before.map { old ->
            val new = afterByKey[key(old)]
            val name = str(old, "scriptName").ifEmpty { key(old) }
            when {
                new == null -> Change(Mark.DROP, "删除", name)
                new == old -> Change(Mark.KEEP, "保留", name)
                else -> Change(Mark.EDIT, "修改", name, fields = (old.keys + new.keys).filter { old[it] != new[it] }.sortedBy { REGEX_ORDER.indexOf(it).let { i -> if (i < 0) REGEX_ORDER.size else i } }.map { field ->
                    Field(REGEX_LABELS[field] ?: field, old[field]?.let(::text).orEmpty(), new[field]?.let(::text).orEmpty(), long = field in REGEX_LONG)
                })
            }
        }
        val added = after.filter { key(it) !in beforeKeys }.map { new ->
            Change(Mark.ADD, "新增", str(new, "scriptName"), fields = listOf("findRegex", "replaceString").filter { new[it] != null }.map { Field(REGEX_LABELS.getValue(it), "", text(new[it]!!), long = true) })
        }
        return changes + added
    }

    /** 记录表：按建表计划逐张写保留、修改、删除、新建；修改的列出列的增减和备注变化。 */
    fun sheets(plan: List<Workbench.SheetPlan>?, template: List<Sheet>, result: List<Sheet>?): List<Change> {
        if (plan == null) return emptyList()
        val old = template.associateBy { it.name }
        val new = result.orEmpty().associateBy { it.name }
        return plan.map { item ->
            when (item.action) {
                "drop" -> Change(Mark.DROP, "删除", item.name, item.why)
                "new" -> Change(Mark.ADD, "新建", item.name, item.why, new[item.name]?.let { sheet ->
                    listOf(Field("列", "", labels(sheet).joinToString("、"))) + listOfNotNull(sheet.note.trim().takeIf(String::isNotEmpty)?.let { Field("备注", "", it, long = true) })
                }.orEmpty())
                "edit" -> Change(Mark.EDIT, "修改", item.name, item.why, sheetFields(old[item.name], new[item.name]))
                else -> Change(Mark.KEEP, "保留", item.name, item.why)
            }
        }
    }

    private fun sheetFields(before: Sheet?, after: Sheet?): List<Field> {
        if (after == null) return emptyList()
        val was = before?.let(::labels).orEmpty()
        val now = labels(after)
        return buildList {
            val added = now - was.toSet()
            val removed = was - now.toSet()
            if (added.isNotEmpty() || removed.isNotEmpty()) add(Field("列", removed.joinToString("、") { "−$it" }, added.joinToString("、") { "+$it" }))
            if (before?.note.orEmpty().trim() != after.note.trim()) add(Field("备注", before?.note.orEmpty().trim(), after.note.trim(), long = true))
            fun every(sheet: Sheet?) = (sheet?.let { TableSchedule.frequency(it, emptyMap(), 1) } ?: 1).let { n -> if (n <= 1) "每层" else "每 $n 层" }
            if (every(before) != every(after)) add(Field("更新", every(before), every(after)))
            fun shown(sheet: Sheet?) = if (sheet?.keyed == true) "只给索引，提到才给全文" else "全文"
            if ((before?.keyed ?: false) != after.keyed) add(Field("给模型看", shown(before), shown(after)))
        }
    }

    private fun labels(sheet: Sheet) = sheet.schema.columns.filter { it.name != "row_id" }.map { it.label }

    /** 开场白：改写了的逐个给原文和改写后的对照。 */
    /** [snapshot] 是改写前存下的原文（id → 原文），有就以它为准。 */
    fun openings(original: List<Opening>, rewritten: Map<String, String>?, snapshot: Map<String, String> = emptyMap()): List<Change> = rewritten.orEmpty().map { (id, text) ->
        val index = original.indexOfFirst { it.id == id }
        Change(Mark.EDIT, "改写", if (index >= 0) "开场白 ${index + 1}" else id, fields = listOf(Field("", snapshot[id] ?: original.getOrNull(index)?.text.orEmpty(), text, long = true)))
    }

    /** 「+3 ~12 −2」：只数增改删，保留不算。 */
    fun count(changes: List<Change>): String = listOf(Mark.ADD, Mark.EDIT, Mark.DROP).mapNotNull { mark ->
        changes.count { it.mark == mark }.takeIf { it > 0 }?.let { "${mark.sign}$it" }
    }.joinToString(" ")

    /** 顶上一行：「世界书 +3 ~12 −2 · 正则 ~5 · 表 ~2 +1」。 */
    fun summary(parts: List<Pair<String, List<Change>>>): String = parts.mapNotNull { (name, changes) -> count(changes).ifEmpty { null }?.let { "$name $it" } }.joinToString(" · ")

    /** 复制用的纯文本。 */
    fun describe(changes: List<Change>): String = changes.joinToString("\n\n") { change ->
        buildString {
            append(change.mark.sign).append(' ').append(change.word).append(' ').append(change.title)
            change.reason.takeIf(String::isNotBlank)?.let { append("\n  ").append(it) }
            change.fields.forEach { field ->
                append("\n  ").append(field.label.ifEmpty { "全文" }).append("：")
                if (field.before.isEmpty()) append(field.after) else append(field.before).append(" → ").append(field.after)
            }
        }
    }

    /** 回修一轮：试着修哪几项、修好了哪几项、还剩哪些（带原因）；整轮作废时给出原文。 */
    data class Round(
        val number: Int, val before: Int, val after: Int, val tried: List<String>?, val fixed: List<String>, val left: List<String>,
        val discarded: String?, val reverted: Boolean, val changes: String,
        /** 每次产出：采纳了哪些、退回了哪些（「部分 名字：错误」）。 */
        val tries: List<Pair<List<String>, List<String>>> = emptyList(),
        /** 重试完仍没过校验、最后丢掉的项。 */
        val dropped: List<String> = emptyList(),
    )

    fun rounds(fixes: List<Workbench.Fix>): List<Round> = fixes.mapIndexed { index, fix ->
        // 这轮要修的项有记录就用记录；旧进度没有，按上一轮剩下的推，第一轮只知道个数。
        val tried = fix.targets.ifEmpty { null }?.map(::item)
            ?: (if (index == 0) null else fixes[index - 1].failed.map(::item)) ?: fix.failed.takeIf { fix.after == fix.before }?.map(::item)
        val discarded = fix.changes.removePrefix(INVALID).takeIf { fix.changes.startsWith(INVALID) }
        val fixed = tried.orEmpty() - fix.failed.map(::item).toSet()
        Round(
            index + 1, fix.before, fix.after, tried, if (discarded != null || !fix.kept) emptyList() else fixed, fix.failed, discarded, !fix.kept && discarded == null, fix.changes,
            tries = fix.tries.map { it.applied to it.rejected.map(::rejected) },
            dropped = fix.rejected.map(::rejected),
        )
    }

    private fun rejected(item: Workbench.Rejected) = "${item.part} ${item.name}：${item.error}"

    /** 「项目：原因」里的项目名。 */
    private fun item(text: String) = text.substringBefore('：')

    private fun str(obj: JsonObject, key: String) = (obj[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun text(value: JsonElement): String = when (value) {
        is JsonArray -> value.joinToString("、") { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }
        is JsonPrimitive -> value.booleanOrNull?.takeIf { !value.isString }?.let(::yes) ?: value.contentOrNull.orEmpty()
        else -> value.toString()
    }

    private fun yes(value: Boolean) = if (value) "是" else "否"

    private const val INVALID = "回修产出没过校验："
    private val SHOWN_BOOK = setOf("comment", "keys", "secondary_keys", "constant", "enabled", "content")
    private val REGEX_ORDER = listOf("scriptName", "findRegex", "replaceString", "disabled", "placement", "markdownOnly", "promptOnly", "minDepth", "maxDepth", "trimStrings")
    private val REGEX_LABELS = mapOf("scriptName" to "名字", "findRegex" to "查找", "replaceString" to "替换", "disabled" to "停用", "placement" to "作用于")
    private val REGEX_LONG = setOf("findRegex", "replaceString")
}
