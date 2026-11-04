package dev.gorp.app.plugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginTest {
    @get:Rule val temp = TemporaryFolder()

    private fun plugin(manifest: String, body: String = "") = "/*@gorp $manifest */\n$body"

    /** 装一个外部插件用的合成插件；id 不能和任何内置插件重名（骰子是内置的 `dice`）。 */
    private val sample = plugin(
        """{"id":"sample","name":"样例","version":"1.0","permissions":["prompt","tools","ui","storage","send"],"hooks":["prompt"],
           "tools":[{"name":"roll","description":"掷骰子","parameters":{"type":"object","properties":{"sides":{"type":"integer"}}}}]}""",
    )

    @Test fun parsesManifest() {
        val manifest = Plugins.parse(sample)
        assertEquals("sample", manifest.id)
        assertEquals(setOf("prompt"), manifest.hooks)
        assertEquals("roll", manifest.tools.single().name)
        assertTrue(manifest.allows(Permission.SEND))
        assertFalse(manifest.allows(Permission.NET))
    }

    @Test fun rejectsBadManifests() {
        fun fails(source: String) = runCatching { Plugins.parse(source) }.isFailure
        assertTrue(fails("console.log(1)"))
        assertTrue(fails(plugin("""{"id":"Bad Id","name":"x"}""")))
        assertTrue(fails(plugin("""{"id":"a","name":"x","permissions":["root"]}""")))
        assertTrue(fails(plugin("""{"id":"a","name":"x","hooks":["prompt"]}""")))
        assertTrue(fails(plugin("""{"id":"a","name":"x","permissions":["net"]}""")))
        assertTrue(fails(plugin("""{"id":"a","name":"x","hosts":["example.com"]}""")))
        assertTrue(fails(plugin("""{"id":"a","name":"x","permissions":["tools"],"tools":[{"name":"web_search","description":"d"}]}""")))
        assertTrue(fails(plugin("""{"id":"a","name":"x","tools":[{"name":"t","description":"d"}]}""")))
    }

    @Test fun checksHosts() {
        val manifest = Plugins.parse(plugin("""{"id":"n","name":"n","permissions":["net"],"hosts":["api.example.com","*.wiki.org","localhost"]}"""))
        assertTrue(Plugins.hostAllowed(manifest, "https://api.example.com/x"))
        assertFalse(Plugins.hostAllowed(manifest, "http://api.example.com/x"))
        assertFalse(Plugins.hostAllowed(manifest, "https://evil.com/?api.example.com"))
        assertTrue(Plugins.hostAllowed(manifest, "https://zh.wiki.org/a"))
        assertFalse(Plugins.hostAllowed(manifest, "https://wiki.org.evil.com/a"))
        assertTrue(Plugins.hostAllowed(manifest, "http://localhost:8000/a"))
        assertFalse(Plugins.hostAllowed(Plugins.parse(sample), "https://api.example.com/x"))
    }

    @Test fun readsPanelAndEffects() {
        val nodes = Plugins.panel(
            Json.parseToJsonElement(
                """[{"type":"text","text":"标题","style":"title"},{"type":"row","children":[{"type":"button","id":"go","label":"掷"},{"type":"unknown"}]},
                   {"type":"input","id":"n","lines":99},{"type":"select","id":"s","options":["a","b"]},"纯文字"]""",
            ),
        )
        assertEquals(PanelNode.Text("标题", "title"), nodes[0])
        assertEquals(PanelNode.Row(listOf(PanelNode.Button("go", "掷"))), nodes[1])
        assertEquals(8, (nodes[2] as PanelNode.Input).lines)
        assertEquals("a", (nodes[3] as PanelNode.Select).value)
        assertEquals(PanelNode.Text("纯文字", "body"), nodes[4])
        val effects = Plugins.effects(Json.parseToJsonElement("""[{"type":"toast","text":"hi"},{"type":"send","text":"go"},{"type":"x","text":"?"}]"""))
        assertEquals(listOf(PluginEffect.Toast("hi"), PluginEffect.Send("go")), effects)
    }

    @Test fun storeInstallsTogglesAndUninstalls() {
        val store = PluginStore(temp.root)
        store.install(sample)
        assertFalse(store.all.value.single().enabled)
        store.setEnabled("sample", true)
        assertEquals(listOf("sample"), store.enabled().map { it.id })
        store.saveStorage("sample", """{"n":1}""")
        assertEquals("""{"n":1}""", PluginStore(temp.root).storage("sample"))
        assertTrue(PluginStore(temp.root).all.value.single().enabled)
        store.install(sample.replace("\"1.0\"", "\"1.1\""))
        assertEquals("1.1", store.all.value.single().manifest.version)
        assertTrue(store.all.value.single().enabled)
        store.uninstall("sample")
        assertTrue(store.all.value.isEmpty())
        assertEquals("{}", store.storage("sample"))
    }

    @Test fun builtinsCannotBeTakenOrDeleted() {
        val store = PluginStore(temp.root, Builtins.ALL)
        store.install(sample)
        assertEquals(Builtins.ALL.map { it.id } + "sample", store.all.value.map { it.manifest.id })
        assertTrue(store.enabled().any { it.id == "script" })
        store.setEnabled("script", false)
        val reopened = PluginStore(temp.root, Builtins.ALL)
        assertFalse(reopened.isEnabled("script"))
        assertTrue(reopened.isEnabled("options"))
        reopened.setEnabled("script", true)
        assertTrue(PluginStore(temp.root, Builtins.ALL).isEnabled("script"))
        assertTrue(runCatching { store.uninstall("options") }.isFailure)
        assertTrue(runCatching { Plugins.parse(plugin("""{"id":"script","name":"x"}""")) }.isFailure)
        // 骰子（`dice`）现在是内置插件，外部插件不能占这个 id。
        assertTrue(runCatching { Plugins.parse(plugin("""{"id":"dice","name":"x"}""")) }.isFailure)
    }

    /** 默认关的内置插件（骰子）和其余内置插件不是一回事：初始关着，打开后记在 enabled.json。 */
    @Test fun defaultOffBuiltinsAreOptIn() {
        val store = PluginStore(temp.root, Builtins.ALL)
        assertEquals(listOf("script", "options", "image"), store.enabled().map { it.id })
        assertFalse(store.isEnabled("dice"))
        assertTrue(store.all.value.any { it.manifest.id == "dice" })
        store.setEnabled("dice", true)
        assertTrue(PluginStore(temp.root, Builtins.ALL).isEnabled("dice"))
        assertFalse("骰子不写进 disabled.json", Builtins.DEFAULT_OFF.any { java.io.File(temp.root, "disabled.json").takeIf { file -> file.exists() }?.readText()?.contains(it) == true })
        // 关回去之后，其余内置插件照样开着。
        store.setEnabled("dice", false)
        val back = PluginStore(temp.root, Builtins.ALL)
        assertFalse(back.isEnabled("dice"))
        assertEquals(listOf("script", "options", "image"), back.enabled().map { it.id })
    }

    /** 用 node 模拟宿主：跑运行时的让出—恢复，答 fetch 请求，看结果、效果和存储。 */
    @Test fun runtimeYieldsAndResumes() {
        assumeTrue(runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val source = """
            gorp.on('panel', async ctx => {
              const a = await gorp.fetch('https://api.example.com/a')
              const [b, c] = await Promise.all([gorp.fetch('https://api.example.com/b'), gorp.ask('hi')])
              gorp.storage.count = (gorp.storage.count || 0) + 1
              gorp.toast('ok')
              gorp.send(ctx.action)
              console.log('done', a.status)
              return [{ type: 'text', text: (await a.text()) + (await b.json()).v + c }]
            })
            gorp.tool('roll', args => { throw new Error('坏了 ' + args.sides) })
        """
        val script = """
            const vm = require('vm'), fs = require('fs')
            const context = vm.createContext({ JSON, Promise, Error, TypeError, String, Object, Map })
            vm.runInContext(fs.readFileSync('src/main/assets/plugin/runtime.js', 'utf8'), context)
            vm.runInContext(${JsonPrimitive(source)}, context)
            ;(async () => {
              const rounds = []
              let step = JSON.parse(await context.__gorpStart('panel', JSON.stringify({ action: 'go' }), '{"count":2}'))
              while (!step.done) {
                rounds.push(step.requests.map(r => r.kind + ':' + (r.url || r.messages[0].content)))
                const answers = step.requests.map(r => r.kind === 'ask' ? { id: r.id, value: '!' } : { id: r.id, value: { status: 200, body: r.url.endsWith('a') ? 'A' : '{"v":"B"}' } })
                step = JSON.parse(await context.__gorpResume(JSON.stringify(answers)))
              }
              const failed = JSON.parse(await context.__gorpStart('tool:roll', JSON.stringify({ args: { sides: 6 }, ctx: {} }), '{}'))
              const missing = JSON.parse(await context.__gorpStart('reply', '{}', '{}'))
              console.log(JSON.stringify({ rounds, step, failed, missing }))
            })()
        """
        val file = temp.newFile("run.js").apply { writeText(script) }
        val process = ProcessBuilder("node", file.absolutePath).directory(java.io.File(".")).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        assertEquals(out, 0, process.waitFor())
        val json = Json.parseToJsonElement(out.trim().lines().last()).jsonObject
        assertEquals("""[["fetch:https://api.example.com/a"],["fetch:https://api.example.com/b","ask:hi"]]""", json["rounds"].toString())
        val step = json["step"]!!.jsonObject
        assertEquals("AB!", step["result"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(3, step["storage"]!!.jsonObject["count"]!!.jsonPrimitive.content.toInt())
        assertEquals(listOf(PluginEffect.Toast("ok"), PluginEffect.Send("go")), Plugins.effects(step["effects"]))
        assertEquals("done 200", step["logs"]!!.jsonArray[0].jsonPrimitive.content)
        val failed = json["failed"] as JsonObject
        assertEquals("false", failed["ok"].toString())
        assertEquals("坏了 6", failed["error"]!!.jsonPrimitive.content)
        assertEquals("true", json["missing"]!!.jsonObject["done"].toString())
    }
}
