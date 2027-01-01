<div align="center">

[English](./README_EN.md) | 中文 | [Türkçe](./README_TR.md)

<img src="icon/readme-banner.svg" width="100%" alt="NeriPlayer" />

<h1>NeriPlayer · 音理音理！</h1>

<h3>各处的歌，放进一个播放器</h3>

<p>
项目名称与图标的灵感来自《星空鉄道とシロの旅》中的角色「风又音理」。
</p>

<p><strong>免费 · 开源 · 没有广告 · 安装包约 23 MB</strong></p>

<p><strong>本项目及维护者不接受任何形式的赞助、捐赠或商业资助。</strong></p>

<p>
  <a href="https://github.com/cwuom/NeriPlayer/releases/latest"><img width="150" alt="下载安卓版" src="https://img.shields.io/badge/%E4%B8%8B%E8%BD%BD%E5%AE%89%E5%8D%93%E7%89%88-4F5B92?style=for-the-badge&logo=android&logoColor=white" /></a>
  &nbsp;
  <a href="#iphone-和-ipad预览版"><img width="160" alt="iOS 预览版" src="https://img.shields.io/badge/iOS_%E9%A2%84%E8%A7%88%E7%89%88-6B7280?style=for-the-badge&logo=apple&logoColor=white" /></a>
  &nbsp;
  <a href="https://github.com/cwuom/NeriPlayer-Desktop/releases/latest"><img width="120" alt="下载电脑版" src="https://img.shields.io/badge/%E4%B8%8B%E8%BD%BD%E7%94%B5%E8%84%91%E7%89%88-6B7280?style=for-the-badge" /></a>
  &nbsp;
  <a href="https://neri.kano.kim"><img width="120" alt="去官网看看" src="https://img.shields.io/badge/%E5%8E%BB%E5%AE%98%E7%BD%91%E7%9C%8B%E7%9C%8B-6B7280?style=for-the-badge" /></a>
</p>

<p>
  <a href="https://github.com/cwuom/NeriPlayer/releases/latest"><img alt="最新稳定版" src="https://raw.githubusercontent.com/cwuom/NeriPlayer/badges/stable-zh.svg" /></a>
  <a href="https://github.com/cwuom/NeriPlayer/releases"><img alt="下载次数" src="https://raw.githubusercontent.com/cwuom/NeriPlayer/badges/downloads-zh.svg" /></a>
  <img alt="支持 Android 9 及以上" src="https://img.shields.io/badge/Android-9%2B-3DDC84?logo=android&logoColor=white" />
  <img alt="iOS 18 及以上，预览版" src="https://img.shields.io/badge/iOS-18%2B%20%E9%A2%84%E8%A7%88%E7%89%88-6B7280?logo=apple&logoColor=white" />
  <a href="https://t.me/ouom_pub"><img alt="Telegram 频道" src="https://img.shields.io/badge/Telegram-@ouom__pub-26A5E4?logo=telegram&logoColor=white" /></a>
</p>

<p>
  🔬 <strong>研究人员：<a href="#研究文档与引用--for-researchers">技术文档、公开代码、模型和引用方式&nbsp;→</a></strong>
</p>

<p>
  <a href="https://doi.org/10.5281/zenodo.25461416"><img alt="逐字歌词对齐 DOI" src="https://img.shields.io/badge/%E9%80%90%E5%AD%97%E6%AD%8C%E8%AF%8D%E5%AF%B9%E9%BD%90-10.5281%2Fzenodo.25461416-1682D4" /></a>
  &nbsp;
  <a href="https://doi.org/10.5281/zenodo.25507511"><img alt="端侧人声分离 DOI" src="https://img.shields.io/badge/%E7%AB%AF%E4%BE%A7%E4%BA%BA%E5%A3%B0%E5%88%86%E7%A6%BB-10.5281%2Fzenodo.25507511-1682D4" /></a>
</p>

<p><img src="docs/images/readme/hero-zh.webp" width="100%" alt="五张手机截图：媒体库、三首歌的播放页和一个歌单，播放页的颜色各不相同" /></p>

<br>

