plugins {
    id("build-logic.android.feature-library")
    id("build-logic.android.module-quality")
    id("build-logic.android.mutation-testing")
}

android {
    namespace = "moe.ouom.neriplayer.core.download"
}

mutationTesting {
    targetClasses.set(listOf("moe.ouom.neriplayer.core.download.*"))
    minimumDetected.set(62)
}

dependencies {
    api(project(":model"))
    implementation(project(":common"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.documentfile)
    api(libs.kotlinx.coroutines.android)
    api(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.mockito.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
