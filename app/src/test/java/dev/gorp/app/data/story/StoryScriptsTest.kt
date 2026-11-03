package dev.gorp.app.data.story

import dev.gorp.app.chat.Stages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class StoryScriptsTest {
    private val text = (1..40).joinToString("\n") { "第${it}段" + "字".repeat(80) }

    @Test
    fun chunksStartAtParagraphs() {
        val starts = StoryScripts.chunks(text, 500)
        assertEquals(0, starts.first())
        assertTrue(starts.size > 4)
        starts.drop(1).forEach { assertEquals('\n', text[it - 1]) }
        assertEquals(starts, starts.sorted().distinct())
    }

    @Test
    fun excerptCoversTwoSteps() {
        val excerpt = StoryScripts.excerpt(text, 0, 300)
        assertTrue(excerpt.startsWith("第1段"))
        assertTrue(excerpt.length in 600..1000)
        assertEquals("", StoryScripts.excerpt(text, text.length, 300))
    }

    @Test
    fun decodeFallsBackToGbk() {
        val novel = "第一章\r\n少年走进了城门。"
        assertEquals(novel, StoryScripts.decode(novel.toByteArray(charset("GB18030"))))
        assertEquals(novel, StoryScripts.decode(("﻿" + novel).toByteArray()))
        assertEquals("第一章\n少年走进了城门。", StoryScripts.normalize(novel))
    }

    @Test
    fun epubFollowsSpine() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, content: String) { zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()); zip.closeEntry() }
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""")
            put("OEBPS/content.opf", """<package><manifest><item id="a" href="a.xhtml"/><item id="b" href="b%20two.xhtml"/></manifest><spine><itemref idref="b"/><itemref idref="a"/></spine></package>""")
            put("OEBPS/a.xhtml", "<html><head><title>x</title></head><body><p>后来&amp;结局</p></body></html>")
            put("OEBPS/b two.xhtml", "<html><body><h1>开头</h1><p>第一句<br/>第二句</p></body></html>")
        }
        assertEquals("开头\n第一句\n第二句\n\n后来&结局", StoryScripts.epub(out.toByteArray()))
    }

    @Test
    fun importKeepsNamesUnique() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        val store = StoryScripts(root)
        assertEquals("书", store.import("书.txt", "a"))
        assertEquals("书 2", store.import("书.epub", "b"))
        assertEquals(listOf("书", "书 2"), store.names.value)
        store.delete("书")
        assertNull(store.text("书"))
        root.deleteRecursively()
    }

    @Test
    fun skillsPromptAndDistill() {
        val skills = listOf(WritingSkills.Skill("白描", "打斗场面", "短句。"))
        assertTrue(Stages.skills(skills, true)!!.contains("- 白描：打斗场面"))
        assertTrue(!Stages.skills(skills, true)!!.contains("短句。"))
        assertTrue(Stages.skills(skills, false)!!.contains("短句。"))
        assertNull(Stages.skills(emptyList(), false))
        val skill = Stages.distilled("""```json
{"name":"冷峻","description":"动作戏","body":"多用动词。"}
```""")
        assertEquals(WritingSkills.Skill("冷峻", "动作戏", "多用动词。"), skill)
    }
}
