package moe.ouom.neriplayer.ui

import android.app.Application
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 播放页开着时折叠或展开屏幕：打开的面板和没保存的内容都要留着 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "sw800dp-w1280dp-h800dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppNowPlayingFoldTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var visible by mutableStateOf(false)
    private var smallestWidth by mutableIntStateOf(INNER_SCREEN)
    private var draft: MutableHolder? = null
    private val visibility = mutableListOf<Boolean>()
    private val flight = SharedCoverFlightState()
    private val queue = MutableStateFlow<List<SongItem>>(emptyList())

    @Test
    fun `folding and unfolding keeps what the player has open`() {
        for ((opened, turnedTo) in listOf(INNER_SCREEN to OUTER_SCREEN, OUTER_SCREEN to INNER_SCREEN)) {
            if (draft == null) render()
            smallestWidth = opened
            advance(HOST_SWITCH_MS)
            visibility.clear()
            visible = true
            advance(OPEN_MS)
            val before = checkNotNull(draft).apply { text = "unsaved lyrics" }

            smallestWidth = turnedTo
            advance(OPEN_MS)

            assertTrue("the player was rebuilt while turning to $turnedTo", draft === before)
            assertEquals("unsaved lyrics", draft?.text)
            composeRule.onNodeWithTag(PLAYER, useUnmergedTree = true).assertExists()
            assertEquals("the page must not report a close in between", listOf(true), visibility)

            visible = false
            advance(OPEN_MS)
            composeRule.onNodeWithTag(PLAYER, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun `the next opening uses the animation of the new screen`() {
        render()
        visible = true
        advance(64)
        composeRule.runOnIdle { assertFalse("a large screen slides", flight.linked) }
        advance(OPEN_MS)
        smallestWidth = OUTER_SCREEN
        advance(64)
        visible = false
        // 平板的关闭动画只有 250ms，放完马上再打开也要用新的
        advance(TABLET_CLOSE_MS)
        composeRule.onNodeWithTag(PLAYER, useUnmergedTree = true).assertDoesNotExist()

        visible = true
        advance(64)
        composeRule.runOnIdle { assertTrue("a phone grows out of the mini player", flight.linked) }
    }

    private fun render() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                smallestScreenWidthDp = smallestWidth
            }
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalSharedCoverFlight provides flight
            ) {
                AppNowPlayingOverlay(
                    shown = { visible },
                    cover = NowPlayingOverlayCover(null, null, null, 0),
                    queueFlow = queue,
                    theme = NowPlayingOverlayTheme(
                        false, null, "6750A4", PaletteStyle.TonalSpot,
                        ColorSpec.SpecVersion.Default, uiStyle = UiStyle.Clean
                    ),
                    background = NowPlayingOverlayBackground(false, 0f, 0f, false, true),
                    onVisibilityChanged = { visibility += it },
                    onClose = { visible = false }
                ) {
                    draft = remember { MutableHolder() }
                    Box(Modifier.fillMaxSize().testTag(PLAYER))
                }
            }
        }
        advance(32)
    }

    private fun advance(milliseconds: Long) {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(milliseconds)
        composeRule.waitForIdle()
    }

    private class MutableHolder(var text: String = "")

    private companion object {
        const val PLAYER = "fold-player"
        const val INNER_SCREEN = 701
        const val OUTER_SCREEN = 411
        const val OPEN_MS = 1_600L
        const val HOST_SWITCH_MS = 1_600L
        const val TABLET_CLOSE_MS = 330L
    }
}
