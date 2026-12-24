package moe.ouom.neriplayer.ui.screen.server

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en")
class ServerSimilarSongsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val profileId = "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791"
    private val played = mutableListOf<List<String>>()
    private val messages = mutableListOf<String>()
    private val commands = MutableSharedFlow<PlaybackCommand>(extraBufferCapacity = 8)
    private var pending: PendingServerPlayback? = null

    private fun song(id: String) = ServerSongRef(profileId, id).let { ref ->
        SongItem(ref.numericId, id, "", "", 0L, 1L, null, mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)
    }

    private fun TestScope.similar(page: CoroutineScope = this, load: suspend (String, String) -> List<SongItem>): ServerSimilarSongs {
        val shared = pending ?: PendingServerPlayback(this, commands).also { pending = it }
        return ServerSimilarSongs(page, context.resources, { profile, id, _ -> load(profile, id) }, { load(it.profileId, it.id) },
            { songs -> played += songs.map { it.name } }, shared) { messages += it }
    }

    @Test
    fun `the chosen song plays first and is not repeated`() = runTest(UnconfinedTestDispatcher()) {
        similar { profile, id ->
            assertEquals(profileId to "a", profile to id)
            listOf(song("b"), song("a"), song("c"))
        }.play(song("a"))
        assertEquals(listOf(listOf("a", "b", "c")), played)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `playback is left alone when the server knows nothing similar or fails`() = runTest(UnconfinedTestDispatcher()) {
        similar { _, _ -> emptyList() }.play(song("a"))
        similar { _, _ -> listOf(song("a")) }.play(song("a"))
        similar { _, _ -> throw SubsonicException.protocol(50) }.play(ServerAlbum(profileId, "album", "Album", "", null, 1))
        assertTrue(played.isEmpty())
        val nothing = context.getString(CoreCommonR.string.server_similar_empty)
        assertEquals(listOf(nothing, nothing, context.getString(CoreCommonR.string.server_error_forbidden)), messages)
    }

    @Test
    fun `a late answer does not replace what the user has started since`() = runTest(UnconfinedTestDispatcher()) {
        val slow = CompletableDeferred<List<SongItem>>()
        similar { _, _ -> slow.await() }.play(song("a"))
        // 点的是同一个队列里的另一首歌，队列的内容没有变
        commands.emit(PlaybackCommand("PLAY_PLAYLIST", PlaybackCommandSource.LOCAL))
        slow.complete(listOf(song("b")))
        testScheduler.advanceUntilIdle()
        assertTrue(played.isEmpty())
    }

    @Test
    fun `moving on to the next song by itself does not drop the request`() = runTest(UnconfinedTestDispatcher()) {
        val slow = CompletableDeferred<List<SongItem>>()
        similar { _, _ -> slow.await() }.play(song("a"))
        commands.emit(PlaybackCommand("NEXT", PlaybackCommandSource.LOCAL))
        commands.emit(PlaybackCommand("PLAY_PLAYLIST", PlaybackCommandSource.REMOTE_SYNC))
        slow.complete(listOf(song("b")))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(listOf("a", "b")), played)
    }

    @Test
    fun `leaving the page does not drop what was tapped there`() = runTest(UnconfinedTestDispatcher()) {
        val slow = CompletableDeferred<List<SongItem>>()
        val page = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + Job())
        similar(page) { _, _ -> slow.await() }.play(song("a"))
        page.cancel()
        slow.complete(listOf(song("b")))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(listOf("a", "b")), played)

        // 没有结果时提示也不再显示，不能一直等着已经关掉的页面
        similar(page) { _, _ -> emptyList() }.play(song("a"))
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `the last request wins across pages`() = runTest(UnconfinedTestDispatcher()) {
        val slow = CompletableDeferred<List<SongItem>>()
        similar { _, _ -> slow.await() }.play(song("a"))
        similar { _, _ -> listOf(song("d")) }.play(song("c"))
        slow.complete(listOf(song("b")))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(listOf("c", "d")), played)
    }

    @Test
    fun `only the last of several taps starts playing`() = runTest(UnconfinedTestDispatcher()) {
        val slow = CompletableDeferred<List<SongItem>>()
        val similar = similar { _, id -> if (id == "a") slow.await() else listOf(song("d")) }
        similar.play(song("a"))
        similar.play(song("b"))
        slow.complete(listOf(song("c")))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(listOf("b", "d")), played)
    }
}
