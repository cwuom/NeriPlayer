package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignController
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignUpdate
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAligner
import moe.ouom.neriplayer.core.player.lyrics.align.LyricOffsetUpdate
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentAction
import moe.ouom.neriplayer.ui.component.lyrics.progressStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.common.R as CoreCommonR

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
class LyricOffsetCalibrationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val setup = MutableStateFlow(LyricAlignSetup(install = KaraokeInstallState.Installed))
    private val controller = mock(LyricAlignController::class.java).also { `when`(it.state).thenReturn(setup) }
    private val updates = MutableStateFlow<LyricOffsetUpdate>(LyricAlignUpdate.WaitingForAudio)
    private val aligner = mock(LyricAligner::class.java) { call ->
        if (call.method.name == "measureOffset") updates else flowOf(LyricAlignUpdate.Idle)
    }

    /** 用户给这首歌存过 300，歌词来源自带 1000 */
    private val song = SongItem(1L, "song", "artist", "album", 1L, 60_000L, null, userLyricOffsetMs = 300L)
    private val offset = LyricBehaviorSheetState(song.userLyricOffsetMs)
    private val lyrics = buildNowPlayingFastLyricsState("[00:01.00]晴天\n[00:03.00]花海", null, null)
    private var shown by mutableStateOf(true)
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }
    private val page get() = owner.lifecycle
    private val commits = ArrayList<Long>()

    @Test
    fun `the scale moves to the offset that matches the singing`() {
        showControls()
        button(CoreCommonR.string.lyric_offset_calibrate).performClick()
        text(CoreCommonR.string.lyric_word_alignment_waiting).assertIsDisplayed()

        updates.value = LyricAlignUpdate.Listening(0.4f)
        composeRule.waitForIdle()
        button(CoreCommonR.string.action_cancel).assertIsDisplayed()

        // 总的偏移 -6210，减去来源自带的 1000，再落到最近的一格；常用范围只到 -5000
        updates.value = LyricOffsetUpdate.Measured(-6_210L)
        composeRule.waitForIdle()

        assertEquals(-7_200L, offset.currentOffset)
        assertEquals(listOf(-7_200L), commits)
        text(CoreCommonR.string.lyric_offset_calibrated).assertIsDisplayed()
        button(CoreCommonR.string.lyric_offset_calibrate).assertIsDisplayed()

        composeRule.runOnIdle { offset.setSliderValue(100f) }
        text(CoreCommonR.string.lyric_offset_calibrate_desc).assertIsDisplayed()
    }

    @Test
    fun `tuning by hand while it listens is not overwritten`() {
        showControls()
        button(CoreCommonR.string.lyric_offset_calibrate).performClick()
        composeRule.runOnIdle { offset.setSliderValue(100f) }
        updates.value = LyricOffsetUpdate.Measured(-6_210L)
        composeRule.waitForIdle()

        assertEquals(100L, offset.currentOffset)
        assertTrue(commits.isEmpty())
        button(CoreCommonR.string.lyric_offset_calibrate).assertIsDisplayed()
    }

    @Test
    fun `cancelling keeps the offset and a song that does not fit says so`() {
        showControls()
        button(CoreCommonR.string.lyric_offset_calibrate).performClick()
        button(CoreCommonR.string.action_cancel).performClick()
        updates.value = LyricOffsetUpdate.Measured(0L)
        composeRule.waitForIdle()
        text(CoreCommonR.string.lyric_offset_calibrate_desc).assertIsDisplayed()

        updates.value = LyricOffsetUpdate.Uneven
        button(CoreCommonR.string.lyric_offset_calibrate).performClick()
        text(CoreCommonR.string.lyric_offset_uneven).assertIsDisplayed()

        assertEquals(300L, offset.currentOffset)
        assertTrue(commits.isEmpty())
    }

    @Test
    fun `it pauses while the page is in the background and goes on afterwards`() {
        showControls()
        button(CoreCommonR.string.lyric_offset_calibrate).performClick()
        composeRule.runOnIdle { assertEquals(1, updates.subscriptionCount.value) }

        composeRule.runOnIdle { page.currentState = Lifecycle.State.CREATED }
        composeRule.runOnIdle { assertEquals(0, updates.subscriptionCount.value) }
        updates.value = LyricOffsetUpdate.Measured(1_000L)
        composeRule.runOnIdle { assertTrue(commits.isEmpty()) }

        composeRule.runOnIdle { page.currentState = Lifecycle.State.RESUMED }
        composeRule.waitForIdle()

        assertEquals(0L, offset.currentOffset)
        button(CoreCommonR.string.lyric_offset_calibrate).assertIsDisplayed()
    }

    @Test
    fun `without the model it offers the download and goes on once it is there`() {
        setup.value = LyricAlignSetup(install = KaraokeInstallState.NotInstalled)
        updates.value = LyricAlignUpdate.Idle
        showControls()
        button(CoreCommonR.string.lyric_offset_calibrate).performClick()
        text(CoreCommonR.string.lyric_offset_calibrate_model).assertIsDisplayed()
        button(CoreCommonR.string.karaoke_download).performClick()
        composeRule.runOnIdle { verify(controller).download() }

        setup.value = LyricAlignSetup(install = KaraokeInstallState.Installed)
        updates.value = LyricOffsetUpdate.Measured(1_000L)
        composeRule.waitForIdle()

        assertEquals(0L, offset.currentOffset)
    }

    @Test
    fun `the row is only there when it can do something`() {
        showControls()
        button(CoreCommonR.string.lyric_offset_calibrate).assertIsDisplayed()

        setup.value = LyricAlignSetup(supported = false)
        button(CoreCommonR.string.lyric_offset_calibrate).assertDoesNotExist()
        setup.value = LyricAlignSetup()
        button(CoreCommonR.string.lyric_offset_calibrate).assertIsDisplayed()

        shown = false
        button(CoreCommonR.string.lyric_offset_calibrate).assertDoesNotExist()
        assertFalse(NowPlayingWordAlignment(song, lyrics.lyrics.map { it.copy(startTimeMs = 0L, endTimeMs = 0L) }, { 0L }) { null }.hasOffset)
    }

    @Test
    fun `every outcome has its own words`() {
        val ready = setup.value
        mapOf(
            LyricAlignUpdate.NoMatch to CoreCommonR.string.lyric_offset_no_match,
            LyricAlignUpdate.Failed to CoreCommonR.string.lyric_offset_failed,
            LyricAlignUpdate.UnsupportedLyrics to CoreCommonR.string.lyric_word_alignment_language,
            LyricOffsetUpdate.Uneven to CoreCommonR.string.lyric_offset_uneven
        ).forEach { (update, words) -> assertEquals(words, offsetCalibrationStatus(ready, update).text) }
        val listening = LyricAlignUpdate.Listening(0.4f)
        assertEquals(progressStatus(listening), offsetCalibrationStatus(ready, listening))

        val missing = offsetCalibrationStatus(LyricAlignSetup(install = KaraokeInstallState.NotInstalled), LyricAlignUpdate.Idle)
        assertEquals(listOf(WordAlignmentAction.DOWNLOAD, WordAlignmentAction.IMPORT), missing.actions)
        assertNull(LyricOffsetCalibrationState().shownFor(0L))
    }

    private fun showControls() {
        composeRule.runOnUiThread { page.currentState = Lifecycle.State.RESUMED }
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                val alignment = rememberNowPlayingWordAlignment(song, lyrics.lyrics, 1_300L) { aligner }
                LyricOffsetControls(offset, onCommit = { commits += offset.currentOffset }) { onCalibrated ->
                    LyricOffsetCalibration(controller, ShownLyrics(lyrics, 1_300L, alignment).takeIf { shown }, song, offset, onCalibrated)
                }
            }
        }
        composeRule.waitUntil(10_000L) { org.mockito.Mockito.mockingDetails(aligner).invocations.isNotEmpty() }
    }

    private fun button(label: Int) = composeRule.onNodeWithText(application.getString(label))

    private fun text(label: Int) = composeRule.onNodeWithText(application.getString(label))
}
