@file:Suppress("UnstableApiUsage")

import com.android.build.api.dsl.ApplicationBuildType
import com.android.build.api.dsl.ApkSigningConfig
import com.android.build.api.variant.FilterConfiguration
import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import java.util.UUID

plugins {
    id("build-logic.android.application")
    id("build-logic.android.compose")
    alias(libs.plugins.kotlin.serialization)
    id("kotlin-parcelize")
    id("build-logic.coverage")
    alias(libs.plugins.androidx.baselineprofile)
}

val ownedLibraryPaths = rootProject.file("gradle/owned-modules.txt")
    .readLines().filter { it.isNotBlank() }
val libraryCoverageClasses = configurations.create("libraryCoverageClasses") {
    isCanBeConsumed = false
    isTransitive = false
}
val libraryCoverageExecution = configurations.create("libraryCoverageExecution") {
    isCanBeConsumed = false
    isTransitive = false
}
val coverageSources = tasks.register<Sync>("collectCoverageSources") {
    (listOf(project.path) + ownedLibraryPaths).forEach { module ->
        listOf("java", "kotlin").forEach { language ->
            from(project(module).layout.projectDirectory.dir("src/main/$language"))
        }
    }
    into(layout.buildDirectory.dir("reports/crap/sources"))
    duplicatesStrategy = DuplicatesStrategy.FAIL
}

val isGithubPullRequest = providers.environmentVariable("GITHUB_EVENT_NAME").orNull == "pull_request"
val isIdeBuild = listOf("android.injected.invoked.from.ide", "idea.active").any { propertyName ->
    (project.findProperty(propertyName) as String?)?.toBoolean() == true ||
        providers.systemProperty(propertyName).orNull?.toBoolean() == true
}
val allowUnsignedRelease =
    (project.findProperty("allowUnsignedRelease") as String?)?.toBoolean() == true ||
        isGithubPullRequest ||
        isIdeBuild
val releaseKeystorePath = project.findProperty("KEYSTORE_FILE") as String? ?: "neri.jks"
val releaseKeystoreFile = project.file(releaseKeystorePath)
val releaseStorePassword = project.findProperty("KEYSTORE_PASSWORD") as String?
val releaseKeyAlias = project.findProperty("KEY_ALIAS") as String? ?: "key0"
val releaseKeyPassword = project.findProperty("KEY_PASSWORD") as String?
val releaseSigningReady = releaseKeystoreFile.exists() &&
    !releaseStorePassword.isNullOrBlank() &&
    releaseKeyAlias.isNotBlank() &&
    !releaseKeyPassword.isNullOrBlank()

// Baseline Profile 插件派生的 release 变体只用于本地采集和基准测试，不进发布产物
val baselineProfileBuildTypes = listOf("nonMinifiedRelease", "benchmarkRelease")

// 性能测量包与正式版共存：独立包名、debug 签名，不覆盖正式版的数据
fun ApplicationBuildType.useBenchmarkIdentity(debugSigning: ApkSigningConfig) {
    applicationIdSuffix = ".benchmark"
    signingConfig = debugSigning
    val inviteScheme = "neriplayer-benchmark"
    manifestPlaceholders["listenTogetherInviteScheme"] = inviteScheme
    buildConfigField("String", "LISTEN_TOGETHER_INVITE_SCHEME", "\"$inviteScheme\"")
}

