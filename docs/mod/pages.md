[English](./pages_EN.md) | [中文](./pages.md)

# 页面、顶栏按钮和标签

模组可以有自己的页面，在首页、媒体库和探索页的顶栏放按钮，也可以把页面放进媒体库或探索页，成为那里的一个标签。

页面由应用来画，你只写内容：标题、列表、歌曲、开关。颜色、间距、动画、深浅色、平板布局和两种界面风格都不用管，跟应用自己的页面是同一套样子。

- [1. 最小的例子](#1-最小的例子)
- [2. 内容块](#2-内容块)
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

不放按钮也能打开：用户在 **设置 → 模组** 里点开你的模组，**页面** 一栏列着全部页面。

完整的例子见 [listening-page.js](./examples/listening-page.js)：记下听过的歌，用页面显示听了多久、最常听谁。

## 2. 内容块

每一块是一个有 `type` 的对象。数组里可以直接写文字，也可以写 `条件 && 内容块`，条件不成立时那一块不显示。

**内容**

| `type` | 可以写的内容 |
|---|---|
| `heading` | `text`、`detail`、`button`（放在右边） |
| `text` | `text`、`style`（`body`、`title`、`caption`、`code`）、`centered`、`selectable` |
| `note` | `title`、`text`、`tone`（`info`、`success`、`warning`、`error`）、`button` |
| `image` | `url`、`ratio`（宽除以高，默认 16 / 9）、`caption`、点击 |
| `stats` | `items: [{ title, value, detail, icon }]`，几个数字 |
| `bars` | `items: [{ title, value, label }]`、`max`，横向的条形图 |
| `progress` | `title`、`detail`、`value`（0 到 1，不写就一直在动） |
| `empty` | `title`、`detail`、`icon`、`button`，什么都没有时的说明 |
| `divider` `space` | 分隔线；空白，`size` 是高度 |

**列表**

| `type` | 可以写的内容 |
|---|---|
| `list` | `items: [{ id, title, detail, icon, coverUrl, value, danger, enabled, 点击 }]`、`more` |
| `songs` | `items`：歌曲。应用给过你的歌、你自己音源里的歌都能直接放进来。点了从那一首开始放这一组，菜单、收藏、下载和别处一样；写了 `onClick` 就改由你处理，参数是 `(song, page)`。`numbered: false` 不显示序号，`more` |
| `playlists` | `items`：你的音源里的歌单，点了直接打开。`grid`、`more` |
| `covers` | `items: [{ id, title, detail, coverUrl, icon, 点击 }]`、`shape`（`square`、`round`、`wide`）、`grid`、`more` |

`grid: true` 时封面铺成一片，每行几个由屏幕宽度决定；不写就是能左右滑的一行。

**控件**

| `type` | 可以写的内容 |
|---|---|
| `button` | 单独一个按钮：`title`、`icon`、`style`（`primary`、`tonal`、`outline`、`text`、`danger`）、`enabled`、点击 |
| `buttons` | `items`：几个按钮，排不下就换行 |
| `tabs` | `options: [{ value, title }]`、`value`、`onChange` |
| `switch` | `title`、`detail`、`icon`、`value`、`enabled`、`onChange` |
| `select` | 和 `switch` 一样，另外有 `options` |
| `slider` | `title`、`detail`、`value`、`min`、`max`、`step`、`unit`、`enabled`、`onChange` |
| `input` | `title`、`value`、`placeholder`、`kind`（`text`、`number`、`password`、`multiline`）、`onChange`、`onSubmit` |
| `search` | `value`、`placeholder`、`onChange`、`onSubmit` |

连着的 `list` 和控件会合成一张卡片，想分开就在中间放一个 `heading` 或 `space`。

图标是 24×24 画布上的 SVG 路径，写法见[手册第 10 节](./guide.md#10-图标)。图片和封面的主机要写进 `@permission network`，也可以直接用 `data:` 图片。

以后的版本会有新的种类。旧版应用遇到不认识的 `type` 会跳过那一块，在日志里写一句，页面的其他部分照常显示。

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

没有写 `value` 时，`switch` 从关着开始，`slider` 从最小值开始，`tabs` 从第一个开始。

## 4. 更新页面

`load` 的第二个参数是这一页，内容块里的函数也都拿得到：

| 写法 | 作用 |
|---|---|
| `page.refresh()` | 重新运行 `load` |
| `page.show(内容)` | 换掉整页，写法和 `load` 返回的一样 |
| `page.update('id', { … })` | 只改一块里的几项，那一块要写 `id`。改进度、改文字用它最省 |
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

一页也可以用 `neri.ui.home` 代替应用的首页，见[接管首页](./home.md)。

想在首页、歌单页这些地方直接放一块内容，用[卡片](./places.md#1-卡片)。

## 9. 试运行

- **编辑器的运行面板**里，每个页面有 **打开页面**：看到的就是真正的页面，能点能滑，从里面打开的下一页也留在编辑器里。点名字则是运行一次 `load`，用文字列出显示了哪些内容。
- 用户正开着页面时保存新的代码，页面会马上用新的代码重新载入。
- **AI 工具**用 `mod_run` 运行 `page.页面id`，得到标题、每一块的内容和能点的地方；`input` 里写 `{"params": {…}}` 带上参数，写 `{"tap": "按钮上的字或者 id", "value": …}` 就点一下再看变成了什么。没有 `page` 的顶栏按钮是 `bar.按钮id`。

## 10. 限制

| 项目 | 限制 |
|---|---|
| 一页的内容块 | 200 块 |
| 一次交出的列表项 | 1000 项，用 `more` 最多接到 10000 项 |
| 一段文字 | 10000 个字符，标题和小字 512 个字符 |
| `load` 和 `more` | 60 秒 |
| 点击 | 5 分钟 |
| 更新 | 每 50 毫秒画一次，中间的自动合并 |
| 每个模组每个位置 | 4 个按钮，4 个标签 |
| `params` | 8000 个字符 |

页面看得见的时候脚本一直留着；关掉或者切走以后和平时一样，闲置 2 分钟就结束，回来时重新载入。没有模组登记页面时，这一整套都不运行。
