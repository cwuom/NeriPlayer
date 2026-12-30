package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.activity.afterNowPlayingStyle
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingStyle
import moe.ouom.neriplayer.data.settings.SettingsRepository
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
            if (open) seen += rememberVinylPlayer(settings, null) != null
        }
        openOnceKnown(NowPlayingStyle.VINYL)
        assertEquals(true, seen.first())

        rule.runOnIdle { open = false }
        choose(NowPlayingStyle.COVER)
        seen.clear()
        openOnceKnown(NowPlayingStyle.COVER)
        assertEquals(false, seen.first())
    }

    /** 应用在后台被系统关掉，再打开时播放页还展开着。这时没有哪一处提前收到过设置 */
    @Test
    fun aPlayerLeftOpenComesBackInTheChosenStyleAfterTheAppWasClosed() {
        choose(NowPlayingStyle.COVER)
        runBlocking { readNowPlayingStyle(settings) }
        assertEquals("a new process starts with the cover", NowPlayingStyle.COVER, shownStyle)
        choose(NowPlayingStyle.VINYL)

        val disclaimerAccepted = flowOf(true).afterNowPlayingStyle(settings)
        rule.setContent {
            val accepted by disclaimerAccepted.collectAsState(initial = null)
            if (accepted != null) seen += rememberVinylPlayer(settings, null) != null
        }
        rule.waitUntil(timeoutMillis = 10_000L) { seen.isNotEmpty() }
        assertEquals("the very first frame", true, seen.first())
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
