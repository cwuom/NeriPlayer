/**
 * @neri 1
 * @id com.example.block-gallery
 * @name 内容块样本
 * @name:en Block gallery
 * @version 1.0.0
 * @author NeriPlayer
 * @description 自由排版、图文混排、图表、卡片和左右滑动都摆在一页里，挑一段照着改就能用
 * @description:en Free layouts, rich text, charts, cards and swiping on one page, ready to copy from
 * @color #4F6BED
 * @icon M4 4H11V11H4ZM13 4H20V11H13ZM4 13H11V20H4ZM13 13H20V20H13Z
 * @permission ui.page
 */

// 每一段都能单独拿走用。颜色写的是主题色的名字，换主题和深浅色时自己会变

const heading = (text, detail) => ({ type: 'heading', text, detail })

/** 一张能点的卡片：左边图标，中间两行字，右边一个箭头 */
const card = (id, icon, title, detail, onClick) => ({
  type: 'view', id, title, layout: 'row', animate: true, onClick,
  style: { padding: 16, gap: 14, align: 'center', corner: 24, color: 'surfaceContainer' },
  items: [
    { type: 'view', layout: 'stack', style: { width: 44, height: 44, align: 'center', justify: 'center', corner: 'full', color: 'primary/0.16' },
      items: [{ type: 'icon', icon, color: 'primary' }] },
    { type: 'view', style: { weight: 1, gap: 2 }, items: [
      { type: 'text', text: title, style: 'title', lines: 1 },
      { type: 'text', text: detail, style: 'caption', lines: 2 },
    ] },
  ],
})

function layouts(state) {
  const grow = async (page) => {
    state.big = !state.big
    // 只写要改的几项，其余的保持原样
    await page.update('spring', { style: { corner: state.big ? 44 : 20, scale: state.big ? 1.04 : 1, color: state.big ? 'tertiaryContainer' : 'surfaceContainer' } })
  }
  return [
    heading('会动的卡片', '点一下，大小、圆角和颜色一起变'),
    card('spring', 'Star', '点我', '动画由应用来画，脚本只说变成什么样', grow),
    heading('叠在一起', '渐变、透明度和转过去的图标'),
    {
      type: 'view', layout: 'stack', bleed: true,
      style: { height: 168, justify: 'end', padding: 24, gradient: { colors: ['primary', 'tertiary'], angle: 25 } },
      items: [
        { type: 'view', layout: 'row', style: { width: 'fill', justify: 'end' }, items: [
          { type: 'icon', icon: 'Album', size: 132, color: 'onPrimary/0.22', style: { rotate: -14, offset: [18, 20] } },
        ] },
        { type: 'text', text: '一直画到屏幕两边', size: 26, weight: 700, color: 'onPrimary' },
      ],
    },
    { type: 'heading', text: '左右滑一滑', detail: '标题也能点，后面会多一个箭头', open: 'about' },
    {
      type: 'view', layout: 'row', scroll: true, bleed: true, style: { gap: 12, padding: [0, 16] },
      items: ['Piano', 'Mic', 'Speaker', 'Radio', 'Podcasts', 'Lyrics'].map((icon, index) => ({
        type: 'view', layout: 'stack', style: { width: 132, height: 132, corner: 24, align: 'center', justify: 'center', color: 'secondaryContainer' },
        items: [
          // 同一个图标放大、虚化以后垫在下面
          { type: 'icon', icon, size: 96, color: 'primary/0.5', style: { blur: 18 } },
          { type: 'icon', icon, size: 36 },
        ],
      })),
    },
    heading('排不下就换行'),
    { type: 'view', layout: 'flow', style: { gap: 8 }, items: ['华语', '日语', '纯音乐', '现场', '翻唱', '电影原声', '睡前'].map((text) => ({
      type: 'view', style: { padding: [6, 14], corner: 'full', border: { width: 1, color: 'outlineVariant' } }, items: [text],
    })) },
    heading('一格一块'),
    { type: 'grid', minWidth: 150, items: [['Headphones', '耳机', '接上就继续'], ['Nightlife', '睡前', '半小时后停下'], ['Mood', '心情', '听起来轻快'], ['Bolt', '运动', '每分钟 150 拍']]
      .map(([icon, title, detail]) => ({ type: 'view', style: { padding: 16, gap: 6, corner: 20, color: 'surfaceContainerHigh' }, items: [
        { type: 'icon', icon, color: 'primary' }, { type: 'text', text: title, style: 'title' }, { type: 'text', text: detail, style: 'caption' },
      ] })) },
  ]
}

const TITLES = ['晴天', '稻香', '夜曲', '七里香', '彩虹']

