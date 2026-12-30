[English](./mod-case-studies_EN.md) | [中文](./mod-case-studies.md)

# Android 模组案例研究：界面、音源与音效

[主文](./mod-system.md)介绍了宿主如何调度脚本。下面四个案例分别追踪一次绘制、一次点击、一次地址解析和一个音频块。重点看哪些状态可以跨会话保留，以及迟到的结果会怎样处理。代码版本与主文一致，Android `8a9c2a5f35`，Core `786d1bba27`。

## 1. 播放页上的雪花由谁画

自带的[飘雪](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/bundled/neri.snow.js)在启动和设置变化时调用 `neri.ui.effect`，把着色器、雪量、晶体开关和透明度登记到 `player.overlay`。之后，即使脚本所在的进程已经退出，雪花仍能往下落。要解释这一点，得把脚本更新声明和应用绘制一帧分开看。

**声明何时生效**

[neri.js](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/neri.js) 在启动时发出 `ready`，之后用微任务合并接连发生的登记，再发出 `contribute`。两种消息都携带这个模组的完整声明。脚本撤掉一项动效，下一份快照里就少了这一项。

[ModManager](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) 把消息解码成 [ModContributions](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/manifest/ModContributions.kt)，用 `declaredBy` 记下声明对应的代码摘要。[ModRegistry](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/ModRegistry.kt) 先更新钩子表，再通过 `StateFlow` 发布安装列表。平时的写盘请求可以合并。下次启动时，应用从索引读到外观和页面入口，打开页面才需要向脚本取内容。

**两个模组改到同一处**

[ModAppearance.of](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ui/ModAppearance.kt) 按启用时间从晚到早处理仍生效的模组，逐项核对权限。同一模组里，当天有效的节日样式排在常规样式前。不同位置有不同的合并规则。

| 位置 | 选择规则 | 用户能看到的结果 |
|---|---|---|
| 背景、主题、封面动效 | 各自取首个可用声明 | 后开的模组只改主题时，原来的背景仍在 |
| 图标和文字 | 图标按位置合并，文字按语言和资源名合并，再做语言回退 | 两个模组可分别替换首页和媒体库图标 |
| 播放页内容前后的动效 | 剔除已停用的效果后，前景和衬底合计取前三层 | 若已有三个优先级更高的衬底，飘雪就没有位置 |

[ModContentHost](../../app/src/main/java/moe/ouom/neriplayer/ui/playback/visual/mod/ModVisuals.kt) 收集合成结果，回到前台时刷新日期。[播放页](../../app/src/main/java/moe/ouom/neriplayer/ui/playback/visual/AppNowPlayingOverlay.kt)依次绘制背景、衬底动效、播放器内容和前景动效。Android 13 及以上由 [ModShader](../../app/src/main/java/moe/ouom/neriplayer/ui/playback/visual/mod/ModShader.kt) 创建 `RuntimeShader`，绘制时传入时间和画布尺寸。调整雪量只需更新着色器参数，每帧运动都在宿主内完成。

**如何决定降画质**

[ModPlayerLayers](../../app/src/main/java/moe/ouom/neriplayer/ui/playback/visual/mod/ModPlayerLayers.kt) 将前景和衬底画布的短边限制在 900 像素，背景着色器用 540 像素。超过上限先缩小画布再放大显示，代价是丢失细节。封面效果直接作用在图片图层上，没有这一步。

[ModFrameGuard](../../app/src/main/java/moe/ouom/neriplayer/ui/playback/visual/mod/ModFrameGuard.kt) 按帧回调间隔累计时间，每满 1.5 秒判断一次。若间隔超过 28 毫秒的那些帧合计占了窗口时间的一半以上，就记一次慢窗口。飘雪先把画布短边上限降到原来的 60%，再次遇到慢窗口时把目标更新间隔加倍。连续慢窗口超过该层的容忍次数，宿主停用效果。

