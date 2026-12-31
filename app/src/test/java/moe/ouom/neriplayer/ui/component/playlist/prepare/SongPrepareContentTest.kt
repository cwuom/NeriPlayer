package moe.ouom.neriplayer.ui.component.playlist.prepare

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.prepare.PrepareAdmission
import moe.ouom.neriplayer.core.player.prepare.PrepareHold
import moe.ouom.neriplayer.core.player.prepare.PrepareItem
import moe.ouom.neriplayer.core.player.prepare.PrepareProgress
import moe.ouom.neriplayer.core.player.prepare.SongPreparation
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp")
class SongPrepareContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private var progress by mutableStateOf(PrepareProgress())
    private var setup by mutableStateOf(LyricAlignSetup(enabled = true, install = KaraokeInstallState.Installed))
    private var spatial by mutableStateOf<SpatialPrepareSetup?>(null)
    private val started = mutableListOf<Set<PrepareItem>>()
    private var admission = PrepareAdmission(accepted = 5, refused = 0)
    private var done = 0
    private val tapped = mutableListOf<String>()
    private val modelActions = mutableListOf<WordAlignmentAction>()

    @Test
    fun `only the chosen items are started`() {
        show()
        start().performClick()
        row(CoreCommonR.string.song_prepare_mood).performClick()
        start().performClick()
        row(CoreCommonR.string.settings_lyric_word_alignment).performClick()
        start().assertIsNotEnabled()
        row(CoreCommonR.string.song_prepare_mood).performClick()
        start().performClick()

        composeRule.runOnIdle {
            assertEquals(
                listOf(setOf(PrepareItem.LYRICS, PrepareItem.MOOD), setOf(PrepareItem.LYRICS), setOf(PrepareItem.MOOD)), started
            )
        }
    }

    @Test
    fun `lyrics wait for the model, which can be downloaded right here`() {
        setup = LyricAlignSetup(install = KaraokeInstallState.NotInstalled)
        show()
        start().performClick()
        composeRule.runOnIdle { assertEquals("only the mood", listOf(setOf(PrepareItem.MOOD)), started) }

        composeRule.onNodeWithText(text(CoreCommonR.string.karaoke_download)).performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(WordAlignmentAction.DOWNLOAD), modelActions)
            setup = LyricAlignSetup(enabled = true, install = KaraokeInstallState.Installed)
        }
        composeRule.onNodeWithText(text(CoreCommonR.string.karaoke_download)).assertDoesNotExist()
        start().performClick()
        composeRule.runOnIdle { assertEquals(setOf(PrepareItem.LYRICS, PrepareItem.MOOD), started.last()) }
    }

    @Test
    fun `a device that cannot time lyrics only offers the mood`() {
        setup = LyricAlignSetup(supported = false)
        show()

        composeRule.onNodeWithText(text(CoreCommonR.string.settings_lyric_word_alignment)).assertDoesNotExist()
        start().performClick()
        composeRule.runOnIdle { assertEquals(listOf(setOf(PrepareItem.MOOD)), started) }
    }

    @Test
    fun `spatial audio follows the setting until it is touched`() {
        setup = LyricAlignSetup(supported = false)
        spatial = SpatialPrepareSetup(enabled = false, modelReady = true)
        show()
        start().performClick()
        row(CoreCommonR.string.settings_spatial_audio).performScrollTo().performClick()
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_spatial_off)).performScrollTo().assertIsDisplayed()
        start().performClick()
        composeRule.runOnIdle { spatial = SpatialPrepareSetup(enabled = true, modelReady = true) }
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_spatial_off)).assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(listOf(setOf(PrepareItem.MOOD), setOf(PrepareItem.MOOD, PrepareItem.SPATIAL)), started)
            spatial = SpatialPrepareSetup(enabled = true, modelReady = false)
        }

        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_spatial_model)).performScrollTo().assertIsDisplayed()
        start().performClick()
        composeRule.runOnIdle { assertEquals("no model yet", setOf(PrepareItem.MOOD), started.last()) }
    }

    @Test
    fun `a phone without spatial audio does not offer it`() {
        show()
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_spatial_audio)).assertDoesNotExist()
    }

    @Test
    fun `it says when the result would not show`() {
        setup = LyricAlignSetup(enabled = false, install = KaraokeInstallState.Installed)
        show()
        val note = composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_alignment_off))
        note.performScrollTo().assertIsDisplayed()

        composeRule.runOnIdle { setup = setup.copy(enabled = true) }
        note.assertDoesNotExist()
    }

    @Test
    fun `running work shows how far it is and can be paused, continued and cleared`() {
        progress = PrepareProgress(total = 12, finished = 3, failed = 1, waitingForNetwork = 4, song = song("晴天"))
        show()
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_progress, 3, 12)).assertIsDisplayed()
        composeRule.onNodeWithText("晴天").assertIsDisplayed()
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_waiting_wifi, 4)).assertIsDisplayed()
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_failed, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(text(CoreCommonR.string.player_pause)).performClick()

        composeRule.runOnIdle { progress = PrepareProgress(total = 12, finished = 3) }
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_resume)).performClick()
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_clear)).performClick()
        composeRule.runOnIdle { assertEquals(listOf("pause", "resume", "clear"), tapped); progress = PrepareProgress() }
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_clear)).assertDoesNotExist()
    }

    @Test
    fun `it says why it is waiting`() {
        progress = PrepareProgress(total = 2, hold = PrepareHold.HOT)
        show()
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_hold_hot)).assertIsDisplayed()
        composeRule.runOnIdle { progress = PrepareProgress(total = 2, hold = PrepareHold.POWER_SAVER) }
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_hold_power_saver)).assertIsDisplayed()
    }

    @Test
    fun `a huge selection is told about the limit`() {
        show(songs = SongPreparation.MAX_SONGS + 1)
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_limit, SongPreparation.MAX_SONGS)).performScrollTo().assertIsDisplayed()
        start().assertIsEnabled()
    }

    @Test
    fun `songs that are still queued take up room`() {
        progress = PrepareProgress(total = SongPreparation.MAX_SONGS, finished = 3)
        show(songs = 5)
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_limit, 3)).performScrollTo().assertIsDisplayed()
        start().assertIsEnabled()

        composeRule.runOnIdle { progress = PrepareProgress(total = SongPreparation.MAX_SONGS) }
        row(CoreCommonR.string.settings_lyric_word_alignment).performClick()
        note(CoreCommonR.string.song_prepare_full).assertIsDisplayed()
        start().performClick()
        composeRule.runOnIdle {
            assertEquals("songs in the queue can still get another item", listOf(setOf(PrepareItem.MOOD)), started)
            assertEquals(1, done)
        }
    }

    @Test
    fun `songs that did not get in stay chosen, and it says why`() {
        progress = PrepareProgress(total = SongPreparation.MAX_SONGS, finished = 3)
        admission = PrepareAdmission(accepted = 3, refused = 2)
        show(songs = 5)
        start().performClick()
        note(CoreCommonR.string.song_prepare_partly_added, 3).assertIsDisplayed()

        admission = PrepareAdmission(accepted = 0, refused = 5)
        start().performClick()
        note(CoreCommonR.string.song_prepare_full).assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("the selection is left alone", 0, done)
            progress = PrepareProgress()
        }
        composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_full)).assertDoesNotExist()

        admission = PrepareAdmission(accepted = 5, refused = 0)
        start().performClick()
        composeRule.runOnIdle { assertEquals(1, done) }
    }

    private fun show(songs: Int = 5) = composeRule.setContent {
        SongPrepareContent(
            songs = songs,
            progress = progress,
            setup = setup,
            spatial = spatial,
            actions = SongPrepareActions({ started += it; admission }, { done++ }, { tapped += "pause" }, { tapped += "resume" }, { tapped += "clear" }),
            onModelAction = { modelActions += it }
        )
    }

    private fun row(title: Int) = composeRule.onNodeWithText(text(title)).performScrollTo()

    private fun note(id: Int, vararg arguments: Any) = composeRule.onNodeWithText(text(id, *arguments)).performScrollTo()

    private fun start() = composeRule.onNodeWithText(text(CoreCommonR.string.song_prepare_start))

    private fun text(id: Int, vararg arguments: Any): String = application.getString(id, *arguments)

    private fun song(name: String) = SongItem(
        id = 1L, name = name, artist = "", album = "", albumId = 0L, durationMs = 200_000L, coverUrl = null
    )
}
