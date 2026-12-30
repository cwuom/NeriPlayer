import org.gradle.api.tasks.testing.Test

plugins {
    id("build-logic.android.feature-library")
    alias(libs.plugins.kotlin.serialization)
    id("kotlin-parcelize")
}

android {
    defaultConfig.consumerProguardFiles("consumer-rules.pro")
    namespace = "moe.ouom.neriplayer.data.model"
}

// 音效参数的下标和同步字段的编号以共用仓库为准，测试逐项核对
tasks.withType<Test>().configureEach {
    mapOf("neri.core.dsp" to neriCore("native/dsp"), "neri.core.protocol" to neriCore("protocol")).forEach { (property, directory) ->
        inputs.dir(directory).withPathSensitivity(PathSensitivity.RELATIVE)
        systemProperty(property, directory.asFile.absolutePath)
    }
}

dependencies {
    compileOnly(libs.androidx.annotation)
    implementation(libs.kotlinx.serialization.protobuf)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.gson)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.mockito.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