[ModVisualRulesTest](../../app/src/test/java/moe/ouom/neriplayer/ui/playback/visual/mod/ModVisualRulesTest.kt) 输入合成的帧间隔，检查短暂卡顿、持续变慢和恢复后的计数。判据用的是整个界面的帧回调。其他绘制工作也会影响这个信号，单凭停用记录无法确定某段着色器占用了多少 GPU 时间。

## 2. 同一张歌单封面上的两种点击

[我的首页](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/examples/my-home.js)用 `neri.ui.page` 登记 `home` 和 `playlist` 两页，再用 `neri.ui.home` 申请将 `home` 设为应用首页。脚本同时需要 `ui.home` 和 `ui.page`。[ModHomes](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/page/ModHomes.kt) 让最先取得资格的模组优先，用户可以另选。应用保留了[首页菜单](../../app/src/main/java/moe/ouom/neriplayer/ui/screen/tab/home/HomeModPage.kt)中的来源说明和恢复入口，菜单使用应用原文。

页面打开时，[ModPages](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/page/ModPages.kt) 为这次打开分配 `view` 编号。宿主发出 `page.load`，脚本交回一组内容块。[BlockReader](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/page/BlockReader.kt) 把认识的类型转换为 Kotlin 对象，跳过未知类型并记日志。[Compose 渲染器](../../app/src/main/java/moe/ouom/neriplayer/ui/screen/mod/page/PageBlocks.kt)把 `covers` 画成一排封面。点在同一张封面的不同位置，调用链随之分开。

| 操作 | 内容块交给宿主的值 | 后续调用 |
|---|---|---|
| 点封面 | `open` 目标，带歌单编号和标题 | 应用打开 `playlist` 页，脚本读取歌单，先交回至多 100 首，继续滚动时由 `page.more` 请求下一批 |
| 点封面角上的播放按钮 | `onClick` 对应的回调编号 | 宿主用 `page.run` 调回脚本。脚本先取 `neri.library.songs(id)`，再调用 `neri.player.playSongs` |

示例在切片前已经把歌曲列表读到脚本里。分页减少了第一次交给页面渲染的条目，脚本仍要容纳整份返回值。播放按钮还要经过 [SongOperations](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/SongOperations.kt) 对 `library.read` 和 `player.control` 的检查。[PlayerModPlayer](../../app/src/main/java/moe/ouom/neriplayer/core/mod/PlayerModPlayer.kt) 在主线程把歌曲和起始位置交给 `PlayerScriptPort.startQueue`。

**页面刷新时，哪些消息还能用**

[pages.js](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/pages.js) 把回调函数留在脚本里，只把编号发给应用。整页替换会递增 `revision`。等待宿主答复时，脚本把同一内容块的局部改动按字段合并，重复写入同一字段时保留最后的值。

- **迟到的内容。** [ModPageView](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/page/ModPageView.kt) 给连续的局部更新留出 50 毫秒间隔，写入时再次核对版本。[测试](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/page/ModPageViewTest.kt)让第 1 版的歌曲解析暂停，此时第 2 版排队替换整页。第 1 版随后发往同名文字块的修改会被丢弃。
- **途中的点击。** 用户可能在新内容出现前点了旧按钮。脚本得知宿主已显示新版时，仍保留前一版的回调。编号已经找不到就返回 `gone`。宿主重新载入页面，普通按钮需要再点一次。控件值的改动可以按内容块编号重新找到处理函数，再尝试一次。[ModPagesTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/page/ModPagesTest.kt) 分别覆盖这两种情况。
- **重开应用。** [PageFrames](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/page/PageFrames.kt) 为首页保留整页声明中的标题和前 16 个顶层内容块，回调编号改为互不相同的负数。模组的登录标记、代码摘要、语言、页名和参数都匹配时，[ModPageViewModel](../../app/src/main/java/moe/ouom/neriplayer/ui/viewmodel/mod/ModPageViewModel.kt) 先尝试恢复这份内容，再取新内容。缓存的旧按钮无法误调新会话中恰好同号的函数。

这三种处理分别保护页面内容、用户已经发出的操作和跨启动保存的数据。[PageFramesTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/page/PageFramesTest.kt) 还模拟了切换账号后旧写入迟到的情况。恢复出的首页仍可能落后于最新歌单，判断更新是否成功要看本次载入的结果。

