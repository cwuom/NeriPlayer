import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

val syncSharedSources = registerSharedSources("Shared", "shared-sources.txt")
val jvmEngineSources = registerSharedSources("JvmEngine", "shared-engine-sources.txt")
val appleEngineSources = registerSharedSources("AppleEngine", "shared-engine-sources.txt") { useAppleNames() }

refreshScriptEngineBeforeLinking()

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
                implementation(project(":lan"))
                implementation(project(":mods"))
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.13.0")
                // 自带 SQLite: 系统驱动打开数据库时要开启"加载扩展", 新系统已去掉这个功能, 会直接失败
                implementation("androidx.sqlite:sqlite-bundled:2.6.2")
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
        // 苹果平台上这些类型由 :sync 里的替身提供
        jvmMain.dependencies {
            implementation("com.squareup.okhttp3:okhttp:5.5.1")
            implementation("org.json:json:20261213")
        }
        // 同步模块里用到 JDK 类的部分没有公共声明, 用到它的代码只能两个平台各编一遍
        listOf(jvmMain, appleMain).forEach { it { kotlin.srcDir("src/engineMain/kotlin") } }
        jvmMain { kotlin.srcDir(jvmEngineSources) }
        appleMain { kotlin.srcDir(appleEngineSources) }
        listOf(jvmTest, appleTest).forEach { it { kotlin.srcDir("src/engineTest/kotlin") } }
    }
}

tasks.withType<Test>().configureEach {
    testLogging {
        showStandardStreams = providers.environmentVariable("NERI_LIVE").isPresent
        // 房间的测试在等什么、等到哪一步都写在失败信息里
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    listOf("NERI_LIVE", "NERI_LIVE_OUT", "NERI_WEBDAV_URL", "NERI_ROOM_URL", "NERI_EXCHANGE", "NERI_LAN_ROOM", "NERI_LAN_AUDIO").forEach { name -> inputs.property(name, providers.environmentVariable(name).orElse("")) }
}

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    listSkippedTests()
    val modAssets = rootProject.layout.projectDirectory.dir("../np-submodule/NeriPlayer-Core/mod/assets/mod")
    inputs.dir(modAssets).withPathSensitivity(PathSensitivity.RELATIVE)
    environment("NERI_MOD_ASSETS", modAssets.asFile.path)
    val modTexts = rootProject.layout.projectDirectory.file("app/NeriPlayer/Resources/mod-texts.json")
    inputs.file(modTexts).withPathSensitivity(PathSensitivity.RELATIVE)
    environment("NERI_MOD_TEXTS", modTexts.asFile.path)
    listOf("NERI_WEBDAV_URL", "NERI_ROOM_URL", "NERI_EXCHANGE", "NERI_LAN_ROOM", "NERI_LAN_AUDIO").forEach { name ->
        val value = providers.environmentVariable(name).orElse("")
        inputs.property(name, value)
        environment(name, value.get())
    }
}
