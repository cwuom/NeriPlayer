import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

// 与安卓共用的源码只登记路径, 不复制进仓库, 两端永远编译同一份实现
val repositoryRoot = rootProject.layout.projectDirectory.dir("..")
val sharedSourceList = layout.projectDirectory.file("shared-sources.txt")
val syncSharedSources = tasks.register<Sync>("syncSharedSources") {
    val patterns = providers.fileContents(sharedSourceList).asText.map { text ->
        text.lineSequence().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
    }
    inputs.file(sharedSourceList)
    from(repositoryRoot) { include(patterns.get()) }
    into(layout.buildDirectory.dir("shared-sources"))
    eachFile { path = path.substringAfter("/java/").substringAfter("/kotlin/") }
    includeEmptyDirs = false
}

kotlin {
    compilerOptions {
        optIn.addAll("kotlin.time.ExperimentalTime", "kotlin.uuid.ExperimentalUuidApi", "kotlinx.serialization.ExperimentalSerializationApi")
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_21)
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "NeriCore"
            isStatic = true
            binaryOption("bundleId", "moe.ouom.neriplayer.core")
        }
    }
    // 只用来在 Mac 上直接跑苹果平台的实现和测试, 不产出框架
    macosArm64()

    sourceSets {
        commonMain {
            kotlin.srcDir(syncSharedSources)
            dependencies {
                implementation(project(":sync"))
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.11.0")
                // 自带 SQLite: 系统驱动打开数据库时要开启"加载扩展", 新系统已去掉这个功能, 会直接失败
                implementation("androidx.sqlite:sqlite-bundled:2.6.2")
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
        // 同步模块里用到 JDK 类的部分没有公共声明, 用到它的代码只能两个平台各编一遍
        listOf(jvmMain, appleMain).forEach { it { kotlin.srcDir("src/engineMain/kotlin") } }
        listOf(jvmTest, appleTest).forEach { it { kotlin.srcDir("src/engineTest/kotlin") } }
    }
}

tasks.withType<Test>().configureEach {
    testLogging { showStandardStreams = providers.environmentVariable("NERI_LIVE").isPresent }
    listOf("NERI_LIVE", "NERI_LIVE_OUT", "NERI_WEBDAV_URL", "NERI_ROOM_URL", "NERI_EXCHANGE").forEach { name -> inputs.property(name, providers.environmentVariable(name).orElse("")) }
}

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    listOf("NERI_WEBDAV_URL", "NERI_ROOM_URL", "NERI_EXCHANGE").forEach { name ->
        val value = providers.environmentVariable(name).orElse("")
        inputs.property(name, value)
        environment(name, value.get())
    }
}
