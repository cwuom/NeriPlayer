[English](./player-manager_EN.md) | [中文](./player-manager.md)

# PlayerManager 与它的 owner

`PlayerManager` 是播放器对外的门面：公开的播放命令、只读状态流，以及对各 owner 的引用。它自己不持有可变状态（`var` 与非私有 `MutableStateFlow` 等容器都为 0），由 `tools_pub/quality/god_objects.py` 门禁保证只减不增。

状态和只关心这份状态的行为都在 owner 类里：状态是私有的或 `private set`，修改只能走具名方法。owner 需要读播放器的其他状态时，依赖一个小接口（port），由 `PlayerManager*Port` 对象适配到 `PlayerManager`；单测用假 port。

## owner 一览

| `PlayerManager` 上的引用 | 类型（包） | 负责 |
| --- | --- | --- |
| `engine` | `PlayerEngineHandles`（`lifecycle/runtime`） | `application`、`player`、播放缓存与条件 HTTP 工厂、初始化门控、状态文件、缓存上限、offload 启动回退标记、系统解码器跟不上时改用内置 FFmpeg 的标记和按输出类别、编码记录的卸载故障 |
| `runtimeSession` | `PlayerRuntimeSession`（`lifecycle/runtime`） | `ioScope` / `mainScope` 与每次初始化重建的 owner（统计、USB 路由与存活、音频设备路由、音效、传输、睡眠定时器），重建时带入上一轮的 USB 状态 |
| `initialization` | `PlayerInitialization`（`lifecycle`） | 串联会话准备、偏好恢复、引擎初始化、设置订阅和失败回滚 |
| `initialization` 的协作者 | `PlayerStartupPreferences` / `PlaybackEngineFactory` / `PlayerSettingsObservers` | 应用启动偏好、装配 Media3 引擎和数据源、订阅播放设置与已提交的歌词覆盖 |
| `audioOffload` / `audioRouteControl` | `PlaybackAudioOffload` / `PlaybackAudioRouteControl` | 更新 offload 偏好、处理音频变嘈杂和 USB 独占设置及恢复取消 |
| `cacheClearing` / `playerRelease` | `PlaybackCacheClearing` / `PlayerRelease` | 清理音频和图片缓存，按顺序释放播放会话与引擎 |
| `playerPreferences` | `PlayerPreferencesOwner`（`preferences`） | 设置快照：音质、歌词来源、歌词输出、播放行为、输出路由；按主题原子更新，返回旧值供观察者比较 |
| `playbackVolume` | `PlaybackVolumeOwner`（`playback/volume`） | 淡入淡出、延迟暂停、音频路由丢失时的静音与恢复 |
| `playbackAttempt` | `PlaybackAttemptOwner`（`playback/attempt`） | 当前起播：请求令牌、`playJob`、待加载状态、候选地址、失败计数、位置代数、曲目结束去重 |
| `songPlaybackStart` | `SongPlaybackStart`（`playback/start`） | 按顺序走完一次起播，自己不做事，只决定走到哪一步停下 |
| 起播的各个阶段 | `PlaybackStartAdmission` / `PlaybackRequestOpening` / `PlaybackStartPrefetch` / `PlayerMediaLoading` / `PlaybackStartAnnouncement` | 能不能放和从哪里放；换上新的请求编号；让后台预取让路；播放器先停下；界面、通知和存档先换歌 |
| 找地址和收尾 | `PlaybackStartRun` / `PlaybackSourceResolution` / `ResolvedMediaStart` / `UnplayableSongHandling` / `PlaybackSongHydration` | 后台找地址并按结果分派；选候选地址并交给播放器；放不成时跳过、停下或提示；顺手补封面和歌曲信息 |
| `managedStart` | `ManagedPlaybackStart`（`playback/start`） | 起播淡入、主线程操作、USB 音频路由与引擎循环模式同步 |
| `playbackTransport` | `PlaybackTransport`（`playback`） | 播放、暂停、继续、保留队列停止与等待共享音源 |
| `progressUpdates` | `PlaybackProgressUpdates`（`playback`） | 播放进度轮询、自动跳过、歌词同步和进度落盘 |
| `queueNavigation` | `PlaybackQueueNavigation`（`playback`） | 上一首、下一首、曲目结束、失败推进、随机与循环 |
| `playbackStartCommands` | `PlaybackStartCommands`（`playback/start`） | 从歌单、当前队列和 B 站视频启动播放 |
| `playbackCandidates` | `PlaybackCandidateFailover`（`playback/attempt`） | 备用地址的配置、清除与切换 |
| `playbackStartupWatchdog` / `playbackRuntimeWatchdog` | `watchdog` 包 | 起播卡顿与播放中卡顿的轮询和恢复，决策在 `:playback:logic` 的策略里 |
| `playbackProgressTicker` | `PlaybackProgressTicker`（`watchdog`） | 进度轮询任务 |
| `urlRefresh` | `PlaybackUrlRefreshState`（`url/refresh`） | 在途刷新、冷却、B 站 HTTP 错误去重、服务端曲目的一次性恢复位置 |
| `currentMedia` | `CurrentPlaybackMediaOwner`（`url/refresh`） | 当前解析出的媒体地址、音频信息与解析时间 |
| `songUrlResolver` | `SongUrlResolver`（`url/resolve`） | 在本地文件、缓存、服务端及各平台音源之间选择播放地址 |
| `platformPlaybackUrls` / `shareablePlaybackStreams` | `NeteasePlaybackUrls` / `BiliPlaybackUrls` / `YouTubePlaybackUrls` / `ShareablePlaybackStreams` | 平台音源解析与局域网、一起听可共享地址 |
| `songUrlResolver` 的本地解析协作者 | `LocalPlaybackUrls` | 受管理的本地文件与下载地址查询、权限检查和重试 |
| `playbackMediaItems` / `playbackUrlCache` | `PlaybackMediaItems` / `PlaybackUrlCache` | 媒体项和缓存键、离线缓存校验与失效处理 |
| `urlRefresher` | `PlaybackUrlRefresher` | 发起地址刷新、应用结果和恢复播放 |
| 每次引擎初始化时装配 | `PlaybackPlayerListener` / `PlaybackPlayerErrorHandling` | 同步处理 Media3 回调并按顺序尝试播放错误恢复 |
| 每次引擎初始化时装配 | `DecoderStarvationFallback` | 歌已缓冲好却一直断音、进度也落后时，改用内置 FFmpeg 解码 |
| `playbackDemand`、`mediaPrefetcher`、`youtubePrefetch`、`genericUrlPrefetch` | `prefetch` 包 | 播放需求优先、写入播放缓存、YouTube 窗口与预热、下一首通用预取 |
| `externalLyricOutput` | `ExternalLyricOutputOwner`（`lyrics/output`） | 蓝牙/灵动岛/悬浮歌词行、ColorOS 时间轴、小米超级岛与实况通知、Lyricon |
| `lyricsCaches` | `PlayerLyricsCaches`（`metadata`） | 网易云与 YouTube Music 歌词 LRU |
| `nowPlaying` | `NowPlayingStateOwner`（`state`） | 当前曲目、playWhenReady、引擎状态、播放按钮状态、循环模式、输出设备、队列展示版本、来源歌单 |
| `playbackResume` | `PlaybackResumeOwner`（`state`） | 继续播放意图、本会话禁止自动恢复、冷启动待恢复进度 |
| `statePersistClock`、`eventChannels`、`localPlaylists` | `state` 包 | 落盘节流、一次性事件与命令、本地歌单镜像 |
| `playbackStatus`、`playbackProgressOwner`、`listenTogetherGate`、`playbackFade`、`lyricDefaultOffsets`、`queueStore` 等 | 既有 owner | 播放进度与播放态、时长、一起听闸门、淡入淡出偏好、歌词默认偏移、队列 |
| `lyricsLoader` / `lyricOffsetEditor` | `LyricsLoader` / `LyricOffsetEditor` | 歌词来源解析和平台歌词加载，用户偏移更新和默认偏移迁移 |
| `cacheAndQualitySettingsObservers` / `playbackBehaviorSettingsObservers` | `CacheAndQualitySettingsObservers` / `PlaybackBehaviorSettingsObservers` | 缓存、音质、播放行为和歌单订阅 |
| `soundSettingsObservers` / `lyricSettingsObservers` | `SoundSettingsObservers` / `LyricSettingsObservers` | 淡入淡出、音效、歌词来源与输出、B 站字幕偏好订阅 |
| `storageCacheMaintenance` / `playbackCacheDescriptors` | `StorageCacheMaintenance` / `PlaybackCacheDescriptors` | 带保留计划的缓存清理和估算，播放缓存描述符与安全标记 |
| `trafficAwarePlaybackQuality` / `neteaseFallbackResolver` | `TrafficAwarePlaybackQuality` / `NeteaseFallbackResolver` | 按网络类型选择音质，网易云本地与 B 站备选音源 |
| `storagePermissionEvents` / `serverPlayback` / `neteaseInputFormat` | `StoragePermissionEvents` / `ServerPlayback` / `NeteaseInputFormat` | 本地授权错误、服务器曲目地址和错误恢复、网易云实际输入格式 |
| `currentSongFavorites` / `localMetadataBaseline` | `CurrentSongFavorites` / `LocalMetadataBaseline` | 当前曲目收藏和加入歌单，本地元数据原始值保留 |
| `usbRoutePlayerSnapshots` / `lateLongFormResume` / `platformPlayHistoryObserver` | `UsbRoutePlayerSnapshots` / `LateLongFormResume` / `PlatformPlayHistoryObserver` | USB 播放快照、长音频延迟续播、平台播放历史上报 |
| `statePersistence` | `PlayerStatePersistence` | 播放状态快照、延时与即时写入、队列恢复、冷启动续播与本地音源校验 |
| `queueCommands` | `PlaybackQueueCommands` | 队列展示快照、单首与批量插入、移动、移除与远端队列应用 |
| `mutations` / `metadataPublication` | `SongMetadataMutations` / `SongMetadataPublication` | 串行提交元数据，发布到队列、当前曲目与各仓库 |
| `customMetadata` / `localAssets` | `SongCustomMetadata` / `LocalSongAssetWriter` | 手动元数据编辑、本地标签和词图写入 |
| `lyricPersistence` | `SongLyricPersistence` | 歌词与译文修改、侧载保存、应用已提交的歌词覆盖 |
| `heartbeat` / `seek` | `PlaybackHeartbeat` / `PlaybackSeek` | 心动模式的开关与续填、进度跳转及输出同步 |
| `listenTogetherStreams` | `ListenTogetherStreams` | 一起听共享及回退音源 |
| `sourceHold` | `PlaybackSourceHold`（`hold`） | `PlaybackNetworkResume` 在网络恢复后尝试续播，`PlaybackStorageHold` 在存储卡或 U 盘重新挂载且文件可读后尝试续播 |
| `serviceRestart` / `outputSettings` | `PlaybackServiceRestart` / `OutputSettingsObservers` | 服务重启前保存播放位置与意图，订阅输出与 USB 设置 |
| `serverRecovery` / `dlnaPlayback` | `ServerPlaybackRecovery` / `DlnaPlaybackBridge` | 服务器音源失败后的重试位置、DLNA 播放衔接与缓存读取 |

