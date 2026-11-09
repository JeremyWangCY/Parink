package dev.gorp.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 整库备份：往返、版本过高被拒、中途失败回滚、路径穿越被拒。全是合成数据。 */
class BackupTest {
    @get:Rule val temp = TemporaryFolder()

    /** 合成的 SQLite 库文件：文件头 + user_version + 一段内容。 */
    private fun sqlite(version: Int, payload: String): ByteArray {
        val head = ByteArray(100)
        "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(head)
        ByteBuffer.wrap(head, 60, 4).putInt(version)
        return head + payload.toByteArray()
    }

    private fun device(name: String, dbVersion: Int, tag: String): Backup.Layout {
        val root = temp.newFolder(name)
        val layout = Backup.Layout(File(root, "files"), File(root, "databases/gorp.db"), File(root, "shared_prefs"), File(root, "cache"))
        fun put(file: File, bytes: ByteArray) { file.parentFile.mkdirs(); file.writeBytes(bytes) }
        put(File(layout.files, "cards/$tag.json"), """{"name":"$tag 的卡"}""".toByteArray())
        put(File(layout.files, "illustrations/chat-$tag/1.png"), ByteArray(64 * 1024) { (it % 251).toByte() })
        put(File(layout.files, "crash/crash-1.txt"), "$tag 的崩溃记录".toByteArray())
        put(layout.db, sqlite(dbVersion, "rows of $tag"))
        put(File(layout.db.path + "-wal"), "wal of $tag".toByteArray())
        put(File(layout.prefs, "model.xml"), """<map><string name="services">[{&quot;apiKey&quot;:&quot;sk-synthetic-$tag&quot;}]</string></map>""".toByteArray())
        put(File(layout.prefs, "appearance.xml"), "<map><string name=\"mode\">$tag</string></map>".toByteArray())
        return layout
    }

    private fun backupOf(layout: Backup.Layout, dbVersion: Int): ByteArray =
        ByteArrayOutputStream().also { Backup.write(layout, dbVersion, it, now = 1L) }.toByteArray()

    private fun entries(zip: ByteArray): Map<String, ByteArray> = ZipInputStream(ByteArrayInputStream(zip)).use { input ->
        generateSequence { input.nextEntry }.associate { it.name to input.readBytes() }
    }

    private fun snapshot(layout: Backup.Layout): Map<String, String> {
        val root = layout.files.parentFile
        return root.walkTopDown().filter { it.isFile && !it.path.startsWith(layout.cache.path) }
            .associate { it.relativeTo(root).invariantSeparatorsPath to it.readBytes().contentHashCode().toString() }
    }

    @Test fun roundTrip() {
        val source = device("a", 2, "a")
        val zip = backupOf(source, 2)
        val names = entries(zip)
        assertTrue("gorp-backup.json" in names)
        assertTrue("files/cards/a.json" in names)
        assertFalse("崩溃记录是本机的，不进备份", names.keys.any { it.startsWith("files/crash/") })
        assertFalse("Key 不进备份", String(names.getValue("shared_prefs/model.xml")).contains("sk-synthetic"))
        assertEquals(Backup.Marker(2, 2), Backup.marker(String(names.getValue("gorp-backup.json"))))

        val target = device("b", 2, "b")
        File(target.prefs, "model.xml").delete() // 本机没有模型设置：用备份里的（Key 已清空）
        val staging = Backup.unpack(ByteArrayInputStream(zip), target.cache, localDbVersion = 2)
        Backup.install(staging, target)

        assertEquals(String(File(source.files, "cards/a.json").readBytes()), File(target.files, "cards/a.json").readText())
        assertFalse(File(target.files, "cards/b.json").exists())
        assertArrayEquals(File(source.files, "illustrations/chat-a/1.png").readBytes(), File(target.files, "illustrations/chat-a/1.png").readBytes())
        assertEquals("本机的崩溃记录留着", "b 的崩溃记录", File(target.files, "crash/crash-1.txt").readText())
        assertArrayEquals(source.db.readBytes(), target.db.readBytes())
        assertFalse("旧的 WAL 清掉了", File(target.db.path + "-wal").exists())
        assertTrue(File(target.prefs, "appearance.xml").readText().contains(">a<"))
        assertFalse(File(target.prefs, "model.xml").readText().contains("sk-synthetic"))
        assertFalse("暂存和回滚目录用完删掉", File(target.cache, "restore").exists() || File(target.cache, "rollback").exists())
    }

