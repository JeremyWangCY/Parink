// Parink 卡片框架运行时：卡片 HTML 里的脚本按兼容接口读聊天和变量。
// 数据由宿主在页面加载前放进 window.__parink，之后通过 __parinkUpdate 推送新快照。写变量先改本页副本，再交给宿主存。
(function () {
  'use strict'
  var state = window.__parink || { messages: [], messageId: 0, chat: {}, global: {}, userName: '', charName: '' }
  var host = window.ParinkHost

  function post(type, payload) {
    if (!host) return
    var message = JSON.stringify(Object.assign({ type: type }, payload || {}))
    try { host.postMessage(message) } catch (error) { /* 宿主不可用时静默 */ }
  }

  function clone(value) { return value === undefined ? undefined : JSON.parse(JSON.stringify(value)) }

  // ---- 事件 ----
  var listeners = Object.create(null)
  function on(name, handler) {
    if (typeof handler !== 'function') return { stop: function () {} }
    ;(listeners[name] || (listeners[name] = [])).push(handler)
    return { stop: function () { off(name, handler) } }
  }
  function off(name, handler) {
    var list = listeners[name]
    if (list) listeners[name] = list.filter(function (item) { return item !== handler })
  }
  async function emit(name) {
    var args = Array.prototype.slice.call(arguments, 1)
    var list = (listeners[name] || []).slice()
    for (var i = 0; i < list.length; i++) {
      try { await list[i].apply(null, args) } catch (error) { console.error(error) }
    }
  }
  window.eventOn = on
  window.eventMakeFirst = function (name, handler) { (listeners[name] || (listeners[name] = [])).unshift(handler); return { stop: function () { off(name, handler) } } }
  window.eventMakeLast = on
  window.eventOnce = function (name, handler) {
    var wrapped = function () { off(name, wrapped); return handler.apply(null, arguments) }
    return on(name, wrapped)
  }
  window.eventWaitOnce = function (name) { return new Promise(function (resolve) { window.eventOnce(name, function () { resolve(arguments[0]) }) }) }
  window.eventOff = window.eventRemoveListener = off
  window.eventClearEvent = function (name) { delete listeners[name] }
  window.eventClearListener = function (handler) { Object.keys(listeners).forEach(function (name) { off(name, handler) }) }
  window.eventClearAll = function () { listeners = Object.create(null) }
  window.eventEmit = window.eventEmitAndWait = emit

  window.tavern_events = {
    APP_READY: 'app_ready', MESSAGE_SENT: 'message_sent', MESSAGE_RECEIVED: 'message_received', MESSAGE_EDITED: 'message_edited',
    MESSAGE_DELETED: 'message_deleted', MESSAGE_UPDATED: 'message_updated', MESSAGE_SWIPED: 'message_swiped',
    GENERATION_STARTED: 'generation_started', GENERATION_ENDED: 'generation_ended', GENERATION_STOPPED: 'generation_stopped',
    STREAM_TOKEN_RECEIVED: 'stream_token_received', CHAT_CHANGED: 'chat_id_changed',
    CHARACTER_MESSAGE_RENDERED: 'character_message_rendered', USER_MESSAGE_RENDERED: 'user_message_rendered'
  }
  window.iframe_events = {
    MESSAGE_IFRAME_RENDER_STARTED: 'message_iframe_render_started', MESSAGE_IFRAME_RENDER_ENDED: 'message_iframe_render_ended',
    GENERATION_STARTED: 'js_generation_started', STREAM_TOKEN_RECEIVED_FULLY: 'js_stream_token_received_fully',
    STREAM_TOKEN_RECEIVED_INCREMENTALLY: 'js_stream_token_received_incrementally', GENERATION_ENDED: 'js_generation_ended'
  }

  // ---- 全局对象初始化（Mvu 由这里提供，卡片脚本用 waitGlobalInitialized('Mvu') 等它） ----
  var globals = Object.create(null)
  window.initializeGlobal = function (name, value) { globals[name] = value; window[name] = value; emit('global_' + name + '_initialized') }
  window.waitGlobalInitialized = function (name) {
    if (name in globals || window[name] !== undefined) return Promise.resolve(window[name])
    return new Promise(function (resolve) { window.eventOnce('global_' + name + '_initialized', function () { resolve(window[name]) }) })
  }

  // ---- 消息 ----
  function lastId() { return state.messages.length - 1 }
  function resolveId(value) {
    if (value === undefined || value === null || value === 'latest') return lastId()
    var id = Number(value)
    if (!Number.isFinite(id)) return lastId()
    return id < 0 ? state.messages.length + id : id
  }
  // 楼层变量：这一楼及之前最近的快照（和宿主结算的口径一致）。
  function floorVariables(id) {
    for (var i = Math.min(id, lastId()); i >= 0; i--) if (state.messages[i] && state.messages[i].data) return state.messages[i].data
    return {}
  }
  function row(message, id) {
    return {
      message_id: id, name: message.name, role: message.role, is_hidden: false,
      message: message.message, data: clone(floorVariables(id)), extra: {}, swipe_id: message.swipe_id || 0, swipes: clone(message.swipes) || [message.message],
      swipes_data: (message.swipes || [0]).map(function () { return clone(floorVariables(id)) })
    }
  }
  // 写楼层交给宿主：开场楼层带 swipe_id 时换开场白，否则改正文。宿主改完会推新快照。
  window.setChatMessage = async function (fieldValues, messageId, option) {
    var text = typeof fieldValues === 'string' ? fieldValues : fieldValues && fieldValues.message
    var swipe = option && Number.isInteger(option.swipe_id) ? option.swipe_id : (fieldValues && Number.isInteger(fieldValues.swipe_id) ? fieldValues.swipe_id : undefined)
    post('setMessage', { id: resolveId(messageId), text: typeof text === 'string' ? text : undefined, swipe: swipe })
  }
  window.setChatMessages = async function (list) {
    ;(list || []).forEach(function (item) { window.setChatMessage({ message: item.message, swipe_id: item.swipe_id }, item.message_id) })
  }
  window.getLastMessageId = lastId
  window.getCurrentMessageId = function () { return state.messageId }
  window.getChatMessages = function (range, options) {
    var role = options && options.role || 'all'
    var start, end
    if (typeof range === 'string' && /^-?\d+\s*-\s*-?\d+$/.test(range)) {
      var parts = range.match(/^(-?\d+)\s*-\s*(-?\d+)$/)
      start = resolveId(parts[1]); end = resolveId(parts[2])
    } else {
      start = end = resolveId(range)
    }
    if (start > end) { var swap = start; start = end; end = swap }
    var result = []
    for (var i = Math.max(0, start); i <= Math.min(end, lastId()); i++) {
      var message = state.messages[i]
      if (role === 'all' || message.role === role) result.push(row(message, i))
    }
    return result
  }

  // ---- 变量 ----
  var local = { chat: null, global: null, message: Object.create(null) }
  function variables(option) {
    var type = option && option.type || 'chat'
    if (type === 'global') return local.global || (local.global = clone(state.global) || {})
    if (type === 'chat') return local.chat || (local.chat = clone(state.chat) || {})
    if (type === 'message') {
      var id = resolveId(option.message_id)
      return local.message[id] || (local.message[id] = clone(floorVariables(id)) || {})
    }
    return {}
  }
  // 写完交给宿主存：message 存进那一楼的快照，chat 存进最新楼层，global 存全局。和快照一样就不发，免得“写→刷新→再写”打转。
  function snapshot(option) {
    var type = option && option.type || 'chat'
    if (type === 'global') return state.global || {}
    if (type === 'chat') return state.chat || {}
    return floorVariables(resolveId(option.message_id))
  }
  function persist(option) {
    var type = option && option.type || 'chat'
    if (['chat', 'global', 'message'].indexOf(type) < 0) return Promise.resolve()
    var value = variables(option)
    if (JSON.stringify(value) === JSON.stringify(snapshot(option))) return Promise.resolve()
    var id = type === 'message' ? resolveId(option.message_id) : undefined
    return call('replaceVariables', { type: type, message_id: id, value: plain(value) }).catch(function (error) { console.warn('[Parink] 变量没存上：' + error.message) })
  }
  window.getVariables = function (option) { return clone(variables(option)) }
  window.replaceVariables = function (value, option) {
    var target = variables(option)
    Object.keys(target).forEach(function (key) { delete target[key] })
    Object.assign(target, clone(value))
    return persist(option)
  }
  window.insertOrAssignVariables = function (value, option) { Object.assign(variables(option), clone(value)); return persist(option) }
  window.updateVariablesWith = function (updater, option) { var next = updater(window.getVariables(option)); window.replaceVariables(next, option); return next }
  window.deleteVariable = function (path, option) { if (window._) window._.unset(variables(option), path); return persist(option) }
  window.getvar = function (path, option) { return window._ ? window._.get(variables(option || { type: 'message' }), path) : undefined }

  // ---- MVU ----
  var Mvu = {
    events: {
      VARIABLE_INITIALIZED: 'mag_variable_initialized', VARIABLE_UPDATE_STARTED: 'mag_variable_update_started',
      SINGLE_VARIABLE_UPDATED: 'mag_variable_updated', VARIABLE_UPDATE_ENDED: 'mag_variable_update_ended',
      BEFORE_MESSAGE_UPDATE: 'mag_before_message_update', COMMAND_PARSED: 'mag_command_parsed'
    },
    getMvuData: function (option) { return clone(variables(Object.assign({ type: 'message' }, option || {}))) },
    replaceMvuData: async function (data, option) { await window.replaceVariables(data, Object.assign({ type: 'message' }, option || {})) },
    getMvuVariable: function (data, path, option) {
      var value = window._ ? window._.get(data && data.stat_data, path, option && option.default_value) : undefined
      return Array.isArray(value) && value.length === 2 && typeof value[1] === 'string' ? value[0] : value
    },
    setMvuVariable: async function (data, path, value) { if (window._) window._.set(data.stat_data || (data.stat_data = {}), path, value); return true },
    parseMessage: async function () { return undefined }
  }

  // ---- 宿主动作 ----
  function dispatchAudioSlash(segment) {
    var m = segment.match(/^\/audio(select|mode|play|stop|pause|volume)\b(.*)$/i)
    if (!m) return false
    var action = m[1].toLowerCase()
    var rest = (m[2] || '').trim()
    var channel = 'bgm'
    var mode = ''
    var restParts = []
    rest.split(/\s+/).filter(Boolean).forEach(function (tok) {
      var kv = tok.match(/^([a-zA-Z_]+)=(.+)$/)
      if (kv) {
        var k = kv[1].toLowerCase()
        if (k === 'type') channel = kv[2].toLowerCase()
        else if (k === 'mode') mode = kv[2].toLowerCase()
      } else {
        restParts.push(tok)
      }
    })
    var payload = { action: action, channel: channel }
    if (action === 'select') payload.url = restParts.join(' ')
    else if (action === 'mode') payload.mode = mode || (restParts[0] || '').toLowerCase()
    else if (action === 'volume') payload.volume = Number(restParts[0])
    post('audio', payload)
    return true
  }
  window.triggerSlash = async function (command) {
    var text = String(command || '')
    var send = text.match(/\/send\s+([\s\S]*?)(?:\|\s*\/trigger\b.*)?$/)
    if (send) { post('send', { text: send[1].trim(), trigger: /\|\s*\/trigger\b/.test(text) }); return '' }
    var input = text.match(/\/setinput\s+([\s\S]*)$/)
    if (input) { post('input', { text: input[1].trim() }); return '' }
    if (/^\s*\/trigger\b/.test(text)) { post('trigger'); return '' }
    var parts = text.split('|').map(function (s) { return s.trim() }).filter(Boolean)
    if (parts.length > 0 && parts.every(function (p) { return /^\/audio(select|mode|play|stop|pause|volume)\b/i.test(p) })) {
      parts.forEach(dispatchAudioSlash)
      return ''
    }
    console.warn('[Parink] 不支持的命令：' + text)
    return ''
  }
  window.createChatMessages = async function (messages) {
    var user = (messages || []).filter(function (message) { return message.role === 'user' }).pop()
    if (user) post('input', { text: String(user.message || '') })
  }
  window.substitudeMacros = window.substituteMacros = function (text) {
    return String(text).replace(/\{\{user\}\}/gi, state.userName).replace(/\{\{char\}\}/gi, state.charName)
  }
  window.getCharacterName = function () { return state.charName }
  // toastr 交给宿主弹系统提示；标题和正文拼成一行，HTML 去掉。
  window.toastr = ['info', 'success', 'warning', 'error'].reduce(function (toast, level) {
    toast[level] = function (message, title) {
      var text = [title, message].filter(function (part) { return part != null && String(part).trim() }).map(function (part) { return String(part).replace(/<[^>]*>/g, '') }).join('：')
      console.log('[toast] ' + text)
      if (text) post('toast', { level: level, text: text })
      return { remove: function () {} }
    }
    return toast
  }, { clear: function () {}, remove: function () {}, options: {} })

  // ---- 卡、正则、脚本库：只读。Parink 的卡由工作台改造，脚本写卡的接口一律拒绝 ----
  function readOnly(name) {
    return function () {
      console.warn('[Parink] ' + name + ' 不可用：卡由工作台改造，脚本不能直接改卡')
      return Promise.reject(new Error('Parink 不支持脚本改卡（' + name + '）'))
    }
  }
  window.getCurrentCharacterName = function () { return state.charName }
  window.getCurrentCharacterId = function () { return 0 }
  window.getCharacterNames = function () { return [state.charName] }
  window.getCharacter = window.getCharData = function () { return call('getCharacter', {}) }
  window.getTavernRegexes = function (option) {
    var scope = option && option.scope || 'all'
    if (scope === 'global') return Promise.resolve([])
    return call('getTavernRegexes', {})
  }
  window.isCharacterTavernRegexesEnabled = function () { return true }
  window.getScriptTrees = function (option) {
    if (option && option.type === 'global') return Promise.resolve([])
    return call('getScriptTrees', {})
  }
  ;['replaceCharacter', 'updateCharacterWith', 'createCharacter', 'createOrReplaceCharacter', 'deleteCharacter', 'replaceTavernRegexes',
    'updateTavernRegexesWith', 'replaceScriptTrees', 'updateScriptTreesWith', 'importRawCharacter', 'importRawWorldbook', 'importRawPreset'].forEach(function (name) {
    window[name] = readOnly(name)
  })

  window.SillyTavern = {
    loadWorldInfo: function (name) { return call('loadWorldInfo', { name: name }) },
    saveWorldInfo: readOnly('saveWorldInfo'),
    getCurrentChatId: function () { return state.chatId || '' },
    getContext: function () {
      return {
        chat: state.messages.map(function (message) { return { mes: message.message, is_user: message.role === 'user', name: message.name } }),
        name1: state.userName, name2: state.charName, characterId: 0, chatId: state.chatId || ''
      }
    }
  }

  // 新快照：丢掉本页的变量副本，通知卡片刷新。
  window.__parinkUpdate = function (next) {
    state = next
    if (next.worldbooks && next.worldbooks.char) books = next.worldbooks
    local = { chat: null, global: null, message: Object.create(null) }
    emit(Mvu.events.VARIABLE_UPDATE_ENDED, Mvu.getMvuData({ type: 'message', message_id: 'latest' }))
    emit(window.tavern_events.MESSAGE_UPDATED, lastId())
  }

  window.initializeGlobal('Mvu', Mvu)

  // ---- 要回结果的宿主调用：带编号发出去，宿主做完用 __parinkReply 回传 ----
  var pending = Object.create(null)
  var nextCall = 1
  function call(method, args) {
    return new Promise(function (resolve, reject) {
      if (!host) { reject(new Error('宿主不可用')); return }
      var id = nextCall++
      pending[id] = { resolve: resolve, reject: reject }
      post('call', { id: id, method: method, args: args || {} })
    })
  }
  // 别的运行时脚本（frame/acu-dice.js）也走这条路，规则由宿主算，页面里只转发。
  window.__parinkCall = call
  window.__parinkReply = function (id, ok, value) {
    var entry = pending[id]
    if (!entry) return
    delete pending[id]
    if (ok) entry.resolve(value)
    else entry.reject(new Error(value))
  }
  // RegExp 转成 /x/i 字符串，函数和 undefined 丢掉，才能过 JSON。
  function plain(value) {
    return value === undefined ? undefined : JSON.parse(JSON.stringify(value, function (key, item) { return item instanceof RegExp ? item.toString() : item }))
  }

  // ---- 生成：宿主请求模型，只回文本，不落楼层 ----
  function generation(method, config) {
    config = config || {}
    var id = config.generation_id || ('parink-' + Date.now() + '-' + nextCall)
    emit(window.iframe_events.GENERATION_STARTED, id)
    return call(method, { config: plain(config) }).then(function (text) {
      if (config.should_stream) emit(window.iframe_events.STREAM_TOKEN_RECEIVED_FULLY, text, id)
      emit(window.iframe_events.GENERATION_ENDED, text, id)
      return text
    })
  }
  window.generate = function (config) { return generation('generate', config) }
  window.generateRaw = function (config) { return generation('generateRaw', config) }
  window.stopGenerationById = window.stopAllGeneration = function () { return false }

  // ---- 世界书：名单随快照同步给，条目读写走宿主 ----
  var books = state.worldbooks && state.worldbooks.char ? state.worldbooks : { names: [], char: { primary: null, additional: [] } }
  function remember(name) { if (books.names.indexOf(name) < 0) books.names.push(name) }
  window.getWorldbookNames = function () { return books.names.slice() }
  window.getGlobalWorldbookNames = function () { return [] }
  window.getCharWorldbookNames = function () { return clone(books.char) }
  window.getChatWorldbookName = function () { return null }
  window.getWorldbook = function (name) { return call('getWorldbook', { name: name }) }
  window.replaceWorldbook = function (name, entries) { return call('replaceWorldbook', { name: name, entries: plain(entries || []) }).then(function () {}) }
  window.updateWorldbookWith = async function (name, updater) {
    var next = await updater(await window.getWorldbook(name))
    return call('replaceWorldbook', { name: name, entries: plain(next || []) })
  }
  window.createWorldbook = async function (name, entries) {
    var created = await call('createWorldbook', { name: name, entries: plain(entries || []) })
    remember(name)
    return created
  }
  window.createOrReplaceWorldbook = async function (name, entries) {
    if (await window.createWorldbook(name, entries)) return true
    await window.replaceWorldbook(name, entries)
    return false
  }
  window.deleteWorldbook = async function (name) {
    var deleted = await call('deleteWorldbook', { name: name })
    books.names = books.names.filter(function (item) { return item !== name })
    return deleted
  }
  window.createWorldbookEntries = async function (name, entries) {
    var list = await window.getWorldbook(name)
    var next = list.reduce(function (max, entry) { return Math.max(max, Number(entry.uid) || 0) }, -1) + 1
    var created = (entries || []).map(function (entry, index) { return Object.assign({}, entry, { uid: next + index }) })
    var worldbook = await call('replaceWorldbook', { name: name, entries: plain(list.concat(created)) })
    var uids = created.map(function (entry) { return entry.uid })
    return { worldbook: worldbook, new_entries: worldbook.filter(function (entry) { return uids.indexOf(entry.uid) >= 0 }) }
  }
  window.deleteWorldbookEntries = async function (name, predicate) {
    var list = await window.getWorldbook(name)
    var deleted = list.filter(function (entry) { return predicate(entry) })
    var worldbook = await call('replaceWorldbook', { name: name, entries: plain(list.filter(function (entry) { return !predicate(entry) })) })
    return { worldbook: worldbook, deleted_entries: deleted }
  }
  window.rebindCharWorldbooks = async function (character, value) {
    var next = { primary: value && value.primary || null, additional: (value && value.additional || []).slice() }
    await call('rebindCharWorldbooks', plain(next))
    books.char = next
    if (next.primary) remember(next.primary)
    next.additional.forEach(remember)
  }

  // ---- 旧版 lorebook 接口（JS-Slash-Runner 已标废弃，老脚本还在用）：按世界书接口换算，只读 ----
  function lorebookEntry(entry, index) {
    var strategy = entry.strategy || {}, position = entry.position || {}, secondary = strategy.keys_secondary || {}
    var recursion = entry.recursion || {}, effect = entry.effect || {}
    return {
      uid: entry.uid, display_index: index, comment: entry.name || '', enabled: !!entry.enabled, type: strategy.type || 'selective',
      position: position.type === 'at_depth' ? 'at_depth_as_' + (position.role || 'system') : position.type,
      depth: position.type === 'at_depth' ? position.depth : null, order: position.order, probability: entry.probability,
      keys: strategy.keys || [], logic: secondary.logic || 'and_any', filters: secondary.keys || [], scan_depth: strategy.scan_depth,
      case_sensitive: 'same_as_global', match_whole_words: 'same_as_global', use_group_scoring: 'same_as_global', automation_id: null,
      exclude_recursion: !!recursion.prevent_incoming, prevent_recursion: !!recursion.prevent_outgoing, delay_until_recursion: recursion.delay_until || false,
      content: entry.content || '', group: '', group_prioritized: false, group_weight: 100,
      sticky: effect.sticky || null, cooldown: effect.cooldown || null, delay: effect.delay || null
    }
  }
  window.getLorebookEntries = async function (name) { return (await window.getWorldbook(name)).map(lorebookEntry) }
  window.getLorebooks = window.getWorldbookNames
  window.getCharLorebooks = function () { return clone(books.char) }
  window.getCurrentCharPrimaryLorebook = function () { return books.char.primary }
  window.getChatLorebook = window.getChatWorldbookName
  var lorebookSettings = { selected_global_lorebooks: [], scan_depth: 2, context_percentage: 100, budget_cap: 0, min_activations: 0, max_depth: 0,
    max_recursion_steps: 0, insertion_strategy: 'character_first', include_names: false, recursive: true, case_sensitive: false,
    match_whole_words: false, use_group_scoring: false, overflow_alert: false }
  window.getLorebookSettings = function () { return clone(lorebookSettings) }
  window.setLorebookSettings = function (settings) { Object.assign(lorebookSettings, clone(settings)) }

  // 预设由 Parink 的模型设置管，这里只报“没有酒馆预设”。
  window.getPresetNames = function () { return [] }
  window.getTavernHelperVersion = window.getFrontendVersion = async function () { return '4.12.0' }
  window.getTavernVersion = async function () { return '1.13.0' }

  // 卡片常把文字填进酒馆的 #send_textarea 再点 #send_but 来发消息；页面里没有这两个元素时给替身，点击就交给宿主发送。
  // 脚本用 .value、$(...).val()、dispatchEvent 三种写法都有，替身要都认。
  var sendBox = {
    id: 'send_textarea', tagName: 'TEXTAREA', className: 'textarea', type: 'textarea',
    value: '', readOnly: false, disabled: false, style: {}, dataset: {},
    dispatchEvent: function () { return true }, focus: function () {}, blur: function () {},
    addEventListener: function () {}, removeEventListener: function () {},
    getAttribute: function () { return null }, setAttribute: function () {}, removeAttribute: function () {},
    getBoundingClientRect: function () { return { x: 0, y: 0, top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0 } },
    scrollIntoView: function () {},
  }
  var sendButton = {
    id: 'send_but', tagName: 'DIV', className: 'mes_send', style: {}, dataset: {},
    addEventListener: function () {}, removeEventListener: function () {},
    dispatchEvent: function () { return true },
    getAttribute: function () { return null }, setAttribute: function () {}, removeAttribute: function () {},
    getBoundingClientRect: function () { return { x: 0, y: 0, top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0 } },
    scrollIntoView: function () {},
    click: function () {
      var text = String(sendBox.value || '').trim()
      sendBox.value = ''
      if (text) post('send', { text: text, trigger: true })
    }
  }
  function shim(id) { return id === 'send_textarea' ? sendBox : id === 'send_but' ? sendButton : null }
  // 三个入口都要认：getElementById、querySelector、$ / jQuery 的 DOM 查询（jQuery 最终走 querySelector）。
  if (typeof Document === 'function') {
    var findById = Document.prototype.getElementById
    Document.prototype.getElementById = function (id) {
      var found = findById.call(this, id)
      if (found) return found
      var stand = shim(id)
      if (stand) return stand
      // 脚本用 querySelector('#send_textarea') 时也要给。
      var queried = this.querySelector ? this.querySelector('#' + id) : null
      return queried || null
    }
    var findOne = Document.prototype.querySelector
    Document.prototype.querySelector = function (selector) {
      var found = findOne.call(this, selector)
      if (found) return found
      if (typeof selector === 'string' && selector.length > 1 && selector[0] === '#') {
        var stand = shim(selector.slice(1))
        if (stand) return stand
      }
      return null
    }
  }

  // 高度跟着内容走。卡片可能 document.open/write 换掉整页（远程加载的外壳），所以盯住当前的 body，换了就重新观察。
  var reported = 0
  var watched = null
  var observer = window.ResizeObserver ? new ResizeObserver(function () { measure() }) : null
  function measure() {
    var body = document.body
    if (!body) return
    if (observer && body !== watched) { observer.disconnect(); observer.observe(body); observer.observe(document.documentElement); watched = body }
    var height = Math.ceil(Math.max(body.scrollHeight, body.getBoundingClientRect().height))
    if (Math.abs(height - reported) > 1) { reported = height; post('resize', { height: height }) }
  }
  document.addEventListener('DOMContentLoaded', function () {
    measure()
    emit(window.iframe_events.MESSAGE_IFRAME_RENDER_ENDED, state.messageId)
  })
  if (typeof setInterval === 'function') setInterval(measure, 500)
  window.addEventListener('load', measure)

  // 酒馆助手的接口也挂在 TavernHelper 上（卡片常写 parent.TavernHelper.xxx）。
  window.TavernHelper = {}
  ;['getChatMessages', 'getLastMessageId', 'getCurrentMessageId', 'getVariables', 'replaceVariables', 'insertOrAssignVariables', 'updateVariablesWith',
    'deleteVariable', 'triggerSlash', 'createChatMessages', 'setChatMessage', 'setChatMessages', 'substitudeMacros', 'substituteMacros', 'getCharacterName',
    'eventOn', 'eventOnce', 'eventOff', 'eventEmit', 'eventMakeFirst', 'eventMakeLast', 'eventRemoveListener', 'eventClearEvent', 'eventClearListener',
    'eventClearAll', 'eventEmitAndWait', 'eventWaitOnce', 'initializeGlobal', 'waitGlobalInitialized', 'generate', 'generateRaw', 'stopGenerationById',
    'stopAllGeneration', 'getWorldbookNames', 'getGlobalWorldbookNames', 'getCharWorldbookNames', 'getChatWorldbookName', 'getWorldbook', 'replaceWorldbook',
    'updateWorldbookWith', 'createWorldbook', 'createOrReplaceWorldbook', 'deleteWorldbook', 'createWorldbookEntries', 'deleteWorldbookEntries',
    'rebindCharWorldbooks', 'getLorebookEntries', 'getLorebooks', 'getCharLorebooks', 'getCurrentCharPrimaryLorebook', 'getChatLorebook',
    'getLorebookSettings', 'setLorebookSettings', 'getPresetNames', 'getTavernHelperVersion', 'getFrontendVersion', 'getTavernVersion',
    'getCurrentCharacterName', 'getCurrentCharacterId', 'getCharacterNames', 'getCharacter', 'getCharData', 'getTavernRegexes',
    'isCharacterTavernRegexesEnabled', 'getScriptTrees', 'replaceCharacter', 'updateCharacterWith', 'createCharacter', 'createOrReplaceCharacter',
    'deleteCharacter', 'replaceTavernRegexes', 'updateTavernRegexesWith', 'replaceScriptTrees', 'updateScriptTreesWith', 'importRawCharacter',
    'importRawWorldbook', 'importRawPreset'].forEach(function (name) { if (typeof window[name] === 'function') window.TavernHelper[name] = window[name] })
})()
