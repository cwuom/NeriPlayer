[English](./README_EN.md) | [中文](./README.md)

# NeriPlayer 模组开发

模组是一个 ZIP 包，里面有代码、翻译和图片；只做一件小事的，写成一个 `.js` 文件也行。用户在手机上安装它，核对它要的权限，然后它就能给 NeriPlayer 增加音源、设置项、菜单操作、动态背景、动效，或者改写歌词、搜索结果和界面文字。

不需要电脑，也不需要编译：手机上的 **设置 → 模组 → 新建模组** 就能从头写完一个，写的时候有补全、检查和试运行，也可以让 AI 来写。习惯用电脑的话，用任何文本编辑器写好，传到手机上安装。

| 文档 | 内容 |
|---|---|
| 本页 | 五分钟写出第一个模组，示例目录，发布方法 |
| [在手机上写模组，或者让 AI 帮你写](./editor.md) | 新建向导、编辑器、给 AI 的提示词、用 MCP 连接电脑上的 AI 工具 |
| [由几个文件组成的模组](./packages.md) | **推荐的写法**：文件怎么放、互相引用、翻译、图片，怎么在电脑上写、打包和发布 |
| [开发手册](./guide.md) | 每一项接口的用法、参数、限制和例子 |
| [放进应用自己的页面](./places.md) | 首页、歌单页、播放页里的卡片和按钮，歌单、专辑、歌手和多选的菜单 |
| [做一个像自带平台一样的音乐平台](./native-platform.md) | 每个方法出现在哪里，试听、会员、地区和次数怎样说清楚，怎样做得可靠，发布前的检查清单 |
| [开放端口](./server.md) | 让浏览器、快捷指令和其他设备访问你的模组 |
| [声音处理](./audio-effects.md) | 效果链的全部环节和参数、顺序、限制、什么时候不起作用 |
| [跟着声音动起来](./audio-live.md) | 频谱、波形、响度和节拍，在着色器里画，或者在脚本里用 |
| [接管首页](./home.md) | 把首页换成自己的页面，或者只调整各部分的先后，用户怎样换回去 |
| [安全说明与安全模板](./security.md) | 权限怎样隔离，怎样写出用户放心安装的模组，发布前的检查清单 |
| [兼容性](./compatibility.md) | 应用更新后模组为什么不会轻易失效，洛雪音源的支持范围 |
| [neri-mod.d.ts](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/assets/mod/neri-mod.d.ts) | 编辑器补全用的类型声明 |

## 第一个模组

先用一个文件试试手。写长了、要加翻译或图片时再分成几个文件，见[由几个文件组成的模组](./packages.md)。

新建 `hello.js`，写入下面的内容：

```js
/**
 * @neri 1
 * @id com.example.hello
 * @name 你好
 * @version 1.0.0
 * @author 你的名字
 * @description 在播放页的更多菜单里加一个操作
 * @permission ui.menu
 * @permission ui.toast
 */

neri.menu({
  id: 'hello',
  title: '打个招呼',
  onClick: (song) => neri.ui.toast(`正在听《${song.title}》`),
})
```

然后：

1. 把文件传到手机，打开 **设置 → 模组 → 从文件安装**，选中它。也可以点 **新建模组**，直接在手机上写。
2. 确认页会列出“添加菜单项”和“显示提示”两项权限，点 **安装**。
3. 播放任意一首歌，点开播放页的更多菜单，最下面就是“打个招呼”。

改代码有两种办法：在模组详情页点 **源码** 直接编辑，保存后立即生效；或者重新安装同一个文件覆盖。已保存的数据、设置和权限选择都会保留。出错时编辑页会指出是哪一行，详情页的 **日志** 里有 `console.log` 的内容。

