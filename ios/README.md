# NeriPlayer for iOS

原生 SwiftUI 界面，加上用 Kotlin Multiplatform 写的核心。需要 iOS 18 或更新版本，iPhone、折叠屏 iPhone Duo 和 iPad 都能用。

> [!WARNING]
> 这是预览版，还没有经过充分测试。安装方法见[首页](../README.md#iphone-和-ipad预览版)，遇到问题请[及时反馈](https://github.com/cwuom/NeriPlayer/issues/new?template=ios-bug-report.yml)。

![iPhone 上的首页、播放页、逐字歌词和听歌统计](../docs/images/readme/ios-phone-zh.webp)

## 折叠屏 iPhone Duo

![iPhone Duo 上的播放页：合上、展开、半折](../docs/images/readme/ios-duo-zh.webp)

不是把手机界面拉宽，三种状态各有各的排版：

| 状态 | 播放页 | 其他页面 |
| --- | --- | --- |
| 合上，用外屏 | 封面或歌词在上，按键在下 | 封面两列，返回和常用按钮收在右侧，不会被时间挡住 |
| 展开 | 沿折痕分两栏：左边封面和按键，右边整屏歌词 | 封面四列，歌单头部横着排，歌曲列表用满整行 |
| 半折，像书一样拿着 | 和展开一样分两栏，折痕上不放东西 | 和展开一样 |
| 半折，立在桌上 | 上半屏封面或歌词，下半屏按键 | 竖着排，标签栏回到底部 |

折痕的位置和角度由系统给出，不是按机型写死的（`UI/Player/NowPlayingView.swift` 里的 `Fold`），iOS 27.1 以前的系统没有折叠屏，走普通排版。开合、旋转、分屏时歌不断，页面、滚动的位置和媒体库里的分页都留着。

目前只在模拟器里试过，还没有上过真机。

## 现在能做什么

**音乐来源**

- 网易云音乐：搜索、每日推荐和往日推荐、私人漫游、心动模式、雷达歌单、排行榜、分类歌单、歌单、专辑、歌手、播客、云盘、歌曲百科、评论（看、点赞、回复和发表）、喜欢的歌双向同步、听歌记录上报
- 哔哩哔哩：搜索、热门、多 P、收藏夹、合集、稍后再看、UP 主、字幕当歌词，只放声音。可以跳过网友标注的片头片尾，也能自己给每个视频划要跳的段落
- YouTube Music：搜索和播放不用登录；登录后有首页推荐和自己的媒体库
- 自建服务器：Navidrome 等兼容 Subsonic 的服务。能按专辑、歌手、流派浏览，听服务器上的电台，看歌手简介和相似歌手；能直接改服务器上的歌单、给歌打分、生成公开链接、让服务器扫描新歌；一台设备上没听完的列表，换一台接着放；喜欢的歌可以和服务器互相同步，默认关着
- 本地音乐：用“文件”应用拷进来或在应用里导入，读取标签、封面和歌词
- 听歌识曲：探索页右上角的声波按钮，听周围几秒钟，或者读一个音频、视频文件。发出去的只有声音指纹；指纹、识别和找歌与安卓是同一份代码

登录可以用网页、扫码或粘贴 Cookie，网易云音乐还能用手机号加密码或短信验证码；YouTube Music 只有网页和粘贴。登录失效时会提示重新登录。国内和海外默认显示的平台不同，可以自己选；YouTube 可以整个关掉，也能选内容语言、地区和要不要露骨内容。

**播放**

- 后台播放、锁屏、控制中心和灵动岛（iOS 27 起上面有一颗星，按一下收藏或取消）、来电后恢复、拔耳机暂停、无缝衔接、随机、循环、拖动排序、倍速、睡眠定时
- 音效：均衡器、低音与高音、人声、3D 环绕、混响、响度均衡（能按音源补偿）、动态压缩、倍速与音调、外放优化，和安卓用同一套预设；能导入 AutoEq 耳机校正，每个输出设备各存一份
- 卡拉 OK：在本机把人声和伴奏分开，两边的音量随时调，边放边算，不用等整首
- 播放页的背景会随音乐流动，和安卓是同一套效果；底栏放哪些按钮、怎么排都能改，最多 7 个
- 听歌时按平台分别选音质，档位和安卓一样，Wi-Fi 和移动网络分开；没有版权的歌可以换成哔哩哔哩的同一首
- 不喜欢名单：在歌曲的“更多”里标记网易云的歌或歌手，可以永久跳过，也可以跳过几次或几天。心动模式和私人漫游不推荐名单里的歌，歌单播放轮到时跳过；队列和歌单不会被改动，自己点的歌照常放，房间里大家一起听的队列不跳。播放设置里能关掉后两样
- 一起听：和安卓、桌面版进同一个房间。没有服务器也行，同一个 Wi-Fi 里的安卓手机、iPhone 和 iPad 可以开局域网房间，用房主那份声音按同一个时刻出声

**歌词**

- 逐字歌词、翻译、音译，来源有网易云音乐、QQ 音乐、酷狗、LRCLIB、AMLL、视频字幕、自建服务器和本地文件
- 没有逐字时间的歌词，在本机听一遍就能补上，支持中文、粤语、英文和日文；整首快了慢了可以一键校准，自带逐字时间的歌词也能每次都校准
- 长按一句、拖动就能连着选几句，复制、分享或做成图片；自己挑版本、调快慢、导出，字号和行间距随时能改；锁屏、灵动岛和桌面小组件也能显示

**媒体库**

- 本地歌单、歌手、专辑、文件夹，收藏的平台歌单和歌手；专辑和文件夹怎么归类与安卓是同一份规则；多选、多种排序、拖动、移动、撤销改动
- 从分享链接或歌名文本导入歌单；改歌名、歌手、封面和歌词，可以自动补全，也可以一起写进文件
- 一次给整个歌单补全歌词和封面：先分析、给出把握高低，逐首核对后再写进文件，原封面自动备份
- 一次给整个歌单的在线歌曲补全信息：把视频标题换成正式的歌名和歌手，配上封面和歌词，核对以后才保存，随时能还原
- 清理缓存时能分类选，还能留下最近听的；每一类占了多少空间都列得出来
- 听过的歌缓存完整以后，没有网络也能放，联网时也不用再问平台要地址
- 下载：多首同时下、后台下载、把歌名歌词封面写进文件，在“文件”应用里看得到
- 听歌统计：日、周、月、年、累计和自选日期，口径与安卓相同，能导出报告
- 情绪与高潮：先用网易云音乐的标注，没有的歌在本机分析，算法与安卓是同一份代码。认出来的情绪跟着听歌统计一起同步，换一台设备不用重新认

**模组**

- 模组是装上就能用的小功能。和安卓用同一个脚本引擎、同一种文件，权限和提醒也一样；洛雪音源脚本同样能用
- 自带 11 个，打开就行；自己写的从“文件”应用选，别人发布的粘贴链接就能装。单个脚本和带图片、网页、声音、多种语言的 ZIP 都认，装好后能看里面的每个文件，也能再打包分享出去
- 能换动态背景、动效、图标和主题色，着色器会自动改写成 Metal；能把自己的歌单和搜索接进来，过问搜索结果、首页、歌名、歌词、播放和下载，还能定时做事、加菜单
- 能把自己的音源接进探索页：搜索分类、搜索建议、专辑和歌手页、榜单和推荐，歌名旁边可以带小标签；标了“放不了”的歌会写明原因，也不会混进播放队列
- 自己的音源登录后也像自带的平台一样用：同步喜欢、上报播放、一直放下去的漫游、看评论和发评论、分享和识别链接、按网络单独选音质，媒体库里有收藏的歌单、专辑和歌手。歌放不了时写明原因，要登录就给登录按钮
- 能有自己的页面（列表、封面、数字、图表、自由排版、图文混排、输入框这些，由应用来画），放进首页、媒体库和探索页的顶栏或标签，或者当成卡片放在首页、歌单和专辑页里
- 能重新安排首页的内容，也能整个换成自己的首页，随时可以在设置里换回来
- 能弹出带列表、勾选、搜索、图片、进度和自己页面的弹窗，给一条带按钮的提示
- 能接管播放页、封面和歌词上的手势，换掉切歌时封面的动法（卡片、立方体、翻面等），用手机的震动给反馈
- 能处理正在放的声音（均衡、混响、回声、压缩等 12 种环节，和安卓是同一份引擎），也能跟着声音画频谱
- 能在本机开一个带密钥的端口，让电脑上的工具来控制播放
- 装之前逐项说清它能做什么，影响大的默认不勾，以后随时能收回。会删东西或要用流量的事每次都先问，它做过的每一件事都列在“执行轨迹”里。出错太多会自己停下，安全模式里一个都不会运行

**同步和备份**

- WebDAV 和 GitHub，与安卓、桌面版共用 V5 格式。云端还是旧格式时只提示，不会替用户升级。打开应用、改动停下半分钟、切到后台、连续听歌每十分钟都会自动同步
- 曲库备份文件与安卓互通；设置和登录信息可以单独导出，登录信息必须设密码加密

**系统功能**

- 首次打开有引导：先用会动的小样演示几个主要功能，再选语言和外观、使用说明与隐私、连接平台、按键大小、歌词、下载模型、个性化、同步，每一步都能马上看到效果
- 连续两次刚打开就退出时进入安全模式，可以先导出歌单，再重置设置或登录。退出时有模组的画面或音效正在起作用的话会列出来，可以只停用它们
- 自定义代理（HTTP、SOCKS5）和加密域名解析（DoH），对请求、播放、下载和图片都有效；家里网络里的设备始终直接连
- 局域网 MCP：开着的时候，同一个网络里的 AI 工具能查听歌统计，每次请求都要带令牌。协议和安卓是同一份代码，默认关闭
- 界面有 15 种语言，和安卓一样
- 桌面和锁屏小组件、控制中心按钮、灵动岛歌词、快捷指令、图标长按菜单、应用图标、背景图片、主题色（可以跟着正在放的封面变）和取色盘、文字大小
- 平板有侧栏，本地歌单直接列在里面；分屏改变宽度时播放和页面都不中断。折叠屏见[上面](#折叠屏-iphone-duo)

## 和安卓不一样的地方

系统不允许：USB 独占输出、扫描整台设备的音乐、听别的应用里放的歌来识曲、悬浮歌词、状态栏歌词、用自己的图片当图标、应用内更新。投放用系统的隔空播放，没有 DLNA。

局域网一起听里，系统音量不能由应用来改，所以房间里调的是 NeriPlayer 自己的音量。在后台暂停太久会被系统挂起，这时先退出房间，不让别人等着。

模组和应用在同一个进程里运行，脚本引擎限制了内存和用时，着色器先试运行再正式画，接连出错的会自动停用。和安卓有几处不一样：

- 系统不让应用改音量，所以“调节系统音量”这一项权限给了也没有用，页面上直接写着
- 打不开的格式和安卓不同：m3u8 直播流、加密的直播地址和系统解不了的编码会说明原因，不会一直转圈
- “取消”“确定”“删除”这类很多地方共用的字不能被模组换掉，免得它把确认按钮改成别的意思；安卓能换
- 应用不在运行时，模组也不运行
- 在应用里写模组、预览页面和让 AI 帮忙写，只有安卓有；写好的文件两边都能装
- 歌曲行的滑动操作放在“更多”菜单里，左右翻页的内容块用按钮翻；播放页的卡片从菜单打开

还没有：CarPlay（要向苹果申请权限）。

## 两个模型

人声分离和歌词对齐的模型不在安装包里，第一次用到时从项目的发布页下载，核对大小和校验值以后在本机组装。权重和安卓用的是同一份文件，许可是 CC BY-NC-SA 4.0，只能用于非商业用途。

| 模型 | 下载大小 | 在哪里算 |
| --- | --- | --- |
| 人声分离 | 210 MB | Core ML，优先用神经网络引擎 |
| 歌词对齐 | 8.7 MB | Core ML，只用处理器 |

安装包里只有网络结构和组装步骤：`app/NeriPlayer/Resources/VocalNetwork.plist` 和 `LyricNetwork.plist`，由 `tools/vocal-network.py` 和 `tools/lyric-network.py` 生成。模型发了新版本，这两份和代码里的地址、校验值要一起换。

## 目录

| 位置 | 内容 |
| --- | --- |
| `core/` | Kotlin 核心：平台接口、曲库、歌词、播放队列和状态机 |
| `core/shared-sources.txt` | 直接使用的安卓源码清单，两端编译同一份实现 |
| `sync/` | 直接编译安卓的同步和情绪分析源码，两端是同一份实现 |
| `sync/shared-sources.txt`、`sync/shared-tests.txt` | 共享的源码和测试清单 |
| `lan/` | 直接编译安卓的局域网一起听（房间、对时、媒体服务器和排程）和听歌数据服务，两端是同一份实现 |
| `mods/` | 直接编译安卓的模组系统（权限、沙箱、安装和内置模组），脚本引擎同样是 QuickJS |
| `core/…/kmp/mod` | 把模组接到播放器、曲库、平台账号和界面上，模组只拿得到这里给出去的东西。`MetalShader.kt` 把 AGSL 改写成 Metal |
| `app/NeriPlayer/Resources/mod-texts.json` | 模组能改的字：安卓的名字对应 iOS 的文案，由 `tools/mod-texts.py` 生成，改了文案要重新生成 |
| `lan/src/appleJdk` | Java-WebSocket 和 NanoHTTPD 的同名替身，底下是系统的套接字 |
| `core/shared-engine-sources.txt` | 与安卓共用、又要用到引擎或 JDK 替身的源码清单 |
| `core/…/kmp/lan` | 把房间接到播放队列上：谁决定放什么、按什么时刻出声 |
| `sync/src/appleJdk` | 苹果平台没有的 `java.*`、OkHttp、`org.json` 等接口的替身，只实现用到的部分 |
| `tools/webdav-test-server.py` | 同步测试用的本机 WebDAV 服务器 |
| `tools/subsonic-test-server.py` | 调试自建服务器页面用的假服务器，歌单、评分、流派、电台都有 |
| `tools/room-test-server.mjs` | 在本机跑真正的一起听服务端 |
| `tools/make-app-icons.py` | 安卓改了备选图标后，重新生成 iOS 的 |
| `tools/make-sample-covers.py` | 画引导页里那三张示例封面 |
| `tools/readme-picture.swift` | 给截图装上设备边框，合成首页那两张 iOS 图 |
| `app/NeriPlayer/Audio` | AVFoundation 播放引擎、流式缓存、锁屏控制 |
| `app/NeriPlayer/Audio/Room` | 局域网一起听的播放器：按约好的时刻出声，把房主的声音分享出去 |
| `app/NeriPlayer/Audio/Vocal`、`Audio/Lyrics`、`Audio/Models` | 人声分离、歌词对齐、模型的下载和组装 |
| `app/NeriPlayer/Audio/Native` | 音效、分离、对齐用到的 C++，大部分直接编译安卓的源文件 |
| `app/NeriPlayer/Library` | 本地扫描、下载 |
| `app/NeriPlayer/UI` | SwiftUI 界面 |
| `app/NeriPlayerWidgets`、`app/Shared` | 小组件、灵动岛和它们与应用共用的数据 |
| `app/NeriPlayerTests` | Swift 单元测试 |
| `app/harness` | 在 Mac 上静音跑真正的播放引擎，不需要模拟器 |

这里是独立的 Gradle 工程，不影响安卓的构建。

## 构建

先在仓库根目录运行 `git submodule update --init --recursive`：音效引擎、歌词对齐和模组脚本在子模块 `np-submodule/NeriPlayer-Core` 里，没有取下来时 Xcode 会报找不到文件。

需要 Xcode 27.1 或更新版本（折叠屏的接口从这一版才有）、JDK 21。用 Xcode 打开 `app/NeriPlayer.xcodeproj` 直接运行，构建时会先编译 Kotlin 核心。真机运行要在 Signing & Capabilities 里选自己的开发者账号。

小组件和灵动岛的封面靠应用与小组件共用的文件夹（App Group）传数据。用命令行签名、账号里又登记不上这个文件夹时，会报 `doesn't match the entitlements file's value for the com.apple.security.application-groups entitlement`；这时加上 `CODE_SIGN_ENTITLEMENTS=Config/NeriPlayer-Keychain.entitlements`，数据改从两边共用的钥匙串走，小组件照常能用。

### 打成 IPA

发布稳定版和 Nightly 时会一起打包，每次改动 iOS 的代码也会在 [iOS preview](https://github.com/cwuom/NeriPlayer/actions/workflows/ios_ipa.yml) 里打一份。用的都是同一个脚本，本机也能跑：

```bash
python3 .github/scripts/ios_ipa.py build --version "$(git rev-parse --short HEAD).$(date +%m%d%H%M)" --timestamp "$(date +%s)000"
```

在仓库根目录运行，成品在 `ipa-output/`。包里没有苹果的签名，只有一个临时签名，用来告诉 AltStore 这类工具应用需要哪些权限，小组件要靠它才能和应用共用数据。同一个目录里的 `NeriPlayer-iOS-symbols-*.zip` 用来还原崩溃记录里的函数名，不发布，在那次构建的 Artifacts 里能找到。

发布时 iOS 打包失败不会拦住安卓版，那一版就只有 APK。

### 测试

核心可以单独测试，不需要模拟器：

```bash
./gradlew :core:jvmTest :core:macosArm64Test
```

CI 在 [iOS core checks](https://github.com/cwuom/NeriPlayer/actions/workflows/ios_core.yml) 里跑 JVM 那一半，苹果平台那一半在打 IPA 的那台 Mac 上接着跑，下面 `:lan` 的苹果测试也是。`:sync` 和 `:mods` 的在 CI 里只编译、不运行，改了它们用到的代码要在本机跑一遍。

安卓自己的同步和情绪测试也能在苹果平台上跑一遍：

```bash
./gradlew :sync:macosArm64Test
```

局域网一起听也一样，另外还能让安卓用的服务器库和这边的实现互相连一次：两个进程用同一个空文件夹碰头，一个当房主，一个当客人，换过来再跑一遍：

```bash
./gradlew :lan:macosArm64Test :lan:jvmTest
NERI_LAN_SERVE=/tmp/room ./gradlew :lan:jvmTest --rerun --tests '*InteropTest*' &
NERI_LAN_VISIT=/tmp/room ./gradlew :lan:macosArm64Test --rerun --tests '*InteropTest*'
```

模组也一样，用的是安卓自己的测试，只在苹果平台上跑：

```bash
./gradlew :mods:macosArm64Test
```

和真的设备一起听：设备开房间，测试去做客；或者测试拿一首 200 秒的歌开房间，日志里会打印加入用的地址，一分钟内用设备加入：

```bash
NERI_LAN_ROOM=192.168.0.10:47000 ./gradlew :core:macosArm64Test --rerun --info --tests '*LanTogetherTest.visitsARealDevice'
NERI_LAN_AUDIO=/tmp/song.m4a ./gradlew :core:macosArm64Test --rerun --info --tests '*LanTogetherTest.hostsForARealDevice'
```

同步的往返测试需要一个 WebDAV 服务器，没有设置地址时跳过：

```bash
python3 tools/webdav-test-server.py 18766 &
NERI_WEBDAV_URL=http://127.0.0.1:18766 ./gradlew :core:jvmTest --tests '*SyncTest*'
```

一起听的往返测试需要子模块 `np-submodule/NeriPlayer-LTW` 和 `bun`，没有设置地址时跳过：

```bash
bun tools/room-test-server.mjs ../np-submodule/NeriPlayer-LTW 18768 &
NERI_ROOM_URL=http://127.0.0.1:18768 ./gradlew :core:jvmTest --tests '*ListenTogetherTest*'
```

连真实平台的检查默认跳过，设置 `NERI_LIVE=1` 才会运行：

```bash
NERI_LIVE=1 ./gradlew :core:jvmTest --tests '*LiveServicesTest*'
```

## 几个约定

- 播放状态只由 `PlayerController` 决定，Swift 一侧负责出声和显示
- 登录信息只存在钥匙串里，不写数据库和日志
- 界面文案以中文为键，译文在 `Localizable.xcstrings`。新增文案用 `tools/strings.py add` 加英文，再用 `tools/strings.py android` 从安卓取现成的译文，最后用 `tools/strings.py missing 语言` 看还缺哪些；15 种语言都要齐。同一个中文在别的语言里是两个词时另起一个键（例如 `经典图标`），再用 `zh-Hans` 写明显示什么
- 安卓那边新增或拆开共用的文件时，要同步改 `shared-sources.txt`。CI 里的 iOS core checks 会在 JVM 上编译一遍
