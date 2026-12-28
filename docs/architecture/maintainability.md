[English](./maintainability_EN.md) | [中文](./maintainability.md)

# 可维护性评分

`tools_pub/quality/maintainability_score.py` 用仓库里能数出来的信号，从六个维度给可维护性打分（0–100）。`verifyModularization` 和 CI 的 “Check quality ratchets” 都会检查，CI 的 Gradle 步骤不再重复。主线自己已经跌破下限时，没有让它变得更低的 PR 只会收到警告；主线的推送检查照样失败，要单独修好。每个维度有自己的下限，只能升不能降，所以一个维度变好不能掩盖另一个维度变差。总分是加权平均，目标是 90。

## 审查结论（基线 `master@cc5accdff`）

| 问题 | 现状 | 影响 |
| --- | --- | --- |
| 上帝对象 | 13 个对象累计 1902 个耦合点：1692 个扩展成员，210 个 `var` 或非私有可变容器 | `fun X.foo()` 扩展能读写 `X` 的全部内部，改一处要先读懂整张共享状态和调用关系；`PlayerManager` 虽然没有 `var`，但 46 个文件里的 407 个扩展仍是这种形态 |
| 跨对象读内部 | 其他文件 717 处直接读上帝对象的非公开属性或嵌套类型（`AudioDownloadManager.hlsResumeStore`） | 依赖关系藏在调用点里，看不出一个类到底依赖什么；下载的三个管理器互相读对方的 owner |
| 大文件 | 96 个生产文件超过 1000 行，16 个卡在 1900–1999 行；26.8% 的生产代码行在超过 1000 行的文件里 | 人和 AI 都要分多次读完一个文件，改动容易漏看同文件的其他分支 |
| 长函数 | 15.5% 的函数代码行在超过长度上限的函数里，Composable 的 P99 是 471 行 | 分支多、难单测，CRAP 门禁覆盖不到 |
| 测试隔离 | 测试里还有 167 次按名字反射查找非公开成员（#810 前是 235） | 改字段名要到运行时才发现测试坏了 |
| 全局状态 | `DlnaCastManager` 38 个 `var`，`FloatingLyricsOverlayManager` 22 个，`LyriconManager` 16 个，`AudioReactive` 11 个 | 单例里的私有可变状态无法在测试里重建，也无法按会话隔离 |

## 评分口径

一个维度的分数是它下面各项指标的平均值，每项 0–100：

| 维度 | 权重 | 指标 | 算法 |
| --- | ---: | --- | --- |
| `size` 体量 | 20 | `fileSize` | 生产 Kotlin 代码行中，位于不超过 1000 行文件里的比例 |
| | | `functionSize` | 函数代码行中，位于不超过长度上限（普通 120、Composable 200）函数里的比例 |
| `complexity` 复杂度 | 20 | `functionComplexity` | 函数代码行中，位于认知复杂度不超过 15 的函数里的比例 |
| `coupling` 耦合 | 25 | `godObjects` | 已消除的上帝对象耦合占基准（1902）的比例。耦合 = `god-objects.json` 中每个对象的扩展成员数 + `var` 数 + 非私有可变容器数 |
| | | `internalReach` | 已消除的“跨文件读内部”占基准（717）的比例：其他生产文件里 `对象.成员` 形式引用 `object` 单例的非公开属性或嵌套类型的次数。调用它的函数算正常 API，不计入；对象自己的文件和 `<对象名>*Port.kt`、`<对象名>*Wiring.kt` 适配器属于组装根，也不计入 |
| | | `globalState` | 顶层 `object` 单例中，没有 `var`、也不对外暴露可变容器的比例。和 `godObjects` 不同，登记过没有的单例都算 |
| | | `parameterLists` | 函数的全部参数中，位于不超过 10 个参数的函数里的比例 |
| | | `classDependencies` | 构造函数的全部参数中，排在本类前 10 个以内的比例，也就是一个类直接依赖多少东西。42 个依赖的类拿掉 1 个，分数就涨一点，不用等到降到 10 个。`data`、`enum`、`annotation`、`value` 类只装数据，不计入 |
| `duplication` 重复 | 10 | `copiedCode` | 连续 12 行以上与别处相同的代码行占比，0% 得 100 分，5% 得 0 分。空格、注释、import 和只有括号的行不参与比较 |
| `testability` 可测试 | 15 | `testIsolation` | 已消除的测试反射查找占基准（235）的比例 |
| | | `checkedLogic` | Composable 以外的函数代码行中，所在文件整体受 CRAP 门禁（`crap-scope`）检查的比例 |
| `safety` 稳妥 | 10 | `riskyConstructs` | 每千行代码里的风险写法个数，0 个得 100 分，4 个得 0 分。计入 `!!`、空的 `catch`、`@Suppress`、顶层 `var`、`runBlocking` 与 `Thread.sleep`、`GlobalScope` |

