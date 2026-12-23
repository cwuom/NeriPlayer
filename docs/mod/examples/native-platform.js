/**
 * @neri 1
 * @id com.example.native-platform
 * @name 示例音乐
 * @name:en Sample Music
 * @version 1.0.0
 * @author NeriPlayer
 * @description 用起来和自带平台一样的音源：自己的音质、试听和会员提示、首页推荐、专辑和歌手页、喜欢、评论、分享、漫游
 * @description:en A source that feels built in: its own quality levels, previews and membership notes, Home sections, album and artist pages, likes, comments, links and radio
 * @color #2F7D6B
 * @icon M4 13V11H6V13ZM8 17V7H10V17ZM12 21V3H14V21ZM16 16V8H18V16ZM20 13V11H22V13Z
 * @permission source
 * @permission account
 * @permission network api.example.com www.example.com img.example.com media.example.com
 * @permission ui.toast
 * @setting {"key":"saveData","type":"switch","title":"用移动网络时不放太大的文件","title:en":"No large files on mobile data","description":"超过 60 MB 就换低一档的音质，下载不受影响","description:en":"Above 60 MB the next lower quality is played. Downloads are not affected","default":true}
 */

// 每一段为什么这样写，见 docs/mod/native-platform.md。那篇教程按用户看到的顺序讲，可以对照着看
// 服务器是虚构的，它回答的内容写在用到的地方旁边。换成你自己的服务，先改 api() 和几个 to 开头的函数

const API = 'https://api.example.com'
const SITE = 'https://www.example.com'
const ICON = 'M4 13V11H6V13ZM8 17V7H10V17ZM12 21V3H14V21ZM16 16V8H18V16ZM20 13V11H22V13Z'
const LARGE_FILE = 60 * 1024 * 1024

const encode = encodeURIComponent

/** 所有请求都从这里走。错误分清楚种类，应用才知道该续期、该再试一次，还是该告诉用户 */
async function api(path, { query = {}, body, signedIn = true } = {}) {
  // 用户没给登录的权限时也会出错，当作没有登录，不登录也能听的照样能听
  const session = signedIn ? await neri.account.session().catch(() => null) : null
  const response = await neri.http.fetch(`${API}${path}?${new URLSearchParams(query)}`, {
    method: body ? 'POST' : 'GET',
    headers: session ? { Authorization: `Bearer ${session.token}` } : {},
    body,
    timeout: 10000,
  })
  if (response.status === 401) {
    if (!signedIn) throw new Error('账号或者密码不对')
    // 应用收到 expired() 会去调用 login.refresh，换好以后把刚才的事重做一遍，用户什么都不会看到
    throw session ? neri.account.expired() : refuse('login')
  }
  if (response.status === 429) throw refuse('busy')
  // 写了 network 就和断网一样对待：播放时应用会自己再试几次，不会马上跳到下一首
  if (response.status >= 500) throw Object.assign(new Error('服务器正忙，过一会儿再试'), { code: 'network' })
  if (!response.ok) throw new Error(`服务器返回 ${response.status}`)
  return response.json()
}

/** 应用底部的提示，和应用自己的长得一样。不等它消失，它出了错也不影响正在做的事 */
const tell = (snackbar) => void neri.ui.snackbar(snackbar).catch((error) => console.warn(error))

// ---------- 为什么不能放 ----------
// 服务器只说缺什么，怎么对用户说、给什么按钮由这里决定。应用不认识会员，也不会替你判断

const PLANS = { title: '了解会员', url: `${SITE}/plans` }
const REASONS = {
  // 写 login 就行，“去登录”的按钮由应用来加
  login: { reason: 'login', message: '登录以后才能听' },
  // 缺的只是这一档音质，低一档还能放，所以让应用自己往下试
  level: { reason: 'member', message: '这一档音质要开通会员', action: PLANS, tryLower: true },
  plan: { reason: 'member', message: '这首歌要开通会员', action: PLANS },
  buy: { reason: 'purchase', message: '这张专辑要单独购买', action: { title: '看看专辑', url: `${SITE}/store` } },
  region: { reason: 'region', message: '你所在的地区还没有上线这首歌' },
  gone: { reason: 'unavailable', message: '这首歌已经下架了' },
  busy: { reason: 'limit', message: '请求太频繁了，过一会儿再试' },
}
const refuse = (need) => neri.source.refused(REASONS[need] ?? { message: '这首歌暂时放不了' })

// ---------- 把服务器的内容换成应用认识的样子 ----------

