package moe.ouom.neriplayer.ui.screen.download

import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility.ClearPhase
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.ui.screen.tab.DownloadManagerRule
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class DownloadProgressClearButtonTest {
    @get:Rule(order = 0)
    val downloadManager = DownloadManagerRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val clearing = DownloadAdmissionGate().beginClear()
    private val visibility = GlobalDownloadManager.downloadClear.visibility

    @Before
    fun forgetTasks() {
        val store = GlobalDownloadManager.taskStore
        store.downloadTasks.value.forEach { store.removeDownloadTask(it.song.stableKey()) }
    }

    @After
    fun finishClearing() = visibility.finish(clearing)

    @Test
    fun `clearing cannot be started again while the last one still removes files`() {
        // 任务已经清完，只剩后台删文件：页面看着空了，这时再清一次会和上一轮撞上
        visibility.begin(clearing)
        visibility.update(
            clearing, ClearPhase.PURGING, completedSteps = 4, affectedItemCount = 3,
            completedItemCount = 3, totalItemCount = 3
        )
        composeRule.setContent {
            MaterialTheme { DownloadProgressScreen(onBack = {}, listState = rememberLazyListState()) }
        }
        composeRule.waitUntil(WAIT_LIMIT_MS) {
            composeRule.onAllNodesWithText(text(CoreCommonR.string.download_clear_background_cleanup))
                .fetchSemanticsNodes().isNotEmpty()
        }
        clearButton().assertIsNotEnabled()

        visibility.finish(clearing)
        composeRule.waitForIdle()
        clearButton().assertIsEnabled().performClick()
        composeRule.onNodeWithText(text(CoreCommonR.string.download_clear_confirm_title)).assertExists()
    }

    private fun clearButton() =
        composeRule.onNodeWithContentDescription(text(CoreCommonR.string.download_clear_completed))

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Application>().getString(id)

    private companion object {
        const val WAIT_LIMIT_MS = 10_000L
    }
}
