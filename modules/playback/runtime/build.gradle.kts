plugins {
    id("build-logic.android.feature-library")
    id("build-logic.android.module-quality")
}

android {
    namespace = "moe.ouom.neriplayer.feature.player"
    defaultConfig.consumerProguardFiles("consumer-rules.pro")
    testOptions.unitTests.isIncludeAndroidResources = true
}

tasks.withType<Test>().configureEach {
    // Android 16 sandbox classes require Java 21; production bytecode still targets Java 17.
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(21))
    })
    // Android 16 tests access the JDK file descriptor bridge during shared memory setup.
    jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED")
}

dependencies {
    testImplementation(testFixtures(project(":common")))
    implementation(project(":common"))
    implementation(project(":native"))
    implementation(project(":lyrics"))
    implementation(project(":network"))
    implementation(project(":playback:logic"))
    implementation(project(":platform"))
    implementation(project(":database"))
    implementation(project(":listentogether"))
    implementation(project(":ltwlan"))
    implementation(project(":model"))
    implementation(project(":local"))
    implementation(project(":sync"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.media)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.room.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.gson)
    implementation(libs.coil.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.icons)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.work.runtime.ktx)

    // 人声分离只用到 ExecuTorch 的 Java 接口，原生运行库在用户启用功能时再下载，不随安装包分发
    implementation(libs.executorch.android)
    implementation(libs.soloader.nativeloader)

    // HyperOS Focus notifications and privileged UID network control.
    implementation(libs.focus.api)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.hidden.api.bypass)
    compileOnly(project(":hidden-api"))

    // 解码器的 native 库由应用打包, 库模块只使用编译接口
    compileOnly(files(rootProject.file("app/libs/lib-decoder-ffmpeg-media3-1.11.2-ffmpeg-6.0-api28-common-release.aar")))
    testImplementation(files(rootProject.file("app/libs/lib-decoder-ffmpeg-media3-1.11.2-ffmpeg-6.0-api28-common-release.aar")))
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(files(rootProject.file("app/libs/lib-decoder-ffmpeg-media3-1.11.2-ffmpeg-6.0-api28-common-release.aar")))
}
