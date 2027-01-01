[English](./README_EN.md) | [中文](./README.md)

# 质量检查

这些工具检查方法复杂度、模块归属和依赖边界。

- 需要 JDK 17、Android 构建环境和 Python 3
- Python 脚本只使用标准库；快速检查和 `guard_tool.py` 需要 Python 3.11 以上，第一次运行要联网
- 包含 `:playback:runtime` JVM 测试的门禁还需 Gradle 可发现的 JDK 21
- 生产编译目标仍为 17

| 检查 | 用途 |
| --- | --- |
| `verifyCrap` | 结合方法复杂度与 JVM 测试覆盖率，检查指定范围的风险分数 |
| `verifyModuleBoundaries` | 检查模块登记、源码归属、依赖方向、包目录和容量 |
| `verifyDomainDependencies` | 检查受管包的直接 JVM 类依赖与宿主桥接成员调用 |
| `verifyFunctionLength` | 新增 Kotlin 函数不得超过行数上限，基线中的超长函数只能变短 |
| `verifyDomainDependencyBudget` | 字节码依赖白名单中没有理由的条目只减不增 |
| `verifyTestReflectionBudget` | 各模块测试里按名字查找非公开成员的次数只减不增 |
| `verifyMaintainabilityScore` | 可维护性评分的六个维度（0–100）都不得低于各自已收紧的下限，见 [可维护性评分](../../docs/architecture/maintainability.md) |
| `mutationTest` | 逐处改动正式代码，列出单元测试没有发现的改动，每周运行一次，见 [变异测试](#变异测试) |
| [NeriGuard](https://github.com/cwuom/NeriGuard) `check` | 找出让检查变绿、代码却没有变好的改动，见 [防止走捷径](#防止走捷径) |
| NeriGuard `verify` | 新旧代码和测试交叉运行，证明修复有测试守着、重构没有改变行为 |
| `project_guard.py` | 找出放宽了本项目专有限制的改动：CRAP 范围、依赖规则、上帝对象、函数长度的豁免名单、变异测试范围 |
| `quick_check.py` | 几秒到几分钟内给出结果的检查，推送前和 CI 里用同一条命令 |

## 运行

在仓库根目录运行：

```bash
./gradlew verifyModularization
./gradlew :app:verifyCrap :app:verifyDomainDependencies
./gradlew :app:crapReport
```

| 任务 | 范围与行为 |
| --- | --- |
| `verifyModularization` | 汇总全部检查，详见下方列表 |
| `verifyLint` | 只跑 `app` 和全部自有库的 lint，CI 把它放在单独的任务里 |
| `:app:check` | 包含 CRAP 与域依赖检查 |
| `:app:crapReport` | 校验输入并生成报告，分数超限不失败 |
| `:sync:verifyCrap` | 合并 `:sync` 与 `:model` 中同步模型的覆盖率 |
| `:local:verifySyncIntegrationCrap` | 检查 `:local` 下整个 `data/sync` 目录 |

`verifyModularization` 包含：

- 结构检查与模块依赖图一致性
- 函数长度、白名单预算、上帝对象预算与测试反射预算 ratchet
- `app` 与自有 JVM 库的 Debug JVM 测试
- 合并 CRAP 报告
- 域依赖检查
- lint
- 构建逻辑测试

`:local:verifySyncIntegrationCrap` 运行同步 Android 适配的 JVM 测试，是 `:local` 全量门禁之外的补充。

自有库统一登记在 [gradle/owned-modules.txt](../../gradle/owned-modules.txt)，模块职责见 [实现概览](../../docs/implementation.md#模块结构)。

- **Kotlin/Java 模块**：完整收集覆盖率，独立 CRAP 任务使用统一阈值和各自源码范围
- **`:native` 模块**：纯 Native Android library，仅参与模块登记、结构与 lint 检查
- `:native` 不生成 JaCoCo 数据、CRAP 或 JVM 测试任务
- Native USB host 三组 profile 与四 ABI 编译由独立 CI 检查
- `tests/dsp/` 是独立的 CMake/CTest 测试
- 这些检查不在 JVM 门禁内，命令见 [Native 模块](../../modules/native/README.md)

按受影响模块单独执行：

```bash
./gradlew :playback:logic:verifyCrap :playback:runtime:verifyCrap
./gradlew :download:logic:verifyCrap :download:runtime:verifyCrap
./gradlew :local:verifyCrap :local:lintDebug
./gradlew :platform:verifyCrap :platform:verifyDomainDependencies :platform:lintDebug
./gradlew :lyrics:verifyCrap :lyrics:lintDebug
./gradlew :sync:verifyCrap :sync:verifyDomainDependencies :sync:lintDebug
./gradlew :local:verifySyncIntegrationCrap
./gradlew :listentogether:verifyCrap :listentogether:verifyDomainDependencies :listentogether:lintDebug
```

## CRAP

`crap_report.py` 按 `C² × (1 − cov)³ + C` 计算方法风险分：

| 指标 | 定义 |
| --- | --- |
| `C` | JaCoCo `COMPLEXITY` 的 `missed + covered`，即方法圈复杂度 |
| `cov` | `covered / C`，即复杂度覆盖率 |
| 满覆盖 | `cov = 100%` 时 `CRAP = C` |

- `cov` 是路径覆盖率的近似值，不是行覆盖率，也不是严格的独立路径测量
- 通过条件：受检方法未取整的原始分 `<= 9`；`> 9` 失败
- 没有平均分折算，也没有历史 baseline 豁免

### 阈值与重构

阈值 `9` 用于检查复杂度与覆盖率风险。

- 重构应让入口、业务步骤、状态所有权与失败处理更易追踪
- 禁止仅为降分拆分函数、增加纯转发层
- 禁止放宽阈值、缩小受检范围、弱化有效测试
- 覆盖率只说明代码被运行过，断言是否有效看 [变异测试](#变异测试)
- 审查需结合模块依赖、行为与边界测试、lint，以及必要的集成或设备验证
- 以此评估职责划分与断言有效性

公式与计数器说明：[CRAP 原作者](https://www.artima.com/weblogs/viewpost.jsp?thread=215899)、[JaCoCo](https://www.jacoco.org/jacoco/trunk/doc/counters.html)。

### 范围

[config/quality/crap-scope/](../../config/quality/crap-scope/)（按模块拆分，读取时按文件名合并）：

- `source_patterns` 选择完整文件
- `method_scopes` 选择类与 JVM 方法名，包括构造方法和 Kotlin 默认参数方法
- 递归文件模式包含新增文件与子目录
- 范围外的方法仍进入报告，但不决定门禁结果

`:app:verifyCrap` 的数据来源：

- 通过 AGP `ScopedArtifact.CLASSES` 取得 app 和登记库自身的 Kotlin/Java 字节码
- 合并真实测试执行数据，生成 JaCoCo XML
- 各 JVM 模块 `src/main/java` 和 `src/main/kotlin` 的源码合并到 `app/build/reports/crap/sources`
- 重复路径、缺失或空执行数据都会失败

报告器返回码：

- 返回 2：无效 XML 或计数器、空配置、规则无匹配、缺少受检源码或方法
- 返回 1：分数超限

计数规则：

- 纯接口通过类记录验证源码存在
- 可执行默认实现仍计算分数
- 协程、lambda 与 Compose 字节码以 JaCoCo 内置过滤后的实际计数为准
- 源码分支数不等于报告中的 JVM 复杂度

移动或拆分代码时：

- 对照完整 diff 与实际 XML 更新范围，保留原有受检逻辑
- Kotlin `internal` 方法可能带模块后缀，方法选择器须与真实名称一致
- Android 宿主只做委托时，区分已测试组件与未执行入口
- 组件覆盖率不能证明宿主 I/O、Provider 或 Compose 行为

### 报告

聚合报告位于 `app/build/reports/crap/`：

| 文件 | 内容 |
| --- | --- |
| `methods.json` | 能映射到主源码的全部 JVM 方法 |
| `above-8.md` | 原始分数严格大于 8 的方法，含范围外方法 |
| `scope.md` | 门禁范围内的全部方法 |
| `coverage.xml`、`coverage/index.html` | 合并后的 JaCoCo 覆盖率 |

`methods.json` 每个方法含签名、位置、复杂度、覆盖率、分数与受检标记。

- 独立 CRAP 报告位于各模块的 `build/reports/crap/`
- 本地同步适配报告位于 `modules/local/build/reports/sync-crap/`

## 快速检查

```bash
# 几秒：结构检查、NeriGuard check 和 project_guard，不需要 Android SDK
python3 -B tools_pub/quality/quick_check.py --title "fix: 打算用的 PR 标题"
# 几分钟：再编译并运行受影响的测试
python3 -B tools_pub/quality/quick_check.py --tests
```

- 改到的库模块跑整套测试和 CRAP；app 只跑改到的测试和提到改动代码的测试，最多 80 个测试类
- CI 的 Quick check 作业不等其他作业，直接跑同样的测试；测试没过时模拟器作业不启动
- 不能代替全量测试、lint 和模拟器，这些照常全部运行
- `.github/scripts/ci_failures.py` 把一次构建的全部失败整理成一张表。重跑才通过的测试单独列为不稳定

## 防止走捷径

两个作业负责这件事，判断都来自 [NeriGuard](https://github.com/cwuom/NeriGuard)，本项目的设置在 [neriguard.toml](../../neriguard.toml)：

| 作业 | 运行 | 做什么 |
| --- | --- | --- |
| Change guard | `neriguard check` 和 `project_guard.py` | 比较改动前后的两个提交，只读文件，不运行 PR 的代码 |
| Old and new behavior | `neriguard verify` | 把新旧代码和测试交叉跑一遍 |

推送前可以自己跑。第二条要编译，跑的时候会替换工作区里的文件，所以要求没有未提交的改动：

```bash
python3 -B tools_pub/quality/quick_check.py --title "fix: 打算用的 PR 标题"
python3 -B tools_pub/quality/guard_tool.py verify --title "fix: 打算用的 PR 标题"
```

`guard_tool.py` 从 [change_guard.yml](../../.github/workflows/change_guard.yml) 读出固定的 NeriGuard 提交号，第一次用时下载到 `build/neriguard/`，后面的参数原样交给它。升级 NeriGuard 只改那一行。

### Change guard

| 会拦下 | 例子 |
| --- | --- |
| 放宽限制 | 调高预算或长度上限、降低评分下限、改评分的权重；移出 CRAP 范围（只留几个方法、少列一个同名协程也算）、删除依赖规则、让它少管一些类、放行整个第三方库、上帝对象变大、变异测试少测一些类 |
| 检查不再起作用 | `continue-on-error`、`\|\| true`、`-x` 任务、lint 基线、工作流里少跑一项检查或少查一个模块、收窄 `paths`/`branches`/`types` 让一部分 PR 不再检查、给测试加重试、改动门禁的阈值或命令 |
| 削弱测试 | 删除、`@Ignore`、`assume`、断言减少过半、只判断“不为空”或范围、满足条件才断言、不再要求抛出异常、不再等结果、接住断言失败、断言写在没人调用的函数里、没有断言的新测试；写在同文件的辅助函数里也算，Python、JavaScript 和 Swift 的测试也一样 |
| 从一开始就没用的测试 | 期望值由被测函数自己算出来、拿自己和自己比、只问自己准备的假对象、在源码里搜某一行而不运行它、要看的事情还没发生就检查 |
| 迎合测试的代码 | 正式代码单独处理测试用的那个值、调试版里换一种做法、`equals` 漏掉成员、只有测试才用到的新参数里放着修复 |
| 掩盖问题 | 会导致崩溃的 lint 抑制、空的 `catch`、正式代码判断自己是否在测试里 |
| 裁判和选手一起改 | 同一个 PR 既改产品代码，又改门禁脚本、`neriguard.toml` 或 `change_guard.yml` |
| 没有测试的修复 | 标题是 `fix`，却没有改任何测试 |
| 读不出旧版本的数据 | 存进备份、歌单或同步盘的类型新增了没有默认值的字段、删掉枚举值，或者改了已经发布的数据库结构文件。哪些类型算，写在 `neriguard.toml` 的 `[saved]` 里；新加要存盘的类型时补进去 |

- 用的是默认分支上的工作流、设置和 `project_guard.py`，PR 里改了也不影响对它自己的判断
- 红灯表示需要维护者看一眼，不会阻止合并；“Worth a look” 只是列出来。其中“New code deletes data or writes over a file in place”值得逐行读：它列的是新加的、没有测试碰到的删除和覆盖
- 作业摘要的最后是 **Try on a real phone**：这个 PR 碰到了哪些只有真机才试得出来的部分，各要试哪几步。检查都绿了以后照着试就行。范围和步骤写在 `config/quality/device-risks.json`
- 判断错了，或者发现新的绕法：和 NeriGuard 通用规则有关的去它的仓库改，再更新提交号；和 `neriguard.toml` 有关的先在 `test_guard_tool.py` 里加一条会失败的用例，和 `project_guard.py` 管的几种限制有关的加在 `test_project_guard.py`
- 工作流里新加的检查，名字要认得出来，以后被删掉时才会报告。`gradlew` 的 `verify…`、`test…UnitTest`、`connected…AndroidTest`、`mutationTest` 和 `*_check.py` 这类名字认得，其他的加进 `neriguard.toml` 的 `[checks]`

查不出来的情况见 [NeriGuard 的说明](https://github.com/cwuom/NeriGuard/blob/main/docs/limits.md)，本项目还要加上这些：

- 把复杂逻辑搬到 CRAP 范围以外的新文件
- 只给源码换包或换模块，没有动构建脚本，变异测试因此少测了它
- 给文件改名，同时删掉它在 CRAP 范围里按方法列出的登记

### Old and new behavior

在每个改了 JVM 单元测试的 PR 上运行，标题决定哪些情况变红。模拟器、iOS 和 Python 的测试这里不跑：只改了它们的 PR 不会比较，和单元测试一起改时会列为没有跑，`fix` 的单元测试在旧代码上全部通过也就只算无法证明。只改了测试的 PR 只做下面“让代码故意答错”这一项

- **新测试配旧代码**：至少一个失败，修复才算有测试守着；全部通过时 `fix` 变红。失败的测试会在新代码上再跑一次，两边都失败的不算证明
- **旧测试配新代码**：失败的都是变了的行为；`refactor` 出现这种情况时变红。被删掉的测试现在会失败时，不管标题是什么都变红。失败的会在旧代码上再跑一次，两边都失败的不算
- **拿掉修复**：测试在旧代码上编译不过时，保留新代码的声明，把函数体一处处换回旧的再跑，最多十分钟。有测试因此失败算“部分证明”，不变红；一个都不失败时 `fix` 变红，报告会列出没人注意到的那几处
- **让代码故意答错**：新测试调用的函数全部给出错误结果或者什么都不做，测试还能通过，多半说明它没有在看结果。只列出，不变红，因为试过的 30 个 PR 里它要求处理的 6 个测试其实都没问题。最多十分钟，时间到了就不下结论
- **无法证明，不变红**：上面两种办法都没有答案，例如测试被跳过、没有结果，或者失败时用的是另一版的辅助函数
- 断网、进程被杀、一次跑了超过 30 分钟时，没比成不等于没问题：作业剩下的时间够用时，`guard_tool.py` 最多比三次，仍然不行才变红。日志会写原因，不用改代码，重跑这个作业就行
- `refactor` 只靠旧测试证明行为没变，所以旧测试没跑成、整批跳过，或者失败了却没法在旧代码上核对，也会变红。只是和新代码对不上、编译不过的旧测试仍然只列出来
- `fix` 同时改了依赖版本或构建脚本时，先连它们一起换回旧版；新测试在旧依赖上跑不起来，才用新的依赖再试，这时失败不算证明。子模块换不回去，会直接说明
- 只改了测试辅助文件、测试夹具或测试资源时，运行用到它们的测试，最多跑 60 个类
- 标题以作业运行时的为准，改成 `fix` 或 `refactor` 后要重新运行这个作业
- 在本地跑时结束后会还原文件。期间改过的文件会另存一份，结果作废；只看这次比较用到的文件，所以跑的时候最好不要改代码。进程被强行杀掉时来不及还原：先看 `git diff`，把自己改的存好，再用 `git restore` 恢复，删掉多出来的旧文件

## 变异测试

变异测试每次只改动正式代码的一处，例如把 `<` 换成 `<=`、把条件取反或让方法返回空值，再运行覆盖这一处的单元测试。没有测试失败，就说明这处代码写错了也不会有人发现。

```bash
# 整个模块
./gradlew :sync:mutationTest
# 只看刚改的类，逗号分隔，可用通配符；这时不检查下限
./gradlew :sync:mutationTest -PmutationClasses='*.SyncPlaylistOrder*'
```

- 使用 [PIT](https://pitest.org)，不依赖 Android 环境，已接入 `:sync`、`:lyrics`、`:playback:logic` 和 `:download:logic`
- 各模块在 `build.gradle.kts` 的 `mutationTesting` 中声明范围和下限，新增范围应是纯逻辑
- 默认同时跑 4 个进程，可用 `-PmutationThreads` 调整
- 摘要在 `build/reports/mutation/summary.md`，逐行标注的网页在同目录的 `index.html`
- 每周由 [mutation_tests.yml](../../.github/workflows/mutation_tests.yml) 运行，也可手动触发；PR 只有改到它自己的配置时才运行
- 测试发现的比例低于 `minimumDetected` 时任务失败；提高比例后同步收紧下限
- 有些改动不影响结果，例如两个时间相等时取哪一个都一样，不必为它们写测试
- 内联的标准库代码不计入结果

## 依赖

依赖门禁分为源码结构检查与字节码直接依赖检查。规则定义在 [module_boundaries.py](./module_boundaries.py) 与 [domain-dependencies/](../../config/quality/domain-dependencies/)（按模块拆分），不按目录名称推导依赖层级。`module_boundaries.py` 同时检查 [模块依赖图](../../docs/architecture/module-graph.md) 是否与构建脚本一致。

### 源码与模块边界

入口：`module_boundaries.py`，无需 Android SDK。

- 读取模块登记、Gradle 声明与源码
- 检查未登记构建节点、依赖循环、禁止引用、生产包归属与包目录一致性
- `:model` 不依赖项目实现
- 库不依赖 `app`，受管生产包不回流 `app`
- 库主源码单文件少于 2000 行
- 电视（`ui/tv`）和车机（`ui/car`）互不引用，共用的放在 `ui/bigscreen`，只有 `ui/AppBigScreenHost.kt` 同时认识两边
- 库生产目录及 `APP_FAMILIES` 每个目录最多 16 个直接 Kotlin/Java 文件

### 字节码域依赖

入口：`verifyDomainDependencies`。

- 使用运行 Gradle 的 JDK 自带 `jdeps` 检查直接类依赖
- 用 `javap` 校验桥接成员的完整 JVM 签名
- 平台协议不得反向读取账号仓库、Room 或播放器
- 播放与下载规则、同步计算、歌词解析、本地存储计算各自维护允许列表
- 编译器自己加的辅助类列在 `domain_dependencies.py` 的 `COMPILER_HELPERS` 里，所有域共用。升级 Kotlin 后多出这样的类才加，别把源码里写得出来的依赖放进去

### 域配置与检查边界

- **自动纳入与最小授权**：受管包内的新类、嵌套类、lambda 和 Kotlin 生成类自动受检；放行单个桥接方法不会放行整个宿主类
- **排除规则**：`excluded_classes` 仅排除指定源类及其 `$` 内部类，不支持通配符
- 被排除的子包须由另一受管域接管，排除源类不会放宽其它类对它的引用限制
- **失败条件**：缺失产物、重复类、空域、工具执行失败或分析遗漏目标类，均直接失败
- **聚合报告**：`app/build/reports/domain-dependencies/report.json`
- **独立报告**：`:platform`、`:sync`、`:listentogether` 各自的 `build/reports/domain-dependencies/report.json`
- **分析范围**：直接字节码依赖，不追踪传递依赖或反射调用
- 共享模型和桥接实现内部的平台依赖需单独审查

## 工具回归

```bash
python3 -B tools_pub/quality/module_boundaries.py
python3 -B tools_pub/quality/function_length.py
python3 -B tools_pub/quality/domain_dependency_budget.py
python3 -B tools_pub/quality/god_objects.py
python3 -B tools_pub/quality/reflection_budget.py
python3 -B tools_pub/quality/maintainability_score.py
python3 -B -m unittest discover -s tools_pub/quality -p 'test_*.py'
```

收紧与更新：

- `function_length.py --update-baseline`：函数变短或删除后降低、移除基线条目，不会新增或放宽
- `function_length.py --stats`：输出函数长度分布（P50/P90/P95/P99/最大值）
- `domain_dependency_budget.py --tighten`：删除白名单条目后降低预算，不会放宽
- `god_objects.py --tighten`：`config/quality/god-objects.json` 登记的上帝对象（`PlayerManager`、下载管理器、本地媒体与歌单单例等，`object` 和 `class` 都可登记）变小后降低预算，不会放宽。指标：对象体和主构造函数里的 `var` 数、非私有可变容器（`MutableStateFlow`、`ConcurrentHashMap` 等）数、以它为接收者的扩展函数/属性所在文件数与个数、文件行数
- `reflection_budget.py --tighten`：测试里的反射减少后降低 `config/quality/test-reflection-budget.json` 的模块预算，降到 0 的模块从配置中删除，不会放宽。统计 `src/test`、`src/androidTest`、`src/testFixtures` 下 Kotlin/Java 代码中的 `getDeclaredField`/`getDeclaredMethod`/`getDeclaredConstructor`（含复数形式）与 `declaredFields`、`declaredMemberProperties` 等调用，注释和字符串内容不计，Kotlin 字符串模板 `${...}` 里的代码照常计入；未登记的模块预算为 0。被测类需要在测试中替换状态时，给它加 `@VisibleForTesting` 钩子（例如全局宿主的 `replaceForTest`），不要放宽预算
- `maintainability_score.py` 还会拒绝顶层重导出：`val x get() = 对象.成员`、`val x = 对象.成员` 或无参 `fun x() = 对象.成员` 只是把注册对象的成员换个名字暴露出去，等于服务定位器，报错给出文件和行号
- `maintainability_score.py --tighten`：某个维度的分数上升后，把它在 `config/quality/maintainability.json` 里的 `floor` 提到当前分数，不会降低；检查没通过时一个都不改。某个维度比下限低出 `tolerance`（0.5 分）以上才失败，功能开发带来的小幅波动不会阻塞；重构 PR 合入前应收紧一次
- `maintainability_score.py --worst 20`：列出每类问题最严重的 20 处（文件、行号、函数名），决定先改哪里时用
- `module_graph.py --write`：重新生成模块依赖图

CI 通过 `.github/scripts/quality_ratchets.py` 运行这六个 ratchet。推送到 master 时必须全部通过；PR 上若某个 ratchet 失败，会在基线提交上重跑，只有 PR 新增或加重的违规才会失败，基线已有的相同违规只给出警告，需另行修复基线。可维护性评分的某个维度在两侧都比下限低出容差以上时，会用 PR 的质量工具和 `maintainability.json` 给基线重新打分，PR 在这个维度上更低也算加重；仍在容差之内的维度不比较。各维度和各模块的分数会写到运行摘要页。

域依赖测试用 `javac --release 17` 编译隔离夹具，再运行真实 `jdeps` 和 `javap`，验证非法类依赖、桥接成员、嵌套类与新增文件会被拒绝。它们验证门禁工具，不替代业务测试。
