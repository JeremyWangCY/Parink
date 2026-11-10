package dev.gorp.app.data.image

import dev.gorp.app.chat.Illustrator
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive

/**
 * 绘画预设的导入导出格式，纯 JVM：一个 JSON 文件装一套或几套，参考图按原路径带上图片字节，
 * 换设备导进来还能用。手写的一串预设、或单个预设对象也认，方便改文件和互相传。
 */
object PresetArchive {
    const val KIND = "gorp-painting-presets"

    @Serializable
    data class RefData(val path: String, val data: String)

    @Serializable
    data class Archive(
        val kind: String = KIND,
        val version: Int = 1,
        val styles: List<Illustrator.Style> = emptyList(),
        /** 参考图原路径和图片的 base64；导出时装进去，导入时另存到本机。 */
        val refs: List<RefData> = emptyList(),
    ) {
        val valid get() = styles.isNotEmpty()
        val refBytes get() = refs.associate { it.path to it.data }
    }

    private val pretty = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

    fun encode(styles: List<Illustrator.Style>, refs: Map<String, String> = emptyMap()): String =
        pretty.encodeToString(Archive.serializer(), Archive(styles = styles, refs = refs.map { RefData(it.key, it.value) }))

    fun decode(text: String): Archive {
        val root = lenient.parseToJsonElement(text)
        if (root is JsonArray) return Archive(styles = lenient.decodeFromJsonElement(ListSerializer(Illustrator.Style.serializer()), root))
        val obj = root as? JsonObject ?: throw IllegalArgumentException("不是 JSON 预设文件")
        return if (obj["kind"]?.jsonPrimitive?.contentOrNull == KIND || obj.containsKey("styles")) lenient.decodeFromJsonElement(Archive.serializer(), obj)
        else Archive(styles = listOf(lenient.decodeFromJsonElement(Illustrator.Style.serializer(), obj)))
    }

    /** 重名不覆盖：第一次叫「X (导入)」，之后「X (导入2)」…… */
    fun uniqueName(wanted: String, taken: Set<String>): String {
        val base = wanted.trim().ifBlank { "未命名" }
        if (base !in taken) return base
        var index = 1
        var candidate = "$base (导入)"
        while (candidate in taken) {
            index++
            candidate = "$base (导入$index)"
        }
        return candidate
    }
}
