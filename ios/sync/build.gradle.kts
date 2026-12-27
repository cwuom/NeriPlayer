import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
}

// 安卓同步用到的 JDK 类在苹果平台由 src/appleJdk 提供同名实现, 归档格式和合并规则因此只有一份代码
val commonSharedSources = registerSharedSources("CommonShared", "shared-common.txt")
val jvmSharedSources = registerSharedSources("JvmShared", "shared-sources.txt")
val appleSharedSources = registerSharedSources("AppleShared", "shared-sources.txt") { useAppleNames() }
val appleEngineSources = registerAppleEngineSources()
val appleSharedTests = registerSharedSources("AppleSharedTest", "shared-tests.txt") { useAppleTestNames() }

kotlin {
    compilerOptions {
        optIn.addAll("kotlin.time.ExperimentalTime", "kotlinx.serialization.ExperimentalSerializationApi")
        // 共用的安卓源码里有 val _ = 和 @IgnorableReturnValue，打开检查后才认识这些写法
        freeCompilerArgs.addAll("-Xexpect-actual-classes", "-Xreturn-value-checker=check")
    }

    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_21)
    }
    iosArm64()
    iosSimulatorArm64()
    // 只用来在 Mac 上直接跑苹果平台的实现和测试
    macosArm64()
    targets.withType<KotlinNativeTarget>().configureEach {
        compilations.getByName("main").cinterops.create("wire") { definitionFile.set(layout.projectDirectory.file("src/native/wire.def")) }
    }

    sourceSets {
        commonMain {
            kotlin.srcDir(commonSharedSources)
            dependencies {
                // SQLite 也带着这个库，同名的替身会让苹果平台链接失败
                api("androidx.annotation:annotation:1.9.1")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.13.0")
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
    val fixtures = rootProject.layout.projectDirectory.dir("../np-submodule/NeriPlayer-Core/fixtures")
    inputs.dir(fixtures).withPathSensitivity(PathSensitivity.RELATIVE)
    environment("NERI_TEST_FIXTURES", fixtures.asFile.path)
}
