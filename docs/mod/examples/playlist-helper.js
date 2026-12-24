/**
 * @neri 1
 * @id com.example.playlist-helper
 * @name 歌单助手
 * @version 1.0.0
 * @author NeriPlayer
 * @description 连着听同一位歌手、把歌放进选中的歌单、复制歌名，再把播放队列存成歌单
 * @color #3E9C7C
 * @icon M4 5H16V7H4ZM4 9.500H16V11.500H4ZM4 14H11V16H4ZM16 13H18V16H21V18H18V21H16V18H13V16H16Z
 * @permission ui.menu
 * @permission ui.dialog
 * @permission ui.toast
 * @permission ui.share
 * @permission player.read
 * @permission player.control
 * @permission library.read
 * @permission library.write
 * @setting {"key":"save","type":"button","title":"把播放队列存成歌单"}
 * @setting {"key":"tidy","type":"button","title":"找出重复的歌","description":"歌名和歌手都相同的算重复，移出哪些由你挑"}
 */

// 弹窗、复制和打开网页只能在用户点了菜单或按钮以后使用。
// 模组交还给应用的歌要用应用给过的那一首，不要自己拼一个出来：本地歌曲的路径不会交给模组。

const nameOf = (song) => `${song.title} - ${song.artist}`

/** 不同来源的歌可能编号相同，分 P 视频的每一段编号也相同 */
const keyOf = (song) => `${song.source}:${song.id}:${song.partId ?? ''}`

/** 全部歌单里的歌，同一首只留一次 */
async function everySong() {
  const songs = new Map()
  for (const { id } of await neri.library.playlists()) {
    for (const song of await neri.library.songs(id)) songs.set(keyOf(song), song)
  }
  return [...songs.values()]
}

neri.menu({
  id: 'artist',
  title: '连着听这位歌手',
  onClick: async (song) => {
    const same = (await everySong()).filter((other) => other.artist === song.artist && keyOf(other) !== keyOf(song))
    await neri.player.playSongs([song, ...same])
    await neri.ui.toast(`接下来还有 ${same.length} 首`)
  },
})

neri.menu({
  id: 'add',
  title: '放进歌单…',
  icon: 'M11 5H13V11H19V13H13V19H11V13H5V11H11Z',
  onClick: async (song) => {
    const playlists = await neri.library.playlists()
    // 列表很长时从底部升起的面板更好用，超过一屏会自动带上搜索框
    const id = await neri.ui.dialog({
      style: 'sheet',
      title: '放进哪个歌单',
      items: playlists.map((playlist) => ({
        title: playlist.title,
        detail: `${playlist.songCount} 首`,
        icon: playlist.favorites ? 'Favorite' : 'QueueMusic',
        value: playlist.id,
      })),
    })
    if (id === null) return
    const added = await neri.library.add(id, song)
    await neri.ui.toast(added > 0 ? '放好了' : '歌单里已经有了')
  },
})

neri.menu({ id: 'copy', title: '复制歌名和歌手', onClick: (song) => neri.ui.copy(nameOf(song)) })

neri.settings.onClick('save', async () => {
  const { items } = await neri.player.queue()
  if (items.length === 0) return neri.ui.toast('播放队列是空的')
  const answer = await neri.ui.dialog({
    title: '存成歌单',
    message: `一共 ${items.length} 首`,
    fields: [{ key: 'title', type: 'text', title: '歌单名' }],
  })
  if (!answer?.title) return
  await neri.library.create(answer.title, items)
  await neri.ui.toast('存好了')
})

/** 每个歌单里重复的歌，用户取消时返回 null */
async function findRepeated() {
  const playlists = await neri.library.playlists()
  const progress = neri.ui.progress({ title: '正在找重复的歌', icon: 'QueueMusic', value: 0 })
  const found = []
  for (const [index, playlist] of playlists.entries()) {
    // 用户点了取消，update 就返回 false
    if (!progress.update(index / playlists.length, playlist.title)) return null
    const seen = new Set()
    const songs = (await neri.library.songs(playlist.id)).filter((song) => {
      const known = seen.has(nameOf(song))
      seen.add(nameOf(song))
      return known
    })
    if (songs.length > 0) found.push({ playlist, songs })
  }
  progress.close()
  return found
}

const MOST_ROWS = 500

neri.settings.onClick('tidy', async () => {
  const found = await findRepeated()
  if (found === null) return
  if (found.length === 0) return neri.ui.toast('没有重复的歌')
  // 一个弹窗最多放 500 行，标题也算。放不下的等这些整理完再点一次
  const options = []
  for (const [list, { playlist, songs }] of found.entries()) {
    const some = songs.slice(0, Math.max(0, MOST_ROWS - options.length - 1))
    if (some.length === 0) break
    // value 要能对应回哪个歌单的哪一首，同一首歌在两个歌单里都重复时才分得开
    options.push(
      { type: 'heading', title: playlist.title },
      ...some.map((song, index) => ({ title: song.title, detail: song.artist, value: `${list}/${index}` })),
    )
  }
  const answer = await neri.ui.dialog({
    style: 'sheet',
    title: '移出重复的歌',
    fields: [{
      key: 'songs', type: 'choice', title: '选中的会移出歌单', multiple: true, min: 1, options,
      default: options.filter((option) => option.value).map((option) => option.value),
    }],
    buttons: [{ title: '移出歌单', tone: 'danger' }],
  })
  if (!answer) return
  const picked = new Set(answer.values.songs)
  for (const [list, { playlist, songs }] of found.entries()) {
    const removed = songs.filter((_, index) => picked.has(`${list}/${index}`))
    if (removed.length > 0) await neri.library.remove(playlist.id, removed)
  }
  await neri.ui.toast(`移出了 ${picked.size} 首`)
})
