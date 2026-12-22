[English](./README_EN.md) | [中文](./README.md) | [Türkçe](./README_TR.md)

<h1 align="center">NeriPlayer (音理音理!)</h1>

<div align="center">

<h3>✨ 聚合多平台音源、本地曲库、自建音乐服务器（预览版）与逐字歌词的原生 Android 音频播放器 🎵</h3>

<p><strong>🖥️ 在找 PC 端吗？ <a href="https://github.com/cwuom/NeriPlayer-Desktop">前往 NeriPlayer Desktop 仓库 →</a></strong></p>

<p><strong>🔬 研究人员：<a href="#研究文档与引用--for-researchers">研究文档、推荐阅读与引用方式 →</a></strong></p>

<p>
  <a href="https://github.com/cwuom/NeriPlayer/releases">
    <img alt="Downloads" src="https://img.shields.io/github/downloads/cwuom/NeriPlayer/total?style=social" />
  </a>
  <a href="https://github.com/cwuom/NeriPlayer/releases/latest">
    <img alt="Stable release" src="https://img.shields.io/github/v/release/cwuom/NeriPlayer?label=Release" />
  </a>
  <img alt="Android 9+" src="https://img.shields.io/badge/Android-9%2B-3DDC84?logo=android&logoColor=white" />
  <a href="https://t.me/ouom_pub">
    <img alt="Telegram" src="https://img.shields.io/badge/Telegram-@ouom__pub-blue" />
  </a>
  <a href="https://t.me/neriplayer_ci">
    <img alt="CI Builds" src="https://img.shields.io/badge/CI_Builds-@neriplayer__ci-orange" />
  </a>
</p>

<p>
  <img src="icon/readme-banner.svg" width="100%" alt="NeriPlayer — Modern Music Player" />
</p>

<p>
项目名称与图标的灵感来自《星空鉄道とシロの旅》中的角色「风又音理」。
</p>

<p>
原生 Android 应用，支持 Android 9 (API 28) 及以上设备，
围绕「多源探索、在线播放、本地可控、数据自持」打造。
</p>

🛠️ <strong>Active development / 持续迭代中</strong>

<a href="https://trendshift.io/repositories/23906" target="_blank"><img src="https://trendshift.io/api/badge/repositories/23906" alt="cwuom%2FNeriPlayer | Trendshift" style="width: 250px; height: 55px;" width="250" height="55"/></a>
<a href="https://trendshift.io/repositories/23906?utm_source=trendshift-badge&amp;utm_medium=badge&amp;utm_campaign=badge-trendshift-23906" target="_blank" rel="noopener noreferrer"><img src="https://trendshift.io/api/badge/trendshift/repositories/23906/daily?language=Kotlin" alt="cwuom%2FNeriPlayer | Trendshift" width="250" height="55"/></a>
<a href="https://trendshift.io/repositories/23906?utm_source=trendshift-badge&amp;utm_medium=badge&amp;utm_campaign=badge-trendshift-23906" target="_blank" rel="noopener noreferrer"><img src="https://trendshift.io/api/badge/trendshift/repositories/23906/weekly?language=Kotlin" alt="cwuom%2FNeriPlayer | Trendshift" width="250" height="55"/></a>

</div>

> [!WARNING]
> **自建音乐服务器功能目前为预览版本，缺乏充分测试。**

---

> [!WARNING]
> 本项目仅供学习与研究使用，请勿用于非法用途。请只在你拥有权利、授权或平台规则允许的范围内访问、播放或保存内容。
>
> 项目不提供媒体内容、密钥、规避付费 / DRM / 地区限制的方案，也不提供公共云端曲库、媒体代理或再分发服务。
>
> YouTube Music 支持游客浏览、搜索和播放所选地区的公开内容。个人媒体库需要账号授权，会员或受限内容须遵循原平台规则。
>
> 本项目及维护者不接受任何形式的赞助、捐赠或商业资助。

## 研究文档与引用 / For Researchers

NeriPlayer 中与研究相关的部分有独立的技术文档，中英双语，采用 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)。各篇说明方法、参数来源、实验结果、失败的尝试和局限，并标明每个数字的来源和对应的代码与模型版本。建议先读[索引页](./docs/research/README.md)：其中说明数字的分类、各功能的时间线、AI 工具的使用情况和引用方式。

