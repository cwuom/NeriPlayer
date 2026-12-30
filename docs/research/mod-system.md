[English](./mod-system_EN.md) | [中文](./mod-system.md)

# Android 模组系统（MOD）如何运行脚本与管理授权

> **概要**　用户切走一首歌时，模组为它发出的联网请求该不该取消？如果下一首也在等这次登录续期，取消会让两首都播不了。如果从不取消，连续切歌又可能把请求名额占满。宿主得弄清楚谁发起了操作、用户现在还允许它做什么，以及还有谁在等结果。

| 项目 | 内容 |
|---|---|
| 文档版本 | 1.0，2026-12-31 |
| 对应代码 | NeriPlayer `43d20f5af4`，共用脚本与示例见 [NeriPlayer-Core 的 mod 目录](https://github.com/cwuom/NeriPlayer-Core/tree/786d1bba276262828202db279e3e4603310f6663/mod) |
| 首次实现 | 2026-12-22，`2575584d92`，次日随 [#1087](https://github.com/cwuom/NeriPlayer/pull/1087) 合并 |
| 测量来源 | 2026-12-22 至 23 日的[架构记录](../architecture/mod-system.md#6-实测开销)。第 5 节沿用当时的结果，后续修复的影响没有重测 |

要安装模组，见[使用手册](../user-guide.md#使用模组)。要写一个，见[开发手册](../mod/README.md)。本文讨论 Android 宿主的设计。[iOS](../../ios/README.md) 也能读取模组文件，但脚本和应用在同一个进程里运行。

## 1. 哪些工作交给脚本

应用在播放、歌词和界面上提供一组固定的入口。脚本能登记歌词改写函数，也能交出配色、图标或页面描述。让应用自己绘制页面，可以避免每帧向另一个进程询问按钮放在哪里。代价是新交互需要宿主先增加接口。

[ModHooks](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) 用位掩码记录哪些入口有订阅者。没有订阅者时，调用方可以在构造参数之前返回。节日外观还可以预先登记日期和对应的样式。应用读到保存的声明就能选出今天的样式，不必每次冷启动都运行脚本。

```mermaid
flowchart LR
  A["播放、歌词、界面"] --> B{"有订阅者吗"}
  B -->|无| C["继续原有流程"]
  B -->|有| D["ModRuntime 选择会话"]
  D -->|Binder| E["隔离进程中的 QuickJS"]
  E -->|操作请求| F["主进程中的 ModBroker"]
  F -->|获准| G["联网、存储或应用操作"]
  F -->|拒绝| E
  G -->|操作结果| E
  E -->|调用结果| D
  D --> A
```

[Android 清单](../../modules/mod/src/main/AndroidManifest.xml)把脚本服务注册为不对外导出的 `isolatedProcess`。各模组有自己的 [ModIsolate](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModIsolate.kt)、线程和引擎，**共享一个隔离进程**。这能把脚本执行和应用权限分开，却也意味着一次进程退出会中断多个模组。

## 2. 从预览到执行

### 用户确认的是哪份代码

[ModPackage](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/pack/ModPackage.kt) 按内容区分单个脚本与 ZIP。包以 `mod.js` 为入口，清单在入口开头。保留的文件最多 512 个，单个最多 16 MiB，解开后合计最多 32 MiB，脚本另有限制。安装时检查路径、类型、大小写冲突和文件与目录重名。单文件脚本仍按普通脚本执行，包内的代码才使用 ES 模块。完整格式见[打包说明](../mod/packages.md)。

[PackIndex](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/pack/PackIndex.kt) 把每个文件的 SHA-256、字节数和路径按路径排序，再对这张表求摘要。压缩时间变了、文件内容相同，摘要仍然相同。读取时先核对索引，再核对用到的文件，启动脚本不必读完所有图片。**摘要能核对安装后内容是否一致，无法证明发布者的身份。**

[安装预览](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModInstallPreview.kt)保留了待装的代码。用户确认之后，应用直接用这份内容，避免链接在两次下载之间发生变化。更新会列出新要求的权限和主机。[ModManager](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) 在写入时再看一遍当前授权，保留关闭状态。保存安装索引遇到 I/O 错误就恢复原记录和代码。写入成功后试运行失败则保留新版本并关闭，让用户能查日志。

### 运行库与宿主各自负责什么

[ModBoot](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModBoot.kt) 先装入共用脚本，再执行入口。普通模组依次使用 `core.js`、`web.js`、`pages.js`、`surfaces.js`、`source.js` 和 `neri.js`。洛雪脚本使用 `core.js`、`web.js` 和 `lx.js`，保留普通脚本语义，避免强制开启模块的严格模式。

宿主可独立更新，已经发布的接口名称登记在 [API 1 清单](../../modules/mod/src/test/resources/api-level-1.txt)。[ModApiSurfaceTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/ModApiSurfaceTest.kt) 在引擎里遍历 `neri` 对象，还检查 `neri.has`、权限、设置类型和类型声明。名称匹配只能证明入口还在。参数含义、失败时机、调用顺序要靠示例和行为测试另行验证。

## 3. 一次授权能用多久

假设模组要查询歌曲信息，再交回一个播放地址。这里有两次网络访问，调用方不同。

| 时刻 | 由谁判断 | 判断依据 |
|---|---|---|
| 脚本调用 `neri.http.fetch` | [ModBroker](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModBroker.kt) | 通过宿主保存的会话找到模组，检查它仍在运行，按操作名查所需权限。询问用户得到同意后重读状态，原调用者已经离开时放弃请求 |
| 请求发出或跳转 | [ModHttp](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModHttp.kt) | 按模组获准访问的主机检查目标，另查本地网络访问权限。使用独立客户端 |
| 播放器或图片加载器取回内容 | [ModMedia](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/ModMedia.kt) | 识别模组提供的地址，检查连接和跳转，移除应用附带的登录凭据 |
| 用户撤销权限 | [ModManager.setGranted](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) | 更新授权并取消相关会话中进行的请求。后续操作再读授权 |

撤权无法收回已经送到对方的数据。模组如果同时能读听歌记录和联网，就有能力把读到的内容发出去。应用自带平台的登录凭据与用户主动交给模组所接入服务的登录信息也要分开看，详见[权限与登录](../mod/security.md)。

排查时先看[执行轨迹](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/trace/ModTraces.kt)。它在宿主侧记录调用、操作、权限和结果，例如请求访问的主机。脚本日志由脚本自己写。前者适合核对哪一步被拒绝，后者适合找脚本为什么走到那一步。轨迹会合并重复事件，不能用它还原每个请求的完整内容。

## 4. 切歌时的请求与进程退出后的重试

### 切歌时还有谁在等

[ModRuntime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) 区分两种编号。应用问脚本要播放地址是一次调用，脚本向应用申请联网是一次请求。脚本可能把同一个登录续期结果交给多次调用，宿主只知道最初是谁发起了请求。

下面按 [ModRuntimeTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt) 中的用例 `aCallThatEndsAfterTheNextOneAskedStillGivesUpItsPlaces` 推演。每个会话的[并发上限](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModHttp.kt)为 32。表中的数字是测试里的请求编号，一首歌可以对应多个请求。

| 输入 | 宿主能看到的状态 | 结果 |
|---|---|---|
| 调用 A 发出 1、2，B 发出 3 至 32，再来 101 | 32 个位置已满，两次调用都在等 | 拒绝 101 |
| A 结束 | 1、2 的发起者已经离开，暂时没有新请求 | 两个请求都保留 |
| B 依次发出 102、103 | 每次都需要腾一个位置 | 先取消 1，再取消 2 |
| B 发出 104 | 再没有发起者已离开的联网请求 | 拒绝 104 |

这个策略只在满额时取消有调用编号、发起调用已经结束的最早一条 `http.fetch`。它不会为此中断存储写入或页面操作。只凭发起者仍无法判断所有等待者，所以即使做了这层处理，满额时也可能影响共用同一请求的代码。演变见 [#1298](https://github.com/cwuom/NeriPlayer/pull/1298) 和 [#1333](https://github.com/cwuom/NeriPlayer/pull/1333)。

### 隔离进程结束时先通知谁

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

下面的数据来自[原测量记录](../architecture/mod-system.md#6-实测开销)。不同实验的计时边界不同。

| 问题 | 方法 | 历史结果 |
|---|---|---|
| 打开应用会变慢吗 | Android 15 模拟器，调试包，8 个模组全开和全关交替启动 14 对，记录主线程 CPU 时间 | 开启中位数 2.96 秒，关闭 3.06 秒。逐对相减的中位数为 −0.23 秒，四分位区间 −0.39 至 +0.12 秒 |
| 隔离进程占多少内存 | 模拟器，同时运行节日、飘雪和极光 | 进程 PSS 为 16 MB，按比例计入共享内存。不能用它除以 3 推算每个模组的成本 |
| 改写 60 行歌词要多久 | Mac 上的同进程引擎，分别复用引擎和新建引擎加载运行库 | 复用时中位数 0.09 毫秒，P90 为 0.20 毫秒。新建时为 2.2 和 4.0 毫秒，未含进程启动和 Binder |
| 记一条轨迹要多久 | Windows 桌面 JVM，[TraceCostTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/trace/TraceCostTest.kt) 当前每轮 50,000 次，取 6 轮中最快的一轮 | 合并重复事件约 0.14 微秒，联网请求含提取主机约 4 微秒 |

启动比较先在每一对内计算“开减关”，再取中位数。直接相减两个组的中位数会得到 −0.10 秒，回答的是另一个问题。测量时电脑还在编译，配对差值的中间一半跨过零。这组数据未能分辨稳定的减速，也不能证明加速。记录没有给出逐对样本，无法从汇总值重算分布。

## 6. 怎样复查

按[贡献指南](../../CONTRIBUTING.md)准备 Android 构建环境，在主机安装 [CMake 3.22.1 或更新版以及 C 和 C++17 编译器](../../modules/mod/src/main/cpp/CMakeLists.txt)后，在仓库根目录运行。

```bash
git submodule update --init --recursive
./gradlew :mod:testDebugUnitTest :mod:verifyCrap
```

在 `modules/mod/build/test-results/testDebugUnitTest/` 里先看测试是否跳过。[构建脚本](../../modules/mod/build.gradle.kts)会为 JVM 测试构建主机引擎，[主机构建工具](../../tools_pub/mod/build_host_engine.py)找不到 CMake 或 C++ 编译器时，依赖引擎的用例会跳过。

- [ModPackageTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/pack/ModPackageTest.kt) 和 [ModBrokerTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/broker/ModBrokerTest.kt) 分别检查包和授权行为。
- [ModRuntimeTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt) 使用可控的连接和请求顺序，核对第 4 节的取消次序、断连和重试。[ModCrashRecoveryTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/crash/ModCrashRecoveryTest.kt) 检查下次启动时如何处理记录。
- [质量门禁与 NeriGuard](./test-integrity.md#2-总体结构)解释为什么 `:mod:verifyCrap` 通过仍要看这些测试。当前计分范围只选中 `broker` 和 `manifest` 下的 Kotlin 源码，第 4 节的会话调度在 `runtime` 下。

这些命令能复查行为，无法复现第 5 节的模拟器启动时间。重测时应固定设备、提交和构建类型，交替开关同一组模组，逐对保留 CPU 时间，并另记首帧耗时。若要判断切歌体验，还需从应用发起调用量到播放开始，把引擎、跨进程通信、联网和缓冲的时间分开。

[研究目录](./README.md) · [维护者检查清单](../architecture/mod-system.md#7-改动时的检查清单) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)
