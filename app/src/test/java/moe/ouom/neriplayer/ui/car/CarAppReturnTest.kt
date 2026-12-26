package moe.ouom.neriplayer.ui.car

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.AppNowPlayingState
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.AppPlaybackVisual
import moe.ouom.neriplayer.ui.bigscreen.home.BigHomeModules
import moe.ouom.neriplayer.ui.bigscreen.shell.BigAppState
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingCoverAssetRefresh
import moe.ouom.neriplayer.ui.playback.visual.PlaybackVisualCoverState
import moe.ouom.neriplayer.ui.screen.tab.home.HomeUsageSnapshot
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config

/** 在队列里进驾驶模式，退出后还在队列里 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1920dp-h720dp-land-mdpi")
class CarAppReturnTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val environment = CarTestEnvironment()
    private var processName: String? = null

    @Before
    fun openTheDatabase() {
        processName = environment.application.applicationInfo.processName
        environment.application.applicationInfo.processName = Application.getProcessName()
    }

    @After
    fun restoreTheProcessName() {
        environment.application.applicationInfo.processName = processName
    }

    private fun button(label: Int) = rule.onNodeWithContentDescription(rule.activity.getString(label))

    private fun press(label: Int) {
        button(label).performClick()
        rule.waitForIdle()
    }

    @Test
    fun leavingDrivingModeGoesBackToTheQueue() {
        val nowPlaying = mock(AppNowPlayingState::class.java)
        val state = BigAppState(
            usage = HomeUsageSnapshot(emptyList(), true), modules = BigHomeModules(), nowPlaying = nowPlaying,
            playback = AppPlaybackActions(nowPlaying) { _, _ -> },
            visual = AppPlaybackVisual(
                carSong(1), null, PlaybackVisualCoverState(null, null), null, emptyList(), NowPlayingCoverAssetRefresh(0, 0), 0, mutableStateOf(null)
            ),
            offlineMode = true, lifecycleResumed = true, keepScreenOn = false
        )
        rule.setContent { CarApp(state, shortcuts = {}, dialogs = {}) }
        button(CoreCommonR.string.action_back).assertDoesNotExist()
        press(CoreCommonR.string.playlist_queue)
        button(CoreCommonR.string.action_back).assertExists()

        press(AppR.string.car_drive)
        button(CoreCommonR.string.playlist_queue).assertDoesNotExist()
        rule.onNodeWithText(rule.activity.getString(AppR.string.car_drive_leave)).performClick()
        rule.waitForIdle()
        // 再按一次队列按钮就收起来，说明开着的正是队列；开着的是歌词的话会换成队列，返回键还在
        button(CoreCommonR.string.action_back).assertExists()
        press(CoreCommonR.string.playlist_queue)
        button(CoreCommonR.string.action_back).assertDoesNotExist()
    }
}
