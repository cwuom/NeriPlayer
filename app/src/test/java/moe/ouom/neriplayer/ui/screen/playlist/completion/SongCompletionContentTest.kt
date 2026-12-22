package moe.ouom.neriplayer.ui.screen.playlist.completion

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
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
        val coordinator = show(FakePorts().apply { gate = CompletableDeferred() }, listOf(video(1), cloudSong(2), cloudSong(3)))

        startButton(1).assertIsEnabled()
        composeRule.onNodeWithText(text(R.string.song_completion_scope_all, 3)).performClick()
        startButton(3).assertIsEnabled()

        val parts = listOf(R.string.song_completion_part_names, R.string.song_completion_part_cover, R.string.song_completion_part_lyrics)
        parts.forEach { composeRule.onNodeWithText(text(it)).performScrollTo().assertIsOn().performClick() }
        composeRule.onNodeWithText(text(R.string.song_completion_part_lyrics_desc)).assertIsDisplayed()
        startButton(3).assertIsNotEnabled()
        composeRule.onNodeWithText(text(R.string.song_completion_part_cover)).performClick()
        startButton(3).performClick()

        composeRule.onNodeWithText(text(R.string.song_completion_analyzing, 2, 3)).assertIsDisplayed()
        assertEquals(setOf(SongCompletionPart.COVER), coordinator.session.value?.options?.parts)
        composeRule.onNodeWithText(text(R.string.song_completion_stop_analyzing)).performClick()
        composeRule.onNodeWithText(text(R.string.song_completion_stopped)).assertIsDisplayed()
        composeRule.onNodeWithText(text(CoreCommonR.string.action_cancel)).performClick()
        startButton(3).assertIsDisplayed()
    }

    @Test
    fun `a match can be checked, changed and saved`() {
        val ports = FakePorts(
            tracks = { listOf(track(), track("七里香", EditableLyricMatchConfidence.LOW)) },
            lyrics = { listOf(lyrics("[00:01.00]${it.title}第一句", timelineFits = false)) }
        )
        val coordinator = show(ports, listOf(video(1, "原来的标题"), video(2, "另一个")))
        startButton(2).performClick()

        composeRule.onNodeWithText(text(R.string.song_completion_original_title, "原来的标题")).assertIsDisplayed().performClick()
        composeRule.onNodeWithText("晴天第一句").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.song_completion_timeline_shifted)).assertIsDisplayed()
        composeRule.onNodeWithText("七里香").performScrollTo().performClick()
        composeRule.onNodeWithText("七里香第一句").performScrollTo().assertIsDisplayed()

        saveButton(2).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("七里香", "晴天"), ports.written.map { it.second.title })
        composeRule.onNodeWithText(application.resources.getQuantityString(R.plurals.song_completion_saved_count, 2, 2)).assertIsDisplayed()
        composeRule.onNodeWithText(text(CoreCommonR.string.action_done)).performClick()
        assertTrue(closed)
        assertEquals(SongCompletionStage.FINISHED, coordinator.session.value?.stage)
    }

    @Test
    fun `a song with nothing to fill in can be opened to try another one`() {
        val ports = FakePorts(
            tracks = { listOf(track(), track("七里香")) },
            lyrics = { if (it.title == "七里香") listOf(lyrics("[00:01.00]七里香第一句")) else emptyList() }
        ).apply { options = SongCompletionOptions(parts = setOf(SongCompletionPart.LYRICS)) }
        show(ports, listOf(video(1, "原来的标题")))
        startButton(1).performClick()

        composeRule.onNodeWithText(text(R.string.song_completion_other_tracks)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText("七里香").performScrollTo().performClick()
        composeRule.onNodeWithText("七里香第一句").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `leaving a song out shows it unchanged and lowers the count`() {
        show(FakePorts(), listOf(video(1, "原来的标题"), video(2, "另一个")))
        startButton(2).performClick()
        saveButton(2).assertIsEnabled()

        composeRule.onAllNodes(isToggleable())[0].performClick()
        composeRule.onNodeWithText("原来的标题").assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.song_completion_phase_ready, "晴天 - 周杰伦")).assertIsDisplayed()
        saveButton(1).assertIsEnabled()
        composeRule.onNodeWithText(text(CoreCommonR.string.action_select_all)).performClick()
        composeRule.onNodeWithText(text(CoreCommonR.string.action_deselect_all)).performClick()
        saveButton(0).assertIsNotEnabled()
    }

    @Test
    fun `the open page follows changes that stay in the same step`() {
        val hearing = CompletableDeferred<Unit>()
        val ports = FakePorts(listens = true, timing = { SongLyricTiming.NoMatch }).apply {
            options = SongCompletionOptions(timeWords = true)
            this.hearing = hearing
        }
        val coordinator = show(ports, listOf(video(1, "原来的标题")))
        startButton(1).performClick()
        composeRule.onNodeWithText(text(R.string.song_completion_phase_listening)).assertIsDisplayed()
        composeRule.runOnIdle { coordinator.setParallelism(3) }
        composeRule.onNodeWithText(text(R.string.song_completion_parallelism, 3)).assertIsDisplayed()

        hearing.complete(Unit)
        composeRule.onNodeWithText("晴天").assertIsDisplayed()
        composeRule.runOnIdle { coordinator.setAllSelected(false) }
        composeRule.onNodeWithText("原来的标题").assertIsDisplayed()
    }

    @Test
    fun `saving shows a song the way it will be stored`() {
        val ports = FakePorts()
        val coordinator = show(ports, listOf(video(1, "只要歌词"), video(2, "都要")))
        startButton(2).performClick()
        composeRule.runOnIdle {
            coordinator.setSelected(video(1).stableKey(), SongCompletionPart.NAMES, false)
            coordinator.setSelected(video(1).stableKey(), SongCompletionPart.COVER, false)
        }
        ports.gate = CompletableDeferred()
        saveButton(2).performClick()

        composeRule.onNodeWithText("只要歌词").assertIsDisplayed()
        composeRule.onNodeWithText("晴天 - 周杰伦").assertIsDisplayed()
        ports.gate?.complete(Unit)
    }

    @Test
    fun `failed songs are listed and can be tried again`() {
        val ports = FakePorts().apply { failing += 2L }
        show(ports, listOf(video(1), video(2, "存不了的歌")))
        startButton(2).performClick()
        saveButton(2).performClick()

        composeRule.onNodeWithText(text(R.string.song_completion_phase_failed)).assertIsDisplayed()
        composeRule.onNodeWithText("存不了的歌").assertIsDisplayed()
        ports.failing.clear()
        composeRule.onNodeWithText(text(R.string.local_curation_retry_failed)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(text(R.string.song_completion_phase_failed)).assertDoesNotExist()
        assertEquals(listOf(1L, 2L), ports.written.map { it.first })
    }

    @Test
    fun `progress shows the songs in hand and every outcome`() {
        val items = SongCompletionPhase.entries.mapIndexed { index, phase ->
            SongCompletionItem("$index", video(index.toLong(), "歌$index"), phase, tracks = listOf(track("找到的歌")))
        }
        val session = SongCompletionSession(1, SongCompletionOptions(), SongCompletionStage.ANALYZING, items, recent = items.map { it.key })
        val coordinator = SongCompletionCoordinator(FakePorts(), CoroutineScope(Dispatchers.Unconfined))
        composeRule.setContent { SongCompletionProgressContent(session, saving = false, coordinator) }

        composeRule.onNodeWithText(text(R.string.song_completion_analyzing, 5, 10)).assertIsDisplayed()
        composeRule.onNodeWithText("50%").assertIsDisplayed()
        listOf(R.string.song_completion_phase_searching, R.string.song_completion_phase_listening, R.string.song_completion_phase_saving)
            .forEach { composeRule.onNodeWithText(text(it)).assertIsDisplayed() }
        composeRule.onNodeWithText(text(R.string.song_completion_stat_ready, 1)).assertIsDisplayed()
    }

    @Test
    fun `finished songs are still listed after the panel is closed and opened again`() {
        val waiting = CompletableDeferred<Unit>()
        val ports = FakePorts(
            tracks = { query -> if (query.title.startsWith("没有")) emptyList() else listOf(track(query.title.substringBefore("（"))) },
            lyrics = { emptyList() }
        )
        val coordinator = SongCompletionCoordinator(ports, CoroutineScope(Dispatchers.Unconfined))
        val songs = listOf(video(1, "晴天（现场）"), video(2, "没有结果"), video(3, "还在找"))
        var open by mutableStateOf(true)
        composeRule.setContent { if (open) Column { SongCompletionPanel(songs, coordinator) { open = false } } }
        ports.beforeTracks = { if (it.title == "还在找") waiting.await() }
        startButton(3).performClick()
        composeRule.onNodeWithText("晴天 - 周杰伦").assertIsDisplayed()

        composeRule.runOnIdle { open = false }
        composeRule.onNodeWithText("晴天 - 周杰伦").assertDoesNotExist()
        composeRule.runOnIdle { open = true }
        listOf("晴天 - 周杰伦", "没有结果", "还在找").forEach { composeRule.onNodeWithText(it).assertIsDisplayed() }

        // 边找边看分类，关掉再打开还停在这一类
        filterChip(R.string.song_completion_filter_rest, 1).performScrollTo().performClick()
        composeRule.onNodeWithText("没有结果").assertIsDisplayed()
        composeRule.onNodeWithText("晴天 - 周杰伦").assertDoesNotExist()
        composeRule.runOnIdle { open = false }
        composeRule.runOnIdle { open = true }
        composeRule.onNodeWithText("晴天 - 周杰伦").assertDoesNotExist()
        filterChip(R.string.song_completion_filter_ready, 1).assertExists()
        waiting.complete(Unit)
        filterChip(R.string.song_completion_filter_ready, 2).assertExists()
    }

    @Test
    fun `the primary button gives way to the secondary one`() {
        assertEquals(1f, primaryShare(hasSecondary = false, hasPrimary = true))
        assertEquals(0f, primaryShare(hasSecondary = true, hasPrimary = false))
        assertTrue(primaryShare(hasSecondary = true, hasPrimary = true) in 0.5f..0.9f)
        assertEquals("both are fully visible side by side", 1f, buttonAlpha(share = 0.4f, settledShare = 0.4f))
        assertEquals("gone before its text is squeezed", 0f, buttonAlpha(share = 0.1f, settledShare = 0.4f))
    }

    private var closed = false

    private fun show(ports: FakePorts, songs: List<SongItem>): SongCompletionCoordinator {
        val coordinator = SongCompletionCoordinator(ports, CoroutineScope(Dispatchers.Unconfined))
        composeRule.setContent { Column { SongCompletionPanel(songs, coordinator) { closed = true } } }
        return coordinator
    }

    private fun filterChip(label: Int, count: Int) = composeRule.onNodeWithText("${text(label)} $count")

    private fun saveButton(count: Int) =
        composeRule.onNodeWithText(application.resources.getQuantityString(R.plurals.song_completion_save_count, count, count))

    private fun startButton(count: Int) = composeRule.onNodeWithText(
        "${text(R.string.song_completion_start)} · ${application.resources.getQuantityString(R.plurals.song_completion_song_count, count, count)}"
    )

    private fun text(id: Int, vararg arguments: Any) = application.getString(id, *arguments)
}