<table>
<tr>
<td width="46%"><a href="#情绪识别进度条的颜色就是这首歌的心情"><img src="docs/images/readme/highlight-mood-zh.webp" width="100%" alt="放大的进度条，高潮处鼓起，带着粉、紫、橙三种颜色" /></a></td>
<td width="54%">
<h3>情绪识别</h3>
<p>进度条的颜色，就是这首歌的心情。鼓起来的地方是高潮，点一下就跳过去。</p>
</td>
</tr>
<tr>
<td width="46%"><a href="#逐字识别手机听一遍歌词一个字一个字亮"><img src="docs/images/readme/highlight-word-zh.webp" width="100%" alt="歌词页动图：日文歌词一个字一个字亮起来，下面是中文翻译" /></a></td>
<td width="54%">
<h3>逐字识别</h3>
<p>手机自己听一遍，普通歌词也能跟着歌声，一个字一个字亮起来。</p>
</td>
</tr>
<tr>
<td width="46%"><a href="#卡拉-ok想唱就把人声关掉"><img src="docs/images/readme/highlight-karaoke-zh.webp" width="100%" alt="卡拉 OK 面板，人声 0%，伴奏 100%" /></a></td>
<td width="54%">
<h3>卡拉 OK</h3>
<p>想唱哪首都行。人声关掉，伴奏留下，两边音量各调各的。</p>
</td>
</tr>
<tr>
<td width="46%"><a href="#和朋友一起听一个人切歌大家一起换"><img src="docs/images/readme/highlight-cloud.svg" width="100%" alt="一部手机和一台电脑连着同一片云，封面同时从一首歌换成另一首" /></a></td>
<td width="54%">
<h3>和朋友一起听</h3>
<p>隔得再远，也能进同一个房间。一个人切歌，大家一起换。</p>
</td>
</tr>
<tr>
<td width="46%"><a href="#局域网一起听奔着-0-延迟几台设备一起出声"><img src="docs/images/readme/highlight-lan.svg" width="100%" alt="两部手机和一台平板放着同一首歌，音柱同起同落" /></a></td>
<td width="54%">
<h3>局域网一起听，奔着 0 延迟</h3>
<p>几台设备连着同一个 Wi-Fi，先对好时间，再约定同一刻一起出声。</p>
</td>
</tr>
<tr>
<td width="46%"><a href="#同步换一台设备歌单还是那份"><img src="docs/images/readme/highlight-sync.svg" width="100%" alt="红心从手机飞进自己的文件夹，再飞到电脑上" /></a></td>
<td width="54%">
<h3>多设备同步</h3>
<p>歌单、收藏和听歌统计，手机和电脑上是同一份，存在你自己的 GitHub 或网盘里。</p>
</td>
</tr>
<tr>
<td width="46%"><a href="#模组给播放器加点自己的东西"><img src="docs/images/readme/highlight-mods-zh.webp" width="100%" alt="播放页的进度条，身后几盏孔明灯正慢慢升起" /></a></td>
<td width="54%">
<h3>模组</h3>
<p>让播放页下雪，过节换图标，再接一个自己的音源，用起来和自带的一样。它能碰什么由你定。</p>
</td>
</tr>
</table>

<p><a href="#下载安装">怎么安装</a> &nbsp;·&nbsp; <a href="#歌词页大字逐字点亮翻译跟在下面">歌词页</a> &nbsp;·&nbsp; <a href="#各处的歌排在一起听">多个来源一个队列</a> &nbsp;·&nbsp; <a href="#手机里的歌选个文件夹就整理好了">整理本地曲库</a> &nbsp;·&nbsp; <a href="#歌单想怎么排就怎么排">歌单自定义顺序</a> &nbsp;·&nbsp; <a href="#电视和车机各有一套单独的界面">电视和车机</a></p>

<p><sub>歌曲的音频只在手机上处理，不会上传。</sub></p>

</div>

## 研究文档与引用 / For Researchers

NeriPlayer 里和研究有关的部分都有独立的技术文档，中英双语，采用 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)。各篇写明方法、参数来源、实验结果、失败的尝试和局限，每个数字都标了出处。建议从[索引页](./docs/research/README.md)读起。

**三项可以单独使用的工作，代码和数据都已公开：**

