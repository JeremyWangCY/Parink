package dev.gorp.app.chat

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 把对话导出成小说：玩家的话缩成一行引语，角色的正文按段排，插图按锚点插回原处。
 * [html] 是一页 HTML（base64 内嵌，单文件好分享）；[epub] 是 EPUB 3（插图作为独立图片文件，阅读器里能正常翻页）。
 */
object NovelExport {
    data class Picture(
        val anchor: String?,
        val bytes: ByteArray = ByteArray(0),
        val mime: String = "image/png",
        /** 大图直接从磁盘读：设置后写 zip 时按需读取，[bytes] 留空，避免整本图片同时驻留内存。 */
        val file: java.io.File? = null,
    )

    data class Floor(val user: Boolean, val text: String, val pictures: List<Picture> = emptyList())

    /** 只记图片在 zip 里的名字和来源，字节留到真正写 entry 时再取。 */
    private data class Img(val name: String, val mime: String, val picture: Picture)

    /** 一章：标题 + 这一章的楼层（玩家楼是章节的第一楼）。 */
    data class Chapter(val title: String, val floors: List<Floor>)

    fun html(title: String, userName: String, floors: List<Floor>): String = buildString {
        append("<!doctype html><html lang=\"zh\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
        append("<title>").append(escape(title)).append("</title><style>")
        append("body{max-width:40em;margin:0 auto;padding:2em 1.2em;font:18px/1.9 serif;color:#222;background:#fbf8f1}")
        append("h1{text-align:center;font-weight:normal;margin-bottom:2em}p{text-indent:2em;margin:.4em 0}")
        append(".you{text-indent:0;color:#777;font-style:italic;margin:1.4em 0}figure{margin:1.4em 0;text-align:center}img{max-width:100%;border-radius:6px}")
        append("@media(prefers-color-scheme:dark){body{background:#1b1a17;color:#ddd}.you{color:#999}}")
        append("</style></head><body><h1>").append(escape(title)).append("</h1>\n")
        for (floor in floors) {
            if (floor.user) {
                floor.text.trim().takeIf(String::isNotEmpty)?.let { append("<p class=\"you\">").append(escape(userName.ifBlank { "我" })).append("：").append(escape(it.replace('\n', ' '))).append("</p>\n") }
                continue
            }
            val pending = floor.pictures.toMutableList()
            for (paragraph in Illustrator.paragraphs(floor.text)) {
                append("<p>").append(escape(paragraph)).append("</p>\n")
                pending.filter { picture -> matches(picture, paragraph) }.forEach { picture ->
                    figure(picture)
                    pending.remove(picture)
                }
            }
            pending.forEach { figure(it) }
        }
        append("</body></html>")
    }

    /**
     * 按玩家楼切章：玩家楼开新章、正文留在前一章；开头是角色楼的第 1 章叫「序章」。
     * 全篇没有玩家楼就只出一章「正文」。空白楼层丢掉，免得产出空 xhtml。
     */
    fun chapters(floors: List<Floor>): List<Chapter> {
        val kept = floors.filter { it.text.isNotBlank() }
        if (kept.none { it.user }) return listOf(Chapter("正文", kept))
        val groups = mutableListOf<MutableList<Floor>>()
        for (floor in kept) {
            if (floor.user) {
                groups.add(mutableListOf(floor))
            } else {
                if (groups.isEmpty()) groups.add(mutableListOf())
                groups.last().add(floor)
            }
        }
        var number = 0
        return groups.filter { it.isNotEmpty() }.map { group ->
            val lead = group.first().takeIf { it.user }
            val head = if (lead == null) {
                "序章"
            } else {
                number += 1
                val brief = lead.text.replace('\n', ' ').trim().take(12)
                if (brief.isEmpty()) "第 $number 章" else "第 $number 章 $brief"
            }
            Chapter(head, group)
        }
    }

    /**
     * EPUB 3（带 NCX 回退）：插图是 OEBPS/images 下的独立文件，不在正文里 base64。
     * 图片已是压缩格式，直存不压缩，避免导出时白烧 CPU。
     * 整本边写边出：直接写 [out]，不在内存里攒整份 zip。
     * 这里只管写完 flush，不 close 外层的 [out]——流的生命周期归调用方。
     */
    fun writeEpub(out: java.io.OutputStream, title: String, userName: String, floors: List<Floor>, modified: Long = System.currentTimeMillis()) {
        val book = chapters(floors)
        // author 只给 dc:creator 用；玩家引语里的自称是 speaker，用户名为空时说「我」。
        val author = userName.ifBlank { "GoRP" }
        val speaker = userName.ifBlank { "我" }
        val id = "urn:uuid:" + UUID.randomUUID()
        val images = mutableListOf<Img>()
        val bodies = book.mapIndexed { index, chapter -> chapterXhtml(chapter, speaker, images) }
        val stamp = Instant.ofEpochMilli(modified).truncatedTo(ChronoUnit.SECONDS).toString()

        val opf = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"bookid\">\n")
            append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
            append("<dc:identifier id=\"bookid\">").append(escape(id)).append("</dc:identifier>\n")
            append("<dc:title>").append(escape(title)).append("</dc:title>\n")
            append("<dc:language>zh</dc:language>\n")
            append("<dc:creator>").append(escape(author)).append("</dc:creator>\n")
            append("<meta property=\"dcterms:modified\">").append(stamp).append("</meta>\n")
            append("</metadata>\n<manifest>\n")
            append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
            append("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n")
            append("<item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n")
            book.indices.forEach { append("<item id=\"ch").append(it + 1).append("\" href=\"text/ch").append(it + 1).append(".xhtml\" media-type=\"application/xhtml+xml\"/>\n") }
            images.forEachIndexed { index, image ->
                append("<item id=\"img").append(index + 1).append("\" href=\"images/").append(image.name).append("\" media-type=\"").append(mediaTypeOf(image.mime)).append("\"/>\n")
            }
            append("</manifest>\n<spine toc=\"ncx\">\n")
            book.indices.forEach { append("<itemref idref=\"ch").append(it + 1).append("\"/>\n") }
            append("</spine>\n</package>\n")
        }

