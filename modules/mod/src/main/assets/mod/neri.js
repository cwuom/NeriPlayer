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
  const { boot, bytes, handlers, arrivals } = core

  const EVENTS = [
    'player.track', 'player.state', 'player.finished', 'player.completed', 'queue.changed', 'lyrics.line', 'lyrics.word',
    'audio.analysis', 'library.changed', 'library.favorite', 'download.finished', 'settings.changed',
    'player.error', 'player.seeked', 'player.mode', 'player.quality', 'output.changed', 'volume.changed', 'timer.changed',
    'network.changed', 'power.changed', 'app.visible', 'app.theme',
  ]
  const HOOKS = [
    'playback.resolve', 'lyrics.load', 'search.results', 'search.query', 'player.beforePlay', 'player.beforeNext', 'queue.transform',
    'playlist.load', 'recommend.results', 'metadata.load', 'cover.load', 'download.before',
    'queue.ending', 'player.recover', 'playback.quality', 'history.record', 'notification.text', 'share.text', 'download.tags',
  ]
  const SWIPES = ['swipeLeft', 'swipeRight', 'twoFingerTap', 'twoFingerSwipeLeft', 'twoFingerSwipeRight', 'twoFingerSwipeUp', 'twoFingerSwipeDown']
  const GESTURES = {
    cover: ['tap', 'doubleTap', 'longPress', 'drag', ...SWIPES],
    lyrics: ['doubleTap', 'longPress', ...SWIPES],
    player: ['doubleTap', 'longPress', ...SWIPES],
  }
  const SOURCE_METHODS = ['search', 'url', 'lyric', 'playlists', 'playlist', 'explore', 'create', 'add', 'remove']
  // 每种声音环节能写的参数，与应用里的 AudioNodeKind 一致
  const AUDIO_NODES = {
    gain: ['gain'], peak: ['frequency', 'q', 'gain'], lowshelf: ['frequency', 'q', 'gain'], highshelf: ['frequency', 'q', 'gain'],
    lowpass: ['frequency', 'q'], highpass: ['frequency', 'q'], bandpass: ['frequency', 'q'], notch: ['frequency', 'q'],
    delay: ['time', 'feedback', 'tone', 'pingpong'], chorus: ['rate', 'depth', 'delay', 'feedback'],
    reverb: ['decay', 'size', 'damping', 'predelay', 'width'],
    compressor: ['threshold', 'ratio', 'attack', 'release', 'knee', 'makeup'], limiter: ['ceiling', 'release'], saturation: ['drive'],
    tremolo: ['rate', 'depth', 'spread'], width: ['width', 'monoBelow'], balance: ['position'], pan: ['position'],
    channels: ['ll', 'lr', 'rl', 'rr'], crossfeed: ['amount'],
  }
  const FEATURES = new Set([
    ...EVENTS, ...HOOKS, ...SOURCE_METHODS.map((name) => `source.${name}`),
    'source.login', 'source.login.qr', 'source.login.web', 'source.login.refresh', 'account.renew', 'platform', 'songs.closest', 'every', 'menu', 'ui.background', 'ui.effect', 'ui.text', 'ui.icon', 'ui.theme', 'ui.coverMotion', 'ui.schedule',
    'ui.toast', 'ui.dialog', 'ui.sheet', 'ui.progress', 'ui.share', 'http', 'storage', 'settings', 'settings.button', 'player.control', 'player.queue', 'audio.listen',
    'player.lyrics', 'library', 'crypto', 'bytes', 'zlib', 'url', 'server', 'permissions', 'settings.request', 'ui.vibrate', 'player.volume', 'gesture', 'ui.show', 'ui.page', 'ui.button', 'ui.tab',
    'audio.chain', ...Object.keys(AUDIO_NODES).map((type) => `audio.${type}`),
    'history', 'downloads', 'collect', 'library.edit', 'library.saved', 'platform.collections',
  ])

  const listeners = new Map()
  const hooks = new Map()
  const menu = new Map()
  const tasks = new Map()
  let server = null
  const gestures = new Map()
  const settings = { ...boot.settings }
  const ui = { background: null, effects: {}, texts: {}, icons: {}, theme: null, coverMotion: null, schedule: [] }
  let source = null
  let sound = []
  let live = null
  let started = false

  // ---------- 声明的内容汇总成一份快照交给应用，应用冷启动时直接用快照，不需要先运行脚本 ----------
  const snapshot = () => ({
    events: [...listeners.keys()],
    hooks: [...hooks.keys()],
    source: source && {
      name: source.name,
      qualities: source.qualities,
      methods: SOURCE_METHODS.filter((name) => typeof source.methods[name] === 'function'),
      login: source.login,
    },
    menu: [...menu.values()],
    tasks: [...tasks].map(([id, hours]) => ({ id, hours })),
    server,
    audio: sound,
    live: live && live.wanted,
    ui,
    gestures: [...gestures.values()],
    ...screens.snapshot(),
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
  // 平时没有人等，试运行时要等每个监听函数都做完
  const emit = async (name, value) => {
    await Promise.all([...(listeners.get(name) ?? [])].map((listener) =>
      Promise.resolve().then(() => listener(value)).catch((error) => console.error(`${name}:`, error))))
  }

  // 应用在换行、暂停、拖动和变速时各送来一次当前这一行。换行才通知 lyrics.line，逐字的时刻从这里开始数
  let shownLine = null
  arrivals.set('lyrics.line', ({ sentAt, ...line }) => {
    const key = `${line.song.source}|${line.song.id}|${line.index}`
    if (key !== shownLine) emit('lyrics.line', line)
    shownLine = key
  })
  const wordsOf = ({ song, index: lineIndex, text: line, words }) => words.map((word, index) => ({ ...word, index, line, lineIndex, song }))
  let pendingWords = []
  arrivals.set('lyrics.word', ({ sentAt, playing, positionMs, speed, ...line }) => {
    pendingWords.forEach(clearTimeout)
    pendingWords = []
    if (!playing) return
    const position = positionMs + (Date.now() - sentAt) * speed
    pendingWords = wordsOf(line).filter((word) => word.endMs > position)
      .map((word) => setTimeout(() => emit('lyrics.word', word), Math.max(0, (word.startMs - position) / speed)))
  })
  // 试运行每次都算新的一行，字一个接一个地送，都处理完才算完
  const trials = {
    'lyrics.line': ({ sentAt, ...line }) => emit('lyrics.line', line),
    'lyrics.word': async (line) => {
      for (const word of wordsOf(line)) await emit('lyrics.word', word)
    },
  }

  const on = (name, listener) => {
    if (!EVENTS.includes(name)) throw new TypeError(`unknown event: ${name}`)
    requireFunction(listener, 'listener')
    if (!listeners.has(name)) {
      listeners.set(name, new Set())
      if (!handlers.has(name)) handlers.set(name, trials[name] ?? ((value) => emit(name, value)))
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

  const call = (operation, value) => core.request(operation, value).promise

  // ---------- 登录态 ----------
  // 到了时间先续上再用；对方说登录失效时续一次，把没做成的事重做一遍。同时来的请求等的是同一次续期
  const HOUR = 60 * 60 * 1000
  const EXPIRED = 'account-expired'
  const expired = (message = 'the sign-in has expired, please sign in again') => Object.assign(new Error(message), { code: EXPIRED })
  let refresh = null
  let refreshHours = 0
  let dueAt = null
  let renewing = null
  /** reason 是模组自己抛出的那一个，里面的说明要原样给用户看 */
  const giveUp = async (state, reason = expired()) => {
    if (state) await call('account.expire', { at: state.at })
    throw reason
  }
  const renewOnce = async () => {
    const state = await call('account.state')
    if (!state || !refresh) return giveUp(state)
    let next
    try {
      next = await refresh(await call('account.session'))
    } catch (error) {
      if (error?.code !== EXPIRED) throw error
      return giveUp(state, error)
    }
    if (next == null) return giveUp(state)
    if (!('session' in Object(next))) throw new TypeError('login.refresh must return { session } or null')
    dueAt = await call('account.save', { at: state.at, name: next.name ?? null, session: next.session ?? null }) + refreshHours * HOUR
    return next.session
  }
  const renew = () => {
    renewing ??= renewOnce().finally(() => { renewing = null })
    return renewing
  }
  const keepFresh = async () => {
    if (!refreshHours) return
    if (dueAt === null) {
      try {
        dueAt = ((await call('account.state'))?.at ?? Infinity) + refreshHours * HOUR
      } catch (error) {
        // 用户没给登录的权限时，不登录也能做的事照常做
        if (error?.code === 'denied:account') return
        throw error
      }
    }
    if (Date.now() < dueAt) return
    try {
      await renew()
    } catch (error) {
      if (error?.code === EXPIRED) throw error
      // 只是这会儿没续上，旧的多半还能用，过一阵再试
      console.warn('the sign-in could not be renewed yet:', error)
      dueAt = Date.now() + HOUR / 4
    }
  }
  /** 写入的方法 again 为 false：断在半路的那一次说不定已经写进去了，重做会写两遍，所以续好以后让用户自己再试 */
  const signedIn = (run, again = true) => async (input) => {
    await keepFresh()
    let reason
    try {
      return await run(input)
    } catch (error) {
      if (error?.code !== EXPIRED) throw error
      reason = error
    }
    try {
      await renew()
    } catch (error) {
      throw error?.code === EXPIRED ? reason : error
    }
    if (!again) throw Object.assign(new Error('the sign-in was renewed, please try again'), { code: 'account-renewed' })
    // 等回答的时候用户可能换了账号，说失效的是现在这一个，不是换上来的那个
    const state = await call('account.state')
    try {
      return await run(input)
    } catch (error) {
      return error?.code === EXPIRED ? giveUp(state, error) : Promise.reject(error)
    }
  }
  const accountOf = (account, what) => {
    if (typeof account?.name !== 'string' || !account.name.trim()) throw new Error(`${what} must return { name } with the name of the account`)
    return { name: account.name, session: account.session ?? null }
  }
  const registerLogin = (definition) => {
    const { submit, qr, web, logout } = definition
    if (!submit && !qr && !web) throw new TypeError('login needs submit, qr or web')
    if (definition.refresh != null) refresh = requireFunction(definition.refresh, 'login.refresh')
    refreshHours = refresh ? Math.max(0, Number(definition.refreshHours ?? 0)) : 0
    const enter = (name, run) => handlers.set(name, async (input) => {
      dueAt = null
      return run(input)
    })
    if (submit) enter('source.login', async ({ values }) => accountOf(await requireFunction(submit, 'login.submit')(values), 'login.submit'))
    if (qr) {
      requireFunction(qr.create, 'login.qr.create')
      requireFunction(qr.check, 'login.qr.check')
      enter('source.login.qr', async () => {
        const code = await qr.create()
        return typeof code === 'string' ? { text: code, ticket: code } : { ticket: code.text, ...code }
      })
      enter('source.login.check', async (ticket) => {
        const answer = await qr.check(ticket)
        return typeof answer === 'object' && answer !== null ? accountOf(answer, 'login.qr.check') : answer ?? 'waiting'
      })
    }
    if (web) enter('source.login.web', async (page) => accountOf(await requireFunction(web.finish, 'login.web.finish')(page), 'login.web.finish'))
    enter('source.logout', () => logout?.())
    return {
      hint: String(definition.hint ?? ''),
      form: Boolean(submit),
      qr: Boolean(qr),
      web: web ? { url: requireText(web.url, 'login.web.url'), done: [web.done ?? []].flat().map(String) } : null,
      fields: (definition.fields ?? []).map((field) => ({
        key: requireText(field.key, 'login field key'),
        title: String(field.title ?? field.key),
        type: ['text', 'password', 'server'].includes(field.type) ? field.type : 'text',
        placeholder: String(field.placeholder ?? ''),
      })),
    }
  }

  // ---------- 音源 ----------
  const registerSource = (definition) => {
    if (source) throw new Error('a mod can only register one source')
    const login = definition.login ? registerLogin(definition.login) : null
    source = {
      name: requireText(definition.name, 'source name'),
      qualities: (definition.qualities ?? []).map(String),
      methods: definition,
      login,
    }
    const bind = (name, run, again = true) => {
      if (typeof definition[name] === 'function') handlers.set(`source.${name}`, login ? signedIn(run, again) : run)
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
    bind('create', ({ title }) => definition.create(title), false)
    bind('add', ({ id, songs }) => definition.add(id, songs), false)
    bind('remove', ({ id, songs }) => definition.remove(id, songs), false)
    publish()
  }

  // ---------- 每隔几小时做一次 ----------
  const every = ({ id, hours, run }) => {
    requireText(id, 'task id')
    requireFunction(run, 'run')
    if (!(Number(hours) > 0)) throw new TypeError('hours must be a positive number')
    tasks.set(id, Number(hours))
    handlers.set(`task.${id}`, () => run())
    publish()
  }

  // ---------- 开放端口 ----------
  // 监听、密钥和来源检查都在应用里，这里只收到合格的请求。没有请求时脚本可以不在运行
  const METHODS = ['GET', 'HEAD', 'POST', 'PUT', 'PATCH', 'DELETE', 'OPTIONS']
  const routeOf = ([name, run]) => {
    const [method, path] = name.split(' ')
    if (!METHODS.includes(method) || !path?.startsWith('/')) throw new TypeError(`routes look like 'GET /now' or 'POST /songs/:id': ${name}`)
    const names = []
    const pattern = path.split('/').map((part) => {
      if (!part.startsWith(':')) return part.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
      names.push(part.slice(1))
      return '([^/]+)'
    }).join('/')
    return { name, method, names, pattern: new RegExp(`^${pattern}$`), run: requireFunction(run, name) }
  }
  const refused = (status, message) => Object.assign(new Error(message), { status })
  const textOf = (value) => (typeof value === 'string' ? value : JSON.stringify(value) ?? 'null')
  const requestOf = (message, params) => {
    const text = () => message.body ?? bytes.toString(bytes.from(message.bodyBase64, 'base64'))
    return {
      method: message.method,
      path: message.path,
      query: Object.fromEntries(new URLSearchParams(message.query)),
      headers: message.headers,
      remote: message.remote,
      params,
      text,
      json: () => {
        try {
          return JSON.parse(text())
        } catch {
          throw refused(400, 'the body is not JSON')
        }
      },
      form: () => Object.fromEntries(new URLSearchParams(text())),
      bytes: () => bytes.from(message.bodyBase64 ?? message.body, message.bodyBase64 == null ? 'utf8' : 'base64'),
    }
  }
  const CONTENT = {
    json: (value) => ({ type: 'application/json; charset=utf-8', body: JSON.stringify(value) }),
    text: (value) => ({ type: 'text/plain; charset=utf-8', body: String(value) }),
    html: (value) => ({ type: 'text/html; charset=utf-8', body: String(value) }),
    bytes: (value) => ({ type: 'application/octet-stream', bodyBase64: bytes.toString(value, 'base64') }),
  }
  const answerOf = (value) => {
    if (value == null) return { status: 204 }
    if (typeof value === 'string') return { status: 200, ...CONTENT.text(value) }
    const answer = { status: value.status ?? 200, headers: { ...value.headers } }
    if (value.stream != null) return { ...answer, stream: String(value.stream), first: value.data === undefined ? null : textOf(value.data) }
    const kind = Object.keys(CONTENT).find((name) => value[name] !== undefined)
    if (kind) return { ...answer, ...CONTENT[kind](value[kind]), ...(value.type && { type: String(value.type) }) }
    if (value.status !== undefined) return answer
    throw new TypeError('a route returns text, { json }, { html }, { text }, { bytes, type }, { stream }, { status } or nothing')
  }
  const listen = ({ port, lan, open, origins, routes, onRequest }) => {
    if (!Number.isInteger(Number(port)) || port < 1024 || port > 65535) throw new TypeError('port must be a whole number from 1024 to 65535')
    // 写明了的路径先于带参数的
    const table = Object.entries({ ...routes }).map(routeOf).sort((a, b) => a.names.length - b.names.length)
    if (onRequest != null) requireFunction(onRequest, 'onRequest')
    if (!table.length && !onRequest) throw new TypeError('listen needs routes or onRequest')
    const allowed = [origins ?? []].flat().map((origin) => {
      if (!/^https?:\/\/[^/?#\s*]+$/i.test(origin)) throw new TypeError(`origins look like 'https://example.com': ${origin}`)
      return origin.toLowerCase()
    })
    const routeFor = (method, path) => {
      for (const route of table) {
        const found = route.method === method && route.pattern.exec(path)
        if (found) return { run: route.run, params: Object.fromEntries(route.names.map((name, index) => [name, found[index + 1]])) }
      }
      return null
    }
    handlers.set('server.request', async (message) => {
      try {
        // 没有单独写 HEAD 的，交给 GET 那一个
        const route = routeFor(message.method, message.path) ?? (message.method === 'HEAD' ? routeFor('GET', message.path) : null)
        if (route) return answerOf(await route.run(requestOf(message, route.params)))
        return onRequest ? answerOf(await onRequest(requestOf(message, {}))) : { status: 404, ...CONTENT.text('there is nothing here') }
      } catch (error) {
        // 请求本身有问题时把原因告诉对方，其他错误只写进日志
        if (!(error?.status >= 400 && error.status < 500)) throw error
        return { status: error.status, ...CONTENT.text(error.message) }
      }
    })
    server = { port: Number(port), lan: lan === true, open: open === true, origins: allowed, routes: table.map(({ name }) => name) }
    publish()
  }

  // ---------- 正在播放的声音 ----------
  // 应用等这一帧处理完才送下一帧，处理得慢只会少收到几帧，不会越积越多。
  // 从后台回来、重新给了权限、停了又用别的选项听时，应用会从头送起，上一帧可能还没处理完，那就等它，刚送来的这一帧不要了。
  // 哪个函数还在忙单独记着，换一次听也认得
  const hearing = new WeakMap()
  let listens = 0
  const hear = async (listener, frame) => { await listener(frame) }
  handlers.set('audio.frame', async ({ listener: number, ...frame }) => {
    // 路上换了人听，这一帧是按前一次的选项算的；试运行的不写是给谁的
    if (!live || (number != null && number !== live.wanted.listener)) return
    const { listener } = live
    if (hearing.has(listener)) {
      await hearing.get(listener).catch(() => {})
      return
    }
    const turn = hear(listener, frame)
    hearing.set(listener, turn)
    try {
      await turn
    } finally {
      hearing.delete(listener)
    }
  })
  const countOf = (value, fallback, low, high, what) => {
    const count = Math.round(Number(value ?? fallback))
    if (!(count >= low && count <= high)) throw new RangeError(`${what} must be between ${low} and ${high}`)
    return count
  }
  const followSound = (options, listener = options) => {
    requireFunction(listener, 'listener')
    if (live) throw new Error('this mod is already listening, call the function returned by listen first')
    const { bands, fps, waveform, background } = Object(options)
    const mine = {
      listener,
      wanted: {
        bands: countOf(bands, 32, 1, 128, 'bands'),
        fps: countOf(fps, 20, 1, 30, 'fps'),
        waveform: countOf(waveform, 0, 0, 256, 'waveform'),
        background: background === true,
        listener: ++listens,
      },
    }
    live = mine
    publish()
    return () => {
      if (live !== mine) return
      live = null
      publish()
    }
  }
  const listenState = async () => live
    ? call('audio.listenState', { background: live.wanted.background, listener: live.wanted.listener })
    : { live: false, reason: 'idle' }

  // ---------- 播放页上的手势 ----------
  // 用哪些要先说好，手指落下时应用就知道归谁，不用等脚本。封面的拖动动画由应用画，松手才告诉这里往哪边
  const addGesture = ({ area, kind, replace, onGesture }) => {
    if (!Object.hasOwn(GESTURES, area)) throw new TypeError(`gesture area must be one of ${Object.keys(GESTURES).join(', ')}: ${area}`)
    if (!GESTURES[area].includes(kind)) throw new TypeError(`${area} knows ${GESTURES[area].join(', ')}, not ${kind}`)
    requireFunction(onGesture, 'onGesture')
    const id = `${area}.${kind}`
    if (gestures.has(id)) throw new Error(`the gesture ${id} is already used by this mod`)
    gestures.set(id, { area, kind, replace: kind === 'drag' || replace === true })
    handlers.set(`gesture.${id}`, onGesture)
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

  // ---------- 歌曲菜单 ----------
  const addMenuItem = ({ id, title, icon, sources, onClick }) => {
    requireText(id, 'menu id')
    requireFunction(onClick, 'onClick')
    menu.set(id, {
      id, title: requireText(title, 'menu title'), icon: icon == null ? null : iconOf(icon), sources: [sources ?? []].flat().map(String),
    })
    handlers.set(`menu.${id}`, ({ song }) => onClick(song))
    publish()
  }

  // ---------- 页面和顶栏，见 pages.js ----------
  const screens = core.pages({ call, publish, iconOf, requireText, requireFunction })

  // ---------- 主题色 ----------
  const themeOf = (value) => {
    if (value == null) return null
    const theme = typeof value === 'string' ? { color: value } : value
    if (!/^#[\da-f]{6}$/i.test(theme.color)) throw new TypeError(`theme color must look like '#4F6BED': ${theme.color}`)
    return { color: theme.color, followCover: theme.followCover === true }
  }

  // ---------- 换歌时封面怎样过渡 ----------
  // 脚本只交一张表：封面离中间多远时长什么样。拖动和切歌时由应用照着它画每一帧，脚本不用运行
  const COVER_STYLES = ['slide', 'cards', 'stack', 'cube', 'flip', 'flow', 'zoom', 'fade']
  const COVER_TOPS = ['near', 'previous', 'next']
  const COVER_POSE = {
    x: [-4, 4], y: [-4, 4], scale: [0, 4], rotate: [-720, 720], rotateX: [-180, 180], rotateY: [-180, 180],
    alpha: [0, 1], pivotX: [0, 1], pivotY: [0, 1],
  }
  const MAX_COVER_POSES = 16
  const numberOf = (value, [low, high], what) => {
    const number = value == null || typeof value === 'boolean' ? NaN : Number(value)
    if (!(number >= low && number <= high)) throw new RangeError(`${what} must be between ${low} and ${high}`)
    return number
  }
  const wordOf = (value, words, what) => {
    if (value != null && !words.includes(value)) throw new TypeError(`${what} must be one of ${words.join(', ')}: ${value}`)
    return value ?? null
  }
  const coverPoseOf = ([place, pose]) => {
    const at = numberOf(place, [-2, 2], 'the place of a cover pose')
    if (at === 0) throw new RangeError('0 is where the cover rests, a cover pose cannot change it')
    const values = Object.entries({ ...pose }).map(([name, value]) => {
      if (!Object.hasOwn(COVER_POSE, name)) throw new TypeError(`a cover pose takes ${Object.keys(COVER_POSE).join(', ')}, not ${name}`)
      return [name, numberOf(value, COVER_POSE[name], `cover pose ${name}`)]
    })
    return { at, ...Object.fromEntries(values) }
  }
  const coverMotionOf = (value) => {
    if (value == null) return null
    const { style, always, stiffness, damping, top, poses } = typeof value === 'string' ? { style: value } : value
    const places = Object.entries({ ...poses }).map(coverPoseOf)
    if (places.length > MAX_COVER_POSES) throw new RangeError(`a cover motion takes at most ${MAX_COVER_POSES} poses`)
    return {
      style: wordOf(style, COVER_STYLES, 'cover style'), top: wordOf(top, COVER_TOPS, 'top'), always: always === true, poses: places,
      stiffness: stiffness == null ? null : numberOf(stiffness, [40, 2000], 'stiffness'),
      damping: damping == null ? null : numberOf(damping, [0.3, 2], 'damping'),
    }
  }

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
    ui.schedule = [...layers].map(({ dates, background, effects, texts, icons, theme, coverMotion }) => ({
      dates: [...dates].map(dateRange), background: background ?? null, effects: { ...effects }, texts: { ...texts },
      icons: iconsOf(icons), theme: themeOf(theme), coverMotion: coverMotionOf(coverMotion),
    }))
    publish()
  }

  // ---------- 声音处理 ----------
  // 脚本只说要什么，声音由应用在播放线程上算。chain 声明的内容随快照保存，set 只改正在响的
  const MAX_NODES = 16
  const MAX_REVERBS = 2
  const MIXES = {
    mono: [0.5, 0.5, 0.5, 0.5], swap: [0, 1, 1, 0], left: [1, 0, 1, 0], right: [0, 1, 0, 1], side: [0.5, -0.5, 0.5, -0.5],
  }
  const soundValues = (type, { mode, ...given }, what) => {
    if (mode != null && (type !== 'channels' || !MIXES[mode])) throw new TypeError(`${what}: unknown mode ${mode}, use ${Object.keys(MIXES).join(', ')}`)
    const names = [...AUDIO_NODES[type], 'mix', 'enabled']
    const values = mode == null ? {} : Object.fromEntries(MIXES[mode].map((value, index) => [names[index], value]))
    for (const [name, value] of Object.entries(given)) {
      if (!names.includes(name)) throw new TypeError(`${what}: unknown parameter ${name}, ${type} takes ${names.join(', ')}`)
      if (value == null) continue
      const number = typeof value === 'boolean' && name !== 'enabled' && name !== 'pingpong' ? NaN : Number(value)
      if (!Number.isFinite(Math.fround(number))) throw new TypeError(`${what}: ${name} must be a number`)
      values[name] = number
    }
    return values
  }
  const soundNode = ({ type, id, ...given }, index) => {
    if (!Object.hasOwn(AUDIO_NODES, type)) throw new TypeError(`unknown audio node: ${type}, use ${Object.keys(AUDIO_NODES).join(', ')}`)
    const name = id == null ? `${type}${index + 1}` : requireText(id, 'audio node id')
    return { id: name, type, values: soundValues(type, given, name) }
  }
  let tuned = {}
  let tunedAt = 0
  let tuning = null
  // 脚本重新运行以后从头算，应用靠它认出是新的一次
  const soundRun = Math.floor(Math.random() * Number.MAX_SAFE_INTEGER)
  // 同一轮里改几次只送一次，后送的算数
  const sendTuned = () => {
    tuning ??= Promise.resolve().then(() => {
      tuning = null
      return call('audio.set', { run: soundRun, at: ++tunedAt, nodes: tuned })
    })
    return tuning
  }
  const setChain = (nodes) => {
    const next = [nodes ?? []].flat().map(soundNode)
    if (next.length > MAX_NODES) throw new RangeError(`an audio chain takes at most ${MAX_NODES} nodes`)
    if (next.filter(({ type }) => type === 'reverb').length > MAX_REVERBS) throw new RangeError(`an audio chain takes at most ${MAX_REVERBS} reverbs`)
    if (new Set(next.map(({ id }) => id)).size < next.length) throw new TypeError('audio node ids must be different')
    sound = next
    tuned = {}
    publish()
    // 之前临时改过的不再算数；没有权限时声明本来就不生效，不用再报一次
    sendTuned().catch(() => {})
  }
  const tuneNode = (id, params) => {
    const node = sound.find((each) => each.id === id)
    if (!node) throw new TypeError(`there is no audio node ${id}, the chain has ${sound.map((each) => each.id).join(', ') || 'nothing'}`)
    tuned = { ...tuned, [id]: { ...tuned[id], ...soundValues(node.type, { ...params }, id) } }
    return sendTuned()
  }

  // ---------- 网络 ----------
  const fetch = async (url, options = {}) => {
    const message = {
      url: String(url),
      method: String(options.method ?? 'GET').toUpperCase(),
      headers: { ...options.headers },
      timeout: options.timeout,
      binary: options.binary === true,
      redirect: options.redirect,
    }
    const { body } = options
    const contentType = (type) => {
      if (!Object.keys(message.headers).some((name) => name.toLowerCase() === 'content-type')) message.headers['Content-Type'] = type
    }
    if (typeof body === 'string') message.body = body
    else if (body instanceof ArrayBuffer || ArrayBuffer.isView(body)) message.bodyBase64 = bytes.toString(body, 'base64')
    else if (body instanceof URLSearchParams) {
      message.body = body.toString()
      contentType('application/x-www-form-urlencoded; charset=utf-8')
    } else if (body != null) {
      message.body = JSON.stringify(body)
      contentType('application/json; charset=utf-8')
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

  // ---------- 弹窗 ----------
  // 只写一句话就是确认框；列表里的每一项可以只写文字，点了以后得到的就是这段文字
  const drawnBy = (icon) => (icon == null || typeof icon === 'string' ? icon : iconOf(icon))
  const rowsOf = (rows) => (rows ?? []).map((row) =>
    (typeof row === 'object' && row !== null ? { ...row, icon: drawnBy(row.icon) } : { title: String(row), value: row }))
  const dialogOf = (definition) => {
    if (typeof definition !== 'object' || definition === null) return { title: String(definition) }
    const fields = (definition.fields ?? []).map((field) => (field?.type === 'choice' ? { ...field, options: rowsOf(field.options) } : field))
    return { ...definition, icon: drawnBy(definition.icon), items: rowsOf(definition.items), fields, buttons: rowsOf(definition.buttons) }
  }

  // ---------- 进度 ----------
  // 请求挂着多久，弹窗就在多久。撤回请求就是关掉，用户点了取消时应用回答 cancelled
  let progresses = 0
  const progressOf = (definition) => {
    // 换成新的弹窗以后，这一个晚到的更新不能写进去
    const handle = String(++progresses)
    const { onCancel, ...look } = dialogOf(definition)
    let state = 'open'
    let failure = null
    let next = null
    let sending = false
    const request = core.request('ui.progress', { ...look, handle })
    request.promise.then((end) => {
      if (state !== 'open') return
      state = end
      if (end === 'cancelled') onCancel?.()
    }, (error) => {
      if (state !== 'open') return
      state = 'closed'
      failure = error
    })
    const send = async () => {
      sending = true
      try {
        while (next && state === 'open') {
          const step = next
          next = null
          // 弹窗还没打开时应用答的是 false，那就再送一次，这期间改过的部分以新的为准
          if (!(await call('ui.progress.update', { ...step, handle }))) next = { ...step, ...next }
        }
      } catch (error) {
        failure ??= error
      } finally {
        sending = false
      }
    }
    return {
      /** 用户取消以后返回 false，循环里看到就该停下 */
      update: (value, message) => {
        if (failure) {
          const error = failure
          failure = null
          throw error
        }
        if (state !== 'open') return false
        next = { ...next, ...(value === undefined ? {} : { value }), ...(message == null ? {} : { message: String(message) }) }
        if (!sending) send()
        return true
      },
      close: () => {
        if (state !== 'open') return
        state = 'closed'
        core.abort(request.id)
      },
      get cancelled() {
        return state === 'cancelled'
      },
    }
  }

  /** 一首歌、一组歌，或者 player.queue() 这样带 items 的结果都收 */
  const listOf = (songs) => (Array.isArray(songs) ? songs : songs?.items ?? [songs])
  /** 给的是一首歌时只还一个结果，给一组就还一组 */
  const forEachSong = async (operation, songs) => {
    const wanted = listOf(songs)
    const found = wanted.length ? await call(operation, { songs: wanted }) : []
    return Array.isArray(songs) || songs?.items ? found : found[0] ?? null
  }

  // 一页一页读到底。read 收到上一页的 next，第一次是 undefined
  const MAX_COLLECTED = 100_000
  const collect = async (read) => {
    requireFunction(read, 'read')
    const items = []
    let after
    for (;;) {
      const page = await read(after)
      if (!Array.isArray(page?.items)) throw new TypeError('read must return a page with items')
      for (const item of page.items) items.push(item)
      if (items.length > MAX_COLLECTED) throw new Error(`more than ${MAX_COLLECTED} entries, handle them page by page instead`)
      if (page.next == null) return items
      if (page.next === after) throw new Error('read returned the same page twice, pass after on to the call')
      after = page.next
    }
  }
  const history = (operation) => (query = {}) => call(operation, { ...query })
  /** 歌单、专辑或歌手，只留下应用要的几项 */
  const collectionOf = ({ platform, kind, id, title, creator, songCount, coverUrl }) =>
    ({ platform: String(platform), kind: String(kind), id: String(id), title, creator, songCount, coverUrl })
  const hmac = (algorithm, key, data) =>
    bytes.toString(bytes.native(`hmac.${algorithm}`, null, bytes.toBytes(key), bytes.toBytes(data)), 'hex')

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
    gesture: addGesture,
    every,
    server: {
      listen,
      stop: () => {
        server = null
        publish()
      },
      /** { port, local, lan, open, problem }，没有开放端口时为 null */
      address: async () => server && call('server.address', { port: server.port }),
      /** 把 data 发给所有听着 { stream: channel } 的连接，返回发给了几个 */
      push: (channel, data) => call('server.push', { channel: String(channel), data: textOf(data) }),
    },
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
      /** 用户点了 type 是 button 的设置项 */
      onClick: (key, handler) => {
        handlers.set(`button.${requireText(key, 'setting key')}`, () => requireFunction(handler, 'handler')())
      },
      /** 请用户打开一个 type 是 switch 的设置项，返回它现在是不是开着 */
      request: (key, reason) => call('settings.request', { key: String(key), reason: String(reason ?? '') }),
    },
    permissions: {
      /** 'granted' 开着，'denied' 关着，'blocked' 关着而且用户选了不再提示 */
      state: (id) => call('permissions.state', { id: String(id) }),
      /** 请用户打开一项权限，返回它现在是不是开着。不该问的时候不会弹出来，直接返回 false */
      request: (id, reason) => call('permissions.request', { id: String(id), reason: String(reason ?? '') }),
    },
    account: {
      /** 登录时 login.submit 返回的 session，未登录时为 null */
      session: () => call('account.session'),
      /** { name, at, expired }，未登录时为 null */
      state: () => call('account.state'),
      /** 立即续一次，返回新的 session */
      renew,
      /** 抛出它，应用会先续期再重试一次，create、add 和 remove 只续期不重试 */
      expired,
      /** 带着有效的 session 做一件事，失效时自动续期重试。音源的方法本来就是这样，菜单和事件里才需要它 */
      use: (run) => signedIn(async () => requireFunction(run, 'run')(await call('account.session')))(),
    },
    platform: {
      list: () => call('platform.list'),
      playlists: (platform) => call('platform.playlists', { platform: String(platform) }),
      songs: (platform, id) => call('platform.songs', { platform: String(platform), id: String(id) }),
      search: (platform, query) => call('platform.search', { platform: String(platform), query: String(query) }),
      match: async (platform, songs) => {
        const wanted = listOf(songs)
        const found = wanted.length ? await call('platform.match', { platform: String(platform), songs: wanted }) : []
        return Array.isArray(songs) || songs?.items ? found : found[0] ?? null
      },
      create: (platform, title) => call('platform.create', { platform: String(platform), title: String(title) }),
      add: (platform, id, songs) => call('platform.add', { platform: String(platform), id: String(id), songs: listOf(songs) }),
      remove: (platform, id, songs) => call('platform.remove', { platform: String(platform), id: String(id), songs: listOf(songs) }),
      setLiked: (platform, song, liked) => call('platform.setLiked', { platform: String(platform), song, liked: Boolean(liked) }),
      /** 这个平台能读哪几样，collections 和 tracks 的第二个参数从里面选 */
      offers: (platform) => call('platform.offers', { platform: String(platform) }),
      collections: (platform, what) => call('platform.collections', { platform: String(platform), what: String(what) }),
      tracks: (platform, what) => call('platform.tracks', { platform: String(platform), what: String(what) }),
      songsOf: (collection) => call('platform.songsOf', collectionOf(collection)),
      song: (platform, id) => call('platform.song', { platform: String(platform), id: String(id) }),
      lyrics: (song) => call('platform.lyrics', { platform: String(song.source), id: String(song.id) }),
    },
    history: {
      summary: history('history.summary'),
      records: history('history.records'),
      songs: history('history.songs'),
      artists: history('history.artists'),
      albums: history('history.albums'),
      days: history('history.days'),
      of: (songs) => forEachSong('history.of', songs),
    },
    downloads: {
      list: (query = {}) => call('downloads.list', { ...query }),
      has: (songs) => forEachSong('downloads.has', songs),
      start: (songs) => call('downloads.start', { songs: listOf(songs) }),
      delete: (songs) => call('downloads.delete', { songs: listOf(songs) }),
    },
    collect,
    songs: {
      /** 在 candidates 里找最像的一首，返回 { index, score, sure }，都不像时为 null */
      closest: (song, candidates) => call('songs.closest', { song, candidates: listOf(candidates) }),
    },
    player: {
      current: () => call('player.current'),
      queue: () => call('player.queue'),
      lyrics: () => call('player.lyrics'),
      play: () => call('player.play'),
      pause: () => call('player.pause'),
      toggle: () => call('player.toggle'),
      next: () => call('player.next'),
      previous: () => call('player.previous'),
      seek: (positionMs) => call('player.seek', { positionMs: Math.round(Number(positionMs)) }),
      setRepeat: (mode) => call('player.repeat', { mode: String(mode) }),
      setShuffle: (enabled) => call('player.shuffle', { enabled: Boolean(enabled) }),
      setSpeed: (speed) => call('player.speed', { speed: Number(speed) }),
      playSongs: (songs, index = 0) => call('player.playSongs', { songs: listOf(songs), index: Math.trunc(Number(index)) }),
      enqueue: (songs, options = {}) => call('player.enqueue', { songs: listOf(songs), next: options.next === true }),
      skipTo: (index) => call('player.skipTo', { index: Math.trunc(Number(index)) }),
      /** 媒体音量，0 到 1 */
      volume: () => call('player.volume'),
      setVolume: (value) => call('player.setVolume', { value: Number(value) }),
    },
    audio: {
      chain: setChain,
      set: tuneNode,
      clear: () => setChain([]),
      /** { active, reason, cpu, reduction, nodes }，reason 说明为什么现在没有起作用 */
      state: () => call('audio.state'),
      /** 正在播放的声音的频谱、响度和节拍，返回停止的函数 */
      listen: followSound,
      /** { live, reason }，听不到时 reason 说明为什么 */
      listenState,
    },
    library: {
      playlists: () => call('library.playlists'),
      songs: (id) => call('library.songs', { id: String(id) }),
      isFavorite: (song) => call('library.isFavorite', { song }),
      setFavorite: (song, favorite) => call('library.setFavorite', { song, favorite: Boolean(favorite) }),
      create: (title, songs = []) => call('library.create', { title: String(title), songs: listOf(songs) }),
      add: (id, songs) => call('library.add', { id: String(id), songs: listOf(songs) }),
      remove: (id, songs) => call('library.remove', { id: String(id), songs: listOf(songs) }),
      rename: (id, title) => call('library.rename', { id: String(id), title: String(title) }),
      reorder: (id, songs) => call('library.reorder', { id: String(id), songs: listOf(songs) }),
      delete: (id) => call('library.delete', { id: String(id) }),
      saved: (kind) => call('library.saved', { kind: kind ?? null }),
      isSaved: (collection) => call('library.isSaved', collectionOf(collection)),
      savedSongs: (collection) => call('library.savedSongs', collectionOf(collection)),
      save: (collection) => call('library.save', collectionOf(collection)),
      unsave: (collection) => call('library.unsave', collectionOf(collection)),
    },
    ui: {
      toast: (message) => call('ui.toast', { message: String(message) }),
      dialog: (definition) => call('ui.dialog', dialogOf(definition)),
      progress: progressOf,
      copy: (text) => call('ui.copy', { text: String(text) }),
      open: (url) => call('ui.open', { url: String(url) }),
      share: (text) => call('ui.share', { text: String(text) }),
      /** 触感的名字、[{ feel, strength, after }]、{ curve } 或者毫秒数 */
      vibrate: (pattern = 'click') => call('ui.vibrate', { pattern }),
      haptics: () => call('ui.haptics'),
      /** 打开应用自己的一页：player、cover、lyrics 或 queue */
      show: (page) => call('ui.show', { page: String(page) }),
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
      theme: (value) => {
        ui.theme = themeOf(value)
        publish()
      },
      /** 样式的名字，或者 { style, poses, always, top, stiffness, damping } */
      coverMotion: (value) => {
        ui.coverMotion = coverMotionOf(value)
        publish()
      },
      schedule: setSchedule,
      page: screens.page,
      openPage: screens.openPage,
      button: screens.button,
      tab: screens.tab,
    },
    crypto: {
      md5: (data) => bytes.toString(bytes.digest('md5', data), 'hex'),
      sha1: (data) => bytes.toString(bytes.digest('sha1', data), 'hex'),
      sha256: (data) => bytes.toString(bytes.digest('sha256', data), 'hex'),
      sha512: (data) => bytes.toString(bytes.digest('sha512', data), 'hex'),
      hmacSha256: (key, data) => hmac('sha256', key, data),
      hmac: (algorithm, key, data) => hmac(String(algorithm), key, data),
      rsaEncrypt: (publicKey, data, padding = 'pkcs1') => bytes.native(`rsa.${padding}`, String(publicKey), bytes.toBytes(data)),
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
