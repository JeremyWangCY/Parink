package dev.gorp.app.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 属性从哪来：当前楼的 MVU 变量（`stat_data`）。支持 `属性名` 与 `角色.属性名` 两种写法。
 *
 * 每个角色取一份"属性表"：以角色名命名的组（`艾拉` 或 `角色.艾拉`），没有分角色时用 `角色` 组和 stat_data 顶层。
 * 表里保留点路径（`艾拉.敏捷`、`体力`），查值时先按全名找，再按属性名找同名项。
 * 查不到就明确失败（[DiceException]），不猜、不给默认值。
 */
object DiceStats {
    /** 变量里放角色组的键。 */
    const val GROUP = "角色"

    /** 一楼的属性表。没有变量时是空表，查值直接失败。 */
    data class Book(val stats: JsonObject = JsonObject(emptyMap())) {
        /**
         * 有哪些角色：先看 `角色` 组里像角色的键（不是数值的那些），
         * 其次看 stat_data 顶层里带数值的组；都没有就是一个不分角色的 `角色`。
         */
        fun characters(): List<String> {
            if (stats.isEmpty()) return emptyList()
            val group = group()
            val named = group?.keys.orEmpty().filter { !it.startsWith("$") && number(group?.get(it)) == null }
            if (named.isNotEmpty()) return named
            val top = stats.keys.filter { !it.startsWith("$") && it != GROUP && hasNumbers(stats[it]) }
            return if (top.isNotEmpty()) top else listOf(GROUP)
        }

        /** 这一支里有没有能当属性用的数字（太深的组不算，避免把背景设定当成角色）。 */
        private fun hasNumbers(value: JsonElement?, depth: Int = 0): Boolean {
            if (value !is JsonObject || depth > 3) return false
            return value.any { (key, child) -> !key.startsWith("$") && (number(child) != null || (child is JsonObject && hasNumbers(child, depth + 1))) }
        }

        /**
         * 某个角色的属性（点路径 → 数值）。空名字和 `角色` 都是"不分角色"的视图；
         * 不认识的角色给空表，不拿别人的数据顶上。
         */
        fun attributes(name: String): Map<String, Int> {
            val clean = name.trim()
            val table = linkedMapOf<String, Int>()
            fun walk(path: String, value: JsonElement) {
                when (value) {
                    is JsonObject -> value.forEach { (key, child) -> if (!key.startsWith("$")) walk(if (path.isEmpty()) key else "$path.$key", child) }
                    else -> number(value)?.let { table[path] = it }
                }
            }
            if (clean.isEmpty() || clean == GROUP) {
                // 不分角色：`角色` 组（可能又是一层角色）和顶层的数值都算。
                group()?.forEach { (key, value) -> if (!key.startsWith("$")) walk(key, value) }
                stats.forEach { (key, value) -> if (key != GROUP && !key.startsWith("$") && value !is JsonObject) walk(key, value) }
                return table
            }
            val branch = (group()?.get(clean) as? JsonObject) ?: (stats[clean] as? JsonObject) ?: return emptyMap()
            branch.forEach { (key, value) -> if (!key.startsWith("$")) walk(key, value) }
            return table
        }

        private fun group(): JsonObject? = stats[GROUP] as? JsonObject

        /**
         * 查一个属性的值：先按 `角色.属性` 全名找，再按属性名找同名项，最后找以 `.属性` 结尾的项。
         *
         * 不给角色名（空 或 [GROUP]）时，这张表是**所有**角色的合集：有多个角色带同一个属性就抛 [DiceException]
         * 让调用方指定角色名，不按顺序挑第一个顶上。只有一个候选时才允许自动取。
         * 给了角色名但查不到仍然返回 null（由上层给明确报错）。
         */
        fun value(name: String, attribute: String): Int? {
            val attr = attribute.trim().removePrefix("${GROUP}.").trim()
            if (attr.isEmpty()) return null
            val clean = name.trim()
            val table = attributes(clean)
            if (clean.isNotEmpty() && clean != GROUP) {
                table["$clean.$attr"]?.let { return it }
                table[attr]?.let { return it }
                return table.entries.firstOrNull { it.key.endsWith(".$attr") }?.value
            }
            table[attr]?.let { return it }
            val candidates = table.entries.filter { it.key.endsWith(".$attr") }
            if (candidates.size > 1) {
                val who = candidates.joinToString("、") { it.key.removeSuffix(".$attr") }
                throw DiceException("「$attr」在多个角色上都有（$who），请指定角色名")
            }
            return candidates.firstOrNull()?.value
        }

        /** 面板上的角色名：先列能查到属性的，没有就退回 [characters] 的原始列表。 */
        fun roster(): List<String> = characters().filter { attributes(it).isNotEmpty() }.ifEmpty { characters() }
    }

    fun book(stat: JsonObject?): Book = Book(stat ?: JsonObject(emptyMap()))

    /** MVU 的 `[值, "说明"]` 取 值；数字、数字字符串转整数；其余（文字、布尔、对象）不算属性值。 */
    fun number(value: JsonElement?): Int? {
        val item = if (value is JsonArray && value.size == 2 && (value[1] as? JsonPrimitive)?.isString == true) value[0] else value
        val primitive = item as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        if (!primitive.isString) return primitive.intOrNull ?: primitive.content.toDoubleOrNull()?.takeIf { it == Math.floor(it) }?.toInt()
        return primitive.contentOrNull?.trim()?.toIntOrNull()
    }
}
