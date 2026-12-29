package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import android.app.Application
import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import moe.ouom.neriplayer.data.local.playlist.sourcesync.PlaylistSourceSyncManager
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class PlaylistSourceSyncManagerBindingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val manager = mock(PlaylistSourceSyncManager::class.java)

    @Test
    fun `the playlist is shown while the accounts are still being opened in the background`() {
        val opened = CountDownLatch(1)
        var onMainThread: Boolean? = null
        show(ready = { null }) {
            onMainThread = Looper.myLooper() == Looper.getMainLooper()
            opened.await()
            manager
        }

        composeRule.onNodeWithText("songs, sync not ready").assertExists()

        opened.countDown()
        composeRule.waitUntil(WAIT_MS) { composeRule.onAllNodesWithText("songs, sync ready").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(false, onMainThread)
    }

    @Test
    fun `the sync state is there from the first frame once the accounts are open`() {
        show(ready = { manager }) { error("it is open already") }

        composeRule.onNodeWithText("songs, sync ready").assertExists()
    }

    @Test
    fun `accounts that cannot be opened leave the playlist usable`() {
        val tried = CountDownLatch(1)
        show(ready = { null }) {
            tried.countDown()
            error("the keystore is broken")
        }

        composeRule.waitUntil(WAIT_MS) { tried.count == 0L }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("songs, sync not ready").assertExists()
    }

    @Test
    fun `opening the sync sheet again works after the accounts could not be opened at first`() {
        var broken = true
        val load = { if (broken) error("the keystore is not ready yet") else manager }
        var sheetOpen by mutableStateOf(true)
        composeRule.setContent {
            Text(if (rememberPlaylistSourceSyncAccess({ null }, load).manager == null) "button without sync" else "button with sync")
            if (sheetOpen) {
                val access = rememberPlaylistSourceSyncAccess({ null }, load)
                Text(if (access.failed) "sheet cannot open" else if (access.manager == null) "sheet waits" else "sheet with sync")
            }
        }
        waitForText("sheet cannot open")

        composeRule.runOnIdle { sheetOpen = false }
        composeRule.waitForIdle()
        broken = false
        composeRule.runOnIdle { sheetOpen = true }

        waitForText("sheet with sync")
        // 按钮一直留在页面上，没有重新打开过
        waitForText("button with sync")
    }

    private fun waitForText(text: String) =
        composeRule.waitUntil(WAIT_MS) { composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun show(ready: () -> PlaylistSourceSyncManager?, load: () -> PlaylistSourceSyncManager?) = composeRule.setContent {
        val loaded = rememberPlaylistSourceSyncAccess(ready, load).manager
        Text(if (loaded == null) "songs, sync not ready" else "songs, sync ready")
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
