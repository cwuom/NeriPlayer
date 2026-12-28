# JaCoCo 识别规则的临时替换

[English](README_EN.md)

`verifyCrap` 用 JaCoCo 数每个方法的分支。编译器自己加的分支不该算进来，JaCoCo 靠 `org.jacoco.core.internal.analysis.filter` 里的规则把它们认出来并去掉。

Kotlin 2.5 换了两处生成代码的写法，JaCoCo 0.8.16 还认不出，没有改动的协程也会多出两三个“没测到”的分支：

- 协程恢复时的失败检查挪到了状态分派之前，见 [JetBrains/kotlin@a1c688e](https://github.com/JetBrains/kotlin/commit/a1c688e81e04bb7afa4722b3b1546b9e4bfee831)
- 列全了所有情况的 `when`，兜底分支改成调用 `throwNoWhenBranchMatchedException`，见 [JetBrains/kotlin@d3fba8a](https://github.com/JetBrains/kotlin/commit/d3fba8aebfc39eea10ceba72eac85faee5abd7d0)

这里放的是这两条规则的新版本。`build-logic.coverage` 把它们排在 JaCoCo 的前面，出报告时先加载到的就是这两个类。分数的门槛、检查范围和我们自己写的分支都不受影响。

## 什么时候删

JaCoCo 发布的版本同时包含 [#2384](https://github.com/jacoco/jacoco/pull/2384) 和 [#2385](https://github.com/jacoco/jacoco/pull/2385) 之后，升级 `gradle/libs.versions.toml` 里的 `jacoco`，再删掉这个文件夹、`build-logic.coverage` 里的两行依赖和根目录 `build.gradle.kts` 里的测试入口。

## 许可证

两个类来自 JaCoCo，按 [Eclipse Public License 2.0](https://www.eclipse.org/legal/epl-2.0) 使用，文件头写明了改动。它们只在构建时使用，不进安装包。
