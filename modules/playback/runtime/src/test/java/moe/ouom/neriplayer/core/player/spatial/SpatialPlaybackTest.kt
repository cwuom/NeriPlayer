package moe.ouom.neriplayer.core.player.spatial

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.insight.PlayingAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.insight.localAudioIdentity
import moe.ouom.neriplayer.core.player.lyrics.align.recordingIdentity
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.spatial.sink.SpatialRoute
import moe.ouom.neriplayer.core.player.spatial.sink.SurroundRenderer
import moe.ouom.neriplayer.core.player.spatial.sink.UnreadablePlacementException
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpatialPlaybackTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val store by lazy { SpatialMapStore(File(folder.root, "maps")) }
    private val format = PcmFormat(48_000, 2, C.ENCODING_PCM_16BIT, 4)
    private val output = FakeOutput()
    private var allowed = true
    private var inApp = false
    private val routes = mutableListOf<SpatialRoute>()
    private val opened = mutableListOf<ByteArray?>()
    private var fits = true
    private var failure: UnreadablePlacementException? = null
    private val renderers = mutableListOf<Placeable>()
    private val damaged = mutableListOf<String>()
    private val playback by lazy {
        SpatialPlayback(store, output, Runnable::run, { allowed }, { inApp }, damaged::add) { map, _, route ->
            routes += route
            opened += map
            if (map != null) failure?.let { throw it }
            if (fits) Placeable().also(renderers::add) else null
        }
    }
    private val song = SongItem(7L, "song", "artist", "album", 1L, 1_000L, null)

    @Test
    fun `it is only used while the headphones and the settings allow it`() {
        assertEquals(SpatialRoute.SYSTEM, playback.route)
        allowed = false
        assertNull(playback.route)
        allowed = true
        output.state.value = false
        assertNull(playback.route)
        assertTrue(playback.canPlay(format))
    }

    @Test
    fun `the app can render where the system cannot, and never both`() {
        output.state.value = false
        inApp = true
        assertEquals(SpatialRoute.APP, playback.route)
        output.state.value = true
        assertEquals("the user chose the app", SpatialRoute.APP, playback.route)
        playback.onRefused()
        assertEquals(SpatialRoute.APP, playback.route)
        allowed = false
        assertNull(playback.route)
        playback.prepare(MediaItem.fromUri("https://example.com/b.mp3"), format, SpatialRoute.APP).get()
        assertEquals(listOf(SpatialRoute.APP), routes)
    }

    @Test
    fun `a system that is still opening its output is not used yet`() {
        output.settled = false
        assertNull(playback.route)
        output.settled = true
        assertEquals(SpatialRoute.SYSTEM, playback.route)
    }

    @Test
    fun `a stream finds the result of its own recording in every quality`() {
        store.write(recordingIdentity("netease-7-"), byteArrayOf(4))

        val played = renderer(item("https://example.com/a.mp3", "netease-7-lossless"))
        assertSame(renderers.single(), played)
        assertArrayEquals(byteArrayOf(4), opened.single())
        for ((index, other) in listOf("netease-preview-v1-7-exhigh", "bili-1-high").withIndex()) {
            val spread = renderer(item("https://example.com/a.mp3", other))
            assertSame(renderers[index + 1], spread)
            assertEquals("$other is another recording", null, opened[index + 1])
        }
    }

    @Test
    fun `a file is found by its own content, not by the song`() {
        val file = folder.newFile("a.flac").apply { writeBytes(ByteArray(10)) }
        store.write(runBlocking { localAudioIdentity(file.path) }, byteArrayOf(5))

        val item = MediaItem.Builder().setUri(file.path).setTag(PlayingRecording(localUrl = file.path)).build()
        assertNotNull(renderer(item))
        file.writeBytes(ByteArray(11))
        assertNotNull(renderer(item))
        assertArrayEquals(byteArrayOf(5), opened.first())
        assertNull("the file was replaced", opened.last())
    }

    @Test
    fun `songs that are not prepared and items without a recording are spread as they are`() {
        val played = listOf(renderer(item("https://example.com/a.mp3", "netease-7-lossless")), renderer(MediaItem.fromUri("https://example.com/b.mp3")))
        assertEquals(renderers, played)
        assertEquals(listOf(null, null), opened)
    }

    @Test
    fun `a damaged result is removed so that it can be made again`() {
        val recording = recordingIdentity("netease-7-")
        store.write(recording, byteArrayOf(4))
        failure = UnreadablePlacementException()
        val played = renderer(item("https://example.com/a.mp3", "netease-7-lossless"))
        assertSame("this time it is spread as it is", renderers.single(), played)
        assertEquals("the damaged result, then none", listOf(byteArrayOf(4).toList(), null), opened.map { it?.toList() })
        assertFalse(store.contains(recording))
        assertEquals("automatic preparation is told which song", listOf(song.stableKey()), damaged)
    }

    @Test
    fun `a good result is kept when it only cannot be used right now`() {
        val recording = recordingIdentity("netease-7-")
        store.write(recording, byteArrayOf(4))
        fits = false
        assertNull(renderer(item("https://example.com/a.mp3", "netease-7-lossless")))
        assertTrue(store.contains(recording))
        assertEquals(emptyList<String>(), damaged)
    }

    @Test
    fun `an output that could not be opened is tried again after the headphones come back`() {
        playback.onRefused()
        assertNull(playback.route)
        // 暂停时断开又接上，中间没有人来问过
        output.disconnect()
        output.state.value = true
        assertEquals(SpatialRoute.SYSTEM, playback.route)
    }

    @Test
    fun `an output that could not be opened is tried again after the switch was moved`() {
        playback.onRefused()
        assertNull(playback.route)
        playback.tryAgain()
        assertEquals(SpatialRoute.SYSTEM, playback.route)
    }

    @Test
    fun `others can follow whether the system really plays it`() = runTest {
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { playback.systemPlays.collect(seen::add) }
        playback.onRefused()
        playback.tryAgain()
        output.state.value = false
        assertEquals(listOf(true, false, true, false), seen)
    }

    @Test
    fun `connecting again right away counts as a new connection`() = runTest {
        val seen = mutableListOf<Boolean>()
        playback.onRefused()
        backgroundScope.launch { playback.systemPlays.collect(seen::add) }
        runCurrent()
        // 断开又接上，中间没有人来得及看
        output.disconnect()
        output.state.value = true
        runCurrent()
        assertEquals(listOf(false, true), seen)
    }

    @Test
    fun `a song that cannot be spread is known`() {
        assertTrue(playback.fits.value)
        playback.onSong(fits = false)
        assertFalse(playback.fits.value)
    }

    @Test
    fun `sound from the cache is only used for its own recording`() {
        val playing = item("https://example.com/a", "netease-7-exhigh").localConfiguration?.tag as PlayingRecording
        assertTrue(PlayingAudio("netease-7-lossless", null).isOf(song, playing))
        assertFalse(PlayingAudio("auto-bili-1", null).isOf(song, playing))
        assertFalse(PlayingAudio("file", TrackAudio.Local("/music/a.mp3")).isOf(song, playing))
        val local = item("/music/a.mp3", "local-1").localConfiguration?.tag as PlayingRecording
        assertTrue(PlayingAudio("file", TrackAudio.Local("/music/a.mp3")).isOf(song, local))
        assertFalse(PlayingAudio("netease-7-lossless", null).isOf(song, local))
    }

    @Test
    fun `the item says which recording it plays`() {
        assertEquals(PlayingRecording(stream = "netease-7-", song = song.stableKey()), item("https://example.com/a", "netease-7-exhigh").localConfiguration?.tag)
        assertEquals(PlayingRecording(localUrl = "/music/a.mp3", song = song.stableKey()), item("/music/a.mp3", "local-1").localConfiguration?.tag)
    }

    @Test
    fun `a switched source has its own name and a preview has none`() {
        assertEquals(PlayingRecording(stream = "auto-bili-1", song = song.stableKey()), item("https://example.com/a", "auto-bili-1").localConfiguration?.tag)
        for (preview in listOf("netease-preview-v1-7-exhigh", "mod-a-1~preview")) {
            assertEquals(preview, PlayingRecording(), item("https://example.com/a", preview).localConfiguration?.tag)
        }
    }

    @Test
    fun `a result that is ready later reaches the songs that already play`() {
        val recording = recordingIdentity("netease-7-")
        repeat(3) { renderer(item("https://example.com/a.mp3", "netease-7-lossless")) }
        renderer(item("https://example.com/b.mp3", "auto-bili-1"))
        playback.placed(recording)
        assertEquals("nothing is stored yet", emptyList<Byte>(), renderers.flatMap { it.placed })

        store.write(recording, byteArrayOf(4))
        renderers.clear()
        renderer(item("https://example.com/a.mp3", "netease-7-lossless"))
        store.forget(recording)
        renderer(item("https://example.com/a.mp3", "netease-7-lossless"))
        store.write(recording, byteArrayOf(6))
        playback.placed(recording)
        playback.placed(recording)
        assertEquals("only the one that opened without it, and once", listOf(emptyList(), listOf<Byte>(6)), renderers.map { it.placed })
    }

    @Test
    fun `a new result that cannot be read is removed`() {
        val recording = recordingIdentity("netease-7-")
        renderer(item("https://example.com/a.mp3", "netease-7-lossless"))
        renderers.single().failure = UnreadablePlacementException()
        store.write(recording, byteArrayOf(4))
        playback.placed(recording)
        assertFalse(store.contains(recording))
    }

    private fun item(url: String, key: String): MediaItem = PlaybackMediaItemFactory.mediaItem(song, url, key, null) { null }

    private fun renderer(item: MediaItem): SurroundRenderer? = playback.prepare(item, format, SpatialRoute.SYSTEM).get()

    private class Placeable : SurroundRenderer by mock(SurroundRenderer::class.java) {
        val placed = mutableListOf<Byte>()
        var failure: UnreadablePlacementException? = null

        override fun place(map: ByteArray) {
            failure?.let { throw it }
            placed += map.toList()
        }
    }

    private class FakeOutput : SpatialOutput {
        override val supported = true
        override val state = MutableStateFlow(true)
        override val disconnections = MutableStateFlow(0)
        var settled = true
        override val ready get() = state.value && settled
        override fun canPlay(format: PcmFormat) = true

        fun disconnect() {
            state.value = false
            disconnections.value++
        }
    }
}
