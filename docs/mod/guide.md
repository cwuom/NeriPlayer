[English](./guide_EN.md) | [中文](./guide.md)

# 模组开发手册

这一页按功能讲第 1 级接口的全部用法。第一次写模组请先看 [README](./README.md#第一个模组)，文件怎么分、怎么互相引用见[由几个文件组成的模组](./packages.md)，权限和安全写法见[安全说明](./security.md)。

- [1. 清单](#1-清单)
- [2. 脚本怎样运行](#2-脚本怎样运行)
- [3. 设置项](#3-设置项)
- [4. 联网](#4-联网)
- [5. 保存数据](#5-保存数据)
- [6. 音源](#6-音源)
- [7. 事件、播放器和歌单](#7-事件播放器和歌单)
- [8. 钩子：在应用做事之前插一手](#8-钩子在应用做事之前插一手)
- [9. 菜单、弹窗、提示与分享](#9-菜单弹窗提示与分享)
- [10. 图标](#10-图标)
- [11. 动态背景](#11-动态背景)
- [12. 动效](#12-动效)
- [13. 界面文字和主题色](#13-界面文字和主题色)
- [14. 按日期生效的外观](#14-按日期生效的外观)
- [15. 加密、编码与压缩](#15-加密编码与压缩)
- [16. 调试](#16-调试)
- [17. 限制一览](#17-限制一览)

## 1. 清单

文件最开头的注释块就是清单，由几个文件组成时写在 `mod.js` 里。应用只读这段注释就知道模组叫什么、要哪些权限，不需要先运行代码。

```js
/**
 * @neri 1
 * @id com.example.my-mod
 * @name 我的模组
 * @name:en My mod
 * @version 1.0.0
 * @author 你的名字
 * @description 一句话说清楚它做什么
 * @description:en What it does, in one sentence
 * @homepage https://example.com/my-mod
 * @update https://example.com/my-mod.zip
 * @color #4FA3D9
 * @icon M12 2L22 20H2Z
 * @permission network api.example.com *.cdn.example.com
 * @permission storage
 * @setting {"key":"enabled","type":"switch","title":"启用","title:en":"Enabled","default":true}
 */
```

| 标签 | 必填 | 说明 |
|---|---|---|
| `@neri` | 是 | 接口级别，现在是 `1`。没有这一行的脚本按洛雪音源处理 |
| `@id` | 是 | 小写字母、数字、`-`、`_` 组成的几段，用点连接，至少两段，最长 64 个字符，只有两段时第二段不能是 `json` 或 `txt`。发布后不要改，改了就是另一个模组。`neri.` 开头的留给应用自带的模组 |
| `@name` | 是 | 显示的名字 |
| `@version` `@author` `@description` `@homepage` | 否 | 显示在列表和详情里，每项最长 256 个字符 |
| `@update` | 否 | 新版本的 https 地址，`.zip` 和 `.js` 都可以，用户点 **检查更新** 时从这里取 |
| `@permission` | 否 | 每行一项，写法见[权限表](./security.md#权限)。`network` 后面跟主机名 |
| `@setting` | 否 | 每行一个设置项，见[第 3 节](#3-设置项) |
| `@icon` | 否 | 列表里显示的图标：一段 24×24 画布上的 SVG 路径，重叠的部分镂空；前面加上 `stroke=1.8 ` 就只画线条。不写就显示名字的第一个字 |
| `@color` | 否 | 图标的颜色，写 `#RRGGBB`。只取色相，深浅由应用按浅色、深色主题决定 |

**多种语言。** `@name`、`@description`、`@author` 和 `@homepage` 后面可以加上 `:语言`，界面是那种语言时就用它，例如 `@name:en`、`@description:zh-TW`。其他标签不分语言，权限和主机不会因为换了语言而改变。先找完整的标签（`zh-TW`），再找主语言（`zh`），还没有的话，中文以外的界面用 `:en` 那一条，最后才用不带语言的那一条。应用有 15 种界面语言，写上中文和英文就够大家看懂了。设置项 JSON 里的 `title`、`description` 同样可以写成 `"title:en"`。由几个文件组成的模组可以写 `%键%`，把文字放进 [`i18n` 文件夹](./packages.md#4-文字和翻译)。

**主机的写法。**

| 写法 | 匹配 |
|---|---|
| `api.example.com` | 只有这一个主机 |
| `*.example.com` | 所有子域名，不包括 `example.com` 本身 |
| `api.example.com:8443` | 这个主机的 8443 端口。不写端口时只允许默认端口 |
| `*` | 任意主机，按高风险提示 |
| 什么都不写 | 只允许用户在登录表单里亲手填写的服务器，需要同时申请 `account` |

## 2. 脚本怎样运行

理解这一节，能避开大多数“时灵时不灵”的问题。

1. **安装时运行一次。** 应用执行整个脚本，把它登记的内容（音源、菜单、钩子、动效、文字……）记成一份快照。
2. **应用启动时不运行。** 直接用快照显示界面，所以装再多模组也不拖慢启动。
3. **用到时才运行。** 用户打开你的音源、点了菜单、触发了钩子，应用才启动脚本，再调用对应的函数。
4. **闲下来就关掉。** 2 分钟没有事做就关闭，订阅了事件（包括 `neri.settings.onChange`）的是 10 分钟。下次用到时从头再运行一遍。

由此得到四条规则：

- 登记的内容写在脚本最外层，不要等到某个异步操作之后。快照记录的是运行到那一刻已经登记的内容，之后再登记也有效，但每次重新运行都要再等一遍。
- 最外层不要联网，也不要做耗时的计算。安装和每次启动都会执行到那里，超过 8 秒会被中断。
- 变量只在这一次运行期间有效。要长期保留的内容存进 `neri.storage`。
- 每次回调里的同步代码不要超过 4 秒，否则会被中断。10 分钟里 3 次超时、占满内存或让脚本进程崩溃，模组会自动停用。等待网络不算在内。

运行环境是 QuickJS，支持 ES2023 的语法和标准库，但没有 `Intl`。没有 DOM、没有 Node.js 的内置模块，`eval` 和 `new Function` 不可用，`import` 只能引用[同一个包里的文件](./packages.md#3-引用别的文件)。`console`、`setTimeout`、`setInterval`（最短 250 毫秒）和对应的取消函数可以直接用。

用 `neri.has('能力名')` 判断应用有没有某项能力，例如 `'ui.icon'`、`'source.explore'`。全部名字见 [neri-mod.d.ts](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/assets/mod/neri-mod.d.ts) 里的 `Feature`。

```js
if (neri.has('ui.icon')) neri.ui.icon('nav.home', 'M3 11L12 3L21 11V21H3Z')
```

## 3. 设置项

在清单里声明，应用用自己的控件画出来，外观和其他设置一致。不需要权限。

```js
/**
 * @setting {"key":"region","type":"select","title":"内容地区","default":"cn","options":[{"value":"cn","title":"中国大陆"},{"value":"global","title":"全球"}]}
 * @setting {"key":"speed","type":"slider","title":"速度","description":"1 是原来的速度","min":0,"max":3,"step":0.1,"default":1}
 * @setting {"key":"notify","type":"switch","title":"完成后提示我","default":true}
 * @setting {"key":"server","type":"text","title":"备用地址","default":""}
 */
```

| `type` | 值的类型 | 额外的字段 |
|---|---|---|
| `switch` | 布尔 | |
| `select` | 字符串 | `options`：`{ value, title }` 的数组。选项超过 4 个时排成几行按钮 |
| `slider` | 数字 | `min`、`max`、`step` |
| `text` | 字符串 | |
| `button` | 没有值 | 点了以后运行你的函数，见下面的[按钮](#按钮) |

`key` 以字母开头，只能包含字母、数字和下划线。每个设置项占一行，JSON 不能换行。

```js
neri.settings.get('region')   // 'cn'
neri.settings.all()           // { region: 'cn', speed: 1, notify: true, server: '' }
neri.settings.onChange((all) => apply(all))
```

设置决定了外观时，一定要写 `onChange`：订阅了它，用户改设置时应用会启动脚本重新登记；没有订阅的话，要到脚本下次运行才生效。

```js
function apply() {
  neri.ui.background({ speed: neri.settings.get('speed') })
}
apply()
neri.settings.onChange(apply)
```

### 按钮

适合放“清空记录”“导出”“测试连接”这类不针对某一首歌的操作。不需要权限。

```js
/**
 * @setting {"key":"clear","type":"button","title":"清空记录","description":"清空以后找不回来"}
 */
neri.settings.onClick('clear', async () => {
  await neri.storage.remove('history')
})
```

用户点了按钮以后，函数里可以用[弹窗和分享](#弹窗)，也可以[请他打开一个开关](#请用户打开权限或选项)。

## 4. 联网

权限：`network 主机…`；访问家里的路由器、NAS 还需要 `network.lan`。

```js
const response = await neri.http.fetch('https://api.example.com/songs', {
  method: 'POST',
  headers: { 'X-Client': 'my-mod' },
  body: { page: 1 },      // 对象会转成 JSON，并补上 Content-Type
  timeout: 10000,
})
if (!response.ok) throw new Error(`服务器返回 ${response.status}`)
const data = response.json()
```

| 选项 | 默认 | 说明 |
|---|---|---|
| `method` | `GET` | |
| `headers` | 无 | |
| `body` | 无 | 字符串、`Uint8Array`、`ArrayBuffer`、`URLSearchParams`（按表单发送），或者能转成 JSON 的对象 |
| `timeout` | 15000 | 毫秒，最多 60000 |
| `binary` | `false` | 设为 `true` 时按二进制读取，用 `response.bytes()` 取 |
| `redirect` | `'follow'` | 设为 `'manual'` 时不跟随跳转，自己读 `response.headers.location` |

返回值有 `ok`、`status`、`headers`（名字一律小写）、`url`（跳转之后的最终地址）、`text()`、`json()`、`bytes()`。和浏览器不同的是，`text()` 和 `json()` 直接返回结果，不是 Promise。加了 `await` 也没有问题。

请求由应用代发，所以有几条规矩：

- 每次跳转都要重新核对主机，最多跳 5 次。
- 不带任何平台的 Cookie，也不会保存服务器设置的 Cookie。需要的话自己读 `response.headers['set-cookie']` 再带上。
- 请求不超过 2 MB，响应不超过 8 MB，同时进行的不超过 32 个。
- 明文 http 可以用，但地址不能指向本机或局域网，除非有 `network.lan`。

反过来，让浏览器、电脑或快捷指令来访问你的模组，见[开放端口](./server.md)。

## 5. 保存数据

权限：`storage`。

```js
await neri.storage.set('history', [{ id: '1', at: Date.now() }])
const history = (await neri.storage.get('history')) ?? []
await neri.storage.remove('history')
const keys = await neri.storage.keys()
```

能存任何可以转成 JSON 的内容，一共 1 MB。没有存过的键返回 `null`。数据不加密，也不会同步到其他设备，卸载时删除。登录凭证请交给[登录](#登录)，那里是加密的。

## 6. 音源

权限：`source`，通常还需要 `network`。完整例子见 [platform-source.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/platform-source.js)，能直接用的真实例子见 [internet-archive.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/internet-archive.js)。

这一节说每个字段怎么写。想知道为什么这样写、怎样让一个平台用起来和自带的一样，看[做一个像自带平台一样的音乐平台](./native-platform.md)，例子是 [native-platform.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/native-platform.js)。

```js
neri.source({
  name: '示例平台',
  search, url, lyric, playlists, playlist, explore,
})
```

每个模组最多一个音源。除了 `name` 都可以省略，写了哪个，界面上就出现对应的入口：

| 函数 | 出现在 | 返回 |
|---|---|---|
| `search(关键词, 页码, 种类)`、`suggest(文字)` | 探索页的搜索 | 见[搜索](#搜索) |
| `explore({ tag, page })`、`exploreMore(分区, 页码)` | 探索页 | 见[探索页和首页](#探索页和首页) |
| `home()` | 首页 | 见[探索页和首页](#探索页和首页) |
| `playlists()` | 媒体库里它自己的标签 | 歌单列表 |
| `playlist(id, 页码)`、`album(id, 页码)` | 点开歌单和专辑 | 歌曲列表，可以带上更完整的头部 |
| `artist(id)`、`artistItems(id, 标签, 页码)` | 点开歌手 | 见[歌手页和专辑页](#歌手页和专辑页) |
| `url(歌曲, 音质, 情况)` | 播放、下载、预加载 | 播放地址 |
| `lyric(歌曲)` | 播放页 | 歌词 |
| `create(标题)`、`add(id, 歌曲)`、`remove(id, 歌曲)` | 媒体库、歌曲的菜单、歌单页 | 见[让用户修改歌单](#让用户修改歌单) |
| `like(歌曲, 喜欢)`、`liked(歌曲列表)` | 收藏歌曲的红心 | 见[同步喜欢的歌](#同步喜欢的歌) |
| `save(目标, 收藏)`、`savedAlbums(页码)`、`savedArtists(页码)` | 歌单、专辑和歌手的收藏，媒体库 | 见[收藏歌单专辑和歌手](#收藏歌单专辑和歌手) |
| `comments`、`comment`、`likeComment` | 播放页的评论 | 见[评论](#评论) |
| `link(目标)`、`linkHosts`、`open(网址)` | 分享菜单，探索页的搜索框 | 见[链接](#链接) |
| `similar(歌曲)`、`radio({ song, recent })` | 播放页的更多菜单，媒体库 | 见[一直放下去](#一直放下去) |
| `played({ song, playedMs, completed })` | 账号卡片上的开关 | 见[上报播放记录](#上报播放记录) |
| `login` | 设置 → 账号 | 见[登录](#登录) |

页码从 1 开始。返回数组表示只有一页；还有下一页时返回 `{ items, hasMore: true }`。

每个音源在探索页和媒体库里都有自己的标签，用的是 `name` 和 `icon`。`icon` 是一段图标路径，写法和[图标](#10-图标)那一节一样；这个音源的歌在播放页和列表里也用它标明来源。不写时用应用自带的模组图标。

标签的先后由用户决定：在探索页或媒体库长按标签拖动就能排序，模组不能改变自己的位置。模组停用以后标签会消失，再启用时回到原来的位置。

### 歌曲和歌单

```js
const toSong = (track) => ({
  id: String(track.id),            // 必填。会存进用户的歌单，几年后原样传回来
  title: track.title,              // 必填
  artists: [{ id: 'a1', name: '歌手一' }, { id: 'a2', name: '歌手二' }],
  album: { id: 'b1', title: '专辑' },
  durationMs: 215000,
  coverUrl: 'https://cdn.example.com/1.jpg',
  badges: ['试听', { text: '独家', tone: 'tertiary' }],
  disabled: track.playable ? null : '所在地区不能播放',
})
const toPlaylist = (list) => ({ id: list.id, title: list.name, description: '', coverUrl: list.cover, songCount: 30 })
```

`id` 最要紧。请用平台自己的固定编号，不要用列表里的序号，也不要把会过期的地址放进去。封面的主机必须在联网名单里，不在名单里的不显示。

除了 `id` 和 `title` 都可以不写：

| 字段 | 说明 |
|---|---|
| `artists` | 有编号的歌手。写了 `artist()` 时，歌曲菜单和播放页里能打开歌手页。没有编号就用 `artist`，写成文字或数组 |
| `album` | 写成 `{ id, title }` 并且有 `album()` 时，歌曲菜单里能打开专辑页。没有编号就写成文字 |
| `badges` | 歌名旁边的小标签，写什么由你决定。最多 3 个，每个最多 16 个字符。`tone` 可以是 `primary`、`secondary`、`tertiary` 或 `error`，颜色跟着用户的主题走 |
| `disabled` | 这首歌放不了时写上原因。它会变淡，点了显示这句话，也不会进播放队列 |

这几项会跟着歌曲存进播放队列和歌单，重新打开应用以后还在。

### 搜索

```js
searchKinds: ['songs', 'albums', 'artists', 'playlists', { id: 'live', title: '现场', type: 'songs' }],

async search(query, page, kind) {
  const result = await api('/search', { q: query, page, type: kind })
  return { items: result.items.map(CONVERT[kind]), hasMore: result.hasMore }
},

suggest: async (text) => (text ? api('/suggest', { q: text }) : api('/hot')),
```

`searchKinds` 是搜索结果上方能切换的种类。四个现成的名字用应用自己的标题；自己起名的写成 `{ id, title, type }`，`type` 说明里面装的是哪一类内容，不写就是歌。`kind` 是用户选中的那个 `id`，每一种各自翻页。不写 `searchKinds` 时只搜歌。

`suggest` 返回搜索框下面的词，最多 20 个。用户还没有输入时 `text` 是空的，这时可以给出热搜。

专辑是 `{ id, title, artist, artists, coverUrl, description, songCount, date, badges }`，歌手是 `{ id, name, coverUrl, detail }`，`detail` 是名字下面的一行小字。

### 歌手页和专辑页

```js
async artist(id) {
  const info = await api(`/artists/${id}`)
  return {
    name: info.name,
    coverUrl: info.avatar,
    backdropUrl: info.banner,                  // 头部的大图，不写就用头像
    description: info.bio,
    facts: ['120 万粉丝', '86 首歌'],           // 最多 6 句
    tabs: ['songs', 'albums', { id: 'live', title: '现场', type: 'songs' }],
  }
},
artistItems: async (id, tab, page) => toPage(await api(`/artists/${id}/${tab}`, { page }), CONVERT[tab]),

async album(id, page) {
  const info = await api(`/albums/${id}`, { page })
  return { items: info.tracks.map(toSong), hasMore: info.hasMore, description: info.about, date: info.released }
},
```

从搜索结果、歌曲菜单和播放页都能进到这两页，样子和应用自带的一样。一首歌有几位歌手时，应用先让用户选一位。`tabs` 最多 8 个，写法和 `searchKinds` 一样，不写就是歌曲和专辑。

`album()` 和 `playlist()` 除了歌，还可以在第一页带上头部的内容，没写的保持列表里的样子。专辑可以写 `title`、`artist`、`artists`、`coverUrl`、`description`、`songCount`、`date` 和 `badges`；歌单可以写 `title`、`description`、`coverUrl`、`songCount`、`creator`、`playCount`、`saved` 和 `editable`。`description` 不占列表的位置，用户在右上角菜单的“详情”里看，没写就没有这一项。旧版应用把它放在歌曲上面，要分清时用 `neri.has('source.about.sheet')`。

自己的页面里也能打开它们，见[打开别的页面](./pages.md#6-打开别的页面)。

### 探索页和首页

```js
tags: ['流行', '民谣', { id: 'jp', title: '日语' }],

async explore({ tag, page }) {
  if (tag) return { items: await sectionsOf(tag, page), hasMore: page < 5 }
  return [
    { id: 'daily', title: '推荐歌单', type: 'playlists', more: true, items: lists.map(toPlaylist) },
    { title: '新歌', type: 'songs', items: tracks.map(toSong) },
    { title: '热门歌手', type: 'artists', items: singers.map(toArtist) },
  ]
},
exploreMore: async (section, page) => toPage(await api(`/more/${section}`, { page }), section === 'daily' ? toPlaylist : toSong),
```

`explore()` 返回若干分区，一次最多 20 个，每个分区是一排歌单、专辑、歌手，或者一组歌曲。`type` 不写就是歌单。`tags` 是上方的分类，用户没有选时 `tag` 是 `null`。

选了分类以后只返回一个分区时，它占满整页，竖着排开。后面几页用同一个 `id` 或标题接着返回，新的内容会接在下面。返回几个分区时每个是一排，已经有的分区不会再变长，滚到底时要给出新的分区。

音源的 `name`、分类、搜索种类、歌手页的标签和分区的 `title` 都可以分语言写，例如 `'title:en': 'Daily'`，应用显示英文时用它。

分区写了 `id` 和 `more: true`，标题就能点开完整的一页，内容由 `exploreMore` 给出，种类和分区相同。

```js
home: async () => [
  { id: 'today', title: '每日推荐', type: 'songs', more: true, items: (await api('/daily')).map(toSong) },
],
```

`home()` 的写法和 `explore()` 的分区一样，内容放在应用的首页上。每个分区都会出现在 **设置 → 首页与媒体库 → 首页栏目** 里，用户能移动和隐藏它，新的分区排在“继续播放”后面。应用靠 `id` 记住位置，所以要写上 `id`，而且不能变。

首页的内容会存下来，打开应用时先显示上一次的，超过 30 分钟再重新要。用户下拉首页时马上重新要一次。这时用户不一定在用你的模组，所以 `home()` 里不能弹窗；没有登录就返回空数组，不要抛出错误。

### 播放地址

```js
async url(song, quality) {
  const result = await api(`/stream/${encodeURIComponent(song.id)}`, { quality })
  if (!result.url) throw new Error('这首歌暂时无法播放')   // 这句话会显示给用户
  return { url: result.url, quality: 'high', headers: { Referer: 'https://example.com/' } }
}
```

`quality` 是用户设置的档位：`standard`、`high`、`lossless`、`hires`。只支持其中几档时用 `qualities: ['standard', 'high']` 声明，应用会自动换成不高于用户设置的最接近的一档。

可以直接返回地址字符串，也可以返回一个对象：

| 字段 | 说明 |
|---|---|
| `url` | 播放地址，主机必须在联网名单里 |
| `urls` | 备用地址，前一个打不开时依次尝试。连同 `url` 最多 16 个 |
| `headers` | 播放器请求音频时附加的请求头 |
| `mimeType` | 例如 `audio/flac`。能写就写，省去一次探测 |
| `quality` | 实际给出的音质，和用户要的不同时一定要写，界面会如实显示 |
| `durationMs` | 实际时长 |
| `preview`、`notice` | 只有一段试听，以及要提示的话，见[试听、会员和放不了的歌](#试听会员和放不了的歌) |
| `available` | 这首歌有哪几档音质，例如 `['standard', 'high']`。写了以后，播放页的音质面板只列出这几档 |
| `expiresInMs` | 地址还能用多久，毫秒。到时间应用会先来要新的，不会放到一半断掉 |
| `fileId` | 文件的编号。地址换了、编号没变，缓存和下到一半的文件就能接着用 |
| `size`、`md5` | 文件大小（字节）和 MD5，下载好以后会核对。不确定就不要写，写错了下载会失败 |
| `codec`、`bitrateKbps`、`sampleRateHz`、`bitDepth` | 编码、码率、采样率和位深，只用来显示 |

播放地址可以是会过期的，每次播放都会重新问。第三个参数说明这一次为什么来要：

```js
async url(song, quality, { reason, network, rejected }) {
  // reason：play 马上放，next 提前取下一首，refresh 换一个新地址，download 下载，cast 投屏
  // network：wifi、cellular、offline，不知道时是 null
  // rejected：刚才放不出来的地址 { url, status }，没有时是 null
  const skip = rejected && new URL(rejected.url).hostname
  return pickServer(await serversOf(song, quality), skip)
}
```

服务器不认地址时，应用先试 `urls` 里的，再带着 `rejected` 来要一次新的。新的还是不行就当作放不了，不会没完没了地问，所以请换一个地址，不要把原来那个再给一遍。没连上网和放歌用的服务器断开时，应用会像对内置平台一样自己多试几次，脚本里不用再写重试。

投屏和局域网里一起听都要整个文件的地址，只有 `.m3u8` 的歌会告诉用户放不了。

`.m3u8` 播放列表也能播放。列表里分片、密钥所在的主机同样要写进联网名单，没写的取不到，日志里会说明是哪一个；`headers` 只用在列表本身的地址上。下载时只能拼没有加密的纯音频分片（AAC、MP3），能给整个文件的地址就放进 `urls`，下载会优先用它。

### 试听、会员和放不了的歌

应用不知道你的平台有哪些规则。能不能听、为什么不能听、该去哪里办，都由你说，应用照着显示。

只有一段试听时写上 `preview`：

```js
return {
  url: clip.url,
  preview: { startMs: 60000, endMs: 90000 },     // 不知道是歌里的哪一段就写 true
  notice: { text: '试听 30 秒，开通会员听完整版', action: { title: '去开通', page: 'member' } },
}
```

放起来时会提示 `notice`，只写一句话也可以，不写就用应用自己的说法。试听单独缓存，以后能听整首时不会放出那一段，也不会当成整首歌下载。

放不了时抛出 `neri.source.refused`，不要返回空的地址：

```js
throw neri.source.refused({
  reason: 'member',                               // login、member、purchase、region、unavailable、limit，或者你自己的一个英文词
  message: '这首歌要会员才能听',                    // 照原样给用户看
  action: { title: '去开通', page: 'member', params: { from: song.id } },
  tryLower: true,                                 // 接着要低一档的音质，都不行才提示
})
```

`action` 是提示里的按钮，三种写法选一种：`{ title, page, params }` 打开你自己的一个[页面](./pages.md)（要有页面的权限），`{ title, url }` 打开网页，应用会先给用户看地址，`{ title, login: true }` 打开你的登录窗口。`reason` 里应用只认得 `login`：没有写按钮时会替你配上登录的那个。登录失效时照旧抛出 `neri.account.expired()`，续不上的话应用会请用户去登录。

以前那样抛出一个普通的错误也可以，它的文字会显示给用户，应用会再试一次。说过原因的不重试。

### 自己的音质档位

平台的档位和四个通用的对不上时，可以自己起名字，低的在前：

```js
qualities: [
  'standard',
  { id: 'hq', title: '高品质', 'title:en': 'High quality', detail: '320 kbps', like: 'high' },
  { id: 'master', title: '母带', 'title:en': 'Master', detail: '192 kHz / 24 bit', like: 'hires' },
]
```

用户会在音质设置里看到你的音源，在线播放、移动网络和下载可以分开选，播放页的音质面板里也是这些名字。选中的 `id` 原样交给 `url`。用户没有单独选过时，应用照通用的设置，用 `like` 挑一档最接近的。`id` 只能有字母、数字、点、横线和下划线，会存进用户的设置，定了就不要再改。一共最多 16 档。

`url` 返回的 `quality` 写实际给出的那一档的 `id`。只用四个通用档位的音源不会多出这些选项。

### 歌词

返回 LRC 文本，或者 `{ lyric, translated, romanized }`，后两项是翻译和注音，时间要和 `lyric` 对应。没有歌词返回 `null`。

### 登录

权限：`account`。

```js
login: {
  hint: '密码只用来换取登录凭证，不会保存。',
  fields: [
    { key: 'user', title: '用户名' },
    { key: 'password', title: '密码', type: 'password' },
  ],
  async submit({ user, password }) {
    const { nickname, token } = await postJson('/login', { user, password })
    return { name: nickname, session: { token } }   // name 显示在登录卡片上
  },
  logout: () => {},                                  // 可选
}
```

`submit` 返回的 `session` 由应用加密保存，之后用 `await neri.account.session()` 取回，没有登录时是 `null`。登录失败就抛出错误，错误里的文字会显示给用户。每个字段都会交给 `submit`，用户没填的是空字符串 `''`，必填的请自己检查。

`type: 'server'` 的字段用来填自建服务器的地址。用户填写之后，那个主机和端口才加进联网名单。没有写 `http://` 或 `https://` 时按 `https://` 处理。写法见 [webdav.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/webdav.js)。

三种登录方式返回的 `name` 都不能是空的，只有空格也不行，那样会报错 `… must return { name } with the name of the account`，这次登录不算数。超过 80 个字符会截短。`session` 转成文本后最长 65536 个字符，第一次登录和以后续期都一样，超过就登录失败。登录函数每次最多运行 20 秒。

除了填表单，还可以在网页上登录，或者扫码登录。三种写法可以同时有，用户自己选，至少要有一种。

#### 在网页上登录

```js
login: {
  web: {
    url: 'https://www.example.com/login',   // 必须是 https，主机要写进 @permission network
    done: ['sid'],                          // 这些 Cookie 都有了就算登录好，自动关掉网页
    async finish({ cookies, url, userAgent }) {
      const { nickname, token } = await postJson('/login/web', { sid: cookies.sid })
      return { name: nickname, session: { token } }
    },
  },
}
```

应用在一个单独的窗口里打开这个网页，用户在网页上登录，模组看不到输入的密码，只在最后拿到结果：

- `cookies` 是登录页和 `@permission network` 里写明的主机的 Cookie，包括网页脚本读不到的那些。登录时可以跳到别的 https 网站，例如用另一个账号授权，跳到 http 网址时会改开 https 的，但那些网站的 Cookie 不会给你。限定在某个路径下的 Cookie，登录时打开过那个路径下的网页才读得到，和整个网站的 Cookie 同名时以整个网站的为准。权限写成 `network *` 时只给登录页那个主机的。
- `url` 是登录完停在的网址，`userAgent` 是网页用的浏览器标识。有的平台要求以后的请求也带着同一个标识。
- 不写 `done` 时，由用户登录好以后点右上角的 **完成**。

`neri.http.fetch` 不会自动带 Cookie。以后的请求要用到时，把它放进 `session`，自己写 `headers: { Cookie: … }`。

#### 扫码登录

```js
login: {
  qr: {
    async create() {
      const { key, url } = await postJson('/login/qr', {})
      return { text: url, ticket: key, hint: '用手机应用扫码' }   // text 画成二维码
    },
    async check(ticket) {                                       // 每 2 秒问一次
      const result = await getJson(`/login/qr/${ticket}`)
      return result.token ? { name: result.nickname, session: { token: result.token } } : result.state
    },
  },
}
```

`check` 返回 `'waiting'`（还没扫）、`'scanned'`（扫了，等用户确认）、`'expired'`（过期了），或者登录好的账号。连着 3 次出错就停下来，把错误显示给用户。5 分钟没有登录好也算过期，用户点 **换一张** 会重新调用 `create`。`text` 最长 1000 字节，只有它也可以直接返回文本，这时 `ticket` 就是它自己。

#### 账号卡片

三种登录方式和 `refresh` 除了 `name` 和 `session`，还可以返回这几项，显示在 **账号** 的卡片上：

```js
return {
  name: nickname, session: { token },
  avatarUrl: 'https://cdn.example.com/me.jpg',   // 主机要在联网名单里
  detail: '12 位粉丝',                            // 名字下面的一行字，最多 80 个字符
  badge: 'Plus',                                 // 名字旁边的标记，最多 16 个字符
  expiresAt: Date.now() + 30 * 86400000,         // 标记到什么时候为止，过了就不再显示
}
```

以后有变化时调用 `neri.account.update({ detail: '13 位粉丝' })`，没写的几项不变，写成 `null` 就是去掉。

#### 自动续期

登录凭证过一段时间会失效。写了 `refresh`，应用就能在用户察觉之前换好新的：

```js
login: {
  // ……
  refreshHours: 20,                        // 可选。登录或上次续期满 20 小时，下一次使用前先续
  async refresh(session) {                 // 参数是旧的 session
    const response = await neri.http.fetch(`${BASE}/refresh`, { method: 'POST', body: { refreshToken: session.refreshToken } })
    if (response.status === 401) return null                          // 对方不认了，请用户重新登录
    if (!response.ok) throw new Error(`服务器返回 ${response.status}`)  // 只是暂时不行，旧的先留着
    return { session: response.json() }                               // 账号名变了可以再带上 name
  },
}
```

请求时发现凭证失效，就抛出 `neri.account.expired()`：

```js
if (response.status === 401) throw neri.account.expired()
```

应用收到后调用 `refresh`，存好新的 `session`，再把刚才的函数从头做一遍，用户只觉得慢了一点。几个请求同时发现失效，也只续期一次。续不上（返回 `null`，或者没有写 `refresh`）时，账号标成“登录已失效”，探索页、媒体库和登录页会请用户重新登录。`refresh` 抛出别的错误不算失效，这一次失败，下一次再试。

`refresh` 里也可以 `throw neri.account.expired('账号在别处退出了')`，和返回 `null` 一样算失效，只是多了原因。写了原因的，音源的页面照它显示；没有写的，显示“登录已过期，请重新登录”。这种错误的 `error.code` 是 `account-expired`。

音源里会写进账号的 `create`、`add`、`remove`、`rename`、`delete`、`comment` 和 `played` 例外：断在半路的那一次可能已经写进去一部分，重做会写两遍。所以应用只续期，不重做，这一次以“the sign-in was renewed, please try again”失败，`error.code` 是 `account-renewed`。新的 `session` 已经存好，用户再点一次就行。

其他函数会重做一遍，请先发现失效，再做有后果的事。

| 用法 | 说明 |
|---|---|
| `neri.account.session()` | 现在的 `session`，没有登录是 `null` |
| `neri.account.state()` | `{ name, at, expired, avatarUrl, detail, badge, expiresAt }` 或 `null`。`at` 是登录或上次续期的时刻，毫秒 |
| `neri.account.update({ … })` | 换掉[账号卡片](#账号卡片)上的内容 |
| `neri.account.use((session) => …)` | 带着 `session` 做一件事，失效时续期再重做一次，里面写了内容的也会重做。音源的函数已经自带这一层，菜单、按钮、事件和定时任务里要自己写 |
| `neri.account.renew()` | 马上续期，返回新的 `session` |

续期只在用到的时候发生。凭证几天不用就作废的平台，可以用[定时任务](#定时任务)调用 `neri.account.renew()`。用户在续期途中退出或换了账号，那次续期的结果会丢掉。

请存能续期的凭证，不要为了自动登录把密码存下来。

### 让用户修改歌单

音源写了下面几个函数，用户就能在应用里改自己在你那个平台上的歌单：

```js
create: async (title) => (await postJson('/playlists', { title })).id,   // 返回新歌单的 id
add: (id, songs) => postJson(`/playlists/${id}/add`, { ids: songs.map((song) => song.id) }),
remove: (id, songs) => postJson(`/playlists/${id}/remove`, { ids: songs.map((song) => song.id) }),
rename: (id, { title, description }) => postJson(`/playlists/${id}/edit`, { title, description }),
delete: (id) => postJson(`/playlists/${id}/delete`, {}),
```

| 写了 | 界面上多出 |
|---|---|
| `create` | 媒体库里这个音源的页面上，新建歌单的按钮 |
| `add`（还要有 `playlists`） | “添加到歌单”的窗口里多出这个音源的一组，任何来源的歌都能加。多选歌曲时在菜单里 |
| `remove` | 歌单里多选以后的移出，应用会先请用户确认 |
| `rename` | 歌单菜单里的重命名，名字和简介一起改 |
| `delete` | 歌单菜单里的删除，应用会先请用户确认 |

- `songs` 都是你这个音源的歌。别处来的歌，应用先用你的 `search` 去找，只加有把握是同一首的，找不到的告诉用户。所以想收下别处的歌，`search` 也要写。
- 歌单里带上 `editable: false`，应用就不提供添加、移出、重命名和删除。用户收藏的别人的歌单请这样写。
- 歌单里带上 `group: '文件夹的名字'`，同样名字的在媒体库里排在一起，上面写着这个名字。
- 没有做成就抛出错误，不要悄悄返回。应用不会替你重试，登录失效时也只[续期](#自动续期)，不重做。
- 需要登录的音源，登录以后才会出现添加的菜单。

### 同步喜欢的歌

```js
like: (song, liked) => postJson('/me/likes', { id: song.id, liked }),
liked: async (songs) => {
  const { ids } = await postJson('/me/likes/check', { ids: songs.map((song) => song.id) })
  return songs.map((song) => ids.includes(song.id))      // 按收到的顺序回答
},
```

写了 `like`，用户的账号卡片上就多一个 **同步喜欢的歌曲** 的开关，默认关着。用户打开以后，在应用里收藏或取消收藏你的歌，应用就调用 `like`。再写上 `liked`，在平台上点的喜欢也会进应用的“我喜欢的音乐”，在平台上取消的也会拿掉。

- `liked` 一次最多收到 100 首，按收到的顺序回答 `true` 或 `false`，说不准的写 `null`。数量对不上时整批不算。
- 应用只核对收藏着的歌和正在放的歌，不会要你列出账号里全部喜欢的歌。
- 没有做成就抛出错误。应用告诉用户，应用里的收藏留着，下次启动时再试。

### 收藏歌单专辑和歌手

你的歌单、专辑和歌手都能收藏，和内置平台的排在一起，不用你做什么。写了 `save`，应用在收藏或取消以后告诉你，失败时用户会看到，应用里的收藏照样留着。

```js
save: (target, saved) => postJson('/me/saved', { type: target.type, id: target.id, saved }),
savedAlbums: async (page) => ({ items: (await getJson(`/me/albums?page=${page}`)).map(toAlbum), hasMore: true }),
savedArtists: async (page) => ({ items: (await getJson(`/me/artists?page=${page}`)).map(toArtist), hasMore: true }),
```

`target` 是 `{ type, id, title }`，`type` 是 `playlist`、`album` 或 `artist`，`id` 是你给过的那个。评论和链接里的 `target` 也是这样，`type` 还可以是 `song`。

`savedAlbums` 和 `savedArtists` 是账号里收藏的专辑和关注的歌手，在媒体库里和歌单并排，没有 `playlists` 的音源也可以只写它们。专辑写 `{ id, title, artist, coverUrl, songCount }`，歌手写 `{ id, name, coverUrl, detail }`。

### 评论

```js
async comments(target, { page, sort, parent }) {   // sort 是 'hot' 或 'new'
  const result = await getJson(`/songs/${target.id}/comments?page=${page}&sort=${sort}&parent=${parent ?? ''}`)
  return { items: result.items.map(toComment), total: result.total, hasMore: result.more }
},
comment: (target, text, replyTo) => postJson(`/songs/${target.id}/comments`, { text, replyTo }),
likeComment: (target, id, liked) => postJson(`/comments/${id}/like`, { liked }),
```

评论显示在播放页原来的评论里，现在只有歌曲有评论，`target.type` 是 `song`。没有写 `comment` 就没有输入框，没有写 `likeComment` 就不能点赞。

一条评论是 `{ id, author, text, time, likes, liked, replyCount, replies, quote, images }`。`author` 是名字或 `{ id, name, avatarUrl }`，`time` 是毫秒，`replies` 是直接显示在下面的几条，最多 3 条。`replyCount` 大于 0 时用户可以点开，应用带着 `parent` 再问你。文字原样显示，不认 HTML。

### 链接

```js
link: (target) => `https://www.example.com/${target.type}/${target.id}`,
linkHosts: ['www.example.com'],
async open(url) {
  const id = /\/song\/(\d+)/.exec(url)?.[1]
  return id ? { song: toSong(await getJson(`/songs/${id}`)) } : null
},
```

`link` 是用户分享歌曲、歌单、专辑和歌手时用的网址。没有网址的返回 `null`，分享的内容里就只有名字。

用户把链接贴进探索页的搜索框时，应用先认内置平台的，再问在 `linkHosts` 里写了那个网站的模组。`open` 返回 `{ song }`、`{ playlist }`、`{ album }` 或 `{ artist }`，不认识就返回 `null`。

- `linkHosts` 写主机名，`*.example.com` 匹配所有子域名。写 `*` 不算数，内置平台的网站也不能认领。
- 你只收得到这些网站的链接，看不到用户贴的别的内容。带着用户名和密码的网址不会给你。

### 一直放下去

```js
similar: async (song) => (await getJson(`/songs/${song.id}/similar`)).map(toSong),
radio: async ({ song, recent }) => (await postJson('/radio', { seed: song?.id, played: recent.map((one) => one.id) })).map(toSong),
```

写了其中一个，播放你的歌时更多菜单里就有 **播放相似歌曲**。写了 `radio` 的，媒体库里这个音源的页面上还有 **开始漫游**，从那里开始时 `song` 是 `null`，由你自己选歌。

应用快把歌放完时再来要一批，直到用户自己换了队列。`recent` 是这一轮刚放过的，从旧到新，最多 20 首。一次最多收 100 首，放过的会去掉。

### 上报播放记录

```js
played: ({ song, playedMs, completed }) => postJson('/me/history', { id: song.id, seconds: Math.round(playedMs / 1000), completed }),
```

写了 `played`，账号卡片上就多一个 **上报播放记录** 的开关，默认关着，用户打开以后才会调用。`playedMs` 是真正听了多久，`completed` 是不是放到了结尾。只会收到你自己的歌。失败时只写进日志，也不会补报。

## 7. 事件、播放器和歌单

```js
// 权限：player.read
neri.on('player.track', ({ song, playing, positionMs }) => console.log(song?.title))   // 换歌
neri.on('player.state', ({ playing }) => {})                                           // 播放或暂停
neri.on('player.finished', ({ song, playedMs, completed }) => {})                      // 听完，或者没听完就换了歌
neri.on('player.completed', ({ song }) => {})                                          // 自己放到了结尾
neri.on('queue.changed', ({ size, index }) => {})                                      // 播放队列有改动
neri.on('lyrics.line', ({ text, translation, startMs, endMs, words }) => {})           // 唱到了新的一行
neri.on('lyrics.word', ({ text, index, line }) => {})                                  // 唱到了新的一个字
neri.on('audio.analysis', ({ bpm, moods, climaxes, tags }) => {})                      // 节拍、情绪、高潮位置
neri.on('player.error', ({ song, reason, message }) => {})                             // 放不了，reason 是 login、unavailable 或 playback，模组音源可以有自己的词
neri.on('player.seeked', ({ song, positionMs }) => {})                                 // 拖动了进度
const { song, playing, positionMs, durationMs, repeat, shuffle, speed, preview } = await neri.player.current()
const { items, index } = await neri.player.queue()                                     // 播放队列和正在播放的序号
const lyrics = await neri.player.lyrics()                                              // { lyric, translated, romanized }，都是 LRC 文本

// 权限：player.control
await neri.player.play()            // 另有 pause、toggle、next、previous
await neri.player.seek(60000)
await neri.player.setRepeat('one')  // off、all、one
await neri.player.setShuffle(true)
await neri.player.setSpeed(1.25)    // 0.25 到 4
await neri.player.playSongs(songs, 0)              // 换掉播放队列，从第几首开始
await neri.player.enqueue(song, { next: true })    // 排在正在播放的后面，不写 next 就加到最后
await neri.player.skipTo(3)
await neri.player.startRadio()                     // 自己音源的无限漫游，和媒体库里的入口是同一个，要写了 radio 并且已经登录
await neri.player.startRadio(song)                 // 从这首歌开始放相近的
await neri.player.radio()                          // 'off'、'starting' 或 'playing'，结束用 stopRadio()

// 权限：player.volume
const volume = await neri.player.volume()          // 媒体音量，0 到 1
await neri.player.setVolume(volume / 2)            // 返回调完以后的音量
```

事件只是通知，不能改变结果，也不会让播放等你。`neri.on` 返回一个函数，调用它就取消订阅。`playedMs` 是真正听了多久，暂停和拖动不算，适合做统计。

`lyrics.line` 和 `lyrics.word` 的时刻都是歌曲里的位置，用户调过的歌词偏移已经算进去。没有在唱时会收到一次空的 `text`。逐字的时刻每行只送来一次，由脚本自己计时，拖动和变速后重新对准，所以不费电；歌词没有逐字时间时收不到 `lyrics.word`。有模组订阅时，应用会为每首歌加载歌词，不需要的时候请取消订阅。

`audio.analysis` 来自应用自己的分析和平台的标注。情绪每项有占比 `share`、`energy`（0 沉静，1 亢奋）和 `brightness`（0 低落，1 明快）。用户在设置里关掉的部分是空的，新的歌可能要放一会儿才有结果。它说的是整首歌；想跟着此刻的声音走，用 `neri.audio.listen`，见[跟着声音动起来](./audio-live.md)。

`song.source` 说明歌曲从哪里来：`netease`、`bilibili`、`youtube`、`local`（手机上的文件）、`server`（用户自己的音乐服务器），或者提供它的模组的标识。`local` 和 `server` 的 `id` 只是摘要，不会带出文件路径和服务器地址。

音量和音量键调的是同一个，手机上是一格一格的，所以返回的数和传进去的可能差一点。调低随时可以；调高一次最多加十分之一，全部模组每秒合起来只能加一次，太快的那一次不会生效，返回原来的音量。想调高很多就隔一秒多加一次。每次调整都写进日志。正在投到别的设备播放时会报错。

### 播放器和手机现在怎样

```js
// 权限：player.read
neri.on('player.mode', ({ repeat, shuffle, speed }) => {})                                       // 循环、随机、倍速
neri.on('player.quality', ({ song, quality, codec, bitrateKbps, sampleRateHz, bitDepth }) => {}) // 实际在放的音质
neri.on('output.changed', ({ output }) => {})                                                    // speaker、wired、bluetooth、usb、other
neri.on('volume.changed', ({ volume }) => {})                                                    // 媒体音量，0 到 100
neri.on('timer.changed', ({ mode, totalMs }) => {})                                              // 定时停止：countdown、countdownThenSong、song、queue 或 null

// 权限：device.state
neri.on('network.changed', ({ network, metered }) => {})                                         // wifi、cellular、offline
neri.on('power.changed', ({ charging, saver }) => {})                                            // 插着电、省电模式
neri.on('app.visible', ({ visible }) => {})                                                      // 界面显示出来或收起来
neri.on('app.theme', ({ dark }) => {})                                                           // 界面换成深色或浅色
neri.on('app.started', ({ startedAt }) => {})                                                    // 应用重新打开了
```

这几个事件会先送来现在的样子，之后有变化才送，不用自己再问一遍。模组增减以后，原来就在听的也会再收到一次，请按“现在是什么样”来写，不要数次数。应用没有打开、也没有在放歌时先不送，等用起来再说。

只说种类，不说是哪一个：看不到设备的名字、Wi-Fi 的名字和电量。`quality` 只有按档位给音频的平台才有，其他几项不知道时是 `null`。`level` 是模组音源自己的那一档。放的只是一段试听时，`player.quality` 和 `neri.player.current()` 里的 `preview` 是 `{ startMs, endMs }`，`reason` 和 `message` 是来源说的原因，平时都是 `null`。没有模组订阅的事件，应用不会去听系统的变化。

`app.started` 不说现在怎样，只说应用的进程重新启动了一次：每次启动只来一回，等界面显示出来或者开始放歌时才送，从后台切回来不算。这以后才装上或打开的模组收不到这一次的。

脚本闲下来会关掉，要用时再运行，所以脚本从头运行一遍不等于应用重新打开过，也不用靠 `neri.storage` 里的心跳去猜。`neri.app.startedAt` 是应用这次启动的时刻，存起来下次比一比就知道：

```js
// 权限：ui.page、storage
neri.ui.page({
  id: 'today', title: '今天',
  load: async () => {
    const fresh = (await neri.storage.get('startedAt')) !== neri.app.startedAt
    if (fresh) await neri.storage.set('startedAt', neri.app.startedAt)
    return [fresh ? '应用刚打开，重新算一遍' : '接着上次的']
  }
})
```

旧版应用里 `neri.app.startedAt` 是 `undefined`，事件用 `neri.has('app.started')` 判断。

### 用户的歌单

```js
// 权限：library.read
const playlists = await neri.library.playlists()        // [{ id, title, songCount, favorites }]
const songs = await neri.library.songs(playlists[0].id)
const liked = await neri.library.isFavorite(song)

// 权限：library.write
await neri.library.setFavorite(song, true)
const id = await neri.library.create('今天听的', songs)  // 返回新歌单的 id
const added = await neri.library.add(id, songs)         // 返回真正加进去的数量，已有的不会重复
await neri.library.remove(id, song)

neri.on('library.changed', () => {})                    // 权限：library.read。只说有改动，内容要重新读
```

这里只有本地歌单，各平台账号里的歌单见[内置平台的账号](#内置平台的账号)。`favorites` 为 `true` 的那个就是“我喜欢的音乐”。改名、排序和删除见[下面](#改动整个歌单收藏歌单专辑和歌手)。

```js
neri.on('library.favorite', ({ song, favorite }) => {}) // 权限：library.read。收藏或取消收藏了一首歌
```

**用户打开了网易云收藏双向同步时要小心。** 这时改动“我喜欢的音乐”里的网易云歌曲，下一次同步时也会改到用户的网易云账号：收藏等于在账号里点喜欢，移出等于取消喜欢。所以 `setFavorite(song, false)` 和从“我喜欢的音乐”里 `remove` 这些歌，只能在用户刚点了菜单或按钮以后调用，应用还会列出歌曲请用户确认，不同意时抛出错误，`error.code` 是 `declined`。没有打开双向同步，或者移出的歌和网易云账号无关时，不用点也不会问。

`library.favorite` 在改动停下来约 1 秒后送来，每首歌一次。模组自己用 `setFavorite` 改的也会送来，处理时先看看是不是已经是想要的样子，免得来回触发。一次变了超过 20 首（例如从别的设备同步、导入备份）时不逐首通知，只有 `library.changed`。要保证不漏，就定时把两边比较一遍。

### 内置平台的账号

用户在应用里登录过的平台，模组可以读取里面的歌单，也可以往里加歌，做跨平台同步靠的就是它。请求都由应用发出，模组拿不到登录信息。完整例子见 [playlist-sync.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/playlist-sync.js)。

```js
// 权限：platform.read
const platforms = await neri.platform.list()                        // [{ id, name, signedIn }]
const lists = await neri.platform.playlists('netease')              // [{ id, title, songCount, liked, coverUrl }]
const songs = await neri.platform.songs('netease', lists[0].id)
const results = await neri.platform.search('netease', '晴天 周杰伦')
const match = await neri.platform.match('netease', song)            // 同一首歌在那个平台上是哪一首：{ song, score, sure } 或 null
const matches = await neri.platform.match('netease', songs)         // 一次最多 200 首，顺序不变。没找到的是 null，没查成的带着 error

// 权限：platform.write
const id = await neri.platform.create('netease', '跑步')             // 新歌单是私密的
const added = await neri.platform.add('netease', id, [match.song])  // 返回真正加进去的数量
await neri.platform.setLiked('netease', match.song, true)
await neri.platform.remove('netease', id, [match.song])             // 每次都由应用请用户确认，返回移出的数量

// 不需要权限，也不联网：在一组歌里找最像的一首
const best = await neri.songs.closest(song, candidates)             // { index, score, sure } 或 null
```

平台标识是 `netease`、`bilibili` 和 `youtube`。`list()` 只列出现在能用的，除了它以外，每个调用都要求用户已经登录那个平台，先看 `signedIn`。

**读。** 只有用户自己建的歌单，收藏的别人的歌单不在里面。`youtube` 上认不出是谁建的歌单也会列出来，往别人的歌单里写会被平台拒绝。`liked` 为 `true` 的是平台自己的“我喜欢的音乐”。歌单的 `id` 只属于当时登录的账号，用 `playlists` 返回的，不要自己写；用户换了账号，存着的旧 `id` 会报错，请用户重新选一次。`bilibili` 的歌单是收藏夹，没有“喜欢”，调用 `setLiked` 会报错。歌单要么读全，要么抛出错误，不会悄悄少一截，所以可以放心拿来比较。

**找同一首歌。** `match` 按歌名、歌手、专辑和时长打分，满分 100。`sure` 为 `true` 才适合直接采用；为 `false` 时请让用户选，或者跳过。一次找一组时，某一首没查成（例如平台没有响应），它的位置上是 `{ song: null, score: 0, sure: false, error }`，过一会儿只重查这几首就行。`null` 只表示查过了，没有找到。一首都没查成时，整个调用抛出错误。

**写。** 记住这几条，模组就不会帮倒忙：

- 只能加这个平台的歌。别处来的先用 `match` 换成那个平台的，否则整个调用失败。
- 写入只发一次，不会自动重试，因为没有收到回答不等于没有写进去。出错以后先用 `songs` 重新读一遍，再决定补哪些。
- 已经在歌单里的会跳过。歌多的时候应用分几次发，中途被平台拒绝就停下，`add` 和 `remove` 返回已经做完的数量，可能比给的少。所以要看返回的数量，不要当作全部成功。一首都没做成才抛出错误。
- `remove` 只能用在用户自己的歌单上，而且每一首都要在那个歌单里，有一首不在就整个不做，什么都不会动。
- `remove` 和取消喜欢没法撤销。它们只能在用户刚点了菜单或按钮以后调用，而且应用每次都会列出歌曲请用户确认，歌名和歌单名以账号里的为准。用户不同意时抛出错误，`error.code` 是 `declined`。事件和定时任务里做不了。
- 每次写入都会记进模组的日志，用户看得到。没有做完的也会写明。

一次最多添加或移出 1000 首，歌单名最长 40 个字符。每个模组每小时最多查 6000 次、改 4000 次，用掉的会慢慢补回来：

| 做什么 | 算几次 |
|---|---|
| `search`，或者 `match` 一首歌 | 查 1 次 |
| `playlists`，或者 `songs` 读一个歌单 | 查 10 次 |
| 添加、移出、喜欢或取消喜欢一首歌 | 改 1 次 |
| `create` | 改 50 次 |

移出和取消喜欢之前，应用要先核对歌单和里面的歌，另外算查 20 次。次数用完时抛出错误，写明还要等几分钟：`too many lookups within an hour, try again in 12 min`。

用户没有登录那个平台时，`error.code` 是 `signed-out:` 加上平台标识。平台拒绝或出错时，错误的说明写到状态码为止，不带平台回答的原文，因为那里面可能有账号信息。

### 定时任务

```js
neri.every({
  id: 'sync',
  hours: 12,             // 0.5 到 720
  run: async () => { /* 每 12 小时做一次 */ },
})
```

写在最外层，不需要权限。每个模组最多 10 件，用不同的 `id` 区分，多出来的不会做。`hours` 超出范围时按最接近的算。这两种情况都会写进模组的日志。

- 应用开着时才会做，不会在半夜把手机叫醒。应用没开时错过的，下次打开后补做一次，错过几次也只补一次。
- 装好以后要等满一个间隔才做第一次。想马上做，在设置里放一个按钮。
- 一次最多运行 5 分钟。东西多就分几次做，把做到哪里存进 `neri.storage`。
- 同一个模组的几件事一件做完再做下一件，不会同时改一份数据。到了时间上一次还没做完或者还在排队，这一次就跳过。不同的模组互不等待。
- 没有用户在操作，所以不能弹窗、复制、分享，也不能从平台账号里移出歌曲或取消喜欢。要告诉用户什么就用 `neri.ui.toast`。
- 失败了不会马上重来，等下一个间隔。时间要紧的事不要放在这里。

### 把歌交还给应用

需要歌曲的地方可以传三种东西：

- 应用给过你的歌，原样传回去。本地文件只能这样传。
- 你自己音源里的歌，写法和 `search` 返回的一样。
- 知道平台编号的歌：`{ source: 'netease', id: '186016', title: '晴天', artist: '周杰伦' }`。`source` 可以是 `netease`、`bilibili`（`id` 是 av 号，分 P 写在 `partId`）和 `youtube`。

认不出来的会跳过，一首都认不出来时报错。一次最多 5000 首。

### 改动整个歌单，收藏歌单、专辑和歌手

```js
// 权限：library.write
const name = await neri.library.rename(id, '开车时听')    // 返回最后用的名字，太长会截短，重名会加数字
await neri.library.reorder(id, songs)                    // 给的歌排到最前，没提到的跟在后面，一首也不会少
await neri.library.delete(id)                            // 每次都由应用请用户确认

// 权限：library.read。收藏在媒体库里的，存在手机上
const saved = await neri.library.saved('artist')         // 不写参数是全部，也可以写 playlist 或 album
const known = await neri.library.isSaved(item)
const kept = await neri.library.savedSongs(item)         // 收藏时记下的歌，不联网

// 权限：library.write，收藏歌单和专辑还要有 platform.read
await neri.library.save(item)
await neri.library.unsave(item)
```

一项收藏是 `{ platform, kind, id, title, creator, songCount, coverUrl, editable: false }`，`kind` 是 `playlist`、`album` 或 `artist`。把应用给的原样交回来，或者自己写一个，`platform`、`kind`、`id` 和 `title` 必须有。这里只改手机上的媒体库，不会动平台账号里的收藏。

“我喜欢的音乐”和“本地文件”是应用自带的，不能改名也不能删除。删除只能在用户点了菜单或按钮以后做，用户不同意时调用会抛出错误。歌单的封面和简介应用自己也不能改，所以没有对应的接口。

### 平台账号里还能读什么

```js
// 权限：platform.read
const offers = await neri.platform.offers('netease')                  // 这个平台能读哪几样
const lists = await neri.platform.collections('netease', 'playlists') // 收藏的别人的歌单
const songs = await neri.platform.songsOf(lists[0])
const today = await neri.platform.tracks('netease', 'daily')          // 现成的一组歌
const one = await neri.platform.song('netease', '186016')             // 没有时是 null
const words = await neri.platform.lyrics(one)                         // { lyric, translated, romanized } 或 null
```

| 能读什么 | `netease` | `bilibili` | `youtube` |
|---|---|---|---|
| `collections` 的 `playlists` | 收藏的歌单 | 订阅的收藏夹和合集 | 混在 `neri.platform.playlists` 里，分不出来 |
| `collections` 的 `albums` | 收藏的专辑 | 没有 | 应用读不到 |
| `collections` 的 `artists` | 关注的歌手 | 应用读不到关注的 UP 主 | 关注的歌手 |
| `collections` 的 `recommended` | 推荐的歌单 | 没有 | 首页推荐的歌单 |
| `tracks` | `daily` 每日推荐、`cloud` 云盘 | `later` 稍后再看 | 没有 |
| `lyrics` | 有 | 没有 | 有 |

平台没有的那一项会抛出错误，写明能读哪几样。名单要么给全，要么抛出错误，不会悄悄少一截，所以可以放心拿来比较。各平台自己的“最近播放”应用没有读取的办法，听过什么请看下面的收听记录。结果里没有用户的编号、手机号和登录信息。

### 收听记录

权限：`history.read`。只能读，不能改也不能删。完整例子见 [listening-report.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/listening-report.js)。

```js
const total = await neri.history.summary({ days: 30 })
// { songs, artists, albums, plays, listenMs, activeDays, firstAt, weekdays, hours, undated }

const page = await neri.history.records({ from: '2026-01-01', to: '2026-01-31' })
// { items: [{ day, song, plays, listenMs, firstAt, lastAt }], next }

const top = await neri.history.songs({ days: 365, sort: 'plays', limit: 20 })    // sort：plays、time、recent、first
const artists = await neri.history.artists({ days: 365, sort: 'time' })          // { items: [{ name, songs, plays, listenMs, coverUrl }], next }
const albums = await neri.history.albums()
const days = await neri.collect((after) => neri.history.days({ days: 365, after }))
const plays = await neri.history.of(song)                                        // 没听过是 null，给一组歌就返回一组
```

- 时间范围写 `days`（最近几天，包括今天），或者写 `from` 和 `to`，头尾都算。都不写是全部。
- 除了 `summary` 和 `of`，都是一次一页，默认 100 条，最多 500 条。`next` 传给下一次的 `after`，是 `null` 就到底了。`neri.collect` 会替你一页一页读完，`neri.downloads.list` 也能用它。
- 同一首歌一天只有一条，没有更细的时刻表。很早以前的一部分记录不知道是哪一天的，这时 `undated` 是 `true`，按天算出来的数字会少一些。
- 汇总由数据库算，不要为了求和把所有记录读出来。每个模组每小时最多读 1200 次。
- 在编辑器里试运行，或者由 AI 工具试运行时，应用给的是编出来的示例记录。申请了 `history.read` 的模组，试运行时会另外启动一次脚本，变量和定时器都从头来，不会和平时混在一起，试完过一会儿或者下次用到时换回平时的。两边共用的只有 `neri.storage`。写进日志的内容 AI 工具看得到，所以不要把真实的记录打印出来。

### 下载的歌

```js
// 权限：downloads.read
const page = await neri.downloads.list({ query: '周杰伦' })   // 最近下载的在前，也是一次一页
// { items: [{ song, sizeBytes, format, downloadedAt }], next, songs, sizeBytes }，后两项是全部符合的
const there = await neri.downloads.has(song)
await neri.player.playSongs(page.items.map((it) => it.song))  // 应用自己会用下载好的文件

// 权限：downloads.write，每次都由应用列出歌曲请用户确认
const started = await neri.downloads.start(songs)             // 最多 200 首，已经有的会跳过
const deleted = await neri.downloads.delete(songs)            // 最多 500 首，文件从手机上删掉，找不回来
```

模组不知道文件在哪里，也读不到文件的内容。下载和删除只能在用户点了菜单或按钮以后做，用户不同意时调用会抛出错误。下载用的音质由用户在设置里决定。

## 8. 钩子：在应用做事之前插一手

钩子会让应用等你的回答。返回新内容表示替换，返回 `undefined` 或 `null` 表示不改。同一个钩子每个模组只能登记一次。

| 钩子 | 什么时候问你 | 返回什么 | 权限 | 最多等 |
|---|---|---|---|---|
| `playback.resolve` | 找播放地址时 | 播放地址 | `playback.modify` | 15 秒 |
| `player.beforePlay` | 每首歌播放之前 | `false` 就跳过 | `playback.modify` | 3 秒 |
| `player.beforeNext` | 一首歌开始播放大约一秒后 | 下一首要放的歌 | `playback.modify` | 15 秒 |
| `queue.transform` | 用户点了一个歌单、开始播放以后 | 整个队列 | `playback.modify` | 10 秒 |
| `lyrics.load` | 歌词显示之前 | LRC 文本 | `lyrics.modify` | 15 秒 |
| `search.query` | 搜索之前 | 要搜的文字 | `search.modify` | 3 秒 |
| `search.results` | 搜到结果以后 | 结果列表 | `search.modify` | 5 秒 |
| `playlist.load` | 打开歌单、收藏夹或专辑时 | 歌曲列表 | `lists.modify` | 10 秒 |
| `recommend.results` | 首页有了新的推荐时，每组一次 | 这一组的列表 | `lists.modify` | 5 秒 |
| `metadata.load` | 一首歌开始播放时，下一首提前问 | `{ title, artist, coverUrl }` | `metadata.modify` | 15 秒 |
| `cover.load` | 和 `metadata.load` 同时 | 封面地址 | `metadata.modify` | 15 秒 |
| `download.before` | 用户点下载时，逐首问 | `false` 就不下载 | `downloads` | 5 秒 |
| `queue.ending` | 开始放队列的最后一首时 | 接着放的歌 | `playback.modify` | 15 秒 |
| `player.recover` | 一首歌放不了时 | `'retry'`、`'skip'` 或 `'stop'` | `playback.modify` | 5 秒 |
| `playback.quality` | 每首歌找播放地址之前 | 音质 | `playback.modify` | 2 秒 |
| `playback.limited` | 一首歌只有试听，或者来源不让放时 | `'play'`、`'skip'` 或 `'stop'` | `playback.modify` | 3 秒 |
| `history.record` | 一首歌记进最近播放之前 | `false` 就不记，长音频也不再记住放到哪里 | `history.modify` | 5 秒 |
| `notification.text` | 换歌、唱到新的一行、换出声的设备时 | `{ title, subtitle }` | `metadata.modify` | 2 秒 |
| `share.text` | 用户分享一首歌时 | 分享的文字 | `ui.share` | 3 秒 |
| `download.tags` | 歌名写进下载的文件之前 | `{ title, artist }` | `downloads` | 10 秒 |

到时间没有回答，或者出错了，都当作没有改。几个模组登记了同一个钩子时，后一个看到的是前一个改过的内容。下面这些只有一个答案，第一个给出来的算数：`playback.resolve`、`player.beforePlay`、`player.beforeNext`、`queue.ending`、`player.recover`、`playback.quality`、`playback.limited`、`notification.text`、`history.record` 和 `download.before`。跳过一首歌或者没让下载时，应用会告诉用户是哪个模组做的。没有模组登记的钩子不花任何时间。

### playback.resolve

权限：`playback.modify`。对网易云、哔哩哔哩和 YouTube 的歌有效。

```js
neri.hook('playback.resolve', async ({ song, quality, reason }) => {
  if (reason !== 'unavailable') return            // 原平台放得了就不插手
  const found = await findInMyServer(song.title, song.artist)
  return found && { url: found.url, quality: found.quality }
})
```

`reason` 是 `'play'` 表示正常播放前先问你，`'unavailable'` 表示原平台放不了。两种情况都会来问，请务必按 `reason` 区分，否则用户每首歌都要多等你一次。下载时只有网易云的歌会来问。回答的格式和[播放地址](#播放地址)一样，最多等 15 秒。几个模组都登记了的话按顺序问，第一个给出能用的地址就算数。

### lyrics.load

权限：`lyrics.modify`。歌词显示之前调用，原文、翻译、注音各一次，`kind` 分别是 `original`、`translation`、`romanization`。返回改好的 LRC 文本。

```js
neri.hook('lyrics.load', ({ lyric, kind }) => {
  if (kind !== 'original') return
  return lyric.split('\n').filter((line) => !/作词|作曲|编曲/.test(line)).join('\n')
})
```

不要在这个钩子里调用 `neri.player.lyrics()`，它取的歌词又会经过这个钩子，转几圈以后报错。

没有找到歌词时也会来问，这时 `lyric` 是空的，可以由你补上。

### search.results

权限：`search.modify`。返回过滤或重新排序后的数组，也可以改写显示的歌名和歌手。只能从给你的歌曲里挑，不能加进新的。

```js
neri.hook('search.results', ({ query, items }) => items.filter((song) => !/伴奏|DJ/.test(song.title)))
```

最多等 5 秒，超时就显示原来的结果。

### 放不放、下一首和整个队列

权限：`playback.modify`。

```js
neri.hook('player.beforePlay', ({ song }) => !/伴奏/.test(song.title))       // 返回 false 就跳过

neri.hook('player.beforeNext', async ({ song, next }) => pickSimilar(song))  // 不返回就照原来的顺序，next 是原来的下一首

neri.hook('queue.transform', ({ songs, index }) => [songs[index], ...arrange(songs)])
```

- 用户点的那首歌马上就会开始放，`queue.transform` 排好的队列随后换上，正在放的不断。漏掉了正在放的歌，应用会把它放回最前面。
- 只有用户点歌单时才问 `queue.transform`。模组用 `neri.player.playSongs` 放的队列不会再来问，不用担心没完没了。
- 整个队列都不让放时，播放会停下来并告诉用户。
- 和别人一起听时队列是大家的，后两个钩子不会被调用；单曲循环时不问 `player.beforeNext`。
- 投屏时也问 `player.beforePlay`。有模组要问时，应用不会提前把下一首交给音箱，所以两首歌之间会多停一下。

`player.beforeNext` 和 `queue.transform` 可以返回应用没有给过你的歌，写法见[把歌交还给应用](#把歌交还给应用)。

### 队列放完、放不了和音质

权限：`playback.modify`。

```js
neri.hook('queue.ending', async ({ song, size }) => pickSimilar(song))          // 返回接着放的歌，最多 200 首

neri.hook('player.recover', ({ song, reason, attempt }) => {
  if (reason === 'playback' && attempt === 1) return 'retry'                    // retry、skip 或 stop，不返回就照应用自己的办法
})

neri.hook('playback.quality', ({ song, quality, network }) => network === 'cellular' ? 'standard' : quality)

neri.hook('playback.limited', ({ song, kind, reason, message, preview }) => kind === 'preview' ? 'skip' : undefined)   // play、skip 或 stop
```

- `queue.ending` 在最后一首开始大约两秒后来问，返回的歌接在队列后面，队列里已经有的会跳过。正在循环、遥控别的设备，或者用户设了“放完就停”时不问。
- `player.recover` 在应用打算跳过或停下以前来问。同一首歌最多重试 3 次，`attempt` 是第几次来问。
- `playback.quality` 只管这一次播放，不改用户的设置。`quality` 是照设置会用的音质，可以返回 `standard`、`high`、`lossless` 或 `hires`，平台没有这一档时用最接近的。用户在播放页自己换了音质，就听用户的。本地文件、自建服务器的歌和投屏时不问。它每首歌都会问，里面不要联网。
- `playback.limited` 在一首歌只有试听（`kind` 是 `preview`）或者来源不让放（`refused`）时来问，内置平台也一样。`play` 照放，放不了的就照应用自己的办法；`skip` 跳过，不提示；`stop` 停下并提示。投屏时不问。
- 和别人一起听时，这四个都不会被调用。

`queue.ending` 可以返回应用没有给过你的歌，写法见[把歌交还给应用](#把歌交还给应用)。

### 歌单和首页

权限：`lists.modify`。只能从给你的内容里挑选和排序，不能加进新的。应用先照原样显示，你答了再换上，所以慢一点也不会挡住用户。

```js
neri.hook('playlist.load', ({ source, id, title, items }) => items.filter((song) => song.durationMs > 60000))

neri.hook('recommend.results', ({ source, section, type, items }) => section === 'private_fm' ? [] : undefined)
```

本地歌单的 `source` 是 `local`，网易云专辑的 `id` 前面带 `album-`。本地歌单和视频收藏夹只能挑选和排序，其他歌单还可以改写歌名和歌手。首页的一组返回空数组就连标题一起不显示，`type` 是 `playlists` 时每项只有 `id`、`title`、`subtitle`。

### 歌名、歌手和封面

权限：`metadata.modify`。

```js
neri.hook('metadata.load', ({ song }) => ({ title: song.title.replace(/\s*\(Official.*?\)/i, '') }))
neri.hook('cover.load', ({ song }) => `https://covers.example.com/${song.id}.jpg`)
```

改的是播放队列里显示的内容，通知、桌面歌词、车机和搜索歌词用的都是改过的名字，能让找歌词更准。歌单里存的不动，模组关掉以后恢复原样。用户在应用里自己改过的名字和封面优先。专辑不能改。封面的主机要写在 `network` 权限后面。同一首歌的回答会记住，不会反复问你；改了设置或代码以后重新问。

### 通知、锁屏和车机上的文字

权限：`metadata.modify`。

```js
neri.hook('notification.text', ({ song, line, translation, output }) => {
  if (output !== 'bluetooth' || !line) return
  return { title: line, subtitle: `${song.title} - ${song.artist}` }            // 只写一项时另一项照旧，直接返回文字就是只改第一行
})
```

换歌、唱到新的一行、换出声的设备时各问一次，等你的时候先显示原来的。没有在唱时 `line` 是 `null`。用了这个钩子，应用会为每首歌加载歌词。

### 最近播放

权限：`history.modify`。

```js
neri.hook('history.record', ({ song }) => !/白噪音/.test(song.title))           // 返回 false 就不记
```

一首歌放了一会儿、要记进最近播放时来问，不影响播放。已有的记录看不到，也改不了。

### 分享出去的文字

权限：`ui.share`。

```js
neri.hook('share.text', ({ song, text, url }) => url ? `${song.title} / ${song.artist}\n${url}` : text)
```

用户分享一首歌或歌词图片时来问。分享给谁由用户在系统面板里选，模组不知道。分享本地文件时不问。

### 下载

权限：`downloads`。

```js
neri.hook('download.before', ({ song }) => song.durationMs < 20 * 60 * 1000)
neri.hook('download.tags', ({ song }) => ({ title: song.title.replace(/\s*\(.*?\)/g, '') }))
neri.on('download.finished', ({ song }) => console.log(song.title))
```

批量下载时逐首问，重试和继续下载时不再问。`download.tags` 只改写进文件里的歌名和歌手，文件名和下载列表不变。

## 9. 菜单、弹窗、提示与分享

```js
// 权限：ui.menu
neri.menu({
  id: 'add',
  title: '放进歌单…',
  icon: 'M4 6H14V8H4ZM4 11H14V13H4ZM4 16H10V18H4ZM16 11V14H13V16H16V19H18V16H21V14H18V11Z',   // 可以不写
  sources: ['netease', 'local'],                                                            // 可以不写，默认每首歌都有
  onClick: async (song) => { /* … */ },
})

// 权限：ui.toast
await neri.ui.toast('已完成')
```

菜单项出现在播放页的更多菜单，以及歌单、最近播放、首页、探索页、音乐服务器的专辑和模组音源的歌单里每首歌的菜单中。写上 `targets` 还能放进歌单、专辑、歌手和多选歌曲的菜单，见[放进应用自己的页面](./places.md#3-歌单专辑歌手和多选的菜单)。提示最多 200 个字，前面会带上模组的名字，用户知道是谁弹的。

`onClick` 出错时，应用知道原因的会用界面的语言直接告诉用户：缺哪项权限，没有登录哪个平台，模组没有在运行，没有按时回应，登录过期了，或者登录刚刚续好、请再试一次。别的错误显示“模组「名字」没能完成这个操作”。`error.code` 是 `declined` 时什么都不显示，因为用户知道是自己没同意。不管哪一种，原因都写进模组的日志。[设置里的按钮](#按钮)也一样。

### 提示条

权限：`ui.toast`。想让用户马上能反悔，或者去看一眼时用它；只是说一声用 `neri.ui.toast` 就够了。

```js
const end = await neri.ui.snackbar({
  text: `移出了 ${songs.length} 首`,
  icon: 'QueueMusic',                      // 可以不写，写法和弹窗的图标一样
  tone: 'success',                         // normal、success、warning、error，决定图标的颜色
  action: { title: '撤销', onClick: () => neri.library.add(id, songs) },
  duration: 'long',                        // short 是 4 秒，long 是 8 秒，也可以写 1500 到 15000 毫秒
})
```

它出现在屏幕底部、迷你播放器上面，打开着页面、播放页、面板和弹窗时也看得见，不挡住别的操作。前面带着模组的名字，用户在系统里要求多留点时间时停留得更久。

- **结果**：`end` 是 `'action'`（点了按钮）、`'dismissed'`（划掉了，或者应用没开在眼前）或者 `'timeout'`（时间到了）。应用在后台时不显示，马上得到 `'dismissed'`。
- **按钮**：只能有一个，最多 20 个字。写 `onClick`、`page`（打开自己的一页，可以带 `params`）或者 `url`（打开网页，要有 `ui.share`，先给用户看网址）。点了它就算用户刚操作过，`onClick` 里可以接着弹窗。
- **排队**：所有模组一共只显示一条，按先后来，前一条没了才轮到下一条。一个模组最多排 4 条，每小时最多 120 条，超过时报错。用户在回答权限询问时，提示条等他答完再出来。
- 播放事件和定时器里也能用，但不要拿它播报每一首歌。

### 播放页上的手势

权限：`ui.gesture`。

```js
neri.gesture({
  area: 'lyrics',            // cover、lyrics 或 player
  kind: 'doubleTap',
  replace: true,             // 由你接手。不写就是只听，应用照常处理
  onGesture: () => neri.player.toggle(),
})

neri.gesture({
  area: 'cover',
  kind: 'drag',              // 封面跟着手指走，松手才告诉你方向
  onGesture: ({ direction }) => direction === 'next' ? neri.player.next() : neri.player.previous(),
})
```

| 手势 | 封面 `cover` | 歌词 `lyrics` | 其余地方 `player` |
|---|---|---|---|
| `tap` | 有 | 无 | 无 |
| `doubleTap`、`longPress` | 有 | 有 | 有 |
| `drag` | 有 | 无 | 无 |
| `swipeLeft`、`swipeRight` | 有 | 有 | 有 |
| `twoFingerTap`、`twoFingerSwipeLeft`、`twoFingerSwipeRight`、`twoFingerSwipeUp`、`twoFingerSwipeDown` | 有 | 有 | 有 |

- 要写在最外层。手指落下时应用就知道这个手势归谁，不用等脚本，所以不会变慢。没有模组要手势时，播放页上什么也不多挂。
- 只听的手势不影响应用自己的操作。写了 `replace` 的，应用在这里的同一个手势不再生效，例如接手了封面的 `longPress`，长按就不再打开全屏封面。几个模组要接手同一个手势时，模组列表里靠前的那个说了算。
- `drag` 的跟手、松手后的速度和回弹都由应用画，前后两首的封面会提前备好，拖得不够远或者那一边没有歌时自己弹回去。换不换歌由你决定，没有换的话封面也会回来。没有模组接手时，拖动封面由应用自己切歌；接手了封面的 `swipeLeft` 或 `swipeRight`，封面就不能拖了，左右滑都归你。想换一种过渡，见[换歌时封面的过渡](#换歌时封面的过渡)。
- 封面或歌词上有人要双击时，那里点一下要等到确定不是双击才算数，大约 0.3 秒。
- 你只知道是哪里的哪一种手势，没有坐标，也没有中间的过程。按钮、滑块、输入框、弹窗和系统边缘的返回手势都不算。上下滚动歌词、下滑收起播放页不受影响。

### 弹窗

权限：`ui.dialog`。每个弹窗都写着来自哪个模组，也都有关闭按钮，这两样由应用加上，去不掉。用户关掉弹窗时一律得到 `null`。

```js
// 确认：得到 true
if (!await neri.ui.dialog({ title: '清空记录吗', message: '清空以后找不回来', confirm: '清空' })) return

// 列表：得到选中的 value，没写 value 时是 title
const id = await neri.ui.dialog({
  title: '放进哪个歌单',
  items: playlists.map((it) => ({ title: it.title, detail: `${it.songCount} 首`, value: it.id })),
})

// 表单：得到 { title: '…', count: 20 }。fields 的写法和 @setting 一样
const form = await neri.ui.dialog({
  title: '新歌单',
  fields: [
    { key: 'title', type: 'text', title: '名字' },
    { key: 'count', type: 'slider', title: '最多几首', min: 10, max: 100, step: 10, default: 20 },
  ],
})
```

列表和选项加起来一共最多 500 项，表单最多 20 项。

#### 换个样子

```js
const answer = await neri.ui.dialog({
  style: 'sheet',                          // 从底部升起的面板。省略时是屏幕中间的弹窗
  icon: 'QueueMusic',                      // 自带图标的名字，'mod' 是模组自己的图标
  title: '移出重复的歌',
  message: '只动这个歌单，别的歌单里还在',
  fields: [
    { type: 'heading', title: '通勤' },    // 分组的小标题
    {
      key: 'songs', type: 'choice', title: '选中的会移出', multiple: true, min: 1,
      options: songs.map((song) => ({ title: song.title, detail: song.artist, value: song.id })),
      default: songs.map((song) => song.id),
    },
  ],
  buttons: [
    { title: '移出', value: 'remove', tone: 'danger' },   // 第一个是主按钮
    { title: '另存成歌单', value: 'save' },
  ],
})
if (answer?.button === 'remove') await remove(answer.values.songs)
```

- **选项**：`choice` 省略 `multiple` 时只能选一项，得到那一项的 `value`；`multiple: true` 时可以选几项，得到数组。`min` 和 `max` 是最少和最多选几项，没选够时按钮点不了。列表很长时应用会自动加上搜索框。`items` 和 `options` 的每一项都可以写 `icon`，写 `type: 'heading'` 就是分组的小标题。
- **按钮**：`buttons` 换掉确认按钮，最多两个，得到所点那个的 `value`。同时有表单时得到 `{ button, values }`。`tone: 'danger'` 用警示色，留给找不回来的操作。选择多于两个时用 `items`。
- **图片**：`image: 'https://…'` 是 16:9 的横幅，`image: { url, shape: 'square', description: '专辑封面' }` 是方形。主机要写在 `@permission network` 后面，三个平台歌曲自己的封面除外。大小由应用定，图片裁切后填满；有图片时不画图标。
- **图标**：除了名字，也可以像 `neri.ui.icon` 那样写路径或者 `{ layers: […] }`。自带的名字有 `MusicNote`、`Album`、`Headphones`、`GraphicEq`、`Mic`、`Radio`、`Speaker`、`Piano`、`Nightlife`、`LibraryMusic`、`QueueMusic`、`Lyrics`、`PlayCircle`、`Equalizer`、`Podcasts`、`Home`、`Cottage`、`Explore`、`Search`、`Public`、`Settings`、`Tune`、`Extension`、`Code`、`Terminal`、`Storage`、`Cloud`、`Download`、`Link`、`Translate`、`Subtitles`、`FilterAlt`、`SwapHoriz`、`History`、`Timer`、`Person`、`Folder`、`Bookmark`、`Build`、`Info`、`Warning`、`CheckCircle`、`Add`、`Delete`、`Edit`、`Share`、`Sync`、`Palette`、`Brush`、`Wallpaper`、`Image`、`Favorite`、`Star`、`WbSunny`、`DarkMode`、`AcUnit`、`WaterDrop`、`Air`、`Bolt`、`LocalFireDepartment`、`Eco`、`LocalFlorist`、`Park`、`Landscape`、`Waves`、`Celebration`、`Cake`、`CardGiftcard`、`EmojiEvents`、`SportsEsports`、`Casino`、`Coffee`、`Icecream`、`Pets`、`RocketLaunch`、`Flight`、`Sailing`、`Anchor`、`Diamond`、`Lightbulb`、`Mood`。编辑器的图标库里看得到它们的样子。

写错的地方会直接报错，说清楚哪里不对，不会显示半个弹窗。

#### 在弹窗里放内容块

权限：`ui.dialog` 和 `ui.page`。`blocks` 把[页面](./pages.md)的内容块放进弹窗或面板，点了马上能变，列表能一直往下取。

```js
const answer = await neri.ui.dialog({
  style: 'sheet',
  title: '放进哪个歌单',
  confirm: '放进去',
  blocks: (page) => [
    {
      type: 'select', id: 'playlist', title: '歌单',
      options: playlists.map((it) => ({ title: it.title, value: it.id })),
      onChange: async (id) => page.update('about', { text: `里面有 ${(await neri.library.songs(id)).length} 首` }),
    },
    { type: 'text', id: 'about', text: '先选一个歌单' },
  ],
})
if (answer?.playlist) await neri.library.add(answer.playlist, song)
```

- `blocks` 可以是数组，也可以是函数。函数拿到的 `page` 和页面里的一样，有 `update`、`refresh`、`interval`、`state`；它可以是异步的，内容还没来时显示转圈，确认按钮也点不了，没取到时能重试。
- **回答**：自己写了 `id` 的开关、滑块、输入框、标签和选择合成 `{ id: 内容 }`，和 `fields` 的内容放在一起；写了 `buttons` 时是 `{ button, values }`。没有这样的控件就得到 `true`。
- **自己关掉**：`page.back(回答)` 关掉弹窗并交出回答，不写回答时得到 `null`。这样关掉不算用户拒绝，还能接着弹下一个。
- 按钮的 `onClick` 里可以再弹一个普通的弹窗问一句，它叠在上面。带 `blocks` 的弹窗一个模组同时只能开一个。
- 从里面打开自己的一页或者放一首歌时，弹窗先收起来，得到 `null`。

`title`、`message`、`fields`、`items` 和 `buttons` 照常能一起用，内容块在说明文字下面、表单上面。

### 进度

权限：`ui.dialog`。要做一会儿的事情用进度弹窗，用户看得到做到哪了，也随时能停。

```js
const progress = neri.ui.progress({ title: '正在整理', value: 0 })
for (const [index, playlist] of playlists.entries()) {
  if (!progress.update(index / playlists.length, playlist.title)) return   // 用户点了取消
  await tidy(playlist)
}
progress.close()
```

`update` 的第一个参数从 0 到 1，写 `null` 表示不知道还要多久，写 `undefined` 表示不变。更新得再勤也只画最新的，不需要自己控制快慢。用户点了取消以后 `update` 返回 `false`，`progress.cancelled` 变成 `true`，`onCancel` 也会运行；模组看到后要自己停下，应用不会从中间打断它。取消和关掉弹窗一样，这一次点击就算结束。

一个模组同时只有一个进度弹窗，再开一个会换掉前一个。点击触发的函数做完、模组停下，或者一分钟没有更新时，它会自动关掉，所以要等的事情一定要写 `await`。中途可以用 `neri.ui.dialog` 问一句，问的时候进度先让开。

### 复制、分享和打开网页

权限：`ui.share`。

```js
await neri.ui.copy(`${song.title} - ${song.artist}`)
await neri.ui.share('一段文字')
const opened = await neri.ui.open('https://example.com/')   // 先给用户看网址，同意了才打开
```

模组不能读取剪贴板。

### 打开应用里的页面

不需要权限。

```js
await neri.ui.show('cover')   // player 播放页、cover 全屏看封面、lyrics 歌词、queue 播放队列
```

没有在放歌时什么也不做。

### 只能在用户点了以后用

弹窗、进度、复制、分享、打开网页和 `neri.ui.show` 都要求用户刚点过这个模组的菜单项或[设置里的按钮](#按钮)，或者刚做了由它接手的[手势](#播放页上的手势)。只听的手势不算。那次操作触发的函数运行期间一直有效，结束后还能用一分钟；用户关掉一个弹窗，这一次就算结束，不能接着弹下一个。所以播放事件、定时器和脚本最外层里不能用它们，要提醒用户请用 `neri.ui.toast`。

点一次最多运行 5 分钟，等用户选择的时间也算在里面。

### 请用户打开权限或选项

用户可以关掉任何一项权限。他点了你的菜单或按钮，而你用到的权限关着时，应用会自动问他一次，同意以后接着做，你不用写任何代码。

想先说明原因，或者一次要用好几项，就提前问：

```js
if (!await neri.permissions.request('player.volume', '把音量慢慢调小')) return
await neri.player.setVolume(0.2)
```

自己的开关也可以这样问，只能用在 `type` 是 `switch` 的设置项：

```js
if (await neri.settings.request('notify', '做完以后告诉你')) await neri.ui.toast('已完成')
```

两个函数都返回这一项现在是不是开着，已经开着就不会弹出来。弹窗的样子和权限的说明都由应用决定，你写的原因单独显示，最多 120 个字。

- 只能要清单里写过的权限，没写的直接报错。
- 前两次用户可以选同意或拒绝，第三次起还可以选不再提示。选了以后只能由他自己在模组的详情页里打开。
- 用户正在等你的时候才会弹：点了菜单或按钮，或者打开了你的音源的页面（搜索、歌单、探索、登录）。后一种情况下，同一项从打开应用到关掉只问一次。
- 事件、钩子、定时任务、取播放地址和歌词时都不会弹，权限关着就直接报错。`request` 在这些地方返回 `false`。
- 同一次点击里被拒绝以后，不会再问第二项，也不能再弹窗；用户关掉你的弹窗也一样。想说明原因用 `neri.ui.toast`。一分钟没有回答算拒绝。
- `network.lan` 不会自动问，要用它请自己请求。

`neri.permissions.state('player.volume')` 只看不问：`granted` 是开着，`denied` 是关着，`blocked` 是关着而且用户选了不再提示。

### 震动

权限：`ui.vibrate`。返回有没有震。

```js
await neri.ui.vibrate()              // click，像按下按钮
await neri.ui.vibrate('heartbeat')   // 现成的触感
await neri.ui.vibrate([              // 自己拼，一下接一下
  { feel: 'tick', strength: 0.4 },
  { feel: 'click', strength: 0.7, after: 80 },   // 上一下结束以后停 80 毫秒
  'heavy',
])
await neri.ui.vibrate({ curve: [     // 自己画，从静止开始依次变到每个点
  { strength: 1, sharpness: 0.2, ms: 300 },
  { strength: 0, sharpness: 0.9, ms: 200 },
] })
await neri.ui.vibrate([60, 80, 60])  // 震、停、震各多少毫秒，只写一个数就是震多久
```

| 单独一下 | 感觉 | 几下拼成的 | 感觉 |
|---|---|---|---|
| `tick` | 又轻又脆，像拨过一格 | `confirm` | 先轻后重，做成了一件事 |
| `soft` | 轻而闷 | `double` | 一样重的两下 |
| `click` | 像按下按钮 | `reject` | 急促的三下，做不了 |
| `heavy` | 重重的一下 | `heartbeat` | 心跳 |
| `thud` | 低沉，像东西落在桌上 | `bounce` | 小球落地，越弹越快越轻 |
| `spin` | 转了几圈 | `ripple` | 一串越来越轻的细点 |
| `rise`、`swell` | 很快变强、慢慢变强 | `charge` | 慢慢蓄力，最后一下重击 |
| `fall` | 很快消失 | `knock` | 敲三下门 |

`strength` 是 0 到 1，默认 1；`after` 默认 0；`sharpness` 是清脆程度，默认 0.5。现成的几种也能写 `strength`，也能和别的拼在一起。

写法对所有手机都一样，应用按手机的本事来震：

1. 能拼接触感的手机，整段交给系统，快慢由马达自己掌握。
2. 不能拼，但厂家调好了点击、重击这几种的，一下一下地来。`strength` 小时换成更轻的那一种。
3. 其余的照着强弱起伏模仿。曲线要 Android 16 而且马达支持，才有清脆程度的变化。

想知道是哪一种，看 `await neri.ui.haptics()`，它不需要权限：`on` 是现在会不会震，`strength` 是分不分得出强弱，`curve` 是能不能画曲线，`tuned` 是厂家调过的触感。在应用的接口说明里点一下名字，手机就会震给你看。把全部触感放在一页上的例子见 [haptic-lab.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/haptic-lab.js)，跟着鼓点震见 [beat-haptics.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/beat-haptics.js)。

一次最多 16 下，真正在震的最长 1 秒，连同中间的停顿最长 2 秒；10 秒里加起来最多震 3 秒，超过时返回 `false`。没有震完时再来一次，会接替前面那次。用户在应用里关掉了震动，或者在系统里关掉了触摸震动，都不会震。

### 提示音

权限：`ui.sound`。能力名：`ui.sound`。声音是包里的文件，所以只有 ZIP 模组能用。返回有没有响。

```js
await neri.ui.sound('assets/bell.ogg')
await neri.ui.sound('assets/bell.ogg', { volume: 0.4 })   // 0 到 1，默认 1
```

跟着手机的提示音音量走，不打断也不压低正在放的歌。手机静音时不响，返回 `false`。

可以用 `ogg` `opus` `mp3` `m4a` `aac` `wav` `flac`，每个最长 10 秒、最大 1 MB。ogg 最小，一声铃铛只有几 KB。同时只响一个，新的接替前面的；10 秒里最多响 10 次，再多返回 `false`。完整的例子见 [favorite-chime](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/favorite-chime)。

需要放得下更多内容、开关和歌曲列表时，做一个自己的页面，见[页面、顶栏按钮和标签](./pages.md)。

## 10. 图标

权限：`ui.icon`。能力名：`ui.icon`。

```js
neri.ui.icon('nav.home', 'M3 11L12 3L21 11V21H3Z')                  // 一段路径，颜色跟着主题
neri.ui.icon('home.title', { path: 'M12 2L22 20H2Z', color: '#F4B63C' })   // 一层，自己的颜色
neri.ui.icon('nav.explore', {
  layers: [{ path: outline, stroke: 1.6 }, { path: dot, color: '#E4402F' }],
  selected: [{ path: solid }, { path: dot, color: '#E4402F' }],     // 选中时换用这一组
})
neri.ui.icon('nav.home', null)                                       // 恢复原来的
```

| 位置 | 说明 |
|---|---|
| `nav.home` `nav.explore` `nav.library` `nav.settings` | 底部导航栏，平板上是侧边栏 |
| `home.title` | 首页标题旁边的小装饰，默认没有 |

画布是 24×24，左上角是原点。每一层的字段：

| 字段 | 默认 | 说明 |
|---|---|---|
| `path` | 必填 | SVG 路径 |
| `color` | 跟随主题 | `#RRGGBB` 或 `#AARRGGBB` |
| `stroke` | 填充 | 线宽。写了就只描边，线头和拐角是圆的 |
| `alpha` | 1 | |
| `x` `y` `scale` `rotate` | 0、0、1、0 | 先缩放、旋转（角度），再移动 |
| `evenOdd` | `false` | 重叠的部分镂空 |

建议主体轮廓不写 `color`，只给点缀的部分上色。这样浅色、深色、选中、未选中都看得清。应用自己的图标线宽大约是 1.6。

图标写错（路径不对、颜色不认识、超过 64 层）时应用继续用原来的，原因写进日志。

## 11. 动态背景

权限：`ui.background`。

只调整内置背景：

```js
neri.ui.background({ speed: 0.6, reactivity: 1.5, saturation: 0.1, colors: ['#2193B0', '#6DD5ED', '#1B4F72'] })
```

| 字段 | 范围 | 默认 |
|---|---|---|
| `speed` | 0 到 3 | 1 |
| `reactivity` 跟随节奏的强弱 | 0 到 3 | 1 |
| `saturation` `brightness` | -0.5 到 0.5 | 0 |
| `colors` | 最多 5 个，省略时取自封面 | |

整个换成自己的画面，需要 Android 13：

```js
neri.ui.background({
  shader: `
    uniform float2 resolution;
    uniform float time;
    uniform float beat;
    uniform half4 accent;
    uniform float glow;

    half4 main(float2 position) {
      float2 uv = position / resolution;
      float wave = sin(uv.x * 6.0 + time) * 0.5 + 0.5;
      half3 color = mix(half3(0.02), accent.rgb * 0.5, half(wave * uv.y * (glow + beat * 0.3)));
      return half4(color, 1.0);
    }`,
  uniforms: { glow: 0.8 },
})
```

着色器用的是 [AGSL](https://developer.android.com/develop/ui/views/graphics/agsl)，和 GLSL 很像。自带着色器的背景会显示出来，不管用户有没有打开内置的动态背景。

应用提供的变量，声明了哪个就给哪个：

| 变量 | 含义 |
|---|---|
| `uniform float2 resolution;` | 画布大小 |
| `uniform float time;` | 秒，从画面打开时开始 |
| `uniform float level;` | 当前音量，0 到 1，已经平滑 |
| `uniform float beat;` | 节拍，有鼓点时跳到 1，再慢慢落下 |
| `uniform shader spectrum;` | 正在播放的频谱，用法见[跟着声音动起来](./audio-live.md#在着色器里画) |
| `uniform shader waveform;` | 正在播放的波形，同上 |
| `uniform half4 accent;` | 主题色 |
| `uniform float dark;` | 深色界面是 1，浅色是 0。播放页总是 1 |

自己的变量写在 `uniforms` 里，可以是数字、布尔、数字数组，或者 `#RRGGBB` 颜色（在着色器里声明成 `half4`）。名字和数量必须与着色器里的声明一致，对不上的会被忽略。

## 12. 动效

权限：`ui.effect`。需要 Android 13。

```js
neri.ui.effect('snow', { slot: 'player.overlay', shader, uniforms: { amount: 0.5 }, alpha: 0.8 })
neri.ui.effect('snow', null)   // 关掉
```

| `slot` | 画在哪里 | 着色器返回 |
|---|---|---|
| `player.overlay` | 播放页最上层，不挡触摸 | 预乘透明度的颜色，大部分地方应该是透明的 |
| `player.backdrop` | 背景之上、封面和按钮之下 | 同上 |
| `player.cover` | 封面本身 | 用 `uniform shader image;` 和 `image.eval(position)` 读封面，返回变化后的颜色 |

“预乘”是指颜色已经乘过透明度，半透明的白色写成 `half4(0.5)`，不是 `half4(1, 1, 1, 0.5)`。返回的颜色大于透明度时会过亮。

想让动效不打扰看歌词，优先用 `player.backdrop`。前两个位置所有模组加起来最多三层。

### 怎样不掉帧

着色器每一帧要给画布上的每个点算一次，写法对性能影响极大。

- 应用已经把画布缩小了：背景短边不超过 540 点，动效不超过 900 点，所以线条不要细于 1.5 点。
- 循环次数写死，尽量少。飘雪用 4 层网格画出几百片雪花，不是用几百次循环。
- 先判断再计算：离雪花很远的点直接返回 0。
- `sin`、`pow`、`length` 比加减乘贵得多，能在循环外算好的就别放进循环。

持续掉帧时，应用先降低画布精度，再把帧率减半，还不行就停掉这个效果，日志里会写 `it kept dropping frames`。画面暂停、应用退到后台或离开播放页时不会运行。

第一次运行着色器时应用会先记录“正在试运行”，稳定运行几秒后才算通过。如果应用在这期间崩溃，下次启动时这个效果就不再启用。改了着色器代码会重新试运行。

### 换歌时封面的过渡

权限：`ui.effect`。能力名：`ui.coverMotion`。不需要着色器，所有系统版本都能用。

```js
neri.ui.coverMotion('cube')                                  // 自带的样式
neri.ui.coverMotion({ style: 'stack', always: true })        // 按按钮和自动切歌时也这样过渡
neri.ui.coverMotion(null)                                    // 恢复应用自己的样子
```

| `style` | 样子 |
|---|---|
| `slide` | 并排平移，不写时就是它 |
| `cards` | 像拨卡片，带一点弧线 |
| `stack` | 拿开上面一张，露出下面一张 |
| `cube` | 立方体的两个面 |
| `flip` | 翻到背面，背面是另一首 |
| `flow` | 前后两首侧着立在旁边，停下来也看得见 |
| `zoom` | 由远到近 |
| `fade` | 原地淡入淡出 |

拖动封面切歌是应用自带的，设好以后拖动就会这样过渡，应用自己的倾斜、侧面和光影不再画。想自己决定往哪边拖换成什么，再用 [`neri.gesture`](#播放页上的手势) 接手封面的 `drag`；旧版本的应用也要接手了才能拖。不写 `always` 时，这里的设置只管拖动，按按钮切歌还是应用原来的渐变。

**自己写一套。** 写一张表，说明封面离中间多远时长什么样，中间的过程由应用用平滑的曲线连起来：

```js
neri.ui.coverMotion({
  always: true,
  damping: 0.8,                                              // 小于 1 会弹一下
  poses: {
    0.6: { x: 0.7, y: -0.05, rotate: 6 },
    1: { x: 1.2, y: 0.1, rotate: 14, scale: 0.9, alpha: 0 },
  },
})
```

- 键是封面离中间几张远：`1` 是后一首，`-1` 是前一首，`0.6` 是走到六成的地方。范围是 -2 到 2，最多 16 个。`0` 是停着的样子，不能改。
- 每个位置可以写 `x`、`y`（1 是一个封面的边长）、`scale`、`rotate`、`rotateX`、`rotateY`（角度）、`alpha`，以及 `pivotX`、`pivotY`（绕哪里转，0 到 1）。省略的和停着时一样。
- 只写一边时，另一边是它的镜像。两边不一样就都写，例如叠卡片时一张移走、一张在下面等着。
- `1` 的 `alpha` 不是 0 时，前后两首停下来也看得见，`flow` 就是这样。
- `top` 是叠在一起时谁在上面：`near` 是离中间近的，`previous` 是靠前的那首，`next` 是靠后的那首。
- `stiffness` 是弹簧的力度，40 到 2000，默认 380，越大越快；`damping` 是 0.3 到 2，默认 0.88。

拖动和切歌时脚本不用运行。应用按这张表画每一帧，屏幕刷新多快就画多快；松手时接着手指的速度走，歌在半路上换过来，封面也不会停一下或者闪一下。系统里关掉了动画时直接到位。

## 13. 界面文字和主题色

权限：`ui.text`，高风险，安装时不会替用户勾选。

```js
neri.ui.text('zh', { home_greeting_evening: '晚上好呀' })
neri.ui.text('*', { home_greeting_evening: 'Good evening' })
```

第一个参数是语言：`zh`、`zh-TW` 这样的标签，或者表示所有语言的 `*`。越具体的越优先。没有写到的语言先用 `*`，再用 `en`。

第二个参数的键是文字资源的名字，可以在 [`modules/common/src/main/res/values`](../../modules/common/src/main/res/values) 里查到。规则：

- 占位符必须和原文一致。原文是 `共 %1$d 首`，替换后的文字里也必须正好有一个 `%1$d`，否则这一条不生效。
- 最多 500 个字符。
- `mod_` 和 `mcp_` 开头的不能改，它们用在模组管理、授权、登录和 AI 连接的页面。

### 主题色

权限：`ui.theme`。能力名：`ui.theme`。

```js
neri.ui.theme('#2E7D6B')                                   // 整个应用的配色都由它算出来
neri.ui.theme({ color: '#2E7D6B', followCover: true })     // 用户开了封面取色时，播放中仍然用封面的颜色
neri.ui.theme(null)                                        // 恢复用户自己选的
```

只给一个颜色就够，浅色和深色主题下的深浅由应用算。停用模组或关掉这项权限，用户原来的颜色马上回来。

## 14. 按日期生效的外观

能力名：`ui.schedule`。权限按用到的内容算：图标要 `ui.icon`，文字要 `ui.text`，以此类推。

```js
neri.ui.schedule([
  {
    dates: ['12-25', ['2027-02-05', '2027-02-13']],
    icons: { 'home.title': treeIcon },
    texts: { '*': { home_greeting_evening: 'Merry Christmas' }, zh: { home_greeting_evening: '圣诞快乐' } },
    effects: { snow: { slot: 'player.backdrop', shader } },
    background: { colors: ['#0B3D2E', '#8C1C13'] },
    theme: '#B23A3A',
  },
])
```

`'12-25'` 每年都算，`'2027-02-06'` 只算那一年，两个日期组成的数组是一段时间，首尾都算，可以跨年（`['12-31', '01-01']`）。农历节日每年的日期不同，把未来若干年的日期算好写进去。

为什么不自己用 `Date` 判断？因为脚本平时是不运行的。写进 `schedule` 以后由应用按当天日期挑选，到了那天自动换上、过后自动换回，一次都不用启动脚本。

当天生效的内容盖在这个模组平时的外观上面。再次调用会整个替换之前的安排，传空数组就是取消。应用自带的 [neri.festival.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/assets/mod/bundled/neri.festival.js) 是一个完整的例子。

## 15. 加密、编码与压缩

不需要权限，都是同步函数，由应用用原生代码计算。

```js
neri.crypto.md5('abc')                                   // 十六进制字符串，另有 sha1、sha256、sha512
neri.crypto.hmacSha256(key, data)
neri.crypto.hmac('sha1', key, data)                      // md5、sha1、sha256、sha512
neri.crypto.aesEncrypt('aes-128-cbc', data, key, iv)     // 返回 Uint8Array，另有 aesDecrypt。cbc、ecb、ctr、gcm
neri.crypto.rsaEncrypt(publicKey, data, 'oaep')          // 公钥可以是整段 PEM。默认 pkcs1，另有 oaep、none
neri.crypto.randomBytes(16)
neri.bytes.from('aGk=', 'base64')                        // 字符串转 Uint8Array
neri.bytes.toString(bytes, 'hex')                        // utf8、hex、base64、latin1
neri.zlib.inflate(bytes)                                 // 另有 deflate
```

字符串参数按 UTF-8 处理。`gcm` 的 16 字节校验值接在密文后面，和浏览器的 WebCrypto 一样。

处理网址和表单可以直接用标准的 `URL`、`URLSearchParams`、`TextEncoder`、`TextDecoder`、`atob` 和 `btoa`。

## 16. 调试

**在手机上改。** 模组详情页的 **源码** 可以直接编辑，有补全、检查和试运行，见[编辑器的说明](./editor.md)。点 **保存** 立即运行新的代码。运行出错时，编辑页顶部会显示原因，点一下跳到出错的那一行。新要的权限和主机会重新请用户确认，其他情况不用。

**看日志。** 详情页的 **日志** 里有 `console.log`、`console.warn`、`console.error` 的内容，以及没有捕获的错误和行号。保留最近 300 行，每行最多 4096 个字符，应用退出后清空。

**看执行轨迹。** 详情页的 **执行轨迹** 由应用来记，不用写代码：你的模组什么时候被叫去做了什么，期间提出了哪些请求，连了哪个网站，用了哪项权限，花了多久，哪一次被拒绝、为什么。查“为什么慢”“为什么没反应”时先看它，多余的请求一眼就能看出来。接连发生的同一件事合并成一条，写着次数和平均用时。编辑器的 **日志** 面板里也能打开。

用户看到的是同一页，所以请只做 `@description` 里说过的事。里面没有内容、网址参数、表单和登录信息，也没有脚本报错的原文，只有第几行。脚本读不到也改不了它。

**在电脑上写。** 把 [neri-mod.d.ts](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/assets/mod/neri-mod.d.ts) 和下面这个 `jsconfig.json` 放在模组的文件夹里，VS Code 就会给出补全和类型检查。检查、打包和传到手机用 [pack.py](./packages.md#7-在电脑上写)：

```json
{ "compilerOptions": { "checkJs": true, "strict": false, "lib": ["ES2023"], "module": "esnext", "moduleResolution": "bundler", "types": [] }, "include": ["**/*.js", "neri-mod.d.ts"] }
```

**权限没给时怎么办。** 用户点了菜单或按钮时应用会先[问他一次](#请用户打开权限或选项)。他拒绝，或者没有人在等时，对应的调用会抛出错误，`error.code` 是 `denied:` 加上权限名。

**别的错误怎么认。** 看 `error.code`，不要比对错误的文字，文字以后可能会变：

| `error.code` | 什么时候 |
|---|---|
| `denied:权限名` | 这项权限关着，包括刚刚问过、用户没有打开 |
| `signed-out:平台标识` | 用 `neri.platform` 读写歌单、搜索或找同一首歌，而用户没有登录那个平台 |
| `declined` | 应用问过用户，用户没有同意：从平台账号里移出歌曲、取消喜欢、删除歌单、下载歌曲或删除下载 |
| `account-expired` | 你自己平台的登录失效了，而且续不上 |
| `account-renewed` | `create`、`add`、`comment` 这些写进账号的函数途中续过期，没有重做，请用户再试一次 |
| `aborted` | 请求被取消了 |

菜单和按钮里不处理这些错误也没关系，应用会告诉用户原因。

```js
try {
  await neri.ui.toast('你好')
} catch (error) {
  if (error.code !== 'denied:ui.toast') throw error
}
```

## 17. 限制一览

| 项目 | 限制 |
|---|---|
| 脚本大小 | 200 万个字符 |
| 由几个文件组成的模组 | 512 个文件，解开以后一共 32 MB，见[包的限制](./packages.md#9-限制) |
| 内存 | 每个模组 48 MB |
| 一次交给应用的内容 | 处理函数的返回值和接口的参数，写成 JSON 以后 8 MB。超过时只有这一次调用失败 |
| 单次同步执行 | 启动时 8 秒，之后每次回调 4 秒 |
| 一次调用 | 20 秒，菜单、按钮、接手的手势和定时任务 5 分钟；钩子见[第 8 节](#8-钩子在应用做事之前插一手)的表 |
| 闲置多久关闭 | 2 分钟；订阅了事件的、优先使用的洛雪脚本 10 分钟。它的歌正在放或者马上要放时不关 |
| 自动停用 | 10 分钟内 3 次超时、占满内存或让脚本进程崩溃；让应用崩溃的，下次打开时停用 |
| 联网 | 同时 32 个；请求 2 MB；响应 8 MB；跳转 5 次；超时最长 60 秒 |
| 开放的端口 | 每个模组 1 个；同时 12 个连接；请求 2 MB；回答 5 MB、20 秒内；详见[开放端口](./server.md#限制) |
| 保存的数据 | 1 MB |
| 设置项 | 64 个 |
| 音质档位 | 16 档；名字 40 个字符，小字 80 个 |
| 放不了时的提示 | 300 个字符，按钮 40 个 |
| 一页歌曲或歌单 | 1000 条 |
| 探索页分区 | 20 个 |
| 歌名、歌手等文字 | 512 个字符 |
| 动效 | 播放页最多 3 层，封面 1 个 |
| 封面的过渡 | 16 个位置，同时只有一套生效 |
| 图标 | 每个最多 64 层 |
| 正在播放的声音 | 每秒最多 30 帧，128 段频谱，256 个波形点，见[跟着声音动起来](./audio-live.md) |
| 提示 | 200 个字符 |
| 弹窗 | 500 个选项，或者 20 个字段 |
| 请求权限的原因 | 120 个字符 |
| 震动 | 一次 16 下、震 1 秒，连同停顿 2 秒；10 秒里震 3 秒 |
| 音量 | 调高一次最多十分之一，每秒 1 次；一共每秒 10 次 |
| 一次交给应用的歌 | 5000 首 |
| 内置平台的账号 | 一次找 200 首；一次添加或移出 1000 首；歌单名 40 个字符；每个模组每小时查 6000 次、改 4000 次，见[怎样计算](#内置平台的账号) |
| 定时任务 | 10 件，间隔 0.5 到 720 小时 |
| 登录 | 账号名 80 个字符；`session` 65536 个字符；二维码内容 1000 字节，5 分钟内有效 |
| [声音处理](./audio-effects.md) | 每个模组 16 个环节，其中混响 2 个；所有模组一共 32 个 |
| 收听记录和下载的歌 | 一页 500 条；一次查 500 首；`neri.collect` 最多读 10 万条 |
| 每小时能读几次 | 收听记录 1200 次；`collections`、`tracks`、`songsOf`、`song` 和 `lyrics` 一共 600 次 |
| 下载和删除 | 一次下载 200 首，一次删除 500 首 |
| 复制和分享的文字 | 10 万个字符，`share.text` 是 4000 个 |
| `queue.ending` 接上的歌 | 200 首 |
| 日志 | 300 行，每行 4096 个字符 |
| 执行轨迹 | 最近 200 条，另外最多 60 条改动、拒绝、新网站和权限变化；写进磁盘的最多 100 条 |

几个模组改了同一处外观时，最后打开的那个生效。
