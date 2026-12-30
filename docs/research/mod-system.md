[English](./mod-system_EN.md) | [中文](./mod-system.md)

# Android 模组系统（MOD）的架构、运行时 Hook 与性能评估

> **概要**　用户切走一首歌时，模组为它发出的联网请求该不该取消？如果下一首也在等这次登录续期，取消会让两首都播不了。如果从不取消，连续切歌又可能把请求名额占满。宿主得弄清楚谁发起了操作、用户现在还允许它做什么，以及还有谁在等结果。

| 项目 | 内容 |
|---|---|
| 文档版本 | 1.1，2026-12-31 |
| 对应代码 | NeriPlayer [`8a9c2a5f35`](https://github.com/cwuom/NeriPlayer/tree/8a9c2a5f350786484d5ee79bd47a2877386f6376)，共用脚本与示例见 [NeriPlayer-Core 的 mod 目录](https://github.com/cwuom/NeriPlayer-Core/tree/786d1bba276262828202db279e3e4603310f6663/mod) |
| 首次实现 | 2026-12-22，`2575584d92`，次日随 [#1087](https://github.com/cwuom/NeriPlayer/pull/1087) 合并 |
| 测量来源 | 2026-12-22 至 23 日的[架构记录](../architecture/mod-system.md#6-实测开销)。第 5.2 节另列本版主机复测。未重测 Android 启动和内存 |

要安装模组，见[使用手册](../user-guide.md#使用模组)。要写一个，见[开发手册](../mod/README.md)。本文讨论 Android 宿主的设计。[iOS](../../ios/README.md) 也能读取模组文件，但脚本和应用在同一个进程里运行。

本文跟踪三条路径。批量下载展示宿主怎样在运行时把决定交给脚本，暂停按钮展示一次点击跨越哪些授权检查，逐字歌词展示怎样把高频工作留在接收端。各节区分源码约束、测试构造的时序和实测结果。图中的编号是示例，源码相对链接随分支更新，复查时请固定上表中的两个提交。

[架构与通信](#1-哪些工作交给脚本) · [运行时 Hook](#16-一次批量下载怎样经过-hook) · [安装与界面](#2-从预览到执行) · [权限管理](#31-用户点了暂停宿主还要检查什么) · [音源与音效](./mod-case-studies.md#3-一首歌一个地址和一份缓存) · [功耗与调度](#41-什么情况下值得启动脚本) · [故障恢复](#43-隔离进程结束时先通知谁) · [测量](#5-测到的开销) · [复查方法](#6-怎样复查)

## 1. 哪些工作交给脚本

应用在播放、歌词和界面上提供一组固定的入口。脚本能登记歌词改写函数，也能交出配色、图标或页面描述。让应用自己绘制页面，可以避免每帧向另一个进程询问按钮放在哪里。代价是新交互需要宿主先增加接口。

[Android 清单](../../modules/mod/src/main/AndroidManifest.xml)把脚本服务注册为不对外导出的 `isolatedProcess`。各模组有自己的 [ModIsolate](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModIsolate.kt)、线程和引擎，**共享一个隔离进程**。这能把脚本执行和应用权限分开，却也意味着一次进程退出会中断多个模组。

### 1.1 模块依赖和运行时通信

这里把安装、调度脚本并代它执行操作的应用代码统称为**宿主**。研究这套架构时要区分两张图。构建时，`:app` 依赖 `:mod`，后者只依赖几个基础库。运行时，`:mod` 可以反过来请求播放器执行操作，因为应用在创建管理器时传入了一组服务实现。这个方向的变化发生在接口调用上，Gradle 依赖图没有环。

```mermaid
flowchart TD
  subgraph Host["Android 主进程"]
    A["AppMods · 播放器与界面适配"]
    M["ModManager · 安装与状态变更"]
    R["ModRegistry · 已安装模组快照"]
    H["ModHooks · 订阅表"]
    T["ModRuntime · 会话与等待者"]
    B["ModBroker · 操作和授权"]
    S["ModHostServices · 应用提供的实现"]
    A --> M --> R --> H --> T
    T --> B --> S
    S --> A
  end
  subgraph Service["共享隔离进程"]
    D["ModSandboxService"]
    I["ModIsolate A · 线程与引擎"]
    J["ModIsolate B · 线程与引擎"]
    D --> I
    D --> J
  end
  T <-->|Binder| D
  K["Core 的运行库和模组代码"] -->|启动时装入| T
```

图中的箭头表示运行时传递数据或调用服务。读代码可以从以下四个边界开始。

| 边界 | 由谁持有状态 | 跨过边界的内容 |
|---|---|---|
| 应用与库 | [AppMods](../../app/src/main/java/moe/ouom/neriplayer/core/mod/AppMods.kt) 组装播放器、歌单、平台、屏幕、设备、音效和账号存储的适配器 | [AndroidMods](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/AndroidMods.kt) 将这些实现、应用目录、时钟、资源读取函数和沙箱连接器装入 [ModEnvironment](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModEnvironment.kt) |
| 库与构建产物 | [`:mod` 构建脚本](../../modules/mod/build.gradle.kts) 声明对 `:common`、`:model`、`:network` 的依赖，打包 Core 的 `mod/assets` 并编译 JNI | 运行库是随应用交付的资源。示例与类型声明还作为主机测试输入，跨端复查应固定同一个 Core 提交 |
| 主进程与隔离服务 | 主进程保有安装索引、权限和实际服务。隔离服务按模组管理引擎 | 启动数据、调用参数、请求、回答和故障通知。宿主不把播放器对象或 Android `Context` 交给脚本 |
| Kotlin 与原生引擎 | [JNI 适配](../../modules/mod/src/main/cpp/script_jni.cpp)连接脚本宿主和 [QuickJS-ng 封装](../../modules/mod/src/main/cpp/script_engine.cpp) | 传入源码与消息，取回结果或错误。模块加载、任务队列和内存记账在引擎侧完成 |

`AppMods.start` 在后台读取索引，同时安排播放事件、音效、定时任务和服务监听。读取索引后，`ModManager.load` 会同步自带模组，为刚变更或还没有成功发布声明的模组安排启动。因此，**没有运行中的脚本进程**和**主进程没有做任何工作**是两个不同的测量命题。第 5 节的启动实验只测了其中一部分。

### 1.2 事件、变换和查询的语义

[ModHooks](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) 从正在生效的模组中筛出有相应授权的事件和钩子。它先写订阅者表，再写位掩码。掩码回答“是否值得构造参数”，具体执行仍要核对订阅关系。三种调用方式在同一组模组上可以给出完全不同的结果。

| 操作 | 多个订阅者时的行为 | 可观察的后果 |
|---|---|---|
| `emit` | 构造一次参数，分别启动协程，投递前再看订阅是否存在 | 发布者不等回答，监听者完成的顺序没有保证 |
| `fold` | 按订阅顺序逐个询问，前一个结果作为下一个输入。某个调用失败时保留进入该步前的值 | 顺序影响结果。慢的订阅者会增加后续等待时间 |
| `firstAnswer` | 按顺序找第一个能解析且仍有资格回答的结果 | 先前的回答无效时才继续，和配套案例中的洛雪音源并发查询不同 |

设初值为 `x`，模组 A、B 依次把它变成 `A(x)` 和 `B(A(x))`。B 等待期间用户撤销 A 的权限，即使 B 仍有权限，宿主也无法从最后的值中单独扣掉 A 的贡献。`fold` 记录实际替换过结果对象的模组，返回前复查它们是否仍订阅。只要有一个已经退出，就返回 `x`。这样会同时舍弃 B 的改动，但不必重跑可能产生副作用的处理器。这里恢复的仅是这次计算的返回值，已经完成的外部操作无法据此撤销。

### 1.3 一次调用为什么有两组编号

假设一个模组订阅了 `playback.quality`，每次选音质前都从自己的存储里读一次偏好。下面取一个已就绪的会话，假定用户已经授予 `playback.modify` 和 `storage`。编号用来演示消息如何配对，图中省略了 JSON 的其他字段。

```mermaid
sequenceDiagram
    participant P as 播放器
    participant R as ModRuntime.Session
    participant S as ModSandboxService
    participant J as ModIsolate
    participant B as ModBroker
    P->>R: 经 ModHooks 请求音质
    R->>R: 登记 calls[7]
    R-)S: deliver(invoke, id=7, name=playback.quality)
    S-)J: 排入脚本线程
    J->>R: message(request, id=21, call=7, operation=storage.get)
    R->>R: 登记 requests[21] 并启动协程
    R-->>J: 回调返回
    R->>B: 协程核对授权并读取偏好
    B-->>R: 读取结果
    R-)S: deliver(settle, id=21)
    S-)J: 排入脚本线程
    J->>R: message(reply, id=7)
    R-->>P: 经 ModHooks 返回音质
```

[ModRuntime.Session](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) 里的两张表面向不同的等待者。

| 表 | 登记的对象 | 怎样结束 |
|---|---|---|
| `calls[7]` | 应用等脚本回答的 `CompletableDeferred` | `reply` 按调用编号取走并完成它。调用结束时也会清理，迟到的回答找不到等待者就丢弃 |
| `requests[21]` | 宿主替脚本执行操作的协程任务 | `settle` 按请求编号把结果交回脚本，任务结束时移除记录。脚本也能用 `abort` 取消指定任务 |

一次调用能引出多个请求，计时器也能独立发起请求。`call=7` 把这次操作关联到一次调用。没有 `call` 时，若只剩一个未完成的调用，轨迹会借用它的来源。询问用户所需的 `ModCaller` 仍按明确的编号查找，不能从轨迹的推断中取得。编号在新会话里可以重用，所以发出 `settle` 前还要检查会话对象是否仍是当前实例。

这条路径的两个方向有不同的等待方式。[IModSandbox](../../modules/mod/src/main/aidl/moe/ouom/neriplayer/mod/sandbox/IModSandbox.aidl) 的 `start`、`deliver` 和 `stop` 用 `oneway`，宿主提交后无需等脚本执行完成。反向的 [IModHost](../../modules/mod/src/main/aidl/moe/ouom/neriplayer/mod/sandbox/IModHost.aidl) 是同步接口，脚本线程发完一条消息要等接收方返回才能继续。宿主的 Binder 线程解析请求，先登记任务及清理回调，再调度协程。图中只画了一种时序，协程可能在同步回调返回前就开始工作。同步接收限制了单个脚本连续发送的速度，后台操作的并发量仍需另设上限。

[ModIsolate](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModIsolate.kt) 把启动、消息和计时器回调交给同一个单线程执行器。多个宿主请求可以同时在途，结果回到同一个引擎时仍逐个处理。长时间执行的回调会延后排在它后面的消息。重复计时器从上一次执行结束后再等至少 250 毫秒，每个实例最多同时保留 256 个计时器。

### 1.4 消息大小、等待时间与会话寿命

两个方向还用了不同的传输方式。下面的长度按 Kotlin 的 `String.length` 计算，单位为 UTF-16 码元。一个补充平面字符占两个码元。

| 方向 | 小消息 | 大消息 |
|---|---|---|
| 宿主 → 隔离进程 | [ParcelText](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ParcelText.kt) 的正文长度不超过 16,384 时直接写入 Parcel | 转为 UTF-8 写进共享内存，设置只读保护，传递字节数和共享内存描述符。接收方映射后复制并解码，仍有编解码和内存分配开销 |
| 隔离进程 → 宿主 | [BinderOutbox](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModSandboxService.kt) 一次发送最多 65,536 个码元的 `message` 正文 | 分块同步发送，末块的 `more=false`。[InboundHost](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/AndroidSandboxConnector.kt) 逐块累加，超过 8,388,608 个码元就关闭该回调入口并报告 `OutOfMemory` |

[SandboxPlatformTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/sandbox/SandboxPlatformTest.kt) 构造了长度为 `2 × 65,536 + 5` 的字符串。接收端应只看到一条完整消息，下一条空载荷也应保持为空。连续追加超限分块只报告一次故障。这个测试在同一进程内直接连接收发对象，能核对分块协议，无法测出 Android Binder 的传输时延。

回到选音质的例子。[ModPlayback](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/hook/ModPlayback.kt) 给每次 `playback.quality` 调用 2 秒。[ModHooks.firstAnswer](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) 逐个询问订阅者，得到可用答案就停止。第一个模组超时后再问第二个，两次等待会累加。分析延迟时要分清三种计时范围。

- **调用**。外层超时包住 `ready` 和等待脚本回答的过程。若取得会话已经用了 1.5 秒，这次调用约剩 0.5 秒。等待启动信号另有 20 秒上限，只在取得会话后开始计时，两项预算不能相加。
- **脚本执行**。启动时每次 `evaluate` 和最后的 `started` 分发分别传入 8 秒预算，平时每次分发传入 4 秒。看门狗还会观察整轮执行。调用方可能在引擎触及这些限制之前就已经离开。
- **会话**。一次调用取消后，只有设置了 `ownRequests` 才会随之取消当时登记在该调用下的请求。普通调用默认关着这一选项。会话还可以服务其他调用，常规闲置回收要求调用表和请求表都空了，且距最后一次活动已达到第 4 节的闲置阈值。

在 [ModRuntime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) 中，会话按模组 ID 复用，建立和替换由 `lifecycle` 互斥锁串行化。替换代码时先在锁内核对前提，核对通过才停掉旧会话并写入新版本。这样能防止旧代码在切换窗口里重新启动。代价是其他模组需要新建会话时也可能等这把锁，已就绪且可复用的会话可直接从表中取得。

### 1.5 一轮脚本何时结束

脚本线程按消息串行执行，异步操作却可能跨越多轮。以包内入口的顶层 `await` 为例，关键是它等的值能否在这一轮得到。

1. [Engine::evaluate](../../modules/mod/src/main/cpp/script_engine.cpp) 用单调时钟设置本轮截止时间，再按模块或普通脚本求值。`dispatch` 给后续每条入站消息单独开一轮。
2. `finishTurn` 在返回前用 `JS_ExecutePendingJob` 逐个执行就绪任务。每次取任务前检查截止时间，因此反复把自己排进队列的微任务链也会消耗本轮预算。普通任务异常可以让位给下一项。引擎另跟踪至多 64 个尚未处理的 Promise 拒绝，处理器及时挂上就移出记录。
3. `finishModule` 把模块自身的 Promise 标为已处理，防止重复报告。清空就绪队列后若本轮仍正常，就检查模块状态。已兑现可以启动，已拒绝就返回异常，仍在等则报脚本错误。顶层 `await Promise.resolve(1)` 可以完成。顶层若必须等下一条 `settle` 消息才能完成，入口就无法启动。可把这类工作放在启动后的异步回调中。

原生层还关闭了 QuickJS 的阻塞等待，并用自定义分配器按内存块记账。第 4 节的堆预算只约束经该分配器申请的内存。Kotlin 消息副本、线程栈和其他引擎都影响进程总占用。[NativeScriptEngineTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/engine/NativeScriptEngineTest.kt) 用 `aSettledAwaitAtTheTopIsFine` 和 `endlessMicrotasksAreInterrupted` 检查上述两种边界。[ModPackageRunTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/pack/ModPackageRunTest.kt) 另查从磁盘启动及包内文件变化。

### 1.6 一次批量下载怎样经过 Hook

用户选中 40 首歌，两个模组都订阅了 `download.before`。这时有两种顺序要保留。对同一首歌，谁有机会先拒绝？对整个歌单，先收到回答的歌能不能排到前面？

#### 调用点和订阅表怎样接上

[GlobalDownloadManager](../../modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt) 在用户发起的单曲和批量下载入口显式调用 `startAllowedByMods`。下载模块通过 [ModGate](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/extension/ModGate.kt) 提问，[AndroidDownloadServices](../../app/src/main/java/moe/ouom/neriplayer/core/integration/download/AndroidDownloadServices.kt) 将这个接口接到 `AppContainer.mods.playback`。脚本只能订阅宿主预留的调用点。恢复和重试已有下载时不会再次经过这个入口。

例如，下面的脚本要求 `downloads` 权限，拒绝下载时长达到 20 分钟的歌。

```javascript
neri.hook('download.before', ({ song }) => song.durationMs < 20 * 60 * 1000)
```

[neri.js](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/neri.js) 的 `hook` 先核对名字是否列在 `HOOKS` 中、处理器是否为函数，以及本模组是否已经登记过同名钩子。校验通过后，同一函数同时进入 `hooks` 和 `handlers`。前者供 `snapshot` 提取名字，后者在调用时查找函数。函数和闭包始终留在引擎里。`neri.on` 则允许同一事件有多个监听者，用集合保存，并返回取消订阅函数。

这版运行库列出 20 个钩子和 23 个事件。Android 的 `ModHook` 枚举有 42 项，每项用 `1L shl ordinal` 占一位。相差的一项是 `settings.changed`，它由 `ModManager` 单独发给设置发生变化的模组。订阅了变化就可以启动脚本重新声明外观，否则只通知已有会话。扩展时要同时核对两侧的名称和权限映射，现有掩码最多区分 64 项。

当 `invoke` 到达，[core.js](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/core.js) 的 `answer` 按名字取出处理器，等待 `handler(value)` 完成，再带原调用编号发送 `reply`。`undefined` 转为 `null`，异常则生成带错误信息的失败回答。最终由每个调用点解释返回值。整个过程使用应用显式提供的接口，无需改写运行中的方法或替换 Android 系统函数。

[ModRuntime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) 收到 `ready` 或 `contribute` 后，将声明交给 [ModManager](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) 解析。每次成功解析都会替换整份声明。[ModRegistry.publish](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/ModRegistry.kt) 先触发订阅表更新，再向观察者公布模组列表。[ModHooks.update](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) 按列表顺序收集仍在运行、持有所需授权的订阅者。`download.before` 对应的[权限](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/manifest/ModPermission.kt)是 `downloads`，主动发起下载另有 `downloads.write`。

#### 歌曲之间并发，同一首歌按顺序询问

[ModDownloadGate](../../modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/runtime/ModDownloadGate.kt) 先用 `SongLabels.original` 取回原始歌曲，避免显示用的改名影响文件名。没有订阅者就把整批直接交给下载逻辑。有订阅者时，调度分成两层。

```text
40 首 → 16 首 → 16 首 → 8 首 → 按输入顺序保留获准歌曲
        ├─ 歌曲 1 → 模组 A 拒绝 → 跳过 B
        ├─ 歌曲 2 → 模组 A 允许 → 模组 B 拒绝
        └─ 歌曲 3 → 模组 A 超时 → 模组 B 允许
```

每组为每首歌启动一个协程，`awaitAll` 等整组完成才进入下一组。并发上限 16 限制的是这一次批量请求中同时提问的歌曲数。同一个模组仍在一条脚本线程上执行。结果按输入顺序收集，最后统一交给下载逻辑，因此第一组里最慢的一首也会推迟第 17 首开始提问的时间。

对每首歌，[ModPlayback.mayDownload](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/hook/ModPlayback.kt) 给每个模组 5 秒。这里的 `firstAnswer` 寻找第一个明确拒绝的模组。整个判断成立还需要该模组在回答后仍订阅这个钩子。

| A 的回答 | 是否再问 B | 原因 |
|---|---|---|
| `false` 或 `{"allow":false}` | 否 | 布尔值为假，宿主在该模组的日志中记录否决和歌名 |
| `true` 或 `{"allow":true}` | 是 | A 没有行使否决权，B 仍可拒绝 |
| `"false"`、`0`、空回答或超时 | 是 | 宿主只接受明确的布尔否决，不做 JavaScript 真值转换 |

如果没有模组明确拒绝，歌曲进入后续流程。[AppModScreen](../../app/src/main/java/moe/ouom/neriplayer/core/mod/AppModScreen.kt) 只在应用可见时提示用户，并限制同一钩子的提示频率。批量拒绝时，屏幕上的提示条数不能用来统计被拒绝的歌曲数。

#### 最后一项检查属于下载模块

提问前保存 [DownloadAdmissionGate](../../modules/download/logic/src/main/java/moe/ouom/neriplayer/core/download/admission/DownloadAdmissionGate.kt) 的代次。用户在等待时清空下载，新一轮清空会推进代次。`startAnswered` 在所有组完成后再次比较代次，发生变化就丢弃整批结果。即使所有模组都允许下载，旧操作也不能凭迟到的回答重新提交。代次未变且有歌曲通过时，宿主仍保留后续流量风险提示。

[ModDownloadGateTest](../../modules/download/runtime/src/test/java/moe/ouom/neriplayer/core/download/manager/runtime/ModDownloadGateTest.kt) 用 40 首歌和可控的延迟核对首次只问 16 首、筛选后顺序不变，也单独检查等待期间清空下载的情况。[ModHookTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/hook/ModHookTest.kt) 用脚本检查下载否决和提示来源，并通过共用同一判定函数的播放钩子检查字符串和数字。这些用例没有测量 40 首歌的实际下载速度。

## 2. 从预览到执行

### 2.1 用户确认的是哪份代码

[ModPackage](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/pack/ModPackage.kt) 按内容区分单个脚本与 ZIP。包以 `mod.js` 为入口，清单在入口开头。保留的文件最多 512 个，单个最多 16 MiB，解开后合计最多 32 MiB，脚本另有限制。安装时检查路径、类型、大小写冲突和文件与目录重名。单文件脚本仍按普通脚本执行，包内的代码才使用 ES 模块。完整格式见[打包说明](../mod/packages.md)。

[PackIndex](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/pack/PackIndex.kt) 把每个文件的 SHA-256、字节数和路径按路径排序，再对这张表求摘要。压缩时间变了、文件内容相同，摘要仍然相同。读取时先核对索引，再核对用到的文件，启动脚本不必读完所有图片。**摘要能核对安装后内容是否一致，无法证明发布者的身份。**

[安装预览](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModInstallPreview.kt)保留了待装的代码。用户确认之后，应用直接用这份内容，避免链接在两次下载之间发生变化。更新会列出新要求的权限和主机。[ModManager](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) 在写入时再看一遍当前授权，保留关闭状态。保存安装索引遇到 I/O 错误就恢复原记录和代码。写入成功后，`tryOut` 遇到 `ModCallException` 会保留新版本并标记 `Faulty`，遇到其他 `IOException` 则只记日志。

**安装索引、运行资格与会话**

假设用户装好了一个节日主题，第二天重开应用。它可能已经改变了配色，但还没有一个活着的 JavaScript 引擎。[InstalledMod](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/InstalledMod.kt) 和 [ModRegistry](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/ModRegistry.kt) 提供了区分这些状态的依据。

| 想知道什么 | 查看什么 | 可能的反例 |
|---|---|---|
| 安装了哪个版本 | 索引中的 `id` 与 `sha256`，再核对可用代码 | 有记录但找不到匹配的内容，加载代码仍会失败 |
| 本地开关是否有效 | `switchedOn = enabled && halt == null` | 勾选启用的记录可能已经被故障策略拦下 |
| 模组是否有运行资格 | `running = switchedOn && group?.running != false` | 洛雪脚本在绑定兼容宿主后，还受该组运行状态约束 |
| 当前版本是否还需发布声明 | `awaitsStart = running && declaredBy != sha256` | 旧代码的声明无法证明新版本已登记成功 |
| 现在能否直接调用 | 查看 `ModRuntime` 中该模组的会话与就绪信号 | 闲置回收后仍可显示保存的样式，下一次需要脚本的调用可能付出冷启动成本 |

**写到一半时怎样恢复**

普通状态修改先更新订阅表和内存快照，再递增修订号。后台保存通道使用 `CONFLATED`，多次待写通知可以合并。安装则在返回成功前显式保存索引。[ModStore](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/ModStore.kt) 分开写代码和索引。以下以已有磁盘版本 A 更新到 B 为例，省略扩展名。

| 最后完成的操作 | 索引所指 | 重开时为何能找到代码 |
|---|---|---|
| A 备份到 `mod.replaced`，B 写入 `mod` | A | 按摘要查找，跳过 B，命中备份 |
| `index.json` 更新成功 | B | 当前文件已是 B |
| `keep` 把备份转为 `mod.previous` | B | 首选当前文件，仍保留前一版本供回退 |

单个文件的原子替换不能保证跨文件同时提交。恢复依赖 `findCode` 按当前、替换中、前一版的次序寻找匹配摘要。单条无法解码的对象会单独保留。整个索引解析失败会尝试备份到 `index.broken.json`。若因 I/O 错误没有读到已有索引，写入保护会阻止空列表覆盖它。

[ModStoreTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/store/ModStoreTest.kt) 的 `powerLossLosesNoVersion` 在不同写入阶段检查可找到的版本。[ModRegistryTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/store/ModRegistryTest.kt) 的 `aFailedUpdateKeepsWhatTheUserTookAwayMeanwhile` 还覆盖回滚期间用户撤权的情况。这些用例模拟状态交错，没有测量设备突然掉电时文件系统能保证哪些字节落盘。

### 2.2 运行库与宿主各自负责什么

[ModBoot](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModBoot.kt) 先装入共用脚本，再执行入口。普通模组依次使用 `core.js`、`web.js`、`pages.js`、`surfaces.js`、`source.js` 和 `neri.js`。洛雪脚本使用 `core.js`、`web.js` 和 `lx.js`，保留普通脚本语义，避免强制开启模块的严格模式。

宿主可独立更新，已经发布的接口名称登记在 [API 1 清单](../../modules/mod/src/test/resources/api-level-1.txt)。[ModApiSurfaceTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/ModApiSurfaceTest.kt) 在引擎里遍历 `neri` 对象，还检查 `neri.has`、权限、设置类型和类型声明。名称匹配只能证明入口还在。参数含义、失败时机、调用顺序要靠示例和行为测试另行验证。

界面扩展有两种不同的寿命。宿主可以在引擎退出后继续绘制已登记的雪花，点击歌单封面却可能需要重新向脚本取得页面或回调。见[动效降级和页面版本案例](./mod-case-studies.md)。

## 3. 一次授权能用多久

### 3.1 用户点了暂停，宿主还要检查什么

一个菜单项调用 `neri.player.pause()` 时，脚本和宿主各发起一次调用。[ModManager.runMenuItem](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) 进入脚本前检查 `ui.menu`。脚本反过来请求暂停时，[操作表](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/SongOperations.kt)把 `player.pause` 映射到 `player.control`。所以能点开菜单的模组，仍可能在暂停时收到 `error.code` 为 `denied:player.control` 的错误。

**声明、授权和组限制**

[清单解析器](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/manifest/ModManifestParser.kt)识别 Neri 脚本头里的 `@permission`，遇到未知权限就拒绝清单。[InstalledMod](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/InstalledMod.kt) 分别计算模组能否运行和权限是否生效。

```text
running      = enabled && halt == null && (group == null || group.running)
isGranted(p) = p ∈ manifest.permissions ∩ grants && (group == null || p ∈ group.grants)
```

以导入的洛雪音源为例，宿主为脚本生成 `network` 和 `source` 声明。[ModRegistry](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/ModRegistry.kt) 发布列表时把内置洛雪音源的状态和授权关联给各个脚本。[组权限测试](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/BundledModsTest.kt)分别撤掉组的 `source` 和停用组，前者让脚本失去音源权限，后者让脚本停止运行。

**一次点击能问几次**

脚本可以先用 [`neri.permissions.state`](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/consent/ConsentOperations.kt) 查询已声明的权限。`granted` 表示有效，`denied` 表示未获授权，`blocked` 表示关闭且用户选择了不再提示。显式 `request` 返回布尔值，查询或申请未声明项会报错。直接调用受保护操作时，[ModBroker](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModBroker.kt) 也可以在缺权限时发起询问。

[ModQuestions](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/consent/ModQuestions.kt) 从协程上下文取得 `ModCaller`。没有调用者时只查现有授权。有调用者时用互斥锁串行处理，拿到锁后重读授权，再判断是否需要询问。应用可见且模组仍在运行时，音源搜索对同一模组的同一项在本次应用运行期间通常只问一次，主动点击可再问。事件、钩子、定时任务和 AI 试运行缺少等待授权的调用者，缺权限时不会弹出询问。用户拒绝后，这次点击也不能换一项继续问或再弹普通对话框。同一项拒绝两次后，下一次询问提供「不再提示」，用户可以在详情页恢复询问。

[询问测试](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/consent/ModQuestionsTest.kt)用同一个暂停操作改变答复时机，分离了授权的存续时间和调用的存续时间。

| 时序 | 可观察结果 |
|---|---|
| 三次点击并发，第一次询问获准 | 后两次排到时重读授权，只问一次，执行三次暂停 |
| 搜索在另一项权限询问后排队，轮到前超时 | 跳过第二个问题，暂停权限仍关闭 |
| 搜索已经弹出询问，超时后用户才同意 | 保存授权，放弃这次暂停，下次点击可以直接执行 |

Android 的 [ModAskDesk](../../app/src/main/java/moe/ouom/neriplayer/core/mod/ModAskDesk.kt) 在权限询问显示后计时，60 秒无回答按拒绝处理。[确认框](../../app/src/main/java/moe/ouom/neriplayer/ui/screen/mod/ModConsentDialog.kt)分开显示应用说明和脚本理由，前 500 毫秒禁用「同意」和「不再提示」。

另一处 60 秒来自

[ModAttention](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModAttention.kt)。它按模组记录真实点击，允许交互在调用结束后最多延续一分钟，关闭对话框可以提前结束。复制到剪贴板还需要 `ui.share` 和这次交互。[AI 试运行](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/broker/ModBrokerTest.kt)可用已有权限显示等待用户回答的对话框，却不能借上次点击复制内容。试运行与真实点击同时执行时，宿主也会拒绝复制。

从双向同步的收藏中删歌还要单独确认。用户未同意这次删除时，[运行库](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt)返回 `declined`。仅因缺少手势而被拦下时，不会返回这个错误码。

**撤权发生在结果返回之前**

`setGranted` 撤权会取消相关会话中正在处理的请求，范围包括使用其他权限的请求。取消无法撤销已经完成的操作。
[ModHooks.fold](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) 还在交付结果前复查参与修改的模组。[队列测试](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/hook/ModHookTest.kt)用两个模组的标识记录 `queue.transform` 的处理顺序。读取 B 的结果时撤掉 A 的 `playback.modify`，B 的输入已包含 A 的修改，本轮返回原始输入。下一轮只留下 B。

**通过 MCP 修改脚本时，手机确认的是哪次变更**

[ModWorkshop](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/workshop/ModWorkshop.kt) 只允许修改已共享的模组。未增加权限声明或主机的编辑可以直接写入，仍保留用户撤权的选择。新装或扩大范围需要在手机确认。每个模组只保留最新提案。工具默认等 20 秒，返回 `waiting` 时提案仍可待审。关闭[开发开关](../../app/src/test/java/moe/ouom/neriplayer/core/mcp/ModWorkshopGateTest.kt)会使待审提案失效。同一份提案只能确认一次。写入前再次检查开关、共享状态、原代码摘要和原授权集合。[WorkshopToolsTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/workshop/WorkshopToolsTest.kt) 中，提案新增 `ui.toast`，用户在等待期间撤掉 `ui.menu`。即使源码没变，旧提案也会被拒绝，工具需要按最新状态重新提交。

**联网和媒体读取**

假设模组要查询歌曲信息，再交回一个播放地址。这里有两次网络访问，调用方不同。

| 时刻 | 由谁判断 | 判断依据 |
|---|---|---|
| 脚本调用 `neri.http.fetch` | [ModBroker](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModBroker.kt) | 通过宿主保存的会话找到模组，检查它仍在运行，按操作名查所需权限。询问用户得到同意后重读状态，原调用者已经离开时放弃请求 |
| 请求发出或跳转 | [ModHttp](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModHttp.kt) | 按模组获准访问的主机检查目标，另查本地网络访问权限。使用独立客户端 |
| 播放器或图片加载器取回内容 | [ModMedia](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/ModMedia.kt) | 识别模组提供的地址，检查连接和跳转，移除应用附带的登录凭据 |
| 用户撤销权限 | [ModManager.setGranted](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) | 更新授权并取消相关会话中进行的请求。后续操作再读授权 |

撤权无法收回已经送到对方的数据。模组如果同时能读听歌记录和联网，就有能力把读到的内容发出去。应用自带平台的登录凭据与用户主动交给模组所接入服务的登录信息也要分开看，详见[权限与登录](../mod/security.md)。

**登录续期也要核对版本。** [ModAccounts](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/account/ModAccounts.kt) 按模组把会话写入 `vault`，把账号名和 `accountAt` 留在安装记录中。每次保存取当前时间与旧值加一中的较大者。即使两次写入落在同一毫秒，版本也会前进。脚本拿着旧的 `at` 续期时，宿主在写锁内重查当前账号、`account` 授权与版本，防止迟到的结果覆盖后来登录的账号。见 [ModAccountsTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/account/ModAccountsTest.kt)。

排查时先看[执行轨迹](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/trace/ModTraces.kt)。它在宿主侧记录调用、操作、权限和结果，例如请求访问的主机。脚本日志由脚本自己写。前者适合核对哪一步被拒绝，后者适合找脚本为什么走到那一步。轨迹会合并重复事件，不能用它还原每个请求的完整内容。

联网获准后，宿主仍需判断歌曲身份、地址有效期和试听范围。音效脚本则只需交付参数，连续的 PCM 由宿主处理。见[音源缓存、洛雪候选竞争与音效切换案例](./mod-case-studies.md#3-一首歌一个地址和一份缓存)。

## 4. 切歌时的请求与进程退出后的重试

### 4.1 什么情况下值得启动脚本

假设在后台恢复一份队列，里面有 500 首歌。恢复数据、通知订阅者、启动脚本是三件可以分开的事。要估计模组的额外开销，可以沿着事件从源头往下数，分别记录上游回调、跨进程消息、脚本回调和会话启动次数。它们很少一一对应。

**没有订阅者时，工作可以停在哪一步**

[ModHooks.update](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) 从运行状态、已声明的事件和钩子、当前授权构造订阅表。表的键还编码成一个位掩码。`emit` 先检查对应的位，有人听才调用构造参数的函数。一次通知构造一份 JSON 对象，再按订阅者分别调度。因此多一个订阅者仍可能多一次序列化和投递。[ModApiTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/ModApiTest.kt) 在撤回 `player.read` 后传入一个一求值就抛错的函数，检验这次求值确实被省掉。

另一处节省发生在产生事件之前。[PlayerSignals](../../app/src/main/java/moe/ouom/neriplayer/core/mod/signal/PlayerSignals.kt) 和 [statesFor](../../app/src/main/java/moe/ouom/neriplayer/core/mod/signal/ModStates.kt) 只在有订阅者时才准备收集相应的设备状态。以网络为例，开始收集时才向系统注册回调，取消收集就注销。

| 订阅集合与应用状态 | 发生的事 |
|---|---|
| 只有 A 订阅，应用不可见且未播放，刚准备开始收集 | 先等应用可见或播放开始 |
| 条件满足，状态从 1 变到 2 | 先送 1，再送 2 |
| B 加入，状态仍是 2 | 重新收集并再送一次 2，A 也可能再次收到 |
| A、B 都退出 | 取消这条上游订阅 |

这组输入取自[状态流测试](../../app/src/test/java/moe/ouom/neriplayer/core/mod/signal/PlayerSignalsTest.kt)。可见或播放是开始收集的条件。开始以后应用退到后台，单凭这次变化不会终止收集。重新发送现状让新模组立刻有值可用，代价是已有模组要能接受重复状态。

**哪些中间状态可以丢掉**

[PlaybackHooks](../../app/src/main/java/moe/ouom/neriplayer/core/mod/PlaybackHooks.kt)、[ModReporting](../../app/src/main/java/moe/ouom/neriplayer/core/mod/ModReporting.kt) 和 [DeviceSignals](../../app/src/main/java/moe/ouom/neriplayer/core/mod/signal/DeviceSignals.kt) 各自选择了等待时间。这些时间表示上游停止变化后要等多久。上游一直变化，通知也可能一直推迟。

| 事件 | 合并策略 | 后果 |
|---|---|---|
| `queue.changed` | 跳过首次快照，等 300 毫秒 | 一次恢复 500 首歌若只产生初值，不会因此触发队列通知。之后报告队列长度和当前位置 |
| `network.changed` | 来不及消费时只留最新值，再等 500 毫秒 | 短暂离线后又连上，脚本可能看不到离线 |
| `library.favorite` | 等 1 秒后按歌曲身份比较两份收藏，新增和移除的歌曲合计超过 20 首时整批跳过，仍更新比较基线 | 这条事件流不能重建每次点击或大批量导入 |

**逐字歌词怎样少跨进程**

[reportLine](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/hook/ModReports.kt) 把一行里的字和时间一起发出。只订阅 `lyrics.word` 的模组在一次行更新中收到一份事件载荷。若也订阅 `lyrics.line`，两个事件会分别投递。播放状态或速度变化时可以重发同一行。

[共用运行库](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/neri.js) 先清掉上一批逐字定时器。暂停时到此为止，播放时按下式对尚未结束的字重新计时。时间单位为毫秒。

```text
估计位置 = 发送时播放位置 + (当前时间 − 发送时间) × 倍速
等待时间 = max(0, (字的开始位置 − 估计位置) / 倍速)
```

例如按 2 倍速播放，行消息在路上花了 30 毫秒，就从原位置向前推 60 毫秒再安排回调。这样省去了逐字发送消息的工作，仍要传输整行词表、运行定时器和执行监听函数。脚本线程忙时，回调仍可能晚到。[ModHookTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/hook/ModHookTest.kt) 检查同一行只通知一次，重新定位后跳过已经结束的字。它没有测量逐字回调相对实际声音的误差。

**定时任务与会话回收**

[ModIsolate](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModIsolate.kt) 在模组自己的线程上执行定时器。`setInterval` 两次执行之间至少留 250 毫秒，结束会话时取消定时器。这个间隔只约束单个重复定时器，多个定时器和一次性的 `setTimeout` 可以产生更密集的回调。

跨会话的任务交给 [ModTasks](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModTasks.kt)。它在应用进程中用协程等待，任务列表为空时不运行计时循环，也不为任务设置唤醒设备的闹钟。首次检查前留 20 秒给应用启动，再按最近到期时间等待，每次等待限制在 1 分钟至 1 小时之间。任务开始前先尝试存下本次时刻。这样能避免每次启动都重复执行半途退出的工作，但中断的任务也可能要等到下个周期。

[ModTasksTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModTasksTest.kt) 把时钟快进约 30 小时，每两小时一次的任务重新打开后只补一次。同一模组的任务串行执行，已在执行或排队的任务再次到期时不会再排一份。因此它适合刷新当前状态，要求每个周期都留下一份记录的任务要自己核对缺口。

[ModRuntime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) 回收普通闲置会话前检查未完成的调用和请求。还在等网络时，即使已过闲置期限，也会留下会话。最后一个会话结束后，如果距离上次脚本语法检查不足 60 秒，仍可暂留连接。[回收测试](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt) 分开检查了停止语法检查实例和关闭连接的时刻。

**可验证的预测。** 保持订阅集合不变，先送初始队列，再在第 0、100、200 毫秒各改变一次队列。按上述逻辑，持续收集时应在约第 500 毫秒产生一次通知。若改为每隔 400 毫秒改变一次，应产生三次。比较时还应记录隔离进程原先是否存活。三次通知可能共用同一会话，功耗变化仍需在同一设备上测量。

### 4.2 切歌时还有谁在等

[ModRuntime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) 区分两种编号。应用问脚本要播放地址是一次调用，脚本向应用申请联网是一次请求。脚本可能把同一个登录续期结果交给多次调用，宿主只知道最初是谁发起了请求。

下面按 [ModRuntimeTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt) 中的用例 `aCallThatEndsAfterTheNextOneAskedStillGivesUpItsPlaces` 推演。每个会话的[并发上限](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModHttp.kt)为 32。表中的数字是测试里的请求编号，一首歌可以对应多个请求。

| 输入 | 宿主能看到的状态 | 结果 |
|---|---|---|
| 调用 A 发出 1、2，B 发出 3 至 32，再来 101 | 32 个位置已满，两次调用都在等 | 拒绝 101 |
| A 结束 | 1、2 的发起者已经离开，暂时没有新请求 | 两个请求都保留 |
| B 依次发出 102、103 | 每次都需要腾一个位置 | 先取消 1，再取消 2 |
| B 发出 104 | 再没有发起者已离开的联网请求 | 拒绝 104 |

这个策略只在满额时取消有调用编号、发起调用已经结束的最早一条 `http.fetch`。它不会为此中断存储写入或页面操作。只凭发起者仍无法判断所有等待者，所以即使做了这层处理，满额时也可能影响共用同一请求的代码。演变见 [#1298](https://github.com/cwuom/NeriPlayer/pull/1298) 和 [#1333](https://github.com/cwuom/NeriPlayer/pull/1333)。

### 4.3 隔离进程结束时先通知谁

进程死去时，等待者一收到失败就可能重试。如果先发通知再清理会话，重试又会拿到旧连接。[#1288](https://github.com/cwuom/NeriPlayer/pull/1288) 和 [#1312](https://github.com/cwuom/NeriPlayer/pull/1312) 处理了这类交接问题。

1. `onSandboxDied` 在锁内核对连接身份。旧进程迟到的通知不能关闭新连接。
2. 移除失效会话，关闭旧连接。[TurnBoard](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/TurnBoard.kt) 记录进程消失时正在执行脚本的模组。只有唯一一个且会话仍能对应时，才据此记一次故障。
3. 最后通知等待者。随后的调用可以取得新连接，也能看到刚刚生效的停用决定。

| 限制 | 超出时的影响 |
|---|---|
| [每个引擎](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/engine/ScriptEngine.kt)默认 48 MiB 内存、512 KiB 栈 | 限制单个引擎的分配和递归深度，进程还要容纳线程、其他引擎和运行库 |
| [启动阶段每次脚本求值和 `started` 分发各 8 秒，普通消息每次 4 秒](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModIsolate.kt) | 引擎在执行中检查预算。宿主另设 20 秒等候会话启动，异步网络请求也有自己的时限 |
| [单轮卡住 12 秒](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModSandboxService.kt) | 看门狗尝试报告卡住的模组，清除运行标记，再结束整个隔离进程 |
| [10 分钟内累计 3 次故障](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModFaultPolicy.kt) | 宿主停用该模组。`ModManager.onFault` 不把普通脚本异常计入这个窗口 |

正常闲置的会话另行回收。默认等待 2 分钟，优先使用的洛雪脚本、订阅事件或登记 `live` 的模组等待 10 分钟。当前或下一首歌的音源、页面仍被观察的模组保留会话。回收器每 30 秒检查一次，因此实际退出时间可以晚于阈值。

着色器、音效和页面最终在宿主里生效。应用本身崩溃时，由 [ModCrashRecovery](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/crash/ModCrashRecovery.kt) 在下次启动前读取线索。能归因并成功停用相关模组才算处理完毕。只有嫌疑时留给用户在安全模式里判断。单凭崩溃时正在使用某个效果，无法认定它就是原因。

## 5. 测到的开销

### 5.1 历史实验及其计时边界

下面的数据来自[原测量记录](../architecture/mod-system.md#6-实测开销)。不同实验的计时边界不同。

| 问题 | 方法 | 历史结果 |
|---|---|---|
| 打开应用会变慢吗 | Android 15 模拟器，调试包，8 个模组全开和全关交替启动 14 对，记录主线程 CPU 时间 | 开启中位数 2.96 秒，关闭 3.06 秒。逐对相减的中位数为 −0.23 秒，四分位区间 −0.39 至 +0.12 秒 |
| 隔离进程占多少内存 | 模拟器，同时运行节日、飘雪和极光 | 进程 PSS 为 16 MB，按比例计入共享内存。不能用它除以 3 推算每个模组的成本 |
| 改写 60 行歌词要多久 | Mac 上的同进程引擎，分别复用引擎和新建引擎加载运行库 | 复用时中位数 0.09 毫秒，P90 为 0.20 毫秒。新建时为 2.2 和 4.0 毫秒，未含进程启动和 Binder |
| 记一条轨迹要多久 | Windows 桌面 JVM，[TraceCostTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/trace/TraceCostTest.kt) 当前每轮 50,000 次，取 6 轮中最快的一轮 | 合并重复事件约 0.14 微秒，联网请求含提取主机约 4 微秒 |

启动比较先在每一对内计算“开减关”，再取中位数。直接相减两个组的中位数会得到 −0.10 秒，回答的是另一个问题。测量时电脑还在编译，配对差值的中间一半跨过零。这组数据未能分辨稳定的减速，也不能证明加速。记录没有给出逐对样本，无法从汇总值重算分布。

### 5.2 当前版本的轨迹开销和测试范围

2026-12-31 在 Apple Silicon、macOS 27.3.1、OpenJDK 21.0.11、Gradle 9.9.4、CMake 4.3.2 上复跑 `8a9c2a5f35`。在同一台机器上，下面四列分别取 [TraceCostTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/trace/TraceCostTest.kt) 六轮中最快一轮的平均值，每轮 50,000 次。它们是各自的低耗时样本，不能相减来估计某一步的典型开销。

| 仅返回 `JsonNull` | 重复逐字事件 | 重复同一请求 | 满表插入新条目 |
|---|---|---|---|
| 18 ns | 80 ns | 1,433 ns | 1,851 ns |

逐字事件每次把模拟时钟推进 200 毫秒，重复请求使用固定 URL，插入场景轮换 500 个主机名。测试包含轨迹处理和请求主机提取，未发出 HTTP 请求。另一次测试给 100 个模组各写入 400 次交替读写记录，取前后多次请求 GC 后的 JVM 已用堆差再除以 100，得到每个模组约 26,672 字节。这个估计受回收时机影响，与隔离进程 PSS 的统计口径不同。

[TraceList](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/trace/TraceList.kt) 只向前查看最近 48 个条目。相同事件通常在 60 秒内合并，累计至少 5 次后允许间隔延长到 30 分钟。[ModTraces](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/trace/ModTraces.kt) 的近期列表上限为 200，长期列表上限为 60。读轨迹时应检查 `count`。高频事件容易合并，旧条目可能已被淘汰，无法从现存行数推算唤醒次数或延迟分位数。

| 观察对象 | 本次结果 | 如何解释 |
|---|---|---|
| API 1 清单 | `neri` 170，`feature` 166，`permission` 42，`setting` 5 | 按每行首字段的前缀计数。对象、特性和权限可能描述同一种能力，不能相加当作函数总数 |
| MOD 主机测试 | 104 份 XML，973 项，失败、错误和跳过均为 0 | 包括在主机运行原生引擎的用例，未覆盖真实 Android 进程调度 |
| CRAP 计分范围内 | `broker` 611 个方法，`manifest` 374 个，合计 985 个，0 个超过 9 | 在 5,653 个报告方法中约占 17.4%。分母是编译后的 JVM 方法，这个比例与行覆盖率无关 |
| CRAP 计分范围外 | 4,668 个方法，其中 250 个超过 9 | 包括 `runtime` 151 个、`sandbox` 123 个和 `audio` 446 个方法。高分可用于选择复查对象，不能据此认定存在缺陷 |

这里取 `methods.json` 的原始分数，9 分恰好通过。编译器生成的方法也可能计入报告，C++ 和脚本的内部路径没有被这份 JVM 报告逐条计数。即使代码相同，并发测试执行到的分支也可能变化，复跑时应保留各次报告。

## 6. 怎样复查

### 6.1 在主机上复算

按[贡献指南](../../CONTRIBUTING.md)准备 Android 构建环境，在主机安装 [CMake 3.22.1 或更新版以及 C 和 C++17 编译器](../../modules/mod/src/main/cpp/CMakeLists.txt)后，在仓库根目录运行。

```bash
git submodule update --init --recursive
./gradlew :mod:testDebugUnitTest --rerun :mod:verifyCrap
```

在 `modules/mod/build/test-results/testDebugUnitTest/` 里先看测试是否跳过。[构建脚本](../../modules/mod/build.gradle.kts)会为 JVM 测试构建主机引擎，[主机构建工具](../../tools_pub/mod/build_host_engine.py)找不到 CMake 或 C++ 编译器时，依赖引擎的用例会跳过。

- [ModPackageTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/pack/ModPackageTest.kt) 和 [ModBrokerTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/broker/ModBrokerTest.kt) 分别检查包和授权行为。
- [ModRuntimeTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt) 使用可控的连接和请求顺序，核对第 4 节的取消次序、断连和重试。[ModCrashRecoveryTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/crash/ModCrashRecoveryTest.kt) 检查下次启动时如何处理记录。
- [质量门禁与 NeriGuard](./test-integrity.md#2-总体结构)解释为什么 `:mod:verifyCrap` 通过仍要看这些测试。当前计分范围只选中 `broker` 和 `manifest` 下的 Kotlin 源码，第 4 节的会话调度在 `runtime` 下。

在同一工作树运行以下脚本，核对第 5.2 节的计数。耗时和堆差见同一测试目录中以 `TraceCostTest.xml` 结尾的文件。

```bash
python3 - <<'PY'
from collections import Counter
from pathlib import Path
import json, xml.etree.ElementTree as ET

mod = Path("modules/mod")
lines = (mod/"src/test/resources/api-level-1.txt").read_text().splitlines()
print(Counter(s.split()[0].split(".")[0] for s in lines if s.strip() and not s.startswith("#")))
reports = [ET.parse(p).getroot() for p in (mod/"build/test-results/testDebugUnitTest").glob("TEST-*.xml")]
print(len(reports), {k: sum(int(t.get(k, 0)) for t in reports)
                     for k in ("tests", "failures", "errors", "skipped")})
rows = json.loads((mod/"build/reports/crap/methods.json").read_text())
for scope in (True, False):
    group = [r for r in rows if r["in_scope"] == scope]
    print(scope, len(group), sum(r["crap"] > 9 for r in group))
    print(Counter(r["source"].split("/mod/")[-1].split("/")[0] for r in group))
PY
```

这些命令能复查行为，无法复现第 5 节的模拟器启动时间。重测时应固定设备、提交和构建类型，交替开关同一组模组，逐对保留 CPU 时间，并另记首帧耗时。若要判断切歌体验，还需从应用发起调用量到播放开始，把引擎、跨进程通信、联网和缓冲的时间分开。

### 6.2 怎样验证省电效果

下面是待做的真机实验。先用同一构建、同一组本地歌曲和固定脚本，把“安装但关闭”“启用但没有相关订阅”“订阅但回调只返回原值”“执行完整逻辑”分开。按设备随机交替顺序，重复配对。每组保留设备和系统版本、初始温度、电量、亮度、音量、刷新率、网络条件及原始时间戳。预热与首次创建隔离进程分开报告。

| 场景 | 控制变量和观测量 | 哪种结果会改变解释 |
|---|---|---|
| 熄屏连续播放 | 分开测试有无逐字事件。记录两进程 CPU 时间、可运行线程的唤醒、Binder 事务、音频欠载与每分钟能量 | IPC 减少但耗能相近时，需检查音频处理和设备空闲耗电占比 |
| 亮屏展示动效 | 固定亮度和刷新率，比较关闭、正常和降级画质。同步保留帧间隔、分辨率、GPU 时间与能量 | 丢帧减少但能量增加时，应分别报告流畅度和续航 |
| 间隔切歌 | 控制相邻请求间隔，使其跨过闲置回收阈值，记录实际回收时刻、PSS、重新绑定次数和到首个音频块的延迟 | 闲置内存下降但重启频繁时，观察整段播放的总耗能和尾延迟 |

建议使用系统跟踪将线程调度、Binder 和帧事件对齐。能量用校准的外部功耗计或设备可提供且已注明覆盖范围的能量计数器取得。对同一时窗积分功率得焦耳，再按分钟归一化。报告每对的差值、中位数、四分位区间和样本数。只有 CPU 时间或电量百分比时，将它们单独列出。本文没有真机节电百分比。

[研究目录](./README.md) · [维护者检查清单](../architecture/mod-system.md#7-改动时的检查清单) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)