        val nav = buildString {
            append(XHTML_HEAD)
            append("<head><title>目录</title><link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/></head><body>")
            append("<nav epub:type=\"toc\" id=\"toc\"><h1>目录</h1><ol>")
            book.forEachIndexed { index, chapter ->
                append("<li><a href=\"text/ch").append(index + 1).append(".xhtml\">").append(escape(chapter.title)).append("</a></li>")
            }
            append("</ol></nav></body></html>")
        }

        val ncx = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">\n<head>")
            append("<meta name=\"dtb:uid\" content=\"").append(escape(id)).append("\"/>")
            append("<meta name=\"dtb:depth\" content=\"1\"/><meta name=\"dtb:totalPageCount\" content=\"0\"/><meta name=\"dtb:maxPageNumber\" content=\"0\"/>")
            append("</head>\n<docTitle><text>").append(escape(title)).append("</text></docTitle>\n<navMap>\n")
            book.forEachIndexed { index, chapter ->
                append("<navPoint id=\"navPoint-").append(index + 1).append("\" playOrder=\"").append(index + 1).append("\">")
                append("<navLabel><text>").append(escape(chapter.title)).append("</text></navLabel>")
                append("<content src=\"text/ch").append(index + 1).append(".xhtml\"/></navPoint>\n")
            }
            append("</navMap>\n</ncx>\n")
        }

        val zip = ZipOutputStream(out)
        zip.stored("mimetype", "application/epub+zip".toByteArray(Charsets.US_ASCII))
        zip.putNextEntry(ZipEntry("META-INF/container.xml"))
        zip.write(
            ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">\n" +
                "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles>\n" +
                "</container>\n").toByteArray(Charsets.UTF_8),
        )
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("OEBPS/content.opf")); zip.write(opf.toByteArray(Charsets.UTF_8)); zip.closeEntry()
        zip.putNextEntry(ZipEntry("OEBPS/nav.xhtml")); zip.write(nav.toByteArray(Charsets.UTF_8)); zip.closeEntry()
        zip.putNextEntry(ZipEntry("OEBPS/toc.ncx")); zip.write(ncx.toByteArray(Charsets.UTF_8)); zip.closeEntry()
        zip.putNextEntry(ZipEntry("OEBPS/style.css")); zip.write(CSS.toByteArray(Charsets.UTF_8)); zip.closeEntry()
        bodies.forEachIndexed { index, body ->
            zip.putNextEntry(ZipEntry("OEBPS/text/ch${index + 1}.xhtml"))
            zip.write(body.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        // 图片（PNG/JPEG/WebP）本身已是压缩格式，再 DEFLATE 几乎不减小体积，直存省一轮压缩。
        // 每张图在这一刻才读进来，写完就离开作用域——同一时间只有一张图驻留内存。
        images.forEach { image ->
            val data = image.picture.file?.readBytes() ?: image.picture.bytes
            zip.stored("OEBPS/images/${image.name}", data)
        }
        // 只收尾不 close：close 会连调用方的流一起关掉，生命周期由调用方负责。
        zip.finish()
        zip.flush()
    }

    /** 旧入口：整本在内存里拼出来，留作测试与小数据调用方的包装。 */
    fun epub(title: String, userName: String, floors: List<Floor>, modified: Long = System.currentTimeMillis()): ByteArray =
        ByteArrayOutputStream().also { writeEpub(it, title, userName, floors, modified) }.toByteArray()

    /** 一章的 xhtml：玩家引语在前（自称是 speaker，不是书名作者），正文按段排，命中锚点的图紧跟该段。 */
    private fun chapterXhtml(chapter: Chapter, speaker: String, images: MutableList<Img>): String = buildString {
        append(XHTML_HEAD)
        append("<head><title>").append(escape(chapter.title)).append("</title><link rel=\"stylesheet\" type=\"text/css\" href=\"../style.css\"/></head><body>")
        append("<h1>").append(escape(chapter.title)).append("</h1>\n")
        for (floor in chapter.floors) {
            if (floor.user) {
                append("<p class=\"you\">").append(escape(speaker)).append("：").append(escape(floor.text.replace('\n', ' ').trim())).append("</p>\n")
                continue
            }
            val pending = floor.pictures.toMutableList()
            for (paragraph in Illustrator.paragraphs(floor.text)) {
                append("<p>").append(escape(paragraph)).append("</p>\n")
                pending.filter { matches(it, paragraph) }.forEach { picture ->
                    figure(picture, images)
                    pending.remove(picture)
                }
            }
            pending.forEach { figure(it, images) }
        }
        append("</body></html>")
    }

    private fun StringBuilder.figure(picture: Picture, images: MutableList<Img>) {
        val name = "img-${images.size + 1}.${extension(picture.mime)}"
        images += Img(name, picture.mime, picture)
        append("<figure><img src=\"../images/").append(name).append("\" alt=\"\"/></figure>\n")
    }

    /** 与 HTML 版同一套锚点判定：段落里含锚点（去空白后至少 4 字），或段落结尾正好是锚点尾巴。 */
    private fun matches(picture: Picture, paragraph: String): Boolean {
        val anchor = picture.anchor?.trim()?.takeIf { it.length >= 4 } ?: return false
        return paragraph.contains(anchor) || paragraph.endsWith(anchor.takeLast(12))
    }

    private fun extension(mime: String): String = when (mediaTypeOf(mime)) {
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        else -> "png"
    }

    private fun mediaTypeOf(mime: String): String = when (mime.substringBefore(';').trim().lowercase()) {
        "image/jpeg", "image/jpg" -> "image/jpeg"
        "image/webp" -> "image/webp"
        "image/png" -> "image/png"
        else -> "image/png"
    }

    /** mimetype 必须是第一个 entry 且不压缩，得手动给出 size 与 CRC。 */
    private fun ZipOutputStream.stored(name: String, bytes: ByteArray) {
        val entry = ZipEntry(name)
        entry.method = ZipEntry.STORED
        entry.size = bytes.size.toLong()
        entry.compressedSize = bytes.size.toLong()
        entry.crc = CRC32().apply { update(bytes) }.value
        putNextEntry(entry)
        write(bytes)
        closeEntry()
    }

    private fun StringBuilder.figure(picture: Picture) {
        append("<figure><img alt=\"\" src=\"data:").append(picture.mime).append(";base64,").append(Base64.getEncoder().encodeToString(picture.bytes)).append("\"></figure>\n")
    }

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private const val XHTML_HEAD = "<?xml version=\"1.0\" encoding=\"utf-8\"?><!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" xml:lang=\"zh\" lang=\"zh\">"

    /** 阅读器有自己的一套主题：只定排版，不写死背景色（写死会在深色主题下白底白字）。 */
    private const val CSS = "body{font:18px/1.9 serif;margin:0 auto;padding:1em 1.2em;max-width:40em}" +
        "h1{text-align:center;font-weight:normal;margin:0 0 2em}p{text-indent:2em;margin:.4em 0}" +
        ".you{text-indent:0;color:#777;font-style:italic;margin:1.4em 0}" +
        "figure{margin:1.4em 0;text-align:center}img{max-width:100%}"
}
