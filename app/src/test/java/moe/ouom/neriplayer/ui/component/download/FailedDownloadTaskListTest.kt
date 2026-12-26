package moe.ouom.neriplayer.ui.component.download

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class FailedDownloadTaskListTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `a thousand failures only build the rows on screen and stay reachable`() {
        val tasks = List(1_000) { index -> failed(index) }
        composeRule.setContent {
            MaterialTheme { FailedDownloadTaskList(tasks = tasks, onRetry = {}, onClearFailed = {}) }
        }

        val built = composeRule.onAllNodes(songRows, useUnmergedTree = true).fetchSemanticsNodes().size
        assertTrue("built rows: $built", built in 1..30)

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("song-999"))
        composeRule.onNodeWithText("song-999").assertIsDisplayed()
    }

    private val songRows = SemanticsMatcher("is a song title") { node ->
        hasText("song-", substring = true).matches(node)
    }

    private fun failed(index: Int) = DownloadTask(
        song = SongItem(
            id = index + 1L, name = "song-$index", artist = "artist", album = "netease", albumId = 0L,
            durationMs = 1_000L, coverUrl = null
        ),
        progress = null,
        status = DownloadStatus.FAILED,
        attemptId = 1L
    )
}
