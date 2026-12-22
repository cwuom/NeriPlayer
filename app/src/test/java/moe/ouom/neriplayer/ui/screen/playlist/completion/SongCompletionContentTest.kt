package moe.ouom.neriplayer.ui.screen.playlist.completion

import android.app.Application
import androidx.compose.runtime.collectAsState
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp")
class SongCompletionContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `the setup follows the chosen scope and needs something to complete`() {
        var options by mutableStateOf(SongCompletionOptions())
        var started = false
        composeRule.setContent {
            SongCompletionConfigureContent(listOf(video(1), cloudSong(2), cloudSong(3)), options, { options = it }) { started = true }
        }

        startButton(1).assertIsEnabled()
        composeRule.onNodeWithText(text(R.string.song_completion_scope_all, 3)).performClick()
        assertEquals(SongCompletionScope.ALL_ONLINE, options.scope)
        startButton(3).performClick()
        assertTrue(started)

        listOf(R.string.song_completion_part_names, R.string.song_completion_part_cover, R.string.song_completion_part_lyrics)
            .forEach { composeRule.onNodeWithText(text(it)).performScrollTo().performClick() }
        assertTrue(options.parts.isEmpty())
        startButton(3).assertIsNotEnabled()
    }

    @Test
    fun `a match can be checked, changed and saved`() {
        val ports = FakePorts(
            tracks = { listOf(track(), track("七里香", EditableLyricMatchConfidence.LOW)) },
            lyrics = { listOf(lyrics("[00:01.00]${it.title}第一句", timelineFits = false)) }
        )
        val coordinator = SongCompletionCoordinator(ports, CoroutineScope(Dispatchers.Unconfined))
        coordinator.start(listOf(video(1, "原来的标题"), video(2, "另一个")), SongCompletionOptions())
        composeRule.setContent {
            val session by coordinator.session.collectAsState()
            session?.let { SongCompletionReviewContent(it, coordinator) }
        }

        composeRule.onNodeWithText(text(R.string.song_completion_original_title, "原来的标题")).assertIsDisplayed().performClick()
        composeRule.onNodeWithText("晴天第一句").assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.song_completion_timeline_shifted)).assertIsDisplayed()
        composeRule.onNodeWithText("七里香").performScrollTo().performClick()
        composeRule.onNodeWithText("七里香第一句").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText(application.resources.getQuantityString(R.plurals.song_completion_save_count, 2, 2)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("七里香", "晴天"), ports.written.map { it.second.title })
    }

    @Test
    fun `progress and results describe every song`() {
        val phases = SongCompletionPhase.entries.mapIndexed { index, phase ->
            SongCompletionItem("$index", video(index.toLong(), "歌$index"), phase, tracks = listOf(track("找到的歌")))
        }
        var stage by mutableStateOf(SongCompletionStage.ANALYZING)
        composeRule.setContent {
            val session = SongCompletionSession(1, SongCompletionOptions(), stage, phases)
            if (stage == SongCompletionStage.FINISHED) SongCompletionFinishedContent(session, {}, {})
            else SongCompletionProgressContent(session, saving = false, onStop = {})
        }

        composeRule.onNodeWithText(text(R.string.song_completion_analyzing, 6, 9)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.song_completion_phase_listening)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.song_completion_phase_ready, "找到的歌 - 周杰伦")).performScrollTo().assertIsDisplayed()

        stage = SongCompletionStage.FINISHED
        composeRule.onNodeWithText(text(R.string.song_completion_phase_failed)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.local_curation_retry_failed)).assertIsDisplayed()
    }

    private fun startButton(count: Int) = composeRule.onNodeWithText(
        "${text(R.string.song_completion_start)} · ${application.resources.getQuantityString(R.plurals.song_completion_song_count, count, count)}"
    )

    private fun text(id: Int, vararg arguments: Any) = application.getString(id, *arguments)
}
