package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import android.app.Application
import android.os.Looper
import androidx.compose.material3.Text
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

    private fun show(ready: () -> PlaylistSourceSyncManager?, load: () -> PlaylistSourceSyncManager?) = composeRule.setContent {
        val loaded = rememberPlaylistSourceSyncManager(ready, load)
        Text(if (loaded == null) "songs, sync not ready" else "songs, sync ready")
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