    @Test fun localModelSettingsAreKept() {
        val zip = backupOf(device("a", 2, "a"), 2)
        val target = device("b", 2, "b")
        Backup.install(Backup.unpack(ByteArrayInputStream(zip), target.cache, 2), target)
        assertTrue(File(target.prefs, "model.xml").readText().contains("sk-synthetic-b"))
    }

    @Test fun newerBackupIsRefused() {
        val zip = backupOf(device("a", 3, "a"), 3)
        val target = device("b", 2, "b")
        val before = snapshot(target)
        val error = assertThrows(IOException::class.java) { Backup.unpack(ByteArrayInputStream(zip), target.cache, localDbVersion = 2) }
        assertTrue(error.message!!.contains("请先升级"))
        assertFalse(File(target.cache, "restore").exists())
        assertEquals(before, snapshot(target))
    }

    @Test fun oldBackupWithoutDbVersionUsesFileHeader() {
        assertEquals(Backup.Marker(1, null), Backup.marker("""{"version":1,"at":5}"""))
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("gorp-backup.json")); z.write("""{"version":1,"at":5}""".toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("databases/gorp.db")); z.write(sqlite(3, "x")); z.closeEntry()
            }
        }.toByteArray()
        val cache = temp.newFolder("cache")
        assertThrows(IOException::class.java) { Backup.unpack(ByteArrayInputStream(zip), cache, 2) }
        assertTrue(File(Backup.unpack(ByteArrayInputStream(zip), cache, 3), "databases/gorp.db").exists())
        val plain = temp.newFile("plain.db").apply { writeText("not sqlite") }
        assertNull(Backup.sqliteVersion(plain))
    }

    @Test fun failureMidwayRollsBack() {
        val zip = backupOf(device("a", 2, "a"), 2)
        for (failAt in listOf("move", "files", "db", "prefs", "done")) {
            val target = device("b-$failAt", 2, "b")
            val before = snapshot(target)
            val staging = Backup.unpack(ByteArrayInputStream(zip), target.cache, 2)
            val error = assertThrows(IOException::class.java) {
                Backup.install(staging, target) { step -> if (step == failAt) throw IOException("磁盘满了（合成）") }
            }
            assertTrue(error.message!!.contains("已退回原来的数据"))
            assertEquals("在 $failAt 失败后应原样退回", before, snapshot(target))
            assertFalse(File(target.cache, "rollback").exists())
        }
    }

    @Test fun pathTraversalIsRefused() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("gorp-backup.json")); z.write("{}".toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("../../evil.txt")); z.write("x".toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        val cache = temp.newFolder("cache2")
        val error = assertThrows(IOException::class.java) { Backup.unpack(ByteArrayInputStream(zip), cache, 2) }
        assertTrue(error.message!!.contains("跑出目录"))
        assertFalse(File(cache.parentFile, "evil.txt").exists())
        assertFalse(File(cache, "restore").exists())
    }

    @Test fun notABackupIsRefused() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("hello.txt")); z.write("hi".toByteArray()); z.closeEntry() }
        }.toByteArray()
        val error = assertThrows(IOException::class.java) { Backup.unpack(ByteArrayInputStream(zip), temp.newFolder("cache3"), 2) }
        assertTrue(error.message!!.contains("不是 GoRP 的备份"))
    }

    /** 传到一半断掉：报中文「不完整」，不是 `unexpected end of stream`。 */
    @Test fun truncatedBackupIsRefusedInChinese() {
        val full = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("gorp-backup.json")); z.write("""{"version":2,"dbVersion":2}""".toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("databases/gorp.db")); z.write(sqlite(2, "x".repeat(4096))); z.closeEntry()
            }
        }.toByteArray()
        val cut = full.copyOf(full.size / 2)
        val cache = temp.newFolder("cache4")
        val error = assertThrows(IOException::class.java) { Backup.unpack(ByteArrayInputStream(cut), cache, 2) }
        assertTrue(error.message!!.contains("不完整"))
        assertFalse(File(cache, "restore").exists())
    }
}
