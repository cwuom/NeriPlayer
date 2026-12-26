plugins {
    id("build-logic.android.feature-library")
    id("build-logic.android.module-quality")
    id("build-logic.android.mutation-testing")
}

android {
    namespace = "moe.ouom.neriplayer.lyrics"
    defaultConfig.consumerProguardFiles("consumer-rules.pro")
}

mutationTesting {
    targetClasses.set(listOf("moe.ouom.neriplayer.lyrics.*"))
    minimumDetected.set(72)
}

dependencies {
    api(project(":model"))
    implementation(project(":common"))
    implementation(project(":accompanist-lyrics-core"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.lyricon.provider)
    implementation(libs.superlyricapi)

    testImplementation(libs.junit)
    testImplementation(libs.mockito.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
