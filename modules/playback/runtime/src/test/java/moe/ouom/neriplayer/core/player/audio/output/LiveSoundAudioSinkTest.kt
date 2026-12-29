package moe.ouom.neriplayer.core.player.audio.output

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import moe.ouom.neriplayer.core.player.audio.live.SoundState
import moe.ouom.neriplayer.core.player.audio.live.SoundTap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class LiveSoundAudioSinkTest {
    private val delegate = mock(AudioSink::class.java)
    private val tap = SoundTap()
    private val sink = LiveSoundAudioSink(delegate, tap)
    private val pcm = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(48_000).setChannelCount(2)
        .setPcmEncoding(C.ENCODING_PCM_16BIT).build()
    private val buffer = ByteBuffer.allocateDirect(4 * 480).order(ByteOrder.LITTLE_ENDIAN)
    private val written = FloatArray(1)

    private fun frames(): Int {
        var count = 0
        while (tap.audibleAfter(count)) count += 480
        return count
    }

    /** 从外面看写了多少：再往后一块就读不到了 */
    private fun SoundTap.audibleAfter(count: Int): Boolean = state.value == SoundState.Ready && read(count.toLong(), written, 1)

    private fun hand(handled: Boolean) {
        `when`(delegate.handleBuffer(buffer, 0L, 1)).thenReturn(handled)
        assertEquals(handled, sink.handleBuffer(buffer, 0L, 1))
    }

    @Test
    fun aBufferHandedOverTwiceIsHeardOnce() {
        `when`(delegate.playbackParameters).thenReturn(PlaybackParameters.DEFAULT)
        tap.open()
        sink.configure(sinkConfig(pcm))
        sink.play()
        hand(handled = false)
        hand(handled = false)
        hand(handled = true)
        assertEquals(480, frames())
        hand(handled = true)
        assertEquals("the same object with new content", 960, frames())
        assertEquals("the buffer is only looked at", 0, buffer.position())
    }

    @Test
    fun nobodyListeningLeavesEverythingAsItIs() {
        sink.configure(sinkConfig(pcm))
        sink.play()
        hand(handled = true)
        `when`(delegate.getCurrentPositionUs(false)).thenReturn(5L)
        assertEquals(5L, sink.getCurrentPositionUs(false))
        assertEquals(0, frames())
        verify(delegate).configure(sinkConfig(pcm))
        verify(delegate).play()
    }

    @Test
    fun theStateFollowsThePlayer() {
        sink.configure(sinkConfig(pcm.buildUpon().setSampleMimeType(MimeTypes.AUDIO_AAC).build()))
        sink.play()
        assertEquals(SoundState.Unsupported, tap.state.value)
        sink.configure(sinkConfig(pcm))
        assertEquals(SoundState.Ready, tap.state.value)
        sink.pause()
        assertEquals(SoundState.Paused, tap.state.value)
        sink.play()
        sink.reset()
        assertEquals(SoundState.Paused, tap.state.value)
        verify(delegate).reset()
    }

    @Test
    fun aFlushThrowsAwayWhatWillNotBeHeard() {
        `when`(delegate.playbackParameters).thenReturn(PlaybackParameters.DEFAULT)
        tap.open()
        sink.configure(sinkConfig(pcm))
        sink.play()
        hand(handled = true)
        assertTrue(tap.read(0, written, 1))
        sink.flush()
        assertFalse(tap.read(0, written, 1))
        verify(delegate).flush()
    }
}
