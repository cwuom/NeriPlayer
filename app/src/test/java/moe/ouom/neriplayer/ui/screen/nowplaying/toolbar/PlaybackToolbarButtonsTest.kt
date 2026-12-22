package moe.ouom.neriplayer.ui.screen.nowplaying.toolbar

import android.app.Application
import android.media.AudioManager
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.ui.screen.nowplaying.getCurrentAudioDevice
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

    private fun actions(
        items: List<PlaybackToolbarItem>,
        enabled: Boolean = true,
        sleepTimerActive: () -> Boolean = { true }
    ) = PlaybackToolbarActions(
        items, enabled, sleepTimerActive,
        onQueue = { calls += "queue" },
        onSleepTimer = { calls += "timer" },
        onVolume = { calls += "volume" },
        onAddToPlaylist = { calls += "add" },
        onShare = { calls += "share" },
        onHiddenKaraokePanel = { calls += "karaoke" }
    )

    private fun button(item: PlaybackToolbarItem) = rule.onNodeWithContentDescription(
        if (item == PlaybackToolbarItem.OUTPUT) {
            val (device, _) = getCurrentAudioDevice(context.getSystemService(AudioManager::class.java), context)
            context.getString(CoreCommonR.string.playback_output_and_listen_together, device)
        } else {
            context.getString(item.titleRes)
        }
    )

    private fun standaloneListenTogether() =
        rule.onNodeWithContentDescription(context.getString(CoreCommonR.string.listen_together_title))

    @Test
    fun customizedButtonsKeepTheirOrderAndCallbacks() {
        val items = PlaybackToolbarItem.decode("listen_together,queue,volume,share")
        rule.setContent {
            Row { PlaybackToolbarButtons(actions(items), 20.dp, Color.Red, Color.Black) }
        }
        val positions = items.map { button(it).fetchSemanticsNode().boundsInRoot.left }
        assertTrue(positions.zipWithNext().all { (left, right) -> left < right })
        items.forEach { button(it).performClick() }
        assertEquals(listOf("queue", "volume", "share"), calls)
        standaloneListenTogether().assertDoesNotExist()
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
        rule.onNodeWithText(context.getString(PlaybackToolbarItem.SHARE.titleRes)).assertDoesNotExist()
        rule.onNodeWithText(context.getString(PlaybackToolbarItem.QUEUE.titleRes)).assertDoesNotExist()
        rule.onNodeWithText(context.getString(CoreCommonR.string.sleep_timer_running), useUnmergedTree = true).assertExists()
        rule.onNodeWithText(context.getString(PlaybackToolbarItem.TIMER.titleRes)).performClick()
        assertEquals(listOf("dismiss", "timer"), calls)
    }

    @Test
    fun theTimerButtonFollowsTheTimerWithoutNewActions() {
        val running = mutableStateOf(false)
        val timer = PlaybackToolbarItem.TIMER
        val toolbar = actions(listOf(timer), sleepTimerActive = { running.value })
        rule.setContent { Row { PlaybackToolbarButtons(toolbar, 20.dp, Color.Red, Color.Black) } }
        rule.onNodeWithContentDescription(context.getString(CoreCommonR.string.sleep_timer_short)).assertExists()
        running.value = true
        rule.onNodeWithContentDescription(context.getString(CoreCommonR.string.sleep_timer_running)).assertExists()
    }

    @Test
    fun previewDoesNotRunRealActions() {
        val items = listOf(PlaybackToolbarItem.ADD, PlaybackToolbarItem.SHARE, PlaybackToolbarItem.OUTPUT)
        rule.setContent {
            Row { PlaybackToolbarButtons(actions(items, enabled = false), 20.dp, Color.Red, Color.Black) }
        }
        items.forEach { button(it).assertIsNotEnabled() }
        assertTrue(calls.isEmpty())
    }
}
