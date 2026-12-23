import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

// 局域网一起听的协议、房间和排程与安卓是同一份代码; 服务器底层在 JVM 上用安卓的原库, 在苹果平台换成 src/appleJdk 里的同名实现
val jvmSharedSources = registerSharedSources("JvmShared", "shared-sources.txt")
val appleSharedSources = registerSharedSources("AppleShared", "shared-sources.txt") {
    useAppleNames()
    useNativeCoroutineNames()
    // 原生平台没有这个注解的效果, 媒体服务器又确实会被多个线程同时用到
    val guarded = Regex("@Synchronized ((?:private )?fun [^{=]*\\))(: [^{=]+)? \\{$")
    inputs.property("guarded", guarded.pattern)
    filter { line -> line.replace(guarded) { "${it.groupValues[1]}${it.groupValues[2].ifEmpty { ": Unit" }} = synchronized(this) {" } }
}
val appleEngineSources = registerAppleEngineSources()
val appleSharedTests = registerSharedSources("AppleSharedTest", "shared-tests.txt") {
    useAppleTestNames()
    useNativeCoroutineNames()
    // 测试里的请求都发往本机, 与正式代码一样不走代理, 正文也边收边读
    filter { line -> line.replace("OkHttpClient()", "OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build()") }
    // 这两份要看服务器原样回了什么, 而系统的网络栈会替人重试
    filesMatching("**/Lan*MediaServerTest.kt") {
        val client = Regex("(NO_PROXY\\)|^ {8}})\\.build\\(\\)(?=$| })")
        filter { line -> line.replace(client, "$1.addInterceptor(moe.ouom.neriplayer.kmp.jdk.SocketTransport).build()") }
    }
}

val appleEngineTests = tasks.register<Sync>("syncAppleEngineTestSources") {
    from("src/engineTest/kotlin")
    into(layout.buildDirectory.dir("shared-sources/AppleEngineTest"))
    useAppleNames()
}

/** 整包引入协程的文件里, IO 调度器有两个同名的来源, 写明用协程库自己的 */
fun Sync.useNativeCoroutineNames() {
    filter { line -> if (line == "import kotlinx.coroutines.*") "$line; import kotlinx.coroutines.IO" else line }
}

kotlin {
    compilerOptions {
        optIn.addAll("kotlin.time.ExperimentalTime", "kotlinx.serialization.ExperimentalSerializationApi", "kotlinx.coroutines.ExperimentalCoroutinesApi")
        freeCompilerArgs.addAll("-Xexpect-actual-classes")
    }

    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_21)
    }
    iosArm64()
    iosSimulatorArm64()
    macosArm64()

    sourceSets {
        commonMain.dependencies {
            implementation(project(":sync"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
        }
        jvmMain {
            kotlin.srcDir(jvmSharedSources)
            kotlin.srcDir("src/engineMain/kotlin")
            dependencies {
                implementation("com.squareup.okhttp3:okhttp:5.4.0")
                implementation("org.java-websocket:Java-WebSocket:1.6.0")
                // 媒体服务器直接继承它，用到媒体服务器的模块也要认得
                api("org.nanohttpd:nanohttpd:2.3.1")
            }
        }
        appleMain {
            kotlin.srcDir(appleSharedSources)
            kotlin.srcDir(appleEngineSources)
            kotlin.srcDir("src/appleJdk/kotlin")
            dependencies { implementation("com.squareup.okio:okio:3.18.2") }
        }
        appleTest {
            kotlin.srcDir(appleSharedTests)
            kotlin.srcDir(appleEngineTests)
            // JUnit 断言和临时目录的同名版本, 与同步模块的测试共用
            kotlin.srcDir("../sync/src/appleTest/kotlin/junit")
        }
        jvmTest { kotlin.srcDir("src/engineTest/kotlin") }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}

// 两边互连的测试各占一个进程，用同一个目录碰头
val meetingPlaces = listOf("NERI_LAN_SERVE", "NERI_LAN_VISIT").associateWith { providers.environmentVariable(it).orElse("") }

tasks.withType<Test>().configureEach { inputs.properties(meetingPlaces) }

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    environment("NERI_TEST_FIXTURES", rootProject.layout.projectDirectory.dir("../modules/ltwlan/src/test/resources").asFile.path)
    meetingPlaces.forEach { (name, value) ->
        inputs.property(name, value)
        environment(name, value.get())
    }
}
