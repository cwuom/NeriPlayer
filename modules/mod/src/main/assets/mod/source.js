'use strict'

/**
 * `neri.source` 和 `neri.account`：一个平台能做的事，以及它的登录
 *
 * [METHODS] 列出平台可以有的全部方法，写了哪些就支持哪些，应用只在支持时才显示对应的界面。
 * 新的方法只往后加，名字公开以后不能改
 */
;(() => {
  const core = globalThis.__neri_core
  const { handlers } = core

  /** 每个方法怎样把应用送来的内容交给脚本 */
  const METHODS = {
    search: (run, { query, page, kind }) => run(query, page, kind ?? 'songs'),
    suggest: (run, { text }) => run(text),
    url: async (run, { song, quality, ...request }) => {
      try {
        const result = await run(song, quality, request)
        return typeof result === 'string' ? { url: result } : result
      } catch (error) {
        // 不让放也是一种回答，原因和按钮要一起带回去，抛出去就只剩一句话
        if (error?.refusal) return { refused: error.refusal }
        throw error
      }
    },
    lyric: async (run, { song }) => {
      const result = await run(song)
      return typeof result === 'string' ? { lyric: result } : result
    },
    explore: (run, query) => run({ tag: null, page: 1, ...query }),
    exploreMore: (run, { section, page }) => run(section, page),
    home: (run) => run(),
    playlists: (run) => run(),
    savedAlbums: (run, { page }) => run(page),
    savedArtists: (run, { page }) => run(page),
    playlist: (run, { id, page }) => run(id, page),
    album: (run, { id, page }) => run(id, page),
    artist: (run, { id }) => run(id),
    artistItems: (run, { id, tab, page }) => run(id, tab, page),
    create: (run, { title }) => run(title),
    add: (run, { id, songs }) => run(id, songs),
    remove: (run, { id, songs }) => run(id, songs),
    rename: (run, { id, title, description }) => run(id, { title, description }),
    delete: (run, { id }) => run(id),
    like: (run, { song, liked }) => run(song, liked),
    liked: (run, { songs }) => run(songs),
    save: (run, { target, saved }) => run(target, saved),
    comments: (run, { target, ...query }) => run(target, query),
    comment: (run, { target, text, replyTo }) => run(target, text, replyTo ?? null),
    likeComment: (run, { target, id, liked }) => run(target, id, liked),
    link: (run, { target }) => run(target),
    open: (run, { url }) => run(url),
    similar: (run, { song }) => run(song),
    radio: (run, query) => run(query),
    played: (run, record) => run(record),
  }
  /** 做到一半断掉时，说不定已经写进去了，重做会写两遍 */
  const ONCE = new Set(['create', 'add', 'remove', 'rename', 'delete', 'comment', 'played'])

  /** 在 url 里抛出它，说明这首歌为什么不能放。只写一句话也行 */
  const refused = (given) => {
    const { reason, message, action, tryLower } = Object(typeof given === 'string' ? { message: given } : given)
    const refusal = {
      reason: String(reason ?? 'unavailable'), message: message == null ? null : String(message), action: action ?? null, tryLower: Boolean(tryLower),
    }
    return Object.assign(new Error(refusal.message ?? `refused: ${refusal.reason}`), { code: 'refused', refusal })
  }

  const create = ({ call, publish, iconOf, requireText, requireFunction, language }) => {
    let source = null

    // ---------- 登录态 ----------
    // 到了时间先续上再用；对方说登录失效时续一次，把没做成的事重做一遍。同时来的请求等的是同一次续期
    const HOUR = 60 * 60 * 1000
    const EXPIRED = 'account-expired'
    const expired = (message = 'the sign-in has expired, please sign in again') => Object.assign(new Error(message), { code: EXPIRED })
    let refresh = null
    let refreshHours = 0
    let dueAt = null
    let renewing = null
    /** 用户每登录一次就变。之前发出去的请求说的是上一个账号，它们失败了不能算在换上来的那个头上，也不能替它重做 */
    let logins = 0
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
      dueAt = await call('account.save', { at: state.at, name: next.name ?? null, session: next.session ?? null, ...cardOf(next) }) + refreshHours * HOUR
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
      const asked = logins
      await keepFresh()
      if (asked !== logins) throw expired('the account has changed')
      let reason
      try {
        return await run(input)
      } catch (error) {
        if (error?.code !== EXPIRED || asked !== logins) throw error
        reason = error
      }
      try {
        await renew()
      } catch (error) {
        throw error?.code === EXPIRED ? reason : error
      }
      if (asked !== logins) throw reason
      if (!again) throw Object.assign(new Error('the sign-in was renewed, please try again'), { code: 'account-renewed' })
      // 等回答的时候用户可能换了账号，说失效的是现在这一个，不是换上来的那个
      const state = await call('account.state')
      try {
        return await run(input)
      } catch (error) {
        return error?.code === EXPIRED ? giveUp(state, error) : Promise.reject(error)
      }
    }
    /** 账号卡片上的内容，写了哪几项就换哪几项 */
    const cardOf = (account) => {
      const card = {}
      for (const key of ['avatarUrl', 'detail', 'badge']) if (key in account) card[key] = account[key] == null ? null : String(account[key])
      if ('expiresAt' in account) card.expiresAt = account.expiresAt == null ? null : new Date(account.expiresAt).getTime()
      return card
    }
    const update = async (account) => {
      const card = cardOf(Object(account))
      const state = await call('account.state')
      if (!state) throw new Error('nobody is signed in')
      await call('account.update', { at: state.at, ...card })
    }
    const accountOf = (account, what) => {
      if (typeof account?.name !== 'string' || !account.name.trim()) throw new Error(`${what} must return { name } with the name of the account`)
      return { name: account.name, session: account.session ?? null, ...cardOf(account) }
    }
    const registerLogin = (definition) => {
      const { submit, qr, web, logout } = definition
      if (!submit && !qr && !web) throw new TypeError('login needs submit, qr or web')
      if (definition.refresh != null) refresh = requireFunction(definition.refresh, 'login.refresh')
      refreshHours = refresh ? Math.max(0, Number(definition.refreshHours ?? 0)) : 0
      const enter = (name, run) => handlers.set(name, async (input) => {
        dueAt = null
        logins += 1
        try {
          return await run(input)
        } finally {
          logins += 1
        }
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
    /** `title` 和 `title:en` 这样的写法，按应用现在的语言取一个 */
    const wordOf = (definition, key) => {
      const own = definition[`${key}:${language}`] ?? definition[`${key}:${String(language).split('-')[0]}`] ?? definition[key]
      return own == null ? null : String(own)
    }
    const kindOf = (kind, types) => {
      if (typeof kind === 'string') return { id: kind, title: null, type: kind }
      const id = requireText(kind?.id, 'kind id')
      const type = kind.type ?? 'songs'
      if (!types.includes(type)) throw new TypeError(`unknown type: ${type}`)
      return { id, title: wordOf(kind, 'title'), type }
    }
    const levelIdOf = (id) => {
      if (!/^[\w.-]{1,40}$/.test(requireText(id, 'quality id'))) throw new TypeError(`a quality id may only have letters, digits, . _ and -: ${id}`)
      return id
    }
    const levelOf = (level) => (typeof level === 'string' ? { id: level } : {
      id: levelIdOf(level?.id), title: requireText(wordOf(level, 'title'), 'quality title'),
      detail: wordOf(level, 'detail'), like: level.like == null ? null : String(level.like),
    })
    const LISTS = ['songs', 'albums', 'artists', 'playlists']
    /** 只写了一个词的（例如 'songs'）没有标题，原样留着 */
    const titled = (item) => (item?.title == null ? item : { ...item, title: wordOf(item, 'title') })
    const sectionOf = (section) => {
      const shown = titled(section)
      if (shown?.more && shown.id == null) console.warn(`section "${shown.title ?? ''}" has more: true but no id, so nobody can open the rest of it`)
      return shown
    }
    const sectionsOf = (answer) => {
      if (Array.isArray(answer)) return answer.map(sectionOf)
      return Array.isArray(answer?.items) ? { ...answer, items: answer.items.map(sectionOf) } : answer
    }
    /** 这几个方法的回答里还有标题，也按语言取一个 */
    const WORDED = {
      explore: sectionsOf,
      home: sectionsOf,
      artist: (page) => (Array.isArray(page?.tabs) ? { ...page, tabs: page.tabs.map(titled) } : page),
    }

    const register = (definition) => {
      if (source) throw new Error('a mod can only register one source')
      const login = definition.login ? registerLogin(definition.login) : null
      const levels = (definition.qualities ?? []).map(levelOf)
      const methods = Object.keys(METHODS).filter((name) => typeof definition[name] === 'function')
      for (const name of methods) {
        const ask = (input) => METHODS[name]((...values) => definition[name](...values), input ?? {})
        const run = WORDED[name] ? async (input) => WORDED[name](await ask(input)) : ask
        handlers.set(`source.${name}`, login ? signedIn(run, !ONCE.has(name)) : run)
      }
      source = {
        name: requireText(wordOf(definition, 'name'), 'source name'),
        icon: definition.icon == null ? null : iconOf(definition.icon),
        qualities: levels.map(({ id }) => id),
        levels: levels.filter(({ title }) => title),
        methods,
        login,
        kinds: (definition.searchKinds ?? []).map((kind) => kindOf(kind, LISTS)),
        tags: (definition.tags ?? []).map((tag) => (typeof tag === 'string' ? { id: tag, title: tag } : { id: String(tag.id), title: requireText(wordOf(tag, 'title'), 'tag title') })),
        linkHosts: [definition.linkHosts ?? []].flat().map(String),
      }
      publish()
    }

    return { snapshot: () => source, register, renew, expired, signedIn, update }
  }

  core.sources = { METHODS: Object.keys(METHODS), create, refused }
})()
