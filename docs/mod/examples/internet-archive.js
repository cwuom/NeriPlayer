/**
 * @neri 1
 * @id com.example.internet-archive
 * @name Internet Archive
 * @version 1.0.0
 * @author NeriPlayer
 * @description 收听 archive.org 上公开的现场录音、网络厂牌和老唱片，不需要登录
 * @homepage https://archive.org/details/audio
 * @permission source
 * @permission network archive.org *.archive.org
 * @setting {"key":"collection","type":"select","title":"搜索范围","default":"netlabels","options":[{"value":"netlabels","title":"网络厂牌"},{"value":"etree","title":"现场录音"},{"value":"georgeblood","title":"78 转老唱片"},{"value":"librivoxaudio","title":"有声书"}]}
 */

// 可以直接使用的真实音源，也是最短的完整例子：没有登录，没有自建服务器。
// archive.org 以“条目”为单位，一个条目是一张专辑，里面有很多音频文件，
// 所以这里把条目当作歌单，把条目里的文件当作歌曲。
// 每个条目的授权不一样，请在条目页面查看。

const SITE = 'https://archive.org'
const PAGE_SIZE = 30

/** 从高到低排列，同一首歌有多种格式时按用户要的音质挑 */
const FORMATS = [
  { quality: 'lossless', mimeType: 'audio/flac', pattern: /\.flac$/i },
  { quality: 'high', mimeType: 'audio/mpeg', pattern: /\.mp3$/i },
  { quality: 'standard', mimeType: 'audio/ogg', pattern: /\.ogg$/i },
]

async function getJson(url) {
  const response = await neri.http.fetch(url, { timeout: 15000 })
  if (!response.ok) throw new Error(`archive.org 返回 ${response.status}`)
  return response.json()
}

const first = (value) => (Array.isArray(value) ? value[0] : value) ?? ''
const cover = (item) => `${SITE}/services/img/${encodeURIComponent(item)}`

async function findItems(query, page = 1) {
  const fields = ['identifier', 'title', 'creator'].map((name) => `fl%5B%5D=${name}`).join('&')
  const search = encodeURIComponent(`${query} AND mediatype:audio`)
  const { response } = await getJson(
    `${SITE}/advancedsearch.php?q=${search}&${fields}&sort%5B%5D=downloads%20desc&rows=${PAGE_SIZE}&page=${page}&output=json`,
  )
  return { docs: response.docs, hasMore: response.start + response.docs.length < response.numFound }
}

/** length 有时是秒数，有时是“分:秒” */
const toMillis = (length) =>
  String(length ?? 0).split(':').reduce((total, part) => total * 60 + (Number(part) || 0), 0) * 1000

/** 同一首歌的 flac、mp3、ogg 只差后缀，去掉后缀归到一起 */
const stem = (name) => name.replace(/\.[^.]+$/, '')

/** 条目内容短时间内不会变，同一张专辑连续播放时不必每首都重新请求 */
const items = new Map()
async function openItem(id) {
  const known = items.get(id)
  if (known && Date.now() - known.time < 10 * 60 * 1000) return known.item
  const item = await getJson(`${SITE}/metadata/${encodeURIComponent(id)}`)
  if (!Array.isArray(item.files)) throw new Error('这个条目已经不存在')
  if (items.size >= 10) items.delete(items.keys().next().value)
  items.set(id, { item, time: Date.now() })
  return item
}

function songsOf(id, item) {
  const songs = new Map()
  for (const file of item.files) {
    if (!FORMATS.some((format) => format.pattern.test(file.name))) continue
    const key = stem(file.name)
    const known = songs.get(key)
    songs.set(key, {
      id: `${id}/${key}`,
      title: known?.title || first(file.title) || key.split('/').pop(),
      artist: known?.artist || first(file.artist) || first(file.creator) || first(item.metadata.creator),
      album: first(item.metadata.title),
      durationMs: known?.durationMs || toMillis(file.length),
      coverUrl: cover(id),
    })
  }
  return [...songs.values()]
}

const toPlaylist = (doc) => ({
  id: doc.identifier, title: first(doc.title), description: first(doc.creator), coverUrl: cover(doc.identifier),
})

neri.source({
  name: 'Internet Archive',
  qualities: ['standard', 'high', 'lossless'],

  /** 搜索到的是条目，每个条目取第一首；完整内容可以从探索页打开 */
  async search(keyword, page) {
    const words = keyword.replace(/[^\p{L}\p{N}\s]/gu, ' ').trim()
    if (!words) return []
    const { docs, hasMore } = await findItems(`collection:${neri.settings.get('collection')} AND (${words})`, page)
    return {
      items: docs.map((doc) => ({
        id: `${doc.identifier}/`, title: first(doc.title), artist: first(doc.creator), coverUrl: cover(doc.identifier),
      })),
      hasMore,
    }
  },

  async explore() {
    const sections = [['网络厂牌', 'netlabels'], ['现场录音', 'etree'], ['78 转老唱片', 'georgeblood']]
    return Promise.all(sections.map(async ([title, collection]) => {
      const { docs } = await findItems(`collection:${collection}`)
      return { title, type: 'playlists', items: docs.map(toPlaylist) }
    }))
  },

  playlist: async (id) => songsOf(id, await openItem(id)),

  async url(song, quality) {
    const slash = song.id.indexOf('/')
    const id = song.id.slice(0, slash)
    const item = await openItem(id)
    const key = song.id.slice(slash + 1) || songsOf(id, item)[0]?.id.slice(slash + 1)
    const files = item.files.filter((file) => stem(file.name) === key)
    const start = Math.max(0, FORMATS.findIndex((format) => format.quality === quality))
    // 没有想要的格式时先往下找，再从最接近的往上找
    const format = [...FORMATS.slice(start), ...FORMATS.slice(0, start).reverse()]
      .find(({ pattern }) => files.some((file) => pattern.test(file.name)))
    if (!format) throw new Error('这个条目里没有可以播放的音频')
    const file = files.find(({ name }) => format.pattern.test(name))
    const path = file.name.split('/').map(encodeURIComponent).join('/')
    return {
      url: `${SITE}/download/${encodeURIComponent(id)}/${path}`,
      mimeType: format.mimeType,
      quality: format.quality,
      durationMs: toMillis(file.length),
    }
  },
})
