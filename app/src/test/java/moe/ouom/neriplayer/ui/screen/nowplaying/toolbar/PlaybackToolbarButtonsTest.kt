package moe.ouom.neriplayer.ui.screen.nowplaying.toolbar

import android.app.Application
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalSharedTransitionApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class PlaybackToolbarButtonsTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val calls = mutableListOf<String>()

    private fun actions(items: List<PlaybackToolbarItem>, enabled: Boolean = true) = PlaybackToolbarActions(
        items, enabled, sleepTimerActive = true,
        onQueue = { calls += "queue" },
        onSleepTimer = { calls += "timer" },
        onVolume = { calls += "volume" },
        onAddToPlaylist = { calls += "add" },
        onShare = { calls += "share" },
        onListenTogether = { calls += "listen" },
        onHiddenKaraokePanel = { calls += "karaoke" }
    )

    private fun button(item: PlaybackToolbarItem) = rule.onNodeWithContentDescription(context.getString(item.titleRes))

    @Test
    fun customizedButtonsKeepTheirOrderAndCallbacks() {
        val items = listOf(PlaybackToolbarItem.LISTEN_TOGETHER, PlaybackToolbarItem.QUEUE, PlaybackToolbarItem.SHARE)
        rule.setContent {
            Row { PlaybackToolbarButtons(actions(items), 20.dp, Color.Red, Color.Black) }
        }
        val positions = items.map { button(it).fetchSemanticsNode().boundsInRoot.left }
        assertTrue(positions.zipWithNext().all { (left, right) -> left < right })
        items.forEach { button(it).performClick() }
        assertEquals(listOf("listen", "queue", "share"), calls)
        rule.onNodeWithTag("nowPlayingLyricsAction").assertDoesNotExist()
    }

    @Test
    fun hiddenActionsCloseTheMenuFirstAndDoNotDuplicateExistingEntries() {
        val visible = PlaybackToolbarItem.defaults - PlaybackToolbarItem.TIMER
        rule.setContent {
            MaterialTheme {
                HiddenPlaybackToolbar(actions(visible)) { after ->
                    calls += "dismiss"
                    after()
                }
            }
        }
        button(PlaybackToolbarItem.SHARE).assertDoesNotExist()
        button(PlaybackToolbarItem.LISTEN_TOGETHER).assertDoesNotExist()
        button(PlaybackToolbarItem.QUEUE).assertDoesNotExist()
        rule.onNodeWithContentDescription(context.getString(CoreCommonR.string.sleep_timer_running)).performClick()
        assertEquals(listOf("dismiss", "timer"), calls)
    }

    @Test
    fun previewDoesNotRunRealActions() {
        val items = listOf(PlaybackToolbarItem.ADD, PlaybackToolbarItem.SHARE, PlaybackToolbarItem.LISTEN_TOGETHER)
        rule.setContent {
            Row { PlaybackToolbarButtons(actions(items, enabled = false), 20.dp, Color.Red, Color.Black) }
        }
        items.forEach { button(it).assertIsNotEnabled() }
        assertTrue(calls.isEmpty())
    }
}
