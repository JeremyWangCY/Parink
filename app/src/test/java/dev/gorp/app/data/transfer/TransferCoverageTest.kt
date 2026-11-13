package dev.gorp.app.data.transfer

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 覆盖盘点的守卫：源码里每一个持久化位置（files/ 下的目录或文件、SharedPreferences 文件名）
 * 都必须归入某个导出类别，或者明确写在「本机自己的、不导出」的名单里。新加了存储位置却忘了登记，这里就不过，
 * 免得导出导入悄悄漏掉一块。数据库只有三张表，在 [TransferCoverageTest.databaseTablesAreAllExported] 里对。
 */
class TransferCoverageTest {
    private val root: File = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    private val sources: List<Pair<String, String>> = root.walkTopDown()
        .filter { it.isFile && it.extension == "kt" && !it.invariantSeparatorsPath.contains("/data/transfer/") }
        .map { it.invariantSeparatorsPath.substringAfter("dev/gorp/app/") to it.readText() }
        .toList()

    private val claimedFiles: Set<String> =
        Transfer.PARTS.values.flatten().filterIsInstance<Part.Files>().map { it.root.substringBefore('/') }.toSet() + Transfer.EXCLUDED_FILES

    private val claimedPrefs: Set<String> =
        Transfer.PARTS.values.flatten().filterIsInstance<Part.Prefs>().map { it.name.removeSuffix(".xml") }.toSet() +
            Transfer.EXCLUDED_PREFS + Transfer.PREFS_VIA_PORT

    @Test fun everyFilesRootIsClaimedByACategoryOrExcluded() {
        val pattern = Regex("""File\(\s*(?:[A-Za-z]+\.)?(?:filesDir|files)\s*,\s*"([^"/]+)""")
        val found = sources.flatMap { (file, text) -> pattern.findAll(text).map { it.groupValues[1] to file }.toList() }
        val missing = found.filter { it.first !in claimedFiles }
        assertTrue("这些 files/ 下的位置没归入任何导出类别（也没列为本机专用）：$missing", missing.isEmpty())
        assertTrue("扫描没找到任何位置，正则可能失效", found.size > 10)
    }

    @Test fun everySharedPreferencesFileIsClaimedOrExcluded() {
        val pattern = Regex("""getSharedPreferences\(\s*"([^"]+)"""")
        val found = sources.flatMap { (file, text) -> pattern.findAll(text).map { it.groupValues[1] to file }.toList() }
        val missing = found.filter { it.first !in claimedPrefs }
        assertTrue("这些设置文件没归入任何导出类别（也没列为本机专用）：$missing", missing.isEmpty())
        assertTrue("扫描没找到任何设置文件，正则可能失效", found.size >= 5)
    }

    @Test fun databaseTablesAreAllExported() {
        val entities = Regex("""@Entity\(\s*(?:[^)]*?)tableName\s*=\s*"([^"]+)"""", RegexOption.DOT_MATCHES_ALL)
        val tables = sources.flatMap { (_, text) -> entities.findAll(text).map { it.groupValues[1] }.toList() }.toSet()
        val exported = Transfer.PARTS.values.flatten().filterIsInstance<Part.Rows>().map { it.table }.toSet()
        assertTrue("数据库表没导出：${tables - exported}", exported.containsAll(tables))
        assertTrue(tables.containsAll(setOf("cards", "chats", "messages")))
    }

    @Test fun excludedThingsAreReallyLocalOnly() {
        // 崩溃记录和输入草稿哪个类别都不带。
        val all = Transfer.PARTS.values.flatten()
        assertTrue(all.filterIsInstance<Part.Files>().none { it.root.substringBefore('/') in Transfer.EXCLUDED_FILES })
        assertTrue(all.filterIsInstance<Part.Prefs>().none { it.name.removeSuffix(".xml") in Transfer.EXCLUDED_PREFS })
    }
}
