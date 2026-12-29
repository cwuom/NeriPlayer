package moe.ouom.neriplayer.ui.component.download

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.player.download.network.currentDownloadParallelism
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.ui.screen.tab.DownloadManagerRule
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class BatchDownloadManagerSheetContentTest {
    @get:Rule(order = 0)
    val downloadManager = DownloadManagerRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Before
    @After
    fun forgetTasks() {
        val store = GlobalDownloadManager.taskStore
        store.downloadTasks.value.forEach { store.removeDownloadTask(it.song.stableKey()) }
    }

    @Test
    fun `failed songs are counted apart from the songs that still download`() {
        showSheet { listOf(task(1, DownloadStatus.DOWNLOADING), task(2, DownloadStatus.FAILED), task(3, DownloadStatus.FAILED)) }

        composeRule.onNodeWithText(count(AppR.plurals.download_tasks_count, 1)).assertExists()
        composeRule.onNodeWithText(count(AppR.plurals.download_failed_songs_count, 2)).assertExists()
    }

    @Test
    fun `a batch with only failures left still lists them`() {
        showSheet { listOf(task(1, DownloadStatus.FAILED), task(2, DownloadStatus.FAILED)) }

        // 标题和失败列表各写一次
        composeRule.onAllNodesWithText(count(AppR.plurals.download_failed_songs_count, 2)).assertCountEquals(2)
        composeRule.onNodeWithText("song-2").assertExists()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.download_no_tasks)).assertDoesNotExist()
    }

    @Test
    fun `a big batch shows only the songs that can really download at once`() {
        val shown = maxVisibleDownloadTaskCards(currentDownloadParallelism(context))
        showSheet { List(shown + 3) { index -> task(index + 1, DownloadStatus.DOWNLOADING) } }

        composeRule.onAllNodes(hasText("song-", substring = true)).assertCountEquals(shown)
    }

    @Test
    fun `the retry button starts the failed song again`() {
        // 目录被占用时，重新开始的下载只会排队等待，测试里不会真的去联网
        val busyFolder = runBlocking { ManagedDownloadDirectoryMutationFence.closeAndDrain() }
        busyFolder.use {
            GlobalDownloadManager.taskStore.ensureDownloadTasks(listOf(song(1)), status = DownloadStatus.FAILED)
            showSheet { GlobalDownloadManager.downloadTasks.collectAsState().value }
            composeRule.waitUntil(WAIT_LIMIT_MS) { retryButtons() == 1 }

            composeRule.onNode(retryButton).performClick()

            composeRule.waitUntil("the song is no longer listed as failed", WAIT_LIMIT_MS) { retryButtons() == 0 }
        }
    }

    private val retryButton = hasContentDescription(context.getString(CoreCommonR.string.download_resume))

    private fun retryButtons() = composeRule.onAllNodes(retryButton).fetchSemanticsNodes().size

    private fun showSheet(tasks: @Composable () -> List<DownloadTask>) {
        composeRule.setContent {
            MaterialTheme { BatchDownloadManagerSheet(downloadTasks = tasks(), onDismiss = {}) }
        }
        composeRule.waitForIdle()
    }

    private fun count(plural: Int, songs: Int) = context.resources.getQuantityString(plural, songs, songs)

    private fun task(id: Int, status: DownloadStatus) = DownloadTask(
        song = song(id),
        progress = DownloadProgress(
            songKey = song(id).stableKey(),
            songId = id.toLong(),
            fileName = "song-$id.flac",
            bytesRead = 512L,
            totalBytes = 1_024L,
            speedBytesPerSec = 64L
        ).takeIf { status == DownloadStatus.DOWNLOADING },
        status = status
    )

    private fun song(id: Int) = SongItem(
        id = id.toLong(), name = "song-$id", artist = "artist", album = "netease", albumId = 0L,
        durationMs = 1_000L, coverUrl = null
    )

    private companion object {
        const val WAIT_LIMIT_MS = 10_000L
    }
}
