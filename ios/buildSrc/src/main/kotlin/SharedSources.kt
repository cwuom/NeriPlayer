import org.gradle.api.Project
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.register

/**
 * 与安卓共用的源码只登记路径, 不复制进仓库, 两端永远编译同一份实现
 *
 * 清单每行一个相对仓库根目录的路径, 可以用通配符, `!` 开头表示排除
 */
fun Project.registerSharedSources(name: String, list: String, configure: Sync.() -> Unit = {}): TaskProvider<Sync> =
    tasks.register<Sync>("sync${name}Sources") {
        val listFile = layout.projectDirectory.file(list)
        val patterns = providers.fileContents(listFile).asText.get().lines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
        inputs.file(listFile)
        from(rootProject.layout.projectDirectory.dir("..")) {
            include(patterns.filterNot { it.startsWith("!") })
            exclude(patterns.filter { it.startsWith("!") }.map { it.drop(1) })
        }
        into(layout.buildDirectory.dir("shared-sources/$name"))
        eachFile { path = path.substringAfter("/java/").substringAfter("/kotlin/") }
        includeEmptyDirs = false
        configure()
    }

/** 自己写的 JVM 风格代码同样两边各编一遍, 改源码要改 src/engineMain */
fun Project.registerAppleEngineSources(): TaskProvider<Sync> = tasks.register<Sync>("syncAppleEngineSources") {
    from("src/engineMain/kotlin")
    into(layout.buildDirectory.dir("shared-sources/AppleEngine"))
    useAppleNames()
}

private val appleNames = listOf(
    "kotlin.io.path.createTempDirectory" to "createTempDirectory",
    "javaClass.simpleName" to "javaClass.simpleName.orEmpty()"
)

/** 默认引入的 JDK 替身接在 package 后面而不是另起一行, 报错的行号仍与原文件一致 */
fun Sync.useAppleNames() {
    inputs.property("appleNames", appleNames.toString())
    filter { line ->
        when {
            line.startsWith("package ") -> "$line; import moe.ouom.neriplayer.kmp.jdk.*"
            // 原生编译器要求挂起函数的 @Throws 带上取消异常, 这个注解只对 Java 调用方有意义
            line.trim() == "@Throws(IOException::class)" -> ""
            else -> appleNames.fold(line) { text, (from, to) -> text.replace(from, to) }
        }
    }
}

/** 安卓的 JUnit 测试里几处只有 JVM 才有的写法；苹果平台的测试名不能带逗号 */
fun Sync.useAppleTestNames() {
    useAppleNames()
    filter { line ->
        (if (line.trimStart().startsWith("fun `")) line.replace(",", "") else line).replace(Regex("@Test\\(timeout = [\\d_]+L?\\)"), "@Test")
            .replace("@Test(expected = ", "@Test @kotlin.test.Ignore @ExpectedFailure(")
            .replace("File::getName", "File::name")
            .replace("override fun getUsableSpace() = free", "override val usableSpace get() = free")
    }
}