const toLink = ({ id, name }) => ({ id: String(id), name })

const toSong = (song) => ({
  // id 会存进用户的歌单，以后原样传回来，要用不会变的编号
  id: String(song.id),
  title: song.title,
  // 歌手和专辑带上 id，菜单和播放页里就有“查看歌手”和“查看专辑”
  artists: song.artists.map(toLink),
  album: song.album && { id: String(song.album.id), title: song.album.title },
  coverUrl: song.cover,
  durationMs: song.seconds * 1000,
  // 写什么字由你决定，最多三个。应用只负责画出来
  badges: [song.need === 'plan' && '会员', song.need === 'buy' && '购买', song.master && { text: '母带', tone: 'tertiary' }].filter(Boolean),
  // 写了原因的歌显示成灰色，点了会说出原因，不会白白去要地址
  disabled: song.need === 'gone' ? REASONS.gone.message : undefined,
})

const toAlbum = (album) => ({
  id: String(album.id),
  title: album.title,
  artists: album.artists.map(toLink),
  coverUrl: album.cover,
  description: album.about,
  songCount: album.count,
  date: album.date,
})

const toArtist = (artist) => ({ id: String(artist.id), name: artist.name, coverUrl: artist.photo, detail: `${artist.albums} 张专辑` })

const toPlaylist = (list) => ({
  id: String(list.id),
  title: list.title,
  coverUrl: list.cover,
  description: list.about,
  songCount: list.count,
  creator: list.owner,
  playCount: list.plays,
  // 别人的歌单改不了，写 false 以后应用不会提供添加和移出
  editable: list.mine === true,
  saved: list.saved,
  group: list.mine ? '我创建的' : '我收藏的',
})

const toComment = (comment) => ({
  id: String(comment.id),
  author: { id: String(comment.user.id), name: comment.user.name, avatarUrl: comment.user.photo },
  text: comment.text,
  time: comment.at,
  likes: comment.likes,
  liked: comment.liked,
  replyCount: comment.replies,
})

const TO = { songs: toSong, albums: toAlbum, artists: toArtist, playlists: toPlaylist, lyrics: toSong }
/** 服务器的列表都是 { items, more }。hasMore 写错的话，不是翻不到第二页，就是一直在加载 */
const toPage = (result, type) => ({ items: result.items.map(TO[type]), hasMore: result.more === true })

// ---------- 账号 ----------

/** 账号卡片上的几项。登录、续期和打开媒体库时都换成最新的 */
const toCard = (user) => ({
  avatarUrl: user.photo,
  detail: `${user.followers} 位粉丝`,
  badge: user.plan?.name ?? null,
  // 毫秒，或者 '2027-01-02T00:00:00Z' 这样的日期。到了以后应用自己把标记拿掉
  expiresAt: user.plan?.until ?? null,
})

/** session 由应用加密保存。只放换来的凭证，不要放密码 */
const toAccount = ({ token, renewal, user }) => ({ name: user.name, session: { token, renewal }, ...toCard(user) })

const login = {
  hint: '密码只用来换取登录凭证，不会保存。',
  // 表单、扫码和网页三种可以都写，另外两种的写法见 platform-source.js
  fields: [
    { key: 'user', title: '手机号或邮箱', type: 'text' },
    { key: 'password', title: '密码', type: 'password' },
  ],
  submit: async (body) => toAccount(await api('/session', { body, signedIn: false })),

  // 凭证 24 小时失效，满 20 小时以后，下一次用到之前先换新的
  refreshHours: 20,
  async refresh({ renewal }) {
    const response = await neri.http.fetch(`${API}/session/renew`, { method: 'POST', body: { renewal }, timeout: 8000 })
    // 只有对方明确不认了才返回 null，这时用户要重新登录。断网和服务器出错要抛出来，旧的先留着，过一会儿再续
    if (response.status === 401) return null
    if (!response.ok) throw new Error(`服务器返回 ${response.status}`)
    return toAccount(response.json())
  },
  logout: () => api('/session/end', { body: {} }),
}

// ---------- 平台 ----------
// 写了哪个方法，应用里就多出哪个功能，没写的不会出现。先写 search、url 和 lyric 就能用，其余的一个一个加

const target = ({ type, id }) => `/${type}s/${encode(id)}`