/** 往左滑移除，往右滑收藏，右边的按钮和三个点里还有别的 */
function rows(state) {
  state.left ??= TITLES
  state.liked ??= []
  const show = (page) => page.update('rows', { items: rows(state) })
  return state.left.map((title) => ({
    id: title, title, icon: 'MusicNote', value: state.liked.includes(title) ? '已收藏' : '',
    menu: [
      { title: '排到最前面', icon: 'SwapHoriz', onClick: (page) => { state.left = [title, ...state.left.filter((it) => it !== title)]; return show(page) } },
      { title: '全部放回来', icon: 'Sync', onClick: (page) => { state.left = TITLES; return show(page) } },
    ],
    swipe: {
      start: { title: '收藏', icon: 'Favorite', style: 'primary', onClick: (page) => { state.liked = [...state.liked, title]; return show(page) } },
      end: { title: '移除', icon: 'Delete', style: 'danger', onClick: (page) => { state.left = state.left.filter((it) => it !== title); return show(page) } },
    },
  }))
}

const lists = (state) => [
  heading('左右滑一滑', '也可以点右边的三个点'),
  { type: 'list', id: 'rows', items: rows(state) },
  heading('叠两行，左右滑'),
  { type: 'covers', rows: 2, items: ['Album', 'Radio', 'Piano', 'Mic', 'Speaker', 'Podcasts', 'GraphicEq', 'Lyrics'].map((icon, index) => ({
    title: `第 ${index + 1} 张`, detail: '点封面右下角的按钮', icon, badge: index === 0 ? '新' : null,
    overlay: { title: '播放', icon: 'PlayCircle', onClick: () => console.log('play', index + 1) },
  })) },
]

const charts = () => [
  heading('这一周', '两条线放在一起比'),
  { type: 'chart', kind: 'area', unit: ' 分钟', labels: ['一', '二', '三', '四', '五', '六', '日'], series: [
    { title: '本周', values: [32, 48, 20, 65, 40, 96, 72] },
    { title: '上周', values: [28, 30, 44, 35, 52, 60, 58] },
  ] },
  heading('都听了什么'),
  { type: 'chart', kind: 'donut', center: '6 小时', items: [
    { title: '流行', value: 46 }, { title: '摇滚', value: 27 }, { title: '电子', value: 18 }, { title: '古典', value: 9 },
  ] },
]

const STORY = `
## 用 Markdown 写
一段普通的话，里面有**粗体**、*斜体*、~~划掉的字~~和 \`代码\`。

- 列表
- 也可以[打开自己的一页](page:about)

> 引用别人说的话
`

const texts = () => [
  { type: 'text', markdown: true, text: STORY },
  heading('逐段决定样子'),
  { type: 'text', selectable: true, spans: [
    { text: '今天听了 ' }, { text: '3 小时', bold: true, size: 24, color: 'primary' },
    { text: '，比昨天多。' }, { text: '这是什么？', underline: true, onClick: (page) => page.open('about') },
  ] },
]

neri.ui.page({
  id: 'gallery',
  title: '内容块样本',
  description: '每一种内容块长什么样',
  load: (params, page) => {
    // 旧版应用不认识这些内容块，会整块跳过，先说一声比空白好
    if (!neri.has('ui.blocks')) return [{ type: 'empty', title: '请先更新应用', detail: '这一页用到的内容块要新一点的版本' }]
    page.state.speed ??= []
    return [
      {
        type: 'hero', title: '内容块样本', detail: '照着改就能用', icon: 'Palette', facts: ['自由排版', '图表', '图文混排'],
        description: '这一页只用了页面权限，不联网，也不读取任何数据。每一段写法都在脚本里，复制出来改几个字就是自己的。',
        buttons: [{ title: '这是什么', icon: 'Info', style: 'primary', open: 'about' }],
      },
      { type: 'chips', multiple: true, value: page.state.speed, options: [{ value: 'slow', title: '慢歌', icon: 'Nightlife' }, { value: 'fast', title: '快歌', icon: 'Bolt' }, { value: 'live', title: '现场', icon: 'Mic' }],
        onChange: (value) => { page.state.speed = value } },
      { type: 'pager', sticky: true, pages: [
        { id: 'layout', title: '排版', blocks: layouts(page.state) },
        { id: 'list', title: '列表', blocks: lists(page.state) },
        { id: 'chart', title: '图表', blocks: charts() },
        { id: 'text', title: '文字', blocks: texts() },
      ] },
    ]
  },
})

neri.ui.page({
  id: 'about',
  title: '关于这一页',
  load: () => [
    card('about', 'Code', '脚本里只有内容', '没有写任何动画、边距和深色模式的代码'),
    { type: 'button', title: '返回', style: 'tonal', onClick: (page) => page.back() },
  ],
})
