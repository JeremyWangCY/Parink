package dev.gorp.app.chat

import java.io.ByteArrayInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelExportTest {
    @Test fun weavesPicturesAndEscapes() {
        val html = NovelExport.html(
            "雨夜<测试>", "阿青",
            listOf(
                NovelExport.Floor(true, "推开门"),
                NovelExport.Floor(false, "她推开门。\n风灌进来，吹乱了她的银发。\n她回头。", listOf(NovelExport.Picture("风灌进来，吹乱了她的银发。", byteArrayOf(1, 2, 3)))),
            ),
        )
        assertTrue(html.contains("<title>雨夜&lt;测试&gt;</title>"))
        assertTrue(html.contains("阿青：推开门"))
        val picture = html.indexOf("<figure>")
        assertTrue(picture > html.indexOf("银发") && picture < html.indexOf("她回头"))
    }

    /** 多版本时 HTML 小说只输出选中版本的 figure（过滤由纯函数 associateSelectedByMessage 完成）。 */
    @Test fun onlySelectedVersionProducesFigure() {
        val pngHistory = byteArrayOf(11, 22, 33)
        val pngSelected = byteArrayOf(44, 55, 66)
        val anchor = "风灌进来，吹乱了她的银发。"
        fun rec(id: String, selected: Boolean) = dev.gorp.app.data.image.Record(
            id = id, prompt = "猫", anchor = anchor, messageId = 77L, slotId = "s", selected = selected,
        )
        val records = listOf(rec("v0", false), rec("v1", true))
        val pictures = dev.gorp.app.data.image.associateSelectedByMessage(records, listOf(77L))[77L].orEmpty().map {
            NovelExport.Picture(it.anchor, if (it.id == "v1") pngSelected else pngHistory)
        }
        val html = NovelExport.html(
            "雨夜", "阿青",
            listOf(NovelExport.Floor(false, "她推开门。\n风灌进来，吹乱了她的银发。\n她回头。", pictures)),
        )
        assertEquals(1, Regex("<figure>").findAll(html).count())
        assertTrue(html.contains(java.util.Base64.getEncoder().encodeToString(pngSelected)))
        assertFalse(html.contains(java.util.Base64.getEncoder().encodeToString(pngHistory)))
    }

    // ---- 以下是 EPUB 版（合成数据，纯内存） ----

    /** 合成的 PNG 字节：只要逐字节一致就够，不需要真图。 */
    private fun png(vararg tail: Byte): ByteArray = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) + tail

    private fun book() = listOf(
        NovelExport.Floor(false, "天黑下来。"),
        NovelExport.Floor(true, "推开门"),
        NovelExport.Floor(
            false, "她推开门。\n风灌进来，吹乱了她的银发。\n她回头。",
            listOf(NovelExport.Picture("风灌进来，吹乱了她的银发。", png(1, 2, 3))),
        ),
        NovelExport.Floor(true, "跟着她走"),
        NovelExport.Floor(false, "雨停了。", listOf(NovelExport.Picture(null, png(4, 5, 6)))),
    )

    private fun entries(bytes: ByteArray): List<Pair<ZipEntry, ByteArray>> {
        val out = mutableListOf<Pair<ZipEntry, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                out += entry to zip.readBytes()
            }
        }
        return out
    }

    private fun epubBytes() = NovelExport.epub("雨夜", "阿青", book(), 1_700_000_000_000L)

    @Test fun epubIsWellFormedZip() {
        val all = entries(epubBytes())
        val first = all.first()
        assertEquals("mimetype", first.first.name)
        assertEquals(ZipEntry.STORED, first.first.method)
        assertEquals("application/epub+zip", String(first.second, Charsets.US_ASCII))
        val names = all.map { it.first.name }
        listOf("META-INF/container.xml", "OEBPS/content.opf", "OEBPS/nav.xhtml", "OEBPS/toc.ncx", "OEBPS/style.css").forEach {
            assertTrue("缺 $it：$names", names.contains(it))
        }
        val container = String(all.first { it.first.name == "META-INF/container.xml" }.second, Charsets.UTF_8)
        assertTrue(container.contains("OEBPS/content.opf"))
        val opf = String(all.first { it.first.name == "OEBPS/content.opf" }.second, Charsets.UTF_8)
        assertTrue(opf.contains("unique-identifier=\"bookid\""))
        assertTrue(opf.contains("<dc:identifier id=\"bookid\">urn:uuid:"))
        assertTrue(opf.contains("<meta property=\"dcterms:modified\">2023-11-14T22:13:20Z</meta>"))
        assertTrue(opf.contains("<dc:language>zh</dc:language>"))
    }

    @Test fun epubEmbedsPicturesAsFilesNotBase64() {
        val a = png(9, 8, 7)
        val b = png(6, 5, 4)
        val bytes = NovelExport.epub(
            "雨夜", "阿青",
            listOf(
                NovelExport.Floor(false, "第一段有图。\n第二段也有图。", listOf(NovelExport.Picture("第一段有图。", a), NovelExport.Picture("第二段也有图。", b))),
            ),
        )
        val all = entries(bytes)
        val images = all.filter { it.first.name.startsWith("OEBPS/images/") }
        assertEquals(2, images.size)
        assertEquals(a.toList(), images[0].second.toList())
        assertEquals(b.toList(), images[1].second.toList())
        // 图片直存不压缩：STORED、size 与原始字节数一致、读回逐字节相等
        listOf(a, b).forEachIndexed { index, original ->
            val entry = images[index].first
            assertEquals("第 $index 张图应直存", java.util.zip.ZipEntry.STORED, entry.method)
            assertEquals("第 $index 张图 size 应是原始字节数", original.size.toLong(), entry.size)
            assertEquals("第 $index 张图读回应逐字节相等", original.toList(), images[index].second.toList())
        }
        val text = all.filter { it.first.name.startsWith("OEBPS/text/") }.joinToString("") { String(it.second, Charsets.UTF_8) }
        assertTrue(text.contains("<img src=\"../images/img-"))
        assertFalse(text.contains("base64"))
        assertTrue(text.contains("img-1.png") && text.contains("img-2.png"))
    }

    @Test fun epubManifestCoversSpineAndPictures() {
        val all = entries(epubBytes())
        val opf = String(all.first { it.first.name == "OEBPS/content.opf" }.second, Charsets.UTF_8)
        val manifest = Regex("<item id=\"([^\"]+)\" href=\"([^\"]+)\"").findAll(opf).associate { it.groupValues[1] to it.groupValues[2] }
        val spine = Regex("<itemref idref=\"([^\"]+)\"").findAll(opf).map { it.groupValues[1] }.toList()
        assertTrue(spine.isNotEmpty())
        spine.forEach { assertNotNull("spine 里的 $it 不在 manifest", manifest[it]) }
        val files = all.map { it.first.name }.filter { it.startsWith("OEBPS/images/") }.map { it.removePrefix("OEBPS/") }
        files.forEach { assertTrue("图片 $it 不在 manifest", manifest.values.contains(it)) }
        val nav = String(all.first { it.first.name == "OEBPS/nav.xhtml" }.second, Charsets.UTF_8)
        val ncx = String(all.first { it.first.name == "OEBPS/toc.ncx" }.second, Charsets.UTF_8)
        assertEquals(spine.size, Regex("<li><a href=\"text/").findAll(nav).count())
        assertEquals(spine.size, Regex("<navPoint ").findAll(ncx).count())
        assertEquals(manifest["nav"], "nav.xhtml")
        assertTrue(opf.contains("properties=\"nav\""))
        assertTrue(opf.contains("application/x-dtbncx+xml"))
    }

    @Test fun epubEscapesXmlInTitleAndText() {
        val bytes = NovelExport.epub(
            "夜<雨> & \"风\"", "阿<青>",
            listOf(NovelExport.Floor(false, "她说<危险> & \"走\"。")),
        )
        val all = entries(bytes)
        val opf = String(all.first { it.first.name == "OEBPS/content.opf" }.second, Charsets.UTF_8)
        assertTrue(opf.contains("<dc:title>夜&lt;雨&gt; &amp; &quot;风&quot;</dc:title>"))
        assertTrue(opf.contains("<dc:creator>阿&lt;青&gt;</dc:creator>"))
        val text = all.filter { it.first.name.startsWith("OEBPS/text/") }.joinToString("") { String(it.second, Charsets.UTF_8) }
        assertTrue(text.contains("她说&lt;危险&gt; &amp; &quot;走&quot;"))
        assertFalse(text.contains("<危险>"))
        assertTrue(text.trimEnd().endsWith("</html>"))
    }

    @Test fun chaptersSplitOnUserFloors() {
        val chapters = NovelExport.chapters(book())
        assertEquals(3, chapters.size)
        assertEquals("序章", chapters[0].title)
        assertEquals(1, chapters[0].floors.size)
        assertTrue(chapters[1].title.startsWith("第 1 章"))
        assertTrue(chapters[1].title.contains("推开门"))
        assertTrue(chapters[2].title.contains("跟着她走"))
        assertTrue(chapters[1].floors.first().user)
        assertTrue(chapters[2].floors.first().user)

        val single = NovelExport.chapters(listOf(NovelExport.Floor(false, "只有一个角色在说话。")))
        assertEquals(1, single.size)
        assertEquals("正文", single.single().title)

        // 开头就是玩家楼：从第 1 章数起，没有序章
        val fromUser = NovelExport.chapters(listOf(NovelExport.Floor(true, "开始"), NovelExport.Floor(false, "正文。")))
        assertEquals("第 1 章 开始", fromUser.single().title)

        // 空白楼层不进书
        assertEquals(1, NovelExport.chapters(listOf(NovelExport.Floor(false, "  "), NovelExport.Floor(false, "有字。"))).size)
        assertEquals(listOf("有字。"), NovelExport.chapters(listOf(NovelExport.Floor(false, "  "), NovelExport.Floor(false, "有字。"))).single().floors.map { it.text })
    }

    @Test fun pictureAnchorWeaveStillWorks() {
        val png = png(3, 3, 3)
        val tail = png(7, 7, 7)
        val bytes = NovelExport.epub(
            "雨夜", "阿青",
            listOf(
                NovelExport.Floor(
                    false, "她推开门。\n风灌进来，吹乱了她的银发。\n她回头。",
                    listOf(NovelExport.Picture("风灌进来，吹乱了她的银发。", png), NovelExport.Picture("这段正文里根本没有", tail)),
                ),
            ),
        )
        val all = entries(bytes)
        val text = all.first { it.first.name == "OEBPS/text/ch1.xhtml" }.second.toString(Charsets.UTF_8)
        val figure = text.indexOf("<figure>")
        assertTrue("图应插在银发那段之后", figure > text.indexOf("银发") && figure < text.indexOf("她回头"))
        // 没匹配上的落在章末：第二个 figure 在最后一段之后
        val second = text.indexOf("<figure>", figure + 1)
        assertTrue(second > text.indexOf("她回头"))
        assertEquals(2, Regex("<figure>").findAll(text).count())
        assertEquals(2, all.count { it.first.name.startsWith("OEBPS/images/") })
    }

    /** 空用户名时玩家引语是「我：」，不能变成书名作者「GoRP：」；dc:creator 仍要落在 GoRP。 */
    @Test fun playerLineUsesSpeakerNotAuthor() {
        val all = entries(NovelExport.epub("雨夜", "", book(), 1_700_000_000_000L))
        // book() 的第一楼是角色楼，序章里没有玩家引语，玩家楼从第 1 章起，故合并各章正文一起断言
        val text = all.filter { it.first.name.startsWith("OEBPS/text/") }.joinToString("") { String(it.second, Charsets.UTF_8) }
        assertTrue("玩家引语应自称「我」：$text", text.contains("我："))
        assertFalse("玩家引语不该用作者名：$text", text.contains("GoRP："))
        val opf = String(all.first { it.first.name == "OEBPS/content.opf" }.second, Charsets.UTF_8)
        assertTrue(opf.contains("<dc:creator>GoRP</dc:creator>"))

        // 用户名非空时引语跟着用户名走
        val named = entries(NovelExport.epub("雨夜", "阿青", book(), 1_700_000_000_000L))
            .filter { it.first.name.startsWith("OEBPS/text/") }
            .joinToString("") { String(it.second, Charsets.UTF_8) }
        assertTrue(named.contains("阿青："))
    }

    /** 图片只给磁盘文件、bytes 留空时，写 zip 那一刻才读盘，读出的字节要和文件一致。 */
    @Test fun writeEpubStreamsPicturesFromFileWithoutBytes() {
        val pngBytes = png(21, 22, 23, 24, 25)
        val temp = java.io.File.createTempFile("gorp-pic", ".png")
        try {
            temp.writeBytes(pngBytes)
            val bytes = NovelExport.epub(
                "雨夜", "阿青",
                listOf(
                    NovelExport.Floor(
                        false, "她推开门。\n风灌进来，吹乱了她的银发。",
                        listOf(NovelExport.Picture("风灌进来，吹乱了她的银发。", file = temp)),
                    ),
                ),
            )
            val images = entries(bytes).filter { it.first.name.startsWith("OEBPS/images/") }
            assertEquals(1, images.size)
            assertEquals("图片字节应与磁盘文件一致", pngBytes.toList(), images.single().second.toList())
            assertEquals(pngBytes.size.toLong(), images.single().first.size)
        } finally {
            temp.delete()
        }
    }

    /** 直接写进目标流：过程中会多次 write，事后能当合法 zip 解开（不是先在内存攒完一次吐出）。 */
    @Test fun writeEpubWritesDirectlyToStream() {
        val sink = java.io.ByteArrayOutputStream()
        var calls = 0
        val counting = object : java.io.OutputStream() {
            override fun write(b: Int) {
                calls += 1
                sink.write(b)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                calls += 1
                sink.write(b, off, len)
            }
        }
        NovelExport.writeEpub(counting, "雨夜", "阿青", book(), 1_700_000_000_000L)
        assertTrue("应多次写入目标流，实际 $calls 次", calls > 1)
        val all = entries(sink.toByteArray())
        assertEquals("mimetype", all.first().first.name)
        assertTrue(all.any { it.first.name == "OEBPS/content.opf" })
        assertEquals(2, all.count { it.first.name.startsWith("OEBPS/images/") })
    }

    /** 落盘一份样本，方便人工用阅读器或外部工具抽查（产物在 build/tmp，不进 git）。 */
    @Test fun epubSampleLandsOnDisk() {
        val out = java.io.File("build/tmp/gorp-epub-sample.epub")
        out.parentFile?.mkdirs()
        out.writeBytes(epubBytes())
        assertTrue(out.length() > 0)
    }
}