android {
    namespace = "moe.ouom.neriplayer"
    // 原生车机系统自带的类库，用来知道车有没有在动。不会打进安装包，别的设备上没有
    useLibrary("android.car")
    val suppliedBuildUuid = providers.gradleProperty("buildUuid")
        .orElse(providers.environmentVariable("NERI_BUILD_UUID")).orNull
    val buildUUID = suppliedBuildUuid?.let { value ->
        val normalized = value.trim()
        require(normalized.matches(Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"))) {
            "buildUuid must be a complete UUID"
        }
        UUID.fromString(normalized)
    } ?: UUID.randomUUID()
    val suppliedBuildTimestamp = providers.gradleProperty("buildTimestamp").orNull
    val buildTimestamp = suppliedBuildTimestamp?.let { value ->
        value.toLongOrNull()?.takeIf { it > 0L }
            ?: throw GradleException("buildTimestamp must be positive epoch milliseconds")
    } ?: System.currentTimeMillis()
    // CI 和发布会指定编号，这里只管自己在电脑上编译的调试包
    val localIdentity = Common.localIdentity().takeIf {
        suppliedBuildUuid == null && suppliedBuildTimestamp == null && !project.hasProperty("buildVersionTimestamp")
    }
    val buildAllReleaseAbis = (project.findProperty("buildAllReleaseAbis") as String?)?.toBoolean() == true
    val defaultReleaseAbiFilters = listOf("arm64-v8a")
    val allReleaseAbiFilters = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

    signingConfigs {
        create("release") {
            if (releaseSigningReady) {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword.orEmpty()
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword.orEmpty()
            }
        }
    }

    println(" __  __                     ____    ___                                     \n" +
            "/\\ \\/\\ \\                 __/\\  _`\\ /\\_ \\                                    \n" +
            "\\ \\ `\\\\ \\     __   _ __ /\\_\\ \\ \\L\\ \\//\\ \\      __     __  __     __   _ __  \n" +
            " \\ \\ , ` \\  /'__`\\/\\`'__\\/\\ \\ \\ ,__/ \\ \\ \\   /'__`\\  /\\ \\/\\ \\  /'__`\\/\\`'__\\\n" +
            "  \\ \\ \\`\\ \\/\\  __/\\ \\ \\/ \\ \\ \\ \\ \\/   \\_\\ \\_/\\ \\L\\.\\_\\ \\ \\_\\ \\/\\  __/\\ \\ \\/ \n" +
            "   \\ \\_\\ \\_\\ \\____\\\\ \\_\\  \\ \\_\\ \\_\\   /\\____\\ \\__/.\\_\\\\/`____ \\ \\____\\\\ \\_\\ \n" +
            "    \\/_/\\/_/\\/____/ \\/_/   \\/_/\\/_/   \\/____/\\/__/\\/_/ `/___/> \\/____/ \\/_/ \n" +
            "                                                          /\\___/            \n" +
            "                                                          \\/__/             ")
    println("buildUUID: $buildUUID" + localIdentity?.let { ", debug: ${it.uuid}" }.orEmpty())

    defaultConfig {
        applicationId = "moe.ouom.neriplayer"
        val inviteScheme = "neriplayer"
        manifestPlaceholders["listenTogetherInviteScheme"] = inviteScheme
        buildConfigField("String", "LISTEN_TOGETHER_INVITE_SCHEME", "\"$inviteScheme\"")

        buildConfigField("String", "BUILD_UUID", "\"${buildUUID}\"")
        buildConfigField("String", "TAG", "\"[NeriPlayer]\"")
        buildConfigField("long", "BUILD_TIMESTAMP", "${buildTimestamp}L")


        testInstrumentationRunner = "moe.ouom.neriplayer.testing.NeriPlayerInstrumentationTestRunner"
    }

    buildTypes {
        val releaseSigningConfig = signingConfigs.getByName("release")

        debug {
            applicationIdSuffix = ".debug"
            val inviteScheme = "neriplayer-debug"
            manifestPlaceholders["listenTogetherInviteScheme"] = inviteScheme
            buildConfigField("String", "LISTEN_TOGETHER_INVITE_SCHEME", "\"$inviteScheme\"")
            enableUnitTestCoverage = true
            localIdentity?.let { identity ->
                buildConfigField("String", "BUILD_UUID", "\"${identity.uuid}\"")
                buildConfigField("long", "BUILD_TIMESTAMP", "${identity.timestamp}L")
                androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
                    variant.outputs.forEach { it.versionName.set(identity.versionName) }
                }
            }
        }

        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (!buildAllReleaseAbis) {
                ndk {
                    // Regular release stays lean; manual release can opt into all ABI splits.
                    abiFilters += defaultReleaseAbiFilters
                }
            }
            if (releaseSigningReady) {
                signingConfig = releaseSigningConfig
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }

        if (providers.gradleProperty("enablePerformanceBenchmark").orNull == "true") {
            create("benchmark") {
                initWith(getByName("release"))
                matchingFallbacks += "release"
                useBenchmarkIdentity(signingConfigs.getByName("debug"))
            }
        }
    }
    // NewPipeExtractor 会调用 Android 13 才有的编解码方法，旧系统靠脱糖库补上，否则免登录解析必定失败
    compileOptions.isCoreLibraryDesugaringEnabled = true

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric 渲染 Compose 与读取资源需要合并后的应用资源
        unitTests.isIncludeAndroidResources = true
    }

    sourceSets {
        getByName("androidTest") {
            assets.directories.add(project(":database").layout.projectDirectory.dir("schemas").asFile.path)
        }
    }

    packaging {
        dex {
            // minSdk 28 后 AGP 默认会把 dex 直接存储，恢复 legacy packaging 可显著降低 APK 体积
            useLegacyPackaging = true
        }
        jniLibs {
            // 压缩 APK 内的 native so，优先降低 release 下载体积
            useLegacyPackaging = true
            // 人声分离的推理运行库在用户启用功能时才下载，安装包里只保留它的 Java 接口
            excludes += setOf("**/libexecutorch.so", "**/libfbjni.so", "**/libc++_shared.so")
        }
        resources {
            // Compose instrumentation 依赖 kotlinx.coroutines 的 ServiceLoader，
            // androidTest APK 需要合并同名 service 文件，避免只保留单个实现
            merges += "META-INF/services/*"
            excludes += setOf(
                "META-INF/*.version",
                "META-INF/**/LICENSE*",
                "META-INF/**/NOTICE*",
                "google/protobuf/*.proto",
                "org/mozilla/javascript/resources/Messages_*.properties",
                "DebugProbesKt.bin"
            )
        }
    }

    splits {
        abi {
            isEnable = buildAllReleaseAbis
            reset()
            include(*allReleaseAbiFilters.toTypedArray())
            isUniversalApk = false
        }
    }

    bundle {
        language {
            enableSplit = false
        }
    }

}

