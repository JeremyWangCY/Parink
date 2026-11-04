package dev.gorp.app.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
            else if (message.method === 'AcuDice.getCheckSuggestions') value = [{ text: '查探酒窖', command: '检定 艾拉 侦查' }]
            else if (message.method === 'AcuDice.getSheetOptions') value = ['交谈', '观察']
            else if (message.method === 'AcuDice.runCommand') value = '检定：侦查 1d100=37 ≤ 70，成功'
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

          // 记录表给的东西：页面只转发，列表和命令原文都原样交回宿主。
          out.suggestions = await api.getCheckSuggestions()
          out.suggestionsMethod = calls.filter(c => c.method === 'AcuDice.getCheckSuggestions').length
          out.sheetOptions = await api.getSheetOptions()
          out.command = await api.runCommand('检定 艾拉 侦查')
          out.commandArgs = calls.find(c => c.method === 'AcuDice.runCommand').args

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

        // 订阅后收到一次、取消后不再收：直接数 JSON 数组里的元素，不能用 split(',')（空数组也会数出 1）。
        val events = json["checkEvents"] as JsonArray
        assertEquals("只发给订阅者，取消之后不再发", 1, events.size)
        assertEquals(65, json["attr"]!!.toString().toInt())

        // 记录表接口：列表原样交回，命令原文原样交给宿主。
        assertEquals(1, json["suggestionsMethod"]!!.toString().toInt())
        assertTrue(json["suggestions"]!!.toString(), json["suggestions"]!!.toString().contains("查探酒窖"))
        assertTrue(json["sheetOptions"]!!.toString(), json["sheetOptions"]!!.toString().contains("交谈"))
        assertTrue(json["command"]!!.toString(), json["command"]!!.toString().contains("成功"))
        assertTrue(json["commandArgs"]!!.toString(), json["commandArgs"]!!.toString().contains("检定 艾拉 侦查"))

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

    /**
     * 骰子插件关着时，卡片脚本的 AcuDice.* 要收到一句明确的错误，而不是照常掷骰；
     * 开着时同一套参数照常落到 DiceCalls。
     */
    @Test fun disabledPluginIsRefusedWithAnError() = kotlinx.coroutines.runBlocking {
        val dice = DiceService(DiceLog(), { kotlin.random.Random(4) })
        val world = DiceTables.world(emptyList(), emptyMap(), null)
        val method = "AcuDice.roll"
        val args = Json.parseToJsonElement("""{"formula":"2d6"}""").jsonObject

        val off = DiceBridge(dice) { false }
        assertTrue("关着时也要认出是骰子的方法", off.handles(method))
        val refused = off.call("c1", method, args) { world }.jsonObject
        assertEquals(DiceBridge.DISABLED, refused["error"]?.toString()?.trim('"')?.replace("\\", ""))

        val on = DiceBridge(dice) { true }
        val rolled = on.call("c1", method, args) { world }.jsonObject
        assertEquals("2d6", rolled["formula"]?.toString()?.trim('"'))
        assertTrue("开着时不该有 error", rolled["error"] == null)
    }

    /**
     * 宿主把失败当成 {error} 对象回过来（插件没开时就是这种），页面必须先 reject，
     * 而且在 emit 之前就拦下——事件数必须是 0，不能把错误对象当结果广播给订阅者。
     */
    @Test fun hostErrorRejectsThePromiseAndEmitsNoEvents() {
        assumeTrue(runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val errorHarness = """
            const vm = require('vm'), fs = require('fs')
            const sandbox = {
              console, JSON, Promise, Object, Array, String, Number, Boolean, Error, Math, Date, RegExp, Map, Set, Symbol,
              setTimeout, clearTimeout, setInterval: () => 0, clearInterval: () => {},
              addEventListener: () => {}, removeEventListener: () => {},
              document: { addEventListener: () => {}, body: null, documentElement: null, createElement: () => ({ style: {}, append: () => {} }) },
              navigator: {},
            }
            sandbox.window = sandbox
            const context = vm.createContext(sandbox)
            // 模拟插件没开：info 照常回，其余一律 success=true 但值是个 {error} 对象。
            context.GoRPHost = {
              postMessage: (text) => {
                const message = JSON.parse(text)
                if (message.type !== 'call') return
                if (message.method === 'AcuDice.info') context.__gorpReply(message.id, true, { version: '1.3.0' })
                else context.__gorpReply(message.id, true, { error: '骰子插件未启用，请先在设置 → 插件里打开' })
              },
            }
            const frame = process.argv[2]
            vm.runInContext(fs.readFileSync(frame + '/helper.js', 'utf8'), context)
            vm.runInContext(fs.readFileSync(frame + '/acu-dice.js', 'utf8'), context)
            ;(async () => {
              const api = context.AcuDice
              const out = {}
              let rollEvents = 0, checkEvents = 0
              api.on('roll', () => { rollEvents++ })
              api.on('check', () => { checkEvents++ })

              let rollRejected = false, rollMessage = null
              try { await api.roll('2d6+3') } catch (e) { rollRejected = true; rollMessage = e && e.message }
              out.rollRejected = rollRejected
              out.rollMessage = rollMessage
              out.rollEvents = rollEvents

              let checkRejected = false, checkMessage = null
              try { await api.check({ attribute: '侦查' }) } catch (e) { checkRejected = true; checkMessage = e && e.message }
              out.checkRejected = checkRejected
              out.checkMessage = checkMessage
              out.checkEvents = checkEvents

              // 查询类接口走同一条 call()，也不能把 {error} 当正常值返回。
              let attrRejected = false
              try { await api.getAttributeValue('艾拉', '敏捷') } catch (e) { attrRejected = true }
              out.attrRejected = attrRejected
              console.log(JSON.stringify(out))
            })().catch(error => { console.log(JSON.stringify({ error: String((error && error.stack) || error) })) })
        """
        val file = temp.newFile("error.js").apply { writeText(errorHarness) }
        val process = ProcessBuilder("node", file.absolutePath, frameDir().absolutePath).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        val json = Json.parseToJsonElement(output.trim().lines().last()).jsonObject
        assertEquals(null, json["error"]?.toString())

        assertEquals("宿主回 {error} 时 roll 必须 reject", true, json["rollRejected"]!!.toString().toBoolean())
        assertTrue(json["rollMessage"]!!.toString().contains("骰子插件未启用"))
        assertEquals("宿主报错时不发 roll 事件", 0, json["rollEvents"]!!.toString().toInt())

        assertEquals("宿主回 {error} 时 check 必须 reject", true, json["checkRejected"]!!.toString().toBoolean())
        assertTrue(json["checkMessage"]!!.toString().contains("骰子插件未启用"))
        assertEquals("宿主报错时不发 check 事件", 0, json["checkEvents"]!!.toString().toInt())

        assertEquals("查询类接口也走同一条 guard", true, json["attrRejected"]!!.toString().toBoolean())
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
