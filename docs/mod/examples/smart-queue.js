/**
 * @neri 1
 * @id com.example.smart-queue
 * @name 听歌规矩
 * @version 1.0.0
 * @author NeriPlayer
 * @description 跳过太短的和带有某些词的歌，点开歌单时把同一个歌手的歌隔开，只能试听的也可以跳过
 * @permission playback.modify
 * @setting {"key":"skipped","type":"text","title":"跳过包含这些词的歌","description":"多个词用空格分开","default":"伴奏 铃声"}
 * @setting {"key":"shortest","type":"slider","title":"跳过短于多少秒的歌","min":0,"max":120,"step":10,"default":30}
 * @setting {"key":"clips","type":"switch","title":"跳过只能试听的歌","default":false}
 * @setting {"key":"spread","type":"switch","title":"把同一个歌手的歌隔开","default":true}
 */

const wanted = (song) => {
  const skipped = String(neri.settings.get('skipped') ?? '').toLowerCase().split(/\s+/).filter(Boolean)
  const title = song.title.toLowerCase()
  // 有些歌不带时长，不能当成短歌跳过
  const long = song.durationMs === 0 || song.durationMs >= Number(neri.settings.get('shortest')) * 1000
  return long && !skipped.some((word) => title.includes(word))
}

neri.hook('player.beforePlay', ({ song }) => wanted(song))

// 不管来自哪个平台，只有一段试听时都会来问。不返回就照应用自己的办法
neri.hook('playback.limited', ({ kind }) => kind === 'preview' && neri.settings.get('clips') ? 'skip' : undefined)

// 每个歌手的歌都均匀地铺在整个队列里，各自错开一点，几千首也是一眨眼的事
const spread = (songs) => {
  const byArtist = new Map()
  for (const song of songs) {
    if (!byArtist.has(song.artist)) byArtist.set(song.artist, [])
    byArtist.get(song.artist).push(song)
  }
  return [...byArtist.values()].flatMap((group) => {
    const start = Math.random()
    return group.map((song, at) => ({ song, place: (at + start) / group.length }))
  }).sort((a, b) => a.place - b.place).map(({ song }) => song)
}

// 用户点的那首已经在放了，放在最前面，其余的重新排
neri.hook('queue.transform', ({ songs, index }) => {
  if (!neri.settings.get('spread')) return undefined
  return [songs[index], ...spread(songs.filter((song, at) => at !== index && wanted(song)))]
})