## 3. 一首歌、一个地址和一份缓存

歌单里的歌可能留几年，播放地址可能几分钟后就失效。同一首歌还可能先拿到试听，登录后才拿到全曲。要决定两次请求能否接着用同一份缓存，播放器需要知道的比歌单多。

**从歌单恢复身份。** 普通模组音源用 [ModSongRef](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/extension/ModSongRef.kt) 保存模组编号和模组自己定义的歌曲编号。后者按 UTF-8 编码，再转成不带填充的 URL 安全 Base64。宿主可以从歌曲的 `audioId` 或 `mediaUri` 还原这两个编号。数字字段只容得下一个 `Long`，用摘要派生，无法从它恢复原编号。重新安装同一模组后，旧歌单能否继续播放，仍取决于音源有没有保留原编号的含义。

**选择音质。** [ModAudio.resolve](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/ModAudio.kt) 把希望得到的音质交给 [ModLevels](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/stream/ModLevels.kt) 排出候选，再依次调用 `source.url`。以 [ModSourceAnswersTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/audio/ModSourceAnswersTest.kt) 的 `lowerLevelsAreTriedOnlyWhenThatMayHelp` 为例，用户选了 `hires`，音源把自定义的 `master` 标成与它相近。

| 脚本收到的档位 | 脚本答复 | 宿主的决定 |
|---|---|---|
| `master` | 需要会员，允许尝试低一档 | 继续 |
| `lossless` | 同样拒绝，仍允许降档 | 继续 |
| `high` | 给出地址 | 结束，按应用里的 `exhigh` 存放 |

没有地址可以继续尝试。明确拒绝时需要 `tryLower` 才继续，否则保留拒绝原因。宿主最多问五档，每次准备继续时检查累计用时是否已达 20 秒。这个检查只决定还要不要发起下一次调用，最后一次答复可能晚于第 20 秒。

**从地址到文件。** [ModStreams](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/ModStreams.kt) 把返回值整理成 `ModStream`，最多保留 16 个不同地址。能识别答复里的音质时用该档，否则用这次问的档位。普通模组歌曲的缓存键取 `audioId` 的 SHA-256 前 16 字节，写成十六进制并附上音质键。[ModPlaybackUrls](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/url/resolve/ModPlaybackUrls.kt) 再区分以下情况。

- 脚本标为试听时，键尾加 `~preview`，片段时长不写入全曲时长。[下载入口](../../modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/runtime/ModDownloadSource.kt)也拒绝将这段试听保存为整首歌。这里依赖音源如实标注。
- 文件身份另记来源和文件编号，缺少编号时尝试用模组提供的 MD5。有播放列表地址时不把清单字节数当作音频长度。
- 地址有效期还剩 `T` 时，播放器按 `T − min(10 秒, T / 2)` 计算可用时间。[ModPlaybackUrlsTest](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/url/resolve/ModPlaybackUrlsTest.kt) 里 600 秒的地址按 590 秒计算，10 秒的地址仍有 5 秒可用。

**内置平台歌曲换源。** 以网易云歌曲为例，调用 `ModAudio.replace` 时先逐个询问 `playback.resolve` 的订阅者。没有可用答复时，[LxAudio](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/LxAudio.kt) 才尝试兼容的洛雪脚本。原平台可以沿用歌曲编号，跨平台要先由 [LxSongs](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/LxSongs.kt) 找到对应编号。不同版本的录音可能同名，取到地址本身无法证明录音相同。

洛雪路径把脚本、平台、音质组成候选，交错排列各条路径，再把近期反复响应慢的组合排到后面。[AttemptRace](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/AttemptRace.kt) 遇到失败立即再问，等了 1.5 秒没回音也可增开一次，生产配置最多六个候选同时在问。已有答案时，只给排在前面且仍在运行的候选最多 700 毫秒追上。

