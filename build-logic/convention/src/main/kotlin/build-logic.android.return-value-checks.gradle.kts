import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

// 存储和同步的函数用返回值说明有没有写成功，漏看一次就可能丢数据，所以没用到返回值时直接编译失败。
// 确实不需要结果时写 val _ = ，本来就可以不看的函数标上 @IgnorableReturnValue
tasks.withType<KotlinCompilationTask<*>>().configureEach {
    if ("Test" !in name) {
        compilerOptions.freeCompilerArgs.addAll(
            "-Xreturn-value-checker=full",
            "-Xwarning-level=RETURN_VALUE_NOT_USED:error",
        )
    }
}
