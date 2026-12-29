package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType.NETEASE_PLAYLIST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class PlaylistSourceCandidateLoadsTest {
    private val loads = PlaylistSourceCandidateLoads()

    @Test
    fun `leaving a tab that is still loading does not end the loading of the next one`() = runTest {
        val slowNetease = CompletableDeferred<Unit>()
        val bili = CompletableDeferred<Unit>()
        // 网络请求取消以后还要等它自己结束
        val first = launch { loads.load(NETEASE_PLAYLIST) { type -> withContext(NonCancellable) { slowNetease.await() }; listOf(candidate(type)) } }
        runCurrent()
        first.cancel()
        val second = launch { loads.load(BILIBILI_FAVORITE_FOLDER) { type -> bili.await(); listOf(candidate(type)) } }
        runCurrent()

        slowNetease.complete(Unit)
        runCurrent()
        assertTrue("the folders are still on their way", loads.isLoading(BILIBILI_FAVORITE_FOLDER))
        assertFalse(loads.isLoading(NETEASE_PLAYLIST))

        bili.complete(Unit)
        second.join()
        assertFalse(loads.isLoading(BILIBILI_FAVORITE_FOLDER))
        assertEquals(listOf(candidate(BILIBILI_FAVORITE_FOLDER)), loads.candidates(BILIBILI_FAVORITE_FOLDER))
    }

    @Test
    fun `coming back to a tab waits for its new request and ignores the failure of the old one`() = runTest {
        val old = CompletableDeferred<Unit>()
        val new = CompletableDeferred<Unit>()
        val first = launch { loads.load(NETEASE_PLAYLIST) { withContext(NonCancellable) { old.await() }; throw IOException("closed") } }
        runCurrent()
        first.cancel()
        val second = launch { loads.load(NETEASE_PLAYLIST) { type -> new.await(); listOf(candidate(type)) } }
        runCurrent()

        old.complete(Unit)
        runCurrent()
        assertTrue(loads.isLoading(NETEASE_PLAYLIST))
        assertNull(loads.error(NETEASE_PLAYLIST))

        new.complete(Unit)
        second.join()
        assertEquals(listOf(candidate(NETEASE_PLAYLIST)), loads.candidates(NETEASE_PLAYLIST))
    }

    @Test
    fun `a failed tab shows its own error and can be loaded again`() = runTest {
        loads.load(NETEASE_PLAYLIST) { throw IOException("offline") }
        assertNotNull(loads.error(NETEASE_PLAYLIST))
        assertNull(loads.error(BILIBILI_FAVORITE_FOLDER))
        assertFalse(loads.isLoading(NETEASE_PLAYLIST))

        loads.load(NETEASE_PLAYLIST) { listOf(candidate(it)) }
        assertNull(loads.error(NETEASE_PLAYLIST))
        loads.load(NETEASE_PLAYLIST) { error("already loaded") }
        assertEquals(1, loads.candidates(NETEASE_PLAYLIST).size)
    }

    private fun candidate(type: PlaylistSyncSourceType) = PlaylistSyncSourceCandidate(type, remoteId = 1L, displayName = "Playlist")
}
