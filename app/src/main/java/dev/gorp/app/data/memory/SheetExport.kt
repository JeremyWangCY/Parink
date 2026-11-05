package dev.gorp.app.data.memory

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 一张表怎么进世界书，沿用 TavernDB 模板 exportConfig 的蓝灯 / 绿灯语义（列都按中文列名写）：
 * - 不拆行（[split] 为假）：整表一条蓝灯（常驻）；
 * - 拆行：每行一条绿灯，关键词是 [keywords] 列的值（主键、别名），提到才给整行；另外一条蓝灯索引，内容是 [index] 列；
 *   [activeColumn] 的值在 [activeValues] 里的行（如进行中的任务）整行蓝灯常驻，其余只进索引和绿灯。
 * [template] / [indexTemplate] 是注入模板，`$1` 换成内容。[inject] 为假的表（检定建议这类选项表）不进世界书。
 * 模板里 enabled=false 的表在酒馆里靠全局可读注入进上下文，这里按蓝灯处理，只有 injectIntoWorldbook=false 的才不进。
 */
@Serializable
data class SheetExport(
    val inject: Boolean = true,
    val split: Boolean = false,
    val name: String = "",
    val keywords: List<String> = emptyList(),
    val index: List<String> = emptyList(),
    val indexName: String = "",
    val template: String = "",
    val indexTemplate: String = "",
    val activeColumn: String? = null,
    val activeValues: List<String> = emptyList(),
) {
    companion object {
        /** 读模板里的 exportConfig；GoRP 自己加的 gorpKeywordColumns（绿灯关键词列）和 gorpActiveFilter（整行常驻的行）一并读。 */
        fun from(config: JsonObject?): SheetExport? {
            config ?: return null
            fun text(key: String, from: JsonObject = config) = (from[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            fun flag(key: String) = text(key).lowercase() == "true"
            fun list(key: String, from: JsonObject = config) = (from[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } }
            val split = flag("splitByRow")
            val keywords = list("gorpKeywordColumns").ifEmpty { text("keywords").split(',', '，').map(String::trim).filter(String::isNotEmpty) }
            val active = config["gorpActiveFilter"] as? JsonObject
            return SheetExport(
                inject = text("injectIntoWorldbook").lowercase() != "false",
                split = split,
                name = text("entryName"),
                keywords = if (split) keywords else emptyList(),
                index = if (split && flag("extraIndexEnabled")) list("extraIndexColumns") else emptyList(),
                indexName = text("extraIndexEntryName"),
                template = text("injectionTemplate"),
                indexTemplate = text("extraIndexInjectionTemplate"),
                activeColumn = active?.let { text("column", it) }?.ifEmpty { null },
                activeValues = active?.let { list("constant", it) }.orEmpty(),
            )
        }
    }
}
