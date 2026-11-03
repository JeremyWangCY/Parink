package dev.gorp.app.data.card

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** 用真实卡冒烟：GORP_SAMPLE_CARDS 指向一个放卡文件的目录（递归），未设置时跳过。 */
class SampleCardsTest {
    @Test fun parsesSampleCards() {
        val root = System.getenv("GORP_SAMPLE_CARDS")?.let(::File)
        assumeTrue(root != null && root.isDirectory)
        val files = root!!.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("png", "json", "charx") }.toList()
        assumeTrue(files.isNotEmpty())
        val failures = files.mapNotNull { file ->
            runCatching { CardFiles.read(file.readBytes()) }.fold(
                onSuccess = { println("${file.name}: ${it.card.name} · ${it.card.spec.ifEmpty { "v1" }} · 开场白 ${it.card.openings.size} · 世界书 ${it.card.book?.entries?.size ?: 0}"); null },
                onFailure = { "${file.name}: ${it.message}" },
            )
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