- **端侧逐字歌词对齐**<br>
  为已有歌词补出每个字的演唱时间，支持普通话、粤语、日语和英语。两个 1.84 M 参数的声学模型直接处理混音，再做整首动态规划和逐行可信度判断。JamendoLyrics 英文 20 首上，单个模型 `nla-t-v2` 的逐词起点中位误差为 0.045 s，94.7% 的词误差不超过 0.3 s（其中 6 首曾用于调参）<br>
  [文档](./docs/research/lyrics-alignment.md) · [代码](https://github.com/cwuom/neri-lyric-alignment) · [模型](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3) · [DOI](https://doi.org/10.5281/zenodo.25461416)
- **端侧实时人声分离**<br>
  卡拉 OK 模式的两档分离模型、流式调度、CPU、NPU 与 GPU 推理及能耗实测。MUSDB18-HQ 50 首测试曲上，整曲人声 SDR 均值为 7.64 dB（标准）和 10.90 dB（极致）<br>
  [文档](./docs/research/vocal-separation.md) · [代码](https://github.com/cwuom/neri-vocal-separation) · [模型](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v5) · [DOI](https://doi.org/10.5281/zenodo.25507511)
- **质量门禁与 NeriGuard**<br>
  NeriPlayer 的门禁检查模块边界、复杂度和测试覆盖率。独立工具 NeriGuard 检查测试是否变弱、门禁是否放宽，并交叉运行新旧代码和测试。研究涵盖 262 个带单元测试的修复，其中 160 个（61%）有测试在旧代码上复现了 PR 标题所述的问题。未能复现也不代表修错了。<br>
  [文档](./docs/research/test-integrity.md) · [代码与数据](https://github.com/cwuom/NeriGuard) · [案例](https://github.com/cwuom/NeriGuard/blob/main/docs/case-studies.md)

**其他文档：**

| 文档 | 内容 |
| :--- | :--- |
| [Android 模组系统（MOD）](./docs/research/mod-system.md) | 脚本隔离、权限检查、模组与播放器的交互及运行开销 |
| [数据同步](./docs/research/data-sync.md) | 基于 GitHub / WebDAV 的归档式同步与冲突处理 |
| [曲库管理](./docs/research/saf-download-storage.md) | 存储访问框架上的下载、添加歌曲、扫描与可恢复的目录迁移 |
| [同步播放](./docs/research/synchronized-playback.md) | 在线“一起听”与局域网同步播放的校时和起播对齐 |
| [USB 独占输出](./docs/research/usb-exclusive-output.md) | 用户态 USB Audio Class 1/2 驱动、异步反馈与重采样 |
| [音乐情绪与高潮点](./docs/research/music-emotion-recognition.md) | 基于声学特征和歌词的情绪估计与高潮片段定位 |
| [音频 DSP](./docs/research/audio-dsp.md) | 原生音效引擎（均衡、压缩、限幅、混响等）与逐曲响度均衡 |
| [基准汇总](./docs/benchmarks/README.md) | 各篇主要测量结果的汇总与测试环境 |
| [资源来源与许可范围](./docs/research/resources-and-licensing.md) | 代码、模型权重、训练数据、图标与文档各自的许可 |

**引用方式**：引用本项目请使用根目录的 [`CITATION.cff`](./CITATION.cff)，GitHub 页面右侧的 “Cite this repository” 可以生成 APA 和 BibTeX。用到歌词对齐或人声分离的方法、模型时，请同时引用上面对应的 DOI；用到测试可信度的规则或数据时，请同时引用 NeriGuard。现成的 BibTeX 条目在[引用方式](./docs/research/README.md#引用方式)里，引用具体数字时请写明文档名和提交号。

## 下载安装

1. 打开[最新稳定版](https://github.com/cwuom/NeriPlayer/releases/latest)页面，在下方的 **Assets** 里找到文件名带 **`arm64-v8a`**、以 `.apk` 结尾的那个，点一下下载，大约 23 MB。
2. 点开下载好的文件安装。系统问要不要允许安装未知来源的应用时，选允许。
3. 打开应用，跟着引导选好语言和界面，连上常用的平台，就可以听歌了。平台可以先跳过，以后再连。

需要 Android 9 或更高版本，手机、平板、折叠屏、[电视和安卓车机](#电视和车机各有一套单独的界面)都能装。上面那个装不上的话，按设备换一个：

| 你的设备 | 下载文件名带这个的 |
| :--- | :--- |
| 近几年的手机和平板 | `arm64-v8a` |
| 很老的 32 位手机、不少电视和电视盒子 | `armeabi-v7a` |
| 电脑上的安卓模拟器、Intel 处理器的 Chromebook | `x86_64`，还不行就换 `x86` |

以后更新不用再来这里，在应用里打开「设置 → 关于 → 软件更新」就行；连不上 GitHub 时，可以在同一页开启第三方代理。想抢先试新功能，可以看[其他版本](./docs/user-guide.md#安装与其他版本)。

**电脑上也能用。** Windows、macOS 和 Linux 请到 [NeriPlayer Desktop](https://github.com/cwuom/NeriPlayer-Desktop) 下载。

### iPhone 和 iPad（预览版）

> [!WARNING]
> iOS 版是预览版，**还没有经过充分测试**，可能会闪退，也可能有功能不正常，重要的歌单请先备份。遇到问题请[及时反馈](https://github.com/cwuom/NeriPlayer/issues/new?template=ios-bug-report.yml)，写上设备型号、系统版本和应用版本。

安卓上的主要功能基本都有：各平台的歌、逐字歌词、卡拉 OK、情绪识别、一起听、同步和模组。哪些地方和安卓不一样，列在 [iOS 说明](./ios/README.md#和安卓不一样的地方)里。

<p align="center"><img src="./docs/images/readme/ios-phone-zh.webp" width="900" alt="iPhone 上的 NeriPlayer：首页、播放页、逐字歌词，以及带情绪分析的听歌统计"></p>

**折叠屏 iPhone Duo 是专门适配过的，合上、展开、半折各有各的排版：**

<p align="center"><img src="./docs/images/readme/ios-duo-zh.webp" width="900" alt="iPhone Duo 上的 NeriPlayer：合上时看封面和按键，展开时左边封面、右边歌词，半折立在桌上时上半屏歌词、下半屏按键"></p>

- **合上**：外屏上什么都能做，按键收在右侧，单手够得着。
- **展开**：播放页沿折痕分成两边，左边封面和按键，右边整屏歌词；歌单和专辑从两列变成四列。
- **半折立在桌上**：上半屏看封面或歌词，下半屏放按键，折痕上不放东西，跟着唱、做饭时看歌词都方便。

开合的时候歌不会断，还停在刚才那一页。

需要 iOS 18 或 iPadOS 18 以上。它没有上架 App Store，要用自己的 Apple ID 签名后才能装：

1. 打开[发布页](https://github.com/cwuom/NeriPlayer/releases)，在最近一个版本的 **Assets** 里，下载文件名带 **`iOS-preview`**、以 `.ipa` 结尾的那个。
2. 用 [AltStore](https://altstore.io)、[SideStore](https://sidestore.io) 或 [Sideloadly](https://sideloadly.io) 把它装到设备上，按工具的提示登录自己的 Apple ID。
3. 打不开的话，先到系统的「设置 → 通用 → VPN 与设备管理」里信任自己的 Apple ID，再到「设置 → 隐私与安全性」里打开「开发者模式」。

免费的 Apple ID 签一次能用 7 天，到期前在同一个工具里续签，歌单和设置都会留着。iOS 版不能在应用里更新，有新版本时用同样的办法再装一次。

## 第一次用，从这里开始

| 你想做什么 | 怎么做 |
| :--- | :--- |
| 听手机里已有的歌 | 打开「媒体库 → 本地 → 文件夹」，添加音乐文件夹，或者扫描整个设备。不用登录 |
| 听网易云音乐、哔哩哔哩 | 在「设置 → 账号」里登录，自己的歌单和收藏会出现在「媒体库」，想听别的就去「探索」搜 |
| 听 YouTube Music | 在「设置 → 语言与内容」把「使用地区」设为「海外」。公开的歌不用登录，网络要能连上 YouTube |
| 把别处的歌单搬过来 | 先复制歌单文字（每行一首）或歌单链接，再到「媒体库 → 本地 → 歌单」，点新建歌单旁边的剪贴板图标 |
| 连自己的 Navidrome | 在「设置 → 账号 → 音乐服务器」填地址和账号。这个功能还是预览版，[详细步骤在这里](./docs/user-guide.md#连接音乐服务器) |
| 换手机，或者几台设备一起用 | 在「设置 → 备份与恢复」里导出备份，或者打开自动同步 |

## 用起来是什么样

### 首页：接着上次听，或者换点新的

打开应用，最近听过的歌单排在最上面，点一下就接着听。往下是每日推荐、私人漫游、私人雷达和推荐歌单，想听点新的就从这里挑。

<p align="center"><img src="docs/images/readme/home-zh.webp" width="640" alt="两张首页的图，都换上了圣诞图标：左边是继续播放、每日推荐和私人漫游，右边是往下滑看到的私人雷达和雷达歌单" /></p>

- **懒得挑歌**：每日推荐点「播放全部」就开始，私人漫游选个心情或场景就会一直放下去。登录网易云音乐后，这两张卡片才会出现
- **栏目自己排**：在「设置 → 首页与媒体库」里调整顺序，不想看的可以隐藏
- **过节会换装**：图里是圣诞的样子。到了节日，标题、问候语和底栏图标会自动换上，不喜欢就在「设置 → 模组」里关掉「节日」

### 各处的歌，排在一起听

想听的歌常常散在好几个应用里。在 NeriPlayer 里，上一首来自网易云音乐，下一首来自哔哩哔哩，再下一首是存在手机里的无损文件，都可以排进同一个队列连着放。收藏、歌词、音效和播放页也只有一套，不用为了一首歌换应用。

<img src="docs/images/readme/sources-zh.svg" width="100%" alt="示意图：网易云音乐、哔哩哔哩、YouTube Music、自己的音乐服务器和手机里的文件，五个来源的歌连到同一个播放队列" />

- **找歌**：在「探索」里选平台搜索，别人发来的分享链接直接粘贴进去也能打开
- **听歌识曲**：不知道歌名，就点「探索」右上角的麦克风，让手机听几秒；也能认别的应用里正在放的歌和手机里的录音
- **排队**：点「接下来播放」就能插队，队列里的歌拖一下就换位置
- **混着收藏**：自己建的歌单里，平台上的歌和本地的歌可以放在一起
- **放不了有办法**：网易云音乐的歌放不出来时，会先换低一点的音质再试。打开「播放源兜底」后，还会去别的来源找同一首

### 手机里的歌，选个文件夹就整理好了

不用登录，也不用联网。选一个音乐文件夹，或者扫描整个设备，歌就会按文件夹、歌手和专辑分好，每一种都能搜索和排序。

<img src="docs/images/readme/library-zh.webp" width="100%" alt="媒体库的三张截图：按文件夹、按歌手、按专辑浏览手机里的歌" />

- **放进新歌会自己出现**：导入过一次以后，新加的、改过的、删掉的文件都会自动更新
- **歌词和封面一起配**：缺歌词、缺封面的歌可以批量匹配，结果写进歌曲文件，换别的播放器也看得到
- **信息不对就改**：歌名、歌手、封面和歌词都能自己编辑
- **不动你的文件**：从媒体库里移除一首歌，手机里的文件还在

### 歌单想怎么排，就怎么排

点一下多选，按住歌曲右边的把手上下拖，就能排成自己想要的顺序。懒得拖，就按歌名、歌手、专辑、时长、添加时间来排，或者按播放次数、收听时长、最近播放来排，正着倒着都行。排满意了可以存成自定义顺序，也能从 txt 或 csv 文件导入顺序。

<img src="docs/images/readme/order-zh.webp" width="100%" alt="左边是多选时的歌单，每首歌右边有拖动的把手；右边是排序方式，有自定义顺序、歌名、歌手、专辑、播放次数等选项" />

别处的歌单也搬得过来：粘贴一段歌单文字，应用会去网易云音乐和哔哩哔哩找对应的歌，导入前可以先试听、换音源。

加歌、删歌、排序、改名，每一步都有记录。手滑删掉的歌点「撤销」就能找回来，也可以直接退回到某一步之前。

<img src="docs/images/readme/playlists-zh.webp" width="100%" alt="三张截图：导入歌单完成、歌单操作记录、歌单页面" />

### 歌词页：大字逐字点亮，翻译跟在下面

点一下播放页下面的歌词按钮，整个屏幕都留给歌词。唱到哪个字，哪个字就亮起来，前后几句自动变淡，背景跟着封面的颜色慢慢流动。

<img src="docs/images/readme/lyrics-page-zh.webp" width="100%" alt="歌词页动图：左边是手机全屏歌词，日文歌词逐字点亮，下面一行是中文翻译；右上是放大的当前几句，右下是平板横屏的播放页" />

- **翻译和音译随手换**：翻译跟在原文下面一行。歌词带音译的话，点左下角的「译」可以换成音译，也可以都收起来
- **点哪一句，就从哪一句开始放**，长按还能分享
- **字号和行距自己调**：原文和翻译的字号分开调，看不清就放大；行与行挤在一起，就把行距拉开
- **歌词自动找**：按你的偏好从网易云音乐、酷狗、QQ 音乐、LRCLIB 和 AMLL 里选。选错了可以手动换，也能自己改
- **对不上也有办法**：可以手动挪时间，也可以点「自动校准」，让手机听一遍再对齐

平板横过来，左边是封面，右边一直是完整歌词。悬浮窗、状态栏和车机上也能看歌词。

### 逐字识别：手机听一遍，歌词一个字一个字亮

很多歌词只标了每一句什么时候开始，有的连时间都没有，唱起来只能整句一起亮。NeriPlayer 会让手机把这首歌听一遍，找出每个字是什么时候唱的，歌词就能跟着声音一个字一个字亮起来。

<img src="docs/images/readme/word-timing-zh.svg" width="100%" alt="示意图：普通歌词整句只有一个开始时间，手机听过以后，“无论从哪里来的歌”的每个字都有自己的时间" />

- **支持中文（包括粤语）、英文和日文**，歌词没有时间也能用
- **很快**：在一加 15 上，一首 4 分钟的歌大约 1.3 秒就能处理完
- **拿不准就不硬来**：没把握的句子保持整行显示
- **离线可用**：第一次要下载约 9 MB 的模型，没装过卡拉 OK 的话还要约 4 MB 的运行库，之后不用联网

在「设置 → AI 功能 → 自动对齐逐字歌词」里打开，之后放歌时会自动处理。它只负责对时间，歌词本身还是要有的。想知道是怎么做到的，看[技术文档](./docs/research/lyrics-alignment.md)。

### 情绪识别：进度条的颜色，就是这首歌的心情

进度条上的彩色不是装饰。每种情绪都有固定的颜色，比如动感是橙色，伤感是蓝色，安静是青色。最高的那处是主高潮，正中间是这首歌最主要的情绪，两边是其他情绪；矮一些的是另外几处高潮。点任意一处，就从那一段的开头放。

形状也跟着情绪走：激昂的歌起得陡，舒缓的歌低而宽。

<img src="docs/images/readme/mood-zh.webp" width="100%" alt="左边是两首歌放大后的进度条，高潮处鼓起并带有颜色；右边是播放统计里的音乐情绪，每种情绪一个颜色" />

想看自己平时听的都是什么心情，打开「播放统计」，点一种情绪就能看到对应的歌。识别默认开启，会先参考网易云音乐的标注，再用手机自己的分析补充，也可以改成只用本机分析。情绪是估计出来的，和你的感受不一定一样。做法写在[技术文档](./docs/research/music-emotion-recognition.md)里。

### 卡拉 OK：想唱，就把人声关掉

在播放页点一下麦克风，歌曲就会分成人声和伴奏，两边音量各调各的。整个过程都在手机上完成，边放边处理，音频不会上传。第一次用要下载模型，标准的那个约 30 MB。做法见[技术文档](./docs/research/vocal-separation.md)。

平时听歌，音效有 29 个预设和 10 段均衡器，也能导入 AutoEQ 的耳机校正。有外接解码器可以开 USB 独占，家里有支持 DLNA 的音箱或电视，也可以直接投过去。

<img src="docs/images/readme/sound-zh.webp" width="100%" alt="左边是卡拉 OK 面板，人声 0%、伴奏 100%；右边是十段均衡器的曲线" />

### 和朋友一起听：一个人切歌，大家一起换

开一个云端房间，把邀请发给朋友，就能一起听同一首歌。播放、暂停、切歌和进度都会跟着对上，手机和电脑可以进同一间。听众能不能操作由房主决定，中途断线了会自己连回来。

<img src="docs/images/readme/together-cloud-zh.svg" width="100%" alt="动态示意图：你的手机和朋友的电脑在同一个云端房间，手机上点下一首，两边的封面和歌名同时换掉" />

### 局域网一起听：奔着 0 延迟，几台设备一起出声

家里的手机、平板连着同一个 Wi-Fi，就能凑成一套音响。这里不是一台先放、其他几台在后面追，而是先把每台设备的时间对齐，等所有人都备好了歌，再约定同一刻一起开始。

<img src="docs/images/readme/together-lan-zh.svg" width="100%" alt="动态示意图：房主的平板把歌传给四部手机，每台依次显示“准备好了”，到了约好的同一刻，五台设备的声波从同一条线开始" />

- **加入的人不用登录**：同一个 Wi-Fi 下会自动发现房间，也可以输入地址进来，最多 16 台设备
- **一台有歌，大家都能听**：音频、封面和歌词由房主的设备直接传给其他设备，存在手机里的歌也可以
- **音量各调各的**：能一起调，也能单独调某一台
- **听着有先后就微调**：手机、音箱和蓝牙设备自己的延迟各不相同，可以手动提前或推后一点补上

0 延迟是我们的目标，扬声器之间实际差多少还没有测过。怎么对齐、误差可能来自哪里，都写在[技术文档](./docs/research/synchronized-playback.md)里。

### 同步：换一台设备，歌单还是那份

打开同步后，歌单、收藏、最近播放和听歌统计，在手机、平板和电脑上是同一份。改动几秒后就会自动上传，另外几台下次同步时就能收到。

<img src="docs/images/readme/sync-zh.svg" width="100%" alt="动态示意图：手机上点了红心，红心先进入你自己的 GitHub 或 WebDAV 仓库，再出现在电脑和平板上" />

- **存在你自己那里**：放进你自己的 GitHub 仓库，或者支持 WebDAV 的网盘，不经过开发者的服务器
- **两边都改过也不怕**：会把几台设备的改动合到一起，不是谁后传就盖掉谁
- **只同步记录，不传音乐文件**
- **网易云音乐的收藏也能两边同步**：登录后可以单独打开

在「设置 → 备份与恢复」里打开，几台设备都要先更新到最新版本。同步文件没有加密，请放在私有的仓库里。做法见[技术文档](./docs/research/data-sync.md)。

### 电脑上接着听

[NeriPlayer Desktop](https://github.com/cwuom/NeriPlayer-Desktop) 支持 Windows、macOS 和 Linux。打开同步后，它和手机共用一份歌单，也能进同一个房间一起听。

<img src="docs/images/readme/desktop-zh.webp" width="100%" alt="电脑版首页：最上面是私人漫游和每日推荐两张卡片，下面是推荐的歌和歌单，左边侧栏列着自己的歌单，底部是播放栏" />

- **打开就有得听**：首页最上面是「私人漫游」和「每日推荐」。漫游选个心情或场景，就会一直放下去；每日推荐点哪张封面，就从哪首开始。登录网易云音乐后，这两张卡片才会出现
- **歌单一直在手边**：自己建的歌单都列在左边，点一下就打开。侧栏可以拖宽，也可以收成一列图标
- **首页自己排**：点右上角的「调整栏目」，拖动就能换位置，不想看的栏目可以隐藏

<img src="docs/images/readme/desktop-more-zh.webp" width="100%" alt="左边是电脑版播放页，大字歌词逐字点亮，下面带翻译；右边是深色界面下的歌单页，正在播放的歌整行高亮" />

- **歌词看得清楚**：播放页一边是封面，一边是大字歌词，歌词带逐字时间时会一个字一个字亮起来。打开「桌面歌词」，歌词还能浮在别的窗口上面
- **不用切回播放器**：键盘上的媒体键可以直接切歌，关掉窗口后音乐默认会在托盘里继续放。想用别的组合键，可以在「设置 → 快捷键」里启用全局快捷键

### 电视和车机：各有一套单独的界面

装的是同一个安装包，应用认出电视或安卓车机后，会自动换成对应的界面。

<img src="docs/images/readme/tv-zh.webp" width="100%" alt="电视界面。左边是播放页，大封面旁边的歌词逐字点亮，下面带翻译，遥控器停在暂停按钮上；右边是首页，上面是正在播放的歌，下面是媒体库里的专辑封面" />

- **电视上，拿着遥控器就能用**：打开应用，光标就停在播放按钮上，按一下就有声音。选到哪里，哪里就亮起来，坐在沙发上也看得清
- **登录不用打字**：登录网易云音乐和哔哩哔哩时，用手机扫一下电视上的二维码就行。同步要填的令牌、服务器地址，也能扫码后在手机上输入
- **一样能用模组和音源**：扫一下码，在手机上选好文件，电视就装上了，洛雪音源的脚本也行

<img src="docs/images/readme/car-zh.webp" width="100%" alt="三种形状的车机屏幕。横屏左边是播放器，右边是逐字点亮的歌词；下面的超宽屏右边是媒体库；竖屏上面是专辑，播放器停在底部" />

- **车机上，播放器一直在眼前**：翻歌单、看歌词的时候，切歌和暂停的按钮都不会消失。按钮和字都放大了，点一下就行，自己装的音源也能用
- **开车时换成驾驶模式**：只剩几个大按钮和点一下就放的歌单，想听什么也可以直接说
- **横屏、竖屏、超宽屏都合适**：横着的屏幕，播放器停在左边；竖着的屏幕，播放器停在底部

能不能在车机上装第三方应用，由车厂决定。应用认错了设备，可以在「设置」的「界面」里改回来。

### 轻量、流畅、可靠

安装包约 23 MB。卡拉 OK 和逐字识别的模型用到时才下载，不用就不占地方。应用里没有广告，也没有统计和崩溃分析的 SDK。

- **照顾到不同的手机**：第一次打开时会看一下手机配置，推荐合适的动效。配置低一些的手机选「轻盈」，优先保证流畅和续航。开了省电模式，或者手机烫得厉害时，耗电的特效会自动关掉
- **歌多也不用等**：打开应用先显示上次的曲库，再在后台核对。在一加 15 上，核对一个下载了 1,000 首歌的目录用了 0.7 到 1.9 秒
- **锁屏后接着放**：在模拟器里锁屏连放 20 分钟，没有中断，平均只用了一个 CPU 核心的 1.7% 左右。把可用内存压到 350 MB 以下、4 个核心占满，再放 6 分钟，也没有断音
- **断了能接上**：下载中断会接着下，重新打开应用会回到上次的歌和进度。没有网络时，自动只用下载好的和缓存过的歌
- **出错有退路**：万一闪退，下次会进入安全模式，可以先把歌单和配置导出来
- **更新省流量**：优先下载增量包，安装前会校验文件

测试条件和更多结果见[基准汇总](./docs/benchmarks/README.md)，锁屏播放的测试记录在 [#714](https://github.com/cwuom/NeriPlayer/pull/714)。

### 两套界面，换着用

「简洁」有一层透光的液态玻璃底栏，「Material You」的颜色跟着壁纸或封面走。两套功能完全一样，都有浅色和深色。背景图、主题色、界面大小和应用图标也能自己换。

<img src="docs/images/readme/themes-zh.webp" width="100%" alt="左边两张是简洁风格的浅色和深色界面，右边两张是 Material You 风格的浅色和深色界面" />

### 模组：给播放器加点自己的东西

播放页可以下雪，底栏可以换上节日图标，首页可以整个换成自己的，也可以接入一个自己写的音源。这些都由模组来做。一个模组就是一个 `.zip` 或者 `.js` 文件，装好打开开关就生效。

<img src="docs/images/readme/mods-zh.webp" width="100%" alt="三张播放页，各开了一个自带的模组：极光、孔明灯、星空" />

- **自带 11 个**：飘雪、极光、星空、落樱、烟花、孔明灯，还有到了节日自动换图标的「节日」。雪量、颜色这些都能调
- **兼容洛雪音源脚本**：已经有洛雪音乐助手的自定义源，从文件或链接导入就能用。应用不附带也不推荐具体的脚本
- **接进来的音源，和自带的一样用**：搜索、歌手页、专辑、评论和自己的音质档位都能有，红心和歌单跟着账号同步。只能试听、要会员的歌，它会直接告诉你原因
- **不只是换外观**：拖动封面怎么切歌，双击歌词做什么，手机怎么震，低音和混响调多少，要不要加一个自己的页面，都可以交给模组。[41 个示例](./docs/mod/README.md#示例)拿来就能装
- **权限由你定**：能访问哪些网站、能不能改歌词，安装前一项项列出来，不想给的可以关掉。模组单独运行在一个没有联网和文件权限的进程里，拿不到你的登录信息。装好以后做过什么，「执行轨迹」里都看得到
- **手机上就能写**：新建模组时一步步带着你走，写的时候有补全和检查，也可以让 AI 来写。改完保存，马上看到变化。内容多了可以分成几个文件，连图片和翻译一起导出成一个 ZIP 发给别人

装别人写的模组只要三步：打开「设置 → 模组」，点「从文件安装」或「从链接安装」，看过它要的权限，再点安装。

在 Android 15 模拟器上用调试包做了 14 对冷启动测试。与全部关闭相比，开启 8 个模组时，主线程的 CPU 时间没有可测的增加。测试方法和进程何时退出见[模组系统技术说明](./docs/research/mod-system.md)。怎么用看[使用手册](./docs/user-guide.md#使用模组)，想自己写看[模组开发文档](./docs/mod/README.md)。

### 还有这些

- **私人漫游和心动模式**：不想选歌的时候，让它接着往下放
- **下载**：各平台的歌都能存到自己选的文件夹，断网也能听
- **睡眠定时器**：可以倒计时，也可以放完这首或整个歌单再停
- **桌面小组件和 Android Auto**：不用打开应用也能切歌，开车时在车机上操作
- **播放统计**：看看自己最常听谁、什么时候在听
- **评论**：网易云音乐和哔哩哔哩的评论，边听边看

每项功能的详细说明都在[使用手册](./docs/user-guide.md)里。

## 常见问题

**要花钱吗？**<br>
不用。应用免费，没有广告，也不接受任何形式的捐赠和赞助。

**能听会员歌曲吗？**<br>
看你自己账号的权限。NeriPlayer 不提供音乐内容，也不提供绕过付费、DRM 或地区限制的办法。

**一定要登录吗？**<br>
不用。本地的歌和 YouTube Music 的公开内容不登录就能听。网易云音乐和哔哩哔哩不登录的话，搜索、歌单和播放可能会受限。

**我的账号和听歌记录会传到哪里？**<br>
默认都只存在你的手机里，应用里没有广告、统计和崩溃分析 SDK。打开同步后，歌单和统计只会写进你自己的 GitHub 仓库或 WebDAV，不经过开发者的服务器，不过远端文件没有加密，请放在私有的地方。完整说明见[隐私与数据](./docs/user-guide.md#隐私与数据)。

**洛雪的音源怎么导入？**<br>
打开「设置 → 模组 → 洛雪音源」，从文件或链接导入，「探索」里就会多出它的标签。应用不附带音源脚本，也不推荐具体的脚本。

**别人写的模组安全吗？**<br>
模组拿不到你在网易云音乐、哔哩哔哩这些平台的登录信息，也读不到手机里的文件，要用的每一项权限都得你同意。不过能联网的模组，可以把你让它看到的内容发出去，所以只装信得过的，用不上的权限就关掉。[怎么判断](./docs/user-guide.md#使用模组)

**切到后台，音乐停了怎么办？**<br>
多半是系统为了省电把应用停掉了。请在系统设置里允许 NeriPlayer 后台运行，并把电池优化改成不限制。

**有 iOS 版吗？**<br>
有[预览版](#iphone-和-ipad预览版)，iPhone 和 iPad 都能装。它还没有经过充分测试，遇到问题请[及时反馈](https://github.com/cwuom/NeriPlayer/issues/new?template=ios-bug-report.yml)。

**遇到问题找谁？**<br>
怎么用、怎么设置，到 [Discussions](https://github.com/cwuom/NeriPlayer/discussions/categories/q-a) 提问。确定是出错了，就提交 [Issue](https://github.com/cwuom/NeriPlayer/issues)，写上手机型号、系统版本、应用版本和出错前做了什么，[附上日志](./docs/user-guide.md#问题反馈)会更快找到原因。iOS 预览版的问题请用[这个表单](https://github.com/cwuom/NeriPlayer/issues/new?template=ios-bug-report.yml)。提问前也可以先翻翻[已知问题](./docs/user-guide.md#已知问题与能力边界)。

> [!IMPORTANT]
> 本项目仅供学习与研究使用，请勿用于非法用途。请只在你拥有权利、授权或平台规则允许的范围内访问、播放或保存内容。
>
> 项目不提供媒体内容、密钥、规避付费 / DRM / 地区限制的方案，也不提供公共云端曲库、媒体代理或再分发服务。

## 给开发者

- **自己编译、提交代码**：[贡献指南](./CONTRIBUTING.md)、[实现概览](./docs/implementation.md)、[架构速查](./docs/architecture/README.md)
- **编译 iOS 版**：[iOS 说明](./ios/README.md)
- **写模组**：[模组开发文档](./docs/mod/README.md)，从最小的例子到权限、发布和兼容性约定
- **自建一起听服务端**：[部署说明](./docs/user-guide.md#一起听服务端部署)

**应用本身不再接受新平台的适配**，请不要为接入新的音乐平台提交 PR。自己要用的音源可以写成模组，不用改应用。

接下来想做的有视频播放，以及现有平台的更多账号功能。欢迎围绕现有功能提 Issue 和 PR，也欢迎把用起来的感受告诉我们。

## 鸣谢与许可

NeriPlayer 离不开 [Media3](https://github.com/androidx/media)、[FFmpeg](https://github.com/FFmpeg/FFmpeg)、[accompanist-lyrics](https://github.com/6xingyv/accompanist-lyrics-ui)、[ExecuTorch](https://github.com/pytorch/executorch)、[Miuix](https://github.com/compose-miuix-ui/miuix) 等许多开源项目，完整名单见[鸣谢](./docs/acknowledgements.md)。

项目以 [GPL-3.0](./LICENSE) 发布，可以自由使用、修改和分发，分发修改版时也要遵守 GPL-3.0。部分自有 Native 源码另有[替代授权](./modules/native/src/main/cpp/README.md)，第三方代码见 [THIRD_PARTY_LICENSES.md](./THIRD_PARTY_LICENSES.md)。

<div align="center">

<a href="https://trendshift.io/repositories/23906" target="_blank"><img src="https://trendshift.io/api/badge/repositories/23906" alt="cwuom%2FNeriPlayer | Trendshift" width="250" height="55" /></a>
<a href="https://trendshift.io/repositories/23906?utm_source=trendshift-badge&amp;utm_medium=badge&amp;utm_campaign=badge-trendshift-23906" target="_blank" rel="noopener noreferrer"><img src="https://trendshift.io/api/badge/trendshift/repositories/23906/daily?language=Kotlin" alt="cwuom%2FNeriPlayer | Trendshift" width="250" height="55" /></a>
<a href="https://trendshift.io/repositories/23906?utm_source=trendshift-badge&amp;utm_medium=badge&amp;utm_campaign=badge-trendshift-23906" target="_blank" rel="noopener noreferrer"><img src="https://trendshift.io/api/badge/trendshift/repositories/23906/weekly?language=Kotlin" alt="cwuom%2FNeriPlayer | Trendshift" width="250" height="55" /></a>

<a href="https://www.star-history.com/?repos=cwuom%2Fneriplayer&type=timeline&legend=bottom-right">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&theme=dark&legend=bottom-right" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&legend=bottom-right" />
    <img alt="Star 数量变化" width="720" src="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&legend=bottom-right" />
  </picture>
</a>

<img src="https://moe-counter.lxchapu.com/:neriplayer?theme=moebooru" alt="访问计数" />

</div>
