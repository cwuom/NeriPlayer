import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

val jvmSharedSources = registerSharedSources("JvmShared", "shared-sources.txt")
val appleSharedSources = registerSharedSources("AppleShared", "shared-sources.txt") {
    useAppleNames()
    exclude("**/engine/NativeScriptEngine.kt")
}
val appleEngineSources = registerAppleEngineSources()
val appleSharedTests = registerSharedSources("AppleSharedTest", "shared-tests.txt") { useAppleTestNames() }

/** QuickJS 和 C++ 外壳直接编译安卓那一份源码, 每个苹果目标各出一个静态库 */
fun KotlinNativeTarget.scriptEngine(sdk: String, triple: String) {
    val source = rootProject.layout.projectDirectory.dir("../modules/mod/src/main/cpp")
    val output = layout.buildDirectory.dir("script-engine/$name")
    val library = tasks.register<NativeLibraryTask>("build${name.replaceFirstChar(Char::uppercase)}ScriptEngine") {
        this.sdk.set(sdk)
        this.triple.set(triple)
        cSources.from(listOf("quickjs.c", "libregexp.c", "libunicode.c", "dtoa.c").map { source.file("third_party/quickjs/$it") })
        cFlags.set(listOf("-std=gnu11", "-w", "-funsigned-char", "-DQUICKJS_NG_BUILD", "-D_GNU_SOURCE"))
        cppSources.from(source.file("script_engine.cpp"), "src/native/neri_script.cpp")
        cppFlags.set(listOf("-std=c++17", "-Wall", "-Wextra", "-Werror", "-fvisibility=hidden"))
        includes.from(source, source.dir("third_party/quickjs"), "src/native")
        headers.from(fileTree(source) { include("**/*.h") }, fileTree("src/native") { include("*.h") })
        archive.set(output.map { it.file("libneri_script.a") })
    }
    compilations.getByName("main").cinterops.create("script") {
        definitionFile.set(layout.projectDirectory.file("src/native/neri_script.def"))
        includeDirs(layout.projectDirectory.dir("src/native"))
        extraOpts("-libraryPath", output.get().asFile.path)
        tasks.named(interopProcessingTaskName) {
            dependsOn(library)
            inputs.file(library.flatMap { it.archive })
        }
    }
    compilations.getByName("test").cinterops.create("route") { definitionFile.set(layout.projectDirectory.file("src/native/route_test.def")) }
}

refreshScriptEngineBeforeLinking()

kotlin {
    compilerOptions {
        optIn.addAll("kotlin.time.ExperimentalTime", "kotlinx.serialization.ExperimentalSerializationApi")
        freeCompilerArgs.addAll("-Xexpect-actual-classes")
    }

    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_21)
    }
    iosArm64 { scriptEngine("iphoneos", "arm64-apple-ios18.0") }
    iosSimulatorArm64 { scriptEngine("iphonesimulator", "arm64-apple-ios18.0-simulator") }
    // 只用来在 Mac 上直接跑苹果平台的实现和测试
    macosArm64 { scriptEngine("macosx", "arm64-apple-macos13.0") }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":sync"))
            // 模组开的端口与局域网里的其他服务用同一套服务器
            implementation(project(":lan"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
        }
        // 用到 JDK 类型的代码不能进 commonMain, 两个平台各编译一遍
        jvmMain {
            kotlin.srcDir(jvmSharedSources)
            kotlin.srcDir("src/engineMain/kotlin")
            dependencies { implementation("com.squareup.okhttp3:okhttp:5.4.0") }
        }
        appleMain {
            kotlin.srcDir(appleSharedSources)
            kotlin.srcDir(appleEngineSources)
            kotlin.srcDir("src/appleJdk/kotlin")
            dependencies { implementation("com.squareup.okio:okio:3.18.2") }
        }
        appleTest {
            kotlin.srcDir(appleSharedTests)
            kotlin.srcDir("../sync/src/appleTest/kotlin/junit")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    val android = rootProject.layout.projectDirectory.dir("..")
    val runtimeScripts = android.dir("modules/mod/src/main/assets/mod")
    val documentation = android.dir("docs/mod")
    inputs.dir(runtimeScripts).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(documentation).withPathSensitivity(PathSensitivity.RELATIVE)
    // 有几个测试用相对路径读资料，和安卓一样从模块目录开始
    workingDir = android.dir("modules/mod").asFile.path
    environment("NERI_MOD_ASSETS", runtimeScripts.asFile.path)
    environment("NERI_MOD_DOCS", documentation.asFile.path)
    environment("NERI_TEST_FIXTURES", android.dir("modules/mod/src/test/resources").asFile.path)
}
