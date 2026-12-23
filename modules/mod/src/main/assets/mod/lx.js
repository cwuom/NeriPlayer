'use strict'

/**
 * 洛雪音乐自定义源（API 2.0.0，mobile 环境）的兼容层
 *
 * 按公开的自定义源文档实现；脚本拿到的对象、回调签名和校验规则与洛雪移动版一致，
 * 桌面版独有的 zlib 也一并提供，两边的脚本都能直接用
 */
;(() => {
  const core = globalThis.__neri_core
  delete globalThis.__neri_core
  const { boot, bytes, handlers } = core

  const EVENT_NAMES = { request: 'request', inited: 'inited', updateAlert: 'updateAlert' }
  const REMOTE_SOURCES = ['kw', 'kg', 'tx', 'wy', 'mg']
  const QUALITIES = ['128k', '320k', 'flac', 'flac24bit']
  const USER_AGENT =
    'Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/69.0.3497.100 Safari/537.36'
  const DEFAULT_TIMEOUT_MS = 15000
  const MAX_TIMEOUT_MS = 60000

  let requestHandler = null
  let initialized = false
  let updateAlertShown = false

  /** 在 Uint8Array 之上补 Buffer.toString(编码)，桌面版脚本常直接这么用 */
  class LxBuffer extends Uint8Array {
    toString(encoding) {
      return bytes.toString(this, encoding)
    }
  }
  const wrap = (data) => new LxBuffer(data.buffer, data.byteOffset, data.byteLength)

  const pem = (key) => {
    if (typeof key !== 'string') throw new Error('Invalid RSA key')
    return key.replace(/-----(BEGIN|END) PUBLIC KEY-----/g, '').replace(/\s+/g, '')
  }

  const utils = {
    crypto: {
      aesEncrypt: (data, mode, key, iv) => wrap(bytes.cipher('encrypt', String(mode), data, key, iv)),
      rsaEncrypt: (data, key) => wrap(bytes.native('rsa.encrypt', pem(key), bytes.toBytes(data))),
      randomBytes: (size) => wrap(bytes.native('random', String(size))),
      md5: (text) => bytes.toString(bytes.digest('md5', text), 'hex'),
    },
    buffer: {
      from: (input, encoding) => wrap(Uint8Array.from(bytes.from(input, encoding))),
      bufToString: (data, format) => {
        if (format === 'binary') return data
        return bytes.toString(typeof data === 'string' ? bytes.from(data, 'latin1') : data, format || 'utf8')
      },
    },
    zlib: {
      inflate: async (data) => wrap(bytes.native('zlib.inflate', null, bytes.toBytes(data))),
      deflate: async (data) => wrap(bytes.native('zlib.deflate', null, bytes.toBytes(data))),
    },
  }

  const formEncode = (form) =>
    Object.entries(form).map(([key, value]) => `${encodeURIComponent(key)}=${encodeURIComponent(value)}`).join('&')

  const isPlainData = (value) =>
    typeof value === 'object' && value !== null && !ArrayBuffer.isView(value) && !(value instanceof ArrayBuffer)

  const buildRequest = (url, options) => {
    const method = String(options.method || 'get').toUpperCase()
    const headers = { 'User-Agent': USER_AGENT, Accept: 'application/json' }
    for (const [name, value] of Object.entries(options.headers || {})) {
      if (value != null) headers[name] = String(value)
    }
    const typeKey = Object.keys(headers).find((name) => name.toLowerCase() === 'content-type')
    const setType = (type) => {
      if (!typeKey) headers['Content-Type'] = type
    }
    const message = { url: String(url), method, headers, binary: options.binary === true }
    const requested = options.timeout
    message.timeout = typeof requested === 'number' && requested > 0
      ? Math.min(requested, MAX_TIMEOUT_MS)
      : DEFAULT_TIMEOUT_MS
    if (method === 'GET' || method === 'HEAD') return message
    if (options.body != null) {
      if (isPlainData(options.body)) {
        const declared = typeKey ? String(headers[typeKey]).toLowerCase() : ''
        if (declared.startsWith('application/x-www-form-urlencoded')) {
          message.body = formEncode(options.body)
        } else {
          setType('application/json')
          message.body = JSON.stringify(options.body)
        }
      } else if (typeof options.body === 'string') {
        setType('application/json')
        message.body = options.body
      } else {
        setType('application/octet-stream')
        message.bodyBase64 = bytes.toString(options.body, 'base64')
      }
    } else if (options.form != null) {
      setType('application/x-www-form-urlencoded')
      message.body = typeof options.form === 'string' ? options.form : formEncode(options.form)
    } else if (options.formData != null) {
      message.multipart = Object.entries(options.formData).map(([name, value]) => [name, String(value)])
      if (typeKey) delete headers[typeKey]
    }
    return message
  }

  const parseBody = (text) => {
    try {
      return JSON.parse(text)
    } catch {
      return text
    }
  }

  /** 桌面版还有 raw 和 bytes，用到的脚本不多，读的时候才转换 */
  const describeResponse = (response, binary) => {
    let data = null
    const raw = () => (data ??= wrap(response.bodyBase64 == null
      ? bytes.from(response.body ?? '', 'utf8')
      : bytes.from(response.bodyBase64, 'base64')))
    const result = {
      statusCode: response.status,
      statusMessage: response.statusText,
      headers: response.headers,
      url: response.url,
      body: binary ? raw() : parseBody(response.body),
    }
    Object.defineProperty(result, 'raw', { get: raw })
    Object.defineProperty(result, 'bytes', { get: () => raw().length })
    return result
  }

  const request = (url, options, callback) => {
    if (typeof options === 'function') {
      callback = options
      options = null
    }
    const message = buildRequest(url, options || {})
    const { id, promise } = core.request('http.fetch', message)
    promise.then(
      (response) => {
        const result = describeResponse(response, message.binary)
        callback(null, result, result.body)
      },
      (error) => {
        if (error.code !== 'aborted') callback(error, null, null)
      },
    )
    return () => core.abort(id)
  }

  const isHttpUrl = (value) => typeof value === 'string' && value.length <= 2048 && /^https?:/.test(value)
  const shortText = (value, limit) => (typeof value === 'string' && value.length < limit ? value : null)
  const verify = (action, value) => {
    if (action !== 'lyric') {
      if (!isHttpUrl(value)) throw new Error('the script did not return an http(s) url')
      return value
    }
    if (typeof value !== 'object' || value === null || typeof value.lyric !== 'string' || value.lyric.length > 51200) {
      throw new Error('the script did not return a lyric')
    }
    return {
      lyric: value.lyric,
      tlyric: shortText(value.tlyric, 51200),
      rlyric: shortText(value.rlyric, 51200),
      lxlyric: shortText(value.lxlyric, 51200),
    }
  }

  handlers.set('lx.request', async ({ source, action, info }) => {
    if (!requestHandler) throw new Error('Request event is not defined')
    return verify(action, await requestHandler.call(globalThis.lx, { source, action, info }))
  })

  const describeSources = (sources) => {
    const result = {}
    for (const key of REMOTE_SOURCES) {
      const declared = sources?.[key]
      if (declared?.type !== 'music' || !declared.actions?.includes('musicUrl')) continue
      const qualities = QUALITIES.filter((quality) => declared.qualitys?.includes(quality))
      if (qualities.length > 0) result[key] = { name: String(declared.name || ''), qualities }
    }
    return result
  }

  const send = async (event, data) => {
    switch (event) {
      case EVENT_NAMES.inited: {
        if (initialized) throw new Error('Script is inited')
        initialized = true
        if (!data) throw new Error('Missing required parameter init info')
        core.send('ready', { lxSources: describeSources(data.sources) })
        return
      }
      case EVENT_NAMES.updateAlert: {
        if (updateAlertShown) throw new Error('The update alert can only be called once.')
        updateAlertShown = true
        if (!data || typeof data.log !== 'string' || data.log === '') throw new Error('log is required.')
        core.send('update', {
          log: data.log.length > 1024 ? `${data.log.slice(0, 1024)}...` : data.log,
          url: isHttpUrl(data.updateUrl) && data.updateUrl.length <= 1024 ? data.updateUrl : null,
        })
        return
      }
      default:
        throw new Error(`The event is not supported: ${event}`)
    }
  }

  const on = async (event, handler) => {
    if (event !== EVENT_NAMES.request) throw new Error(`The event is not supported: ${event}`)
    requestHandler = handler
  }

  core.define('lx', core.markHost({
    EVENT_NAMES,
    request,
    send,
    on,
    utils,
    currentScriptInfo: { ...boot.script },
    version: '2.0.0',
    env: 'mobile',
  }))
})()
