package dev.gorp.app.data.story

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * 剧本库：小说、大纲或剧本的纯文本，存在 scripts/<名字>.txt。卡设置里绑一个剧本后，每轮把当前进度附近的原文
 * 交给构思和正文，进度按楼层记在 [dev.gorp.app.data.memory.MemoryStore] 里，回退时跟着退。
 */
class StoryScripts(private val root: File) {
    private val list = MutableStateFlow(scan())

    val names: StateFlow<List<String>> = list

    @Synchronized
    fun text(name: String): String? = File(root, "$name.txt").takeIf { it.exists() }?.readText()

    /** 存一个剧本，重名时加序号；返回实际的名字。 */
    @Synchronized
    fun import(name: String, text: String): String {
        root.mkdirs()
        val base = name.substringBeforeLast('.').replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifBlank { "剧本" }
        var unique = base
        var n = 2
        while (File(root, "$unique.txt").exists()) unique = "$base ${n++}"
        File(root, "$unique.txt").writeText(normalize(text))
        list.value = scan()
        return unique
    }

    @Synchronized
    fun delete(name: String) {
        File(root, "$name.txt").delete()
        list.value = scan()
    }

    private fun scan(): List<String> = root.listFiles().orEmpty().filter { it.isFile && it.extension == "txt" }.map { it.nameWithoutExtension }.sorted()

    companion object {
        const val DEFAULT_STEP = 1500
        val STEPS = 500..6000

        /** 文本文件按 UTF-8 读，不是合法 UTF-8 就当 GB18030（老的中文 TXT 小说多是 GBK）。 */
        fun decode(bytes: ByteArray): String {
            val utf8 = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            return runCatching { utf8.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }
                .getOrElse { String(bytes, charset("GB18030")) }
                .removePrefix("\uFEFF")
        }

        fun normalize(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n').replace(Regex("\n{3,}"), "\n\n").trim()

        /** 按段落切块，每块大约 [size] 字；返回各块的起点。 */
        fun chunks(text: String, size: Int = DEFAULT_STEP): List<Int> {
            val starts = mutableListOf(0)
            var position = 0
            while (position + size < text.length) {
                val next = align(text, position + size)
                if (next <= position) break
                starts += next
                position = next
            }
            return starts
        }

        /** 把位置挪到最近的段落开头（往后找不超过 300 字，找不到就原地）。 */
        fun align(text: String, offset: Int): Int {
            if (offset <= 0) return 0
            if (offset >= text.length) return text.length
            val after = text.indexOf('\n', offset)
            return if (after in offset..offset + 300) after + 1 else offset
        }

        /** 从 [offset] 起的原文：本轮要推进的一段加上下一段的开头，给模型看走向。 */
        fun excerpt(text: String, offset: Int, step: Int): String {
            val start = align(text, offset.coerceIn(0, text.length))
            val end = align(text, start + step * 2).coerceAtMost(text.length)
            return text.substring(start, end).trim()
        }

        /** 读 EPUB：按 spine 顺序取各章 XHTML，去掉标签。没有 OPF 时按文件名顺序。 */
        fun epub(bytes: ByteArray): String {
            val files = mutableMapOf<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) files[entry.name] = zip.readBytes()
                }
            }
            val container = files["META-INF/container.xml"]?.let { String(it) }
            val opfPath = container?.let { Regex("""full-path\s*=\s*"([^"]+)"""").find(it)?.groupValues?.get(1) }
            val opf = opfPath?.let { files[it] }?.let { String(it) }
            val chapters = if (opf != null) {
                val dir = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                val manifest = Regex("""<item\b[^>]*>""").findAll(opf).associate { tag ->
                    fun attr(name: String) = Regex("""\b$name\s*=\s*"([^"]*)"""").find(tag.value)?.groupValues?.get(1).orEmpty()
                    attr("id") to attr("href")
                }
                Regex("""<itemref\b[^>]*idref\s*=\s*"([^"]+)"""").findAll(opf).mapNotNull { manifest[it.groupValues[1]] }
                    .map { dir + java.net.URLDecoder.decode(it, "UTF-8") }.toList()
            } else {
                files.keys.filter { it.endsWith(".xhtml") || it.endsWith(".html") || it.endsWith(".htm") }.sorted()
            }
            return normalize(chapters.mapNotNull { files[it] }.joinToString("\n\n") { html(String(it)) })
        }

        fun html(source: String): String = source
            .replace(Regex("""(?is)<(head|script|style)\b.*?</\1>"""), "")
            .replace(Regex("""(?i)<br\s*/?>"""), "\n")
            .replace(Regex("""(?i)</(p|div|h[1-6]|li|section|blockquote)>"""), "\n")
            .replace(Regex("""<[^>]+>"""), "")
            .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
            .lines().joinToString("\n") { it.trim() }
            .replace(Regex("\n{3,}"), "\n\n").trim()
    }
}
