package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingStyle
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.screen.nowplaying.PlayerManagerNowPlayingPlaybackSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class VinylStyleTest {
    @get:Rule
    val rule = createComposeRule()

    private val settings = SettingsRepository(ApplicationProvider.getApplicationContext())
    private var open by mutableStateOf(false)
    private val seen = mutableListOf<Boolean>()

    private fun choose(style: NowPlayingStyle) = runBlocking { settings.setNowPlayingStyle(style) }

    /** 封面在第一帧就要知道飞去哪里，不能先按另一种样式画一遍 */
    @Test
    fun theFirstFrameOfThePlayerAlreadyHasTheChosenStyle() {
        choose(NowPlayingStyle.VINYL)
        rule.setContent {
            FollowNowPlayingStyle(settings)
            if (open) seen += rememberVinylPlayer(settings, PlayerManagerNowPlayingPlaybackSource, true, null) != null
        }
        openOnceKnown(NowPlayingStyle.VINYL)
        assertEquals(true, seen.first())

        rule.runOnIdle { open = false }
        choose(NowPlayingStyle.COVER)
        seen.clear()
        openOnceKnown(NowPlayingStyle.COVER)
        assertEquals(false, seen.first())
    }

    /** 设置在别的线程上读出来，常驻的那一处收到了才打开。只看它收到没有，播放页自己第一帧画成什么样留给断言 */
    private fun openOnceKnown(style: NowPlayingStyle) {
        rule.waitUntil(timeoutMillis = 10_000L) { shownStyle == style }
        rule.runOnIdle { open = true }
        rule.waitForIdle()
    }

    @After
    fun backToTheCover() {
        choose(NowPlayingStyle.COVER)
        rule.waitForIdle()
    }
}
