[English](./packages_EN.md) | [中文](./packages.md)

# 由几个文件组成的模组

一个模组可以是一个 `.js` 文件，也可以是一个 ZIP 包，里面有几个互相引用的文件、图片、数据和翻译。两种都用同样的接口，装起来也一样。**推荐从包开始写**，单个 `.js` 留给只做一件小事的模组。

| 你要写的 | 用哪一种 | 为什么 |
|---|---|---|
| 在菜单里加一项、换个图标、改一句文字 | 一个 `.js` | 几十行就写完，发给别人也只是一段文字 |
| 音源、页面、着色器、有几种语言，或者会越写越长 | ZIP 包 | 找得到东西在哪里；改翻译和颜色不会碰坏代码；着色器和网页有自己的高亮和检查 |
| 要带图片或者一份数据 | ZIP 包 | 单个 `.js` 里放不了文件 |
| 洛雪音源脚本 | 一个 `.js` | 洛雪的脚本本来就是一个文件，照原样安装 |

先写成 `.js`、以后再拆开也可以，已经装好的用户不会丢掉设置和数据，见[第 6 节](#6-把一个文件拆成几个)。

- [1. 第一个包](#1-第一个包)
- [2. 文件放在哪里](#2-文件放在哪里)
- [3. 引用别的文件](#3-引用别的文件)
- [4. 文字和翻译](#4-文字和翻译)
- [5. 图片、数据和大文件](#5-图片数据和大文件)
- [6. 把一个文件拆成几个](#6-把一个文件拆成几个)
- [7. 在电脑上写](#7-在电脑上写)
- [8. 发布和更新](#8-发布和更新)
- [9. 限制](#9-限制)
- [10. 安全](#10-安全)
- [11. 出错时看这里](#11-出错时看这里)

## 1. 第一个包

在手机上打开 **设置 → 模组 → 新建模组**，除了洛雪脚本，每个起点建出来的都是一个包。想自己动手看清楚它是怎么拼起来的，在电脑上建一个文件夹 `hello`，里面放四个文件：

```
hello/
  mod.js
  lib/greeting.js
  i18n/zh.json
  i18n/en.json
```

`mod.js` 是入口，清单写在它开头，应用从这里开始运行。它只负责登记，具体的话交给别的文件去想：

```js
/**
 * @neri 1
 * @id com.example.hello-pack
 * @name %name%
 * @version 1.0.0
 * @description %description%
 * @permission ui.menu
 * @permission ui.toast
 */

import { greeting } from './lib/greeting.js'

neri.menu({
  id: 'hello',
  title: neri.t('menu'),
  onClick: (song) => neri.ui.toast(greeting(song)),
})
```

`lib/greeting.js` 做具体的事。写了 `export` 的，别的文件才能引用：

```js
const isMorning = () => new Date().getHours() < 12

export const greeting = (song) =>
  neri.t(isMorning() ? 'greeting.morning' : 'greeting.later', { title: song.title })
```

`i18n/zh.json` 是中文，`i18n/en.json` 是英文，键一样，内容各写各的：

```json
{
  "name": "打招呼",
  "description": "在歌曲菜单里打个招呼",
  "menu": "打个招呼",
  "greeting": { "morning": "早上好，正在听《{title}》", "later": "正在听《{title}》" }
}
```

把文件夹压缩成 ZIP：Windows 上右键选 **压缩为 ZIP 文件**，macOS 上右键选 **压缩**，或者用[打包脚本](#7-在电脑上写)，它会先替你检查一遍。然后传到手机，**从文件安装** 选中它。

## 2. 文件放在哪里

只有 `mod.js` 的名字和位置是固定的，`i18n` 是放翻译的地方，其余的文件夹随你怎么起名。起点和示例都按下面这样放，照着来，别人打开你的包就知道去哪里找：

| 路径 | 放什么 |
|---|---|
| `mod.js` | 必须有。清单和登记，最好一眼能看完 |
| `lib/` | 具体的活。按事情分，一个文件只做一件，例如 `lib/api.js` 只管发请求，`lib/songs.js` 只管把接口的数据变成歌曲 |
| `i18n/` | 翻译，每种语言一个 `.json` |
| `looks/` | 着色器 `.agsl` 和它用的颜色 |
| `data/` | 代码要用的数据，例如电台列表 |
| `assets/` | 图片、声音、字体 |
| `README.md` | 做什么用、哪个文件管什么。用户在应用里也能看到 |

外面多套一层文件夹没有关系。右键压缩文件夹、从 GitHub 下载源码，得到的都是 `hello/mod.js` 这样，应用会把最外面那一层去掉。

认识的文件有这些：

| 种类 | 扩展名 |
|---|---|
| 代码和文字，能用 `import` 引用 | `js` `json` `agsl` `glsl` `svg` `html` `css` `txt` |
| 图片 | `png` `jpg` `jpeg` `webp` `gif` `avif` |
| 声音和字体 | `mp3` `ogg` `opus` `m4a` `aac` `wav` `flac` `ttf` `otf` |
| 其他，用 `neri.assets` 读 | `md` `csv` `lrc` `xml` `bin` `dat` |

别的种类不会装进来，也不影响安装，日志里会写跳过了哪些。点开头的文件、`node_modules`、`package.json`、`jsconfig.json` 和 `.d.ts` 是给电脑上的工具用的，直接略过。

文件名区分大小写，但是不能有两个只差大小写的名字：在 Windows 和 macOS 上解压时，它们会互相覆盖。脚本的路径只用英文字母、数字、`_`、`.` 和 `-`，因为它们会出现在 `import` 和报错里。

## 3. 引用别的文件

用标准的 `import` 和 `export`。路径从写着这一行的文件算起，和网页、Node.js 里一样：

```js
// 在 lib/songs.js 里
import { getJson } from './api.js'          // 同一个文件夹
import { hosts } from '../data/hosts.js'    // 上一层
import { title } from '/lib/text.js'        // 从包的根目录算起
```

三条规则：

- **扩展名不能省。** 写 `./api` 会报错，并且告诉你是不是想写 `./api.js`。
- **只能引用包里的文件。** 包名（`import axios from 'axios'`）和网址都不行。要用别人写的库，先用 esbuild 之类的工具打包成一个文件，放进 `lib`。
- **`i18n` 里的文件不能引用**，它们用 [`neri.t`](#4-文字和翻译) 取。

`.js` 以外的文件引用进来，得到的是内容本身，用一个名字接住：

```js
import shader from './looks/wave.agsl'       // 一段文字
import page from './web/index.html'          // 一段文字
import stations from './data/stations.json'  // 解析好的对象或数组

neri.ui.effect('wave', { slot: 'player.overlay', shader })
```

着色器放进自己的 `.agsl` 文件以后，编译出错时会写明 `looks/wave.agsl` 的第几行，不用再去数它在字符串里排第几。

包里的每个 `.js` 都是一个模块，和单个脚本有几点不一样：

- 每个文件有自己的作用域。没有 `export` 的名字，别的文件看不到。
- 一律是严格模式：给没有声明过的变量赋值会报错，最外层的 `this` 是 `undefined`。
- 一个文件不管被引用几次，只运行一次，大家拿到的是同一份。所以可以把缓存放在 `lib/api.js` 的变量里。
- 最外层可以写 `await`，但要等的东西必须马上就有结果，例如 `await import('./lib/big.js')`。等网络会让模组装不上。

两个文件互相引用是允许的，只是最外层的代码不要用对方还没准备好的内容，放进函数里再用就没有问题。真的需要互相引用时，往往说明有一部分该拆成第三个文件。

不一定用得到的部分，可以用到时再载入：

```js
neri.menu({
  id: 'report',
  title: neri.t('menu.report'),
  async onClick() {
    const { buildReport } = await import('./lib/report.js')
    await neri.ui.dialog(buildReport())
  },
})
```

## 4. 文字和翻译

给用户看的文字放进 `i18n`，每种语言一个文件，文件名是语言的代号：`zh.json`、`en.json`、`ja.json`、`zh-TW.json`。

```json
{
  "name": "我的音源",
  "login": { "title": "登录", "failed": "登录失败：{reason}" }
}
```

代码里用点把层级连起来取，花括号里的名字换成你给的值：

```js
neri.t('login.title')                        // 登录
neri.t('login.failed', { reason: '密码不对' })  // 登录失败：密码不对
```

清单里的 `@name`、`@description` 和设置项里的文字，写成 `%键%` 就从同一个地方取：

```js
/**
 * @name %name%
 * @setting {"key":"region","type":"text","title":"%login.title%"}
 */
```

应用按这个顺序找文件：先是完整的语言（`zh-TW`），再是主语言（`zh`），然后是英文，再没有就用包里别的语言。**一条一条地找**，所以只翻译了一半的文件也能用，缺的那几条显示英文。写了一个哪里都没有的键，会原样显示 `login.titel`，一眼就能看出写错了；编辑器和 `pack.py` 也会指出来。

用户换了界面语言，应用会重新运行你的模组，文字跟着换，你不用做什么。

应用有 15 种界面语言，写上中文和英文就够大家看懂了。愿意帮忙翻译的人只要复制一个 JSON 文件，不用懂代码。完整的例子见 [share-words](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/share-words)。

## 5. 图片、数据和大文件

**图片。** 页面和弹窗里写包里的路径就能显示，不用联网：

```js
{ type: 'image', url: 'assets/cover.webp' }
{ type: 'covers', items: [{ title: neri.t('moods.calm'), coverUrl: 'assets/calm.webp', open: 'calm' }] }
```

这样显示的图片每张不超过 4 MB。照片和插画用 WebP，手机屏幕上宽 1080 像素就够清楚，通常只有一两百 KB。歌曲和歌单的封面仍然要写网址，因为它们会存进用户的歌单，模组卸载以后也要能显示。完整的例子见 [mood-diary](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/mood-diary)。

**数据。** 小的、每次都要用的 `import` 就行。`import` 的内容在模组启动时就读进内存，所以大的、或者不一定用得到的，用 `neri.assets` 到用的时候再读：

```js
const lines = (await neri.assets.text('data/poems.txt')).split('\n')
const index = await neri.assets.json('data/index.json')
const bytes = await neri.assets.bytes('assets/table.bin')   // Uint8Array

neri.assets.list('data')              // ['data/index.json', 'data/poems.txt']
neri.assets.has('data/poems.txt')     // true
```

这里的路径从包的根目录算起，写在哪个文件里都一样，这一点和 `import` 不同。一次最多读 4 MB，更大的数据请拆成几个文件。

| | `import` | `neri.assets` |
|---|---|---|
| 什么时候读 | 模组启动时 | 调用的时候 |
| 路径从哪里算 | 写着这一行的文件 | 包的根目录 |
| 能读什么 | 代码，256 KB 以内的文字和 JSON | 包里的任何文件，4 MB 以内 |
| 适合 | 着色器、网页、小份数据 | 大份数据、字节 |

**声音。** 短的提示音写路径就能响，权限是 `ui.sound`，例子见 [favorite-chime](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/favorite-chime)：

```js
await neri.ui.sound('assets/bell.ogg', { volume: 0.6 })
```

长的声音不能当成歌曲播放，播放器只接受网址。

**网页。** 用 [`neri.server`](./server.md) 开放端口时，回答里写 `file`，应用就直接把包里的文件发过去，图片和样式不用一个个读：

```js
neri.server.listen({ port: 8790, onRequest: ({ path }) => ({ file: `www${path === '/' ? '/index.html' : path}` }) })
```

## 6. 把一个文件拆成几个

已经有一个写长了的 `.js`，想拆开，按这个顺序做，每一步都能装上试：

1. **建一个文件夹**，把脚本放进去，改名叫 `mod.js`。`@id` 不要动，它不变，用户装上新的就是更新，设置、数据和权限都还在。
2. **装一遍看看。** 包里是严格模式，漏写 `const` 的变量会在这一步报错，补上就行。
3. **把文字挪进 `i18n`。** 从最常出现的句子开始，代码里换成 `neri.t('…')`。清单里的 `@name:en`、`"title:en"` 可以换成 `%键%`，也可以留着，两种能一起用。
4. **把着色器和网页挪成单独的文件**，去掉两头的反引号，再 `import` 回来。这一步最轻松，好处也最明显。
5. **把函数搬进 `lib`。** 先搬不依赖别人的，比如把接口数据变成歌曲的那几个；搬过去以后在前面加 `export`，原来的地方加一行 `import`。
6. **`mod.js` 只留下登记。** 音源、菜单、页面各登记一次，每个函数从 `lib` 里拿。

[internet-archive.js](https://github.com/cwuom/NeriPlayer-Core/blob/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/internet-archive.js) 和 [archive-shelves](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/archive-shelves) 是同一个音源的两种写法，对照着看就知道该怎么拆。

手机上的编辑器也能做这件事：给单个脚本添加第一个文件时，它会问要不要变成包，并且先替你检查第 2 步的问题。

拆到多细合适？一个文件讲得清一件事就够了。二十个只有三行的文件，并不比一个六十行的好找。

## 7. 在电脑上写

用 VS Code 打开模组的文件夹，再放两个文件进去，就有补全和类型检查。它们只给电脑用，装的时候会略过：

- [neri-mod.d.ts](https://github.com/cwuom/NeriPlayer-Core/blob/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/assets/mod/neri-mod.d.ts)，全部接口的类型和说明；
- [jsconfig.json](./tools/jsconfig.json)，告诉 VS Code 怎么看这些文件。

然后把 [pack.py](./tools/pack.py) 存到旁边。它只需要 Python 3.9 或更高版本，不用再装别的：

```bash
python3 pack.py hello              # 检查，然后写出 hello.zip
python3 pack.py hello --check      # 只检查
python3 pack.py hello --watch      # 每次保存都重新打包
python3 pack.py hello --watch --phone   # 再用 adb 传到手机的 Download 文件夹
python3 pack.py hello.zip --check  # 检查别人给的包
```

它会指出这些问题，写明是哪个文件的第几行：清单缺了什么，`import` 的文件不存在，翻译里漏了哪些键，文件名不能用，大小超过了限制。没有问题时写出 ZIP 和大小。最后一行是指纹，由全部文件的内容算出来，和怎么压缩没有关系：别人用你公开的源码算一次，再对你发布的 ZIP 运行 `pack.py hello.zip --check`，两个指纹一样，就是同一份东西。

**保存就更新。** 不想每次在手机上点安装，可以让脚本直接更新应用里的模组。按[用 MCP 连接](./editor.md#5-用-mcp-连接电脑上的-ai-工具)的步骤打开服务，然后：

```bash
python3 pack.py hello --live http://192.168.1.20:8765/mcp
```

它会问一次访问令牌（也可以放在环境变量 `NERI_TOKEN` 里）。以后在电脑上按保存，改过的文件马上到手机上运行，报错带着文件和行号显示在电脑上。它走的是和 AI 工具一样的路：第一次安装、新要的权限和网站，仍然要你在手机上同意。

**函数在另一个文件里时，写一行注释说明它交回什么**，VS Code 就能继续给出补全和检查：

```js
/** @returns {Promise<Neri.PageContent>} */
export async function overviewPage() {
  return [{ type: 'heading', text: neri.t('name') }]
}
```

`Neri.` 后面可以写 [neri-mod.d.ts](https://github.com/cwuom/NeriPlayer-Core/blob/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/assets/mod/neri-mod.d.ts) 里的任何类型，例如 `Neri.Song`、`Neri.Login`、`Neri.AudioNode[]`。

手机上写的也能拿到电脑上接着写：在编辑器或模组详情里导出 ZIP，解压就是源码。

## 8. 发布和更新

**放在哪里。** 任何能用 https 直接下载的地方都行，用户用 **从链接安装**。用 GitHub 的话，两种办法选一种：

| 办法 | `@update` 写什么 | 适合 |
|---|---|---|
| 仓库里就是源码，`mod.js` 在最外面 | `https://github.com/你/hello/archive/refs/heads/main.zip` | 省事，推送以后用户就能更新到 |
| 在 Releases 里附上 `hello.zip` | `https://github.com/你/hello/releases/latest/download/hello.zip` | 想好了再发布，仓库里可以有别的东西 |

**怎样更新。** 用户在模组详情页点 **检查更新**，应用从 `@update` 的地址取回来，和装着的比较。所以每次发布都把 `@version` 改大。新版本要的权限或主机变多时，应用会标出来，用户同意以后才生效；只是代码变了，存下的数据、设置和权限都不动。

`@update` 可以指向 `.zip`，也可以指向 `.js`。应用看的是内容，不看文件名，所以一开始用 `.js` 发布的模组，把同一个地址上的文件换成 ZIP，用户点更新也能装上。

**让 GitHub 替你打包。** 把 `pack.py` 放进仓库，再加上 `.github/workflows/release.yml`，以后推送一个 `v1.2.0` 这样的标签就会自动检查、打包、发布：

```yaml
on:
  push:
    tags: ['v*']
permissions:
  contents: write
jobs:
  pack:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - run: python3 pack.py . --output hello.zip
      - run: gh release create "$GITHUB_REF_NAME" hello.zip --generate-notes
        env:
          GH_TOKEN: ${{ github.token }}
```

发布前对照[检查清单](./security.md#发布前检查清单)过一遍。写一份 `README.md`，说清楚做什么用、哪个文件管什么，别人才放心安装，也才帮得上忙。

## 9. 限制

| 项目 | 限制 | 为什么 |
|---|---|---|
| 文件个数 | 512 个 | 打开列表和核对都要快 |
| 一个文件 | 16 MB | |
| 解开以后一共 | 32 MB | 装几十个模组也不占满手机。按真正解出来的大小算，不看 ZIP 自己写的 |
| 全部 `.js` 加起来 | 6 MB | 启动时全部交给引擎 |
| `import` 进来的文字 | 每个 256 KB | 它们一直占着内存，大的用 `neri.assets` |
| `neri.assets` 一次读 | 4 MB | |
| 页面和弹窗里的一张图 | 4 MB | |
| 一个提示音 | 1 MB，10 秒 | |
| 路径 | 160 个字符，最多 8 层文件夹 | |

其他限制和单个脚本一样，见[限制一览](./guide.md#17-限制一览)。包变大不会拖慢应用启动：启动时用的是快照，模组的文件一个也不读。

## 10. 安全

包能装的东西多了，挡住坏人的办法一样也不少：

- **文件从不按自己的路径写到手机上。** 路径只是名字，写着 `../` 的包直接拒绝。应用自己重新写一份保存，原来的 ZIP 怎么拼凑的都不会带进来。
- **大小按真正解出来的算。** 解到上限就停，所谓的压缩炸弹撑不满内存。
- **每个文件都记下摘要。** 每次运行前核对，对不上就不运行。
- **不能载入包以外的代码。** `import` 只认包里的文件，`eval`、`new Function` 照旧不可用。所以用户同意的是哪些代码，运行的就是哪些。
- **多几个文件不会多一点权限。** 权限和主机只看 `mod.js` 开头的清单。
- **用户看得到全部内容。** 装上以后可以在模组详情里逐个打开文件。

包里不要放密码、令牌和自己的账号：装上的人都能打开看。

## 11. 出错时看这里

| 看到什么 | 怎么回事 |
|---|---|
| `there is no file './lib/api' to import … Did you mean 'lib/api.js'?` | 扩展名不能省 |
| `this mod is a single file. Pack it as a ZIP to import …` | 装的是单个 `.js`，它不能用 `import` |
| `Only js, json … files can be imported, read others with neri.assets` | 图片这类文件用路径或者 `neri.assets` |
| 包里没有 `mod.js` | 多半是压缩时多套了两层文件夹，或者入口叫了别的名字 |
| 页面上显示 `login.title` 这样的字 | 翻译里没有这个键，看看是不是拼错了 |
| `x is not defined`，单个文件时明明是好的 | 包里是严格模式，漏了 `const`；或者这个名字在另一个文件里，要 `import` |
| `… is not initialized`，出现在最外层 | 两个文件互相引用，用到了对方还没准备好的内容。挪进函数里，或者拆出第三个文件 |

报错和日志里的位置写成 `lib/api.js:12`，编辑器里点一下就跳过去。

## 完整的例子

| 文件夹 | 演示什么 |
|---|---|
| [archive-shelves](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/archive-shelves) | 能直接用的音源，分成请求、条目、格式几个文件，架子写在数据里 |
| [mood-diary](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/mood-diary) | 两个页面，包里带着图片，三种语言 |
| [wave-background](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/wave-background) | 着色器和颜色各放各的文件，用设置项切换 |
| [share-words](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/share-words) | 四种语言，代码里没有一句给用户看的话 |
| [favorite-chime](https://github.com/cwuom/NeriPlayer-Core/tree/b5959638a95b844e120ef656d436ac1b55d33b0b/mod/examples/favorite-chime) | 包里带着三个小声音，收藏歌曲时响一声 |

它们都在自动测试里打成包，装上运行。直接下载整个文件夹压缩，或者用 `pack.py` 打包就能装。
