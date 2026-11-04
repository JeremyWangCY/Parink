package dev.gorp.app.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 卡片脚本看到的 `window.AcuDice`：用 node 跑真实的 helper.js + acu-dice.js，假装宿主在另一头答话。
 * 检查的是：页面只转发不自己掷骰、事件只发给订阅者、没实现的接口不会让卡脚本崩。
 */
class DiceBridgeTest {
    @get:Rule val temp = TemporaryFolder()

    /** 页面脚本所在目录：从当前目录往上找（Gradle 在 app/ 里跑，命令行可能在仓库根）。 */
    private fun frameDir(): java.io.File {
        var dir: java.io.File? = java.io.File(".").absoluteFile
        while (dir != null) {
            java.io.File(dir, "app/src/main/assets/frame").takeIf { it.isDirectory }?.let { return it }
            java.io.File(dir, "src/main/assets/frame").takeIf { it.isDirectory }?.let { return it }
            dir = dir.parentFile
        }
        throw IllegalStateException("找不到 assets/frame 目录")
    }

    private val harness = """
        const vm = require('vm'), fs = require('fs')
        const calls = []
        const sandbox = {
          console, JSON, Promise, Object, Array, String, Number, Boolean, Error, Math, Date, RegExp, Map, Set, Symbol,
          setTimeout, clearTimeout, setInterval: () => 0, clearInterval: () => {},
          addEventListener: () => {}, removeEventListener: () => {},
          document: { addEventListener: () => {}, body: null, documentElement: null, createElement: () => ({ style: {}, append: () => {} }) },
          navigator: {},
        }
        sandbox.window = sandbox
        const context = vm.createContext(sandbox)
        // 宿主桥：收到 call 就记下来，再按方法名回一个假的宿主结果。
        context.GoRPHost = {
          postMessage: (text) => {
            const message = JSON.parse(text)
            if (message.type !== 'call') return
            calls.push(message)
            let value = null
            if (message.method === 'AcuDice.info') value = { version: '1.3.0', characters: ['艾拉'], mvu: true }
            else if (message.method === 'AcuDice.roll') value = { total: 999, formula: message.args.formula, breakdown: '宿主', rawDice: [], keptDice: [], tags: [] }
            else if (message.method === 'AcuDice.check') value = { success: true, roll: 12, total: 12, target: message.args.targetValue || 0, margin: 1, criticalSuccess: false, criticalFailure: false, message: '成功', outcomeText: '成功', outcomeId: 'regular', diceType: '1d100', rule: 'coc', attribute: message.args.attribute || '', attrName: '侦查', timestamp: 1 }
            else if (message.method === 'AcuDice.getAttributeValue') value = 65
            context.__gorpReply(message.id, true, value)
          },
        }
        const frame = process.argv[2]
        vm.runInContext(fs.readFileSync(frame + '/helper.js', 'utf8'), context)
        vm.runInContext(fs.readFileSync(frame + '/acu-dice.js', 'utf8'), context)
        ;(async () => {
          const api = context.AcuDice
          const out = {}
          out.version = api.version
          out.hasGacha = typeof api.gacha === 'object' && api.gacha !== null
          out.hasProfiles = typeof api.profiles === 'object' && api.profiles !== null
          out.onReady = await new Promise(resolve => api.onReady(() => resolve('ready')))

          const rolled = await api.roll('2d6+3')
          out.rollTotal = rolled.total
          out.rollFormula = rolled.formula
          out.rollMethod = calls.find(c => c.method === 'AcuDice.roll').method
          out.rollArgs = calls.find(c => c.method === 'AcuDice.roll').args

          // 订阅之后收到一次，取消订阅之后不再收。
          const events = []
          const handler = result => events.push(result.roll)
          api.on('check', handler)
          await api.check({ attribute: '侦查', targetValue: 70 })
          api.off('check', handler)
          await api.check({ attribute: '侦查', targetValue: 70 })
          out.checkEvents = events

          out.attr = await api.getAttributeValue('艾拉', '敏捷')
          // 非目标：gacha / profiles / presets 都在，调用得到"未支持"，不抛。
          out.gacha = await api.gacha.tenDraw()
          out.gachaTwice = (await api.gacha.singleDraw()).supported
          out.profilesList = await api.profiles.list()
          out.profilesApply = (await api.profiles.apply('x')).supported
          out.presets = api.listPresets()
          out.presetSummary = api.getPresetSummary('x')
          out.activePreset = api.getActivePresetId()
          console.log(JSON.stringify(out))
        })().catch(error => { console.log(JSON.stringify({ error: String((error && error.stack) || error) })) })
    """

    @Test fun bridgeForwardsToTheHostAndNeverRollsItself() {
        assumeTrue(runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val file = temp.newFile("bridge.js").apply { writeText(harness) }
        val process = ProcessBuilder("node", file.absolutePath, frameDir().absolutePath).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        val json = Json.parseToJsonElement(output.trim().lines().last()).jsonObject
        assertEquals(null, json["error"]?.toString())

        assertEquals("1.3.0", json["version"]!!.toString().trim('"'))
        assertEquals("gacha 必须存在", true, json["hasGacha"].toString().toBoolean())
        assertEquals("profiles 必须存在", true, json["hasProfiles"].toString().toBoolean())
        assertEquals("ready", json["onReady"]!!.toString().trim('"'))
        assertEquals("掷骰结果由宿主决定，页面不自己算", 999, json["rollTotal"]!!.toString().toInt())
        assertEquals("AcuDice.roll", json["rollMethod"]!!.toString().trim('"'))
        assertTrue(json["rollArgs"]!!.toString().contains("2d6+3"))

        assertEquals("只发给订阅者，取消之后不再发", 1, json["checkEvents"]!!.toString().split(",").size)
        assertEquals(65, json["attr"]!!.toString().toInt())

        val gacha = json["gacha"]!!.jsonObject
        assertEquals(false, gacha["supported"]!!.toString().toBoolean())
        assertTrue(gacha["message"]!!.toString(), gacha["message"]!!.toString().contains("GoRP 未支持"))
        assertEquals(false, json["gachaTwice"]!!.toString().toBoolean())
        assertEquals(false, json["profilesApply"]!!.toString().toBoolean())
        assertEquals("[]", json["profilesList"]!!.toString())
        assertEquals("[]", json["presets"]!!.toString())
        assertEquals("null", json["presetSummary"]!!.toString())
        assertEquals("null", json["activePreset"]!!.toString())
    }

    /** 两个文件都要能过 node 的语法检查：拼错了页面就整页白屏。 */
    @Test fun scriptsParse() {
        assumeTrue(runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false))
        listOf("acu-dice.js", "helper.js").forEach { name ->
            val path = java.io.File(frameDir(), name)
            assertTrue("$path 不存在", path.exists())
            val process = ProcessBuilder("node", "--check", path.absolutePath).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals("$name: $output", 0, process.waitFor())
        }
    }
}
