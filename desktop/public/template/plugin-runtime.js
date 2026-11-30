// Parink 插件运行时（SDK v2）。隔离环境里没有直接访问宿主的通道，按“让出—恢复”驱动：
// 插件 await parink.fetch / parink.ask / parink.chat.* / parink.sheets.* 等时请求先排队，
// __parinkStart / __parinkResume 一旦有请求或处理函数结束就返回；宿主执行完后调 __parinkResume 继续。
(function () {
  const handlers = {}
  const pending = new Map()
  let queue = []
  let nextId = 1
  let effects = []
  let logs = []
  let wake = null
  let state = { finished: true }

  function settle() {
    if (!wake) return
    const w = wake
    wake = null
    Promise.resolve().then(w)
  }

  function request(kind, body) {
    return new Promise((resolve, reject) => {
      const id = nextId++
      pending.set(id, { resolve, reject })
      queue.push(Object.assign({ id, kind }, body || {}))
      settle()
    })
  }

  function text(value) {
    return typeof value === 'string' ? value : JSON.stringify(value)
  }

  const sdk = {
    sdkVersion: 2,
    storage: {},
    config: {},

    on(event, fn) {
      if (typeof fn !== 'function') throw new TypeError('parink.on 的第二个参数要是函数')
      handlers[String(event)] = fn
    },
    tool(name, fn) {
      sdk.on('tool:' + name, fn)
    },
    command(name, fn) {
      const clean = String(name || '').trim().replace(/^\/+/, '').toLowerCase()
      sdk.on('command:' + clean, fn)
    },
    action(id, fn) {
      sdk.on('action:' + String(id || '').trim(), fn)
    },
    strip(id, fn) {
      sdk.on('strip:' + String(id || '').trim(), fn)
    },
    turnNote(id, fn) {
      sdk.on('turnNote:' + String(id || '').trim(), fn)
    },

    // ---- 网络与大模型 ----
    async fetch(url, init) {
      init = init || {}
      const r = await request('fetch', {
        url: String(url),
        method: String(init.method || 'GET').toUpperCase(),
        headers: init.headers || {},
        body: init.body == null ? null : text(init.body),
      })
      return {
        status: r.status,
        ok: r.status >= 200 && r.status < 300,
        headers: r.headers || {},
        text: async () => r.body,
        json: async () => JSON.parse(r.body),
      }
    },
    ask(prompt, options) {
      options = options || {}
      const messages = typeof prompt === 'string' ? [{ role: 'user', content: prompt }] : prompt
      return request('ask', {
        messages,
        system: options.system || null,
        profileId: options.profileId || null,
        temperature: typeof options.temperature === 'number' ? options.temperature : null,
        maxTokens: typeof options.maxTokens === 'number' ? options.maxTokens : null,
      })
    },
    models: {
      list() {
        return request('models.list', {})
      },
    },

    // ---- 按对话隔离存储 ----
    chatStorage: {
      get(key, chatId) {
        return request('chatStorage.get', { key: key == null ? null : String(key), chatId: chatId || null })
      },
      set(key, value, chatId) {
        return request('chatStorage.set', { key: String(key), value, chatId: chatId || null })
      },
      replace(data, chatId) {
        return request('chatStorage.set', { data: data || {}, chatId: chatId || null })
      },
    },

    // ---- 对话与消息 ----
    chat: {
      info(chatId) {
        return request('chat.info', { chatId: chatId || null })
      },
      messages(options) {
        options = options || {}
        return request('chat.messages', {
          chatId: options.chatId || null,
          limit: options.limit,
          offset: options.offset,
          role: options.role || null,
        })
      },
      search(query, options) {
        options = options || {}
        return request('chat.search', {
          chatId: options.chatId || null,
          query: String(query || ''),
          limit: options.limit,
        })
      },
      editMessage(messageId, content) {
        return request('chat.editMessage', { messageId, content: String(content ?? '') })
      },
      appendMessage(role, content, chatId) {
        return request('chat.appendMessage', {
          chatId: chatId || null,
          role: String(role || 'assistant'),
          content: String(content ?? ''),
        })
      },
    },

    // ---- 角色卡与人设 ----
    card: {
      get(options) {
        options = options || {}
        return request('card.get', { chatId: options.chatId || null, cardId: options.cardId || null })
      },
    },
    persona: {
      get() {
        return request('persona.get', {})
      },
    },

    // ---- 世界书 ----
    worldbook: {
      list(options) {
        options = options || {}
        return request('worldbook.list', { chatId: options.chatId || null, cardId: options.cardId || null })
      },
      search(query, options) {
        options = options || {}
        return request('worldbook.search', {
          chatId: options.chatId || null,
          cardId: options.cardId || null,
          query: String(query || ''),
          limit: options.limit,
        })
      },
      get(uid, options) {
        options = options || {}
        return request('worldbook.get', {
          chatId: options.chatId || null,
          cardId: options.cardId || null,
          uid,
        })
      },
      upsert(entry, options) {
        options = options || {}
        return request('worldbook.upsert', {
          chatId: options.chatId || null,
          cardId: options.cardId || null,
          book: options.book || null,
          entry,
        })
      },
    },

    // ---- 记忆表格 ----
    sheets: {
      list(options) {
        options = options || {}
        return request('sheets.list', { chatId: options.chatId || null, cardId: options.cardId || null })
      },
      read(table, chatId) {
        return request('sheets.read', { table: table || null, chatId: chatId || null })
      },
      write(table, rows, chatId) {
        return request('sheets.write', { table: String(table), rows: rows || [], chatId: chatId || null })
      },
    },

    // ---- 楼层变量 (MVU) ----
    variables: {
      get(path, chatId) {
        return request('variables.get', { path: path || null, chatId: chatId || null })
      },
      set(path, value, chatId) {
        return request('variables.set', { path: String(path || ''), value, chatId: chatId || null })
      },
    },

    // ---- 剧情工具（线程与伏笔） ----
    story: {
      get(chatId) {
        return request('story.get', { chatId: chatId || null })
      },
      save(state, chatId) {
        return request('story.save', Object.assign({ chatId: chatId || null }, state || {}))
      },
    },

    // ---- 骰子引擎 ----
    dice: {
      roll(expression) {
        return request('dice.roll', { expression: String(expression || '1d20') })
      },
      check(expression, dc, mode) {
        return request('dice.check', {
          expression: String(expression || '1d20'),
          dc: Number(dc ?? 10),
          mode: mode || 'normal',
        })
      },
    },

    // ---- 交互副作用与日志 ----
    toast(value) { effects.push({ type: 'toast', text: text(value) }) },
    copy(value) { effects.push({ type: 'copy', text: text(value) }) },
    input(value) { effects.push({ type: 'input', text: text(value) }) },
    send(value) { effects.push({ type: 'send', text: text(value) }) },
    log(...args) { if (logs.length < 200) logs.push(args.map(text).join(' ').slice(0, 2000)) },
  }

  globalThis.parink = sdk
  // 旧插件文件里写的是 gorp.：保留同名别名，旧插件不动也能跑。
  globalThis.gorp = sdk
  globalThis.console = { log: sdk.log, info: sdk.log, warn: sdk.log, error: sdk.log, debug: sdk.log }

  function outcome() {
    try {
      if (state.finished) {
        return JSON.stringify({ done: true, ok: state.ok, result: state.result, error: state.error, effects, logs, storage: sdk.storage })
      }
      const requests = queue
      queue = []
      return JSON.stringify({ done: false, requests })
    } catch (e) {
      return JSON.stringify({ done: true, ok: false, error: '结果不能转成 JSON：' + e, effects: [], logs })
    }
  }

  function next() {
    return new Promise(resolve => {
      const check = () => {
        if (state.finished || queue.length) resolve(outcome())
        else wake = check
      }
      check()
    })
  }

  globalThis.__parinkStart = function (event, payload, storage, configText) {
    sdk.storage = JSON.parse(storage || '{}')
    sdk.config = JSON.parse(configText || '{}')
    effects = []
    logs = []
    state = { finished: false }
    const fn = handlers[event]
    if (!fn) {
      state = { finished: true, ok: true, result: null }
      return next()
    }
    const data = JSON.parse(payload)
    Promise.resolve()
      .then(() => {
        if (event.startsWith('tool:')) return fn(data.args, data.ctx)
        if (event.startsWith('command:')) return fn(data.args || '', data)
        return fn(data)
      })
      .then(
        r => { state = { finished: true, ok: true, result: r === undefined ? null : r } },
        e => { state = { finished: true, ok: false, error: String((e && e.message) || e) } },
      )
      .then(() => { if (wake) { const w = wake; wake = null; w() } })
    return next()
  }

  globalThis.__parinkResume = function (responses) {
    for (const r of JSON.parse(responses)) {
      const p = pending.get(r.id)
      if (!p) continue
      pending.delete(r.id)
      if (r.error != null) p.reject(new Error(r.error))
      else p.resolve(r.value)
    }
    return next()
  }
})()
