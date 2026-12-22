<!-- 由 tools_pub/quality/module_graph.py 生成，不要手改；更新命令：python3 -B tools_pub/quality/module_graph.py --write -->

# 模块依赖图 / Module graph

依赖取自各模块 `build.gradle.kts` 的 `project(...)` 声明，测试依赖不画。粗线为 `api`，实线为 `implementation`，虚线为 `compileOnly` / `ksp`。
`:app` 通过 `gradle/owned-modules.txt` 依赖全部自有库，图中画成指向自有库分组的一条边。

```mermaid
flowchart TD
  app[":app"]
  subgraph owned["自有库"]
    common[":common"]
    network[":network"]
    native[":native"]
    model[":model"]
    database[":database"]
    playback_logic[":playback:logic"]
    playback_runtime[":playback:runtime"]
    download_logic[":download:logic"]
    download_runtime[":download:runtime"]
    lyrics[":lyrics"]
    platform[":platform"]
    local[":local"]
    sync[":sync"]
    listentogether[":listentogether"]
    ltwlan[":ltwlan"]
    mod[":mod"]
  end
  accompanist_lyrics_core[":accompanist-lyrics-core"]
  accompanist_lyrics_ui[":accompanist-lyrics-ui"]
  hidden_api[":hidden-api"]
  ksp_annotations[":ksp-annotations"]
  ksp_processor[":ksp-processor"]
  app --> owned
  app --> accompanist_lyrics_core
  app --> accompanist_lyrics_ui
  app --> ksp_annotations
  database --> model
  download_logic --> common
  download_logic ==> model
  download_runtime --> common
  download_runtime --> database
  download_runtime ==> download_logic
  download_runtime --> local
  download_runtime --> lyrics
  download_runtime ==> model
  download_runtime --> network
  download_runtime --> platform
  listentogether --> common
  listentogether ==> model
  listentogether --> platform
  local --> common
  local ==> database
  local --> download_logic
  local ==> ksp_annotations
  local -.->|ksp| ksp_processor
  local --> listentogether
  local --> lyrics
  local ==> model
  local --> network
  local ==> platform
  local ==> sync
  ltwlan --> common
  ltwlan ==> model
  lyrics --> accompanist_lyrics_core
  lyrics --> common
  lyrics ==> model
  mod --> common
  mod --> model
  mod --> network
  network --> common
  platform --> common
  platform ==> database
  platform ==> lyrics
  platform ==> model
  platform --> network
  playback_logic --> common
  playback_logic ==> model
  playback_runtime --> common
  playback_runtime --> database
  playback_runtime -.->|compileOnly| hidden_api
  playback_runtime --> listentogether
  playback_runtime --> local
  playback_runtime --> ltwlan
  playback_runtime --> lyrics
  playback_runtime --> model
  playback_runtime --> native
  playback_runtime --> network
  playback_runtime --> platform
  playback_runtime --> playback_logic
  playback_runtime --> sync
  sync --> common
  sync ==> model
  sync --> platform
```

| 模块 | 职责（取自模块 README 第一段） |
| --- | --- |
| `:app` | 缺少 README.md |
| [`:common`](../../modules/common/README.md) | `:common` 提供日志、集合与 JSON 辅助、搜索匹配、时间与单位转换、请求代次、协程取消保护和文件原子写入，以及共用文案、图标和语言切换。 |
| [`:network`](../../modules/network/README.md) | `:network` 提供 HTTP 协程适配、Cookie 和 Header 解析、Range 请求、代理选择、主机校验和网页登录辅助。 |
| [`:native`](../../modules/native/README.md) | `:native` 负责 Native 崩溃处理、音效 DSP 和 USB 独占音频的 C/C++ 实现，通过 Android library AAR 向 app 提供 `lib_neri.so`。它没有 Kotlin/Java 生产源码，也不依赖其他项目模块。 |
| [`:model`](../../modules/model/README.md) | `:model` 定义跨模块的歌曲、歌单、播放与下载状态、音效、歌曲百科、平台响应、歌词、设置、存储统计、同步和一起听协议模型，不依赖其它项目实现。 |
| [`:database`](../../modules/database/README.md) | `:database` 管理 `NeriUserDataDatabase`、Room 实体、DAO、存储入口和版本升级，保存歌单、历史、统计、播放队列、下载记录与平台缓存。 |
| [`:playback:logic`](../../modules/playback/logic/README.md) | `:playback:logic` 提供播放决策、进度恢复、状态协调、PCM 处理和队列规则。 |
| [`:playback:runtime`](../../modules/playback/runtime/README.md) | `:playback:runtime` 负责 Media3 播放器、音源解析、后台服务、音频焦点、音效、USB 独占输出、DLNA / UPnP 投送及浮窗和蓝牙歌词。 |
| [`:download:logic`](../../modules/download/logic/README.md) | `:download:logic` 提供下载准入、状态迁移、重试、并发和文件所有权规则，以及命名、引用访问和元数据编解码。 |
| [`:download:runtime`](../../modules/download/runtime/README.md) | `:download:runtime` 负责下载传输、Room 队列、受管文件、目录迁移和恢复，以及 WorkManager 与 JobScheduler 接入。 |
| [`:lyrics`](../../modules/lyrics/README.md) | `:lyrics` 负责 LRC、YRC、TTML 解析、翻译对齐、嵌入歌词、时间偏移，以及 Lyricon 和 SuperLyric 接入。远程歌词检索由 `:platform` 处理。 |
| [`:platform`](../../modules/platform/README.md) | `:platform` 集中管理 Bilibili、网易云音乐、YouTube Music、Subsonic 音乐服务器，以及评论、歌曲百科、远程歌词和元数据搜索。歌词解析和 Lyricon 接入在 `:lyrics`。 |
| [`:local`](../../modules/local/README.md) | `:local` 管理本地媒体、歌单、设置、历史、统计、备份、存储占用和缓存清理，并接入 GitHub/WebDAV 同步。 |
| [`:sync`](../../modules/sync/README.md) | `:sync` 通过 GitHub 或 WebDAV 同步歌单、歌曲、历史与统计，负责传输、编解码、合并和冲突重试。共享模型在 `:model`，Android 仓库与 Worker 适配在 `:local`。 |
| [`:listentogether`](../../modules/listentogether/README.md) | `:listentogether` 管理房间会话、连接恢复、控制与播放同步，以及 HTTP/WebSocket 协议。共享模型在 `:model`，服务端在 `np-submodule/NeriPlayer-LTW`。 |
| [`:ltwlan`](../../modules/ltwlan/README.md) | 手机内 Java-WebSocket 服务端 + 注入的 OkHttp 客户端。主控通过回环连接执行与成员相同的 NTP 和播放调度。app 只组装宿主、反馈和 Compose 界面；播放器适配在 `:playback:runtime/core/player/lan`，协议模型在 `:model/data/model/lan`。 |
| [`:mod`](../../modules/mod/README.md) | `:mod` 运行用户安装的模组脚本，并保证它们只能做用户允许的事。写模组请看 docs/mod，设计理由和实测数据见 docs/architecture/mod-system.md。 |

非自有构建单元：`:accompanist-lyrics-core`、`:accompanist-lyrics-ui`、`:hidden-api`、`:ksp-annotations`、`:ksp-processor`。
