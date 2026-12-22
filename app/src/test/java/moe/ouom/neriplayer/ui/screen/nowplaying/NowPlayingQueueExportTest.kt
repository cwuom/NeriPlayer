package moe.ouom.neriplayer.ui.screen.nowplaying

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueDisplayItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult
import moe.ouom.neriplayer.ui.feedback.NeriOverlaySnackbarHost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/** 确认导出后播放列表立刻关闭，这时歌单往往还没写完 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = QueueExportTestApplication::class, qualifiers = "w390dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowPlayingQueueExportTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val songs = (1..3).map { song(it) }
    private var originalProcessName: String? = null

    @Before
    fun prepareContainer() {
        originalProcessName = application.applicationInfo.processName
        application.applicationInfo.processName = Application.getProcessName()
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
    }

    @After
    fun restoreProcessName() {
        application.applicationInfo.processName = originalProcessName
    }

    @Test
    fun `a slow export to a new playlist is reported on the page behind the closed queue`() {
        val storage = CompletableDeferred<LocalPlaylist>()
        val repository = mock(LocalPlaylistRepository::class.java)
        runBlocking {
            doAnswer { storage.awaitFrom(it.rawArguments.last()) }
                .`when`(repository).createPlaylistWithSongs("Jay", songs)
        }
        showExportSheet(repository, emptyList())

        composeRule.onNode(hasSetTextAction()).performTextInput("Jay")
        composeRule.onNodeWithText(string(CoreCommonR.string.playlist_create_and_export)).performClick()
        confirmExport()
        storage.complete(LocalPlaylist(id = 7, name = "Jay", songs = songs.toMutableList()))

        composeRule.onNodeWithText(successMessage("Jay")).assertIsDisplayed()
    }

    @Test
    fun `a slow export to an existing playlist is reported on the page behind the closed queue`() {
        val target = LocalPlaylist(id = 9, name = "Sleep")
        val storage = CompletableDeferred<LocalPlaylistSongAddResult>()
        val repository = mock(LocalPlaylistRepository::class.java)
        runBlocking {
            doAnswer { storage.awaitFrom(it.rawArguments.last()) }
                .`when`(repository).addSongsToPlaylistWithResult(target.id, songs)
        }
        showExportSheet(repository, listOf(target))

        composeRule.onNodeWithText(target.name).performClick()
        confirmExport()
        storage.complete(LocalPlaylistSongAddResult(songs))

        composeRule.onNodeWithText(successMessage(target.name)).assertIsDisplayed()
    }

    @Test
    fun `a failed export is reported on the page behind the closed queue`() {
        val target = LocalPlaylist(id = 9, name = "Sleep")
        val storage = CompletableDeferred<LocalPlaylistSongAddResult>()
        val repository = mock(LocalPlaylistRepository::class.java)
        runBlocking {
            doAnswer { storage.awaitFrom(it.rawArguments.last()) }
                .`when`(repository).addSongsToPlaylistWithResult(target.id, songs)
        }
        showExportSheet(repository, listOf(target))

        composeRule.onNodeWithText(target.name).performClick()
        confirmExport()
        storage.completeExceptionally(IllegalStateException("disk full"))

        composeRule.onNodeWithText(string(CoreCommonR.string.playlist_export_failed)).assertIsDisplayed()
    }

    @Test
    fun `a page without its own snackbar falls back to the global feedback`() {
        val target = LocalPlaylist(id = 9, name = "Sleep")
        val storage = CompletableDeferred<LocalPlaylistSongAddResult>()
        val repository = mock(LocalPlaylistRepository::class.java)
        runBlocking {
            doAnswer { storage.awaitFrom(it.rawArguments.last()) }
                .`when`(repository).addSongsToPlaylistWithResult(target.id, songs)
        }
        showExportSheet(repository, listOf(target), pageHasSnackbar = false)

        composeRule.onNodeWithText(target.name).performClick()
        confirmExport()
        storage.complete(LocalPlaylistSongAddResult(songs))
        composeRule.waitForIdle()

        assertEquals(successMessage(target.name), ShadowToast.getTextOfLatestToast())
    }

    /** JVM 上没有 AndroidKeyStore，真实仓库会拒绝写入，正好走完整个播放列表的失败路径 */
    @Test
    fun `a write the storage refuses is reported after the whole queue closes`() {
        val display = songs.mapIndexed { index, song -> PlayerQueueDisplayItem(index, song) }
        var queueVisible by mutableStateOf(true)
        composeRule.setContent {
            val scope = rememberCoroutineScope()
            val host = remember { SnackbarHostState() }
            MaterialTheme {
                Box(Modifier.fillMaxSize()) {
                    if (queueVisible) {
                        NowPlayingQueueSheet(
                            displayedQueueItems = display,
                            currentIndexInDisplay = 0,
                            offlineMode = true,
                            allowQueueReorder = false,
                            onDismissRequest = { queueVisible = false },
                            exportFeedback = QueueExportFeedback(scope, host)
                        )
                    }
                    NeriOverlaySnackbarHost(host)
                }
            }
        }

        composeRule.onNodeWithText(songs.first().name).performTouchInput { longClick() }
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_select_all)).performClick()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.cd_export_playlist)).performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput("Jay")
        composeRule.onNodeWithText(string(CoreCommonR.string.playlist_create_and_export)).performClick()
        confirmExport()

        val failure = string(CoreCommonR.string.playlist_export_failed)
        composeRule.waitUntil(ReportTimeoutMs) {
            composeRule.onAllNodesWithText(failure).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(failure).assertIsDisplayed()
        assertFalse("the queue closes as soon as the export is confirmed", queueVisible)
    }

    private fun showExportSheet(
        repository: LocalPlaylistRepository,
        playlists: List<LocalPlaylist>,
        pageHasSnackbar: Boolean = true
    ) {
        var queueVisible by mutableStateOf(true)
        composeRule.setContent {
            val pageScope = rememberCoroutineScope()
            val host = remember { SnackbarHostState() }
            MaterialTheme {
                Box(Modifier.fillMaxSize()) {
                    if (queueVisible) {
                        NowPlayingQueueExportSheet(
                            songs = songs,
                            playlists = playlists,
                            repository = repository,
                            scope = rememberCoroutineScope(),
                            feedback = if (pageHasSnackbar) QueueExportFeedback(pageScope, host) else null,
                            onDismissRequest = {},
                            onExported = { queueVisible = false }
                        )
                    }
                    NeriOverlaySnackbarHost(host)
                }
            }
        }
    }

    private fun confirmExport() {
        composeRule.onNodeWithText(string(CoreCommonR.string.playlist_batch_export_confirm_button)).performClick()
        composeRule.waitForIdle()
    }

    private fun string(id: Int): String = application.getString(id)

    private fun successMessage(playlist: String): String = application.resources.getQuantityString(
        AppR.plurals.playlist_batch_export_success, songs.size, songs.size, playlist
    )

    private fun song(id: Int) = SongItem(
        id = id.toLong(),
        name = "Track $id",
        artist = "Artist",
        album = "Album",
        albumId = 1,
        durationMs = 180_000,
        coverUrl = null
    )
}

/** 让 mock 的挂起函数停在 [this] 上，页面关闭时会像真实写入一样收到取消 */
private fun <T> CompletableDeferred<T>.awaitFrom(continuation: Any): Any? {
    val pending: suspend () -> T = { await() }
    @Suppress("UNCHECKED_CAST")
    return pending.startCoroutineUninterceptedOrReturn(continuation as Continuation<T>)
}

private const val ReportTimeoutMs = 10_000L

class QueueExportTestApplication : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration = Configuration.Builder().build()
}
