'use strict'

/**
 * 浏览器里有、引擎没有自带、又不涉及界面的几个：URL、URLSearchParams、TextEncoder、TextDecoder、atob、btoa
 *
 * 洛雪桌面版的脚本跑在浏览器环境里，会直接用它们。不提供 window 和 document，有的脚本看到它们会以为自己在网页里
 */
;(() => {
  const { bytes, define } = globalThis.__neri_core

  const encodePart = (text) => encodeURIComponent(text)
    .replace(/%20/g, '+')
    .replace(/[!'()~]/g, (char) => `%${char.charCodeAt(0).toString(16).toUpperCase()}`)
  const decodePart = (text) => {
    const spaced = text.replace(/\+/g, ' ')
    try {
      return decodeURIComponent(spaced)
    } catch {
      return spaced
    }
  }

  /** 地址的 search 换掉以后，手里拿着旧参数对象的脚本也要看到新内容 */
  let renewParams

  class URLSearchParams {
    static {
      renewParams = (params, text) => { params.#pairs = new URLSearchParams(text).#pairs }
    }

    #pairs = []
    #changed = null

    constructor(init = '', changed = null) {
      if (typeof init === 'object' && init !== null) {
        const pairs = typeof init[Symbol.iterator] === 'function' ? [...init] : Object.entries(init)
        this.#pairs = pairs.map(([name, value]) => [String(name), String(value)])
      } else {
        this.#pairs = String(init).replace(/^\?/, '').split('&').filter(Boolean).map((part) => {
          const at = part.indexOf('=')
          return at < 0 ? [decodePart(part), ''] : [decodePart(part.slice(0, at)), decodePart(part.slice(at + 1))]
        })
      }
      this.#changed = changed
    }

    #replace(pairs) {
      this.#pairs = pairs
      this.#changed?.(this.toString())
    }

    get size() { return this.#pairs.length }
    append(name, value) { this.#replace([...this.#pairs, [String(name), String(value)]]) }
    delete(name) { this.#replace(this.#pairs.filter(([key]) => key !== String(name))) }
    get(name) { return this.#pairs.find(([key]) => key === String(name))?.[1] ?? null }
    getAll(name) { return this.#pairs.filter(([key]) => key === String(name)).map(([, value]) => value) }
    has(name) { return this.#pairs.some(([key]) => key === String(name)) }
    set(name, value) {
      const at = this.#pairs.findIndex(([key]) => key === String(name))
      if (at < 0) return this.append(name, value)
      this.#replace(this.#pairs.filter(([key], index) => index <= at || key !== String(name))
        .map((pair, index) => (index === at ? [pair[0], String(value)] : pair)))
    }
    sort() { this.#replace([...this.#pairs].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))) }
    forEach(callback, self) { this.#pairs.forEach(([name, value]) => callback.call(self, value, name, this)) }
    * entries() { for (const [name, value] of this.#pairs) yield [name, value] }
    * keys() { for (const [name] of this.#pairs) yield name }
    * values() { for (const [, value] of this.#pairs) yield value }
    [Symbol.iterator]() { return this.entries() }
    toString() { return this.#pairs.map(([name, value]) => `${encodePart(name)}=${encodePart(value)}`).join('&') }
  }

  const ABSOLUTE = /^([a-z][a-z\d+.-]*:)\/\/(?:([^/?#@]*)@)?(\[[^\]]*\]|[^/?#:]*)(?::(\d*))?([^?#]*)(\?[^#]*)?(#.*)?$/i
  const DEFAULT_PORTS = { 'http:': '80', 'https:': '443', 'ws:': '80', 'wss:': '443', 'ftp:': '21' }
  const escape = (text) => encodeURI(text).replace(/%25/g, '%').replace(/%5B/g, '[').replace(/%5D/g, ']')

  /** 路径之前的部分，账号也算在内 */
  const siteOf = ({ protocol, username, password, host }) =>
    `${protocol}//${username && `${username}${password && `:${password}`}@`}${host}`

  /** 去掉路径里的 . 和 .. */
  const normalize = (path) => {
    const result = []
    const parts = path.split('/').slice(1)
    parts.forEach((part, index) => {
      if (part === '..') result.pop()
      else if (part !== '.') result.push(part)
      if (index === parts.length - 1 && (part === '.' || part === '..')) result.push('')
    })
    return `/${result.join('/')}`
  }

  const resolve = (input, base) => {
    if (/^[a-z][a-z\d+.-]*:/i.test(input)) return input
    if (base === undefined) throw new TypeError(`Invalid URL: ${input}`)
    const parent = new URL(base)
    const { protocol, pathname, search } = parent
    const site = siteOf(parent)
    if (input.startsWith('//')) return protocol + input
    if (input === '' || input.startsWith('#')) return `${site}${pathname}${search}${input}`
    if (input.startsWith('?')) return `${site}${pathname}${input}`
    return input.startsWith('/') ? site + input : `${site}${pathname.slice(0, pathname.lastIndexOf('/') + 1)}${input}`
  }

  class URL {
    #search = ''
    #params = null

    constructor(input, base) {
      const match = ABSOLUTE.exec(resolve(String(input).trim(), base === undefined ? undefined : String(base)))
      if (!match || (!match[3] && match[1].toLowerCase() !== 'file:')) throw new TypeError(`Invalid URL: ${input}`)
      const [, protocol, user = '', hostname, port = '', path, search = '', hash = ''] = match
      this.protocol = protocol.toLowerCase()
      const at = user.indexOf(':')
      this.username = at < 0 ? user : user.slice(0, at)
      this.password = at < 0 ? '' : user.slice(at + 1)
      this.hostname = hostname.toLowerCase()
      this.port = port === DEFAULT_PORTS[this.protocol] ? '' : port
      this.pathname = normalize(escape(path || '/'))
      this.search = search === '?' ? '' : escape(search)
      this.hash = hash === '#' ? '' : escape(hash)
    }

    static canParse(input, base) {
      try {
        return Boolean(new URL(input, base))
      } catch {
        return false
      }
    }

    get search() { return this.#search }
    set search(value) {
      const text = String(value)
      this.#search = text && !text.startsWith('?') ? `?${text}` : text
      if (this.#params) renewParams(this.#params, this.#search)
    }
    get searchParams() {
      this.#params ??= new URLSearchParams(this.#search, (text) => { this.#search = text && `?${text}` })
      return this.#params
    }
    get host() { return this.port ? `${this.hostname}:${this.port}` : this.hostname }
    get origin() { return `${this.protocol}//${this.host}` }
    get href() { return `${siteOf(this)}${this.pathname}${this.search}${this.hash}` }
    toString() { return this.href }
    toJSON() { return this.href }
  }

  class TextEncoder {
    get encoding() { return 'utf-8' }
    encode(text = '') { return Uint8Array.from(bytes.from(String(text), 'utf8')) }
  }

  class TextDecoder {
    constructor(label = 'utf-8') {
      const encoding = String(label).trim().toLowerCase()
      if (!['utf-8', 'utf8', 'latin1', 'iso-8859-1', 'ascii'].includes(encoding)) {
        throw new RangeError(`The encoding label provided ('${label}') is not supported`)
      }
      this.encoding = encoding.startsWith('utf') ? 'utf-8' : 'windows-1252'
    }

    decode(data = new Uint8Array()) { return bytes.toString(data, this.encoding === 'utf-8' ? 'utf8' : 'latin1') }
  }

  const atob = (text) => bytes.toString(bytes.from(String(text), 'base64'), 'latin1')
  const btoa = (text) => {
    if (/[^\0-\xff]/.test(text)) throw new TypeError('btoa only takes characters up to U+00FF')
    return bytes.toString(bytes.from(String(text), 'latin1'), 'base64')
  }

  for (const [name, value] of Object.entries({ URL, URLSearchParams, TextEncoder, TextDecoder, atob, btoa })) {
    if (typeof globalThis[name] === 'undefined') define(name, value)
  }
})()