| 文档 | 内容 |
| :--- | :--- |
| [端侧逐字歌词对齐](./docs/research/lyrics-alignment.md) | 已有歌词与音频的逐字（逐词）对齐，支持普通话、粤语、日语和英语；两个 1.84 M 参数的声学模型直接处理混音，整首动态规划与逐行可信度判断。训练与评测代码已公开，见 [Zenodo](https://doi.org/10.5281/zenodo.25461416) |
| [端侧实时人声分离](./docs/research/vocal-separation.md) | 卡拉 OK 模式的两档分离模型、流式调度、CPU 与 NPU 推理及能耗实测。训练与评测代码已公开，见 [Zenodo](https://doi.org/10.5281/zenodo.25507511) |
| [音乐情绪与高潮点](./docs/research/music-emotion-recognition.md) | 基于声学特征和歌词的情绪估计与高潮片段定位 |
| [音频 DSP](./docs/research/audio-dsp.md) | 原生音效引擎（均衡、压缩、限幅、混响等）与逐曲响度均衡 |
| [USB 独占输出](./docs/research/usb-exclusive-output.md) | 用户态 USB Audio Class 1/2 驱动、异步反馈与重采样 |
| [同步播放](./docs/research/synchronized-playback.md) | 在线“一起听”与局域网同步播放的校时和起播对齐 |
| [数据同步](./docs/research/data-sync.md) | 基于 GitHub / WebDAV 的归档式同步与冲突处理 |
| [曲库管理](./docs/research/saf-download-storage.md) | 存储访问框架上的下载、添加歌曲、扫描与可恢复的目录迁移 |
| [基准汇总](./docs/benchmarks/README.md) | 各篇主要测量结果的汇总与测试环境 |
| [资源来源与许可范围](./docs/research/resources-and-licensing.md) | 代码、模型权重、训练数据、图标与文档各自的许可 |

关注模型的读者可从歌词对齐和人声分离读起；关注音频与系统实现的读者可从 USB 独占输出和音频 DSP 读起。

**引用方式**：引用本项目请使用根目录的 [`CITATION.cff`](./CITATION.cff)（GitHub 页面右侧的 “Cite this repository” 可生成 APA 与 BibTeX）。引用歌词对齐的方法或模型，请同时引用代码存档：cwuom, *Neri Lyric Alignment*, version 3.0.0, Zenodo, 2026, [doi:10.5281/zenodo.25461416](https://doi.org/10.5281/zenodo.25461416)。引用人声分离的方法或模型，请同时引用 cwuom, *Neri Vocal Separation*, version 5.0.0, Zenodo, 2026, [doi:10.5281/zenodo.25507511](https://doi.org/10.5281/zenodo.25507511)。引用具体数字时，请写明文档名和提交号。

```bibtex
@software{neri_lyric_alignment_2026,
  author    = {cwuom},
  title     = {Neri Lyric Alignment: On-Device Word-Level Lyrics-to-Audio Alignment for Mandarin, Cantonese, Japanese and English},
  version   = {3.0.0},
  year      = {2026},
  publisher = {Zenodo},
  doi       = {10.5281/zenodo.25461416},
  url       = {https://doi.org/10.5281/zenodo.25461416}
}

@software{neri_vocal_separation_2026,
  author    = {cwuom},
  title     = {Neri Vocal Separation: On-Device Separation of Vocals and Accompaniment},
  version   = {5.0.0},
  year      = {2026},
  publisher = {Zenodo},
  doi       = {10.5281/zenodo.25507511},
  url       = {https://doi.org/10.5281/zenodo.25507511}
}

@software{neriplayer_2026,
  author  = {cwuom and {NeriPlayer contributors}},
  title   = {NeriPlayer: a native Android audio player with on-device music analysis},
  version = {3a1efb048.12210310},
  year    = {2026},
  url     = {https://github.com/cwuom/NeriPlayer}
}
```

---

## 快速定位 / Start here

| 快速导航 | 说明 |
| :--- | :--- |
| [研究文档与引用](#研究文档与引用--for-researchers) | 面向研究人员的技术文档、阅读顺序与引用方式 |
| [快速体验](#快速体验--getting-started) | 下载 APK、获取 CI 构建或从源码编译 |
| [核心特性](#核心特性--key-features) | 播放、音效、歌词与本地管理 |
| [平台现状](#平台现状--platform-status) | 各平台的支持范围 |
| [连接音乐服务器](#连接音乐服务器) | 接入 Navidrome / OpenSubsonic 自建曲库（预览版） |
| [一起听服务端部署](#一起听服务端部署--listen-together-deployment) | 用 Cloudflare Workers 自建实时同步听歌房间 |
| [docs/implementation.md](./docs/implementation.md) | 架构、模块职责、启动链路与测试 |
| [CONTRIBUTING.md](./CONTRIBUTING.md) | 开发环境、提交流程与贡献指南 |

**核心亮点**

| 能力维度 | 亮点 |
| :--- | :--- |
| **多源在线与自建库** | 网易云音乐、Bilibili、YouTube Music、本地音频与 Navidrome / OpenSubsonic（预览版）共用一个播放队列 |
| **歌词** | LRC / YRC / TTML 逐行与逐字歌词、Bilibili CC 字幕、翻译音译、多源匹配；支持悬浮窗、状态栏、蓝牙 / 车载与系统级输出 |
| **音频与视觉** | Media3 引擎、自研 DSP、10 段 EQ、AutoEQ、卡拉 OK 人声分离、32-bit 输出、USB 独占、DLNA / UPnP 投送；Material You 与 Clean 主题、流体背景、桌面小组件、启动器快捷方式 |
| **本地优先与自有同步** | 数据默认保存在本地；可选把元数据同步到你自己的 GitHub 仓库或 WebDAV |
| **可恢复运行** | 脱机模式、安全模式、JVM / Native 崩溃日志、ANR 记录与调试探针 |

## 项目简介 / About

NeriPlayer 是基于 **Jetpack Compose + Media3** 的原生 Android 音频播放器，把 **网易云音乐**、**Bilibili**、**YouTube Music**、**自建音乐服务器** 与 **本地音乐** 整合进统一的播放与管理体验。本地播放和 YouTube Music 公开内容支持免登录使用，访问个人媒体库需要登录对应平台。

- **自建音乐服务器（预览版）**：连接 Navidrome / OpenSubsonic，在“资源库 → 音乐服务器”浏览与搜索专辑、单曲、歌手，复用现有播放器、封面与歌词，支持本地收藏、歌单与原文件离线下载（见[连接音乐服务器](#连接音乐服务器)）。
- **本地优先**：缓存、下载文件、歌单、历史记录、设置与授权信息保存在设备本地。
- **可选同步**：歌单、收藏、最近播放与播放统计可同步到你自己的 GitHub 仓库（应用内新建时默认私有）或 WebDAV。
- **数据自持**：同步数据只写入你控制的远端，不经过维护者服务器。
- **账号安全**：默认不向第三方平台回写播放历史和统计；需要平台听歌排行或观看历史时，可在“设置 → 第三方平台登录”单独开启网易云 / Bilibili 的播放记录同步。

> 💡 **三者相互独立**
>
> - **音乐服务器**：接入你自建的 Navidrome / OpenSubsonic 曲库。
> - **一起听服务端**：在多台设备间实时同步播放状态。
> - **GitHub / WebDAV 同步**：同步歌单与统计等元数据，不传音频文件，也不含音乐服务器配置与凭据。

架构、启动链路与测试说明见 [docs/implementation.md](./docs/implementation.md) 与 [CONTRIBUTING.md](./CONTRIBUTING.md)。

### 连接音乐服务器

> [!WARNING]
> 预览版，缺乏充分测试，兼容性与稳定性因服务器、曲库和网络环境而异。服务器回写、一起听和配置迁移尚未接入。

1. 在“设置 → 第三方平台登录 → 音乐服务器”填写名称、地址、用户名和密码，连接检查通过后保存。
2. 地址填服务器基础地址，如 `https://music.example.com:4533/navidrome/`，可含端口和反代子路径，不要带 `/app/` 或 `/rest/`。
3. 打开“资源库 → 音乐服务器”，选择配置后浏览或搜索专辑、单曲、歌手，点击歌手查看其专辑。
4. 切换分类时保留关键词，专辑内搜索只筛选当前专辑；已启用音乐服务器时，也可在“探索 → 音乐服务器”跨服务器搜索单曲/专辑/歌手，以封面网格浏览最近添加、最近播放、常听专辑，或播放随机单曲歌单。
5. 点击歌曲播放，或收藏、加入队列、加入本地歌单。
6. 歌词优先读取服务端结构化歌词，不支持时使用标准歌词接口；服务端歌词缺失时复用本地歌曲的在线歌词匹配，保留手动编辑、显式清空和歌词源偏好，匹配结果仅用于客户端，不写回服务器文件。
7. 长按歌曲或多选后点击“下载到本地”，服务器允许时按原文件格式保存，进度与重试由下载管理负责。
8. 下载完成后可在本地音乐的“已下载”中播放，断网或移除服务器配置后仍可使用。

**机制说明**

- **目录缓存**：首次打开会加载并缓存专辑、单曲、歌手三类完整目录，搜索基于本地目录，缓存 24 小时内复用。
- **手动刷新**：曲库变化后可手动刷新，刷新失败时保留已有目录。
- **媒体加载**：目录缓存只含元数据，封面按需加载，音频在播放或下载时获取。
- **歌手头像**：优先使用服务器图片，无图时取该歌手最后一首有封面歌曲的封面。
- **凭据**：配置和密码保存在本机加密存储中，普通同步不迁移。
- **编辑配置**：只能修改名称和密码；更换地址或用户名需新建配置，原歌单条目不会迁移。
- **封面同步**：封面以不含认证信息的接口地址同步，私有服务器仍需登录。
- **多端使用**：另一台 Android 设备添加相同地址和用户名后即可加载封面，桌面端暂只保留地址。

协议与客户端约定见 [API 文档](docs/music-server-api.md)。

---

## 核心特性 / Key Features

### 🎧 播放与音质

- **多源与本地播放**：网易云音乐、Bilibili、YouTube Music 与本地音频共用一个播放队列。
- **播放兜底**：网易云音乐不可播时先降音质；开启兜底后按歌名、歌手与时长匹配 Bilibili 候选，连续失败自动跳过。
- **YouTube Music 兼容**：保留并轮换有效身份 Cookie；缓存的 `player.js` 或播放候选失效时回退到 EJS / HLS。
- **音效**：自研 DSP 提供内置音效、10 段均衡器、AutoEQ 导入、逐曲响度均衡（记忆每首歌的响度，支持 ReplayGain 标签与分源偏移）与 32-bit 高解析输出，关闭后完全旁路。
- **卡拉 OK**：播放页一键开启，在本机把歌曲分成人声和伴奏，两者响度可分别调整；支持边播边处理，按机型推荐性能档位，也可手动调整线程、重叠、预读和处理器占用。首次使用需从 [GitHub Release](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4) 下载模型与运行库（标准模型约 30 MB，极致模型约 110 MB，也可从文件导入），之后离线可用，音频不会上传。
- **USB 独占**支持 UAC1.0 与兼容 UAC2.0 Type I PCM 的 DAC，可单独关闭插入响应。比特完美模式优先匹配解码后的 PCM 格式并绕过软件音量和音效。设置页显示格式转换和采样率回读情况，无法验证端到端的每个样本。
- **DLNA / UPnP 投送**：在播放页输出设备面板扫描或手动添加局域网渲染器，支持无损 FLAC 直传、WAV 兼容后备与在线音源自适应直传。
- **后台播放**：切到其他应用或从最近任务划掉后，音乐通过媒体前台服务继续播放。
- **悬浮窗保活**：可选，用不可见的 1 像素窗口降低后台播放被系统冻结的概率。
- **播放行为**：淡入淡出、切歌交叉淡入淡出、蓝牙断连暂停、混音播放与音频焦点策略，启动时恢复上次进度与播放模式。
- **Bilibili 跳过**：SponsorBlock 自动跳过与自定义区间，默认关闭，一起听期间不生效。
- **高潮点识别**：进度条在主高潮处自然隆起，其余几处高潮是矮一些的小丘，配色与轮廓随这首歌的情绪变化，点一下任意一处就从那里的开头播放。默认以网易云音乐的标注为主，并用本地分析补充和修正；也可以只用本地分析。

### 🎤 歌词

- **逐行与逐字**：支持 LRC / YRC / TTML，含高亮、翻译、音译、偏移、点击跳转与全屏歌词。
- **自动生成逐词歌词**：只有逐行时间甚至没有时间戳的中文（包括粤语）、英文和日文歌词，可以在本机听一遍歌曲后补上每个字的时间，默认关闭。首次开启需从 [GitHub Release](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3) 下载约 9 MB 的模型，没有装过卡拉 OK 时还要下载约 4 MB 的运行库，也可以把这些文件存下来从本地导入；之后离线可用，音频不会上传。
- **始终校准歌词时间**：在“自动生成逐词歌词”下打开后，自带逐词时间的歌词也会对着歌声校准。整首只差一个固定时间时只平移，平移对不齐才重新计算每个字；可以随时换回原来的时间。
- **CC 字幕歌词**：Bilibili 歌曲可使用视频 CC 字幕，可选字幕轨道，也可回退到自动字幕。
- **来源与编辑**：按偏好自动选择网易云音乐 / 酷狗 / QQ 音乐 / LRCLIB / AMLL，支持手动匹配与编辑。
- **外部输出**：悬浮歌词、状态栏歌词、SuperLyric、Lyricon、蓝牙歌词与车载显示。
- **ColorOS 锁屏岛歌词**：实验功能，需要 Root 或 Shizuku，视 ROM 支持而定。

### 🗂️ 媒体库与本地管理

- **收藏到网易云歌单**：使用网易云音乐音源播放时，在播放页右上角三点菜单选择“收藏到网易云歌单”，选中歌单即可加入。
  - 需要登录并联网。
  - 切换到 Bilibili 或本地兜底音源后，入口隐藏。
- **分类浏览**：本地、收藏、网易云音乐、YouTube Music、Bilibili 入口；YouTube Music 可完全禁用，Bilibili 音乐可单独关闭首页分区。
- **首页推荐**：国内首页展示榜单、日推与雷达歌单。国际首页展示 YouTube Music 推荐。在「首页与启动」展开「为你推荐」，可分别显示或隐藏歌曲、歌单、专辑和艺人。两种首页的布局独立保存。
- **搜索**：按平台独立搜索，网易云音乐、Bilibili 和 YouTube Music 支持触底分页。
- **链接识别**：粘贴含标题或短链接的分享文案，即可识别网易云音乐、Bilibili 与 YouTube Music 内容。
- **导入与批量词图**：支持分享导入与文件夹扫描，可为本地歌曲一键批量匹配并嵌入歌词与封面。
- **批量补全歌曲信息**：歌单顶部的入口可以按 Bilibili 视频标题认出歌曲，补上歌名、歌手、封面、歌词和翻译，也可以结合逐词分析挑选歌词并生成逐词时间。保存前逐首核对，原来的标题和封面可以恢复。平台歌单里换上的歌名和封面只记在本机，不参与同步。
- **本地歌手与歌单**：按展示艺术家聚合，支持排序、整体插入与删除撤销。
- 歌单按专辑或专辑曲序排序时，和本地专辑页一样，会忽略 `Netease`、`网易云-`、`QQ-` 等来源前缀，保留歌曲的原始专辑信息。
- **歌曲百科**：曲风、语种、BPM、创作团队、评论预览、相似歌曲与相关歌单。

### ⬇️ 下载、缓存与存储

- **应用内下载**：多平台音频下载，支持断点续传与启动恢复，默认并发 6（可调 1–8）。
- **自定义目录**：支持 SAF 目录与文件名模板，切换时自动迁移已有下载。
- **缓存上限**：音频缓存默认上限 1 GB。
- **保留最近播放**：用 0–1000 首滑块保留最近播放的歌曲，当前播放的歌曲始终受保护。
- **本地导入缓存**：在“设置 → 存储与缓存 → 清除缓存”中清理无引用的提取封面与临时扫描索引。
- **封面保留**：历史、统计等仍在使用的封面会保留，本次启动已用到的封面在下次冷启动时再判断。

### 🔄 同步、统计与备份

- 在「设置 → 第三方平台登录 → 跨平台同步 → 网易云歌曲收藏同步」可为网易云曲目选择仅本地、仅网易云或两边同步。两边同步首次合并已有收藏，之后同步新增和取消收藏。回到应用时会刷新，也可在该设置中手动同步。
- 登录后可在同一页单独开启「[网易云歌单收藏同步](docs/images/netease-playlist-sync.png)」。在歌单详情页点红心或长按歌单卡片收藏、取消收藏时，应用会先保存到本地，再更新网易云。开启时不会补传已有收藏，批量删除仅影响本地。离线或同步失败时保留本地更改，不自动重试。
- **GitHub / WebDAV 同步**：歌单、收藏、最近播放、删除记录与播放统计保存在你自己的远端。
- **播放统计**：查看曲目、艺人和专辑排行，以及收听天数、星期分布和小时分布。可按日、周、月、年或自选日期回看。开启同步后，已记录的小时收听时长可在其他设备上查看，每段收听的具体起止时间保留在录制设备上。
- **音乐情绪**支持一首歌有多种情绪。本地分析结合声音和歌词，识别中、日、英、韩语中的常见情绪表达。没有歌词时，歌名只作辅助。播放统计按收听时长汇总情绪、曲风与标签，点选某种情绪可查看对应歌曲。
- **流量统计**：区分 Wi-Fi、移动网络与漫游。
- **备份与恢复**：歌单 JSON 导入导出。
- **配置导出**：默认不含登录态，可选择加密并包含授权信息。

### 🎨 界面与个性化

- **双界面风格**：Material You 与预览版“简洁（Clean）”，后者支持液态玻璃效果。
- **主题与显示**：动态取色、自定义背景、歌词字号与 UI 缩放（手机 0.6–1.2x，车载 0.6–1.5x）。
- **流体背景**：播放页随封面取色的 `RuntimeShader` 背景，响应音频（Android 13+）。
- **桌面与车机**：三种尺寸的小组件均提供标准和全透明款，迷你款采用清晰封面与底部播放控制；支持启动器快捷方式与蓝牙车载信息发布。
- **大屏适配**：平板横屏固定显示完整歌词分栏，手机横屏可左右切换封面与歌词；折叠屏半折叠立放时，封面停在折痕上方，歌名和控件紧接在下方。
- 横屏默认保留系统导航栏。平板可在“设置 → 通用”开启“横屏时隐藏系统导航栏”。如果车机也显示此选项，请保持关闭，以便使用车辆操作栏。

### 👥 一起听

- **统一入口**：播放页「更多 → 一起听」顶部通过滑块切换「云端」「局域网」，平板迷你播放器和设置页也使用同样的分组。
- **房间同步**：创建或加入房间，通过 WebSocket 实时同步。
- **加入方式**：首次加入需要邀请密钥，重连使用成员密钥。
- **同步内容**：房主 / 听众权限、循环与随机模式、时钟偏移校正与房主离线恢复。
- **播放候选**：可选共享房主的播放候选（最多 3 条），听众优先按本机音质策略解析。

- **局域网一起听**支持在同一 Wi-Fi 下自动发现房间或按地址加入。通过播放器底部音响按钮、播放页「更多」或「设置 → 一起听」管理房间，共享音频、封面和歌词。成员默认可播放和暂停。「进度」权限同时控制切歌与拖动进度，默认开启。成员也能查看统一媒体音量、调整自己设备的音量和同步偏移。房主开启成员音量权限后，成员还能拖动统一音量条调节全员音量，或单独调节房主设备。房主的权限设置会保存在本机。局域网房间与云端房间独立，暂不支持 USB 独占输出。详见[模块说明](modules/ltwlan/README.md)。

### 🛟 稳定性与诊断

- **脱机模式**：自动感知网络状态，脱机时只使用本地文件与缓存。
- **安全模式**：JVM / Native 崩溃或系统 ANR 后进入安全模式，可导出日志。
- **开发者模式**：连点版本号 7 次，启用调试探针与日志查看器。
- **应用内更新**：在「设置 → 关于 → 软件更新」随时手动检查，可选正式版、Nightly、CI 三个通道。自动检查默认关闭，可在初次设置或该页面开启，只对正式版生效；优先下载增量包，安装前校验 SHA-256，失败时自动改用完整安装包。
  如果系统中止安装，点「重试」会尝试用系统安装器打开已校验的 APK。仍无法安装时，可点「发布页」手动下载对应架构的 APK。

---

## 快速体验 / Getting Started

### a. 下载稳定版（推荐）

在[最新稳定版](https://github.com/cwuom/NeriPlayer/releases/latest)页面下载适合设备架构的 APK。

| APK 架构 (ABI) | 适用设备 |
| :--- | :--- |
| `arm64-v8a` | 绝大多数现代手机与平板（推荐） |
| `armeabi-v7a` | 较老的 32 位 ARM 设备 |
| `x86` / `x86_64` | 桌面模拟器、Intel 设备或 Chromebook |

> [!IMPORTANT]
> 稳定版在一批功能完成并通过测试后手动发布，但可能仍然包含尚未发现的问题。

### b. 下载 Nightly 预发布版

在 [GitHub Releases](https://github.com/cwuom/NeriPlayer/releases) 中选择标有 **Nightly** 的预发布版。每版提供上表四种架构的已签名 APK。CI 每天 22:00（UTC+8）检查默认分支的最新提交，每个提交只发布一次 Nightly，并且只保留最新的一个 Nightly。

如果你在使用 Nightly 预发布版时遇到问题，也欢迎随时[提交问题报告](https://github.com/cwuom/NeriPlayer/issues/new?template=bug-report.yml)。请附上构建版本和复现步骤，方便我们定位问题。

### c. 下载 CI 版本

1. 前往 [Android CI](https://github.com/cwuom/NeriPlayer/actions/workflows/android_ci.yml)，下载最近一次成功构建的 Artifacts 并解压。
2. 或访问 Telegram 频道 [NeriPlayer CI Builds](https://t.me/neriplayer_ci)。
3. 或在应用内「设置 → 关于 → 软件更新」选择 CI 通道。master 每次通过 CI 后，安装包会同步到滚动预发布 [`ci-build`](https://github.com/cwuom/NeriPlayer/releases/tag/ci-build)。

> master 分支 CI 默认上传 `arm64-v8a` APK。

### d. 本地构建

1. 克隆仓库并初始化子模块：
   ```bash
   git clone --recursive https://github.com/cwuom/NeriPlayer.git
   cd NeriPlayer
   ```
2. 安装 JDK 17，用最新稳定版 Android Studio 打开并同步依赖。
3. 运行 `:playback:runtime` JVM 测试或全量模块门禁时，另需 JDK 21（生产字节码目标仍为 17）。
4. 构建并安装调试版：
   ```bash
   ./gradlew :app:assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
5. 首次启动阅读免责声明并完成引导，通知与本地音乐权限在你主动点按后才会申请。
6. 需要调试工具时，在设置页连续点击 **版本号** 7 次启用开发者模式。

**DEBUG 构建说明**

- 仅用于测试，性能和体积与发布版不同。
- 包名为 `moe.ouom.neriplayer.debug`，使用橙色启动图标，名称带 `DEBUG` 标记，可与 Release 共存。
- 分享的一起听邀请使用 `neriplayer-debug://`，也可粘贴普通邀请链接加入。
- 完成引导后会提示 DEBUG 构建风险，确认后不再提醒，清除数据或重装后再次提示。

在 Android Studio 中运行时，选择 `app` 运行配置，并确认 Build Variants 中 `:app` 为 `debug`。
更新包名配置或切换分支后，先执行 **Sync Project with Gradle Files**，否则 IDE 可能仍沿用旧的启动包名，导致启动已安装的正式版。

发布版构建与签名流程见 [CONTRIBUTING.md](./CONTRIBUTING.md#构建发布版--release-build)。

---

## 平台现状 / Platform Status

### 网易云音乐

- 登录、搜索、精选歌单、专辑、云盘、播放、下载、歌词与元数据补全。
- 无权限时播放兜底，本地收藏可同步到“我喜欢的音乐”。
- 艺术家详情、歌曲百科与关注。
- 评论支持热门 / 最新 / 推荐排序、楼中楼与复制，登录后可点赞、发评与回复。
- 受原平台账号权限与规则约束。

### Bilibili

- Web / 二维码登录、视频搜索、创建与订阅收藏夹、合集。
- 分 P 视频转音频播放与下载。
- 首页提供音乐热门榜、原创榜与热门视频。
- 链接识别保留分 P，并能从 `season_id` 恢复合集上下文。
- 评论支持热门 / 最新排序与楼中楼，登录后可互动。
- 以音频播放为主，不提供完整视频流。

### YouTube Music

- 在「设置 → 语言与内容」开启国际化模式，首页会展示 YouTube Music 推荐。探索支持搜索歌曲、视频、艺人、专辑、精选歌单和社区歌单。
- 界面语言可随时调整。开启国际化后，可在同一页选择内容语言和地区，并在「内容与发现」下设置歌单推荐依据、隐藏露骨内容或音乐视频。国际首页右上角的地球图标可直接打开此页。系统地区为中国大陆时，默认内容语言为简体中文，内容地区为日本。
- 已登录的账号可在平台允许时自动续期，在账号管理中查看状态。网络设置支持 HTTP、SOCKS5 代理和 DNS over HTTPS（DoH）。
- 内容访问受平台规则与账号权限约束。

### 自建音乐服务器（Navidrome / OpenSubsonic）

- 浏览和搜索专辑、单曲、歌手，查看歌手专辑。
- 复用现有播放器、封面与歌词。
- 支持本地收藏、歌单操作和原文件离线下载。
- 预览版，缺乏充分测试；服务器回写、一起听和配置迁移尚未接入。

### QQ 音乐

- 播放页元数据与歌词补全。
- 不支持登录、播放与库页数据。

### 本地音频

- 外部分享 / 打开导入、设备与文件夹扫描、播放。
- 在媒体库“本地 → 文件夹”里添加文件夹或扫描整个设备，导入后按目录、专辑和歌手浏览；能识别出网易云来源的歌曲会显示为已下载。
- 文件夹页和专辑页可以像歌单一样排序：按文件名、歌名、时长、播放次数等排列，多选后拖动或插入到指定位置，也能保存或导入自定义顺序；每一页各自记住。
- 导入过一次后自动更新：启动应用、打开“文件夹”或系统媒体库变化时，加入新增的音频、更新改动过的标签、移除文件已不存在的条目。没有勾选或手动移除的歌曲和文件夹不会再加回来，其他歌单和文件本身不受影响；可在“设置 → 通用 → 自动更新本地音乐”中关闭。
- 歌手分类、分享与歌单管理。

在“我喜欢”或本地歌单中，联网时点按从桌面端同步的 Bilibili 多分 P 视频，即可选择要播放的分 P。

---

## 实现概览 / Implementation Notes

构建版本、模块边界与关键实现路径见：

- [docs/implementation.md](./docs/implementation.md)：构建与版本、15 个自有库的职责、入口与导航、播放与缓存、搜索与数据来源、本地数据与安全、下载与备份。
- [CONTRIBUTING.md](./CONTRIBUTING.md#项目结构与当前实现--project-layout)：模块边界、扩展路径、测试与提交要求。

---

## 一起听服务端部署 / Listen Together Deployment

NeriPlayer 内置“一起听”，你可以部署自己的服务端，也可以使用他人部署的服务。

- 仓库内源码：`np-submodule/NeriPlayer-LTW`
- 公开部署模板：[TheSmallHanCat/NeriPlayer-LTW](https://github.com/TheSmallHanCat/NeriPlayer-LTW)

服务端基于 **Cloudflare Workers** 与 **Durable Objects**，通过 WebSocket 实时同步。

### 一键部署到 Cloudflare Workers

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/TheSmallHanCat/NeriPlayer-LTW)

应用内的设置页可配置服务端地址、测试可用性并重置本机一起听身份。

- 房间号为固定 6 位可读字符。
- 昵称长度 1–24，允许中文、英文字母和数字。
- 首次加入必须使用邀请链接中的密钥。
- 云端房间仅支持在线歌曲。局域网房间也支持本地音频。

完整的协议、事件与部署细节见 [np-submodule/NeriPlayer-LTW/README.md](./np-submodule/NeriPlayer-LTW/README.md)。

---

## 同步 / Sync

NeriPlayer 可把本地元数据同步到**你自己的** GitHub 仓库或 WebDAV 远端文件。应用内新建的 GitHub 仓库默认私有，也可接入已有仓库。

**同步对象**：本地歌单、收藏歌单、最近播放记录、最近播放删除记录与播放统计。

### 使用方法

1. 打开设置页中的备份与同步。
2. 使用 GitHub 时，创建带 `repo` 权限的 Personal Access Token。
3. 完成 Token 校验，选择新建默认私有仓库或接入已有仓库。
4. 开启自动同步，或手动点击立即同步。

新安装直接使用 V5。更新后会弹窗要求确认所有设备都已更新，确认之前暂停同步。先更新所有参与同步的设备，再确认并立即同步以迁移地址。

### 行为说明

- 🔒 **凭据**：Token 与 WebDAV 密码保存在 `Android Keystore + EncryptedSharedPreferences` 中。
- ⚠️ **传输**：使用 HTTP 地址时会提示明文传输风险。
- 🔄 **调度**：变更后延迟 5 秒同步，另有每小时一次的周期同步。
- 🔀 **合并**：对歌单、历史、统计与删除记录做三路合并，属于后台双向同步，不是实时推送。
- 📦 **远端格式**：V5 以 ZSTD 分块增量上传，每段歌词只存一份。
- 🧷 **写入保护**：优先使用强 ETag 条件写入，坚果云等服务改为核对清单指纹。
- 🔓 **加密**：远端文件未做端到端加密。

---

## 发展规划 / Roadmap

规划会随维护精力、平台可用性和社区反馈调整。

- [ ] 视频播放
- [ ] 持续扩展第三方平台的播放、库页和账号能力
- [ ] 完善 QQ 音乐账号能力、库页数据与授权链路

已落地的功能见 [Releases](https://github.com/cwuom/NeriPlayer/releases) 与提交历史。

---

## 问题反馈 / Bug Report

- 反馈前先开启开发者模式（设置页点击 **版本号** 7 次），应用会启用普通文件日志，崩溃日志单独保存。
- 前往 [Issues](https://github.com/cwuom/NeriPlayer/issues)，提供系统版本、机型、应用版本、复现步骤与关键日志。
- Windows 过滤日志：`adb logcat | findstr NeriPlayer`
- Linux / macOS 过滤日志：`adb logcat | grep NeriPlayer`

---

## 已知问题与能力边界 / Known Issues

### 网络

- 请为第三方平台配置分流规则，全局代理可能导致部分接口返回异常数据。

### 下载

- 使用应用内下载管理而非系统下载服务，支持断点续传与启动恢复，受应用后台生命周期约束。
- 手动取消会清理断点与未完成文件，仅网络策略暂停或可恢复错误会保留续传状态。
- 自定义 SAF 目录便于外部访问，但扫描、迁移与写入慢于应用私有目录。

### USB 独占

- 需要兼容的 DAC 与前台服务。息屏后中断时，请按设置页提示放开电池与后台限制。
- UAC2 异步模式要求唯一的显式反馈端点和受支持的时钟拓扑，暂不支持隐式反馈与无法验证的拓扑。
- 使用系统音频输出时请关闭 USB 独占。
- 手机与 DAC 的兼容性需实机验证。

### 音频输出

- 开启 32-bit 高解析输出后，响度均衡、声道平衡、音频可视化与应用内倍速会被旁路，需要这些功能时请关闭该开关。
- 卡拉 OK 需要 arm64 处理器和约 3 GB 以上内存，支持 44.1 / 48 / 88.2 / 96 / 176.4 / 192 kHz 的单声道或立体声，其他格式播放原声；伴奏中可能残留少量人声，效果因歌曲而异。
- 不支持 LSE 的旧款 ARM64 设备更新后，请在卡拉 OK 或自动生成逐词歌词中点一次下载，补齐两者共用的[兼容运行库](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v4/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip)（约 2.8 MB）。已安装的同版模型会保留。离线导入时，请将兼容运行库和卡拉 OK 模型文件或歌词离线包一起选中。
- 自动生成逐词歌词需要 64 位处理器，只处理 15 分钟以内的歌。没缓存完的在线歌曲会另外加载一份最低音质来听，听完就删，按流量计费的网络上不加载，等这首歌缓存完整；音乐服务器的歌和一起听转来的音频要等缓存完整。粤语歌词按普通话读音对齐，准确度会低一些。对不上的行保持整行显示。
- DLNA / UPnP 投送需手机与渲染器处于同一局域网且允许组播或直连访问；投送期间由远端设备解码，本机 DSP 音效、卡拉 OK 与倍速不作用于远端输出。

### 蓝牙车载

- AVRCP 协议没有独立歌词字段，车载歌词借用曲目标题区域显示，刷新率与封面显示取决于手机系统和车机。
- Android Auto 使用车机原生界面，项目不提供独立的 Android Automotive OS 版本。
- CarLife 融合投屏等车联宿主（如 OPPO Car+）直接读取系统媒体会话来显示车机卡片并回控播放；卡片上的收藏按钮只对可直接收藏的曲目显示。歌词面板、播放模式与媒体应用入口由宿主的认证应用名单决定，应用自身无法开启。

### 歌词

- 音译需要平台歌词或内嵌标签自带音译数据。
- 生成的歌词卡片保存在应用缓存目录，可通过清理缓存释放。
- ColorOS 锁屏岛歌词为实验功能，依赖厂商系统与 Root / Shizuku，系统升级后需重新确认可用性。

### 平台能力

- Bilibili 侧重搜索、收藏夹、合集与音频播放，不提供完整视频推荐流。
- QQ 音乐仅用于播放页元数据与歌词补全。

### 同步与导出

- 远端同步文件未做端到端加密。
- 配置导出默认不含登录态；包含授权信息时请设置加密密码并妥善保管，密码不写入导出文件，遗忘后无法找回。
- 多端并发更新同一分支出现分叉时会提示冲突，不会强制覆盖远端提交。

### 其他

- 长音频进度记忆不覆盖你手动指定的起播位置，本身也不回写第三方平台的播放历史。
- 播放记录同步（默认关闭）：在“设置 → 第三方平台登录”分别开启。网易云的歌听满 30 秒或播完后计入听歌记录与听歌排行，播放设备显示为本机名称（如“一加 15”）；Bilibili 播放时上报观看进度，账号在 B 站暂停了历史记录时不上报。上报失败不影响播放，也不会重试。
- 播放网易云歌曲时，已下载的文件和本地音乐库里对应的文件优先于在线音源，不再请求播放地址；听歌记录照常计入这首歌。本地音乐库按文件里的来源标记认歌：NeriPlayer 下载时写入的标记，以及网易云官方客户端下载的 MP3 / FLAC 自带的歌曲标识，仅歌名相同不算。直接从本地音乐库播放这些文件，同样计入对应歌曲的听歌记录。
- Bilibili SponsorBlock 通过公开接口查询跳过区间，在一起听房间内自动禁用。
- 高潮点与音乐情绪默认按歌曲编号向网易云音乐查询；其他来源的歌只有匹配过网易云曲目且时长一致时才查询，否则直接在本机分析。本地分析只读取本地文件或已完整缓存的音频，每首歌只算一次，省电模式下暂停，超过 15 分钟的音频不分析；已下载的歌曲会在充电时于后台分析，不联网。来源选“本地分析”时不为识别发起任何联网请求，歌词也只用本机已有的。识别结果保存在本机，可在“设置 → 播放”关闭或更换来源。

---

## 隐私与数据 / Privacy

- 不提供自己的公共云端媒体分发服务，不接入广告、第三方统计或崩溃分析 SDK。
- 同步目标由你自己选择和保管，个人媒体数据不会汇聚到维护者控制的平台。
- 缓存、下载文件、本地歌单、历史记录、播放统计、设置与授权信息保存在设备本地。
- 开启 GitHub 或 WebDAV 同步后，歌单、收藏、历史和播放统计等元数据会写入你配置的远端。
- 选择仅网易云或两边同步后，应用会读取已登录网易云账号的收藏，并向该账号提交网易云曲目的收藏和取消收藏操作。
- 网易云歌单收藏同步默认关闭。开启后，应用会向当前登录的网易云账号提交歌单编号及收藏或取消收藏操作。该开关不随配置导出。
- 音频缓存、下载文件、Cookie 与播放 Token 不会上传给开发者。
- 默认不向第三方平台回写播放历史和统计；只有你在“设置 → 第三方平台登录”开启播放记录同步后，才会以你的账号把歌曲 / 视频编号、收听时长和播放进度发送给网易云音乐或 Bilibili；网易云还会登记一个以本机名称命名的播放设备（系统设置里的设备名称，没有时用厂商和型号），设备 ID 由登录态和该名称生成，不读取手机硬件标识。
- 配置导出默认不含登录态；选择包含时会携带授权与同步凭据，请设置密码并妥善保管。
- 默认关闭 Android 系统云备份与设备迁移。
- 第三方平台的访问日志与风控策略，由对应平台按其隐私政策处理。

---

## 鸣谢 / Reference

NeriPlayer 参考或使用了以下开源项目，感谢它们的作者和贡献者。

### 平台接口与音源解析

- [netease-cloud-music](https://github.com/chaunsin/netease-cloud-music)：网易云音乐 API 的 Go 实现，接口参考
- [NeteaseCloudMusicApi](https://github.com/Binaryify/NeteaseCloudMusicApi) 与 [api-enhanced](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced)：网易云音乐 Node.js API，扫码登录、私人漫游和听歌记录上报参考
- [CurrentMusic](https://github.com/CurrentMusic-Team/CurrentMusic)：自托管音乐播放器，网易云播放设备命名参考
- [bilibili-API-collect](https://github.com/SocialSisterYi/bilibili-API-collect)：哔哩哔哩 API 收集整理
- [BilibiliSponsorBlock](https://github.com/hanydd/BilibiliSponsorBlock)：由社区标注的 B 站视频片段数据，用于自动跳过
- [Metrolist](https://github.com/MetrolistGroup/Metrolist)：YouTube Music 第三方客户端，取流策略与分段并行下载参考
- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)：YouTube 音频流解析的备用方案
- [ejs](https://github.com/yt-dlp/ejs)：yt-dlp 的 JavaScript 挑战求解脚本，用于解出 YouTube 播放地址
- [OpenSubsonic](https://opensubsonic.github.io/) 与 [Navidrome](https://github.com/navidrome/navidrome)：自建音乐服务器的接口规范与服务端，音乐服务器功能按此对接

### 歌词

- [accompanist-lyrics-core](https://github.com/6xingyv/accompanist-lyrics-core)：歌词解析、转换与导出库
- [accompanist-lyrics-ui](https://github.com/6xingyv/accompanist-lyrics-ui)：卡拉 OK 歌词 Compose 组件
- [LDDC](https://github.com/chenmozhijin/LDDC)：多平台歌词下载匹配工具，手动匹配体验参考
- [LRCLIB](https://github.com/tranxuanthang/lrclib)：开放歌词库，可选歌词来源
- [AMLL TTML DB](https://github.com/amll-dev/amll-ttml-db)：社区维护的 TTML 逐词歌词库，用于补全逐词歌词
- [Lyricon](https://github.com/tomakino/lyricon) 与 [SuperLyricApi](https://github.com/HChenX/SuperLyricApi)：向状态栏歌词等外部应用提供当前歌词
- [HyperNotification](https://github.com/xzakota/HyperNotification)：构建小米超级岛通知
- [Capsulyric](https://github.com/FrancoGiudans/Capsulyric) 与 [InstallerX Revived](https://github.com/wxxsfxyzm/InstallerX-Revived)：超级岛歌词所用 Shizuku 适配代码的移植来源

### 播放与音频

- [AndroidX Media3](https://github.com/androidx/media)：播放核心，也为局域网一起听提供渐进式播放和保持音高的变速校正
- [FFmpeg](https://github.com/FFmpeg/FFmpeg)：通过 Media3 扩展优先解码 FLAC 与 ALAC
- [libusb](https://github.com/libusb/libusb)：USB 独占输出的设备访问
- [TagLib](https://github.com/taglib/taglib) 与 [Kyant0/taglib](https://github.com/Kyant0/taglib)：读写音频文件的标签与封面，后者提供 Android 封装
- [ExecuTorch](https://github.com/pytorch/executorch)：在本机运行卡拉 OK 的人声分离模型和歌词的逐词对齐模型
- 标准模型使用 [Free Music Archive](https://github.com/mdeff/fma) 的音乐训练，人声训练目标由 [Mel-Band RoFormer Duality](https://huggingface.co/Aname-Tommy/Mel-Band-Roformer_Duality) 生成
- 极致模型基于 [musetric/mel-band-roformer-duality-student](https://huggingface.co/musetric/mel-band-roformer-duality-student)，详见[模型说明](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4)
- 逐词对齐模型使用 [GTSinger](https://github.com/AaronZ345/GTSinger)、[M4Singer](https://github.com/M4Singer/M4Singer)、Free Music Archive 的音乐以及 RWC、CSD、Common Voice 粤语等数据训练，真实歌曲的训练目标由 [ZIPA](https://github.com/lingjzhu/zipa) 生成，全部来源见 [NOTICE](https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v3/nla-NOTICE.txt)；权重采用 CC BY-NC-SA 4.0，不可商用

### 网络、一起听与同步

- [OkHttp](https://github.com/lysine-dev/okhttp)：HTTP 与 WebSocket 客户端，用于平台请求、下载、同步和一起听
- [BeatSync](https://github.com/freeman-jiang/beatsync)：配对探针算法移植为局域网一起听的时钟同步，上游实现也用于校验 Kotlin 移植结果
- [Java-WebSocket](https://github.com/TooTallNate/Java-WebSocket)：局域网一起听房主端的 WebSocket 服务，收发房间控制消息
- [NanoHTTPD](https://github.com/NanoHttpd/nanohttpd)：本机 HTTP 服务，用于向局域网房间成员共享音源和提供听歌统计 MCP
- [zstd-jni](https://github.com/luben/zstd-jni)：压缩同步数据
- [Brotli](https://github.com/google/brotli)：解压网易云音乐的接口响应

### 界面

- [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler)：播放页初版流体背景着色器参考
- [Miuix](https://github.com/compose-miuix-ui/miuix)：连续曲率圆角与底栏交互动效的改写来源
- [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)：底栏透镜折射与色散着色器的改写来源
- [MaterialKolor](https://github.com/jordond/MaterialKolor)：由种子色生成 Material 3 配色
- [Coil](https://github.com/coil-kt/coil)：封面等图片的加载与缓存
- [ComposeReorderable](https://github.com/aclassen/ComposeReorderable) 与 [Reorderable](https://github.com/Calvin-LL/Reorderable)：列表拖拽排序
- [commonmark-java](https://github.com/commonmark/commonmark-java)：解析应用内更新日志的 Markdown

### 系统与工具

- [Shizuku](https://github.com/RikkaApps/Shizuku)：为小米超级岛和 ColorOS 锁屏岛歌词提供所需权限
- [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass)：访问系统歌词适配所需的隐藏接口
- [ZXing](https://github.com/zxing/zxing)：生成扫码登录的二维码
- [TinyPinyin](https://github.com/promeG/TinyPinyin)：中文拼音搜索与排序

AndroidX、Kotlin 等基础库见[依赖清单](./gradle/libs.versions.toml)，部分直接引入或改编的源码及其许可证见 [THIRD_PARTY_LICENSES.md](./THIRD_PARTY_LICENSES.md)。

---

## 参与、支持与许可 / Contributing, Support & License

- **参与贡献**：请先阅读 [CONTRIBUTING.md](./CONTRIBUTING.md)。核心播放、本地数据、同步与恢复链路优先维护，稳定版按功能批次手动发布。
- **支持项目**：暂不接受任何形式的捐赠，欢迎通过 Issue、PR 或分享使用体验支持项目。
- **许可证**：NeriPlayer 使用 **GPL-3.0** 发布，可自由使用、修改和分发，分发修改版时须继续遵守 GPL-3.0，详细条款见 [LICENSE](./LICENSE)。
- **Native 源码授权**：[说明](./modules/native/src/main/cpp/README.md)中列出的 NeriPlayer 自有 Native 源码另有附带署名条件的替代授权，第三方源码与未列入的内容不适用。
- **外部 Native 贡献**：提交 PR 不会自动纳入该授权，只有明确记录双授权同意时才适用。
- **第三方代码**：小米超级岛歌词的 Shizuku / XMSF 网络隔离适配移植了 GPL-3.0 的 Capsulyric 源码，见 [THIRD_PARTY_LICENSES.md](./THIRD_PARTY_LICENSES.md)。

---

<p align="center">
  <img src="https://moe-counter.lxchapu.com/:neriplayer?theme=moebooru" alt="访问计数 (Moe Counter)">
</p>

## Star History

<a href="https://www.star-history.com/?repos=cwuom%2Fneriplayer&type=timeline&legend=bottom-right">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&theme=dark&legend=bottom-right" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&legend=bottom-right" />
    <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=cwuom/neriplayer&type=timeline&legend=bottom-right" />
  </picture>
</a>
