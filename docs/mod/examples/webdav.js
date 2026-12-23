/**
 * @neri 1
 * @id com.example.webdav
 * @name WebDAV 音乐
 * @version 1.0.0
 * @author NeriPlayer
 * @description 播放你自己的 WebDAV 服务器上的音乐，也可以在其他平台放不了时顶上
 * @permission source
 * @permission account
 * @permission network
 * @permission network.lan
 * @permission storage
 * @permission playback.modify
 * @setting {"key":"fillIn","type":"switch","title":"其他平台放不了时用我的文件","description":"按歌名和歌手在服务器上找同名文件。需要“替换播放地址”权限","default":false}
 */

// 自建服务器的写法。服务器地址只有用户知道，所以：
//   - @permission network 后面不写主机
//   - 登录表单里放一个 type 为 server 的字段，用户填写后，这个主机才会加进允许访问的名单
//   - 退出登录后名单清空
// 家里的服务器通常在局域网，需要另外申请 network.lan。

const AUDIO = /\.(mp3|flac|m4a|ogg|opus|wav|aac)$/i
const INDEX_HOURS = 6
const MAX_FOLDERS = 200

const unescapeXml = (value) => value
  .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&amp;/g, '&')

/** 列出一个文件夹。WebDAV 返回 XML，不同服务器的命名空间前缀不一样 */
async function list(account, path) {
  const response = await neri.http.fetch(account.origin + path, {
    method: 'PROPFIND',
    headers: { Depth: '1', Authorization: account.authorization },
    timeout: 15000,
  })
  if (response.status === 401) throw new Error('用户名或密码不正确')
  if (response.status !== 207) throw new Error(`服务器返回 ${response.status}`)
  const blocks = response.text().match(/<(?:\w+:)?response[\s>][\s\S]*?<\/(?:\w+:)?response>/g) ?? []
  return blocks.map((block) => {
    const href = unescapeXml(/<(?:\w+:)?href[^>]*>([^<]*)</.exec(block)?.[1] ?? '')
    return { path: href.replace(/^https?:\/\/[^/]+/, ''), folder: /<(?:\w+:)?collection\s*\/?>/.test(block) }
  }).filter((entry) => entry.path && entry.path.replace(/\/$/, '') !== path.replace(/\/$/, ''))
}

/** 文件名按“歌手 - 歌名”解析，没有歌手就整个当作歌名 */
function toSong(path) {
  const parts = decodeURIComponent(path).split('/')
  const name = parts.pop().replace(/\.[^.]+$/, '').replace(/^\d+[.\s_-]+/, '')
  const split = name.indexOf(' - ')
  return {
    id: path,
    title: split > 0 ? name.slice(split + 3) : name,
    artist: split > 0 ? name.slice(0, split) : '',
    album: parts.pop() ?? '',
  }
}

const requireAccount = async () => (await neri.account.session()) ?? Promise.reject(new Error('请先登录 WebDAV 服务器'))

/** 走一遍文件夹建立索引。结果存下来，搜索时不用每次都访问服务器 */
async function index() {
  const account = await requireAccount()
  const saved = await neri.storage.get('index')
  if (saved?.root === account.origin + account.path && Date.now() - saved.time < INDEX_HOURS * 3600 * 1000) return saved
  const folders = [account.path]
  const files = []
  for (let visited = 0; visited < folders.length && visited < MAX_FOLDERS; visited++) {
    for (const entry of await list(account, folders[visited])) {
      if (entry.folder) folders.push(entry.path)
      else if (AUDIO.test(entry.path)) files.push(entry.path)
    }
  }
  const result = { root: account.origin + account.path, time: Date.now(), folders, files }
  await neri.storage.set('index', result)
  return result
}

const normalize = (value) => value.toLowerCase().replace(/[\s\p{P}]/gu, '')

function stream(account, path) {
  return { url: account.origin + path, headers: { Authorization: account.authorization } }
}

neri.source({
  name: 'WebDAV',
  login: {
    hint: '填写音乐文件夹的完整地址，例如 https://nas.example.com/music。家里的设备只支持 http 时要把 http:// 写上，密码在路上不加密',
    fields: [
      { key: 'server', title: '地址', type: 'server', placeholder: 'https://nas.example.com/music' },
      { key: 'user', title: '用户名', type: 'text' },
      { key: 'password', title: '密码', type: 'password' },
    ],
    async submit({ server, user = '', password = '' }) {
      // 没写协议时用 https，账号密码不能在用户不知情时明文发出去
      const address = /^(https?:\/\/[^/?#]+)([^?#]*)/i.exec(server.includes('://') ? server.trim() : `https://${server.trim()}`)
      if (!address) throw new Error('地址不正确')
      // 已经编码过的部分（例如 %23）原样保留，只编码剩下的
      const path = encodeURI(address[2] || '/').replace(/%25([\da-f]{2})/gi, '%$1')
      const token = neri.bytes.toString(neri.bytes.from(`${user}:${password}`), 'base64')
      const account = {
        origin: address[1], path, authorization: `Basic ${token}`,
      }
      await list(account, account.path)
      return { name: user || address[1], session: account }
    },
    logout: () => neri.storage.remove('index'),
  },

  async search(keyword) {
    const wanted = normalize(keyword)
    const { files } = await index()
    return files.filter((path) => normalize(decodeURIComponent(path)).includes(wanted)).slice(0, 100).map(toSong)
  },

  /** 每个装着音乐的文件夹是一个歌单 */
  async playlists() {
    const { folders, files } = await index()
    const count = new Map()
    for (const path of files) {
      const folder = path.slice(0, path.lastIndexOf('/') + 1)
      count.set(folder, (count.get(folder) ?? 0) + 1)
    }
    return folders.map((path) => (path.endsWith('/') ? path : `${path}/`)).filter((path) => count.has(path)).map((path) => ({
      id: path, title: decodeURIComponent(path).split('/').filter(Boolean).pop() ?? '全部', songCount: count.get(path),
    }))
  },

  async playlist(id) {
    const { files } = await index()
    return files.filter((path) => path.slice(0, path.lastIndexOf('/') + 1) === id).map(toSong)
  },

  url: async (song) => stream(await requireAccount(), song.id),
})

// 可选功能：别的平台放不了的歌，用自己的文件顶上。
// 用户没有给 playback.modify 权限时，应用根本不会调用这里，不需要自己判断。
neri.hook('playback.resolve', async ({ song, reason }) => {
  if (reason !== 'unavailable' || !neri.settings.get('fillIn')) return undefined
  const account = await neri.account.session()
  if (!account) return undefined
  const title = normalize(song.title)
  const artist = normalize(song.artist.split('/')[0])
  const { files } = await index()
  const match = files.find((path) => {
    const own = toSong(path)
    return normalize(own.title) === title && normalize(own.artist + own.album).includes(artist)
  })
  return match && stream(account, match)
})
