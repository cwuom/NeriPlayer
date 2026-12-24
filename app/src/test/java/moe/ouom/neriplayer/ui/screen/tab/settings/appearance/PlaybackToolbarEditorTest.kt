package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.app.Application
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.titleRes
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w480dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaybackToolbarEditorTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val changes = mutableListOf<List<PlaybackToolbarItem>>()

    private fun render(initial: List<PlaybackToolbarItem> = PlaybackToolbarItem.defaults) {
        rule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "#6750A4", animateColors = false
            ) {
                PlaybackToolbarEditor(initial, { changes.add(it) }, {})
            }
        }
        rule.onNodeWithTag("toolbarPreview").assertExists()
    }

    private fun title(item: PlaybackToolbarItem) = context.getString(item.titleRes)

    private fun remove(item: PlaybackToolbarItem) = rule.onNodeWithContentDescription(
        context.getString(CoreCommonR.string.toolbar_remove, title(item))
    )

    @Test
    fun editorShowsOnePlaybackDeviceAndHidesTheCandidatesOnceEveryActionIsShown() {
        render(PlaybackToolbarItem.decode("listen_together,queue,karaoke,volume,lyrics,add,timer"))
        val share = PlaybackToolbarItem.SHARE
        val output = PlaybackToolbarItem.OUTPUT
        rule.onNodeWithText(context.getString(CoreCommonR.string.listen_together_title)).assertDoesNotExist()
        rule.onNodeWithText(title(output)).assertExists()
        rule.onNodeWithText(title(share)).performClick()
        assertEquals(PlaybackToolbarItem.defaults + PlaybackToolbarItem.TIMER + share, changes.single())
        val speed = PlaybackToolbarItem.SPEED
        val effects = PlaybackToolbarItem.AUDIO_EFFECTS
        rule.onNodeWithText(title(effects)).performScrollTo().performClick()
        rule.onNodeWithText(title(speed)).performScrollTo().performClick()
        assertEquals(PlaybackToolbarItem.entries.size, changes.last().size)
        rule.onNodeWithText(context.getString(CoreCommonR.string.toolbar_available)).assertDoesNotExist()
        remove(output).performScrollTo().performClick()
        rule.onNodeWithText(title(output)).performScrollTo().performClick()
        assertEquals(
            listOf("queue", "karaoke", "lyrics", "add", "timer", "share", "audio_effects", "speed", "volume"),
            changes.last().map { it.id }
        )
        remove(speed).performScrollTo().performClick()
        assertEquals(PlaybackToolbarItem.AUDIO_EFFECTS, changes.last()[6])
        rule.onNodeWithText(title(speed)).performScrollTo().assertExists()
        rule.onNodeWithText(context.getString(CoreCommonR.string.toolbar_reset)).performClick()
        assertEquals(PlaybackToolbarItem.defaults, changes.last())
    }

    @Test
    fun theDefaultBarOffersTheTimerAsAnExtra() {
        assertEquals(listOf("queue", "karaoke", "volume", "lyrics", "add"), PlaybackToolbarItem.defaults.map { it.id })
        render()
        remove(PlaybackToolbarItem.LYRICS).assertExists()
        remove(PlaybackToolbarItem.TIMER).assertDoesNotExist()
        rule.onNodeWithText(context.getString(CoreCommonR.string.toolbar_reset)).assertIsNotEnabled()
        rule.onNodeWithText(title(PlaybackToolbarItem.TIMER)).performScrollTo().performClick()
        assertEquals(PlaybackToolbarItem.defaults + PlaybackToolbarItem.TIMER, changes.single())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun moveAndRemoveKeepTheLastButton() {
        val queue = PlaybackToolbarItem.QUEUE
        val timer = PlaybackToolbarItem.TIMER
        render(listOf(queue, timer))
        rule.onNodeWithContentDescription(context.getString(CoreCommonR.string.home_reorder_section, title(queue)))
            .performCustomAccessibilityActionWithLabel(context.getString(CoreCommonR.string.home_move_down))
        assertEquals(listOf(timer, queue), changes.single())
        remove(timer).performClick()
        remove(queue).assertIsNotEnabled()
        assertEquals(listOf(queue), changes.last())
        rule.onNodeWithText(title(timer)).performClick()
        assertEquals(listOf(queue, timer), changes.last())
    }
}
