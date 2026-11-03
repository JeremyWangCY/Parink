package dev.gorp.app.chat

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
}
