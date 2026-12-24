//zh 问用户放进哪个歌单，再把这首歌放进去
//en Asks which playlist to use and puts the song into it
export async function putInto(song) {
  const playlists = await neri.library.playlists()
  //zh sheet 是从底部升起的面板，适合放一长串。省略时是屏幕中间的弹窗
  //en sheet rises from the bottom and suits long lists. Without it the dialog is in the middle
  const id = await neri.ui.dialog({
    style: 'sheet',
    title: neri.t('add.which'),
    items: playlists.map(({ id, title, songCount }) => ({ title, detail: neri.t('add.songs', { count: songCount }), value: id })),
  })
  //zh 用户关掉弹窗时得到 null
  //en Closing the dialog gives null
  if (id === null) return
  const added = await neri.library.add(id, song)
  await neri.ui.toast(neri.t(added > 0 ? 'add.done' : 'add.already'))
}