gradle.taskGraph.whenReady {
    val releasePackagingRequested = allTasks.any { task ->
        task.project == project && (
            task.name == "assemble" ||
                task.name == "bundle" ||
                task.name.contains("Release", ignoreCase = false) &&
                baselineProfileBuildTypes.none { task.name.contains(it, ignoreCase = true) } &&
                listOf("assemble", "bundle", "package", "sign").any(task.name::startsWith)
            )
    }
    if (releasePackagingRequested && !allowUnsignedRelease && !releaseSigningReady) {
        val missingSigningParts = buildList {
            if (!releaseKeystoreFile.exists()) add("KEYSTORE_FILE=$releaseKeystorePath")
            if (releaseStorePassword.isNullOrBlank()) add("KEYSTORE_PASSWORD")
            if (releaseKeyAlias.isBlank()) add("KEY_ALIAS")
            if (releaseKeyPassword.isNullOrBlank()) add("KEY_PASSWORD")
        }.joinToString()

        throw GradleException(
            "Release signing material is required. Missing: $missingSigningParts. " +
                "Pass -PKEYSTORE_FILE, -PKEYSTORE_PASSWORD, -PKEY_ALIAS and -PKEY_PASSWORD " +
                "or use -PallowUnsignedRelease=true for PR validation builds."
        )
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    exclude("**/com/mocharealm/accompanist/lyrics/ui/utils/String.kt")
    if (name.endsWith("AndroidTestKotlin") || name.endsWith("UnitTestKotlin")) {
        // 应用集成测试继续验证下载内部恢复状态，业务编译仍遵守模块可见性
        val compileClasspathName = name.removePrefix("compile").removeSuffix("Kotlin")
            .replaceFirstChar(Char::lowercaseChar) + "CompileClasspath"
        val downloadIntegrationClasses = providers.provider {
            configurations.getByName(compileClasspathName).incoming.artifactView {
                attributes.attribute(
                    org.gradle.api.artifacts.type.ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE,
                    "android-classes-jar"
                )
                componentFilter { component ->
                    component is org.gradle.api.artifacts.component.ProjectComponentIdentifier &&
                        component.projectPath == ":download:runtime"
                }
            }.files
        }
        friendPaths.from(downloadIntegrationClasses)
        dependsOn(downloadIntegrationClasses)
    }
}

tasks.withType<Test>().configureEach {
    // Android 16 的 Robolectric 沙箱需要通过 JDK 文件描述符接口创建共享内存
    jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED")
    // Robolectric 用沙箱类加载器加载被测类，这些类没有代码源位置，需要显式纳入覆盖率
    extensions.configure<JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
    maxHeapSize = "3g"
    if (name == "testDebugUnitTest") {
        // 测试画出来的页面图片，声明后从缓存恢复时也会一起回来
        val pagePictures = layout.buildDirectory.dir("outputs/page-pictures")
        outputs.dir(pagePictures)
        // Gradle 不会清这里，页面改名或删掉后旧图片会一直留着
        doFirst { pagePictures.get().asFile.deleteRecursively() }
    }
    // Android 单元测试中的 Context 可能没有真实文件目录，临时文件统一放到任务临时目录
    systemProperty("java.io.tmpdir", temporaryDir.absolutePath)
    systemProperty(
        "runNeteaseSmoke",
        System.getProperty("runNeteaseSmoke") ?: "false"
    )
    systemProperty(
        "runYouTubePlaybackSmoke",
        System.getProperty("runYouTubePlaybackSmoke") ?: "false"
    )
    systemProperty(
        "youtubeSmokeVideoId",
        System.getProperty("youtubeSmokeVideoId") ?: ""
    )
    systemProperty(
        "youtubeSmokeForceRefresh",
        System.getProperty("youtubeSmokeForceRefresh") ?: "false"
    )
    systemProperty(
        "youtubeSmokeCookieFile",
        System.getProperty("youtubeSmokeCookieFile") ?: ""
    )
}

abstract class ProjectCoverageReport : JacocoReport() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val projectJars: ListProperty<RegularFile>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val projectDirectories: ListProperty<Directory>
}

