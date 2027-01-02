[English](./pages_EN.md) | [中文](./pages.md)

# 页面、顶栏按钮和标签

模组可以有自己的页面，在首页、媒体库和探索页的顶栏放按钮，也可以把页面放进媒体库或探索页，成为那里的一个标签。

页面由应用来画，你只写内容：标题、列表、歌曲、开关。颜色、间距、动画、深浅色、平板布局和两种界面风格都不用管，跟应用自己的页面是同一套样子。

- [1. 最小的例子](#1-最小的例子)
- [2. 内容块](#2-内容块)
  - [图文混排的文字](#图文混排的文字)
  - [大图、图表和格子](#大图图表和格子)
  - [可以左右滑的标签](#可以左右滑的标签)
- [3. 点击和控件](#3-点击和控件)
- [4. 更新页面](#4-更新页面)
- [5. 长列表](#5-长列表)
- [6. 打开别的页面](#6-打开别的页面)
- [7. 顶栏按钮](#7-顶栏按钮)
- [8. 媒体库和探索页里的标签](#8-媒体库和探索页里的标签)
- [9. 试运行](#9-试运行)
- [10. 限制](#10-限制)

## 1. 最小的例子

```js
/**
 * @neri 1
 * @id com.example.hello-page
 * @name 我的页面
 * @permission ui.page
 * @permission ui.bar
 */

neri.ui.page({
  id: 'main',
  title: '我的页面',
  load: () => [
    { type: 'heading', text: '你好' },
    { type: 'text', text: '这一页由模组来写，由应用来画。' },
  ],
})

neri.ui.button({ id: 'main', place: 'library.top', title: '我的页面', page: 'main' })
```

`load(params, page)` 在打开页面、下拉刷新和点重试时运行，可以是异步函数，最多一分钟。出错时页面上会写出原因，已经显示的内容不会消失。

返回一组内容块，或者连标题栏一起返回：

```js
load: async () => ({
  title: '换一个标题',
  actions: [{ title: '刷新', icon: ICON, onClick: (page) => page.refresh() }],   // 标题栏右边，超过三个收进菜单
  blocks: [ /* … */ ],
})
```

内容离屏幕两边默认 16，和应用的列表一样。想和应用的首页排得一样齐，就在 `neri.ui.page` 里写 `inset: 24`，可以用 8 到 64。

不放按钮也能打开：用户在 **设置 → 模组** 里点开你的模组，**页面** 一栏列着全部页面。只给卡片、标签或别的页面用的那一页，写上 `hidden: true` 就不列出来，照样能打开；旧版应用会当作没写。

完整的例子见 [listening-page.js](https://github.com/cwuom/NeriPlayer-Core/blob/39552f1b8f7953ccf1d8e48c24eb2e28059d40a6/mod/examples/listening-page.js)：记下听过的歌，用页面显示听了多久、最常听谁。

## 2. 内容块

每一块是一个有 `type` 的对象。数组里可以直接写文字，也可以写 `条件 && 内容块`，条件不成立时那一块不显示。

**内容**

| `type` | 可以写的内容 |
|---|---|
| `heading` | `text`、`detail`、`button`（放在右边）、点击。写了点击时整行都能点，标题后面多一个箭头 |
| `text` | `text`、`style`（`body`、`title`、`caption`、`code`）、`centered`、`selectable`、`lines`（最多几行）、`size`、`weight`、`color`、`align`。粗体、链接和列表见[图文混排的文字](#图文混排的文字) |
| `note` | `title`、`text`、`tone`（`info`、`success`、`warning`、`error`）、`button` |
| `image` | `url`、`ratio`（宽除以高，默认 16 / 9）、`caption`、点击 |
| `stats` | `items: [{ title, value, detail, icon }]`，几个数字 |
| `bars` | `items: [{ title, value, label }]`、`max`，横向的条形图 |
| `progress` | `title`、`detail`、`value`（0 到 1，不写就一直在动） |
| `empty` | `title`、`detail`、`icon`、`button`，什么都没有时的说明 |
| `divider` `space` | 分隔线；空白，`size` 是高度 |
| `hero` | `title`、`detail`、`facts`（几个短句）、`description`（太长时可以展开）、`coverUrl`、`backdropUrl`、`icon`、`shape`、`buttons`，页面最上面的大图 |
| `chart` | `kind`（`line`、`area`、`donut`）、`series` 或 `items`、`labels`、`unit`、`height`，见[大图、图表和格子](#大图图表和格子) |
| `icon` | `icon`、`size`、`color`、`title`（读屏念的名字）、点击 |
| `view` | 自由排版，见[自由排版](./layout.md) |

**列表**

| `type` | 可以写的内容 |
|---|---|
| `list` | `items: [{ id, title, detail, icon, coverUrl, value, danger, enabled, menu, buttons, swipe, 点击 }]`、`more` |
| `songs` | `items`：歌曲。应用给过你的歌、你自己音源里的歌都能直接放进来。点了从那一首开始放这一组，菜单、收藏、下载和别处一样；写了 `onClick` 就改由你处理，参数是 `(song, page)`。`numbered: false` 不显示序号，`rows: 3` 改成三首一列、能左右滑的一排，`paged: true` 改成四首一页、下面有页码点，和应用首页的榜单一样，菜单里的几项也和榜单相同，最多显示前 28 首；平板上放得下时并排两三列。`more` 只用在平常那种往下排的列表里 |
| `playlists` | `items`：你的音源里的歌单，点了直接打开。`grid`、`rows`、`more` |
| `covers` | `items: [{ id, title, detail, coverUrl, icon, badge, overlay, 点击 }]`、`shape`（`square`、`round`、`wide`）、`grid`、`rows`、`more` |
| `grid` | `items`：任何内容块，一格一个。`columns` 是几列，不写就按 `minWidth`（默认 160）算出放得下几列，`gap` 是间隔 |

`grid: true` 时封面铺成一片，每行几个由屏幕宽度决定；不写就是能左右滑的一行，`rows: 2` 时上下叠两行。

列表里的一行除了点击，还可以带更多动作，每个动作的写法都和[按钮](#3-点击和控件)一样：

```js
{
  title: '晴天', detail: '周杰伦',
  menu: [{ title: '复制歌名', onClick: () => neri.ui.copy('晴天') }],              // 右边的三个点，最多 12 项
  buttons: [{ title: '播放', icon: 'PlayCircle', onClick: () => play() }],              // 右边的小按钮，最多 3 个
  swipe: { title: '移除', style: 'danger', onClick: (page) => remove(page) },     // 往左滑露出来，滑够了松手就做
}
```

两边都想能滑时写 `swipe: { start: { … }, end: { … } }`。`overlay` 是封面右下角的圆按钮，点它不会打开封面，常用来直接播放。

**控件**

| `type` | 可以写的内容 |
|---|---|
| `button` | 单独一个按钮：`title`、`icon`、`style`（`primary`、`tonal`、`outline`、`text`、`danger`）、`enabled`、点击 |
| `buttons` | `items`：几个按钮，排不下就换行 |
| `tabs` | `options: [{ value, title }]`、`value`、`sticky`、`onChange` |
| `chips` | 一排小圆角按钮：`options: [{ value, title, icon }]`、`multiple`、`wrap`（换行，不写就左右滑）、`value`、`sticky`、`onChange`。`multiple` 时值是一个数组 |
| `pager` | 能左右滑动切换的几页，见[可以左右滑的标签](#可以左右滑的标签) |
| `switch` | `title`、`detail`、`icon`、`value`、`enabled`、`onChange` |
| `select` | 和 `switch` 一样，另外有 `options` |
| `slider` | `title`、`detail`、`value`、`min`、`max`、`step`、`unit`、`enabled`、`onChange` |
| `input` | `title`、`value`、`placeholder`、`kind`（`text`、`number`、`password`、`multiline`）、`onChange`、`onSubmit` |
| `search` | `value`、`placeholder`、`onChange`、`onSubmit` |

连着的 `list` 和控件会合成一张卡片，想分开就在中间放一个 `heading` 或 `space`。

`heading`、`tabs`、`chips` 和 `pager` 写 `sticky: true` 时，滚到顶上就停在那里，下面的内容从它后面过去。装在 `pager` 和 `view` 里的不会停。

图标是 24×24 画布上的 SVG 路径，写法见[手册第 10 节](./guide.md#10-图标)。应用自带的图标可以只写名字，比如 `'PlayCircle'`，名单在[手册](./guide.md#换个样子)里。图片和封面的主机要写进 `@permission network`，也可以写[包里的路径](./packages.md#5-图片数据和大文件)，例如 `assets/cover.webp`。

以后的版本会有新的种类。旧版应用遇到不认识的 `type` 会跳过那一块，在日志里写一句，页面的其他部分照常显示。`hero`、`chips`、`pager`、`grid`、`chart`、`icon`、`view` 和这一节里的图文混排是后来加的，`neri.has('ui.blocks')` 说明应用认识它们。

### 图文混排的文字

写了 `markdown: true` 时，应用认得标题、列表、引用、代码、粗体、斜体、删除线和链接：

```js
{ type: 'text', markdown: true, text: `
## 更新内容
- **搜索**快了很多
- 看[完整说明](https://example.com/news)，或者[我听过的歌](page:history)
` }
```

`https://` 的链接先给用户看网址再打开，要有权限 `ui.share`；`page:编号` 打开你自己的一页。没有闭合的记号当作普通文字，HTML 和图片不认。

想逐段决定样子就写 `spans`：

```js
{ type: 'text', spans: [
  { text: '今天听了 ' },
  { text: '3 小时', bold: true, color: 'primary', size: 22 },
  { text: ' 看看都有哪些', underline: true, onClick: (page) => page.open('history') },
] }
```

每一段可以写 `bold`、`italic`、`underline`、`strike`、`code`、`color`、`size`、`url`、`onClick` 和 `open`。

### 大图、图表和格子

```js
{
  type: 'hero', title: '晚安电台', detail: '每天更新', coverUrl: COVER,
  facts: ['128 首', '6 小时'], description: '适合睡前听的歌……',
  buttons: [{ title: '播放', icon: 'PlayCircle', style: 'primary', onClick: () => play() }],
}
```

没有写 `backdropUrl` 时，封面虚化以后铺在后面；两样都没有就用主题色。

```js
{ type: 'chart', kind: 'area', unit: ' 分钟', labels: ['周一', '周二', '周三'], series: [{ title: '本周', values: [32, 48, 20] }] }
{ type: 'chart', kind: 'donut', center: '6 小时', items: [{ title: '流行', value: 60 }, { title: '摇滚', value: 40, color: 'tertiary' }] }
```

折线和面积图最多 6 条线，每条最多 400 个点，`min` 和 `max` 不写时按数据来。环形图最多 24 块，`center` 是中间的字，`legend: false` 不显示图例。

### 可以左右滑的标签

```js
{
  type: 'pager', id: 'kinds', sticky: true,
  pages: [
    { id: 'songs', title: '单曲', blocks: [{ type: 'songs', items: songs }] },
    { id: 'albums', title: '专辑', blocks: [{ type: 'covers', grid: true, items: albums }] },
  ],
}
```

点标签或者左右滑都能换页，最多 20 页。所有页的内容一次交给应用，再长的列表也只画看得见的部分。想等用户翻到了再去取，就先放一个 `progress`，在 `onChange(value, page)` 里用 `page.update` 补上内容。

## 3. 点击和控件

点击有两种写法：

- `onClick: async (page) => { … }` 交给脚本处理。运行超过 0.3 秒时显示转圈，做完之前再点也不会重复运行。最多 5 分钟。抛出错误时用户会看到提示，原因和行号写进日志。
- `open: '页面的 id'` 由应用直接打开，不用等脚本，见[第 6 节](#6-打开别的页面)。

点击算作用户的操作，所以 `onClick` 和 `onChange` 里可以用 `neri.ui.dialog`、`copy`、`share` 和 `open`，规则和[菜单](./guide.md#只能在用户点了以后用)一样。

控件的 `onChange(value, page)` 在用户改了以后运行：滑块松手时，输入框停下来 0.3 秒后。控件会马上显示用户改成的样子，不等脚本；脚本抛出错误时退回原来的值。

`value` 可以不写，这时由应用记着用户选了什么，重新载入也不会丢，页面关掉就没了。写了 `value` 就以你写的为准：

```js
load: async (params, page) => {
  const quiet = (await neri.storage.get('quiet')) ?? false
  return [{
    type: 'switch', title: '安静一点', value: quiet,
    onChange: (value) => neri.storage.set('quiet', value),
  }]
}
```

没有写 `value` 时，`switch` 从关着开始，`slider` 从最小值开始，`tabs` 和 `pager` 从第一个开始，`chips` 一个也不选。

## 4. 更新页面

`load` 的第二个参数是这一页，内容块里的函数也都拿得到：

| 写法 | 作用 |
|---|---|
| `page.refresh()` | 重新运行 `load` |
| `page.show(内容)` | 换掉整页，写法和 `load` 返回的一样 |
| `page.update('id', { … })` | 只改一块里的几项，那一块要写 `id`，装在别的内容块里的也能改。改进度、改文字用它最省 |
| `page.state` | 随便放点东西，页面关掉就没了。选中了哪个标签可以记在这里 |
| `page.interval(毫秒, 函数)` | 页面看得见的时候定时运行，切走或者锁屏就停。最短 250 毫秒 |
| `page.cleanup(函数)` | 重新载入之前和页面关掉时执行 |
| `page.back()` | 关掉这一页。在[弹窗](./guide.md#在弹窗里放内容块)里可以写 `page.back(回答)` |
| `page.params`、`page.id`、`page.closed` | 打开时带来的参数、页面的 id、是不是已经关掉 |

```js
load: (params, page) => {
  page.interval(1000, async () => {
    const { positionMs, song } = await neri.player.current()
    await page.update('progress', { value: song ? positionMs / song.durationMs : 0 })
  })
  return [{ type: 'progress', id: 'progress', title: '放到哪里了', value: 0 }]
}
```

连着载入几次时只认最后一次。被换掉的那次如果还没做完，它再改内容不会生效，再登记的定时不会开始，`cleanup` 会马上执行，不用自己判断。`load` 拿到的 `page` 只管那一次载入；在按钮里先 `refresh()` 再登记定时，用传给按钮函数的那个 `page`。

更新比屏幕画得快时会自动合并，只画最后的样子，不用自己限速。页面里的函数在内容换掉以后就失效，不需要清理。

`refreshOnShow: true` 时，用户从别的页面回来会再载入一次。

## 5. 长列表

`list`、`songs`、`playlists` 和 `covers` 可以一页一页取。快翻到底时应用会调用 `more`，页码从 2 开始；没取到时显示重试，不影响已经有的内容。

```js
load: async () => {
  const first = await fetchPage(1)
  return [{
    type: 'songs',
    items: first.songs,
    more: first.hasMore && (async (number) => {
      const next = await fetchPage(number)
      return { items: next.songs, hasMore: next.hasMore }
    }),
  }]
}
```

只画屏幕上看得见的部分，几千行也不会卡。会变动的列表给每一项写上 `id`，增加、删除和换位置时才有动画。

## 6. 打开别的页面

```js
{ title: '看看这位歌手', open: { page: 'artist', params: { artist } } }   // 应用直接打开
{ title: '打开歌单', open: { playlist } }                                 // 自己音源里的，也可以是 { album } 或 { artist }
await page.open('artist', { artist })                                     // 在函数里打开
await neri.ui.openPage('artist', { artist })                              // 菜单和按钮里也能用
```

页面一层层叠上去，按返回回到上一页。`params` 会写进页面的地址，应用被系统关掉再回来也还是这一页，所以只能放文字、数字、数组和对象，最多 8000 个字符。只能打开自己的页面。应用在后台，或者不是用户刚刚点过时，`openPage` 不会打断用户。

只是问一件小事时不用开一页，同样的内容块也能[放进弹窗](./guide.md#在弹窗里放内容块)。

## 7. 顶栏按钮

权限：`ui.bar`，写了 `page` 的还要有 `ui.page`。

```js
neri.ui.button({
  id: 'report',              // 同一个 id 再调用一次就换掉它
  place: 'library.top',      // home.top、library.top、explore.top
  title: '听歌报告',          // 收进菜单时显示，读屏也念这个
  icon: ICON,
  badge: 3,                  // true 是一个点，也可以是数字或很短的文字
  page: 'report',            // 点了打开这一页。不写 page 时运行 onClick
})
```

写了 `page` 时点击由应用处理，不用先启动脚本，打开更快。只有需要当场做点什么时才用 `onClick`。

每个位置最多露出两个模组按钮，再多就收进一个菜单，应用自己的按钮不会被挤走。`neri.ui.button` 返回一个函数，调用它就收回按钮。

歌单、专辑、歌手的详情页和播放页的顶栏也能放按钮，点的时候知道是哪一个，见[放进应用自己的页面](./places.md#2-详情页和播放页的按钮)。

按钮记在快照里，启动应用时不用运行模组就会出现。脚本每次重新运行都会把最外层再执行一遍，所以角标要按存起来的内容写，不能只在事件里改一次。

## 8. 媒体库和探索页里的标签

```js
neri.ui.tab({ place: 'library', page: 'notes' })                       // 名字和图标沿用页面的
neri.ui.tab({ id: 'new', place: 'explore', page: 'feed', title: '新歌', params: { kind: 'new' } })
```

标签和模组音源排在一起，用户可以长按拖动换位置，也能在设置里隐藏整栏。没有切到的标签不会载入，也不占用任何东西。

电视和车机界面不画模组的页面，媒体库里也就没有这些标签。音源写了 `playlists`，歌单在那里照样列得出来。

你的模组有音源时，应用已经给它画了一页。想自己来画，就写 `source: true`：

```js
neri.ui.tab({ place: 'library', page: 'mine', source: true })
```

这时还是原来那个标签，用户排好的位置不变，登录提示、新建歌单的按钮和“添加到歌单”里的那一组都还在，只有内容换成你的页面。换账号，或者用户在应用里改了这个平台的歌单以后，页面会重新载入。放在探索页时，用户输入关键词以后显示音源搜到的结果。

一页也可以用 `neri.ui.home` 代替应用的首页，见[接管首页](./home.md)。

想在首页、歌单页这些地方直接放一块内容，用[卡片](./places.md#1-卡片)。

## 9. 试运行

- **编辑器的运行面板**里，每个页面有 **打开页面**：看到的就是真正的页面，能点能滑，从里面打开的下一页也留在编辑器里。点名字则是运行一次 `load`，用文字列出显示了哪些内容。
- 用户正开着页面时保存新的代码，页面会马上用新的代码重新载入。
- **AI 工具**用 `mod_run` 运行 `page.页面id`，得到标题、每一块的内容和能点的地方；`input` 里写 `{"params": {…}}` 带上参数，写 `{"tap": "按钮上的字或者 id", "value": …}` 就点一下再看变成了什么。没有 `page` 的顶栏按钮是 `bar.按钮id`。

## 10. 限制

| 项目 | 限制 |
|---|---|
| 一页的内容块 | 200 块，装在里面的另外算，最多 1000 块、8 层 |
| 装在 `view`、`grid` 和卡片里的列表 | 只画前 50 项，长列表直接写在页面上 |
| 一次交出的列表项 | 1000 项，用 `more` 最多接到 10000 项 |
| 一段文字 | 10000 个字符，标题和小字 512 个字符 |
| `load` 和 `more` | 60 秒 |
| 点击 | 5 分钟 |
| 更新 | 每 50 毫秒画一次，中间的自动合并 |
| 每个模组每个位置 | 4 个按钮，4 个标签 |
| `params` | 8000 个字符 |

页面看得见的时候脚本一直留着；关掉或者切走以后和平时一样，闲置 2 分钟就结束，回来时重新载入。没有模组登记页面时，这一整套都不运行。

`inset`、`paged`、能点的 `heading`、`scroll` 和 `blur` 是后来加的，旧版应用会当作没写。需要分开处理时用 `neri.has('ui.page.look')`，标签的 `source` 用 `neri.has('ui.tab.source')`。
