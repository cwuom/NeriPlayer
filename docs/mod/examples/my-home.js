/**
 * @neri 1
 * @id com.example.my-home
 * @name 我的首页
 * @name:en My Home
 * @version 1.0.0
 * @author NeriPlayer
 * @description 用自己排的一页代替应用的首页：接着上次的歌听、好久没听的歌、最近听了多久、我的歌单。不联网
 * @description:en Your own page in place of the Home of the app: pick up where you stopped, songs you have not heard for a while, how much you listened and your playlists. Never goes online
 * @color #6C7BD9
 * @icon M12 3.500L3 11V20.500H9.500V14.500H14.500V20.500H21V11Z
 * @permission ui.home
 * @permission ui.page
 * @permission history.read
 * @permission library.read
 * @permission player.control
 * @permission storage
 * @setting {"key":"name","type":"text","title":"怎么称呼你","title:en":"Your name","default":""}
 * @setting {"key":"days","type":"select","title":"统计多久","title:en":"Days to count","default":"7","options":[{"value":"7","title":"最近 7 天","title:en":"Last 7 days"},{"value":"30","title":"最近 30 天","title:en":"Last 30 days"}]}
 * @setting {"key":"playlists","type":"switch","title":"显示我的歌单","title:en":"Show my playlists","default":true}
 */

// 接管首页要两样东西：用 neri.ui.page 登记一页，再用 neri.ui.home 说首页换成它
// 这个模组关掉、出错或者被收回权限以后，应用自己的首页会回来。设置里的“首页”也随时能换回去
//
// 收听记录很私人，所以不申请 network，用户一看就知道记录发不出去
// 颜色只写主题里的名字，用户换主题、换深浅色时这一页跟着变

const MINUTE = 60_000
const DAY = 24 * 60 * MINUTE
const SHELF = 18
const PLAYLISTS = 12
const PAGE = 100

const duration = (ms) => (ms < 100 * MINUTE ? `${Math.round(ms / MINUTE)} 分钟` : `${(ms / 60 / MINUTE).toFixed(1)} 小时`)
const songsIn = ({ items }) => items.map(({ song }) => song)
const shuffled = (songs) => songs.map((song) => [Math.random(), song]).sort(([one], [other]) => one - other).map(([, song]) => song)
const isLong = ({ lastAt }) => lastAt && Date.now() - lastAt > 60 * DAY

function greeting() {
  const hour = new Date().getHours()
  const words = hour < 5 ? '夜深了' : hour < 11 ? '早上好' : hour < 14 ? '中午好' : hour < 18 ? '下午好' : '晚上好'
  const name = neri.settings.get('name').trim()
  return name ? `${name}，${words}` : words
}

// ---------- 一块一块地排 ----------
// 每一块自己去取内容，返回一组内容块。首页天天要看，哪一块取不到就不显示，别的照常

async function top() {
  const recent = songsIn(await neri.history.songs({ sort: 'recent', limit: SHELF }))
  if (!recent.length) return [{ type: 'empty', icon: 'Headphones', title: greeting(), detail: '去听几首歌，这里就会热闹起来' }]
  const often = async () => songsIn(await neri.history.songs({ sort: 'plays', limit: 200 }))
  return [{
    type: 'hero',
    title: greeting(),
    detail: `上次听到《${recent[0].title}》`,
    // 封面虚化以后铺在后面，所以每天打开都不太一样
    coverUrl: recent[0].coverUrl,
    icon: 'MusicNote',
    buttons: [
      { title: '接着听', icon: 'PlayCircle', style: 'primary', onClick: () => neri.player.playSongs(recent) },
      { title: '随便听听', icon: 'Casino', onClick: async () => neri.player.playSongs(shuffled(await often())) },
    ],
  }]
}

const LISTS = {
  recent: { title: '最近听过', icon: 'History', read: () => neri.history.songs({ sort: 'recent', limit: SHELF }) },
  often: { title: '这阵子常听', icon: 'LocalFireDepartment', read: () => neri.history.songs({ days: 30, sort: 'plays', limit: SHELF }) },
  // 以前很喜欢，但是两个月没有碰过
  forgotten: {
    title: '好久没听', icon: 'Timer',
    read: async () => ({ items: (await neri.history.songs({ sort: 'plays', limit: 200 })).items.filter(isLong).slice(0, SHELF) }),
  },
}

async function shelf(page) {
  const picked = page.state.list ?? 'recent'
  const songs = songsIn(await LISTS[picked].read())
  if (!songs.length && picked === 'recent') return []
  return [
    {
      type: 'chips',
      id: 'lists',
      value: picked,
      options: Object.entries(LISTS).map(([value, { title, icon }]) => ({ value, title, icon })),
      onChange: (value) => {
        // 再点一次选中的那个会得到 null，这里总要留着一个，所以保持原样
        if (value) page.state.list = value
        return page.refresh()
      },
    },
    // 四首一页，下面有页码点，和应用首页的榜单一样
    songs.length > 0 && { type: 'songs', id: 'shelf', items: songs, paged: true },
    !songs.length && { type: 'text', style: 'caption', text: '这里还没有歌，过一阵子再来看看' },
  ]
}

/** 一张小卡片：图标、大字和一行说明。写了底色以后，文字会自动用看得清的颜色 */
const tile = (color, icon, big, small) => ({
  type: 'view',
  style: { weight: 1, padding: 16, gap: 8, corner: 24, color },
  items: [
    { type: 'icon', icon, size: 22 },
    { type: 'text', text: big, size: 21, weight: 600, lines: 1 },
    { type: 'text', style: 'caption', text: small, lines: 2 },
  ],
})