abstract class DomainDependencyCheck : Exec() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val projectJars: ListProperty<RegularFile>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val projectDirectories: ListProperty<Directory>
}

val verifyDomainDependencies = tasks.register<DomainDependencyCheck>("verifyDomainDependencies") {
    group = "verification"
    description = "Check compiled app and library rules against explicit domain dependencies."
    dependsOn(libraryCoverageClasses)
    inputs.files(libraryCoverageClasses)
    workingDir(rootProject.projectDir)
    inputs.files(rootProject.file("tools_pub/quality/domain_dependencies.py"),
        rootProject.file("tools_pub/quality/quality_config.py"))
    inputs.dir(rootProject.file("config/quality/domain-dependencies"))
    doFirst {
        val executableSuffix = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
        val jdkBin = File(System.getProperty("java.home"), "bin")
        val artifacts = projectJars.get().map { it.asFile } + projectDirectories.get().map { it.asFile } +
            libraryCoverageClasses.files
        commandLine(listOf(
            "python3", "-B", "tools_pub/quality/domain_dependencies.py",
            "--config", rootProject.file("config/quality/domain-dependencies").absolutePath,
            "--jdeps", File(jdkBin, "jdeps$executableSuffix").absolutePath,
            "--javap", File(jdkBin, "javap$executableSuffix").absolutePath,
            "--output", layout.buildDirectory.file("reports/domain-dependencies/report.json").get().asFile.absolutePath
        ) + artifacts.flatMap { listOf("--input", it.absolutePath) })
    }
}

val crapExecutionData = providers.provider {
    tasks.named<Test>("testDebugUnitTest").get()
        .extensions.getByType<JacocoTaskExtension>().destinationFile
        ?: throw GradleException("Debug JVM coverage destination is missing")
}

val verifyCrapExecutionData = tasks.register<VerifyCoverageExecutionData>("verifyCrapExecutionData") {
    dependsOn("testDebugUnitTest", libraryCoverageExecution)
    executionData.from(crapExecutionData, libraryCoverageExecution)
}