开头那段注释是清单，应用靠它知道模组叫什么、要哪些权限；`@neri 1` 表示使用第 1 级接口。清单的全部写法见[开发手册第 1 节](./guide.md#1-清单)。

## 示例

这些文件都可以直接安装，也都在自动测试里逐个运行，应用的改动如果会弄坏其中任何一个，就合并不进去。写新模组时，从最接近的一个改起最省事。

应用自带的模组也是用同一套接口写的，[源码](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/assets/mod/bundled)可以当作进阶的例子：飘雪、落樱、细雨、萤火虫、烟花、孔明灯、极光、星空、封面水波、节日。在手机上点开任意一个的 **源码** 就能看，改坏了可以恢复原版。

**由几个文件组成的。** 写音源、页面和着色器时推荐照着这几个来。下载整个文件夹，压缩成 ZIP 就能装：

| 文件夹 | 演示什么 | 权限 |
|---|---|---|
| [archive-shelves](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/archive-shelves) | 能直接用的完整音源，请求、条目、格式各放各的文件，不需要登录 | 音源、联网 |
| [mood-diary](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/mood-diary) | 两个页面，包里带着图片，三种语言 | 页面、顶栏和标签、查看播放、保存数据 |
| [wave-background](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/wave-background) | 着色器是单独的 `.agsl` 文件，颜色写在 JSON 里 | 动态背景 |
| [share-words](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/share-words) | 四种语言，加一种只要复制一个文件 | 复制、分享和打开网页 |
| [favorite-chime](https://github.com/cwuom/NeriPlayer-Core/tree/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/favorite-chime) | 收藏歌曲时响一声，包里带着三个小声音 | 查看本地歌单、播放提示音、添加菜单项 |

**只有一个文件的：**

| 文件 | 演示什么 | 权限 |
|---|---|---|
| [safe-template.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/safe-template.js) | **安全模板**，新模组从这里开始 | 菜单、提示、保存数据 |
| [platform-source.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/platform-source.js) | 完整的音源：网页、表单和扫码登录，自动续期，分类搜索、探索、首页、歌手和专辑、媒体库、改歌单、收藏、评论、分享链接、电台、播放、试听和放不了的提示、自己的音质档位、歌词、设置项 | 音源、联网、账号 |
| [native-platform.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/native-platform.js) | 像自带平台一样的音源：自己的音质、试听和放不了的原因、续期、专辑和歌手、标签、首页、收藏、评论、分享链接、电台、账号卡片 | 音源、账号、联网、提示 |
| [internet-archive.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/internet-archive.js) | 可以直接使用的真实音源，不需要登录 | 音源、联网 |
| [webdav.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/webdav.js) | 自建服务器、局域网、带请求头的播放地址、本地索引，其他平台放不了时顶上 | 音源、账号、联网、局域网、保存数据、决定怎么播放 |
| [lx-source.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/lx-source.js) | 洛雪自定义源的写法 | 按洛雪规则 |
| [lyrics-cleaner.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/lyrics-cleaner.js) | 改写歌词 | 修改歌词 |
| [search-filter.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/search-filter.js) | 过滤和排序搜索结果 | 调整搜索结果 |
| [smart-queue.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/smart-queue.js) | 决定放不放一首歌，跳过只能试听的，重新安排播放队列 | 决定怎么播放 |
| [endless-queue.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/endless-queue.js) | 队列放完接着放同一个歌手的歌，流量下降低音质 | 决定怎么播放、查看平台账号 |
| [car-lyrics.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/car-lyrics.js) | 接蓝牙时在车机和锁屏上显示正在唱的一句 | 修正歌曲信息 |
| [cover-gestures.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/cover-gestures.js) | 拖动封面切歌，可以选八种过渡；长按封面看大图，双击歌词暂停 | 接管播放页手势、控制播放、添加动效 |
| [clean-names.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/clean-names.js) | 修正歌名和歌手，改写歌单里显示的名字 | 修正歌曲信息、整理歌单和首页推荐 |
| [background-tuner.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/background-tuner.js) | 用设置项调整内置动态背景 | 动态背景 |
| [aurora-background.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/aurora-background.js) | 用自己的着色器画背景 | 动态背景 |
| [snow-effect.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/snow-effect.js) | 播放页上的飘雪动效 | 动效 |
| [cover-ripple.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/cover-ripple.js) | 随节拍变形的封面 | 动效 |
| [spectrum-bars.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/spectrum-bars.js) | 随声音起伏的频谱，不需要运行脚本 | 动效 |
| [custom-text.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/custom-text.js) | 替换界面文字 | 界面文字 |
| [birthday.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/birthday.js) | 换图标，按日期生效的外观 | 图标、界面文字 |
| [playlist-helper.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/playlist-helper.js) | 面板、多选、表单、进度，设置里的按钮，读取和修改播放队列与歌单 | 菜单、弹窗、复制、查看和控制播放、查看和修改歌单 |
| [add-with-undo.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/add-with-undo.js) | 弹窗里放页面的内容块，边选边看；做完以后用提示条给一次撤销的机会 | 菜单、弹窗、页面、提示、查看和修改歌单 |
| [playlist-sync.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/playlist-sync.js) | 让本地歌单和平台账号里的歌单保持一样：找同一首歌、先列出会改什么、定时任务 | 查看和修改歌单、查看和修改平台账号、保存数据、弹窗、提示 |
| [listening-report.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/listening-report.js) | 听歌报告：统计收听记录，把常听的存成歌单，找出下载了却没听过的歌 | 查看收听记录、查看和删除下载的歌、修改歌单、弹窗、提示 |
| [listening-page.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/listening-page.js) | 自己的页面、顶栏按钮，用数字、条形图和歌曲列表显示记录 | 页面、顶栏和标签、查看播放、保存数据 |
| [block-gallery.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/block-gallery.js) | 自由排版、图文混排、图表、卡片和左右滑动放在一页里 | 页面 |
| [home-order.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/home-order.js) | 晚上调整首页各部分的先后、收起推荐，列出首页有哪些部分 | 接管首页、弹窗 |
| [quick-notes.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/quick-notes.js) | 给歌曲、歌单、专辑和歌手写一句话：详情页里的卡片、它们的菜单、播放页的按钮 | 页面、顶栏和标签、菜单、弹窗、保存数据 |
| [my-home.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/my-home.js) | 接管首页：大图、选项、歌曲、数字、折线图和歌单，再加一个自己的歌单页 | 接管首页、页面、查看收听记录和歌单、控制播放、保存数据 |
| [theme-by-time.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/theme-by-time.js) | 按时间更换主题色 | 主题色 |
| [gentle-fade.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/gentle-fade.js) | 睡前把音量慢慢调小再暂停，请用户打开权限和选项，震动 | 调整音量、控制播放、震动 |
| [haptic-lab.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/haptic-lab.js) | 全部触感放在一页上，调轻重、画曲线、自己拼一段 | 页面、震动 |
| [beat-haptics.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/beat-haptics.js) | 跟着鼓点震，不长的脚本里用到正在播放的声音和触感 | 读取正在播放的声音、震动 |
| [play-counter.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/play-counter.js) | 播放事件、保存数据、菜单 | 查看播放、保存数据、菜单、提示 |
| [remote-control.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/remote-control.js) | 开放端口，网页遥控播放，给快捷指令用的接口 | 开放端口、让局域网访问端口、查看和控制播放 |
| [night-listening.js](https://github.com/cwuom/NeriPlayer-Core/blob/a1e67fc627213427b98fff36e27df415ddc43dc2/mod/examples/night-listening.js) | 声音处理：小声听也能听清，低音、压缩、混响和耳机融合，对比原声 | 处理声音、菜单、提示 |

## 模组能做什么

| 想做的事 | 用什么 | 权限 |
|---|---|---|
| 新增一个平台，出现在探索、媒体库、搜索和“账号”里 | `neri.source` | `source`，需要登录时加 `account` |
| 按歌曲、专辑、歌手、歌单搜索，按分类看推荐，打开歌手页和专辑页 | `neri.source` 的 `searchKinds`、`suggest`、`tags`、`explore`、`artist`、`album` | `source` |
| 把这个平台的推荐放到首页上，用户能移动和隐藏 | `neri.source` 的 `home` | `source` |
| 让用户用表单、网页或扫码登录这个平台，到期自动续期 | `neri.source` 的 `login`、`neri.account` | `account` |
| 只有试听时提示，说明为什么放不了并带一个按钮，用自己的音质档位 | `neri.source` 的 `url` 和 `qualities`、`neri.source.refused` | `source` |
| 让用户在应用里新建、添加、移出、重命名和删除这个平台的歌单 | `neri.source` 的 `create`、`add`、`remove`、`rename`、`delete` | `source` |
| 收藏歌曲时也在这个平台点喜欢，平台上喜欢的也进应用，收藏歌单、专辑和歌手时告诉平台 | `neri.source` 的 `like`、`liked`、`save`、`savedAlbums`、`savedArtists` | `source` |
| 看评论、发评论和点赞 | `neri.source` 的 `comments`、`comment`、`likeComment` | `source` |
| 分享这个平台的链接，认出用户贴进来的链接 | `neri.source` 的 `link`、`linkHosts`、`open` | `source` |
| 一直播放相似的歌，把听过的歌记到平台上 | `neri.source` 的 `similar`、`radio`、`played` | `source` |
| 在账号卡片上显示头像、说明和标记 | `neri.source` 的 `login`、`neri.account.update` | `account` |
| 某首歌放不了时换一个来源 | `neri.hook('playback.resolve')` | `playback.modify` |
| 改写歌词、补翻译 | `neri.hook('lyrics.load')` | `lyrics.modify` |
| 过滤、排序搜索结果，改写要搜的文字 | `neri.hook('search.results')`、`neri.hook('search.query')` | `search.modify` |
| 决定放不放、下一首放什么，重新安排播放队列 | `neri.hook('player.beforePlay')`、`neri.hook('player.beforeNext')`、`neri.hook('queue.transform')` | `playback.modify` |
| 队列放完接着放，放不了、只有试听时怎么办，每首歌用什么音质 | `neri.hook('queue.ending')`、`neri.hook('player.recover')`、`neri.hook('playback.limited')`、`neri.hook('playback.quality')` | `playback.modify` |
| 整理歌单和首页推荐 | `neri.hook('playlist.load')`、`neri.hook('recommend.results')` | `lists.modify` |
| 修正歌名、歌手和封面 | `neri.hook('metadata.load')`、`neri.hook('cover.load')` | `metadata.modify` |
| 决定通知、锁屏和车机上写什么 | `neri.hook('notification.text')` | `metadata.modify` |
| 决定哪些歌记进最近播放 | `neri.hook('history.record')` | `history.modify` |
| 改分享歌曲时带的文字 | `neri.hook('share.text')` | `ui.share` |
| 决定能不能下载，修正写进文件的歌名，知道下载好了什么 | `neri.hook('download.before')`、`neri.hook('download.tags')`、`neri.on('download.finished')` | `downloads` |
| 跟着歌词逐行、逐字做点什么 | `neri.on('lyrics.line')`、`neri.on('lyrics.word')` | `player.read` |
| 知道这首歌的节拍、情绪和高潮 | `neri.on('audio.analysis')` | `player.read` |
| 跟着正在播放的声音动，知道频谱、响度和鼓点 | `neri.audio.listen`，只画出来的话用着色器里的 `spectrum` | `audio.read`，只画出来不需要 |
| 换歌、暂停、听完一首时做点什么 | `neri.on('player.track')`、`neri.on('player.state')`、`neri.on('player.finished')` | `player.read` |
| 放不了、拖动进度、换音质、换耳机、调音量、设定时的时候做点什么 | `neri.on('player.error')`、`neri.on('player.seeked')`、`neri.on('player.mode')`、`neri.on('player.quality')`、`neri.on('output.changed')`、`neri.on('volume.changed')`、`neri.on('timer.changed')` | `player.read` |
| 换网络、充电、打开应用、切换深色时做点什么 | `neri.on('network.changed')`、`neri.on('power.changed')`、`neri.on('app.visible')`、`neri.on('app.theme')`、`neri.on('app.started')` | `device.state` |
| 读取播放队列和歌词 | `neri.player.queue()`、`neri.player.lyrics()` | `player.read` |
| 控制播放、改播放队列 | `neri.player` | `player.control` |
| 读取和调整媒体音量 | `neri.player.volume()`、`neri.player.setVolume()` | `player.volume` |
| 开放一个端口，让浏览器、快捷指令和其他设备访问 | [`neri.server.listen`](./server.md) | `server`，开给局域网时加 `server.lan` |
| 改变声音：低音、混响、压缩、声场、回声 | [`neri.audio`](./audio-effects.md) | `audio.effects` |
| 读取和整理本地歌单、收藏，包括收藏的歌单、专辑和歌手 | `neri.library` | `library.read`、`library.write` |
| 做听歌统计和报告 | `neri.history` | `history.read` |
| 查看下载的歌，下载和删除 | `neri.downloads` | `downloads.read`、`downloads.write` |
| 读取平台账号里收藏的歌单、专辑、歌手和每日推荐 | `neri.platform.collections`、`neri.platform.tracks` | `platform.read` |
| 读取用户在内置平台账号里的歌单，搜索，找同一首歌 | `neri.platform` | `platform.read` |
| 往这些账号里建歌单、加歌、点喜欢，在平台之间同步 | `neri.platform` | `platform.write` |
| 每隔几小时做一件事 | `neri.every` | 不需要 |
| 新增设置项和按钮 | 清单里的 `@setting` | 不需要 |
| 在歌曲、多选、歌单、专辑和歌手的菜单里加操作 | `neri.menu` | `ui.menu` |
| 双击、长按、滑动播放页和歌词，拖动封面 | `neri.gesture` | `ui.gesture` |
| 用户点了以后打开播放页、全屏封面、歌词或播放队列 | `neri.ui.show` | 不需要 |
| 用户点了以后弹出确认、列表、多选或表单，可以带图片和图标，也可以从底部升起 | `neri.ui.dialog` | `ui.dialog` |
| 弹窗里放开关、列表、图表这些内容块，边点边变 | `neri.ui.dialog` 的 `blocks`，见[手册](./guide.md#在弹窗里放内容块) | `ui.dialog`、`ui.page` |
| 在屏幕底部显示一条带按钮的提示，例如“撤销” | `neri.ui.snackbar`，见[手册](./guide.md#提示条) | `ui.toast` |
| 要做一会儿的事情显示进度，用户随时能取消 | `neri.ui.progress` | `ui.dialog` |
| 新增自己的页面 | `neri.ui.page`，见[页面、顶栏按钮和标签](./pages.md)，自己决定样子见[自由排版](./layout.md) | `ui.page` |
| 在首页、媒体库和探索页的顶栏放按钮，在媒体库和探索页里放标签 | `neri.ui.button`、`neri.ui.tab` | `ui.bar` |
| 把首页换成自己的页面，或者调整首页各部分的先后、藏起几个 | `neri.ui.home`、`neri.ui.homeSections`，见[接管首页](./home.md) | `ui.home` |
| 在首页、媒体库、歌单页、播放页等地方放一块自己的内容，在详情页和播放页的顶栏放按钮 | `neri.ui.card`、`neri.ui.button`，见[放进应用自己的页面](./places.md) | `ui.bar`，卡片还要 `ui.page` |
| 复制、分享、打开网页 | `neri.ui.copy`、`neri.ui.share`、`neri.ui.open` | `ui.share` |
| 让手机震动：点击、心跳、蓄力等触感，自己拼一段或画一条曲线 | `neri.ui.vibrate`，见[手册](./guide.md#震动) | `ui.vibrate` |
| 响一声包里自带的提示音 | `neri.ui.sound`，见[手册](./guide.md#提示音) | `ui.sound` |
| 请用户打开一项权限或选项 | `neri.permissions.request`、`neri.settings.request` | 不需要 |
| 调整或替换动态背景 | `neri.ui.background` | `ui.background` |
| 新增动效、让封面动起来 | `neri.ui.effect` | `ui.effect` |
| 改换歌时封面的过渡：立方体、翻面、叠卡片，或者自己写一套 | `neri.ui.coverMotion`，见[开发指南](./guide.md#换歌时封面的过渡) | `ui.effect` |
| 换导航栏图标，在首页标题旁加小装饰 | `neri.ui.icon` | `ui.icon` |
| 换主题色 | `neri.ui.theme` | `ui.theme` |
| 改界面文字 | `neri.ui.text` | `ui.text` |
| 只在某些日子换外观 | `neri.ui.schedule` | 按用到的内容算 |

同一样东西被几个模组同时修改时，以最后打开的那个为准。

模组**不能**做这些事，也没有权限可以申请：读取用户在网易云、哔哩哔哩、YouTube 或音乐服务器上的登录信息，读写手机上的文件，读取其他模组的数据，读取剪贴板，修改或删除收听记录，不经用户确认就下载、删除下载的歌或删除歌单，不经用户确认就从平台账号里移出歌曲，在用户没有点它的时候弹窗，下载新代码来执行，修改模组管理和授权页面。

## 发布

- 把 ZIP（或者 `.js` 文件）放到任何能用 https 直接访问的地方，用户可以用 **从链接安装**。GitHub 的仓库、Releases 和 Raw 地址都可以，写法见[发布和更新](./packages.md#8-发布和更新)。
- 清单里写上 `@update https://…`，用户点 **检查更新** 时会从那里取新版本。新版本要的权限或主机变多时，应用会标出来，用户重新确认后才生效。
- 发布前对照[检查清单](./security.md#发布前检查清单)过一遍。
- 请只提供你有权提供的内容。NeriPlayer 不内置、不推荐、也不审核任何音源。

## 常见问题

**装上了，但什么也没发生。** 先看模组详情页有没有红色提示，再看日志。权限没有勾选时对应的功能不会出现，日志里会写明缺哪一项。

**播放页看不到动效。** 着色器需要 Android 13 或更高版本。持续掉帧时应用会自动停用动效，日志里会写 `it kept dropping frames`；在模组列表里关掉再打开会重新尝试。

**变量里的内容过一会儿就没了。** 脚本闲置 2 分钟会被关闭（订阅了事件的是 10 分钟），下次用到时重新运行。要保留的内容请存进 `neri.storage`。

**能不能用 npm 上的包？** 可以，先用 esbuild 之类的工具打包成一个 ES 模块，放进模组的 `lib` 文件夹，再 `import` 进来。运行环境是 QuickJS，没有浏览器的 DOM，也没有 Node.js 的内置模块。
