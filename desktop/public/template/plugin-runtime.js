// Parink 插件运行时。隔离环境里没有回调宿主的通道，所以按“让出—恢复”来：
// 插件 await gorp.fetch / gorp.ask 时请求先排队，__gorpStart / __gorpResume 一旦有请求或处理函数结束就返回；
// 宿主做完请求，带着结果调 __gorpResume，插件从 await 处接着跑。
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
      queue.push(Object.assign({ id, kind }, body))
      settle()
    })
  }

  function text(value) {
    return typeof value === 'string' ? value : JSON.stringify(value)
  }

  const gorp = {
    storage: {},
    on(event, fn) {
      if (typeof fn !== 'function') throw new TypeError('gorp.on 的第二个参数要是函数')
      handlers[String(event)] = fn
    },
    tool(name, fn) {
      gorp.on('tool:' + name, fn)
    },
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
      const messages = typeof prompt === 'string' ? [{ role: 'user', content: prompt }] : prompt
      return request('ask', { messages, system: (options && options.system) || null })
    },
    toast(value) { effects.push({ type: 'toast', text: text(value) }) },
    input(value) { effects.push({ type: 'input', text: text(value) }) },
    send(value) { effects.push({ type: 'send', text: text(value) }) },
    log(...args) { if (logs.length < 200) logs.push(args.map(text).join(' ').slice(0, 2000)) },
  }
  globalThis.gorp = gorp
  globalThis.console = { log: gorp.log, info: gorp.log, warn: gorp.log, error: gorp.log, debug: gorp.log }

  function outcome() {
    try {
      if (state.finished) {
        return JSON.stringify({ done: true, ok: state.ok, result: state.result, error: state.error, effects, logs, storage: gorp.storage })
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

  globalThis.__gorpStart = function (event, payload, storage) {
    gorp.storage = JSON.parse(storage || '{}')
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
      .then(() => event.startsWith('tool:') ? fn(data.args, data.ctx) : fn(data))
      .then(
        r => { state = { finished: true, ok: true, result: r === undefined ? null : r } },
        e => { state = { finished: true, ok: false, error: String((e && e.message) || e) } },
      )
      .then(() => { if (wake) { const w = wake; wake = null; w() } })
    return next()
  }

  globalThis.__gorpResume = function (responses) {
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
