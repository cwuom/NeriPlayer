import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

// 安卓同步用到的 JDK 类在苹果平台由 src/appleJdk 提供同名实现, 归档格式和合并规则因此只有一份代码
val repositoryRoot = rootProject.layout.projectDirectory.dir("..")

fun registerSharedSources(name: String, list: String, configure: Sync.() -> Unit = {}) = tasks.register<Sync>("sync${name}Sources") {
    val listFile = layout.projectDirectory.file(list)
    val patterns = providers.fileContents(listFile).asText.get().lines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
    inputs.file(listFile)
    from(repositoryRoot) {
        include(patterns.filterNot { it.startsWith("!") })
        exclude(patterns.filter { it.startsWith("!") }.map { it.drop(1) })
    }
    into(layout.buildDirectory.dir("shared-sources/$name"))
    eachFile { path = path.substringAfter("/java/").substringAfter("/kotlin/") }
    includeEmptyDirs = false
    configure()
}

// 接在 package 后面而不是另起一行, 报错的行号仍与原文件一致
fun Sync.useAppleNames() {
    // 替换规则写在这个文件里，改了规则要重新生成
    inputs.file(project.buildFile)
    filter { line ->
        if (line.startsWith("package ")) "$line; import moe.ouom.neriplayer.kmp.jdk.*"
        // 原生编译器要求挂起函数的 @Throws 带上取消异常, 这个注解只对 Java 调用方有意义
        else if (line.trim() == "@Throws(IOException::class)") ""
        else line.replace("kotlin.io.path.createTempDirectory", "createTempDirectory").replace("javaClass.simpleName", "javaClass.simpleName.orEmpty()")
    }
}

val commonSharedSources = registerSharedSources("CommonShared", "shared-common.txt")
val jvmSharedSources = registerSharedSources("JvmShared", "shared-sources.txt")
val appleSharedSources = registerSharedSources("AppleShared", "shared-sources.txt") { useAppleNames() }
// 自己写的 JVM 风格代码同样两边各编一遍, 改源码要改 src/engineMain
val appleEngineSources = tasks.register<Sync>("syncAppleEngineSources") {
    from("src/engineMain/kotlin")
    into(layout.buildDirectory.dir("shared-sources/AppleEngine"))
    useAppleNames()
}
val appleSharedTests = registerSharedSources("AppleSharedTest", "shared-tests.txt") {
    useAppleNames()
    // 几处只有 JVM 才有的写法；苹果平台的测试名不能带逗号
    filter { line ->
        (if (line.trimStart().startsWith("fun `")) line.replace(",", "") else line).replace(Regex("@Test\\(timeout = [\\d_]+L?\\)"), "@Test")
            .replace("@Test(expected = ", "@Test @kotlin.test.Ignore @ExpectedFailure(")
            .replace("File::getName", "File::name")
            .replace("override fun getUsableSpace() = free", "override val usableSpace get() = free")
    }
}

kotlin {
    compilerOptions {
        optIn.addAll("kotlin.time.ExperimentalTime", "kotlinx.serialization.ExperimentalSerializationApi")
        freeCompilerArgs.addAll("-Xexpect-actual-classes")
    }

    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_21)
    }
    iosArm64()
    iosSimulatorArm64()
    // 只用来在 Mac 上直接跑苹果平台的实现和测试
    macosArm64()

    sourceSets {
        commonMain {
            kotlin.srcDir(commonSharedSources)
            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.11.0")
            }
        }
        // 用到 JDK 类型的代码不能进 commonMain, 两个平台各编译一遍
        jvmMain {
            kotlin.srcDir(jvmSharedSources)
            kotlin.srcDir("src/engineMain/kotlin")
            dependencies {
                implementation("com.github.luben:zstd-jni:1.5.7-20")
                implementation("com.squareup.okhttp3:okhttp:5.4.0")
                implementation("com.google.code.gson:gson:2.14.0")
                implementation("org.json:json:20250517")
            }
        }
        appleMain {
            kotlin.srcDir(appleSharedSources)
            kotlin.srcDir(appleEngineSources)
            kotlin.srcDir("src/appleJdk/kotlin")
            dependencies {
                implementation("com.squareup.okio:okio:3.18.2")
                implementation("com.squareup.zstd:zstd-kmp:0.4.0")
            }
        }
        appleTest { kotlin.srcDir(appleSharedTests) }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    environment("NERI_SYNC_FIXTURES", repositoryRoot.dir("modules/sync/src/test/resources").asFile.path)
}