neri.source({
  name: '示例音乐',
  icon: ICON,
  login,

  // 从低到高。四个通用的写名字就行，自己的要写标题。like 是说它相当于通用的哪一档
  qualities: [
    { id: 'compact', title: '省流量', 'title:en': 'Data saver', detail: '64 kbps Opus' },
    'standard', 'high', 'lossless',
    { id: 'master', title: '录音室母带', 'title:en': 'Studio master', detail: '192 kHz / 24 bit', like: 'hires' },
  ],

  // reason 是为什么来要：play 用户正等着，next 准备下一首，refresh 旧地址到期了，download 下载，cast 投到别的设备
  async url(song, quality, { reason, network, rejected }) {
    const query = { level: quality, reason }
    // 上一个地址放不出来，请服务器换一台给，不然多半又拿到同一个
    if (rejected) query.avoid = new URL(rejected.url).host
    // { url, level, levels, need, clip: { from, to }, seconds, bytes, md5, codec, kbps, hz, bits }
    const file = await api(`/songs/${encode(song.id)}/file`, { query })

    // 缺会员但是给了片段，就先放片段，并且说清楚这不是整首
    const { need, clip } = file
    if (need && !clip) throw refuse(need)
    if (network === 'cellular' && reason !== 'download' && file.bytes > LARGE_FILE && neri.settings.get('saveData')) {
      throw neri.source.refused({ reason: 'data', message: '这一档的文件太大，正在用移动网络', tryLower: true })
    }
    return {
      url: file.url,
      // 给不了用户想要的那一档时如实说，界面上显示的是这里写的
      quality: file.level,
      available: file.levels,
      preview: clip && { startMs: clip.from * 1000, endMs: clip.to * 1000 },
      notice: clip && { text: `正在试听，${REASONS[need]?.message ?? '完整版暂时放不了'}`, action: REASONS[need]?.action },
      // 地址能用多久。写了以后，应用会在到期之前换新的，暂停很久再继续也不会断
      expiresInMs: file.seconds * 1000,
      size: file.bytes,
      md5: file.md5,
      codec: file.codec,
      bitrateKbps: file.kbps,
      sampleRateHz: file.hz,
      bitDepth: file.bits,
    }
  },

  async lyric(song) {
    const result = await api(`/songs/${encode(song.id)}/lyric`)
    return { lyric: result.text, translated: result.translation, romanized: result.romanization }
  },

  // ---------- 找歌 ----------

  // 搜索框下面的几个选项。前四种有现成的样子，自己加的要写 type，说明结果是哪一种
  searchKinds: ['songs', 'albums', 'artists', 'playlists', { id: 'lyrics', title: '歌词', 'title:en': 'Lyrics', type: 'songs' }],
  search: async (text, page, kind) => toPage(await api('/search', { query: { text, kind, page } }), kind),
  // 边输入边要，text 为空时要的是热门搜索
  suggest: async (text) => (await api('/suggest', { query: { text } })).words,

  tags: ['华语', '轻音乐', { id: 'sleep', title: '睡前', 'title:en': 'Bedtime' }],
  async explore({ tag, page }) {
    // 选了标签以后是一直往下翻的歌单，没选时是几个分区
    if (tag) {
      const { items, hasMore } = toPage(await api('/playlists', { query: { tag, page } }), 'playlists')
      // 每翻一页多一排，不用写标题。编号要带上页码，和前面一样的会当成重复的去掉
      return { items: [{ id: `${tag}-${page}`, type: 'playlists', items }], hasMore }
    }
    const result = await api('/explore')
    return [
      { id: 'songs', title: '新歌', type: 'songs', items: result.songs.map(toSong), more: true },
      { id: 'albums', title: '新专辑', type: 'albums', items: result.albums.map(toAlbum), more: true },
      { id: 'artists', title: '最近常被听到的歌手', type: 'artists', items: result.artists.map(toArtist) },
    ]
  },
  // 写了 more 的分区右边有箭头，点开以后从这里一页一页要。section 就是上面的 id
  exploreMore: async (section, page) => toPage(await api(`/new/${section}`, { query: { page } }), section),

  // 这几个分区排在应用的首页里，用户可以挪动和隐藏，所以 id 定了就不要改。用户不一定正在用你的平台，没登录时也不要报错
  async home() {
    const { daily, mixes } = await api('/home')
    return [
      { id: 'daily', title: '今天听什么', type: 'songs', items: daily.map(toSong) },
      { id: 'mixes', title: '为你准备的歌单', type: 'playlists', items: mixes.map(toPlaylist) },
    ]
  },

  // ---------- 歌单、专辑和歌手 ----------

  // 除了歌，也可以把标题、封面和介绍一起给，从链接打开时只有编号，靠这些补全
  playlist: async (id, page) => {
    const result = await api(`/playlists/${encode(id)}`, { query: { page } })
    return { ...toPlaylist(result), ...toPage(result, 'songs') }
  },
  album: async (id, page) => {
    const result = await api(`/albums/${encode(id)}`, { query: { page } })
    return { ...toAlbum(result), ...toPage(result, 'songs') }
  },
  async artist(id) {
    const artist = await api(`/artists/${encode(id)}`)
    return {
      ...toArtist(artist),
      backdropUrl: artist.backdrop,
      description: artist.about,
      facts: [`${artist.followers} 位粉丝`, `${artist.songs} 首歌`],
      followed: artist.followed,
      tabs: ['songs', 'albums', { id: 'similar', title: '相似歌手', type: 'artists' }],
    }
  },
  artistItems: async (id, tab, page) =>
    toPage(await api(`/artists/${encode(id)}/${tab}`, { query: { page } }), tab === 'similar' ? 'artists' : tab),

  // ---------- 媒体库 ----------

  async playlists() {
    // 没登录时返回空的，不要报错：媒体库里会显示“登录以后可以看到”
    if (!(await neri.account.session().catch(() => null))) return []
    const { user, items } = await api('/me')
    await neri.account.update(toCard(user))
    return items.map(toPlaylist)
  },
  savedAlbums: async (page) => toPage(await api('/me/albums', { query: { page } }), 'albums'),
  savedArtists: async (page) => toPage(await api('/me/artists', { query: { page } }), 'artists'),
  // 收藏歌单和专辑、关注歌手。what 是 { type, id, title }
  save: (what, saved) => api('/me/saved', { body: { type: what.type, id: what.id, saved } }),
  create: async (title) => String((await api('/playlists/new', { body: { title } })).id),
  add: (id, songs) => api(`/playlists/${encode(id)}/add`, { body: { songs: songs.map((song) => song.id) } }),
  remove: (id, songs) => api(`/playlists/${encode(id)}/remove`, { body: { songs: songs.map((song) => song.id) } }),
  rename: (id, { title, description }) => api(`/playlists/${encode(id)}/rename`, { body: { title, description } }),
  // 应用已经问过用户了，这里直接删
  delete: (id) => api(`/playlists/${encode(id)}/delete`, { body: {} }),

  // 应用里的红心。用户要在账号卡片上打开同步才会调用，重复告诉同一首歌不能出错
  like: (song, liked) => api('/me/likes', { body: { song: song.id, liked } }),
  async liked(songs) {
    const known = new Set((await api('/me/likes/check', { body: { songs: songs.map((song) => song.id) } })).liked.map(String))
    // 按收到的顺序一首一首回答
    return songs.map((song) => known.has(song.id))
  },
  played: ({ song, playedMs, completed }) => api('/me/history', { body: { song: song.id, playedMs, completed } }),

  // ---------- 评论、分享和漫游 ----------

  async comments(what, { page, sort, parent }) {
    const result = await api(`${target(what)}/comments`, { query: { page, sort, ...(parent && { parent }) } })
    return { items: result.items.map(toComment), total: result.total, hasMore: result.more === true }
  },
  async comment(what, text, replyTo) {
    const { held } = await api(`${target(what)}/comments`, { body: { text, replyTo } })
    // 发出去了却看不到，用户会以为没发成，再发一遍
    if (held) tell({ text: '评论已经提交，审核以后别人才能看到', icon: 'Info', duration: 'long' })
  },
  likeComment: (what, id, liked) => api(`${target(what)}/comments/${encode(id)}/like`, { body: { liked } }),

  link: ({ type, id }) => `${SITE}/${type}/${encode(id)}`,
  // 用户贴进来的链接，只有这些网站的才会交给你
  linkHosts: ['www.example.com'],
  async open(url) {
    const [type, id] = new URL(url).pathname.split('/').slice(1)
    const convert = TO[`${type}s`]
    // 不认识的返回 null，应用会接着问别的模组
    return convert && id ? { [type]: convert(await api(`/${type}s/${id}`)) } : null
  },

  similar: async (song) => (await api(`/songs/${encode(song.id)}/similar`)).items.map(toSong),
  // 快放完时来要下一批。song 是从哪一首开始的，从媒体库开始漫游时是 null。recent 是刚放过的，不要再给
  radio: async ({ song, recent }) =>
    (await api('/radio', { body: { song: song?.id ?? null, recent: recent.map((one) => one.id) } })).items.map(toSong),
})
