// 骰子系统（AcuDice）对卡片脚本的接口：window.AcuDice。
// 规则全在宿主（dev.gorp.app.chat.Dice），这里只做三件事：把参数整理成 JSON、走 helper.js 的 __gorpCall 通道、
// 把宿主给的结果再分发成本页的事件。页面里一行掷骰逻辑都没有，卡的脚本换不了骰子。
//
// 和上游 AcuDice 的关系：只照它的 API 文档对齐方法名和字段名；上游是 AFPL，代码没有搬过来。
// gacha / profiles 在 GoRP 里没有对应功能（要数据库表格和商店），方法留着但明确返回"未支持"，不抛未捕获异常。
(function () {
  'use strict'

  var VERSION = '1.3.0'
  var UI_TEXT = 'GoRP 未支持'

  if (window.AcuDice && window.AcuDice.__gorp) return

  // helper.js 的通道；没有时给一个永远 reject 的替身，卡片脚本不会因为拿不到对象而崩。
  // 宿主把"插件没开"这类失败当成一个正常的 {error} 对象回过来（ok=true）时，在这里先拦下：
  // 页面拿到的是 rejected Promise，下面的 emit 也不会执行——不假装掷过、不把错误广播给订阅者。
  function call(method, args) {
    var channel = window.__gorpCall
    if (typeof channel !== 'function') return Promise.reject(new Error('宿主不可用'))
    return channel(method, args || {}).then(function (result) {
      if (result && result.error) {
        var failure = new Error(result.error)
        // 宿主标了 disabled：插件没开，属于正常状态，不是故障。
        if (result.disabled) failure.disabled = true
        throw failure
      }
      return result
    })
  }

  // ---- 事件 ----
  var listeners = Object.create(null)
  function on(name, handler) {
    if (typeof handler !== 'function') return function () {}
    ;(listeners[name] || (listeners[name] = [])).push(handler)
    return function () { off(name, handler) }
  }
  function off(name, handler) {
    var list = listeners[name]
    if (!list) return
    listeners[name] = list.filter(function (item) { return item !== handler })
  }
  function emit(name, payload) {
    var list = (listeners[name] || []).slice()
    for (var i = 0; i < list.length; i++) {
      try {
        var result = list[i](payload)
        if (result && typeof result.catch === 'function') result.catch(function (error) { console.error(error) })
      } catch (error) {
        console.error(error)
      }
    }
  }

  // check / contest 成功之后才发事件；失败（表达式非法、没这个属性）走 rejected Promise，不假装掷过。
  function after(method, args, name) {
    return call(method, args).then(function (result) { emit(name, result); return result })
  }

  // ---- onReady ----
  var ready = false
  var readyHandlers = []
  function flushReady() {
    readyHandlers.splice(0).forEach(function (handler) {
      try { handler() } catch (error) { console.error(error) }
    })
  }
  function onReady(handler) {
    if (typeof handler !== 'function') return function () {}
    if (ready) {
      try { handler() } catch (error) { console.error(error) }
      return function () {}
    }
    readyHandlers.push(handler)
    return function () {
      var index = readyHandlers.indexOf(handler)
      if (index >= 0) readyHandlers.splice(index, 1)
    }
  }

  // 和上游的一个区别：这里所有方法都返回 Promise，因为掷骰在宿主（另一个进程）里算，页面拿不到同步结果。
  // 上游文档里 roll 是同步的，卡脚本如果写 `AcuDice.roll('2d6').total` 会拿到 undefined，要写成 await。

  // ---- 参数整理 ----
  // 上游的 check 既能传 { attribute } 也能传 { skill }；这里原样交给宿主，只有明显不是对象的才当空对象。
  function options(value) { return value && typeof value === 'object' ? value : {} }

  function unsupported(feature) {
    return function () {
      var message = UI_TEXT + '：' + feature + '（GoRP 没有骰子商店、卡池与配置方案）'
      console.warn('[AcuDice] ' + message)
      return Promise.resolve({ supported: false, reason: message, message: message })
    }
  }

  // 上游 gacha / profiles 的那批方法名逐个给一个"未支持"的桩，返回 resolved Promise，卡脚本的 await 不会炸。
  function stubs(feature, names) {
    var group = { supported: false, reason: UI_TEXT + '：' + feature }
    names.forEach(function (name) { group[name] = unsupported(feature) })
    group.getState = function () { return Promise.resolve({ supported: false, reason: UI_TEXT + '：' + feature, message: UI_TEXT + '：' + feature }) }
    group.list = function () { return Promise.resolve([]) }
    group.listPools = function () { return Promise.resolve([]) }
    group.listItems = function () { return Promise.resolve([]) }
    group.listPresets = function () { return [] }
    return group
  }

  var AcuDice = {
    /** 标记：卡脚本和别的插件用它判断这是不是 GoRP 的实现。 */
    __gorp: true,
    version: VERSION,
    isReady: false,

    roll: function (formula) {
      return call('AcuDice.roll', { formula: String(formula == null ? '' : formula) })
        .then(function (result) { emit('roll', result); return result })
    },
    check: function (value) { return after('AcuDice.check', options(value), 'check') },
    contest: function (value) { return after('AcuDice.contest', options(value), 'contest') },
    /** 按角色名 + 属性名检定；属性值仍由宿主从这一楼的变量里查。 */
    checkByCharacter: function (value) { return after('AcuDice.check', options(value), 'check') },

    getLatestCheck: function () { return call('AcuDice.getLatestCheck') },
    getLatestContest: function () { return call('AcuDice.getLatestContest') },
    getHistory: function (value) { return call('AcuDice.getHistory', options(value)) },
    listCharacters: function () { return call('AcuDice.listCharacters') },
    getCharacterAttributes: function (name) { return call('AcuDice.getCharacterAttributes', { name: name }) },
    getAttributeValue: function (name, attribute) { return call('AcuDice.getAttributeValue', { name: name, attribute: attribute }) },

    // 记录表里给的东西：检定建议（展示文本 + 骰子命令）、行动选项（选项表 + 交互列）。
    // 值的来源是这一局最新的填表结果，和正文、面板看到的是同一份；没导入表就是空数组，不报错。
    getCheckSuggestions: function () { return call('AcuDice.getCheckSuggestions') },
    getSheetOptions: function () { return call('AcuDice.getSheetOptions') },
    /** 按检定建议表里的命令原文执行一条（检定 / 对抗 / 无 / 必成 / 必败）。 */
    runCommand: function (command) { return call('AcuDice.runCommand', { command: String(command == null ? '' : command) }) },

    on: on,
    off: off,
    onReady: onReady,

    // 非目标：商店、抽卡、卡池、配置方案。方法都在，调用得到一句"未支持"。
    gacha: stubs('抽卡商店', ['addFortune', 'setFortune', 'clearFortune', 'singleDraw', 'tenDraw', 'draw', 'setActivePool',
      'exportCatalog', 'importCatalog', 'upsertItems', 'upsertPool', 'removeCustomItem', 'removeCustomPool',
      'openShop', 'openShardShop', 'openSettings', 'closeShop']),
    profiles: stubs('配置方案', ['saveCurrent', 'import', 'apply', 'export', 'detectCharacterProfile']),
  }
  AcuDice.listPresets = function () { return [] }
  AcuDice.getPresetSummary = function () { return null }
  AcuDice.getActivePresetId = function () { return null }

  window.AcuDice = AcuDice

  // 就绪：把这一局的角色名单报给页面（卡的脚本常一上来就 listCharacters）。
  call('AcuDice.info').then(function (info) {
    if (info && info.version) AcuDice.version = info.version
    AcuDice.enabled = true
    ready = true
    AcuDice.isReady = true
    flushReady()
    emit('ready', info)
  }).catch(function (error) {
    // 拿不到上下文也算就绪：卡脚本不该为了等名单卡住。
    // 插件没开是正常状态：标出来让卡脚本能判断，不打告警（真用到骰子时 roll/check 照样 reject 并给出原因）。
    if (error && error.disabled) AcuDice.enabled = false
    else console.warn('[AcuDice] 初始化没拿到上下文：' + (error && error.message))
    ready = true
    AcuDice.isReady = true
    flushReady()
  })
})()
