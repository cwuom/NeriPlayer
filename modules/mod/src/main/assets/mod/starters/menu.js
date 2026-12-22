/**
 * @neri 1
 * @id starter.menu
 * @name 歌曲菜单
 * @name:en Song menu item
 * @description 在歌曲的更多菜单里加一项，点了以后做一件事
 * @description:en Adds an item to the song menu and does something when it is tapped
 * @color #4FA3D9
 * @icon M4 5.500H20V7.500H4ZM4 11H20V13H4ZM4 16.500H14V18.500H4Z
 * @permission ui.menu
 * @permission ui.toast
 * @result 歌曲的“更多”菜单里多一项，点了以后弹出一句提示
 * @result:en A new action in the song's More menu that shows a message
 */

neri.menu({
  id: 'main',
  //zh TODO: 换成你要的文字
  //en TODO: change the text
  title: '{{看看这首歌的信息|About this song}}',
  //zh song 里有 title、artist、album、durationMs，输入 song. 可以看到全部
  //en song has title, artist, album and durationMs. Type song. to see them all
  onClick: async (song) => {
    const minutes = Math.round(song.durationMs / 6000) / 10
    //zh TODO: 换成你要做的事
    //en TODO: do what you need here
    await neri.ui.toast(`${song.title} · ${song.artist} · ${minutes} {{分钟|min}}`)
  },
})
