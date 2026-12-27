@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan.timing

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanRecordingTimelineSinkTest {
    private class Received : ForwardingAudioSink(mock(AudioSink::class.java)) {
        val timesUs = mutableListOf<Long>()
        var format: Format? = null
        var isFull = false

        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) { format = inputFormat }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            timesUs += presentationTimeUs
            return !isFull
        }
        override fun flush() = Unit
    }

    private val received = Received()
    private val sink = LanRecordingTimelineSink(received)
    private val block = ByteBuffer.allocateDirect(4_096)

    private fun pcm(delay: Int, padding: Int = 0): Format =
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(48_000).setChannelCount(2).setEncoderDelay(delay).setEncoderPadding(padding).build()

    @Test fun theStatedLeadMovesTheTimeInsteadOfBeingCut() {
        sink.configure(pcm(delay = 1_024, padding = 500), 0, null)

        assertEquals(0, received.format?.encoderDelay)
        // 结尾多出来的仍由 Media3 裁掉
        assertEquals(500, received.format?.encoderPadding)
        assertTrue(sink.handleBuffer(block, 0, 1))
        // 直接跳转以后也一样，不会只有新开时才对
        sink.flush()
        assertTrue(sink.handleBuffer(block, 33_300_000, 1))
        assertEquals(listOf(-21_333L, 33_278_667L), received.timesUs)
    }

    @Test fun aRefusedBlockComesBackWithTheSameTime() {
        sink.configure(pcm(delay = 480), 0, null)
        received.isFull = true
        assertFalse(sink.handleBuffer(block, 1_000_000, 1))
        received.isFull = false
        assertTrue(sink.handleBuffer(block, 1_000_000, 1))

        assertEquals(listOf(990_000L, 990_000L), received.timesUs)
    }

    @Test fun theNextFormatBringsItsOwnLead() {
        sink.configure(pcm(delay = 1_024), 0, null)
        sink.configure(pcm(delay = 0), 0, null)
        assertTrue(sink.handleBuffer(block, 5_000_000, 1))

        assertEquals(listOf(5_000_000L), received.timesUs)
    }

    @Test fun compressedOutputPassesThroughUntouched() {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).setSampleRate(48_000).setChannelCount(2).setEncoderDelay(1_024).build()
        sink.configure(format, 0, null)
        assertTrue(sink.handleBuffer(block, 40_000, 1))

        assertEquals(format, received.format)
        assertEquals(listOf(40_000L), received.timesUs)
    }
}
