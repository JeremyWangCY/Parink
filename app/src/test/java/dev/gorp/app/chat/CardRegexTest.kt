package dev.gorp.app.chat

import dev.gorp.app.chat.CardRegex.Segment
import dev.gorp.app.data.card.CharacterCard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class CardRegexTest {
    // 和 dsh 的 MVU 卡模板同一组正则：显示时把占位换成面板，发给模型时删掉占位。
    private val card = CharacterCard.from(
        Json.parseToJsonElement(
            """{"spec":"chara_card_v2","data":{"name":"艾拉","extensions":{"regex_scripts":[
              {"scriptName":"状态视图","findRegex":"/<mvu-status\\s*\\/>/g","replaceString":"```html\n<div>{{char}}的状态</div>\n```","placement":[2],"markdownOnly":true,"promptOnly":false},
              {"scriptName":"隐藏入口","findRegex":"/\\n*<mvu-status\\s*\\/>/g","replaceString":"","placement":[2],"markdownOnly":false,"promptOnly":true},
              {"scriptName":"两边","findRegex":"/【(.+?)】/g","replaceString":"「$1」","trimStrings":["!"],"placement":[1,2]},
              {"scriptName":"只替换一次","findRegex":"/喵/","replaceString":"汪","placement":[2]},
              {"scriptName":"深度","findRegex":"旧","replaceString":"新","placement":[2],"minDepth":1},
              {"scriptName":"停用","findRegex":"艾拉","replaceString":"x","placement":[2],"disabled":true}
            ]}}}""",
        ).jsonObject,
    )
    private val scripts = CardRegex.scripts(card)
    private val macros = Macros("小明", "艾拉")

    @Test fun displayAndPromptSides() {
        val text = "【你好!】喵喵旧\n\n<mvu-status/>"
        assertEquals(5, scripts.size)
        assertEquals("「你好」汪喵旧\n\n```html\n<div>艾拉的状态</div>\n```", CardRegex.apply(text, scripts, user = false, depth = 0, display = true, macros))
        assertEquals("「你好」汪喵新", CardRegex.apply(text, scripts, user = false, depth = 1, display = false, macros))
        assertEquals("「你好」<mvu-status/>", CardRegex.apply("【你好】<mvu-status/>", scripts, user = true, depth = 0, display = true, macros))
    }

    // JVM 能编译的写法 Android 的 ICU 未必能（真机上 \{\{match}} 直接抛错），这里按 ICU 的规矩检查转换结果。
    @Test fun translatesJsPatternsForIcu() {
        assertEquals("\\{\\{user\\}\\}", CardRegex.jsPattern("{{user}}"))
        assertEquals("a{2,3}b{2}\\{x\\}", CardRegex.jsPattern("a{2,3}b{2}{x}"))
        assertEquals("[\\s\\S]*?(?!)[a\\[b\\&]\\}", CardRegex.jsPattern("[^]*?[][a[b&]\\}"))
        assertEquals("[^\\]}]", CardRegex.jsPattern("[^\\]}]"))
        val (regex, global) = CardRegex.compile("/\\{\\{(\\w+)}}/g")!!
        assertTrue(global)
        assertEquals("<user>", regex.replace("{{user}}", "<$1>"))
    }

    @Test fun findsRequiredLiterals() {
        assertEquals(listOf("</konatan_planning~>"), CardRegex.requiredLiterals("""([\s\S]*)<\/konatan_planning~>"""))
        assertEquals(
            listOf("</disclaimer>", "```start", "</think"),
            CardRegex.requiredLiterals("""(<disclaimer>.*?</disclaimer>)|```start|(.*?</think(ing)?>(\n)?)"""),
        )
        assertEquals(listOf("abc", "xyz"), CardRegex.requiredLiterals("(?:abc|xyz)"))
        assertEquals(listOf("hel"), CardRegex.requiredLiterals("""hel+o?\d"""))
        assertEquals(listOf("<tag"), CardRegex.requiredLiterals("""\u4e00\x41<tag"""))
        assertEquals(null, CardRegex.requiredLiterals("abc|de"))
        assertEquals(null, CardRegex.requiredLiterals("[a-z]+"))
        assertEquals(null, CardRegex.requiredLiterals("(abc"))
    }

    // 预判只是提前收工，结果要和整段替换一模一样。
    @Test fun prefilterKeepsResults() {
        val text = "<think>想</think>\n正文<danmu>弹</danmu>尾<DANMU>大</DANMU>" + "字".repeat(50)
        val cases = listOf(
            """/(<danmu>.*?</danmu>)|(.*?</think(ing)?>(\n)?)/gs""",
            """/<danmu>.*?<\/danmu>/gi""",
            """/<danmu>.*?<\/danmu>/""",
            "/x*/g",
            "/字字字/g",
        )
        cases.forEach { find ->
            val script = CardRegex.Script("t", find, "#", emptyList(), setOf(2), markdownOnly = false, promptOnly = false, minDepth = null, maxDepth = null)
            val (regex, global) = CardRegex.compile(find)!!
            val expected = if (global) regex.replace(text, "#") else regex.replaceFirst(text, "#")
            assertEquals(find, expected, CardRegex.apply(text, listOf(script), user = false, depth = 0, display = true, null))
        }
    }

    @Test fun splitsHtmlSegments() {
        val segments = CardRegex.segments("正文一\n\n```html\n<div>面板</div>\n```\n正文二\n```js\nconsole.log(1)\n```\n```\n<body><p>文档</p></body>\n```")
        assertEquals(
            listOf(
                Segment.Text("正文一"),
                Segment.Html("<div>面板</div>\n"),
                Segment.Text("正文二\n```js\nconsole.log(1)\n```"),
                Segment.Html("<body><p>文档</p></body>\n"),
            ),
            segments,
        )
        assertEquals(listOf(Segment.Text("只有正文")), CardRegex.segments("只有正文"))
        assertEquals(
            listOf(
                Segment.Text("前文"),
                Segment.Html("<div class=\"log\">\n<div>\n\n内容\n</div>\n</div>\n\n<style>\n.log{}\n</style>\n"),
                Segment.Text("后文 <b>粗</b>"),
            ),
            CardRegex.segments("前文\n<div class=\"log\">\n<div>\n\n内容\n</div>\n</div>\n\n<style>\n.log{}\n</style>\n后文 <b>粗</b>"),
        )
        assertEquals(listOf(Segment.Html("<html><body>x</body></html>")), CardRegex.segments("<html><body>x</body></html>"))
        // 正则把 <details> 的开头吃掉后，会剩一行孤零零的 </details>；它是块级闭合标签，不该显示成字面量。
        assertEquals(
            listOf(Segment.Text("正文一\n\n正文二")),
            CardRegex.segments("正文一\n</details>\n\n正文二"),
        )
        // 卡多以 CRLF 存：每行末尾带 \r，一样要认成落单的闭合标签。
        assertEquals(
            listOf(Segment.Text("正文一\n\n正文二")),
            CardRegex.segments("正文一\r\n</details>\r\n\r\n正文二\r\n"),
        )
        // 同一行先闭合 <style> 再开 <div><details>，要一直收到两层都闭合。
        assertEquals(
            listOf(Segment.Html("<style>.w{}</style><div class=\"w\"><details>\n吐槽\n\n第二段\n</details></div>\n"), Segment.Text("尾")),
            CardRegex.segments("<style>.w{}</style><div class=\"w\"><details>\n吐槽\n\n第二段\n</details></div>\n尾"),
        )
        // 注释整段藏掉，自定义标签只留内容，行内标签和代码块不动。
        assertEquals(
            listOf(Segment.Text("正文 <b>粗</b>\n\n吐槽内容\n```\n<tag>\n```")),
            CardRegex.segments("正文 <b>粗</b>\n<!-- 页脚\n<danmu>\n弹幕\n</danmu>\n页脚结束 -->\n<tucao>\n吐槽内容\n</tucao>\n```\n<tag>\n```"),
        )
        // 面板后面另起几行的脚本并进同一个页面，脚本里的 <div 字符串不影响收尾。
        assertEquals(
            listOf(Segment.Html("<details><summary>备忘</summary>\n内容\n</details>\n\n<script>\nif (a) {\n  x = '<div>';\n}\n</script>\n"), Segment.Text("尾")),
            CardRegex.segments("<details><summary>备忘</summary>\n内容\n</details>\n\n<script>\nif (a) {\n  x = '<div>';\n}\n</script>\n尾"),
        )
    }

    @Test fun buildsFrameDocument() {
        val scripts = listOf("var a = '</script>'")
        val full = CardFrames.document("<!doctype html><html><head><title>t</title></head><body>x</body></html>", "{}", scripts)
        assertTrue(full.startsWith("<!doctype html><html><head><meta charset"))
        assertTrue(full.contains("<script>var a = '<\\/script>'</script><title>t</title>"))
        val bare = CardFrames.document("<div>x</div>", "{\"a\":\"</script>\"}", emptyList())
        assertTrue(bare.contains("window.__gorp={\"a\":\"<\\/script>\"};"))
        assertTrue(bare.endsWith("<body><div>x</div></body></html>"))
    }

    @Test fun frameRuntimeReadsChatAndVariables() {
        assumeTrue(runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val stat = buildJsonObject { put("stat_data", buildJsonObject { put("体力", 50) }) }
        val data = CardFrames.data(
            listOf(
                CardFrames.FrameMessage("assistant", "艾拉", "开场", buildJsonObject { put("stat_data", buildJsonObject { put("体力", 62) }) }),
                CardFrames.FrameMessage("user", "小明", "走", null),
                CardFrames.FrameMessage("assistant", "艾拉", "回复", stat),
            ),
            buildJsonObject { put("聊天", 1) }, JsonObject(emptyMap()), "小明", "艾拉", "c1",
        )
        val script = """
            const vm = require('vm'), fs = require('fs')
            const posts = []
            const window = { __gorp: ${CardFrames.forMessage(data, 1)}, GoRPHost: { postMessage: m => posts.push(JSON.parse(m)) }, addEventListener() {} }
            window.window = window
            const context = vm.createContext(Object.assign(window, { document: { addEventListener() {}, body: null }, console, setTimeout }))
            vm.runInContext(fs.readFileSync('src/main/assets/template/lodash.min.js', 'utf8'), context)
            vm.runInContext(fs.readFileSync('src/main/assets/frame/helper.js', 'utf8'), context)
            const out = vm.runInContext(`(async () => {
              const mvu = await waitGlobalInitialized('Mvu')
              const updates = []
              eventOn(Mvu.events.VARIABLE_UPDATE_ENDED, d => updates.push(d.stat_data.体力))
              const result = {
                latest: mvu.getMvuData({ type: 'message', message_id: 'latest' }).stat_data.体力,
                user: getVariables({ type: 'message', message_id: 1 }).stat_data.体力,
                chat: getVariables({ type: 'chat' }).聊天,
                range: getChatMessages('0-2', { role: 'assistant' }).map(m => m.message_id + ':' + m.message),
                current: getCurrentMessageId(),
                described: Mvu.getMvuVariable({ stat_data: { 心情: ['好', '说明'] } }, '心情'),
              }
              await triggerSlash('/send 你好|/trigger')
              insertOrAssignVariables({ 聊天: 1 }, { type: 'chat' })
              mvu.replaceMvuData({ stat_data: { 体力: 1 } }, { type: 'message', message_id: 'latest' })
              const next = JSON.parse(JSON.stringify(window.__gorp)); next.messages[2].data.stat_data.体力 = 40
              __gorpUpdate(next)
              await new Promise(r => setTimeout(r, 0))
              result.updates = updates
              return result
            })()`, context)
            out.then(r => console.log(JSON.stringify({ r, posts })))
        """.trimIndent()
        val file = File.createTempFile("frame", ".js").apply { writeText(script) }
        val process = ProcessBuilder("node", file.absolutePath).start()
        val out = process.inputStream.bufferedReader().readText()
        val err = process.errorStream.bufferedReader().readText()
        process.waitFor(30, TimeUnit.SECONDS)
        file.delete()
        assertEquals(err, 0, process.exitValue())
        assertEquals(
            """{"r":{"latest":50,"user":62,"chat":1,"range":["0:开场","2:回复"],"current":1,"described":"好","updates":[40]},"posts":[{"type":"send","text":"你好","trigger":true},""" +
                """{"type":"call","id":1,"method":"replaceVariables","args":{"type":"message","message_id":2,"value":{"stat_data":{"体力":1}}}}]}""",
            out.trim(),
        )
    }

    /**
     * 状态栏正则把占位换成 ```html 包着的整页（合成的同款结构，CRLF、深缩进）。模型把占位和别的字写在同一行时，
     * 围栏不在行首，整页 HTML 曾被当成正文：截图里显示出 `<span>下次事件</span> 计算中...`。
     */
    @Test fun fencedPanelOnTheSameLineAsTextStillRendersAsHtml() {
        val panel = listOf(
            "```html", "<!DOCTYPE html>", "<html lang=\"zh-CN\">", "<head>", "  <style>", "    body { margin: 0; }", "  </style>", "</head>", "<body>",
            "  <div class=\"shell\">", "      <div class=\"drawer\">", "          <div class=\"cal-event-header\">",
            "                  <span>下次事件</span>", "                  <div id=\"cal-event-badge\">计算中...</div>",
            "          </div>", "      </div>", "  </div>", "</body>", "</html>", "```",
        ).joinToString("\r\n")
        val script = CardRegex.Script("状态栏", "<StatusPlaceHolderImpl/>", panel, emptyList(), setOf(2), markdownOnly = true, promptOnly = false, minDepth = null, maxDepth = null)
        for (reply in listOf("她把糖推过来。<StatusPlaceHolderImpl/>", "<StatusPlaceHolderImpl/>（后记）", "前文\n<StatusPlaceHolderImpl/>\n后文")) {
            val shown = CardRegex.apply(reply, listOf(script), user = false, depth = 0, display = true)
            val segments = CardRegex.segments(shown)
            val html = segments.filterIsInstance<Segment.Html>()
            assertEquals(reply, 1, html.size)
            assertTrue(reply, "<span>下次事件</span>" in html.single().html)
            val text = segments.filterIsInstance<Segment.Text>().joinToString("\n") { it.text }
            assertTrue("$reply → $text", "<span>" !in text && "计算中" !in text && "```" !in text)
        }
        // 发给模型的不动：补换行只为显示。
        assertEquals("a<StatusPlaceHolderImpl/>b", CardRegex.apply("a<StatusPlaceHolderImpl/>b", listOf(script.copy(markdownOnly = false)), user = false, depth = 0, display = false).replace(panel, "<StatusPlaceHolderImpl/>"))
    }

    /** 显示侧只有一条链：卡正则先跑，没被处理的协议块再删。工作台预览、兜底、搜索都从这里走，别再各自拼顺序。 */
    @Test fun shownRunsDisplayScriptsBeforeStrippingProtocols() {
        val script = CardRegex.Script(
            "状态栏", "<StatusPlaceHolderImpl/>", "```html\n<div>状态栏</div>\n```",
            emptyList(), setOf(2), markdownOnly = true, promptOnly = false, minDepth = null, maxDepth = null,
        )
        val raw = "她把糖推过来。<StatusPlaceHolderImpl/>"
        // 先 strip 再 apply 的话占位已经没了，工作台预览和验收会假通过；先 apply 才能看到面板。
        val shown = CardRegex.shown(raw, listOf(script))
        assertTrue("显示正则没跑到：$shown", "<div>状态栏</div>" in shown)
        assertEquals("正则还没跑到的兜底路径只删协议块", "她把糖推过来。", CardRegex.shown(raw))
        val visible = FloorSearch.visible(raw)
        assertFalse("协议块不该进搜索索引：$visible", "StatusPlaceHolderImpl" in visible)
        assertTrue("索引里得留下正文：$visible", "她把糖推过来" in visible)
    }
}
