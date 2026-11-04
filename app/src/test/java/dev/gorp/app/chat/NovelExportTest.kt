package dev.gorp.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
