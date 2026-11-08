package dev.gorp.app.data.card

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Inflater
import java.util.zip.ZipInputStream

/** 从文件里读出的角色卡：原始 JSON 文本、投影，以及封面（PNG 已去掉文本块）。 */
class CardFile(val json: String, val card: CharacterCard, val cover: ByteArray?)

class CardFormatException(message: String) : Exception(message)

/**
 * 读角色卡文件：PNG（tEXt/zTXt/iTXt 里的 ccv3 优先于 chara）、JSON（V1/V2/V3）、CHARX（zip，card.json + 资产）。
 * 规则照 dsh-tavern card-assets.js 的 cardAssetSource。
 */
object CardFiles {
    private val json = Json { ignoreUnknownKeys = true }
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    private val TEXT_CHUNKS = setOf("tEXt", "zTXt", "iTXt")

    fun read(bytes: ByteArray): CardFile = when {
        isPng(bytes) -> readPng(bytes)
        bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() -> readCharx(bytes)
        else -> parseCard(bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF"), cover = null)
    }

    fun isPng(bytes: ByteArray) = bytes.size > 8 && bytes.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)

    private fun readPng(bytes: ByteArray): CardFile {
        val chunks = pngTextChunks(bytes)
        val encoded = chunks["ccv3"] ?: chunks["chara"] ?: throw CardFormatException("这张 PNG 里没有角色卡数据")
        val text = try {
            Base64.getMimeDecoder().decode(encoded.trim()).toString(Charsets.UTF_8)
        } catch (error: IllegalArgumentException) {
            throw CardFormatException("PNG 里的角色卡数据不是 base64")
        }
        return parseCard(text, cover = stripTextChunks(bytes))
    }

    private fun readCharx(bytes: ByteArray): CardFile {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            generateSequence { zip.nextEntry }.filterNot { it.isDirectory }.forEach { entries[it.name] = zip.readBytes() }
        }
        val cardJson = entries["card.json"] ?: throw CardFormatException("CHARX 里没有 card.json")
        val text = cardJson.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val raw = parseObject(text)
        val data = raw["data"] as? JsonObject ?: raw
        // 封面是 type=icon、name=main 的资产；embeded:// 指向包内文件，ccdefault: 表示没有。
        val icon = (data["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .firstOrNull { it.str("type") == "icon" && it.str("name") == "main" }
        val cover = icon?.str("uri")?.let { uri ->
            when {
                uri.startsWith("embeded://") -> entries[uri.removePrefix("embeded://")]
                uri.startsWith("data:") -> uri.substringAfter("base64,", "").takeIf { it.isNotEmpty() }?.let { Base64.getMimeDecoder().decode(it) }
                else -> null
            }
        }
        return CardFile(text, CharacterCard.from(raw), cover?.let { if (isPng(it)) stripTextChunks(it) else it })
    }

    private fun parseCard(text: String, cover: ByteArray?): CardFile = CardFile(text, CharacterCard.from(parseObject(text)), cover)

    private fun parseObject(text: String): JsonObject {
        val element = try {
            json.parseToJsonElement(text)
        } catch (error: IllegalArgumentException) {
            throw CardFormatException("角色卡不是有效的 JSON")
        }
        return element as? JsonObject ?: throw CardFormatException("角色卡数据不是 JSON 对象")
    }

    /** PNG 的文本块（关键词 → 文本），同名取第一个。遇到 IEND 或截断就停。 */
    fun pngTextChunks(png: ByteArray): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        forEachChunk(png) { type, start, end ->
            if (type in TEXT_CHUNKS) readTextChunk(type, png, start, end)?.let { (key, value) -> result.putIfAbsent(key, value) }
        }
        return result
    }

    private fun readTextChunk(type: String, png: ByteArray, start: Int, end: Int): Pair<String, String>? {
        val separator = indexOfZero(png, start, end) ?: return null
        val keyword = String(png, start, separator - start, Charsets.ISO_8859_1)
        val value = when (type) {
            "tEXt" -> String(png, separator + 1, end - separator - 1, Charsets.ISO_8859_1)
            // 关键词\0 压缩方法(1) 压缩数据
            "zTXt" -> inflate(png.copyOfRange(separator + 2, end)).toString(Charsets.ISO_8859_1)
            // 关键词\0 压缩标志(1) 压缩方法(1) 语言标签\0 译名\0 文本(UTF-8)
            else -> {
                val compressed = png[separator + 1] == 1.toByte()
                val language = indexOfZero(png, separator + 3, end) ?: return null
                val translated = indexOfZero(png, language + 1, end) ?: return null
                val body = png.copyOfRange(translated + 1, end)
                (if (compressed) inflate(body) else body).toString(Charsets.UTF_8)
            }
        }
        return keyword to value
    }

    /** 去掉所有文本块的 PNG：封面单独存，不再带一份角色卡。 */
    fun stripTextChunks(png: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(png.size)
        out.write(png, 0, 8)
        forEachChunk(png) { type, start, end ->
            if (type !in TEXT_CHUNKS) out.write(png, start - 8, end + 4 - (start - 8))
        }
        return out.toByteArray()
    }

    private inline fun forEachChunk(png: ByteArray, block: (type: String, start: Int, end: Int) -> Unit) {
        var offset = 8
        while (offset + 12 <= png.size) {
            val length = readInt(png, offset)
            val type = String(png, offset + 4, 4, Charsets.US_ASCII)
            val start = offset + 8
            val end = start + length
            if (length < 0 || end + 4 > png.size) break
            block(type, start, end)
            if (type == "IEND") break
            offset = end + 4
        }
    }

    private fun indexOfZero(bytes: ByteArray, from: Int, until: Int): Int? = (from until until).firstOrNull { bytes[it] == 0.toByte() }

    private fun readInt(bytes: ByteArray, offset: Int) =
        (bytes[offset].toInt() and 0xff shl 24) or (bytes[offset + 1].toInt() and 0xff shl 16) or
            (bytes[offset + 2].toInt() and 0xff shl 8) or (bytes[offset + 3].toInt() and 0xff)

    private fun inflate(data: ByteArray): ByteArray {
        val inflater = Inflater()
        inflater.setInput(data)
        val out = ByteArrayOutputStream(data.size * 4)
        val buffer = ByteArray(8192)
        try {
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                out.write(buffer, 0, count)
            }
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }
}
