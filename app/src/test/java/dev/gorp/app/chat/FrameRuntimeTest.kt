package dev.gorp.app.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 卡片页面运行时（helper.js / acu-dice.js）和浏览器原生 API 的衔接：用 node 跑真脚本，
 * 假 DOM 按浏览器的规矩办事——原生 setter 只认真元素，换成普通对象就抛 Illegal invocation。
 */
class FrameRuntimeTest {
    @get:Rule val temp = TemporaryFolder()

    private fun frameDir(): java.io.File {
        var dir: java.io.File? = java.io.File(".").absoluteFile
        while (dir != null) {
            java.io.File(dir, "app/src/main/assets/frame").takeIf { it.isDirectory }?.let { return it }
            java.io.File(dir, "src/main/assets/frame").takeIf { it.isDirectory }?.let { return it }
            dir = dir.parentFile
        }
        throw IllegalStateException("找不到 assets/frame 目录")
    }

    private fun run(script: String): JsonObject {
        assumeTrue(runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val file = temp.newFile("runtime.js").apply { writeText(DOM.replace("@DISABLED@", DiceBridge.DISABLED) + script) }
        val process = ProcessBuilder("node", file.absolutePath, frameDir().absolutePath).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        val json = Json.parseToJsonElement(output.trim().lines().last()).jsonObject
        assertEquals(output, null, json["error"])
        return json
    }

    /**
     * 卷首扉页的「启封」按钮（合成的同款写法）：拿原生 value setter .call(输入框)，派发 input，再点发送。
     * 以前替身是普通对象，这一步抛 Illegal invocation，按钮卡在「启封中…」。
     */
    @Test fun nativeValueSetterWorksOnTheSendBoxStandIn() {
        val json = run(SEND)
        assertEquals("true", json["sameBox"].toString())
        assertEquals("true", json["isTextArea"].toString())
        assertEquals("""[{"type":"send","text":"合成测试：启封","trigger":true}]""", json["sent"].toString())
        assertEquals("\"\"", json["cleared"].toString())
        assertEquals("空文本不发", "1", json["sentAfterEmpty"].toString())
        assertEquals("页面里真有元素时用真的", "true", json["prefersReal"].toString())
    }

    /** 骰子插件关着：初始化安静降级（不打告警、标 enabled=false、照样就绪），真掷骰时才 reject。 */
    @Test fun disabledDicePluginInitialisesQuietly() {
        val json = run(DICE)
        assertEquals("true", json["ready"].toString())
        assertEquals("false", json["enabled"].toString())
        assertEquals("[]", json["warnings"].toString())
        assertEquals("\"${DiceBridge.DISABLED}\"", json["rejected"].toString())
    }

    private companion object {
        /** 最小假 DOM：元素类、原生 value 访问器（this 不是真元素就抛）、Document.prototype 查询。宿主一律按插件关着回话。 */
        const val DOM = """
const vm = require('vm'), fs = require('fs')
const sent = [], warnings = []
class Event { constructor(type, init) { this.type = type; this.bubbles = !!(init && init.bubbles) } }
class Element {
  constructor(tag) { this.tagName = tag.toUpperCase(); this.id = ''; this.className = ''; this.style = {}; this.listeners = {} }
  addEventListener(type, fn) { (this.listeners[type] || (this.listeners[type] = [])).push(fn) }
  removeEventListener() {}
  dispatchEvent(event) { (this.listeners[event.type] || []).forEach(fn => fn.call(this, event)); return true }
  click() { this.dispatchEvent(new Event('click', { bubbles: true })) }
}
const values = new WeakMap()
class HTMLTextAreaElement extends Element {}
Object.defineProperty(HTMLTextAreaElement.prototype, 'value', {
  get() { if (!(this instanceof HTMLTextAreaElement)) throw new TypeError('Illegal invocation'); return values.get(this) || '' },
  set(v) { if (!(this instanceof HTMLTextAreaElement)) throw new TypeError('Illegal invocation'); values.set(this, String(v)) },
})
class Document {
  constructor() { this.elements = []; this.body = null; this.documentElement = null }
  addEventListener() {}
  createElement(tag) { return tag.toLowerCase() === 'textarea' ? new HTMLTextAreaElement(tag) : new Element(tag) }
}
Document.prototype.getElementById = function (id) { return this.elements.find(e => e.id === id) || null }
Document.prototype.querySelector = function (selector) { return selector[0] === '#' ? this.elements.find(e => e.id === selector.slice(1)) || null : null }
const sandbox = {
  console: { log: console.log, info() {}, error: console.error, warn: (...args) => warnings.push(args.join(' ')) },
  JSON, Promise, Object, Array, String, Number, Boolean, Error, TypeError, Math, Date, RegExp, Map, Set, Symbol, WeakMap,
  setTimeout, clearTimeout, setInterval: () => 0, clearInterval: () => {},
  addEventListener: () => {}, removeEventListener: () => {},
  Document, HTMLTextAreaElement, Event, navigator: {},
}
sandbox.window = sandbox
sandbox.document = new Document()
const context = vm.createContext(sandbox)
context.GoRPHost = {
  postMessage: (text) => {
    const message = JSON.parse(text)
    if (message.type === 'send') { sent.push(message); return }
    if (message.type !== 'call') return
    context.__gorpReply(message.id, true, { error: '@DISABLED@', disabled: true })
  },
}
const frame = process.argv[2]
vm.runInContext(fs.readFileSync(frame + '/helper.js', 'utf8'), context)
vm.runInContext(fs.readFileSync(frame + '/acu-dice.js', 'utf8'), context)
"""

        const val SEND = """
;(async () => {
  const doc = context.document
  const input = doc.getElementById('send_textarea')
  const button = doc.querySelector('#send_but')
  const out = {}
  out.sameBox = input === doc.querySelector('#send_textarea')
  out.isTextArea = input instanceof HTMLTextAreaElement
  const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set
  setter.call(input, '  合成测试：启封  ')
  input.dispatchEvent(new Event('input', { bubbles: true }))
  button.click()
  out.sent = sent.slice()
  out.cleared = input.value
  button.click()
  out.sentAfterEmpty = sent.length
  const real = doc.createElement('textarea'); real.id = 'send_textarea'; doc.elements.push(real)
  out.prefersReal = doc.getElementById('send_textarea') === real
  console.log(JSON.stringify(out))
})().catch(error => { console.log(JSON.stringify({ error: String((error && error.stack) || error) })) })
"""

        const val DICE = """
;(async () => {
  const api = context.AcuDice
  const out = {}
  out.ready = await new Promise(resolve => api.onReady(() => resolve(true)))
  await new Promise(resolve => setTimeout(resolve, 0))
  out.enabled = api.enabled
  out.warnings = warnings
  let rejected = null
  try { await api.roll('1d20') } catch (e) { rejected = e.message }
  out.rejected = rejected
  console.log(JSON.stringify(out))
})().catch(error => { console.log(JSON.stringify({ error: String((error && error.stack) || error) })) })
"""
    }
}
