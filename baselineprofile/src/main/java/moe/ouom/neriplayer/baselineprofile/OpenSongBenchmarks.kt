package moe.ouom.neriplayer.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 在 2000 首的本地歌单里点歌并展开播放页，统计这段时间的帧耗时：
 * ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=moe.ouom.neriplayer.baselineprofile.OpenSongBenchmarks
 */
@RunWith(AndroidJUnit4::class)
class OpenSongBenchmarks {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun openSongCompilationNone() = benchmark(CompilationMode.None())

    @Test
    fun openSongCompilationBaselineProfiles() =
        benchmark(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun benchmark(compilationMode: CompilationMode) {
        var iteration = 0
        rule.measureRepeated(
            packageName = targetPackage,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = compilationMode,
            iterations = ITERATIONS,
            setupBlock = {
                setOnboardingCompleted(true)
                preparePlaybackFixture()
                // 每轮都从冷进程进入歌单，测到的是用户第一次点歌的成本
                killProcess()
                pressHome()
                startActivityAndWait()
                waitForMainScreen()
                openBenchmarkPlaylist()
            }
        ) {
            // 换不同封面的歌，覆盖取色和封面解码
            playSongAndOpenNowPlaying(index = iteration)
            iteration++
        }
    }

    private companion object {
        const val ITERATIONS = 8
    }
}
