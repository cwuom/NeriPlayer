package moe.ouom.neriplayer.ui

import android.app.Application
import android.content.res.Configuration
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.playback.visual.AppNowPlayingOverlay
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayBackground
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayCover
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 每改一次窗口参数，系统就要重新布置一次窗口；常亮必须和系统栏图标落在同一帧 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowPlayingWindowChangesTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var shown by mutableStateOf(false)
    private var mounted by mutableStateOf(false)
    private var resumed by mutableStateOf(true)
    private var smallestWidth = PHONE
    private val flight = SharedCoverFlightState()
    private val queue = MutableStateFlow<List<SongItem>>(emptyList())
    private val keepScreenOnChanges = mutableListOf<Change>()
    private val barIconChanges = mutableListOf<Change>()

    @Before
    fun watchWindow() {
        composeRule.runOnUiThread {
            val window = composeRule.activity.window
            val original = window.callback
            window.callback = object : Window.Callback by original {
                override fun onWindowAttributesChanged(attrs: WindowManager.LayoutParams) {
                    original.onWindowAttributesChanged(attrs)
                    keepScreenOnChanges.record(attrs.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
                }
            }
        }
    }

    @Test
    fun `a phone changes the window once per opening and once per closing`() = assertOneChangeEachWay(PHONE)

    @Test
    fun `a tablet changes the window once per opening and once per closing`() = assertOneChangeEachWay(TABLET)

    @Test
    fun `the screen stays on until the closing page is gone`() {
        render()
        open()

        shown = false
        advance(CLOSING_MS)
        assertTrue("the page is still leaving", mounted)
        assertTrue("letting go early costs a second window change", keepsScreenOn())

        advance(SETTLED_MS)
        assertEquals(false, keepsScreenOn())
    }

    @Test
    fun `a cancelled drag never touches the window`() {
        render()
        flight.dragOpenProgress = 0.2f
        advance(SETTLED_MS)
        assertTrue("the drag shows the page", mounted)

        flight.dragOpenProgress = null
        advance(SETTLED_MS)

        assertEquals(false, mounted)
        assertEquals(emptyList<Change>(), keepScreenOnChanges)
    }

    @Test
    fun `a drag that opens the player turns it on once`() {
        render()
        flight.dragOpenProgress = 0.5f
        advance(CLOSING_MS)
        shown = true
        flight.dragOpenProgress = null
        advance(SETTLED_MS)

        assertEquals(listOf(true), keepScreenOnChanges.map(Change::on))
    }

    @Test
    fun `opening again while the page leaves keeps the window as it is`() {
        render()
        open()
        shown = false
        advance(CLOSING_MS)
        shown = true
        advance(SETTLED_MS)

        assertTrue(mounted)
        assertEquals(listOf(true), keepScreenOnChanges.map(Change::on))
    }

    @Test
    fun `leaving the app lets the screen turn off at once`() {
        render()
        open()

        resumed = false
        advance(FRAME_MS)
        assertEquals(false, keepsScreenOn())

        resumed = true
        advance(FRAME_MS)
        assertTrue(keepsScreenOn())
    }

    private fun assertOneChangeEachWay(smallestWidth: Int) {
        this.smallestWidth = smallestWidth
        render()
        open()
        shown = false
        advance(SETTLED_MS)

        assertEquals(listOf(true, false), barIconChanges.map(Change::on))
        assertEquals("both settings must change in the same frame", barIconChanges, keepScreenOnChanges)
    }

    private fun open() {
        shown = true
        advance(SETTLED_MS)
        assertTrue(keepsScreenOn())
    }

    private fun render() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                smallestScreenWidthDp = smallestWidth
            }
            CompositionLocalProvider(
                LocalActivity provides composeRule.activity,
                LocalConfiguration provides configuration,
                LocalSharedCoverFlight provides flight
            ) {
                // 和应用里一样：图标读到挂载状态后，在下一次重组里才切换
                BarIcons(mounted)
                NowPlayingPresentationEffects(
                    nowPlayingShown = { shown },
                    lifecycleResumed = resumed,
                    audioReactiveEnabled = false,
                    keepScreenOn = true,
                    overlayMounted = { mounted }
                )
                Player()
            }
        }
        flight.reportMiniPlayerContainer(Rect(16f, 1_500f, 800f, 1_620f))
        advance(FRAME_MS)
        barIconChanges.clear()
        keepScreenOnChanges.clear()
    }

    @Composable
    private fun BarIcons(playerMounted: Boolean) {
        SideEffect { barIconChanges.record(playerMounted) }
    }

    @Composable
    private fun Player() {
        AppNowPlayingOverlay(
            shown = { shown },
            cover = NowPlayingOverlayCover(null, null, null, 0),
            queueFlow = queue,
            theme = NowPlayingOverlayTheme(
                false, null, "6750A4", PaletteStyle.TonalSpot,
                ColorSpec.SpecVersion.Default, uiStyle = UiStyle.Clean
            ),
            background = NowPlayingOverlayBackground(false, 0f, 0f, false, true),
            onVisibilityChanged = { mounted = it },
            onClose = { shown = false }
        ) {
            Box(Modifier.fillMaxSize())
        }
    }

    private fun keepsScreenOn(): Boolean = composeRule.runOnIdle {
        composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
    }

    private fun advance(milliseconds: Long) {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(milliseconds)
        composeRule.waitForIdle()
    }

    private fun MutableList<Change>.record(on: Boolean) {
        if (lastOrNull()?.on != on) add(Change(on, composeRule.mainClock.currentTime))
    }

    private data class Change(val on: Boolean, val atMillis: Long)

    private companion object {
        const val PHONE = 411
        const val TABLET = 800
        const val FRAME_MS = 64L
        const val CLOSING_MS = 96L
        const val SETTLED_MS = 1_600L
    }
}
