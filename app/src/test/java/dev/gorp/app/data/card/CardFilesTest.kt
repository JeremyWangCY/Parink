package dev.gorp.app.data.card

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CardFilesTest {
    private val v2 = """{"spec":"chara_card_v2","spec_version":"2.0","data":{"name":"艾拉","first_mes":"你好","alternate_greetings":["", "又见面了"],"tags":["奇幻"],"character_book":{"entries":[{"keys":["王都"],"content":"王都在北方","insertion_order":5}]}}}"""
    private val v3 = """{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"艾拉 V3","first_mes":"嗨"}}"""

    @Test fun pngPrefersCcv3OverChara() {
        val png = png(textChunk("chara", b64(v2)), textChunk("ccv3", b64(v3)))
        val file = CardFiles.read(png)
        assertEquals("艾拉 V3", file.card.name)
        assertEquals("chara_card_v3", file.card.spec)
    }

    @Test fun pngCoverDropsTextChunks() {
        val bare = png()
        val file = CardFiles.read(png(textChunk("chara", b64(v2))))
        assertArrayEquals(bare, file.cover)
        assertEquals(emptyMap<String, String>(), CardFiles.pngTextChunks(file.cover!!))
    }

    @Test fun readsV2FieldsAndOpenings() {
        val card = CardFiles.read(png(textChunk("chara", b64(v2)))).card
        assertEquals(listOf("primary", "alternate:1"), card.openings.map { it.id })
        assertEquals(listOf("奇幻"), card.tags)
        val entry = card.book!!.entries.single()
        assertEquals(listOf("王都"), entry.keys)
        assertEquals(5, entry.insertionOrder)
        assertEquals(true, entry.enabled)
    }

    @Test fun readsITxtAndZTxt() {
        assertEquals("艾拉", CardFiles.read(png(iTxtChunk("chara", b64(v2), compressed = true))).card.name)
        assertEquals("艾拉 V3", CardFiles.read(png(zTxtChunk("ccv3", b64(v3)))).card.name)
    }

    @Test fun readsV1JsonWithBom() {
        val card = CardFiles.read(("﻿" + """{"name":" 旧卡 ","description":"d","first_mes":""}""").toByteArray()).card
        assertEquals("旧卡", card.name)
        assertEquals("", card.spec)
        assertEquals(emptyList<Opening>(), card.openings)
    }

    @Test fun readsCharxWithEmbeddedCover() {
        val cover = png()
        val card = """{"spec":"chara_card_v3","data":{"name":"包","assets":[{"type":"icon","name":"main","uri":"embeded://assets/icon/image/main.png","ext":"png"}]}}"""
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("card.json")); zip.write(card.toByteArray())
                zip.putNextEntry(ZipEntry("assets/icon/image/main.png")); zip.write(cover)
            }
        }.toByteArray()
        val file = CardFiles.read(zip)
        assertEquals("包", file.card.name)
        assertArrayEquals(cover, file.cover)
    }

    @Test fun rejectsPngWithoutCard() {
        assertThrows(CardFormatException::class.java) { CardFiles.read(png()) }
        assertThrows(CardFormatException::class.java) { CardFiles.read("[1,2]".toByteArray()) }
    }

    @Test fun exportRoundTripsThroughPngAndJson() {
        val card = CardFiles.read(png(textChunk("chara", b64(v2)))).card
        val edited = card.copy(book = CharacterBook("书", listOf(WorldEntry.from(kotlinx.serialization.json.buildJsonObject { put("keys", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("龙")))); put("content", kotlinx.serialization.json.JsonPrimitive("龙的条目")) }))))
        val back = CardFiles.read(CardExport.png(edited, png()))
        assertEquals(card.name, back.card.name)
        assertEquals(card.openings.map { it.text }, back.card.openings.map { it.text })
        assertEquals("龙的条目", back.card.book!!.entries.single().content)
        assertEquals(setOf("chara", "ccv3"), CardFiles.pngTextChunks(CardExport.png(edited, png())).keys)
        assertEquals("chara_card_v3", CardFiles.read(CardExport.json(edited).toByteArray()).card.spec)
    }

    @Test fun jsonHasNoCover() {
        assertNull(CardFiles.read(v3.toByteArray()).cover)
    }

    private fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    private fun png(vararg text: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
        out.write(chunk("IHDR", ByteBuffer.allocate(13).putInt(1).putInt(1).put(8).put(2).put(0).put(0).put(0).array()))
        text.forEach(out::write)
        out.write(chunk("IDAT", deflate(byteArrayOf(0, 0, 0, 0))))
        out.write(chunk("IEND", ByteArray(0)))
        return out.toByteArray()
    }

    private fun textChunk(keyword: String, text: String) = chunk("tEXt", "$keyword\u0000$text".toByteArray(Charsets.ISO_8859_1))

    private fun zTxtChunk(keyword: String, text: String) =
        chunk("zTXt", "$keyword\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + deflate(text.toByteArray(Charsets.ISO_8859_1)))

    private fun iTxtChunk(keyword: String, text: String, compressed: Boolean): ByteArray {
        val body = text.toByteArray(Charsets.UTF_8)
        val header = "$keyword\u0000".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(if (compressed) 1 else 0, 0) + "zh\u0000\u0000".toByteArray()
        return chunk("iTXt", header + if (compressed) deflate(body) else body)
    }

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val typed = type.toByteArray(Charsets.US_ASCII) + data
        val crc = CRC32().apply { update(typed) }.value.toInt()
        return ByteBuffer.allocate(4 + typed.size + 4).putInt(data.size).put(typed).putInt(crc).array()
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater().apply { setInput(data); finish() }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        return out.toByteArray()
    }
}
