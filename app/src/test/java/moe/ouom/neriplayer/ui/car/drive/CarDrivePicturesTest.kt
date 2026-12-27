package moe.ouom.neriplayer.ui.car.drive

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.ui.AppNowPlayingState
import moe.ouom.neriplayer.ui.AppPlaybackVisual
import moe.ouom.neriplayer.ui.bigscreen.home.BigHomeModules
import moe.ouom.neriplayer.ui.bigscreen.shell.BigAppState
import moe.ouom.neriplayer.ui.car.CarTestEnvironment
import moe.ouom.neriplayer.ui.car.CarTestScreen
import moe.ouom.neriplayer.ui.car.carSong
import moe.ouom.neriplayer.ui.car.isWideCarScreen
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingCoverAssetRefresh
import moe.ouom.neriplayer.ui.playback.visual.PlaybackVisualCoverState
import moe.ouom.neriplayer.ui.screen.tab.home.HomeUsageSnapshot
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 驾驶模式在横屏和竖屏上各留两张图：正在放歌，和还没放歌 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35])
class CarDrivePicturesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val environment = CarTestEnvironment()
    private val lists = listOf("开车就听这些", "周末去海边", "雨天车载合集：慢歌与钢琴", "Road Trip Anthems", "九十年代")
    private var playing by mutableStateOf(true)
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

    @Test
    @Config(qualifiers = "zh-w1024dp-h600dp-land-mdpi")
    fun `driving mode on a wide screen is drawn for comparison`() = draw("wide")

    @Test
    @Config(qualifiers = "zh-w768dp-h1024dp-port-mdpi")
    fun `driving mode on an upright screen is drawn for comparison`() = draw("upright")

    private fun draw(name: String) {
        val window = rule.activity.window.decorView
        val size = IntSize(window.width, window.height)
        val mode = CarDriveMode(true) {}
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = true, dynamicColor = false, seedColorHex = "#6750A4", uiStyle = UiStyle.Clean, animateColors = false) {
                Box(Modifier.background(MaterialTheme.colorScheme.background)) {
                    CarTestScreen(size, environment) { CarDriveShell(state(playing), mode, isWideCarScreen(size.width, size.height)) }
                }
            }
        }
        for (shown in listOf(true, false)) {
            rule.runOnIdle { playing = shown }
            settle()
            rule.runOnIdle { PagePictures.save("car-drive-$name-${if (shown) "playing" else "start"}", window) }
        }
    }

    /** 歌单在后台读完才出现，waitForIdle 不会等它 */
    private fun settle() = repeat(3) {
        rule.waitForIdle()
        Thread.sleep(40)
    }

    private fun state(playing: Boolean) = BigAppState(
        usage = HomeUsageSnapshot(
            lists.mapIndexed { index, name -> UsageEntry(index + 1L, name, null, 20, source = "netease", lastOpened = 0L, openCount = 0) }, true
        ),
        modules = BigHomeModules(), nowPlaying = mock(AppNowPlayingState::class.java), playback = environment.playback,
        visual = AppPlaybackVisual(
            if (playing) carSong(1L, "清晨的第一班电车和没有寄出的信", "林夏") else null, null, PlaybackVisualCoverState(null, null), null, emptyList(),
            NowPlayingCoverAssetRefresh(0, 0), 0, mutableStateOf(null)
        ),
        offlineMode = false, lifecycleResumed = true, keepScreenOn = false
    )
}
