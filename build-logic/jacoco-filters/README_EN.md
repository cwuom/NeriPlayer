# Temporary replacement for two JaCoCo filters

[中文](README.md)

`verifyCrap` counts the branches of every method with JaCoCo. Branches added by the compiler should not count. JaCoCo recognises and removes them with the rules in `org.jacoco.core.internal.analysis.filter`.

Kotlin 2.5 generates two things differently and JaCoCo 0.8.16 does not recognise them yet, so coroutines nobody touched gain two or three "untested" branches:

- the failure check of a resumed coroutine moved in front of the state switch, see [JetBrains/kotlin@a1c688e](https://github.com/JetBrains/kotlin/commit/a1c688e81e04bb7afa4722b3b1546b9e4bfee831)
- the fallback of an exhaustive `when` now calls `throwNoWhenBranchMatchedException`, see [JetBrains/kotlin@d3fba8a](https://github.com/JetBrains/kotlin/commit/d3fba8aebfc39eea10ceba72eac85faee5abd7d0)

This folder holds newer versions of these two rules. `build-logic.coverage` puts them in front of JaCoCo, so the report loads these classes first. The limits, the checked scope and the branches we write ourselves are not affected.

## When to delete it

Once a JaCoCo release contains both [#2384](https://github.com/jacoco/jacoco/pull/2384) and [#2385](https://github.com/jacoco/jacoco/pull/2385), raise `jacoco` in `gradle/libs.versions.toml` and delete this folder, the two dependency lines in `build-logic.coverage` and the test entry in the root `build.gradle.kts`.

## License

Both classes come from JaCoCo and are used under the [Eclipse Public License 2.0](https://www.eclipse.org/legal/epl-2.0). The file headers state what was changed. They are only used while building and are not part of the app.
