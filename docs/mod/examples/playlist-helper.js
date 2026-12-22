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
 * @setting {"key":"tidy","type":"button","title":"找出重复的歌","description":"歌名和歌手都相同的算重复，移出之前会先问你"}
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
    const id = await neri.ui.dialog({
      title: '放进哪个歌单',
      items: playlists.map((playlist) => ({ title: playlist.title, detail: `${playlist.songCount} 首`, value: playlist.id })),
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

neri.settings.onClick('tidy', async () => {
  for (const playlist of await neri.library.playlists()) {
    const seen = new Set()
    const repeated = (await neri.library.songs(playlist.id)).filter((song) => {
      const known = seen.has(nameOf(song))
      seen.add(nameOf(song))
      return known
    })
    if (repeated.length === 0) continue
    const sure = await neri.ui.dialog({
      title: playlist.title,
      message: `有 ${repeated.length} 首重复：\n${repeated.map(nameOf).join('\n')}`,
      confirm: '移出歌单',
    })
    // 关掉弹窗以后不能再弹下一个，所以直接结束
    if (!sure) return
    await neri.library.remove(playlist.id, repeated)
  }
  await neri.ui.toast('没有重复的歌了')
})
