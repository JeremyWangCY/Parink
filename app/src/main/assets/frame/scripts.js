// 酒馆助手脚本层：卡片 extensions.tavern_helper.scripts 里的脚本跑在这个页面上。
// 每个对话一个透明的全屏 WebView 盖在聊天界面上，宿主在页面加载前把 helper.js、本文件和卡里的脚本依次内联进来。
// 这里负责：① 造酒馆页面的骨架（脚本常往 #sheld / #chat / #form_sheld / .mes 里挂界面）；
// ② 脚本按钮；③ 宿主转发的事件；④ 报告脚本界面占的区域，区域外的触摸由宿主放给下面的聊天界面。
(function () {
  'use strict'

  var state = window.__gorp || { messages: [], messageId: 0 }
  var host = window.GoRPHost

  function post(type, payload) {
    if (!host) return
    try { host.postMessage(JSON.stringify(Object.assign({ type: type }, payload || {}))) } catch (error) { /* 宿主不可用时静默 */ }
  }

  function emit() {
    if (typeof window.eventEmit === 'function') window.eventEmit.apply(null, arguments)
  }

  // ---- 酒馆页面骨架 ----
  // 骨架本身不接触摸；脚本挂进挂载点的元素默认可点（酒馆里这些区域本来就可点，脚本不会自己设 pointer-events）。
  var SKELETON = ['gorp-tavern-root', 'sheld', 'chat', 'gorp-messages', 'form_sheld']
  function mountSkeleton() {
    if (document.getElementById('sheld')) return
    var style = document.createElement('style')
    style.textContent =
      '#gorp-tavern-root,#gorp-tavern-root #sheld,#gorp-tavern-root #chat,#gorp-messages,#gorp-messages .mes,#gorp-tavern-root #form_sheld{pointer-events:none}' +
      '#sheld>*:not(#chat):not(#form_sheld),#gorp-messages .mes>*,#form_sheld>*,#chat>*:not(#gorp-messages){pointer-events:auto}'
    document.head.append(style)
    var root = document.createElement('div')
    root.id = 'gorp-tavern-root'
    root.style.cssText = 'position:fixed;inset:0;z-index:1'
    var sheld = document.createElement('div')
    sheld.id = 'sheld'
    sheld.style.cssText = 'position:absolute;inset:0'
    var chat = document.createElement('div')
    chat.id = 'chat'
    chat.style.cssText = 'position:absolute;inset:0'
    var list = document.createElement('div')
    list.id = 'gorp-messages'
    list.style.cssText = 'position:absolute;inset:0'
    chat.append(list)
    var form = document.createElement('div')
    form.id = 'form_sheld'
    form.style.cssText = 'position:absolute;inset:auto 0 0 0'
    sheld.append(chat, form)
    root.append(sheld)
    document.body.append(root)
    syncMessages(state.messages)
  }

  // 每楼一个 .mes 容器（脚本按楼层找挂载点时用）；楼层数变了才增删，已有的容器和里面挂的东西不动。
  function syncMessages(messages) {
    var list = document.getElementById('gorp-messages')
    if (!list) return
    var count = (messages || []).length
    while (list.children.length > count) list.removeChild(list.lastChild)
    for (var index = list.children.length; index < count; index++) {
      var mes = document.createElement('div')
      mes.className = 'mes'
      mes.setAttribute('mesid', String(index))
      mes.dataset.messageId = String(index)
      list.append(mes)
    }
  }

  // ---- 脚本按钮 ----
  // 酒馆里按钮出现在输入框上方，点了发出以按钮名为名的事件（getButtonEvent 就是按钮名）。这里报给宿主画。
  var current = ''
  var buttons = Object.create(null)
  function names(list) {
    return (list || []).filter(function (item) { return typeof item === 'string' || item.visible !== false })
      .map(function (item) { return String(typeof item === 'string' ? item : item.name || '') }).filter(Boolean)
  }
  function report() {
    var list = []
    Object.keys(buttons).forEach(function (script) { buttons[script].forEach(function (name) { list.push({ script: script, name: name }) }) })
    post('buttons', { list: list })
  }
  // 宿主在每个脚本前调用：接下来跑的是哪个脚本、卡里给它配了哪些按钮。
  window.__gorpScriptBegin = function (script, list) {
    current = script
    if (list && list.length) { buttons[script] = names(list); report() }
  }
  window.getButtonEvent = function (name) { return name }
  window.getScriptButtons = function () { return (buttons[current] || []).map(function (name) { return { name: name, visible: true } }) }
  window.replaceScriptButtons = function (list) { buttons[current] = names(list); report() }
  window.appendInexistentScriptButtons = function (list) {
    var have = buttons[current] || (buttons[current] = [])
    names(list).forEach(function (name) { if (have.indexOf(name) < 0) have.push(name) })
    report()
  }
  // 宿主点了某枚脚本按钮：酒馆里这类按钮的事件名就是按钮名，处理函数可能收到参数对象。
  window.__gorpButton = function (script, name) {
    emit(name, { button: name, script: script })
    emit('script_button_clicked', { button: name, script: script })
  }

  // ---- 依赖 ----
  // 酒馆助手页面全局带 zod（z），卡的脚本和它 import 的模块直接用。宿主看卡的脚本用到 zod 时，在本层之后放入打包进
  // assets 的 frame/zod.js（同步执行，跑完 window.z 就是整个模块：z.object 和 z.z 都能用），不从网上拉。
  // 每个脚本主体先等 __gorpDeps，留着给以后要异步准备的依赖。
  window.__gorpDeps = Promise.resolve()

  // 卡的变量结构脚本常 import { registerMvuSchema } from '…/mvu_zod.js'。变量由 GoRP 原生结算，这里只收下 schema
  // （window.__gorpMvuSchema），不从网上拉那个模块，也不用它改变量。
  window.__gorpMvuZod = {
    registerMvuSchema: function (schema) { window.__gorpMvuSchema = typeof schema === 'function' ? schema() : schema },
  }

  // ---- 事件转发 ----
  // 宿主在生成开始、回复落楼时发事件过来，脚本的 eventOn 监听才会触发。
  window.__gorpScriptEvent = function () { emit.apply(null, arguments) }

  // ---- 可点区域 ----
  // 脚本界面占的矩形（页面坐标）报给宿主，宿主的原生层只拦这些区域里的触摸。DOM 变了、滚动、尺寸变了才重算。
  var lastRects = ''
  var scheduled = false
  function reportRects() {
    scheduled = false
    var rects = []
    // 脚本常把界面放进 shadow DOM（宿主元素本身 0×0），开放的 shadow root 也要扫。
    var all = []
    function walk(root) {
      var list = root.querySelectorAll('*')
      for (var j = 0; j < list.length && all.length < 4000; j++) {
        all.push(list[j])
        if (list[j].shadowRoot) walk(list[j].shadowRoot)
      }
    }
    // 有的脚本把宿主元素直接挂在 <html> 下，不在 body 里。
    walk(document.documentElement)
    var width = window.innerWidth
    var height = window.innerHeight
    for (var i = 0; i < all.length; i++) {
      var item = all[i]
      if (SKELETON.indexOf(item.id) >= 0 || /^(HEAD|BODY|SCRIPT|STYLE|LINK|META|TITLE|TEMPLATE)$/.test(item.tagName) || item.classList.contains('mes')) continue
      var rect = item.getBoundingClientRect()
      if (rect.width < 4 || rect.height < 4 || rect.right <= 0 || rect.bottom <= 0 || rect.left >= width || rect.top >= height) continue
      if (rects.some(function (r) { return rect.left >= r.x && rect.top >= r.y && rect.right <= r.x + r.w && rect.bottom <= r.y + r.h })) continue
      var style = window.getComputedStyle(item)
      if (style.pointerEvents === 'none' || style.visibility === 'hidden' || style.opacity === '0') continue
      rects.push({ x: Math.floor(rect.left), y: Math.floor(rect.top), w: Math.ceil(rect.width) + 1, h: Math.ceil(rect.height) + 1 })
      if (rects.length >= 200) break
    }
    var text = JSON.stringify(rects)
    if (text !== lastRects) {
      lastRects = text
      // 连视口尺寸一起报：宿主据此把页面坐标换算成屏幕坐标（脚本层可能比窗口小或位置有偏移）。
      post('hit', { rects: rects, vw: window.innerWidth, vh: window.innerHeight })
    }
  }
  function schedule() {
    if (scheduled) return
    scheduled = true
    setTimeout(reportRects, 120)
  }

  mountSkeleton()
  // 宿主推新快照时同步楼层骨架。
  var originalUpdate = window.__gorpUpdate
  window.__gorpUpdate = function (next) {
    if (typeof originalUpdate === 'function') originalUpdate(next)
    state = next
    syncMessages(next.messages)
  }
  new MutationObserver(schedule).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['style', 'class', 'hidden'] })
  window.addEventListener('scroll', schedule, true)
  window.addEventListener('resize', schedule)
  window.addEventListener('transitionend', schedule, true)
  window.addEventListener('animationend', schedule, true)
  // 兜底：脚本用定时器挪位置时观察不到。
  setInterval(schedule, 1500)
})()
