'use strict'

/**
 * `neri.ui` 里放到应用自己界面上的内容：底部的提示条、首页、别处页面里的一块，以及用内容块拼出来的弹窗
 *
 * 只登记要什么，画在哪里、什么时候收走都由应用决定
 */
;(() => {
  const core = globalThis.__neri_core
  const CARD_PLACES = ['home', 'library', 'explore', 'player', 'playlist', 'album', 'artist', 'settings']

  core.surfaces = ({ call, publish, screens, drawnBy, requireText, requireFunction }) => {
    const cards = new Map()
    let home = null

    // ---------- 提示条 ----------
    const actionOf = (action) => {
      if (action == null) return null
      requireText(action.title, 'action title')
      if (action.page == null && action.url == null) requireFunction(action.onClick, 'onClick')
      return action
    }
    const follow = async ({ page, params, url, onClick }) => {
      if (page != null) await screens.openPage(page, params)
      else if (url != null) await call('ui.open', { url: String(url) })
      await onClick?.()
    }
    const snackbar = async (definition) => {
      const { text, icon, action, duration, tone } = typeof definition === 'object' && definition !== null ? definition : { text: definition }
      const chosen = actionOf(action)
      const end = await call('ui.snackbar', { text: String(text ?? ''), icon: drawnBy(icon), action: chosen?.title, duration, tone })
      if (end !== 'action') return end
      // 提示条已经有了结果，后面没做成是另一回事
      await follow(chosen).catch((error) => console.error('snackbar:', error))
      return end
    }

    // ---------- 首页 ----------
    const namesOf = (value, what) => {
      if (value == null) return []
      if (!Array.isArray(value)) throw new TypeError(`${what} must be an array of section ids`)
      return value.map((id) => requireText(id, `an id in ${what}`))
    }
    const setHome = (value) => {
      const wanted = typeof value === 'string' ? { page: value } : value
      if (wanted != null && wanted.page == null && wanted.order == null && wanted.hidden == null) {
        throw new TypeError('home needs a page, or order and hidden, or null to give it back')
      }
      home = wanted == null ? null : {
        page: wanted.page == null ? null : screens.linkOf(wanted.page, wanted.params),
        order: namesOf(wanted.order, 'order'),
        hidden: namesOf(wanted.hidden, 'hidden'),
      }
      publish()
    }

    // ---------- 应用自己页面里的一块 ----------
    const registerCard = ({ id, place, page, params, title }) => {
      const link = screens.linkOf(page, params)
      requireText(link.page, 'card page')
      const key = id ?? `${place}/${link.page}`
      cards.set(key, { id: key, place: screens.placeOf(place, CARD_PLACES), page: link, title: title == null ? null : String(title) })
      publish()
      return screens.withdraw(cards, key)
    }

    // ---------- 弹窗里的内容块 ----------
    // 和页面走的是同一条路：弹窗开着时有一页临时的内容，关掉就没了
    const dialog = async ({ blocks, ...rest }) => {
      if (blocks == null) return call('ui.dialog', rest)
      const content = screens.temporary((_, page) => (typeof blocks === 'function' ? blocks(page) : blocks))
      try {
        return await call('ui.dialog', { ...rest, page: content.target })
      } finally {
        content.forget()
      }
    }

    return {
      snapshot: () => ({ home, cards: [...cards.values()] }),
      snackbar, dialog, home: setHome, homeSections: () => call('ui.homeSections'), card: registerCard,
    }
  }
})()
