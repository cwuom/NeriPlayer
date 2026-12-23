/**
 * @neri 1
 * @id com.example.platform
 * @name 示例平台
 * @version 1.1.0
 * @author NeriPlayer
 * @description 完整的音源模板：登录和续期、分类搜索、探索、首页、歌手和专辑、媒体库、改歌单、播放和歌词
 * @permission source
 * @permission network api.example.com www.example.com cdn.example.com
 * @permission account
 * @setting {"key":"region","type":"select","title":"内容地区","default":"cn","options":[{"value":"cn","title":"中国大陆"},{"value":"global","title":"全球"}]}
 */

// 安装后会出现在五个地方：
//   设置 → 第三方平台登录：多一张“示例平台”卡片，可以在网页上登录、填写账号，或者扫码
//   探索：多一个“示例平台”标签，内容来自 explore() 和 search()，能按种类搜索、按分类看，点开歌手和专辑
//   首页：登录以后多出 home() 给的分区，用户能移动和隐藏
//   媒体库：多一个“示例平台”标签，列出 playlists() 返回的歌单，还能新建歌单、移出歌曲。任何一首歌的菜单里多一项“添加到示例平台歌单”
//   播放：点任何一首歌时调用 url()，歌词来自 lyric()
//
// 下面的接口是虚构的。换成你自己的服务时，改 BASE、上面的主机名单，以及几个 to 开头的转换函数。

const BASE = 'https://api.example.com'
const PAGE_SIZE = 30

/** 应用的四个音质档位对应到这个平台自己的写法 */
const QUALITY = { standard: 'mp3_128', high: 'mp3_320', lossless: 'flac', hires: 'flac_hi' }

/** 统一的请求入口：带上登录后的 token 和地区，非 2xx 一律当作失败。登录时传 session: null，表示还没有 token */
async function api(path, { params = {}, body, session } = {}) {
  const account = session === undefined ? await neri.account.session() : session
  const query = Object.entries({ region: neri.settings.get('region'), ...params })
    .map(([key, value]) => `${key}=${encodeURIComponent(value)}`)
    .join('&')
  const response = await neri.http.fetch(`${BASE}${path}?${query}`, {
    method: body ? 'POST' : 'GET',
    headers: account ? { Authorization: `Bearer ${account.token}` } : {},
    body,
    timeout: 10000,
  })
  // 登录过才谈得上失效。应用收到 expired() 会调用下面的 refresh，换好以后把刚才的事重做一遍
  if (response.status === 401) throw account ? neri.account.expired() : new Error('请先登录，或者检查账号和密码')
  if (!response.ok) throw new Error(`服务器返回 ${response.status}`)
  return response.json()
}

const toSong = (track) => ({
  // id 存进用户的歌单，以后会原样传回 url() 和 lyric()，请用不会变的编号
  id: String(track.id),
  title: track.title,
  // 歌手和专辑带上编号，歌曲菜单里就能打开他们的页面
  artists: track.artists.map(({ id, name }) => ({ id: String(id), name })),
  album: track.album ? { id: String(track.album.id), title: track.album.title } : '',
  durationMs: track.duration * 1000,
  coverUrl: track.album?.cover,
  badges: track.trial ? ['试听'] : [],
  // 放不了的歌写上原因，点了显示这句话，不会进播放队列
  disabled: track.removed ? '这首歌已经下架' : null,
})

/** 登录和续期都得到同样的内容。应用会加密保存 session，密码不要放进去 */
const toSession = ({ token, refreshToken }) => ({ token, refreshToken })
const toAccount = (result) => ({ name: result.nickname, session: toSession(result) })

const toPlaylist = (list) => ({
  id: String(list.id),
  title: list.title,
  description: list.description ?? '',
  coverUrl: list.cover,
  songCount: list.count,
  creator: list.creator ?? '',
  playCount: list.plays,
  // 收藏的别人的歌单改不了，写 false 以后应用不会提供添加和移出
  editable: list.mine !== false,
})

const toAlbum = (album) => ({
  id: String(album.id),
  title: album.title,
  artist: album.artist ?? '',
  description: album.description ?? '',
  coverUrl: album.cover,
  songCount: album.count,
  date: album.released ?? '',
})

const toArtist = (artist) => ({ id: String(artist.id), name: artist.name, coverUrl: artist.avatar, detail: artist.genre ?? '' })

/** 四种内容各有一个转换函数，搜索、歌手页和分区都按种类来取 */
const CONVERT = { songs: toSong, albums: toAlbum, artists: toArtist, playlists: toPlaylist }

const toPage = (result, type = 'songs') => ({ items: result.items.map((item) => CONVERT[type](item)), hasMore: result.hasMore === true })

/** 首页和探索页的分区。写了 more 的，点标题会用这个 id 调用 exploreMore */
const toSection = (section) => ({
  id: String(section.id), title: section.title, type: section.type, more: section.hasMore === true, items: toPage(section, section.type).items,
})

