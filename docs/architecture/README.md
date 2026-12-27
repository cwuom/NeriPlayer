[English](./README_EN.md) | [中文](./README.md)

# 架构速查

给维护者和 AI agent 的单页入口：先确定改哪里、要跑哪些检查、哪些文件容易冲突。细节以下列文档为准，本页只做索引和约定汇总。

| 想了解 | 去看 |
| --- | --- |
| 模块依赖（自动生成） | [module-graph.md](./module-graph.md) |
| 模块职责、依赖规则、目录归属 | [实现说明 · 模块结构](../implementation.md#模块结构) |
| 修改现有平台、设置、USB、同步等的标准做法 | [贡献指南 · 常见扩展路径](../../CONTRIBUTING.md#常见扩展路径--extension-paths) |
| 各门禁的口径和命令 | [质量检查说明](../../tools_pub/quality/README.md) |
| 清空下载的阶段与不变量 | [下载执行 README](../../modules/download/runtime/README.md) |
| `PlayerManager` 的 owner 地图与约定 | [PlayerManager 与它的 owner](./player-manager.md) |
| `GlobalDownloadManager` 的 owner 地图与约定 | [GlobalDownloadManager 与它的 owner](./global-download-manager.md) |
| 模组系统的设计、安全边界和实测开销 | [模组系统](./mod-system.md) |
| 可维护性评分、审查结论与拆分路线 | [可维护性评分](./maintainability.md) |

## 1. 改动落点

| 要改的东西 | 位置 | 约定 |
| --- | --- | --- |
| 可单测的播放规则 | `:playback:logic` 的 `policy/`、`runtime/`、`queue/` | 不依赖 runtime；新文件自动进入 CRAP 范围 |
| 播放命令、队列推进、引擎 | `:playback:runtime` 的 `core/player/` | `PlayerManager` 只在主线程调用；debug 构建由 `PlayerMainThreadContract` 记录越界调用 |
| 播放进度、播放态 | `PlayerManager.playbackStatus` | 只能通过 `publishPosition` / `publishPlaying(来源, 值)` 写入；`PlaybackStatusWriter` 枚举标明来源，grep 即可列出全部写入者 |
| 新的播放器状态 | 放进[对应的 owner](./player-manager.md)或新建 owner，`PlayerManager` 只持有引用 | `PlayerManager` 没有可变字段，门禁不允许新增 `var`、非私有可变容器和 `fun PlayerManager.xxx` 扩展文件；owner 读播放器其他状态走端口（参考 `ExternalLyricOutputPort` + `PlayerManagerExternalLyricOutputPort`）；测试用 owner 的 `@VisibleForTesting` 钩子，不要反射 `PlayerManager` |
| 引擎初始化与设置监听 | `lifecycle/engine/`（Player 监听器、错误分支）、`lifecycle/settings/`（按主题的设置收集器） | `initializePlaybackEngine`、`observePlaybackSettings` 只是按顺序调用的目录，新增步骤放进对应主题文件 |
| 播放缓存 | `lifecycle/PlaybackMediaCacheOwner`、`lifecycle/runtime/PlayerEngineHandles` | 初始化线程不做缓存 IO；读缓存内容先 `engine.awaitPlaybackMediaCache()`；上限未知时只读不淘汰 |
| 下载规则 / 执行 | `:download:logic` / `:download:runtime` | 清空下载按阶段拆在 `manager/batch/GlobalDownloadManagerClear*.kt` |
| Native | `modules/native/src/main/cpp` | 只导出 `Java_*`（`cmake/NeriNativeExports.map`）；新增 JNI 入口沿用 `Java_` 静态注册或同步更新导出表；实时回调里不加锁、不分配、不打日志 |
| 设置 | `:local` 的 `data/settings`（KSP schema）+ app 设置页 | 见扩展路径第 5 节 |
| 厂商私有能力 | 按设备能力不提供的设置项登记在 `UnavailableSettingKeys` | 见扩展路径 |
| 页面与组件 | app `ui/` 按职责子包 | 新实现放进 `lyrics/`、`playback/`、`navigation/` 等子包，不放进 `ui/component/` 根目录 |

## 2. 检查（由快到慢）

```bash
# 秒级：结构、函数长度、白名单预算、依赖图是否过期
python3 -B tools_pub/quality/module_boundaries.py
python3 -B tools_pub/quality/function_length.py
python3 -B tools_pub/quality/domain_dependency_budget.py
python3 -B tools_pub/quality/god_objects.py
python3 -B tools_pub/quality/reflection_budget.py
python3 -B tools_pub/quality/maintainability_score.py
python3 -B tools_pub/quality/module_graph.py
# 有没有放宽门禁、删弱测试，只看已提交的改动
python3 -B tools_pub/quality/change_guard.py --title "fix: 打算用的 PR 标题"

# 分钟级：受影响模块
./gradlew :<模块>:testDebugUnitTest :<模块>:verifyCrap

# 十分钟以上：提交前全量
./gradlew verifyModularization
```

门禁变红时：

- 改代码或补测试，不要改门禁。放宽上限、移出检查范围、加抑制或 lint 基线、删除或跳过测试、把断言改松，Change guard 都会拦下来
- 确实需要放宽，或者认为门禁判断错了：停下来，保持红灯，在 PR 描述里写明原因，由维护者决定。不要换一种写法绕过去
- 修复要带一个在旧代码上会失败的测试，重构不能改已有测试的预期结果

Native、DSP、Worker 的命令见贡献指南"提交前检查"。

| 规则 | 阈值 | 超限怎么办 |
| --- | --- | --- |
| 源文件行数 | < 2000 | 按职责拆文件，不要卡在 1999 |
| 目录直接源文件数 | ≤ 16 | 建职责子包 |
| 函数长度 | 普通 120 行，`@Composable` 200 行 | 拆函数；已超限的旧函数在基线里只能变短，变短后 `--update-baseline` |
| CRAP | ≤ 9 | 补测试或降低复杂度 |
| 上帝对象（`config/quality/god-objects.json`） | `var`、非私有可变容器、扩展文件/成员、行数只减不增 | 新状态放进 owner 类，新行为写成 owner 的方法；变小后 `god_objects.py --tighten` |
| 字节码依赖白名单 | 新增条目必须在 domain 的 `reasons` 写理由 | 优先去掉依赖 |
| 可维护性评分（`config/quality/maintainability.json`） | 不得比 `floor` 低 0.2 分以上 | 拆大文件、长函数，把上帝对象的行为移进 owner；评分上升后 `maintainability_score.py --tighten` |
| 测试反射（`config/quality/test-reflection-budget.json`） | 每个模块测试里 `getDeclared*`、`declared*` 查找次数只减不增 | 给被测类加 `@VisibleForTesting` 钩子；减少后 `reflection_budget.py --tighten` |
| 包名 | 与目录一致 | 移动文件时同步包名与引用 |

## 3. 减少合并冲突

- 质量配置按模块拆分：`config/quality/{crap-scope,domain-dependencies,function-length-baseline}/<模块>.json`，只改自己模块的那份。
- 行数预算测试自动扫描，新文件不用登记。
- 生成文件不要手改：`docs/architecture/module-graph.md`（`module_graph.py --write`）、Baseline Profile。
- 一个 PR 一个主题；超过 50 个文件或新增 1000 行时 CI 会提示拆分。
- 状态新增走 owner 类，避免多人同时改 `PlayerManager.kt` 这类热点文件。

## 4. 测试约定

- 测试放在实现所在模块的 `src/test` / `src/androidTest`，宿主集成测试放 app。
- 测试里找项目文件用 `:common` testFixtures 的 `RefactoredSourceFamilyResolver.projectFile` / `sourceFamilyFile`，不要再复制 `locateProjectFile`。
- 新测试断言行为，不要读生产源码文本做断言；结构约束交给门禁脚本。
- 全局宿主 `PlayerDependencies`、`DownloadHosts`、`LocalMediaHostAccess`、`NeriUserDataDatabase` 在测试里用 `replaceForTest(新值)` 替换，保存返回的旧值，结束时再传回去还原；`null` 表示清空。不要反射它们的私有字段，字段改名后反射要到运行时才失败。
- `PlayHistoryRepository`、`PlaylistUsageRepository` 的后台作用域用 `replaceScopeForTest` 换；`GitHubSyncViewModel`、`WebDavSyncViewModel` 的存储从测试构造函数传入。
- JVM 单测里 `NPLogger` 输出被吞，调试信息放进断言消息。
- `verifyCrap` 不要带 `--tests` 过滤，否则未运行的代码覆盖为 0，会误报。

## 5. 环境

- 构建需要 `np-submodule/NeriPlayer-Core`、`accompanist-lyrics-core` 和 `accompanist-lyrics-ui` 三个子模块。
- 命令行构建需要 `ANDROID_HOME`；JDK 21 跑全量测试，同时保留可被发现的 JDK 17。
- Gradle 路径去掉 `modules/` 前缀：`modules/playback/runtime` 是 `:playback:runtime`。
