/**
 * @neri 1
 * @id com.example.listening-page
 * @name 听歌小结
 * @version 1.0.0
 * @author NeriPlayer
 * @description 记下听过的歌，用一个页面看听了多久、最常听谁，再接着放
 * @color #C98A2B
 * @icon M5 19V10H9V19ZM10.500 19V5H14.500V19ZM16 19V13H20V19Z
 * @permission player.read
 * @permission storage
 * @permission ui.page
 * @permission ui.bar
 */

// 页面由应用来画，这里只写内容：标题、数字、条形图、歌曲。
// 事件和页面会同时读写同一份记录，写入要排成一队。

const ICON = 'M5 19V10H9V19ZM10.5 19V5H14.5V19ZM16 19V13H20V19Z'
const MAX_PLAYS = 2000
const DAY = 24 * 60 * 60 * 1000

const readPlays = async () => (await neri.storage.get('plays')) ?? []
const minutes = (plays) => Math.round(plays.reduce((sum, play) => sum + play.ms, 0) / 60_000)
const keyOf = (song) => `${song.source}:${song.id}:${song.partId ?? ''}`

let queue = Promise.resolve()
neri.on('player.finished', ({ song, playedMs }) => {
  // 刚开始就切走的不算听过
  if (!song || playedMs < 30_000) return
  queue = queue.then(async () => {
    const { id, source, title, artist, partId, durationMs, coverUrl } = song
    const play = { at: Date.now(), ms: playedMs, song: { id, source, title, artist, partId, durationMs, coverUrl } }
    await neri.storage.set('plays', [...(await readPlays()), play].slice(-MAX_PLAYS))
  }).catch((error) => console.error(error))
  return queue
})

/** 按 [name] 归类，听得最久的排在前面 */
function groupBy(plays, name) {
  const groups = new Map()
  for (const play of plays) groups.set(name(play), [...(groups.get(name(play)) ?? []), play])
  return [...groups].sort(([, one], [, other]) => minutes(other) - minutes(one))
}

const songsOf = (plays) => groupBy(plays, ({ song }) => keyOf(song)).map(([, same]) => same.at(-1).song)

neri.ui.page({
  id: 'report',
  title: '听歌报告',
  icon: ICON,
  description: '听了多久，最常听谁',
  refreshOnShow: true,
  load: async (params, page) => {
    await queue
    const range = page.state.range ?? 'week'
    const since = range === 'week' ? Date.now() - 7 * DAY : 0
    const plays = (await readPlays()).filter((play) => play.at >= since)
    const artists = groupBy(plays, ({ song }) => song.artist)
    return [
      {
        type: 'tabs',
        value: range,
        options: [{ value: 'week', title: '最近 7 天' }, { value: 'all', title: '全部' }],
        onChange: (value) => {
          page.state.range = value
          return page.refresh()
        },
      },
      !plays.length && { type: 'empty', icon: ICON, title: '还没有记录', detail: '听完几首歌再回来看看' },
      plays.length > 0 && [
        {
          type: 'stats',
          items: [
            { title: '听了多少分钟', value: minutes(plays) },
            { title: '听过几首', value: songsOf(plays).length },
            { title: '几位歌手', value: artists.length },
          ],
        },
        { type: 'heading', text: '最常听的歌手' },
        { type: 'bars', items: artists.slice(0, 5).map(([title, own]) => ({ title, value: minutes(own), label: `${minutes(own)} 分钟` })) },
        {
          type: 'list',
          items: artists.slice(0, 3).map(([artist, own]) => ({
            id: artist,
            title: `听听 ${artist}`,
            detail: `${songsOf(own).length} 首`,
            open: { page: 'artist', params: { artist } },
          })),
        },
        { type: 'heading', text: '最常听的歌' },
        { type: 'songs', items: songsOf(plays).slice(0, 50) },
      ],
    ]
  },
})

neri.ui.page({
  id: 'artist',
  title: '歌手',
  load: async ({ artist }) => {
    // 从模组详情里打开时没有参数
    if (!artist) return [{ type: 'empty', title: '从听歌报告里选一位歌手', button: { title: '听歌报告', open: 'report' } }]
    const plays = (await readPlays()).filter(({ song }) => song.artist === artist)
    return {
      title: artist,
      blocks: [
        { type: 'text', style: 'caption', text: `一共听了 ${minutes(plays)} 分钟` },
        { type: 'songs', items: songsOf(plays) },
      ],
    }
  },
})

// 写了 page 的按钮由应用直接打开，不用先启动脚本
neri.ui.button({ id: 'report', place: 'library.top', title: '听歌报告', icon: 'Headphones', page: 'report' })
