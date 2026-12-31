package moe.ouom.neriplayer.ui.screen.podcast

import android.app.Application
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.ui.screen.playlist.detail.SongCaption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h891dp-mdpi")
class PodcastCaptionsTest {
    @get:Rule
    val rule = createComposeRule()

    private val written = ArrayList<Long>()
    private val shown = mutableStateOf(episodes(1L..PAGE))
    private val list = LazyListState()

    private fun show() = rule.setContent {
        val programs = shown.value
        val captions = rememberPodcastCaptions(programs) { _, _, program ->
            written += program.id
            SongCaption("caption ${program.id}")
        }
        LazyColumn(Modifier.height(600.dp), list) {
            items(programs, key = { it.songId }) { Text(captions(it.songId)?.text.orEmpty(), Modifier.height(60.dp)) }
        }
    }

    @Test
    fun onlyEpisodesThatComeIntoViewAreWrittenAndEachOnce() {
        show()
        rule.onNodeWithText("caption 1").assertIsDisplayed()
        assertTrue("a page of $PAGE must not be written at once: ${written.size}", written.size <= ROWS_NEAR_THE_SCREEN)

        repeat(4) { page -> shown.value = episodes(1L..PAGE * (page + 2)); rule.waitForIdle() }
        assertTrue("more pages must not write the first ones again: ${written.size}", written.size <= ROWS_NEAR_THE_SCREEN)

        rule.runOnIdle { runBlocking { list.scrollToItem(120) } }
        rule.onNodeWithText("caption 121").assertIsDisplayed()
        rule.runOnIdle { runBlocking { list.scrollToItem(0) } }
        rule.onNodeWithText("caption 1").assertIsDisplayed()
        assertEquals("coming back must not write again", written.distinct(), written)
    }

    @Test
    fun aChangedEpisodeIsWrittenAnew() {
        show()
        rule.waitForIdle()
        val before = written.count { it == 1L }
        shown.value = shown.value.map { if (it.id == 1L) it.copy(listenerCount = 9L) else it }
        rule.waitForIdle()
        assertEquals("a new play count has to show up", before + 1, written.count { it == 1L })
    }

    private fun episodes(ids: LongRange) = ids.map { NeteasePodcastProgram(id = it, songId = 1_000L + it, name = "Episode $it", radioName = "Podcast") }

    private companion object {
        const val PAGE = 60L

        /** 十行看得见，另外几行是列表提前备好的 */
        const val ROWS_NEAR_THE_SCREEN = 16
    }
}
