//zh 把播放队列里的歌存成一个新歌单
//en Saves the songs of the queue as a new playlist
export async function saveQueue() {
  const { items } = await neri.player.queue()
  if (items.length === 0) return neri.ui.toast(neri.t('save.empty'))
  //zh fields 是一张表单，写法和清单里的 @setting 一样
  //en fields is a form, written like @setting in the header
  const answer = await neri.ui.dialog({
    title: neri.t('save.button'),
    message: neri.t('save.count', { count: items.length }),
    fields: [{ key: 'title', type: 'text', title: neri.t('save.name') }],
  })
  if (!answer?.title) return
  await neri.library.create(answer.title, items)
  await neri.ui.toast(neri.t('save.done'))
}
