/**
 * @neri 1
 * @id com.example.add-with-undo
 * @name 放进歌单，可以反悔
 * @version 1.0.0
 * @author NeriPlayer
 * @description 选歌单时看得到里面已经有几首这位歌手的歌，放进去以后还能撤销
 * @color #5B7FD6
 * @icon M11 5H13V11H19V13H13V19H11V13H5V11H11Z
 * @permission ui.menu
 * @permission ui.dialog
 * @permission ui.page
 * @permission ui.toast
 * @permission library.read
 * @permission library.write
 */

const keyOf = (song) => `${song.source}:${song.id}:${song.partId ?? ''}`

/** 歌单里已经有什么，一句话说完 */
async function about(playlistId, song) {
  const songs = await neri.library.songs(playlistId)
  if (songs.some((other) => keyOf(other) === keyOf(song))) return '这首歌已经在里面了'
  const same = songs.filter((other) => other.artist === song.artist).length
  return `一共 ${songs.length} 首，${song.artist}的有 ${same} 首`
}

neri.menu({
  id: 'add',
  title: '放进歌单，可以反悔…',
  onClick: async (song) => {
    const playlists = await neri.library.playlists()
    if (playlists.length === 0) return neri.ui.toast('还没有歌单')
    const answer = await neri.ui.dialog({
      style: 'sheet',
      icon: 'QueueMusic',
      title: '放进哪个歌单',
      message: `${song.title} - ${song.artist}`,
      confirm: '放进去',
      // 内容块和页面里的一样。用户每选一个，下面那句话就跟着变
      blocks: async (page) => [
        {
          type: 'select',
          id: 'playlist',
          title: '歌单',
          value: playlists[0].id,
          options: playlists.map((playlist) => ({ title: playlist.title, value: playlist.id })),
          onChange: async (id) => page.update('about', { text: await about(id, song) }),
        },
        { type: 'text', id: 'about', style: 'caption', text: await about(playlists[0].id, song) },
      ],
    })
    // 写了 id 的控件就是回答，用户关掉时是 null
    if (answer === null) return
    const target = playlists.find((playlist) => playlist.id === answer.playlist)
    const added = await neri.library.add(target.id, song)
    if (added === 0) return neri.ui.toast('歌单里已经有了')

    // 点了撤销，onClick 做完以后才得到 'action'
    await neri.ui.snackbar({
      text: `放进了「${target.title}」`,
      icon: 'QueueMusic',
      tone: 'success',
      duration: 'long',
      action: { title: '撤销', onClick: () => neri.library.remove(target.id, song) },
    })
  },
})
