package dev.gorp.app.data.card

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.CRC32

/**
 * 角色卡导出成酒馆能读的格式：JSON 是 V3（chara_card_v3），PNG 和酒馆一样同时写 chara（V2）和 ccv3 两个 tEXt 块。
 * 卡里的世界书条目和正则用传进来的那份（合并了落盘世界书和工作台改造结果），其余字段照原卡。
 */
object CardExport {
    fun json(card: CharacterCard, spec: String = "chara_card_v3", version: String = "3.0"): String {
        val original = (card.raw["data"] as? JsonObject)?.takeIf { card.raw["spec"] != null } ?: card.raw
        val data = LinkedHashMap(original)
        data.remove("spec"); data.remove("spec_version"); data.remove("data")
        data["name"] = JsonPrimitive(card.name)
        data["extensions"] = card.extensions
        card.book?.let { book ->
            val base = (original["character_book"] as? JsonObject).orEmpty()
            data["character_book"] = JsonObject(base + mapOf("name" to JsonPrimitive(book.name), "entries" to JsonArray(book.entries.map { it.raw })))
        }
        return JsonObject(mapOf("spec" to JsonPrimitive(spec), "spec_version" to JsonPrimitive(version), "data" to JsonObject(data))).toString()
    }

    /** 往 PNG（[cover] 必须已是 PNG）里写卡数据；原有的文本块先去掉。 */
    fun png(card: CharacterCard, cover: ByteArray): ByteArray {
        require(CardFiles.isPng(cover)) { "封面不是 PNG" }
        val clean = CardFiles.stripTextChunks(cover)
        val iend = clean.size - 12
        val out = ByteArrayOutputStream(clean.size + 4096)
        out.write(clean, 0, iend)
        out.write(textChunk("chara", encode(json(card, "chara_card_v2", "2.0"))))
        out.write(textChunk("ccv3", encode(json(card))))
        out.write(clean, iend, 12)
        return out.toByteArray()
    }

    private fun encode(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    private fun textChunk(keyword: String, text: String): ByteArray {
        val body = keyword.toByteArray(Charsets.ISO_8859_1) + 0 + text.toByteArray(Charsets.ISO_8859_1)
        val type = "tEXt".toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(type); update(body) }.value
        return int(body.size) + type + body + int(crc.toInt())
    }

    private fun int(value: Int) = byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte())

    private fun JsonObject?.orEmpty() = this ?: JsonObject(emptyMap())
}
