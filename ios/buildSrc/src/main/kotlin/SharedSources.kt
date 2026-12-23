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

/** 原生平台的正则不认识文字系统的名字，换成基本平面里的汉字区段 */
private const val HAN = "[⺀-⺙⺛-⻳⼀-⿕々〇〡-〩〸-〻㐀-䶿一-\u9FFF\uF900-\uFA6D\uFA70-\uFAD9]"

private val appleNames = listOf(
    "kotlin.io.path.createTempDirectory" to "createTempDirectory",
    "javaClass.simpleName" to "javaClass.simpleName.orEmpty()",
    "Clock::systemDefaultZone" to "{ Clock.systemDefaultZone() }",
    "\\\\p{IsHan}" to HAN,
    "\\p{IsHan}" to HAN
)

/** 苹果平台的对象没有自带的锁，把 `@Synchronized` 函数的函数体整个包进 `synchronized`，行数不变 */
private class SynchronizedFunctions : (String) -> String {
    private var pending = false
    private var depth = 0

    override fun invoke(line: String): String {
        val code = line.trimEnd()
        if (code.trim() == "@Synchronized") return "".also { require(!pending) { "two @Synchronized in a row" }; pending = true; depth = 0 }
        // 所有文件共用这一个对象，上一个文件里没认完的不能带到下一个
        require(!pending || !line.startsWith("package ")) { "@Synchronized without a function" }
        // 函数前面可能还有别的注解和注释
        if (!pending || depth == 0 && "fun " !in code && !code.endsWith("{") && !code.trimStart().startsWith(")")) return line
        val body = code.indices.firstOrNull { place ->
            if (code[place] == '(') depth++ else if (code[place] == ')') depth--
            // 参数的默认值也有等号，括号里的不算
            depth == 0 && place > 0 && code[place] == '=' && code[place - 1] == ' '
        }
        if (body != null) {
            val value = code.substring(body + 1).trim()
            // 分成几行写的认不出在哪里结束，宁可停下，也不能悄悄漏掉这把锁
            require(value.isNotEmpty() && value.count { it == '{' } == value.count { it == '}' }) { "@Synchronized needs a one-line or block body: $line" }
            pending = false
            return "${code.substring(0, body)}= synchronized(this) { $value }"
        }
        if (depth > 0 || !code.endsWith("{")) return line
        pending = false
        val head = code.dropLast(1).trimEnd()
        return head + (if (head.endsWith(")")) ": Unit" else "") + " = synchronized(this) {"
    }
}

/** 默认引入的 JDK 替身接在 package 后面而不是另起一行, 报错的行号仍与原文件一致 */
fun Sync.useAppleNames() {
    // 改写规则写在代码里，Gradle 看不到，规则变了也要重新生成
    inputs.file(project.rootProject.file("buildSrc/src/main/kotlin/SharedSources.kt"))
    filter(SynchronizedFunctions())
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
