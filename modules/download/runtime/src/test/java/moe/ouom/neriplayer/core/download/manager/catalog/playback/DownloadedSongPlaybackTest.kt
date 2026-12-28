package moe.ouom.neriplayer.core.download.manager.catalog.playback

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.state.DownloadedPlaybackRequestState
import moe.ouom.neriplayer.core.player.download.playback.AudioDownloadPlaybackCoordinator
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadedSongPlaybackTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val calls = ConcurrentLinkedQueue<Pair<String, Thread>>()
    private val harness = DownloadClearTestHarness(directory, object : DownloadedPlaybackHost {
        override val currentSong: SongItem? = null
        override fun playPlaylist(songs: List<SongItem>, startIndex: Int) {
            calls.add(songs[startIndex].name to Thread.currentThread())
        }
        override fun hydrateSongMetadata(originalSong: SongItem, updatedSong: SongItem) = Unit
    })
    private val main = ConcurrentLinkedQueue<Runnable>()
    private val resolver = StandardTestDispatcher()
    private val scope = CoroutineScope(resolver)
    private val requests = DownloadedPlaybackRequestState()
    private val playback by lazy {
        val manager = harness.manager
        val audio = buildAudioDownloadCollaborators()
        val local = mock(AudioDownloadPlaybackCoordinator::class.java) { "/music/ready.mp3" }
        DownloadCatalogPlayback(
            scope, audio.operationRegistry, { local }, manager.catalogPublication,
            audio.completedAudioReferenceRegistry, manager.downloadCancellation, requests,
            manager.downloadedSongBuilder, manager.downloadedSongCatalog, GlobalDownloadManagerCatalogPlaybackPort
        )
    }

    @Before
    fun setUp() {
        harness.setUp()
        Dispatchers.setMain(Executor { main.add(it) }.asCoroutineDispatcher())
    }

    @After
    fun tearDown() {
        try {
            scope.cancel()
            drainMain()
            resolver.scheduler.runCurrent()
        } finally {
            Dispatchers.resetMain()
            harness.tearDown()
        }
    }

    @Test
    fun `a new selection cancels the previous request and plays on the main thread`() {
        select("First")
        val first = scope.coroutineContext.job.children.single()
        select("Second")
        assertTrue(first.isCancelled)

        drainMain()

        assertEquals(listOf("Second" to Thread.currentThread()), calls.toList())
    }

    @Test
    fun `a resolved song cannot start after the selection changes before main dispatch`() {
        select("First")
        assertTrue(main.isNotEmpty())
        // 新请求已取得代次，但还没有替换旧任务
        requests.nextRequestGeneration()
        drainMain()

        assertTrue(calls.isEmpty())
    }

    private fun select(name: String) {
        val song = DownloadedSong(1L, name, "Artist", "Album", "/music/$name.mp3", 128L, 1L)
        playback.playDownloadedSongImpl(harness.context, song)
        resolver.scheduler.runCurrent()
    }

    private fun drainMain() {
        while (true) (main.poll() ?: return).run()
    }
}