认知复杂度按“读懂它要记住多少分支”计：每个 `if`、`for`、`while`、`when`、`catch` 加 1，外面每多套一层再加 1；`else`、`else if` 和一串相同的 `&&`、`||` 只加 1。`when` 的分支不另外计，里面的具名函数单独算。它是按源码文本数的近似值，不等于某个 IDE 插件给出的数字。

基准值取自 `master@cc5accdff`，写在 `config/quality/maintainability.json` 的 `reference` 里；界限写在 `limits` 里。两者之后不再改动，改了分数就无法前后比较，改动门禁也会拦下来。

上帝对象的登记标准：在其他文件里被声明了 40 个以上扩展成员，或者是带 10 个以上 `var`、可变容器的单例。登记表在 `config/quality/god-objects.json`，`god_objects.py` 同时按对象检查预算。

```bash
python3 -B tools_pub/quality/maintainability_score.py                  # 打印各信号、各指标、各维度和总分
python3 -B tools_pub/quality/maintainability_score.py --worst 20       # 列出每类问题最严重的 20 处，先改这些
python3 -B tools_pub/quality/maintainability_score.py --markdown a.md  # 把各维度和各模块的分数写成表格，CI 用它写到运行摘要页
python3 -B tools_pub/quality/maintainability_score.py --tighten        # 分数上升后把各维度的下限提到当前分数
```

某个维度比自己的下限低 0.5 分以上才失败，功能开发带来的小幅波动不会阻塞；重构 PR 合入前收紧一次。

## 现状与下一步

2026-12-28 换成六个维度时的分数：

| 总分 | size | complexity | coupling | duplication | testability | safety |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 83.33 | 92.53 | 89.30 | 95.00 | 79.01 | 48.57 | 80.33 |

同一份代码按旧口径是 94.52。旧口径只看上帝对象、跨文件读内部、文件和函数长度、测试反射，前两项早已接近满分，再改代码分数也不动。新口径把真正剩下的问题露了出来：

- **可测试**最低。Composable 以外的逻辑只有 19% 在 CRAP 门禁里，`:download:runtime` 只有 1%。给一个文件补齐测试后，把它加进对应模块的 `crap-scope`。
- **复杂度**集中在少数函数：426 个函数超过 15，占函数代码行的 11%，最高的是 `fetchPlayerAudioViaPlayerApi`（167）和 `NowPlayingScreen`（161）。
- **重复**有 1.1%，多在两个扫码登录页、下载产物协调器和统计快照实体里。
- **参数过多**的函数有 197 个，多是把一大包界面状态逐个往下传；直接依赖超过 10 个的类有 94 个，最多的是 `LocalPlaylistDetailModernContentScope`（86）、`NeriAppPreferences`（44）和 `SongPlaybackStart`（42）。

## 旧口径的进度

2026-12-27 之前按五个维度计分，权重是 40/20/20/10/10，只有一个总下限。这些分数不能和新口径直接比较。

