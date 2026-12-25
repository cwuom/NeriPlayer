/**
 * @neri 1
 * @id com.example.home-order
 * @name 夜里的首页
 * @name:en Home at Night
 * @version 1.0.0
 * @author NeriPlayer
 * @description 晚上把“继续播放”放到首页最前面，推荐可以收起来。白天是原来的样子。只调整应用自己的首页，不联网
 * @description:en In the evening "Continue playing" comes first on Home, and the recommendations can go away. By day Home is as before. It only arranges the app's own Home and never goes online
 * @color #4A5A8C
 * @icon M12 3L3 10.500V20.500H9.500V14.500H14.500V20.500H21V10.500Z
 * @permission ui.home
 * @permission ui.dialog
 * @setting {"key":"from","type":"slider","title":"几点开始算晚上","title:en":"The evening starts at","min":17,"max":24,"step":1,"default":21}
 * @setting {"key":"quiet","type":"switch","title":"晚上收起推荐","title:en":"Put the recommendations away in the evening","default":true}
 * @setting {"key":"list","type":"button","title":"首页有哪些部分","title:en":"Which parts Home has","description":"列出每个部分的名字和编号，想改这个模组时用得上","description:en":"Lists the name and the id of every part, useful when you want to change this mod"}
 */

// 国内和其他地区的首页，部分不一样。写在一起就行，现在的首页没有的会被忽略
const RECOMMENDATIONS = ['radar', 'trending', 'recommended', 'podcast', 'bilibili', 'spotlight', 'feed']

function arrange() {
  const hour = new Date().getHours()
  const evening = hour >= neri.settings.get('from') || hour < 5
  // 用户自己关掉的部分不会因为写在 order 里就又出现。想把开着的全藏起来时，应用一个也不藏
  neri.ui.home(evening ? { order: ['continue'], hidden: neri.settings.get('quiet') ? RECOMMENDATIONS : [] } : null)
}

// 写在最外层马上登记，不等异步操作，这样每次启动脚本时首页都不会先变回去再变过来
arrange()
neri.settings.onChange(arrange)
neri.every({ id: 'evening', hours: 0.5, run: arrange })

neri.settings.onClick('list', async () => {
  const sections = await neri.ui.homeSections()
  await neri.ui.dialog({
    title: '首页有哪些部分',
    items: sections.map(({ id, title, visible }) => ({ title, detail: visible ? id : `${id}，已经关掉` })),
  })
})
