[English](./places_EN.md) | [中文](./places.md)

# 放进应用自己的页面

除了自己的页面，模组还能把内容、按钮和菜单项放进应用原来的页面里：首页上的一块内容，歌单页顶栏的按钮，长按专辑时的一个操作。用户不用特意去找你的页面，用到的时候它就在那里。

三样东西都知道用户正在看哪一个歌单、专辑、歌手或哪首歌。

- [1. 卡片](#1-卡片)
- [2. 详情页和播放页的按钮](#2-详情页和播放页的按钮)
- [3. 歌单、专辑、歌手和多选的菜单](#3-歌单专辑歌手和多选的菜单)
- [4. 说的是哪一个](#4-说的是哪一个)
- [5. 用户看得到什么](#5-用户看得到什么)
- [6. 限制](#6-限制)

完整的例子见 [quick-notes.js](https://github.com/cwuom/NeriPlayer-Core/blob/39552f1b8f7953ccf1d8e48c24eb2e28059d40a6/mod/examples/quick-notes.js)：给歌曲、歌单、专辑和歌手写一句话，打开它们时就能看到。

## 1. 卡片

权限：`ui.bar` 和 `ui.page`。

卡片就是自己的一页，应用只取它开头的几块，放进原来的页面里：

```js
neri.ui.page({
  id: 'today',
  title: '今天',
  load: async () => {
    const { items } = await neri.history.songs({ sort: 'recent', limit: 5 })
    return [items.length > 0 && { type: 'songs', items: items.map(({ song }) => song), numbered: false }]
  },
})

neri.ui.card({ place: 'home', page: 'today', title: '今天听过' })
```

| `place` | 出现在哪里 |
|---|---|
| `home` | 首页最上面 |
| `library` | 媒体库的标签下面，跟着列表一起滚走 |
| `explore` | 探索页，搜索的时候让开 |
| `player` | 播放页的更多菜单里，不会挤到播放按钮 |
| `playlist` `album` `artist` | 歌单、专辑、歌手的详情页，在歌曲前面。平板上在左边的栏里 |
| `settings` | 设置页最上面 |

`title` 写在卡片上面，旁边有模组的名字，点它打开整页；不写就没有这一行。`params` 是交给那一页的参数。`id` 可以不写，用同一个 `id` 再调用一次就换掉它。`neri.ui.card` 返回一个函数，调用它就收回卡片。

卡片画出来的时候才运行 `load`，看不见时就停。等着、出错或者没有内容时不占地方，也不会显示转圈，所以没有东西可说时返回空的列表就好。`load` 要快一点，慢了用户可能已经往下滑走了。

内容块、按钮都和普通的页面一样，`load` 收到的 `page` 也一样：`page.show()`、`page.refresh()`、`page.update()` 在卡片里都能用。这一页只给卡片用时，在 `neri.ui.page` 里写 `hidden: true`，它就不会列在模组详情里。

## 2. 详情页和播放页的按钮

权限：`ui.bar`。

[顶栏按钮](./pages.md#7-顶栏按钮)的 `place` 还可以是 `playlist.top`、`album.top`、`artist.top` 和 `player.top`，这时 `onClick` 会收到是哪一个：

```js
neri.ui.button({
  id: 'length',
  place: 'playlist.top',
  title: '有多少首',
  icon: 'Info',
  onClick: (playlist) => neri.ui.toast(`${playlist.title}：${playlist.songCount ?? 0} 首`),
})
```

写 `page` 时不用启动脚本，说的是哪一个会放进那一页的参数，见[第 4 节](#4-说的是哪一个)。

详情页的顶栏只给模组留一个位置。只有一个按钮时直接显示图标，再多就和菜单项一起收进“更多操作”。`player.top` 只有在顶栏还放得下一个按钮时才显示，窄屏手机上可能没有，所以重要的操作在歌曲菜单里也放一份。没有在放歌时，`player.top` 的 `onClick` 收到的是 `undefined`。

## 3. 歌单、专辑、歌手和多选的菜单

权限：`ui.menu`。

```js
neri.menu({
  id: 'keep',
  title: '收藏这个歌单',
  targets: ['playlist', 'album'],      // 不写时只在歌曲的菜单里
  sources: ['netease', 'youtube'],     // 只出现在这些平台的内容上，可以不写
  onClick: (about, target) => neri.library.save(about),
})
```

| `targets` | 出现在哪里 | `onClick` 的第一个参数 |
|---|---|---|
| `song` | 每首歌的菜单，不写 `targets` 时就是它 | 一首歌 |
| `songs` | 多选歌曲时的“更多操作” | 选中的歌，最多 1000 首 |
| `playlist` `album` `artist` | 长按首页、媒体库、探索页和搜索结果里的这一项；详情页的“更多操作”；收藏的歌单右边的三个点 | 歌单、专辑或歌手 |

写了 `targets` 时，`onClick` 的第二个参数是点的哪一种，几种可以共用一个函数。没有模组往这里放东西时，长按什么也不会发生，和原来一样。

## 4. 说的是哪一个

歌单、专辑和歌手都是这个样子，可以直接交给 `neri.library.save`：

| 字段 | 说明 |
|---|---|
| `kind` | `playlist`、`album` 或 `artist` |
| `platform` | `netease`、`bilibili`、`youtube`、`local`（手机里的）、`server`（自建服务器），或者音源模组的 id |
| `id` | 在那个平台上的编号，见下面 |
| `title` | 名字 |
| `coverUrl` `creator` `songCount` | 封面、作者、有多少首。应用不知道时没有这一项 |

- 手机里的歌单，`id` 可以交给 `neri.library.songs`。手机里的专辑和歌手、自建服务器里的内容没有公开的编号，`id` 只能用来认出是不是同一个。
- 本地文件和自建服务器的封面不会给你。
- 哔哩哔哩的“稍后再看”没有菜单，因为它的编号就是用户的账号。

卡片和写了 `page` 的按钮，把它放进页面的参数里，名字就是它的种类；播放页的是 `song`：

```js
neri.ui.page({
  id: 'about',
  title: '关于这张专辑',
  load: ({ album }) => [album && { type: 'heading', text: album.title, detail: album.creator }],
})
neri.ui.card({ place: 'album', page: 'about' })
```

从模组详情里打开这一页时没有这个参数，要先看看有没有。

[试运行](./pages.md#9-试运行)菜单项和按钮时，AI 工具可以在 `input` 里写明是哪一个，例如 `{"album": {"id": "18905", "title": "叶惠美"}}`，不写就编一个。

## 5. 用户看得到什么

模组详情页有一栏“显示在哪里”，列出它在每个页面放了哪些按钮、标签、卡片和菜单项。关掉模组或者收回权限，它们马上消失。

播放时的操作不会等模组：卡片和按钮再慢，播放、切歌和滚动都照常。

## 6. 限制

| 项目 | 限制 |
|---|---|
| 每个模组每个位置 | 2 张卡片，4 个按钮 |
| 一张卡片 | 前 4 块；列表和歌曲 5 行，成片的封面 6 个，能左右滑的 20 个；最高 480 dp，更高的从下面截断 |
| `load` | 60 秒，但用户通常不会等这么久 |
| `onClick` | 5 分钟 |

`neri.has('ui.card')` 和 `neri.has('menu.targets')` 说明应用认识卡片和 `targets`。旧版应用会忽略不认识的位置。
