package moe.ouom.neriplayer.core.player.spatial

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.insight.localAudioIdentity
import moe.ouom.neriplayer.core.player.lyrics.align.recordingIdentity
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.spatial.sink.SurroundRenderer
import moe.ouom.neriplayer.core.player.spatial.sink.UnreadablePlacementException
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpatialPlaybackTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val store by lazy { SpatialMapStore(File(folder.root, "maps")) }
    private val format = PcmFormat(48_000, 2, C.ENCODING_PCM_16BIT, 4)
    private val output = FakeOutput()
    private var allowed = true
    private var opened: ByteArray? = null
    private var fits = true
    private var failure: UnreadablePlacementException? = null
    private val damaged = mutableListOf<String>()
    private val playback by lazy {
        SpatialPlayback(store, output, Runnable::run, { allowed }, damaged::add) { map, _ ->
            opened = map
            failure?.let { throw it }
            if (fits) mock(SurroundRenderer::class.java) else null
        }
    }
    private val song = SongItem(7L, "song", "artist", "album", 1L, 1_000L, null)

    @Test
    fun `it is only wanted while the headphones and the settings allow it`() {
        assertTrue(playback.wanted)
        allowed = false
        assertFalse(playback.wanted)
        allowed = true
        output.state.value = false
        assertFalse(playback.wanted)
        assertTrue(playback.canPlay(format))
    }

    @Test
    fun `a stream finds the result of its own recording in every quality`() {
        store.write(recordingIdentity("netease-7-"), SpatialResult.Map(byteArrayOf(4)))

        assertNotNull(renderer(item("https://example.com/a.mp3", "netease-7-lossless")))
        assertArrayEquals(byteArrayOf(4), opened)
        assertNull("a preview is another recording", renderer(item("https://example.com/a.mp3", "netease-preview-v1-7-exhigh")))
        assertNull("a song from another source too", renderer(item("https://example.com/a.mp3", "bili-1-high")))
    }

    @Test
    fun `a file is found by its own content, not by the song`() {
        val file = folder.newFile("a.flac").apply { writeBytes(ByteArray(10)) }
        store.write(runBlocking { localAudioIdentity(file.path) }, SpatialResult.Map(byteArrayOf(5)))

        val item = MediaItem.Builder().setUri(file.path).setTag(PlayingRecording(localUrl = file.path)).build()
        assertNotNull(renderer(item))
        file.writeBytes(ByteArray(11))
        assertNull("the file was replaced", renderer(item))
    }

    @Test
    fun `songs that stay as they are and items without a recording have no renderer`() {
        store.write(recordingIdentity("netease-7-"), SpatialResult.KeepOriginal)
        assertNull(renderer(item("https://example.com/a.mp3", "netease-7-lossless")))
        assertNull(renderer(MediaItem.fromUri("https://example.com/b.mp3")))
        assertNull(opened)
    }

    @Test
    fun `a damaged result is removed so that it can be made again`() {
        val recording = recordingIdentity("netease-7-")
        store.write(recording, SpatialResult.Map(byteArrayOf(4)))
        failure = UnreadablePlacementException()
        assertNull(renderer(item("https://example.com/a.mp3", "netease-7-lossless")))
        assertFalse(store.contains(recording))
        assertEquals("automatic preparation is told which song", listOf(song.stableKey()), damaged)
    }

    @Test
    fun `a good result is kept when it only cannot be used right now`() {
        val recording = recordingIdentity("netease-7-")
        store.write(recording, SpatialResult.Map(byteArrayOf(4)))
        fits = false
        assertNull(renderer(item("https://example.com/a.mp3", "netease-7-lossless")))
        assertTrue(store.contains(recording))
        assertEquals(emptyList<String>(), damaged)
    }

    @Test
    fun `an output that could not be opened is tried again after the headphones come back`() {
        playback.onRefused()
        assertFalse(playback.wanted)
        // 暂停时断开又接上，中间没有人来问过
        output.disconnect()
        output.state.value = true
        assertTrue(playback.wanted)
    }

    @Test
    fun `an output that could not be opened is tried again after the switch was moved`() {
        playback.onRefused()
        assertFalse(playback.wanted)
        playback.tryAgain()
        assertTrue(playback.wanted)
    }

    @Test
    fun `the item says which recording it plays`() {
        assertEquals(PlayingRecording(own = "netease-7-", song = song.stableKey()), item("https://example.com/a", "netease-7-exhigh").localConfiguration?.tag)
        assertEquals(PlayingRecording(localUrl = "/music/a.mp3", song = song.stableKey()), item("/music/a.mp3", "local-1").localConfiguration?.tag)
    }

    private fun item(url: String, key: String): MediaItem = PlaybackMediaItemFactory.mediaItem(song, url, key, null) { null }

    private fun renderer(item: MediaItem): SurroundRenderer? = playback.prepare(item, format).get()

    private class FakeOutput : SpatialOutput {
        override val supported = true
        override val state = MutableStateFlow(true)
        override var disconnections = 0
        override fun canPlay(format: PcmFormat) = true

        fun disconnect() {
            state.value = false
            disconnections++
        }
    }
}