## 功能宿主接口

功能代码通过宿主接口访问播放器。适配器转发调用并返回原有状态流，功能代码负责决策。

| 功能 | 接口 | 适配器文件 |
| --- | --- | --- |
| 局域网播放 | `LanPlayerHost` | `lan/PlayerManagerLanHostPort.kt` |
| USB 独占 | `UsbExclusivePlayerHost` | `usb/PlayerManagerUsbExclusiveHostPort.kt` |
| 播放服务 | `PlaybackServicePlayerHost` | `service/PlayerManagerPlaybackServiceHostPort.kt` |
| DLNA 会话 | `DlnaSessionPlayerHost` | `dlna/session/PlayerManagerDlnaSessionHostPort.kt` |
| Lyricon | `LyriconLyricsPlayerHost` | `integration/lyrics/PlayerManagerLyriconLyricsHostPort.kt` |
| 一起听 | `ListenTogetherPlaybackHost`、`ListenTogetherStreamPlayerHost` | `ltw/PlayerManagerListenTogetherHostPort.kt` |
| 播放看门狗 | `PlaybackWatchdogPort`、`PlaybackStartupWatchdogPort`、`PlaybackRuntimeWatchdogPort` | `watchdog/PlayerManagerWatchdogPort.kt` |
| 播放失败恢复 | `PlaybackFailureRecoveryPort` | `PlayerManagerFailureRecoveryWiring.kt` |

## 约定

- 新状态放进合适的 owner，或新建 owner。`PlayerManager.kt` 负责门面和依赖组装。门禁会拦下 `var`、非私有可变容器、扩展文件和行数的增长。
- 读频繁的句柄在门面上保留只读 getter（`player`、`ioScope`、`initialized` 等），写入一律通过 owner 的方法。
- `PlayerManager` 的生产实现已全部迁到职责类和门面成员，扩展成员为零。跨 owner 编排通过构造参数接收协作者，需要回调门面时通过小接口接入。
- 测试改状态用 owner 上标了 `@VisibleForTesting` 的钩子（`installForTest`、`overrideForTest`、`restoreForTest` 等），不要反射 `PlayerManager` 的字段。
- owner 类在 `config/quality/crap-scope/playback-runtime.json` 的范围内，新增方法要有单测，CRAP ≤ 9。