[虚拟时钟测试](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/audio/AttemptRaceTest.kt) 展示了这 700 毫秒买到了什么。表中时刻都从 A 发起时起算，A 的优先级高于 B。

| A 的答复 | B 的答复 | 选择 |
|---|---|---|
| 2,000 毫秒 | 1,500 毫秒发起，1,600 毫秒返回 | 在 2,000 毫秒选 A，多等了 400 毫秒 |
| 一直没有等到 | 1,500 毫秒发起，1,700 毫秒返回 | 在 2,400 毫秒选 B |

这两例验证了优先级与等待时间的取舍。要评估能否更快听到声音，还要计入匹配歌曲、下载和解码所用的时间。

## 4. 脚本调参数时，谁在处理声音

均衡器的滑块可以等一次跨进程调用，播放器却要连续交付音频块。脚本用 [`neri.audio.chain`](../mod/audio-effects.md) 声明效果顺序和参数，用 `neri.audio.set` 临时调参。声明随模组记录保存，临时调整只留在内存里。处理每个采样点的代码在宿主进程，音效接口不把原始 PCM 交给脚本。

```text
脚本声明和调参 → ModSound → AudioChainPlan
                                   ↓
                             AudioChainLink
                                   ↓
解码后的 PCM → KaraokeAudioSink → AudioChainSink → AudioEffectsAudioSink
```

[ModSound](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sound/ModSound.kt) 按启用时间合并仍有权限的模组。[ModSoundPlan](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sound/ModSoundPlan.kt) 允许每个模组最多 16 个节点、其中最多两个混响，总共 32 个节点。放不下时跳过整个模组，继续看下一个。在[合并测试](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/sound/ModSoundPlanTest.kt)里，四个模组依次申请 16、10、7、6 个节点。前两个用掉 26 个，第三个收到 `full`，第四个恰好能放下。这样一组配合使用的滤波器不会因为容量不足只装上一半。

[AppMods.followSound](../../app/src/main/java/moe/ouom/neriplayer/core/mod/AppMods.kt) 在发布前记录哪些模组参与处理，便于应用崩溃后追溯。记录失败时先发布空计划，30 秒后重试。[AudioChainLink](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/chain/AudioChain.kt) 用 `volatile` 字段传递最新计划和播放侧状态。发布与生效之间有时间差，界面可以通过已装入的模组集合区分“准备中”和“正在处理”。

[播放器组装代码](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/engine/ReactiveRenderersFactory.kt)把模组效果放在去人声之后、应用自带音效之前。[AudioChainSink](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/chain/AudioChainSink.kt) 每次收到 PCM 时都可能看到一份新计划。如何切换取决于[节点序列](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/playback/chain/AudioChainPlan.kt)。

- **只改参数。** 各位置的节点类型和所属模组都相同，就沿用已有的处理状态。拖动滑块时，混响尾音可以继续衰减。
- **改变结构。** 尚未出声时可以当场构建。播放中则由 [AudioChainBuilder](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/chain/AudioChainBuilder.kt) 在后台构建，交给[原生引擎](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/native/dsp/neri_dsp_chain.cpp)做 40 毫秒交叉淡化。多模组合建失败且原生库可用时，按顺序逐个尝试加入，实际装入的集合可能比计划小。
- **下游暂时写不进去。** [PcmTransformSink](../../modules/playback/runtime/src/main/java/moe/ouom/neriplayer/core/player/audio/output/PcmTransformSink.kt) 保留处理过的块。若同一块被再次提交，就接着送出剩余数据。重复计算会让回声的内部时钟比实际播放进度走得更快。

[AudioChainSinkTest](../../modules/playback/runtime/src/test/java/moe/ouom/neriplayer/core/player/audio/chain/AudioChainSinkTest.kt) 让下游连续拒收两次，第一次之后还把计划清空。第三次提交成功，模拟的原生处理函数总共只被调用一次。这个测试验证缓冲区的交接。[原生测试](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/native/tests/neri_dsp_chain_test.cpp)另用信号检查参数平滑与切换。两者都无法给出具体手机上的功耗或听感结论。

[研究目录](./README.md) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)
