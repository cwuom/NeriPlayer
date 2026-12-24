'use strict'

/**
 * `neri.ui` 里的页面、顶栏按钮和标签
 *
 * 页面由应用来画，脚本只交出一组内容块。内容块里的函数留在这里，交出去的是编号，点到时再按编号找回来。
 * 登记的内容和别的接入点一起进快照，应用画按钮和标签时不需要运行脚本
 */
;(() => {
  const core = globalThis.__neri_core
  const { handlers } = core
  const MAX_DEPTH = 40
  const MIN_INSET = 8
  const MAX_INSET = 64
  const BUTTON_PLACES = ['home.top', 'library.top', 'explore.top', 'player.top', 'playlist.top', 'album.top', 'artist.top']
  const TAB_PLACES = ['library', 'explore']

  core.pages = ({ call, publish, iconOf, requireText, requireFunction }) => {
    const pages = new Map()
    const buttons = new Map()
    const tabs = new Map()
    const views = new Map()

    // ---------- 内容块变成数据 ----------
    const wire = (value, name, keep, depth = 0) => {
      if (typeof value === 'function') return { '@': keep(value) }
      if (name === 'icon') return value == null ? null : iconOf(value)
      if (name === 'params') return value
      if (typeof value !== 'object' || value === null) return value
      if (depth > MAX_DEPTH) throw new TypeError('the content of a page is nested too deeply')
      if (Array.isArray(value)) return value.map((item) => wire(item, null, keep, depth + 1))
      if (typeof value.toJSON === 'function') return value.toJSON()
      return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, wire(item, key, keep, depth + 1)]))
    }

    // 应用画出新的内容之前，用户点到的还是旧的那一版，所以要等应用画过了才放掉，而且多留一版
    const createKeeper = (base) => {
      const made = []
      let next = 1
      const begin = (revision) => made.push({ revision, runs: new Map(), scopes: new Map() })
      const write = (value, name = null, numbers = []) => {
        const { runs } = made.at(-1)
        return wire(value, name, (run) => {
          runs.set(next, run)
          numbers.push(next)
          return next++
        })
      }
      begin(base)
      return {
        find: (number) => made.find(({ runs }) => runs.has(number))?.runs.get(number),
        renew: (revision, value) => {
          begin(revision)
          return write(value)
        },
        /** 只换一处。前一次已经画好了才会来换，所以留着前一次的就够了 */
        replace: (scope, value, name) => {
          const { runs, scopes } = made.at(-1)
          const { now, before } = scopes.get(scope) ?? { now: [], before: [] }
          before.forEach((number) => runs.delete(number))
          const numbers = []
          scopes.set(scope, { now: numbers, before: now })
          return write(value, name, numbers)
        },
        add: (value) => write(value),
        seen: (revision) => {
          const shown = made.findLastIndex((one) => one.revision <= revision)
          if (shown > 1) made.splice(0, shown - 1)
        },
      }
    }

    // 可以只写文字，也可以在数组里写 `条件 && 内容块`
    const blocksOf = (blocks) => blocks.flat(Infinity)
      .filter((block) => block != null && block !== false && block !== '')
      .map((block) => (typeof block === 'string' ? { type: 'text', text: block } : block))
    const describedBy = (value) => {
      if (Array.isArray(value)) return { blocks: value }
      if (typeof value === 'object' && typeof value.type === 'string') return { blocks: [value] }
      if (Array.isArray(value.blocks)) return value
      throw new TypeError('a page needs an array of blocks or { title, blocks, actions }')
    }

    // ---------- 去往别的页面 ----------
    const linkOf = (target, params) => (typeof target === 'string' ? { page: target, params: params ?? {} } : { ...target })
    const openPage = (target, params) => call('ui.openPage', linkOf(target, params))

    // ---------- 一个打开着的页面 ----------
    const createView = (view, id, params, base) => {
      const definition = pages.get(id)
      if (!definition) throw new Error(`there is no page ${id}`)
      const keeper = createKeeper(base)
      // 每次载入各管各的定时和收尾，换成新的一次以后，旧的那次再登记什么都不会混进来
      const startLoad = () => ({ timers: new Set(), cleanups: [], loading: true, over: false, dropped: false })
      let current = startLoad()
      /** 随便放点东西，页面关掉就没了。每次载入拿到的是同一份 */
      const state = {}
      let shown = true
      let closed = false
      let revision = base
      let latest = null
      let answered = null
      let content = null
      let changes = new Map()
      let sending = null

      const contentOf = (value) => {
        if (value == null) return null
        const { title, actions, blocks } = describedBy(value)
        content = null
        changes = new Map()
        revision += 1
        return { revision, ...keeper.renew(revision, { title, actions, blocks: blocksOf(blocks) }) }
      }

      // 前一次还没画完时先攒着，只送最后的样子
      const flush = async () => {
        await null
        try {
          while (!closed && (content || changes.size)) {
            if (content) {
              const next = content
              content = null
              await call('page.show', { view, ...next })
              keeper.seen(next.revision)
            } else {
              const next = [...changes].map(([block, change]) => ({
                id: block,
                change: Object.fromEntries(Object.entries(change).map(([key, value]) => [key, keeper.replace(`${block}/${key}`, value, key)])),
              }))
              changes = new Map()
              await call('page.update', { view, revision, blocks: next })
            }
          }
        } finally {
          sending = null
        }
      }
      const send = () => (sending ??= flush())

      const tidy = (run) => {
        const cleaning = async () => { await run() }
        cleaning().catch((error) => console.error(`${id}:`, error))
      }
      const settle = () => {
        const { timers, cleanups: running, loading } = current
        current.over = true
        current.dropped = loading
        timers.forEach((timer) => timer.stop())
        timers.clear()
        current.cleanups = []
        // 马上就做，等一下再做的话，收拾的就是新一次载入的东西了
        running.forEach(tidy)
      }
      // 连着重新载入几次时只认最后一次，前面的等它的结果
      const load = () => {
        settle()
        const mine = startLoad()
        current = mine
        latest = (async () => {
          const made = await definition.load(params, pageOf(() => mine))
          mine.loading = false
          return mine === current ? contentOf(made) : latest
        })()
        return latest
      }

      // load 拿到的只管那一次载入，内容块里的函数拿到的总是管现在这一次
      const pageOf = (loadOf) => Object.freeze({
        id,
        params,
        state,
        get closed() {
          return closed
        },
        /** 重新运行 load */
        refresh: async () => {
          if (closed) return
          const next = await load()
          if (closed || !next || next === answered) return
          answered = next
          content = next
          await send()
        },
        /** 换掉整页内容 */
        show: async (value) => {
          if (closed || loadOf().dropped) return
          content = contentOf(value)
          await send()
        },
        /** 只改一个内容块里的几项 */
        update: async (block, change) => {
          if (closed || loadOf().dropped) return
          const key = requireText(block, 'block id')
          changes.set(key, { ...changes.get(key), ...change })
          await send()
        },
        open: openPage,
        /** 弹窗里的内容可以带着结果关掉 */
        back: (answer) => call('page.back', { view, answer }),
        /** 页面看得见的时候每隔一段时间做一次，重新载入时从头来 */
        interval: (milliseconds, run) => {
          requireFunction(run, 'run')
          const { timers, over } = loadOf()
          let handle = null
          const timer = {
            start: () => { handle ??= setInterval(run, Number(milliseconds)) },
            stop: () => {
              clearInterval(handle)
              handle = null
            },
          }
          if (!over) timers.add(timer)
          if (shown && !over) timer.start()
          return () => {
            timer.stop()
            timers.delete(timer)
          }
        },
        /** 重新载入之前和页面关掉时执行 */
        cleanup: (run) => {
          requireFunction(run, 'run')
          const { cleanups, over } = loadOf()
          // 用户走了，或者已经换成新的一次载入，load 才做到这里，不会再有人来收拾
          if (over) tidy(run)
          else cleanups.push(run)
        },
      })
      const page = pageOf(() => current)

      return {
        page,
        keeper,
        // 被盖住的时候脚本停了定时，回来时换了新内容，新登记的定时要照现在看不看得见来
        load: async (seen) => {
          shown = seen
          const next = await load()
          answered = next
          return next
        },
        setShown: (visible) => {
          if (shown === visible) return undefined
          shown = visible
          current.timers.forEach((timer) => (visible ? timer.start() : timer.stop()))
          return visible && definition.refreshOnShow ? page.refresh() : undefined
        },
        close: () => {
          closed = true
          settle()
        },
      }
    }

    // 应用打开、下拉刷新和重试时都走这里。脚本重新启动过的话，原来的页面已经不在了，重新建一个
    handlers.set('page.load', ({ view, page, params, revision, shown = true }) => {
      if (!views.has(view)) views.set(view, createView(view, page, params, revision))
      views.get(view).keeper.seen(revision)
      return views.get(view).load(shown)
    })
    // 应用手里的编号可能来自上一次运行，找不到时告诉它重新载入
    const actionOf = ({ view, run, revision }) => {
      const target = views.get(view)
      target?.keeper.seen(revision)
      return { target, action: target?.keeper.find(run) }
    }
    handlers.set('page.run', async (input) => {
      const { target, action } = actionOf(input)
      if (!action) return { gone: true }
      await (input.value === undefined ? action(target.page) : action(input.value, target.page))
      return null
    })
    handlers.set('page.more', async (input) => {
      const { target, action } = actionOf(input)
      if (!action) return { gone: true }
      const answer = await action(input.page, target.page)
      const { items, hasMore } = Array.isArray(answer) ? { items: answer } : answer ?? {}
      return { items: target.keeper.add(items ?? []), hasMore: hasMore === true }
    })
    handlers.set('page.shown', ({ view, shown }) => {
      Promise.resolve(views.get(view)?.setShown(shown)).catch((error) => console.error(error))
    })
    handlers.set('page.close', ({ view }) => {
      views.get(view)?.close()
      views.delete(view)
    })

    // ---------- 登记 ----------
    const insetOf = (value) => {
      const inset = Number(value)
      if (!(inset >= MIN_INSET && inset <= MAX_INSET)) throw new RangeError(`the inset of a page is between ${MIN_INSET} and ${MAX_INSET}: ${value}`)
      return inset
    }
    const registerPage = ({ id, title, icon, description, inset, load, refreshOnShow }) => {
      requireText(id, 'page id')
      pages.set(id, {
        spec: {
          id, title: requireText(title, 'page title'), icon: icon == null ? null : iconOf(icon), description: String(description ?? ''),
          inset: inset == null ? null : insetOf(inset),
        },
        load: requireFunction(load, 'load'),
        refreshOnShow: refreshOnShow === true,
      })
      publish()
    }

    // 不进快照，别处看不到也打不开，只有弹窗拿着它的编号
    let temporaries = 0
    const temporary = (load) => {
      const page = `dialog#${++temporaries}`
      pages.set(page, { spec: null, load, refreshOnShow: false })
      return { target: { page }, forget: () => pages.delete(page) }
    }

    // 以后会有新的位置，旧版应用里只是不显示
    const placeOf = (place, places) => {
      if (!places.includes(place)) console.warn(`there is no place '${place}' in this version, use ${places.join(', ')}`)
      return requireText(place, 'place')
    }
    /** 返回的函数只收回这一次放上去的，后来换上的留着 */
    const put = (group, id, entry) => {
      group.set(id, entry)
      publish()
      return () => {
        if (group.get(id) !== entry) return
        group.delete(id)
        publish()
      }
    }
    const registerButton = ({ id, place, title, icon, badge, page, params, onClick }) => {
      requireText(id, 'button id')
      if (page == null) requireFunction(onClick, 'onClick')
      // 歌单、专辑、歌手和播放页上的按钮收到是在哪一个上面点的
      if (page == null) handlers.set(`bar.${id}`, (on) => onClick(on?.[on.target]))
      return put(buttons, id, {
        id,
        place: placeOf(place, BUTTON_PLACES),
        title: requireText(title, 'button title'),
        icon: icon == null ? null : iconOf(icon),
        badge: badge === true ? '' : badge == null || badge === false ? null : String(badge),
        page: page == null ? null : linkOf(page, params),
      })
    }
    // source 为真时，它代替应用给音源画的那一页，标签的位置、登录提示和往歌单里加歌都还是音源的
    const registerTab = ({ id, place, title, icon, page, params, source }) => {
      const link = linkOf(page, params)
      requireText(link.page, 'tab page')
      // 应用按位置分别认编号，一个位置上的一个编号算一个标签。同一页放在两个位置，后一个不会顶掉前一个
      return put(tabs, `${id ?? link.page} ${place}`, {
        id: id ?? link.page, place: placeOf(place, TAB_PLACES), title: title == null ? null : String(title),
        icon: icon == null ? null : iconOf(icon), page: link, source: source === true,
      })
    }

    return {
      snapshot: () => ({
        pages: [...pages.values()].map(({ spec }) => spec).filter(Boolean), buttons: [...buttons.values()], tabs: [...tabs.values()],
      }),
      page: registerPage, openPage, button: registerButton, tab: registerTab,
      // 下面这几个给 surfaces.js 用
      linkOf, placeOf, put, temporary,
    }
  }
})()
