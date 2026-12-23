//zh 首页从上到下的内容
//en Home from top to bottom
/** @returns {Promise<Neri.PageContent>} */
export async function blocks() {
  const recent = (await neri.history.songs({ sort: 'recent', limit: 12 })).items.map(({ song }) => song)
  const week = await neri.history.summary({ days: 7 })
  if (!recent.length) return [{ type: 'empty', icon: 'Headphones', title: neri.t('empty') }]
  return [
    //zh TODO: 换成你想看到的内容。输入 { type: '' } 可以看到全部种类
    //en TODO: put here what you want to see. Type { type: '' } to see every kind
    {
      type: 'hero',
      title: neri.t('continue'),
      detail: recent[0].title,
      coverUrl: recent[0].coverUrl,
      buttons: [{ title: neri.t('play'), icon: 'PlayCircle', style: 'primary', onClick: () => neri.player.playSongs(recent) }],
    },
    { type: 'heading', text: neri.t('recent') },
    { type: 'songs', items: recent, rows: 3, numbered: false },
    listened(week.listenMs),
  ]
}

//zh 自己排的一块。颜色写主题里的名字，换主题时跟着变
//en A block with your own layout. Colors use the names of the theme and change with it
/** @returns {Neri.PageBlock} */
const listened = (ms) => ({
  type: 'view',
  style: { padding: 20, gap: 4, corner: 24, color: 'primaryContainer' },
  items: [
    { type: 'text', text: neri.t('week.minutes', { minutes: Math.round(ms / 60000) }), size: 28, weight: 600 },
    { type: 'text', style: 'caption', text: neri.t('week.detail') },
  ],
})
