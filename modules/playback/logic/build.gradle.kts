plugins {
    id("build-logic.android.feature-library")
    id("build-logic.android.module-quality")
    id("build-logic.android.mutation-testing")
}

android {
    namespace = "moe.ouom.neriplayer.playback.logic"
}

mutationTesting {
    targetClasses.set(
        listOf(
            "moe.ouom.neriplayer.core.player.policy.*",
            "moe.ouom.neriplayer.core.player.queue.*",
            "moe.ouom.neriplayer.core.player.runtime.*",
        )
    )
    minimumDetected.set(76)
}

dependencies {
    api(project(":model"))
    api(libs.kotlinx.coroutines.android)
    implementation(project(":common"))
    implementation(libs.androidx.media3.exoplayer)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
