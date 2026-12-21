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
        rule.onNodeWithText(context.getString(CoreCommonR.string.lyrics_title)).assertDoesNotExist()
    }

    private fun title(item: PlaybackToolbarItem) = context.getString(item.titleRes)

    private fun remove(item: PlaybackToolbarItem) = rule.onNodeWithContentDescription(
        context.getString(CoreCommonR.string.toolbar_remove, title(item))
    )

    @Test
    fun fullToolbarCanCancelReplaceAndReset() {
        render()
        val share = PlaybackToolbarItem.SHARE
        val listen = PlaybackToolbarItem.LISTEN_TOGETHER
        rule.onNodeWithText(title(share)).performClick()
        assertEquals(PlaybackToolbarItem.defaults + share, changes.single())
        repeat(2) { rule.onNodeWithText(title(listen)).performClick() }
        assertEquals(1, changes.size)
        rule.onNodeWithText(title(listen)).performClick()
        rule.onNodeWithContentDescription(
            context.getString(CoreCommonR.string.toolbar_replace_with, title(PlaybackToolbarItem.KARAOKE), title(listen))
        ).performClick()
        assertEquals(listOf("queue", "timer", "volume", "listen_together", "add", "share"), changes.last().map { it.id })
        rule.onNodeWithText(context.getString(CoreCommonR.string.toolbar_reset)).performClick()
        assertEquals(PlaybackToolbarItem.defaults, changes.last())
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
