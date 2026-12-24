/**
 * @neri 1
 * @id starter.home
 * @name 自己的首页
 * @name:en Home of your own
 * @description 用自己的一页代替应用的首页，从最近听过的歌开始
 * @description:en Replaces the Home page of the app with a page of yours, starting with the songs you heard last
 * @color #6C7BD9
 * @icon M12 3.500L3 11V20.500H9.500V14.500H14.500V20.500H21V11Z
 * @permission ui.home
 * @permission ui.page
 * @permission history.read
 * @permission player.control
 * @result 首页换成你的这一页：上次听的歌、最近听过的和听了多久。在设置的首页里随时能换回去
 * @result:en Home becomes your page: the song you heard last, recent songs and how long you listened. Settings has a way back to the usual Home
 */

neri.ui.page({
  id: 'home',
  //zh TODO: 换成你的标题
  //en TODO: change the title
  title: '{{我的首页|My Home}}',
  icon: 'Home',
  //zh 听完歌回到首页时重新取一次
  //en Load again when you come back to Home
  refreshOnShow: true,
  load: async () => {
    const recent = (await neri.history.songs({ sort: 'recent', limit: 12 })).items.map(({ song }) => song)
    const week = await neri.history.summary({ days: 7 })
    if (!recent.length) return [{ type: 'empty', icon: 'Headphones', title: '{{先去听几首歌|Listen to a few songs first}}' }]
    return [
      //zh TODO: 换成你想看到的内容。输入 { type: '' } 可以看到全部种类
      //en TODO: put here what you want to see. Type { type: '' } to see every kind
      {
        type: 'hero',
        title: '{{接着听|Pick up where you stopped}}',
        detail: recent[0].title,
        coverUrl: recent[0].coverUrl,
        buttons: [{ title: '{{播放|Play}}', icon: 'PlayCircle', style: 'primary', onClick: () => neri.player.playSongs(recent) }],
      },
      { type: 'heading', text: '{{最近听过|Heard lately}}' },
      { type: 'songs', items: recent, rows: 3, numbered: false },
      {
        //zh 自己排的一块。颜色写主题里的名字，换主题时跟着变
        //en A block with your own layout. Colors use the names of the theme and change with it
        type: 'view',
        style: { padding: 20, gap: 4, corner: 24, color: 'primaryContainer' },
        items: [
          { type: 'text', text: `${Math.round(week.listenMs / 60000)} {{分钟|minutes}}`, size: 28, weight: 600 },
          { type: 'text', style: 'caption', text: '{{最近 7 天听歌的时间|Listened in the last 7 days}}' },
        ],
      },
    ]
  },
})

//zh 首页换成上面那一页。写 null 就还回去
//en Puts the page above in place of Home. null gives it back
neri.ui.home({ page: 'home' })
