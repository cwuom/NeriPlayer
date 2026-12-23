/**
 * @neri 1
 * @id starter.events
 * @name 记录播放
 * @name:en Follow playback
 * @description 换歌时收到通知，把听过的歌记下来
 * @description:en Is told when the song changes and keeps a list of what was played
 * @color #C98A2B
 * @icon M12 3A9 9 0 1 0 12 21A9 9 0 0 0 12 3ZM12 5A7 7 0 1 1 12 19A7 7 0 0 1 12 5ZM11 7.500H13V11.600L16 14.600L14.600 16L11 12.400Z
 * @permission player.read
 * @permission storage
 * @permission ui.menu
 * @permission ui.toast
 * @result 听过的歌被记下来，在“更多”菜单里能看到次数
 * @result:en Played songs are remembered, and the More menu shows how often
 */

//zh 存储空间一共 1 MB，只保留最近的 200 首
//en There is 1 MB of storage, so only the latest 200 songs are kept
const LIMIT = 200

async function remember(song) {
  const history = (await neri.storage.get('history')) ?? []
  //zh TODO: 换成你要记的内容
  //en TODO: store what you need
  history.unshift({ title: song.title, artist: song.artist, time: Date.now() })
  await neri.storage.set('history', history.slice(0, LIMIT))
}

//zh 连着切歌时一首一首地记，两次同时读写会丢掉其中一次
//en Songs that change quickly are saved one after another. Two reads and writes at once would lose one of them
let saving = Promise.resolve()
neri.on('player.track', ({ song }) => {
  if (!song) return
  saving = saving.then(() => remember(song)).catch((error) => console.error(error))
  return saving
})

neri.menu({
  id: 'count',
  title: '{{听过几次|How often played}}',
  onClick: async (song) => {
    const history = (await neri.storage.get('history')) ?? []
    const count = history.filter((item) => item.title === song.title && item.artist === song.artist).length
    await neri.ui.toast(`${song.title}：${count}`)
  },
})
