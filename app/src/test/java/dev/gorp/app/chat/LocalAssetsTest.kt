package dev.gorp.app.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 运行时不加载远程代码：assets 里的脚本不许从 https:// import 或 fetch，zod 从打包进 assets 的 frame/zod.js 来。 */
class LocalAssetsTest {
    private val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }

    @Test fun noRemoteCodeLoadingInAssets() {
        val remote = Regex("""(?:\bimport\s*\(\s*|\bimport\s[^;'"]*?from\s*|\bimport\s*|\bfetch\s*\(\s*|importScripts\s*\(\s*)['"`]https?://""")
        val hits = assets.walkTopDown().filter { it.isFile && it.extension in setOf("js", "mjs", "html") }
            .flatMap { file -> file.readLines().mapIndexedNotNull { index, line -> if (remote.containsMatchIn(line)) "${file.path}:${index + 1}" else null } }
            .toList()
        assertTrue("assets 里有远程代码加载：$hits", hits.isEmpty())
    }

    @Test fun zodIsBundledWithLicense() {
        val zod = File(assets, "frame/zod.js").readText()
        assertTrue(zod.contains("window.z = load(\"index.cjs\")"))
        assertTrue(File(assets, "frame/zod.LICENSE.txt").readText().startsWith("MIT License"))
    }

    @Test fun layerInlinesLocalZodWhenScriptsUseIt() {
        val helpers = listOf(ScriptLayer.Script("变量结构", "registerMvuSchema(z.object({}))", emptyList()))
        val page = CardFrames.document("", "{}", emptyList(), helpers, layer = "/*layer*/", zod = "window.z={local:true}")
        assertTrue(page.contains("<script>window.z={local:true}</script>"))
        assertTrue(page.indexOf("window.z={local:true}") < page.indexOf("registerMvuSchema"))
        assertFalse(page.contains("jsdelivr"))
    }

    @Test fun layerSkipsZodWhenNoScriptUsesIt() {
        val helpers = listOf(ScriptLayer.Script("普通脚本", "console.log(1)", emptyList()))
        val page = CardFrames.document("", "{}", emptyList(), helpers, layer = "/*layer*/", zod = "window.z={local:true}")
        assertFalse(page.contains("window.z={local:true}"))
    }
}
