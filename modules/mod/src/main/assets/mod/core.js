'use strict'

/**
 * 每个模组都先执行这份脚本，再执行 neri.js，或者洛雪脚本用的 web.js 和 lx.js，最后才是模组自己的代码
 *
 * 这里不做任何权限判断：权限由主进程逐次核对，脚本改坏这里的对象只会影响它自己
 */
;(() => {
  const host = globalThis.__neri_host
  const nativeBytes = globalThis.__neri_bytes
  const setDispatcher = globalThis.__neri_dispatcher
  delete globalThis.__neri_host
  delete globalThis.__neri_bytes
  delete globalThis.__neri_dispatcher

  const { parse, stringify } = JSON
  const boot = parse(host('boot'))
  const hostFunctions = new WeakSet()

  // 应用一次只收这么长，再长会把整个模组停下来。在这里拦住，只有这一次调用失败
  const MAX_MESSAGE_CHARS = 8 * 1024 * 1024
  const send = (method, value) => {
    const text = value === undefined ? null : stringify(value)
    if (text?.length > MAX_MESSAGE_CHARS) throw new RangeError('this is too much at once, at most 8 MB of JSON')
    return host(method, text)
  }

  const describe = (error) => {
    if (error instanceof Error) return error.message || error.name
    if (typeof error === 'string') return error
    try {
      return stringify(error) ?? String(error)
    } catch {
      return String(error)
    }
  }

  // 模组自己的代码里出错的那个文件和那一行，写代码的人要靠它找问题。应用自己的脚本以 neri: 开头，不算
  const placeOf = (error) => {
    const [, file, line] = /(?<![\w:./-])([\w./-]+\.js):(\d+)/.exec(error?.stack) ?? []
    return { file: file ?? null, line: Number(line ?? 0) }
  }

  // ---------- 字节 ----------
  const toBytes = (input) => {
    if (input instanceof Uint8Array) return input
    if (typeof input === 'string') return nativeBytes('utf8.encode', input)
    if (input instanceof ArrayBuffer) return new Uint8Array(input)
    if (ArrayBuffer.isView(input)) return new Uint8Array(input.buffer, input.byteOffset, input.byteLength)
    if (Array.isArray(input)) return Uint8Array.from(input)
    throw new TypeError('expected a string, an array or binary data')
  }
  const latin1 = (data) => {
    let text = ''
    for (let i = 0; i < data.length; i += 4096) {
      text += String.fromCharCode.apply(null, data.subarray(i, i + 4096))
    }
    return text
  }
  const decode = (input, encoding = 'utf8') => {
    const data = toBytes(input)
    switch (String(encoding).toLowerCase()) {
      case 'utf8':
      case 'utf-8':
        return host('utf8.decode', latin1(data))
      case 'hex':
      case 'base64':
        return latin1(nativeBytes(`${encoding}.encode`.toLowerCase(), null, data))
      case 'latin1':
      case 'binary':
        return latin1(data)
      default:
        throw new TypeError(`unsupported encoding: ${encoding}`)
    }
  }
  const encode = (text, encoding = 'utf8') => {
    if (typeof text !== 'string') return toBytes(text)
    switch (String(encoding).toLowerCase()) {
      case 'utf8':
      case 'utf-8':
        return nativeBytes('utf8.encode', text)
      case 'hex':
        return nativeBytes('hex.decode', text)
      case 'base64':
        return nativeBytes('base64.decode', text)
      case 'latin1':
      case 'binary':
        return Uint8Array.from(text, (char) => char.charCodeAt(0) & 0xff)
      default:
        throw new TypeError(`unsupported encoding: ${encoding}`)
    }
  }
  const digest = (algorithm, data) => nativeBytes(`digest.${algorithm}`, null, toBytes(data))
  const cipher = (operation, mode, data, key, iv) =>
    nativeBytes(`cipher.${operation}`, mode, toBytes(data), toBytes(key), iv == null || iv === '' ? null : toBytes(iv))

  // ---------- 这一轮在替谁做事 ----------
  // 引擎把一件事引出的微任务都跑完，才会接下一件，所以记住这一轮由哪次调用引起，就知道新请求和定时器属于谁。
  // 请求太多时，主进程据此先停掉已经没人等的
  let turn = 0

  // ---------- 定时器 ----------
  const timers = new Map()
  let nextTimer = 1
  const schedule = (callback, delay, args, repeat) => {
    if (typeof callback !== 'function') throw new TypeError('timer callback must be a function')
    const wait = Math.max(0, Number(delay) || 0)
    const id = nextTimer++
    timers.set(id, { callback, args, repeat, call: turn })
    host('timer.set', `${id},${wait},${repeat ? 1 : 0}`)
    return id
  }
  const cancelTimer = (id) => {
    if (timers.delete(id)) host('timer.clear', String(id))
  }
  const fireTimer = (id) => {
    const timer = timers.get(id)
    if (!timer) return
    if (!timer.repeat) timers.delete(id)
    turn = timer.call
    timer.callback(...timer.args)
  }

  // ---------- 向主进程发请求 ----------
  const pending = new Map()
  let nextRequest = 1
  const request = (operation, value) => {
    const id = nextRequest++
    const promise = new Promise((resolve, reject) => pending.set(id, { resolve, reject, call: turn }))
    try {
      send('request', { id, operation, value: value === undefined ? null : value, call: turn })
    } catch (error) {
      const { reject } = pending.get(id)
      pending.delete(id)
      reject(error)
    }
    return { id, promise }
  }
  const settle = ({ id, ok, value, error, code }) => {
    const entry = pending.get(id)
    if (!entry) return
    pending.delete(id)
    turn = entry.call
    if (ok) {
      entry.resolve(value)
      return
    }
    const failure = new Error(error || 'request failed')
    if (code) failure.code = code
    entry.reject(failure)
  }
  const abort = (id, reason = 'aborted') => {
    const entry = pending.get(id)
    if (!entry) return
    pending.delete(id)
    host('abort', String(id))
    const failure = new Error(reason)
    failure.code = 'aborted'
    entry.reject(failure)
  }

  // ---------- 主进程发来的调用 ----------
  const handlers = new Map()
  // 应用只管通知、不等结果时，这里有的先用这里的
  const arrivals = new Map()
  const answer = async ({ id, name, value }) => {
    turn = id
    try {
      const handler = handlers.get(name)
      if (!handler) throw new Error(`nothing handles ${name}`)
      const result = await handler(value)
      send('reply', { id, ok: true, value: result === undefined ? null : result })
    } catch (error) {
      send('reply', { id, ok: false, error: describe(error), ...placeOf(error), code: String((error && error.code) || '') })
    }
  }
  const notify = ({ name, value }) => {
    const handler = arrivals.get(name) ?? handlers.get(name)
    if (handler) handler(value)
  }

  setDispatcher((type, payload) => {
    turn = 0
    switch (type) {
      case 'timer':
        fireTimer(Number(payload))
        return
      case 'settle':
        settle(parse(payload))
        return
      case 'invoke':
        answer(parse(payload))
        return
      case 'event':
        notify(parse(payload))
        return
      case 'started':
        notify({ name: 'started' })
    }
  })

  // ---------- 日志 ----------
  const inspect = (value) => {
    if (typeof value === 'string') return value
    if (value instanceof Error) return value.stack ? `${value}\n${value.stack}` : String(value)
    if (typeof value === 'object' && value !== null) {
      try {
        return stringify(value) ?? String(value)
      } catch {
        return String(value)
      }
    }
    return String(value)
  }
  const logger = (level) => (...values) => {
    host('log', level + values.map(inspect).join(' ').slice(0, 4096))
  }
  const log = logger('i')
  const console = {
    log,
    info: log,
    debug: logger('d'),
    warn: logger('w'),
    error: logger('e'),
    trace: logger('d'),
    group() {},
    groupEnd() {},
  }

  // ---------- 全局对象 ----------
  const markHost = (value, seen = new Set()) => {
    if ((typeof value !== 'object' && typeof value !== 'function') || value === null || seen.has(value)) return value
    seen.add(value)
    if (typeof value === 'function') hostFunctions.add(value)
    for (const key of Object.keys(value)) markHost(value[key], seen)
    return Object.freeze(value)
  }
  const define = (name, value) =>
    Object.defineProperty(globalThis, name, { value, writable: true, configurable: true, enumerable: false })

  define('console', markHost(console))
  define('setTimeout', markHost((callback, delay, ...args) => schedule(callback, delay, args, false)))
  define('setInterval', markHost((callback, delay, ...args) =>
    schedule(callback, Math.max(Number(delay) || 0, boot.minimumInterval), args, true)))
  define('clearTimeout', markHost(cancelTimer))
  define('clearInterval', markHost(cancelTimer))

  const functionToString = Function.prototype.toString
  Object.defineProperty(Function.prototype, 'toString', {
    value: function toString() {
      return hostFunctions.has(this) ? `function ${this.name}() { [native code] }` : functionToString.call(this)
    },
    writable: true,
    configurable: true,
  })

  // 运行的代码必须就是用户安装时那份，不允许再从字符串或网络生成新代码
  const denied = () => {
    throw new EvalError('dynamic code execution is disabled in mods')
  }
  const samples = [function () {}, async function () {}, function* () {}, async function* () {}]
  for (const sample of samples) {
    const prototype = Object.getPrototypeOf(sample)
    const guarded = new Proxy(prototype.constructor, { apply: denied, construct: denied })
    Object.defineProperty(prototype, 'constructor', { value: guarded, writable: false, configurable: false })
  }
  Object.defineProperty(globalThis, 'Function', {
    value: Function.prototype.constructor, writable: false, configurable: false,
  })
  Object.defineProperty(globalThis, 'eval', { value: denied, writable: false, configurable: false })

  define('__neri_core', {
    boot, host, send, request, abort, handlers, arrivals, describe, markHost, define,
    bytes: { from: encode, toString: decode, digest, cipher, native: nativeBytes, toBytes },
  })
})()
