/**
 * @neri 1
 * @id starter.playlist
 * @name 歌单工具
 * @name:en Playlist tools
 * @description 从歌曲菜单把歌放进选中的歌单，也能把播放队列存成歌单
 * @description:en Puts a song into a playlist you pick, and saves the queue as a playlist
 * @color #3E9C7C
 * @icon M4 5H16V7H4ZM4 9.500H16V11.500H4ZM4 14H11V16H4ZM16 13H18V16H21V18H18V21H16V18H13V16H16Z
 * @permission ui.menu
 * @permission ui.dialog
 * @permission ui.toast
 * @permission player.read
 * @permission library.read
 * @permission library.write
 * @setting {"key":"save","type":"button","title":"把播放队列存成歌单","title:en":"Save the queue as a playlist"}
 * @result 每首歌的菜单里多一项，点了以后弹出歌单让你选；模组的设置里多一个按钮
 * @result:en A new action on every song that lets you pick a playlist, and a button in the mod's settings
 */

neri.menu({
  id: 'add',
  //zh TODO: 换成你要的文字和图标，图标可以从图标库里挑
  //en TODO: change the text and the icon. The library has many to choose from
  title: '{{放进歌单…|Put into a playlist…}}',
  icon: 'M11 5H13V11H19V13H13V19H11V13H5V11H11Z',
  onClick: async (song) => {
    const playlists = await neri.library.playlists()
    //zh 用户关掉弹窗时得到 null
    //en Closing the dialog gives null
    //zh sheet 是从底部升起的面板，适合放一长串。省略时是屏幕中间的弹窗
    //en sheet rises from the bottom and suits long lists. Without it the dialog is in the middle
    const id = await neri.ui.dialog({
      style: 'sheet',
      title: '{{放进哪个歌单|Which playlist?}}',
      items: playlists.map(({ id, title, songCount }) => ({ title, detail: `${songCount} {{首|songs}}`, value: id })),
    })
    if (id === null) return
    const added = await neri.library.add(id, song)
    await neri.ui.toast(added > 0 ? '{{放好了|Added}}' : '{{歌单里已经有了|It is already there}}')
  },
})

//zh 用户点了设置里的按钮
//en Runs when the button in the settings is tapped
neri.settings.onClick('save', async () => {
  const { items } = await neri.player.queue()
  if (items.length === 0) return neri.ui.toast('{{播放队列是空的|The queue is empty}}')
  //zh fields 是一张表单，写法和清单里的 @setting 一样
  //en fields is a form, written like @setting in the header
  const answer = await neri.ui.dialog({
    title: '{{存成歌单|Save as a playlist}}',
    message: `{{一共|Songs:}} ${items.length}`,
    fields: [{ key: 'title', type: 'text', title: '{{歌单名|Name}}' }],
  })
  if (!answer?.title) return
  await neri.library.create(answer.title, items)
  await neri.ui.toast('{{存好了|Saved}}')
})
