package moe.ouom.neriplayer.core.player.spatial

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.FetchedAudio
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SpatialFollowerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val store by lazy { SpatialMapStore(File(folder.root, "maps")) }
    private val songs = MutableStateFlow<SongItem?>(null)
    private val port = FakePort()
    private val heard = mutableListOf<TrackAudio>()
    private var listening: () -> Unit = {}
    private var result: ByteArray? = byteArrayOf(PLACED)

    @Test
    fun `a song is worked out as soon as it is buffered, and then the next one`() = followerTest { follower ->
        port.next.value = song(2)
        songs.value = song(1)
        runCurrent()
        assertEquals(SpatialSong.BUFFERING, follower.state.value)
        assertEquals(emptyList<SongItem>(), port.ahead)

        port.ready = TrackAudio.Local("/whole")
        advanceTimeBy(SpatialFollower.POLL_MS + 1)
        assertEquals(SpatialSong.PLACED, follower.state.value)
        assertEquals(listOf(TrackAudio.Local("/whole")), heard)
        assertTrue(store.contains("song1"))
        assertEquals(0, port.fetches)
        assertEquals(listOf(song(2)), port.ahead)
        port.next.value = song(3)
        runCurrent()
        assertEquals(listOf(song(2), song(3)), port.ahead)
    }

    @Test
    fun `a stored result is used at once, whatever the length`() = followerTest { follower ->
        store.write("song1", byteArrayOf(WIDE))
        port.length = SpatialFollower.LONGEST_MS + 1
        songs.value = song(1)
        runCurrent()
        assertEquals(SpatialSong.WIDE, follower.state.value)
        assertEquals(emptyList<TrackAudio>(), heard)
    }

    @Test
    fun `a slow stream is fetched once in the lowest quality`() = followerTest { follower ->
        songs.value = song(1)
        advanceTimeBy(SpatialFollower.FETCH_AFTER_MS - 1)
        assertEquals(0, port.fetches)
        advanceTimeBy(60_000)
        assertEquals("metered networks give nothing, and are not asked again", 1, port.fetches)
        assertEquals(SpatialSong.BUFFERING, follower.state.value)

        port.copy = folder.newFile("copy")
        songs.value = song(2)
        advanceTimeBy(SpatialFollower.FETCH_AFTER_MS + 1)
        assertEquals(SpatialSong.PLACED, follower.state.value)
        assertFalse("the copy is not kept", folder.root.resolve("copy").exists())
    }

    @Test
    fun `nothing is polled while paused`() = followerTest { follower ->
        port.isPlaying.value = false
        songs.value = song(1)
        runCurrent()
        val asked = port.asked
        advanceTimeBy(600_000)
        assertEquals(asked, port.asked)
        port.ready = TrackAudio.Local("/whole")
        port.isPlaying.value = true
        advanceTimeBy(SpatialFollower.POLL_MS + 1)
        assertEquals(SpatialSong.PLACED, follower.state.value)
    }

    @Test
    fun `previews, radio and very long files are not taken apart`() = followerTest { follower ->
        port.next.value = song(9)
        port.recording = { null }
        songs.value = song(1)
        runCurrent()
        assertEquals("preview", SpatialSong.UNAVAILABLE, follower.state.value)
        assertEquals("the next song does not wait for it", listOf(song(9)), port.ahead)
        advanceTimeBy(60_000)
        val asked = port.asked
        advanceTimeBy(3_600_000)
        assertEquals("nothing is polled for the rest of it", asked, port.asked)

        port.recording = null
        songs.value = song(4)
        advanceTimeBy(SpatialFollower.GIVE_UP_AFTER_MS + 1)
        assertEquals("nothing that is known", SpatialSong.UNAVAILABLE, follower.state.value)

        port.recording = { "song${it.id}" }
        port.length = 0L
        songs.value = song(2)
        advanceTimeBy(SpatialFollower.GIVE_UP_AFTER_MS + 1)
        assertEquals("radio", SpatialSong.UNAVAILABLE, follower.state.value)

        port.length = SpatialFollower.LONGEST_MS + 1
        port.ready = TrackAudio.Local("/mix")
        songs.value = song(3)
        runCurrent()
        assertEquals("too long", SpatialSong.UNAVAILABLE, follower.state.value)
        assertEquals(emptyList<TrackAudio>(), heard)
    }

    @Test
    fun `another source of the same song is looked at on its own`() = followerTest { follower ->
        store.write("song1", byteArrayOf(WIDE))
        songs.value = song(1)
        runCurrent()
        assertEquals("the player still holds the old one", SpatialSong.WIDE, follower.state.value)
        port.recording = { "other${it.id}" }
        port.ready = TrackAudio.Local("/other")
        advanceTimeBy(SpatialFollower.POLL_MS + 1)
        assertEquals(SpatialSong.PLACED, follower.state.value)
        assertTrue(store.contains("other1"))
        assertEquals(listOf(TrackAudio.Local("/other")), heard)
    }

    @Test
    fun `a file that cannot be read says so and the next song goes on`() = followerTest { follower ->
        port.ready = TrackAudio.Local("/whole")
        listening = { throw IOException("broken") }
        songs.value = song(1)
        runCurrent()
        assertEquals(SpatialSong.UNAVAILABLE, follower.state.value)
        listening = {}
        songs.value = song(2)
        runCurrent()
        assertEquals(SpatialSong.PLACED, follower.state.value)
    }

    @Test
    fun `it waits for the model, and a new song or switching off stops it`() = followerTest { follower ->
        val model = CompletableDeferred<ByteArray>()
        port.awaitModel = { model.await() }
        port.ready = TrackAudio.Local("/whole")
        songs.value = song(1)
        runCurrent()
        assertEquals(SpatialSong.COMPUTING, follower.state.value)
        songs.value = null
        runCurrent()
        assertEquals(SpatialSong.OFF, follower.state.value)
        model.complete(MODEL)
        runCurrent()
        assertFalse(store.contains("song1"))
        songs.value = song(2)
        runCurrent()
        assertEquals(SpatialSong.PLACED, follower.state.value)
    }

    @Test
    fun `a hot phone cools down first`() = followerTest { follower ->
        val cool = CompletableDeferred<Unit>()
        port.cooling = cool::await
        port.ready = TrackAudio.Local("/whole")
        songs.value = song(1)
        advanceTimeBy(60_000)
        assertEquals(emptyList<TrackAudio>(), heard)
        cool.complete(Unit)
        runCurrent()
        assertEquals(SpatialSong.PLACED, follower.state.value)
    }

    private fun followerTest(body: suspend TestScope.(SpatialFollower) -> Unit) = runTest {
        val listener = object : SongListener {
            @Suppress("UNCHECKED_CAST")
            override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? {
                listening()
                heard += audio
                return result as R?
            }
        }
        val preparer = SpatialPreparer(store, listener, StandardTestDispatcher(testScheduler), { MODEL }) { _, _ -> error("the fake listener opens nothing") }
        val follower = SpatialFollower(port, preparer)
        backgroundScope.launch { follower.follow(songs) }
        runCurrent()
        body(follower)
    }

    private fun song(id: Long) = SongItem(id, "song", "artist", "album", 1L, 200_000L, null)

    private inner class FakePort : SpatialFollowPort {
        override val isPlaying = MutableStateFlow(true)
        override val next = MutableStateFlow<SongItem?>(null)
        val ahead = mutableListOf<SongItem>()
        var recording: ((SongItem) -> String?)? = { "song${it.id}" }
        var ready: TrackAudio? = null
        var length = 200_000L
        var asked = 0
        var fetches = 0
        var copy: File? = null
        var awaitModel: suspend () -> ByteArray = { MODEL }
        var cooling: suspend () -> Unit = {}

        override suspend fun source(song: SongItem): SpatialSource? {
            asked++
            return recording?.let { SpatialSource(it(song), ready) }
        }

        override fun lengthMs(song: SongItem): Long = length

        override suspend fun fetch(song: SongItem): FetchedAudio? {
            fetches++
            return copy?.let { FetchedAudio(TrackAudio.Local(it.path), it) }
        }

        override suspend fun isWide(recording: String): Boolean? = store.read(recording)?.let { it.single() == WIDE }

        override suspend fun awaitCool() = cooling()

        override suspend fun model(): ByteArray = awaitModel()

        override suspend fun prepareAhead(song: SongItem) {
            ahead += song
        }
    }

    private companion object {
        const val PLACED: Byte = 1
        const val WIDE: Byte = 2
        val MODEL = byteArrayOf(9)
    }
}
