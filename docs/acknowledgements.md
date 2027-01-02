[English](./acknowledgements_EN.md) | [中文](./acknowledgements.md) | [Türkçe](./acknowledgements_TR.md)

# 鸣谢

NeriPlayer 参考或使用了以下开源项目，感谢它们的作者和贡献者。

## 平台接口与音源解析

- [netease-cloud-music](https://github.com/chaunsin/netease-cloud-music)：网易云音乐 API 的 Go 实现，接口参考
- [NeteaseCloudMusicApi](https://github.com/Binaryify/NeteaseCloudMusicApi) 与 [api-enhanced](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced)：网易云音乐 Node.js API，扫码登录、私人漫游和听歌记录上报参考
- [CurrentMusic](https://github.com/CurrentMusic-Team/CurrentMusic)：自托管音乐播放器，网易云播放设备命名参考
- [bilibili-API-collect](https://github.com/SocialSisterYi/bilibili-API-collect)：哔哩哔哩 API 收集整理
- [BilibiliSponsorBlock](https://github.com/hanydd/BilibiliSponsorBlock)：由社区标注的 B 站视频片段数据，用于自动跳过
- [Metrolist](https://github.com/MetrolistGroup/Metrolist)：YouTube Music 第三方客户端，取流策略与分段并行下载参考
- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)：YouTube 音频流解析的备用方案
- [ejs](https://github.com/yt-dlp/ejs)：yt-dlp 的 JavaScript 挑战求解脚本，用于解出 YouTube 播放地址
- [OpenSubsonic](https://opensubsonic.github.io/) 与 [Navidrome](https://github.com/navidrome/navidrome)：自建音乐服务器的接口规范与服务端，音乐服务器功能按此对接

## 歌词

- [accompanist-lyrics-core](https://github.com/6xingyv/accompanist-lyrics-core)：歌词解析、转换与导出库
- [accompanist-lyrics-ui](https://github.com/6xingyv/accompanist-lyrics-ui)：卡拉 OK 歌词 Compose 组件
- [LDDC](https://github.com/chenmozhijin/LDDC)：多平台歌词下载匹配工具，手动匹配体验参考
- [LRCLIB](https://github.com/tranxuanthang/lrclib)：开放歌词库，可选歌词来源
- [AMLL TTML DB](https://github.com/amll-dev/amll-ttml-db)：社区维护的 TTML 逐词歌词库，用于补全逐词歌词
- [Lyricon](https://github.com/tomakino/lyricon) 与 [SuperLyricApi](https://github.com/HChenX/SuperLyricApi)：向状态栏歌词等外部应用提供当前歌词
- [HyperNotification](https://github.com/xzakota/HyperNotification)：构建小米超级岛通知
- [Capsulyric](https://github.com/FrancoGiudans/Capsulyric) 与 [InstallerX Revived](https://github.com/wxxsfxyzm/InstallerX-Revived)：超级岛歌词所用 Shizuku 适配代码的移植来源

## 播放与音频

- [AndroidX Media3](https://github.com/androidx/media)：播放核心，也为局域网一起听提供渐进式播放和保持音高的变速校正
- [FFmpeg](https://github.com/FFmpeg/FFmpeg)：通过 Media3 扩展优先解码 FLAC 与 ALAC，也用来解码 APE
- [libusb](https://github.com/libusb/libusb)：USB 独占输出的设备访问
- [TagLib](https://github.com/taglib/taglib) 与 [Kyant0/taglib](https://github.com/Kyant0/taglib)：读写音频文件的标签与封面，后者提供 Android 封装
- [ExecuTorch](https://github.com/pytorch/executorch)：在本机运行卡拉 OK 的人声分离模型和歌词的逐词对齐模型
- 标准模型使用 [Free Music Archive](https://github.com/mdeff/fma) 的音乐训练，人声训练目标由 [Mel-Band RoFormer Duality](https://huggingface.co/Aname-Tommy/Mel-Band-Roformer_Duality) 生成
- 极致模型基于 [musetric/mel-band-roformer-duality-student](https://huggingface.co/musetric/mel-band-roformer-duality-student)，详见[模型说明](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v5)
- 空间音频的乐器识别网络使用 Free Music Archive 的音乐训练，训练目标由 [Demucs](https://github.com/facebookresearch/demucs) 和 Mel-Band RoFormer Duality 生成；权重采用 CC BY-SA 4.0
- 由应用渲染的空间音频参考了 MIT 媒体实验室 Bill Gardner 和 Keith Martin 的 [KEMAR 假人头测量](https://sound.media.mit.edu/resources/KEMAR.html)，只用到由它算出的时间差和大小差
- 逐词对齐模型使用 [GTSinger](https://github.com/AaronZ345/GTSinger)、[M4Singer](https://github.com/M4Singer/M4Singer)、Free Music Archive 的音乐以及 RWC、CSD、Common Voice 粤语等数据训练，真实歌曲的训练目标由 [ZIPA](https://github.com/lingjzhu/zipa) 生成，全部来源见 [NOTICE](https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v3/nla-NOTICE.txt)；权重采用 CC BY-NC-SA 4.0，不可商用

## 网络、一起听与同步

- [OkHttp](https://github.com/lysine-dev/okhttp)：HTTP 与 WebSocket 客户端，用于平台请求、下载、同步和一起听
- [BeatSync](https://github.com/freeman-jiang/beatsync)：配对探针算法移植为局域网一起听的时钟同步，上游实现也用于校验 Kotlin 移植结果
- [Java-WebSocket](https://github.com/TooTallNate/Java-WebSocket)：局域网一起听房主端的 WebSocket 服务，收发房间控制消息
- [NanoHTTPD](https://github.com/NanoHttpd/nanohttpd)：本机 HTTP 服务，用于向局域网房间成员共享音源和提供听歌统计 MCP
- [zstd-jni](https://github.com/luben/zstd-jni)：压缩同步数据
- [Brotli](https://github.com/google/brotli)：解压网易云音乐的接口响应

## 界面

- [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler)：播放页初版流体背景着色器参考
- [Miuix](https://github.com/compose-miuix-ui/miuix)：连续曲率圆角与底栏交互动效的改写来源
- [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)：底栏透镜折射与色散着色器的改写来源
- [MaterialKolor](https://github.com/jordond/MaterialKolor)：由种子色生成 Material 3 配色
- [Coil](https://github.com/coil-kt/coil)：封面等图片的加载与缓存
- [ComposeReorderable](https://github.com/aclassen/ComposeReorderable) 与 [Reorderable](https://github.com/Calvin-LL/Reorderable)：列表拖拽排序
- [commonmark-java](https://github.com/commonmark/commonmark-java)：解析应用内更新日志的 Markdown
- [QuickJS-ng](https://github.com/quickjs-ng/quickjs)：运行模组脚本的 JavaScript 引擎
- [洛雪音乐助手](https://github.com/lyswhut/lx-music-mobile)：模组兼容其自定义源的接口约定

## 系统与工具

- [Shizuku](https://github.com/RikkaApps/Shizuku)：为小米超级岛和 ColorOS 锁屏岛歌词提供所需权限
- [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass)：访问系统歌词适配所需的隐藏接口
- [ZXing](https://github.com/zxing/zxing)：生成扫码登录的二维码
- [TinyPinyin](https://github.com/promeG/TinyPinyin)：中文拼音搜索与排序

AndroidX、Kotlin 等基础库见[依赖清单](../gradle/libs.versions.toml)，部分直接引入或改编的源码及其许可证见 [THIRD_PARTY_LICENSES.md](../THIRD_PARTY_LICENSES.md)。