val crapCoverageReport = tasks.register<ProjectCoverageReport>("crapCoverageReport") {
    group = "verification"
    description = "Collect coverage for app and owned library Kotlin and Java classes."
    dependsOn(verifyCrapExecutionData, coverageSources, libraryCoverageExecution)
    executionData.setFrom(crapExecutionData)
    executionData.from(libraryCoverageExecution)
    classDirectories.from(projectJars, projectDirectories)
    classDirectories.from(libraryCoverageClasses)
    sourceDirectories.from(coverageSources)
    reports {
        xml.required.set(true)
        xml.outputLocation.set(layout.buildDirectory.file("reports/crap/coverage.xml"))
        html.required.set(true)
        html.outputLocation.set(layout.buildDirectory.dir("reports/crap/coverage"))
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
        .use(verifyDomainDependencies)
        .toGet(
            ScopedArtifact.CLASSES,
            DomainDependencyCheck::projectJars,
            DomainDependencyCheck::projectDirectories
        )
    variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
        .use(crapCoverageReport)
        .toGet(
            ScopedArtifact.CLASSES,
            ProjectCoverageReport::projectJars,
            ProjectCoverageReport::projectDirectories
        )
}

val crapToolTests = tasks.register<Exec>("crapToolTests") {
    group = "verification"
    workingDir(rootProject.projectDir)
    commandLine("python3", "-B", "-m", "unittest", "discover", "-s", "tools_pub/quality", "-p", "test_*.py")
}

verifyDomainDependencies.configure { dependsOn(crapToolTests) }

val crapReport = tasks.register<Exec>("crapReport") {
    group = "verification"
    description = "List all owned app/library method scores and every CRAP score greater than 8."
    dependsOn(crapCoverageReport, crapToolTests)
    workingDir(rootProject.projectDir)
    commandLine(
        "python3", "-B", "tools_pub/quality/crap_report.py",
        "--xml", layout.buildDirectory.file("reports/crap/coverage.xml").get().asFile,
        "--source-root", coverageSources.get().destinationDir,
        "--scope", rootProject.file("config/quality/crap-scope"),
        "--output", layout.buildDirectory.dir("reports/crap").get().asFile,
        "--report-only"
    )
}

val verifyCrap = tasks.register<Exec>("verifyCrap") {
    group = "verification"
    description = "Fail if any method in the refactored source scope has CRAP greater than 9."
    dependsOn(crapReport)
    workingDir(rootProject.projectDir)
    commandLine(crapReport.get().commandLine.dropLast(1))
}

tasks.named("check") {
    dependsOn(verifyCrap, verifyDomainDependencies)
}

baselineProfile {
    // 用启动 profile 重排 dex，首屏需要的类集中在主 dex 前部
    dexLayoutOptimization = true
}

androidComponents {
    finalizeDsl { extension ->
        val debugSigning = extension.signingConfigs.getByName("debug")
        baselineProfileBuildTypes.forEach { name ->
            extension.buildTypes.getByName(name).useBenchmarkIdentity(debugSigning)
        }
    }
    onVariants(selector().all()) { variant ->
        if (variant.buildType !in baselineProfileBuildTypes) return@onVariants
        // 复用 benchmark 源集：profileable、独立快捷方式包名和首启 fixture
        variant.sources.manifests.addStaticManifestFile("src/benchmark/AndroidManifest.xml")
        variant.sources.res?.addStaticSourceDirectory("src/benchmark/res")
        variant.sources.kotlin?.addStaticSourceDirectory("src/benchmark/java")
    }
    onVariants(selector().all()) { variant ->
        if (variant.buildType == "debug") return@onVariants

        variant.outputs.forEach { output ->
            val abiSuffix = output.filters
                .find { it.filterType == FilterConfiguration.FilterType.ABI }
                ?.identifier
                ?.let { "-$it" }
                ?: ""
            output.outputFileName.set(
                output.versionName.orElse("dev").map { versionName ->
                    "NeriPlayer-${versionName}${abiSuffix}.apk"
                }
            )
        }
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs.nio)
    testImplementation(testFixtures(project(":common")))
    ownedLibraryPaths.forEach { module ->
        implementation(project(module))
        // 纯 native 库由 CTest 验证，不提供 JVM 覆盖率产物
        if (module != ":native") {
            add(libraryCoverageClasses.name, project(mapOf("path" to module, "configuration" to "coverageClassesElements")))
            add(libraryCoverageExecution.name, project(mapOf("path" to module, "configuration" to "coverageExecutionElements")))
        }
    }
    implementation(project(":ksp-annotations"))
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.window)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.androidx.foundation.layout)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
    implementation(libs.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.navigationevent.compose)
    implementation(libs.compose.icons)
    implementation(libs.androidx.foundation)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.mockito.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.kotlinx.coroutines.android)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(testFixtures(project(":local")))
    implementation(libs.androidx.animation)
    implementation(libs.accompanist.navigation.animation)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)

    implementation(libs.okhttp)
    implementation(libs.zxing.core)

    implementation(project(":accompanist-lyrics-core"))
    implementation(project(":accompanist-lyrics-ui"))

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.serialization.protobuf)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)

    // Media3
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.datasource.okhttp)

    // 拖拽排序
    implementation(libs.reorderable)
    implementation(libs.sh.calvin.reorderable)
    implementation(libs.gson)
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.strikethrough)

    implementation(libs.androidx.media)

    implementation(libs.androidx.ui.graphics)

    implementation(libs.material.kolor)

    implementation(files("libs/lib-decoder-ffmpeg-media3-1.8.0-ffmpeg-6.0-api28-common-release.aar"))

    // Security - 加密存储
    implementation(libs.androidx.security.crypto)
    implementation(libs.taglib)

    // WorkManager - 后台同步
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.androidx.webkit)

    // 取主题色
    implementation(libs.androidx.palette.ktx)

}
