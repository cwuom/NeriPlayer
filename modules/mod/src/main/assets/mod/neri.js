'use strict'

/**
 * NeriPlayer 模组 API，第 1 级
 *
 * 兼容约定：已经公开的名字、参数和返回值只增不改。要改变行为时提升 API 级别，
 * 并在这里按 boot.api（模组声明的级别）保留旧行为，模组不需要跟着应用更新
 */
;(() => {
  const core = globalThis.__neri_core
  delete globalThis.__neri_core
  const { boot, bytes, handlers } = core

  const EVENTS = ['player.track', 'player.state', 'settings.changed']
  const HOOKS = ['playback.resolve', 'lyrics.load', 'search.results']
  const SOURCE_METHODS = ['search', 'url', 'lyric', 'playlists', 'playlist', 'explore']
  const FEATURES = new Set([
    ...EVENTS, ...HOOKS, ...SOURCE_METHODS.map((name) => `source.${name}`),
    'source.login', 'menu', 'ui.background', 'ui.effect', 'ui.text', 'ui.icon', 'ui.schedule', 'ui.toast',
    'http', 'storage', 'settings', 'player.control', 'crypto', 'bytes', 'zlib',
  ])

  const listeners = new Map()
  const hooks = new Map()
  const menu = new Map()
  const settings = { ...boot.settings }
  const ui = { background: null, effects: {}, texts: {}, icons: {}, schedule: [] }
  let source = null
  let started = false

  // ---------- 声明的内容汇总成一份快照交给应用，应用冷启动时直接用快照，不需要先运行脚本 ----------
  const snapshot = () => ({
    events: [...listeners.keys()],
    hooks: [...hooks.keys()],
    source: source && {
      name: source.name,
      qualities: source.qualities,
      methods: SOURCE_METHODS.filter((name) => typeof source.methods[name] === 'function'),
      login: source.login && { hint: source.login.hint, fields: source.login.fields },
    },
    menu: [...menu.values()].map(({ id, title }) => ({ id, title })),
    ui,
  })
  let publishing = false
  const publish = () => {
    if (!started || publishing) return
    publishing = true
    Promise.resolve().then(() => {
      publishing = false
      core.send('contribute', snapshot())
    })
  }
  handlers.set('started', () => {
    started = true
    core.send('ready', snapshot())
  })

  const requireFunction = (value, what) => {
    if (typeof value !== 'function') throw new TypeError(`${what} must be a function`)
    return value
  }
  const requireText = (value, what) => {
    if (typeof value !== 'string' || value === '') throw new TypeError(`${what} must be a non-empty string`)
    return value
  }

  // ---------- 事件：只通知，不能改变结果 ----------
  const emit = (name, value) => {
    for (const listener of [...(listeners.get(name) ?? [])]) {
      Promise.resolve().then(() => listener(value)).catch((error) => console.error(`${name}:`, error))
    }
  }
  const on = (name, listener) => {
    if (!EVENTS.includes(name)) throw new TypeError(`unknown event: ${name}`)
    requireFunction(listener, 'listener')
    if (!listeners.has(name)) {
      listeners.set(name, new Set())
      if (!handlers.has(name)) handlers.set(name, (value) => emit(name, value))
    }
    listeners.get(name).add(listener)
    publish()
    return () => {
      const group = listeners.get(name)
      if (group?.delete(listener) && group.size === 0) {
        listeners.delete(name)
        publish()
      }
    }
  }

  // ---------- 钩子：返回新值表示替换，返回 undefined 表示不改 ----------
  const hook = (name, handler) => {
    if (!HOOKS.includes(name)) throw new TypeError(`unknown hook: ${name}`)
    requireFunction(handler, 'hook handler')
    if (hooks.has(name)) throw new Error(`${name} is already hooked by this mod`)
    hooks.set(name, handler)
    handlers.set(name, handler)
    publish()
  }

  // ---------- 音源 ----------
  const registerSource = (definition) => {
    if (source) throw new Error('a mod can only register one source')
    const login = definition.login && {
      hint: String(definition.login.hint ?? ''),
      fields: definition.login.fields.map((field) => ({
        key: requireText(field.key, 'login field key'),
        title: String(field.title ?? field.key),
        type: ['text', 'password', 'server'].includes(field.type) ? field.type : 'text',
        placeholder: String(field.placeholder ?? ''),
      })),
    }
    source = {
      name: requireText(definition.name, 'source name'),
      qualities: (definition.qualities ?? []).map(String),
      methods: definition,
      login,
    }
    const bind = (name, call) => {
      if (typeof definition[name] === 'function') handlers.set(`source.${name}`, call)
    }
    bind('search', ({ query, page }) => definition.search(query, page))
    bind('url', async ({ song, quality }) => {
      const result = await definition.url(song, quality)
      return typeof result === 'string' ? { url: result } : result
    })
    bind('lyric', async ({ song }) => {
      const result = await definition.lyric(song)
      return typeof result === 'string' ? { lyric: result } : result
    })
    bind('playlists', () => definition.playlists())
    bind('playlist', ({ id, page }) => definition.playlist(id, page))
    bind('explore', () => definition.explore())
    if (login) {
      requireFunction(definition.login.submit, 'login.submit')
      handlers.set('source.login', async ({ values }) => {
        const account = await definition.login.submit(values)
        if (typeof account?.name !== 'string') throw new Error('login.submit must return { name }')
        return { name: account.name, session: account.session ?? null }
      })
      handlers.set('source.logout', () => definition.login.logout?.())
    }
    publish()
  }

  // ---------- 歌曲菜单 ----------
  const addMenuItem = ({ id, title, onClick }) => {
    requireText(id, 'menu id')
    requireFunction(onClick, 'onClick')
    menu.set(id, { id, title: requireText(title, 'menu title') })
    handlers.set(`menu.${id}`, ({ song }) => onClick(song))
    publish()
  }

  // ---------- 图标 ----------
  // 一段 24×24 的 SVG 路径、一组图层，或者 { layers, selected }
  const layersOf = (value) => (Array.isArray(value) ? value : [value]).map((layer) =>
    ({ ...(typeof layer === 'string' ? { path: layer } : layer) })).map((layer) => {
    requireText(layer.path, 'icon path')
    return layer
  })
  const iconOf = (value) => value?.layers
    ? { layers: layersOf(value.layers), selected: value.selected == null ? null : layersOf(value.selected) }
    : { layers: layersOf(value) }
  const iconsOf = (icons) => Object.fromEntries(Object.entries({ ...icons }).map(([slot, value]) => [slot, iconOf(value)]))

  // ---------- 按日期生效的外观 ----------
  // '2027-02-06' 只算那一天，'12-25' 每年都算，['12-24', '12-26'] 是一段时间
  const DAY = /^(\d{4}-)?(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])$/
  const dateRange = (value) => {
    const [from, to = from] = Array.isArray(value) ? value : [value]
    if (!DAY.test(from) || !DAY.test(to) || from.length !== to.length) {
      throw new TypeError(`dates must look like '12-25', '2027-02-06' or ['12-24', '12-26']: ${JSON.stringify(value)}`)
    }
    return { from, to }
  }
  const setSchedule = (layers) => {
    ui.schedule = [...layers].map(({ dates, background, effects, texts, icons }) => ({
      dates: [...dates].map(dateRange), background: background ?? null, effects: { ...effects }, texts: { ...texts },
      icons: iconsOf(icons),
    }))
    publish()
  }

  // ---------- 网络 ----------
  const fetch = async (url, options = {}) => {
    const message = {
      url: String(url),
      method: String(options.method ?? 'GET').toUpperCase(),
      headers: { ...options.headers },
      timeout: options.timeout,
      binary: options.binary === true,
    }
    const { body } = options
    if (typeof body === 'string') message.body = body
    else if (body instanceof ArrayBuffer || ArrayBuffer.isView(body)) message.bodyBase64 = bytes.toString(body, 'base64')
    else if (body != null) {
      message.body = JSON.stringify(body)
      if (!Object.keys(message.headers).some((name) => name.toLowerCase() === 'content-type')) {
        message.headers['Content-Type'] = 'application/json; charset=utf-8'
      }
    }
    const response = await core.request('http.fetch', message).promise
    const text = () => response.body ?? bytes.toString(bytes.from(response.bodyBase64, 'base64'))
    return {
      ok: response.status >= 200 && response.status < 300,
      status: response.status,
      headers: response.headers,
      url: response.url,
      text,
      json: () => JSON.parse(text()),
      bytes: () => bytes.from(response.bodyBase64 ?? response.body, response.bodyBase64 == null ? 'utf8' : 'base64'),
    }
  }

  const call = (operation, value) => core.request(operation, value).promise

  handlers.set('settings.changed', (next) => {
    Object.assign(settings, next)
    emit('settings.changed', { ...settings })
  })

  const neri = {
    api: boot.hostApi,
    app: { version: boot.appVersion, language: boot.language },
    mod: { ...boot.mod },
    has: (feature) => FEATURES.has(feature),
    on,
    hook,
    source: registerSource,
    menu: addMenuItem,
    http: { fetch },
    storage: {
      get: (key) => call('storage.get', { key: String(key) }),
      set: (key, value) => call('storage.set', { key: String(key), value: value ?? null }),
      remove: (key) => call('storage.remove', { key: String(key) }),
      keys: () => call('storage.keys'),
    },
    settings: {
      get: (key) => settings[key],
      all: () => ({ ...settings }),
      onChange: (listener) => on('settings.changed', listener),
    },
    account: {
      /** 登录时 login.submit 返回的 session，未登录时为 null */
      session: () => call('account.session'),
    },
    player: {
      current: () => call('player.current'),
      play: () => call('player.play'),
      pause: () => call('player.pause'),
      next: () => call('player.next'),
      previous: () => call('player.previous'),
      seek: (positionMs) => call('player.seek', { positionMs: Number(positionMs) }),
    },
    ui: {
      toast: (message) => call('ui.toast', { message: String(message) }),
      background: (definition) => {
        ui.background = definition ?? null
        publish()
      },
      effect: (id, definition) => {
        requireText(id, 'effect id')
        if (definition == null) delete ui.effects[id]
        else ui.effects[id] = definition
        publish()
      },
      text: (language, entries) => {
        requireText(language, 'language')
        ui.texts[language] = { ...entries }
        publish()
      },
      icon: (slot, definition) => {
        requireText(slot, 'icon slot')
        if (definition == null) delete ui.icons[slot]
        else ui.icons[slot] = iconOf(definition)
        publish()
      },
      schedule: setSchedule,
    },
    crypto: {
      md5: (data) => bytes.toString(bytes.digest('md5', data), 'hex'),
      sha1: (data) => bytes.toString(bytes.digest('sha1', data), 'hex'),
      sha256: (data) => bytes.toString(bytes.digest('sha256', data), 'hex'),
      hmacSha256: (key, data) =>
        bytes.toString(bytes.native('hmac.sha256', null, bytes.toBytes(key), bytes.toBytes(data)), 'hex'),
      aesEncrypt: (mode, data, key, iv) => bytes.cipher('encrypt', mode, data, key, iv),
      aesDecrypt: (mode, data, key, iv) => bytes.cipher('decrypt', mode, data, key, iv),
      randomBytes: (size) => bytes.native('random', String(size)),
    },
    bytes: { from: bytes.from, toString: bytes.toString },
    zlib: {
      inflate: (data) => bytes.native('zlib.inflate', null, bytes.toBytes(data)),
      deflate: (data) => bytes.native('zlib.deflate', null, bytes.toBytes(data)),
    },
  }
  core.define('neri', core.markHost(neri))
})()
