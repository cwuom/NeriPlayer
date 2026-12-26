[English](./native-platform_EN.md) | [中文](./native-platform.md)

# 做一个像自带平台一样的音乐平台

能搜歌、能放歌，一个音源就能用了。要让人用着用着忘了它是模组，还差很多小地方：放不了的歌说得清为什么，登录到期了用户察觉不到，点歌手能进歌手页，首页有它的推荐，在应用里点的红心回到平台上还在。

这篇教程把这些地方一个一个讲过来：每个方法出现在应用的哪里，为什么要这样写，出了问题应用会替你做什么、哪些要你自己做。最后有一张发布前的检查清单。

全部代码在 [native-platform.js](https://github.com/cwuom/NeriPlayer-Core/blob/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/native-platform.js)，可以对照着看，也可以在手机上 **设置 → 模组 → 新建模组** 里选 **完整的音乐平台** 当作起点。例子里的服务器是虚构的，换成你自己的才能放歌。每个字段的完整说明在[开发手册第 6 节](./guide.md#6-音源)。

- [先记住三件事](#先记住三件事)
- [哪个方法出现在哪里](#哪个方法出现在哪里)
- [按什么顺序写](#按什么顺序写)
- [把所有请求放进一个函数](#把所有请求放进一个函数)
- [一首歌要带上什么](#一首歌要带上什么)
- [试听、会员、地区和次数](#试听会员地区和次数)
- [自己的音质](#自己的音质)
- [怎样做得可靠](#怎样做得可靠)
- [账号](#账号)
- [探索、首页、专辑和歌手](#探索首页专辑和歌手)
- [喜欢、收藏、评论、链接和漫游](#喜欢收藏评论链接和漫游)
- [什么时候说话](#什么时候说话)
- [怎样试](#怎样试)
- [发布前的检查清单](#发布前的检查清单)

## 先记住三件事

**应用不猜，由你说。** 应用不知道什么是会员，也不知道一首歌为什么放不了。它只会照你说的去做：显示你写的那句话，画出你给的按钮，按你的意思再试一次或者停下。所以你说得越清楚，用起来就越像自带的。

**写了哪个方法，就多出哪个功能。** 没写的不会出现，也不会有点了没反应的按钮。平台没有评论就不要写 `comments`，不用写一个空的来占位。

**应用的事交给应用。** 翻页、缓存、下载、播放队列、动画、断网时停下来等，应用都已经做好了，和自带平台用的是同一套。你只要把内容和原因如实交出来。自己在脚本里再做一遍，多半会和应用做的打架，例如自己重试三次，应用又重试五次，一首放不了的歌要等上一分钟。

## 哪个方法出现在哪里

| 你写的 | 用户在哪里看到 | 没有写时 |
|---|---|---|
| `name`、`icon` | 探索页和媒体库的标签、歌曲旁边的来源标记、账号卡片 | `name` 必须写，`icon` 用应用自带的模组图标 |
| `search`、`searchKinds` | 探索页的搜索结果，上方可以切换的种类 | 搜不了，只有歌这一种 |
| `suggest` | 搜索框下面的词，没输入时是热门搜索 | 没有提示 |
| `explore`、`tags`、`exploreMore` | 探索页里你的那个标签、上方的分类、点开分区以后的完整列表 | 标签里只能搜索，分类和“更多”不出现 |
| `home` | 应用的首页，能移动和隐藏 | 首页没有你的内容 |
| `playlist`、`album` | 点开歌单和专辑，歌曲菜单里的“查看专辑” | 打不开 |
| `artist`、`artistItems` | 歌手页，歌曲菜单和播放页里的“查看歌手” | 歌手的名字点不开 |
| `url` | 播放、准备下一首、下载、投屏 | 放不了 |
| `qualities` | 音质设置、播放页的音质面板 | 用应用的四个通用档位 |
| `lyric` | 播放页的歌词，下载时一起存下来 | 没有歌词 |
| `login`、`neri.account` | 设置 → 第三方平台登录，以及需要登录时弹出的窗口 | 不能登录 |
| `playlists`、`savedAlbums`、`savedArtists`、`radio` 其中一个 | 媒体库里你的那个标签 | 媒体库里没有你的内容 |
| `create`、`add`、`remove`、`rename`、`delete` | 新建歌单的按钮、“添加到歌单”里这个音源的一组、歌单的菜单和多选 | 歌单只能看 |
| `like`、`liked`、`save` | 红心，歌单、专辑和歌手页的收藏按钮 | 只收藏在应用里，不告诉平台 |
| `comments`、`comment`、`likeComment` | 播放页的评论 | 没有评论，或者只能看 |
| `link`、`linkHosts`、`open` | 分享菜单，粘贴到搜索框里的链接 | 分享的只有歌名，链接认不出来 |
| `similar`、`radio` | 播放页菜单里的相似歌曲，媒体库里的漫游，`neri.player.startRadio` | 没有这两项 |
| `played` | 账号卡片上“上报播放记录”的开关 | 没有这个开关 |

## 按什么顺序写

一口气写完全部方法，出了错很难知道是哪一处。照下面的顺序来，每写完一步都能装上试：

1. `search`、`url`、`lyric`。这三个写好，已经是一个能用的音源了。
2. `api()` 里的错误分类，见[把所有请求放进一个函数](#把所有请求放进一个函数)。后面的方法都靠它，越早写越省事。
3. `login`、`refresh`、`playlists`、`playlist`。
4. 放不了时的原因、试听、音质。
5. `explore`、`home`、`album`、`artist`。
6. `like`、`save`、改歌单。这些会改用户账号里的东西，前面的都稳定了再写。
7. 评论、链接、漫游、上报。

## 把所有请求放进一个函数

例子里只有一个地方会发请求，就是 `api()`。各个方法只管内容，出错时怎么办全在这里决定。这是整个文件里最值得照抄的一段：

```js
async function api(path, { query = {}, body, signedIn = true } = {}) {
  const session = signedIn ? await neri.account.session().catch(() => null) : null
  const response = await neri.http.fetch(`${API}${path}?${new URLSearchParams(query)}`, {
    method: body ? 'POST' : 'GET',
    headers: session ? { Authorization: `Bearer ${session.token}` } : {},
    body,
    timeout: 10000,
  })
  if (response.status === 401) {
    if (!signedIn) throw new Error('账号或者密码不对')
    throw session ? neri.account.expired() : refuse('login')
  }
  if (response.status === 429) throw refuse('busy')
  if (response.status >= 500) throw Object.assign(new Error('服务器正忙，过一会儿再试'), { code: 'network' })
  if (!response.ok) throw new Error(`服务器返回 ${response.status}`)
  return response.json()
}
```

同样是“没拿到”，应用接下来做的事完全不同，所以要分开说：

| 服务器的回答 | 你抛出 | 应用接着做什么 |
|---|---|---|
| 没连上、超时 | 不用管，`neri.http.fetch` 自己会抛 | 自己再试几次。没有网就停下来等，不会一首接一首地跳过去 |
| 5xx | 带着 `code: 'network'` 的错误 | 和没连上一样 |
| 401，已经登录 | `neri.account.expired()` | 续期，再把这个方法从头做一遍 |
| 401，没有登录 | `neri.source.refused({ reason: 'login', … })` | 请用户登录，按钮由应用配上 |
| 429 | `neri.source.refused({ reason: 'limit', … })` | 显示你写的话，不再追着要，免得限制越来越久 |
| 会员、地区、下架 | `neri.source.refused({ … })` | 显示你写的话和按钮，不重试 |
| 其他 4xx | 普通的 `Error` | 当作说不清的错误，再试一次，然后显示你写的那句话 |

有三处容易写错：

- **401 不一定是过期。** 登录时密码写错，很多服务器也回答 401。这时抛出 `expired()`，应用会去续一个不存在的登录，用户看到的是“登录已失效”，而不是“密码不对”。例子里用 `signedIn: false` 把登录请求分开了。
- **有的平台永远回答 200**，错误写在内容里，例如 `{ "code": 301 }`。把上面对 `response.status` 的判断换成对 `code` 的判断，其他都一样。
- **超时要写得比应用短。** 应用给一个方法 20 秒。一次请求等上 15 秒，中间再续一次期，就来不及了。写 10 秒左右比较合适。

## 一首歌要带上什么

```js
const toSong = (song) => ({
  id: String(song.id),
  title: song.title,
  artists: song.artists.map(({ id, name }) => ({ id: String(id), name })),
  album: song.album && { id: String(song.album.id), title: song.album.title },
  coverUrl: song.cover,
  durationMs: song.seconds * 1000,
  badges: [song.need === 'plan' && '会员', song.master && { text: '母带', tone: 'tertiary' }].filter(Boolean),
  disabled: song.need === 'gone' ? '这首歌已经下架了' : undefined,
})
```

| 字段 | 为什么要认真写 |
|---|---|
| `id` | 会存进用户的歌单，几年以后原样传回来。用平台里永远不变的编号，不要用列表里的序号，也不要用会过期的地址 |
| `artists`、`album` | 带上 `id`，歌手的名字才点得开。只有名字时写 `artist: '甲、乙'` 也可以，就是进不了歌手页 |
| `durationMs` | 写真正的长度。试听的歌也写整首的长度，不要写片段的 |
| `coverUrl` | 图片的主机也要写进 `@permission network`，漏了的话只有封面不显示，很容易以为是图片坏了 |
| `badges` | 最多 3 个，写什么由你定。只放会影响用户决定的，例如“会员”“购买”。每首歌都有的标签等于没有 |
| `disabled` | 已经确定放不了的才写。它会变灰，点了说出原因，也不进播放队列，省得播到它时才停下来 |

`disabled` 和 `badges` 的区别：能不能放只有要地址时才知道的，用 `badges` 提醒就好，不要写 `disabled`。用户可能刚买了会员，列表却是十分钟以前的。

## 试听、会员、地区和次数

这是最容易让人觉得“这是个插件”的地方。用户点了一首歌，它放了三十秒就停了，或者跳到了下一首，什么也没说。应用没法替你说，因为只有你知道服务器为什么这样回答。

先把服务器说的话翻译成几种情况，写在一起。以后要改一句话，只改这里：

```js
const PLANS = { title: '了解会员', url: 'https://www.example.com/plans' }
const REASONS = {
  login: { reason: 'login', message: '登录以后才能听' },
  level: { reason: 'member', message: '这一档音质要开通会员', action: PLANS, tryLower: true },
  plan: { reason: 'member', message: '这首歌要开通会员', action: PLANS },
  buy: { reason: 'purchase', message: '这张专辑要单独购买', action: { title: '看看专辑', url: 'https://www.example.com/store' } },
  region: { reason: 'region', message: '你所在的地区还没有上线这首歌' },
  gone: { reason: 'unavailable', message: '这首歌已经下架了' },
  busy: { reason: 'limit', message: '请求太频繁了，过一会儿再试' },
}
const refuse = (need) => neri.source.refused(REASONS[need] ?? { message: '这首歌暂时放不了' })
```

`?? { message: … }` 那一句不能省。服务器以后多出一种你没见过的情况时，用户看到的是一句话，而不是一个空白的弹窗。

### 该怎么回答

拿到服务器的回答以后，从上往下看，第一条对得上的就是：

| 服务器的意思 | 你应该 | 写法 |
|---|---|---|
| 给了整首歌 | 直接放 | `return { url, quality }` |
| 只给了一段 | 放这一段，说明这不是整首 | `return { url, preview, notice }` |
| 这一档要会员，低一档能放 | 拒绝，让应用往下试 | `refused({ …, tryLower: true })` |
| 整首都要会员，也没有片段 | 拒绝，给一个去看看的按钮 | `refused({ reason: 'member', message, action })` |
| 要单独买 | 拒绝，按钮打开那张专辑的页面 | `refused({ reason: 'purchase', message, action })` |
| 没有登录 | 拒绝，不用写按钮 | `refused({ reason: 'login', message })` |
| 登录过期了 | 不要说给用户听 | `throw neri.account.expired()` |
| 地区不能放、已经下架 | 拒绝，不给按钮，因为用户什么也做不了 | `refused({ reason: 'region', message })` |
| 太频繁、今天的次数用完了 | 拒绝，说清楚什么时候能再听 | `refused({ reason: 'limit', message })` |
| 服务器出错了 | 当作网络问题 | 带着 `code: 'network'` 的错误 |

`reason` 是写给程序看的一个词。应用只认得 `login`，其他的照样会交给别的模组和播放事件，请用表里这几个常见的。`message` 才是给用户看的，照原样显示。

### 只有一段试听

一首 200 秒的歌，服务器给了从 60 秒到 90 秒的一段，并且说缺的是会员：

```js
return {
  url: file.url,
  quality: file.level,
  preview: { startMs: 60000, endMs: 90000 },
  notice: { text: '正在试听，这首歌要开通会员', action: PLANS },
}
```

写了 `preview` 以后，应用会做四件事：放起来时显示 `notice`；把这一段单独存，以后能听整首了，不会接着放出旧的一段；下载时不会把片段当成整首歌存下来；用户装了决定怎么播放的模组时，那个模组知道这是试听，可以跳过它。不写 `preview`，这四件都做不到，用户会得到一个 30 秒的“下载好的歌”。

不知道是歌里的哪一段就写 `preview: true`。写反了比不写更糟：把整首标成试听，用户就下载不了它。

### 按钮只放用户真的用得上的

`action` 有三种，选一种：打开网页的 `{ title, url }`，打开自己页面的 `{ title, page, params }`，登录的 `{ title, login: true }`。打开网页前，应用会先让用户看到网址。

没有事情可做时不要放按钮。“你所在的地区还没有上线这首歌”后面跟一个“知道了”，只是让人多点一次。也不要每首歌都推销会员，一句话说清楚就够了。

如果平台说这个用户不能听，就如实告诉他。教程和例子里都没有绕开付费的办法，也请不要写这样的模组。

## 自己的音质

应用有四个通用的档位：`standard`、`high`、`lossless`、`hires`。平台的档位对得上就直接写名字，用户看到的是应用自己的叫法，也已经翻译好了。对不上的才自己起名：

```js
qualities: [
  { id: 'compact', title: '省流量', 'title:en': 'Data saver', detail: '64 kbps Opus' },
  'standard', 'high', 'lossless',
  { id: 'master', title: '录音室母带', 'title:en': 'Studio master', detail: '192 kHz / 24 bit', like: 'hires' },
],
```

从低到高排，应用往下试的时候照的就是这个顺序。

`like` 说的是“它相当于通用的哪一档”。用户多半没有专门为你的平台选过音质，这时应用看的是全局的设置：设置是 `hires`，就挑 `like: 'hires'` 的母带。没写 `like` 的，应用当它和下面那一档差不多。上面的 `compact` 排在最低，也没有写 `like`，所以只有用户自己选了，或者上面几档都不行、一路试到最低时才会用到。

`id` 会存进用户的设置，发布以后不要再改。想换名字就改 `title`。

`url` 的回答里有两项和音质有关：

- `quality` 是实际给出的那一档。用户要母带，服务器只有无损，就写 `lossless`，播放页会如实显示。写成用户想要的那一档，看着好看，却是在骗人。
- `available` 是这首歌有哪几档。写了以后，音质面板只列这几个，用户不会点到一个放不了的。

### 低一档能放就让应用自己试

`tryLower: true` 的意思是：这一档不行，但是低一档值得问。应用会马上带着低一档的 `id` 再来要，连第一次在内最多问 5 档，过了 20 秒也不再往下问。没有写 `qualities` 时应用不知道还有哪几档，就只问一次。都不行时，显示的是**第一次**的原因，因为那才是用户想要的那一档。

例子里有两处用到它。一处是母带要会员，一处和会员没有关系，是用户自己定的：

```js
if (network === 'cellular' && reason !== 'download' && file.bytes > LARGE_FILE && neri.settings.get('saveData')) {
  throw neri.source.refused({ reason: 'data', message: '这一档的文件太大，正在用移动网络', tryLower: true })
}
```

不要在脚本里自己循环着换档。应用换档的时候知道用户是不是已经切歌了，你不知道。

整首歌都放不了时不要写 `tryLower`，不然会白白多问四次，用户多等几秒，看到的还是同一句话。

## 怎样做得可靠

自带平台用着放心，靠的是出了岔子以后有人收拾。应用对模组做的是同样的事，前提是你把情况说清楚：

| 出了什么事 | 应用做什么 | 你要做什么 |
|---|---|---|
| 登录凭证快到期 | 下一次用到之前先续 | 写 `refresh` 和 `refreshHours`，比实际的有效期短一些 |
| 凭证已经失效 | 续期，把刚才的方法再做一遍，几个请求一起失效也只续一次 | 抛出 `neri.account.expired()` |
| 续期时断网了 | 留着旧的凭证，过一会儿再续 | 在 `refresh` 里抛出错误，不要返回 `null` |
| 平台不认这个账号了 | 标成登录已失效，请用户重新登录 | 在 `refresh` 里返回 `null` |
| 没连上，服务器出错 | 播放时自己再试几次，没有网就停下来等 | 让错误带着 `code: 'network'`，不要自己重试 |
| 播放地址到期 | 到时间之前要一个新的，从原来的地方接着放 | 写 `expiresInMs` |
| 地址被拒绝 | 先试 `urls` 里备用的，再带着 `rejected` 来要一次 | 换一台服务器给，不要把同一个再给一遍 |
| 下载断在中间 | 从断的地方接着下 | 写 `fileId` 或者 `md5`，应用才知道新地址是不是同一个文件 |
| 这一档音质没有 | 往下试 | 拒绝时写 `tryLower: true` |
| 你很久没有回答 | 20 秒以后当作失败 | 给请求写上 `timeout` |
| 十分钟里三次不回答或者占满内存 | 停用这个模组，日志里写明原因 | 不要写停不下来的循环，不要把整个曲库读进变量 |

### 一次续期从头到尾

小明昨天晚上登录，今天早上打开应用点了一首歌。凭证的有效期是 24 小时，`refreshHours` 是 20。

1. 应用要调用 `url`，发现离登录已经过了 21 小时，先调用 `refresh`，把新的 `session` 加密存好。
2. `url` 里的 `neri.account.session()` 拿到的已经是新的，歌正常放出来。小明什么都没看到。
3. 下午他在别的设备上退出了所有登录，凭证提前作废。`url` 收到 401，抛出 `neri.account.expired()`。
4. 应用再调用 `refresh`。服务器也不认续期用的凭证，回答 401，`refresh` 返回 `null`。
5. 应用把账号标成登录已失效。播放页说要登录，旁边是登录按钮；媒体库里也是同样的提示。

第 4 步如果是断网，`refresh` 抛出的是错误，账号留着，这一次放不了，过一会儿会再续。把这两种情况弄反，地铁里没有信号的时候，用户就被退出登录了。

### 会改东西的方法不会重做

`create`、`add`、`remove`、`rename`、`delete`、`comment` 和 `played` 途中遇到过期，应用只续期，不重做，请用户再点一次。因为应用不知道断开之前有没有写进去，重做可能会建出两个一样的歌单，发出两条一样的评论。

`like` 和 `save` 会重做，所以它们要写成“做两遍和做一遍一样”。告诉服务器“这首歌现在是喜欢的”，不要写“切换一下喜欢”。

### 要新地址时换一台服务器

```js
async url(song, quality, { rejected }) {
  const query = { level: quality }
  if (rejected) query.avoid = new URL(rejected.url).host
```

只把主机名交回去，不要把整个地址发给服务器，里面常常带着签名。你的服务器没有这样的参数也没关系，自己从几个地址里挑一个主机不同的就行。

### 每一次为什么来要

`url` 的第三个参数里有 `reason`。多数平台不用看它，下面几种情况用得上：

| `reason` | 用户在做什么 | 可以怎样用 |
|---|---|---|
| `play` | 点了歌，正等着 | 用最快的办法给出地址 |
| `next` | 还在听上一首 | 可以慢一点。按次数计费的接口不要算作一次播放 |
| `refresh` | 正在听，地址到期或者被拒绝了 | 给同一首歌的新地址，音质不要变 |
| `download` | 想存下来 | 给整个文件，不要给 `.m3u8`。音质可以和播放时不一样 |
| `cast` | 投到音箱或电视 | 也要整个文件，只有 `.m3u8` 的歌投不了 |

## 账号

`session` 里放换来的凭证，由应用加密保存。不要为了自动登录把密码也存进去，写 `refresh` 才是正确的做法。

除了表单，还可以扫码登录、在网页上登录，三种能同时写。有扫码的尽量写上：不用输入密码，用户最放心，你也不用处理验证码。写法见[开发手册第 6 节](./guide.md#6-音源)。

登录和续期的返回值里可以带上账号卡片的内容，和自带平台的卡片一样：

```js
const toCard = (user) => ({
  avatarUrl: user.photo,
  detail: `${user.followers} 位粉丝`,
  badge: user.plan?.name ?? null,
  expiresAt: user.plan?.until ?? null,
})
```

`badge` 是名字旁边的小标记，写什么由你定。写上 `expiresAt`，到期以后应用自己把它拿掉，不会一直显示一个过期的会员。毫秒和 `2027-01-02T00:00:00Z` 这样的日期都可以。用户在别处续了会员以后，用 `neri.account.update()` 换成新的。例子里在每次打开媒体库时顺便更新，不用另外发请求。

`playlists` 在没有登录时返回空的列表，不要抛出错误。需要登录这件事，应用看得出来，会显示登录的按钮。

## 探索、首页、专辑和歌手

**分区的 `id` 定了就不要改。** 首页的分区用户可以移动和隐藏，应用靠 `id` 记住。今天叫 `daily`，明天叫 `daily-1224`，用户昨天藏起来的又会冒出来。

选了分类以后往下翻是例外：每一页的分区要用不同的 `id`，例如带上页码。和前面一样的会当成重复的去掉，应用以为没有新内容了，就不再往下要。

**首页不是你的页面。** `home()` 会在用户没有打算用你的平台时被调用：打开应用、下拉刷新。所以没有登录时返回能公开看的内容，或者返回空数组，不要请用户登录，不要弹窗，也不要抛出错误。放两三个分区就够了，别的平台也要用这个页面。

**`more: true` 要和 `exploreMore` 一起写。** 应用用分区的 `id` 来问下一页，没有 `id` 的分区点不开。

**列表里不用给全。** 专辑和歌单在列表里只要有编号、名字和封面。点开以后，`album()` 和 `playlist()` 可以在第一页把介绍、日期、歌曲数量一起带回来。日期和数量补到页面顶部，介绍放在菜单的“详情”里。从链接打开时只有一个编号，全靠这一步：

```js
album: async (id, page) => {
  const result = await api(`/albums/${encode(id)}`, { query: { page } })
  return { ...toAlbum(result), ...toPage(result, 'songs') }
},
```

歌手页的 `tabs` 默认是歌曲和专辑。多写一个 `{ id: 'similar', title: '相似歌手', type: 'artists' }`，就多一个标签，内容由 `artistItems(id, 'similar', page)` 给出。`facts` 是名字下面的几句短话，例如“120 万粉丝”，数字先换算好，不要给一长串。

`hasMore` 写错是最常见的毛病。永远是 `true`，列表底部就一直在转；永远是 `false`，用户只看得到第一页。服务器不告诉你有没有下一页时，用 `items.length === 每页数量` 来判断。

## 喜欢、收藏、评论、链接和漫游

**喜欢。** 写了 `like` 和 `liked`，账号卡片上会多一个同步的开关，默认关着，由用户决定。打开以后，在应用里点红心会告诉平台，在平台上点的也会进应用。`liked` 收到一批歌，要按收到的顺序一首一首回答，数量不能变：

```js
async liked(songs) {
  const result = await api('/me/likes/check', { body: { songs: songs.map((song) => song.id) } })
  const known = new Set(result.liked.map(String))
  return songs.map((song) => known.has(song.id))
},
```

服务器给的编号常常是数字，应用里的是文字，`has(123)` 找不到 `'123'`。先用 `String` 换成一样的再比。

**收藏。** 歌单、专辑和歌手不写 `save` 也能收藏，只是留在应用里。写了 `save`，平台那边也会跟着变。

**评论。** 没有写 `comment` 就没有输入框，只能看也很好。发出去以后要审核的，请告诉用户，不然他会以为没有发成，再发一遍。

**链接。** `link` 给出网址，分享出去的人点开就能看到这首歌。`linkHosts` 写上你的网站，用户把链接粘贴到搜索框，应用就会来问 `open`。认不出来的返回 `null`，应用会接着问别的模组。你只看得到自己网站的链接。

**漫游。** `radio` 每次给出一批，例如 20 首，应用快放完时再来要。`recent` 是刚放过的，不要再给。没有单独的漫游接口时，只写 `similar` 也行，应用会用它接着放。写了 `login` 的音源，用户登录以后才看得到这两项。在自己的页面里放入口时用 `neri.player.startRadio()`，补歌、去重和停止都由应用来管，不要自己往队列里一批一批地加。

## 自己画媒体库和探索页

平常不用画。应用按你给的歌单、专辑和分区排好了，边距和本地歌单一样，换主题、平板和离线都已经考虑到。平台有自己的东西要放，例如“每日推荐”的大图、会员卡片、几个入口，再换成自己的[页面](./pages.md)：

```js
neri.ui.page({ id: 'mine', title: '媒体库', load: loadLibrary })
neri.ui.tab({ place: 'library', page: 'mine', source: true })
```

`source: true` 让页面留在音源的那个标签里。`playlists`、`create`、`add` 这些照样要写在 `neri.source` 里，“添加到歌单”里你这个音源的那一组靠的是它们。没有登录时，应用会在页面上方显示登录的提示，页面里不用再写一遍。

## 什么时候说话

应用底部的提示用 `neri.ui.snackbar`，要有权限 `ui.toast`。和应用自己的提示是同一种，可以带一个按钮：

```js
neri.ui.snackbar({
  text: '评论已经提交，审核以后别人才能看到',
  icon: 'Info',
  action: { title: '看看规则', url: 'https://www.example.com/rules' },
  duration: 'long',
}).catch((error) => console.warn(error))
```

不用 `await` 它。它要等到消失才有结果，等着它，发评论的按钮就一直转。

按钮带 `url` 时，模组还要有权限 `ui.share`。没有的话点了什么也不会发生，只在日志里留下一行。`refused` 和 `notice` 里的按钮不用，那是应用自己打开的。

判断要不要说，问自己一句：不说的话，用户会不会做错事？

| 情况 | 要不要说 |
|---|---|
| 评论要审核才能看到 | 要。不说他会再发一遍 |
| 正在放试听 | 不用你说。写在 `notice` 里，应用会在合适的时候显示 |
| 放不了 | 不用你说。写在 `refused` 的 `message` 里 |
| 收藏成功 | 不用。红心已经变了 |
| 续期成功 | 不用。用户本来就没有察觉到过期 |
| 装上模组、更新了新版本 | 不用。没有人问 |

需要用户选择或者填写时用 `neri.ui.dialog`，要权限 `ui.dialog`，而且只能在用户点了什么以后弹出来。

## 怎样试

写的时候，在编辑器里点 **试运行** 就能单独调用一个方法，看到它返回了什么、用了多久。装上以后，模组详情页里有两样东西最有用：**日志** 里是 `console.log` 的内容和没有捕获的错误，**执行轨迹** 里是应用什么时候叫了哪个方法、它发了哪些请求、续了几次期。

平常用不会碰到的情况，要自己造出来。最省事的办法是在 `api()` 里临时加一行，例如 `if (path.includes('/file')) throw refuse('plan')`，看完再删掉。至少试一遍这些：

| 怎样造出来 | 应该看到 |
|---|---|
| 退出登录，点一首要登录的歌 | 说要登录，按钮打开登录窗口，登录以后能放 |
| 把 `session` 里的凭证改坏，再放歌 | 慢了一点，照常放出来，没有任何提示 |
| `refresh` 返回 `null` | 账号标成登录已失效，媒体库里有登录按钮 |
| `url` 返回一段试听 | 放起来时有说明，下载时说只有试听 |
| 只有最高的一档拒绝，并且写了 `tryLower` | 自动放低一档，播放页显示的是实际的档位 |
| 打开飞行模式再放歌 | 停下来等，恢复网络以后接着放 |
| `expiresInMs` 写成 60000，放一首歌，暂停两分钟再继续 | 从原来的地方接着放 |
| 在首页把你的分区藏起来，重新打开应用 | 还是藏着的 |
| 不登录，打开应用的首页 | 没有报错，也没有弹窗 |
| 在搜索框里粘贴你网站的链接 | 打开那首歌、那张专辑或那个歌手 |

有编程经验的话，可以在电脑上起一个假的服务器，照着例子旁边写的格式回答。这个例子自己的测试 [NativePlatformExampleTest.kt](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/examples/NativePlatformExampleTest.kt) 就是这样做的，每一种回答都在里面。

## 发布前的检查清单

**放歌**

- [ ] 每一种放不了的情况都说得清原因，没见过的情况也有一句话
- [ ] 试听写了 `preview`，整首歌没有写
- [ ] `quality` 写的是实际给出的档位
- [ ] 只有低一档真的可能放时才写 `tryLower`
- [ ] 地址会过期的写了 `expiresInMs`，看到 `rejected` 会换一个地址

**可靠**

- [ ] 登录过期抛出的是 `neri.account.expired()`，登录时密码不对不是
- [ ] `refresh` 只在平台明确不认时返回 `null`，断网时抛出错误
- [ ] 每个请求都有 `timeout`，没有自己写的重试
- [ ] 5xx 带着 `code: 'network'`

**内容**

- [ ] 歌曲、歌单、专辑和歌手的 `id` 都是不会变的编号，并且是文字
- [ ] 分区的 `id` 和音质的 `id` 以后不会改
- [ ] 每个列表的最后一页 `hasMore` 是 `false`
- [ ] 没有登录时，`home` 和 `playlists` 不报错也不弹窗
- [ ] 封面和音频的主机都写进了 `@permission network`

**账号和隐私**

- [ ] `session` 里没有密码，日志里没有凭证，发给服务器的 `rejected` 里没有签名
- [ ] `like` 和 `save` 做两遍和做一遍一样
- [ ] 别人的歌单写了 `editable: false`
- [ ] 只要了用得到的权限，见[安全说明](./security.md#发布前检查清单)

**文字**

- [ ] 每句话都说清楚发生了什么、用户能做什么，没有错误代码
- [ ] 没有事情可做时不放按钮，不需要知道的事不提示
- [ ] 名字、音质、分类和设置项写了 `title:en`，分区标题和提示照 `neri.app.language` 换语言