| 节点 | 总分 | godObjects | internalReach | fileSize | functionSize | testIsolation |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `master@cc5accdff` | 23.09 | 0.0 | 0.0 | 73.2 | 84.5 | 0.0 |
| #810 + #811 | 25.98 | 0.0 | 0.0 | 73.2 | 84.5 | 28.9 |
| `GlobalDownloadManager` 状态移入 owner（#813） | 27.47 | 3.7 | 0.0 | 73.3 | 84.5 | 28.9 |
| `LocalAudioImportManager` 拆成按职责分组的无状态函数（#814） | 29.29 | 7.7 | 0.3 | 74.0 | 84.8 | 28.9 |
| `AudioDownloadManager` 拆成构造注入的 owner（#816） | 32.25 | 12.6 | 4.6 | 74.5 | 85.0 | 28.9 |
| `LocalMediaSupport` 拆成缓存 owner 和按职责分包的协作者（#817） | 38.32 | 25.3 | 8.4 | 75.4 | 85.5 | 28.9 |
| 23 个超大 UI 文件按整段声明拆分（#818） | 39.44 | 25.3 | 8.4 | 80.9 | 85.5 | 28.9 |
| 四个播放单例的状态移入可替换的 controller，DLNA 投屏按职责拆分（#819） | 41.48 | 29.9 | 8.5 | 81.3 | 85.6 | 29.8 |
| `LocalPlaylistRepository` 拆成状态、持久化和编辑协作者（#820） | 43.43 | 34.6 | 8.5 | 81.6 | 85.6 | 29.8 |
| `PlayerManager` 第一批叶子扩展改为构造注入的类（#821） | 44.91 | 38.1 | 9.1 | 81.6 | 85.7 | 29.8 |
| `ManagedDownloadStorage` 的 27 个嵌套类型原样移到顶层（#822） | 47.36 | 38.8 | 19.8 | 81.7 | 85.7 | 29.8 |
| `ManagedDownloadStorage` 拆成存储协作者（#824） | 54.88 | 55.9 | 20.4 | 83.4 | 86.4 | 31.1 |
| `DownloadExecutionRoomStore` 和 `DefaultDownloadExecutionHost` 拆成私有协作者（#825） | 64.40 | 62.2 | 54.5 | 84.1 | 86.8 | 31.1 |
| `PlayerManager` 第二批：持久化、队列、跳转、续播、心动模式、DLNA 衔接、一起听音源与歌曲元数据改为构造注入的类（#826） | 67.51 | 69.0 | 55.9 | 84.4 | 87.0 | 31.5 |
| `GlobalDownloadManager` 第一批：准入与批次展示两个枢纽及八个小文件改为构造注入的类（#827） | 71.39 | 74.9 | 63.0 | 84.8 | 87.1 | 31.5 |
| `PlayerManager` 第三批：URL 解析（按音源拆分的解析器、缓存、刷新与恢复策略）和 Media3 引擎回调改为构造注入的类（#828） | 72.44 | 77.3 | 63.0 | 85.1 | 87.2 | 31.5 |
| app、local、platform、ltwlan、sync 的单测改用编译期可检查的测试接口，不再按名字反射私有成员（#829） | 75.76 | 77.3 | 63.0 | 85.1 | 87.2 | 64.7 |
| `PlayerManager` 第四批：起播、播放控制、进度更新、队列导航和起播命令改为构造注入的类（#830） | 78.37 | 83.4 | 63.0 | 85.4 | 87.4 | 65.5 |
| `GlobalDownloadManager` 第二批：清空、目录删除与扫描、core 提交与补全发布改为构造注入的类，`AudioDownloadManager` 协作者由其接线文件注入（#831） | 82.25 | 90.2 | 67.5 | 86.4 | 88.3 | 65.5 |
| `PlayerManager` 第五批：初始化、回滚、缓存清理、offload、USB 独占控制与释放改为构造注入的类，`PlayerManager` 不再有扩展成员（#832） | 83.33 | 92.9 | 67.5 | 86.4 | 88.3 | 65.5 |
| LAN、USB、播放服务、DLNA、一起听、歌词等功能改为依赖各自的小宿主接口，由 `PlayerManager*HostPort` 转发，不再读 `PlayerManager` 内部成员（#833） | 87.82 | 92.9 | 90.0 | 86.4 | 88.4 | 65.5 |
| `GlobalDownloadManager` 第三批：批次准备与恢复、取消、启动与 post-core 恢复、网络策略、下载请求与执行、已下载歌曲播放和门面启动改为构造注入的类；13 个上帝对象都不再有扩展成员，其他文件也不再读取它们的内部成员 | 93.26 | 100.0 | 100.0 | 88.3 | 90.4 | 65.5 |

## 拆分约定

人和 AI 都按这几条改，评审也按这几条看：

1. **上帝对象只做门面和组装**：对外的命令和只读状态写成一行委托，`internal val` 持有在本文件里构造的 owner 和协调器。不加 `var`，不暴露可变容器。
2. **行为放进类**：跨 owner 的编排写成 `internal class XxxCoordinator(...)`，依赖全部走构造参数：owner 实例、其他协调器或者一个小接口（port）。不要把上帝对象本身传进去，类里也不写 `上帝对象.`。
3. **不新增 `fun 上帝对象.xxx` 扩展**：旧扩展按职责迁进协调器后删除；只是转发给 owner 的扩展直接删掉，调用方改为调用 owner。
4. **不跨文件读内部**：其他文件需要某个 owner 时由构造参数注入；嵌在上帝对象里的数据类型挪到独立文件。适配 port 的对象放在 `<对象名>*Port.kt` 或 `<对象名>*Wiring.kt` 里，这些文件只做适配和组装，不放行为，也不能用顶层 `val x get() = 对象.成员` 之类的别名把成员重新导出：那是服务定位器，依赖照样藏着，`maintainability_score.py` 会直接报错。还没拆的调用方继续写 `对象.成员`，等它自己拆分时改成注入。
5. **搬迁不改行为**：只搬代码、改接收者、显式传依赖；锁、协程作用域、线程和调用顺序保持原样。做不到的地方停下来说明，不要顺手改逻辑。
6. **测试用假依赖**：协调器用 fake port 或真实 owner 构造，不反射；迁移前覆盖薄弱的路径先补特征测试，在旧代码上跑通再迁移。
7. **体量**：文件不超过 1000 行，函数不超过 120 行（Composable 200 行）。

`PlayerManager` 的 owner 地图见 [PlayerManager 与它的 owner](./player-manager.md)。