neri.source({
  name: '示例平台',
  // 标签和歌曲来源上的图标，24 × 24 的路径
  icon: 'M12 3L21 8V16L12 21L3 16V8ZM10 9V15L15 12Z',
  qualities: ['standard', 'high', 'lossless', 'hires'],

  // 网页、表单和扫码三种登录方式，写平台支持的就行，至少写一种
  login: {
    hint: '使用示例平台的账号登录。密码只用来换取登录凭证，不会保存。',

    // 应用打开这个网页，出现名为 sid 的 Cookie 就算登录好了。只收得到 @permission network 里写过的主机的 Cookie
    web: {
      url: 'https://www.example.com/login',
      done: 'sid',
      finish: async ({ cookies }) => toAccount(await api('/login/web', { body: { sid: cookies.sid }, session: null })),
    },

    fields: [
      { key: 'user', title: '用户名', type: 'text' },
      { key: 'password', title: '密码', type: 'password' },
    ],
    async submit({ user, password }) {
      return toAccount(await api('/login', { body: { user, password }, session: null }))
    },

    qr: {
      async create() {
        const { key, url } = await api('/login/qr', { body: {}, session: null })
        return { text: url, ticket: key, hint: '用示例平台的手机应用扫码' }
      },
      // 每 2 秒问一次，回答 'waiting'、'scanned' 或 'expired'，登录好了就返回账号
      async check(key) {
        const result = await api(`/login/qr/${encodeURIComponent(key)}`, { session: null })
        return result.state === 'done' ? toAccount(result) : result.state
      },
    },

    // 登录满 20 小时以后，下一次使用前先续期
    refreshHours: 20,
    async refresh({ refreshToken }) {
      const response = await neri.http.fetch(`${BASE}/login/refresh`, { method: 'POST', body: { refreshToken }, timeout: 8000 })
      // 对方不认了才返回 null，应用会请用户重新登录。断网和服务器出错要抛出来，旧的先留着，过一会儿再试
      if (response.status === 400 || response.status === 401) return null
      if (!response.ok) throw new Error(`服务器返回 ${response.status}`)
      return { session: toSession(response.json()) }
    },
    logout: () => api('/logout', { body: {} }),
  },

  // 搜索结果上方能切换的种类。kind 是用户选中的那一个，返回对应的内容
  searchKinds: ['songs', 'albums', 'artists', 'playlists'],
  search: async (keyword, page, kind) =>
    toPage(await api('/search', { params: { q: keyword, type: kind, page, size: PAGE_SIZE } }), kind),
  // 还没有输入时 text 是空的，这时返回热搜
  suggest: async (text) => (await api('/suggest', { params: { q: text } })).words,

  // 探索页上方的分类。没有选时 tag 是 null，还有下一页时滚到底会接着要
  tags: [{ id: 'pop', title: '流行' }, { id: 'folk', title: '民谣' }, { id: 'classical', title: '古典' }],
  async explore({ tag, page }) {
    const result = await api('/explore', { params: { tag: tag ?? '', page } })
    return { items: result.sections.map(toSection), hasMore: result.hasMore === true }
  },
  async exploreMore(section, page) {
    const result = await api(`/sections/${encodeURIComponent(section)}`, { params: { page, size: PAGE_SIZE } })
    return toPage(result, result.type)
  },

  // 放在首页的分区。用户不一定正在用这个平台，所以没登录时返回空的，不要报错
  async home() {
    if (!(await neri.account.session())) return []
    return (await api('/me/daily')).sections.map(toSection)
  },

  // 歌手页：artist 给头部，artistItems 给下面每个标签的内容
  async artist(id) {
    const info = await api(`/artists/${encodeURIComponent(id)}`)
    return {
      ...toArtist(info),
      backdropUrl: info.banner,
      description: info.bio ?? '',
      facts: [`${info.fans} 位粉丝`, `${info.songs} 首歌`],
      tabs: ['songs', 'albums', { id: 'live', title: '现场', type: 'songs' }],
    }
  },
  artistItems: async (id, tab, page) =>
    toPage(await api(`/artists/${encodeURIComponent(id)}/${tab}`, { params: { page, size: PAGE_SIZE } }), tab === 'albums' ? 'albums' : 'songs'),

  // 专辑和歌单除了歌，还能补全头部的封面、简介和数量
  async album(id, page) {
    const result = await api(`/albums/${encodeURIComponent(id)}`, { params: { page, size: PAGE_SIZE } })
    return { ...toAlbum(result.album), ...toPage(result) }
  },

  async playlists() {
    if (!(await neri.account.session())) return []
    return (await api('/me/playlists')).items.map(toPlaylist)
  },

  async playlist(id, page) {
    const result = await api(`/playlists/${encodeURIComponent(id)}`, { params: { page, size: PAGE_SIZE } })
    return { ...toPlaylist(result.playlist), ...toPage(result) }
  },

  // 有了这三个函数，用户就能在应用里改自己账号的歌单。songs 都是这个音源的歌，别处来的应用已经先用 search 找好了
  create: async (title) => String((await api('/me/playlists', { body: { title } })).id),
  add: (id, songs) => api(`/playlists/${encodeURIComponent(id)}/add`, { body: { tracks: songs.map((song) => song.id) } }),
  remove: (id, songs) => api(`/playlists/${encodeURIComponent(id)}/remove`, { body: { tracks: songs.map((song) => song.id) } }),

  async url(song, quality) {
    const result = await api(`/tracks/${encodeURIComponent(song.id)}/stream`, { params: { quality: QUALITY[quality] } })
    if (!result.url) throw new Error(result.reason ?? '这首歌暂时无法播放')
    return {
      url: result.url,
      mimeType: result.mimeType,
      // 平台可能给不了用户想要的音质，如实写出来，界面会显示实际音质
      quality: Object.keys(QUALITY).find((name) => QUALITY[name] === result.quality) ?? quality,
    }
  },

  async lyric(song) {
    const result = await api(`/tracks/${encodeURIComponent(song.id)}/lyric`)
    return { lyric: result.lrc ?? '', translated: result.translation, romanized: result.romanization }
  },
})
