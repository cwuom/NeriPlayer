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
    // 苹果平台上 IO 不在 Dispatchers 里，和这边的替身同名，写明用哪一个
    "import kotlinx.coroutines.*" to "import kotlinx.coroutines.*; import kotlinx.coroutines.IO",
    "Clock::systemDefaultZone" to "{ Clock.systemDefaultZone() }",
    "\\\\p{IsHan}" to HAN,
    "\\p{IsHan}" to HAN
)

private val synchronizedMark = Regex("@(?:[gs]et:)?Synchronized\\b ?")

/** 苹果平台的对象没有自带的锁，把 `@Synchronized` 函数的函数体整个包进 `synchronized`，行数不变。认不出的写法直接停下，不能悄悄漏掉一把锁 */
private class SynchronizedFunctions : (String) -> String {
    private var pending = false
    private var inHead = false
    private var depth = 0

    /** 分几行写的表达式还差几个右括号，不在里面时为空 */
    private var open: Int? = null

    override fun invoke(line: String): String {
        open?.let { return expression(line, it) }
        val text = line.trimStart()
        val isComment = text.startsWith("/") || text.startsWith("*")
        // 所有文件共用这一个对象，上一个文件里没认完的不能带到下一个
        require(!pending || !line.startsWith("package ")) { "@Synchronized without a function" }
        if (isComment || synchronizedMark !in line) return if (pending && !isComment) lock(line) else line
        require(!pending && "@Synchronized" in line) { "unknown use of @Synchronized: $line" }
        pending = true
        inHead = false
        depth = 0
        return line.replaceFirst(synchronizedMark, "").let { if (it.isBlank()) "" else lock(it) }
    }

    private fun lock(line: String): String {
        val code = line.trimEnd()
        if (!inHead) {
            inHead = Regex("\\bfun ").containsMatchIn(code)
            // 函数前面可能还有别的注解
            require(inHead || code.isEmpty() || code.trimStart().startsWith("@")) { "@Synchronized is only known on functions: $line" }
            if (!inHead) return line
        }
        // 参数的默认值也有等号，括号里的不算
        val body = code.indices.firstOrNull { place ->
            if (code[place] == '(') depth++ else if (code[place] == ')') depth--
            depth == 0 && (code[place] == '{' || code[place] == '=' && place > 0 && code[place - 1] == ' ')
        } ?: return line
        pending = false
        val isBlock = code[body] == '{'
        val head = code.substring(0, body).trimEnd()
        val start = head + (if (isBlock && head.endsWith(")")) ": Unit" else "") + " = synchronized(this) {"
        val rest = code.substring(body + 1).trim()
        if (isBlock && rest.isEmpty()) return start
        require(rest.isNotEmpty()) { "@Synchronized needs a body that starts on the same line: $line" }
        if (!isBlock) return "$start " + expression(rest, 0)
        require(rest.count { it == '{' } + 1 == rest.count { it == '}' }) { "@Synchronized needs a one-line or block body: $line" }
        return "$start $rest"
    }

    /** 括号都收齐的那一行就是最后一行。下一行还接着写的话会编译不过，不会悄悄少锁一段 */
    private fun expression(line: String, before: Int): String {
        val left = before + line.count { it in "({" } - line.count { it in ")}" }
        open = left.takeIf { it > 0 }
        return if (left > 0) line else "${line.trimEnd()} }"
    }
}

/** 只有别的 Kotlin 代码才用的共用代码。交给 Swift 的话，它们用到的网络和 JSON 替身也会一起写进头文件 */
private val hiddenPackages = Regex("moe\\.ouom\\.neriplayer\\.(?:platform\\.subsonic\\..+|data\\.local\\.playlist(?:\\.favorites|\\.system)?|data\\.roaming)")
private val publicDeclaration = Regex("^(?:(?:data|enum|sealed|abstract|open|suspend|inline) )*(?:class|interface|object|fun|val) ")

/** 注解接在声明前面, 行数不变 */
private class HiddenFromSwift : (String) -> String {
    private var hides = false

    override fun invoke(line: String): String {
        if (line.startsWith("package ")) hides = hiddenPackages.matches(line.removePrefix("package ").trim())
        return if (hides && publicDeclaration.containsMatchIn(line)) "@OptIn(kotlin.experimental.ExperimentalObjCRefinement::class) @kotlin.native.HiddenFromObjC $line" else line
    }
}

/** 默认引入的 JDK 替身接在 package 后面而不是另起一行, 报错的行号仍与原文件一致 */
fun Sync.useAppleNames() {
    // 改写规则写在代码里，Gradle 看不到，规则变了也要重新生成
    inputs.file(project.rootProject.file("buildSrc/src/main/kotlin/SharedSources.kt"))
    filter(SynchronizedFunctions())
    filter(HiddenFromSwift())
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
            // 系统的网络库会自己补请求头，正文也要攒一阵才给。换一种解析方式，请求就改走自己的套接字，和 OkHttp 一样
            .replace("OkHttpClient.Builder().readTimeout(", "OkHttpClient.Builder().dns { okhttp3.Dns.SYSTEM.lookup(it) }.readTimeout(")
    }
}
