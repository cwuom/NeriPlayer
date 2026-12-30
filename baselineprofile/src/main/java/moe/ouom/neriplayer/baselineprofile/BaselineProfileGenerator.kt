package moe.ouom.neriplayer.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 生成 app/src/release/generated/baselineProfiles 下的 baseline / startup profile：
 * ./gradlew :app:generateBaselineProfile
 * 需要已连接 API 33+ 的模拟器或设备（更低版本需 root），播客那一段还要能上网。
 * 播放页、选歌托盘这类主路径改名或搬家以后要重新生成，旧的规则对不上新的类，用户第一次打开时就会先解释执行。
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    /** 只有冷启动到首屏的路径进入 startup profile，R8 按它重排 dex。 */
    @Test
    fun startup() {
        clearTargetAppData()
        rule.collect(
            packageName = targetPackage,
            includeInStartupProfile = true
        ) {
            // 首次安装后先看到引导页；fixture 广播会拉起进程，杀掉后才是冷启动
            killProcess()
            setOnboardingCompleted(false)
            killProcess()
            pressHome()
            startActivityAndWait()
            waitForOnboarding()

            // 老用户的常规冷启动直接进主界面
            killProcess()
            setOnboardingCompleted(true)
            killProcess()
            pressHome()
            startActivityAndWait()
            waitForMainScreen()
        }
    }

    /** 首屏之后的切页、滚动和设置页只进 baseline profile，避免撑大启动 dex。 */
    @Test
    fun mainTabs() {
        // 测试方法按名字哈希排序，mainTabs 在 openSong 之后跑，先清掉点歌留下的歌单和队列
        clearTargetAppData()
        rule.collect(packageName = targetPackage) {
            killProcess()
            setOnboardingCompleted(true)
            killProcess()
            pressHome()
            startActivityAndWait()
            waitForMainScreen()
            browseMainTabs()
            browseSettingsPages()
        }
    }

    /** 点歌、展开播放页（封面、取色、歌词、控件）再返回，然后在歌单里滑动和切歌，首次走这些路径不再解释执行。 */
    @Test
    fun openSong() = rule.collect(packageName = targetPackage) {
        killProcess()
        setOnboardingCompleted(true)
        preparePlaybackFixture()
        killProcess()
        pressHome()
        startActivityAndWait()
        waitForMainScreen()
        openBenchmarkPlaylist()
        repeat(OPEN_SONG_ROUNDS) { round -> playSongAndOpenNowPlaying(index = round) }
        scrollAndSkipInPlaylist()
    }

    /** 播放页里滑动封面和看歌词，再从歌单里选歌排队。两种样式画封面的代码不一样，各走一遍。 */
    @Test
    fun playerStylesAndQueue() = rule.collect(packageName = targetPackage) {
        killProcess()
        setOnboardingCompleted(true)
        preparePlaybackFixture()
        killProcess()
        pressHome()
        startActivityAndWait()
        waitForMainScreen()
        openBenchmarkPlaylist()
        setNowPlayingStyle("vinyl")
        openNowPlaying(index = 0)
        swipeCovers()
        readLyricsFromRecord()
        closeNowPlaying()
        setNowPlayingStyle("cover")
        openNowPlaying(index = 1)
        swipeCovers()
        closeNowPlaying()
        queueSelectedSongs()
    }

    /** 播客的列表和详情，要有网络。 */
    @Test
    fun podcasts() {
        clearTargetAppData()
        rule.collect(packageName = targetPackage) {
            killProcess()
            setOnboardingCompleted(true)
            useMainlandContent()
            killProcess()
            pressHome()
            startActivityAndWait()
            waitForMainScreen()
            browsePodcasts()
        }
    }

    private companion object {
        const val OPEN_SONG_ROUNDS = 3
    }
}
