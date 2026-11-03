package dev.gorp.app.data.image

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ImageFormatsTest {
    @Test
    fun fillsDefaultWorkflowWithEscapedTextAndNumbers() {
        val graph = ImageFormats.workflow("", "a \"cat\"\nsitting", "bad", 832, 1216, 42, "model.safetensors")
        fun inputs(node: String) = (graph[node] as JsonObject)["inputs"] as JsonObject
        assertEquals(JsonPrimitive("a \"cat\"\nsitting"), inputs("6")["text"])
        assertEquals(JsonPrimitive(832), inputs("5")["width"])
        assertEquals(JsonPrimitive(42), inputs("3")["seed"])
        assertEquals(JsonPrimitive("model.safetensors"), inputs("4")["ckpt_name"])
    }

    @Test
    fun readsComfyHistoryOnlyWhenDone() {
        assertNull(ImageFormats.comfyOutput(Json.parseToJsonElement("{}"), "x"))
        val done = Json.parseToJsonElement("""{"x":{"outputs":{"9":{"images":[{"filename":"GoRP_1.png","subfolder":"","type":"output"}]}}}}""")
        assertEquals(ImageFormats.ComfyFile("GoRP_1.png", "", "output"), ImageFormats.comfyOutput(done, "x"))
    }

    @Test
    fun extractsPngFromNovelAiZip() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { it.putNextEntry(ZipEntry("image_0.png")); it.write(png); it.closeEntry() }
        }.toByteArray()
        assertArrayEquals(png, ImageFormats.unzipImage(zip))
    }

    @Test
    fun readsGeminiInlineData() {
        val response = Json.parseToJsonElement("""{"candidates":[{"content":{"parts":[{"text":"好的"},{"inlineData":{"mimeType":"image/png","data":"QUJD"}}]}}]}""")
        assertEquals("QUJD", ImageFormats.geminiImage(response))
        assertEquals(1024 to 768, ImageFormats.size("1024x768"))
    }
}
