package moe.ouom.neriplayer.ui.screen

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.ui.screen.download.DownloadProgressScreen
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadProgressWaitingTaskTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun lastTaskRetainsSongRowAndActionsThroughoutNetworkAndHostWaits() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val track = SongItem(
            id = 99182741L, name = "waiting-task-regression", artist = "test",
            album = "netease", albumId = 0, durationMs = 1000, coverUrl = null
        )
        val store = GlobalDownloadManager.taskStore
        val attempt = store.ensureDownloadTasks(listOf(track)).getValue(track.stableKey())
        try {
            composeRule.setContent {
                MaterialTheme {
                    DownloadProgressScreen(onBack = {}, listState = rememberLazyListState())
                }
            }
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                composeRule.onAllNodesWithText(track.name).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(track.name).assertIsDisplayed()
            composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.download_cancel_download))
                .assertIsDisplayed()
            // 歌名不会随任务状态变更，等到新阶段真正显示再检查同一行的操作
            fun awaitStatus(vararg labels: Int) {
                val status = composeRule.onNode(labels.map { hasText(context.getString(it)) }.reduce { a, b -> a or b })
                composeRule.waitUntil(timeoutMillis = 10_000L) { status.isDisplayed() }
                status.assertIsDisplayed()
            }

            for ((stage, label) in listOf(
                DownloadStage.WAITING_HOST to CoreCommonR.string.download_waiting_host,
                DownloadStage.WAITING_DELETE_CLEANUP to CoreCommonR.string.download_waiting_delete_cleanup,
                DownloadStage.WAITING_RETRY to CoreCommonR.string.download_waiting_retry
            )) {
                composeRule.runOnIdle {
                    val progress = DownloadProgress(
                        songKey = track.stableKey(), songId = track.id, fileName = "test.mp3",
                        bytesRead = 0L, totalBytes = 0L, speedBytesPerSec = 0L,
                        stage = stage, attemptId = attempt
                    )
                    assertTrue(store.restoreProgress(progress))
                }
                awaitStatus(label)
                composeRule.onNodeWithText(track.name).assertIsDisplayed()
            }
            composeRule.runOnIdle {
                val task = store.currentTasks().single {
                    it.song.stableKey() == track.stableKey() && it.attemptId == attempt
                }
                store.applyWaitingNetworkStatus(listOf(task))
            }
            // 模拟器有时只连着移动数据，这时同一个状态写的是等待 Wi-Fi
            awaitStatus(
                CoreCommonR.string.download_waiting_network_recovery, CoreCommonR.string.download_waiting_wifi
            )
            composeRule.onNodeWithText(track.name).assertIsDisplayed()
            composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.download_resume))
                .assertIsDisplayed()
            composeRule.runOnIdle {
                assertTrue(store.updateTaskStatus(track.stableKey(), DownloadStatus.QUEUED, attempt))
            }
            awaitStatus(CoreCommonR.string.download_queued_status)
            composeRule.onNodeWithText(track.name).assertIsDisplayed()
        } finally {
            store.removeDownloadTask(track.stableKey(), attempt)
        }
    }
}