/** 没听歌的那几天不在记录里，补成 0，图上才不会少几天 */
function everyDay(days, count) {
  const heard = new Map(days.map(({ day, listenMs }) => [day, listenMs]))
  const today = new Date()
  return Array.from({ length: count }, (_, index) => {
    const date = new Date(today.getFullYear(), today.getMonth(), today.getDate() - (count - 1 - index))
    const [month, day] = [date.getMonth() + 1, date.getDate()]
    const key = `${date.getFullYear()}-${String(month).padStart(2, '0')}-${String(day).padStart(2, '0')}`
    return { label: `${month}/${day}`, minutes: Math.round((heard.get(key) ?? 0) / MINUTE) }
  })
}

async function numbers() {
  const count = Number(neri.settings.get('days'))
  const total = await neri.history.summary({ days: count })
  if (!total.plays) return []
  const [favorite] = (await neri.history.artists({ days: count, sort: 'time', limit: 1 })).items
  const days = everyDay((await neri.history.days({ days: count, limit: count })).items, count)
  return [
    { type: 'heading', text: `最近 ${count} 天`, detail: `${total.songs} 首歌，${total.activeDays} 天有音乐` },
    {
      type: 'view',
      layout: 'row',
      style: { gap: 12, align: 'stretch' },
      items: [
        tile('primaryContainer', 'Headphones', duration(total.listenMs), '听歌的时间'),
        favorite && tile('surfaceContainerHigh', 'Person', favorite.name, `陪你最久，${duration(favorite.listenMs)}`),
      ],
    },
    {
      type: 'chart', kind: 'area', height: 120, legend: false, min: 0, unit: '分',
      labels: days.map(({ label }) => label),
      series: [{ title: '每天听了多久', values: days.map(({ minutes }) => minutes) }],
    },
  ]
}

const isKnown = ({ id, songCount }, covers) => covers[id]?.songCount === songCount

/** 歌单的封面用第一首歌的。读整张歌单比较慢，所以先把首页画出来，再在后面找，找到的记下来下次直接用 */
async function findCovers(page, lists, known) {
  const covers = {}
  for (const list of lists) {
    covers[list.id] = isKnown(list, known) ? known[list.id] : { songCount: list.songCount, url: (await neri.library.songs(list.id))[0]?.coverUrl ?? null }
  }
  await neri.storage.set('covers', covers)
  await page.refresh()
}

async function playlists(page) {
  if (!neri.settings.get('playlists')) return []
  const mine = (await neri.library.playlists()).filter(({ songCount }) => songCount > 0).slice(0, PLAYLISTS)
  if (!mine.length) return []
  const covers = (await neri.storage.get('covers')) ?? {}
  if (!page.state.finding && !mine.every((list) => isKnown(list, covers))) {
    page.state.finding = findCovers(page, mine, covers).catch((error) => console.warn(error)).finally(() => { page.state.finding = null })
  }
  return [
    { type: 'heading', text: '我的歌单' },
    {
      type: 'covers',
      id: 'playlists',
      items: mine.map(({ id, title, songCount, favorites }) => ({
        id, title, detail: `${songCount} 首`, icon: favorites ? 'Favorite' : 'QueueMusic', coverUrl: covers[id]?.url,
        open: { page: 'playlist', params: { id, title } },
        // 封面角上的按钮单独点，直接开始放
        overlay: { title: `播放${title}`, icon: 'PlayCircle', onClick: async () => neri.player.playSongs(await neri.library.songs(id)) },
      })),
    },
  ]
}

// ---------- 登记 ----------

neri.ui.page({
  id: 'home',
  title: '我的首页',
  icon: 'Cottage',
  description: '代替应用的首页',
  // 两边的空和应用自己的首页一样
  inset: 24,
  // 听完歌回到首页时重新取一次
  refreshOnShow: true,
  load: (params, page) => Promise.all([top, shelf, numbers, playlists].map(async (part) => {
    try {
      return await part(page)
    } catch (error) {
      console.warn('首页少了一块：', error)
      return []
    }
  })),
})

neri.ui.page({
  id: 'playlist',
  title: '歌单',
  load: async ({ id, title }) => {
    // 从模组详情里打开时没有参数
    if (!id) return [{ type: 'empty', icon: 'QueueMusic', title: '从首页选一张歌单', button: { title: '去首页', open: 'home' } }]
    const songs = await neri.library.songs(id)
    // 几千首的歌单也先交一百首，快翻到底时应用再来要下一页
    const part = (number) => ({ items: songs.slice((number - 1) * PAGE, number * PAGE), hasMore: songs.length > number * PAGE })
    return {
      title,
      blocks: [
        {
          type: 'hero',
          title,
          detail: `${songs.length} 首歌`,
          coverUrl: songs[0]?.coverUrl,
          icon: 'QueueMusic',
          buttons: [
            { title: '播放全部', icon: 'PlayCircle', style: 'primary', onClick: () => neri.player.playSongs(songs) },
            { title: '打乱播放', icon: 'Casino', onClick: () => neri.player.playSongs(shuffled(songs)) },
          ],
        },
        { type: 'songs', items: part(1).items, more: part(1).hasMore && part },
      ],
    }
  },
})

// 用户打开模组以后首页就换成这一页。想还回去时写 neri.ui.home(null)
neri.ui.home({ page: 'home' })
