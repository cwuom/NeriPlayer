package moe.ouom.neriplayer.ui.screen.nowplaying.toolbar

import android.app.Application
import android.media.AudioManager
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsQuickActions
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
        previewNotice: ((Int) -> Unit)? = null,
        sleepTimerActive: () -> Boolean = { true },
        lyricsAvailable: Boolean = true
    ) = PlaybackToolbarActions(
        items, previewNotice, sleepTimerActive,
        onQueue = { calls += "queue" },
        onSleepTimer = { calls += "timer" },
        onVolume = { calls += "volume" },
        onAddToPlaylist = { calls += "add" },
        onShare = { calls += "share" },
        onHiddenKaraokePanel = { calls += "karaoke" },
        onAudioPanel = { calls += it.name },
        onLyrics = if (lyricsAvailable) ({ calls += "lyrics" }) else null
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
        val items = PlaybackToolbarItem.decode("listen_together,queue,lyrics,volume,share")
        rule.setContent {
            Row { PlaybackToolbarButtons(actions(items), 20.dp, Color.Red, Color.Black) }
        }
        val positions = items.map { button(it).fetchSemanticsNode().boundsInRoot.left }
        assertTrue(positions.zipWithNext().all { (left, right) -> left < right })
        items.forEach { button(it).performClick() }
        assertEquals(listOf("queue", "lyrics", "volume", "share"), calls)
        standaloneListenTogether().assertDoesNotExist()
        rule.onNodeWithTag("nowPlayingLyricsAction").assertDoesNotExist()
    }

    @Test
    fun audioButtonsOpenTheirOwnPanelAndOnlyUnpinnedActionsAppearInMore() {
        val speed = PlaybackToolbarItem.SPEED
        val effects = PlaybackToolbarItem.AUDIO_EFFECTS
        val toolbar = actions(PlaybackToolbarItem.entries)
        val width = mutableStateOf(256.dp)
        rule.setContent {
            MaterialTheme {
                Column {
                    toolbar.FitToWidth(width.value)
                    Row(Modifier.width(width.value)) {
                        PlaybackToolbarButtons(toolbar, 18.dp, Color.Red, Color.Black, equalWidth = true)
                    }
                    HiddenPlaybackToolbar(toolbar) { after -> calls += "dismiss"; after() }
                }
            }
        }
        button(speed).performClick()
        button(effects).assertDoesNotExist()
        rule.onNodeWithText(context.getString(speed.titleRes)).assertDoesNotExist()
        rule.onNodeWithText(context.getString(effects.titleRes)).performClick()
        width.value = 320.dp
        button(effects).performClick()
        rule.onNodeWithText(context.getString(effects.titleRes)).assertDoesNotExist()
        rule.runOnIdle {
            toolbar.withoutItems().action(speed)()
            assertEquals(listOf("SPEED", "dismiss", "EFFECTS", "EFFECTS", "SPEED"), calls)
        }
    }

    @Test
    fun hiddenActionsCloseTheMenuFirstAndDoNotDuplicateExistingEntries() {
        renderHidden(PlaybackToolbarItem.defaults - PlaybackToolbarItem.LYRICS - PlaybackToolbarItem.ADD)
        rule.onNodeWithText(context.getString(PlaybackToolbarItem.SHARE.titleRes)).assertDoesNotExist()
        rule.onNodeWithText(context.getString(PlaybackToolbarItem.QUEUE.titleRes)).assertDoesNotExist()
        rule.onNodeWithText(context.getString(PlaybackToolbarItem.LYRICS.titleRes)).assertDoesNotExist()
        rule.onNodeWithText(context.getString(PlaybackToolbarItem.ADD.titleRes)).performClick()
        rule.onNodeWithText(context.getString(CoreCommonR.string.sleep_timer_running)).performClick()
        assertEquals(listOf("dismiss", "add", "dismiss", "timer"), calls)
    }

    @Test
    fun theTimerLeavesTheOptionsPanelOnceItIsOnTheBar() {
        renderHidden(PlaybackToolbarItem.defaults + PlaybackToolbarItem.TIMER)
        rule.onNodeWithText(context.getString(CoreCommonR.string.sleep_timer_running)).assertDoesNotExist()
        rule.onNodeWithText(context.getString(CoreCommonR.string.sleep_timer_title)).assertDoesNotExist()
    }

    @Test
    fun theLyricsButtonIsDroppedWhereLyricsAreAlwaysOnScreen() {
        val items = listOf(PlaybackToolbarItem.LYRICS, PlaybackToolbarItem.QUEUE)
        val toolbar = actions(items, lyricsAvailable = false)
        rule.setContent { Row { PlaybackToolbarButtons(toolbar, 20.dp, Color.Red, Color.Black) } }
        button(PlaybackToolbarItem.QUEUE).assertExists()
        button(PlaybackToolbarItem.LYRICS).assertDoesNotExist()
        assertEquals(listOf(PlaybackToolbarItem.QUEUE), toolbar.items)
    }

    @Test
    fun theTilesOfTheOptionsPanelShowNoTextButKeepTheirNames() {
        val dismiss: (() -> Unit) -> Unit = { it() }
        rule.setContent {
            MaterialTheme {
                MoreOptionsQuickActions { HiddenSleepTimerAction(actions(PlaybackToolbarItem.defaults), dismiss) }
            }
        }
        val name = context.getString(CoreCommonR.string.sleep_timer_running)
        rule.onNodeWithText(name).assertDoesNotExist()
        rule.onNodeWithContentDescription(name).assertHasClickAction().performClick()
        assertEquals(listOf("timer"), calls)
    }

    private fun renderHidden(visible: List<PlaybackToolbarItem>) {
        val dismiss: (() -> Unit) -> Unit = { after ->
            calls += "dismiss"
            after()
        }
        val toolbar = actions(visible)
        rule.setContent {
            MaterialTheme {
                Column {
                    HiddenSleepTimerAction(toolbar, dismiss)
                    HiddenPlaybackToolbar(toolbar, dismiss)
                }
            }
        }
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
    fun previewAnswersEveryTapWithoutRunningRealActions() {
        val items = PlaybackToolbarItem.entries - PlaybackToolbarItem.LYRICS
        val explained = mutableListOf<Int>()
        val toolbar = actions(items, previewNotice = { explained += it }, sleepTimerActive = { false })
        rule.setContent {
            Row(Modifier.fillMaxWidth()) {
                PlaybackToolbarButtons(toolbar, 20.dp, Color.Red, Color.Black, equalWidth = true)
            }
        }
        items.forEach { item ->
            val target = if (item == PlaybackToolbarItem.TIMER) {
                rule.onNodeWithContentDescription(context.getString(CoreCommonR.string.sleep_timer_short))
            } else {
                button(item)
            }
            target.assertIsEnabled().performClick()
        }
        assertEquals(items.map { it.titleRes }, explained)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun previewStillSwitchesToTheLyrics() {
        val explained = mutableListOf<Int>()
        val toolbar = actions(PlaybackToolbarItem.defaults, previewNotice = { explained += it })
        rule.setContent { Row { PlaybackToolbarButtons(toolbar, 20.dp, Color.Red, Color.Black) } }
        button(PlaybackToolbarItem.LYRICS).performClick()
        assertEquals(listOf("lyrics"), calls)
        assertTrue(explained.isEmpty())
    }
}
