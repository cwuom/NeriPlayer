/**
 * @neri 1
 * @id com.example.platform
 * @name 示例平台
 * @version 1.0.0
 * @author NeriPlayer
 * @description 完整的音源模板：登录、搜索、探索、媒体库、播放和歌词
 * @permission source
 * @permission network api.example.com cdn.example.com
 * @permission account
 * @setting {"key":"region","type":"select","title":"内容地区","default":"cn","options":[{"value":"cn","title":"中国大陆"},{"value":"global","title":"全球"}]}
 */

// 安装后会出现在四个地方：
//   设置 → 第三方平台登录：多一张“示例平台”卡片，点登录会弹出 login.fields 描述的表单
//   探索：多一个“示例平台”标签，内容来自 explore() 和 search()
//   媒体库：“模组”标签里列出 playlists() 返回的歌单
//   播放：点任何一首歌时调用 url()，歌词来自 lyric()
//
// 下面的接口是虚构的。换成你自己的服务时，改 BASE、上面的主机名单，以及几个 to 开头的转换函数。

const BASE = 'https://api.example.com'
const PAGE_SIZE = 30

/** 应用的四个音质档位对应到这个平台自己的写法 */
const QUALITY = { standard: 'mp3_128', high: 'mp3_320', lossless: 'flac', hires: 'flac_hi' }

/** 统一的请求入口：带上登录后的 token 和地区，非 2xx 一律当作失败 */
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
  if (response.status === 401) throw new Error('登录已失效，请重新登录')
  if (!response.ok) throw new Error(`服务器返回 ${response.status}`)
  return response.json()
}

const toSong = (track) => ({
  // id 存进用户的歌单，以后会原样传回 url() 和 lyric()，请用不会变的编号
  id: String(track.id),
  title: track.title,
  artist: track.artists.map((artist) => artist.name),
  album: track.album?.title ?? '',
  durationMs: track.duration * 1000,
  coverUrl: track.album?.cover,
})

const toPlaylist = (list) => ({
  id: String(list.id),
  title: list.title,
  description: list.description ?? '',
  coverUrl: list.cover,
  songCount: list.count,
})

const toPage = (result) => ({ items: result.items.map(toSong), hasMore: result.hasMore === true })

neri.source({
  name: '示例平台',
  qualities: ['standard', 'high', 'lossless', 'hires'],

  login: {
    hint: '使用示例平台的账号登录。密码只用来换取登录凭证，不会保存。',
    fields: [
      { key: 'user', title: '用户名', type: 'text' },
      { key: 'password', title: '密码', type: 'password' },
    ],
    async submit({ user, password }) {
      const result = await api('/login', { body: { user, password }, session: null })
      // 只返回之后要用的内容。应用会加密保存 session，密码不要放进去
      return { name: result.nickname, session: { token: result.token } }
    },
    logout: () => api('/logout', { body: {} }),
  },

  search: async (keyword, page) => toPage(await api('/search', { params: { q: keyword, page, size: PAGE_SIZE } })),

  async explore() {
    const result = await api('/recommend')
    return [
      { title: '推荐歌单', type: 'playlists', items: result.playlists.map(toPlaylist) },
      { title: '新歌', type: 'songs', items: result.songs.map(toSong) },
    ]
  },

  async playlists() {
    if (!(await neri.account.session())) return []
    return (await api('/me/playlists')).items.map(toPlaylist)
  },

  playlist: async (id, page) =>
    toPage(await api(`/playlists/${encodeURIComponent(id)}`, { params: { page, size: PAGE_SIZE } })),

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
