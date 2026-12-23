/**
 * @neri 1
 * @id com.example.listening-report
 * @name 听歌报告
 * @version 1.0.0
 * @author NeriPlayer
 * @description 看看今年听了多久、最常听谁，把最常听的歌存成歌单，再找出下载了却没听过的歌。不联网，记录不会离开手机
 * @color #7A6BD8
 * @icon M4 20V10H8V20ZM10 20V4H14V20ZM16 20V13H20V20Z
 * @permission history.read
 * @permission downloads.read
 * @permission downloads.write
 * @permission library.write
 * @permission ui.dialog
 * @permission ui.toast
 * @setting {"key":"report","type":"button","title":"今年的听歌报告"}
 * @setting {"key":"unheard","type":"button","title":"下载了却没听过的歌","description":"列出来以后可以存成歌单，也可以删掉腾出空间"}
 */

// 收听记录很私人，所以这个模组不申请 network，用户一看就知道记录发不出去。
// 在编辑器里试运行时，应用给的是编出来的示例记录。

const TOP_SONGS = 30
const BATCH = 500
const MOST = 5000

const hours = (milliseconds) => (milliseconds / 3_600_000).toFixed(1)
const size = (bytes) => `${Math.round(bytes / 1024 / 1024)} MB`

/** 加起来最多的那一项 */
function largest(entries) {
  const sums = new Map()
  for (const [key, value] of entries) sums.set(key, (sums.get(key) ?? 0) + value)
  return [...sums].sort((a, b) => b[1] - a[1])[0]
}

neri.settings.onClick('report', async () => {
  const year = new Date().getFullYear()
  const range = { from: `${year}-01-01`, to: `${year}-12-31` }
  const total = await neri.history.summary(range)
  if (total.plays === 0) return neri.ui.toast('今年还没有听歌记录')

  const songs = (await neri.history.songs({ ...range, limit: TOP_SONGS })).items
  const artists = (await neri.history.artists({ ...range, sort: 'time', limit: 3 })).items
  // 一次最多给 500 条，collect 会一页一页读完
  const days = await neri.collect((after) => neri.history.days({ ...range, after }))
  const [month] = largest(days.map(({ day, listenMs }) => [Number(day.slice(5, 7)), listenMs])) ?? []
  const [hour] = largest(total.hours.map((listenMs, index) => [index, listenMs]))

  const lines = [
    `听了 ${hours(total.listenMs)} 小时，${total.songs} 首歌，${total.activeDays} 天有音乐`,
    `最常听《${songs[0].song.title}》，${songs[0].plays} 次`,
    `陪你最久的是 ${artists.map(({ name }) => name).join('、')}`,
    month && `${month} 月听得最多，一天里最常在 ${hour} 点`,
    total.undated && '有一部分以前的记录没有日期，没算在里面',
  ]
  const save = await neri.ui.dialog({ title: `${year} 年的听歌报告`, message: lines.filter(Boolean).join('\n'), confirm: '把常听的存成歌单' })
  if (!save) return
  await neri.library.create(`${year} 常听`, songs.map(({ song }) => song))
  await neri.ui.toast('存好了')
})

neri.settings.onClick('unheard', async () => {
  const files = await neri.collect((after) => neri.downloads.list({ after, limit: BATCH }))
  const unheard = []
  for (let start = 0; start < files.length; start += BATCH) {
    const batch = files.slice(start, start + BATCH)
    const plays = await neri.history.of(batch.map(({ song }) => song))
    unheard.push(...batch.filter((_, index) => plays[index] === null))
  }
  if (unheard.length === 0) return neri.ui.toast('下载的歌都听过了')

  const songs = unheard.map(({ song }) => song)
  const choice = await neri.ui.dialog({
    title: `${unheard.length} 首下载了还没听过`,
    items: [
      { title: '存成歌单慢慢听', value: 'keep' },
      { title: '从手机上删掉', detail: `能腾出 ${size(unheard.reduce((sum, { sizeBytes }) => sum + sizeBytes, 0))}`, value: 'delete' },
    ],
  })
  if (choice === 'keep') {
    // 一次最多交 5000 首，更多的分几次加
    const playlist = await neri.library.create('还没听过', songs.slice(0, MOST))
    for (let start = MOST; start < songs.length; start += MOST) await neri.library.add(playlist, songs.slice(start, start + MOST))
    await neri.ui.toast('存好了')
  } else if (choice === 'delete') {
    // 应用会再列一遍要删的歌，用户点了删除才会动文件
    const deleted = await neri.downloads.delete(songs.slice(0, BATCH))
    await neri.ui.toast(`删掉了 ${deleted} 首`)
  }
})
